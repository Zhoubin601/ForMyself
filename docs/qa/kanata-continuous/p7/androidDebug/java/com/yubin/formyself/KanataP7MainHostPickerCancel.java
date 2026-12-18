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
 * Native-only isolated DocumentsUI diagnostic on MainActivity.
 * Holds at most one in-memory fixture result. Never persists grants or exposes a bridge method.
 */
final class KanataP7MainHostPickerCancel implements DefaultLifecycleObserver {
    private final MainActivity host;
    private final String packageName;
    enum NoReadResult { CANCELLED, SELECTION_DISCARDED, UNAVAILABLE }
    private final CompletableFuture<NoReadResult> noRead = new CompletableFuture<>();
    private ActivityResultLauncher<Intent> launcher;
    private boolean paused;
    private final KanataP7OwnedRestoreDocument ownedDocument;
    private final KanataSqlitePlugin.P7RestoreReviewOwner ownerAtLaunch;
    private final CompletableFuture<Boolean> selected = new CompletableFuture<>();

    private KanataP7MainHostPickerCancel(MainActivity host, String packageName,
            KanataSqlitePlugin.P7RestoreReviewOwner ownerAtLaunch) {
        this.host = host;
        this.packageName = packageName;
        this.ownerAtLaunch = ownerAtLaunch;
        this.ownedDocument = new KanataP7OwnedRestoreDocument(host,
                uri -> "com.android.providers.downloads.documents".equals(uri.getAuthority()));
    }

    static KanataP7MainHostPickerCancel launch(MainActivity host) {
        return launch(host, null, false);
    }

    static KanataP7MainHostPickerCancel launchForFixture(MainActivity host,
            KanataSqlitePlugin.P7RestoreReviewOwner ownerAtLaunch) {
        return launch(host, java.util.Objects.requireNonNull(ownerAtLaunch), true);
    }

    static KanataP7MainHostPickerCancel launchSettingsNoRead(MainActivity host) {
        return launch(host, null, true);
    }

