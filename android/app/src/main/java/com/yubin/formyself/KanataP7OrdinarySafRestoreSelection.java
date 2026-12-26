package com.yubin.formyself;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Looper;
import android.provider.DocumentsContract;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

/** Real OS-owned selection on the disposable ordinary native host. No Web URI,
 * credential, source path, persisted grant, release profile, or restore authority
 * is supplied by the picker itself. Native auth is checked after return. */
final class KanataP7OrdinarySafRestoreSelection implements DefaultLifecycleObserver, AutoCloseable {
    private final MainActivity host;
    private final Context testAssets;
    private final String predecessor, pickerPackage;
    private final KanataP7ProductionPortableProfile.Limits productProfile;
    private final KanataP7OwnedRestoreDocument owned;
    private final AtomicBoolean live = new AtomicBoolean(true);
    private final AtomicBoolean foreground = new AtomicBoolean(true);
    private final CompletableFuture<Boolean> selected = new CompletableFuture<>();
    private ActivityResultLauncher<Intent> launcher;

    private KanataP7OrdinarySafRestoreSelection(MainActivity host, Context testAssets,
            String predecessor, String pickerPackage,KanataP7ProductionPortableProfile.Limits productProfile) {
        this.host = host; this.testAssets = testAssets; this.predecessor = predecessor; this.pickerPackage = pickerPackage;this.productProfile=productProfile;
        owned = new KanataP7OwnedRestoreDocument(host, uri -> "com.android.providers.downloads.documents".equals(uri.getAuthority()));
    }

