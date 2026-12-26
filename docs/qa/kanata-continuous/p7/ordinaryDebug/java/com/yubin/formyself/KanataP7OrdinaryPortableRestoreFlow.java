package com.yubin.formyself;

import android.app.AlertDialog;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Comparator;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Real native Settings OPEN ceremony. The OS picker owns the document; native
 * prompts after return supply the backup password and current master. Staging
 * never selects the imported generation: an explicit recovery confirmation is
 * still required. Only authenticated active migration or exact rotated-finalized rehearsal routes. */
final class KanataP7OrdinaryPortableRestoreFlow implements DefaultLifecycleObserver, AutoCloseable {
    private final MainActivity activity;
    private final Context assets;
    private final KanataP7NativeChatPlugin.CardAdmission admission;
    private final boolean product;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicBoolean live = new AtomicBoolean(true), cancelled = new AtomicBoolean(false);
    private final CompletableFuture<String> result = new CompletableFuture<>();
    private AlertDialog dialog;
    private final Runnable passwordDeadline = () -> finish(null);
    private char[] backupPassword;
    private KanataP7OrdinarySafRestoreSelection picker;
    private String phase = "PREFLIGHT";
    private boolean picked;
    private long sqliteEpoch, writerEpoch;

    private KanataP7OrdinaryPortableRestoreFlow(MainActivity activity, Context assets,KanataP7NativeChatPlugin.CardAdmission admission) {
        this.activity = activity; this.assets = assets;this.admission=admission;this.product=admission!=null;
    }

