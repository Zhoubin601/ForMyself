package com.yubin.formyself;

import android.content.Context;
import android.database.Cursor;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Iterator;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import net.zetetic.database.sqlcipher.SQLiteStatement;
import org.json.JSONArray;
import org.json.JSONObject;

/** Worker-confined unpublished SQLCipher migration rehearsal. No production
 * bridge, active generation, HEAD change or release authority is granted. */
final class KanataP7LegacyMigrationStage implements AutoCloseable {
    private final Thread owner = Thread.currentThread();
    private final Runnable fence;
    private final KanataP7LegacyMigrationSnapshot source;
    private final JSONObject entries;
    private final JSONObject expectedCounts;
    private final File file;
    private final byte[] key;
    private SQLiteDatabase db;
    private boolean closed, finished;
    private int writeCount;

    private KanataP7LegacyMigrationStage(Runnable fence, KanataP7LegacyMigrationSnapshot source,
            JSONObject catalog, File file, byte[] key, SQLiteDatabase db) throws Exception {
        this.fence = fence; this.source = source; this.file = file; this.key = key; this.db = db;
        entries = catalog.getJSONObject("entries");
        expectedCounts = catalog.getJSONObject("expectedCounts");
        require(entries.length() > 0 && entries.length() <= 4096 && expectedCounts.length() > 0);
        check();
    }

    static KanataP7LegacyMigrationStage openRehearsal(Context host, Context signedTestAssets,
            KanataP7LegacyMigrationSnapshot source, Runnable fence) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(host, signedTestAssets);
        require(source != null && fence != null);
        fence.run();
        source.verifyAll();
        JSONObject catalog;
        try (var in = signedTestAssets.getAssets().open("kanata-p7-legacy-migration-catalog.json")) {
            catalog = new JSONObject(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        }
        require("p7-legacy-migration-catalog-v1".equals(catalog.getString("format")));
        File parent = Files.createTempDirectory(host.getCacheDir().toPath(), "p7-legacy-migration-stage-").toFile();
        File file = new File(parent, "unpublished.db");
        byte[] dek = new byte[32], key = null;
        SQLiteDatabase db = null;
        boolean transferred = false;
        try {
            new SecureRandom().nextBytes(dek);
            key = KanataKeyEnvelope.rawSqlCipherKey(dek);
            System.loadLibrary("sqlcipher");
            int flags = SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.CREATE_IF_NECESSARY | SQLiteDatabase.NO_LOCALIZED_COLLATORS;
            db = SQLiteDatabase.openDatabase(file.getPath(), key, null, flags, (ignored, error) -> {}, null);
            db.setForeignKeyConstraintsEnabled(true);
            require("delete".equalsIgnoreCase(scalar(db, "PRAGMA journal_mode=DELETE")));
            db.rawExecSQL("PRAGMA synchronous=FULL");
            require("1".equals(scalar(db, "PRAGMA foreign_keys")));
            var result = new KanataP7LegacyMigrationStage(fence, source, catalog, file, key, db);
            transferred = true;
            return result;
        } finally {
            Arrays.fill(dek, (byte) 0);
            if (!transferred) {
                if (db != null) db.close();
                if (key != null) Arrays.fill(key, (byte) 0);
            }
        }
    }

    private void check() throws Exception {
        require(!closed && !finished && owner == Thread.currentThread() && db != null && db.isOpen());
        fence.run();
    }
    void begin() throws Exception { check(); require(!db.inTransaction()); db.beginTransactionNonExclusive(); }
    void commit() throws Exception {
        check(); require(db.inTransaction());
        try { fence.run(); db.setTransactionSuccessful(); }
        finally { db.endTransaction(); }
    }
    void rollback() throws Exception {
        require(owner == Thread.currentThread() && !closed && db != null && db.isOpen());
        // Revocation never grants new work, but rolling back an owned transaction is safe.
        if (db.inTransaction()) db.endTransaction();
    }

    private JSONObject checked(String id, JSONArray args, boolean query) throws Exception {
        check();
        require(db.inTransaction() && id != null && id.matches("[a-f0-9]{64}") && args != null && args.length() <= 128);
        JSONObject entry = entries.getJSONObject(id);
        String mode = entry.getString("mode");
        require(query ? "query".equals(mode) : ("write".equals(mode) || "ddl".equals(mode)));
        require(entry.getInt("arity") == args.length());
        return entry;
    }

    JSONArray query(String id, JSONArray args) throws Exception {
        JSONObject entry = checked(id, args, true);
        Object[] values = values(args);
        JSONArray output = new JSONArray();
        try (Cursor cursor = db.rawQuery(entry.getString("sql"), values)) {
            while (cursor.moveToNext()) {
                require(output.length() < 1025);
                JSONObject row = new JSONObject();
                for (int i = 0; i < cursor.getColumnCount(); i++) {
                    Object value = switch (cursor.getType(i)) {
                        case Cursor.FIELD_TYPE_NULL -> JSONObject.NULL;
                        case Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(i);
                        case Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(i);
                        case Cursor.FIELD_TYPE_STRING -> cursor.getString(i);
                        default -> throw refused();
                    };
                    row.put(cursor.getColumnName(i), value);
                }
                output.put(row);
            }
        }
        check();
        return output;
    }

    // Fixed catalog entry metadata allows the disposable fixture to inject a
    // fault without accepting SQL text or fault instructions from business data.
    boolean isMessageInsert(String id) throws Exception {
        check();
        return entries.getJSONObject(id).getString("sql").startsWith("INSERT INTO messages(");
    }

