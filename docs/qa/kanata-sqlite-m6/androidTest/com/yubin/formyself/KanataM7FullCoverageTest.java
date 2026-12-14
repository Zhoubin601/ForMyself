package com.yubin.formyself;

import static org.junit.Assert.*;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.util.Base64;
import android.util.Log;
import android.webkit.WebView;

import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import net.zetetic.database.sqlcipher.SQLiteDatabase;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * M7 Android full-coverage verification suite covering Groups 1-4 on isolated synthetic builds:
 * - Group 1: True app cold start (new OS PID), warm resume (same OS PID), connection reopen,
 *            and warm disk reads through real JS Repositories & KanataSqlitePlugin (including searchHistory).
 * - Group 2: Real JS Repository & bridge writes (single insert, streaming segmented bubbles,
 *            group multi-speaker turn, batch128 + KanataDataMigrator batch import,
 *            dependent edit/delete propagation, ordinary event kinds + revoke, two-populated-worlds isolation).
 * - Group 3: App coordinator full backup, full app restore (SettingsBackup -> RestoreCoordinator),
 *            and full master password rotation with reopen readback of counts, checksums, indexes & relations.
 * - Group 4: Per-PID main + WebView renderer VmHWM/VmRSS/CPU/lifecycle, ART GC, and DB/WAL sampling.
 */
@RunWith(AndroidJUnit4.class)
public class KanataM7FullCoverageTest {
    static { System.loadLibrary("sqlcipher"); }

    private static final String TAG = "KanataM7Full";
    private static final String FRAME_PREFIX = "M7_FULL_V1=";
    private static final int FRAME_CHUNK_BYTES = 1024;
    private static final int FRAME_MAX_BYTES = 2 * 1024 * 1024;
    private static final char[] HEX = "0123456789abcdef".toCharArray();
    private static final int FLAGS_RO = SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS;

    private static final String MASTER_PW = "M7-Full-Synth-Master-2026!";
    private static final String NEW_MASTER_PW = "M7-Full-Synth-NewMaster-2026!";
    private static final String BACKUP_PW = "M7-Full-Synth-Backup-2026!";

    private static final String STMT_LIST_WORLDS =
            "1f65cf9e540afca27d7c661da5650657b26fd1547278c695052ee2ae08aa5a6b";
    private static final String STMT_COUNT_MESSAGES_IN_CONV =
            "3519ab1946f14b739048dac91e366a9efc0bd9db1fc603ad24785c851c84bfbd";

    private Context ctx;
    private Context instrCtx;
    private KanataM6PortableCatalog catalog;
    private int scale;
    private int round;
    private String token;
    private boolean nonformal;

    @Before
    public void setUp() throws Exception {
        ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        instrCtx = InstrumentationRegistry.getInstrumentation().getContext();
        assertEquals("com.yubin.formyself.m2qa", ctx.getPackageName());
        assertEquals("com.yubin.formyself.m2qa.test", instrCtx.getPackageName());
        assertEquals(34, Build.VERSION.SDK_INT);
        catalog = KanataM6PortableCatalog.load(instrCtx);

        Bundle args = InstrumentationRegistry.getArguments();
        String scaleStr = args.getString("m7Scale", "1000");
        String roundStr = args.getString("m7Round", "0");
        scale = Integer.parseInt(scaleStr);
        round = Integer.parseInt(roundStr);
        assertTrue("Scale must be 1000/10000/100000", scale == 1000 || scale == 10000 || scale == 100000);
        assertTrue("Round must be 0 (smoke) or 1..5", round >= 0 && round <= 5);
        nonformal = "true".equals(args.getString("m7Nonformal", "false"));
        token = args.getString("m7Token", "");
        assertTrue("Valid m7Token required: " + token,
                token.matches("[0-9a-f]{40}:[a-z0-9_]+-(1000|10000|100000)-[0-5]:[0-9a-f]{32}"));
    }

    private static String toHex(byte[] data, int off, int len) {
        char[] out = new char[len * 2];
        for (int i = 0; i < len; i++) {
            int v = data[off + i] & 0xff;
            out[2 * i] = HEX[v >>> 4];
            out[2 * i + 1] = HEX[v & 0x0f];
        }
        return new String(out);
    }

