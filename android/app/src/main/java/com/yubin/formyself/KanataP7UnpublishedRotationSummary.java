package com.yubin.formyself;

import android.content.Context;
import android.os.Looper;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.json.JSONObject;
import static com.yubin.formyself.KanataDurableTxControl.*;

/**
 * P7 QA only: keeps the previous credential binding and candidate digests together
 * without replacing the authenticated GATE or writing any fixed Preferences slots.
 * No product caller, transaction decision, target credential authority, or admission.
 */
final class KanataP7UnpublishedRotationSummary {
    static final String ROLE = "p7-rotation-unpublished-summary-v2";
    private static final int MAX_BYTES = 512;
    static final String CANDIDATE_ROLE = "p7-rotation-unpublished-credentials-v2";
    // A QA staging limit below the existing AEAD JSON envelope cap, not a release limit.
    private static final int MAX_CANDIDATE_BYTES = 128 * 1024;
    private static final int MAX_VAULT_SLOT_CHARS = 60 * 1024;

    record SealedSummary(String payloadId, String summaryDigest) {}

    private KanataP7UnpublishedRotationSummary() {}

    /** Target digests must come from separate verified staging, not from a bridge request. */
    static SealedSummary seal(Context context, RecoveryCapability capability, RotationHeadBinding expected,
            KanataP7PersistedAuthProbe.VerifiedSlotObservation oldAuth, String authDigest, String vaultDigest,
            KeyBackend keys) throws Exception {
        requireIdentity(context);
        File root = effectiveControlRoot(context);
        try (var lock = acquireControlLock(root)) {
            var gate = requireCurrentGate(context, root, capability, expected, oldAuth, keys);
            byte[] raw = canonical(gate, authDigest, vaultDigest);
            try {
                if (raw.length > MAX_BYTES) throw refused();
                String id = writeEncryptedPayload(context, root, gate.txnId, ROLE, gate.activeGenerationId,
                        raw, keys, FaultInjector.NONE);
                String digest = sha256Hex(raw);
                verifyReadback(context, root, gate, id, digest, raw, keys);
                requireCurrentGate(context, root, capability, expected, oldAuth, keys);
                return new SealedSummary(id, digest);
            } finally {
                Arrays.fill(raw, (byte) 0);
            }
        }
    }

    /**
     * Preserves the actual target formats in an unpublished AEAD candidate.
     * Validates both vault plaintext arrays without exposing them. Neither the
     * payload ID nor its digest commits a decision or permits a preference write.
     */
    static SealedSummary sealVerifiedCandidate(Context context, RecoveryCapability capability,
            RotationHeadBinding expected, char[] previousPassword, char[] targetPassword,
            String targetAuth, String records, String categories, KeyBackend keys) throws Exception {
        requireIdentity(context);
        if (previousPassword == null || targetPassword == null || targetAuth == null
                || records == null || categories == null || records.length() > MAX_VAULT_SLOT_CHARS
                || categories.length() > MAX_VAULT_SLOT_CHARS) throw refused();
        File root = effectiveControlRoot(context);
        try (var lock = acquireControlLock(root)) {
            var previousAuth = KanataP7PersistedAuthProbe.observeVerifiedSlot(context, previousPassword);
            var gate = requireCurrentGate(context, root, capability, expected, previousAuth, keys);
            if (!KanataP7PersistedAuthProbe.verifyValue(targetAuth, targetPassword)
                    || KanataP7PersistedAuthProbe.verifyValue(targetAuth, previousPassword)
                    || !KanataP7PreviousVaultReplayProbe.sameCandidateContents(
                            context, previousPassword, targetPassword, records, categories)) throw refused();
            var before = requireCurrentGate(context, root, capability, expected, previousAuth, keys);
            var raw = new JSONObject().put("version", 2).put("gateRecordDigest", gate.recordDigest)
                    .put("previousCredentialDigest", gate.inputDigest).put("authVerifier", targetAuth)
                    .put("vaultRecords", records).put("vaultCategories", categories).toString().getBytes(StandardCharsets.UTF_8);
            byte[] observed = null;
            try {
                if (raw.length > MAX_CANDIDATE_BYTES) throw refused();
                String id = writeEncryptedPayload(context, root, before.txnId, CANDIDATE_ROLE,
                        before.activeGenerationId, raw, keys, FaultInjector.NONE);
                observed = readEncryptedPayload(context, root, id, before.txnId, CANDIDATE_ROLE,
                        before.activeGenerationId, keys, FaultInjector.NONE);
                if (observed.length > MAX_CANDIDATE_BYTES
                        || !java.security.MessageDigest.isEqual(raw, observed)) throw refused();
                requireCurrentGate(context, root, capability, expected, previousAuth, keys);
                return new SealedSummary(id, sha256Hex(raw));
            } finally {
                Arrays.fill(raw, (byte) 0);
                if (observed != null) Arrays.fill(observed, (byte) 0);
            }
        }
    }

