package com.yubin.formyself;

import android.content.Context;
import android.os.SystemClock;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.yubin.formyself.KanataDurableTxControl.*;

/**
 * Native decision and completion for the detached P7 restore diagnostic only. No bridge,
 * production profile, ordinary installation, or QA-to-product authority transfer.
 */
final class KanataP7RestoreDecisionCoordinator {
    private static final long CONFIRMATION_MS = 30_000L;
    private static final KeyBackend KEYS = AndroidKeyStoreBackend.INSTANCE;
    private static final FaultInjector FAULTS = FaultInjector.NONE;

    enum Direction {
        PREVIOUS(DIR_PREVIOUS), TARGET(DIR_TARGET);
        final String value;
        Direction(String value) { this.value = value; }
    }

    // In-memory, opaque, native-only. Consumed even if later verification refuses.
    static final class Confirmation {
        private final Path root;
        private final File requestedRoot;
        private final KanataP7RestorePrepareCoordinator.PreparedReceipt prepared;
        private final Direction direction;
        private final long offeredAt;
        private final KanataP7BoundedDocumentInput.OwnerGuard owner;
        private final AtomicBoolean consumed = new AtomicBoolean();

        private Confirmation(Path root, File requestedRoot, KanataP7RestorePrepareCoordinator.PreparedReceipt prepared,
                Direction direction, KanataP7BoundedDocumentInput.OwnerGuard owner) {
            this.root = root;
            this.requestedRoot = requestedRoot;
            this.prepared = prepared;
            this.direction = direction;
            this.owner = owner;
            this.offeredAt = SystemClock.elapsedRealtime();
        }

        private void assertCurrent() throws IOException {
            owner.assertCurrent();
            long elapsed = SystemClock.elapsedRealtime();
            if (elapsed < offeredAt || elapsed - offeredAt > CONFIRMATION_MS) throw refused();
        }
    }

    private KanataP7RestoreDecisionCoordinator() {}

    static Confirmation offerIsolatedQa(Context context, File requestedRoot,
            KanataP7RestorePrepareCoordinator.PreparedReceipt prepared, Direction direction,
            KanataP7BoundedDocumentInput.OwnerGuard liveOwner) throws Exception {
        Objects.requireNonNull(liveOwner).assertCurrent();
        if (prepared == null || direction == null) throw refused();
        var root = KanataP7RestorePrepareCoordinator.requireDetachedQaRoot(context, requestedRoot);
        var state = readDetached(context, root);
        requirePrepared(state, prepared);
        if (direction == Direction.TARGET && state.headRecord.abortOnly) throw refused();
        liveOwner.assertCurrent();
        return new Confirmation(root, requestedRoot, prepared, direction, liveOwner);
    }

    static ControlRecord confirmIsolatedQa(Context context, Confirmation offer) throws Exception {
        if (offer == null || !offer.consumed.compareAndSet(false, true)) throw refused();
        offer.assertCurrent();
        if (!offer.root.equals(KanataP7RestorePrepareCoordinator.requireDetachedQaRoot(
                context, offer.requestedRoot))) throw refused();
        return decide(context, offer.requestedRoot, offer.root, offer.prepared, offer.direction, offer::assertCurrent);
    }

    /**
     * Process death loses confirmation. A matching on-disk PREPARED can only recover
     * the previous generation through this API; callers cannot request target replay.
     */
    static ControlRecord recoverUnconfirmedIsolatedQa(Context context, File requestedRoot,
            KanataP7RestorePrepareCoordinator.PreparedReceipt checkpoint,
            KanataP7BoundedDocumentInput.OwnerGuard liveOwner) throws Exception {
        Objects.requireNonNull(liveOwner).assertCurrent();
        var root = KanataP7RestorePrepareCoordinator.requireDetachedQaRoot(context, requestedRoot);
        return decide(context, requestedRoot, root, checkpoint, Direction.PREVIOUS, liveOwner);
    }

    /**
     * Reopening the selected database and recording its authenticated verification are
     * separate native prerequisites; this method never manufactures that receipt.
     */
    static ControlRecord finalizeVerifiedIsolatedQa(Context context, File requestedRoot,
            RotationHeadBinding expectedDecision, KanataP7BoundedDocumentInput.OwnerGuard liveOwner) throws Exception {
        Objects.requireNonNull(liveOwner).assertCurrent();
        var path = KanataP7RestorePrepareCoordinator.requireDetachedQaRoot(context, requestedRoot);
        File root = path.toFile();
        var before = readDetached(context, path);
        var head = before.headRecord;
        Objects.requireNonNull(expectedDecision).requireMatch(head);
        boolean target = DIR_TARGET.equals(head.decisionDirection);
        var expected = target ? KanataP7RestoreRecoveryPlan.Phase.VERIFY_DECIDED_TARGET
                : KanataP7RestoreRecoveryPlan.Phase.VERIFY_DECIDED_PREVIOUS;
        if (phase(before, head) != expected) throw refused();

        verifyChosen(path, target ? head.targetGeneration : head.previousGeneration);
        assertDecisionGenerationVerified(context, root, head, KEYS);
        liveOwner.assertCurrent();
        var finalized = transition(context, requestedRoot, path, head, STATE_FINALIZED, head.decisionDirection, liveOwner);
        var reopened = readDetached(context, path);
        if (phase(reopened, finalized) != (target ? KanataP7RestoreRecoveryPlan.Phase.RECHECK_FINALIZED_TARGET
                : KanataP7RestoreRecoveryPlan.Phase.RECHECK_FINALIZED_PREVIOUS)) throw refused();
        return finalized;
    }