    JSONObject execute(String id, JSONArray args) throws Exception {
        JSONObject entry = checked(id, args, false);
        Object[] values = values(args);
        String sql = entry.getString("sql");
        int affected = 0;
        if ("ddl".equals(entry.getString("mode"))) {
            require(values.length == 0);
            db.execSQL(sql);
        } else {
            try (SQLiteStatement stmt = db.compileStatement(sql)) {
                for (int i = 0; i < values.length; i++) {
                    Object value = values[i];
                    if (value == null) stmt.bindNull(i + 1);
                    else if (value instanceof String text) stmt.bindString(i + 1, text);
                    else if (value instanceof Long number) stmt.bindLong(i + 1, number);
                    else if (value instanceof Double number) stmt.bindDouble(i + 1, number);
                    else throw refused();
                }
                affected = stmt.executeUpdateDelete();
            }
        }
        writeCount++;
        check();
        return new JSONObject().put("affectedRows", affected);
    }

    private static Object[] values(JSONArray input) throws Exception {
        Object[] values = new Object[input.length()];
        int units = 0;
        for (int i = 0; i < values.length; i++) {
            Object value = input.get(i);
            if (value == JSONObject.NULL) values[i] = null;
            else if (value instanceof String text) {
                units = Math.addExact(units, text.length());
                require(units <= 2 * 1024 * 1024);
                values[i] = text;
            } else if (value instanceof Number number) {
                double real = number.doubleValue();
                require(Double.isFinite(real) && Math.abs(real) <= 9_007_199_254_740_991d);
                if (real == (long) real) values[i] = (long) real;
                else values[i] = real;
            } else throw refused();
        }
        return values;
    }
    int writeCount() throws Exception { check(); require(!db.inTransaction()); return writeCount; }
    JSONObject rollbackProof() throws Exception {
        check(); require(!db.inTransaction());
        return new JSONObject().put("messages", Long.parseLong(scalar(db, "SELECT count(*) FROM messages")))
                .put("marks", Long.parseLong(scalar(db, "SELECT count(*) FROM archived_message_marks")))
                .put("imported", Long.parseLong(scalar(db, "SELECT imported_count FROM data_migrations WHERE collection='messages.archive'")));
    }

    /** Reopen the unpublished database independently and verify every fixture table count,
     * manifest identity, original source pins, cipher integrity and exact archived message. */
    void finish(String sourceFingerprint, JSONObject counts, int verifiedTables) throws Exception {
        check(); require(!db.inTransaction() && sourceFingerprint != null && sourceFingerprint.matches("[a-f0-9]{64}"));
        require(counts != null && counts.length() == expectedCounts.length() && verifiedTables == expectedCounts.length());
        source.verifyAll();
        verify(db, sourceFingerprint, counts);
        db.close();
        db = null;
        require(!new File(file.getPath() + "-wal").exists() && !new File(file.getPath() + "-shm").exists()
                && !new File(file.getPath() + "-journal").exists());
        // Reopen with the same transient native key. No credential/key is exported to the page.
        try (var reopened = SQLiteDatabase.openDatabase(file.getPath(), key, null,
                SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS, (ignored, error) -> {}, null)) {
            verify(reopened, sourceFingerprint, counts);
        }
        source.verifyAll();
        fence.run();
        finished = true;
    }

    private void verify(SQLiteDatabase target, String fingerprint, JSONObject counts) throws Exception {
        fence.run();
        require("ok".equals(scalar(target, "PRAGMA integrity_check")));
        try (Cursor rows = target.rawQuery("PRAGMA cipher_integrity_check", new Object[0])) { require(!rows.moveToFirst()); }
        try (Cursor rows = target.rawQuery("PRAGMA foreign_key_check", new Object[0])) { require(!rows.moveToFirst()); }
        require(source.dataset().equals(scalar(target, "SELECT user_id FROM dataset_metadata")));
        require(Long.toString(source.version()).equals(scalar(target, "SELECT data_version FROM dataset_metadata")));
        require("complete".equals(scalar(target, "SELECT state FROM data_migrations WHERE collection='__manifest__'")));
        require(fingerprint.equals(scalar(target, "SELECT source_fingerprint FROM data_migrations WHERE collection='__manifest__'")));
        require("0".equals(scalar(target, "SELECT count(*) FROM data_migrations WHERE state<>'complete'")));
        require("合成历史🚀 Café 0".equals(scalar(target, "SELECT content FROM messages WHERE id='m5-history-000000'")));
        for (Iterator<String> it = expectedCounts.keys(); it.hasNext();) {
            String table = it.next();
            require(table.matches("[a-z_]+"));
            long count = expectedCounts.getLong(table);
            require(counts.getLong(table) == count && Long.toString(count).equals(scalar(target, "SELECT count(*) FROM " + table)));
        }
        fence.run();
    }
    private static String scalar(SQLiteDatabase db, String sql) throws Exception {
        try (Cursor row = db.rawQuery(sql, new Object[0])) {
            require(row.moveToFirst());
            String result = row.getString(0);
            require(result != null && !row.moveToNext());
            return result;
        }
    }
    @Override public void close() throws Exception {
        require(Thread.currentThread() == owner);
        if (closed) return;
        closed = true;
        try {
            if (db != null && db.isOpen()) {
                try { if (db.inTransaction()) db.endTransaction(); }
                finally { db.close(); }
            }
        } finally { Arrays.fill(key, (byte) 0); }
    }
    private static void require(boolean condition) throws IOException { if (!condition) throw refused(); }
    private static IOException refused() { return new IOException("P7_LEGACY_STAGE_REFUSED"); }
}
