package com.yubin.formyself;

import android.app.Activity;
import android.app.Application;
import android.app.AlertDialog;
import android.content.Context;
import android.os.Bundle;
import android.os.Looper;
import androidx.lifecycle.Lifecycle;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Native, user-confirmed first install ceremony for the signed disposable
 * ordinary app. It can seal the rehearsal generation only; ordinary writer
 * veto remains, no real production registration or activation. */
final class KanataP7OrdinaryEnrollmentHost implements AutoCloseable,Application.ActivityLifecycleCallbacks {
    private final MainActivity activity;
    private final Context context,companion;
    private final boolean product;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final AtomicBoolean live=new AtomicBoolean(true);
    private final CompletableFuture<String> outcome=new CompletableFuture<>();
    private final CompletableFuture<Void> drained=new CompletableFuture<>();
    private final KanataP7NativeEnrollmentConsent consent=new KanataP7NativeEnrollmentConsent();
    private AlertDialog dialog;
    private boolean submitted;

    private KanataP7OrdinaryEnrollmentHost(MainActivity host,Context companion)throws Exception{
        product=KanataP7NativeChatPlugin.productBuild(host)&&companion==host.getApplicationContext();
        if(!product)KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(host,companion);
        activity=host;context=host.getApplicationContext();this.companion=companion;
        need(foreground());
        activity.getApplication().registerActivityLifecycleCallbacks(this);
    }
    private static void need(boolean condition){if(!condition)throw new IllegalStateException("P7_ORDINARY_ENROLLMENT_REFUSED");}
    private boolean foreground(){
        return Looper.myLooper()==Looper.getMainLooper()&&live.get()&&!activity.isFinishing()&&!activity.isDestroyed()
            &&activity.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED);
    }
    static boolean advisoryFresh(Context context,Context companion){
        try{
            if(!(KanataP7NativeChatPlugin.productBuild(context)&&companion==context.getApplicationContext()))
                KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,companion);
            if(KanataP7NativeChatPlugin.productBuild(context)&&Files.exists(KanataP7LegacyMigrationCandidate.root(context).toPath(),LinkOption.NOFOLLOW_LINKS))return false;
            var root=KanataDurableTxControl.defaultControlRoot(context).toPath();
            if(Files.exists(root,LinkOption.NOFOLLOW_LINKS)){
                if(!Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS))return false;
                try(var children=Files.list(root)){if(children.anyMatch(path->!path.getFileName().toString().equals("control.lock")||!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)))return false;}
            }
            var marker=new File(context.getNoBackupFilesDir(),KanataP7SettingsStorageRoute.ORDINARY_ENROLLMENT_INTENT);
            if(Files.exists(marker.toPath(),LinkOption.NOFOLLOW_LINKS))return false;
            var data=context.getDataDir().getCanonicalFile();
            KanataSqlitePlugin.requireOrdinaryFreshChatFiles(new File(data,"files"));
            KanataSqlitePlugin.requireOrdinaryFreshPreferences(new File(new File(data,"shared_prefs"),"CapacitorStorage.xml"));
            return KanataDurableTxControl.inspectLegacyRestoreArtifacts(context).clean;
        }catch(Exception|LinkageError denied){return false;}
    }
    static KanataP7OrdinaryEnrollmentHost start(MainActivity host,Context companion)throws Exception{
        var result=new KanataP7OrdinaryEnrollmentHost(host,companion);
        try{result.firstPrompt();return result;}catch(Exception denied){result.close();throw denied;}
    }
    static KanataP7OrdinaryEnrollmentHost startActivation(MainActivity host,Context companion)throws Exception{
        var result=new KanataP7OrdinaryEnrollmentHost(host,companion);
        try{result.activationPrompt();return result;}catch(Exception denied){result.close();throw denied;}
    }
    private void activationPrompt(){
        need(foreground());
        dialog=KanataNativePasswordDialog.show(activity,product?"验证主密码，继续完成首次建库":"验证主密码，启用空 SQLite 库（验收）",borrowed->{
            if(!foreground()||borrowed.length<4||borrowed.length>1024){finish("CANCELLED");return;}
            char[] owned=borrowed.clone();submitted=true;
            try{worker.execute(()->activateEmpty(owned));}catch(RuntimeException denied){
                Arrays.fill(owned,'\0');drained.complete(null);finish("BLOCKED");
            }
        },()->finish("CANCELLED"));
    }
    private void activateEmpty(char[] password){
        String status="BLOCKED";
        try{
            need(live.get());
            if(product){
                var before=KanataDurableTxControl.probe(context,KanataDurableTxControl.defaultControlRoot(context),null,null);
                need(KanataDurableTxControl.isProductEnrollmentFinalizable(context,before));
                KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
                KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
                KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
                need(KanataDurableTxControl.finalizeProductFreshEnrollment(context,password,se,we,live::get));
                status="ACTIVE";return;
            }
            var root=KanataDurableTxControl.defaultControlRoot(context);
            var initial=KanataDurableTxControl.probe(context,root,null,null);
            need(initial.blocked&&initial.headRecord!=null&&java.util.Set.of("P7_ORDINARY_REHEARSAL_VETO","P7_ORDINARY_WRITER_PREPARED_VETO").contains(initial.reasonCode));
            KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
            KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
            KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
            need(live.get());
            var pinned=KanataDurableTxControl.probe(context,root,null,null);
            need(pinned.blocked&&pinned.headRecord!=null&&initial.reasonCode.equals(pinned.reasonCode)
                &&initial.headRecord.recordDigest.equals(pinned.headRecord.recordDigest));
            if("P7_ORDINARY_REHEARSAL_VETO".equals(pinned.reasonCode)){
                need(KanataDurableTxControl.prepareOrdinaryWriterRehearsal(context,companion,password,se,we,live::get));
            }
            need(live.get());
            Object result=KanataDurableTxControl.runOrdinaryActiveRehearsal(context,companion,password,se,we,live::get,
                    KanataDurableTxControl.OrdinaryActiveRehearsalAction.ACTIVATE_EMPTY,null,null);
            need(Boolean.TRUE.equals(result)&&live.get());
            var active=KanataDurableTxControl.probe(context,root,null,null);
            need(active.blocked&&"P7_ORDINARY_ACTIVE_REHEARSAL_VETO".equals(active.reasonCode)
                    &&active.headRecord!=null&&initial.headRecord.recordDigest.equals(active.headRecord.recordDigest));
            status="ACTIVE";
        }catch(Exception|LinkageError denied){/* Any partially persisted state remains vetoed; probe before deliberate reauth. */}
        finally{
            Arrays.fill(password,'\0');drained.complete(null);String answer=status;
            activity.runOnUiThread(()->finish(answer));
        }
    }
    private void firstPrompt(){
        need(foreground());
        dialog=KanataNativePasswordDialog.show(activity,"创建本地主密码",borrowed->{
            if(!foreground()||!consent.begin(borrowed)){finish("CANCELLED");return;}
            try{secondPrompt();}catch(RuntimeException denied){finish("CANCELLED");}
        },()->finish("CANCELLED"));
    }
    private void secondPrompt(){
        need(foreground());
        dialog=KanataNativePasswordDialog.show(activity,"再次输入本地主密码",borrowed->{
            if(!foreground()){finish("CANCELLED");return;}
            char[] owned=consent.confirm(borrowed);
            if(owned==null){finish("CANCELLED");return;}
            submitted=true;
            try{worker.execute(()->seal(owned));}catch(RuntimeException denied){
                Arrays.fill(owned,'\0');drained.complete(null);finish("BLOCKED");
            }
        },()->finish("CANCELLED"));
    }
    private void seal(char[] password){
        String status="BLOCKED";byte[] kek=null,verifier=null;
        try{
            need(live.get()&&advisoryFresh(context,companion));
            KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
            KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
            KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
            need(live.get());
            try(var lock=KanataDurableTxControl.acquireControlLock(KanataDurableTxControl.defaultControlRoot(context))){
                need(live.get()&&KanataDurableTxControl.observeOrdinaryFreshInputsLocked(context,lock,se,we));
                var header=KanataKeyEnvelope.newHeader();
                kek=KanataP7NativeCredentialKdf.derive(password,header.getString("salt"));
                verifier=KanataP7PersistedAuthProbe.buildNativeCandidateVerifier(password).getBytes(StandardCharsets.US_ASCII);
                need(live.get());
                if(product){
                    var stage=KanataP7FirstGenerationStage.buildProductFresh(context,lock,se,we,header,kek);
                    need(live.get()&&KanataDurableTxControl.publishAppOwnedProductFresh(context,lock,se,we,stage,verifier,password,live::get));
                    status="ACTIVE";
                }else{
                    var stage=KanataP7FirstGenerationStage.buildOrdinaryRehearsal(context,companion,lock,se,we,header,kek);
                    need(live.get());
                    var sealed=KanataDurableTxControl.publishOrdinaryEnrollmentRehearsal(context,companion,lock,se,we,stage,verifier,false,live::get);
                    need(live.get()&&sealed.blocked&&"P7_ORDINARY_REHEARSAL_VETO".equals(sealed.reasonCode)&&sealed.headRecord!=null);
                    status="SEALED";
                }
            }
        }catch(Exception|LinkageError refused){/* Keep any durable ambiguity vetoed and never retry. */}
        finally{
            Arrays.fill(password,'\0');if(kek!=null)Arrays.fill(kek,(byte)0);if(verifier!=null)Arrays.fill(verifier,(byte)0);
            drained.complete(null);String answer=status;
            activity.runOnUiThread(()->finish(answer));
        }
    }
    CompletableFuture<String> result(){return outcome;}
    boolean drained(){return drained.isDone();}
    private void finish(String status){
        if(Looper.myLooper()!=Looper.getMainLooper())return;
        boolean current=foreground();
        if(!live.compareAndSet(true,false))return;
        consent.close();
        activity.getApplication().unregisterActivityLifecycleCallbacks(this);
        var old=dialog;dialog=null;if(old!=null&&old.isShowing())old.dismiss();
        worker.shutdown();
        if(!submitted)drained.complete(null);
        outcome.complete(current?status:"BLOCKED");
    }
    @Override public void close(){finish("CANCELLED");}
    @Override public void onActivityPaused(Activity a){if(a==activity)close();}
    @Override public void onActivityStopped(Activity a){if(a==activity)close();}
    @Override public void onActivityDestroyed(Activity a){if(a==activity)close();}
    @Override public void onActivityCreated(Activity a,Bundle b){}
    @Override public void onActivityStarted(Activity a){}
    @Override public void onActivityResumed(Activity a){}
    @Override public void onActivitySaveInstanceState(Activity a,Bundle b){}
}
