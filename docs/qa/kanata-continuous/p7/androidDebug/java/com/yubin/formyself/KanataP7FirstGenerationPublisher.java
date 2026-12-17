package com.yubin.formyself;

import android.content.Context;
import android.system.Os;
import android.system.OsConstants;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.attribute.BasicFileAttributes;

/** P7-only first-install coordinator. Not exposed to JavaScript. Never replaces a control root. */
final class KanataP7FirstGenerationPublisher {
    private static final KanataDurableTxControl.FaultInjector NO_FAULTS = KanataDurableTxControl.FaultInjector.NONE;
    private static final KanataDurableTxControl.KeyBackend KEYS = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;

    private KanataP7FirstGenerationPublisher() {}

    static boolean canInitialize(Context context) {
        return observeInitialState(context) == null;
    }

    /** Read-only eligibility before status or new challenge. Re-read the full inventory for a bounded preferences write window.
     * A persistent backup, any other refusal, or a stale host still fails closed.
     */
    static boolean canInitializeAfterPreferencesSettle(Context context, Runnable requireCurrent) throws InterruptedException {
        // Auth's SharedPreferences.apply() can resolve before the atomic preferences file settles.
        // This is a QA-only, read-only wait. All durable predicates are observed again, and no
        // backup is ever removed or treated as clean just because its time budget expires.
        final long deadline = android.os.SystemClock.elapsedRealtime() + 1_800L;
        while (true) {
            requireCurrent.run();
            String issue = observeInitialState(context);
            if (issue == null) {
                requireCurrent.run();
                android.util.Log.w("KanataP7Install", "P7_BOOTSTRAP_ELIGIBILITY_VERIFIED");
                return true;
            }
            if (!"P7_BOOTSTRAP_PREFS_BACKUP_PRESENT".equals(issue)) return false;
            long remaining = deadline - android.os.SystemClock.elapsedRealtime();
            if (remaining <= 0L) {
                android.util.Log.w("KanataP7Install", "P7_BOOTSTRAP_PREFS_REMAINED_BUSY");
                return false;
            }
            Thread.sleep(Math.min(120L, remaining));
        }
    }

    private static String observeInitialState(Context context) {
        try {
            requireUninitialized(context, KanataDurableTxControl.defaultControlRoot(context));
            return null;
        } catch (Exception refused) {
            String disposition = switch (refused.getMessage() == null ? "" : refused.getMessage()) {
                case "P7_BOOTSTRAP_OLD_STORAGE_PRESENT" -> "P7_BOOTSTRAP_OLD_STORAGE_PRESENT";
                case "P7_BOOTSTRAP_PREFS_BACKUP_PRESENT" -> "P7_BOOTSTRAP_PREFS_BACKUP_PRESENT";
                case "P7_BOOTSTRAP_INVENTORY_UNVERIFIED" -> "P7_BOOTSTRAP_INVENTORY_UNVERIFIED";
                case "P7_BOOTSTRAP_ROTATION_PENDING" -> "P7_BOOTSTRAP_ROTATION_PENDING";
                case "P7_BOOTSTRAP_ROOT_EXISTS" -> "P7_BOOTSTRAP_ROOT_EXISTS";
                case "P7_BOOTSTRAP_STATE_UNKNOWN" -> "P7_BOOTSTRAP_STATE_UNKNOWN";
                default -> "P7_BOOTSTRAP_STATUS_UNVERIFIED";
            };
            // This publisher exists only in the P7 synthetic debug source set. Log only fixed outcomes.
            android.util.Log.w("KanataP7Install", disposition);
            return disposition;
        }
    }