    private static ControlRecord decide(Context context, File requestedRoot, Path path,
            KanataP7RestorePrepareCoordinator.PreparedReceipt prepared, Direction direction,
            KanataP7BoundedDocumentInput.OwnerGuard liveOwner) throws Exception {
        liveOwner.assertCurrent();
        var state = readDetached(context, path);
        requirePrepared(state, prepared);
        var head = state.headRecord;
        boolean target = direction == Direction.TARGET;
        if (target && head.abortOnly) throw refused();
        verifyChosen(path, target ? head.targetGeneration : head.previousGeneration);
        liveOwner.assertCurrent();
        var decided = transition(context, requestedRoot, path, head, STATE_DECISION, direction.value, liveOwner);
        var reopened = readDetached(context, path);
        if (phase(reopened, decided) != (target ? KanataP7RestoreRecoveryPlan.Phase.VERIFY_DECIDED_TARGET
                : KanataP7RestoreRecoveryPlan.Phase.VERIFY_DECIDED_PREVIOUS)) throw refused();
        return decided;
    }

    private static ControlRecord transition(Context context, File requestedRoot, Path path, ControlRecord current,
            String next, String direction, KanataP7BoundedDocumentInput.OwnerGuard liveOwner) throws Exception {
        var publication = new FaultInjector() {
            @Override public void beforeRename(String label) throws IOException {
                if (!"head".equals(label)) return;
                liveOwner.assertCurrent();
                if (!path.equals(KanataP7RestorePrepareCoordinator.requireDetachedQaRoot(context, requestedRoot))) {
                    throw refused();
                }
            }
        };
        return compareAndSetTransition(context, path.toFile(), current.txnId, current.ownerId, current.epoch,
                current.sequence, current.recordDigest, next, direction, current.abortOnly, current.preparedDigest,
                null, null, current.activeGenerationId, null, null, null, null, null, null,
                false, 0L, KEYS, publication);
    }

    private static AuthoritativeState readDetached(Context context, Path path) throws Exception {
        var state = probe(context, path.toFile(), KEYS, FAULTS);
        String suffix = path.getFileName().toString().substring("p7-isolated-switch-".length());
        if (!state.initialized || state.installation == null || state.headRecord == null
                || !context.getPackageName().equals(state.installation.packageName)
                || !("p7-qa-restore-hmac-" + suffix).equals(state.installation.hmacKeyAlias)
                || !("p7-qa-restore-aead-" + suffix).equals(state.installation.aeadKeyAlias)
                || !"p7-restore-instrumentation".equals(state.headRecord.ownerId)
                || state.headRecord.previousGeneration == null || state.headRecord.targetGeneration == null
                || !("gen-old-" + suffix).equals(state.headRecord.previousGeneration.generationId)
                || !("gen-backup-" + suffix).equals(state.headRecord.targetGeneration.generationId)) throw refused();
        return state;
    }

    private static void requirePrepared(AuthoritativeState state,
            KanataP7RestorePrepareCoordinator.PreparedReceipt prepared) throws IOException {
        if (prepared == null || KanataP7RestoreRecoveryPlan.classify(state, prepared.installationId(), prepared.txnId(),
                prepared.ownerId(), prepared.epoch(), prepared.headDigest())
                != KanataP7RestoreRecoveryPlan.Phase.PREPARED_NO_TARGET_DECISION) throw refused();
    }

    private static KanataP7RestoreRecoveryPlan.Phase phase(AuthoritativeState state, ControlRecord bound) {
        return KanataP7RestoreRecoveryPlan.classify(state, bound.installationId, bound.txnId, bound.ownerId,
                bound.epoch, bound.recordDigest);
    }

    private static void verifyChosen(Path path, GenerationRegistration chosen) throws Exception {
        KanataP7RestorePrepareCoordinator.assertPrivateGeneration(path, chosen);
        verifyGenerationMaterialsOnDisk(path.toFile(), chosen);
    }

    private static IOException refused() { return new IOException("P7_RESTORE_DECISION_REFUSED"); }
}
