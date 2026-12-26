package com.yubin.formyself;

import android.app.Activity;
import android.app.Application;
import android.app.AlertDialog;
import android.content.Context;
import android.os.Bundle;
import android.os.Looper;
import androidx.lifecycle.Lifecycle;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** App-owned native old-store staging and separately authenticated publication
 * rehearsal. No fixture setup, ordinary writer activation, renderer password
 * or source path. All actual source/candidate operations share one worker. */
final class KanataP7OrdinaryLegacyMigrationHost implements AutoCloseable,Application.ActivityLifecycleCallbacks {
    private final MainActivity activity;
    private final Context context,companion;
    private final boolean publish,activate,product;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final ExecutorService coordinator=Executors.newSingleThreadExecutor();
    private final AtomicBoolean live=new AtomicBoolean(true),closed=new AtomicBoolean(false);
    private final CompletableFuture<String> result=new CompletableFuture<>();
    private final CompletableFuture<Void> drained=new CompletableFuture<>();
    private AlertDialog dialog;
    private boolean submitted;
    // Worker-owned session fields. Coordinator only sequences the detached driver
    // against an already-completed setup Future, never executes DB work itself.
    private KanataDurableTxControl.StableControlLock lock;
    private KanataP7LegacyMigrationSnapshot source;
    private KanataP7LegacyMigrationStage stage;
    private Runnable guard;
    private long sqliteEpoch,writerEpoch;
    private String verifier;
    private char[] password;

