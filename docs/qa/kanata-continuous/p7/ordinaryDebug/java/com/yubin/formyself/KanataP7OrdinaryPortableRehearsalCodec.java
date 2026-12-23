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
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, assets);
        if (!KanataP7NativeChatPlugin.rehearsalBuild(context) || backupPassword == null) throw new IOException("P7_CODEC_UNAVAILABLE");
        var catalog = KanataM6PortableCatalog.load(assets);
        return (KanataM6SchemeCExporter.ExportMetrics) session.backup((db, fence) -> {
            if (!db.isReadOnly()) throw new IOException("P7_BACKUP_SOURCE_NOT_READ_ONLY");
            guard(fence);
            return KanataM6SchemeCExporter.exportBorrowedCredentialToSpool(db, backupPassword,
                    catalog, spoolDir, sealedFile, new CancellationSignal(), cancelled,
                    new KanataM6SchemeCExporter.SpoolHooks() {
                        @Override public void beforeKdf() throws IOException { guard(fence); }
                        @Override public void beforeSpoolWrite(long offset, byte[] bytes) throws IOException { guard(fence); }
                        @Override public void beforeAtomicCommit(File staged, File output) throws IOException { guard(fence); }
                    });
        });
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
