package com.yubin.formyself;

import android.content.Context;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import java.io.File;
import java.io.IOException;


/** Independent, read-only route observation: this never grants native rotation. */
final class KanataP7SettingsStorageRoute {
    private static final String PRODUCT_PACKAGE = "com.yubin.formyself";
    static final String ORDINARY_ENROLLMENT_INTENT = ".kanata-p7-enrollment.pending";
    enum State { UNKNOWN, LEGACY, SQLITE_CONFIGURED }

    private KanataP7SettingsStorageRoute() {}

    static State observe(Context context) {
        return observe(context, false);
    }

    // Chat routing may load the old recovery participants for an existing
    // legacy-only restore. The native writer/restore barriers remain in force;
    // this observation does not authorize a write or certify restored data.
    static State observeChat(Context context) {
        return observe(context, true);
    }

    private static State observe(Context context, boolean allowLegacyRecovery) {
        if (context == null || context.isDeviceProtectedStorage()) return State.UNKNOWN;
        String runtimePackage = context.getPackageName();
        boolean sqliteConfigured = KanataSqliteActivationPolicy.isSqliteBridgeDispatchActivated(
                BuildConfig.DEBUG, BuildConfig.KANATA_P7_SYNTHETIC, BuildConfig.KANATA_M2_SYNTHETIC, runtimePackage);
        if (!PRODUCT_PACKAGE.equals(runtimePackage) || !PRODUCT_PACKAGE.equals(BuildConfig.APPLICATION_ID)
                || BuildConfig.KANATA_P7_SYNTHETIC || BuildConfig.KANATA_M2_SYNTHETIC) return State.UNKNOWN;
        return classify(sqliteConfigured, !sqliteConfigured && confirmNoExistingSqliteAuthority(context, allowLegacyRecovery));
    }

    static State classify(boolean sqliteConfigured, boolean noExistingSqliteAuthority) {
        if (sqliteConfigured) return State.SQLITE_CONFIGURED;
        return noExistingSqliteAuthority ? State.LEGACY : State.UNKNOWN;
    }

    private static boolean confirmNoExistingSqliteAuthority(Context context, boolean allowLegacyRecovery) {
        try {
            // Inspect the default private filesystem route, ignoring test overrides.
            // getNoBackupFilesDir can create a directory; do not call it here.
            File data = context.getDataDir();
            if (data == null || !data.isAbsolute()) return false;
            File ordinaryFiles = new File(data, "files");
            if (!absent(ordinaryFiles)) {
                if (!OsConstants.S_ISDIR(Os.lstat(ordinaryFiles.getPath()).st_mode)) return false;
                var legacy = KanataDurableTxControl.inspectLegacyRestoreArtifacts(context);
                if (!legacy.clean && !(allowLegacyRecovery && !legacy.orphanOrConflict
                        && "LEGACY_PENDING".equals(legacy.status))) return false;
            }
            File noBackup = new File(data, "no_backup");
            try {
                if (!OsConstants.S_ISDIR(Os.lstat(noBackup.getPath()).st_mode)) return false;
            } catch (ErrnoException e) {
                if (e.errno == OsConstants.ENOENT) return true;
                return false;
            }
            if (hasUnfinishedEnrollment(noBackup)
                    || !absent(new File(noBackup, KanataSqlitePlugin.FALLBACK_ROOT_NAME))) return false;
            File control = new File(noBackup, KanataDurableTxControl.CONTROL_ROOT_NAME);
            if (absent(control)) return !hasUnfinishedEnrollment(noBackup);
            if (!OsConstants.S_ISDIR(Os.lstat(control.getPath()).st_mode)) return false;
            if (!onlyKnownUninitializedEntries(control.list())) return false;
            File controlLock = new File(control, KanataDurableTxControl.LOCK_FILE_NAME);
            try {
                var identity = Os.lstat(controlLock.getPath());
                if (!isPrivateUninitializedLock(OsConstants.S_ISREG(identity.st_mode), identity.st_nlink)) return false;
            } catch (ErrnoException e) {
                if (e.errno != OsConstants.ENOENT) return false;
            }
            return !hasUnfinishedEnrollment(noBackup);
        } catch (Exception | LinkageError refused) {
            return false;
        }
    }

    /**
     * A detached publication stage can exist before the ordinary authority path changes.
     * Treat even an unknown type/symlink with a reserved name as unfinished; never follow,
     * repair or clear it. Callers must still use native fencing before actual publication.
     */
    // An in-progress marker is a refusal by presence, not recovery authorization.
    // Never follow or remove it, even when it is malformed.
    static boolean blocksOrdinaryWritesForEnrollment(Context context) {
        if (context == null || !PRODUCT_PACKAGE.equals(context.getPackageName())
                || !PRODUCT_PACKAGE.equals(BuildConfig.APPLICATION_ID)
                || BuildConfig.KANATA_P7_SYNTHETIC || BuildConfig.KANATA_M2_SYNTHETIC) return false;
        try {
            if (context.isDeviceProtectedStorage()) return true;
            File data = context.getDataDir();
            if (data == null || !data.isAbsolute()) return true;
            File noBackup = new File(data, "no_backup");
            if (absent(noBackup)) return false;
            if (!OsConstants.S_ISDIR(Os.lstat(noBackup.getPath()).st_mode)) return true;
            return !absent(new File(noBackup, ORDINARY_ENROLLMENT_INTENT));
        } catch (Exception | LinkageError unverified) {
            return true;
        }
    }

    static boolean hasUnfinishedEnrollment(File noBackup) throws IOException {
        String[] children = noBackup.list();
        if (children == null) throw new IOException("P7_ENROLLMENT_DIRECTORY_UNAVAILABLE");
        for (String name : children) {
            if (ORDINARY_ENROLLMENT_INTENT.equals(name)
                    || ".kanata-p7-bootstrap.lock".equals(name)
                    || name.startsWith(".kanata-p7-stage-")) return true;
        }
        return false;
    }

    /** Acquiring a native writer lock may create a lock-only root in an ordinary legacy install. */
    static boolean onlyKnownUninitializedEntries(String[] entries) {
        if (entries == null) return false;
        for (String entry : entries) {
            if (!KanataDurableTxControl.LOCK_FILE_NAME.equals(entry)) return false;
        }
        return true;
    }

    // A suspicious lock entry is not evidence that the ordinary store is safely legacy.
    static boolean isPrivateUninitializedLock(boolean regular, long linkCount) {
        return regular && linkCount == 1;
    }

    private static boolean absent(File file) {
        try {
            Os.lstat(file.getPath());
            return false; // Existing directory, file or symlink is not positive proof of legacy.
        } catch (ErrnoException e) {
            return e.errno == OsConstants.ENOENT;
        }
    }
}
