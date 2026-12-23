package com.yubin.formyself;

import android.app.AlertDialog;
import android.app.Application;
import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import androidx.lifecycle.Lifecycle;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Native foreground admission for the disposable ordinary enrollment rehearsal.
 * No plugin registration or production authority. A pause permanently revokes this instance.
 */
final class KanataP7OrdinaryNativeReadHost implements AutoCloseable, Application.ActivityLifecycleCallbacks {
    record Prompt(AlertDialog dialog, CompletableFuture<Boolean> authenticated) {}
    private final MainActivity activity;
    private final Context context, testAssets;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicBoolean live = new AtomicBoolean(true);
    private final AtomicBoolean closeFailed = new AtomicBoolean(false);
    private final CompletableFuture<Void> drained = new CompletableFuture<>();
    // Only the worker touches the authenticated connection.
    private KanataDurableTxControl.OrdinaryEnrollmentReadSession session;
    private KanataDurableTxControl.MigratedConversationSession migratedSession;
    private KanataDurableTxControl.RotatedConversationSession rotatedSession;
    private final boolean migrated;
    private final long sqliteEpoch, writerEpoch;
    // Main-thread only.
    private boolean pending, admitted;
    private AlertDialog dialog;
    private CompletableFuture<Boolean> attempt;

    KanataP7OrdinaryNativeReadHost(MainActivity activity, Context testAssets) throws Exception {
        this(activity, testAssets, false, -1, -1);
    }

