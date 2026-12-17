package com.yubin.formyself;

import android.os.Handler;
import android.os.Looper;
import androidx.lifecycle.Lifecycle;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Exact isolated P7 Settings bridge. It rehearses credential UI only; it never writes GATE. */
@CapacitorPlugin(name = "KanataP7SettingsCredentialRehearsal")
public final class KanataP7SettingsCredentialRehearsalPlugin extends Plugin {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final java.util.concurrent.Executor WORKER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "p7-qa-settings-credential");
        thread.setDaemon(true);
        return thread;
    });
    private boolean pending; // main thread only

    @PluginMethod public void begin(PluginCall call) {
        MAIN.post(() -> {
            if (call.getData().length() != 0 || pending || !(getActivity() instanceof MainActivity host)
                    || !isCurrent(host)) {
                reply(call, "UNAVAILABLE");
                return;
            }
            var bridge = host.getBridge();
            var handle = bridge == null ? null : bridge.getPlugin("KanataSqlite");
            if (handle == null || !(handle.getInstance() instanceof KanataSqlitePlugin worker)) {
                reply(call, "UNAVAILABLE");
                return;
            }
            pending = true;
            worker.probeP7HostRestorePreview(host).whenComplete((ready, error) -> MAIN.post(() -> {
                if (error != null || !Boolean.TRUE.equals(ready) || !isCurrent(host)) {
                    pending = false;
                    reply(call, "UNAVAILABLE");
                    return;
                }
                KanataP7SettingsRotationDialog.show(host, WORKER, () -> {
                    if (!isCurrent(host)) throw new IOException("P7_SETTINGS_CREDENTIAL_OWNER_LOST");
                }, (current, replacement, live) -> {
                    // This is the same read-only challenge and verified live owner used by the real SQLite worker.
                    // No replacement password is persisted, forwarded, or passed to a rotation writer.
                    live.assertCurrent();
                    var offer = worker.beginP7HostReauthentication(host).get(5, TimeUnit.SECONDS);
                    if (offer == null) throw new IOException("P7_SETTINGS_CREDENTIAL_UNAVAILABLE");
                    var auth = KanataP7PersistedAuthProbe.observeVerifiedSlot(host, current);
                    if (auth == null) throw new IOException("P7_SETTINGS_CREDENTIAL_REFUSED");
                    byte[] candidate = KanataP7NativeCredentialKdf.derive(current, offer.salt());
                    try {
                        live.assertCurrent();
                        if (!Boolean.TRUE.equals(worker.finishP7HostReauthentication(host, offer, candidate, auth)
                                .get(5, TimeUnit.SECONDS))) throw new IOException("P7_SETTINGS_CREDENTIAL_REFUSED");
                        live.assertCurrent();
                    } finally {
                        Arrays.fill(candidate, (byte) 0);
                    }
                }, disposition -> {
                    pending = false;
                    reply(call, switch (disposition) {
                        case CANCELLED_BEFORE_HANDOFF -> "CANCELLED_NO_WRITE";
                        case HANDOFF_RETURNED -> "VERIFIED_CURRENT_ONLY_NO_WRITE";
                        default -> "UNAVAILABLE";
                    });
                });
            }));
        });
    }

    boolean hasPendingRehearsalForInstrumentation() {
        if (Looper.myLooper() != Looper.getMainLooper()) throw new IllegalStateException("P7_QA_MAIN_REQUIRED");
        return pending;
    }

    private boolean isCurrent(MainActivity host) {
        return getActivity() == host && !host.isFinishing() && !host.isDestroyed()
                && host.getLifecycle().getCurrentState() == Lifecycle.State.RESUMED
                && KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(BuildConfig.DEBUG,
                        BuildConfig.KANATA_P7_SYNTHETIC, BuildConfig.KANATA_M2_SYNTHETIC, host.getPackageName());
    }

    private static void reply(PluginCall call, String state) {
        var out = new JSObject();
        out.put("state", state);
        out.put("canCommit", false);
        call.resolve(out);
    }
}
