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

/** Exact P7 QA only. Picker probe discards all results; no exported credentials, reusable session token or commit. */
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

    @PluginMethod public void verifyReadOnly(PluginCall call) {
        startPrompt(call, false);
    }

    @PluginMethod public void checkSystemPicker(PluginCall call) {
        startPrompt(call, true);
    }

    private void startPrompt(PluginCall call, boolean pickerProbe) {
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
            var request = new ReadOnlyPrompt(host, worker, call, pickerProbe);
            pending = request;
            request.start();
        });
    }

    private final class ReadOnlyPrompt implements DefaultLifecycleObserver {
        private final MainActivity host;
        private final KanataSqlitePlugin worker;
        private final PluginCall call;
        private final boolean pickerProbe;
        private final Runnable deadline = () -> finish("UNAVAILABLE");
        private java.util.concurrent.ExecutorService executor;
        private KanataP7NativeCredentialAttempt attempt;
        private AlertDialog dialog;
        private KanataP7MainHostPickerCancel picker;
        private boolean inPicker;
        private boolean done;

        ReadOnlyPrompt(MainActivity host, KanataSqlitePlugin worker, PluginCall call, boolean pickerProbe) {
            this.host = host;
            this.worker = worker;
            this.call = call;
            this.pickerProbe = pickerProbe;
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
                                return current != null && worker.recheckP7HostRestoreReviewOwner(host, current)
                                        .get(5, TimeUnit.SECONDS) != null;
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
            if (!pickerProbe) {
                finish("VERIFIED_READ_ONLY");
                return;
            }
            // This check deliberately discards all selections. No proof or URI outlives the probe.
            try {
                inPicker = true;
                main.removeCallbacks(deadline);
                main.postDelayed(deadline, 45_000L);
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
            if (executor != null) executor.shutdownNow();
            if (pending == this) pending = null;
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
