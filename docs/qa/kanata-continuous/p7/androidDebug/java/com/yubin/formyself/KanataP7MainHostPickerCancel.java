package com.yubin.formyself;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Looper;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Native-only isolated cancellation diagnostic on the real MainActivity.
 * Intentionally discards all selections, does not retain URI permissions and is not a bridge method.
 */
final class KanataP7MainHostPickerCancel implements DefaultLifecycleObserver {
    private final MainActivity host;
    private final String packageName;
    private final CompletableFuture<Boolean> cancelled = new CompletableFuture<>();
    private ActivityResultLauncher<Intent> launcher;
    private boolean paused;

    private KanataP7MainHostPickerCancel(MainActivity host, String packageName) {
        this.host = host;
        this.packageName = packageName;
    }

    static KanataP7MainHostPickerCancel launch(MainActivity host) {
        if (Looper.myLooper() != Looper.getMainLooper()
                || !KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(BuildConfig.DEBUG,
                    BuildConfig.KANATA_P7_SYNTHETIC, BuildConfig.KANATA_M2_SYNTHETIC, host.getPackageName())
                || host.getLifecycle().getCurrentState() != Lifecycle.State.RESUMED) {
            throw new IllegalStateException("P7_PICKER_DIAGNOSTIC_UNAVAILABLE");
        }
        var intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        var resolved = host.getPackageManager().resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY);
        if (resolved == null || !KanataP7SafDocumentsUiHost.isDocumentsUiPackage(resolved.activityInfo.packageName)
                || (resolved.activityInfo.applicationInfo.flags
                    & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) == 0) {
            throw new IllegalStateException("P7_PICKER_SYSTEM_HANDLER_UNAVAILABLE");
        }
        var diagnostic = new KanataP7MainHostPickerCancel(host, resolved.activityInfo.packageName);
        host.getLifecycle().addObserver(diagnostic);
        try {
            diagnostic.launcher = host.getActivityResultRegistry().register("p7-picker-cancel-" + UUID.randomUUID(),
                    new ActivityResultContracts.StartActivityForResult(), result -> {
                Intent data = result.getData();
                diagnostic.cancelled.complete(diagnostic.paused && result.getResultCode() == Activity.RESULT_CANCELED
                        && (data == null || (data.getData() == null && data.getClipData() == null
                        && (data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)) == 0)));
            });
            diagnostic.launcher.launch(intent.setPackage(diagnostic.packageName));
            return diagnostic;
        } catch (RuntimeException failure) {
            diagnostic.close();
            throw failure;
        }
    }

    String packageName() { return packageName; }
    CompletableFuture<Boolean> cancelledWithoutSelection() { return cancelled.copy(); }
    @Override public void onPause(LifecycleOwner owner) { paused = true; }
    @Override public void onDestroy(LifecycleOwner owner) { close(); }

    void close() {
        host.getLifecycle().removeObserver(this);
        if (launcher != null) {
            launcher.unregister();
            launcher = null;
        }
        cancelled.complete(false);
    }
}
