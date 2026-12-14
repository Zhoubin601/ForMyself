package com.yubin.formyself;

import android.content.Context;
import android.util.AtomicFile;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Comparator;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.Assert.*;

/** SQLite participant only: no authority publication, shared journal, or password UI. */
@RunWith(AndroidJUnit4.class)
public final class KanataP7StagedNativeRewrapTest {
    @Test public void independentlyReopensDisposablePreviousAndRewrappedGenerations() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        Context context = instrumentation.getTargetContext();
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        assertEquals("com.yubin.formyself.p7qa", context.getPackageName());
        assertEquals("com.yubin.formyself.p7qa.test", instrumentation.getContext().getPackageName());
        File authority = KanataDurableTxControl.defaultControlRoot(context);
        boolean authorityExisted = Files.exists(authority.toPath(), LinkOption.NOFOLLOW_LINKS);

        byte[] oldKek = new byte[32], newKek = new byte[32];
        byte[] sourceDek = null, confirmedDek = null;
        KanataP7FirstGenerationStage.Staged original = null;
        try {
            var random = new SecureRandom();
            random.nextBytes(oldKek);
            random.nextBytes(newKek);
            assertFalse(Arrays.equals(oldKek, newKek));
            original = KanataP7FirstGenerationStage.build(context, KanataKeyEnvelope.newHeader(), oldKek);
            var previous = original.registration;
            File root = original.root;
            assertNotEquals(authority.getCanonicalFile(), root.getCanonicalFile());
            File oldDb = KanataDurableTxControl.generationDbFile(root, previous.generationId);
            var oldEnvelope = new AtomicFile(KanataDurableTxControl.generationEnvelopeFile(root, previous.generationId));
            assertDataset(oldDb, oldEnvelope, oldKek, previous.datasetIdentity);

            String targetId = "gen-" + UUID.randomUUID();
            assertTrue(KanataDurableTxControl.generationDir(root, targetId).mkdirs());
            File targetDb = KanataDurableTxControl.generationDbFile(root, targetId);
            File targetEnvelopeFile = KanataDurableTxControl.generationEnvelopeFile(root, targetId);
            var targetEnvelope = new AtomicFile(targetEnvelopeFile);
            // The previous generation is sealed/offline, not a live database; do not copy a WAL database in use.
            Files.copy(oldDb.toPath(), targetDb.toPath());
            sourceDek = KanataKeyEnvelope.unwrap(oldKek, KanataKeyEnvelope.readHeader(oldEnvelope));
            confirmedDek = KanataKeyEnvelope.rewrap(targetEnvelope, KanataKeyEnvelope.newHeader(), sourceDek, newKek);
            assertTrue("Rewrap must preserve the database key", java.security.MessageDigest.isEqual(sourceDek, confirmedDek));

            assertDataset(targetDb, targetEnvelope, newKek, previous.datasetIdentity);
            assertDataset(oldDb, oldEnvelope, oldKek, previous.datasetIdentity);
            assertRejected(targetEnvelope, oldKek);
            assertRejected(oldEnvelope, newKek);
            String targetDbDigest = KanataDurableTxControl.sha256FileHex(targetDb);
            assertEquals(previous.dbSha256Hex, targetDbDigest);
            String targetEnvelopeDigest = KanataDurableTxControl.sha256FileHex(targetEnvelopeFile);
            assertNotEquals(previous.envelopeSha256Hex, targetEnvelopeDigest);

            // Only stage and independently verify materials; never create a journal or select a HEAD.
            var target = new KanataDurableTxControl.GenerationRegistration(targetId, false, "generations/" + targetId,
                targetDbDigest, targetEnvelopeDigest, previous.schemaFingerprint, previous.cipherProfile,
                previous.kekBindingDomain, previous.datasetIdentity, previous.totalBusinessRows, previous.tableCount);
            KanataDurableTxControl.sealGenerationDirectory(root, target, KanataDurableTxControl.FaultInjector.NONE);
            KanataDurableTxControl.verifyGenerationMaterialsOnDisk(root, previous);
            KanataDurableTxControl.verifyGenerationMaterialsOnDisk(root, target);
            assertEquals(authorityExisted, Files.exists(authority.toPath(), LinkOption.NOFOLLOW_LINKS));
        } finally {
            Arrays.fill(oldKek, (byte) 0);
            Arrays.fill(newKek, (byte) 0);
            if (sourceDek != null) Arrays.fill(sourceDek, (byte) 0);
            if (confirmedDek != null) Arrays.fill(confirmedDek, (byte) 0);
            if (original != null) deleteOwnedStage(context, original.root);
        }
    }

    private static void assertDataset(File file, AtomicFile envelope, byte[] kek, String expected) throws Exception {
        byte[] dek = KanataKeyEnvelope.unwrap(kek, KanataKeyEnvelope.readHeader(envelope));
        byte[] raw = null;
        try {
            raw = KanataKeyEnvelope.rawSqlCipherKey(dek);
            int flags = SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS;
            try (var db = SQLiteDatabase.openDatabase(file.getPath(), raw, null, flags, (unused, error) -> {}, null);
                 var rows = db.rawQuery("SELECT user_id, data_version FROM dataset_metadata WHERE singleton = 1", new Object[0])) {
                assertTrue("Synthetic dataset marker missing", rows.moveToFirst());
                assertTrue("Synthetic dataset marker changed", expected.equals(rows.getString(0)));
                assertEquals(1, rows.getInt(1));
                assertFalse(rows.moveToNext());
            }
        } finally {
            Arrays.fill(dek, (byte) 0);
            if (raw != null) Arrays.fill(raw, (byte) 0);
            // A closed, read-only connection still may leave empty WAL/SHM.
            var wal = new File(file.getPath() + "-wal");
            var shm = new File(file.getPath() + "-shm");
            if (wal.exists()) assertTrue(wal.length() == 0 && wal.delete());
            if (shm.exists()) assertTrue(shm.delete());
            assertFalse(new File(file.getPath() + "-journal").exists());
        }
    }

    private static void assertRejected(AtomicFile envelope, byte[] wrongKek) throws Exception {
        var header = KanataKeyEnvelope.readHeader(envelope);
        byte[] unexpected = null;
        try {
            unexpected = KanataKeyEnvelope.unwrap(wrongKek, header);
            fail("Different synthetic credential unexpectedly opened envelope");
        } catch (javax.crypto.AEADBadTagException expected) {
            // Android authenticated decryption refused the wrong fixture credential.
        } finally {
            if (unexpected != null) Arrays.fill(unexpected, (byte) 0);
        }
    }

    private static void deleteOwnedStage(Context context, File directory) throws Exception {
        Path root = directory.getCanonicalFile().toPath();
        assertEquals(context.getNoBackupFilesDir().getCanonicalFile().toPath(), root.getParent());
        assertTrue(root.getFileName().toString().startsWith(".kanata-p7-stage-"));
        java.util.List<Path> paths;
        try (var walk = Files.walk(root)) {
            paths = walk.sorted(Comparator.reverseOrder()).collect(Collectors.toList());
        }
        for (Path child : paths) Files.delete(child);
    }
}
