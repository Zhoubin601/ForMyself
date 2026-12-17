package com.yubin.formyself;

import android.content.Context;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import java.io.File;

/** Independent, read-only route observation: this never grants native rotation. */
final class KanataP7SettingsStorageRoute {
    private static final String PRODUCT_PACKAGE = "com.yubin.formyself";
    enum State { UNKNOWN, LEGACY, SQLITE_CONFIGURED }

    private KanataP7SettingsStorageRoute() {}

    static State observe(Context context) {
        if (context == null || context.isDeviceProtectedStorage()) return State.UNKNOWN;
        String runtimePackage = context.getPackageName();
        boolean sqliteConfigured = KanataSqliteActivationPolicy.isSqliteBridgeDispatchActivated(
                BuildConfig.DEBUG, BuildConfig.KANATA_P7_SYNTHETIC, BuildConfig.KANATA_M2_SYNTHETIC, runtimePackage);
        if (!PRODUCT_PACKAGE.equals(runtimePackage) || !PRODUCT_PACKAGE.equals(BuildConfig.APPLICATION_ID)
                || BuildConfig.KANATA_P7_SYNTHETIC || BuildConfig.KANATA_M2_SYNTHETIC) return State.UNKNOWN;
        return classify(sqliteConfigured, !sqliteConfigured && confirmNoExistingSqliteAuthority(context));
    }

    static State classify(boolean sqliteConfigured, boolean noExistingSqliteAuthority) {
        if (sqliteConfigured) return State.SQLITE_CONFIGURED;
        return noExistingSqliteAuthority ? State.LEGACY : State.UNKNOWN;
    }

    private static boolean confirmNoExistingSqliteAuthority(Context context) {
        try {
            // Inspect the default private filesystem route, ignoring test overrides.
            // getNoBackupFilesDir can create a directory; do not call it here.
            File data = context.getDataDir();
            if (data == null || !data.isAbsolute()) return false;
            File ordinaryFiles = new File(data, "files");
            if (!absent(ordinaryFiles)
                    && (!OsConstants.S_ISDIR(Os.lstat(ordinaryFiles.getPath()).st_mode)
                        || !KanataDurableTxControl.inspectLegacyRestoreArtifacts(context).clean)) return false;
            File noBackup = new File(data, "no_backup");
            try {
                if (!OsConstants.S_ISDIR(Os.lstat(noBackup.getPath()).st_mode)) return false;
            } catch (ErrnoException e) {
                if (e.errno == OsConstants.ENOENT) return true;
                return false;
            }
            if (!absent(new File(noBackup, KanataSqlitePlugin.FALLBACK_ROOT_NAME))) return false;
            File control = new File(noBackup, KanataDurableTxControl.CONTROL_ROOT_NAME);
            if (absent(control)) return true;
            if (!OsConstants.S_ISDIR(Os.lstat(control.getPath()).st_mode)) return false;
            if (!onlyKnownUninitializedEntries(control.list())) return false;
            File controlLock = new File(control, KanataDurableTxControl.LOCK_FILE_NAME);
            return absent(controlLock) || OsConstants.S_ISREG(Os.lstat(controlLock.getPath()).st_mode);
        } catch (Exception | LinkageError refused) {
            return false;
        }
    }

    /** Acquiring a native writer lock may create a lock-only root in an ordinary legacy install. */
    static boolean onlyKnownUninitializedEntries(String[] entries) {
        if (entries == null) return false;
        for (String entry : entries) {
            if (!KanataDurableTxControl.LOCK_FILE_NAME.equals(entry)) return false;
        }
        return true;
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