    static synchronized void initialize(Context context, JSONObject freshHeader, byte[] kek, Runnable assertCurrent) throws Exception {
        require(context != null && KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(
                BuildConfig.DEBUG, BuildConfig.KANATA_P7_SYNTHETIC, BuildConfig.KANATA_M2_SYNTHETIC,
                context.getPackageName()), "P7_BOOTSTRAP_IDENTITY_REJECTED");
        File base = context.getNoBackupFilesDir().getCanonicalFile();
        File target = KanataDurableTxControl.defaultControlRoot(context);
        require(base.equals(target.getParentFile().getCanonicalFile()), "P7_BOOTSTRAP_ROOT_REJECTED");
        File bootstrapLock = new File(base, ".kanata-p7-bootstrap.lock");
        // All P7 bootstrap writers take this independent, stable lock before probing or creating a stage.
        try (FileOutputStream stream = new FileOutputStream(Os.open(bootstrapLock.getPath(),
                OsConstants.O_WRONLY | OsConstants.O_CREAT | OsConstants.O_NOFOLLOW | OsConstants.O_CLOEXEC, 0600));
             FileLock ignored = stream.getChannel().lock()) {
            requireUninitialized(context, target);
            assertCurrent.run();
            KanataP7FirstGenerationStage.Staged staged = KanataP7FirstGenerationStage.build(context, freshHeader, kek);
            require(base.equals(staged.root.getCanonicalFile().getParentFile()), "P7_BOOTSTRAP_STAGE_REJECTED");
            KanataDurableTxControl.GenerationRegistration registration = staged.registration;
            KanataDurableTxControl.AuthoritativeState state = KanataDurableTxControl.initializeControlRoot(
                    context, staged.root, KanataDurableTxControl.defaultHmacAlias(context),
                    KanataDurableTxControl.defaultAeadAlias(context), registration.generationId, registration, KEYS, NO_FAULTS);
            verifyReady(state, registration);
            KanataP7FirstGenerationStage.verifySealedMaterial(staged.root, registration);
            KanataDurableTxControl.fsyncDirectoryStrict(staged.root);

            requireUninitialized(context, target);
            assertCurrent.run();
            // Same private parent and filesystem. No REPLACE_EXISTING: refusal preserves any existing path.
            Files.move(staged.root.toPath(), target.toPath());
            KanataDurableTxControl.fsyncDirectoryStrict(base);
            verifyReady(KanataDurableTxControl.probe(context, target, KEYS, NO_FAULTS), registration);
            KanataP7FirstGenerationStage.verifySealedMaterial(target, registration);
            // Startup probed the missing root and left the live bridge closed. Reopen only for this verified generation.
            KanataSqlitePlugin.reopenAfterVerifiedFinalized(context, target, registration.generationId, KEYS);
        }
    }

    private static void requireUninitialized(Context context, File root) throws Exception {
        switch (KanataSqlitePlugin.observeP7LegacyAndRecoveryInventory(context)) {
            case CLEAN -> { }
            case PREFERENCES_BACKUP_PRESENT -> throw new IllegalStateException("P7_BOOTSTRAP_PREFS_BACKUP_PRESENT");
            case ROTATION_PENDING -> throw new IllegalStateException("P7_BOOTSTRAP_ROTATION_PENDING");
            case LEGACY_PRESENT -> throw new IllegalStateException("P7_BOOTSTRAP_OLD_STORAGE_PRESENT");
            case UNVERIFIED -> throw new IllegalStateException("P7_BOOTSTRAP_INVENTORY_UNVERIFIED");
        }
        // Treat every existing type, including empty directories and symlinks, as a refusal.
        try {
            Files.readAttributes(root.toPath(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            throw new IllegalStateException("P7_BOOTSTRAP_ROOT_EXISTS");
        } catch (NoSuchFileException expected) {
            KanataDurableTxControl.AuthoritativeState state = KanataDurableTxControl.probe(context, root, KEYS, NO_FAULTS);
            require(!state.initialized && !state.blocked && "UNINITIALIZED".equals(state.recoveryAction),
                    "P7_BOOTSTRAP_STATE_UNKNOWN");
        }
    }

    private static void verifyReady(KanataDurableTxControl.AuthoritativeState state,
            KanataDurableTxControl.GenerationRegistration registration) {
        require(state.initialized && !state.blocked && "READY".equals(state.recoveryAction)
                && state.installation != null && "com.yubin.formyself.p7qa".equals(state.installation.packageName)
                && state.headRecord != null && KanataDurableTxControl.STATE_FINALIZED.equals(state.headRecord.state)
                && registration.generationId.equals(state.headRecord.activeGenerationId)
                && state.headRecord.cleanupPendingParticipants.isEmpty(),
                "P7_BOOTSTRAP_NOT_FINALIZED");
    }

    private static void require(boolean ok, String code) {
        if (!ok) throw new IllegalStateException(code);
    }
}
