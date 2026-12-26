package com.yubin.formyself;

import android.app.AlertDialog;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Comparator;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Disposable ordinary Settings backup ceremony. The WebView receives only a
 * result state; native owns both passwords, sealed spool, OS chooser and grant.
 * The external picker never runs while either credential is retained. */
final class KanataP7OrdinaryPortableBackupFlow implements DefaultLifecycleObserver, AutoCloseable {
    private final MainActivity activity;
    private final Context assets;
    private final KanataP7NativeChatPlugin.CardAdmission admission;
    private final boolean product;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicBoolean live = new AtomicBoolean(true);
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final CompletableFuture<String> result = new CompletableFuture<>();
    private volatile File directory;
    private volatile File spool;
    private AlertDialog dialog;
    private final Runnable passwordDeadline = () -> finish(null);
    private char[] firstBackupPassword;
    private KanataP7OrdinarySafBackupSelection picker;
    private String phase = "PREFLIGHT";
    private boolean picked;
    private long sqliteEpoch, writerEpoch;
    private String head, dbHash;

    private KanataP7OrdinaryPortableBackupFlow(MainActivity activity, Context assets,KanataP7NativeChatPlugin.CardAdmission admission) {
        this.activity = activity; this.assets = assets;this.admission=admission;this.product=admission!=null;
    }

