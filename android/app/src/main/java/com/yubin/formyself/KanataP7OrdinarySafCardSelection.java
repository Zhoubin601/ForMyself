package com.yubin.formyself;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/** Signed disposable ordinary-package card selection. Only the bounded
 * synthetic JSON/PNG rehearsal is supported. Native owns the picker grant,
 * reacquires Auth, and checks the same pre-picker HEAD and DB image at write
 * admission. No bridge registration, renderer URI/bytes/password or grant
 * persistence. Not a production activation path. */
final class KanataP7OrdinarySafCardSelection implements DefaultLifecycleObserver, AutoCloseable {
    private static final int MAX_BYTES=8*1024*1024;
    private static final String DOWNLOADS="com.android.providers.downloads.documents";
    record Pin(String head,String database) {
        Pin {
            if(head==null||database==null||!head.matches("[0-9a-f]{64}")||!database.matches("[0-9a-f]{64}"))
                throw new IllegalArgumentException("P7_CARD_PIN_REFUSED");
        }
    }
    private record Metadata(String name,String type){}
    private final MainActivity host;
    private final Context assets;
    private final Pin pin;
    private final String pickerPackage;
    private final KanataP7OwnedRestoreDocument custody;
    private final AtomicBoolean live=new AtomicBoolean(true),foreground=new AtomicBoolean(true),claimed=new AtomicBoolean(false);
    private final AtomicReference<KanataP7BoundedDocumentInput.OwnerGuard> grant=new AtomicReference<>();
    private final CompletableFuture<Boolean> selected=new CompletableFuture<>();
    private ActivityResultLauncher<Intent> launcher;

