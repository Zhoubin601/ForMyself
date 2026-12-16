package com.yubin.formyself;

import android.content.Context;
import android.util.AtomicFile;
import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;
import static com.yubin.formyself.KanataDurableTxControl.*;

/** Isolated native-only previous-generation decision. Never reopens ordinary writes. */
final class KanataP7NativeAbortGate {
    private KanataP7NativeAbortGate() {}

    static boolean decidePrevious(Context context, char[] password, BooleanSupplier hostCurrent) {
        if (context == null || password == null || !KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(
                BuildConfig.DEBUG, BuildConfig.KANATA_P7_SYNTHETIC, BuildConfig.KANATA_M2_SYNTHETIC,
                context.getPackageName())) return false;
        byte[] kek = null, dek = null;
        try {
            if (!hostCurrent.getAsBoolean()) return false;
            var auth = KanataP7PersistedAuthProbe.observeVerifiedSlot(context, password);
            if (auth == null) return false;
            var root = effectiveControlRoot(context);
            if (!root.isDirectory()) return false;
            var keys = AndroidKeyStoreBackend.INSTANCE;
            try (var lock = acquireControlLock(root)) {
                var state = probe(context, root, keys, FaultInjector.NONE);
                var head = state.headRecord;
                if (head != null && STATE_PREPARED.equals(head.state) && !head.abortOnly) {
                    return KanataP7UnpublishedRotationSummary.decidePreparedPrevious(
                            context, root, state, password, auth, hostCurrent, keys);
                }
                if (!hostCurrent.getAsBoolean() || !auth.stillCurrent() || !state.initialized || !state.blocked
                        || head == null || state.legacyInventory == null || !state.legacyInventory.clean
                        || state.legacyInventory.orphanOrConflict || !ROTATION_TX_KIND.equals(head.kind)
                        || !ROTATION_TX_SCOPE.equals(head.scope) || !head.ownerId.startsWith("native-")
                        || !head.participants.equals(List.of("auth", "passwords", "kanata-sqlite"))
                        || !head.payloadId.isEmpty()
                        || !DIR_NONE.equals(head.decisionDirection) || head.targetGeneration != null
                        || head.previousGeneration == null || head.previousGeneration.absent
                        || !head.previousGeneration.generationId.equals(head.activeGenerationId)) return false;
                boolean gate = STATE_GATE.equals(head.state) && !head.abortOnly
                        && "BLOCKED_ABORT_GATE".equals(state.recoveryAction);
                boolean preparedAbort = STATE_PREPARED.equals(head.state) && head.abortOnly
                        && "BLOCKED_ROLLBACK_PREPARED".equals(state.recoveryAction);
                if (!gate && !preparedAbort) return false;
                // Already-persisted legacy heads can still choose previous, but have no
                // authenticated old-credential binding and are not eligible for future finalization.
                String installationId = state.installation.installationId;
                BooleanSupplier credentialsCurrent = () -> head.inputDigest.isEmpty()
                        || head.inputDigest.equals(KanataP7PreviousCredentialBinding.capture(
                                context, installationId, head.txnId));
                if (!credentialsCurrent.getAsBoolean()) return false;
                File envelope = generationEnvelopeFile(root, head.activeGenerationId);
                if (!envelope.isFile() || new File(envelope.getPath() + ".bak").exists()
                        || new File(envelope.getPath() + ".new").exists()) return false;
                verifyGenerationMaterialsOnDisk(root, head.previousGeneration);
                var header = KanataKeyEnvelope.readHeader(new AtomicFile(envelope));
                kek = KanataP7NativeCredentialKdf.derive(password, header.getString("salt"));
                dek = KanataKeyEnvelope.unwrap(kek, header);
                if (dek.length != 32 || !hostCurrent.getAsBoolean() || !auth.stillCurrent()) return false;
                var guard = new FaultInjector() {
                    @Override public void beforeRename(String label) throws IOException {
                        if ("head".equals(label) && (!hostCurrent.getAsBoolean()
                                || !auth.stillCurrent() || !credentialsCurrent.getAsBoolean())) {
                            throw new IOException("P7_ABORT_OWNER_NOT_CURRENT");
                        }
                    }
                };
                var prepared = gate ? compareAndSetTransition(context, root, head.txnId, head.ownerId,
                        head.epoch, head.sequence, head.recordDigest, STATE_PREPARED, DIR_NONE,
                        true, "", head.previousGeneration, null, head.activeGenerationId,
                        "", "", "", null, null, null, false, 0L, keys, guard) : head;
                if (!hostCurrent.getAsBoolean() || !auth.stillCurrent()) return false;
                var decided = compareAndSetTransition(context, root, prepared.txnId, prepared.ownerId,
                        prepared.epoch, prepared.sequence, prepared.recordDigest, STATE_DECISION, DIR_PREVIOUS,
                        true, prepared.preparedDigest, prepared.previousGeneration, null, prepared.activeGenerationId,
                        "", "", "", null, null, null, false, 0L, keys, guard);
                return STATE_DECISION.equals(decided.state) && DIR_PREVIOUS.equals(decided.decisionDirection);
            }
        } catch (Exception | LinkageError refused) {
            return false;
        } finally {
            if (kek != null) Arrays.fill(kek, (byte) 0);
            if (dek != null) Arrays.fill(dek, (byte) 0);
        }
    }
}
