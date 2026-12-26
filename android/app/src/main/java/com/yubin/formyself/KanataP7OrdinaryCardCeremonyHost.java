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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Native two-auth card picker ceremony for the signed ordinary rehearsal.
 * No WebView credentials, bytes, URI, path or automatic retry. A single native
 * system picker pause is the only lifecycle exception. Release remains vetoed.
 * This class is not registered as a plugin or production entry. */
final class KanataP7OrdinaryCardCeremonyHost implements DefaultLifecycleObserver, AutoCloseable {
    private enum Phase { PREPARING, FIRST_AUTH, PINNING, PICKER, SECOND_AUTH, COMMITTING, CLOSED }
    private final MainActivity activity;
    private final Context assets;
    private final KanataP7NativeChatPlugin.CardAdmission admission;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private final CompletableFuture<KanataP7NativeCardImportRehearsal.Receipt> result=new CompletableFuture<>();
    private final AtomicBoolean live=new AtomicBoolean(true),foreground=new AtomicBoolean(true);
    private Phase phase=Phase.PREPARING;
    private long se,we;
    private boolean pickerPaused, pickerReturned;
    private AlertDialog dialog;
    private KanataP7OrdinarySafCardSelection picker;
    private KanataP7OrdinaryCardCeremonyHost(MainActivity activity,Context assets,KanataP7NativeChatPlugin.CardAdmission admission){
        this.activity=activity;this.assets=assets;this.admission=admission;
    }

