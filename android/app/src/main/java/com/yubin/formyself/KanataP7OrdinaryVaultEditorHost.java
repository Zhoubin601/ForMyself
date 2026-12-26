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

/** Secure native record management for the signed ordinary rehearsal only.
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
    private final boolean manage;
    private final boolean product;
    private char[] pendingReplacement;
    private androidx.biometric.BiometricPrompt biometric;
    private boolean revealed;
    private final Runnable revealDeadline=()->finish(revealed?"VIEWED":null);
    private long biometricUntil;
    private record Entry(String id,String label) {}
    private record Form(String name,char[] account,char[] password,String category,boolean favorite,String extraName,char[] extraValue){
        void wipe(){Arrays.fill(account,'\0');Arrays.fill(password,'\0');Arrays.fill(extraValue,'\0');}
    }
    private KanataP7OrdinaryVaultEditorHost(MainActivity activity,Context assets,KanataP7OrdinaryNativeReadHost chat,
            KanataP7OrdinaryRotationCeremonyHost rotation,KanataP7OrdinaryVaultEditorHost vault,boolean manage){
        this.activity=activity;this.assets=assets;retiringChat=chat;retiringRotation=rotation;retiringVault=vault;this.manage=manage;this.product=KanataP7NativeChatPlugin.productBuild(activity)&&assets==activity.getApplicationContext();
    }
    static KanataP7OrdinaryVaultEditorHost start(MainActivity activity,Context assets,KanataP7OrdinaryNativeReadHost chat,
            KanataP7OrdinaryRotationCeremonyHost rotation,KanataP7OrdinaryVaultEditorHost vault)throws Exception{
        return start(activity,assets,chat,rotation,vault,false);
    }
    static KanataP7OrdinaryVaultEditorHost start(MainActivity activity,Context assets,KanataP7OrdinaryNativeReadHost chat,
            KanataP7OrdinaryRotationCeremonyHost rotation,KanataP7OrdinaryVaultEditorHost vault,boolean manage)throws Exception{
        boolean product=KanataP7NativeChatPlugin.productBuild(activity)&&assets==activity.getApplicationContext();
        if(!product)KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(activity,assets);
        if((!product&&!KanataP7NativeChatPlugin.rehearsalBuild(activity))||Looper.myLooper()!=Looper.getMainLooper()
                ||activity.getLifecycle().getCurrentState()!=Lifecycle.State.RESUMED)throw new IOException("P7_VAULT_EDITOR_UNAVAILABLE");
        var host=new KanataP7OrdinaryVaultEditorHost(activity,assets,chat,rotation,vault,manage);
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
            var pinned=product?KanataDurableTxControl.productVaultEditBinding(activity.getApplicationContext(),sqlite,writer,live::get):
                    KanataDurableTxControl.freshNativeVaultEditBinding(activity,assets,sqlite,writer,live::get);
            if(!pinned.canEdit())throw new IOException("P7_VAULT_EDITOR_UNAVAILABLE");
            main.post(()->{
                if(!foreground()){finish(null);return;}
                binding=pinned;se=sqlite;we=writer;if(manage)authenticateList();else showForm();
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
    // Authenticate before a native list is shown. Only non-secret labels and
    // exact IDs cross from worker to native dialog; password buffers are wiped.
    private void authenticateList(){
        try{dialog=KanataNativePasswordDialog.show(activity,"验证主密码以管理记录",borrowed->{
            if(!foreground()||borrowed.length<4||borrowed.length>1024){finish(null);return;}
            char[] password=borrowed.clone();
            try{worker.execute(()->loadEntries(password));}
            catch(RuntimeException refused){Arrays.fill(password,'\0');finish(null);}
        },()->finish(null));}catch(RuntimeException refused){finish(null);}
    }
    private void loadEntries(char[] password){
        try{
            var entries=new java.util.ArrayList<Entry>();
            readSnapshot(password,plain->{
                var records=new JSONObject(new String(plain,java.nio.charset.StandardCharsets.UTF_8)).getJSONArray("records");
                for(int i=0;i<records.length();i++){
                    var r=records.getJSONObject(i);entries.add(new Entry(r.getString("id"),
                            (i+1)+". "+r.getString("appName")+"（"+r.getString("category")+"）"));
                }
            });
            main.post(()->{if(foreground())showEntries(entries);else finish(null);});
        }catch(Exception|LinkageError refused){main.post(()->finish(null));}
        finally{Arrays.fill(password,'\0');}
    }
    private void secureShow(AlertDialog next){
        dialog=next;
        if(dialog.getWindow()!=null)dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
    }
    private void showEntries(java.util.List<Entry> entries){
        if(entries.isEmpty()){finish(null);return;}
        try{
            var labels=entries.stream().map(Entry::label).toArray(String[]::new);
            secureShow(new AlertDialog.Builder(activity).setTitle("选择要管理的密码记录")
                    .setItems(labels,(d,index)->{if(foreground())showRecordActions(entries.get(index));else finish(null);})
                    .setNegativeButton("取消",(d,w)->finish(null)).setOnCancelListener(d->finish(null)).create());
        }catch(RuntimeException refused){finish(null);}
    }
    private void showRecordActions(Entry entry){
        try{
            secureShow(new AlertDialog.Builder(activity).setTitle("管理选中记录")
                    .setItems(product?new String[]{"修改密码","切换收藏","删除记录","查看密码"}:new String[]{"修改密码","切换收藏","删除记录"},(d,index)->{
                        if(!foreground()){finish(null);return;}
                        if(index==0)showReplacement(entry);
                        else if(index==1)authenticateChange(entry,KanataP7NativeVaultSnapshot.EditKind.TOGGLE_FAVORITE);
                        else if(index==2)confirmDelete(entry);
                        else if(product&&index==3)authenticateReveal(entry);
                        else finish(null);
                    }).setNegativeButton("取消",(d,w)->finish(null)).setOnCancelListener(d->finish(null)).create());
        }catch(RuntimeException refused){finish(null);}
    }
    private void showReplacement(Entry entry){
        try{
            var layout=new LinearLayout(activity);layout.setOrientation(LinearLayout.VERTICAL);layout.setPadding(24,8,24,8);
            inputs=new EditText[]{field(layout,"替换密码（不会显示旧密码）",true,1024)};
            var scroll=new ScrollView(activity);scroll.addView(layout);
            secureShow(new AlertDialog.Builder(activity).setTitle("修改选中记录密码").setView(scroll)
                    .setPositiveButton("验证并保存",(d,w)->{
                        if(!foreground()||inputs==null){finish(null);return;}
                        pendingReplacement=copy(inputs[0]);clearInputs();
                        authenticateChange(entry,KanataP7NativeVaultSnapshot.EditKind.UPDATE_RECORD);
                    }).setNegativeButton("取消",(d,w)->finish(null)).setOnCancelListener(d->finish(null)).create());
        }catch(RuntimeException refused){finish(null);}
    }
    private void confirmDelete(Entry entry){
        try{
            secureShow(new AlertDialog.Builder(activity).setTitle("确认删除选中记录").setMessage(entry.label)
                    .setPositiveButton("确认删除",(d,w)->authenticateChange(entry,KanataP7NativeVaultSnapshot.EditKind.DELETE_RECORD))
                    .setNegativeButton("取消",(d,w)->finish(null)).setOnCancelListener(d->finish(null)).create());
        }catch(RuntimeException refused){finish(null);}
    }
    private void authenticateChange(Entry entry,KanataP7NativeVaultSnapshot.EditKind kind){
        if(!foreground()){finish(null);return;}
        try{dialog=KanataNativePasswordDialog.show(activity,"再次验证主密码以提交修改",borrowed->{
            if(!foreground()||borrowed.length<4||borrowed.length>1024){finish(null);return;}
            char[] password=borrowed.clone(),replacement=pendingReplacement;pendingReplacement=null;
            try{worker.execute(()->saveChange(entry,kind,password,replacement));}
            catch(RuntimeException refused){Arrays.fill(password,'\0');if(replacement!=null)Arrays.fill(replacement,'\0');finish(null);}
        },()->finish(null));}catch(RuntimeException refused){finish(null);}
    }
    private void saveChange(Entry entry,KanataP7NativeVaultSnapshot.EditKind kind,char[] password,char[] replacement){
        String outcome=null;
        try{
            if(!live.get())throw new IOException("P7_VAULT_EDITOR_REVOKED");
            var exact=new java.util.concurrent.atomic.AtomicReference<JSONObject>();
            // Authenticate again against the exact list revision and preserve
            // every other field when changing a password. No retry on CAS loss.
            readSnapshot(password,plain->{
                var records=new JSONObject(new String(plain,java.nio.charset.StandardCharsets.UTF_8)).getJSONArray("records");
                for(int i=0;i<records.length();i++){
                    var r=records.getJSONObject(i);
                    if(entry.id.equals(r.getString("id"))){
                        if(kind==KanataP7NativeVaultSnapshot.EditKind.UPDATE_RECORD){
                            if(replacement==null)throw new IOException("P7_VAULT_EDITOR_INPUT");
                            r.put("password",new String(replacement));exact.set(r);
                        }else exact.set(new JSONObject());
                        return;
                    }
                }
                throw new IOException("P7_VAULT_EDITOR_RECORD_CHANGED");
            });
            if(exact.get()==null)throw new IOException("P7_VAULT_EDITOR_RECORD_CHANGED");
            var edit=new KanataP7NativeVaultSnapshot.Edit(kind,entry.id,
                    kind==KanataP7NativeVaultSnapshot.EditKind.UPDATE_RECORD?exact.get():null);
            if(saveEdit(password,edit))outcome="SAVED";
        }catch(Exception|LinkageError refused){
        }finally{
            Arrays.fill(password,'\0');if(replacement!=null)Arrays.fill(replacement,'\0');
            String done=outcome;main.post(()->finish(done));
        }
    }
    // Match the existing Vault's independent strong biometric requirement.
    // Native-only, per-operation AndroidKeyStore proof; no device PIN fallback
    // or renderer-visible secret. An expired/revoked host cannot reveal.
    private void authenticateReveal(Entry entry){
        if(!product||!foreground()){finish(null);return;}
        try{
            final int strong=androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG;
            if(androidx.biometric.BiometricManager.from(activity).canAuthenticate(strong)!=androidx.biometric.BiometricManager.BIOMETRIC_SUCCESS){finish(null);return;}
            String alias="ForMyself.P7.ProductVaultBiometric.v1";
            var store=java.security.KeyStore.getInstance("AndroidKeyStore");store.load(null);
            if(!store.containsAlias(alias)){
                var generator=javax.crypto.KeyGenerator.getInstance(android.security.keystore.KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
                var builder=new android.security.keystore.KeyGenParameterSpec.Builder(alias,android.security.keystore.KeyProperties.PURPOSE_ENCRYPT)
                        .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setUserAuthenticationRequired(true).setInvalidatedByBiometricEnrollment(true);
                if(android.os.Build.VERSION.SDK_INT>=30)builder.setUserAuthenticationParameters(0,android.security.keystore.KeyProperties.AUTH_BIOMETRIC_STRONG);
                else builder.setUserAuthenticationValidityDurationSeconds(-1);
                generator.init(builder.build());generator.generateKey();
            }
            var cipher=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(javax.crypto.Cipher.ENCRYPT_MODE,(javax.crypto.SecretKey)store.getKey(alias,null));
            biometric=new androidx.biometric.BiometricPrompt(activity,main::post,new androidx.biometric.BiometricPrompt.AuthenticationCallback(){
                int failures;
                @Override public void onAuthenticationError(int code,CharSequence message){finish(null);}
                @Override public void onAuthenticationFailed(){if(++failures>=3)finish(null);}
                @Override public void onAuthenticationSucceeded(androidx.biometric.BiometricPrompt.AuthenticationResult result){
                    byte[] proof=null;
                    try{
                        if(!foreground()||result.getCryptoObject()==null||result.getCryptoObject().getCipher()!=cipher){finish(null);return;}
                        proof=cipher.doFinal(new byte[]{0});biometric=null;
                        biometricUntil=android.os.SystemClock.elapsedRealtime()+30_000;
                        main.postDelayed(revealDeadline,30_000);promptRevealPassword(entry);
                    }catch(Exception refused){finish(null);}
                    finally{if(proof!=null)Arrays.fill(proof,(byte)0);}
                }
            });
            biometric.authenticate(new androidx.biometric.BiometricPrompt.PromptInfo.Builder().setTitle("密码库安全验证")
                    .setSubtitle("独立生物识别验证").setAllowedAuthenticators(strong).setNegativeButtonText("取消").build(),
                    new androidx.biometric.BiometricPrompt.CryptoObject(cipher));
        }catch(Exception|LinkageError refused){finish(null);}
    }
    private void promptRevealPassword(Entry entry){
        if(!foreground()||android.os.SystemClock.elapsedRealtime()>=biometricUntil){finish(null);return;}
        try{
            dialog=KanataNativePasswordDialog.show(activity,"再次验证主密码以查看密码",borrowed->{
                if(!foreground()||android.os.SystemClock.elapsedRealtime()>=biometricUntil){finish(null);return;}
                char[] password=borrowed.clone();
                try{worker.execute(()->reveal(entry,password));}catch(RuntimeException refused){Arrays.fill(password,'\0');finish(null);}
            },()->finish(null));
        }catch(RuntimeException refused){finish(null);}
    }
    private void reveal(Entry entry,char[] password){
        final java.util.concurrent.atomic.AtomicReference<char[]> secret=new java.util.concurrent.atomic.AtomicReference<>();
        try{
            readSnapshot(password,plain->{
                var records=new JSONObject(new String(plain,java.nio.charset.StandardCharsets.UTF_8)).getJSONArray("records");
                for(int i=0;i<records.length();i++){var record=records.getJSONObject(i);if(entry.id.equals(record.getString("id"))){
                    secret.set(record.getString("password").toCharArray());return;
                }}
                throw new IOException("P7_VAULT_EDITOR_RECORD_CHANGED");
            });
            char[] found=secret.getAndSet(null);
            if(found==null)throw new IOException("P7_VAULT_EDITOR_RECORD_CHANGED");
            main.post(()->{
                try{
                    if(!foreground()||android.os.SystemClock.elapsedRealtime()>=biometricUntil){finish(null);return;}
                    var text=new android.widget.TextView(activity);text.setTextIsSelectable(false);text.setPadding(24,24,24,24);
                    text.setText(new String(found));
                    secureShow(new AlertDialog.Builder(activity).setTitle("密码（自动隐藏）").setView(text)
                            .setPositiveButton("关闭",(d,w)->finish("VIEWED")).setOnCancelListener(d->finish("VIEWED")).create());
                    revealed=true;
                }catch(RuntimeException refused){finish(null);}
                finally{Arrays.fill(found,'\0');}
            });
        }catch(Exception|LinkageError refused){main.post(()->finish(null));}
        finally{Arrays.fill(password,'\0');char[] leftover=secret.getAndSet(null);if(leftover!=null)Arrays.fill(leftover,'\0');}
    }

    private void readSnapshot(char[] password,KanataDurableTxControl.FreshVaultRead reader)throws Exception{
        if(!product){KanataDurableTxControl.readFreshVaultEditSnapshot(activity,assets,password,se,we,live::get,binding.head(),binding.revision(),reader);return;}
        try(var session=KanataDurableTxControl.openAppOwnedProductSession(activity.getApplicationContext(),password,se,we,live::get)){
            if(session==null)throw new IOException("P7_VAULT_EDITOR_AUTH");
            session.readProductVault(password,binding.head(),binding.revision(),reader);
        }
    }
    private boolean saveEdit(char[] password,KanataP7NativeVaultSnapshot.Edit edit)throws Exception{
        if(!product)return KanataDurableTxControl.editFreshNativeVaultRehearsal(activity,assets,password,List.of(edit),se,we,live::get,
                binding.head(),binding.revision(),KanataDurableTxControl.FreshVaultAppendCut.COMPLETE).completed();
        try(var session=KanataDurableTxControl.openAppOwnedProductSession(activity.getApplicationContext(),password,se,we,live::get)){
            if(session==null)throw new IOException("P7_VAULT_EDITOR_AUTH");
            session.editProductVault(password,binding.head(),binding.revision(),List.of(edit));return true;
        }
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
            if(saveEdit(password,edit))outcome="SAVED";
        }catch(Exception|LinkageError refused){
            // No replay, rollback guess, hidden secret disclosure or writer admission.
        }finally{
            form.wipe();Arrays.fill(password,'\0');String done=outcome;main.post(()->finish(done));
        }
    }
    private void finish(String outcome){
        if(!live.compareAndSet(true,false))return;
        main.removeCallbacks(revealDeadline);biometricUntil=0;
        if(biometric!=null){var prompt=biometric;biometric=null;prompt.cancelAuthentication();}
        clearInputs();if(pending!=null){pending.wipe();pending=null;}
        if(pendingReplacement!=null){Arrays.fill(pendingReplacement,'\0');pendingReplacement=null;}
        activity.getLifecycle().removeObserver(this);
        if(dialog!=null){dialog.dismiss();dialog=null;}
        worker.shutdown();result.complete(outcome);
    }
    @Override public void onPause(LifecycleOwner owner){finish(null);}
    @Override public void onDestroy(LifecycleOwner owner){finish(null);}
    @Override public void close(){if(Looper.myLooper()==Looper.getMainLooper())finish(null);else main.post(()->finish(null));}
}
