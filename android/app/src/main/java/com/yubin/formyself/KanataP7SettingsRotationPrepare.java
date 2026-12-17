package com.yubin.formyself;

import android.content.Context;
import android.os.Looper;
import android.system.Os;
import android.system.OsConstants;
import android.util.AtomicFile;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import javax.crypto.AEADBadTagException;
import static com.yubin.formyself.KanataDurableTxControl.*;

/**
 * Isolated native Settings preparation. Owns allocation and rewrap of a new
 * SQLite generation from the exact fenced GATE; existing Auth/Vault candidate
 * material must already be sealed for that transaction. PREPARED is not a
 * decision, a successful password change, or authority to reopen writers.
 * No production registration or browser bridge.
 */
final class KanataP7SettingsRotationPrepare {
    private KanataP7SettingsRotationPrepare() {}

    static KanataP7UnpublishedRotationSummary.SealedSummary sealFromCurrentCredentialSlots(
            Context context, RotationHeadBinding gateBinding, char[] currentPassword, char[] newPassword)
            throws Exception {
        return sealFromCurrentCredentialSlots(context, gateBinding, currentPassword, newPassword, () -> true);
    }

    static KanataP7UnpublishedRotationSummary.SealedSummary sealFromCurrentCredentialSlots(
            Context context, RotationHeadBinding gateBinding, char[] currentPassword, char[] newPassword,
            java.util.function.BooleanSupplier ownerCurrent) throws Exception {
        requireRequest(context, gateBinding, currentPassword, newPassword);
        if (!ownerCurrent.getAsBoolean()) throw refused();
        File root = effectiveControlRoot(context);
        if (!OsConstants.S_ISDIR(Os.lstat(root.getPath()).st_mode)) throw refused();
        var keys = AndroidKeyStoreBackend.INSTANCE;
        try (var lock = acquireControlLock(root)) {
            var state = probe(context, root, keys, FaultInjector.NONE);
            var gate = requireGate(state, gateBinding);
            var oldAuth = KanataP7PersistedAuthProbe.observeVerifiedSlot(context, currentPassword);
            if (oldAuth == null || !KanataP7PreviousReplayDatabaseVerifier.bindingCurrent(context, state, oldAuth)) {
                throw refused();
            }
            var verifier = KanataP7PersistedAuthProbe.buildNativeCandidateVerifier(newPassword);
            var vault = KanataP7PreviousVaultReplayProbe.rewrapVerifiedSlots(context, currentPassword, newPassword, oldAuth);
            var reread = probe(context, root, keys, FaultInjector.NONE);
            requireGate(reread, gateBinding);
            if (!ownerCurrent.getAsBoolean()
                    || !KanataP7PreviousReplayDatabaseVerifier.bindingCurrent(context, reread, oldAuth)) throw refused();
            var lease = issueRecoveryCapability(context, root, gate.txnId, "kanata-sqlite",
                    OP_EXCLUSIVE_TX_WRITE, gate.activeGenerationId, gate.ownerId, gate.epoch, 90000L, keys);
            return KanataP7UnpublishedRotationSummary.sealVerifiedCandidate(context, lease, gateBinding,
                    currentPassword, newPassword, verifier, vault.records(), vault.categories(), keys);
        }
    }

    static ControlRecord prepareSealedCandidate(Context context, RotationHeadBinding gateBinding,
            char[] currentPassword, char[] newPassword,
            KanataP7UnpublishedRotationSummary.SealedSummary candidate) throws Exception {
        return prepareSealedCandidate(context, gateBinding, currentPassword, newPassword, candidate, () -> true);
    }

