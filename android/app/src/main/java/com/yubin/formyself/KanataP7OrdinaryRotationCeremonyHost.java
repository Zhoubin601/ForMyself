package com.yubin.formyself;

import android.app.AlertDialog;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.WindowManager;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Native input and native direction choice for one signed disposable ordinary rotation phase.
 * No password, direction, HEAD digest, database key, or receipt can be supplied by the renderer. */
final class KanataP7OrdinaryRotationCeremonyHost implements DefaultLifecycleObserver, AutoCloseable {
    private final MainActivity activity;
    private final Context assets;
    private KanataP7OrdinaryNativeReadHost retiringChat;
    private KanataP7OrdinaryRotationCeremonyHost retiringRotation;
    private KanataP7OrdinaryVaultEditorHost retiringVault;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicBoolean live = new AtomicBoolean(true);
    private final CompletableFuture<String> result = new CompletableFuture<>();
    // Only main owns dialogs and unsent arrays. The worker owns transferred arrays.
    private AlertDialog dialog;
    private char[] old, candidate;
    private long sqliteEpoch, writerEpoch;
    private String head, stage, action;
    private boolean initial;
    // Fixed stage labels only; never report credentials, file names or payloads.
    private static void trace(String stage){
        if(BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL)android.util.Log.i("P7RotationCeremony",stage);
    }

    private KanataP7OrdinaryRotationCeremonyHost(MainActivity activity, Context assets,
            KanataP7OrdinaryNativeReadHost retiringChat, KanataP7OrdinaryRotationCeremonyHost retiringRotation,KanataP7OrdinaryVaultEditorHost retiringVault) {
        this.activity=activity;this.assets=assets;this.retiringChat=retiringChat;this.retiringRotation=retiringRotation;this.retiringVault=retiringVault;
    }

    static KanataP7OrdinaryRotationCeremonyHost start(MainActivity activity,Context assets,
            KanataP7OrdinaryNativeReadHost retiringChat,KanataP7OrdinaryRotationCeremonyHost retiringRotation,KanataP7OrdinaryVaultEditorHost retiringVault)throws Exception{
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(activity,assets);
        if(!KanataP7NativeChatPlugin.rehearsalBuild(activity)||Looper.myLooper()!=Looper.getMainLooper()
                ||activity.getLifecycle().getCurrentState()!=Lifecycle.State.RESUMED)
            throw new IOException("P7_NATIVE_ROTATION_UNAVAILABLE");
        var host=new KanataP7OrdinaryRotationCeremonyHost(activity,assets,retiringChat,retiringRotation,retiringVault);
        activity.getLifecycle().addObserver(host);
        try{host.worker.execute(host::preflight);return host;}
        catch(RuntimeException refused){host.finish(null);throw refused;}
    }

    CompletableFuture<String> result(){return result.copy();}
    void awaitDrained()throws Exception{
        if(!worker.awaitTermination(60,TimeUnit.SECONDS))throw new IOException("P7_NATIVE_ROTATION_DRAIN");
    }

    private void preflight(){
        trace("PREFLIGHT_BEGIN");
        try{
            var chat=retiringChat;retiringChat=null;
            var rotation=retiringRotation;retiringRotation=null;
            var vault=retiringVault;retiringVault=null;
            if(chat!=null)chat.awaitDrained(60,TimeUnit.SECONDS);
            if(rotation!=null)rotation.awaitDrained();
            if(vault!=null)vault.awaitDrained();
            if(!live.get())throw new IOException("P7_NATIVE_ROTATION_REVOKED");
            var root=KanataDurableTxControl.defaultControlRoot(activity);
            var state=KanataDurableTxControl.probe(activity,root,null,null);
            if(!state.blocked||state.headRecord==null)throw new IOException("P7_NATIVE_ROTATION_STATE");
            String h=state.headRecord.recordDigest;
            String next=switch(state.reasonCode){
                case "P7_ORDINARY_ACTIVE_REHEARSAL_VETO","P7_ORDINARY_FIRSTGEN_RESTORE_FINALIZED_VETO" -> "STAGE";
                case "P7_ORDINARY_FIRSTGEN_ROTATION_STAGED_VETO" -> "PREPARE";
                case "P7_ORDINARY_FIRSTGEN_ROTATION_PREPARED_VETO" -> "CHOOSE";
                case "P7_ORDINARY_FIRSTGEN_ROTATION_DECIDED_VETO" -> "FINALIZE";
                default -> throw new IOException("P7_NATIVE_ROTATION_STATE");
            };
            String staged="STAGE".equals(next)?null:KanataDurableTxControl.freshRotationStageDigest(activity,assets,h);
            boolean fromInitial="P7_ORDINARY_ACTIVE_REHEARSAL_VETO".equals(state.reasonCode);
            if(!live.get())throw new IOException("P7_NATIVE_ROTATION_REVOKED");
            KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
            KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
            KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
            trace("PREFLIGHT_READY");
            main.post(()->{
                if(!foreground()){finish(null);return;}
                head=h;stage=staged;action=next;initial=fromInitial;sqliteEpoch=se;writerEpoch=we;
                switch(action){
                    case "STAGE" -> askOldThenCandidate("STAGE",true);
                    case "PREPARE" -> askOldThenCandidate("PREPARE",false);
                    case "CHOOSE" -> choose();
                    case "FINALIZE" -> ask("验证本次改密选定的密码",value->submit("FINALIZE",value.clone(),null));
                    default -> finish(null);
                }
            });
        }catch(Exception|LinkageError refused){trace("PREFLIGHT_REFUSED");main.post(()->finish(null));}
    }

