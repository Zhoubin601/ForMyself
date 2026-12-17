package com.yubin.formyself;

import static com.yubin.formyself.KanataDurableTxControl.*;

/**
 * Read-only classification for a future P7 native restore entry. This class does not issue a
 * capability, change HEAD, expose a bridge method, or authorize ordinary writes. Callers must
 * separately authenticate the account, bind the current lease, verify the selected database and
 * retain the durable write fence. Never construct an observation from a JavaScript result.
 */
final class KanataP7RestoreRecoveryPlan {
    static final String KIND = "kanata-p7-portable-restore";
    static final String SCOPE = "p7-portable-restore-v1";

    enum Phase {
        REFUSE,
        PREPARED_NO_TARGET_DECISION,
        VERIFY_DECIDED_PREVIOUS,
        VERIFY_DECIDED_TARGET,
        RECHECK_FINALIZED_PREVIOUS,
        RECHECK_FINALIZED_TARGET
    }

    private KanataP7RestoreRecoveryPlan() {}

    static Phase classify(AuthoritativeState observed, String expectedInstallation, String expectedTxn,
                          String expectedOwner, long expectedEpoch, String expectedHead) {
        if (observed == null || !observed.initialized || observed.installation == null
                || observed.headRecord == null || observed.legacyInventory == null
                || !observed.legacyInventory.clean || observed.legacyInventory.orphanOrConflict) {
            return Phase.REFUSE;
        }
        ControlRecord h = observed.headRecord;
        if (!nonempty(expectedInstallation) || !expectedInstallation.equals(observed.installation.installationId)
                || !expectedInstallation.equals(h.installationId)
                || !nonempty(expectedTxn) || !expectedTxn.equals(h.txnId)
                || !nonempty(expectedOwner) || !expectedOwner.equals(h.ownerId)
                || expectedEpoch < 0 || expectedEpoch != h.epoch
                || !digest(expectedHead) || !expectedHead.equals(h.recordDigest)
                || !KIND.equals(h.kind) || !SCOPE.equals(h.scope)
                || !java.util.List.of("kanata-sqlite").equals(h.participants)
                || !digest(h.preparedDigest) || !digest(h.inputDigest)
                || !CLEANUP_NONE.equals(h.cleanupStatus) || h.cleanupPendingParticipants == null
                || !h.cleanupPendingParticipants.isEmpty()
                || !validGeneration(h.previousGeneration) || !validGeneration(h.targetGeneration)
                || h.previousGeneration.generationId.equals(h.targetGeneration.generationId)
                || !h.inputDigest.equals(h.targetGeneration.dbSha256Hex)) {
            return Phase.REFUSE;
        }

        if (STATE_PREPARED.equals(h.state)) {
            return observed.blocked && "BLOCKED_ROLLBACK_PREPARED".equals(observed.recoveryAction)
                    && DIR_NONE.equals(h.decisionDirection) && h.previousGeneration.generationId.equals(h.activeGenerationId)
                    ? Phase.PREPARED_NO_TARGET_DECISION : Phase.REFUSE;
        }
        boolean target = DIR_TARGET.equals(h.decisionDirection);
        boolean previous = DIR_PREVIOUS.equals(h.decisionDirection);
        if (!previous && !target || (target && h.abortOnly)) return Phase.REFUSE;
        var selected = target ? h.targetGeneration : h.previousGeneration;
        if (!selected.generationId.equals(h.activeGenerationId)) return Phase.REFUSE;
        if (STATE_DECISION.equals(h.state)) {
            String action = target ? "BLOCKED_REPLAY_TARGET" : "BLOCKED_REPLAY_PREVIOUS";
            if (!observed.blocked || !action.equals(observed.recoveryAction)) return Phase.REFUSE;
            return target ? Phase.VERIFY_DECIDED_TARGET : Phase.VERIFY_DECIDED_PREVIOUS;
        }
        if (STATE_FINALIZED.equals(h.state) && !observed.blocked && "READY".equals(observed.recoveryAction)) {
            return target ? Phase.RECHECK_FINALIZED_TARGET : Phase.RECHECK_FINALIZED_PREVIOUS;
        }
        return Phase.REFUSE;
    }

    private static boolean validGeneration(GenerationRegistration gen) {
        return gen != null && !gen.absent && nonempty(gen.generationId)
                && digest(gen.dbSha256Hex) && digest(gen.envelopeSha256Hex);
    }

    private static boolean nonempty(String value) { return value != null && !value.isBlank(); }
    private static boolean digest(String value) { return value != null && value.matches("[a-f0-9]{64}"); }
}