    static ControlRecord prepareSealedCandidate(Context context, RotationHeadBinding gateBinding,
            char[] currentPassword, char[] newPassword,
            KanataP7UnpublishedRotationSummary.SealedSummary candidate,
            java.util.function.BooleanSupplier ownerCurrent) throws Exception {
        requireRequest(context, gateBinding, currentPassword, newPassword);
        if (candidate == null || !ownerCurrent.getAsBoolean()) throw refused();
        File root = effectiveControlRoot(context);
        if (!OsConstants.S_ISDIR(Os.lstat(root.getPath()).st_mode)) throw refused();
        var keys = AndroidKeyStoreBackend.INSTANCE;
        try (var lock = acquireControlLock(root)) {
            var current = probe(context, root, keys, FaultInjector.NONE);
            var gate = requireGate(current, gateBinding);
            var auth = KanataP7PersistedAuthProbe.observeVerifiedSlot(context, currentPassword);
            if (auth == null || !KanataP7PreviousReplayDatabaseVerifier.bindingCurrent(context, current, auth)) {
                throw refused();
            }
            var previous = gate.previousGeneration;
            verifyGenerationMaterialsOnDisk(root, previous);
            String id = "gen-" + UUID.randomUUID();
            File ownedDirectory = generationDir(root, id);
            if (!ownedDirectory.mkdir()) throw refused();
            try {
                var target = rewrapPrivateGeneration(root, previous, id, currentPassword, newPassword);
                sealGenerationDirectory(root, target, FaultInjector.NONE);
                var stillGate = probe(context, root, keys, FaultInjector.NONE);
                requireGate(stillGate, gateBinding);
                if (!ownerCurrent.getAsBoolean()
                        || !KanataP7PreviousReplayDatabaseVerifier.bindingCurrent(context, stillGate, auth)) throw refused();
                var lease = issueRecoveryCapability(context, root, gate.txnId, "kanata-sqlite",
                        OP_EXCLUSIVE_TX_WRITE, gate.activeGenerationId, gate.ownerId, gate.epoch, 90000L, keys);
                var publication = KanataP7UnpublishedRotationSummary.prepareVerifiedCandidate(
                        context, lease, gateBinding, currentPassword, newPassword, candidate, target, keys, ownerCurrent);
                var readback = probe(context, root, keys, FaultInjector.NONE);
                requirePreparedReadback(gate, publication, readback, target, candidate.summaryDigest());
                return readback.headRecord;
            } catch (Exception | LinkageError failure) {
                try {
                    // Only retire this freshly owned target if authenticated HEAD is
                    // still exactly the undecided GATE. Uncertain publication or a
                    // referenced target must remain for normal durable recovery.
                    requireGate(probe(context, root, keys, FaultInjector.NONE), gateBinding);
                    destroyUnreferencedGeneration(context, root, id, null, keys);
                } catch (Exception | LinkageError cleanupUnconfirmed) {
                    failure.addSuppressed(cleanupUnconfirmed);
                }
                throw failure;
            }
        }
    }

    private static ControlRecord requireGate(AuthoritativeState state, RotationHeadBinding expected)
            throws Exception {
        if (!writersFenced() || state == null || !state.initialized || !state.blocked
                || !"BLOCKED_ABORT_GATE".equals(state.recoveryAction) || state.installation == null
                || state.legacyInventory == null || !state.legacyInventory.clean
                || state.legacyInventory.orphanOrConflict || state.headRecord == null) throw refused();
        var head = state.headRecord;
        expected.requireMatch(head);
        if (!STATE_GATE.equals(head.state) || !DIR_NONE.equals(head.decisionDirection)
                || !ROTATION_TX_KIND.equals(head.kind) || !ROTATION_TX_SCOPE.equals(head.scope)
                || head.abortOnly || !head.payloadId.isEmpty()
                || !state.installation.installationId.equals(head.installationId)
                || !head.ownerId.startsWith("native-") || head.inputDigest == null
                || !head.inputDigest.matches("[a-f0-9]{64}")
                || !List.of("auth", "passwords", "kanata-sqlite").equals(head.participants)
                || head.previousGeneration == null || head.previousGeneration.absent
                || !head.activeGenerationId.equals(head.previousGeneration.generationId)
                || head.targetGeneration != null) throw refused();
        return head;
    }

