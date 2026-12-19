package com.yubin.formyself;

import static org.junit.Assert.*;

import android.content.Context;
import android.database.Cursor;
import android.util.Log;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.PluginCall;

import net.zetetic.database.sqlcipher.SQLiteDatabase;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * KANATA M6-03-R3-01 Deterministic Native SQLite Admission Barrier Verification Suite.
 *
 * Covers:
 * - Test 1: SQLite Admission Race Test (drain completed -> paused BEFORE GATE persistence ->
 *           real KanataSqlitePlugin prepare/unlock/begin/execute/commit/query/rollback/health/completeOpen/close
 *           and concurrent threads are all rejected; active tx rolled back; zero writes; then GATE persists
 *           and continues rejecting).
 * - Test 2: Admission Lifecycle & Lease Invariants (OPEN -> CLOSING -> CLOSED, in-flight operation completes,
 *           in-flight cross-bridge transaction rolls back safely, idempotent repeated closeAdmission,
 *           idempotent repeated Lease release, FINALIZED verified reopen & target generation read).
 * - Test 3: Failure & Cold-Start Fail-Closed Matrix (drain timeout, drain exception, GATE write failure,
 *           GATE write ambiguous outcome, cold-start restart after GATE / PREPARED / DECISION,
 *           and recovery convergence to FINALIZED).
 * - Test 4: Legacy Compatibility (uninitialized Legacy Clean opens without creating control root;
 *           Legacy Conflict & Legacy Pending remain CLOSED without deleting orphan markers).
 *
 * Zero Thread.sleep usage: all concurrency interleavings use CountDownLatch / CyclicBarrier / explicit hooks.
 */
@RunWith(AndroidJUnit4.class)
public class KanataM603R3AdmissionBarrierTest {
    private static final String TAG = "KanataM603R3";
    private static final String BACKUP_PW = "Synthetic-M603R3-Backup-Pass!";
    private static final String MASTER_PW = "Synthetic-M603R3-Master-Pass!";

    // Official whitelisted business statements from kanata-sqlite-catalog.json
    private static final String STMT_GET_CONVERSATION =
            "223fe1bad3bdcf9283798084bbcdd6a096a330d28754de5f4bc7dab8f6214de5";
    private static final String STMT_EDIT_GROUP_REVISION =
            "8aa210052221e148c2e863b8f1749b5e078c63d1a6ad0c6cf2f247b9a7f53239";
    private static final String STMT_COUNT_MESSAGES_IN_CONV =
            "3519ab1946f14b739048dac91e366a9efc0bd9db1fc603ad24785c851c84bfbd";

    private Context ctx;
    private File testRoot;
    private File controlRoot;
    private String hmacAlias;
    private String aeadAlias;
    private KanataM6PortableCatalog catalog;
    private final List<String> createdAliases = new ArrayList<>();

    private static final class CallOutcome {
        final boolean resolved;
        final JSObject data;
        final String errorMessage;
        final String errorCode;

        CallOutcome(boolean resolved, JSObject data, String errorMessage, String errorCode) {
            this.resolved = resolved;
            this.data = data != null ? data : new JSObject();
            this.errorMessage = errorMessage;
            this.errorCode = errorCode;
        }

        @Override
        public String toString() {
            return "CallOutcome{resolved=" + resolved + ", errorCode=" + errorCode
                    + ", errorMessage=" + errorMessage + ", data=" + data + "}";
        }
    }

    private static final class CapturingPluginCall extends PluginCall {
        final CompletableFuture<CallOutcome> future = new CompletableFuture<>();

        CapturingPluginCall(String pluginId, String methodName, JSObject data) {
            super(null, pluginId, "r3-" + UUID.randomUUID(), methodName, data != null ? data : new JSObject());
        }

        @Override
        public void resolve(JSObject data) {
            future.complete(new CallOutcome(true, data, null, null));
        }

        @Override
        public void resolve() {
            future.complete(new CallOutcome(true, new JSObject(), null, null));
        }

        @Override
        public void reject(String msg, String code, Exception ex, JSObject data) {
            future.complete(new CallOutcome(false, data, msg, code));
        }

        CallOutcome await(long timeoutMs) throws Exception {
            return future.get(timeoutMs, TimeUnit.MILLISECONDS);
        }
    }

    private static final class PluginHandles {
        final KanataSqlitePlugin sqlite;
        final KanataM6RestoreBridgePlugin restore;

        PluginHandles(KanataSqlitePlugin sqlite, KanataM6RestoreBridgePlugin restore) {
            this.sqlite = sqlite;
            this.restore = restore;
        }
    }

    @Before
    public void setUp() throws Exception {
        System.loadLibrary("sqlcipher");
        ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.yubin.formyself.m2qa", ctx.getPackageName());
        catalog = KanataM6PortableCatalog.load(ctx);
        String runId = "m603r3-" + UUID.randomUUID().toString().substring(0, 8);
        testRoot = new File(ctx.getNoBackupFilesDir(), runId);
        assertTrue(testRoot.mkdirs());
        controlRoot = new File(testRoot, "tx-control");
        hmacAlias = "com.yubin.formyself.r3.hmac." + runId;
        aeadAlias = "com.yubin.formyself.r3.aead." + runId;
        createdAliases.add(hmacAlias);
        createdAliases.add(aeadAlias);

        cleanLegacyArtifacts();
        deleteQuiet(new File(ctx.getNoBackupFilesDir(), "kanata-sqlite-v1"));
        KanataM6RestoreBridgePlugin.setTestAfterDrainBeforeGateHook(null);
        KanataM6RestoreBridgePlugin.setTestGateFaultInjector(KanataDurableTxControl.FaultInjector.NONE);
        KanataM6RestoreBridgePlugin.setTestFailNextVerifyApply(false);
        KanataM6RestoreBridgePlugin.clearCallTrace();
        KanataM6RestoreBridgePlugin.setTestControlRootOverride(controlRoot);
    }

    @After
    public void tearDown() {
        KanataM6RestoreBridgePlugin.setTestAfterDrainBeforeGateHook(null);
        KanataM6RestoreBridgePlugin.setTestGateFaultInjector(KanataDurableTxControl.FaultInjector.NONE);
        KanataM6RestoreBridgePlugin.setTestFailNextVerifyApply(false);
        KanataM6RestoreBridgePlugin.clearCallTrace();
        KanataM6RestoreBridgePlugin.setTestControlRootOverride(null);
        KanataSqlitePlugin.resetAdmissionForSyntheticTest();
        cleanLegacyArtifacts();
        deleteQuiet(new File(ctx.getNoBackupFilesDir(), "kanata-sqlite-v1"));
        deleteQuiet(testRoot);
        try {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            for (String alias : createdAliases) {
                if (ks.containsAlias(alias)) ks.deleteEntry(alias);
            }
        } catch (Exception ignored) {}
    }

