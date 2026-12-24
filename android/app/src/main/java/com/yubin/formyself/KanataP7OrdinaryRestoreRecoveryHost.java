package com.yubin.formyself;

import android.app.AlertDialog;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Native-only self-contained restore recovery ceremony for the signed disposable
 * ordinary build. Native dialog owns the user's directional choice; the renderer
 * supplies no password, direction, HEAD, key, URI or commit capability. */
final class KanataP7OrdinaryRestoreRecoveryHost implements DefaultLifecycleObserver, AutoCloseable {
    private final MainActivity activity;
    private final Context assets;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicBoolean live = new AtomicBoolean(true);
    private final CompletableFuture<String> result = new CompletableFuture<>();
    private AlertDialog dialog;
    private long sqliteEpoch, writerEpoch;
    private String expectedHead, action, freshStage;

    private KanataP7OrdinaryRestoreRecoveryHost(MainActivity activity, Context assets) {
        this.activity = activity; this.assets = assets;
    }

    static KanataP7OrdinaryRestoreRecoveryHost start(MainActivity activity, Context assets) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(activity, assets);
        if (!KanataP7NativeChatPlugin.rehearsalBuild(activity) || Looper.myLooper() != Looper.getMainLooper()
                || activity.getLifecycle().getCurrentState() != Lifecycle.State.RESUMED)
            throw new IOException("P7_NATIVE_RESTORE_UNAVAILABLE");
        var host = new KanataP7OrdinaryRestoreRecoveryHost(activity, assets);
        activity.getLifecycle().addObserver(host);
        host.worker.execute(host::preflight);
        return host;
    }

    CompletableFuture<String> result() { return result.copy(); }

    private void preflight() {
        try {
            if (!live.get()) throw new IOException("P7_RESTORE_REVOKED");
            var root = KanataDurableTxControl.defaultControlRoot(activity);
            var state = KanataDurableTxControl.probe(activity, root, null, null);
            if (state.headRecord == null || !state.blocked) throw new IOException("P7_RESTORE_STATE");
            String head = state.headRecord.recordDigest;
            String next;
            boolean fresh = java.util.List.of("P7_ORDINARY_FIRSTGEN_RESTORE_STAGED_VETO",
                    "P7_ORDINARY_FIRSTGEN_RESTORE_PREPARED_VETO","P7_ORDINARY_FIRSTGEN_RESTORE_DECIDED_VETO").contains(state.reasonCode);
            String stage=fresh?KanataDurableTxControl.freshRestoreStageDigest(activity,assets,head):null;
            if (fresh) {
                next = switch(state.reasonCode) {
                    case "P7_ORDINARY_FIRSTGEN_RESTORE_STAGED_VETO" -> "PREPARE";
                    case "P7_ORDINARY_FIRSTGEN_RESTORE_PREPARED_VETO" -> "CHOOSE";
                    default -> "FINALIZE";
                };
            } else if ("P7_MIGRATED_RESTORE_PREPARED_VETO".equals(state.reasonCode))
                next = KanataDurableTxControl.STATE_PREPARED.equals(state.headRecord.state) ? "CHOOSE" : "PREPARE";
            else if ("P7_MIGRATED_RESTORE_DECIDED_VETO".equals(state.reasonCode)) next = "FINALIZE";
            else throw new IOException("P7_RESTORE_STATE");
            if (!live.get()) throw new IOException("P7_RESTORE_REVOKED");
            KanataSqlitePlugin.closeAdmission();
            long sqlite = KanataSqlitePlugin.getAdmissionBarrierEpoch();
            KanataDurableWriterCoordinator.closeAdmission();
            long writer = KanataDurableWriterCoordinator.getBarrierEpoch();
            KanataSqlitePlugin.drainAndRevokeAllInstances();
            KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
            main.post(() -> {
                if (!foreground()) { finish(null); return; }
                expectedHead = head; action = next; freshStage=stage; sqliteEpoch = sqlite; writerEpoch = writer;
                if ("CHOOSE".equals(action)) chooseDirection(); else askPassword(action);
            });
        } catch (Exception | LinkageError refused) { main.post(() -> finish(null)); }
    }

    private boolean foreground() {
        return Looper.myLooper() == Looper.getMainLooper() && live.get() && !activity.isFinishing()
                && !activity.isDestroyed() && activity.getLifecycle().getCurrentState() == Lifecycle.State.RESUMED;
    }

    private void chooseDirection() {
        if (!foreground()) { finish(null); return; }
        try {
            dialog = new AlertDialog.Builder(activity).setTitle("确认恢复备份")
                    .setMessage("恢复备份会切换当前数据库，保留当前库则取消恢复。原库不会被删除。")
                    .setPositiveButton("恢复备份", (d, w) -> askPassword("TARGET"))
                    .setNegativeButton("保留当前库", (d, w) -> askPassword("PREVIOUS"))
                    .setNeutralButton("稍后", (d, w) -> finish(null))
                    .setOnCancelListener(d -> finish(null)).create();
            dialog.show();
        } catch (RuntimeException refused) { finish(null); }
    }

    private void askPassword(String chosen) {
        if (!foreground()) { finish(null); return; }
        // Both reviewed options are native dialog choices, never Web parameters.
        try {
            dialog = KanataNativePasswordDialog.show(activity, "验证身份后继续恢复", borrowed -> {
                if (!foreground()) { finish(null); return; }
                char[] password = borrowed.clone();
                try { worker.execute(() -> execute(chosen, password)); }
                catch (RuntimeException rejection) { Arrays.fill(password, '\0'); finish(null); }
            }, () -> finish(null));
        } catch (RuntimeException refused) { finish(null); }
    }

    private void execute(String chosen, char[] password) {
        String completed = null;
        try {
            if (!live.get()) throw new IOException("P7_RESTORE_REVOKED");
            if(freshStage!=null) {
                var selected=switch(chosen){
                    case "PREPARE" -> KanataDurableTxControl.FreshRestorePhase.PREPARE;
                    case "TARGET" -> KanataDurableTxControl.FreshRestorePhase.DECIDE_TARGET;
                    case "PREVIOUS" -> KanataDurableTxControl.FreshRestorePhase.DECIDE_PREVIOUS;
                    case "FINALIZE" -> KanataDurableTxControl.FreshRestorePhase.VERIFY;
                    default -> throw new IOException("P7_RESTORE_STATE");
                };
                var head=KanataDurableTxControl.advanceFreshRestoreRehearsal(activity,assets,password,sqliteEpoch,writerEpoch,
                        live::get,expectedHead,freshStage,selected,null);
                if("FINALIZE".equals(chosen)){
                    // A dropped lifecycle cannot finalize; next native prompt can
                    // verify the durable decision again without reversing it.
                    head=KanataDurableTxControl.advanceFreshRestoreRehearsal(activity,assets,password,sqliteEpoch,writerEpoch,
                            live::get,head.recordDigest,freshStage,KanataDurableTxControl.FreshRestorePhase.FINALIZE,null);
                }
                completed=switch(head.state){
                    case KanataDurableTxControl.STATE_PREPARED -> "PREPARED";
                    case KanataDurableTxControl.STATE_DECISION -> "DECISION";
                    case KanataDurableTxControl.STATE_FINALIZED -> "FINALIZED";
                    default -> throw new IOException("P7_RESTORE_STATE");
                };
            } else switch (chosen) {
                case "PREPARE" -> {
                    var prepared = KanataDurableTxControl.verifyPreparedMigratedRestoreRehearsal(activity, assets,
                            password, sqliteEpoch, writerEpoch, live::get, expectedHead);
                    if (!KanataDurableTxControl.STATE_PREPARED.equals(prepared.state)) throw new IOException("P7_RESTORE_STATE");
                    completed = "PREPARED";
                }
                case "TARGET" -> {
                    var confirmation = KanataDurableTxControl.offerMigratedRestoreTargetRehearsal(activity, assets,
                            password, sqliteEpoch, writerEpoch, live::get, expectedHead);
                    var decision = KanataDurableTxControl.confirmMigratedRestoreTargetRehearsal(activity, assets, password, confirmation);
                    if (!KanataDurableTxControl.STATE_DECISION.equals(decision.state)
                            || !KanataDurableTxControl.DIR_TARGET.equals(decision.decisionDirection)) throw new IOException("P7_RESTORE_STATE");
                    completed = "DECISION";
                }
                case "PREVIOUS" -> {
                    var decision = KanataDurableTxControl.recoverMigratedRestorePreviousRehearsal(activity, assets,
                            password, sqliteEpoch, writerEpoch, live::get, expectedHead);
                    if (!KanataDurableTxControl.STATE_DECISION.equals(decision.state)
                            || !KanataDurableTxControl.DIR_PREVIOUS.equals(decision.decisionDirection)) throw new IOException("P7_RESTORE_STATE");
                    completed = "DECISION";
                }
                case "FINALIZE" -> {
                    var verified = KanataDurableTxControl.verifyDecidedMigratedRestoreRehearsal(activity, assets,
                            password, sqliteEpoch, writerEpoch, live::get, false, expectedHead);
                    var finalized = KanataDurableTxControl.verifyDecidedMigratedRestoreRehearsal(activity, assets,
                            password, sqliteEpoch, writerEpoch, live::get, true, verified.recordDigest);
                    if (!KanataDurableTxControl.STATE_FINALIZED.equals(finalized.state)) throw new IOException("P7_RESTORE_STATE");
                    completed = "FINALIZED";
                }
                default -> throw new IOException("P7_RESTORE_STATE");
            }
        } catch (Exception | LinkageError refused) {
            // A durable DECISION may already exist. No reverse choice or automatic
            // retry; next native probe observes actual durable state.
        } finally {
            Arrays.fill(password, '\0');
            String outcome = completed;
            main.post(() -> finish(outcome));
        }
    }

    private void finish(String outcome) {
        if (!live.compareAndSet(true, false)) return;
        activity.getLifecycle().removeObserver(this);
        if (dialog != null) { dialog.dismiss(); dialog = null; }
        worker.shutdown();
        result.complete(outcome);
    }

    @Override public void onPause(LifecycleOwner owner) { finish(null); }
    @Override public void onDestroy(LifecycleOwner owner) { finish(null); }
    @Override public void close() {
        if (Looper.myLooper() != Looper.getMainLooper()) main.post(() -> finish(null));
        else finish(null);
    }
}
