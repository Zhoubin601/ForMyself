package com.yubin.formyself;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

/** P7 QA status surface only. No picker, authentication material, stage or commit methods. */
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

    private static void reply(PluginCall call, boolean needsAuth) {
        JSObject result = new JSObject();
        result.put("state", needsAuth ? "NATIVE_REAUTHENTICATION_REQUIRED" : "UNAVAILABLE");
        result.put("canCommit", false);
        call.resolve(result);
    }
}