    private static KanataP7MainHostPickerCancel launch(MainActivity host,
            KanataSqlitePlugin.P7RestoreReviewOwner ownerAtLaunch, boolean showDownloads) {
        boolean selectionAllowed = ownerAtLaunch != null;
        if (Looper.myLooper() != Looper.getMainLooper()
                || !KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(BuildConfig.DEBUG,
                    BuildConfig.KANATA_P7_SYNTHETIC, BuildConfig.KANATA_M2_SYNTHETIC, host.getPackageName())
                || host.getLifecycle().getCurrentState() != Lifecycle.State.RESUMED) {
            throw new IllegalStateException("P7_PICKER_DIAGNOSTIC_UNAVAILABLE");
        }
        var intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if (showDownloads) intent.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI,
                android.provider.DocumentsContract.buildRootUri("com.android.providers.downloads.documents", "downloads"));
        var resolved = host.getPackageManager().resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY);
        if (resolved == null || !KanataP7SafDocumentsUiHost.isDocumentsUiPackage(resolved.activityInfo.packageName)
                || (resolved.activityInfo.applicationInfo.flags
                    & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) == 0) {
            throw new IllegalStateException("P7_PICKER_SYSTEM_HANDLER_UNAVAILABLE");
        }
        var diagnostic = new KanataP7MainHostPickerCancel(host, resolved.activityInfo.packageName, ownerAtLaunch);
        host.getLifecycle().addObserver(diagnostic);
        try {
            final KanataP7PickerReadSession.Ticket selectionTicket;
            if (selectionAllowed) {
                diagnostic.ownedDocument.onForeground();
                selectionTicket = diagnostic.ownedDocument.begin();
            } else {
                selectionTicket = null;
            }
            diagnostic.launcher = host.getActivityResultRegistry().register("p7-picker-cancel-" + UUID.randomUUID(),
                    new ActivityResultContracts.StartActivityForResult(), result -> {
                Intent data = result.getData();
                if (selectionAllowed) {
                    diagnostic.selected.complete(diagnostic.ownedDocument.acceptResult(selectionTicket,
                            result.getResultCode(), data));
                    return;
                }
                // No file is opened, no grant retained, and no document metadata stored on this route.
                boolean cancel = diagnostic.paused && result.getResultCode() == Activity.RESULT_CANCELED
                        && (data == null || (data.getData() == null && data.getClipData() == null
                        && (data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)) == 0));
                var returned = data == null ? null : data.getData();
                boolean discard = diagnostic.paused && result.getResultCode() == Activity.RESULT_OK && returned != null
                        && "content".equals(returned.getScheme())
                        && (data.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0
                        && (data.getClipData() == null || (data.getClipData().getItemCount() == 1
                            && returned.equals(data.getClipData().getItemAt(0).getUri())));
                diagnostic.noRead.complete(cancel ? NoReadResult.CANCELLED
                        : discard ? NoReadResult.SELECTION_DISCARDED : NoReadResult.UNAVAILABLE);
            });
            diagnostic.launcher.launch(intent.setPackage(diagnostic.packageName));
            return diagnostic;
        } catch (java.io.IOException failure) {
            diagnostic.close();
            throw new IllegalStateException("P7_PICKER_SESSION_UNAVAILABLE");
        } catch (RuntimeException failure) {
            diagnostic.close();
            throw failure;
        }
    }

    String packageName() { return packageName; }
    CompletableFuture<Boolean> cancelledWithoutSelection() { return noRead.thenApply(result -> result == NoReadResult.CANCELLED); }
    CompletableFuture<NoReadResult> probeWithoutReading() { return noRead.copy(); }
    CompletableFuture<Boolean> selectedNativeDocument() { return selected.copy(); }

    @FunctionalInterface
    interface VerifiedFixtureAction {
        void run(byte[] encryptedFixture, KanataP7BoundedDocumentInput.OwnerGuard liveOwner) throws Exception;
    }

    // URI never leaves the native diagnostic. Only the isolated instrumentation can receive exact encrypted fixture bytes.
    boolean verifyFixtureAfterReauth(KanataSqlitePlugin worker,
            KanataSqlitePlugin.P7RestoreReviewOwner fresh,
            android.net.Uri exactMedia, android.net.Uri exactRaw, byte[] expected,
            VerifiedFixtureAction action) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper() || expected.length == 0 || expected.length > 65536
                || !worker.verifyP7RestoreReviewStoreContinuity(host, ownerAtLaunch, fresh).get(5, java.util.concurrent.TimeUnit.SECONDS)) return false;
        KanataP7BoundedDocumentInput.OwnerGuard workerOwner = () -> {
            try {
                if (worker.recheckP7HostRestoreReviewOwner(host, fresh)
                        .get(5, java.util.concurrent.TimeUnit.SECONDS) == null) {
                    throw new java.io.IOException("P7_PICKER_OWNER_LOST");
                }
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new java.io.IOException("P7_PICKER_OWNER_CHECK_INTERRUPTED");
            } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException failure) {
                throw new java.io.IOException("P7_PICKER_OWNER_CHECK_FAILED");
            }
        };
        return ownedDocument.withOwnedRead(
                document -> document.equals(exactMedia) || document.equals(exactRaw),
                expected.length, workerOwner, (bounded, guard) -> {
                    byte[] actual = bounded.readNBytes(expected.length);
                    try {
                        if (!java.security.MessageDigest.isEqual(expected, actual) || bounded.read() != -1) return false;
                        guard.assertCurrent();
                        if (action != null) action.run(actual, guard);
                        guard.assertCurrent();
                        return true;
                    } finally {
                        java.util.Arrays.fill(actual, (byte) 0);
                    }
                });
    }

    @Override public void onResume(LifecycleOwner owner) { ownedDocument.onForeground(); }
    @Override public void onPause(LifecycleOwner owner) {
        paused = true;
        ownedDocument.onBackground();
    }
    @Override public void onDestroy(LifecycleOwner owner) { close(); }

    void close() {
        host.getLifecycle().removeObserver(this);
        if (launcher != null) {
            launcher.unregister();
            launcher = null;
        }
        ownedDocument.close();
        selected.complete(false);
        noRead.complete(NoReadResult.UNAVAILABLE);
    }
}
