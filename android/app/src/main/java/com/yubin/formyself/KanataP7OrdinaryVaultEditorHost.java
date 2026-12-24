package com.yubin.formyself;

import android.app.AlertDialog;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONObject;

/** Secure native add-record form for the signed ordinary rehearsal only.
 * Never displays an existing secret or bypasses biometric reveal policy.
 * Renderer can ask to open the form, and receives only a fixed result code. */
final class KanataP7OrdinaryVaultEditorHost implements DefaultLifecycleObserver,AutoCloseable {
    private final MainActivity activity;
    private final Context assets;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private final AtomicBoolean live=new AtomicBoolean(true);
    private final CompletableFuture<String> result=new CompletableFuture<>();
    private KanataP7OrdinaryNativeReadHost retiringChat;
    private KanataP7OrdinaryRotationCeremonyHost retiringRotation;
    private KanataP7OrdinaryVaultEditorHost retiringVault;
    private KanataDurableTxControl.FreshVaultEditBinding binding;
    private long se,we;
    private AlertDialog dialog;
    private EditText[] inputs;
    private Form pending;
    private record Form(String name,char[] account,char[] password,String category,boolean favorite,String extraName,char[] extraValue){
        void wipe(){Arrays.fill(account,'\0');Arrays.fill(password,'\0');Arrays.fill(extraValue,'\0');}
    }
    private KanataP7OrdinaryVaultEditorHost(MainActivity activity,Context assets,KanataP7OrdinaryNativeReadHost chat,
            KanataP7OrdinaryRotationCeremonyHost rotation,KanataP7OrdinaryVaultEditorHost vault){
        this.activity=activity;this.assets=assets;retiringChat=chat;retiringRotation=rotation;retiringVault=vault;
    }
    static KanataP7OrdinaryVaultEditorHost start(MainActivity activity,Context assets,KanataP7OrdinaryNativeReadHost chat,
            KanataP7OrdinaryRotationCeremonyHost rotation,KanataP7OrdinaryVaultEditorHost vault)throws Exception{
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(activity,assets);
        if(!KanataP7NativeChatPlugin.rehearsalBuild(activity)||Looper.myLooper()!=Looper.getMainLooper()
                ||activity.getLifecycle().getCurrentState()!=Lifecycle.State.RESUMED)throw new IOException("P7_VAULT_EDITOR_UNAVAILABLE");
        var host=new KanataP7OrdinaryVaultEditorHost(activity,assets,chat,rotation,vault);
        activity.getLifecycle().addObserver(host);
        try{host.worker.execute(host::preflight);return host;}
        catch(RuntimeException refused){host.finish(null);throw refused;}
    }
    CompletableFuture<String> result(){return result.copy();}
    boolean isDrained(){return worker.isTerminated();}
    void awaitDrained()throws Exception{
        if(!worker.awaitTermination(60,TimeUnit.SECONDS))throw new IOException("P7_VAULT_EDITOR_DRAIN");
    }
    private void preflight(){
        try{
            var chat=retiringChat;retiringChat=null;var rotation=retiringRotation;retiringRotation=null;
            var vault=retiringVault;retiringVault=null;
            if(chat!=null)chat.awaitDrained(60,TimeUnit.SECONDS);
            if(rotation!=null)rotation.awaitDrained();
            if(vault!=null)vault.awaitDrained();
            if(!live.get())throw new IOException("P7_VAULT_EDITOR_REVOKED");
            KanataSqlitePlugin.closeAdmission();long sqlite=KanataSqlitePlugin.getAdmissionBarrierEpoch();
            KanataDurableWriterCoordinator.closeAdmission();long writer=KanataDurableWriterCoordinator.getBarrierEpoch();
            KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
            var pinned=KanataDurableTxControl.freshNativeVaultEditBinding(activity,assets,sqlite,writer,live::get);
            if(!pinned.canEdit())throw new IOException("P7_VAULT_EDITOR_UNAVAILABLE");
            main.post(()->{
                if(!foreground()){finish(null);return;}
                binding=pinned;se=sqlite;we=writer;showForm();
            });
        }catch(Exception|LinkageError refused){main.post(()->finish(null));}
    }
    private boolean foreground(){
        return Looper.myLooper()==Looper.getMainLooper()&&live.get()&&!activity.isFinishing()
                &&!activity.isDestroyed()&&activity.getLifecycle().getCurrentState()==Lifecycle.State.RESUMED;
    }
    private EditText field(LinearLayout layout,String hint,boolean secret,int length){
        var input=new EditText(activity);input.setHint(hint);input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT|(secret?InputType.TYPE_TEXT_VARIATION_PASSWORD:InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS));
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(length)});
        input.setImportantForAutofill(android.view.View.IMPORTANT_FOR_AUTOFILL_NO);
        input.setSaveEnabled(false);layout.addView(input);return input;
    }
    private void showForm(){
        try{
            var layout=new LinearLayout(activity);layout.setOrientation(LinearLayout.VERTICAL);layout.setPadding(24,8,24,8);
            inputs=new EditText[]{field(layout,"软件或网站名称",false,256),field(layout,"账号",false,1024),
                    field(layout,"新记录密码",true,1024),field(layout,"分类（留空为未分类）",false,20),
                    field(layout,"扩展字段名称",false,256),field(layout,"扩展字段内容",true,1024)};
            var favorite=new CheckBox(activity);favorite.setText("收藏");layout.addView(favorite);
            var scroll=new ScrollView(activity);scroll.addView(layout);
            dialog=new AlertDialog.Builder(activity).setTitle("新增原生密码记录").setView(scroll)
                    .setPositiveButton("验证并保存",(d,w)->submitForm(favorite.isChecked()))
                    .setNegativeButton("取消",(d,w)->finish(null)).setOnCancelListener(d->finish(null)).create();
            if(dialog.getWindow()!=null)dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            dialog.show();
        }catch(RuntimeException refused){finish(null);}
    }
    private static char[] copy(EditText input){
        var value=input.getText();char[] chars=new char[value.length()];value.getChars(0,value.length(),chars,0);return chars;
    }
    private void clearInputs(){
        if(inputs!=null){for(var input:inputs)input.getText().clear();inputs=null;}
    }
    private void submitForm(boolean favorite){
        if(!foreground()||inputs==null){finish(null);return;}
        String name=inputs[0].getText().toString().trim(),category=inputs[3].getText().toString().trim(),
                extra=inputs[4].getText().toString().trim();
        if(name.isEmpty()||(extra.isEmpty()&&inputs[5].length()!=0)){finish(null);return;}
        pending=new Form(name,copy(inputs[1]),copy(inputs[2]),category.isEmpty()?KanataP7NativeVaultSnapshot.DEFAULT_CATEGORY:category,
                favorite,extra,copy(inputs[5]));
        clearInputs();
        try{dialog=KanataNativePasswordDialog.show(activity,"验证主密码以保存记录",borrowed->{
            if(!foreground()||borrowed.length<4||borrowed.length>1024){finish(null);return;}
            var form=pending;pending=null;char[] password=borrowed.clone();
            try{worker.execute(()->save(form,password));}
            catch(RuntimeException refused){form.wipe();Arrays.fill(password,'\0');finish(null);}
        },()->finish(null));}catch(RuntimeException refused){finish(null);}
    }
    private void save(Form form,char[] password){
        String outcome=null;
        try{
            if(!live.get())throw new IOException("P7_VAULT_EDITOR_REVOKED");
            String id=UUID.randomUUID().toString();
            var fields=new JSONArray();
            if(!form.extraName.isEmpty())fields.put(new JSONObject().put("fieldName",form.extraName).put("fieldValue",new String(form.extraValue)));
            var record=new JSONObject().put("id",id).put("appName",form.name).put("account",new String(form.account))
                    .put("password",new String(form.password)).put("category",form.category).put("favorite",form.favorite).put("extraFields",fields);
            var edit=new KanataP7NativeVaultSnapshot.Edit(KanataP7NativeVaultSnapshot.EditKind.ADD_RECORD,id,record);
            var progress=KanataDurableTxControl.editFreshNativeVaultRehearsal(activity,assets,password,List.of(edit),se,we,live::get,
                    binding.head(),binding.revision(),KanataDurableTxControl.FreshVaultAppendCut.COMPLETE);
            if(progress.completed())outcome="SAVED";
        }catch(Exception|LinkageError refused){
            // No replay, rollback guess, hidden secret disclosure or writer admission.
        }finally{
            form.wipe();Arrays.fill(password,'\0');String done=outcome;main.post(()->finish(done));
        }
    }
    private void finish(String outcome){
        if(!live.compareAndSet(true,false))return;
        clearInputs();if(pending!=null){pending.wipe();pending=null;}
        activity.getLifecycle().removeObserver(this);
        if(dialog!=null){dialog.dismiss();dialog=null;}
        worker.shutdown();result.complete(outcome);
    }
    @Override public void onPause(LifecycleOwner owner){finish(null);}
    @Override public void onDestroy(LifecycleOwner owner){finish(null);}
    @Override public void close(){if(Looper.myLooper()==Looper.getMainLooper())finish(null);else main.post(()->finish(null));}
}
