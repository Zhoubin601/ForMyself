package com.yubin.formyself;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Looper;
import android.os.Process;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/** One-shot native system CREATE_DOCUMENT with a privately sealed synthetic
 * spool. No renderer-supplied URI, file, digest, password, or production authority.
 * A verified result means a same-document exact EOF/hash readback. */
final class KanataP7OrdinarySafBackupSelection implements DefaultLifecycleObserver, AutoCloseable {
    private static final int GRANTS = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
    private static final long MAX_BYTES = 16L * 1024 * 1024;
    private final MainActivity host;
    private final Context testAssets;
    private final File spool;
    private final String predecessor, databaseHash, spoolHash, filename, pickerPackage;
    private final long bytes,maxBytes;
    private final KanataP7ProductionPortableProfile.Limits productProfile;
    private final AtomicBoolean live = new AtomicBoolean(true);
    private final AtomicBoolean foreground = new AtomicBoolean(true);
    private final AtomicBoolean invalidated = new AtomicBoolean(false);
    private final AtomicBoolean claimed = new AtomicBoolean(false);
    private final CompletableFuture<Boolean> selected = new CompletableFuture<>();
    private volatile Uri destination;
    private boolean paused;
    private ActivityResultLauncher<Intent> launcher;

    private KanataP7OrdinarySafBackupSelection(MainActivity host, Context assets, File spool, long bytes,
            String predecessor, String databaseHash, String spoolHash, String filename, String pickerPackage,
            KanataP7ProductionPortableProfile.Limits productProfile) {
        this.host = host; this.testAssets = assets; this.spool = spool; this.bytes = bytes;
        this.predecessor = predecessor; this.databaseHash = databaseHash; this.spoolHash = spoolHash;
        this.filename = filename; this.pickerPackage = pickerPackage;this.productProfile=productProfile;
        maxBytes=productProfile==null?MAX_BYTES:productProfile.packageBytes();
    }

