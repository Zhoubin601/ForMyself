package com.yubin.formyself;

import android.os.Looper;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import static com.yubin.formyself.KanataDurableTxControl.*;

/**
 * Exact isolated Android path. Called by the trusted Settings credential UI
 * on its own background executor, never the SQLite executor or a JS bridge.
 * Stops at the authenticated TARGET replay receipt with both writers fenced.
 */
final class KanataP7NativeSettingsRotationRunner {
    enum Outcome { TARGET_REPLAY_VERIFIED_FENCED, RECOVERY_PENDING, UNCONFIRMED }

    private KanataP7NativeSettingsRotationRunner() {}

    static Outcome run(MainActivity host, KanataSqlitePlugin worker, char[] currentPassword,
            char[] replacementPassword, BooleanSupplier consentCurrent) {
        if (host == null || worker == null || consentCurrent == null
                || Looper.myLooper() == Looper.getMainLooper()
                || !bounded(currentPassword) || !bounded(replacementPassword)
                || Arrays.equals(currentPassword, replacementPassword)) return Outcome.UNCONFIRMED;

        // The trusted UI lends the arrays only for this synchronous call.
        var running = new AtomicBoolean(true);
        var window = worker.pinP7SettingsRotationHost(host);
        BooleanSupplier current = () -> running.get() && window.getAsBoolean() && consentCurrent.getAsBoolean();
        RotationHeadBinding gate = null;
        byte[] key = null;
        try {
            if (!current.getAsBoolean()) return Outcome.UNCONFIRMED;
            var offer = worker.beginP7HostReauthentication(host).get(5, TimeUnit.SECONDS);
            if (offer == null || !current.getAsBoolean()) return Outcome.UNCONFIRMED;
            var context = host.getApplicationContext();
            var auth = KanataP7PersistedAuthProbe.observeVerifiedSlot(context, currentPassword);
            if (auth == null || !auth.stillCurrent()) return Outcome.UNCONFIRMED;
            key = KanataP7NativeCredentialKdf.derive(currentPassword, offer.salt());
            if (!current.getAsBoolean()) return Outcome.UNCONFIRMED;
            var checkpoint = worker.beginP7SyntheticRotationGateCheckpoint(host, offer, key, auth, current)
                    .get(90, TimeUnit.SECONDS);
            if (checkpoint == null) return Outcome.UNCONFIRMED; // Do not infer no mutation.
            gate = checkpoint.binding();

            var root = effectiveControlRoot(context);
            var keys = AndroidKeyStoreBackend.INSTANCE;
            checkpoint.requireStillPublished(probe(context, root, keys, FaultInjector.NONE));
            if (!current.getAsBoolean()) return observedRecovery(host, gate);
            var candidate = KanataP7SettingsRotationPrepare.sealFromCurrentCredentialSlots(
                    context, gate, currentPassword, replacementPassword, current);
            var prepared = KanataP7SettingsRotationPrepare.prepareSealedCandidate(
                    context, gate, currentPassword, replacementPassword, candidate, current);
            if (!current.getAsBoolean()
                    || !KanataP7UnpublishedRotationSummary.decidePreparedTarget(context,
                            new RotationHeadBinding(prepared), currentPassword, replacementPassword, current)) {
                return observedRecovery(host, gate);
            }

            var decided = probe(context, root, keys, FaultInjector.NONE);
            if (!matchesTargetDecision(gate, prepared, decided)) return observedRecovery(host, gate);
            var expected = new RotationHeadBinding(decided.headRecord);
            if (!KanataP7UnpublishedRotationSummary.replayPreparedSettingsTargetCredentials(
                    context, replacementPassword, expected, current)
                    || !KanataP7UnpublishedRotationSummary.recordPreparedSettingsTargetVerification(
                            context, replacementPassword, expected, current)) {
                return observedRecovery(host, gate);
            }
            var readback = probe(context, root, keys, FaultInjector.NONE);
            if (!matchesTargetDecision(gate, prepared, readback) || !current.getAsBoolean()
                    || !KanataP7PersistedAuthProbe.verifyPersisted(context, replacementPassword)
                    || KanataP7PersistedAuthProbe.verifyPersisted(context, currentPassword)) {
                return observedRecovery(host, gate);
            }
            expected.requireMatch(readback.headRecord);
            assertDecisionGenerationVerified(context, root, readback.headRecord, keys);
            return current.getAsBoolean() && KanataP7PreviousReplayDatabaseVerifier.writersFenced()
                    ? Outcome.TARGET_REPLAY_VERIFIED_FENCED : observedRecovery(host, gate);
        } catch (InterruptedException interrupted) {
            running.set(false);
            Thread.currentThread().interrupt();
            return observedRecovery(host, gate);
        } catch (Exception | LinkageError unavailable) {
            running.set(false);
            return observedRecovery(host, gate);
        } finally {
            running.set(false);
            if (key != null) Arrays.fill(key, (byte) 0);
        }
    }

    private static boolean matchesTargetDecision(RotationHeadBinding gate, ControlRecord prepared,
            AuthoritativeState observed) {
        if (observed == null || !observed.initialized || !observed.blocked
                || !"BLOCKED_REPLAY_TARGET".equals(observed.recoveryAction) || observed.headRecord == null
                || observed.legacyInventory == null || !observed.legacyInventory.clean
                || !KanataP7PreviousReplayDatabaseVerifier.writersFenced()) return false;
        var record = observed.headRecord;
        return sameRotation(gate, record) && STATE_DECISION.equals(record.state)
                && DIR_TARGET.equals(record.decisionDirection)
                && prepared.installationId.equals(record.installationId)
                && prepared.sequence + 1L == record.sequence
                && prepared.preparedDigest.equals(record.preparedDigest)
                && prepared.inputDigest.equals(record.inputDigest)
                && record.targetGeneration != null && prepared.targetGeneration != null
                && prepared.targetGeneration.generationId.equals(record.targetGeneration.generationId)
                && record.targetGeneration.generationId.equals(record.activeGenerationId);
    }

    private static boolean sameRotation(RotationHeadBinding gate, ControlRecord record) {
        return gate.txnId.equals(record.txnId) && gate.ownerId.equals(record.ownerId)
                && gate.epoch == record.epoch && ROTATION_TX_KIND.equals(record.kind)
                && ROTATION_TX_SCOPE.equals(record.scope);
    }

    /** Report recovery only if the same durable transaction can still be positively observed. */
    private static Outcome observedRecovery(MainActivity host, RotationHeadBinding gate) {
        if (gate == null) return Outcome.UNCONFIRMED;
        try {
            var context = host.getApplicationContext();
            var state = probe(context, effectiveControlRoot(context), AndroidKeyStoreBackend.INSTANCE, FaultInjector.NONE);
            if (state.initialized && state.blocked && state.headRecord != null && sameRotation(gate, state.headRecord)) {
                return Outcome.RECOVERY_PENDING;
            }
        } catch (Exception | LinkageError unavailable) { /* no positively observed recovery */ }
        return Outcome.UNCONFIRMED;
    }

    private static boolean bounded(char[] secret) { return secret != null && secret.length >= 4 && secret.length <= 1024; }
}