    private static GenerationRegistration rewrapPrivateGeneration(File root, GenerationRegistration previous,
            String targetId, char[] oldPassword, char[] nextPassword) throws Exception {
        File sourceDb = generationDbFile(root, previous.generationId);
        File targetDb = generationDbFile(root, targetId);
        File targetEnvelope = generationEnvelopeFile(root, targetId);
        byte[] currentKek = null, nextKek = null, dek = null, checked = null, wrongKek = null, wrong = null;
        try {
            Files.copy(sourceDb.toPath(), targetDb.toPath(), LinkOption.NOFOLLOW_LINKS);
            if (!OsConstants.S_ISREG(Os.lstat(targetDb.getPath()).st_mode)
                    || !previous.dbSha256Hex.equals(sha256FileHex(targetDb))) throw refused();
            var before = KanataKeyEnvelope.readHeader(new AtomicFile(
                    generationEnvelopeFile(root, previous.generationId)));
            var next = KanataKeyEnvelope.newHeader();
            currentKek = KanataP7NativeCredentialKdf.derive(oldPassword, before.getString("salt"));
            nextKek = KanataP7NativeCredentialKdf.derive(nextPassword, next.getString("salt"));
            dek = KanataKeyEnvelope.unwrap(currentKek, before);
            var envelope = new AtomicFile(targetEnvelope);
            checked = KanataKeyEnvelope.rewrap(envelope, next, dek, nextKek);
            if (!MessageDigest.isEqual(dek, checked)) throw refused();
            var reread = KanataKeyEnvelope.readHeader(envelope);
            wrongKek = KanataP7NativeCredentialKdf.derive(oldPassword, reread.getString("salt"));
            try {
                wrong = KanataKeyEnvelope.unwrap(wrongKek, reread);
                throw refused();
            } catch (AEADBadTagException expectedWrongPassword) {
                // Expected old-password refusal for the replacement envelope.
            }
            return new GenerationRegistration(targetId, false, "generations/" + targetId,
                    previous.dbSha256Hex, sha256FileHex(targetEnvelope), previous.schemaFingerprint,
                    previous.cipherProfile, previous.kekBindingDomain, previous.datasetIdentity,
                    previous.totalBusinessRows, previous.tableCount);
        } finally {
            for (byte[] secret : new byte[][]{currentKek, nextKek, dek, checked, wrongKek, wrong}) {
                if (secret != null) Arrays.fill(secret, (byte) 0);
            }
        }
    }

    private static void requirePreparedReadback(ControlRecord gate, ControlRecord publication,
            AuthoritativeState observed, GenerationRegistration target, String candidateDigest) throws Exception {
        if (!writersFenced() || observed == null || !observed.initialized || !observed.blocked
                || !"BLOCKED_ROLLBACK_PREPARED".equals(observed.recoveryAction)
                || observed.installation == null || !gate.installationId.equals(observed.installation.installationId)
                || observed.legacyInventory == null || !observed.legacyInventory.clean
                || observed.headRecord == null) throw refused();
        var ready = observed.headRecord;
        new RotationHeadBinding(publication).requireMatch(ready);
        if (!gate.installationId.equals(ready.installationId) || !gate.txnId.equals(ready.txnId)
                || !gate.ownerId.equals(ready.ownerId) || gate.epoch != ready.epoch
                || gate.sequence + 1L != ready.sequence
                || !STATE_PREPARED.equals(ready.state) || !DIR_NONE.equals(ready.decisionDirection)
                || !ROTATION_TX_KIND.equals(ready.kind) || !ROTATION_TX_SCOPE.equals(ready.scope)
                || !gate.participants.equals(ready.participants)
                || !gate.activeGenerationId.equals(ready.activeGenerationId) || ready.previousGeneration == null
                || !gate.previousGeneration.generationId.equals(ready.previousGeneration.generationId)
                || ready.targetGeneration == null || !target.generationId.equals(ready.targetGeneration.generationId)
                || !candidateDigest.equals(ready.inputDigest) || ready.payloadId.isEmpty()) throw refused();
    }

    private static void requireRequest(Context context, RotationHeadBinding gateBinding,
            char[] currentPassword, char[] newPassword) throws IOException {
        if (context == null || Looper.myLooper() == Looper.getMainLooper()
                || !KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(BuildConfig.DEBUG,
                        BuildConfig.KANATA_P7_SYNTHETIC, BuildConfig.KANATA_M2_SYNTHETIC, context.getPackageName())
                || gateBinding == null
                || !boundedPassword(currentPassword) || !boundedPassword(newPassword)
                || Arrays.equals(currentPassword, newPassword) || !writersFenced()) throw refused();
    }

    private static boolean boundedPassword(char[] password) {
        return password != null && password.length > 0 && password.length <= 1024;
    }

    private static boolean writersFenced() { return KanataP7PreviousReplayDatabaseVerifier.writersFenced(); }

    private static IOException refused() { return new IOException("P7_SETTINGS_ROTATION_PREPARE_UNCONFIRMED"); }
}
