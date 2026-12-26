package com.yubin.formyself;

import android.content.Context;
import java.io.IOException;
import static com.yubin.formyself.KanataDurableTxControl.*;

/** Native synthetic P7 FINALIZED transition only. Both write gates stay shut for participant cleanup. */
final class KanataP7PreviousReplayFinalize {
    private KanataP7PreviousReplayFinalize() {}

    static boolean publishCleanupPending(Context context,char[] oldPassword,RotationHeadBinding expected){return publishCleanupPending(context,oldPassword,expected,()->true);}
    static boolean publishCleanupPending(Context context,char[] oldPassword,RotationHeadBinding expected,java.util.function.BooleanSupplier ownerCurrent){
        if (!ownerCurrent.getAsBoolean()||context == null || expected == null || oldPassword == null
                || !KanataP7PreviousReplayDatabaseVerifier.writersFenced()
                || !KanataP7NativeChatPlugin.nativeRotationIdentity(context)) return false;
        var root = effectiveControlRoot(context);
        if (!root.isDirectory()) return false;
        var keys = AndroidKeyStoreBackend.INSTANCE;
        try (var lock = acquireControlLock(root)) {
            var state = probe(context, root, keys, FaultInjector.NONE);
            if (!KanataP7PreviousReplayDatabaseVerifier.isBoundPreviousDecision(state)) return false;
            var head = state.headRecord;
            expected.requireMatch(head);
            assertDecisionGenerationVerified(context, root, head, keys);
            var auth = KanataP7PersistedAuthProbe.observeVerifiedSlot(context, oldPassword);
            if (auth == null || !KanataP7PreviousReplayDatabaseVerifier.bindingCurrent(context, state, auth)
                    || !KanataP7PreviousVaultReplayProbe.decryptsExistingSlots(context, oldPassword)
                    || !KanataP7PreviousReplayDatabaseVerifier.bindingCurrent(context, state, auth)) return false;
            var fence = new FaultInjector() {
                @Override public void beforeRename(String label) throws IOException {
                    if ("head".equals(label) && (!ownerCurrent.getAsBoolean()||!KanataP7PreviousReplayDatabaseVerifier.writersFenced()
                            || !KanataP7PreviousReplayDatabaseVerifier.bindingCurrent(context, state, auth))) {
                        throw new IOException("P7_PREVIOUS_FINALIZE_FENCE_CHANGED");
                    }
                }
            };
            var finalized = compareAndSetTransition(context, root, head.txnId, head.ownerId, head.epoch,
                    head.sequence, head.recordDigest, STATE_FINALIZED, DIR_PREVIOUS, true, head.preparedDigest,
                    head.previousGeneration, null, head.activeGenerationId, "", "", "p7-previous-verified",
                    null, null, null, false, 0L, keys, fence);
            return CLEANUP_PENDING.equals(finalized.cleanupStatus)
                    && finalized.cleanupPendingParticipants.equals(head.participants)
                    && finalized.cleanupCompletedParticipants.isEmpty()
                    && KanataP7PreviousReplayDatabaseVerifier.writersFenced();
        } catch (Exception | LinkageError refused) {
            return false;
        }
    }
}
