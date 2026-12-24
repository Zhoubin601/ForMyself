package com.yubin.formyself;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

/**
 * Read-only Capacitor plugin exposing verified Android runtime, WebView, plugin registration,
 * SAF availability, and live Bridge handshake verification.
 * Does NOT alter SQLite activation flags or access any user data.
 */
@CapacitorPlugin(name = "KanataRuntimeCapability")
public final class KanataRuntimeCapabilityPlugin extends Plugin {
    private static final int MAX_NONCE_LENGTH = 128;
    // Isolate locked authoritative disk observation from the shared Capacitor
    // plugin dispatch. Bound queued observations; no cached positive or retry
    // in native code. A caller timing out does not authorize a later operation.
    private final java.util.concurrent.ThreadPoolExecutor p7AuthorityWorker =
            new java.util.concurrent.ThreadPoolExecutor(1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
                    new java.util.concurrent.ArrayBlockingQueue<>(1));
    private volatile boolean p7Destroyed;

    @PluginMethod
    public void getCapabilities(PluginCall call) {
        JSObject info = KanataRuntimeCapabilityInspector.inspect(getContext(), getBridge());
        call.resolve(info);
    }

    @PluginMethod
    public void getSettingsStorageRoute(PluginCall call) {
        var out = new JSObject();
        var context = getContext();
        out.put("packageId", context == null ? "" : context.getPackageName());
        out.put("state", KanataP7SettingsStorageRoute.observe(context).name());
        call.resolve(out);
    }

    @PluginMethod
    public void getChatStorageRoute(PluginCall call) {
        var out = new JSObject();
        var context = getContext();
        out.put("packageId", context == null ? "" : context.getPackageName());
        out.put("state", KanataP7SettingsStorageRoute.observeChat(context).name());
        call.resolve(out);
    }

    @PluginMethod
    public void p7Authority(PluginCall call) {
        String nonce = call.getString("nonce", "");
        if (nonce == null || nonce.isEmpty() || nonce.length() > MAX_NONCE_LENGTH || call.getData().length() != 1) {
            call.reject("INVALID_HANDSHAKE_NONCE", "INVALID_ARGUMENT");
            return;
        }
        var context = getContext();
        var bridge = getBridge();
        if (p7Destroyed || context == null || bridge == null
                || !KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(BuildConfig.DEBUG,
                        BuildConfig.KANATA_P7_SYNTHETIC, BuildConfig.KANATA_M2_SYNTHETIC, context.getPackageName())) {
            call.reject("P7_SQLITE_AUTHORITY_UNAVAILABLE", "P7_SQLITE_AUTHORITY_UNAVAILABLE");
            return;
        }
        android.util.Log.i("KanataP7AuthorityProbe", "CAPABILITY_REQUEST_RECEIVED");
        try {
            p7AuthorityWorker.execute(() -> {
                if (p7Destroyed) return;
                android.util.Log.i("KanataP7AuthorityProbe", "CAPABILITY_OBSERVATION_STARTED");
                try {
                    JSObject info = KanataRuntimeCapabilityInspector.inspectP7Authority(context, bridge);
                    if (p7Destroyed) return;
                    info.put("ok", true);
                    info.put("nonce", nonce);
                    info.put("bridgeHandshakeOk", true);
                    android.util.Log.i("KanataP7AuthorityProbe", "CAPABILITY_OBSERVATION_FINISHED");
                    call.resolve(info);
                } catch (Exception | LinkageError refused) {
                    android.util.Log.i("KanataP7AuthorityProbe", "CAPABILITY_OBSERVATION_REFUSED");
                    if (!p7Destroyed) call.reject("P7_SQLITE_AUTHORITY_UNAVAILABLE", "P7_SQLITE_AUTHORITY_UNAVAILABLE");
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException unavailable) {
            android.util.Log.i("KanataP7AuthorityProbe", "CAPABILITY_QUEUE_REFUSED");
            call.reject("P7_SQLITE_AUTHORITY_UNAVAILABLE", "P7_SQLITE_AUTHORITY_UNAVAILABLE");
        }
    }

    @Override protected void handleOnDestroy() {
        p7Destroyed = true;
        p7AuthorityWorker.shutdownNow();
    }

    @PluginMethod
    public void handshake(PluginCall call) {
        String nonce = call.getString("nonce", "");
        if (nonce == null || nonce.isEmpty() || nonce.length() > MAX_NONCE_LENGTH) {
            call.reject("INVALID_HANDSHAKE_NONCE", "INVALID_ARGUMENT");
            return;
        }
        JSObject info = KanataRuntimeCapabilityInspector.inspect(getContext(), getBridge());
        info.put("ok", true);
        info.put("nonce", nonce);
        info.put("bridgeHandshakeOk", true);
        info.put("timestampMs", System.currentTimeMillis());
        call.resolve(info);
    }
}
