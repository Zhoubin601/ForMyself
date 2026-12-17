package com.yubin.formyself;

import android.content.Context;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static com.yubin.formyself.KanataDurableTxControl.*;

/**
 * Native restore preparation for the detached P7 synthetic workspace. No bridge registration,
 * active-installation authority, target decision, ordinary write admission, or release profile.
 */
final class KanataP7RestorePrepareCoordinator {
    private static final String PREFIX = "p7-isolated-switch-";
    private static final String OWNER = "p7-restore-instrumentation";
    private static final FaultInjector FAULTS = FaultInjector.NONE;

    private KanataP7RestorePrepareCoordinator() {}

    /** Durable receipt only after authenticated PREPARED readback; never a confirmation permit. */
    record PreparedReceipt(String installationId, String txnId, String ownerId, long epoch, String headDigest) {}

    static PreparedReceipt prepareIsolatedQa(Context context, File requestedRoot, RotationHeadBinding expectedHead,
            GenerationRegistration target, KanataP7RestoreStageReview.VerifiedArtifact verified,
            KanataP7BoundedDocumentInput.OwnerGuard liveOwner) throws Exception {
        Objects.requireNonNull(liveOwner).assertCurrent();
        Path rootPath = requireDetachedQaRoot(context, requestedRoot);
        String suffix = rootPath.getFileName().toString().substring(PREFIX.length());
        File root = rootPath.toFile();
        var keys = AndroidKeyStoreBackend.INSTANCE;
        var before = probe(context, root, keys, FAULTS);
        if (!before.initialized || before.blocked || !"READY".equals(before.recoveryAction)
                || before.installation == null || before.headRecord == null
                || before.legacyInventory == null || !before.legacyInventory.clean
                || before.legacyInventory.orphanOrConflict
                || !context.getPackageName().equals(before.installation.packageName)
                || !("p7-qa-restore-hmac-" + suffix).equals(before.installation.hmacKeyAlias)
                || !("p7-qa-restore-aead-" + suffix).equals(before.installation.aeadKeyAlias)) {
            throw refused();
        }
        var initial = before.headRecord;
        Objects.requireNonNull(expectedHead).requireMatch(initial);
        var previous = initial.previousGeneration;
        if (!STATE_FINALIZED.equals(initial.state) || !"genesis".equals(initial.kind) || initial.sequence != 0
                || !before.installation.installationId.equals(initial.installationId)
                || previous == null || previous.absent || !("gen-old-" + suffix).equals(previous.generationId)
                || !previous.generationId.equals(initial.activeGenerationId) || target == null || target.absent
                || !("gen-backup-" + suffix).equals(target.generationId)
                || verified == null || verified.bytes() <= 0
                || !target.dbSha256Hex.equals(verified.sha256())) {
            throw refused();
        }
        assertPrivateGeneration(rootPath, previous);
        assertPrivateGeneration(rootPath, target);
        verifyGenerationMaterialsOnDisk(root, previous);
        verifyGenerationMaterialsOnDisk(root, target);
        if (Files.size(generationDbFile(root, target.generationId).toPath()) != verified.bytes()) throw refused();
        liveOwner.assertCurrent();

        var publicationGuard = new FaultInjector() {
            @Override public void beforeRename(String label) throws IOException {
                if (!"head".equals(label)) return;
                liveOwner.assertCurrent();
                if (!rootPath.equals(requireDetachedQaRoot(context, requestedRoot))) throw refused();
            }
        };

        // A GATE can survive an interrupted caller. It fences only the detached root, and selects no target.
        var gate = compareAndSetTransition(context, root, "p7-isolated-restore-" + UUID.randomUUID(), OWNER,
                initial.epoch, initial.sequence, initial.recordDigest, STATE_GATE, DIR_NONE, false,
                initial.preparedDigest, previous, null, initial.activeGenerationId, target.dbSha256Hex, null, null,
                KanataP7RestoreRecoveryPlan.KIND, KanataP7RestoreRecoveryPlan.SCOPE, List.of("kanata-sqlite"),
                false, 0L, keys, publicationGuard);
        // Lost consent after GATE must not implicitly select or publish the target.
        liveOwner.assertCurrent();
        var prepared = compareAndSetTransition(context, root, gate.txnId, gate.ownerId, gate.epoch,
                gate.sequence, gate.recordDigest, STATE_PREPARED, DIR_NONE, false, gate.preparedDigest,
                previous, target, initial.activeGenerationId, target.dbSha256Hex, null, null,
                null, null, null, false, 0L, keys, publicationGuard);
        var readback = probe(context, root, keys, FAULTS);
        if (KanataP7RestoreRecoveryPlan.classify(readback, prepared.installationId, prepared.txnId,
                prepared.ownerId, prepared.epoch, prepared.recordDigest)
                != KanataP7RestoreRecoveryPlan.Phase.PREPARED_NO_TARGET_DECISION
                || !previous.generationId.equals(readback.headRecord.activeGenerationId)) throw refused();
        liveOwner.assertCurrent();
        return new PreparedReceipt(prepared.installationId, prepared.txnId, prepared.ownerId,
                prepared.epoch, prepared.recordDigest);
    }

    private static Path requireDetachedQaRoot(Context context, File requestedRoot) throws IOException {
        if (context == null || requestedRoot == null || !KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(
                BuildConfig.DEBUG, BuildConfig.KANATA_P7_SYNTHETIC, BuildConfig.KANATA_M2_SYNTHETIC,
                context.getPackageName())) throw refused();
        Path reportedCache = context.getCacheDir().toPath().toAbsolutePath().normalize();
        Path canonicalCache = reportedCache.toRealPath();
        Path asked = requestedRoot.toPath().toAbsolutePath().normalize();
        Path relative;
        if (asked.startsWith(canonicalCache)) relative = canonicalCache.relativize(asked);
        else if (asked.startsWith(reportedCache)) relative = reportedCache.relativize(asked);
        else throw refused();
        if (relative.getNameCount() != 2) throw refused();
        String parent = relative.getName(0).toString();
        String leaf = relative.getName(1).toString();
        if (!(parent.equals("p7-reference-cold-restore") || parent.matches("p7-reference-stage-[0-9]+"))
                || !leaf.matches(PREFIX + "[a-f0-9]{32}")) throw refused();
        Path checkedParent = canonicalCache.resolve(parent);
        Path checkedRoot = checkedParent.resolve(leaf);
        if (!Files.isDirectory(checkedParent, LinkOption.NOFOLLOW_LINKS)
                || !Files.isDirectory(checkedRoot, LinkOption.NOFOLLOW_LINKS)
                || !asked.toRealPath().equals(checkedRoot)) throw refused();
        if (overlaps(checkedRoot, defaultControlRoot(context).getCanonicalFile().toPath())
                || overlaps(checkedRoot, effectiveControlRoot(context).getCanonicalFile().toPath())) throw refused();
        return checkedRoot;
    }

    private static void assertPrivateGeneration(Path root, GenerationRegistration gen) throws Exception {
        Path parent = root.resolve("generations");
        Path dir = parent.resolve(gen.generationId);
        if (!Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)
                || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) throw refused();
        for (String filename : List.of("kanata.db", "envelope.json", "generation-manifest.json")) {
            if (!Files.isRegularFile(dir.resolve(filename), LinkOption.NOFOLLOW_LINKS)) throw refused();
        }
    }

    private static boolean overlaps(Path a, Path b) { return a.startsWith(b) || b.startsWith(a); }
    private static IOException refused() { return new IOException("P7_RESTORE_PREPARE_REFUSED"); }
}