    private void cleanLegacyArtifacts() {
        File dir = new File(ctx.getFilesDir(), "formyself");
        for (String name : new String[] {
                "restore-v1.enc", "restore-v1.commit", "restore-v1.tmp",
                "restore-v1.enc.commit", "restore-v1.enc.tmp",
                "kanata-v1.enc", "kanata-v1.enc.bak", "kanata-v1.enc.tmp"
        }) {
            new File(dir, name).delete();
        }
        deleteQuiet(new File(dir, "kanata-pages-v1"));
        ctx.getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE)
                .edit().remove("my_kanata_recovery_encrypted_v1").commit();
    }

    private static void deleteQuiet(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteQuiet(k);
        }
        f.delete();
    }

    private void stampOfficialSchemaJournalForTest(SQLiteDatabase db) throws Exception {
        byte[] catalogBytes;
        try (java.io.InputStream is = ctx.getAssets().open("kanata-sqlite-catalog.json");
             java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) != -1) out.write(buf, 0, n);
            catalogBytes = out.toByteArray();
        }
        org.json.JSONArray journal = new JSONObject(new String(catalogBytes, StandardCharsets.UTF_8))
                .getJSONArray("journal");
        long nowMs = System.currentTimeMillis();
        db.beginTransactionNonExclusive();
        try {
            for (int i = 0; i < journal.length(); i++) {
                JSONObject entry = journal.getJSONObject(i);
                db.execSQL("INSERT INTO schema_migrations(version, name, checksum) VALUES(?, ?, ?)",
                        new Object[] { entry.getInt("version"), entry.getString("name"), entry.getString("checksum") });
                db.execSQL("INSERT INTO schema_migration_applications(version, applied_at, time_source) VALUES(?, ?, 'js-wall-clock-utc-ms')",
                        new Object[] { entry.getInt("version"), nowMs });
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private KanataDurableTxControl.GenerationRegistration seedControlRoot(
            File root, String hAlias, String aAlias, String genId, int messages) throws Exception {
        File initKpb1 = exportSyntheticKpb1("seed-" + genId, messages);
        KanataDurableTxControl.GenerationRegistration initGen =
                KanataM6GenerationStore.createInitialGenerationWithPopulator(
                        root, genId, MASTER_PW,
                        (dbFile, rawKey) -> {
                            File work = new File(testRoot, "seed-stage-" + genId);
                            assertTrue(work.mkdirs());
                            try {
                                KanataM6StagingRestoreEngine.PreparedStagingArtifact art =
                                        KanataM6StagingRestoreEngine.prepareStagingFromFile(
                                                initKpb1, BACKUP_PW, catalog, work, work,
                                                rawKey, null, 500, new AtomicBoolean(false),
                                                new KanataM6StagingRestoreEngine.StagingHooks() {},
                                                "seed-" + genId);
                                android.system.Os.rename(art.stagingDbFile.getPath(), dbFile.getPath());
                                new File(art.stagingDbFile.getPath() + "-wal").delete();
                                new File(art.stagingDbFile.getPath() + "-shm").delete();
                                try (SQLiteDatabase db = SQLiteDatabase.openDatabase(
                                        dbFile.getPath(), rawKey, null,
                                        SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.NO_LOCALIZED_COLLATORS, null, null)) {
                                    db.setForeignKeyConstraintsEnabled(true);
                                    stampOfficialSchemaJournalForTest(db);
                                    try (Cursor c = db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null)) {
                                        c.moveToFirst();
                                    }
                                }
                                new File(dbFile.getPath() + "-wal").delete();
                                new File(dbFile.getPath() + "-shm").delete();
                            } finally {
                                deleteQuiet(work);
                            }
                        });
        KanataM6GenerationStore.installRecoveryVerifier(root, MASTER_PW);
        KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.initializeControlRoot(
                ctx, root, hAlias, aAlias, initGen.generationId, initGen,
                KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                KanataDurableTxControl.FaultInjector.NONE);
        assertFalse(st.blocked);
        return initGen;
    }

    private File exportSyntheticKpb1(String label, int messages) throws Exception {
        File srcDb = new File(testRoot, "src-" + label + ".db");
        File work = new File(testRoot, "exp-work-" + label);
        File out = new File(testRoot, label + ".kpb1");
        assertTrue(work.mkdirs());
        byte[] dek = new byte[32];
        new SecureRandom().nextBytes(dek);
        byte[] rawKey = KanataKeyEnvelope.rawSqlCipherKey(dek);
        try {
            KanataM6SyntheticDataset.populateUniformDataset(srcDb, rawKey, catalog, messages);
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(
                    srcDb.getPath(), rawKey, null, SQLiteDatabase.OPEN_READWRITE, null, null)) {
                db.execSQL("UPDATE worlds SET name = ? WHERE id = 'w1'", new Object[] { "world-" + label });
            }
            KanataM6SchemeCExporter.exportToSpool(
                    srcDb.getAbsolutePath(), rawKey, BACKUP_PW, catalog,
                    new KanataM6SnapshotOwner.WriteGate(), work, out,
                    null, null, new AtomicBoolean(false), null, null);
            assertTrue(out.isFile() && out.length() > 0);
            return out;
        } finally {
            Arrays.fill(dek, (byte) 0);
            Arrays.fill(rawKey, (byte) 0);
            srcDb.delete();
            new File(srcDb.getPath() + "-wal").delete();
            new File(srcDb.getPath() + "-shm").delete();
            deleteQuiet(work);
        }
    }

    private PluginHandles obtainPlugins(ActivityScenario<KanataM6BridgeActivity> scenario) throws Exception {
        AtomicReference<PluginHandles> ref = new AtomicReference<>();
        CountDownLatch ready = new CountDownLatch(1);
        scenario.onActivity(act -> {
            KanataSqlitePlugin sqlite = (KanataSqlitePlugin) act.getBridge().getPlugin("KanataSqlite").getInstance();
            KanataM6RestoreBridgePlugin restore =
                    (KanataM6RestoreBridgePlugin) act.getBridge().getPlugin("KanataM6RestoreBridge").getInstance();
            ref.set(new PluginHandles(sqlite, restore));
            ready.countDown();
        });
        assertTrue(ready.await(10, TimeUnit.SECONDS));
        PluginHandles handles = ref.get();
        assertNotNull(handles);
        assertNotNull(handles.sqlite);
        assertNotNull(handles.restore);
        return handles;
    }

    private CallOutcome callPrepare(KanataSqlitePlugin sqlite, boolean create, long rev, long gen) throws Exception {
        JSObject data = new JSObject()
                .put("create", create)
                .put("sessionRevision", rev)
                .put("ownerGeneration", gen);
        CapturingPluginCall call = new CapturingPluginCall("KanataSqlite", "prepare", data);
        sqlite.prepare(call);
        return call.await(15_000L);
    }

    private CallOutcome callUnlock(KanataSqlitePlugin sqlite, String token, String kekHex, long rev, long gen) throws Exception {
        JSObject data = new JSObject()
                .put("token", token)
                .put("kek", kekHex)
                .put("sessionRevision", rev)
                .put("ownerGeneration", gen);
        CapturingPluginCall call = new CapturingPluginCall("KanataSqlite", "unlock", data);
        sqlite.unlock(call);
        return call.await(20_000L);
    }

    private CallOutcome callCompleteOpen(KanataSqlitePlugin sqlite, String lease, long rev, long gen) throws Exception {
        JSObject data = new JSObject()
                .put("lease", lease)
                .put("sessionRevision", rev)
                .put("ownerGeneration", gen);
        CapturingPluginCall call = new CapturingPluginCall("KanataSqlite", "completeOpen", data);
        sqlite.completeOpen(call);
        return call.await(15_000L);
    }

    private CallOutcome callBegin(KanataSqlitePlugin sqlite, String lease, long rev, long gen) throws Exception {
        JSObject data = new JSObject()
                .put("lease", lease)
                .put("sessionRevision", rev)
                .put("ownerGeneration", gen);
        CapturingPluginCall call = new CapturingPluginCall("KanataSqlite", "begin", data);
        sqlite.begin(call);
        return call.await(15_000L);
    }

    private CallOutcome callQuery(
            KanataSqlitePlugin sqlite, String lease, String tx, long rev, long gen,
            String statementId, Object... params) throws Exception {
        JSArray arr = new JSArray();
        for (Object p : params) arr.put(p);
        JSObject data = new JSObject()
                .put("lease", lease)
                .put("transaction", tx)
                .put("sessionRevision", rev)
                .put("ownerGeneration", gen)
                .put("statement", statementId)
                .put("parameters", arr);
        CapturingPluginCall call = new CapturingPluginCall("KanataSqlite", "query", data);
        sqlite.query(call);
        return call.await(15_000L);
    }

    private CallOutcome callExecute(
            KanataSqlitePlugin sqlite, String lease, String tx, long rev, long gen,
            String statementId, Object... params) throws Exception {
        JSArray arr = new JSArray();
        for (Object p : params) arr.put(p);
        JSObject data = new JSObject()
                .put("lease", lease)
                .put("transaction", tx)
                .put("sessionRevision", rev)
                .put("ownerGeneration", gen)
                .put("statement", statementId)
                .put("parameters", arr);
        CapturingPluginCall call = new CapturingPluginCall("KanataSqlite", "execute", data);
        sqlite.execute(call);
        return call.await(15_000L);
    }

    private CallOutcome callCommit(KanataSqlitePlugin sqlite, String lease, String tx, long rev, long gen) throws Exception {
        JSObject data = new JSObject()
                .put("lease", lease)
                .put("transaction", tx)
                .put("sessionRevision", rev)
                .put("ownerGeneration", gen);
        CapturingPluginCall call = new CapturingPluginCall("KanataSqlite", "commit", data);
        sqlite.commit(call);
        return call.await(15_000L);
    }

    private CallOutcome callRollback(KanataSqlitePlugin sqlite, String lease, String tx, long rev, long gen) throws Exception {
        JSObject data = new JSObject()
                .put("lease", lease)
                .put("transaction", tx)
                .put("sessionRevision", rev)
                .put("ownerGeneration", gen);
        CapturingPluginCall call = new CapturingPluginCall("KanataSqlite", "rollback", data);
        sqlite.rollback(call);
        return call.await(15_000L);
    }

    private CallOutcome callHealth(KanataSqlitePlugin sqlite, String lease, long rev, long gen) throws Exception {
        JSObject data = new JSObject()
                .put("lease", lease)
                .put("sessionRevision", rev)
                .put("ownerGeneration", gen);
        CapturingPluginCall call = new CapturingPluginCall("KanataSqlite", "health", data);
        sqlite.health(call);
        return call.await(15_000L);
    }

    private CallOutcome callClose(KanataSqlitePlugin sqlite) throws Exception {
        CapturingPluginCall call = new CapturingPluginCall("KanataSqlite", "close", new JSObject());
        sqlite.close(call);
        return call.await(15_000L);
    }

    private String openReadySqliteSession(KanataSqlitePlugin sqlite, long rev, long gen) throws Exception {
        CallOutcome prep = callPrepare(sqlite, false, rev, gen);
        assertTrue("prepare failed: " + prep, prep.resolved);
        String token = prep.data.getString("token");
        String salt = prep.data.getString("salt");
        byte[] kek = KanataM6GenerationStore.deriveLocalKek(MASTER_PW, salt);
        String kekHex = KanataM6PortableCrypto.bytesToHex(kek);
        Arrays.fill(kek, (byte) 0);
        CallOutcome unlocked = callUnlock(sqlite, token, kekHex, rev, gen);
        assertTrue("unlock failed: " + unlocked, unlocked.resolved);
        String lease = unlocked.data.getString("lease");
        CallOutcome completed = callCompleteOpen(sqlite, lease, rev, gen);
        assertTrue("completeOpen failed: " + completed, completed.resolved);
        return lease;
    }

    private long readConversationRevisionDirect(File root, String genId, String convId) throws Exception {
        System.loadLibrary("sqlcipher");
        File genDir = KanataDurableTxControl.generationDir(root, genId);
        File dbFile = new File(genDir, "kanata.db");
        android.util.AtomicFile envFile = new android.util.AtomicFile(new File(genDir, "envelope.json"));
        JSONObject header = KanataKeyEnvelope.readHeader(envFile);
        byte[] kek = KanataM6GenerationStore.deriveLocalKek(MASTER_PW, header.getString("salt"));
        byte[] dek = KanataKeyEnvelope.unwrap(kek, header);
        byte[] rawKey = KanataKeyEnvelope.rawSqlCipherKey(dek);
        Arrays.fill(kek, (byte) 0);
        Arrays.fill(dek, (byte) 0);
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(
                dbFile.getPath(), rawKey, null,
                SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS, null, null);
             Cursor c = db.rawQuery("SELECT revision FROM conversations WHERE world_id='w1' AND id=?",
                     new Object[] { convId })) {
            assertTrue("Missing conversation " + convId, c.moveToFirst());
            return c.getLong(0);
        } finally {
            Arrays.fill(rawKey, (byte) 0);
        }
    }

    private void assertRejectedAdmissionClosed(String label, CallOutcome outcome) {
        assertFalse(label + " must be rejected while Admission is closed: " + outcome, outcome.resolved);
        assertEquals(label + " error code mismatch: " + outcome,
                "KANATA_SQLITE_ADMISSION_CLOSED", outcome.errorCode);
    }

    /**
     * Test 1: SQLite Admission Race Test.
     * Proves that between drain completion and GATE persistence, NO ordinary SQLite writer can enter
     * via real Native Bridge (prepare -> unlock -> begin / execute / commit / query / rollback / health / close),
     * even under synchronized concurrent contention, and active uncommitted transactions are rolled back cleanly.
     */
    @Test
    public void test01_sqliteAdmissionRaceBetweenDrainAndGatePersistence() throws Exception {
        KanataDurableTxControl.GenerationRegistration initGen =
                seedControlRoot(controlRoot, hmacAlias, aeadAlias, "gen-r3-race-init", 15);
        KanataDurableTxControl.AuthoritativeState beforeState = KanataDurableTxControl.probe(
                ctx, controlRoot, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                KanataDurableTxControl.FaultInjector.NONE);

        try (ActivityScenario<KanataM6BridgeActivity> scenario = ActivityScenario.launch(KanataM6BridgeActivity.class)) {
            PluginHandles handles = obtainPlugins(scenario);
            assertEquals(KanataSqlitePlugin.AdmissionState.OPEN, KanataSqlitePlugin.getAdmissionState());

            // 1) Establish real SQLite instance and active uncommitted write transaction
            String lease = openReadySqliteSession(handles.sqlite, 1L, 1L);
            assertEquals(1, KanataSqlitePlugin.getActiveConnectionCount());
            CallOutcome beginRes = callBegin(handles.sqlite, lease, 1L, 1L);
            assertTrue("begin failed: " + beginRes, beginRes.resolved);
            String txId = beginRes.data.getString("transaction");
            assertEquals(1, KanataSqlitePlugin.getActiveTransactionCount());

            // Write inside open transaction (uncommitted): bumps conversations.c2.revision 1 -> 2
            CallOutcome execRes = callExecute(handles.sqlite, lease, txId, 1L, 1L,
                    STMT_EDIT_GROUP_REVISION, "w1", "c2", 1);
            assertTrue("execute inside tx failed: " + execRes, execRes.resolved);
            assertEquals(1, execRes.data.getInt("affectedRows"));

            // 2) Install deterministic barrier hook pausing AFTER drain and BEFORE GATE persistence
            CountDownLatch drainDonePausedBeforeGate = new CountDownLatch(1);
            CountDownLatch resumeGatePersistence = new CountDownLatch(1);
            KanataM6RestoreBridgePlugin.setTestAfterDrainBeforeGateHook(() -> {
                drainDonePausedBeforeGate.countDown();
                try {
                    if (!resumeGatePersistence.await(20, TimeUnit.SECONDS)) {
                        throw new RuntimeException("Timed out waiting for resumeGatePersistence latch");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException(e);
                }
            });

            // 3) Launch real beginGateAndDrain via real Native Bridge Plugin
            CapturingPluginCall gateCall = new CapturingPluginCall("KanataM6RestoreBridge", "beginGateAndDrain",
                    new JSObject()
                            .put("txnId", "txn-r3-race-01")
                            .put("ownerId", "owner-r3-race")
                            .put("epoch", 1L)
                            .put("expectedSeq", beforeState.headRecord.sequence)
                            .put("expectedDigest", beforeState.headRecord.recordDigest)
                            .put("inputDigest", "a".repeat(64)));
            handles.restore.beginGateAndDrain(gateCall);

            // 4) Wait until Admission is CLOSED and drain finished, while GATE is NOT YET persisted
            assertTrue("Expected beginGateAndDrain to reach post-drain pre-GATE barrier",
                    drainDonePausedBeforeGate.await(15, TimeUnit.SECONDS));

            assertEquals("Admission must be CLOSED before GATE persistence",
                    KanataSqlitePlugin.AdmissionState.CLOSED, KanataSqlitePlugin.getAdmissionState());
            assertEquals("No active operations may remain after drain", 0, KanataSqlitePlugin.getActiveOperationCount());
            assertEquals("No active connections may remain after drain", 0, KanataSqlitePlugin.getActiveConnectionCount());
            assertEquals("No active transactions may remain after drain", 0, KanataSqlitePlugin.getActiveTransactionCount());

            // Prove disk state is STILL FINALIZED (GATE has NOT been persisted yet -> exact race window!)
            KanataDurableTxControl.AuthoritativeState midState = KanataDurableTxControl.probe(
                    ctx, controlRoot, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                    KanataDurableTxControl.FaultInjector.NONE);
            assertEquals("Test must be paused strictly BEFORE GATE persistence",
                    KanataDurableTxControl.STATE_FINALIZED, midState.headRecord.state);
            assertFalse(midState.blocked);

            // 5) Attempt ALL real Native Bridge entries inside the pre-GATE race window
            assertRejectedAdmissionClosed("pre-GATE prepare(create=false)",
                    callPrepare(handles.sqlite, false, 2L, 1L));
            assertRejectedAdmissionClosed("pre-GATE prepare(create=true)",
                    callPrepare(handles.sqlite, true, 2L, 1L));
            assertRejectedAdmissionClosed("pre-GATE unlock",
                    callUnlock(handles.sqlite, "stale-token", "00".repeat(32), 2L, 1L));
            assertRejectedAdmissionClosed("pre-GATE completeOpen",
                    callCompleteOpen(handles.sqlite, lease, 1L, 1L));
            assertRejectedAdmissionClosed("pre-GATE begin",
                    callBegin(handles.sqlite, lease, 1L, 1L));
            assertRejectedAdmissionClosed("pre-GATE query",
                    callQuery(handles.sqlite, lease, txId, 1L, 1L, STMT_GET_CONVERSATION, "w1", "c2"));
            assertRejectedAdmissionClosed("pre-GATE execute",
                    callExecute(handles.sqlite, lease, txId, 1L, 1L, STMT_EDIT_GROUP_REVISION, "w1", "c2", 1));
            assertRejectedAdmissionClosed("pre-GATE commit",
                    callCommit(handles.sqlite, lease, txId, 1L, 1L));
            assertRejectedAdmissionClosed("pre-GATE rollback",
                    callRollback(handles.sqlite, lease, txId, 1L, 1L));
            assertRejectedAdmissionClosed("pre-GATE health",
                    callHealth(handles.sqlite, lease, 1L, 1L));
            assertRejectedAdmissionClosed("pre-GATE close",
                    callClose(handles.sqlite));

            // 6) Concurrent race wave: 6 threads synchronized on CyclicBarrier hammering real prepare/unlock/begin
            int racers = 6;
            CyclicBarrier startBarrier = new CyclicBarrier(racers);
            ExecutorService pool = Executors.newFixedThreadPool(racers);
            List<Future<CallOutcome>> futures = new ArrayList<>();
            for (int i = 0; i < racers; i++) {
                final int idx = i;
                futures.add(pool.submit(() -> {
                    startBarrier.await(10, TimeUnit.SECONDS);
                    if (idx % 3 == 0) {
                        return callPrepare(handles.sqlite, false, 10L + idx, 1L);
                    } else if (idx % 3 == 1) {
                        return callUnlock(handles.sqlite, "race-" + idx, "11".repeat(32), 10L + idx, 1L);
                    } else {
                        return callBegin(handles.sqlite, lease, 1L, 1L);
                    }
                }));
            }
            for (int i = 0; i < racers; i++) {
                assertRejectedAdmissionClosed("concurrent racer #" + i, futures.get(i).get(15, TimeUnit.SECONDS));
            }
            pool.shutdownNow();

            // Verify zero new connections/transactions and uncommitted write was safely rolled back on disk
            assertEquals(0, KanataSqlitePlugin.getActiveOperationCount());
            assertEquals(0, KanataSqlitePlugin.getActiveConnectionCount());
            assertEquals(0, KanataSqlitePlugin.getActiveTransactionCount());
            assertEquals("Uncommitted tx must be rolled back and zero writes allowed in pre-GATE window",
                    1L, readConversationRevisionDirect(controlRoot, initGen.generationId, "c2"));

            // 7) Resume GATE persistence and verify GATE persisted + Admission stays CLOSED
            resumeGatePersistence.countDown();
            CallOutcome gateRes = gateCall.await(20_000L);
            assertTrue("beginGateAndDrain must succeed after resume: " + gateRes, gateRes.resolved);
            assertEquals(KanataDurableTxControl.STATE_GATE, gateRes.data.getString("state"));
            assertEquals("Admission MUST stay CLOSED after GATE persistence",
                    KanataSqlitePlugin.AdmissionState.CLOSED, KanataSqlitePlugin.getAdmissionState());

            // 8) Verify ordinary connections remain blocked under persisted GATE
            assertRejectedAdmissionClosed("post-GATE prepare",
                    callPrepare(handles.sqlite, false, 3L, 1L));
            assertRejectedAdmissionClosed("post-GATE unlock",
                    callUnlock(handles.sqlite, "post-gate-token", "22".repeat(32), 3L, 1L));
            assertRejectedAdmissionClosed("post-GATE begin",
                    callBegin(handles.sqlite, lease, 1L, 1L));
        }

        Log.i(TAG, "R3_TEST01_PRE_GATE_ADMISSION_RACE=PASS");
    }

    /**
     * Test 2: Admission Lifecycle & Lease Invariants.
     * Verifies OPEN -> CLOSING -> CLOSED, in-flight operation completion, uncommitted tx rollback,
     * idempotent repeated closeAdmission, idempotent repeated Lease release, and FINALIZED reopen.
     */
    @Test
    public void test02_admissionLifecycleAndLeaseInvariants() throws Exception {
        KanataDurableTxControl.GenerationRegistration initGen =
                seedControlRoot(controlRoot, hmacAlias, aeadAlias, "gen-r3-life-init", 15);
        File targetKpb1 = exportSyntheticKpb1("r3-life-target-42", 42);

        try (ActivityScenario<KanataM6BridgeActivity> scenario = ActivityScenario.launch(KanataM6BridgeActivity.class)) {
            PluginHandles handles = obtainPlugins(scenario);
            assertEquals(KanataSqlitePlugin.AdmissionState.OPEN, KanataSqlitePlugin.getAdmissionState());

            // 1) Open real SQLite connection and active transaction with uncommitted modification
            String lease = openReadySqliteSession(handles.sqlite, 1L, 1L);
            CallOutcome beginRes = callBegin(handles.sqlite, lease, 1L, 1L);
            assertTrue(beginRes.resolved);
            String txId = beginRes.data.getString("transaction");
            CallOutcome execRes = callExecute(handles.sqlite, lease, txId, 1L, 1L,
                    STMT_EDIT_GROUP_REVISION, "w1", "c2", 1);
            assertTrue(execRes.resolved);
            assertEquals(1, KanataSqlitePlugin.getActiveConnectionCount());
            assertEquals(1, KanataSqlitePlugin.getActiveTransactionCount());

            // 2) Pause an in-flight query operation using CountDownLatch (zero sleep!)
            CountDownLatch queryInFlightLatch = new CountDownLatch(1);
            CountDownLatch releaseQueryLatch = new CountDownLatch(1);
            KanataSqlitePlugin.setTestOperationHook(new KanataSqlitePlugin.OperationTestHook() {
                @Override
                public void onOperationRunning(String operationName) {
                    if ("query".equals(operationName)) {
                        queryInFlightLatch.countDown();
                        try {
                            if (!releaseQueryLatch.await(15, TimeUnit.SECONDS)) {
                                throw new RuntimeException("Timed out releasing in-flight query");
                            }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new RuntimeException(e);
                        }
                    }
                }
            });

            CapturingPluginCall inFlightQueryCall = new CapturingPluginCall("KanataSqlite", "query",
                    new JSObject()
                            .put("lease", lease)
                            .put("transaction", txId)
                            .put("sessionRevision", 1L)
                            .put("ownerGeneration", 1L)
                            .put("statement", STMT_GET_CONVERSATION)
                            .put("parameters", new JSArray().put("w1").put("c2")));
            handles.sqlite.query(inFlightQueryCall);
            assertTrue("In-flight query must start", queryInFlightLatch.await(10, TimeUnit.SECONDS));
            assertEquals(1, KanataSqlitePlugin.getActiveOperationCount());

            // 3) Close Admission -> transitions OPEN -> CLOSING while in-flight query is active
            KanataSqlitePlugin.closeAdmission();
            assertEquals(KanataSqlitePlugin.AdmissionState.CLOSING, KanataSqlitePlugin.getAdmissionState());
            long epochWhileClosing = KanataSqlitePlugin.getAdmissionBarrierEpoch();
            assertFalse(KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(epochWhileClosing));

            // Repeated closeAdmission() while CLOSING must be idempotent
            KanataSqlitePlugin.closeAdmission();
            KanataSqlitePlugin.closeAdmission();
            assertEquals(KanataSqlitePlugin.AdmissionState.CLOSING, KanataSqlitePlugin.getAdmissionState());
            assertEquals(epochWhileClosing, KanataSqlitePlugin.getAdmissionBarrierEpoch());

            // New requests during CLOSING must be immediately rejected
            assertRejectedAdmissionClosed("CLOSING prepare", callPrepare(handles.sqlite, false, 2L, 1L));
            assertRejectedAdmissionClosed("CLOSING begin", callBegin(handles.sqlite, lease, 1L, 1L));

            // Start drainAndRevokeAllInstances on background thread; it must wait on Condition until query finishes
            ExecutorService drainExec = Executors.newSingleThreadExecutor();
            Future<Void> drainFuture = drainExec.submit(() -> {
                KanataSqlitePlugin.drainAndRevokeAllInstances();
                return null;
            });

            // 4) Release in-flight query -> existing operation MUST complete cleanly!
            releaseQueryLatch.countDown();
            CallOutcome queryRes = inFlightQueryCall.await(15_000L);
            assertTrue("In-flight query accepted before closeAdmission must finish cleanly: " + queryRes,
                    queryRes.resolved);
            assertEquals(2, queryRes.data.getJSONArray("rows").getJSONObject(0).getInt("revision"));

            // 5) Drain completes -> CLOSING -> CLOSED, uncommitted tx rolled back safely
            drainFuture.get(15, TimeUnit.SECONDS);
            drainExec.shutdownNow();
            KanataSqlitePlugin.setTestOperationHook(null);

            assertEquals(KanataSqlitePlugin.AdmissionState.CLOSED, KanataSqlitePlugin.getAdmissionState());
            assertEquals(0, KanataSqlitePlugin.getActiveOperationCount());
            assertEquals(0, KanataSqlitePlugin.getActiveConnectionCount());
            assertEquals(0, KanataSqlitePlugin.getActiveTransactionCount());
            assertTrue(KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(epochWhileClosing));
            assertFalse(KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(epochWhileClosing - 1));
            assertEquals("Uncommitted transaction must have been rolled back on drain",
                    1L, readConversationRevisionDirect(controlRoot, initGen.generationId, "c2"));

            // Repeated closeAdmission() while CLOSED must remain CLOSED (never regress to CLOSING)
            KanataSqlitePlugin.closeAdmission();
            KanataSqlitePlugin.closeAdmission();
            assertEquals(KanataSqlitePlugin.AdmissionState.CLOSED, KanataSqlitePlugin.getAdmissionState());

            // 6) Verify idempotent repeated Lease release never corrupts counts
            KanataSqlitePlugin.reopenAfterVerifiedFinalized(
                    ctx, controlRoot, initGen.generationId, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
            assertEquals(KanataSqlitePlugin.AdmissionState.OPEN, KanataSqlitePlugin.getAdmissionState());

            KanataSqlitePlugin.AdmissionManager mgr = KanataSqlitePlugin.admissionManagerForSyntheticTest();
            KanataSqlitePlugin.AdmissionManager.OperationLease opL = mgr.tryAcquireOperationLease(ctx, "idempotent-test");
            assertNotNull(opL);
            KanataSqlitePlugin.AdmissionManager.ConnectionLease connL =
                    mgr.tryRegisterConnectionLease(opL.acquiredBarrierEpoch);
            assertNotNull(connL);
            KanataSqlitePlugin.AdmissionManager.TransactionLease txL =
                    mgr.tryRegisterTransactionLease("tx-idempotent", opL.acquiredBarrierEpoch);
            assertNotNull(txL);
            assertEquals(1, KanataSqlitePlugin.getActiveOperationCount());
            assertEquals(1, KanataSqlitePlugin.getActiveConnectionCount());
            assertEquals(1, KanataSqlitePlugin.getActiveTransactionCount());
            for (int i = 0; i < 5; i++) {
                opL.release();
                connL.release();
                txL.release();
            }
            assertEquals(0, KanataSqlitePlugin.getActiveOperationCount());
            assertEquals(0, KanataSqlitePlugin.getActiveConnectionCount());
            assertEquals(0, KanataSqlitePlugin.getActiveTransactionCount());

            // 7) Full restore lifecycle: GATE -> PREPARED -> DECISION(target) -> verify -> FINALIZED -> reopened!
            KanataM6GenerationStore.StagedGenerationResult staged = KanataM6GenerationStore.stageKpb1IntoGeneration(
                    ctx, controlRoot, null, targetKpb1, BACKUP_PW, MASTER_PW,
                    "r3-life-stage", "owner-life", 1L, 1L, catalog, 500, new AtomicBoolean(false),
                    new KanataM6StagingRestoreEngine.StagingHooks() {},
                    KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);

            KanataDurableTxControl.AuthoritativeState st0 = KanataDurableTxControl.probe(
                    ctx, controlRoot, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                    KanataDurableTxControl.FaultInjector.NONE);

            // beginGateAndDrain via real Bridge
            CapturingPluginCall gateCall = new CapturingPluginCall("KanataM6RestoreBridge", "beginGateAndDrain",
                    new JSObject()
                            .put("txnId", "txn-r3-life")
                            .put("ownerId", "owner-life")
                            .put("epoch", 1L)
                            .put("expectedSeq", st0.headRecord.sequence)
                            .put("expectedDigest", st0.headRecord.recordDigest)
                            .put("inputDigest", staged.artifact.transcriptHex));
            handles.restore.beginGateAndDrain(gateCall);
            CallOutcome gateRes = gateCall.await(15_000L);
            assertTrue("GATE failed: " + gateRes, gateRes.resolved);
            assertEquals(KanataSqlitePlugin.AdmissionState.CLOSED, KanataSqlitePlugin.getAdmissionState());
            assertRejectedAdmissionClosed("during GATE", callPrepare(handles.sqlite, false, 2L, 1L));

            // prepareTransaction via real Bridge
            CapturingPluginCall prepTxCall = new CapturingPluginCall("KanataM6RestoreBridge", "prepareTransaction",
                    new JSObject()
                            .put("txnId", gateRes.data.getString("txnId"))
                            .put("ownerId", "owner-life")
                            .put("epoch", gateRes.data.getLong("epoch"))
                            .put("expectedSeq", gateRes.data.getLong("sequence"))
                            .put("expectedDigest", gateRes.data.getString("recordDigest"))
                            .put("stagingHandle", staged.stagingHandle)
                            .put("sessionRevision", 1L)
                            .put("stagingEpoch", 1L)
                            .put("participantPayloadJson", "{\"ok\":true}"));
            handles.restore.prepareTransaction(prepTxCall);
            CallOutcome prepTxRes = prepTxCall.await(15_000L);
            assertTrue("PREPARED failed: " + prepTxRes, prepTxRes.resolved);
            assertEquals(KanataSqlitePlugin.AdmissionState.CLOSED, KanataSqlitePlugin.getAdmissionState());
            assertRejectedAdmissionClosed("during PREPARED", callPrepare(handles.sqlite, false, 2L, 1L));

            // commitDecision(target) via real Bridge
            KanataDurableTxControl.RecoveryCapability commitCap = KanataDurableTxControl.issueRecoveryCapability(
                    ctx, controlRoot, prepTxRes.data.getString("txnId"), "kanata",
                    KanataDurableTxControl.OP_COMMIT_DECISION, staged.registration.generationId,
                    "owner-life", prepTxRes.data.getLong("epoch"),
                    KanataDurableTxControl.DEFAULT_CAPABILITY_TTL_MS,
                    KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
            CapturingPluginCall decCall = new CapturingPluginCall("KanataM6RestoreBridge", "commitDecision",
                    new JSObject()
                            .put("txnId", prepTxRes.data.getString("txnId"))
                            .put("ownerId", "owner-life")
                            .put("epoch", prepTxRes.data.getLong("epoch"))
                            .put("expectedSeq", prepTxRes.data.getLong("sequence"))
                            .put("expectedDigest", prepTxRes.data.getString("recordDigest"))
                            .put("preparedDigest", prepTxRes.data.getString("preparedDigest"))
                            .put("direction", KanataDurableTxControl.DIR_TARGET)
                            .put("capability", commitCap.toJson()));
            handles.restore.commitDecision(decCall);
            CallOutcome decRes = decCall.await(15_000L);
            assertTrue("DECISION failed: " + decRes, decRes.resolved);
            assertEquals(KanataSqlitePlugin.AdmissionState.CLOSED, KanataSqlitePlugin.getAdmissionState());
            assertRejectedAdmissionClosed("during DECISION", callPrepare(handles.sqlite, false, 2L, 1L));

            // verifyAndApplyGeneration via real Bridge
            KanataDurableTxControl.RecoveryCapability applyCap = KanataDurableTxControl.issueRecoveryCapability(
                    ctx, controlRoot, decRes.data.getString("txnId"), "kanata",
                    KanataDurableTxControl.OP_APPLY_GENERATION, staged.registration.generationId,
                    "owner-life", decRes.data.getLong("epoch"),
                    KanataDurableTxControl.DEFAULT_CAPABILITY_TTL_MS,
                    KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
            CapturingPluginCall applyCall = new CapturingPluginCall("KanataM6RestoreBridge", "verifyAndApplyGeneration",
                    new JSObject()
                            .put("localMasterPassword", MASTER_PW)
                            .put("capability", applyCap.toJson()));
            handles.restore.verifyAndApplyGeneration(applyCall);
            CallOutcome applyRes = applyCall.await(20_000L);
            assertTrue("verifyAndApplyGeneration failed: " + applyRes, applyRes.resolved);
            assertEquals(KanataSqlitePlugin.AdmissionState.CLOSED, KanataSqlitePlugin.getAdmissionState());

            // finalizeTransaction via real Bridge -> MUST reopen Admission after verified FINALIZED!
            KanataDurableTxControl.RecoveryCapability finCap = KanataDurableTxControl.issueRecoveryCapability(
                    ctx, controlRoot, decRes.data.getString("txnId"), "kanata",
                    KanataDurableTxControl.OP_FINALIZE, staged.registration.generationId,
                    "owner-life", decRes.data.getLong("epoch"),
                    KanataDurableTxControl.DEFAULT_CAPABILITY_TTL_MS,
                    KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
            CapturingPluginCall finCall = new CapturingPluginCall("KanataM6RestoreBridge", "finalizeTransaction",
                    new JSObject()
                            .put("txnId", decRes.data.getString("txnId"))
                            .put("ownerId", "owner-life")
                            .put("epoch", decRes.data.getLong("epoch"))
                            .put("expectedSeq", decRes.data.getLong("sequence"))
                            .put("expectedDigest", decRes.data.getString("recordDigest"))
                            .put("preparedDigest", decRes.data.getString("preparedDigest"))
                            .put("gcRetired", true)
                            .put("capability", finCap.toJson()));
            handles.restore.finalizeTransaction(finCall);
            CallOutcome finRes = finCall.await(15_000L);
            assertTrue("finalizeTransaction failed: " + finRes, finRes.resolved);
            assertEquals("Admission MUST reopen after verified FINALIZED",
                    KanataSqlitePlugin.AdmissionState.OPEN, KanataSqlitePlugin.getAdmissionState());

            // 8) Verify ordinary SQLite reads the restored target generation (42 messages) and cleans up leases
            String postLease = openReadySqliteSession(handles.sqlite, 5L, 1L);
            CallOutcome postBegin = callBegin(handles.sqlite, postLease, 5L, 1L);
            assertTrue(postBegin.resolved);
            String postTx = postBegin.data.getString("transaction");
            CallOutcome c1 = callQuery(handles.sqlite, postLease, postTx, 5L, 1L,
                    STMT_COUNT_MESSAGES_IN_CONV, "w1", "c1");
            CallOutcome c2 = callQuery(handles.sqlite, postLease, postTx, 5L, 1L,
                    STMT_COUNT_MESSAGES_IN_CONV, "w1", "c2");
            assertTrue(c1.resolved && c2.resolved);
            long totalMsgs = c1.data.getJSONArray("rows").getJSONObject(0).getLong("count")
                    + c2.data.getJSONArray("rows").getJSONObject(0).getLong("count");
            assertEquals(42L, totalMsgs);
            assertTrue(callRollback(handles.sqlite, postLease, postTx, 5L, 1L).resolved);
            assertTrue(callClose(handles.sqlite).resolved);
            assertEquals(0, KanataSqlitePlugin.getActiveOperationCount());
            assertEquals(0, KanataSqlitePlugin.getActiveConnectionCount());
            assertEquals(0, KanataSqlitePlugin.getActiveTransactionCount());
        }

        Log.i(TAG, "R3_TEST02_LIFECYCLE_AND_LEASES=PASS");
    }

    /**
     * Test 3: Failure Injection & Cold-Start Fail-Closed Matrix.
     * Covers: drain timeout, drain exception, GATE write failure, GATE ambiguous write outcome,
     * and process restart after GATE / PREPARED / DECISION.
     */
    @Test
    public void test03_failuresAndColdStartFailClosed() throws Exception {
        KanataDurableTxControl.GenerationRegistration initGen =
                seedControlRoot(controlRoot, hmacAlias, aeadAlias, "gen-r3-fail-init", 12);
        File targetKpb1 = exportSyntheticKpb1("r3-fail-target-28", 28);

        try (ActivityScenario<KanataM6BridgeActivity> scenario = ActivityScenario.launch(KanataM6BridgeActivity.class)) {
            PluginHandles handles = obtainPlugins(scenario);
            KanataDurableTxControl.AuthoritativeState stReady = KanataDurableTxControl.probe(
                    ctx, controlRoot, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                    KanataDurableTxControl.FaultInjector.NONE);

            // --- Fault 3.1: Drain Timeout -> Fail-Closed ---
            String lease1 = openReadySqliteSession(handles.sqlite, 1L, 1L);
            CallOutcome begin1 = callBegin(handles.sqlite, lease1, 1L, 1L);
            assertTrue(begin1.resolved);
            String tx1 = begin1.data.getString("transaction");

            CountDownLatch stuckStarted = new CountDownLatch(1);
            CountDownLatch releaseStuck = new CountDownLatch(1);
            KanataSqlitePlugin.setTestDrainTimeoutMs(250L);
            KanataSqlitePlugin.setTestOperationHook(new KanataSqlitePlugin.OperationTestHook() {
                @Override
                public void onOperationRunning(String operationName) {
                    if ("query".equals(operationName)) {
                        stuckStarted.countDown();
                        try { releaseStuck.await(15, TimeUnit.SECONDS); }
                        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    }
                }
            });

            CapturingPluginCall stuckQuery = new CapturingPluginCall("KanataSqlite", "query",
                    new JSObject()
                            .put("lease", lease1).put("transaction", tx1)
                            .put("sessionRevision", 1L).put("ownerGeneration", 1L)
                            .put("statement", STMT_GET_CONVERSATION)
                            .put("parameters", new JSArray().put("w1").put("c2")));
            handles.sqlite.query(stuckQuery);
            assertTrue(stuckStarted.await(10, TimeUnit.SECONDS));

            CapturingPluginCall timeoutGate = new CapturingPluginCall("KanataM6RestoreBridge", "beginGateAndDrain",
                    new JSObject()
                            .put("txnId", "txn-r3-timeout").put("ownerId", "owner-r3").put("epoch", 1L)
                            .put("expectedSeq", stReady.headRecord.sequence)
                            .put("expectedDigest", stReady.headRecord.recordDigest));
            handles.restore.beginGateAndDrain(timeoutGate);
            CallOutcome timeoutRes = timeoutGate.await(15_000L);
            assertFalse("Drain timeout must fail beginGateAndDrain", timeoutRes.resolved);
            assertNotEquals("Drain timeout must NEVER reopen Admission",
                    KanataSqlitePlugin.AdmissionState.OPEN, KanataSqlitePlugin.getAdmissionState());
            assertRejectedAdmissionClosed("after drain timeout", callPrepare(handles.sqlite, false, 2L, 1L));

            // Release stuck query and clean up; Admission MUST STILL NOT auto-reopen!
            releaseStuck.countDown();
            assertTrue(stuckQuery.await(15_000L).resolved);
            assertNotEquals("Completing late stuck op must NOT auto-reopen Admission",
                    KanataSqlitePlugin.AdmissionState.OPEN, KanataSqlitePlugin.getAdmissionState());
            KanataSqlitePlugin.setTestOperationHook(null);
            KanataSqlitePlugin.setTestDrainTimeoutMs(15_000L);
            KanataSqlitePlugin.drainAndRevokeAllInstances();
            assertEquals(KanataSqlitePlugin.AdmissionState.CLOSED, KanataSqlitePlugin.getAdmissionState());

            // --- Fault 3.2: Drain Exception (closeStorage throws) -> Fail-Closed ---
            KanataSqlitePlugin.reopenAfterVerifiedFinalized(
                    ctx, controlRoot, initGen.generationId, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
            assertEquals(KanataSqlitePlugin.AdmissionState.OPEN, KanataSqlitePlugin.getAdmissionState());
            String lease2 = openReadySqliteSession(handles.sqlite, 2L, 1L);
            assertNotNull(lease2);

            KanataSqlitePlugin.setTestOperationHook(new KanataSqlitePlugin.OperationTestHook() {
                @Override
                public void onCloseStorage() throws Exception {
                    throw new IOException("Injected drain closeStorage exception");
                }
            });
            CapturingPluginCall drainErrGate = new CapturingPluginCall("KanataM6RestoreBridge", "beginGateAndDrain",
                    new JSObject()
                            .put("txnId", "txn-r3-drain-err").put("ownerId", "owner-r3").put("epoch", 1L)
                            .put("expectedSeq", stReady.headRecord.sequence)
                            .put("expectedDigest", stReady.headRecord.recordDigest));
            handles.restore.beginGateAndDrain(drainErrGate);
            CallOutcome drainErrRes = drainErrGate.await(15_000L);
            assertFalse("Drain exception must fail beginGateAndDrain", drainErrRes.resolved);
            assertEquals("Drain exception must remain CLOSED (fail-closed)",
                    KanataSqlitePlugin.AdmissionState.CLOSED, KanataSqlitePlugin.getAdmissionState());
            assertRejectedAdmissionClosed("after drain exception", callPrepare(handles.sqlite, false, 3L, 1L));
            KanataSqlitePlugin.setTestOperationHook(null);

            // --- Fault 3.3: GATE Write Failure (beforeRename head) -> Fail-Closed ---
            KanataSqlitePlugin.reopenAfterVerifiedFinalized(
                    ctx, controlRoot, initGen.generationId, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
            KanataM6RestoreBridgePlugin.setTestGateFaultInjector(new KanataDurableTxControl.FaultInjector() {
                @Override
                public void beforeRename(String targetLabel) throws IOException {
                    if ("head".equals(targetLabel)) {
                        throw new IOException("Injected GATE head write failure before rename");
                    }
                }
            });
            CapturingPluginCall gateWriteFailCall = new CapturingPluginCall("KanataM6RestoreBridge", "beginGateAndDrain",
                    new JSObject()
                            .put("txnId", "txn-r3-write-fail").put("ownerId", "owner-r3").put("epoch", 1L)
                            .put("expectedSeq", stReady.headRecord.sequence)
                            .put("expectedDigest", stReady.headRecord.recordDigest));
            handles.restore.beginGateAndDrain(gateWriteFailCall);
            CallOutcome gateWriteFailRes = gateWriteFailCall.await(15_000L);
            assertFalse("GATE write failure must reject", gateWriteFailRes.resolved);
            assertEquals("GATE write failure must stay CLOSED (fail-closed)",
                    KanataSqlitePlugin.AdmissionState.CLOSED, KanataSqlitePlugin.getAdmissionState());
            assertRejectedAdmissionClosed("after GATE write failure", callPrepare(handles.sqlite, false, 4L, 1L));
            KanataM6RestoreBridgePlugin.setTestGateFaultInjector(KanataDurableTxControl.FaultInjector.NONE);

            // --- Fault 3.4: GATE Ambiguous Write Outcome (afterRenameBeforeReadback head) -> Fail-Closed ---
            KanataSqlitePlugin.reopenAfterVerifiedFinalized(
                    ctx, controlRoot, initGen.generationId, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
            KanataM6RestoreBridgePlugin.setTestGateFaultInjector(new KanataDurableTxControl.FaultInjector() {
                @Override
                public void afterRenameBeforeReadback(String targetLabel) throws IOException {
                    if ("head".equals(targetLabel)) {
                        throw new IOException("Injected ambiguous GATE write after rename before readback");
                    }
                }
            });
            CapturingPluginCall gateAmbigCall = new CapturingPluginCall("KanataM6RestoreBridge", "beginGateAndDrain",
                    new JSObject()
                            .put("txnId", "txn-r3-ambig").put("ownerId", "owner-r3").put("epoch", 1L)
                            .put("expectedSeq", stReady.headRecord.sequence)
                            .put("expectedDigest", stReady.headRecord.recordDigest));
            handles.restore.beginGateAndDrain(gateAmbigCall);
            CallOutcome gateAmbigRes = gateAmbigCall.await(15_000L);
            assertFalse("GATE ambiguous write must reject", gateAmbigRes.resolved);
            assertEquals("GATE ambiguous write must stay CLOSED",
                    KanataSqlitePlugin.AdmissionState.CLOSED, KanataSqlitePlugin.getAdmissionState());
            assertRejectedAdmissionClosed("after GATE ambiguous write", callPrepare(handles.sqlite, false, 5L, 1L));
            KanataM6RestoreBridgePlugin.setTestGateFaultInjector(KanataDurableTxControl.FaultInjector.NONE);

            // Confirm disk head actually transitioned to GATE under the ambiguous write!
            KanataDurableTxControl.AuthoritativeState afterAmbig = KanataDurableTxControl.probe(
                    ctx, controlRoot, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                    KanataDurableTxControl.FaultInjector.NONE);
            assertEquals(KanataDurableTxControl.STATE_GATE, afterAmbig.headRecord.state);
            assertTrue(afterAmbig.blocked);

            // --- Fault 3.5: Process Restart (Cold Start) after GATE -> NEVER defaults OPEN, resolves CLOSED ---
            KanataSqlitePlugin.resetAdmissionForSyntheticTest();
            assertEquals("Cold start must start UNINITIALIZED (never OPEN)",
                    KanataSqlitePlugin.AdmissionState.UNINITIALIZED, KanataSqlitePlugin.getAdmissionState());
            assertRejectedAdmissionClosed("cold start after GATE", callPrepare(handles.sqlite, false, 6L, 1L));
            assertEquals(KanataSqlitePlugin.AdmissionState.CLOSED, KanataSqlitePlugin.getAdmissionState());

            // --- Fault 3.6: Process Restart (Cold Start) after PREPARED -> stays CLOSED ---
            KanataM6GenerationStore.StagedGenerationResult staged = KanataM6GenerationStore.stageKpb1IntoGeneration(
                    ctx, controlRoot, null, targetKpb1, BACKUP_PW, MASTER_PW,
                    "r3-fail-stage", "owner-r3", 1L, afterAmbig.headRecord.epoch, catalog, 500,
                    new AtomicBoolean(false), new KanataM6StagingRestoreEngine.StagingHooks() {},
                    KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
            KanataDurableTxControl.ControlRecord prepared = KanataDurableTxControl.compareAndSetTransition(
                    ctx, controlRoot, afterAmbig.headRecord.txnId, afterAmbig.headRecord.ownerId,
                    afterAmbig.headRecord.epoch, afterAmbig.headRecord.sequence, afterAmbig.headRecord.recordDigest,
                    KanataDurableTxControl.STATE_PREPARED, KanataDurableTxControl.DIR_NONE,
                    false, "", initGen, staged.registration, initGen.generationId,
                    staged.artifact.transcriptHex, "", "prepared-crash",
                    afterAmbig.headRecord.kind, afterAmbig.headRecord.scope, afterAmbig.headRecord.participants,
                    false, 0L, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                    KanataDurableTxControl.FaultInjector.NONE);

            KanataSqlitePlugin.resetAdmissionForSyntheticTest();
            assertEquals(KanataSqlitePlugin.AdmissionState.UNINITIALIZED, KanataSqlitePlugin.getAdmissionState());
            assertEquals(KanataSqlitePlugin.AdmissionState.CLOSED,
                    KanataSqlitePlugin.initializeAdmissionFromAuthoritativeState(
                            ctx, controlRoot, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE));
            assertRejectedAdmissionClosed("cold start after PREPARED", callPrepare(handles.sqlite, false, 7L, 1L));

            // --- Fault 3.7: Process Restart (Cold Start) after DECISION(target) -> stays CLOSED until FINALIZED ---
            KanataDurableTxControl.compareAndSetTransition(
                    ctx, controlRoot, prepared.txnId, prepared.ownerId, prepared.epoch,
                    prepared.sequence, prepared.recordDigest,
                    KanataDurableTxControl.STATE_DECISION, KanataDurableTxControl.DIR_TARGET,
                    prepared.abortOnly, prepared.preparedDigest, prepared.previousGeneration, prepared.targetGeneration,
                    staged.registration.generationId, prepared.inputDigest, prepared.payloadId, "decision-crash",
                    prepared.kind, prepared.scope, prepared.participants,
                    false, 0L, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                    KanataDurableTxControl.FaultInjector.NONE);

            KanataSqlitePlugin.resetAdmissionForSyntheticTest();
            assertEquals(KanataSqlitePlugin.AdmissionState.UNINITIALIZED, KanataSqlitePlugin.getAdmissionState());
            assertRejectedAdmissionClosed("cold start after DECISION", callPrepare(handles.sqlite, false, 8L, 1L));
            assertEquals(KanataSqlitePlugin.AdmissionState.CLOSED, KanataSqlitePlugin.getAdmissionState());

            // Cold-start authoritative recovery converges DECISION(target) -> FINALIZED and reopens safely!
            JSONObject recovered = KanataM6RestoreBridgePlugin.executeAuthoritativeColdStartRecovery(
                    ctx, controlRoot, MASTER_PW, "r3-cold-recovery",
                    KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
            assertTrue(recovered.getBoolean("recovered"));
            assertEquals(KanataDurableTxControl.DIR_TARGET, recovered.getString("convergedDirection"));
            assertEquals("Admission must reopen after verified cold-start FINALIZED convergence",
                    KanataSqlitePlugin.AdmissionState.OPEN, KanataSqlitePlugin.getAdmissionState());
        }

        // Launch a fresh Activity (real restarted plugin instance; the previous instance was poisoned by Fault 3.2)
        try (ActivityScenario<KanataM6BridgeActivity> restarted = ActivityScenario.launch(KanataM6BridgeActivity.class)) {
            PluginHandles fresh = obtainPlugins(restarted);
            assertEquals(KanataSqlitePlugin.AdmissionState.OPEN, KanataSqlitePlugin.getAdmissionState());
            String recLease = openReadySqliteSession(fresh.sqlite, 9L, 1L);
            CallOutcome recBegin = callBegin(fresh.sqlite, recLease, 9L, 1L);
            assertTrue(recBegin.resolved);
            String recTx = recBegin.data.getString("transaction");
            CallOutcome mc1 = callQuery(fresh.sqlite, recLease, recTx, 9L, 1L,
                    STMT_COUNT_MESSAGES_IN_CONV, "w1", "c1");
            CallOutcome mc2 = callQuery(fresh.sqlite, recLease, recTx, 9L, 1L,
                    STMT_COUNT_MESSAGES_IN_CONV, "w1", "c2");
            assertTrue(mc1.resolved && mc2.resolved);
            assertEquals(28L, mc1.data.getJSONArray("rows").getJSONObject(0).getLong("count")
                    + mc2.data.getJSONArray("rows").getJSONObject(0).getLong("count"));
            assertTrue(callRollback(fresh.sqlite, recLease, recTx, 9L, 1L).resolved);
            assertTrue(callClose(fresh.sqlite).resolved);
            assertEquals(0, KanataSqlitePlugin.getActiveOperationCount());
            assertEquals(0, KanataSqlitePlugin.getActiveConnectionCount());
            assertEquals(0, KanataSqlitePlugin.getActiveTransactionCount());
        }

        Log.i(TAG, "R3_TEST03_FAILURES_AND_COLD_START=PASS");
    }

    /**
     * Test 4: Legacy Compatibility (Uninitialized Durable Control).
     * Verifies:
     * - Legacy Clean environment opens Admission without creating controlRoot and allows legacy prepare.
     * - Legacy Conflict (orphan restore-v1.commit) stays CLOSED and preserves orphan files untouched.
     * - Legacy Pending (restore-v1.enc + restore-v1.commit) stays CLOSED.
     */
    @Test
    public void test04_legacyCompatibilityCleanAndConflict() throws Exception {
        // Use a brand-new uninitialized controlRoot (directory does NOT exist on disk)
        File uninitControlRoot = new File(testRoot, "uninitialized-legacy-control");
        assertFalse(uninitControlRoot.exists());
        KanataM6RestoreBridgePlugin.setTestControlRootOverride(uninitControlRoot);

        try (ActivityScenario<KanataM6BridgeActivity> scenario = ActivityScenario.launch(KanataM6BridgeActivity.class)) {
            PluginHandles handles = obtainPlugins(scenario);

            // 4.1 Legacy Clean -> OPEN, controlRoot NOT created, real prepare(create=true) succeeds on legacy path
            KanataSqlitePlugin.resetAdmissionForSyntheticTest();
            assertEquals(KanataSqlitePlugin.AdmissionState.UNINITIALIZED, KanataSqlitePlugin.getAdmissionState());
            assertEquals(KanataSqlitePlugin.AdmissionState.OPEN,
                    KanataSqlitePlugin.initializeAdmissionFromAuthoritativeState(
                            ctx, uninitControlRoot, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE));
            assertFalse("Legacy Clean must NOT create durable control root", uninitControlRoot.exists());

            CallOutcome legacyPrep = callPrepare(handles.sqlite, true, 1L, 1L);
            assertTrue("Legacy Clean prepare(create=true) must succeed: " + legacyPrep, legacyPrep.resolved);
            assertEquals("", legacyPrep.data.getString("activeGenerationId"));
            assertTrue(callClose(handles.sqlite).resolved);

            // 4.2 Legacy Conflict (orphan restore-v1.commit without restore-v1.enc) -> CLOSED, file untouched
            File formyselfDir = new File(ctx.getFilesDir(), "formyself");
            if (!formyselfDir.exists()) assertTrue(formyselfDir.mkdirs());
            File orphanCommit = new File(formyselfDir, "restore-v1.commit");
            try (FileOutputStream fos = new FileOutputStream(orphanCommit)) {
                fos.write("{\"digest\":\"0000\"}".getBytes(StandardCharsets.UTF_8));
            }
            KanataSqlitePlugin.resetAdmissionForSyntheticTest();
            assertEquals(KanataSqlitePlugin.AdmissionState.CLOSED,
                    KanataSqlitePlugin.initializeAdmissionFromAuthoritativeState(
                            ctx, uninitControlRoot, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE));
            assertRejectedAdmissionClosed("Legacy Conflict prepare", callPrepare(handles.sqlite, true, 2L, 1L));
            assertTrue("Orphan marker must remain untouched", orphanCommit.isFile());

            // 4.3 Legacy Pending (restore-v1.enc + restore-v1.commit) -> CLOSED
            File legacyEnc = new File(formyselfDir, "restore-v1.enc");
            try (FileOutputStream fos = new FileOutputStream(legacyEnc)) {
                fos.write("{\"version\":1}".getBytes(StandardCharsets.UTF_8));
            }
            KanataSqlitePlugin.resetAdmissionForSyntheticTest();
            assertEquals(KanataSqlitePlugin.AdmissionState.CLOSED,
                    KanataSqlitePlugin.initializeAdmissionFromAuthoritativeState(
                            ctx, uninitControlRoot, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE));
            assertRejectedAdmissionClosed("Legacy Pending prepare", callPrepare(handles.sqlite, true, 3L, 1L));
            assertTrue(legacyEnc.isFile());
            assertTrue(orphanCommit.isFile());
        }

        Log.i(TAG, "R3_TEST04_LEGACY_COMPATIBILITY=PASS");
    }
}