    static KanataP7OrdinaryPortableRestoreFlow start(MainActivity activity, Context assets) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(activity, assets);
        if (!KanataP7NativeChatPlugin.rehearsalBuild(activity) || Looper.myLooper() != Looper.getMainLooper()
                || activity.getLifecycle().getCurrentState() != Lifecycle.State.RESUMED) throw denied();
        var flow = new KanataP7OrdinaryPortableRestoreFlow(activity, assets,null);
        activity.getLifecycle().addObserver(flow);
        flow.worker.execute(flow::preflight);
        return flow;
    }

    static KanataP7OrdinaryPortableRestoreFlow startProduct(MainActivity activity,KanataP7NativeChatPlugin.CardAdmission admission)throws Exception{
        if(!KanataP7NativeChatPlugin.productBuild(activity)||admission==null||!admission.active()
                ||Looper.myLooper()!=Looper.getMainLooper()||activity.getLifecycle().getCurrentState()!=Lifecycle.State.RESUMED)throw denied();
        KanataP7ProductionPortableProfile.requireApproved();
        var flow=new KanataP7OrdinaryPortableRestoreFlow(activity,activity.getApplicationContext(),admission);
        activity.getLifecycle().addObserver(flow);flow.worker.execute(flow::preflight);return flow;
    }
    void awaitDrained()throws Exception{if(!worker.awaitTermination(60,java.util.concurrent.TimeUnit.SECONDS))throw denied();}
    private boolean ownerLive(){return live.get()&&(!product||admission.active());}

    CompletableFuture<String> result() { return result.copy(); }
    private static IOException denied() { return new IOException("P7_NATIVE_RESTORE_UNAVAILABLE"); }
    private boolean foreground() {
        return Looper.myLooper() == Looper.getMainLooper() && ownerLive() && !activity.isFinishing()
                && !activity.isDestroyed() && activity.getLifecycle().getCurrentState() == Lifecycle.State.RESUMED;
    }

    private void preflight() {
        try {
            if(product){admission.awaitDrained();KanataP7ProductionPortableProfile.requireApproved();}
            var state = KanataDurableTxControl.probe(activity, KanataDurableTxControl.defaultControlRoot(activity), null, null);
            if (!(product?KanataDurableTxControl.isAppOwnedProductReady(activity,state):KanataDurableTxControl.isPortableRestoreRehearsal(activity, assets, state)) || !ownerLive()) throw denied();
            String expected = state.headRecord.recordDigest;
            KanataSqlitePlugin.closeAdmission();
            long sqlite = KanataSqlitePlugin.getAdmissionBarrierEpoch();
            KanataDurableWriterCoordinator.closeAdmission();
            long writer = KanataDurableWriterCoordinator.getBarrierEpoch();
            KanataSqlitePlugin.drainAndRevokeAllInstances();
            KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
            main.post(() -> {
                if (!foreground()) { finish(null); return; }
                sqliteEpoch = sqlite; writerEpoch = writer;
                chooseDocument(expected);
            });
        } catch (Exception | LinkageError refused) { main.post(() -> finish(null)); }
    }

    private void chooseDocument(String expected) {
        if (!foreground()) { finish(null); return; }
        try {
            phase = "PICKER";
            picker = product?KanataP7OrdinarySafRestoreSelection.launchProduct(activity,expected):KanataP7OrdinarySafRestoreSelection.launch(activity, assets, expected);
            picker.selectedNativeDocument().whenComplete((ok, error) -> main.post(() -> {
                if (!live.get()) return;
                if (error != null || !Boolean.TRUE.equals(ok)) { finish(null); return; }
                picked = true; maybePromptBackup();
            }));
        } catch (Exception | LinkageError refused) { finish(null); }
    }

    private void maybePromptBackup() {
        if (!picked || !"PICKER".equals(phase) || !foreground()) return;
        phase = "PASSWORD";
        try {
            dialog = KanataNativePasswordDialog.show(activity, "输入备份文件密码", borrowed -> {
                if (!foreground()) { finish(null); return; }
                try {
                    byte[] validated = KanataM6PortableCrypto.encodeStrictBorrowedPasswordUtf8(borrowed);
                    Arrays.fill(validated, (byte) 0);
                    backupPassword = borrowed.clone();
                    main.postDelayed(passwordDeadline, 60_000L);
                    promptMaster();
                } catch (RuntimeException refused) { finish(null); }
            }, () -> finish(null));
        } catch (RuntimeException refused) { finish(null); }
    }

    private void promptMaster() {
        if (!foreground()) { finish(null); return; }
        try {
            dialog = KanataNativePasswordDialog.show(activity, "验证当前主密码后准备恢复", borrowed -> {
                if (!foreground() || backupPassword == null) { finish(null); return; }
                char[] master = borrowed.clone(), backup = backupPassword;
                backupPassword = null; main.removeCallbacks(passwordDeadline); phase = "STAGING";
                try { worker.execute(() -> stage(master, backup)); }
                catch (RuntimeException refused) { Arrays.fill(master, '\0'); Arrays.fill(backup, '\0'); finish(null); }
            }, () -> finish(null));
        } catch (RuntimeException refused) { finish(null); }
    }

    private void stage(char[] master, char[] backup) {
        String outcome = null;
        try {
            if (!ownerLive()) throw denied();
            var prepared = product?picker.stageSelectedProduct(master,sqliteEpoch,writerEpoch,(session,input,bytes,hash,profile,owner)->
                    session.prepareProductPortableRestore(master,input,bytes,hash,profile,(sealed,target,raw,approved)->{
                        var work=Files.createTempDirectory(activity.getCacheDir().toPath(),"p7-product-native-codec-");
                        try{
                            if(!owner.getAsBoolean())throw denied();
                            var decoded=KanataP7OrdinaryPortableRehearsalCodec.decodeProduct(assets,sealed,backup,work.toFile(),target,raw,cancelled,approved);
                            return new KanataDurableTxControl.ProductRestoreDecodeProof(decoded.transcriptHex,decoded.footerVerifiers.size());
                        }finally{
                            try(var files=Files.walk(work)){for(var path:files.sorted(Comparator.reverseOrder()).collect(java.util.stream.Collectors.toList()))Files.deleteIfExists(path);}
                        }
                    })):picker.stageSelected(master, sqliteEpoch, writerEpoch, (input, target, raw) -> {
                var work = Files.createTempDirectory(activity.getCacheDir().toPath(), "p7-native-codec-");
                try {
                    var decoded = KanataP7OrdinaryPortableRehearsalCodec.decode(activity, assets, input, backup,
                            work.toFile(), target, raw, cancelled);
                    if (decoded.footerVerifiers.size() != 50) throw denied();
                    return decoded.transcriptHex;
                } finally {
                    try (var files = Files.walk(work)) {
                        for (var path : files.sorted(Comparator.reverseOrder()).collect(java.util.stream.Collectors.toList()))
                            Files.deleteIfExists(path);
                    }
                }
            });
            if (prepared != null && KanataDurableTxControl.STATE_PREPARED.equals(prepared.state)
                    && KanataDurableTxControl.DIR_NONE.equals(prepared.decisionDirection)) outcome = "PREPARED";
        } catch (Exception | LinkageError refused) {
            // A stage may already be durable. The next probe must observe HEAD;
            // never silently retry or choose the target on behalf of the renderer.
        } finally {
            Arrays.fill(master, '\0'); Arrays.fill(backup, '\0');
            String completed = outcome;
            main.post(() -> finish(completed));
        }
    }

    private void finish(String outcome) {
        if (!live.compareAndSet(true, false)) return;
        cancelled.set(true); main.removeCallbacks(passwordDeadline);
        if (backupPassword != null) { Arrays.fill(backupPassword, '\0'); backupPassword = null; }
        activity.getLifecycle().removeObserver(this);
        if (dialog != null) { dialog.dismiss(); dialog = null; }
        if (picker != null) picker.close();
        worker.shutdown();
        result.complete(outcome);
    }

    @Override public void onPause(LifecycleOwner owner) { if (!"PICKER".equals(phase)) finish(null); }
    @Override public void onResume(LifecycleOwner owner) { maybePromptBackup(); }
    @Override public void onDestroy(LifecycleOwner owner) { finish(null); }
    @Override public void close() {
        if (Looper.myLooper() != Looper.getMainLooper()) main.post(() -> finish(null));
        else finish(null);
    }
}
