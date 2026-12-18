package com.yubin.formyself;

import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

/** Exact P7 QA only. The standard picker discards; instrumentation can test an isolated, owned fixture. */
@CapacitorPlugin(name = "KanataP7RestorePreview")
public final class KanataP7RestorePreviewPlugin extends Plugin {
    @PluginMethod public void probe(PluginCall call) {
        if (call.getData().length() != 0 || !(getActivity() instanceof MainActivity host)
                || !KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(BuildConfig.DEBUG,
                        BuildConfig.KANATA_P7_SYNTHETIC, BuildConfig.KANATA_M2_SYNTHETIC, host.getPackageName())) {
            reply(call, false);
            return;
        }
        var bridge = host.getBridge();
        var handle = bridge == null ? null : bridge.getPlugin("KanataSqlite");
        if (handle == null || !(handle.getInstance() instanceof KanataSqlitePlugin worker)) {
            reply(call, false);
            return;
        }
        worker.probeP7HostRestorePreview(host).whenComplete((needsAuth, error) ->
                reply(call, error == null && Boolean.TRUE.equals(needsAuth)));
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private ReadOnlyPrompt pending;
    private FixtureRun armedFixture;

    // Only in-process instrumentation can arm an owned synthetic fixture; no JS path or URI enters.
    static final class FixtureRun {
        final MainActivity host;
        final java.util.concurrent.CompletableFuture<KanataP7MainHostPickerCancel> launched =
                new java.util.concurrent.CompletableFuture<>();
        final java.util.concurrent.CompletableFuture<Boolean> staged = new java.util.concurrent.CompletableFuture<>();

        FixtureRun(MainActivity host) { this.host = host; }
    }

    FixtureRun armOwnedFixtureForInstrumentation(MainActivity host) {
        if (Looper.myLooper() != Looper.getMainLooper() || host != getActivity()
                || !KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(BuildConfig.DEBUG,
                        BuildConfig.KANATA_P7_SYNTHETIC, BuildConfig.KANATA_M2_SYNTHETIC, host.getPackageName())
                || host.getLifecycle().getCurrentState() != Lifecycle.State.RESUMED
                || armedFixture != null || pending != null) {
            throw new IllegalStateException("P7_FIXTURE_UNAVAILABLE");
        }
        armedFixture = new FixtureRun(host);
        return armedFixture;
    }

    void disarmOwnedFixtureForInstrumentation(FixtureRun run) {
        if (Looper.myLooper() != Looper.getMainLooper() || run == null) return;
        if (armedFixture == run) armedFixture = null;
        run.launched.complete(null);
        run.staged.complete(false);
        if (pending != null && pending.fixture == run) pending.finish("UNAVAILABLE");
    }

    @PluginMethod public void probeOwnedFixture(PluginCall call) {
        main.post(() -> replyState(call, call.getData().length() == 0 && armedFixture != null
                && armedFixture.host == getActivity() && !armedFixture.staged.isDone()
                ? "FIXTURE_AVAILABLE" : "UNAVAILABLE"));
    }

    @PluginMethod public void stageOwnedFixture(PluginCall call) {
        startPrompt(call, true, true);
    }

    @PluginMethod public void verifyReadOnly(PluginCall call) {
        startPrompt(call, false, false);
    }

    @PluginMethod public void checkSystemPicker(PluginCall call) {
        startPrompt(call, true, false);
    }

    private void startPrompt(PluginCall call, boolean pickerProbe, boolean stageFixture) {
        if (call.getData().length() != 0 || !(getActivity() instanceof MainActivity host)
                || !KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(BuildConfig.DEBUG,
                        BuildConfig.KANATA_P7_SYNTHETIC, BuildConfig.KANATA_M2_SYNTHETIC, host.getPackageName())) {
            replyState(call, "UNAVAILABLE");
            return;
        }
        main.post(() -> {
            if (pending != null || host.getLifecycle().getCurrentState() != Lifecycle.State.RESUMED
                    || host.isFinishing() || host.isDestroyed()) {
                replyState(call, "UNAVAILABLE");
                return;
            }
            var bridge = host.getBridge();
            var handle = bridge == null ? null : bridge.getPlugin("KanataSqlite");
            if (handle == null || !(handle.getInstance() instanceof KanataSqlitePlugin worker)) {
                replyState(call, "UNAVAILABLE");
                return;
            }
            FixtureRun fixture = null;
            if (stageFixture) {
                fixture = armedFixture;
                if (fixture == null || fixture.host != host || fixture.staged.isDone()) {
                    replyState(call, "UNAVAILABLE");
                    return;
                }
                armedFixture = null;
            }
            var request = new ReadOnlyPrompt(host, worker, call, pickerProbe, fixture);
            pending = request;
            request.start();
        });
    }

    private final class ReadOnlyPrompt implements DefaultLifecycleObserver {
        private final MainActivity host;
        private final KanataSqlitePlugin worker;
        private final PluginCall call;
        private final boolean pickerProbe;
        private final FixtureRun fixture;
        private final Runnable deadline = () -> finish("UNAVAILABLE");
        private java.util.concurrent.ExecutorService executor;
        private KanataP7NativeCredentialAttempt attempt;
        private AlertDialog dialog;
        private KanataP7MainHostPickerCancel picker;
        private final java.util.concurrent.atomic.AtomicReference<KanataSqlitePlugin.P7RestoreReviewOwner>
                verifiedOwner = new java.util.concurrent.atomic.AtomicReference<>();
        private boolean inPicker;
        private boolean done;

        ReadOnlyPrompt(MainActivity host, KanataSqlitePlugin worker, PluginCall call, boolean pickerProbe, FixtureRun fixture) {
            this.host = host;
            this.worker = worker;
            this.call = call;
            this.pickerProbe = pickerProbe;
            this.fixture = fixture;
        }

        void start() {
            host.getLifecycle().addObserver(this);
            main.postDelayed(deadline, 25_000L);
            worker.beginP7HostRestoreReviewProof(host).whenComplete((offer, error) -> main.post(() -> {
                if (done) return;
                if (error != null || offer == null || host.getLifecycle().getCurrentState() != Lifecycle.State.RESUMED) {
                    finish("UNAVAILABLE");
                    return;
                }
                try {
                    executor = Executors.newSingleThreadExecutor();
                    attempt = KanataP7NativeCredentialAttempt.forPersistedAuth(host, offer, executor, Runnable::run,
                            (challenge, candidate, auth) -> {
                                var current = worker.finishP7HostRestoreReviewProof(host, challenge, candidate, auth)
                                        .get(5, TimeUnit.SECONDS);
                                return current != null && verifiedOwner.compareAndSet(null, current);
                            });
                    attempt.whenFinished(outcome -> main.post(() -> handlePromptResult(outcome)));
                    dialog = KanataP7NativeCredentialPrompt.show(host, attempt::submit, () -> finish("UNAVAILABLE"));
                } catch (RuntimeException refused) {
                    finish("UNAVAILABLE");
                }
            }));
        }

        private void handlePromptResult(KanataP7NativeCredentialAttempt.Outcome outcome) {
            if (done) return;
            if (outcome != KanataP7NativeCredentialAttempt.Outcome.VERIFIED
                    || host.getLifecycle().getCurrentState() != Lifecycle.State.RESUMED) {
                finish("UNAVAILABLE");
                return;
            }
            // Recheck after the native dialog-to-controller handoff, not only while deriving
            // the credential on the background thread. A stale owner cannot start this picker.
            var owner = verifiedOwner.getAndSet(null);
            if (owner == null) {
                finish("UNAVAILABLE");
                return;
            }
            worker.recheckP7HostRestoreReviewOwner(host, owner).whenComplete((scope, error) -> main.post(() -> {
                if (done) return;
                if (error != null || scope == null || host.getLifecycle().getCurrentState() != Lifecycle.State.RESUMED
                        || host.isFinishing() || host.isDestroyed()) {
                    finish("UNAVAILABLE");
                    return;
                }
                if (!pickerProbe) {
                    finish("VERIFIED_READ_ONLY");
                    return;
                }
                openPicker(owner);
            }));
        }

        private void openPicker(KanataSqlitePlugin.P7RestoreReviewOwner owner) {
            // The ordinary probe deliberately discards all selections. No proof or URI reaches JS.
            try {
                inPicker = true;
                main.removeCallbacks(deadline);
                main.postDelayed(deadline, 45_000L);
                if (fixture != null) {
                    main.removeCallbacks(deadline);
                    main.postDelayed(deadline, 90_000L);
                    picker = KanataP7MainHostPickerCancel.launchForFixture(host, owner);
                    if (!fixture.launched.complete(picker)) {
                        finish("UNAVAILABLE");
                        return;
                    }
                    picker.selectedNativeDocument().whenComplete((selected, failed) -> main.post(() -> {
                        if (failed != null || !Boolean.TRUE.equals(selected)) finish("UNAVAILABLE");
                    }));
                    fixture.staged.whenComplete((verified, failed) -> main.post(() ->
                            finish(failed == null && Boolean.TRUE.equals(verified)
                                    ? "FIXTURE_STAGED_NO_COMMIT" : "UNAVAILABLE")));
                    return;
                }
                picker = KanataP7MainHostPickerCancel.launchSettingsNoRead(host);
                picker.probeWithoutReading().whenComplete((pickerOutcome, error) -> main.post(() ->
                        finish(error != null || pickerOutcome == null ? "UNAVAILABLE" : switch (pickerOutcome) {
                            case CANCELLED -> "PICKER_CANCELLED_READ_ONLY";
                            case SELECTION_DISCARDED -> "PICKER_SELECTION_DISCARDED";
                            case UNAVAILABLE -> "UNAVAILABLE";
                        })));
            } catch (RuntimeException refused) {
                finish("UNAVAILABLE");
            }
        }

        @Override public void onPause(LifecycleOwner owner) {
            if (!inPicker) finish("UNAVAILABLE");
        }
        @Override public void onDestroy(LifecycleOwner owner) { finish("UNAVAILABLE"); }

        private void finish(String state) {
            if (done) return;
            done = true;
            main.removeCallbacks(deadline);
            host.getLifecycle().removeObserver(this);
            if (dialog != null) dialog.dismiss();
            if (picker != null) picker.close();
            if (attempt != null) attempt.close();
            verifiedOwner.set(null);
            if (executor != null) executor.shutdownNow();
            if (pending == this) pending = null;
            if (fixture != null) {
                fixture.launched.complete(null);
                fixture.staged.complete(false);
            }
            replyState(call, state);
        }
    }

    private static void reply(PluginCall call, boolean needsAuth) {
        replyState(call, needsAuth ? "NATIVE_REAUTHENTICATION_REQUIRED" : "UNAVAILABLE");
    }

    private static void replyState(PluginCall call, String state) {
        JSObject result = new JSObject();
        result.put("state", state);
        result.put("canCommit", false);
        call.resolve(result);
    }
}
