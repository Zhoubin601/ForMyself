package com.yubin.formyself;

import android.content.Context;
import android.net.Uri;
import androidx.lifecycle.Lifecycle;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

/** Native Settings entry compiled only in the gated ordinary rehearsal debug.
 * Actual synthetic backup only; no URI, password, source path or production profile
 * is exposed to the renderer. */
@CapacitorPlugin(name = "KanataP7NativePortableSettings")
public final class KanataP7NativePortableSettingsPlugin extends Plugin {
    private static final String DENIED = "P7_NATIVE_BACKUP_UNAVAILABLE";
    private KanataP7OrdinaryPortableBackupFlow flow;
    private KanataP7OrdinaryPortableRestoreFlow restore;
    private KanataP7OrdinaryCardCeremonyHost card;
    private KanataP7NativeChatPlugin.CardAdmission cardAdmission;
    private final java.util.concurrent.ExecutorService probeWorker = java.util.concurrent.Executors.newSingleThreadExecutor();
    private PluginCall pending;

    private boolean current(MainActivity main) {
        if (!KanataP7NativeChatPlugin.rehearsalBuild(main) || main.isDestroyed() || main.isFinishing()
                || !main.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED)) return false;
        String url = getBridge().getWebView().getUrl();
        if (url == null) return false;
        Uri uri = Uri.parse(url);
        return ("https".equals(uri.getScheme()) || "http".equals(uri.getScheme()))
                && "localhost".equals(uri.getHost()) && uri.getPort() == -1
                && uri.getUserInfo() == null;
    }

    @PluginMethod public void probe(PluginCall call) {
        if (!(getActivity() instanceof MainActivity main) || call.getData().length() != 0) { call.reject(DENIED); return; }
        main.runOnUiThread(() -> {
            if (!current(main)) { call.reject(DENIED); return; }
            try {
                probeWorker.execute(() -> {
                    boolean available;
                    try {
                        Context assets = main.createPackageContext("com.yubin.formyself.test", 0);
                        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(main, assets);
                        available = KanataDurableTxControl.isPortableRestoreRehearsal(main, assets,
                                KanataDurableTxControl.probe(main, KanataDurableTxControl.defaultControlRoot(main), null, null));
                    } catch (Exception | LinkageError refused) { available = false; }
                    boolean answer = available;
                    main.runOnUiThread(() -> {
                        if (!current(main)) call.reject(DENIED);
                        else call.resolve(new JSObject().put("state", answer ? "IMPORT_AVAILABLE" : "IMPORT_UNAVAILABLE"));
                    });
                });
            } catch (RuntimeException refused) { call.reject(DENIED); }
        });
    }

    @PluginMethod public void prepareRestore(PluginCall call) {
        if (!(getActivity() instanceof MainActivity main)) { call.reject(DENIED); return; }
        main.runOnUiThread(() -> {
            if (!current(main) || call.getData().length() != 0 || pending != null || flow != null || restore != null || card != null) {
                call.reject(DENIED); return;
            }
            try {
                Context assets = main.createPackageContext("com.yubin.formyself.test", 0);
                KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(main, assets);
                pending = call;
                restore = KanataP7OrdinaryPortableRestoreFlow.start(main, assets);
                restore.result().whenComplete((state, error) -> main.runOnUiThread(() -> {
                    if (pending != call) return;
                    pending = null; restore = null;
                    if (error != null || !"PREPARED".equals(state) || !current(main)) call.reject(DENIED);
                    else call.resolve(new JSObject().put("state", "PREPARED"));
                }));
            } catch (Exception | LinkageError refused) {
                pending = null;
                if (restore != null) restore.close();
                restore = null;
                call.reject(DENIED);
            }
        });
    }

    @PluginMethod public void createBackup(PluginCall call) {
        if (!(getActivity() instanceof MainActivity main)) { call.reject(DENIED); return; }
        main.runOnUiThread(() -> {
            if (!current(main) || call.getData().length() != 0 || pending != null || flow != null || restore != null || card != null) {
                call.reject(DENIED); return;
            }
            try {
                Context assets = main.createPackageContext("com.yubin.formyself.test", 0);
                KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(main, assets);
                pending = call;
                flow = KanataP7OrdinaryPortableBackupFlow.start(main, assets);
                flow.result().whenComplete((state, error) -> main.runOnUiThread(() -> {
                    if (pending != call) return;
                    pending = null; flow = null;
                    if (error != null || !"VERIFIED".equals(state) || !current(main)) call.reject(DENIED);
                    else call.resolve(new JSObject().put("state", "VERIFIED"));
                }));
            } catch (Exception | LinkageError refused) {
                pending = null;
                if (flow != null) flow.close();
                flow = null;
                call.reject(DENIED);
            }
        });
    }

    @PluginMethod public void importCard(PluginCall call) {
        if (!(getActivity() instanceof MainActivity main)) { call.reject(DENIED); return; }
        main.runOnUiThread(() -> {
            if(!current(main)||call.getData().length()!=0||pending!=null||flow!=null||restore!=null||card!=null){
                call.reject(DENIED);return;
            }
            try{
                Context assets=main.createPackageContext("com.yubin.formyself.test",0);
                KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(main,assets);
                var handle=getBridge().getPlugin("KanataP7NativeChat");
                if(handle==null||!(handle.getInstance() instanceof KanataP7NativeChatPlugin chat))throw new IllegalStateException(DENIED);
                var admission=chat.reserveCard(main);cardAdmission=admission;pending=call;
                var bound=KanataP7OrdinaryCardCeremonyHost.start(main,assets,admission);card=bound;
                bound.result().whenComplete((receipt,error)->{
                    try{
                        probeWorker.execute(()->{
                            boolean drained=false;
                            try{bound.awaitDrained();drained=true;}catch(Exception refused){}
                            final boolean stopped=drained;
                            main.runOnUiThread(()->{
                                if(card!=bound||pending!=call)return;
                                if(!stopped){pending=null;call.reject(DENIED);return;}
                                card=null;cardAdmission=null;pending=null;admission.release();
                                if(error!=null||receipt==null||!current(main))call.reject(DENIED);
                                else call.resolve(new JSObject().put("state","IMPORTED"));
                            });
                        });
                    }catch(RuntimeException refused){main.runOnUiThread(()->{
                        if(pending==call){pending=null;call.reject(DENIED);}
                    });}
                });
            }catch(Exception|LinkageError refused){
                pending=null;if(card!=null)card.close();card=null;
                if(cardAdmission!=null)cardAdmission.release();cardAdmission=null;call.reject(DENIED);
            }
        });
    }
    // Explicit view disposal cancels the ceremony. Activity pause does not call
    // this: only the native owner decides if a system-picker pause is valid.
    @PluginMethod public void cancelCardImport(PluginCall call){
        if(!(getActivity() instanceof MainActivity main)||call.getData().length()!=0){call.reject(DENIED);return;}
        main.runOnUiThread(()->{if(card!=null)card.close();call.resolve();});
    }

    @Override protected void handleOnDestroy() {
        if (getActivity() instanceof MainActivity main) main.runOnUiThread(() -> {
            var old = flow; flow = null;
            var read = restore; restore = null;
            var importing=card;card=null;
            var lease=cardAdmission;cardAdmission=null;
            var awaiting = pending; pending = null;
            if(importing!=null)importing.close();
            if(lease!=null)lease.release();
            if (old != null) old.close();
            if (read != null) read.close();
            if (awaiting != null) awaiting.reject(DENIED);
        });
        probeWorker.shutdownNow();
    }
}