    private static String sha256File(String path) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(path)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) != -1) md.update(buf, 0, n);
        }
        return toHex(md.digest(), 0, 32);
    }

    private byte[] readInstrAssetBytes(String name) throws Exception {
        try (InputStream in = instrCtx.getAssets().open(name);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    private void emitEvidence(JSONObject payload) throws Exception {
        payload.put("runToken", token)
                .put("scale", scale)
                .put("round", round)
                .put("smoke", round == 0)
                .put("pid", Process.myPid())
                .put("appApkSha256", sha256File(ctx.getApplicationInfo().sourceDir))
                .put("testApkSha256", sha256File(instrCtx.getApplicationInfo().sourceDir));
        byte[] bytes = payload.toString().getBytes(StandardCharsets.UTF_8);
        assertTrue("Evidence payload invalid size: " + bytes.length, bytes.length > 0 && bytes.length <= FRAME_MAX_BYTES);
        String digest = toHex(MessageDigest.getInstance("SHA-256").digest(bytes), 0, 32);
        int count = (bytes.length + FRAME_CHUNK_BYTES - 1) / FRAME_CHUNK_BYTES;
        for (int i = 0; i < count; i++) {
            int off = i * FRAME_CHUNK_BYTES;
            int len = Math.min(FRAME_CHUNK_BYTES, bytes.length - off);
            Log.i(TAG, (nonformal ? "M7_NONFORMAL_V1=" : FRAME_PREFIX) + token + "|" + i + "|" + count + "|" + bytes.length
                    + "|" + digest + "|" + toHex(bytes, off, len));
        }
    }

    private JSONObject evalDiagnosticStep(ActivityScenario<MainActivity> scenario, String expr,
                                              long formalTimeoutMs, long nonformalTimeoutMs) throws Exception {
        if (!nonformal) return evalAsyncJs(scenario, expr, formalTimeoutMs);
        String start = "(window.__m7QaStage='started', " + expr + ")";
        return evalAsyncJs(scenario, start, nonformalTimeoutMs, true);
    }

    // This is the whole WebView probe's observation budget, not a performance threshold.
    // The returned operation metrics and profiler still use the strict formal gates.
    private JSONObject evalLargeFormalProbe(ActivityScenario<MainActivity> scenario, String expr,
                                            long smallFormalTimeoutMs) throws Exception {
        if (nonformal || scale != 100_000) {
            return evalDiagnosticStep(scenario, expr, smallFormalTimeoutMs, 900_000L);
        }
        long observationTimeoutMs = 900_000L;
        Log.i(TAG, "M7_FORMAL_WAIT scale=" + scale + " observationMs=" + observationTimeoutMs);
        String start = "(window.__m7QaStage='started', " + expr + ")";
        return evalAsyncJs(scenario, start, observationTimeoutMs, true, "formal");
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRecursive(k);
        }
        f.delete();
    }

    private void cleanPersistentState() {
        KanataM6RestoreBridgePlugin.setTestControlRootOverride(null);
        KanataM6RestoreBridgePlugin.setTestPickedDocument(null, null);
        KanataM6RestoreBridgePlugin.setTestFailNextVerifyApply(false);
        KanataM6RestoreBridgePlugin.clearCallTrace();
        KanataM6SyntheticPortablePlugin.resetMetricsAndJobs();
        KanataSqlitePlugin.resetAdmissionForSyntheticTest();
        KanataDurableWriterCoordinator.resetForSyntheticTest();
        deleteRecursive(KanataDurableTxControl.defaultControlRoot(ctx));
        deleteRecursive(new File(ctx.getNoBackupFilesDir(), "kanata-sqlite-v1"));
        File legacyDir = new File(ctx.getFilesDir(), "formyself");
        deleteRecursive(legacyDir);
        ctx.getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE).edit().clear().commit();
        try {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            for (String alias : new String[] {
                    KanataDurableTxControl.defaultHmacAlias(ctx),
                    KanataDurableTxControl.defaultAeadAlias(ctx)
            }) {
                if (ks.containsAlias(alias)) ks.deleteEntry(alias);
            }
        } catch (Exception ignored) {}
    }

    private static String evalSyncJs(ActivityScenario<MainActivity> scenario, String expr) throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<String> res = new AtomicReference<>();
        scenario.onActivity(act -> {
            assertNotNull(act.getBridge());
            act.getBridge().getWebView().evaluateJavascript(expr, val -> {
                res.set(val);
                latch.countDown();
            });
        });
        assertTrue("evalSyncJs timeout", latch.await(15, TimeUnit.SECONDS));
        return res.get();
    }

    private static JSONObject evalAsyncJs(ActivityScenario<MainActivity> scenario, String expr, long timeoutMs) throws Exception {
        return evalAsyncJs(scenario, expr, timeoutMs, false);
    }

    private static JSONObject evalAsyncJs(ActivityScenario<MainActivity> scenario, String expr, long timeoutMs,
                                           boolean traceProgress) throws Exception {
        return evalAsyncJs(scenario, expr, timeoutMs, traceProgress, "nonformal");
    }

    private static JSONObject evalAsyncJs(ActivityScenario<MainActivity> scenario, String expr, long timeoutMs,
                                           boolean traceProgress, String traceLane) throws Exception {
        String key = "__m7f_" + UUID.randomUUID().toString().replace("-", "");
        String wrapper = "(function(){window[" + JSONObject.quote(key) + "]=null;"
                + "(async()=>{try{const v=await (" + expr + ");window[" + JSONObject.quote(key) + "]=JSON.stringify(v);}"
                + "catch(e){window[" + JSONObject.quote(key) + "]=JSON.stringify({ok:false,error:String(e&&(e.stack||e.code||e.message||e))});}})();"
                + "return true;})()";
        assertEquals("true", evalSyncJs(scenario, wrapper));
        long start = SystemClock.uptimeMillis();
        long deadline = start + timeoutMs;
        long nextStageLog = start;
        String lastStage = "unknown";
        while (SystemClock.uptimeMillis() < deadline) {
            String raw = evalSyncJs(scenario, "window[" + JSONObject.quote(key) + "]");
            if (traceProgress && SystemClock.uptimeMillis() >= nextStageLog) {
                String stage = evalSyncJs(scenario, "window.__m7QaStage");
                if (!lastStage.equals(stage)) {
                    lastStage = String.valueOf(stage);
                    String stageLabel = "formal".equals(traceLane) ? "M7_FORMAL_STAGE " : "M7_NONFORMAL_STAGE ";
                    Log.i(TAG, stageLabel + (SystemClock.uptimeMillis() - start) + "ms " + lastStage);
                }
                nextStageLog = SystemClock.uptimeMillis() + 1000;
            }
            if (raw != null && !"null".equals(raw) && !"undefined".equals(raw)) {
                String unquoted = new JSONArray("[" + raw + "]").getString(0);
                JSONObject obj = new JSONObject(unquoted);
                evalSyncJs(scenario, "delete window[" + JSONObject.quote(key) + "]");
                assertTrue("Async JS step failed: " + obj, obj.optBoolean("ok", false));
                return obj;
            }
            SystemClock.sleep(25);
        }
        fail("Timed out waiting for async JS step"
                + (traceProgress ? "; last " + traceLane + " stage=" + lastStage : ""));
        return new JSONObject();
    }

    private String resolveBuiltVueEntryAsset() throws Exception {
        String[] entries = ctx.getAssets().list("public/assets");
        if (entries != null) {
            for (String n : entries) {
                if (n.startsWith("index-") && n.endsWith(".js")) return n;
            }
        }
        throw new IllegalStateException("Missing public/assets/index-*.js");
    }

    private void waitForVueAppMounted(ActivityScenario<MainActivity> scenario) throws Exception {
        String entryJs = resolveBuiltVueEntryAsset();
        long deadline = SystemClock.uptimeMillis() + 45_000L;
        boolean injected = false;
        String lastDiag = "";
        while (SystemClock.uptimeMillis() < deadline) {
            final boolean shouldInject = !injected;
            String js = "(function(){"
                    + " var C=window.Capacitor;"
                    + " if(!(C&&C.Plugins&&C.Plugins.KanataM6RestoreBridge&&C.Plugins.KanataSqlite&&location.origin==='https://localhost')) return JSON.stringify({step:'wait_bridge'});"
                    + " var el=document.querySelector('#app');"
                    + " if(!el&&" + shouldInject + "&&!window.__m7VueBoot){"
                    + "   window.__m7VueBoot=true;"
                    + "   el=document.createElement('div');el.id='app';document.body.innerHTML='';document.body.appendChild(el);"
                    + "   var s=document.createElement('script');s.type='module';s.src='/assets/'+" + JSONObject.quote(entryJs) + ";document.head.appendChild(s);"
                    + "   return JSON.stringify({step:'booting_vue'});"
                    + " }"
                    + " var app=el&&el.__vue_app__;"
                    + " if(!app) return JSON.stringify({step:'wait_mount'});"
                    + " var auth=app.config.globalProperties.$pinia&&app.config.globalProperties.$pinia._s.get('auth');"
                    + " return (auth&&auth.isDataLoaded)?'READY':JSON.stringify({step:'wait_auth'});"
                    + "})()";
            lastDiag = evalSyncJs(scenario, js);
            if (lastDiag != null && lastDiag.contains("booting_vue")) injected = true;
            if ("\"READY\"".equals(lastDiag)) return;
            SystemClock.sleep(100);
        }
        fail("Timed out waiting for Vue mount + auth load; lastDiag=" + lastDiag);
    }

    private void waitForSyntheticPageReady(ActivityScenario<MainActivity> scenario) throws Exception {
        long deadline = SystemClock.uptimeMillis() + 30_000L;
        while (SystemClock.uptimeMillis() < deadline) {
            String ok = evalSyncJs(scenario, "location.origin==='https://localhost'&&document.title==='M2_SQLCIPHER_SYNTHETIC'&&Boolean(window.Capacitor?.Plugins?.KanataSqlite)");
            if ("true".equals(ok)) return;
            SystemClock.sleep(100);
        }
        fail("Timed out waiting for M2_SQLCIPHER_SYNTHETIC page");
    }

    private String loadFullProbeBundle(ActivityScenario<MainActivity> scenario) throws Exception {
        byte[] bytes = readInstrAssetBytes("m7-full-coverage-probe.js");
        String bundleSha = toHex(MessageDigest.getInstance("SHA-256").digest(bytes), 0, 32);
        String b64 = Base64.encodeToString(bytes, Base64.NO_WRAP);
        assertEquals("true", evalSyncJs(scenario, "window.__m7FullChunks=[];true"));
        for (int off = 0; off < b64.length(); off += 32768) {
            String chunk = b64.substring(off, Math.min(off + 32768, b64.length()));
            assertEquals("true", evalSyncJs(scenario, "window.__m7FullChunks.push(" + JSONObject.quote(chunk) + ");true"));
        }
        JSONObject loaded = evalAsyncJs(scenario, "(async()=>{"
                + "const b=Uint8Array.from(atob(window.__m7FullChunks.join('')),c=>c.charCodeAt(0));delete window.__m7FullChunks;"
                + "const d=Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256',b)),x=>x.toString(16).padStart(2,'0')).join('');"
                + "if(d!==" + JSONObject.quote(bundleSha) + ")throw Error('M7_FULL_BUNDLE_HASH');"
                + "const u=URL.createObjectURL(new Blob([b],{type:'text/javascript'}));"
                + "try{window.__m7FullProbe=await import(u);return {ok:true,bundleSha256:d}}finally{URL.revokeObjectURL(u)}"
                + "})()", 90_000L);
        assertEquals(bundleSha, loaded.getString("bundleSha256"));
        return bundleSha;
    }

    private static void quiesceWebViewBeforeClose(ActivityScenario<MainActivity> scenario) {
        quiesceWebViewBeforeClose(scenario, false);
    }

    private static void quiesceWebViewBeforeClose(ActivityScenario<MainActivity> scenario, boolean diagnoseRestore) {
        if (diagnoseRestore) restoreLog("webview:quiesce-begin");
        try {
            scenario.onActivity(act -> {
                if (act != null && act.getBridge() != null && act.getBridge().getWebView() != null) {
                    act.getBridge().getWebView().loadUrl("about:blank");
                }
            });
            SystemClock.sleep(150);
        } catch (Throwable ignored) {
            if (diagnoseRestore) restoreLog("webview:quiesce-exception " + ignored.getClass().getSimpleName());
        } finally {
            if (diagnoseRestore) restoreLog("webview:quiesce-end");
        }
    }

    private JSONObject verifyQueryPlansAndRelations(SQLiteDatabase roDb, boolean isUniformDataset) throws Exception {
        JSONObject q = new JSONObject(new String(readInstrAssetBytes("m7-full-query-catalog.json"), StandardCharsets.UTF_8));
        JSONObject plans = new JSONObject();
        String[][] queries = new String[][] {
                { "recentTranscript", q.getString("recentTranscript"), "w1", "c1", "51" },
                { "olderTranscript", q.getString("olderTranscript"), "w1", "c1", "1700000100000", "msg-000500", "51" },
                { "startingAtTranscript", q.getString("startingAtTranscript"), "w1", "c1", "1700000100000", "msg-000500", "51" },
                { "transcriptAnchor", q.getString("transcriptAnchor"), "w1", "c1", "msg-000500" },
                { "historySearch", q.getString("history"), "w1", "c1", "51" },
                { "count", q.getString("count"), "w1", "c1" },
                { "memorySourcePage", q.getString("memorySourcePage"), "w1", "mem-1", "" }
        };
        for (String[] entry : queries) {
            String key = entry[0];
            String sql = entry[1];
            String[] args = Arrays.copyOfRange(entry, 2, entry.length);
            StringBuilder detail = new StringBuilder();
            try (Cursor c = roDb.rawQuery("EXPLAIN QUERY PLAN " + sql, args)) {
                while (c.moveToNext()) {
                    if (detail.length() > 0) detail.append(" | ");
                    detail.append(c.getString(3));
                }
            }
            String d = detail.toString();
            assertTrue("Missing index search for " + key + ": " + d, d.contains("SEARCH") && d.contains("INDEX"));
            assertFalse("Unexpected TEMP B-TREE for " + key + ": " + d, d.contains("TEMP B-TREE"));
            plans.put(key, d);
        }
        JSONObject relCounts = new JSONObject();
        if (isUniformDataset) {
            try (Cursor c = roDb.rawQuery("SELECT count(*) FROM memory_sources", null)) {
                assertTrue(c.moveToFirst() && c.getLong(0) >= 1L);
                relCounts.put("memorySources", c.getLong(0));
            }
            try (Cursor c = roDb.rawQuery("SELECT count(*) FROM event_sources", null)) {
                assertTrue(c.moveToFirst() && c.getLong(0) >= 1L);
                relCounts.put("eventSources", c.getLong(0));
            }
            try (Cursor c = roDb.rawQuery("SELECT count(*) FROM world_effects", null)) {
                assertTrue(c.moveToFirst() && c.getLong(0) >= 1L);
                relCounts.put("worldEffects", c.getLong(0));
            }
            try (Cursor c = roDb.rawQuery("SELECT count(*) FROM message_audits", null)) {
                assertTrue(c.moveToFirst() && c.getLong(0) >= 1L);
                relCounts.put("messageAudits", c.getLong(0));
            }
        }
        return new JSONObject().put("plans", plans).put("relations", relCounts);
    }

    private void assertProfilerThresholds(JSONObject profJson, boolean expectRenderer) throws Exception {
        if (!nonformal) {
            assertFalse("Single PID exceeded 512 MiB: " + profJson, profJson.getBoolean("anySinglePidOver512MiB"));
        }
        long mainMax = profJson.optLong("mainMaxEffectiveKiB", -1L);
        assertTrue("Main PID peak invalid: " + mainMax, mainMax > 0L && (nonformal || mainMax <= KanataM7ProcessProfiler.LIMIT_512_MIB_KIB));
        if (expectRenderer) {
            JSONArray renderers = profJson.getJSONArray("rendererProcesses");
            assertTrue("Expected >= 1 WebView renderer PID, got " + renderers.length(), renderers.length() >= 1);
            assertFalse("Renderer lifecycle gap detected: " + profJson.optString("rendererMissingReason"),
                    profJson.getBoolean("rendererLifecycleGap"));
            for (int i = 0; i < renderers.length(); i++) {
                JSONObject r = renderers.getJSONObject(i);
                long rPeak = r.optLong("effectivePeakKiB", -1L);
                assertTrue("Renderer PID " + r.optInt("pid") + " peak invalid/over 512 MiB: " + rPeak,
                        rPeak > 0L && (nonformal || rPeak <= KanataM7ProcessProfiler.LIMIT_512_MIB_KIB));
            }
        }
    }

    // ---------- Group 1 Seed (persisted across host force-stop for true cold start) ----------
    @Test
    public void group1Seed() throws Exception {
        cleanPersistentState();
        File controlRoot = KanataDurableTxControl.defaultControlRoot(ctx);
        String hmacAlias = KanataDurableTxControl.defaultHmacAlias(ctx);
        String aeadAlias = KanataDurableTxControl.defaultAeadAlias(ctx);
        String genId = "gen-m7-g1-" + scale + "-r" + round;

        JSONObject qCatalog = new JSONObject(new String(readInstrAssetBytes("m7-full-query-catalog.json"), StandardCharsets.UTF_8));
        JSONArray schemaJournal = qCatalog.getJSONArray("schemaJournal");
        java.util.Map<Integer, String> officialChecksums = new java.util.HashMap<>();
        for (int i = 0; i < schemaJournal.length(); i++) {
            JSONObject jm = schemaJournal.getJSONObject(i);
            officialChecksums.put(jm.getInt("version"), jm.getString("checksum"));
        }
        KanataDurableTxControl.GenerationRegistration initGen =
                KanataM6GenerationStore.createInitialGenerationWithPopulator(
                        controlRoot, genId, MASTER_PW,
                        (dbFile, rawKey) -> KanataM6SyntheticDataset.populateUniformDataset(
                                dbFile, rawKey, catalog, scale, officialChecksums));
        KanataM6GenerationStore.installRecoveryVerifier(controlRoot, MASTER_PW);
        KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.initializeControlRoot(
                ctx, controlRoot, hmacAlias, aeadAlias, initGen.generationId, initGen,
                KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                KanataDurableTxControl.FaultInjector.NONE);
        assertFalse(st.blocked);

        KanataM6GenerationStore.ActiveGenerationHealth health = KanataM6GenerationStore.openAuthoritativeActiveGeneration(
                ctx, controlRoot, MASTER_PW, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
        assertEquals((long) scale, health.messageCount);

        // Also seed CapacitorStorage auth verifier in MainActivity Vue app (untimed prep before force-stop)
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            try {
                waitForVueAppMounted(scenario);
                JSONObject authRes = evalAsyncJs(scenario, "(async()=>{"
                        + "const auth=document.querySelector('#app').__vue_app__.config.globalProperties.$pinia._s.get('auth');"
                        + "const setOk=await auth.setMasterPassword(" + JSONObject.quote(MASTER_PW) + ");"
                        + "return {ok:Boolean(setOk&&auth.hasMasterPassword)}"
                        + "})()", 60_000L);
                assertTrue(authRes.getBoolean("ok"));
            } finally {
                quiesceWebViewBeforeClose(scenario);
            }
        }

        emitEvidence(new JSONObject()
                .put("mode", "group1_seed")
                .put("seedPid", Process.myPid())
                .put("activeGenerationId", initGen.generationId)
                .put("logicalChecksumHex", health.logicalChecksumHex)
                .put("messageCount", health.messageCount));
    }

    // ---------- Group 1 Cold Start (new OS PID) -> Warm Resume (same OS PID) -> Disk Reads ----------
    @Test
    public void group1ColdAndReads() throws Exception {
        File controlRoot = KanataDurableTxControl.defaultControlRoot(ctx);
        try {
            KanataM6GenerationStore.ActiveGenerationHealth baseline = KanataM6GenerationStore.openAuthoritativeActiveGeneration(
                    ctx, controlRoot, MASTER_PW, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
            assertEquals((long) scale, baseline.messageCount);
            byte[] probeBytes = readInstrAssetBytes("m7-full-coverage-probe.js");
            String probeSha = toHex(MessageDigest.getInstance("SHA-256").digest(probeBytes), 0, 32);

            String bundleSha;
            JSONObject coldOut, warmOut, readsOut, profJson;
            long coldTotalMs, vueMountMs, loadProbeMs, coldFirstReadMs, warmTotalMs;
            int coldPid = Process.myPid();

            try (KanataM7ProcessProfiler profiler = new KanataM7ProcessProfiler(
                    new KanataM7ProcessProfiler.ControlRootTarget(controlRoot), true)) {
                long tCold0 = SystemClock.elapsedRealtimeNanos();
                try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                    try {
                        waitForVueAppMounted(scenario);
                        vueMountMs = (SystemClock.elapsedRealtimeNanos() - tCold0) / 1_000_000L;
                        long tLoad0 = SystemClock.elapsedRealtimeNanos();
                        bundleSha = loadFullProbeBundle(scenario);
                        loadProbeMs = (SystemClock.elapsedRealtimeNanos() - tLoad0) / 1_000_000L;

                        coldOut = evalAsyncJs(scenario,
                                "window.__m7FullProbe.vueColdOrWarmVerify(" + JSONObject.quote(MASTER_PW) + "," + scale + ",false)",
                                120_000L);
                        coldTotalMs = (SystemClock.elapsedRealtimeNanos() - tCold0) / 1_000_000L;
                        coldFirstReadMs = Math.round(coldOut.getDouble("readMs"));

                        // Warm Resume in the EXACT SAME OS PID after Activity onPause/STARTED + auth.lockApp()
                        assertEquals(coldPid, Process.myPid());
                        evalAsyncJs(scenario, "window.__m7FullProbe.vueLockForWarmResume()", 30_000L);
                        scenario.moveToState(Lifecycle.State.STARTED);
                        SystemClock.sleep(250);
                        assertEquals(coldPid, Process.myPid());

                        long tWarm0 = SystemClock.elapsedRealtimeNanos();
                        scenario.moveToState(Lifecycle.State.RESUMED);
                        warmOut = evalAsyncJs(scenario,
                                "window.__m7FullProbe.vueColdOrWarmVerify(" + JSONObject.quote(MASTER_PW) + "," + scale + ",true)",
                                120_000L);
                        warmTotalMs = (SystemClock.elapsedRealtimeNanos() - tWarm0) / 1_000_000L;

                        // Connection reopen + warm disk reads via JS Repositories & KanataSqlitePlugin
                        readsOut = evalAsyncJs(scenario,
                                "window.__m7FullProbe.runGroup1DiskReads(" + scale + ")",
                                180_000L);
                        evalAsyncJs(scenario, "window.__m7FullProbe.closeActiveCandidate()", 30_000L);
                    } finally {
                        quiesceWebViewBeforeClose(scenario);
                    }
                }
                profJson = profiler.toJson();
            }

            // Re-open read-only in native to extract EXPLAIN QUERY PLAN & check DB post-integrity
            JSONObject planAndRel;
            KanataM6GenerationStore.ActiveGenerationHealth post = KanataM6GenerationStore.openAuthoritativeActiveGeneration(
                    ctx, controlRoot, MASTER_PW, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
            assertEquals(baseline.logicalChecksumHex, post.logicalChecksumHex);
            File dbFile = KanataDurableTxControl.generationDbFile(controlRoot, post.activeGenerationId);
            byte[] rawKey = unwrapGenerationRawKey(KanataDurableTxControl.generationEnvelopeFile(controlRoot, post.activeGenerationId), MASTER_PW);
            try (SQLiteDatabase ro = SQLiteDatabase.openDatabase(dbFile.getPath(), rawKey, null, FLAGS_RO, null, null)) {
                planAndRel = verifyQueryPlansAndRelations(ro, true);
            } finally {
                Arrays.fill(rawKey, (byte) 0);
            }

            assertEquals(probeSha, bundleSha);
            assertProfilerThresholds(profJson, true);

            emitEvidence(new JSONObject()
                    .put("mode", "group1_cold_and_reads")
                    .put("bundleSha256", bundleSha)
                    .put("logicalChecksumHex", post.logicalChecksumHex)
                    .put("coldStart", new JSONObject()
                            .put("coldPid", coldPid)
                            .put("totalWallToReadableMs", coldTotalMs)
                            .put("vueMountMs", vueMountMs)
                            .put("harnessInjectMs", loadProbeMs)
                            .put("unlockAndFirstReadMs", coldFirstReadMs)
                            .put("data", coldOut))
                    .put("warmResume", new JSONObject()
                            .put("warmPid", Process.myPid())
                            .put("samePidAsCold", Process.myPid() == coldPid)
                            .put("totalWallToReadableMs", warmTotalMs)
                            .put("data", warmOut))
                    .put("diskReads", readsOut.getJSONObject("results"))
                    .put("explainQueryPlans", planAndRel.getJSONObject("plans"))
                    .put("relations", planAndRel.getJSONObject("relations"))
                    .put("profiler", profJson));
        } finally {
            cleanPersistentState();
        }
    }

    // ---------- Group 2: Real JS Repository Writes + Mutations + Reopen Readback ----------
    @Test
    public void group2Writes() throws Exception {
        cleanPersistentState();
        File root = new File(ctx.getNoBackupFilesDir(), "kanata-sqlite-v1");
        File db = new File(root, "kanata.db");
        try {
            JSONObject prepOut, sSingle, sStream, sGroup, sBatch, sEvents, sEditDel, profJson;
            String bundleSha;
            try (KanataM7ProcessProfiler profiler = new KanataM7ProcessProfiler(
                    new KanataM7ProcessProfiler.SingleDbTarget(db), true)) {
                try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                    try {
                        waitForSyntheticPageReady(scenario);
                        bundleSha = loadFullProbeBundle(scenario);
                        prepOut = evalAsyncJs(scenario,
                                "window.__m7FullProbe.group2Prepare(" + scale + "," + round + ")", 300_000L);
                        sSingle = evalAsyncJs(scenario, "window.__m7FullProbe.group2SingleInsert()", 60_000L);
                        sStream = evalAsyncJs(scenario, "window.__m7FullProbe.group2StreamSegmented()", 90_000L);
                        sGroup = evalAsyncJs(scenario, "window.__m7FullProbe.group2GroupMultiSpeaker()", 90_000L);
                        sBatch = evalAsyncJs(scenario, "window.__m7FullProbe.group2Batch128()", 90_000L);
                        sEvents = evalAsyncJs(scenario, "window.__m7FullProbe.group2OrdinaryEvents()", 90_000L);
                        sEditDel = evalAsyncJs(scenario, "window.__m7FullProbe.group2EditDeleteDependents()", 90_000L);
                        evalAsyncJs(scenario, "window.__m7FullProbe.group2Close()", 30_000L);
                    } finally {
                        quiesceWebViewBeforeClose(scenario);
                    }
                }
                profJson = profiler.toJson();
            }
            assertProfilerThresholds(profJson, true);
            emitEvidence(new JSONObject()
                    .put("mode", "group2_writes")
                    .put("bundleSha256", bundleSha)
                    .put("fixture", prepOut)
                    .put("singleInsertRepo", sSingle)
                    .put("streamSegmentedRepo", sStream)
                    .put("groupMultiSpeakerRepo", sGroup)
                    .put("batch128RepositoryCommit", sBatch)
                    .put("ordinaryEventsRepo", sEvents)
                    .put("editDeleteDependentsRepo", sEditDel)
                    .put("profiler", profJson));
        } finally {
            cleanPersistentState();
        }
    }

    // ---------- Group 2: Batch Import via Real KanataDataMigrator ----------
    @Test
    public void group2Migrator() throws Exception {
        cleanPersistentState();
        File root = new File(ctx.getNoBackupFilesDir(), "kanata-sqlite-v1");
        File db = new File(root, "kanata.db");
        try {
            JSONObject migOut, profJson;
            String bundleSha;
            try (KanataM7ProcessProfiler profiler = new KanataM7ProcessProfiler(
                    new KanataM7ProcessProfiler.SingleDbTarget(db, true), true)) {
                try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                    try {
                        waitForSyntheticPageReady(scenario);
                        bundleSha = loadFullProbeBundle(scenario);
                        migOut = evalLargeFormalProbe(scenario,
                                "window.__m7FullProbe.group2BatchImportMigrator(" + scale + "," + round + ")",
                                360_000L);
                    } finally {
                        quiesceWebViewBeforeClose(scenario);
                    }
                }
                profJson = profiler.toJson();
            }
            assertProfilerThresholds(profJson, true);
            emitEvidence(new JSONObject()
                    .put("mode", "group2_migrator")
                    .put("bundleSha256", bundleSha)
                    .put("migrator", migOut)
                    .put("profiler", profJson));
        } finally {
            cleanPersistentState();
        }
    }

    @Test
    public void nativeBatchRollbackThenResume() throws Exception {
        cleanPersistentState();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            try {
                waitForSyntheticPageReady(scenario);
                loadFullProbeBundle(scenario);
                JSONObject proof = evalAsyncJs(scenario,
                        "window.__m7FullProbe.group2BatchImportMigrator(1000,1,true)", 360_000L);
                assertTrue("Native partial batch rollback not verified", proof.getBoolean("rollbackVerified"));
                assertEquals(1000, proof.getInt("importedMessages"));
                assertEquals(50, proof.getInt("verifiedTableCount"));
                Log.i(TAG, "M7_NATIVE_BATCH_ROLLBACK_OK rows=1000 tables=50");
            } finally {
                quiesceWebViewBeforeClose(scenario);
            }
        } finally {
            cleanPersistentState();
        }
    }

    // ---------- Group 2: Dedicated Two-Populated-Worlds Isolation Case ----------
    @Test
    public void group2TwoWorlds() throws Exception {
        cleanPersistentState();
        File root = new File(ctx.getNoBackupFilesDir(), "kanata-sqlite-v1");
        File db = new File(root, "kanata.db");
        try {
            JSONObject twoOut, profJson;
            String bundleSha;
            try (KanataM7ProcessProfiler profiler = new KanataM7ProcessProfiler(
                    new KanataM7ProcessProfiler.SingleDbTarget(db, true), true)) {
                try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                    try {
                        waitForSyntheticPageReady(scenario);
                        bundleSha = loadFullProbeBundle(scenario);
                        twoOut = evalLargeFormalProbe(scenario,
                                "window.__m7FullProbe.group2TwoPopulatedWorldsIsolation(" + scale + "," + round + ")",
                                180_000L);
                    } finally {
                        quiesceWebViewBeforeClose(scenario);
                    }
                }
                profJson = profiler.toJson();
            }
            assertProfilerThresholds(profJson, true);
            emitEvidence(new JSONObject()
                    .put("mode", "group2_two_worlds")
                    .put("bundleSha256", bundleSha)
                    .put("isolation", twoOut)
                    .put("profiler", profJson));
        } finally {
            cleanPersistentState();
        }
    }

    // ---------- Group 3: App Coordinator Full Backup + Full Readback Verify ----------
    @Test
    public void group3Backup() throws Exception {
        cleanPersistentState();
        File controlRoot = KanataDurableTxControl.defaultControlRoot(ctx);
        String hmacAlias = KanataDurableTxControl.defaultHmacAlias(ctx);
        String aeadAlias = KanataDurableTxControl.defaultAeadAlias(ctx);
        File workRoot = new File(ctx.getNoBackupFilesDir(), "m7-g3-backup-" + UUID.randomUUID());
        File spoolDir = new File(workRoot, "spool");
        File targetDir = new File(workRoot, "out");
        File verifyStageDir = new File(workRoot, "verify-stage");
        assertTrue(spoolDir.mkdirs() && targetDir.mkdirs() && verifyStageDir.mkdirs());
        byte[] capturedRawKey = null;
        String capturedDbPath = null;
        String expectedProjected;
        try {
            final byte[][] holder = new byte[1][];
            final String[] pathHolder = new String[1];
            KanataDurableTxControl.GenerationRegistration initGen =
                    KanataM6GenerationStore.createInitialGenerationWithPopulator(
                            controlRoot, "gen-m7-bkp-" + scale + "-r" + round, MASTER_PW,
                            (dbFile, rawKey) -> {
                                KanataM6SyntheticDataset.populateUniformDataset(dbFile, rawKey, catalog, scale);
                                holder[0] = Arrays.copyOf(rawKey, rawKey.length);
                                pathHolder[0] = dbFile.getAbsolutePath();
                            });
            capturedRawKey = holder[0];
            capturedDbPath = pathHolder[0];
            KanataM6GenerationStore.installRecoveryVerifier(controlRoot, MASTER_PW);
            KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.initializeControlRoot(
                    ctx, controlRoot, hmacAlias, aeadAlias, initGen.generationId, initGen,
                    KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE, KanataDurableTxControl.FaultInjector.NONE);
            assertFalse(st.blocked);

            try (SQLiteDatabase ro = SQLiteDatabase.openDatabase(capturedDbPath, capturedRawKey, null, FLAGS_RO, null, null)) {
                expectedProjected = KanataM6SyntheticDataset.computeLogicalFingerprint(ro, catalog, true).overallDigestHex;
            }
            String sourceId = "m7-g3-src-" + scale + "-" + round;
            String targetName = "m7-g3-export-" + scale + "-r" + round + ".kpb1";
            KanataM6SyntheticPortablePlugin.registerSyntheticSource(
                    sourceId, capturedDbPath, capturedRawKey, BACKUP_PW, spoolDir, targetDir);

            // Seed Vue auth before timing
            try (ActivityScenario<MainActivity> pre = ActivityScenario.launch(MainActivity.class)) {
                try {
                    waitForVueAppMounted(pre);
                    evalAsyncJs(pre, "(async()=>({ok:await document.querySelector('#app').__vue_app__.config.globalProperties.$pinia._s.get('auth').setMasterPassword(" + JSONObject.quote(MASTER_PW) + ")}))()", 60_000L);
                } finally { quiesceWebViewBeforeClose(pre); }
            }
            SystemClock.sleep(300);

            JSONObject bkpOut, profJson;
            String bundleSha;
            long wallBackupMs;
            try (KanataM7ProcessProfiler profiler = new KanataM7ProcessProfiler(
                    new KanataM7ProcessProfiler.ControlRootTarget(controlRoot), true)) {
                try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                    try {
                        waitForVueAppMounted(scenario);
                        bundleSha = loadFullProbeBundle(scenario);
                        long t0 = SystemClock.elapsedRealtimeNanos();
                        bkpOut = evalAsyncJs(scenario,
                                "window.__m7FullProbe.group3FullBackupFromVue("
                                        + JSONObject.quote(MASTER_PW) + ","
                                        + JSONObject.quote(sourceId) + ","
                                        + JSONObject.quote(targetName) + ","
                                        + scale + "," + round + ")",
                                240_000L);
                        wallBackupMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000L;
                    } finally {
                        quiesceWebViewBeforeClose(scenario);
                    }
                }
                profJson = profiler.toJson();
            }

            // Reopen & verify exported .kpb1 counts, 50-table checksum, indexes, relations
            File exportedFile = new File(targetDir, targetName);
            assertTrue("Exported kpb1 missing", exportedFile.isFile() && exportedFile.length() > 0L);
            byte[] verifyKey = KanataKeyEnvelope.rawSqlCipherKey(randomBytes32());
            long tVer0 = SystemClock.elapsedRealtimeNanos();
            JSONObject planAndRel;
            String actualProjected;
            try {
                KanataM6StagingRestoreEngine.PreparedStagingArtifact staged = KanataM6StagingRestoreEngine.prepareStagingFromFile(
                        exportedFile, BACKUP_PW, catalog, workRoot, verifyStageDir, verifyKey,
                        null, KanataM6StagingRestoreEngine.DEFAULT_BATCH_SIZE, new AtomicBoolean(false), null, "m7-bkp-ver");
                try {
                    assertEquals(50, staged.footerVerifiers.size());
                    assertEquals((long) scale, staged.messageCount);
                    try (SQLiteDatabase ro = SQLiteDatabase.openDatabase(staged.stagingDbFile.getPath(), verifyKey, null, FLAGS_RO, null, null)) {
                        actualProjected = KanataM6SyntheticDataset.computeLogicalFingerprint(ro, catalog, true).overallDigestHex;
                        assertEquals(expectedProjected, actualProjected);
                        planAndRel = verifyQueryPlansAndRelations(ro, true);
                    }
                } finally {
                    staged.destroyStaging();
                }
            } finally {
                Arrays.fill(verifyKey, (byte) 0);
            }
            long verifyReadbackMs = (SystemClock.elapsedRealtimeNanos() - tVer0) / 1_000_000L;
            assertProfilerThresholds(profJson, true);

            emitEvidence(new JSONObject()
                    .put("mode", "group3_backup")
                    .put("bundleSha256", bundleSha)
                    .put("expectedProjectedSha256", expectedProjected)
                    .put("actualProjectedSha256", actualProjected)
                    .put("kpb1Sha256", sha256File(exportedFile.getPath()))
                    .put("wallBackupMs", wallBackupMs)
                    .put("verifyReadbackMs", verifyReadbackMs)
                    .put("backup", bkpOut)
                    .put("explainQueryPlans", planAndRel.getJSONObject("plans"))
                    .put("relations", planAndRel.getJSONObject("relations"))
                    .put("profiler", profJson));
        } finally {
            if (capturedRawKey != null) Arrays.fill(capturedRawKey, (byte) 0);
            deleteRecursive(workRoot);
            cleanPersistentState();
        }
    }

    // Only the 10k nonformal restore uses this wrapper. Keep a queue, since all three
    // click markers can occur in the same JS turn, between two Java polls.
    private static final String RESTORE_DIAGNOSTICS_JS = """
            const events = [], start = performance.now();
            let result = null, last = '', terminal = null, step = 'start', failure = 'JS_EXCEPTION';
            function emit(event) {
              if (events.length >= 64) events.shift();
              events.push({ms:Math.round(performance.now()-start), event});
            }
            function qaStage(name) { step = name; emit(name); }
            function stop(reason) { failure = reason; throw new Error(reason); }
            function clickConfirm(button, name) {
              qaStage(name + ':selected');
              let seen = false;
              const received = event => {
                seen = true;
                emit({name:name + ':click-event', isTrusted:event.isTrusted});
              };
              button.addEventListener('click', received, {capture:true, once:true});
              try {
                button.click();
                qaStage(name + ':click-return');
              } finally {
                button.removeEventListener('click', received, true);
              }
              if (!seen) stop('CLICK_NOT_DELIVERED');
            }
            // SettingsBackup exposes test IDs but no phase/code attributes.
            const phases = new Map([
              ['就绪','idle'], ['正在检测运行环境与桥接能力…','capability_check'],
              ['正在流式读取加密备份容器…','reading_kpb1'], ['正在校验密码与容器认证标签…','authenticating'],
              ['正在隔离 SQLCipher 临时库分批恢复…','staging_import'],
              ['正在核验 50 项表摘要、外键与完整性…','verifying_staging'],
              ['临时库校验已通过，等待确认切换','awaiting_confirmation'],
              ['正在排空写入并捕获原数据快照…','coordinator_prepare'],
              ['正在持久化加密恢复记录与两代登记…','journal_persisting'],
              ['正在执行世代原子切换与校验…','applying'], ['切换异常，正在回滚至原世代…','rolling_back'],
              ['正在写入持久决定标记…','committing'], ['正在完成 FINALIZED 并解除写入保护…','clearing_journal'],
              ['正在同步派生提醒与桌面组件…','synchronizing'], ['恢复成功（已完成协调器持久提交）','succeeded'],
              ['恢复失败（原数据已保全）','failed'], ['回滚失败（已保持写入保护）','rollback_failed'],
              ['已取消恢复（原数据未变更）','cancelled'], ['提交持久性待确认（需要人工核验）','unconfirmed'],
              ['需要人工核验未确认记录','manual_verification_required']
            ]);
            const failed = new Set(['failed','rollback_failed','cancelled','unconfirmed','manual_verification_required']);
            const find = id => document.querySelector('[data-testid="'+id+'"]');
            const observer = new MutationObserver(sample);
            let card;
            function sample() {
              const current = find('portable-restore-card');
              if (current !== card) {
                observer.disconnect();
                card = current;
                if (card) observer.observe(card,{subtree:true,childList:true,characterData:true});
              }
              const label = find('restore-phase-label')?.textContent.trim();
              const phase = label ? phases.get(label.replace(/^当前恢复阶段：\\s*/,'')) || 'unknown' : 'absent';
              const box = find('restore-error-box');
              const code = box ? (/^错误码：\\s*([A-Z][A-Z0-9_]{2,63})$/.exec(box.firstElementChild?.textContent.trim())?.[1] || 'REDACTED') : '';
              const qa = window.__kanataM6Qa, gate = qa?.restoreState;
              const writer = qa?.writerAdmission?.getState?.();
              const state = {phase, code, completionBox:!!find('restore-completion-box'),
                busy:gate ? !!gate.busy : null, blocked:gate ? !!gate.blocked : null,
                writer:['OPEN','CLOSING','CLOSED'].includes(writer) ? writer : 'unavailable'};
              const key = JSON.stringify(state);
              if (key !== last) { last = key; emit(state); }
              if (failed.has(phase)) terminal = state;
            }
            async function waitFor(fn, label, ms=180000) {
              step = label;
              const deadline = Date.now()+ms;
              while (Date.now()<deadline) {
                sample();
                if (terminal) stop('RESTORE_TERMINAL');
                const value = fn();
                if (value) return value;
                await new Promise(resolve=>setTimeout(resolve,50));
              }
              stop('WAIT_TIMEOUT');
            }
            """;

    private static void restoreLog(String event) {
        Log.i(TAG, "M7_NONFORMAL_RESTORE " + event);
    }

    // The synthetic plugin records entry before dispatch to its worker. This trace
    // cannot establish worker completion, rejection or delivery of a JS response.
    private static int logRestoreEntries(int cursor) {
        List<String> calls = KanataM6RestoreBridgePlugin.snapshotCallTrace();
        for (; cursor < calls.size(); cursor++) {
            String method = calls.get(cursor).split(":", 2)[0];
            switch (method) {
                case "probeState": case "stageBackup": case "beginGateAndDrain":
                case "prepareTransaction": case "authenticateAndIssueCapability":
                case "commitDecision": case "verifyAndApplyGeneration": case "finalizeTransaction":
                case "recoverAuthoritative": case "cancelOrDestroyStaging":
                    restoreLog("native-entry #" + cursor + " " + method);
            }
        }
        return cursor;
    }

    private static JSONObject evalRestoreDiagnostic(ActivityScenario<MainActivity> scenario, String expr,
                                                     long timeoutMs) throws Exception {
        String slot = "window[" + JSONObject.quote("__m7Restore_" + UUID.randomUUID()) + "]";
        // Drain progress and the result atomically. No extra WebView evaluation
        // (including deletion) may block Java between receiving and logging failure.
        String wrapper = "(()=>{" + RESTORE_DIAGNOSTICS_JS
                + slot + "=()=>{if(result)delete " + slot + ";return events.length||result?[events.splice(0),result]:null;};"
                + "(async()=>{try{result=await (" + expr + ");}"
                + "catch{result={ok:false,error:failure,step,state:terminal||JSON.parse(last||'null')};}"
                + "finally{observer.disconnect();}})();return true;})()";
        int cursor = KanataM6RestoreBridgePlugin.snapshotCallTrace().size();
        restoreLog("eval:begin");
        try {
            assertEquals("true", evalSyncJs(scenario, wrapper));
            restoreLog("eval:wrapper-return");
            long start = SystemClock.uptimeMillis(), nextReport = start;
            while (SystemClock.uptimeMillis() - start < timeoutMs) {
                String raw = evalSyncJs(scenario, slot + "()");
                if (raw != null && !"null".equals(raw)) {
                    JSONArray batch = new JSONArray(raw);
                    JSONArray events = batch.getJSONArray(0);
                    for (int i = 0; i < events.length(); i++) restoreLog("js " + events.getJSONObject(i));
                    JSONObject result = batch.optJSONObject(1);
                    if (result != null) {
                        restoreLog(result.optBoolean("ok") ? "eval:return ok" : "eval:return failure " + result);
                        return result;
                    }
                }
                long now = SystemClock.uptimeMillis();
                if (now >= nextReport) {
                    restoreLog("eval:poll-return elapsedMs=" + (now - start));
                    nextReport = now + 15_000L;
                }
                cursor = logRestoreEntries(cursor);
                SystemClock.sleep(25);
            }
            restoreLog("eval:deadline");
            throw new AssertionError("Timed out waiting for restore JS");
        } catch (Exception | AssertionError e) {
            restoreLog("eval:exception " + ("evalSyncJs timeout".equals(e.getMessage())
                    ? "webview-callback-timeout" : e.getClass().getSimpleName()));
            throw e;
        } finally {
            logRestoreEntries(cursor);
        }
    }

    // ---------- Group 3: App Coordinator Full Restore (SettingsBackup -> RestoreCoordinator) ----------
    @Test
    public void group3Restore() throws Exception {
        cleanPersistentState();
        File controlRoot = KanataDurableTxControl.defaultControlRoot(ctx);
        String hmacAlias = KanataDurableTxControl.defaultHmacAlias(ctx);
        String aeadAlias = KanataDurableTxControl.defaultAeadAlias(ctx);
        File workRoot = new File(ctx.getNoBackupFilesDir(), "m7-g3-restore-" + UUID.randomUUID());
        File spoolDir = new File(workRoot, "spool");
        File srcDb = new File(workRoot, "src.db");
        File kpbFile = new File(workRoot, "target-" + scale + ".kpb1");
        assertTrue(spoolDir.mkdirs());
        try {
            // Seed 15-msg baseline target controlRoot
            KanataDurableTxControl.GenerationRegistration initGen =
                    KanataM6GenerationStore.createInitialGenerationWithPopulator(
                            controlRoot, "gen-m7-rst-init", MASTER_PW,
                            (dbFile, rawKey) -> KanataM6SyntheticDataset.populateUniformDataset(dbFile, rawKey, catalog, 15));
            KanataM6GenerationStore.installRecoveryVerifier(controlRoot, MASTER_PW);
            KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.initializeControlRoot(
                    ctx, controlRoot, hmacAlias, aeadAlias, initGen.generationId, initGen,
                    KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE, KanataDurableTxControl.FaultInjector.NONE);
            assertFalse(st.blocked);

            // Prepare scale-sized backup .kpb1 and publish to Synthetic SAF provider
            byte[] srcKey = KanataKeyEnvelope.rawSqlCipherKey(randomBytes32());
            String expectedProjected;
            try {
                KanataM6SyntheticDataset.populateUniformDataset(srcDb, srcKey, catalog, scale);
                try (SQLiteDatabase ro = SQLiteDatabase.openDatabase(srcDb.getPath(), srcKey, null, FLAGS_RO, null, null)) {
                    expectedProjected = KanataM6SyntheticDataset.computeLogicalFingerprint(ro, catalog, true).overallDigestHex;
                }
                KanataM6SchemeCExporter.exportToSpool(
                        srcDb.getAbsolutePath(), srcKey, BACKUP_PW, catalog,
                        new KanataM6SnapshotOwner.WriteGate(), spoolDir, kpbFile,
                        null, null, new AtomicBoolean(false), null, "m7-g3-rst-src");
            } finally {
                Arrays.fill(srcKey, (byte) 0);
                SQLiteDatabase.deleteDatabase(srcDb);
            }
            Uri docUri = publishToSyntheticSaf(kpbFile, "m7-restore-" + scale + ".kpb1");
            KanataM6RestoreBridgePlugin.setTestPickedDocument(docUri, "m7-restore-" + scale + ".kpb1");

            // Pre-setup Vue master password cleanly before measurement
            try (ActivityScenario<MainActivity> pre = ActivityScenario.launch(MainActivity.class)) {
                try {
                    waitForVueAppMounted(pre);
                    evalAsyncJs(pre, "(async()=>({ok:await document.querySelector('#app').__vue_app__.config.globalProperties.$pinia._s.get('auth').setMasterPassword(" + JSONObject.quote(MASTER_PW) + ")}))()", 60_000L);
                } finally { quiesceWebViewBeforeClose(pre); }
            }
            SystemClock.sleep(300);

            boolean diagnoseRestore = nonformal && scale == 10_000;
            JSONObject uiRes, profJson;
            try (KanataM7ProcessProfiler profiler = new KanataM7ProcessProfiler(
                    new KanataM7ProcessProfiler.ControlRootTarget(controlRoot), true)) {
                boolean closingScenario = false;
                try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                    try {
                        waitForVueAppMounted(scenario);
                        long restoreWaitMs = nonformal ? 450_000L : 180_000L;
                        String restoreJs = "(async()=>{"
                                + (diagnoseRestore ? "" : "const qaStage=(name)=>{if(window.__m7QaStage!==undefined)window.__m7QaStage=name;};")
                                + "qaStage('restore:open-settings');"
                                + "const stores=document.querySelector('#app').__vue_app__.config.globalProperties.$pinia._s;"
                                + "const auth=stores.get('auth'), settings=stores.get('settings');"
                                + (diagnoseRestore ? "" : "const waitFor=async(fn,lbl,ms=180000)=>{const d=Date.now()+ms;while(Date.now()<d){const v=fn();if(v)return v;await new Promise(r=>setTimeout(r,50));}throw new Error('TIMEOUT:'+lbl+' phase='+(document.querySelector('[data-testid=\"restore-phase-label\"]')?.textContent||'')+' err='+(document.querySelector('[data-testid=\"restore-error-box\"]')?.textContent||''));};")
                                + "if(auth.isLocked) await auth.unlockWithPassword(" + JSONObject.quote(MASTER_PW) + ");"
                                + "settings.switchView('settings');settings.openGeneralSettingsSection('data');"
                                + "const pickBtn=await waitFor(()=>document.querySelector('[data-testid=\"select-portable-file-btn\"]'),'pickBtn',20000);"
                                + "await waitFor(()=>{const s=document.querySelector('[data-testid=\"capability-summary\"]')?.textContent||'';if(s.includes('能力状态：可用'))return true;const u=document.querySelector('[data-testid=\"capability-unavailable-reason\"]')?.textContent||'';if(u.includes('HANDSHAKE_TIMEOUT')){const r=document.querySelector('[data-testid=\"refresh-capability-btn\"]');if(r&&!r.disabled)r.click();}return false;},'capReady',25000);"
                                + "pickBtn.click();"
                                + "await waitFor(()=>pickBtn.textContent.includes(" + JSONObject.quote("m7-restore-" + scale + ".kpb1") + "),'picked',20000);"
                                + "const pw=document.querySelector('[data-testid=\"portable-password-input\"]');pw.value=" + JSONObject.quote(BACKUP_PW) + ";pw.dispatchEvent(new Event('input',{bubbles:true}));"
                                + "const startBtn=await waitFor(()=>{const b=document.querySelector('[data-testid=\"start-portable-restore-btn\"]');return b&&!b.disabled?b:null;},'startBtn',20000);"
                                + "const tStart=performance.now();"
                                + "qaStage('restore:inspect-and-stage');startBtn.click();"
                                + "const confirmBtn=await waitFor(()=>document.querySelector('[data-testid=\"confirm-portable-restore-btn\"]'),'confirmBtn'," + restoreWaitMs + ");"
                                + "const tStaged=performance.now();"
                                + (diagnoseRestore ? "clickConfirm(confirmBtn,'restore:confirm');" : "confirmBtn.click();")
                                + "const modalBtn=await waitFor(()=>[...document.querySelectorAll('button')].find(b=>b.textContent.trim()==='确认切换'),'modalBtn',20000);"
                                + (diagnoseRestore ? "clickConfirm(modalBtn,'restore:modal');"
                                                   : "qaStage('restore:commit-switch');modalBtn.click();")
                                + "const phaseLbl=await waitFor(()=>{const t=document.querySelector('[data-testid=\"restore-phase-label\"]')?.textContent||'';return t.includes('恢复成功')?t:null;},'succeeded'," + restoreWaitMs + ");"
                                + "const tFinal=performance.now();"
                                // Reopen restored DB via KanataSqlitePlugin and verify readable counts!
                                + "const SQL=window.Capacitor.Plugins.KanataSqlite;"
                                + "qaStage('restore:reopen-readback');const tRead0=performance.now();"
                                + "const prep=await SQL.prepare({create:false,sessionRevision:auth.sessionRevision,ownerGeneration:1});"
                                + "const saltRaw=Uint8Array.from(atob(prep.salt),c=>c.charCodeAt(0));"
                                + "const domain=new TextEncoder().encode('ForMyself/Kanata/KEK/v1\\0');"
                                + "const ds=new Uint8Array(domain.length+saltRaw.length);ds.set(domain,0);ds.set(saltRaw,domain.length);"
                                + "const mat=await crypto.subtle.importKey('raw',new TextEncoder().encode(" + JSONObject.quote(MASTER_PW) + "),'PBKDF2',false,['deriveBits']);"
                                + "const bits=await crypto.subtle.deriveBits({name:'PBKDF2',salt:ds,iterations:600000,hash:'SHA-256'},mat,256);"
                                + "const hex=Array.from(new Uint8Array(bits),b=>b.toString(16).padStart(2,'0')).join('');"
                                + "const unl=await SQL.unlock({token:prep.token,kek:hex,sessionRevision:auth.sessionRevision,ownerGeneration:1});"
                                + "await SQL.completeOpen({lease:unl.lease,sessionRevision:auth.sessionRevision,ownerGeneration:1});"
                                + "const tx=await SQL.begin({lease:unl.lease,sessionRevision:auth.sessionRevision,ownerGeneration:1});"
                                + "const c1=await SQL.query({lease:unl.lease,transaction:tx.transaction,sessionRevision:auth.sessionRevision,ownerGeneration:1,statement:" + JSONObject.quote(STMT_COUNT_MESSAGES_IN_CONV) + ",parameters:['w1','c1']});"
                                + "const c2=await SQL.query({lease:unl.lease,transaction:tx.transaction,sessionRevision:auth.sessionRevision,ownerGeneration:1,statement:" + JSONObject.quote(STMT_COUNT_MESSAGES_IN_CONV) + ",parameters:['w1','c2']});"
                                + "const ws=await SQL.query({lease:unl.lease,transaction:tx.transaction,sessionRevision:auth.sessionRevision,ownerGeneration:1,statement:" + JSONObject.quote(STMT_LIST_WORLDS) + ",parameters:[0,10]});"
                                + "await SQL.rollback({lease:unl.lease,transaction:tx.transaction,sessionRevision:auth.sessionRevision,ownerGeneration:1});"
                                + "await SQL.close();"
                                + "const tReadEnd=performance.now();"
                                + "return {ok:true,stagingMs:tStaged-tStart,switchMs:tFinal-tStaged,restoreMs:tFinal-tStart,reopenReadbackMs:tReadEnd-tRead0,totalMs:tReadEnd-tStart,"
                                + "activeGen:unl.activeGenerationId,c1Count:c1.rows?.[0]?.count??-1,c2Count:c2.rows?.[0]?.count??-1,worldTitle:ws.rows?.[0]?.title||'',phaseLbl};"
                                + "})()";
                        if (diagnoseRestore) {
                            uiRes = evalRestoreDiagnostic(scenario, restoreJs, 1_050_000L);
                            if (!uiRes.optBoolean("ok")) fail("Restore diagnostic failed: " + uiRes);
                        } else {
                            uiRes = evalDiagnosticStep(scenario, restoreJs, 240_000L, 1_050_000L);
                        }
                    } finally {
                        quiesceWebViewBeforeClose(scenario, diagnoseRestore);
                        if (diagnoseRestore) {
                            closingScenario = true;
                            restoreLog("scenario:close-begin");
                        }
                    }
                } finally {
                    if (closingScenario) restoreLog("scenario:close-end");
                }
                profJson = profiler.toJson();
            }

            assertEquals((long) scale * 9L / 10L, uiRes.getLong("c1Count"));
            assertEquals((long) scale / 10L, uiRes.getLong("c2Count"));

            KanataM6GenerationStore.ActiveGenerationHealth post = KanataM6GenerationStore.openAuthoritativeActiveGeneration(
                    ctx, controlRoot, MASTER_PW, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
            assertEquals((long) scale, post.messageCount);
            assertTrue(post.integrityOk && post.cipherIntegrityOk && post.foreignKeysOk);
            assertNotEquals(initGen.generationId, post.activeGenerationId);

            JSONObject planAndRel;
            String actualProjected;
            File dbFile = KanataDurableTxControl.generationDbFile(controlRoot, post.activeGenerationId);
            byte[] rawKey = unwrapGenerationRawKey(KanataDurableTxControl.generationEnvelopeFile(controlRoot, post.activeGenerationId), MASTER_PW);
            try (SQLiteDatabase ro = SQLiteDatabase.openDatabase(dbFile.getPath(), rawKey, null, FLAGS_RO, null, null)) {
                actualProjected = KanataM6SyntheticDataset.computeLogicalFingerprint(ro, catalog, true).overallDigestHex;
                assertEquals(expectedProjected, actualProjected);
                planAndRel = verifyQueryPlansAndRelations(ro, true);
            } finally {
                Arrays.fill(rawKey, (byte) 0);
            }
            assertProfilerThresholds(profJson, true);

            emitEvidence(new JSONObject()
                    .put("mode", "group3_restore")
                    .put("expectedProjectedSha256", expectedProjected)
                    .put("actualProjectedSha256", actualProjected)
                    .put("activeGenerationId", post.activeGenerationId)
                    .put("restore", uiRes)
                    .put("explainQueryPlans", planAndRel.getJSONObject("plans"))
                    .put("relations", planAndRel.getJSONObject("relations"))
                    .put("profiler", profJson));
        } finally {
            deleteRecursive(workRoot);
            cleanPersistentState();
        }
    }

    // ---------- Group 3: App Coordinator Full Master Password Rotation ----------
    @Test
    public void group3Rotation() throws Exception {
        cleanPersistentState();
        File controlRoot = KanataDurableTxControl.defaultControlRoot(ctx);
        String hmacAlias = KanataDurableTxControl.defaultHmacAlias(ctx);
        String aeadAlias = KanataDurableTxControl.defaultAeadAlias(ctx);
        try {
            KanataDurableTxControl.GenerationRegistration initGen =
                    KanataM6GenerationStore.createInitialGenerationWithPopulator(
                            controlRoot, "gen-m7-rot-" + scale + "-r" + round, MASTER_PW,
                            (dbFile, rawKey) -> KanataM6SyntheticDataset.populateUniformDataset(dbFile, rawKey, catalog, scale));
            KanataM6GenerationStore.installRecoveryVerifier(controlRoot, MASTER_PW);
            KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.initializeControlRoot(
                    ctx, controlRoot, hmacAlias, aeadAlias, initGen.generationId, initGen,
                    KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE, KanataDurableTxControl.FaultInjector.NONE);
            assertFalse(st.blocked);

            KanataM6GenerationStore.ActiveGenerationHealth baseline = KanataM6GenerationStore.openAuthoritativeActiveGeneration(
                    ctx, controlRoot, MASTER_PW, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
            assertEquals((long) scale, baseline.messageCount);

            int jsArchivePages = KanataM7RotationEvidence.archivePages(scale);
            int jsPageSize = 50;
            int jsActiveMessages = 50;

            // Untimed baseline setup inside Vue
            String worldId, conversationId;
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                try {
                    waitForVueAppMounted(scenario);
                    String seedJs = "(async()=>{"
                            + "const stores=document.querySelector('#app').__vue_app__.config.globalProperties.$pinia._s;"
                            + "const auth=stores.get('auth'), pa=stores.get('protectedAccess'), qa=window.__kanataM6Qa;"
                            + "await auth.setMasterPassword(" + JSONObject.quote(MASTER_PW) + ");"
                            + "await pa.ensureModules();"
                            + "const v=await pa.getRuntimeStore('passwords');"
                            + "for(let i=0;i<20;i++) v.addRecord({id:'m7-rot-v-'+i,appName:'Synth-'+i,account:'u'+i+'@synth.invalid',password:'Pwd-'+i,category:'工作'});"
                            + "await v.flush();"
                            + "const s=await qa.seedKanataWorldWithArchives({password:" + JSONObject.quote(MASTER_PW) + ",activeMessages:" + jsActiveMessages + ",archivePages:" + jsArchivePages + ",pageSize:" + jsPageSize + ",initKey:'m7-rot-js'});"
                            + "const c=await pa.getRuntimeStore('chat');const ok=await c.load(" + JSONObject.quote(MASTER_PW) + ");"
                            + "return {ok:Boolean(ok),worldId:s.worldId,conversationId:s.conversationId,totalJs:s.totalMessages};"
                            + "})()";
                    JSONObject seedRes = evalAsyncJs(scenario, seedJs, 240_000L);
                    worldId = seedRes.getString("worldId");
                    conversationId = seedRes.getString("conversationId");
                } finally {
                    quiesceWebViewBeforeClose(scenario);
                }
            }
            SystemClock.sleep(300);

            // Measured cold App rotation + full reopen verification with per-PID profiler
            JSONObject rotOut, profJson;
            long wallTotalMs;
            try (KanataM7ProcessProfiler profiler = new KanataM7ProcessProfiler(
                    new KanataM7ProcessProfiler.ControlRootTarget(controlRoot), true)) {
                try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                    try {
                        waitForVueAppMounted(scenario);
                        long t0 = SystemClock.elapsedRealtimeNanos();
                        String rotJs = "(async()=>{"
                                + "const stores=document.querySelector('#app').__vue_app__.config.globalProperties.$pinia._s;"
                                + "const auth=stores.get('auth'), pa=stores.get('protectedAccess'), qa=window.__kanataM6Qa;"
                                + "const C=window.Capacitor;"
                                + "const unlocked=await auth.unlockWithPassword(" + JSONObject.quote(MASTER_PW) + ",{unlockApp:true,nativeBridge:C.Plugins.KanataM6RestoreBridge});"
                                + "if(!unlocked) throw new Error('PRE_ROTATE_UNLOCK_FAILED');"
                                + "await pa.ensureModules();"
                                + "const tRot0=performance.now();"
                                + "const coord=qa.getSharedMasterPasswordRotationCoordinator({"
                                + "  authStore:auth,getProtectedParticipants:()=>pa.rotationParticipants(),"
                                + "  drainApplicationStores:()=>pa.flushPendingWrites?.()??Promise.resolve(),"
                                + "  nativeBridge:C.Plugins.KanataM6RestoreBridge"
                                + "});"
                                + "const rot=await coord.rotate({currentPassword:" + JSONObject.quote(MASTER_PW) + ",newPassword:" + JSONObject.quote(NEW_MASTER_PW) + ",ownerId:'m7-rot',sessionRevision:auth.sessionRevision});"
                                + "const rotateMs=performance.now()-tRot0;"
                                + "const tVer0=performance.now();"
                                + "const oldRejected=!(await auth.unlockWithPassword(" + JSONObject.quote(MASTER_PW) + ",{unlockApp:false,nativeBridge:C.Plugins.KanataM6RestoreBridge}));"
                                + "const newAccepted=await auth.unlockWithPassword(" + JSONObject.quote(NEW_MASTER_PW) + ",{unlockApp:true,nativeBridge:C.Plugins.KanataM6RestoreBridge});"
                                + "const v=await pa.getRuntimeStore('passwords'), c=await pa.getRuntimeStore('chat');"
                                + "const ids=new Set();let cur=null;"
                                + "for(let i=0;i<6;i++){const p=await c.readHistory({worldId:" + JSONObject.quote(worldId) + ",conversationId:" + JSONObject.quote(conversationId) + ",cursor:cur,limit:50});for(const m of(p?.messages||[]))ids.add(m.id);if(!p?.hasMore||!p?.cursor)break;cur=p.cursor;}"
                                + "const probe=await qa.probeMasterPasswordRotation({nativeBridge:C.Plugins.KanataM6RestoreBridge,throwOnCorrupt:false});"
                                + "const readbackVerifyMs=performance.now()-tVer0;"
                                + "return {ok:Boolean(rot.finalized&&oldRejected&&newAccepted&&probe.status==='CLEAN'&&!qa.restoreState.blocked&&qa.writerAdmission.getState()==='OPEN'&&v.records.length===20&&ids.size>=300),"
                                + "rotateMs,readbackVerifyMs,totalMs:rotateMs+readbackVerifyMs,transactionId:rot.transactionId,"
                                + "archivePages:c.snapshot?.messageArchives?.length||0,histSampleCount:ids.size,vaultCount:v.records.length};"
                                + "})()";
                        rotOut = evalAsyncJs(scenario, rotJs, 240_000L);
                        wallTotalMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000L;
                    } finally {
                        quiesceWebViewBeforeClose(scenario);
                    }
                }
                profJson = profiler.toJson();
            }

            // Confirm old master password rejected on native authoritative DB too
            boolean oldNativeRejected = false;
            try {
                KanataM6GenerationStore.openAuthoritativeActiveGeneration(
                        ctx, controlRoot, MASTER_PW, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
            } catch (Exception expected) {
                oldNativeRejected = true;
            }
            assertTrue("Old password must fail native active generation unwrap", oldNativeRejected);

            KanataM6GenerationStore.ActiveGenerationHealth finalNative = KanataM6GenerationStore.openAuthoritativeActiveGeneration(
                    ctx, controlRoot, NEW_MASTER_PW, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
            assertEquals((long) scale, finalNative.messageCount);
            assertTrue(finalNative.integrityOk && finalNative.cipherIntegrityOk && finalNative.foreignKeysOk);
            assertEquals(baseline.dekFingerprintHex, finalNative.dekFingerprintHex);
            assertEquals(baseline.logicalChecksumHex, finalNative.logicalChecksumHex);
            assertEquals(baseline.dbSha256Hex, finalNative.dbSha256Hex);

            JSONObject planAndRel;
            File dbFile = KanataDurableTxControl.generationDbFile(controlRoot, finalNative.activeGenerationId);
            byte[] rawKey = unwrapGenerationRawKey(KanataDurableTxControl.generationEnvelopeFile(controlRoot, finalNative.activeGenerationId), NEW_MASTER_PW);
            try (SQLiteDatabase ro = SQLiteDatabase.openDatabase(dbFile.getPath(), rawKey, null, FLAGS_RO, null, null)) {
                planAndRel = verifyQueryPlansAndRelations(ro, true);
            } finally {
                Arrays.fill(rawKey, (byte) 0);
            }
            assertProfilerThresholds(profJson, true);

            emitEvidence(new JSONObject()
                    .put("mode", "group3_rotation")
                    .put("wallWithMountAndReadbackMs", wallTotalMs)
                    .put("oldNativeRejected", oldNativeRejected)
                    .put("dekFingerprintUnchanged", baseline.dekFingerprintHex.equals(finalNative.dekFingerprintHex))
                    .put("logicalChecksumUnchanged", baseline.logicalChecksumHex.equals(finalNative.logicalChecksumHex))
                    .put("dbShaUnchanged", baseline.dbSha256Hex.equals(finalNative.dbSha256Hex))
                    .put("messageCount", finalNative.messageCount)
                    .put("rotation", rotOut)
                    .put("explainQueryPlans", planAndRel.getJSONObject("plans"))
                    .put("relations", planAndRel.getJSONObject("relations"))
                    .put("profiler", profJson));
        } finally {
            cleanPersistentState();
        }
    }

    private Uri publishToSyntheticSaf(File kpb1File, String displayName) throws Exception {
        Uri docUri = DocumentsContract.createDocument(
                ctx.getContentResolver(),
                KanataM6SyntheticSafProvider.rootUri(),
                "application/octet-stream",
                displayName);
        assertNotNull(docUri);
        try (FileInputStream in = new FileInputStream(kpb1File);
             java.io.OutputStream out = ctx.getContentResolver().openOutputStream(docUri, "w")) {
            assertNotNull(out);
            byte[] buf = new byte[16384];
            int r;
            while ((r = in.read(buf)) != -1) out.write(buf, 0, r);
            out.flush();
        }
        return docUri;
    }

    private static byte[] randomBytes32() {
        byte[] out = new byte[32];
        new SecureRandom().nextBytes(out);
        return out;
    }

    private static byte[] unwrapGenerationRawKey(File envelopeFile, String masterPw) throws Exception {
        JSONObject header = KanataKeyEnvelope.readHeader(new android.util.AtomicFile(envelopeFile));
        byte[] kek = KanataM6GenerationStore.deriveLocalKek(masterPw, header.getString("salt"));
        byte[] dek = null;
        try {
            dek = KanataKeyEnvelope.unwrap(kek, header);
            return KanataKeyEnvelope.rawSqlCipherKey(dek);
        } finally {
            Arrays.fill(kek, (byte) 0);
            if (dek != null) Arrays.fill(dek, (byte) 0);
        }
    }
}
