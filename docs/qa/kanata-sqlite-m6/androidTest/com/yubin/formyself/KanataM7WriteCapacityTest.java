package com.yubin.formyself;

import static org.junit.Assert.*;

import android.content.Context;
import android.database.Cursor;
import android.os.Debug;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import net.zetetic.database.sqlcipher.SQLiteStatement;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileReader;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/** Isolated SQLCipher engine observations, NOT Repository/bridge, streaming or UI evidence. */
@RunWith(AndroidJUnit4.class)
public class KanataM7WriteCapacityTest {
    static { System.loadLibrary("sqlcipher"); }
    private static final String TAG = "KanataM7";
    private static final int RW = SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.NO_LOCALIZED_COLLATORS;
    private static final int RO = SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS;
    private static final String REDACTED = "（已删除的原始记录）";
    private static final int BATCH = 128;
    private static final long RSS_LIMIT = 512L * 1024;
    private static final String PHASE = "warm-connection-full-sync";
    private static final String[] SCENARIOS = {"batch128SqlCommit", "groupLinked3SqlCommit", "isolatedEditDeleteAuditSqlCommit"};

    private interface Work { void run() throws Exception; }

    private static SQLiteDatabase open(File file, byte[] key, int flags) {
        return SQLiteDatabase.openDatabase(file.getAbsolutePath(), key, null, flags, (d,e) -> {}, null);
    }
    private static byte[] catalogBytes(Context instr) throws Exception {
        try (InputStream input = instr.getAssets().open("m7-write-queries.json");
             ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096]; int n;
            while ((n = input.read(buf)) != -1) bytes.write(buf, 0, n);
            return bytes.toByteArray();
        }
    }
    private static long scalar(SQLiteDatabase db, String sql, String... args) {
        try (Cursor c = db.rawQuery(sql, args.length == 0 ? null : args)) {
            assertTrue(c.moveToFirst()); return c.getLong(0);
        }
    }
    private static void counts(SQLiteDatabase db, JSONObject q, int scale, int privateDelta, int groupDelta) throws Exception {
        assertEquals(scale * 9L / 10 + privateDelta, scalar(db, q.getString("count"), "w1", "c1"));
        assertEquals(scale / 10L + groupDelta, scalar(db, q.getString("count"), "w1", "c2"));
        assertEquals(scale + privateDelta + groupDelta, scalar(db, "SELECT count(*) FROM messages"));
        assertEquals(0, scalar(db, q.getString("count"), "missing-world", "c1"));
    }
    private static void tx(SQLiteDatabase db, Work work) throws Exception {
        db.beginTransactionNonExclusive();
        try {
            // Check the actual pinned write connection, not a WAL read-pool connection.
            assertEquals(1, scalar(db, "PRAGMA foreign_keys"));
            assertEquals(2, scalar(db, "PRAGMA synchronous"));
            work.run(); db.setTransactionSuccessful();
        }
        finally { db.endTransaction(); }
    }
    private static void changedOne(SQLiteDatabase db, String sql, Object... args) {
        // Match the existing Native driver's compiled statement execution (including WITH/INSERT).
        try (SQLiteStatement command = db.compileStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                Object v = args[i];
                if (v == null) command.bindNull(i+1);
                else if (v instanceof Number) command.bindLong(i+1, ((Number)v).longValue());
                else command.bindString(i+1, (String)v);
            }
            assertEquals(1, command.executeUpdateDelete());
        }
    }
    private static String body(String id) { return "合成写入-" + id + "-正文"; }
    private static void insert(SQLiteDatabase db, JSONObject q, String id, String conversation,
                               String sender, long time, String turn, String batch, String reply) throws Exception {
        boolean user = "id-1".equals(sender);
        changedOne(db, q.getString("insert"), id, "w1", conversation, user ? "user" : "assistant",
                user ? "user" : "character", sender, sender, body(id), time, 1, "complete", turn, batch,
                null, reply, reply == null ? null : 1, "{}");
    }
    private static void row(SQLiteDatabase db, JSONObject q, String id, String conversation, String sender,
                            String content, long time, int revision, boolean deleted, String turn, String batch,
                            String reply) throws Exception {
        try (Cursor c = db.rawQuery(q.getString("getTranscript"), new String[]{"w1", conversation, id})) {
            assertTrue(c.moveToFirst());
            assertEquals(id, c.getString(c.getColumnIndexOrThrow("id")));
            assertEquals("w1", c.getString(c.getColumnIndexOrThrow("world_id")));
            assertEquals(conversation, c.getString(c.getColumnIndexOrThrow("conversation_id")));
            assertEquals(sender, c.getString(c.getColumnIndexOrThrow("sender_id")));
            assertEquals(sender, c.getString(c.getColumnIndexOrThrow("sender_name_snapshot")));
            assertEquals("id-1".equals(sender) ? "user" : "assistant", c.getString(c.getColumnIndexOrThrow("role")));
            assertEquals("id-1".equals(sender) ? "user" : "character", c.getString(c.getColumnIndexOrThrow("sender_type")));
            assertEquals(content, c.getString(c.getColumnIndexOrThrow("content")));
            assertEquals(0, c.getInt(c.getColumnIndexOrThrow("content_chunked")));
            assertEquals(time, c.getLong(c.getColumnIndexOrThrow("created_at")));
            assertEquals(revision, c.getInt(c.getColumnIndexOrThrow("revision")));
            assertEquals("complete", c.getString(c.getColumnIndexOrThrow("status")));
            assertEquals(deleted ? 1 : 0, c.getInt(c.getColumnIndexOrThrow("deleted")));
            assertEquals(turn, c.getString(c.getColumnIndexOrThrow("turn_id")));
            assertEquals(batch, c.getString(c.getColumnIndexOrThrow("batch_id")));
            assertEquals(reply, c.getString(c.getColumnIndexOrThrow("reply_to_message_id")));
            int ref = c.getColumnIndexOrThrow("reply_to_revision");
            if (reply == null) assertTrue(c.isNull(ref)); else assertEquals(1, c.getInt(ref));
            assertFalse(c.moveToNext());
        }
        // Same ID must not be visible in another conversation or world.
        try (Cursor c = db.rawQuery(q.getString("getTranscript"), new String[]{"w1", "c1".equals(conversation) ? "c2" : "c1", id});
             Cursor other = db.rawQuery(q.getString("getTranscript"), new String[]{"missing-world", conversation, id})) {
            assertFalse(c.moveToFirst()); assertFalse(other.moveToFirst());
        }
    }
    private static void revise(SQLiteDatabase db, JSONObject q, String id, int previous, String content,
                               boolean deleted, String auditId, long at) throws Exception {
        // Exactly the actual snapshot-stage, revision, audit, clear and redact SQL.
        // Fresh isolated message: deliberately not a claim about Repository dependent propagation.
        tx(db, () -> {
            db.execSQL(q.getString("auditDdl"));
            try (Cursor c = db.rawQuery(q.getString("auditSupport"), new String[]{"w1", "c1", id, String.valueOf(previous)})) {
                assertTrue(c.moveToFirst()); assertEquals(1, c.getInt(0)); assertEquals(1, c.getInt(1));
            }
            changedOne(db, q.getString("auditStage"), "w1", "c1", id, previous);
            changedOne(db, q.getString("revise"), content, deleted ? 1 : 0, "w1", "c1", id, previous);
            changedOne(db, q.getString("revisionAudit"), auditId, at, content, deleted ? 1 : 0, null, "w1", "c1", id, previous);
            changedOne(db, q.getString("auditClear"), "w1", "c1", id, previous);
            if (deleted) db.execSQL(q.getString("redact"), new Object[]{"w1", id});
            assertEquals(0, scalar(db, "SELECT count(*) FROM temp.kanata_message_audit_stage"));
        });
    }
    private static void audit(SQLiteDatabase db, String id, String auditId, int previous, String before,
                              String after, boolean deleted) throws Exception {
        try (Cursor c = db.rawQuery("SELECT previous_revision,next_revision,previous_json,next_json FROM message_audits WHERE world_id=? AND message_id=? AND id=?",
                new String[]{"w1", id, auditId})) {
            assertTrue(c.moveToFirst()); assertEquals(previous, c.getInt(0)); assertEquals(previous + 1, c.getInt(1));
            JSONObject a = new JSONObject(c.getString(2)), b = new JSONObject(c.getString(3));
            assertEquals(before, a.getString("content")); assertEquals(after, b.getString("content"));
            assertEquals(previous, a.getInt("revision")); assertEquals(previous + 1, b.getInt("revision"));
            for (JSONObject j : new JSONObject[]{a,b}) {
                assertEquals(id, j.getString("id")); assertEquals("w1", j.getString("worldId"));
                assertEquals("c1", j.getString("conversationId")); assertEquals("id-1", j.getString("senderId"));
                if (deleted) assertTrue(j.getBoolean("deleted"));
            }
            assertFalse(c.moveToNext());
        }
    }
    private static long rss(String field) throws Exception {
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/self/status"))) {
            String line; while ((line = reader.readLine()) != null)
                if (line.startsWith(field + ":")) return Long.parseLong(line.trim().split("\\s+")[1]);
        }
        throw new IllegalStateException("Missing " + field);
    }
    private static final class Sampler implements AutoCloseable {
        final File db; final AtomicBoolean running = new AtomicBoolean(true); final Thread thread;
        long rssPeak, dbPeak, walPeak; int observations; volatile Exception failure;
        Sampler(File db) throws Exception {
            this.db = db; sample();
            thread = new Thread(() -> { try {
                while (running.get()) { sample(); SystemClock.sleep(10); }
            } catch (Exception e) { failure = e; } }, "m7-write-sampler");
            thread.start();
        }
        void sample() throws Exception {
            if (!db.isFile()) throw new IllegalStateException("Missing synthetic database");
            rssPeak = Math.max(rssPeak, rss("VmRSS")); dbPeak = Math.max(dbPeak, db.length());
            walPeak = Math.max(walPeak, KanataM6SyntheticDataset.walSizeBytes(db)); observations++;
        }
        public void close() throws Exception {
            running.set(false); thread.join(2000); assertFalse(thread.isAlive());
            if (failure != null) throw failure; sample();
        }
    }
    private static JSONObject measure(File file, Work work) throws Exception {
        long rssBefore = rss("VmRSS"); String gcBefore = Debug.getRuntimeStat("art.gc.gc-count");
        Sampler sampler = new Sampler(file);
        long startCpu = Process.getElapsedCpuTime(), start = SystemClock.elapsedRealtimeNanos();
        double ms; long cpu;
        try {
            work.run(); ms = (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0;
            long endCpu = Process.getElapsedCpuTime();
            assertTrue("Process CPU clock unavailable", startCpu >= 0 && endCpu >= startCpu);
            cpu = endCpu - startCpu;
        } finally { sampler.close(); }
        long hwm = rss("VmHWM"); assertTrue("Android write process VmHWM gate", hwm > 0 && hwm <= RSS_LIMIT);
        String gcAfter = Debug.getRuntimeStat("art.gc.gc-count");
        return new JSONObject().put("totalMs", ms).put("cpuMs", cpu).put("cpuScope", "instrumented-process-including-sampler")
                .put("pid", Process.myPid()).put("rssBeforeKiB", rssBefore).put("rssAfterKiB", rss("VmRSS"))
                .put("rssHwmKiB", hwm).put("sampledRssPeakKiB", sampler.rssPeak).put("samplerObservations", sampler.observations)
                .put("dbBytes", file.length()).put("walBytes", KanataM6SyntheticDataset.walSizeBytes(file))
                .put("dbPeakBytes", sampler.dbPeak).put("walPeakBytes", sampler.walPeak)
                .put("javaHeapBytes", Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory())
                .put("nativeHeapBytes", Debug.getNativeHeapAllocatedSize())
                .put("gcCountBefore", gcBefore == null ? JSONObject.NULL : gcBefore)
                .put("gcCountAfter", gcAfter == null ? JSONObject.NULL : gcAfter);
    }
    private static void configure(SQLiteDatabase db) {
        db.setForeignKeyConstraintsEnabled(true);
        db.enableWriteAheadLogging();
        db.rawExecSQL("PRAGMA synchronous=FULL");
        db.rawExecSQL("PRAGMA wal_autocheckpoint=1000");
        try (Cursor c = db.rawQuery("PRAGMA journal_mode", null)) { assertTrue(c.moveToFirst()); assertEquals("wal", c.getString(0).toLowerCase(java.util.Locale.ROOT)); }
    }
    private static void cleanupBatch(SQLiteDatabase db, String prefix) throws Exception {
        tx(db, () -> {
            for (int i = 0; i < BATCH; i++) changedOne(db,
                    "DELETE FROM messages WHERE world_id=? AND conversation_id=? AND id=?", "w1", "c1", prefix+"b"+i);
        });
    }
    private static void cleanupGroup(SQLiteDatabase db, String prefix) throws Exception {
        tx(db, () -> {
            // Remove reply children before the source; scope limited to this fresh fixture.
            for (int i = 2; i >= 0; i--) changedOne(db,
                    "DELETE FROM messages WHERE world_id=? AND conversation_id=? AND id=?", "w1", "c2", prefix+"g"+i);
        });
    }
    private static void integrity(SQLiteDatabase db) {
        try (Cursor c = db.rawQuery("PRAGMA integrity_check", null)) { assertTrue(c.moveToFirst()); assertEquals("ok", c.getString(0)); assertFalse(c.moveToNext()); }
        try (Cursor c = db.rawQuery("PRAGMA cipher_integrity_check", null); Cursor f = db.rawQuery("PRAGMA foreign_key_check", null)) {
            assertEquals(0, c.getCount()); assertEquals(0, f.getCount());
        }
    }
    private void runScale(int scale) throws Exception {
        Context instr = InstrumentationRegistry.getInstrumentation().getContext();
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.yubin.formyself.m2qa", target.getPackageName());
        String token = InstrumentationRegistry.getArguments().getString("m7WriteEvidenceToken");
        assertNotNull("M7 write evidence identity required", token);
        assertTrue(token.matches("[0-9a-f]{40}:write-" + scale + ":[0-9a-f]{32}"));
        byte[] queryBytes = catalogBytes(instr);
        String queryHash = KanataM6PortableCrypto.bytesToHex(MessageDigest.getInstance("SHA-256").digest(queryBytes));
        JSONObject q = new JSONObject(new String(queryBytes, StandardCharsets.UTF_8));
        KanataM6PortableCatalog schema = KanataM6PortableCatalog.load(instr);
        for (int r = 1; r <= 5; r++) {
            File dir = new File(target.getCacheDir(), "m7-write-" + UUID.randomUUID()); assertTrue(dir.mkdir());
            File file = new File(dir, "source.db"); byte[] raw = new byte[32]; new SecureRandom().nextBytes(raw);
            byte[] key = null;
            try {
                key = KanataKeyEnvelope.rawSqlCipherKey(raw); Arrays.fill(raw, (byte) 0);
                KanataM6SyntheticDataset.populateUniformDataset(file, key, schema, scale);
                String fingerprint;
                try (SQLiteDatabase db = open(file, key, RO)) {
                    counts(db, q, scale, 0, 0);
                    fingerprint = KanataM6SyntheticDataset.computeLogicalFingerprint(db, schema, false).overallDigestHex;
                }
                String prefix = "m7r3-" + r + "-", turn = prefix + "turn", batch = prefix + "batch", edit = prefix + "edit";
                long time = 1800000000000L + r * 1000L;
                JSONObject[] metrics = new JSONObject[SCENARIOS.length];
                String batchRestored, groupRestored, editFinal;
                try (SQLiteDatabase db = open(file, key, RW)) {
                    configure(db); counts(db, q, scale, 0, 0); // warm same connection
                    metrics[0] = measure(file, () -> tx(db, () -> {
                        for (int i=0; i<BATCH; i++) insert(db, q, prefix+"b"+i, "c1", "id-1", time+i, turn, batch, null);
                    }));
                }
                try (SQLiteDatabase db = open(file, key, RO)) {
                    counts(db, q, scale, BATCH, 0);
                    for (int i=0; i<BATCH; i++) row(db,q,prefix+"b"+i,"c1","id-1",body(prefix+"b"+i),time+i,1,false,turn,batch,null);
                    integrity(db);
                }
                try (SQLiteDatabase db = open(file, key, RW)) {
                    configure(db); counts(db, q, scale, BATCH, 0); cleanupBatch(db,prefix); counts(db,q,scale,0,0);
                    batchRestored = KanataM6SyntheticDataset.computeLogicalFingerprint(db,schema,false).overallDigestHex;
                    assertEquals(fingerprint, batchRestored);
                    metrics[1] = measure(file, () -> tx(db, () -> {
                        insert(db,q,prefix+"g0","c2","id-1",time,turn,batch,null);
                        insert(db,q,prefix+"g1","c2","inst-1",time+1,turn,batch,prefix+"g0");
                        insert(db,q,prefix+"g2","c2","inst-2",time+2,turn,batch,prefix+"g0");
                    }));
                }
                try (SQLiteDatabase db = open(file,key,RO)) {
                    counts(db,q,scale,0,3);
                    row(db,q,prefix+"g0","c2","id-1",body(prefix+"g0"),time,1,false,turn,batch,null);
                    row(db,q,prefix+"g1","c2","inst-1",body(prefix+"g1"),time+1,1,false,turn,batch,prefix+"g0");
                    row(db,q,prefix+"g2","c2","inst-2",body(prefix+"g2"),time+2,1,false,turn,batch,prefix+"g0");
                    integrity(db);
                }
                try (SQLiteDatabase db = open(file,key,RW)) {
                    configure(db); cleanupGroup(db,prefix); counts(db,q,scale,0,0);
                    groupRestored = KanataM6SyntheticDataset.computeLogicalFingerprint(db,schema,false).overallDigestHex;
                    assertEquals(fingerprint, groupRestored);
                    tx(db, () -> insert(db,q,edit,"c1","id-1",time,turn,batch,null));
                    // No seeded dependent rows use this new ID. This is an isolated audit SQL path.
                    counts(db,q,scale,1,0);
                    metrics[2] = measure(file, () -> {
                        revise(db,q,edit,1,"合成编辑",false,prefix+"a1",time+1);
                        row(db,q,edit,"c1","id-1","合成编辑",time,2,false,turn,batch,null);
                        audit(db,edit,prefix+"a1",1,body(edit),"合成编辑",false);
                        revise(db,q,edit,2,REDACTED,true,prefix+"a2",time+2);
                    });
                }
                try (SQLiteDatabase db = open(file,key,RO)) {
                    counts(db,q,scale,1,0); row(db,q,edit,"c1","id-1",REDACTED,time,3,true,turn,batch,null);
                    assertEquals(2,scalar(db,"SELECT count(*) FROM message_audits WHERE world_id=? AND message_id=?","w1",edit));
                    audit(db,edit,prefix+"a1",1,REDACTED,REDACTED,true); audit(db,edit,prefix+"a2",2,REDACTED,REDACTED,true);
                    integrity(db);
                    editFinal = KanataM6SyntheticDataset.computeLogicalFingerprint(db,schema,false).overallDigestHex;
                    assertFalse("Edited dataset must differ from baseline", fingerprint.equals(editFinal));
                }
                // Schema 003+ forbids deleting audits. No DML cleanup of edited rows/audits:
                // discard the whole private, synthetic database directory in finally instead.
                assertTrue("Android write verification VmHWM gate", rss("VmHWM") <= RSS_LIMIT);
                for (int i=0;i<metrics.length;i++) {
                    JSONObject value = metrics[i].put("runToken",token).put("scale",scale).put("round",r)
                            .put("scenario",SCENARIOS[i]).put("phase",PHASE).put("fixtureFingerprint",fingerprint)
                            .put("restoredFingerprint",i==0?batchRestored:i==1?groupRestored:JSONObject.NULL)
                            .put("postWriteFingerprint",i==2?editFinal:JSONObject.NULL)
                            .put("fixtureDisposition",i==2?"discard-isolated-db-with-immutable-audits":"reset-to-baseline")
                            .put("queryCatalogSha256",queryHash)
                            .put("verified",true).put("rowsWritten",i==0?BATCH:i==1?3:1)
                            .put("commits",i==2?2:1).put("readback", "reopened-bounded-exact-and-final-integrity")
                            .put("verificationHwmKiB",rss("VmHWM"));
                    String line = "WRITE_SAMPLE=" + value;
                    assertTrue("Short log record required", line.getBytes(StandardCharsets.UTF_8).length < 3000);
                    Log.i(TAG,line);
                }
            } finally {
                Arrays.fill(raw,(byte)0); if (key != null) Arrays.fill(key,(byte)0);
                deleteTree(dir);
            }
        }
    }
    private static void deleteTree(File file) {
        if (file.isDirectory()) { File[] children=file.listFiles(); assertNotNull(children); for(File child:children) deleteTree(child); }
        if (file.exists()) assertTrue(file.delete());
    }
    @Test public void m7_writes_1k() throws Exception { runScale(1000); }
    @Test public void m7_writes_10k() throws Exception { runScale(10000); }
    @Test public void m7_writes_100k() throws Exception { runScale(100000); }
}