    static KanataP7OrdinarySafRestoreSelection launch(MainActivity host, Context testAssets,
            String predecessor) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(host, testAssets);
        return launchInternal(host,testAssets,predecessor,null);
    }

    static KanataP7OrdinarySafRestoreSelection launchProduct(MainActivity host,String predecessor)throws Exception{
        if(!KanataP7NativeChatPlugin.productBuild(host))throw new IOException("P7_PRODUCT_RESTORE_UNAVAILABLE");
        return launchInternal(host,host.getApplicationContext(),predecessor,KanataP7ProductionPortableProfile.requireApproved());
    }

    private static KanataP7OrdinarySafRestoreSelection launchInternal(MainActivity host,Context testAssets,String predecessor,
            KanataP7ProductionPortableProfile.Limits profile)throws Exception{
        if ((profile==null?!KanataP7NativeChatPlugin.rehearsalBuild(host):!KanataP7NativeChatPlugin.productBuild(host))
                || Looper.myLooper() != Looper.getMainLooper()
                || host.getLifecycle().getCurrentState() != Lifecycle.State.RESUMED
                || predecessor == null || !predecessor.matches("[a-f0-9]{64}"))
            throw new IOException("P7_ORDINARY_SAF_PICKER_UNAVAILABLE");
        var intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                        DocumentsContract.buildRootUri("com.android.providers.downloads.documents", "downloads"));
        var resolved = host.getPackageManager().resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY);
        if (resolved == null || resolved.activityInfo == null) throw new IOException("P7_ORDINARY_SAF_PICKER_UNAVAILABLE");
        String pkg = resolved.activityInfo.packageName;
        if (!("com.android.documentsui".equals(pkg) || "com.google.android.documentsui".equals(pkg))
                || (resolved.activityInfo.applicationInfo.flags
                    & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) == 0)
            throw new IOException("P7_ORDINARY_SAF_PICKER_UNAVAILABLE");
        var result = new KanataP7OrdinarySafRestoreSelection(host, testAssets, predecessor, pkg,profile);
        host.getLifecycle().addObserver(result);
        try {
            result.owned.onForeground();
            var ticket = result.owned.begin();
            result.launcher = host.getActivityResultRegistry().register("p7-ordinary-restore-" + UUID.randomUUID(),
                    new ActivityResultContracts.StartActivityForResult(), returned -> {
                        if (!result.live.get()) return;
                        result.selected.complete(result.owned.acceptResult(ticket, returned.getResultCode(), returned.getData()));
                    });
            result.launcher.launch(intent.setPackage(pkg));
            return result;
        } catch (Exception | LinkageError refused) {
            result.close();
            throw refused;
        }
    }

    String pickerPackage() { return pickerPackage; }
    CompletableFuture<Boolean> selectedNativeDocument() { return selected.copy(); }

    /**
     * The native password is borrowed by the caller from the real native prompt.
     * The selected stream is claimed once, checked by SAF owner/lifecycle on
     * every read and bound to the exact predecessor inside the restore lock.
     * The decoder is a separately supplied signed rehearsal codec only.
     */
    KanataDurableTxControl.ControlRecord prepare(char[] password, long sqliteEpoch, long writerEpoch,
            Predicate<Uri> ownedTestSelection, long bytes, String hash,
            KanataDurableTxControl.MigratedRestoreDecoder decoder, boolean interruptBeforeHead) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper() || !live.get() || !foreground.get()
                || !Boolean.TRUE.equals(selected.getNow(false))) throw new IOException("P7_ORDINARY_SAF_OWNER");
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(host, testAssets);
        var prefs = host.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
        String verifier = KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll());
        if (!KanataP7PersistedAuthProbe.verifyValue(verifier, password)) throw new IOException("P7_RESTORE_AUTH");
        KanataP7BoundedDocumentInput.OwnerGuard current = () -> {
            if (!live.get() || !foreground.get()
                    || !KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(sqliteEpoch)
                    || !KanataDurableWriterCoordinator.isClosedAndDrainedAt(writerEpoch))
                throw new IOException("P7_ORDINARY_SAF_OWNER");
            try {
                if (!verifier.equals(KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll())))
                    throw new IOException("P7_RESTORE_AUTH");
            } catch (Exception refused) { throw new IOException("P7_ORDINARY_SAF_OWNER", refused); }
        };
        current.assertCurrent();
        var value = new AtomicReference<KanataDurableTxControl.ControlRecord>();
        boolean read = owned.withOwnedRead(ownedTestSelection, bytes, current, (stream, guard) -> {
            guard.assertCurrent();
            value.set(KanataDurableTxControl.prepareMigratedRestoreRehearsal(host, testAssets, password,
                    sqliteEpoch, writerEpoch, () -> {
                        try { guard.assertCurrent(); return true; }
                        catch (IOException refused) { return false; }
                    }, stream, bytes, hash, decoder, interruptBeforeHead, predecessor));
            guard.assertCurrent();
            return value.get() != null;
        });
        if (!read || value.get() == null) throw new IOException("P7_ORDINARY_SAF_SOURCE_REFUSED");
        return value.get();
    }

    /** Real native Settings path: copy the OS-owned document once into a
     * private bounded spool after fresh native auth, derive length/hash from
     * exact EOF (never a Web-provided digest), then authenticate/decode.
     * No active generation is selected until later native confirmation. */
    KanataDurableTxControl.ControlRecord stageSelected(char[] password, long sqliteEpoch, long writerEpoch,
            KanataDurableTxControl.MigratedRestoreDecoder decoder) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper() || !live.get() || !foreground.get()
                || !Boolean.TRUE.equals(selected.getNow(false))) throw new IOException("P7_ORDINARY_SAF_OWNER");
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(host, testAssets);
        var root = KanataDurableTxControl.defaultControlRoot(host);
        var state = KanataDurableTxControl.probe(host, root, null, null);
        if (!KanataDurableTxControl.isPortableRestoreRehearsal(host, testAssets, state)
                || !predecessor.equals(state.headRecord.recordDigest)) throw new IOException("P7_RESTORE_STATE");
        boolean fresh=KanataDurableTxControl.isOrdinaryActiveBackupRehearsal(host,testAssets,state);
        var prefs = host.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
        String verifier = fresh?null:KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll());
        if (!fresh && !KanataP7PersistedAuthProbe.verifyValue(verifier, password)) throw new IOException("P7_RESTORE_AUTH");
        KanataP7BoundedDocumentInput.OwnerGuard current = () -> {
            if (!live.get() || !foreground.get()
                    || !KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(sqliteEpoch)
                    || !KanataDurableWriterCoordinator.isClosedAndDrainedAt(writerEpoch))
                throw new IOException("P7_ORDINARY_SAF_OWNER");
            try {
                if (!fresh && !verifier.equals(KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll())))
                    throw new IOException("P7_RESTORE_AUTH");
            } catch (Exception refused) { throw new IOException("P7_ORDINARY_SAF_OWNER", refused); }
        };
        current.assertCurrent();
        if(fresh)KanataDurableTxControl.authenticateFreshRestoreSource(host,testAssets,password,sqliteEpoch,writerEpoch,()->{
            try{current.assertCurrent();return true;}catch(IOException refused){return false;}
        },predecessor);
        var value = new AtomicReference<KanataDurableTxControl.ControlRecord>();
        boolean read = owned.withOwnedRead(uri -> true, 16L * 1024 * 1024, current, (stream, guard) -> {
            var file = java.nio.file.Files.createTempFile(host.getNoBackupFilesDir().toPath(), "p7-native-restore-", ".kpb1");
            byte[] buffer = new byte[4096];
            long length = 0;
            try {
                var digest = java.security.MessageDigest.getInstance("SHA-256");
                try (var out = new java.io.FileOutputStream(file.toFile())) {
                    for (;;) {
                        guard.assertCurrent();
                        int count = stream.read(buffer);
                        if (count < 0) break;
                        if (count == 0) throw new IOException("P7_RESTORE_SOURCE");
                        digest.update(buffer, 0, count);
                        out.write(buffer, 0, count);
                        length += count;
                    }
                    out.getFD().sync();
                }
                guard.assertCurrent();
                if (length <= 0) throw new IOException("P7_RESTORE_SOURCE");
                var hash = new StringBuilder(64);
                for(byte b : digest.digest()) hash.append(Character.forDigit((b >>> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
                java.util.function.BooleanSupplier ownedCurrent=()->{
                    try{guard.assertCurrent();return true;}catch(IOException refused){return false;}
                };
                if(fresh){
                    String stage=KanataDurableTxControl.stageFreshRestoreRehearsal(host,testAssets,password,sqliteEpoch,writerEpoch,
                            ownedCurrent,new java.io.FileInputStream(file.toFile()),length,hash.toString(),decoder,predecessor);
                    value.set(KanataDurableTxControl.advanceFreshRestoreRehearsal(host,testAssets,password,sqliteEpoch,writerEpoch,
                            ownedCurrent,predecessor,stage,KanataDurableTxControl.FreshRestorePhase.PREPARE,null));
                }else value.set(KanataDurableTxControl.prepareMigratedRestoreRehearsal(host,testAssets,password,
                        sqliteEpoch,writerEpoch,ownedCurrent,new java.io.FileInputStream(file.toFile()),length,hash.toString(),decoder,false,predecessor));
                guard.assertCurrent();
                return value.get() != null;
            } finally {
                java.util.Arrays.fill(buffer, (byte) 0);
                java.nio.file.Files.deleteIfExists(file);
            }
        });
        if (!read || value.get() == null) throw new IOException("P7_ORDINARY_SAF_SOURCE_REFUSED");
        return value.get();
    }

    /** Native-only staging receiver for the approved production codec. It
     * receives no renderer URI, password or hash, and cannot run until profile
     * admission and current app-owned session are both established. */
    interface ProductStager {
        KanataDurableTxControl.ControlRecord stage(KanataDurableTxControl.ProductActiveConversationSession session,
                InputStream sealedSource,long bytes,String hash,KanataP7ProductionPortableProfile.Limits profile,
                java.util.function.BooleanSupplier current)throws Exception;
    }
    KanataDurableTxControl.ControlRecord stageSelectedProduct(char[] master,long sqliteEpoch,long writerEpoch,
            ProductStager stager)throws Exception{
        if(productProfile==null||productProfile!=KanataP7ProductionPortableProfile.requireApproved()||stager==null
                ||!KanataP7NativeChatPlugin.productBuild(host)||Looper.myLooper()==Looper.getMainLooper()
                ||!live.get()||!foreground.get()||!Boolean.TRUE.equals(selected.getNow(false)))
            throw new IOException("P7_PRODUCT_RESTORE_OWNER");
        var root=KanataDurableTxControl.defaultControlRoot(host);
        var state=KanataDurableTxControl.probe(host,root,null,null);
        if(!KanataDurableTxControl.isAppOwnedProductReady(host,state)||state.headRecord==null
                ||!predecessor.equals(state.headRecord.recordDigest))throw new IOException("P7_PRODUCT_RESTORE_STATE");
        var auth=KanataP7PersistedAuthProbe.observeProductIntegration(host.getApplicationContext(),master);
        if(auth==null)throw new IOException("P7_PRODUCT_RESTORE_AUTH");
        KanataP7BoundedDocumentInput.OwnerGuard current=()->{
            if(!live.get()||!foreground.get()||!auth.stillCurrentFor(host.getApplicationContext())
                    ||!KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(sqliteEpoch)
                    ||!KanataDurableWriterCoordinator.isClosedAndDrainedAt(writerEpoch))throw new IOException("P7_PRODUCT_RESTORE_OWNER");
        };
        current.assertCurrent();
        var result=new AtomicReference<KanataDurableTxControl.ControlRecord>();
        boolean claimed=owned.withOwnedRead(uri->true,productProfile.packageBytes(),current,(stream,guard)->{
            byte[] header=new byte[64],buffer=new byte[64*1024];
            long length=0;
            java.nio.file.Path file=null;
            try{
                // Reject synthetic, unapproved, malformed or truncated header
                // before spooling payload or deriving any backup key.
                int offset=0;
                while(offset<header.length){guard.assertCurrent();int n=stream.read(header,offset,header.length-offset);
                    if(n<=0)throw new IOException("P7_PRODUCT_RESTORE_HEADER");offset+=n;}
                KanataP7ProductionPortableProfile.verifyHeader(new java.io.ByteArrayInputStream(header),productProfile);
                file=java.nio.file.Files.createTempFile(host.getNoBackupFilesDir().toPath(),"p7-product-restore-",".kpb1");
                var digest=java.security.MessageDigest.getInstance("SHA-256");
                try(var out=new java.io.FileOutputStream(file.toFile())){
                    digest.update(header);out.write(header);length=header.length;
                    for(;;){
                        guard.assertCurrent();int n=stream.read(buffer);
                        if(n<0)break;if(n==0||length>productProfile.packageBytes()-n)throw new IOException("P7_PRODUCT_RESTORE_RESOURCE");
                        digest.update(buffer,0,n);out.write(buffer,0,n);length+=n;
                    }
                    out.getFD().sync();
                }
                guard.assertCurrent();
                var hashText=new StringBuilder(64);for(byte b:digest.digest())hashText.append(Character.forDigit((b>>>4)&15,16)).append(Character.forDigit(b&15,16));
                String hash=hashText.toString();
                var liveOwner=(java.util.function.BooleanSupplier)()->{try{guard.assertCurrent();return true;}catch(IOException refused){return false;}};
                var observed=KanataDurableTxControl.probe(host,root,null,null);
                if(!KanataDurableTxControl.isAppOwnedProductReady(host,observed)||observed.headRecord==null
                        ||!predecessor.equals(observed.headRecord.recordDigest))throw new IOException("P7_PRODUCT_RESTORE_CHANGED");
                try(var session=KanataDurableTxControl.openAppOwnedProductSession(host.getApplicationContext(),master,sqliteEpoch,writerEpoch,liveOwner);
                    var input=java.nio.file.Files.newInputStream(file,java.nio.file.LinkOption.NOFOLLOW_LINKS)){
                    if(session==null)throw new IOException("P7_PRODUCT_RESTORE_AUTH");
                    var prepared=stager.stage(session,input,length,hash,productProfile,liveOwner);
                    if(prepared==null||!KanataDurableTxControl.STATE_PREPARED.equals(prepared.state)
                            ||!KanataDurableTxControl.DIR_NONE.equals(prepared.decisionDirection))throw new IOException("P7_PRODUCT_RESTORE_PREPARE");
                    result.set(prepared);
                }
                guard.assertCurrent();return true;
            }finally{
                java.util.Arrays.fill(header,(byte)0);java.util.Arrays.fill(buffer,(byte)0);
                if(file!=null)java.nio.file.Files.deleteIfExists(file);
            }
        });
        if(!claimed||result.get()==null)throw new IOException("P7_PRODUCT_RESTORE_SOURCE_REFUSED");
        return result.get();
    }

    @Override public void onResume(LifecycleOwner owner) { foreground.set(true); owned.onForeground(); }
    @Override public void onPause(LifecycleOwner owner) { foreground.set(false); owned.onBackground(); }
    @Override public void onDestroy(LifecycleOwner owner) { close(); }
    @Override public void close() {
        if (!live.compareAndSet(true, false)) return;
        foreground.set(false);
        host.getLifecycle().removeObserver(this);
        if (launcher != null) { launcher.unregister(); launcher = null; }
        owned.close();
        selected.complete(false);
    }
}