    KanataP7OrdinaryNativeReadHost(MainActivity activity, Context testAssets, boolean migrated,
            long sqliteEpoch, long writerEpoch) throws Exception {
        if (Looper.myLooper() != Looper.getMainLooper() || activity == null
                || !activity.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED))
            throw new IllegalStateException("P7_ORDINARY_HOST_NOT_RESUMED");
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(activity, testAssets);
        this.activity = activity; this.context = activity.getApplicationContext(); this.testAssets = testAssets;
        this.migrated = migrated; this.sqliteEpoch = sqliteEpoch; this.writerEpoch = writerEpoch;
        activity.getApplication().registerActivityLifecycleCallbacks(this);
    }

    private boolean foreground() {
        return Looper.myLooper() == Looper.getMainLooper() && live.get()
                && !closeFailed.get() && !activity.isFinishing() && !activity.isDestroyed()
                && activity.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED);
    }

    Prompt prompt() {
        if (!foreground() || pending || admitted) return null;
        pending = true;
        var result = new CompletableFuture<Boolean>();
        attempt = result;
        try {
            dialog = KanataNativePasswordDialog.show(activity, "解锁本地会话", borrowed -> {
                if (!foreground() || borrowed.length < 4 || borrowed.length > 1024) {
                    finishAttempt(result, false); return;
                }
                char[] owned = borrowed.clone();
                try {
                    worker.execute(() -> {
                        boolean opened = false;
                        try {
                            if (live.get()) {
                                if (migrated) {
                                    if (KanataDurableTxControl.isFinalizedMigratedRestoreRehearsal(context, testAssets))
                                        rotatedSession = KanataDurableTxControl.openRestoredConversationSession(
                                                context, testAssets, owned, sqliteEpoch, writerEpoch, live::get);
                                    else if (KanataDurableTxControl.isFinalizedMigratedRotationRehearsal(context, testAssets))
                                        rotatedSession = KanataDurableTxControl.openRotatedConversationSession(
                                                context, testAssets, owned, sqliteEpoch, writerEpoch, live::get);
                                    else migratedSession = KanataDurableTxControl.openMigratedConversationSession(
                                            context, testAssets, owned, sqliteEpoch, writerEpoch, live::get);
                                }
                                else session = KanataDurableTxControl.openOrdinaryEnrollmentReadSession(
                                        context, testAssets, owned);
                            }
                            opened = live.get() && (migrated ? migratedSession != null || rotatedSession != null : session != null);
                        } catch (Exception | LinkageError refused) {
                            opened = false;
                        } finally {
                            Arrays.fill(owned, '\0');
                            if (!opened) releaseWorkerSession();
                            boolean answer = opened;
                            main.post(() -> finishAttempt(result, answer));
                        }
                    });
                } catch (RuntimeException rejected) {
                    Arrays.fill(owned, '\0');
                    finishAttempt(result, false);
                }
            }, () -> finishAttempt(result, false));
            return new Prompt(dialog, result);
        } catch (RuntimeException refused) {
            finishAttempt(result, false);
            return null;
        }
    }

    private void finishAttempt(CompletableFuture<Boolean> answer, boolean accepted) {
        if (attempt != answer) { answer.complete(false); return; }
        pending = false; dialog = null; attempt = null;
        admitted = accepted && foreground() && !answer.isCancelled();
        if (!admitted && accepted && live.get()) worker.execute(this::releaseWorkerSession);
        answer.complete(admitted);
    }

    CompletableFuture<Map<String, Object>> read(KanataP7NativeChatCommand.Request request) {
        var result = new CompletableFuture<Map<String, Object>>();
        if (!foreground() || !admitted || request == null
                || request.kind() != KanataP7NativeChatCommand.Kind.READ_CONVERSATION) {
            result.complete(null); return result;
        }
        worker.execute(() -> {
            Map<String, Object> value = null;
            try {
                if (live.get() && !result.isCancelled()) {
                    if (migrated && (migratedSession != null || rotatedSession != null)) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> read = (Map<String, Object>) (rotatedSession != null ?
                                rotatedSession.execute(request, null) : migratedSession.execute(request, null));
                        value = read;
                    } else if (!migrated && session != null) value = session.read(request);
                }
            } catch (Exception | LinkageError refused) {
                releaseWorkerSession();
            }
            var answer = value;
            main.post(() -> {
                if (!foreground() || !admitted || result.isCancelled()) result.complete(null);
                else {
                    if (answer == null) { admitted = false; worker.execute(this::releaseWorkerSession); }
                    result.complete(answer);
                }
            });
        });
        return result;
    }

    // Typed native caller only; neither credentials nor this method are registered
    // as WebView plugin input. Refusal revokes the admitted session, never retries.
    CompletableFuture<KanataP7NativeTurnWrite.Receipt> writeMigratedTurn(KanataP7NativeTurnWrite.Turn turn) {
        var result = new CompletableFuture<KanataP7NativeTurnWrite.Receipt>();
        if (!foreground() || !admitted || !migrated || turn == null) {
            result.complete(null); return result;
        }
        worker.execute(() -> {
            KanataP7NativeTurnWrite.Receipt value = null;
            try {
                if (live.get() && (migratedSession != null || rotatedSession != null) && !result.isCancelled())
                    value = (KanataP7NativeTurnWrite.Receipt) (rotatedSession != null ?
                            rotatedSession.execute(null, turn) : migratedSession.execute(null, turn));
            } catch (Exception | LinkageError refused) { releaseWorkerSession(); }
            var answer = value;
            main.post(() -> {
                if (!foreground() || !admitted || result.isCancelled()) result.complete(null);
                else {
                    if (answer == null) { admitted = false; worker.execute(this::releaseWorkerSession); }
                    result.complete(answer);
                }
            });
        });
        return result;
    }

    private void releaseWorkerSession() {
        var rotatedPrevious = rotatedSession; rotatedSession = null;
        if (rotatedPrevious != null) {
            try { rotatedPrevious.close(); } catch (RuntimeException refused) { closeFailed.set(true); }
        }
        var migratedPrevious = migratedSession; migratedSession = null;
        if (migratedPrevious != null) {
            try { migratedPrevious.close(); } catch (RuntimeException refused) { closeFailed.set(true); }
        }
        var previous = session; session = null;
        if (previous != null) {
            try { previous.close(); } catch (RuntimeException refused) { closeFailed.set(true); }
        }
    }

    @Override public void close() {
        if (Looper.myLooper() != Looper.getMainLooper()) throw new IllegalStateException("P7_HOST_WRONG_THREAD");
        if (!live.compareAndSet(true, false)) return;
        admitted = false; pending = false;
        if (attempt != null) attempt.complete(false);
        attempt = null;
        if (dialog != null) dialog.dismiss();
        dialog = null;
        activity.getApplication().unregisterActivityLifecycleCallbacks(this);
        worker.execute(() -> {
            try { releaseWorkerSession(); } finally {
                if (closeFailed.get()) drained.completeExceptionally(new IllegalStateException("P7_READ_SESSION_CLOSE_FAILED"));
                else drained.complete(null);
            }
        });
        worker.shutdown();
    }

    void awaitDrained(long timeout, java.util.concurrent.TimeUnit unit) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) throw new IllegalStateException("P7_HOST_WRONG_THREAD");
        drained.get(timeout, unit);
    }

    @Override public void onActivityPaused(Activity a) { if (a == activity) close(); }
    @Override public void onActivityStopped(Activity a) { if (a == activity) close(); }
    @Override public void onActivityDestroyed(Activity a) { if (a == activity) close(); }
    @Override public void onActivityCreated(Activity a, Bundle state) {}
    @Override public void onActivityStarted(Activity a) {}
    @Override public void onActivityResumed(Activity a) {}
    @Override public void onActivitySaveInstanceState(Activity a, Bundle state) {}
}
