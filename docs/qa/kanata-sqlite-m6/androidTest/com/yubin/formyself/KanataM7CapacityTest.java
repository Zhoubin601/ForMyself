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
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileReader;
import java.io.InputStream;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/** M7 synthetic instrumentation only. Native SQL execution, not a JS Repository or UI latency claim. */
@RunWith(AndroidJUnit4.class)
public class KanataM7CapacityTest {
    static { System.loadLibrary("sqlcipher"); }
    private static final String TAG = "KanataM7";
    private static final int RW = SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.NO_LOCALIZED_COLLATORS;
    private static final int RO = SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS;
    private static final String PW = "m7-synthetic-capacity-only";
    private static final long RSS_LIMIT = 512L * 1024;
    private static final String[] SCOPE = {"w1", "c1"};
    private static final int ROUNDS = 5;

    private interface Operation { void run() throws Exception; }

    private static long proc(String field) throws Exception {
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/self/status"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith(field + ":")) return Long.parseLong(line.trim().split("\\s+")[1]);
            }
        }
        throw new IllegalStateException("Missing process metric " + field);
    }

    private static byte[] key() throws Exception {
        byte[] raw = new byte[32];
        new SecureRandom().nextBytes(raw);
        try { return KanataKeyEnvelope.rawSqlCipherKey(raw); }
        finally { Arrays.fill(raw, (byte) 0); }
    }

    private static SQLiteDatabase open(File file, byte[] key, int flags) {
        return SQLiteDatabase.openDatabase(file.getAbsolutePath(), key, null, flags, (d,e) -> {}, null);
    }

    private static JSONObject queries(Context context) throws Exception {
        try (InputStream input = context.getAssets().open("m7-message-queries.json");
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] bytes = new byte[4096];
            int n;
            while ((n = input.read(bytes)) != -1) out.write(bytes, 0, n);
            return new JSONObject(out.toString("UTF-8"));
        }
    }

    private static long scalar(SQLiteDatabase db, String sql, String[] args) {
        try (Cursor c = db.rawQuery(sql, args)) {
            assertTrue(c.moveToFirst());
            return c.getLong(0);
        }
    }

    private static List<String> page(SQLiteDatabase db, String sql, String[] args) {
        List<String> ids = new ArrayList<>();
        try (Cursor c = db.rawQuery(sql, args)) {
            while (c.moveToNext()) {
                // Read the actual bounded transcript projection, not just count or ID.
                for (int i = 0; i < c.getColumnCount(); i++) if (!c.isNull(i)) c.getString(i);
                assertEquals("w1", c.getString(c.getColumnIndexOrThrow("world_id")));
                assertEquals("c1", c.getString(c.getColumnIndexOrThrow("conversation_id")));
                ids.add(c.getString(c.getColumnIndexOrThrow("id")));
            }
        }
        return ids;
    }

    private static String id(int n) { return String.format(java.util.Locale.ROOT, "msg-%06d", n); }
    private static List<String> expected(int start, int limit) {
        List<String> ids = new ArrayList<>();
        for (int n = start; n >= 0 && ids.size() < limit; n--) if (n % 10 != 0) ids.add(id(n));
        return ids;
    }

    private static void assertLocate(SQLiteDatabase db, String anchor, String locate, String[] args, int jump) {
        try (Cursor c = db.rawQuery(anchor, new String[]{"w1", "c1", id(jump)})) {
            assertTrue(c.moveToFirst()); assertEquals(1700000100000L + jump, c.getLong(1));
        }
        assertEquals(expected(jump, 51), page(db, locate, args));
    }

    private static void indexed(SQLiteDatabase db, int scale, String scenario, String sql, String[] args) throws Exception {
        StringBuilder plan = new StringBuilder();
        try (Cursor c = db.rawQuery("EXPLAIN QUERY PLAN " + sql, args)) {
            while (c.moveToNext()) plan.append(c.getString(3)).append('\n');
        }
        String details = plan.toString();
        Log.i(TAG, "PLAN=" + new JSONObject().put("scale", scale).put("scenario", scenario).put("detail", details));
        assertTrue("Index search missing: " + details, details.contains("SEARCH") && details.contains("INDEX"));
        if (!"locateAnchor".equals(scenario)) assertTrue("Expected messages_scope_time: " + details, details.contains("messages_scope_time"));
        assertFalse("Unexpected temporary sort: " + details, details.contains("TEMP B-TREE"));
    }

    private static final class Sampler implements AutoCloseable {
        final File db;
        final AtomicBoolean running = new AtomicBoolean(true);
        final Thread thread;
        volatile long rssPeakKiB, dbPeakBytes, walPeakBytes;
        volatile int observations;
        volatile Exception failure;
        Sampler(File db) throws Exception {
            this.db = db;
            sample();
            thread = new Thread(() -> {
                try {
                    while (running.get()) { sample(); SystemClock.sleep(10); }
                } catch (Exception e) { failure = e; }
            }, "m7-rss-sampler");
            thread.start();
        }
        void sample() throws Exception {
            rssPeakKiB = Math.max(rssPeakKiB, proc("VmRSS"));
            dbPeakBytes = Math.max(dbPeakBytes, db.length());
            walPeakBytes = Math.max(walPeakBytes, KanataM6SyntheticDataset.walSizeBytes(db));
            observations++;
        }
        @Override public void close() throws Exception {
            running.set(false);
            thread.join(2000);
            assertFalse("M7 sampler still running", thread.isAlive());
            if (failure != null) throw failure;
            sample();
        }
    }

    private static void measure(int scale, int round, String scenario, String phase, String fingerprint,
                                File db, Operation operation) throws Exception {
        long rssBefore = proc("VmRSS");
        String gcBefore = Debug.getRuntimeStat("art.gc.gc-count");
        Sampler sampler = new Sampler(db);
        long cpu = Process.getElapsedCpuTime();
        long start = SystemClock.elapsedRealtimeNanos();
        double ms;
        long cpuMs;
        try {
            operation.run();
            ms = (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0;
            cpuMs = Process.getElapsedCpuTime() - cpu;
        } finally { sampler.close(); }
        long hwm = proc("VmHWM");
        JSONObject sample = new JSONObject().put("scale", scale).put("round", round)
                .put("scenario", scenario).put("phase", phase).put("fixtureFingerprint", fingerprint)
                .put("totalMs", ms).put("cpuMs", cpuMs).put("rssBeforeKiB", rssBefore)
                .put("rssAfterKiB", proc("VmRSS")).put("rssHwmKiB", hwm)
                .put("sampledRssPeakKiB", sampler.rssPeakKiB).put("samplerObservations", sampler.observations)
                .put("dbBytes", db.length()).put("walBytes", KanataM6SyntheticDataset.walSizeBytes(db))
                .put("dbPeakBytes", sampler.dbPeakBytes).put("walPeakBytes", sampler.walPeakBytes)
                .put("javaHeapBytes", Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory())
                .put("nativeHeapBytes", Debug.getNativeHeapAllocatedSize())
                .put("gcCountBefore", gcBefore).put("gcCountAfter", Debug.getRuntimeStat("art.gc.gc-count"))
                .put("pid", Process.myPid()).put("verified", true);
        Log.i(TAG, "SAMPLE=" + sample);
        assertTrue("Android process VmHWM exceeds 512 MiB", hwm > 0 && hwm <= RSS_LIMIT);
    }

    private void runScale(int scale) throws Exception {
        Context instr = InstrumentationRegistry.getInstrumentation().getContext();
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.yubin.formyself.m2qa", target.getPackageName());
        JSONObject q = queries(instr);
        KanataM6PortableCatalog catalog = KanataM6PortableCatalog.load(instr);
        File dir = new File(target.getCacheDir(), "m7-synthetic-" + UUID.randomUUID());
        assertTrue(dir.mkdir());
        File source = new File(dir, "source.db");
        byte[] sourceKey = key(), targetKey = key();
        try {
            long started = SystemClock.elapsedRealtimeNanos();
            long cpuStarted = Process.getElapsedCpuTime();
            KanataM6SyntheticDataset.populateUniformDataset(source, sourceKey, catalog, scale);
            double seedMs = (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0;
            long seedCpuMs = Process.getElapsedCpuTime() - cpuStarted;
            final String physical, projected;
            try (SQLiteDatabase db = open(source, sourceKey, RO)) {
                KanataM6SyntheticDataset.LogicalSummary full = KanataM6SyntheticDataset.computeLogicalFingerprint(db, catalog, false);
                assertEquals((long) scale, full.tableRowCounts.get("messages").longValue());
                physical = full.overallDigestHex;
                projected = KanataM6SyntheticDataset.computeLogicalFingerprint(db, catalog, true).overallDigestHex;
                JSONObject lengths = new JSONObject();
                try (Cursor c = db.rawQuery("SELECT length(content),count(*) FROM messages GROUP BY length(content) ORDER BY length(content)", null)) {
                    while (c.moveToNext()) lengths.put(c.getString(0), c.getLong(1));
                }
                Log.i(TAG, "FIXTURE=" + new JSONObject().put("scale", scale).put("generator", "KanataM6SyntheticDataset")
                        .put("seed", "deterministic-formula-no-prng").put("physicalSha256", physical)
                        .put("projectedSha256", projected).put("worlds", 1).put("conversations", 2)
                        .put("c1Messages", scale * 9 / 10).put("c2Messages", scale / 10)
                        .put("bodyLengthSqlCodePointHistogram", lengths).put("seedMs", seedMs).put("seedCpuMs", seedCpuMs));
            }
            String recent = q.getString("recentTranscript"), older = q.getString("olderTranscript");
            String locate = q.getString("startingAtTranscript"), anchor = q.getString("transcriptAnchor");
            String[] recentArgs = {"w1", "c1", "51"};
            List<String> first = expected(scale - 1, 51);
            int cursor = Integer.parseInt(first.get(49).substring(4));
            String[] olderArgs = {"w1", "c1", Long.toString(1700000100000L + cursor), id(cursor), "51"};
            int jump = 777;
            String[] locateArgs = {"w1", "c1", Long.toString(1700000100000L + jump), id(jump), "51"};
            for (int round = 1; round <= ROUNDS; round++) {
                final int r = round;
                // Connection reopen is not an OS-cache cold start. No cache dropping or forced GC.
                measure(scale, r, "recent50", "connection-reopen", physical, source, () -> {
                    try (SQLiteDatabase db = open(source, sourceKey, RO)) { assertEquals(first, page(db, recent, recentArgs)); }
                });
                measure(scale, r, "older50", "connection-reopen", physical, source, () -> {
                    try (SQLiteDatabase db = open(source, sourceKey, RO)) { assertEquals(expected(cursor - 1, 51), page(db, older, olderArgs)); }
                });
                measure(scale, r, "locate50", "connection-reopen", physical, source, () -> {
                    try (SQLiteDatabase db = open(source, sourceKey, RO)) { assertLocate(db, anchor, locate, locateArgs, jump); }
                });
                try (SQLiteDatabase db = open(source, sourceKey, RW)) {
                    db.execSQL("PRAGMA foreign_keys=ON");
                    assertEquals(1, scalar(db, "PRAGMA foreign_keys", null));
                    assertEquals(first, page(db, recent, recentArgs)); // warm the same connection before measurements
                    if (r == 1) {
                        indexed(db, scale, "recent50", recent, recentArgs);
                        indexed(db, scale, "older50", older, olderArgs);
                        indexed(db, scale, "locate50", locate, locateArgs);
                        indexed(db, scale, "locateAnchor", anchor, new String[]{"w1", "c1", id(jump)});
                    }
                    measure(scale, r, "recent50", "warm-connection", physical, source, () -> assertEquals(first, page(db, recent, recentArgs)));
                    measure(scale, r, "older50", "warm-connection", physical, source, () -> assertEquals(expected(cursor - 1, 51), page(db, older, olderArgs)));
                    measure(scale, r, "locate50", "warm-connection", physical, source, () -> {
                        assertLocate(db, anchor, locate, locateArgs, jump);
                    });
                    measure(scale, r, "scopeCountAndIsolation", "warm-connection", physical, source, () -> {
                        assertEquals(scale * 9L / 10, scalar(db, q.getString("count"), SCOPE));
                        assertEquals(scale / 10L, scalar(db, q.getString("count"), new String[]{"w1", "c2"}));
                        assertEquals(0, scalar(db, q.getString("count"), new String[]{"missing-world", "c1"}));
                        assertTrue(page(db, recent, new String[]{"missing-world", "c1", "51"}).isEmpty());
                    });
                    measure(scale, r, "memorySourceRevisionSql", "warm-connection", physical, source, () -> {
                        try (Cursor c = db.rawQuery("SELECT m.id,m.revision,s.message_revision FROM memory_sources s JOIN messages m ON m.world_id=s.world_id AND m.id=s.message_id WHERE s.world_id=? AND s.memory_id=?", new String[]{"w1", "mem-1"})) {
                            assertTrue(c.moveToFirst()); assertEquals("msg-000000", c.getString(0));
                            assertEquals(2, c.getInt(1)); assertEquals(1, c.getInt(2)); assertFalse(c.moveToNext());
                        }
                    });
                    String tempId = "m7-write-" + r;
                    measure(scale, r, "singleInsertSqlCommit", "warm-connection", physical, source, () -> {
                        db.beginTransactionNonExclusive();
                        try {
                            db.execSQL(q.getString("insert"), new Object[]{tempId, "w1", "c1", "user", "user", "id-1", "synthetic",
                                    "synthetic M7 write", 1800000000000L + r, 1, "complete", "m7-turn-" + r,
                                    "m7-batch-" + r, null, null, null, "{}"});
                            db.setTransactionSuccessful();
                        } finally { db.endTransaction(); }
                        assertEquals(1, scalar(db, "SELECT count(*) FROM messages WHERE id=?", new String[]{tempId}));
                    });
                    db.execSQL("DELETE FROM messages WHERE world_id=? AND conversation_id=? AND id=?", new Object[]{"w1", "c1", tempId});
                }
                try (SQLiteDatabase check = open(source, sourceKey, RO)) {
                    assertEquals(physical, KanataM6SyntheticDataset.computeLogicalFingerprint(check, catalog, false).overallDigestHex);
                }
                File spool = new File(dir, "spool-" + r), staging = new File(dir, "stage-" + r);
                assertTrue(spool.mkdir() && staging.mkdir());
                File backup = new File(dir, "round-" + r + ".kpb1"), active = new File(dir, "restore-" + r + ".db");
                String task = "m7-" + scale + "-" + r;
                measure(scale, r, "schemeCExport", "fresh-output", physical, source, () -> {
                    KanataM6SchemeCExporter.ExportMetrics metrics = KanataM6SchemeCExporter.exportToSpool(
                            source.getPath(), sourceKey, PW, catalog, new KanataM6SnapshotOwner.WriteGate(), spool, backup,
                            null, null, new AtomicBoolean(false), null, task + "-export");
                    assertTrue(metrics.finalFileBytes > 0 && backup.length() == metrics.finalFileBytes);
                });
                measure(scale, r, "stagingRestoreAndVerifiedApply", "fresh-output", physical, active, () -> {
                    KanataM6StagingRestoreEngine.PreparedStagingArtifact staged = KanataM6StagingRestoreEngine.prepareStagingFromFile(
                            backup, PW, catalog, dir, staging, targetKey, null, KanataM6StagingRestoreEngine.DEFAULT_BATCH_SIZE,
                            new AtomicBoolean(false), null, task + "-restore");
                    try {
                        assertEquals(50, staged.footerVerifiers.size());
                        assertEquals((long) scale, staged.messageCount);
                        assertTrue(staged.metrics.maxBatchRows <= KanataM6StagingRestoreEngine.DEFAULT_BATCH_SIZE);
                        KanataM6StagingRestoreEngine.applyVerifiedGeneration(staged.stagingDbFile, staged.stagingSha256Hex, false,
                                active, targetKey, task + "-restore", new AtomicBoolean(false), null);
                        try (SQLiteDatabase db = open(active, targetKey, RO)) {
                            assertEquals(projected, KanataM6SyntheticDataset.computeLogicalFingerprint(db, catalog, true).overallDigestHex);
                            try (Cursor integrity = db.rawQuery("PRAGMA integrity_check", null)) {
                                assertTrue(integrity.moveToFirst()); assertEquals("ok", integrity.getString(0));
                            }
                            try (Cursor cipher = db.rawQuery("PRAGMA cipher_integrity_check", null);
                                 Cursor foreign = db.rawQuery("PRAGMA foreign_key_check", null)) {
                                assertEquals(0, cipher.getCount()); assertEquals(0, foreign.getCount());
                            }
                        }
                    } finally { staged.destroyStaging(); }
                });
                Log.i(TAG, "PACKAGE=" + new JSONObject().put("scale", scale).put("round", r).put("bytes", backup.length()));
                SQLiteDatabase.deleteDatabase(active);
                assertTrue(backup.delete());
                deleteTree(spool); deleteTree(staging);
            }
        } finally {
            KanataM6PortableCrypto.zeroize(sourceKey, targetKey);
            deleteTree(dir);
        }
    }

    private static void deleteTree(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) deleteTree(child);
        }
        if (file.exists()) assertTrue("Synthetic cleanup failed: " + file.getName(), file.delete());
    }

    @Test public void m7_1k() throws Exception { runScale(1_000); }
    @Test public void m7_10k() throws Exception { runScale(10_000); }
    @Test public void m7_100k() throws Exception { runScale(100_000); }
}
