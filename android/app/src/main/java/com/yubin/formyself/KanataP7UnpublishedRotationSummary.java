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
    static final String PREPARED_ROLE = "p7-rotation-prepared-credentials-v2";
    private static final int MAX_CANDIDATE_BYTES = 128 * 1024;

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
        int layoutVersion = KanataP7RotationVaultLayout.candidateVersion(records, categories);
        if (previousPassword == null || targetPassword == null || targetAuth == null || layoutVersion == 0) throw refused();
        File root = effectiveControlRoot(context);
        try (var lock = acquireControlLock(root)) {
            var previousAuth = KanataP7PersistedAuthProbe.observeVerifiedSlot(context, previousPassword);
            var gate = requireCurrentGate(context, root, capability, expected, previousAuth, keys);
            if (!KanataP7PersistedAuthProbe.verifyValue(targetAuth, targetPassword)
                    || KanataP7PersistedAuthProbe.verifyValue(targetAuth, previousPassword)
                    || !KanataP7PreviousVaultReplayProbe.sameCandidateContents(
                            context, previousPassword, targetPassword, records, categories)) throw refused();
            var before = requireCurrentGate(context, root, capability, expected, previousAuth, keys);
            var raw = new JSONObject().put("version", layoutVersion).put("gateRecordDigest", gate.recordDigest)
                    .put("previousCredentialDigest", gate.inputDigest).put("authVerifier", targetAuth)
                    .put("vaultRecords", records == null ? JSONObject.NULL : records)
                    .put("vaultCategories", categories == null ? JSONObject.NULL : categories)
                    .toString().getBytes(StandardCharsets.UTF_8);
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

    /**
     * Internal isolated PREPARED transition. Retains the prior credential digest
     * in the authenticated prepared payload and leaves the old generation active.
     * Does not decide, apply, reopen writers, or expose either password.
     */
    static ControlRecord prepareVerifiedCandidate(Context context, RecoveryCapability capability,
            RotationHeadBinding expected, char[] previousPassword, char[] targetPassword,
            SealedSummary candidate, GenerationRegistration target, KeyBackend keys) throws Exception {
        return prepareVerifiedCandidate(context, capability, expected, previousPassword, targetPassword,
                candidate, target, keys, () -> true);
    }

    static ControlRecord prepareVerifiedCandidate(Context context, RecoveryCapability capability,
            RotationHeadBinding expected, char[] previousPassword, char[] targetPassword,
            SealedSummary candidate, GenerationRegistration target, KeyBackend keys,
            java.util.function.BooleanSupplier ownerCurrent) throws Exception {
        requireIdentity(context);
        if (!ownerCurrent.getAsBoolean() || candidate == null || !digest(candidate.summaryDigest())
                || target == null || target.absent) throw refused();
        File root = effectiveControlRoot(context);
        try (var lock = acquireControlLock(root)) {
            var oldAuth = KanataP7PersistedAuthProbe.observeVerifiedSlot(context, previousPassword);
            var gate = requireCurrentGate(context, root, capability, expected, oldAuth, keys);
            var old = gate.previousGeneration;
            if (old.generationId.equals(target.generationId)
                    || !target.relativeDir.equals("generations/" + target.generationId)
                    || !digest(old.dbSha256Hex) || !old.dbSha256Hex.equals(target.dbSha256Hex)
                    || !digest(old.envelopeSha256Hex) || !digest(target.envelopeSha256Hex)
                    || old.envelopeSha256Hex.equals(target.envelopeSha256Hex)
                    || !old.schemaFingerprint.equals(target.schemaFingerprint)
                    || !old.cipherProfile.equals(target.cipherProfile)
                    || !old.kekBindingDomain.equals(target.kekBindingDomain)
                    || !old.datasetIdentity.equals(target.datasetIdentity)
                    || old.totalBusinessRows != target.totalBusinessRows
                    || old.tableCount != target.tableCount) throw refused();

            byte[] raw = readEncryptedPayload(context, root, candidate.payloadId(), gate.txnId, CANDIDATE_ROLE,
                    gate.activeGenerationId, keys, FaultInjector.NONE);
            byte[] readback = null;
            try {
                if (raw.length > MAX_CANDIDATE_BYTES || !candidate.summaryDigest().equals(sha256Hex(raw))) throw refused();
                var staged = new JSONObject(new String(raw, StandardCharsets.UTF_8));
                var vault = readVaultCandidate(staged);
                if (vault == null || !gate.recordDigest.equals(staged.opt("gateRecordDigest"))
                        || !gate.inputDigest.equals(staged.opt("previousCredentialDigest"))
                        || !(staged.opt("authVerifier") instanceof String verifier)
                        || !KanataP7PersistedAuthProbe.verifyValue(verifier, targetPassword)
                        || KanataP7PersistedAuthProbe.verifyValue(verifier, previousPassword)
                        || !KanataP7PreviousVaultReplayProbe.sameCandidateContents(
                                context, previousPassword, targetPassword, vault.records(), vault.categories())) throw refused();
                verifyGenerationMaterialsOnDisk(root, old);
                verifyGenerationMaterialsOnDisk(root, target);
                verifySameDek(root, old, target, previousPassword, targetPassword);
                KanataP7PreviousReplayDatabaseVerifier.verifyReadOnlyCopy(context, root, target, targetPassword);
                requireCurrentGate(context, root, capability, expected, oldAuth, keys);
                // Re-encrypt the exact candidate under the target generation and a distinct role.
                String payload = writeEncryptedPayload(context, root, gate.txnId, PREPARED_ROLE, target.generationId,
                        raw, keys, FaultInjector.NONE);
                readback = readEncryptedPayload(context, root, payload, gate.txnId, PREPARED_ROLE, target.generationId,
                        keys, FaultInjector.NONE);
                if (!java.security.MessageDigest.isEqual(raw, readback)) throw refused();
                requireCurrentGate(context, root, capability, expected, oldAuth, keys);
                verifyGenerationMaterialsOnDisk(root, old);
                verifyGenerationMaterialsOnDisk(root, target);
                var guard = new FaultInjector() {
                    @Override public void beforeRename(String label) throws java.io.IOException {
                        if ("head".equals(label) && (!ownerCurrent.getAsBoolean() || !oldAuth.stillCurrent()
                                || !KanataP7PreviousReplayDatabaseVerifier.writersFenced())) {
                            throw new java.io.IOException("P7_SETTINGS_PREPARED_OWNER_LOST");
                        }
                    }
                };
                return compareAndSetTransition(context, root, gate.txnId, gate.ownerId, gate.epoch, gate.sequence,
                        gate.recordDigest, STATE_PREPARED, DIR_NONE, false, "", old, target, old.generationId,
                        candidate.summaryDigest(), payload, "", null, null, null, false, 0L, keys, guard);
            } finally {
                Arrays.fill(raw, (byte) 0);
                if (readback != null) Arrays.fill(readback, (byte) 0);
            }
        }
    }

    /** Caller is the isolated native host with both writer gates shut. */
    static boolean decidePreparedPrevious(Context context, File root, AuthoritativeState state, char[] password,
            KanataP7PersistedAuthProbe.VerifiedSlotObservation auth,
            java.util.function.BooleanSupplier hostCurrent, KeyBackend keys) throws Exception {
        requireIdentity(context);
        if (!effectiveControlRoot(context).equals(root) || !hostCurrent.getAsBoolean()
                || !KanataP7PreviousReplayDatabaseVerifier.writersFenced()) return false;
        try (var lock = acquireControlLock(root)) {
            var head = state.headRecord;
            if (!state.initialized || !state.blocked || !"BLOCKED_ROLLBACK_PREPARED".equals(state.recoveryAction)
                    || state.installation == null || state.legacyInventory == null || !state.legacyInventory.clean
                    || state.legacyInventory.orphanOrConflict || head == null || !STATE_PREPARED.equals(head.state)
                    || !DIR_NONE.equals(head.decisionDirection) || head.abortOnly
                    || !ROTATION_TX_KIND.equals(head.kind) || !ROTATION_TX_SCOPE.equals(head.scope)
                    || !head.ownerId.startsWith("native-")
                    || !head.participants.equals(List.of("auth", "passwords", "kanata-sqlite"))
                    || head.previousGeneration == null || head.previousGeneration.absent
                    || head.targetGeneration == null || head.targetGeneration.absent
                    || !head.activeGenerationId.equals(head.previousGeneration.generationId)
                    || !head.ownerId.equals(head.payloadOwnerId) || head.epoch != head.payloadEpoch
                    || head.preparedDigest.isEmpty() || head.payloadId.isEmpty()) return false;
            var binding = new RotationHeadBinding(head);
            binding.requireMatch(probe(context, root, keys, FaultInjector.NONE).headRecord);
            String previousDigest = readPreparedPreviousBinding(context, root, head, keys);
            java.util.function.BooleanSupplier credentialsCurrent = () -> auth.stillCurrent()
                    && previousDigest.equals(KanataP7PreviousCredentialBinding.capture(
                            context, state.installation.installationId, head.txnId));
            if (!credentialsCurrent.getAsBoolean()) return false;
            verifyGenerationMaterialsOnDisk(root, head.previousGeneration);
            KanataP7PreviousReplayDatabaseVerifier.verifyReadOnlyCopy(context, root, head.previousGeneration, password);
            if (!credentialsCurrent.getAsBoolean() || !hostCurrent.getAsBoolean()) return false;
            var guard = new FaultInjector() {
                @Override public void beforeRename(String label) throws java.io.IOException {
                    if ("head".equals(label) && (!hostCurrent.getAsBoolean()
                            || !KanataP7PreviousReplayDatabaseVerifier.writersFenced()
                            || !credentialsCurrent.getAsBoolean())) throw new java.io.IOException("P7_PREPARED_ABORT_NOT_CURRENT");
                }
            };
            var next = compareAndSetTransition(context, root, head.txnId, head.ownerId, head.epoch, head.sequence,
                    head.recordDigest, STATE_DECISION, DIR_PREVIOUS, false, head.preparedDigest,
                    head.previousGeneration, head.targetGeneration, head.activeGenerationId,
                    "", "", "", null, null, null, false, 0L, keys, guard);
            return DIR_PREVIOUS.equals(next.decisionDirection) && STATE_DECISION.equals(next.state)
                    && next.activeGenerationId.equals(head.activeGenerationId);
        }
    }

    /** Records only the verified old SQLCipher generation; never finalizes or reopens. */
    static boolean verifyPreparedPreviousAndRecord(Context context, char[] password, RotationHeadBinding expected) {
        return verifyPreviousDecision(context,password,expected,false,()->true);
    }

    static boolean publishPreparedPreviousCleanupPending(Context context, char[] password, RotationHeadBinding expected) {
        return verifyPreviousDecision(context,password,expected,true,()->true);
    }

    static boolean verifyPreparedPreviousAndRecord(Context c,char[] p,RotationHeadBinding e,java.util.function.BooleanSupplier current){return verifyPreviousDecision(c,p,e,false,current);}
    static boolean publishPreparedPreviousCleanupPending(Context c,char[] p,RotationHeadBinding e,java.util.function.BooleanSupplier current){return verifyPreviousDecision(c,p,e,true,current);}

    private static boolean verifyPreviousDecision(Context context, char[] password,
            RotationHeadBinding expected, boolean finalize,java.util.function.BooleanSupplier ownerCurrent) {
        try {
            requireIdentity(context);
            if (!ownerCurrent.getAsBoolean()||expected == null || !KanataP7PreviousReplayDatabaseVerifier.writersFenced()) return false;
            File root = effectiveControlRoot(context);
            var keys = AndroidKeyStoreBackend.INSTANCE;
            try (var lock = acquireControlLock(root)) {
                var state = probe(context, root, keys, FaultInjector.NONE);
                var head = state.headRecord;
                if (!state.initialized || !state.blocked || state.installation == null
                        || state.legacyInventory == null || !state.legacyInventory.clean || state.legacyInventory.orphanOrConflict
                        || !"BLOCKED_REPLAY_PREVIOUS".equals(state.recoveryAction) || head == null
                        || !STATE_DECISION.equals(head.state) || !DIR_PREVIOUS.equals(head.decisionDirection)
                        || head.abortOnly || !head.ownerId.startsWith("native-")
                        || !ROTATION_TX_KIND.equals(head.kind) || !ROTATION_TX_SCOPE.equals(head.scope)
                        || !head.participants.equals(List.of("auth", "passwords", "kanata-sqlite"))
                        || head.targetGeneration == null || head.targetGeneration.absent
                        || head.previousGeneration == null || head.previousGeneration.absent
                        || !head.activeGenerationId.equals(head.previousGeneration.generationId)
                        || !head.ownerId.equals(head.payloadOwnerId) || head.epoch != head.payloadEpoch
                        || head.preparedDigest.isEmpty() || head.payloadId.isEmpty()) return false;
                expected.requireMatch(head);
                var auth = KanataP7PersistedAuthProbe.observeVerifiedSlot(context, password);
                if (auth == null) return false;
                String digest = readPreparedPreviousBinding(context, root, head, keys);
                java.util.function.BooleanSupplier current = () -> ownerCurrent.getAsBoolean()&&auth.stillCurrent()
                        && KanataP7PreviousReplayDatabaseVerifier.writersFenced()
                        && digest.equals(KanataP7PreviousCredentialBinding.capture(
                                context, state.installation.installationId, head.txnId));
                if (!current.getAsBoolean()
                        || !KanataP7PreviousVaultReplayProbe.decryptsExistingSlots(context, password)) return false;
                verifyGenerationMaterialsOnDisk(root, head.previousGeneration);
                if (finalize) {
                    assertDecisionGenerationVerified(context, root, head, keys);
                    if (!current.getAsBoolean()) return false;
                    var guard = new FaultInjector() {
                        @Override public void beforeRename(String label) throws java.io.IOException {
                            if ("head".equals(label) && !current.getAsBoolean()) {
                                throw new java.io.IOException("P7_PREPARED_PREVIOUS_FINALIZE_NOT_CURRENT");
                            }
                        }
                    };
                    var done = compareAndSetTransition(context, root, head.txnId, head.ownerId, head.epoch,
                            head.sequence, head.recordDigest, STATE_FINALIZED, DIR_PREVIOUS, false, head.preparedDigest,
                            head.previousGeneration, head.targetGeneration, head.activeGenerationId,
                            "", "", "p7-prepared-previous-verified", null, null, null, false, 0L, keys, guard);
                    return CLEANUP_PENDING.equals(done.cleanupStatus)
                            && done.cleanupPendingParticipants.equals(head.participants)
                            && done.cleanupCompletedParticipants.isEmpty() && current.getAsBoolean();
                }
                KanataP7PreviousReplayDatabaseVerifier.verifyReadOnlyCopy(context, root, head.previousGeneration, password);
                if (!current.getAsBoolean()) return false;
                var reread = probe(context, root, keys, FaultInjector.NONE);
                expected.requireMatch(reread.headRecord);
                if (!reread.blocked || !"BLOCKED_REPLAY_PREVIOUS".equals(reread.recoveryAction)) return false;
                recordDecisionGenerationVerified(context, root, head, head.previousGeneration, keys);
                assertDecisionGenerationVerified(context, root, head, keys);
                return current.getAsBoolean();
            }
        } catch (Exception | LinkageError refused) {
            return false;
        }
    }

    /** Retire only the generation rejected by this prepared rollback. Auth/Vault remain pending. */
    static boolean retirePreparedPreviousTarget(Context context, char[] password, RotationHeadBinding expected) {
        return reconcilePreparedPreviousCleanup(context,password,expected,false,()->true);
    }

    static boolean confirmPreparedPreviousRetainedCredentials(Context context, char[] password,
            RotationHeadBinding expected) {
        return reconcilePreparedPreviousCleanup(context,password,expected,true,()->true);
    }

    static boolean retirePreparedPreviousTarget(Context c,char[] p,RotationHeadBinding e,java.util.function.BooleanSupplier current){return reconcilePreparedPreviousCleanup(c,p,e,false,current);}
    static boolean confirmPreparedPreviousRetainedCredentials(Context c,char[] p,RotationHeadBinding e,java.util.function.BooleanSupplier current){return reconcilePreparedPreviousCleanup(c,p,e,true,current);}

    private static boolean reconcilePreparedPreviousCleanup(Context context, char[] password,
            RotationHeadBinding expected, boolean confirmCredentials,java.util.function.BooleanSupplier ownerCurrent) {
        try {
            requireIdentity(context);
            if (!ownerCurrent.getAsBoolean()||expected == null || !KanataP7PreviousReplayDatabaseVerifier.writersFenced()) return false;
            File root = effectiveControlRoot(context);
            var keys = AndroidKeyStoreBackend.INSTANCE;
            try (var lock = acquireControlLock(root)) {
                var state = probe(context, root, keys, FaultInjector.NONE);
                var head = state.headRecord;
                if (head == null || state.installation == null || state.legacyInventory == null
                        || !state.legacyInventory.clean || state.legacyInventory.orphanOrConflict
                        || !"BLOCKED_FINALIZED_CLEANUP_PENDING".equals(state.recoveryAction)
                        || !STATE_FINALIZED.equals(head.state) || !DIR_PREVIOUS.equals(head.decisionDirection)
                        || head.abortOnly || !head.ownerId.startsWith("native-")
                        || !ROTATION_TX_KIND.equals(head.kind) || !ROTATION_TX_SCOPE.equals(head.scope)
                        || !head.participants.equals(List.of("auth", "passwords", "kanata-sqlite"))
                        || head.targetGeneration == null || head.targetGeneration.absent
                        || head.previousGeneration == null || head.previousGeneration.absent
                        || !head.previousGeneration.generationId.equals(head.activeGenerationId)
                        || head.targetGeneration.generationId.equals(head.activeGenerationId)
                        || !head.ownerId.equals(head.payloadOwnerId) || head.epoch != head.payloadEpoch
                        || head.payloadId.isEmpty()
                        || !head.cleanupPendingParticipants.containsAll(List.of("auth", "passwords"))
                        || java.nio.file.Files.exists(targetRotationVerifierFile(root, "").toPath(),
                                    java.nio.file.LinkOption.NOFOLLOW_LINKS)
                        || java.nio.file.Files.exists(targetRotationVerifierFile(root, head.txnId).toPath(),
                                    java.nio.file.LinkOption.NOFOLLOW_LINKS)) return false;
                expected.requireMatch(head);
                assertP7FinalizedPreparedPreviousGenerationVerified(context, root, expected, keys);
                verifyGenerationMaterialsOnDisk(root, head.previousGeneration);
                var auth = KanataP7PersistedAuthProbe.observeVerifiedSlot(context, password);
                if (auth == null) return false;
                String oldDigest = readPreparedPreviousBinding(context, root, head, keys);
                java.util.function.BooleanSupplier current = () -> ownerCurrent.getAsBoolean()&&auth.stillCurrent()
                        && KanataP7PreviousReplayDatabaseVerifier.writersFenced()
                        && oldDigest.equals(KanataP7PreviousCredentialBinding.capture(
                                context, state.installation.installationId, head.txnId));
                if (!current.getAsBoolean()
                        || !KanataP7PreviousVaultReplayProbe.decryptsExistingSlots(context, password)
                        || !current.getAsBoolean()) return false;
                var guard = new FaultInjector() {
                    @Override public void beforeRename(String label) throws java.io.IOException {
                        if ("head".equals(label) && !current.getAsBoolean()) {
                            throw new java.io.IOException("P7_PREPARED_PREVIOUS_RETIRE_NOT_CURRENT");
                        }
                    }
                };
                if (confirmCredentials) {
                    if (!head.cleanupCompletedParticipants.equals(List.of("kanata-sqlite"))
                            || !head.cleanupPendingParticipants.equals(List.of("auth", "passwords"))
                            || java.nio.file.Files.exists(generationDir(root, head.targetGeneration.generationId).toPath(),
                                    java.nio.file.LinkOption.NOFOLLOW_LINKS)) return false;
                    // Auth and Vault bytes are retained, not reconstructed. The bound pre-GATE snapshot
                    // and verification above cover both, including the absence of active staging slots.
                    var ready = confirmCleanupParticipants(context, root, expected, List.of("auth", "passwords"),
                            keys, guard);
                    return CLEANUP_COMPLETE.equals(ready.cleanupStatus)
                            && ready.cleanupCompletedParticipants.equals(head.participants)
                            && ready.cleanupPendingParticipants.isEmpty() && current.getAsBoolean();
                }
                var retired = cleanupNativeRotation(context, root, expected, null, keys, guard).record;
                verifyGenerationMaterialsOnDisk(root, retired.previousGeneration);
                return CLEANUP_PENDING.equals(retired.cleanupStatus)
                        && retired.cleanupPendingParticipants.equals(List.of("auth", "passwords"))
                        && retired.cleanupCompletedParticipants.equals(List.of("kanata-sqlite"))
                        && !java.nio.file.Files.exists(generationDir(root, head.targetGeneration.generationId).toPath(),
                                java.nio.file.LinkOption.NOFOLLOW_LINKS)
                        && current.getAsBoolean();
            }
        } catch (Exception | LinkageError refused) {
            return false;
        }
    }

    private record VaultCandidate(String records, String categories) {
        private boolean recordsAbsent() { return records == null; }
        private boolean categoriesAbsent() { return categories == null; }
    }

    /**
     * v2 is unchanged: a populated encrypted pair. v3 expresses authenticated
     * prior/target absence with two explicit JSON nulls, never missing fields.
     * v4 preserves only authenticated categories and an explicit null record slot.
     * Older implementations fail closed on unfamiliar versions.
     */
    private static VaultCandidate readVaultCandidate(JSONObject body) {
        if (body.length() != 6 || !body.has("vaultRecords") || !body.has("vaultCategories")) return null;
        Object records = body.opt("vaultRecords"), categories = body.opt("vaultCategories");
        if (Integer.valueOf(KanataP7RotationVaultLayout.POPULATED_VERSION).equals(body.opt("version"))
                && records instanceof String r && categories instanceof String c
                && KanataP7RotationVaultLayout.candidateVersion(r, c) == KanataP7RotationVaultLayout.POPULATED_VERSION) {
            return new VaultCandidate(r, c);
        }
        if (Integer.valueOf(KanataP7RotationVaultLayout.ABSENT_VERSION).equals(body.opt("version"))
                && records == JSONObject.NULL && categories == JSONObject.NULL) return new VaultCandidate(null, null);
        if (Integer.valueOf(KanataP7RotationVaultLayout.CATEGORY_ONLY_VERSION).equals(body.opt("version"))
                && records == JSONObject.NULL && categories instanceof String c
                && KanataP7RotationVaultLayout.candidateVersion(null, c) == KanataP7RotationVaultLayout.CATEGORY_ONLY_VERSION) {
            return new VaultCandidate(null, c);
        }
        return null;
    }

    private static String readPreparedPreviousBinding(Context context, File root, ControlRecord head, KeyBackend keys)
            throws Exception {
        byte[] raw = readEncryptedPayload(context, root, head.payloadId, head.txnId, PREPARED_ROLE,
                head.targetGeneration.generationId, keys, FaultInjector.NONE);
        try {
            if (raw.length > MAX_CANDIDATE_BYTES || !head.inputDigest.equals(sha256Hex(raw))) throw refused();
            var body = new JSONObject(new String(raw, StandardCharsets.UTF_8));
            if (readVaultCandidate(body) == null
                    || !(body.opt("gateRecordDigest") instanceof String gateDigest) || !digest(gateDigest)
                    || !(body.opt("previousCredentialDigest") instanceof String previousDigest)
                    || !digest(previousDigest)) throw refused();
            return previousDigest;
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
    }

    /** Isolated forward decision only. It intentionally cannot promote credentials or reopen writers. */
    static boolean decidePreparedTarget(Context context, RotationHeadBinding expected, char[] oldPassword,
            char[] newPassword, java.util.function.BooleanSupplier hostCurrent) {
        try {
            requireIdentity(context);
            if (expected == null || !hostCurrent.getAsBoolean()
                    || !KanataP7PreviousReplayDatabaseVerifier.writersFenced()) return false;
            File root = effectiveControlRoot(context);
            var keys = AndroidKeyStoreBackend.INSTANCE;
            try (var lock = acquireControlLock(root)) {
                var state = probe(context, root, keys, FaultInjector.NONE);
                var head = state.headRecord;
                if (head == null || state.installation == null || state.legacyInventory == null
                        || !state.legacyInventory.clean || state.legacyInventory.orphanOrConflict
                        || !"BLOCKED_ROLLBACK_PREPARED".equals(state.recoveryAction)
                        || !STATE_PREPARED.equals(head.state) || !DIR_NONE.equals(head.decisionDirection)
                        || head.abortOnly || !head.ownerId.startsWith("native-")
                        || !ROTATION_TX_KIND.equals(head.kind) || !ROTATION_TX_SCOPE.equals(head.scope)
                        || !head.participants.equals(List.of("auth", "passwords", "kanata-sqlite"))
                        || head.targetGeneration == null || head.targetGeneration.absent
                        || head.previousGeneration == null || head.previousGeneration.absent
                        || !head.previousGeneration.generationId.equals(head.activeGenerationId)
                        || head.targetGeneration.generationId.equals(head.activeGenerationId)
                        || !head.ownerId.equals(head.payloadOwnerId) || head.epoch != head.payloadEpoch
                        || head.payloadId.isEmpty()) return false;
                expected.requireMatch(head);
                var oldAuth = KanataP7PersistedAuthProbe.observeVerifiedSlot(context, oldPassword);
                if (oldAuth == null) return false;
                byte[] raw = readEncryptedPayload(context, root, head.payloadId, head.txnId, PREPARED_ROLE,
                        head.targetGeneration.generationId, keys, FaultInjector.NONE);
                try {
                    if (raw.length > MAX_CANDIDATE_BYTES || !head.inputDigest.equals(sha256Hex(raw))) return false;
                    var body = new JSONObject(new String(raw, StandardCharsets.UTF_8));
                    String previous = body.optString("previousCredentialDigest", "");
                    var vault = readVaultCandidate(body);
                    if (vault == null || !digest(previous) || !digest(body.optString("gateRecordDigest", ""))
                            || !(body.opt("authVerifier") instanceof String auth)
                            || !KanataP7PersistedAuthProbe.verifyValue(auth, newPassword)
                            || KanataP7PersistedAuthProbe.verifyValue(auth, oldPassword)
                            || !KanataP7PreviousVaultReplayProbe.sameCandidateContents(
                                    context, oldPassword, newPassword, vault.records(), vault.categories())) return false;
                    java.util.function.BooleanSupplier live = () -> hostCurrent.getAsBoolean()
                            && oldAuth.stillCurrent() && KanataP7PreviousReplayDatabaseVerifier.writersFenced()
                            && previous.equals(KanataP7PreviousCredentialBinding.capture(
                                    context, state.installation.installationId, head.txnId));
                    if (!live.getAsBoolean()) return false;
                    verifyGenerationMaterialsOnDisk(root, head.previousGeneration);
                    verifyGenerationMaterialsOnDisk(root, head.targetGeneration);
                    verifySameDek(root, head.previousGeneration, head.targetGeneration, oldPassword, newPassword);
                    KanataP7PreviousReplayDatabaseVerifier.verifyReadOnlyCopy(context, root, head.targetGeneration, newPassword);
                    if (!live.getAsBoolean()) return false;
                    var guard = new FaultInjector() {
                        @Override public void beforeRename(String label) throws java.io.IOException {
                            if ("head".equals(label) && !live.getAsBoolean()) {
                                throw new java.io.IOException("P7_PREPARED_TARGET_NOT_CURRENT");
                            }
                        }
                    };
                    var decision = compareAndSetTransition(context, root, head.txnId, head.ownerId, head.epoch,
                            head.sequence, head.recordDigest, STATE_DECISION, DIR_TARGET, false, head.preparedDigest,
                            head.previousGeneration, head.targetGeneration, head.targetGeneration.generationId,
                            "", "", "", null, null, null, false, 0L, keys, guard);
                    return DIR_TARGET.equals(decision.decisionDirection) && STATE_DECISION.equals(decision.state)
                            && decision.activeGenerationId.equals(head.targetGeneration.generationId);
                } finally { Arrays.fill(raw, (byte) 0); }
            }
        } catch (Exception | LinkageError refused) {
            return false;
        }
    }

    /** Replays exact authenticated v2 credentials from a durable target decision. No finalization. */
    static boolean replayPreparedTargetCredentials(Context context, char[] password, RotationHeadBinding expected) {
        return reconcileDecidedTarget(context, password, expected, TargetStep.PROMOTE);
    }

    static boolean recordPreparedTargetVerification(Context context, char[] password, RotationHeadBinding expected) {
        return reconcileDecidedTarget(context, password, expected, TargetStep.VERIFY);
    }

    static boolean publishPreparedTargetCleanupPending(Context context, char[] password, RotationHeadBinding expected) {
        return reconcileDecidedTarget(context, password, expected, TargetStep.FINALIZE);
    }

    /** Retire the old encrypted generation while leaving Auth and Vault cleanup pending. */
    static boolean retirePreparedTargetPrevious(Context context, char[] password, RotationHeadBinding expected) {
        return reconcileDecidedTarget(context, password, expected, TargetStep.RETIRE_PREVIOUS);
    }

    static boolean confirmPreparedTargetInstalledCredentials(Context context, char[] password,
            RotationHeadBinding expected) {
        return reconcileDecidedTarget(context, password, expected, TargetStep.CONFIRM_CREDENTIALS);
    }

    static boolean replayPreparedSettingsTargetCredentials(Context context, char[] password,
            RotationHeadBinding expected, java.util.function.BooleanSupplier ownerCurrent) {
        return reconcileDecidedTarget(context, password, expected, TargetStep.PROMOTE, ownerCurrent);
    }

    static boolean recordPreparedSettingsTargetVerification(Context context, char[] password,
            RotationHeadBinding expected, java.util.function.BooleanSupplier ownerCurrent) {
        return reconcileDecidedTarget(context, password, expected, TargetStep.VERIFY, ownerCurrent);
    }

    static boolean publishPreparedTargetCleanupPending(Context c,char[] p,RotationHeadBinding e,java.util.function.BooleanSupplier current){return reconcileDecidedTarget(c,p,e,TargetStep.FINALIZE,current);}
    static boolean retirePreparedTargetPrevious(Context c,char[] p,RotationHeadBinding e,java.util.function.BooleanSupplier current){return reconcileDecidedTarget(c,p,e,TargetStep.RETIRE_PREVIOUS,current);}
    static boolean confirmPreparedTargetInstalledCredentials(Context c,char[] p,RotationHeadBinding e,java.util.function.BooleanSupplier current){return reconcileDecidedTarget(c,p,e,TargetStep.CONFIRM_CREDENTIALS,current);}

    private enum TargetStep { PROMOTE, VERIFY, FINALIZE, RETIRE_PREVIOUS, CONFIRM_CREDENTIALS }

    private static boolean reconcileDecidedTarget(Context context, char[] password, RotationHeadBinding expected,
            TargetStep step) {
        return reconcileDecidedTarget(context, password, expected, step, () -> true);
    }

    private static boolean reconcileDecidedTarget(Context context, char[] password, RotationHeadBinding expected,
            TargetStep step, java.util.function.BooleanSupplier ownerCurrent) {
        try {
            requireIdentity(context);
            if (expected == null || !ownerCurrent.getAsBoolean()
                    || !KanataP7PreviousReplayDatabaseVerifier.writersFenced()) return false;
            File root = effectiveControlRoot(context);
            var keys = AndroidKeyStoreBackend.INSTANCE;
            try (var lock = acquireControlLock(root)) {
                var state = probe(context, root, keys, FaultInjector.NONE);
                var head = state.headRecord;
                if (head == null || state.installation == null || state.legacyInventory == null
                        || !state.legacyInventory.clean || state.legacyInventory.orphanOrConflict
                        || !(step == TargetStep.RETIRE_PREVIOUS || step == TargetStep.CONFIRM_CREDENTIALS
                                ? "BLOCKED_FINALIZED_CLEANUP_PENDING".equals(state.recoveryAction)
                                        && STATE_FINALIZED.equals(head.state)
                                : "BLOCKED_REPLAY_TARGET".equals(state.recoveryAction)
                                        && STATE_DECISION.equals(head.state))
                        || !DIR_TARGET.equals(head.decisionDirection)
                        || head.abortOnly || !head.ownerId.startsWith("native-")
                        || !ROTATION_TX_KIND.equals(head.kind) || !ROTATION_TX_SCOPE.equals(head.scope)
                        || !head.participants.equals(List.of("auth", "passwords", "kanata-sqlite"))
                        || head.targetGeneration == null || head.targetGeneration.absent
                        || !head.targetGeneration.generationId.equals(head.activeGenerationId)
                        || !head.ownerId.equals(head.payloadOwnerId) || head.epoch != head.payloadEpoch
                        || head.payloadId.isEmpty()) return false;
                expected.requireMatch(head);
                byte[] raw = readEncryptedPayload(context, root, head.payloadId, head.txnId, PREPARED_ROLE,
                        head.activeGenerationId, keys, FaultInjector.NONE);
                try {
                    if (raw.length > MAX_CANDIDATE_BYTES || !head.inputDigest.equals(sha256Hex(raw))) return false;
                    var body = new JSONObject(new String(raw, StandardCharsets.UTF_8));
                    String previous = body.optString("previousCredentialDigest", "");
                    var vault = readVaultCandidate(body);
                    if (vault == null || !digest(previous) || !digest(body.optString("gateRecordDigest", ""))
                            || !(body.opt("authVerifier") instanceof String auth)
                            || !KanataP7PersistedAuthProbe.verifyValue(auth, password)) return false;
                    var prefs = context.getSharedPreferences(
                            KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
                    String authKey = "my_master_password_verifier_v1";
                    String recordsKey = "my_password_vault_encrypted";
                    String categoriesKey = "my_password_vault_categories_encrypted";
                    java.util.function.BooleanSupplier exactTarget = () -> auth.equals(prefs.getString(authKey, null))
                            && (vault.recordsAbsent() ? !prefs.contains(recordsKey)
                                : vault.records().equals(prefs.getString(recordsKey, null)))
                            && (vault.categoriesAbsent() ? !prefs.contains(categoriesKey)
                                : vault.categories().equals(prefs.getString(categoriesKey, null)));
                    boolean alreadyApplied = exactTarget.getAsBoolean();
                    String actual = KanataP7PreviousCredentialBinding.capture(context, state.installation.installationId, head.txnId);
                    // Even a retry refuses legacy or foreign staging slots, not just conflicting active bytes.
                    if (actual == null || (!alreadyApplied && !previous.equals(actual))) return false;
                    verifyGenerationMaterialsOnDisk(root, head.targetGeneration);
                    KanataP7PreviousReplayDatabaseVerifier.verifyReadOnlyCopy(context, root, head.targetGeneration, password);
                    var reread = probe(context, root, keys, FaultInjector.NONE);
                    expected.requireMatch(reread.headRecord);
                    if (!KanataP7PreviousReplayDatabaseVerifier.writersFenced()
                            || !actual.equals(KanataP7PreviousCredentialBinding.capture(
                                    context, state.installation.installationId, head.txnId))) return false;
                    if (step != TargetStep.PROMOTE) {
                        // Receipt / finalize cannot repair partial state or publish credentials.
                        if (!alreadyApplied || !exactTarget.getAsBoolean()
                                || !KanataP7PersistedAuthProbe.verifyPersisted(context, password)
                                || !KanataP7PreviousVaultReplayProbe.decryptsExistingSlots(context, password)) return false;
                        java.util.function.BooleanSupplier current = () ->
                                ownerCurrent.getAsBoolean()
                                && KanataP7PreviousReplayDatabaseVerifier.writersFenced() && exactTarget.getAsBoolean()
                                && actual.equals(KanataP7PreviousCredentialBinding.capture(
                                        context, state.installation.installationId, head.txnId));
                        if (!current.getAsBoolean()) return false;
                        if (step == TargetStep.VERIFY) {
                            recordDecisionGenerationVerified(context, root, head, head.targetGeneration, keys);
                            assertDecisionGenerationVerified(context, root, head, keys);
                            return current.getAsBoolean();
                        }
                        if (step == TargetStep.RETIRE_PREVIOUS || step == TargetStep.CONFIRM_CREDENTIALS) {
                            return reconcileVerifiedTargetCleanup(context, root, head, expected, keys, current,
                                    step == TargetStep.CONFIRM_CREDENTIALS);
                        }
                        assertDecisionGenerationVerified(context, root, head, keys);
                        var guard = new FaultInjector() {
                            @Override public void beforeRename(String label) throws java.io.IOException {
                                if ("head".equals(label) && !current.getAsBoolean()) {
                                    throw new java.io.IOException("P7_PREPARED_TARGET_FINALIZE_NOT_CURRENT");
                                }
                            }
                        };
                        var pending = compareAndSetTransition(context, root, head.txnId, head.ownerId, head.epoch,
                                head.sequence, head.recordDigest, STATE_FINALIZED, DIR_TARGET, false,
                                head.preparedDigest, head.previousGeneration, head.targetGeneration,
                                head.activeGenerationId, "", "", "p7-prepared-target-verified",
                                null, null, null, false, 0L, keys, guard);
                        return CLEANUP_PENDING.equals(pending.cleanupStatus)
                                && pending.cleanupPendingParticipants.equals(head.participants)
                                && pending.cleanupCompletedParticipants.isEmpty() && current.getAsBoolean();
                    }
                    // All fixed credentials use the same Android preferences file: publish once as an atomic group.
                    if (!alreadyApplied) {
                        // Authenticated absent keys stay absent. Never synthesize empty
                        // ciphertexts, remove unexpected values, or repair a mixed partial write.
                        var editor = prefs.edit().putString(authKey, auth);
                        if (!vault.recordsAbsent()) editor.putString(recordsKey, vault.records());
                        if (!vault.categoriesAbsent()) editor.putString(categoriesKey, vault.categories());
                        if (!ownerCurrent.getAsBoolean()
                                || !KanataP7PreviousReplayDatabaseVerifier.writersFenced()
                                || (vault.recordsAbsent() && prefs.contains(recordsKey))
                                || (vault.categoriesAbsent() && prefs.contains(categoriesKey))
                                || !actual.equals(KanataP7PreviousCredentialBinding.capture(
                                        context, state.installation.installationId, head.txnId))
                                || !editor.commit()) return false;
                    }
                    return ownerCurrent.getAsBoolean() && exactTarget.getAsBoolean()
                            && KanataP7PersistedAuthProbe.verifyPersisted(context, password)
                            && KanataP7PreviousVaultReplayProbe.decryptsExistingSlots(context, password)
                            && KanataP7PreviousReplayDatabaseVerifier.writersFenced();
                } finally { Arrays.fill(raw, (byte) 0); }
            }
        } catch (Exception | LinkageError refused) {
            return false;
        }
    }

    private static boolean reconcileVerifiedTargetCleanup(Context context, File root, ControlRecord head,
            RotationHeadBinding expected, KeyBackend keys, java.util.function.BooleanSupplier current,
            boolean confirmCredentials) throws Exception {
        if (head.previousGeneration == null || head.previousGeneration.absent
                || head.previousGeneration.generationId.equals(head.activeGenerationId)
                || !(head.cleanupCompletedParticipants.isEmpty()
                        && head.cleanupPendingParticipants.equals(head.participants)
                    || head.cleanupCompletedParticipants.equals(List.of("kanata-sqlite"))
                        && head.cleanupPendingParticipants.equals(List.of("auth", "passwords")))
                || java.nio.file.Files.exists(targetRotationVerifierFile(root, "").toPath(),
                        java.nio.file.LinkOption.NOFOLLOW_LINKS)
                || java.nio.file.Files.exists(targetRotationVerifierFile(root, head.txnId).toPath(),
                        java.nio.file.LinkOption.NOFOLLOW_LINKS)) return false;
        assertP7FinalizedPreparedTargetGenerationVerified(context, root, expected, keys);
        if (!current.getAsBoolean()) return false;
        var guard = new FaultInjector() {
            @Override public void beforeRename(String label) throws java.io.IOException {
                if ("head".equals(label) && !current.getAsBoolean()) {
                    throw new java.io.IOException("P7_PREPARED_TARGET_CLEANUP_NOT_CURRENT");
                }
            }
        };
        if (confirmCredentials) {
            if (!head.cleanupCompletedParticipants.equals(List.of("kanata-sqlite"))
                    || !head.cleanupPendingParticipants.equals(List.of("auth", "passwords"))
                    || java.nio.file.Files.exists(generationDir(root, head.previousGeneration.generationId).toPath(),
                            java.nio.file.LinkOption.NOFOLLOW_LINKS)) return false;
            // The bound payload validates the already-installed Auth and Vault slots. This does not
            // purge immutable historical payloads or reopen writers inside this recovery process.
            var ready = confirmCleanupParticipants(context, root, expected, List.of("auth", "passwords"), keys, guard);
            return CLEANUP_COMPLETE.equals(ready.cleanupStatus)
                    && ready.cleanupCompletedParticipants.equals(head.participants)
                    && ready.cleanupPendingParticipants.isEmpty() && current.getAsBoolean();
        }
        var retired = cleanupNativeRotation(context, root, expected, null, keys, guard).record;
        verifyGenerationMaterialsOnDisk(root, retired.targetGeneration);
        return CLEANUP_PENDING.equals(retired.cleanupStatus)
                && retired.cleanupPendingParticipants.equals(List.of("auth", "passwords"))
                && retired.cleanupCompletedParticipants.equals(List.of("kanata-sqlite"))
                && !java.nio.file.Files.exists(generationDir(root, head.previousGeneration.generationId).toPath(),
                        java.nio.file.LinkOption.NOFOLLOW_LINKS)
                && current.getAsBoolean();
    }

    static boolean retireTerminalPreparedCredentialPayload(Context context, RotationHeadBinding expected,
            FaultInjector faults) {
        try {
            requireIdentity(context);
            return retireP7PreparedCredentialPayload(context, expected, faults);
        } catch (Exception | LinkageError refused) {
            return false;
        }
    }

    private static void verifySameDek(File root, GenerationRegistration previous, GenerationRegistration target,
            char[] previousPassword, char[] targetPassword) throws Exception {
        byte[] previousKek = null, targetKek = null, previousDek = null, targetDek = null;
        try {
            var old = KanataKeyEnvelope.readHeader(new android.util.AtomicFile(
                    generationEnvelopeFile(root, previous.generationId)));
            var next = KanataKeyEnvelope.readHeader(new android.util.AtomicFile(
                    generationEnvelopeFile(root, target.generationId)));
            if (old.getString("salt").equals(next.getString("salt"))) throw refused();
            previousKek = KanataP7NativeCredentialKdf.derive(previousPassword, old.getString("salt"));
            targetKek = KanataP7NativeCredentialKdf.derive(targetPassword, next.getString("salt"));
            previousDek = KanataKeyEnvelope.unwrap(previousKek, old);
            targetDek = KanataKeyEnvelope.unwrap(targetKek, next);
            if (!java.security.MessageDigest.isEqual(previousDek, targetDek)) throw refused();
        } finally {
            for (byte[] value : new byte[][]{previousKek, targetKek, previousDek, targetDek}) {
                if (value != null) Arrays.fill(value, (byte) 0);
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
                || !KanataP7NativeChatPlugin.nativeRotationIdentity(context)) {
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
