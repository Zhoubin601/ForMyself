package com.yubin.formyself;

import android.content.Context;
import android.os.CancellationSignal;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.atomic.AtomicBoolean;

/** Synthetic-profile codec linkage in the ordinary rehearsal debug source set.
 * Reuses byte-level M6 implementation, never its renderer bridge or production
 * profile. Native callers own and wipe the borrowed password characters. */
final class KanataP7OrdinaryPortableRehearsalCodec {
    private KanataP7OrdinaryPortableRehearsalCodec() {}

    private static void guard(KanataP7NativeTurnWrite.Guard fence) throws IOException {
        try { fence.check(); }
        catch (Exception denied) { throw new IOException("P7_ACTIVE_BACKUP_REVOKED", denied); }
    }

    static KanataM6SchemeCExporter.ExportMetrics export(Context context, Context assets,
            KanataDurableTxControl.RotatedConversationSession session, char[] backupPassword,
            File spoolDir, File sealedFile, AtomicBoolean cancelled) throws Exception {
        return exportInternal(context, assets, session, backupPassword, spoolDir, sealedFile, cancelled, null, null);
    }

    static KanataM6SchemeCExporter.ExportMetrics exportPinned(Context context, Context assets,
            KanataDurableTxControl.NativeReplySession session, char[] backupPassword,
            File spoolDir, File sealedFile, AtomicBoolean cancelled, String expectedHead, String expectedDb) throws Exception {
        if (expectedHead == null || expectedDb == null) throw new IOException("P7_CODEC_PIN_REQUIRED");
        return exportInternal(context, assets, session, backupPassword, spoolDir, sealedFile, cancelled, expectedHead, expectedDb);
    }

    private static KanataM6SchemeCExporter.ExportMetrics exportInternal(Context context, Context assets,
            KanataDurableTxControl.NativeReplySession session, char[] backupPassword,
            File spoolDir, File sealedFile, AtomicBoolean cancelled, String expectedHead, String expectedDb) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, assets);
        if (!KanataP7NativeChatPlugin.rehearsalBuild(context) || backupPassword == null) throw new IOException("P7_CODEC_UNAVAILABLE");
        var catalog = KanataM6PortableCatalog.load(assets);
        KanataDurableTxControl.RotatedConversationSession.BackupRead exporter = (db, fence) -> {
            if (!db.isReadOnly()) throw new IOException("P7_BACKUP_SOURCE_NOT_READ_ONLY");
            guard(fence);
            return KanataM6SchemeCExporter.exportBorrowedCredentialToSpool(db, backupPassword,
                    catalog, spoolDir, sealedFile, new CancellationSignal(), cancelled,
                    new KanataM6SchemeCExporter.SpoolHooks() {
                        @Override public void beforeKdf() throws IOException { guard(fence); }
                        @Override public void beforeSpoolWrite(long offset, byte[] bytes) throws IOException { guard(fence); }
                        @Override public void beforeAtomicCommit(File staged, File output) throws IOException { guard(fence); }
                    });
        };
        return (KanataM6SchemeCExporter.ExportMetrics) (expectedHead == null
                ? session.backup(exporter) : session.backupPinned(expectedHead, expectedDb, exporter));
    }

    private static KanataM6PortableCrypto.Limits productLimits(KanataP7ProductionPortableProfile.Limits profile)throws Exception{
        if(profile!=KanataP7ProductionPortableProfile.requireApproved())throw new IOException("P7_PRODUCTION_PROFILE_REFUSED");
        return new KanataM6PortableCrypto.Limits(KanataM6PortableCrypto.PRODUCTION_PROFILE,profile.iterations(),profile.frameBytes(),
                profile.dataFrames(),profile.dataBytes(),profile.packageBytes(),profile.textBytes(),profile.rowBytes(),profile.businessRows());
    }
    static KanataM6SchemeCExporter.ExportMetrics exportProduct(Context context,KanataDurableTxControl.ProductActiveConversationSession session,
            char[] backupPassword,File spoolDir,File sealedFile,AtomicBoolean cancelled,String head,String dbHash)throws Exception{
        if(!KanataP7NativeChatPlugin.productBuild(context)||session==null||!session.owns(context,context)||backupPassword==null
                ||head==null||dbHash==null)throw new IOException("P7_PRODUCT_CODEC_UNAVAILABLE");
        var profile=KanataP7ProductionPortableProfile.requireApproved();var limits=productLimits(profile);
        var catalog=KanataM6PortableCatalog.load(context);
        var metrics=(KanataM6SchemeCExporter.ExportMetrics)session.backupPinned(head,dbHash,(db,fence)->{
            if(!db.isReadOnly())throw new IOException("P7_BACKUP_SOURCE_NOT_READ_ONLY");guard(fence);
            return KanataM6SchemeCExporter.exportApprovedProduct(db,backupPassword,catalog,spoolDir,sealedFile,
                    new CancellationSignal(),cancelled,new KanataM6SchemeCExporter.SpoolHooks(){
                @Override public void beforeKdf()throws IOException{guard(fence);}
                @Override public void beforeSpoolWrite(long offset,byte[] bytes)throws IOException{guard(fence);}
                @Override public void beforeAtomicCommit(File staged,File output)throws IOException{guard(fence);}
            },limits);
        });
        KanataP7ProductionPortableProfile.verifyFile(sealedFile,profile);return metrics;
    }
    static KanataM6SchemeCImporter.ImportResult decodeProduct(Context context,InputStream input,char[] backupPassword,File work,
            File target,byte[] rawKey,AtomicBoolean cancelled,KanataP7ProductionPortableProfile.Limits profile)throws Exception{
        if(!KanataP7NativeChatPlugin.productBuild(context)||backupPassword==null)throw new IOException("P7_PRODUCT_CODEC_UNAVAILABLE");
        return KanataM6SchemeCImporter.importApprovedProduct(input,backupPassword,KanataM6PortableCatalog.load(context),work,target,rawKey,cancelled,productLimits(profile));
    }

    static KanataM6SchemeCImporter.ImportResult decode(Context context, Context assets,
            InputStream input, char[] backupPassword, File work, File target, byte[] rawKey,
            AtomicBoolean cancelled) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, assets);
        if (!KanataP7NativeChatPlugin.rehearsalBuild(context) || backupPassword == null) throw new IOException("P7_CODEC_UNAVAILABLE");
        return KanataM6SchemeCImporter.importBorrowedCredentialToIsolatedTarget(input, backupPassword,
                KanataM6PortableCatalog.load(assets), work, target, rawKey, cancelled);
    }
}
