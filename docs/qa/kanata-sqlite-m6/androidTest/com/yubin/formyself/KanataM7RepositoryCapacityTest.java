package com.yubin.formyself;

import static org.junit.Assert.*;

import android.content.Context;
import android.os.Debug;
import android.os.Process;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Base64;
import android.util.Log;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileReader;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Isolated instrumentation only: calls the actual JS Repository and Android bridge. */
@RunWith(AndroidJUnit4.class)
public class KanataM7RepositoryCapacityTest {
    private static final String TAG = "KanataM7";
    private static final long RSS_LIMIT = 512L * 1024;
    private static final Pattern TOKEN = Pattern.compile("[a-f0-9]{40}:repository-(1000|10000|100000)-([1-5]):[a-f0-9]{32}");

    private static String hex(byte[] value) {
        StringBuilder out = new StringBuilder(value.length * 2);
        for (byte b : value) out.append(String.format(java.util.Locale.ROOT, "%02x", b & 0xff));
        return out.toString();
    }

    private static String sha256File(String path) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(path)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) md.update(buf, 0, n);
        }
        return hex(md.digest());
    }

    private static byte[] bundle(Context instr) throws Exception {
        try (InputStream in = instr.getAssets().open("m7-repository-probe.js");
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
                assertTrue("Repository QA bundle too large", out.size() <= 16 * 1024 * 1024);
            }
            return out.toByteArray();
        }
    }

    private static String eval(ActivityScenario<MainActivity> scenario, String expression) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<String> result = new AtomicReference<>();
        scenario.onActivity(activity -> {
            assertNotNull(activity.getBridge());
            activity.getBridge().getWebView().evaluateJavascript(expression, value -> {
                result.set(value); done.countDown();
            });
        });
        assertTrue("WebView evaluation timeout", done.await(10, TimeUnit.SECONDS));
        return result.get();
    }

    // Same instrumentation evaluation mechanism as M604. No CDP port, permission change,
    // network request, or new app-side API. Errors are restricted to public QA/native codes.
    private static JSONObject evalAsync(ActivityScenario<MainActivity> scenario, String expression, long timeoutMs) throws Exception {
        String key = JSONObject.quote("__m7r4_" + UUID.randomUUID().toString().replace("-", ""));
        String start = "(function(){window[" + key + "]=null; (async()=>{try{const value=await (" + expression
                + ");window[" + key + "]=JSON.stringify(value);}catch(e){const code=String(e?.code??e?.message??'');"
                + "window[" + key + "]=JSON.stringify({ok:false,error:/^(M7_REPO_|KANATA_)[A-Z0-9_]{1,100}$/.test(code)?code:'REPOSITORY_PROBE_ERROR'});}})();return true})()";
        assertEquals("true", eval(scenario, start));
        long deadline = SystemClock.uptimeMillis() + timeoutMs;
        while (SystemClock.uptimeMillis() < deadline) {
            String raw = eval(scenario, "window[" + key + "]");
            if (raw != null && !"null".equals(raw) && !"undefined".equals(raw)) {
                JSONObject row = new JSONObject(new JSONArray("[" + raw + "]").getString(0));
                eval(scenario, "delete window[" + key + "]");
                assertTrue("Repository QA step failed: " + row.optString("error", "NO_OK"), row.optBoolean("ok", false));
                return row;
            }
            SystemClock.sleep(25);
        }
        fail("Repository QA async step timed out");
        throw new AssertionError("unreachable");
    }

    private static void loadProbe(ActivityScenario<MainActivity> scenario, byte[] bytes, String bundleSha) throws Exception {
        long deadline = SystemClock.uptimeMillis() + 45_000L;
        boolean ready = false;
        while (SystemClock.uptimeMillis() < deadline) {
            String value = eval(scenario, "location.origin==='https://localhost'&&document.title==='M2_SQLCIPHER_SYNTHETIC'"
                    + "&&!document.querySelector('#app')&&Boolean(window.Capacitor?.Plugins?.KanataSqlite)");
            if ("true".equals(value)) { ready = true; break; }
            SystemClock.sleep(150);
        }
        assertTrue("Existing isolated M2 candidate page unavailable", ready);
        // Small chunks avoid Binder/evaluateJavascript size assumptions. Verify browser bytes too.
        String base64 = Base64.encodeToString(bytes, Base64.NO_WRAP);
        assertEquals("true", eval(scenario, "window.__m7r4BundleChunks=[];true"));
        for (int offset = 0; offset < base64.length(); offset += 32768) {
            String chunk = base64.substring(offset, Math.min(offset + 32768, base64.length()));
            assertEquals("true", eval(scenario, "window.__m7r4BundleChunks.push(" + JSONObject.quote(chunk) + ");true"));
        }
        JSONObject loaded = evalAsync(scenario, "(async()=>{const bytes=Uint8Array.from(atob(window.__m7r4BundleChunks.join('')),c=>c.charCodeAt(0));"
                + "delete window.__m7r4BundleChunks;const digest=Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256',bytes)),x=>x.toString(16).padStart(2,'0')).join('');"
                + "if(digest!==" + JSONObject.quote(bundleSha) + ")throw Error('M7_REPO_BUNDLE_HASH');"
                + "const url=URL.createObjectURL(new Blob([bytes],{type:'text/javascript'}));"
                + "try{window.__m7r4Probe=await import(url);return {ok:true,bundleSha256:digest}}finally{URL.revokeObjectURL(url)}})()", 90_000L);
        assertEquals(bundleSha, loaded.getString("bundleSha256"));
    }

    private static long proc(String field) throws Exception {
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/self/status"))) {
            String line;
            while ((line = reader.readLine()) != null)
                if (line.startsWith(field + ":")) return Long.parseLong(line.trim().split("\\s+")[1]);
        }
        throw new IllegalStateException("Missing process metric " + field);
    }

    private static long fileSize(File file, boolean absentAllowed) throws Exception {
        try {
            android.system.StructStat stat = Os.lstat(file.getPath());
            assertTrue("Unexpected database sidecar type", OsConstants.S_ISREG(stat.st_mode));
            return stat.st_size;
        } catch (ErrnoException missing) {
            if (absentAllowed && missing.errno == OsConstants.ENOENT) return 0L;
            throw missing;
        }
    }

    private static final class Sampler implements AutoCloseable {
        final File db, wal;
        final AtomicBoolean running = new AtomicBoolean(true);
        final Thread worker;
        volatile Throwable failure;
        long rssPeak, dbPeak, walPeak, observations, dbBytes, walBytes;
        Sampler(File db) throws Exception {
            this.db = db; this.wal = new File(db.getPath() + "-wal");
            sample();
            worker = new Thread(() -> {
                try {
                    while (running.get()) { sample(); SystemClock.sleep(10); }
                } catch (Throwable error) { failure = error; }
            }, "m7-r4-repository-sampler");
            worker.start();
        }
        synchronized void sample() throws Exception {
            long rss = proc("VmRSS");
            assertTrue(rss > 0);
            dbBytes = fileSize(db, false);
            walBytes = fileSize(wal, true); // zero only if the actual sidecar is absent/empty
            assertTrue(dbBytes > 0 && walBytes >= 0);
            rssPeak = Math.max(rssPeak, rss); dbPeak = Math.max(dbPeak, dbBytes);
            walPeak = Math.max(walPeak, walBytes); observations++;
        }
        @Override public void close() throws Exception {
            running.set(false); worker.join(2000);
            assertFalse("Sampler did not terminate", worker.isAlive());
            if (failure != null) throw new AssertionError("Repository resource sample unavailable", failure);
            sample();
        }
    }

    private static void emit(String marker, JSONObject evidence) {
        String record = marker + "=" + evidence;
        assertTrue("QA record exceeds short-log budget", record.getBytes(StandardCharsets.UTF_8).length < 3000);
        Log.i(TAG, record);
    }

    /** R5: the same candidate and independent round, AFTER all R4 measurements/readback. */
    private static JSONObject measureOrdinaryEvent(ActivityScenario<MainActivity> scenario, File db,
                                                    JSONObject batchEvidence, int round) throws Exception {
        JSONObject prepared = evalAsync(scenario, "window.__m7r4Probe.prepareEvent(" + round + ")", 30_000L);
        long rssBefore = proc("VmRSS"), dbBefore = fileSize(db,false), walBefore = fileSize(new File(db.getPath()+"-wal"),true);
        String gcBefore = Debug.getRuntimeStat("art.gc.gc-count");
        Sampler sampler = new Sampler(db);
        JSONObject committed;
        long cpu, elapsed;
        try {
            long cpuStart = Process.getElapsedCpuTime(), t0 = SystemClock.elapsedRealtimeNanos();
            committed = evalAsync(scenario, "window.__m7r4Probe.commitEvent()", 30_000L);
            elapsed = SystemClock.elapsedRealtimeNanos() - t0;
            cpu = Process.getElapsedCpuTime() - cpuStart;
            assertTrue("Event app CPU clock unavailable", cpu >= 0);
        } finally { sampler.close(); }
        long hwm = proc("VmHWM"), rssAfter = proc("VmRSS");
        String gcAfter = Debug.getRuntimeStat("art.gc.gc-count");
        long javaHeap = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
        long nativeHeap = Debug.getNativeHeapAllocatedSize();
        assertTrue("Event app RSS exceeds 512 MiB", hwm > 0 && hwm <= RSS_LIMIT && sampler.rssPeak <= RSS_LIMIT);
        JSONObject verified = evalAsync(scenario, "window.__m7r4Probe.verifyEvent()", 60_000L);
        long verifyHwm = proc("VmHWM");
        assertTrue("Event verification RSS exceeds 512 MiB", verifyHwm > 0 && verifyHwm <= RSS_LIMIT);
        assertTrue(verified.getBoolean("verified"));
        assertEquals(prepared.getString("eventId"), committed.getString("acknowledgedEventId"));
        assertEquals(prepared.getString("eventId"), verified.getString("readbackEventId"));
        // Copy only the common run identity, never the old measurement values.
        JSONObject evidence = new JSONObject();
        for (String key : new String[]{"runToken","scale","round","bundleSha256","appApkSha256","testApkSha256",
                "fixtureFingerprint","batchFingerprint","worlds","conversations","fixtureMessages","pid"}) {
            evidence.put(key,batchEvidence.get(key));
        }
        assertEquals(Process.myPid(), evidence.getInt("pid"));
        for (String key : new String[]{"eventFingerprint","eventId","eventWorldId","eventInstanceId","alternateWorldId",
                "alternateInstanceId","beforeStatus","beforeRevision","beforeLocation","beforeActorRevision"}) evidence.put(key,prepared.get(key));
        for (String key : new String[]{"acknowledgedEventId","totalMs","commits","bridgeBegins","bridgeExecutes","bridgeQueries"})
            evidence.put(key,committed.get(key));
        for (String key : new String[]{"readbackEventId","afterStatus","afterRevision","effectId","auditId","effectCount",
                "auditCount","effectPath","effectOperation","effectRuleVersion","effectLocation","afterLocation",
                "afterActorRevision","historyCount","auditSnapshotsVerified","otherWorldVerified","reopenVerified","verified","readbackMs"}) evidence.put(key,verified.get(key));
        return evidence.put("scenario","ordinaryMoveEventRepositoryCommit").put("phase","warm-candidate-method-commit")
                .put("eventKind","move")
                .put("appObservationMs",elapsed / 1_000_000.0).put("cpuMs",cpu)
                .put("cpuScope","instrumented-app-process-eval-window-including-polling-sampler")
                .put("webViewCpuMs",JSONObject.NULL).put("webViewRssKiB",JSONObject.NULL)
                .put("rendererMissingReason","RENDERER_PID_LIFETIME_NOT_ATTRIBUTABLE")
                .put("rssBeforeKiB",rssBefore).put("rssAfterKiB",rssAfter).put("rssHwmKiB",hwm)
                .put("sampledRssPeakKiB",sampler.rssPeak).put("verificationHwmKiB",verifyHwm)
                .put("samplerObservations",sampler.observations).put("dbBytesBefore",dbBefore).put("walBytesBefore",walBefore)
                .put("dbBytes",sampler.dbBytes).put("walBytes",sampler.walBytes)
                .put("dbPeakBytes",sampler.dbPeak).put("walPeakBytes",sampler.walPeak)
                .put("javaHeapBytes",javaHeap).put("nativeHeapBytes",nativeHeap)
                .put("gcCountBefore",gcBefore==null?JSONObject.NULL:gcBefore).put("gcCountAfter",gcAfter==null?JSONObject.NULL:gcAfter);
    }

    @Test public void m7_repository_batch128() throws Exception {
        Context instr = InstrumentationRegistry.getInstrumentation().getContext();
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.yubin.formyself.m2qa", target.getPackageName());
        assertEquals("com.yubin.formyself.m2qa.test", instr.getPackageName());
        assertEquals(34, android.os.Build.VERSION.SDK_INT);
        String token = InstrumentationRegistry.getArguments().getString("m7RepositoryEvidenceToken", "");
        Matcher identity = TOKEN.matcher(token);
        assertTrue("M7 repository run identity required", identity.matches());
        int scale = Integer.parseInt(identity.group(1)), round = Integer.parseInt(identity.group(2));
        File root = new File(target.getNoBackupFilesDir(), "kanata-sqlite-v1");
        assertFalse("Fresh synthetic candidate DB required", root.exists());
        // Never open legacy data or an authoritative generation from this new scenario.
        assertFalse("Legacy fixture must be absent", new File(target.getFilesDir(), "formyself").exists());
        File db = new File(root, "kanata.db");
        String appSha = sha256File(target.getApplicationInfo().sourceDir);
        String testSha = sha256File(instr.getApplicationInfo().sourceDir);
        byte[] bytes = bundle(instr);
        String bundleSha = hex(MessageDigest.getInstance("SHA-256").digest(bytes));
        JSONObject evidence, eventEvidence;
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            loadProbe(scenario, bytes, bundleSha);
            Throwable primary = null;
            try {
                JSONObject prepared = evalAsync(scenario, "window.__m7r4Probe.prepare(" + JSONObject.quote(token) + "," + scale + "," + round + ")", 300_000L);
                assertEquals(scale, prepared.getInt("beforeCount"));
                assertTrue("Expected real candidate DB", db.isFile());
                long rssBefore = proc("VmRSS"), dbBefore = fileSize(db,false), walBefore = fileSize(new File(db.getPath()+"-wal"),true);
                String gcBefore = Debug.getRuntimeStat("art.gc.gc-count");
                Sampler sampler = new Sampler(db);
                JSONObject written;
                long cpu, elapsed;
                try {
                    long cpuStart = Process.getElapsedCpuTime(), t0 = SystemClock.elapsedRealtimeNanos();
                    written = evalAsync(scenario, "window.__m7r4Probe.write()", 180_000L);
                    elapsed = SystemClock.elapsedRealtimeNanos() - t0;
                    cpu = Process.getElapsedCpuTime() - cpuStart;
                    assertTrue("App CPU clock unavailable", cpu >= 0);
                } finally { sampler.close(); }
                long hwm = proc("VmHWM"), rssAfter = proc("VmRSS");
                String gcAfter = Debug.getRuntimeStat("art.gc.gc-count");
                long javaHeap = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
                long nativeHeap = Debug.getNativeHeapAllocatedSize();
                assertTrue("Android app RSS exceeds 512 MiB", hwm > 0 && hwm <= RSS_LIMIT);
                JSONObject verified = evalAsync(scenario, "window.__m7r4Probe.verify()", 180_000L);
                assertEquals(scale+128, verified.getInt("afterCount"));
                assertEquals(128, verified.getInt("verifiedRows"));
                assertTrue(verified.getBoolean("verified"));
                long verifyHwm = proc("VmHWM");
                assertTrue("Android app verification RSS exceeds 512 MiB", verifyHwm > 0 && verifyHwm <= RSS_LIMIT);
                evidence = new JSONObject().put("runToken",token).put("scale",scale).put("round",round)
                        .put("scenario","batch128RepositoryCommit").put("phase","warm-candidate-method-commit")
                        .put("bundleSha256",bundleSha).put("appApkSha256",appSha).put("testApkSha256",testSha)
                        .put("fixtureFingerprint",prepared.getString("fixtureFingerprint"))
                        .put("batchFingerprint",prepared.getString("batchFingerprint"))
                        .put("worlds",prepared.getInt("worlds")).put("conversations",prepared.getInt("conversations"))
                        .put("fixtureMessages",prepared.getInt("fixtureMessages"))
                        .put("beforeCount",prepared.getInt("beforeCount")).put("afterCount",verified.getInt("afterCount"))
                        .put("totalMs",written.getDouble("totalMs")).put("readbackMs",verified.getDouble("readbackMs"))
                        .put("appObservationMs",elapsed / 1_000_000.0).put("cpuMs",cpu).put("pid",Process.myPid())
                        .put("cpuScope","instrumented-app-process-eval-window-including-polling-sampler")
                        .put("webViewCpuMs",JSONObject.NULL).put("webViewRssKiB",JSONObject.NULL)
                        .put("rendererMissingReason","RENDERER_PID_LIFETIME_NOT_ATTRIBUTABLE")
                        .put("rssBeforeKiB",rssBefore).put("rssAfterKiB",rssAfter).put("rssHwmKiB",hwm)
                        .put("sampledRssPeakKiB",sampler.rssPeak).put("verificationHwmKiB",verifyHwm)
                        .put("samplerObservations",sampler.observations).put("dbBytesBefore",dbBefore).put("walBytesBefore",walBefore)
                        .put("dbBytes",sampler.dbBytes).put("walBytes",sampler.walBytes)
                        .put("dbPeakBytes",sampler.dbPeak).put("walPeakBytes",sampler.walPeak)
                        .put("javaHeapBytes",javaHeap).put("nativeHeapBytes",nativeHeap)
                        .put("gcCountBefore",gcBefore==null?JSONObject.NULL:gcBefore).put("gcCountAfter",gcAfter==null?JSONObject.NULL:gcAfter)
                        .put("rowsWritten",written.getInt("rowsWritten")).put("commits",written.getInt("commits"))
                        .put("bridgeBegins",written.getInt("bridgeBegins")).put("bridgeExecutes",written.getInt("bridgeExecutes"))
                        .put("bridgeQueries",written.getInt("bridgeQueries")).put("verifiedRows",verified.getInt("verifiedRows"))
                        .put("readbackPages",verified.getInt("readbackPages")).put("reopenVerified",verified.getBoolean("reopenVerified"))
                        .put("verified",true);
                // Retain the R4 raw record even if the later event fails; JUnit still gates both.
                emit("REPOSITORY_SAMPLE", evidence);
                eventEvidence = measureOrdinaryEvent(scenario, db, evidence, round);
            } catch (Exception | AssertionError error) {
                primary = error;
                throw error;
            } finally {
                try {
                    evalAsync(scenario, "window.__m7r4Probe.close()", 30_000L);
                    scenario.onActivity(a -> a.getBridge().getWebView().loadUrl("about:blank"));
                } catch (Exception | AssertionError cleanup) {
                    if (primary == null) throw cleanup;
                    primary.addSuppressed(cleanup);
                }
            }
        }
        emit("EVENT_SAMPLE", eventEvidence);
    }
}
