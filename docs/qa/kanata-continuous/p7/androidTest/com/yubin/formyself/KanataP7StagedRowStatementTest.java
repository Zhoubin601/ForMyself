package com.yubin.formyself;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import net.zetetic.database.sqlcipher.SQLiteDatabase;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class KanataP7StagedRowStatementTest {
    @Test public void bindsReopensAndLeavesRollbackToOwningTransaction() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.yubin.formyself.p7qa", context.getPackageName());
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        System.loadLibrary("sqlcipher");
        File directory = Files.createTempDirectory(context.getCacheDir().toPath(), "p7-row-stage-").toFile();
        File file = new File(directory, "isolated.db");
        byte[] key = new byte[32];
        new java.security.SecureRandom().nextBytes(key);
        byte[] expected = {12, 0, (byte) 255, 1};
        long committedSequence = (long) Integer.MAX_VALUE + 1;
        try {
            try (var db = SQLiteDatabase.openDatabase(file.getPath(), key, null,
                    SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.CREATE_IF_NECESSARY, null, null)) {
                db.execSQL("CREATE TABLE staged_rows(table_id INTEGER NOT NULL, seq INTEGER NOT NULL, "
                    + "body BLOB NOT NULL, PRIMARY KEY(table_id, seq))");
                db.beginTransactionNonExclusive();
                try (var writer = new KanataStagedRowStatement(db)) {
                    writer.append(17, committedSequence, expected.clone());
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
                db.beginTransactionNonExclusive();
                try (var writer = new KanataStagedRowStatement(db)) {
                    writer.append(18, 3, new byte[] {9, 0});
                    assertThrows(android.database.sqlite.SQLiteConstraintException.class,
                        () -> writer.append(17, committedSequence, new byte[] {42}));
                } finally {
                    db.endTransaction();
                }
            }
            try (var db = SQLiteDatabase.openDatabase(file.getPath(), key, null,
                    SQLiteDatabase.OPEN_READONLY, null, null);
                 var rows = db.rawQuery("SELECT table_id, seq, body FROM staged_rows ORDER BY table_id, seq",
                     new String[0])) {
                assertTrue(rows.moveToFirst());
                assertEquals(17, rows.getInt(0));
                assertEquals(committedSequence, rows.getLong(1));
                assertArrayEquals(expected, rows.getBlob(2));
                assertFalse("The uncommitted row survived reopen", rows.moveToNext());
            }
        } finally {
            Arrays.fill(key, (byte) 0);
            SQLiteDatabase.deleteDatabase(file);
            assertTrue("Isolated staging cleanup failed", directory.delete());
        }
    }

    @Test public void verifiesReopenedEncryptedStageAndRejectsMissingReference() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.yubin.formyself.p7qa", context.getPackageName());
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        System.loadLibrary("sqlcipher");
        File directory = Files.createTempDirectory(context.getCacheDir().toPath(), "p7-check-stage-").toFile();
        File file = new File(directory, "isolated.db");
        byte[] key = new byte[32];
        new java.security.SecureRandom().nextBytes(key);
        try {
            try (var db = SQLiteDatabase.openDatabase(file.getPath(), key, null,
                    SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.CREATE_IF_NECESSARY, null, null)) {
                db.execSQL("CREATE TABLE parent(id INTEGER PRIMARY KEY)");
                db.execSQL("CREATE TABLE child(parent_id INTEGER NOT NULL REFERENCES parent(id))");
                db.execSQL("INSERT INTO parent VALUES (17)");
                db.execSQL("INSERT INTO child VALUES (17)");
            }
            try (var db = SQLiteDatabase.openDatabase(file.getPath(), key, null,
                    SQLiteDatabase.OPEN_READONLY, null, null)) {
                assertNull(KanataStagedDatabaseIntegrity.firstFailure(db));
            }
            // The isolated fixture represents an import whose referenced row was absent.
            try (var db = SQLiteDatabase.openDatabase(file.getPath(), key, null,
                    SQLiteDatabase.OPEN_READWRITE, null, null)) {
                db.execSQL("PRAGMA foreign_keys=OFF");
                db.execSQL("INSERT INTO child VALUES (18)");
            }
            try (var db = SQLiteDatabase.openDatabase(file.getPath(), key, null,
                    SQLiteDatabase.OPEN_READONLY, null, null)) {
                assertEquals("staging-fk", KanataStagedDatabaseIntegrity.firstFailure(db));
            }
        } finally {
            Arrays.fill(key, (byte) 0);
            SQLiteDatabase.deleteDatabase(file);
            assertTrue("Isolated staging cleanup failed", directory.delete());
        }
    }
}