    private KanataP7OrdinarySafCardSelection(MainActivity host,Context assets,Pin pin,String pkg){
        this.host=host;this.assets=assets;this.pin=pin;this.pickerPackage=pkg;
        // Reuse the native one-shot document custody primitive, not any restore
        // parser, authorization or write command.
        custody=new KanataP7OwnedRestoreDocument(host,uri->DOWNLOADS.equals(uri.getAuthority()));
    }
    private static boolean productIdentity(Context context,Context assets){
        return KanataP7NativeChatPlugin.productBuild(context)&&assets==context.getApplicationContext();
    }
    private static boolean ready(Context context,Context assets,KanataDurableTxControl.AuthoritativeState state)throws Exception{
        return productIdentity(context,assets)?KanataDurableTxControl.isAppOwnedProductReady(context.getApplicationContext(),state):
                KanataDurableTxControl.isPortableBackupRehearsal(context,assets,state);
    }
    private static KanataDurableTxControl.NativeReplySession open(Context context,Context assets,KanataDurableTxControl.AuthoritativeState state,
            char[] password,long se,long we,BooleanSupplier current)throws Exception{
        return productIdentity(context,assets)?KanataDurableTxControl.openAppOwnedProductSession(context.getApplicationContext(),password,se,we,current):
                KanataDurableTxControl.openPortableBackupRehearsal(context,assets,state,password,se,we,current);
    }
    static Pin capture(Context context,Context assets,char[] password,long se,long we,BooleanSupplier foreground)throws Exception{
        if(!productIdentity(context,assets))KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        if(Looper.myLooper()==Looper.getMainLooper()||foreground==null||!foreground.getAsBoolean())throw refused();
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var state=KanataDurableTxControl.probe(context,root,null,null);
        if(!ready(context,assets,state))throw refused();
        var pin=new Pin(state.headRecord.recordDigest,KanataDurableTxControl.sha256FileHex(
                KanataDurableTxControl.generationDbFile(root,state.headRecord.activeGenerationId)));
        try(var session=open(context,assets,state,password,se,we,foreground)){
            if(session==null||!Boolean.TRUE.equals(session.backupPinned(pin.head(),pin.database(),(db,guard)->{
                guard.check();return Boolean.TRUE;
            })))throw refused();
        }
        return pin;
    }
    static KanataP7OrdinarySafCardSelection launch(MainActivity host,Context assets,Pin pin)throws Exception{
        boolean product=productIdentity(host,assets);
        if(!product)KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(host,assets);
        if((!product&&!KanataP7NativeChatPlugin.rehearsalBuild(host))||pin==null||Looper.myLooper()!=Looper.getMainLooper()
                ||host.getLifecycle().getCurrentState()!=Lifecycle.State.RESUMED)throw refused();
        var intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .putExtra(DocumentsContract.EXTRA_INITIAL_URI,DocumentsContract.buildRootUri(DOWNLOADS,"downloads"));
        var resolved=host.getPackageManager().resolveActivity(intent,PackageManager.MATCH_DEFAULT_ONLY);
        if(resolved==null||resolved.activityInfo==null)throw refused();
        String pkg=resolved.activityInfo.packageName;
        if(!("com.android.documentsui".equals(pkg)||"com.google.android.documentsui".equals(pkg))
                ||(resolved.activityInfo.applicationInfo.flags&(ApplicationInfo.FLAG_SYSTEM|ApplicationInfo.FLAG_UPDATED_SYSTEM_APP))==0)throw refused();
        var owner=new KanataP7OrdinarySafCardSelection(host,assets,pin,pkg);
        owner.custody.onForeground();var ticket=owner.custody.begin();
        host.getLifecycle().addObserver(owner);
        try{
            owner.launcher=host.getActivityResultRegistry().register("p7-card-"+UUID.randomUUID(),
                    new ActivityResultContracts.StartActivityForResult(),result->{
                        if(!owner.live.get()||owner.selected.isDone()){owner.custody.close();owner.foreground.set(false);return;}
                        owner.selected.complete(owner.custody.acceptResult(ticket,result.getResultCode(),result.getData()));
                    });
            owner.launcher.launch(intent.setPackage(pkg));return owner;
        }catch(Exception|LinkageError e){owner.close();throw e;}
    }
    String pickerPackage(){return pickerPackage;}
    CompletableFuture<Boolean> selectedNativeDocument(){return selected.copy();}
    private boolean current(long se,long we){
        return live.get()&&foreground.get()&&KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(se)
                &&KanataDurableWriterCoordinator.isClosedAndDrainedAt(we);
    }
    private boolean authorized(long se,long we){
        if(!current(se,we))return false;
        try{var owner=grant.get();if(owner!=null)owner.assertCurrent();return true;}
        catch(IOException e){return false;}
    }
    private Metadata metadata(Uri uri){
        try(var row=host.getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE},null,null,null)){
            if(row==null||!row.moveToFirst())return null;
            String name=row.getString(row.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME));
            int size=row.getColumnIndexOrThrow(OpenableColumns.SIZE);
            String type=host.getContentResolver().getType(uri);
            boolean validName=name!=null&&(productIdentity(host,assets)
                    ?name.length()<=200&&!name.contains("/")&&!name.contains("\\")&&name.chars().noneMatch(Character::isISOControl)
                        &&(name.endsWith(".json")||name.endsWith(".png"))
                    :name.matches("p7-card-[a-zA-Z0-9-]{1,100}\\.(json|png)"));
            if(!validName||row.isNull(size)
                    ||row.getLong(size)<1||row.getLong(size)>MAX_BYTES||row.moveToNext()
                    ||!(name.endsWith(".png")?"image/png".equals(type):"application/json".equals(type)))return null;
            return new Metadata(name,type);
        }catch(RuntimeException e){return null;}
    }
    KanataP7NativeCardImportRehearsal.Receipt complete(char[] password,long se,long we)throws Exception{
        if(Looper.myLooper()==Looper.getMainLooper()||!Boolean.TRUE.equals(selected.getNow(false))||!current(se,we)
                ||!claimed.compareAndSet(false,true))throw refused();
        var answer=new AtomicReference<KanataP7NativeCardImportRehearsal.Receipt>();
        var meta=new AtomicReference<Metadata>();
        try{
            var root=KanataDurableTxControl.defaultControlRoot(host);var state=KanataDurableTxControl.probe(host,root,null,null);
            if(!ready(host,assets,state)||!pin.head().equals(state.headRecord.recordDigest))throw refused();
            try(var session=open(host,assets,state,password,se,we,()->authorized(se,we))){
                // Auth is fresh after Android picker pause; check exact store before
                // reading any bytes, and recheck again under native write admission.
                if(session==null||!Boolean.TRUE.equals(session.backupPinned(pin.head(),pin.database(),(db,guard)->{
                    guard.check();return Boolean.TRUE;
                })))throw refused();
                boolean success=custody.withOwnedRead(uri->{var m=metadata(uri);meta.set(m);return m!=null;},
                        MAX_BYTES,()->{if(!current(se,we))throw refused();},(input,owner)->{
                            grant.set(owner);
                            owner.assertCurrent();
                            byte[] bytes=input.readAllBytes();
                            try{
                                owner.assertCurrent();var m=meta.get();
                                if(m==null||bytes.length==0||bytes.length>MAX_BYTES)throw refused();
                                var request=new KanataP7NativeCardImportRehearsal.Request(bytes,m.name(),m.type(),pin.head(),pin.database());
                                var write=new KanataP7NativeCardImportRehearsal.Write(assets,request,()->authorized(se,we));
                                session.executeScopedWriteRehearsal(assets,write);answer.set(write.receipt());
                                owner.assertCurrent();return answer.get()!=null;
                            }finally{java.util.Arrays.fill(bytes,(byte)0);}
                        });
                if(!success||answer.get()==null)throw refused();
                return answer.get();
            }
        }finally{grant.set(null);custody.close();}
    }
    private static IOException refused(){return new IOException("P7_ORDINARY_SAF_CARD_REFUSED");}
    @Override public void onResume(LifecycleOwner owner){foreground.set(true);custody.onForeground();}
    @Override public void onPause(LifecycleOwner owner){foreground.set(false);custody.onBackground();}
    @Override public void onDestroy(LifecycleOwner owner){close();}
    @Override public void close(){
        if(!live.compareAndSet(true,false))return;
        foreground.set(false);custody.close();host.getLifecycle().removeObserver(this);
        if(launcher!=null){launcher.unregister();launcher=null;}
        selected.complete(false);
    }
}