    static KanataP7OrdinarySafBackupSelection launch(MainActivity host, Context assets, File spool,
            long bytes, String predecessor, String databaseHash, String spoolHash) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(host, assets);
        return launchInternal(host,assets,spool,bytes,predecessor,databaseHash,spoolHash,null);
    }

    /** Product-only OS transfer from a private, already fully authenticated
     * production spool. No synthetic gate/codec, URI or caller profile. */
    static KanataP7OrdinarySafBackupSelection launchProduct(MainActivity host,File spool,long bytes,
            String predecessor,String databaseHash,String spoolHash)throws Exception{
        if(!KanataP7NativeChatPlugin.productBuild(host))throw refused();
        var profile=KanataP7ProductionPortableProfile.requireApproved();
        return launchInternal(host,host.getApplicationContext(),spool,bytes,predecessor,databaseHash,spoolHash,profile);
    }

    private static KanataP7OrdinarySafBackupSelection launchInternal(MainActivity host,Context assets,File spool,long bytes,
            String predecessor,String databaseHash,String spoolHash,KanataP7ProductionPortableProfile.Limits profile)throws Exception{
        if ((profile==null?!KanataP7NativeChatPlugin.rehearsalBuild(host):!KanataP7NativeChatPlugin.productBuild(host))
                || Looper.myLooper() != Looper.getMainLooper()
                || host.getLifecycle().getCurrentState() != Lifecycle.State.RESUMED
                || !digest(predecessor) || !digest(databaseHash) || !digest(spoolHash) || bytes < 1 || bytes > (profile==null?MAX_BYTES:profile.packageBytes()))
            throw refused();
        if (spool == null || !java.nio.file.Files.isRegularFile(spool.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
            throw refused();
        File expected = spool.getCanonicalFile(), parent = expected.getParentFile();
        if (parent == null || !host.getNoBackupFilesDir().getCanonicalFile().equals(parent.getParentFile())
                || !"current.kpb1".equals(expected.getName())
                || !("ordinary-p7-active-backup-rehearsal".equals(parent.getName())
                    || parent.getName().matches("p7-native-backup-[0-9a-f-]{36}"))) throw refused();
        if(profile!=null)KanataP7ProductionPortableProfile.verifyFile(expected,profile);
        String filename = (profile==null?"p7-ordinary-backup-":"kanata-backup-") + UUID.randomUUID() + ".kpb1";
        var intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, filename).addFlags(GRANTS)
                .putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                        DocumentsContract.buildRootUri("com.android.providers.downloads.documents", "downloads"));
        var resolved = host.getPackageManager().resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY);
        if (resolved == null || resolved.activityInfo == null) throw refused();
        String pkg = resolved.activityInfo.packageName;
        if (!("com.android.documentsui".equals(pkg) || "com.google.android.documentsui".equals(pkg))
                || (resolved.activityInfo.applicationInfo.flags
                    & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) == 0) throw refused();
        var owner = new KanataP7OrdinarySafBackupSelection(host, assets, expected.getCanonicalFile(), bytes,
                predecessor, databaseHash, spoolHash, filename, pkg,profile);
        host.getLifecycle().addObserver(owner);
        try {
            owner.launcher = host.getActivityResultRegistry().register("p7-ordinary-backup-" + UUID.randomUUID(),
                    new ActivityResultContracts.StartActivityForResult(), returned -> {
                if (!owner.live.get() || owner.selected.isDone()) {
                    owner.invalidated.set(true); owner.destination = null; return;
                }
                Intent data = returned.getData();
                Uri uri = data == null ? null : data.getData();
                var clips = data == null ? null : data.getClipData();
                boolean valid = owner.paused && returned.getResultCode() == Activity.RESULT_OK && data != null
                        && (data.getFlags() & GRANTS) == GRANTS && owner.hasGrant(uri)
                        && (clips == null || (clips.getItemCount() == 1 && uri.equals(clips.getItemAt(0).getUri())));
                if (valid) owner.destination = uri;
                else owner.invalidated.set(true);
                owner.selected.complete(valid);
            });
            owner.launcher.launch(intent.setPackage(pkg));
            return owner;
        } catch (Exception | LinkageError refused) { owner.close(); throw refused; }
    }

    String pickerPackage() { return pickerPackage; }
    String filename() { return filename; }
    CompletableFuture<Boolean> selectedNativeDocument() { return selected.copy(); }

    private boolean hasGrant(Uri uri) {
        try {
            return uri != null && "content".equals(uri.getScheme())
                    && "com.android.providers.downloads.documents".equals(uri.getAuthority())
                    && DocumentsContract.isDocumentUri(host, uri)
                    && host.checkUriPermission(uri, Process.myPid(), Process.myUid(), GRANTS) == PackageManager.PERMISSION_GRANTED;
        } catch (RuntimeException refused) { return false; }
    }

    private boolean current(Uri uri, long sqliteEpoch, long writerEpoch) {
        return live.get() && foreground.get() && !invalidated.get() && hasGrant(uri)
                && KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(sqliteEpoch)
                && KanataDurableWriterCoordinator.isClosedAndDrainedAt(writerEpoch);
    }

    // Native Auth is re-established after picking. Wrong password cannot claim or
    // write the document; no URI is returned to the renderer.
    KanataP7SealedDocumentTransfer.Outcome complete(char[] password, long sqliteEpoch, long writerEpoch) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper() || !Boolean.TRUE.equals(selected.getNow(false))) throw refused();
        Uri uri = destination;
        if (!current(uri, sqliteEpoch, writerEpoch)) throw refused();
        var root = KanataDurableTxControl.defaultControlRoot(host);
        var state = KanataDurableTxControl.probe(host, root, null, null);
        boolean product=productProfile!=null;
        if(product)KanataP7ProductionPortableProfile.verifyFile(spool,productProfile);
        if (!(product?KanataDurableTxControl.isAppOwnedProductReady(host,state):KanataDurableTxControl.isPortableBackupRehearsal(host, testAssets, state))
                || state.headRecord==null||!predecessor.equals(state.headRecord.recordDigest)
                || !databaseHash.equals(KanataDurableTxControl.sha256FileHex(
                        KanataDurableTxControl.generationDbFile(root, state.headRecord.activeGenerationId)))) throw refused();
        // The first-generation path reauthenticates against its sealed native
        // Auth frame in openPortableBackupRehearsal, not a legacy preference.
        // Legacy-derived paths retain their independent verifier check.
        if (!product&&!KanataDurableTxControl.isOrdinaryActiveBackupRehearsal(host,testAssets,state)
                && !KanataDurableTxControl.isFreshRestoredBackupRehearsal(host,testAssets,state)
                && !KanataDurableTxControl.isFreshRotatedBackupRehearsal(host,testAssets,state)
                && !KanataDurableTxControl.isRepeatRestoredBackupRehearsal(host,testAssets,state)) {
            var prefs = host.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
            String verifier = KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll());
            if (!KanataP7PersistedAuthProbe.verifyValue(verifier, password)) throw new IOException("P7_BACKUP_AUTH");
        }
        try (KanataDurableTxControl.NativeReplySession session = product
                ? KanataDurableTxControl.openAppOwnedProductSession(host.getApplicationContext(),password,sqliteEpoch,writerEpoch,()->current(uri,sqliteEpoch,writerEpoch))
                : KanataDurableTxControl.openPortableBackupRehearsal(host, testAssets, state, password,
                        sqliteEpoch, writerEpoch, () -> current(uri, sqliteEpoch, writerEpoch))) {
            if (session == null || !claimed.compareAndSet(false, true)) throw refused();
            return (KanataP7SealedDocumentTransfer.Outcome) session.backupPinned(predecessor, databaseHash, (db, fence) -> {
                fence.check();
                // The dedicated name is generated locally, and only an empty, exact
                // selected new document may be opened in write mode.
                try (var row = host.getContentResolver().query(uri,
                        new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
                    if (row == null || !row.moveToFirst()
                            || !filename.equals(row.getString(row.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)))
                            || row.isNull(row.getColumnIndexOrThrow(OpenableColumns.SIZE))
                            || row.getLong(row.getColumnIndexOrThrow(OpenableColumns.SIZE)) != 0
                            || row.moveToNext()) throw refused();
                }
                if (!databaseHash.equals(KanataDurableTxControl.sha256FileHex(
                        KanataDurableTxControl.generationDbFile(root, state.headRecord.activeGenerationId)))) throw refused();
                if (!java.nio.file.Files.isRegularFile(spool.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)
                        || !spool.getCanonicalFile().equals(spool.getAbsoluteFile())
                        || spool.length() != bytes) throw refused();
                if(product)KanataP7ProductionPortableProfile.verifyFile(spool,productProfile);
                var seal = new KanataP7SealedDocumentTransfer.Seal(bytes, decodeHash(spoolHash), maxBytes);
                var outcome = KanataP7SealedDocumentTransfer.copy(new FileInputStream(spool), seal,
                        new KanataP7SealedDocumentTransfer.Transport() {
                            @Override public OutputStream openOutput() throws IOException {
                                return host.getContentResolver().openOutputStream(uri, "w");
                            }
                            @Override public InputStream openReadback() throws IOException {
                                return host.getContentResolver().openInputStream(uri);
                            }
                        }, () -> {
                            try { fence.check(); return current(uri, sqliteEpoch, writerEpoch); }
                            catch (Exception refused) { return false; }
                        });
                fence.check();
                return outcome;
            });
        } finally { destination = null; }
    }

    private static boolean digest(String s) { return s != null && s.matches("[a-f0-9]{64}"); }
    private static byte[] decodeHash(String hex) {
        byte[] bytes = new byte[32];
        for(int i=0;i<32;i++) bytes[i]=(byte)Integer.parseInt(hex.substring(i*2,i*2+2),16);
        return bytes;
    }
    private static IOException refused() { return new IOException("P7_ORDINARY_SAF_BACKUP_REFUSED"); }
    @Override public void onResume(LifecycleOwner owner) { foreground.set(true); }
    @Override public void onPause(LifecycleOwner owner) {
        foreground.set(false);
        paused = true;
        if (destination != null || claimed.get()) { invalidated.set(true); destination = null; }
    }
    @Override public void onDestroy(LifecycleOwner owner) { close(); }
    @Override public void close() {
        if (!live.compareAndSet(true, false)) return;
        foreground.set(false); invalidated.set(true); destination = null;
        host.getLifecycle().removeObserver(this);
        if (launcher != null) { launcher.unregister(); launcher = null; }
        selected.complete(false);
    }
}