    private static void need(boolean value){if(!value)throw new IllegalStateException("P7_ORDINARY_LEGACY_UI_REFUSED");}
    private KanataP7OrdinaryLegacyMigrationHost(MainActivity activity,Context companion,boolean publish,boolean activate)throws Exception{
        product=KanataP7NativeChatPlugin.productBuild(activity)&&companion==activity.getApplicationContext();
        KanataP7LegacyMigrationCandidate.requireAppOwnedMigration(activity,companion);
        this.activity=activity;context=activity.getApplicationContext();this.companion=companion;this.publish=publish;this.activate=activate;
        need(foreground());activity.getApplication().registerActivityLifecycleCallbacks(this);
    }
    private boolean foreground(){
        return Looper.myLooper()==Looper.getMainLooper()&&live.get()&&!closed.get()&&!activity.isFinishing()&&!activity.isDestroyed()
                &&activity.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED);
    }
    // Advisory checks only; a candidate's existence is not proof of sealing or a
    // publication grant. Native password + receipt/source/DB verification follow.
    static boolean available(Context context,Context companion,boolean candidatePresent){
        try{
            KanataP7LegacyMigrationCandidate.requireAppOwnedMigration(context,companion);
            var candidate=KanataP7LegacyMigrationCandidate.root(context).toPath();
            if(Files.exists(candidate,LinkOption.NOFOLLOW_LINKS)!=candidatePresent)return false;
            if(candidatePresent&&!Files.isDirectory(candidate,LinkOption.NOFOLLOW_LINKS))return false;
            if(!Files.isRegularFile(new File(context.getFilesDir(),"formyself/kanata-v1.enc").toPath(),LinkOption.NOFOLLOW_LINKS))return false;
            if(KanataP7SettingsStorageRoute.hasUnfinishedEnrollment(context.getNoBackupFilesDir())
                ||!KanataDurableTxControl.inspectLegacyRestoreArtifacts(context).clean)return false;
            var root=KanataDurableTxControl.defaultControlRoot(context).toPath();
            if(Files.exists(root,LinkOption.NOFOLLOW_LINKS)){
                if(!Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS))return false;
                try(var list=Files.list(root)){if(list.anyMatch(entry->!entry.getFileName().toString().equals("control.lock")
                    ||!Files.isRegularFile(entry,LinkOption.NOFOLLOW_LINKS)))return false;}
            }
            var prefs=context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,Context.MODE_PRIVATE).getAll();
            return KanataP7PersistedAuthProbe.isCanonicalNativeVerifier(KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs));
        }catch(Exception|LinkageError denied){return false;}
    }

    static boolean activationAvailable(Context context,Context companion){
        try{
            KanataP7LegacyMigrationCandidate.requireAppOwnedMigration(context,companion);
            if(KanataP7NativeChatPlugin.productBuild(context))
                return KanataDurableTxControl.productMigrationFinalizable(context,KanataDurableTxControl.probe(context,KanataDurableTxControl.defaultControlRoot(context),null,null));
            var root=KanataDurableTxControl.defaultControlRoot(context);
            var state=KanataDurableTxControl.probe(context,root,null,null);
            return state.blocked&&"P7_ORDINARY_LEGACY_MIGRATION_VETO".equals(state.reasonCode)&&state.headRecord!=null
                &&!Files.exists(new File(root,"ordinary-legacy-migration-active.v1").toPath(),LinkOption.NOFOLLOW_LINKS)
                &&Files.isDirectory(KanataP7LegacyMigrationCandidate.root(context).toPath(),LinkOption.NOFOLLOW_LINKS);
        }catch(Exception|LinkageError denied){return false;}
    }

    static KanataP7OrdinaryLegacyMigrationHost start(MainActivity host,Context companion,boolean publish)throws Exception{
        return start(host,companion,publish,false);
    }
    static KanataP7OrdinaryLegacyMigrationHost start(MainActivity host,Context companion,boolean publish,boolean activate)throws Exception{
        var owner=new KanataP7OrdinaryLegacyMigrationHost(host,companion,publish,activate);
        try{
            owner.dialog=KanataNativePasswordDialog.show(host,activate?"验证旧主密码并启用已迁移库（验收）":publish?"验证旧主密码并确认迁移切换（验收）":"验证旧主密码并封存迁移候选（验收）",borrowed->{
                if(!owner.foreground()||borrowed.length<4||borrowed.length>1024){owner.finish("CANCELLED");return;}
                char[] copy=borrowed.clone();owner.submitted=true;
                try{owner.coordinator.execute(()->owner.run(copy));}
                catch(RuntimeException refused){Arrays.fill(copy,'\0');owner.submitted=false;owner.finish("BLOCKED");}
            },()->owner.finish("CANCELLED"));
            return owner;
        }catch(Exception denied){owner.close();throw denied;}
    }

    private void setup(char[] owned)throws Exception{
        password=owned;
        need(live.get()&&(activate?activationAvailable(context,companion):available(context,companion,publish)));
        var prefs=context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,Context.MODE_PRIVATE);
        verifier=KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll());
        need(KanataP7PersistedAuthProbe.verifyValue(verifier,password)&&live.get());
        KanataSqlitePlugin.closeAdmission();sqliteEpoch=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();writerEpoch=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        need(live.get()&&(activate?activationAvailable(context,companion):available(context,companion,publish)));
        lock=KanataDurableTxControl.acquireControlLock(KanataDurableTxControl.defaultControlRoot(context).getCanonicalFile());
        final var productAuth=product?KanataP7PersistedAuthProbe.observeProductIntegration(context,password):null;
        if(product)need(productAuth!=null&&productAuth.stillCurrentFor(context));
        guard=()->{
            need(live.get()&&lock!=null&&KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(sqliteEpoch)
                &&KanataDurableWriterCoordinator.isClosedAndDrainedAt(writerEpoch)&&verifier.equals(KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll()))
                &&KanataDurableTxControl.inspectLegacyRestoreArtifacts(context).clean&&(!product||productAuth.stillCurrentFor(context)));
            try{
                var stat=android.system.Os.lstat(lock.lockFile.getPath());
                need(android.system.OsConstants.S_ISREG(stat.st_mode)&&stat.st_nlink==1&&stat.st_dev==lock.dev&&stat.st_ino==lock.ino);
            }catch(Exception denied){throw new IllegalStateException("P7_ORDINARY_LEGACY_UI_REFUSED");}
        };
        guard.run();
        // Same bounded signed disposable source lane as the existing 105-row
        // evidence; larger real migration workloads require independent calibration.
        var sourceReader=product?new KanataP7LegacyMigrationSource(context,guard,
                KanataP7LegacyMigrationSnapshot.SIGNED_MAX_ENCRYPTED_BYTES,KanataP7LegacyMigrationSnapshot.PRODUCT_MAX_PRIMARY_ENCRYPTED_BYTES):
                new KanataP7LegacyMigrationSource(context,guard,KanataP7LegacyMigrationSnapshot.SIGNED_MAX_ENCRYPTED_BYTES);
        source=product?KanataP7LegacyMigrationSnapshot.open(sourceReader,password,KanataP7LegacyMigrationSnapshot.PRODUCT_MAX_ARCHIVES,KanataP7LegacyMigrationSnapshot.PRODUCT_MAX_MESSAGES):
                KanataP7LegacyMigrationSnapshot.open(sourceReader,password,KanataP7LegacyMigrationSnapshot.SIGNED_MAX_ARCHIVES,KanataP7LegacyMigrationSnapshot.SIGNED_MAX_MESSAGES);
        if(!publish&&!activate){
            var header=KanataKeyEnvelope.newHeader();byte[] kek=KanataP7NativeCredentialKdf.derive(password,header.getString("salt"));
            try{stage=KanataP7LegacyMigrationStage.openRehearsal(context,companion,source,guard,lock,header,kek,KanataP7LegacyMigrationCandidate.authDigest(verifier));}
            finally{Arrays.fill(kek,(byte)0);}
        }
    }
    private String doPublication()throws Exception{
        guard.run();
        String salt=KanataP7LegacyMigrationCandidate.readSaltForKdf(context,companion);
        byte[] kek=KanataP7NativeCredentialKdf.derive(password,salt);
        try{
            var claim=KanataP7LegacyMigrationCandidate.reopen(context,companion,lock,source,
                    KanataP7LegacyMigrationCandidate.authDigest(verifier),salt,kek,guard);
            guard.run();source.verifyAll();
            if(product){
                need(KanataDurableTxControl.publishAppOwnedProductMigration(context,lock,sqliteEpoch,writerEpoch,claim,verifier,guard));
                return "PUBLISHED";
            }
            var state=KanataDurableTxControl.publishOrdinaryLegacyMigrationRehearsal(context,companion,lock,sqliteEpoch,writerEpoch,claim,verifier,guard,false);
            guard.run();source.verifyAll();
            need(state.blocked&&"P7_ORDINARY_LEGACY_MIGRATION_VETO".equals(state.reasonCode)
                &&state.headRecord!=null&&claim.registration.generationId.equals(state.headRecord.activeGenerationId));
            return "PUBLISHED";
        }finally{Arrays.fill(kek,(byte)0);}
    }
    private String doActivation()throws Exception{
        guard.run();
        String salt=KanataP7LegacyMigrationCandidate.readSaltForKdf(context,companion);
        byte[] kek=KanataP7NativeCredentialKdf.derive(password,salt);
        try{
            var claim=KanataP7LegacyMigrationCandidate.reopenAfterPublication(context,companion,lock,source,
                    KanataP7LegacyMigrationCandidate.authDigest(verifier),salt,kek,guard);
            guard.run();
            if(product){
                need(KanataDurableTxControl.finalizeAppOwnedProductMigration(context,lock,sqliteEpoch,writerEpoch,claim,verifier,password,kek,guard));
                return "ACTIVE";
            }
            need(KanataDurableTxControl.activateMigratedGenerationRehearsal(context,companion,lock,sqliteEpoch,writerEpoch,
                    claim,verifier,password,kek,guard));
            guard.run();source.verifyAll();
            return "ACTIVE";
        }finally{Arrays.fill(kek,(byte)0);}
    }

    private void run(char[] owned){
        String status="BLOCKED";
        try{
            worker.submit(()->{setup(owned);return null;}).get(product?7200:180,TimeUnit.SECONDS);
            if(activate)status=worker.submit(this::doActivation).get(product?7200:180,TimeUnit.SECONDS);
            else if(publish)status=worker.submit(this::doPublication).get(product?7200:180,TimeUnit.SECONDS);
            else{
                KanataP7AppLegacyMigrationDriver.runSigned(context,companion,worker,source,stage,password,guard,()->live.set(false));
                worker.submit(()->{
                    guard.run();source.verifyAll();
                    var root=KanataDurableTxControl.defaultControlRoot(context);
                    need(!new File(root,"head.json").exists()&&!new File(root,"installation.json").exists()
                        &&!new File(root,"generations").exists());
                    return null;
                }).get(60,TimeUnit.SECONDS);
                status="SEALED";
            }
        }catch(Exception|LinkageError denied){live.set(false);}
        finally{
            final String answer=status;
            try{
                worker.execute(()->{
                    try{if(stage!=null)stage.close();}catch(Exception refused){live.set(false);}
                    finally{
                        try{if(lock!=null)lock.close();}catch(Exception refused){live.set(false);}
                        finally{Arrays.fill(owned,'\0');password=null;verifier=null;drained.complete(null);worker.shutdown();coordinator.shutdown();
                            activity.runOnUiThread(()->finish(live.get()?answer:"BLOCKED"));}
                    }
                });
            }catch(RuntimeException refused){Arrays.fill(owned,'\0');live.set(false);activity.runOnUiThread(()->finish("BLOCKED"));}
        }
    }

    CompletableFuture<String> result(){return result;}
    boolean drained(){return drained.isDone();}
    private void finish(String answer){
        if(Looper.myLooper()!=Looper.getMainLooper()||!closed.compareAndSet(false,true))return;
        boolean resumed=activity.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED)&&!activity.isDestroyed()&&!activity.isFinishing();
        live.set(false);activity.getApplication().unregisterActivityLifecycleCallbacks(this);
        var old=dialog;dialog=null;if(old!=null&&old.isShowing())old.dismiss();
        if(!submitted){worker.shutdown();coordinator.shutdown();drained.complete(null);}
        result.complete(resumed?answer:"BLOCKED");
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