    static KanataP7OrdinaryCardCeremonyHost start(MainActivity activity,Context assets)throws Exception{
        return start(activity,assets,null);
    }
    static KanataP7OrdinaryCardCeremonyHost start(MainActivity activity,Context assets,KanataP7NativeChatPlugin.CardAdmission admission)throws Exception{
        boolean product=KanataP7NativeChatPlugin.productBuild(activity)&&assets==activity.getApplicationContext();
        if(!product)KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(activity,assets);
        if((!product&&!KanataP7NativeChatPlugin.rehearsalBuild(activity))||Looper.myLooper()!=Looper.getMainLooper()
                ||activity.getLifecycle().getCurrentState()!=Lifecycle.State.RESUMED)throw refused();
        var ceremony=new KanataP7OrdinaryCardCeremonyHost(activity,assets,admission);
        activity.getLifecycle().addObserver(ceremony);
        try{ceremony.worker.execute(ceremony::preflight);return ceremony;}
        catch(RuntimeException e){ceremony.finish(null);throw e;}
    }
    CompletableFuture<KanataP7NativeCardImportRehearsal.Receipt> result(){return result.copy();}
    boolean isDrained(){return worker.isTerminated();}
    void awaitDrained()throws Exception{
        if(!worker.awaitTermination(60,TimeUnit.SECONDS))throw refused();
    }
    private boolean current(){return live.get()&&foreground.get()&&(admission==null||admission.active());}
    private boolean currentMain(){return Looper.myLooper()==Looper.getMainLooper()&&current()
            &&!activity.isFinishing()&&!activity.isDestroyed()&&activity.getLifecycle().getCurrentState()==Lifecycle.State.RESUMED;}
    private void preflight(){
        try{
            if(admission!=null)admission.awaitDrained();
            if(!current())throw refused();
            // Existing general writers remain vetoed. No native command host
            // may be retained by the caller when this ceremony is started.
            KanataSqlitePlugin.closeAdmission();long sqlite=KanataSqlitePlugin.getAdmissionBarrierEpoch();
            KanataDurableWriterCoordinator.closeAdmission();long writer=KanataDurableWriterCoordinator.getBarrierEpoch();
            KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
            var state=KanataDurableTxControl.probe(activity,KanataDurableTxControl.defaultControlRoot(activity),null,null);
            if(!(KanataP7NativeChatPlugin.productBuild(activity)
                    ?KanataDurableTxControl.isAppOwnedProductReady(activity.getApplicationContext(),state)
                    :KanataDurableTxControl.isPortableBackupRehearsal(activity,assets,state))||!current())throw refused();
            main.post(()->{
                if(!currentMain()||phase!=Phase.PREPARING){finish(null);return;}
                se=sqlite;we=writer;firstAuth();
            });
        }catch(Exception|LinkageError e){main.post(()->finish(null));}
    }
    private void firstAuth(){
        phase=Phase.FIRST_AUTH;
        try{dialog=KanataNativePasswordDialog.show(activity,"验证主密码以选择角色卡",borrowed->{
            if(!currentMain()||phase!=Phase.FIRST_AUTH||borrowed.length<4||borrowed.length>1024){finish(null);return;}
            char[] password=borrowed.clone();phase=Phase.PINNING;
            try{worker.execute(()->capture(password));}
            catch(RuntimeException e){Arrays.fill(password,'\0');finish(null);}
        },()->finish(null));}catch(RuntimeException e){finish(null);}
    }
    private void capture(char[] password){
        try{
            var pin=KanataP7OrdinarySafCardSelection.capture(activity,assets,password,se,we,this::current);
            main.post(()->launch(pin));
        }catch(Exception|LinkageError e){main.post(()->finish(null));}
        finally{Arrays.fill(password,'\0');}
    }
    private void launch(KanataP7OrdinarySafCardSelection.Pin pin){
        if(!currentMain()||phase!=Phase.PINNING){finish(null);return;}
        phase=Phase.PICKER;
        try{
            picker=KanataP7OrdinarySafCardSelection.launch(activity,assets,pin);
            picker.selectedNativeDocument().whenComplete((accepted,error)->main.post(()->{
                if(!live.get()||phase!=Phase.PICKER)return;
                if(error!=null||!Boolean.TRUE.equals(accepted)){finish(null);return;}
                pickerReturned=true;maybeSecondAuth();
            }));
        }catch(Exception|LinkageError e){finish(null);}
    }
    private void maybeSecondAuth(){
        if(!live.get()||phase!=Phase.PICKER||!pickerReturned||!pickerPaused||!currentMain())return;
        phase=Phase.SECOND_AUTH;
        try{dialog=KanataNativePasswordDialog.show(activity,"再次验证主密码以导入选中角色卡",borrowed->{
            if(!currentMain()||phase!=Phase.SECOND_AUTH||borrowed.length<4||borrowed.length>1024){finish(null);return;}
            char[] password=borrowed.clone();phase=Phase.COMMITTING;
            var selected=picker;
            try{worker.execute(()->commit(selected,password));}
            catch(RuntimeException e){Arrays.fill(password,'\0');finish(null);}
        },()->finish(null));}catch(RuntimeException e){finish(null);}
    }
    private void commit(KanataP7OrdinarySafCardSelection selected,char[] password){
        KanataP7NativeCardImportRehearsal.Receipt receipt=null;
        long started=android.os.SystemClock.elapsedRealtime();
        android.util.Log.i("P7CardStage","stage=CEREMONY_COMMIT_START");
        try{if(current()&&selected!=null)receipt=selected.complete(password,se,we);}
        catch(Exception|LinkageError e){android.util.Log.i("P7CardStage","stage=CEREMONY_COMMIT_REFUSED");}
        finally{Arrays.fill(password,'\0');}
        android.util.Log.i("P7CardStage","stage="+(receipt==null?"CEREMONY_NO_RECEIPT":"CEREMONY_COMMIT_DONE")
                +" elapsedMs="+(android.os.SystemClock.elapsedRealtime()-started));
        var exact=receipt;
        main.post(()->finish(currentMain()&&phase==Phase.COMMITTING?exact:null));
    }
    private void finish(KanataP7NativeCardImportRehearsal.Receipt receipt){
        if(!live.compareAndSet(true,false))return;
        foreground.set(false);phase=Phase.CLOSED;activity.getLifecycle().removeObserver(this);
        if(dialog!=null){dialog.dismiss();dialog=null;}
        if(picker!=null){picker.close();picker=null;}
        worker.shutdown();result.complete(receipt);
    }
    // The explicit system picker pause never authorizes a second pause. An
    // accepted native result and actual foreground return are both required.
    @Override public void onPause(LifecycleOwner owner){
        foreground.set(false);
        if(phase==Phase.PICKER&&!pickerPaused){pickerPaused=true;return;}
        finish(null);
    }
    @Override public void onResume(LifecycleOwner owner){
        if(live.get()){foreground.set(true);main.post(this::maybeSecondAuth);}
    }
    @Override public void onDestroy(LifecycleOwner owner){finish(null);}
    @Override public void close(){
        if(Looper.myLooper()==Looper.getMainLooper())finish(null);
        else main.post(()->finish(null));
    }
    private static IOException refused(){return new IOException("P7_CARD_CEREMONY_REFUSED");}
}
