package com.yubin.formyself;

import android.content.Context;
import android.system.Os;
import android.system.OsConstants;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.channels.FileLock;

/** P7-only first-install coordinator. Not exposed to JavaScript. Never replaces a control root. */
final class KanataP7FirstGenerationPublisher {
    private static final KanataDurableTxControl.FaultInjector NO_FAULTS = KanataDurableTxControl.FaultInjector.NONE;
    private static final KanataDurableTxControl.KeyBackend KEYS = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;

    private KanataP7FirstGenerationPublisher() {}

    static boolean canInitialize(Context context) {
        return observeInitialState(context) == null;
    }

    /** Read-only eligibility before status or a new challenge. */
    static boolean canInitializeAfterPreferencesSettle(Context context, Runnable requireCurrent) throws InterruptedException {
        try {
            awaitFreshInventory(context, KanataDurableTxControl.defaultControlRoot(context), requireCurrent);
            return true;
        } catch (Exception refused) {
            if (refused instanceof InterruptedException interrupted) throw interrupted;
            // Preserve lifecycle refusal rather than treating cancellation as an eligibility result.
            requireCurrent.run();
            return false;
        }
    }

    /**
     * Auth's SharedPreferences.apply() can acknowledge before the preferences file settles.
     * Recheck the entire fresh inventory only for a transient backup; never delete or ignore it.
     * Callers retaining the bootstrap lock also retain the same one-shot challenge.
     */
    private static void awaitFreshInventory(Context context, File target, Runnable requireCurrent) throws Exception {
        final long deadline = android.os.SystemClock.elapsedRealtime() + 1_800L;
        while (true) {
            requireCurrent.run();
            try {
                requireUninitialized(context, target);
            } catch (Exception refused) {
                String issue = bootstrapRefusal(refused);
                android.util.Log.w("KanataP7Install", issue);
                long remaining = deadline - android.os.SystemClock.elapsedRealtime();
                if (!"P7_BOOTSTRAP_PREFS_BACKUP_PRESENT".equals(issue) || remaining <= 0L) {
                    if ("P7_BOOTSTRAP_PREFS_BACKUP_PRESENT".equals(issue)) {
                        android.util.Log.w("KanataP7Install", "P7_BOOTSTRAP_PREFS_REMAINED_BUSY");
                    }
                    throw refused;
                }
                Thread.sleep(Math.min(120L, remaining));
                continue;
            }
            requireCurrent.run();
            android.util.Log.w("KanataP7Install", "P7_BOOTSTRAP_ELIGIBILITY_VERIFIED");
            return;
        }
    }

    private static String observeInitialState(Context context) {
        try {
            requireUninitialized(context, KanataDurableTxControl.defaultControlRoot(context));
            return null;
        } catch (Exception refused) {
            String disposition = bootstrapRefusal(refused);
            android.util.Log.w("KanataP7Install", disposition);
            return disposition;
        }
    }

    private static String bootstrapRefusal(Exception refused) {
        return switch (refused.getMessage() == null ? "" : refused.getMessage()) {
            case "P7_BOOTSTRAP_OLD_STORAGE_PRESENT" -> "P7_BOOTSTRAP_OLD_STORAGE_PRESENT";
            case "P7_BOOTSTRAP_PREFS_BACKUP_PRESENT" -> "P7_BOOTSTRAP_PREFS_BACKUP_PRESENT";
            case "P7_BOOTSTRAP_INVENTORY_UNVERIFIED" -> "P7_BOOTSTRAP_INVENTORY_UNVERIFIED";
            case "P7_BOOTSTRAP_ROTATION_PENDING" -> "P7_BOOTSTRAP_ROTATION_PENDING";
            case "P7_BOOTSTRAP_ROOT_EXISTS" -> "P7_BOOTSTRAP_ROOT_EXISTS";
            case "P7_BOOTSTRAP_STATE_UNKNOWN" -> "P7_BOOTSTRAP_STATE_UNKNOWN";
            default -> "P7_BOOTSTRAP_STATUS_UNVERIFIED";
        };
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
            android.util.Log.w("KanataP7Install", "P7_BOOTSTRAP_COMMIT_PRE_STAGE_CHECK");
            awaitFreshInventory(context, target, assertCurrent);
            assertCurrent.run();
            KanataP7FirstGenerationStage.Staged staged = KanataP7FirstGenerationStage.build(context, freshHeader, kek);
            require(base.equals(staged.root.getCanonicalFile().getParentFile()), "P7_BOOTSTRAP_STAGE_REJECTED");
            KanataDurableTxControl.GenerationRegistration registration = staged.registration;
            KanataP7FirstGenerationStage.verifySealedMaterial(staged.root, registration);
            KanataDurableTxControl.fsyncDirectoryStrict(staged.root);
            android.util.Log.w("KanataP7Install", "P7_BOOTSTRAP_COMMIT_PRE_PUBLISH_CHECK");
            awaitFreshInventory(context, target, assertCurrent);
            assertCurrent.run();
            var state = KanataDurableTxControl.publishP7QaFirstGeneration(
                    context, staged.root, registration, assertCurrent);
            verifyReady(state, registration);
            android.util.Log.w("KanataP7Install", "P7_BOOTSTRAP_COMMIT_HEAD_VERIFIED");
            KanataP7FirstGenerationStage.verifySealedMaterial(target, registration);
            // This call owns the emptied stage; never scavenge a foreign or partial stage.
            File moved = KanataDurableTxControl.generationDir(staged.root, registration.generationId);
            if (moved.getParentFile().delete()) staged.root.delete();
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
        require(KanataDurableTxControl.onlyVerifiedP7QaUninitializedRootEntries(root),
                "P7_BOOTSTRAP_ROOT_EXISTS");
        KanataDurableTxControl.AuthoritativeState state = KanataDurableTxControl.probe(context, root, KEYS, NO_FAULTS);
        require(!state.initialized && !state.blocked && "UNINITIALIZED".equals(state.recoveryAction),
                "P7_BOOTSTRAP_STATE_UNKNOWN");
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