    /** Recheck an unpublished reference against the live gate, not against caller claims alone. */
    static boolean matches(Context context, RecoveryCapability capability, RotationHeadBinding expected,
            KanataP7PersistedAuthProbe.VerifiedSlotObservation oldAuth, SealedSummary summary,
            String authDigest, String vaultDigest, KeyBackend keys) {
        try {
            requireIdentity(context);
            File root = effectiveControlRoot(context);
            try (var lock = acquireControlLock(root)) {
                var gate = requireCurrentGate(context, root, capability, expected, oldAuth, keys);
                byte[] raw = canonical(gate, authDigest, vaultDigest);
                try {
                    verifyReadback(context, root, gate, summary.payloadId(), summary.summaryDigest(), raw, keys);
                    requireCurrentGate(context, root, capability, expected, oldAuth, keys);
                    return true;
                } finally {
                    Arrays.fill(raw, (byte) 0);
                }
            }
        } catch (Exception refused) {
            return false;
        }
    }

    private static ControlRecord requireCurrentGate(Context context, File root, RecoveryCapability capability,
            RotationHeadBinding expected, KanataP7PersistedAuthProbe.VerifiedSlotObservation oldAuth,
            KeyBackend keys) throws Exception {
        if (expected == null || oldAuth == null || !oldAuth.stillCurrent()
                || !KanataP7PreviousReplayDatabaseVerifier.writersFenced()) throw refused();
        var head = verifyRecoveryCapabilityLocked(context, root, capability, NATIVE_ROTATION_PARTICIPANT,
                OP_EXCLUSIVE_TX_WRITE, keys);
        var state = probe(context, root, keys, FaultInjector.NONE);
        expected.requireMatch(head);
        if (!state.blocked || state.installation == null || state.headRecord == null
                || !head.recordDigest.equals(state.headRecord.recordDigest)
                || !"BLOCKED_ABORT_GATE".equals(state.recoveryAction)
                || !STATE_GATE.equals(head.state) || !DIR_NONE.equals(head.decisionDirection)
                || head.abortOnly || !head.ownerId.startsWith("native-") || !head.payloadId.isEmpty()
                || !ROTATION_TX_KIND.equals(head.kind) || !ROTATION_TX_SCOPE.equals(head.scope)
                || !head.participants.equals(List.of("auth", "passwords", "kanata-sqlite"))
                || head.previousGeneration == null || head.previousGeneration.absent || head.targetGeneration != null
                || !head.activeGenerationId.equals(head.previousGeneration.generationId)
                || !head.activeGenerationId.equals(capability.generationId)
                || !digest(head.inputDigest)
                || !head.inputDigest.equals(KanataP7PreviousCredentialBinding.capture(
                        context, state.installation.installationId, head.txnId))
                || !oldAuth.stillCurrent() || !KanataP7PreviousReplayDatabaseVerifier.writersFenced()) throw refused();
        return head;
    }

    private static byte[] canonical(ControlRecord gate, String auth, String vault) throws Exception {
        if (!digest(auth) || !digest(vault)) throw refused();
        return new JSONObject().put("version", 2).put("gateRecordDigest", gate.recordDigest)
                .put("previousCredentialDigest", gate.inputDigest).put("authTargetDigest", auth)
                .put("vaultTargetDigest", vault).toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void verifyReadback(Context context, File root, ControlRecord gate, String id,
            String expectedDigest, byte[] expected, KeyBackend keys) throws Exception {
        if (expected.length > MAX_BYTES || !digest(expectedDigest) || !expectedDigest.equals(sha256Hex(expected))) {
            throw refused();
        }
        byte[] observed = readEncryptedPayload(context, root, id, gate.txnId, ROLE,
                gate.activeGenerationId, keys, FaultInjector.NONE);
        try {
            if (observed.length > MAX_BYTES || !java.security.MessageDigest.isEqual(expected, observed)) throw refused();
        } finally {
            Arrays.fill(observed, (byte) 0);
        }
    }

    private static void requireIdentity(Context context) throws TxControlException {
        if (context == null || context.isDeviceProtectedStorage() || Looper.myLooper() == Looper.getMainLooper()
                || !KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(BuildConfig.DEBUG,
                        BuildConfig.KANATA_P7_SYNTHETIC, BuildConfig.KANATA_M2_SYNTHETIC, context.getPackageName())) {
            throw refused();
        }
    }

    private static boolean digest(String value) {
        return value != null && value.matches("[a-f0-9]{64}");
    }

    private static TxControlException refused() {
        return new TxControlException("P7_UNPUBLISHED_ROTATION_SUMMARY_REFUSED", "Not the current isolated gate and summary");
    }
}
