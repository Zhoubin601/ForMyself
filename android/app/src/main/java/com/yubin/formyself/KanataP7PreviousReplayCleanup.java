package com.yubin.formyself;

import android.content.Context;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.List;
import static com.yubin.formyself.KanataDurableTxControl.*;

/** Authenticated native portion of isolated P7 previous-only cleanup. Never reopens writers. */
final class KanataP7PreviousReplayCleanup {
    private KanataP7PreviousReplayCleanup() {}

    static boolean cleanNativePrevious(Context context, char[] oldPassword, RotationHeadBinding expected) {
        return reconcilePrevious(context,oldPassword,expected,false,()->true);
    }

    static boolean confirmRetainedCredentials(Context context, char[] oldPassword, RotationHeadBinding expected) {
        return reconcilePrevious(context,oldPassword,expected,true,()->true);
    }

    static boolean cleanNativePrevious(Context c,char[] p,RotationHeadBinding e,java.util.function.BooleanSupplier current){return reconcilePrevious(c,p,e,false,current);}
    static boolean confirmRetainedCredentials(Context c,char[] p,RotationHeadBinding e,java.util.function.BooleanSupplier current){return reconcilePrevious(c,p,e,true,current);}

    private static boolean reconcilePrevious(Context context, char[] oldPassword, RotationHeadBinding expected,
            boolean confirmCredentials,java.util.function.BooleanSupplier ownerCurrent) {
        if (!ownerCurrent.getAsBoolean()||context == null || expected == null || oldPassword == null
                || !KanataP7PreviousReplayDatabaseVerifier.writersFenced()
                || !KanataP7NativeChatPlugin.nativeRotationIdentity(context)) return false;
        var root = effectiveControlRoot(context);
        if (!root.isDirectory()) return false;
        var keys = AndroidKeyStoreBackend.INSTANCE;
        try (var lock = acquireControlLock(root)) {
            var state = probe(context, root, keys, FaultInjector.NONE);
            var head = state.headRecord;
            if (!state.initialized || !state.blocked || !"BLOCKED_FINALIZED_CLEANUP_PENDING".equals(state.recoveryAction)
                    || state.installation == null || state.legacyInventory == null || !state.legacyInventory.clean
                    || state.legacyInventory.orphanOrConflict || head == null || !STATE_FINALIZED.equals(head.state)
                    || !DIR_PREVIOUS.equals(head.decisionDirection) || !ROTATION_TX_KIND.equals(head.kind)
                    || !ROTATION_TX_SCOPE.equals(head.scope) || !head.abortOnly || !head.payloadId.isEmpty()
                    || !head.ownerId.startsWith("native-") || !head.inputDigest.matches("[a-f0-9]{64}")
                    || head.targetGeneration != null || head.previousGeneration == null || head.previousGeneration.absent
                    || !head.previousGeneration.generationId.equals(head.activeGenerationId)
                    || !head.participants.equals(List.of("auth", "passwords", "kanata-sqlite"))
                    || !head.cleanupPendingParticipants.containsAll(List.of("auth", "passwords"))
                    || Files.exists(targetRotationVerifierFile(root, "").toPath(), LinkOption.NOFOLLOW_LINKS)) return false;
            expected.requireMatch(head);
            assertP7FinalizedPreviousGenerationVerified(context, root, expected, keys);
            verifyGenerationMaterialsOnDisk(root, head.previousGeneration);
            var auth = KanataP7PersistedAuthProbe.observeVerifiedSlot(context, oldPassword);
            if (auth == null || !KanataP7PreviousReplayDatabaseVerifier.bindingCurrent(context, state, auth)
                    || !KanataP7PreviousVaultReplayProbe.decryptsExistingSlots(context, oldPassword)
                    || !KanataP7PreviousReplayDatabaseVerifier.bindingCurrent(context, state, auth)
                    || !KanataP7PreviousReplayDatabaseVerifier.writersFenced()) return false;
            var guard = new FaultInjector() {
                @Override public void beforeRename(String label) throws IOException {
                    if ("head".equals(label) && (!ownerCurrent.getAsBoolean()||!KanataP7PreviousReplayDatabaseVerifier.writersFenced()
                            || !KanataP7PreviousReplayDatabaseVerifier.bindingCurrent(context, state, auth))) {
                        throw new IOException("P7_PREVIOUS_CLEANUP_FENCE_CHANGED");
                    }
                }
            };
            if (confirmCredentials) {
                if (!head.cleanupCompletedParticipants.equals(List.of("kanata-sqlite"))
                        || !head.cleanupPendingParticipants.equals(List.of("auth", "passwords"))) return false;
                // Abort-only has no target: the authenticated old slots are already selected.
                // Actual verification above checks the persisted account and both vault slots,
                // including absent target/rotation markers; no store rewrites are appropriate.
                var ready = confirmCleanupParticipants(context, root, expected, List.of("auth", "passwords"), keys, guard);
                return CLEANUP_COMPLETE.equals(ready.cleanupStatus) && ready.cleanupPendingParticipants.isEmpty()
                        && ready.cleanupCompletedParticipants.equals(head.participants)
                        && KanataP7PreviousReplayDatabaseVerifier.writersFenced();
            }
            var cleaned = cleanupNativeRotation(context, root, expected, null, keys, guard).record;
            return CLEANUP_PENDING.equals(cleaned.cleanupStatus)
                    && cleaned.cleanupPendingParticipants.equals(List.of("auth", "passwords"))
                    && cleaned.cleanupCompletedParticipants.equals(List.of("kanata-sqlite"))
                    && KanataP7PreviousReplayDatabaseVerifier.writersFenced();
        } catch (Exception | LinkageError refused) {
            return false;
        }
    }
}