    static KanataP7OrdinaryPortableBackupFlow start(MainActivity activity, Context assets) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(activity, assets);
        if (!KanataP7NativeChatPlugin.rehearsalBuild(activity) || Looper.myLooper() != Looper.getMainLooper()
                || activity.getLifecycle().getCurrentState() != Lifecycle.State.RESUMED) throw denied();
        var flow = new KanataP7OrdinaryPortableBackupFlow(activity, assets,null);
        activity.getLifecycle().addObserver(flow);
        flow.worker.execute(flow::preflight);
        return flow;
    }

    static KanataP7OrdinaryPortableBackupFlow startProduct(MainActivity activity,KanataP7NativeChatPlugin.CardAdmission admission)throws Exception{
        if(!KanataP7NativeChatPlugin.productBuild(activity)||admission==null||!admission.active()
                ||Looper.myLooper()!=Looper.getMainLooper()||activity.getLifecycle().getCurrentState()!=Lifecycle.State.RESUMED)throw denied();
        KanataP7ProductionPortableProfile.requireApproved();
        var flow=new KanataP7OrdinaryPortableBackupFlow(activity,activity.getApplicationContext(),admission);
        activity.getLifecycle().addObserver(flow);flow.worker.execute(flow::preflight);return flow;
    }
    void awaitDrained()throws Exception{if(!worker.awaitTermination(60,java.util.concurrent.TimeUnit.SECONDS))throw denied();}
    private boolean ownerLive(){return live.get()&&(!product||admission.active());}
    private boolean portableReady(KanataDurableTxControl.AuthoritativeState state)throws Exception{
        return product?KanataDurableTxControl.isAppOwnedProductReady(activity,state):KanataDurableTxControl.isPortableBackupRehearsal(activity,assets,state);
    }

    CompletableFuture<String> result() { return result.copy(); }

    private boolean foreground() {
        return Looper.myLooper() == Looper.getMainLooper() && ownerLive() && !activity.isFinishing()
                && !activity.isDestroyed() && activity.getLifecycle().getCurrentState() == Lifecycle.State.RESUMED;
    }
    private static IOException denied() { return new IOException("P7_NATIVE_BACKUP_UNAVAILABLE"); }

    private void preflight() {
        try {
            if(product){admission.awaitDrained();KanataP7ProductionPortableProfile.requireApproved();}
            var root = KanataDurableTxControl.defaultControlRoot(activity);
            var state = KanataDurableTxControl.probe(activity, root, null, null);
            if (!portableReady(state) || !ownerLive()) throw denied();
            String observedHead = state.headRecord.recordDigest;
            String observedDb = KanataDurableTxControl.sha256FileHex(
                    KanataDurableTxControl.generationDbFile(root, state.headRecord.activeGenerationId));
            KanataSqlitePlugin.closeAdmission();
            long sqlite = KanataSqlitePlugin.getAdmissionBarrierEpoch();
            KanataDurableWriterCoordinator.closeAdmission();
            long writer = KanataDurableWriterCoordinator.getBarrierEpoch();
            KanataSqlitePlugin.drainAndRevokeAllInstances();
            KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
            main.post(() -> {
                if (!foreground()) { finish(null); return; }
                head = observedHead; dbHash = observedDb; sqliteEpoch = sqlite; writerEpoch = writer;
                promptBackupPassword();
            });
        } catch (Exception | LinkageError refused) { main.post(() -> finish(null)); }
    }

    private void promptBackupPassword() {
        if (!foreground()) { finish(null); return; }
        phase = "PASSWORD";
        try {
            dialog = KanataNativePasswordDialog.show(activity, "设置备份密码", borrowed -> {
                if (!foreground()) { finish(null); return; }
                try {
                    byte[] valid = KanataM6PortableCrypto.encodeStrictBorrowedPasswordUtf8(borrowed);
                    Arrays.fill(valid, (byte) 0);
                    firstBackupPassword = borrowed.clone();
                    main.postDelayed(passwordDeadline, 60_000L);
                    promptConfirmation();
                } catch (RuntimeException refused) { finish(null); }
            }, () -> finish(null));
        } catch (RuntimeException refused) { finish(null); }
    }

    private void promptConfirmation() {
        if (!foreground()) { finish(null); return; }
        try {
            dialog = KanataNativePasswordDialog.show(activity, "再次输入备份密码", borrowed -> {
                if (!foreground() || !Arrays.equals(firstBackupPassword, borrowed)) { finish(null); return; }
                promptMasterPassword();
            }, () -> finish(null));
        } catch (RuntimeException refused) { finish(null); }
    }

    private void promptMasterPassword() {
        if (!foreground()) { finish(null); return; }
        try {
            dialog = KanataNativePasswordDialog.show(activity, "验证主密码后创建备份", borrowed -> {
                if (!foreground() || firstBackupPassword == null) { finish(null); return; }
                char[] master = borrowed.clone();
                char[] backup = firstBackupPassword; firstBackupPassword = null;
                main.removeCallbacks(passwordDeadline);
                phase = "SEALING";
                try { worker.execute(() -> seal(master, backup)); }
                catch (RuntimeException refused) { Arrays.fill(master, '\0'); Arrays.fill(backup, '\0'); finish(null); }
            }, () -> finish(null));
        } catch (RuntimeException refused) { finish(null); }
    }

    private void seal(char[] master, char[] backup) {
        long bytes = 0;
        String hash = null;
        try {
            if (!ownerLive()) throw denied();
            var root = KanataDurableTxControl.defaultControlRoot(activity);
            var state = KanataDurableTxControl.probe(activity, root, null, null);
            if (state.headRecord == null || !head.equals(state.headRecord.recordDigest)
                    || !portableReady(state)
                    || !dbHash.equals(KanataDurableTxControl.sha256FileHex(
                            KanataDurableTxControl.generationDbFile(root, state.headRecord.activeGenerationId)))) throw denied();
            directory = new File(activity.getNoBackupFilesDir(), "p7-native-backup-" + UUID.randomUUID());
            if (!directory.mkdir()) throw denied();
            spool = new File(directory, "current.kpb1");
            try (KanataDurableTxControl.NativeReplySession session = product
                    ?KanataDurableTxControl.openAppOwnedProductSession(assets,master,sqliteEpoch,writerEpoch,this::ownerLive)
                    :KanataDurableTxControl.openPortableBackupRehearsal(activity, assets, state,master,sqliteEpoch,writerEpoch,this::ownerLive)) {
                if (session == null) throw denied();
                var metrics = product?KanataP7OrdinaryPortableRehearsalCodec.exportProduct(assets,
                        (KanataDurableTxControl.ProductActiveConversationSession)session,backup,directory,spool,cancelled,head,dbHash)
                        :KanataP7OrdinaryPortableRehearsalCodec.exportPinned(activity, assets, session, backup, directory, spool, cancelled, head, dbHash);
                if (!"COMMITTED".equals(metrics.commitState) || metrics.finalFileBytes <= 0
                        || metrics.verifiers.size() != 50 || !metrics.packageSha256Hex.equals(KanataDurableTxControl.sha256FileHex(spool))) throw denied();
                bytes = metrics.finalFileBytes;
                hash = metrics.packageSha256Hex;
            }
        } catch (Exception | LinkageError refused) { bytes = 0; hash = null; }
        finally {
            Arrays.fill(master, '\0'); Arrays.fill(backup, '\0');
            // If a pause cancelled sealing while the worker was operating, it
            // owns deleting its own spool after the codec has stopped.
            if (!live.get()) cleanup();
        }
        final long sealedBytes = bytes;
        final String sealedHash = hash;
        if (sealedBytes <= 0 || sealedHash == null) main.post(() -> finish(null));
        else main.post(() -> chooseDestination(sealedBytes, sealedHash));
    }

    private void chooseDestination(long bytes, String hash) {
        if (!foreground()) { finish(null); return; }
        try {
            phase = "PICKER";
            picker = product?KanataP7OrdinarySafBackupSelection.launchProduct(activity,spool,bytes,head,dbHash,hash):KanataP7OrdinarySafBackupSelection.launch(activity, assets, spool, bytes, head, dbHash, hash);
            picker.selectedNativeDocument().whenComplete((ok, error) -> main.post(() -> {
                if (!live.get()) return;
                if (error != null || !Boolean.TRUE.equals(ok)) { finish(null); return; }
                picked = true;
                maybePromptTransfer();
            }));
        } catch (Exception | LinkageError refused) { finish(null); }
    }

    private void maybePromptTransfer() {
        if (!picked || !"PICKER".equals(phase) || !foreground()) return;
        phase = "TRANSFER_PASSWORD";
        try {
            dialog = KanataNativePasswordDialog.show(activity, "重新验证主密码后写入备份文件", borrowed -> {
                if (!foreground()) { finish(null); return; }
                char[] master = borrowed.clone();
                phase = "TRANSFERRING";
                try { worker.execute(() -> transfer(master)); }
                catch (RuntimeException refused) { Arrays.fill(master, '\0'); finish(null); }
            }, () -> finish(null));
        } catch (RuntimeException refused) { finish(null); }
    }

    private void transfer(char[] master) {
        String outcome = null;
        try {
            if (ownerLive() && picker.complete(master, sqliteEpoch, writerEpoch) == KanataP7SealedDocumentTransfer.Outcome.VERIFIED)
                outcome = "VERIFIED";
        } catch (Exception | LinkageError refused) { /* Not verified; never retry automatically. */ }
        finally {
            Arrays.fill(master, '\0');
            cleanup();
            String verified = outcome;
            main.post(() -> finish(verified));
        }
    }

    private void cleanup() {
        File owned = directory;
        if (owned == null) return;
        try (var files = Files.walk(owned.toPath())) {
            for (var path : files.sorted(Comparator.reverseOrder()).collect(java.util.stream.Collectors.toList())) Files.deleteIfExists(path);
        } catch (IOException | RuntimeException ignored) { /* private encrypted temp; never delete SAF document */ }
    }

    private void finish(String outcome) {
        if (!live.compareAndSet(true, false)) return;
        cancelled.set(true);
        main.removeCallbacks(passwordDeadline);
        if (firstBackupPassword != null) { Arrays.fill(firstBackupPassword, '\0'); firstBackupPassword = null; }
        activity.getLifecycle().removeObserver(this);
        if (dialog != null) { dialog.dismiss(); dialog = null; }
        if (picker != null) picker.close();
        try { worker.execute(this::cleanup); } catch (RuntimeException ignored) {}
        worker.shutdown();
        result.complete(outcome);
    }

    @Override public void onPause(LifecycleOwner owner) {
        // The picker alone may cross a pause. It owns its matching grant and
        // requires a new native password. No password survives this phase.
        if (!"PICKER".equals(phase)) finish(null);
    }
    @Override public void onResume(LifecycleOwner owner) { maybePromptTransfer(); }
    @Override public void onDestroy(LifecycleOwner owner) { finish(null); }
    @Override public void close() {
        if (Looper.myLooper() != Looper.getMainLooper()) main.post(() -> finish(null));
        else finish(null);
    }
}