    private boolean foreground(){
        return Looper.myLooper()==Looper.getMainLooper()&&live.get()&&!activity.isFinishing()
                &&!activity.isDestroyed()&&activity.getLifecycle().getCurrentState()==Lifecycle.State.RESUMED;
    }

    private void ask(String title,Consumer<char[]> next){
        if(!foreground()){finish(null);return;}
        try{dialog=KanataNativePasswordDialog.show(activity,title,borrowed->{
            if(!foreground()||borrowed.length<4||borrowed.length>1024){finish(null);return;}
            try{next.accept(borrowed);}catch(RuntimeException refused){finish(null);}
        },()->finish(null));}
        catch(RuntimeException refused){finish(null);}
    }

    private void askOldThenCandidate(String chosen,boolean confirm){
        ask("验证当前主密码",value->{
            old=value.clone();
            ask("输入新主密码",next->{
                candidate=next.clone();
                if(confirm)ask("再次输入新主密码",repeat->{
                    if(!Arrays.equals(candidate,repeat)||Arrays.equals(old,candidate)){trace("CONFIRMATION_REFUSED");finish(null);return;}
                    trace("CONFIRMATION_ACCEPTED");
                    transfer(chosen);
                });
                else transfer(chosen);
            });
        });
    }

    private void choose(){
        if(!foreground()){finish(null);return;}
        try{
            dialog=new AlertDialog.Builder(activity).setTitle("确认改密方向")
                    .setMessage("启用新密码或保留旧密码。确认后不可撤销方向，尚需独立验证当前有效密码；原库不会删除。")
                    .setPositiveButton("启用新密码",(d,w)->askOldThenCandidate("TARGET",false))
                    .setNegativeButton("保留旧密码",(d,w)->ask("验证当前主密码",value->submit("PREVIOUS",value.clone(),null)))
                    .setNeutralButton("稍后",(d,w)->finish(null))
                    .setOnCancelListener(d->finish(null)).create();
            if(dialog.getWindow()!=null)dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            dialog.show();
        }catch(RuntimeException refused){finish(null);}
    }

    private void transfer(String chosen){
        char[] from=old,to=candidate;old=null;candidate=null;
        submit(chosen,from,to);
    }

    private void submit(String chosen,char[] from,char[] to){
        if(!foreground()){wipe(from);wipe(to);finish(null);return;}
        try{worker.execute(()->execute(chosen,from,to));}
        catch(RuntimeException refused){wipe(from);wipe(to);finish(null);}
    }

    private void execute(String chosen,char[] from,char[] to){
        String outcome=null;
        trace("WORKER_BEGIN");
        try{
            if(!live.get())throw new IOException("P7_NATIVE_ROTATION_REVOKED");
            if("STAGE".equals(chosen)){
                String staged=KanataDurableTxControl.stageFreshRotationFromNativePrompt(activity,assets,from,to,
                        sqliteEpoch,writerEpoch,live::get,initial,head);
                if(staged==null||!staged.matches("[a-f0-9]{64}"))throw new IOException("P7_NATIVE_ROTATION_STATE");
                outcome="STAGED";
                trace("STAGE_COMMITTED");
            }else{
                var phase=switch(chosen){
                    case "PREPARE" -> KanataDurableTxControl.FreshRotationPhase.PREPARE;
                    case "TARGET" -> KanataDurableTxControl.FreshRotationPhase.DECIDE_TARGET;
                    case "PREVIOUS" -> KanataDurableTxControl.FreshRotationPhase.DECIDE_PREVIOUS;
                    case "FINALIZE" -> KanataDurableTxControl.FreshRotationPhase.VERIFY;
                    default -> throw new IOException("P7_NATIVE_ROTATION_STATE");
                };
                var after=KanataDurableTxControl.advanceFreshRestoredRotationRehearsal(activity,assets,from,to,sqliteEpoch,
                        writerEpoch,live::get,head,stage,phase,null);
                if("FINALIZE".equals(chosen))
                    after=KanataDurableTxControl.advanceFreshRestoredRotationRehearsal(activity,assets,from,null,sqliteEpoch,
                            writerEpoch,live::get,after.recordDigest,stage,KanataDurableTxControl.FreshRotationPhase.FINALIZE,null);
                outcome=switch(after.state){
                    case KanataDurableTxControl.STATE_PREPARED -> "PREPARED";
                    case KanataDurableTxControl.STATE_DECISION -> "DECISION";
                    case KanataDurableTxControl.STATE_FINALIZED -> "FINALIZED";
                    default -> throw new IOException("P7_NATIVE_ROTATION_STATE");
                };
            }
        }catch(Exception|LinkageError refused){
            trace("WORKER_REFUSED");
            // A durable phase may already exist; next explicit probe observes it.
            // No automatic retry, inverse choice, writer admission or secret output.
        }finally{
            wipe(from);wipe(to);String done=outcome;main.post(()->finish(done));
        }
    }

    private static void wipe(char[] value){if(value!=null)Arrays.fill(value,'\0');}

    private void finish(String outcome){
        if(!live.compareAndSet(true,false))return;
        trace(outcome==null?"FINISH_UNCONFIRMED":"FINISH_CONFIRMED");
        wipe(old);wipe(candidate);old=null;candidate=null;
        activity.getLifecycle().removeObserver(this);
        if(dialog!=null){dialog.dismiss();dialog=null;}
        worker.shutdown();result.complete(outcome);
    }

    @Override public void onPause(LifecycleOwner owner){finish(null);}
    @Override public void onDestroy(LifecycleOwner owner){finish(null);}
    @Override public void close(){
        if(Looper.myLooper()==Looper.getMainLooper())finish(null);
        else main.post(()->finish(null));
    }
}
