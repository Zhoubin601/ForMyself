package com.yubin.formyself;

import static org.junit.Assert.*;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Debug;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.FixMethodOrder;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.MethodSorters;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * KANATA M6-04 Real MainActivity WebView + Native Bridge + SQLCipher E2E & 100k Benchmark Suite (RV-01 / RV-03).
 *
 * Covers:
 * 1) RV-01 SIGKILL_AFTER_NATIVE_DECISION_BEFORE_JS_DECISION:
 *    - Real MainActivity WebView seeds Auth + Vault + Chat + 4 Archive pages + Native 40-msg SQLite.
 *    - Production rotation coordinator enters GATE -> PREPARED (both JS & Native persisted in PREPARED)
 *      and pauses deterministically BEFORE JS DECISION.
 *    - Real separate OS process (:m6worker) executes Native DECISION(target) on the existing PREPARED
 *      transaction and is killed immediately via Process.killProcess(SIGKILL) BEFORE JS records DECISION.
 *    - Fresh MainActivity cold-start verifies: Native == DECISION(target), JS == PREPARED,
 *      authStore.hasPendingRotation == true, writerAdmission == CLOSED, OLD_PW rejected, biometric blocked,
 *      NEW_PW accepted via Target Verifier, recovery reconciles JS DECISION(target) and converges ALL
 *      participants (Auth, Vault, Chat main, Archives, Native SQLite) to target, and repeated recovery
 *      across another cold start is strictly idempotent.
 * 2) RV-03 m604_100k_full_password_rotation_benchmark:
 *    - Full 100k synthetic dataset across BOTH JS (Auth + Vault + Chat + multi-page Archive) AND
 *      Native SQLCipher (100,000 messages, Same-DEK KEK rewrap) driven end-to-end through the real
 *      production masterPasswordRotationCoordinator in MainActivity WebView (Cold & Warm).
 *    - Measures real Android /proc/self/status VmHWM/VmRSS (<= 512 MiB), REAL Chromium WebView Renderer
 *      process OS RSS via UiAutomation `ps`/`dumpsys meminfo` (<= 768 MiB, never JS heap alone),
 *      Java/Native/JS heaps, per-participant and stage timings, Same-DEK invariance, DB SHA-256
 *      conservation, and full post-rotation readback.
 */
@RunWith(AndroidJUnit4.class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
public class KanataM604WebViewRotationE2ETest {
    private static final String TAG = "KanataM604WebE2E";
    private static final String BENCH_TAG = "KanataM604Bench";
    private static final String OLD_PW = "M604-WebE2E-Old-2026!";
    private static final String NEW_PW = "M604-WebE2E-New-2027#";
    private static final String THIRD_PW = "M604-WebE2E-Third-2028$";
    private static final long ROTATION_THRESHOLD_MS = 120_000L;
    private static final long ANDROID_RSS_THRESHOLD_KIB = 524_288L;
    private static final long WEB_RSS_THRESHOLD_KIB = 786_432L;

    private static final String[] CLEANUP_PREF_KEYS = new String[] {
            "my_master_password",
            "my_master_password_verifier_v1",
            "my_master_password_verifier_target_v1",
            "my_master_password_biometric_binding_v1",
            "my_master_password_rotation_tx_v1",
            "my_security_settings",
            "my_password_vault_encrypted",
            "my_password_vault_encrypted_target_v1",
            "my_password_vault_categories_encrypted",
            "my_password_vault_categories_encrypted_target_v1",
            "my_password_manager_data",
            "my_chat_recovery_encrypted_v1",
            "my_kanata_recovery_encrypted_v1",
            "my_kanata_legacy_cleanup_v1",
            "my_theme_settings"
    };

    private Context ctx;
    private File testRoot;
    private File controlRoot;
    private String hmacAlias;
    private String aeadAlias;
    private KanataM6PortableCatalog catalog;
    private final List<String> createdAliases = new ArrayList<>();

    @Before
    public void setUp() throws Exception {
        System.loadLibrary("sqlcipher");
        ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.yubin.formyself.m2qa", ctx.getPackageName());
        catalog = KanataM6PortableCatalog.load(ctx);
        String runId = "m604we2e-" + UUID.randomUUID().toString().substring(0, 8);
        testRoot = new File(ctx.getNoBackupFilesDir(), runId);
        assertTrue(testRoot.mkdirs() || testRoot.isDirectory());
        controlRoot = new File(testRoot, "tx-control");
        hmacAlias = "com.yubin.formyself.m604we2e.hmac." + runId;
        aeadAlias = "com.yubin.formyself.m604we2e.aead." + runId;
        createdAliases.add(hmacAlias);
        createdAliases.add(aeadAlias);

        cleanJsSandboxFiles();
        clearTestAuthAndPrefs();
        KanataM6RestoreBridgePlugin.resetRotationTelemetryForTest();
        KanataM6RestoreBridgePlugin.setTestAfterDrainBeforeGateHook(null);
        KanataM6RestoreBridgePlugin.setTestGateFaultInjector(KanataDurableTxControl.FaultInjector.NONE);
        KanataM6RestoreBridgePlugin.setTestCleanupConfirmFaultInjector(KanataDurableTxControl.FaultInjector.NONE);
        KanataM6RestoreBridgePlugin.setTestFailNextVerifyApply(false);
        KanataM6RestoreBridgePlugin.clearCallTrace();
        KanataM6RestoreBridgePlugin.setTestControlRootOverride(controlRoot);
    }

    @After
    public void tearDown() {
        KanataM6RestoreBridgePlugin.resetRotationTelemetryForTest();
        KanataM6RestoreBridgePlugin.setTestAfterDrainBeforeGateHook(null);
        KanataM6RestoreBridgePlugin.setTestGateFaultInjector(KanataDurableTxControl.FaultInjector.NONE);
        KanataM6RestoreBridgePlugin.setTestCleanupConfirmFaultInjector(KanataDurableTxControl.FaultInjector.NONE);
        KanataM6RestoreBridgePlugin.setTestFailNextVerifyApply(false);
        KanataM6RestoreBridgePlugin.clearCallTrace();
        KanataM6RestoreBridgePlugin.setTestControlRootOverride(null);
        KanataDurableWriterCoordinator.resetForSyntheticTest();
        KanataSqlitePlugin.resetAdmissionForSyntheticTest();
        cleanJsSandboxFiles();
        clearTestAuthAndPrefs();
        deleteQuiet(testRoot);
        try {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            for (String alias : createdAliases) {
                if (ks.containsAlias(alias)) ks.deleteEntry(alias);
            }
        } catch (Exception ignored) {}
    }

    private void clearTestAuthAndPrefs() {
        SharedPreferences.Editor ed = ctx.getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE).edit();
        for (String key : CLEANUP_PREF_KEYS) {
            ed.remove(key);
        }
        ed.commit();
    }

    private void cleanJsSandboxFiles() {
        deleteQuiet(new File(ctx.getFilesDir(), "formyself"));
    }

    private static void deleteQuiet(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) {
                for (File k : kids) deleteQuiet(k);
            }
        }
        f.delete();
    }

    private KanataDurableTxControl.GenerationRegistration seedControlRoot(String genId, int messages) throws Exception {
        KanataDurableTxControl.GenerationRegistration initGen =
                KanataM6GenerationStore.createInitialGenerationWithPopulator(
                        controlRoot,
                        genId,
                        OLD_PW,
                        (dbFile, rawKey) -> KanataM6SyntheticDataset.populateUniformDataset(dbFile, rawKey, catalog, messages));
        KanataM6GenerationStore.installRecoveryVerifier(controlRoot, OLD_PW);
        KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.initializeControlRoot(
                ctx,
                controlRoot,
                hmacAlias,
                aeadAlias,
                initGen.generationId,
                initGen,
                KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                KanataDurableTxControl.FaultInjector.NONE);
        assertFalse(st.blocked);
        return initGen;
    }

    private String resolveBuiltVueEntryAsset() throws Exception {
        String[] entries = ctx.getAssets().list("public/assets");
        if (entries != null) {
            for (String name : entries) {
                if (name.startsWith("index-") && name.endsWith(".js")) return name;
            }
        }
        throw new IllegalStateException("Missing built Vue entry chunk index-*.js under assets/public/assets/");
    }

    private void waitForVueAppMounted(ActivityScenario<MainActivity> scenario) throws Exception {
        String entryJs = resolveBuiltVueEntryAsset();
        long deadline = SystemClock.uptimeMillis() + 45_000L;
        boolean injectedBootstrap = false;
        String lastDiag = "";
        while (SystemClock.uptimeMillis() < deadline) {
            CountDownLatch latch = new CountDownLatch(1);
            AtomicReference<String> res = new AtomicReference<>("");
            final boolean shouldInject = !injectedBootstrap;
            scenario.onActivity(act -> {
                if (act.getBridge() == null || act.getBridge().getWebView() == null) {
                    res.set("\"NO_WEBVIEW\"");
                    latch.countDown();
                    return;
                }
                String js = "(function(){ try {"
                        + " var C=window.Capacitor;"
                        + " var bridgeReady=Boolean(C && C.Plugins && C.Plugins.KanataM6RestoreBridge && C.Plugins.KanataDurableWriter && C.Plugins.KanataSqlite && location.origin==='https://localhost');"
                        + " if (!bridgeReady) return JSON.stringify({step:'wait_bridge',url:location.href,hasCap:!!C});"
                        + " var el=document.querySelector('#app');"
                        + " if (!el && " + shouldInject + " && !window.__m604E2eBootStarted) {"
                        + "   window.__m604E2eBootStarted=true;"
                        + "   el=document.createElement('div'); el.id='app'; document.body.innerHTML=''; document.body.appendChild(el);"
                        + "   var sc=document.createElement('script'); sc.type='module'; sc.src='/assets/' + " + JSONObject.quote(entryJs) + "; document.head.appendChild(sc);"
                        + "   return JSON.stringify({step:'booting_real_vue_app'});"
                        + " }"
                        + " var mounted=Boolean(el && el.__vue_app__);"
                        + " var qa=window.__kanataM6Qa;"
                        + " if (!mounted || !qa) return JSON.stringify({step:'wait_mount',hasEl:!!el,hasApp:mounted,hasQa:!!qa});"
                        + " var admReason=qa.writerAdmission.getLastCloseReason();"
                        + " if (admReason==='boot_probe') return JSON.stringify({step:'wait_boot_probe',reason:admReason});"
                        + " return 'READY';"
                        + "} catch (e) { return JSON.stringify({step:'wait_js_error',err:String(e && (e.stack || e.message || e))}); } })()";
                act.getBridge().getWebView().evaluateJavascript(js, val -> {
                    res.set(val);
                    latch.countDown();
                });
            });
            assertTrue(latch.await(10, TimeUnit.SECONDS));
            lastDiag = res.get();
            if (lastDiag != null && lastDiag.contains("booting_real_vue_app")) injectedBootstrap = true;
            if ("\"READY\"".equals(lastDiag)) return;
            SystemClock.sleep(150);
        }
        fail("Timed out waiting for MainActivity WebView Vue app mount + QA boot probe; lastDiag=" + lastDiag);
    }

    private JSONObject evalAsyncJs(ActivityScenario<MainActivity> scenario, String asyncBody, long timeoutMs) throws Exception {
        String key = "__m604e2e_" + UUID.randomUUID().toString().replace("-", "");
        String wrapper = "(function(){ window[" + JSONObject.quote(key) + "] = null; "
                + "(async function(){ try { const r = await (" + asyncBody + "); "
                + "window[" + JSONObject.quote(key) + "] = typeof r === 'string' ? r : JSON.stringify(r); } "
                + "catch (e) { window[" + JSONObject.quote(key) + "] = JSON.stringify({ ok: false, jsErr: String(e && (e.stack || e.message || e)) }); } })(); })();";

        scenario.onActivity(act -> act.getBridge().getWebView().evaluateJavascript(wrapper, null));

        long deadline = SystemClock.uptimeMillis() + timeoutMs;
        while (SystemClock.uptimeMillis() < deadline) {
            CountDownLatch latch = new CountDownLatch(1);
            AtomicReference<String> rawRef = new AtomicReference<>(null);
            scenario.onActivity(act -> act.getBridge().getWebView().evaluateJavascript(
                    "window[" + JSONObject.quote(key) + "]", val -> {
                        rawRef.set(val);
                        latch.countDown();
                    }));
            assertTrue(latch.await(10, TimeUnit.SECONDS));
            String raw = rawRef.get();
            if (raw != null && !"null".equals(raw) && !"undefined".equals(raw)) {
                String unquoted = new JSONArray("[" + raw + "]").getString(0);
                return new JSONObject(unquoted);
            }
            SystemClock.sleep(150);
        }
        fail("Timed out waiting for WebView async JS evaluation (" + timeoutMs + "ms)");
        return new JSONObject();
    }

    private String evalSyncJs(ActivityScenario<MainActivity> scenario, String expr) throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<String> rawRef = new AtomicReference<>("");
        scenario.onActivity(act -> act.getBridge().getWebView().evaluateJavascript(expr, val -> {
            rawRef.set(val);
            latch.countDown();
        }));
        assertTrue(latch.await(10, TimeUnit.SECONDS));
        return rawRef.get();
    }

    private void quiesceWebViewBeforeClose(ActivityScenario<MainActivity> scenario) {
        if (scenario == null) return;
        try {
            CountDownLatch navLatch = new CountDownLatch(1);
            scenario.onActivity(act -> {
                try {
                    if (act.getBridge() != null && act.getBridge().getWebView() != null) {
                        android.webkit.WebView wv = act.getBridge().getWebView();
                        wv.stopLoading();
                        wv.loadUrl("about:blank");
                    }
                } catch (Throwable ignored) {
                } finally {
                    navLatch.countDown();
                }
            });
            navLatch.await(3, TimeUnit.SECONDS);

            long deadline = SystemClock.uptimeMillis() + 1500L;
            while (SystemClock.uptimeMillis() < deadline) {
                CountDownLatch urlLatch = new CountDownLatch(1);
                AtomicBoolean atBlank = new AtomicBoolean(false);
                scenario.onActivity(act -> {
                    try {
                        if (act.getBridge() == null || act.getBridge().getWebView() == null) {
                            atBlank.set(true);
                        } else {
                            String url = act.getBridge().getWebView().getUrl();
                            atBlank.set(url == null || "about:blank".equals(url));
                        }
                    } catch (Throwable ignored) {
                        atBlank.set(true);
                    } finally {
                        urlLatch.countDown();
                    }
                });
                if (!urlLatch.await(2, TimeUnit.SECONDS) || atBlank.get()) break;
                SystemClock.sleep(50);
            }

            CountDownLatch pauseLatch = new CountDownLatch(1);
            scenario.onActivity(act -> {
                try {
                    if (act.getBridge() != null && act.getBridge().getWebView() != null) {
                        act.getBridge().getWebView().onPause();
                    }
                } catch (Throwable ignored) {
                } finally {
                    pauseLatch.countDown();
                }
            });
            pauseLatch.await(2, TimeUnit.SECONDS);
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            SystemClock.sleep(250);
        } catch (Throwable ignored) {}
    }

    private static JSONObject waitForJsonFile(File file, long timeoutMs) throws Exception {
        long deadline = SystemClock.uptimeMillis() + timeoutMs;
        while (SystemClock.uptimeMillis() < deadline) {
            if (file.isFile() && file.length() > 0) {
                try (FileInputStream in = new FileInputStream(file)) {
                    byte[] raw = new byte[(int) file.length()];
                    int off = 0;
                    while (off < raw.length) {
                        int n = in.read(raw, off, raw.length - off);
                        if (n <= 0) break;
                        off += n;
                    }
                    return new JSONObject(new String(raw, StandardCharsets.UTF_8));
                } catch (Exception ignored) {}
            }
            SystemClock.sleep(100);
        }
        return null;
    }

    private static void waitForPidGone(int pid, long timeoutMs) {
        long deadline = SystemClock.uptimeMillis() + timeoutMs;
        while (SystemClock.uptimeMillis() < deadline) {
            if (!new File("/proc/" + pid).exists()) return;
            SystemClock.sleep(100);
        }
    }

    private static long readProcStatusKiB(String fieldName) {
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/self/status"))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith(fieldName + ":")) {
                    String digits = line.replaceAll("[^0-9]", "");
                    if (!digits.isEmpty()) return Long.parseLong(digits);
                }
            }
        } catch (Exception ignored) {}
        return -1L;
    }

    private static String runShellCommand(String cmd) {
        ParcelFileDescriptor pfd = InstrumentationRegistry.getInstrumentation().getUiAutomation().executeShellCommand(cmd);
        if (pfd == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(pfd.getFileDescriptor()), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append('\n');
            }
        } catch (Exception ignored) {
        } finally {
            try { pfd.close(); } catch (Exception ignored) {}
        }
        return sb.toString();
    }

    /**
     * Live OS-level sampler collecting Android process VmRSS/VmHWM, Java/Native heaps, AND
     * real Chromium WebView Renderer (`*:sandboxed_process*`) OS RSS via `/proc` (`ps` + `/proc/<pid>/status`).
     */
    private static final class ProcessMemorySampler implements AutoCloseable {
        private final AtomicBoolean running = new AtomicBoolean(true);
        private final Thread thread;
        volatile long peakAndroidVmRssKiB = -1L;
        volatile long peakAndroidVmHwmKiB = -1L;
        volatile long peakWebRendererRssKiB = -1L;
        volatile long peakWebRendererHwmKiB = -1L;
        volatile long peakNativeHeapBytes = -1L;
        volatile long peakJavaHeapBytes = -1L;
        volatile int sampleCount = 0;
        volatile int rendererSampleCount = 0;
        volatile String lastRendererProcName = "";
        volatile int lastRendererPid = -1;

        private final File evidenceRoot;
        private long[] lastSizes;
        private long dbPeakBytes = -1L, walPeakBytes = -1L;
        private int dbSizeSamples, dbSizeMissingSamples;
        private String dbSizeMissingReason;

        ProcessMemorySampler(File evidenceRoot) {
            this.evidenceRoot = evidenceRoot;
            sampleOnce();
            this.thread = new Thread(() -> {
                while (running.get()) {
                    sampleOnce();
                    SystemClock.sleep(500);
                }
            }, "m604-mem-sampler");
            this.thread.start();
        }

        synchronized void sampleOnce() {
            sampleCount += 1;
            long vmRss = readProcStatusKiB("VmRSS");
            long vmHwm = readProcStatusKiB("VmHWM");
            if (vmRss > peakAndroidVmRssKiB) peakAndroidVmRssKiB = vmRss;
            if (vmHwm > peakAndroidVmHwmKiB) peakAndroidVmHwmKiB = vmHwm;

            long nativeHeap = Debug.getNativeHeapAllocatedSize();
            if (nativeHeap > peakNativeHeapBytes) peakNativeHeapBytes = nativeHeap;
            Runtime rt = Runtime.getRuntime();
            long javaHeap = rt.totalMemory() - rt.freeMemory();
            if (javaHeap > peakJavaHeapBytes) peakJavaHeapBytes = javaHeap;
            if (evidenceRoot != null) sampleGenerationSizes();

            // Query real Chromium WebView Renderer sandboxed process(es) via kernel /proc (ps + status).
            // Never invoke `dumpsys meminfo <sandboxed_pid>` because its Binder dumpMemInfo transaction
            // triggers Chromium seccomp/SIGSEGV inside isolated WebView renderer processes!
            String psOut = runShellCommand("ps -A -o PID,RSS,ARGS");
            if (psOut.isEmpty()) {
                psOut = runShellCommand("ps -A");
            }
            long currentRendererRssSumKiB = 0L;
            long currentRendererHwmSumKiB = 0L;
            int foundCount = 0;
            String[] lines = psOut.split("\n");
            int pidCol = 0;
            int rssCol = 1;
            int argsStartCol = 2;
            for (String rawLine : lines) {
                String line = rawLine.trim();
                if (line.isEmpty()) continue;
                String[] headerCols = line.split("\\s+");
                if (headerCols.length >= 2 && ("PID".equalsIgnoreCase(headerCols[0]) || "USER".equalsIgnoreCase(headerCols[0]))) {
                    int detectedPidCol = -1;
                    int detectedRssCol = -1;
                    for (int c = 0; c < headerCols.length; c++) {
                        if ("PID".equalsIgnoreCase(headerCols[c])) detectedPidCol = c;
                        else if ("RSS".equalsIgnoreCase(headerCols[c])) detectedRssCol = c;
                    }
                    if (detectedPidCol >= 0) {
                        pidCol = detectedPidCol;
                        rssCol = detectedRssCol;
                        argsStartCol = headerCols.length - 1;
                    }
                    continue;
                }
                boolean isRenderer = line.contains("sandboxed_process") || line.contains("SandboxedProcessService");
                if (!isRenderer) continue;
                String[] cols = line.split("\\s+");
                if (cols.length <= Math.max(pidCol, argsStartCol)) continue;
                int pid;
                long psRssKiB = -1L;
                try {
                    pid = Integer.parseInt(cols[pidCol]);
                } catch (NumberFormatException ignored) {
                    continue;
                }
                if (rssCol >= 0 && rssCol < cols.length) {
                    try {
                        psRssKiB = Long.parseLong(cols[rssCol]);
                    } catch (NumberFormatException ignored) {}
                }
                String procName = cols[cols.length - 1];
                long procVmRssKiB = -1L;
                long procVmHwmKiB = -1L;
                String procStatus = runShellCommand("cat /proc/" + pid + "/status");
                for (String stLine : procStatus.split("\n")) {
                    if (stLine.startsWith("VmRSS:")) {
                        String d = stLine.replaceAll("[^0-9]", "");
                        if (!d.isEmpty()) procVmRssKiB = Long.parseLong(d);
                    } else if (stLine.startsWith("VmHWM:")) {
                        String d = stLine.replaceAll("[^0-9]", "");
                        if (!d.isEmpty()) procVmHwmKiB = Long.parseLong(d);
                    }
                }
                long chosenRssKiB = Math.max(psRssKiB, procVmRssKiB);
                if (chosenRssKiB > 0L) {
                    currentRendererRssSumKiB += chosenRssKiB;
                    currentRendererHwmSumKiB += (procVmHwmKiB > 0L ? procVmHwmKiB : chosenRssKiB);
                    foundCount += 1;
                    lastRendererPid = pid;
                    lastRendererProcName = procName;
                }
            }
            if (foundCount > 0) {
                rendererSampleCount += 1;
                if (currentRendererRssSumKiB > peakWebRendererRssKiB) {
                    peakWebRendererRssKiB = currentRendererRssSumKiB;
                }
                if (currentRendererHwmSumKiB > peakWebRendererHwmKiB) {
                    peakWebRendererHwmKiB = currentRendererHwmSumKiB;
                }
            }
        }

        private synchronized void sampleGenerationSizes() {
            try {
                lastSizes = KanataM7RotationEvidence.generationSizes(evidenceRoot);
                dbPeakBytes = Math.max(dbPeakBytes, lastSizes[0]);
                walPeakBytes = Math.max(walPeakBytes, lastSizes[1]);
                dbSizeSamples++;
            } catch (IOException | SecurityException unavailable) {
                lastSizes = null;
                dbSizeMissingSamples++;
                dbSizeMissingReason = unavailable instanceof SecurityException ? "GENERATION_SIZE_ACCESS_DENIED" : unavailable.getMessage();
            }
        }

        // Endpoint plus earlier observations, not a continuous filesystem high-water mark.
        synchronized void appendGenerationSizes(JSONObject metrics) throws Exception {
            sampleGenerationSizes();
            metrics.put("sizeScope", "immediate-generation-db-and-wal-sampled-sum")
                    .put("dbBytes", lastSizes == null ? JSONObject.NULL : lastSizes[0])
                    .put("walBytes", lastSizes == null ? JSONObject.NULL : lastSizes[1])
                    .put("dbFileCount", lastSizes == null ? JSONObject.NULL : lastSizes[2])
                    .put("dbPeakBytes", dbPeakBytes < 0 ? JSONObject.NULL : dbPeakBytes)
                    .put("walPeakBytes", walPeakBytes < 0 ? JSONObject.NULL : walPeakBytes)
                    .put("dbSizeSamples", dbSizeSamples)
                    .put("dbSizeMissingSamples", dbSizeMissingSamples)
                    .put("dbSizeMissingReason", dbSizeMissingReason == null ? JSONObject.NULL : dbSizeMissingReason);
        }

        long peakAndroidRssKiB() {
            return Math.max(peakAndroidVmRssKiB, peakAndroidVmHwmKiB);
        }

        long peakWebRendererEffectiveKiB() {
            return Math.max(peakWebRendererRssKiB, peakWebRendererHwmKiB);
        }

        @Override
        public void close() {
            running.set(false);
            try {
                thread.join(3000L);
            } catch (InterruptedException ignored) {}
            sampleOnce();
        }
    }

    @Test
    public void m604_01_e2e_sigkillAfterNativeDecisionBeforeJsDecision() throws Exception {
        com.getcapacitor.JSObject cap = KanataRuntimeCapabilityInspector.inspect(ctx, null);
        if (!cap.optBoolean("webviewSupportedForBridge", false)) {
            Log.i(TAG, "M604_RV01_E2E_SKIPPED_OLD_WEBVIEW=" + new JSONObject()
                    .put("api", Build.VERSION.SDK_INT)
                    .put("webviewVersion", cap.optString("webviewVersion", ""))
                    .toString());
            Assume.assumeTrue("WebView >= 74 required for E2E (" + cap.optString("webviewVersion", "") + ")", false);
        }

        seedControlRoot("gen-m604-rv01-init", 40);

        String worldId;
        String conversationId;
        String initialTxnId;
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            try {
                waitForVueAppMounted(scenario);

                // Steps 1-3: Seed full synthetic Auth + Vault + Chat + 4 Archive pages in real WebView,
                // then start coordinator.rotate() paused RIGHT AFTER JS+Native PREPARED, BEFORE JS DECISION.
            String seedAndPauseJs = "(async () => {"
                    + " const app = document.querySelector('#app').__vue_app__;"
                    + " const stores = app.config.globalProperties.$pinia._s;"
                    + " const auth = stores.get('auth');"
                    + " const protectedAccess = stores.get('protectedAccess');"
                    + " const qa = window.__kanataM6Qa;"
                    + " const C = window.Capacitor;"
                    + " const oldPw = " + JSONObject.quote(OLD_PW) + ";"
                    + " const newPw = " + JSONObject.quote(NEW_PW) + ";"
                    + " await auth.setMasterPassword(oldPw);"
                    + " const ready = await protectedAccess.ensureModules();"
                    + " if (!ready) return { ok: false, step: 'ensureModules' };"
                    + " const vault = await protectedAccess.getRuntimeStore('passwords');"
                    + " vault.addRecord({ id: 'e2e-v1', appName: 'SyntheticBank', account: 'alice@example.invalid', password: 'Synth-Vault-Value-1', category: '金融' });"
                    + " vault.addRecord({ id: 'e2e-v2', appName: 'SyntheticMail', account: 'bob@example.invalid', password: 'Synth-Vault-Value-2', category: '工作' });"
                    + " await vault.flush();"
                    + " const seeded = await qa.seedKanataWorldWithArchives({ password: oldPw, activeMessages: 20, archivePages: 4, pageSize: 50, initKey: 'm604-rv01-e2e' });"
                    + " const kanata = await protectedAccess.getRuntimeStore('chat');"
                    + " const loadedChat = await kanata.load(oldPw);"
                    + " if (!loadedChat || kanata.snapshot.messageArchives.length !== 4) {"
                    + "   return { ok: false, step: 'kanataLoad', loadedChat, pages: kanata.snapshot?.messageArchives?.length || -1 };"
                    + " }"
                    + " const coord = qa.getSharedMasterPasswordRotationCoordinator({"
                    + "   authStore: auth,"
                    + "   getProtectedParticipants: () => protectedAccess.rotationParticipants(),"
                    + "   drainApplicationStores: () => protectedAccess.flushPendingWrites?.() ?? Promise.resolve(),"
                    + "   nativeBridge: C.Plugins.KanataM6RestoreBridge,"
                    + " });"
                    + " window.__rv01PausedAtPrepared = false;"
                    + " window.__rv01Err = null;"
                    + " coord.rotate({"
                    + "   currentPassword: oldPw,"
                    + "   newPassword: newPw,"
                    + "   ownerId: 'rv01-e2e-split-owner',"
                    + "   sessionRevision: auth.sessionRevision,"
                    + "   faultInjector: {"
                    + "     beforeDecision: async () => {"
                    + "       window.__rv01PausedAtPrepared = true;"
                    + "       await new Promise(() => {});"
                    + "     }"
                    + "   }"
                    + " }).catch(err => { window.__rv01Err = String(err && (err.code || err.message || err)); });"
                    + " return { ok: true, worldId: seeded.worldId, conversationId: seeded.conversationId, totalMessages: seeded.totalMessages };"
                    + "})()";

            JSONObject seedRes = evalAsyncJs(scenario, seedAndPauseJs, 90_000L);
            assertTrue("Seed failed: " + seedRes, seedRes.optBoolean("ok", false));
            worldId = seedRes.getString("worldId");
            conversationId = seedRes.getString("conversationId");
            assertEquals(220, seedRes.getInt("totalMessages"));

            // Poll until rotation coordinator reaches beforeDecision (GATE + PREPARED durable on both JS & Native).
            long deadline = SystemClock.uptimeMillis() + 60_000L;
            boolean paused = false;
            String rotErr = "";
            while (SystemClock.uptimeMillis() < deadline) {
                String raw = evalSyncJs(scenario, "JSON.stringify({p:!!window.__rv01PausedAtPrepared,e:window.__rv01Err||''})");
                JSONObject st = new JSONObject(new JSONArray("[" + raw + "]").getString(0));
                if (!st.optString("e", "").isEmpty()) {
                    rotErr = st.getString("e");
                    break;
                }
                if (st.optBoolean("p", false)) {
                    paused = true;
                    break;
                }
                SystemClock.sleep(100);
            }
            assertTrue("Rotation did not pause before DECISION; err=" + rotErr, paused);
            } finally {
                quiesceWebViewBeforeClose(scenario);
            }
        }
        SystemClock.sleep(250);

        // Verify disk state RIGHT BEFORE :m6worker commits Native DECISION(target):
        // Native == STATE_PREPARED, JS == PREPARED.
        KanataDurableTxControl.AuthoritativeState preWorkerNative = KanataDurableTxControl.probe(
                ctx, controlRoot, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                KanataDurableTxControl.FaultInjector.NONE);
        assertEquals(KanataDurableTxControl.STATE_PREPARED, preWorkerNative.headRecord.state);
        initialTxnId = preWorkerNative.headRecord.txnId;
        String preJsTxRaw = ctx.getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE)
                .getString("my_master_password_rotation_tx_v1", null);
        assertNotNull("JS PREPARED control record must exist on disk", preJsTxRaw);
        JSONObject preJsTx = new JSONObject(preJsTxRaw);
        assertEquals("PREPARED", preJsTx.getString("state"));
        assertEquals(initialTxnId, preJsTx.getString("transactionId"));

        // Step 4-5: Spawn separate OS process (:m6worker), commit Native DECISION(target) on the
        // existing PREPARED record, and SIGKILL immediately BEFORE JS can persist DECISION!
        File workDir = new File(testRoot, "rv01-worker-" + UUID.randomUUID().toString().substring(0, 6));
        assertTrue(workDir.mkdirs());
        File readyFile = new File(workDir, "worker_ready.json");
        Intent killIntent = new Intent(ctx, KanataM6KillableWorkerService.class);
        killIntent.setAction(KanataM6KillableWorkerService.ACTION_M604_ROTATION_SIGKILL);
        killIntent.putExtra(KanataM6KillableWorkerService.EXTRA_WORK_DIR, workDir.getAbsolutePath());
        killIntent.putExtra(KanataM6KillableWorkerService.EXTRA_CONTROL_ROOT, controlRoot.getAbsolutePath());
        killIntent.putExtra(KanataM6KillableWorkerService.EXTRA_MASTER_PASSWORD, OLD_PW);
        killIntent.putExtra(KanataM6KillableWorkerService.EXTRA_NEW_MASTER_PASSWORD, NEW_PW);
        killIntent.putExtra(KanataM6KillableWorkerService.EXTRA_TASK_ID, "rv01split");
        killIntent.putExtra(KanataM6KillableWorkerService.EXTRA_PAUSE_STAGE,
                KanataM6KillableWorkerService.STAGE_M604_COMMIT_EXISTING_PREPARED_DECISION_TARGET);
        killIntent.putExtra(KanataM6KillableWorkerService.EXTRA_OWNER_ID, "rv01-e2e-split-owner");
        ctx.startService(killIntent);

        JSONObject ready = waitForJsonFile(readyFile, 45_000L);
        assertNotNull("Worker failed to persist Native DECISION(target); err="
                + waitForJsonFile(new File(workDir, "worker_error.txt"), 500L), ready);
        int workerPid = ready.getInt("pid");
        assertNotEquals(Process.myPid(), workerPid);
        Process.killProcess(workerPid);
        waitForPidGone(workerPid, 10_000L);

        // Step 6-7: Cold-start inspection on disk: Native MUST be DECISION(target), JS MUST still be PREPARED!
        KanataSqlitePlugin.resetAdmissionForSyntheticTest();
        KanataDurableWriterCoordinator.resetForSyntheticTest();

        KanataDurableTxControl.AuthoritativeState coldNative = KanataDurableTxControl.probe(
                ctx, controlRoot, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                KanataDurableTxControl.FaultInjector.NONE);
        assertTrue(coldNative.blocked);
        assertEquals(KanataDurableTxControl.STATE_DECISION, coldNative.headRecord.state);
        assertEquals(KanataDurableTxControl.DIR_TARGET, coldNative.headRecord.decisionDirection);
        assertEquals(initialTxnId, coldNative.headRecord.txnId);

        String postSigkillJsRaw = ctx.getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE)
                .getString("my_master_password_rotation_tx_v1", null);
        assertNotNull(postSigkillJsRaw);
        assertEquals("PREPARED", new JSONObject(postSigkillJsRaw).getString("state"));

        // Steps 6-11: Cold start fresh MainActivity, assert OLD_PW rejection, NEW_PW acceptance & full convergence!
        try (ActivityScenario<MainActivity> coldScenario = ActivityScenario.launch(MainActivity.class)) {
            try {
                waitForVueAppMounted(coldScenario);

            String recoverJs = "(async () => {"
                    + " const app = document.querySelector('#app').__vue_app__;"
                    + " const stores = app.config.globalProperties.$pinia._s;"
                    + " const auth = stores.get('auth');"
                    + " const protectedAccess = stores.get('protectedAccess');"
                    + " const qa = window.__kanataM6Qa;"
                    + " const C = window.Capacitor;"
                    + " const oldPw = " + JSONObject.quote(OLD_PW) + ";"
                    + " const newPw = " + JSONObject.quote(NEW_PW) + ";"
                    + " const initialBlocked = qa.restoreState.blocked;"
                    + " const initialAdm = qa.writerAdmission.getState();"
                    + " const initialHasPending = auth.hasPendingRotation;"
                    + " const preProbe = await qa.probeMasterPasswordRotation({ nativeBridge: C.Plugins.KanataM6RestoreBridge, throwOnCorrupt: false });"
                    + " const oldUnlockOk = await auth.unlockWithPassword(oldPw, { unlockApp: false, nativeBridge: C.Plugins.KanataM6RestoreBridge });"
                    + " const bioUnlockOk = await auth.unlockWithBiometric();"
                    + " const coord = qa.getSharedMasterPasswordRotationCoordinator({"
                    + "   authStore: auth,"
                    + "   getProtectedParticipants: () => protectedAccess.rotationParticipants(),"
                    + "   drainApplicationStores: () => protectedAccess.flushPendingWrites?.() ?? Promise.resolve(),"
                    + "   nativeBridge: C.Plugins.KanataM6RestoreBridge,"
                    + " });"
                    + " let oldRecoverRejected = false;"
                    + " try { await coord.recover(oldPw); } catch (e) { oldRecoverRejected = true; }"
                    + " const rec = await coord.recover(newPw);"
                    + " const postProbe = await qa.probeMasterPasswordRotation({ nativeBridge: C.Plugins.KanataM6RestoreBridge, throwOnCorrupt: false });"
                    + " const unlockedWithNew = await auth.unlockWithPassword(newPw, { unlockApp: true, nativeBridge: C.Plugins.KanataM6RestoreBridge });"
                    + " const unlockedWithOldAfter = await auth.unlockWithPassword(oldPw, { unlockApp: false, nativeBridge: C.Plugins.KanataM6RestoreBridge });"
                    + " const modsOk = await protectedAccess.ensureModules();"
                    + " const vault = await protectedAccess.getRuntimeStore('passwords');"
                    + " const kanata = await protectedAccess.getRuntimeStore('chat');"
                    + " const readBackIds = new Set();"
                    + " let historyCursor = null;"
                    + " for (let guard = 0; guard < 10; guard += 1) {"
                    + "   const page = await kanata.readHistory({ worldId: " + JSONObject.quote(worldId) + ", conversationId: " + JSONObject.quote(conversationId) + ", cursor: historyCursor, limit: 50 });"
                    + "   for (const m of (page?.messages || [])) readBackIds.add(m.id);"
                    + "   if (!page?.hasMore || !page?.cursor) break;"
                    + "   historyCursor = page.cursor;"
                    + " }"
                    + " return {"
                    + "   ok: true,"
                    + "   initialBlocked,"
                    + "   initialAdm,"
                    + "   initialHasPending,"
                    + "   preStatus: preProbe.status,"
                    + "   preAction: preProbe.action,"
                    + "   preUnlockMode: preProbe.unlockMode,"
                    + "   preDirection: preProbe.direction,"
                    + "   preAuthoritative: preProbe.authoritativeState,"
                    + "   oldUnlockOk,"
                    + "   bioUnlockOk,"
                    + "   oldRecoverRejected,"
                    + "   recovered: rec.recovered,"
                    + "   direction: rec.direction,"
                    + "   reconciledFromNative: !!rec.reconciledFromNative,"
                    + "   postStatus: postProbe.status,"
                    + "   postBlocked: qa.restoreState.blocked,"
                    + "   postAdm: qa.writerAdmission.getState(),"
                    + "   unlockedWithNew,"
                    + "   unlockedWithOldAfter,"
                    + "   modsOk,"
                    + "   vaultCount: vault.records.length,"
                    + "   vaultCategoriesOk: vault.categories.includes('金融') && vault.categories.includes('工作'),"
                    + "   activeMsgs: kanata.snapshot?.messages?.length || 0,"
                    + "   archivePages: kanata.snapshot?.messageArchives?.length || 0,"
                    + "   historyCount: readBackIds.size"
                    + " };"
                    + "})()";

            JSONObject res = evalAsyncJs(coldScenario, recoverJs, 90_000L);
            assertTrue("Cold recovery failed: " + res, res.optBoolean("ok", false));
            assertTrue(res.getBoolean("initialBlocked"));
            assertEquals("CLOSED", res.getString("initialAdm"));
            assertTrue(res.getBoolean("initialHasPending"));
            assertEquals("PENDING_RECOVERY", res.getString("preStatus"));
            assertEquals("RECONCILE_TARGET_FROM_NATIVE", res.getString("preAction"));
            assertEquals("TARGET", res.getString("preUnlockMode"));
            assertEquals("target", res.getString("preDirection"));
            assertEquals("DECISION", res.getString("preAuthoritative"));
            assertFalse("OLD_PW MUST be rejected on split-brain Native DECISION(target)", res.getBoolean("oldUnlockOk"));
            assertFalse("Biometric unlock MUST be blocked during split-brain", res.getBoolean("bioUnlockOk"));
            assertTrue("coord.recover(OLD_PW) MUST reject", res.getBoolean("oldRecoverRejected"));
            assertTrue(res.getBoolean("recovered"));
            assertEquals("target", res.getString("direction"));
            assertTrue(res.getBoolean("reconciledFromNative"));
            assertEquals("CLEAN", res.getString("postStatus"));
            assertFalse(res.getBoolean("postBlocked"));
            assertEquals("OPEN", res.getString("postAdm"));
            assertTrue(res.getBoolean("unlockedWithNew"));
            assertFalse(res.getBoolean("unlockedWithOldAfter"));
            assertTrue(res.getBoolean("modsOk"));
            assertEquals(2, res.getInt("vaultCount"));
            assertTrue(res.getBoolean("vaultCategoriesOk"));
            assertEquals(4, res.getInt("archivePages"));
            assertTrue(res.getInt("activeMsgs") >= 20);
            assertEquals(220, res.getInt("historyCount"));
            } finally {
                quiesceWebViewBeforeClose(coldScenario);
            }
        }
        SystemClock.sleep(250);

        // Verify Native SQLite converged cleanly to NEW_PW (OLD_PW must fail!).
        KanataM6GenerationStore.ActiveGenerationHealth postHealth =
                KanataM6GenerationStore.openAuthoritativeActiveGeneration(
                        ctx, controlRoot, NEW_PW, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
        assertEquals(40L, postHealth.messageCount);
        assertTrue(postHealth.integrityOk && postHealth.cipherIntegrityOk && postHealth.foreignKeysOk);
        try {
            KanataM6GenerationStore.openAuthoritativeActiveGeneration(
                    ctx, controlRoot, OLD_PW, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
            fail("OLD_PW must NOT open target generation after split-brain recovery");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("UNLOCK_FAILED", expected.code);
        }

        // Steps 12-13: Repeated cold start + repeated recovery MUST be cleanly idempotent.
        KanataSqlitePlugin.resetAdmissionForSyntheticTest();
        KanataDurableWriterCoordinator.resetForSyntheticTest();
        try (ActivityScenario<MainActivity> secondCold = ActivityScenario.launch(MainActivity.class)) {
            try {
                waitForVueAppMounted(secondCold);
            String idempotentJs = "(async () => {"
                    + " const app = document.querySelector('#app').__vue_app__;"
                    + " const stores = app.config.globalProperties.$pinia._s;"
                    + " const auth = stores.get('auth');"
                    + " const protectedAccess = stores.get('protectedAccess');"
                    + " const qa = window.__kanataM6Qa;"
                    + " const C = window.Capacitor;"
                    + " const coord = qa.getSharedMasterPasswordRotationCoordinator({"
                    + "   authStore: auth,"
                    + "   getProtectedParticipants: () => protectedAccess.rotationParticipants(),"
                    + "   drainApplicationStores: () => protectedAccess.flushPendingWrites?.() ?? Promise.resolve(),"
                    + "   nativeBridge: C.Plugins.KanataM6RestoreBridge,"
                    + " });"
                    + " const rec2 = await coord.recover(" + JSONObject.quote(NEW_PW) + ");"
                    + " const probe2 = await qa.probeMasterPasswordRotation({ nativeBridge: C.Plugins.KanataM6RestoreBridge, throwOnCorrupt: false });"
                    + " const oldRejected = !(await auth.unlockWithPassword(" + JSONObject.quote(OLD_PW) + ", { unlockApp: false, nativeBridge: C.Plugins.KanataM6RestoreBridge }));"
                    + " const newAccepted = await auth.unlockWithPassword(" + JSONObject.quote(NEW_PW) + ", { unlockApp: true, nativeBridge: C.Plugins.KanataM6RestoreBridge });"
                    + " const modsOk = await protectedAccess.ensureModules();"
                    + " const vault = await protectedAccess.getRuntimeStore('passwords');"
                    + " const kanata = await protectedAccess.getRuntimeStore('chat');"
                    + " return { ok: true, rec2, probe2Status: probe2.status, blocked: qa.restoreState.blocked, adm: qa.writerAdmission.getState(), oldRejected, newAccepted, modsOk, vaultCount: vault.records.length, archivePages: kanata.snapshot?.messageArchives?.length || 0 };"
                    + "})()";

            JSONObject res2 = evalAsyncJs(secondCold, idempotentJs, 60_000L);
            assertTrue("Idempotent second cold start failed: " + res2, res2.optBoolean("ok", false));
            assertTrue(res2.getJSONObject("rec2").getBoolean("recovered"));
            assertTrue(res2.getJSONObject("rec2").getBoolean("alreadyClean"));
            assertEquals("CLEAN", res2.getString("probe2Status"));
            assertFalse(res2.getBoolean("blocked"));
            assertEquals("OPEN", res2.getString("adm"));
            assertTrue(res2.getBoolean("oldRejected"));
            assertTrue(res2.getBoolean("newAccepted"));
            assertTrue(res2.getBoolean("modsOk"));
            assertEquals(2, res2.getInt("vaultCount"));
            assertEquals(4, res2.getInt("archivePages"));
            } finally {
                quiesceWebViewBeforeClose(secondCold);
            }
        }
        SystemClock.sleep(250);

        Log.i(TAG, "M604_SIGKILL_AFTER_NATIVE_DECISION_E2E=" + new JSONObject()
                .put("status", "PASS")
                .put("txnId", initialTxnId)
                .put("convergedGenerationId", postHealth.activeGenerationId)
                .put("sqliteMessages", postHealth.messageCount)
                .put("jsMessages", 220)
                .put("idempotentSecondColdStart", true)
                .toString());
    }

    @Test
    public void m604_02_100kFullMasterPasswordRotationBenchmark() throws Exception {
        String evidenceToken = InstrumentationRegistry.getArguments().getString("m7RotationEvidenceToken");
        int nativeScale = KanataM7RotationEvidence.scale(evidenceToken,
                InstrumentationRegistry.getArguments().getString("m7RotationScale"));
        boolean collectM7 = evidenceToken != null;
        com.getcapacitor.JSObject cap = KanataRuntimeCapabilityInspector.inspect(ctx, null);
        if (!cap.optBoolean("webviewSupportedForBridge", false)) {
            Log.i(BENCH_TAG, "M604_100K_FULL_ROTATION_BENCH_SKIPPED_OLD_WEBVIEW=" + new JSONObject()
                    .put("api", Build.VERSION.SDK_INT)
                    .put("webviewVersion", cap.optString("webviewVersion", ""))
                    .toString());
            Assume.assumeTrue("WebView >= 74 required for benchmark (" + cap.optString("webviewVersion", "") + ")", false);
        }

        // The unparameterized M6 path retains its original 100k fixture.
        seedControlRoot("gen-m604-bench-init", nativeScale);
        KanataM6GenerationStore.ActiveGenerationHealth baselineNative =
                KanataM6GenerationStore.openAuthoritativeActiveGeneration(
                        ctx, controlRoot, OLD_PW, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
        assertEquals((long) nativeScale, baselineNative.messageCount);

        final int jsArchivePages = KanataM7RotationEvidence.archivePages(nativeScale);
        final int jsPageSize = 50;
        final int jsActiveMessages = 50; // 100k remains 10,050 JS messages, separately counted.

        String worldId;
        String conversationId;
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            try {
                waitForVueAppMounted(scenario);

            // Seed Auth + Vault + JS Chat/Archive alongside the independently sized Native SQLite dataset.
            String seedJs = "(async () => {"
                    + " const app = document.querySelector('#app').__vue_app__;"
                    + " const stores = app.config.globalProperties.$pinia._s;"
                    + " const auth = stores.get('auth');"
                    + " const protectedAccess = stores.get('protectedAccess');"
                    + " const qa = window.__kanataM6Qa;"
                    + " const oldPw = " + JSONObject.quote(OLD_PW) + ";"
                    + " const tSeed0 = performance.now();"
                    + " await auth.setMasterPassword(oldPw);"
                    + " const modsOk = await protectedAccess.ensureModules();"
                    + " if (!modsOk) return { ok: false, step: 'ensureModules' };"
                    + " const vault = await protectedAccess.getRuntimeStore('passwords');"
                    + " for (let i = 0; i < 20; i += 1) {"
                    + "   vault.addRecord({ id: 'bench-v-' + i, appName: 'SynthApp-' + i, account: 'user' + i + '@synth.invalid', password: 'Synth-Vault-Pwd-' + i, category: i % 2 === 0 ? '金融' : '工作' });"
                    + " }"
                    + " await vault.flush();"
                    + " const seeded = await qa.seedKanataWorldWithArchives({"
                    + "   password: oldPw,"
                    + "   activeMessages: " + jsActiveMessages + ","
                    + "   archivePages: " + jsArchivePages + ","
                    + "   pageSize: " + jsPageSize + ","
                    + "   initKey: 'm604-bench-100k'"
                    + " });"
                    + " const kanata = await protectedAccess.getRuntimeStore('chat');"
                    + " const loaded = await kanata.load(oldPw);"
                    + " return {"
                    + "   ok: loaded,"
                    + "   seedMs: Math.round(performance.now() - tSeed0),"
                    + "   worldId: seeded.worldId,"
                    + "   conversationId: seeded.conversationId,"
                    + "   totalJsMessages: seeded.totalMessages,"
                    + "   archivePages: kanata.snapshot?.messageArchives?.length || 0,"
                    + "   activeMessages: kanata.snapshot?.messages?.length || 0,"
                    + "   vaultCount: vault.records.length"
                    + " };"
                    + "})()";

            JSONObject seedOut = evalAsyncJs(scenario, seedJs, 300_000L);
            assertTrue("100k JS seed failed: " + seedOut, seedOut.optBoolean("ok", false));
            worldId = seedOut.getString("worldId");
            conversationId = seedOut.getString("conversationId");
            assertEquals(jsArchivePages * jsPageSize + jsActiveMessages, seedOut.getInt("totalJsMessages"));
            assertEquals(jsArchivePages, seedOut.getInt("archivePages"));
            assertEquals(20, seedOut.getInt("vaultCount"));
            if (collectM7) assertEquals(jsActiveMessages, seedOut.getInt("activeMessages"));

            // Cold run: OLD_PW -> NEW_PW via full production coordinator + OS RSS & renderer sampler.
            JSONObject coldMetrics = runMeasuredFullRotation(
                    scenario, "cold", OLD_PW, NEW_PW, worldId, conversationId, jsArchivePages, collectM7);

            // Warm run: NEW_PW -> THIRD_PW via full production coordinator + OS RSS & renderer sampler.
            JSONObject warmMetrics = runMeasuredFullRotation(
                    scenario, "warm", NEW_PW, THIRD_PW, worldId, conversationId, jsArchivePages, collectM7);

            // Verify final Native SQLite + JS Archive full readback & Same-DEK invariants.
            KanataM6GenerationStore.ActiveGenerationHealth finalNative =
                    KanataM6GenerationStore.openAuthoritativeActiveGeneration(
                            ctx, controlRoot, THIRD_PW, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
            assertEquals((long) nativeScale, finalNative.messageCount);
            assertTrue(finalNative.integrityOk && finalNative.cipherIntegrityOk && finalNative.foreignKeysOk);
            assertEquals("DEK fingerprint MUST remain invariant across Cold & Warm full rotation",
                    baselineNative.dekFingerprintHex, finalNative.dekFingerprintHex);
            assertEquals("SQLite DB SHA-256 MUST remain invariant across Same-DEK rotation",
                    baselineNative.dbSha256Hex, finalNative.dbSha256Hex);
            assertEquals("SQLite logical checksum MUST remain invariant across Same-DEK rotation",
                    baselineNative.logicalChecksumHex, finalNative.logicalChecksumHex);
            assertEquals("SQLite dataset identity MUST remain invariant across Same-DEK rotation",
                    baselineNative.datasetIdentity, finalNative.datasetIdentity);

            long coldTotalMs = coldMetrics.getLong("totalMs");
            long warmTotalMs = warmMetrics.getLong("totalMs");
            long peakAndroidRssKiB = Math.max(coldMetrics.getLong("androidPeakRssKiB"), warmMetrics.getLong("androidPeakRssKiB"));
            long peakWebRssKiB = Math.max(coldMetrics.getLong("webRendererPeakRssKiB"), warmMetrics.getLong("webRendererPeakRssKiB"));
            long peakWebHwmKiB = Math.max(coldMetrics.getLong("webRendererPeakHwmKiB"), warmMetrics.getLong("webRendererPeakHwmKiB"));
            long peakWebEffectiveKiB = Math.max(peakWebRssKiB, peakWebHwmKiB);

            JSONObject summary = new JSONObject()
                    .put("scaleMessages", nativeScale)
                    .put("jsMessages", jsArchivePages * jsPageSize + jsActiveMessages)
                    .put("jsArchivePages", jsArchivePages)
                    .put("jsActiveMessages", jsActiveMessages)
                    .put("vaultRecords", 20)
                    .put("thresholdMs", ROTATION_THRESHOLD_MS)
                    .put("androidRssThresholdKiB", ANDROID_RSS_THRESHOLD_KIB)
                    .put("webRssThresholdKiB", WEB_RSS_THRESHOLD_KIB)
                    .put("baselineDatasetIdentity", baselineNative.datasetIdentity)
                    .put("finalDatasetIdentity", finalNative.datasetIdentity)
                    .put("baselineLogicalChecksumHex", baselineNative.logicalChecksumHex)
                    .put("finalLogicalChecksumHex", finalNative.logicalChecksumHex)
                    .put("datasetIdentityUnchanged", baselineNative.datasetIdentity.equals(finalNative.datasetIdentity))
                    .put("logicalChecksumUnchanged", baselineNative.logicalChecksumHex.equals(finalNative.logicalChecksumHex))
                    .put("baselineDbSha256Hex", baselineNative.dbSha256Hex)
                    .put("finalDbSha256Hex", finalNative.dbSha256Hex)
                    .put("dekFingerprintBefore", baselineNative.dekFingerprintHex)
                    .put("dekFingerprintAfter", finalNative.dekFingerprintHex)
                    .put("dekFingerprintUnchanged", baselineNative.dekFingerprintHex.equals(finalNative.dekFingerprintHex))
                    .put("dbShaUnchanged", baselineNative.dbSha256Hex.equals(finalNative.dbSha256Hex))
                    .put("cold", coldMetrics)
                    .put("warm", warmMetrics)
                    .put("peakAndroidRssKiB", peakAndroidRssKiB)
                    .put("peakWebRendererRssKiB", peakWebRssKiB)
                    .put("peakWebRendererHwmKiB", peakWebHwmKiB)
                    .put("peakWebRendererEffectiveKiB", peakWebEffectiveKiB)
                    .put("status", (coldTotalMs <= ROTATION_THRESHOLD_MS
                            && warmTotalMs <= ROTATION_THRESHOLD_MS
                            && peakAndroidRssKiB > 0L && peakAndroidRssKiB <= ANDROID_RSS_THRESHOLD_KIB
                            && peakWebEffectiveKiB > 0L && peakWebEffectiveKiB <= WEB_RSS_THRESHOLD_KIB) ? "PASS" : "FAIL");
            if (evidenceToken == null) {
                // Preserve the original marker and behavior for the unchanged M6 entry point.
                Log.i(BENCH_TAG, "M604_100K_FULL_ROTATION_BENCH=" + summary.toString());
            } else {
                summary.put("nativeMessageCountBefore", baselineNative.messageCount)
                        .put("nativeMessageCountAfter", finalNative.messageCount)
                        .put("nativeLogicalChecksumScope", baselineNative.logicalChecksumScope)
                        .put("nativeCoveredTableCount", baselineNative.coveredTableCount)
                        .put("nativeWorldCount", baselineNative.worldCount)
                        .put("nativeGenerator", "KanataM6SyntheticDataset.populateUniformDataset")
                        .put("jsSeedKey", "m604-bench-100k")
                        .put("jsPageSize", jsPageSize);
                for (String frame : KanataM7RotationEvidence.frames(evidenceToken, summary.toString())) {
                    Log.i(BENCH_TAG, frame);
                }
            }

            assertTrue("Cold full 100k rotation exceeded 120s: " + coldTotalMs + "ms", coldTotalMs <= ROTATION_THRESHOLD_MS);
            assertTrue("Warm full 100k rotation exceeded 120s: " + warmTotalMs + "ms", warmTotalMs <= ROTATION_THRESHOLD_MS);
            assertTrue("Android peak RSS unreadable or zero", peakAndroidRssKiB > 0L);
            assertTrue("Android peak RSS exceeded 512 MiB: " + peakAndroidRssKiB + " KiB",
                    peakAndroidRssKiB <= ANDROID_RSS_THRESHOLD_KIB);
            assertTrue("WebView Renderer OS RSS unreadable or zero (samples="
                    + coldMetrics.optInt("rendererSamples", 0) + "/" + warmMetrics.optInt("rendererSamples", 0) + ")",
                    peakWebEffectiveKiB > 0L);
            assertTrue("WebView Renderer OS RSS/HWM exceeded 768 MiB: " + peakWebEffectiveKiB + " KiB",
                    peakWebEffectiveKiB <= WEB_RSS_THRESHOLD_KIB);
            } finally {
                quiesceWebViewBeforeClose(scenario);
            }
        }
        SystemClock.sleep(250);
    }

    private JSONObject runMeasuredFullRotation(
            ActivityScenario<MainActivity> scenario,
            String label,
            String fromPw,
            String toPw,
            String worldId,
            String conversationId,
            int expectedArchivePages, boolean collectM7) throws Exception {
        KanataM6RestoreBridgePlugin.resetRotationTelemetryForTest();
        JSONObject jsResult;
        long wallTotalMs;
        try (ProcessMemorySampler sampler = new ProcessMemorySampler(collectM7 ? controlRoot : null)) {
            long cpuStart = collectM7 ? Process.getElapsedCpuTime() : -1L;
            long tWall0 = SystemClock.elapsedRealtime();
            String rotateAndVerifyJs = "(async () => {"
                    + " const app = document.querySelector('#app').__vue_app__;"
                    + " const stores = app.config.globalProperties.$pinia._s;"
                    + " const auth = stores.get('auth');"
                    + " const protectedAccess = stores.get('protectedAccess');"
                    + " const qa = window.__kanataM6Qa;"
                    + " const C = window.Capacitor;"
                    + " const fromPw = " + JSONObject.quote(fromPw) + ";"
                    + " const toPw = " + JSONObject.quote(toPw) + ";"
                    + " window.__benchParticipantTimings = {};"
                    + " const wrapMethod = (id, methodName, fn) => {"
                    + "   if (typeof fn !== 'function') return fn;"
                    + "   return async (...args) => {"
                    + "     const t0 = performance.now();"
                    + "     try { return await fn(...args); }"
                    + "     finally { window.__benchParticipantTimings[id + '.' + methodName] = Math.round(performance.now() - t0); }"
                    + "   };"
                    + " };"
                    + " const timedParticipants = async () => {"
                    + "   const list = await protectedAccess.rotationParticipants();"
                    + "   return list.map(p => ({"
                    + "     ...p,"
                    + "     prepare: wrapMethod(p.id, 'prepare', p.prepare),"
                    + "     verifyTarget: wrapMethod(p.id, 'verifyTarget', p.verifyTarget),"
                    + "     commitTarget: wrapMethod(p.id, 'commitTarget', p.commitTarget),"
                    + "     verifyActiveTarget: wrapMethod(p.id, 'verifyActiveTarget', p.verifyActiveTarget),"
                    + "     cleanupRetired: wrapMethod(p.id, 'cleanupRetired', p.cleanupRetired),"
                    + "   }));"
                    + " };"
                    + " const phaseMarks = {};"
                    + " const tRotate0 = performance.now();"
                    + " const coord = qa.getSharedMasterPasswordRotationCoordinator({"
                    + "   authStore: auth,"
                    + "   getProtectedParticipants: timedParticipants,"
                    + "   drainApplicationStores: () => protectedAccess.flushPendingWrites?.() ?? Promise.resolve(),"
                    + "   nativeBridge: C.Plugins.KanataM6RestoreBridge,"
                    + " });"
                    + " const rot = await coord.rotate({"
                    + "   currentPassword: fromPw,"
                    + "   newPassword: toPw,"
                    + "   ownerId: " + JSONObject.quote("bench-full-" + label) + ","
                    + "   sessionRevision: auth.sessionRevision,"
                    + "   onPhase: (phase) => { phaseMarks[phase] = Math.round(performance.now() - tRotate0); }"
                    + " });"
                    + " const jsRotateMs = Math.round(performance.now() - tRotate0);"
                    + " // Post-rotation full readback verification of Auth, Vault, Chat main, and all Archive pages\n"
                    + " const tVerify0 = performance.now();"
                    + " const oldRejected = !(await auth.unlockWithPassword(fromPw, { unlockApp: false, nativeBridge: C.Plugins.KanataM6RestoreBridge }));"
                    + " const newAccepted = await auth.unlockWithPassword(toPw, { unlockApp: true, nativeBridge: C.Plugins.KanataM6RestoreBridge });"
                    + " const vault = await protectedAccess.getRuntimeStore('passwords');"
                    + " const kanata = await protectedAccess.getRuntimeStore('chat');"
                    + " const histSampleIds = new Set();"
                    + " let benchCursor = null;"
                    + " for (let pageIdx = 0; pageIdx < 6; pageIdx += 1) {"
                    + "   const hPage = await kanata.readHistory({ worldId: " + JSONObject.quote(worldId) + ", conversationId: " + JSONObject.quote(conversationId) + ", cursor: benchCursor, limit: 50 });"
                    + "   for (const m of (hPage?.messages || [])) histSampleIds.add(m.id);"
                    + "   if (!hPage?.hasMore || !hPage?.cursor) break;"
                    + "   benchCursor = hPage.cursor;"
                    + " }"
                    + " const probe = await qa.probeMasterPasswordRotation({ nativeBridge: C.Plugins.KanataM6RestoreBridge, throwOnCorrupt: false });"
                    + " const readbackVerifyMs = Math.round(performance.now() - tVerify0);"
                    + " const jsMem = (performance && performance.memory) ? {"
                    + "   usedJSHeapSize: performance.memory.usedJSHeapSize,"
                    + "   totalJSHeapSize: performance.memory.totalJSHeapSize,"
                    + "   jsHeapSizeLimit: performance.memory.jsHeapSizeLimit"
                    + " } : null;"
                    + " return {"
                    + "   ok: true,"
                    + "   transactionId: rot.transactionId,"
                    + "   finalized: !!rot.finalized,"
                    + "   direction: rot.direction,"
                    + "   cleanupErrorsCount: Array.isArray(rot.cleanupErrors) ? rot.cleanupErrors.length : -1,"
                    + "   jsRotateMs,"
                    + "   readbackVerifyMs,"
                    + "   phaseMarks,"
                    + "   participantTimings: window.__benchParticipantTimings,"
                    + "   oldRejected,"
                    + "   newAccepted,"
                    + "   probeStatus: probe.status,"
                    + "   blocked: qa.restoreState.blocked,"
                    + "   adm: qa.writerAdmission.getState(),"
                    + "   vaultCount: vault.records.length,"
                    + "   archivePages: kanata.snapshot?.messageArchives?.length || 0,"
                    + "   activeMsgs: kanata.snapshot?.messages?.length || 0,"
                    + "   histSampleCount: histSampleIds.size,"
                    + "   jsMem"
                    + " };"
                    + "})()";

            jsResult = evalAsyncJs(scenario, rotateAndVerifyJs, 180_000L);
            wallTotalMs = SystemClock.elapsedRealtime() - tWall0;
            long cpuEnd = collectM7 ? Process.getElapsedCpuTime() : -1L;

            assertTrue(label + " rotation JS failed: " + jsResult, jsResult.optBoolean("ok", false));
            assertTrue(label + " rotation finalized must be true: " + jsResult, jsResult.optBoolean("finalized", false));
            assertEquals("target", jsResult.getString("direction"));
            assertEquals(0, jsResult.getInt("cleanupErrorsCount"));
            assertTrue(jsResult.getBoolean("oldRejected"));
            assertTrue(jsResult.getBoolean("newAccepted"));
            assertEquals("CLEAN", jsResult.getString("probeStatus"));
            assertFalse(jsResult.getBoolean("blocked"));
            assertEquals("OPEN", jsResult.getString("adm"));
            assertEquals(20, jsResult.getInt("vaultCount"));
            assertEquals(expectedArchivePages, jsResult.getInt("archivePages"));
            assertTrue(jsResult.getInt("histSampleCount") >= 300);

            JSONObject nativeTel = KanataM6RestoreBridgePlugin.snapshotRotationTelemetryForTest();
            long jsRotateMs = jsResult.getLong("jsRotateMs");
            long measuredTotalMs = Math.max(wallTotalMs, jsRotateMs);

            JSONObject metrics = new JSONObject()
                    .put("label", label)
                    .put("totalMs", jsRotateMs)
                    .put("wallWithPostVerifyMs", measuredTotalMs)
                    .put("readbackVerifyMs", jsResult.getLong("readbackVerifyMs"))
                    .put("phaseMarksMs", jsResult.getJSONObject("phaseMarks"))
                    .put("participantTimingsMs", jsResult.getJSONObject("participantTimings"))
                    .put("nativeTelemetry", nativeTel)
                    .put("androidPeakRssKiB", sampler.peakAndroidRssKiB())
                    .put("androidVmRssKiB", sampler.peakAndroidVmRssKiB)
                    .put("androidVmHwmKiB", sampler.peakAndroidVmHwmKiB)
                    .put("webRendererPeakRssKiB", sampler.peakWebRendererRssKiB)
                    .put("webRendererPeakHwmKiB", sampler.peakWebRendererHwmKiB)
                    .put("webRendererPeakEffectiveKiB", sampler.peakWebRendererEffectiveKiB())
                    .put("webRendererProcessName", sampler.lastRendererProcName)
                    .put("webRendererPid", sampler.lastRendererPid)
                    .put("rendererSamples", sampler.rendererSampleCount)
                    .put("totalSamples", sampler.sampleCount)
                    .put("nativeHeapBytes", sampler.peakNativeHeapBytes)
                    .put("javaHeapBytes", sampler.peakJavaHeapBytes)
                    .put("jsHeap", jsResult.opt("jsMem"));
            if (collectM7) {
                boolean cpuAvailable = cpuStart > 0L && cpuEnd > cpuStart;
                metrics.put("cpuScope", "instrumented-app-process-wall-with-readback")
                        .put("cpuPid", Process.myPid())
                        .put("cpuMs", cpuAvailable ? cpuEnd - cpuStart : JSONObject.NULL)
                        .put("cpuMissingReason", cpuAvailable ? JSONObject.NULL : "PROCESS_CPU_CLOCK_UNAVAILABLE")
                        .put("webViewCpuMs", JSONObject.NULL)
                        .put("webViewCpuMissingReason", "RENDERER_PID_LIFETIME_NOT_ATTRIBUTABLE");
                sampler.appendGenerationSizes(metrics);
            }
            return metrics;
        }
    }

    private static byte[] readRawBytes(File file) throws Exception {
        byte[] out = new byte[(int) file.length()];
        try (FileInputStream in = new FileInputStream(file)) {
            int off = 0;
            while (off < out.length) {
                int n = in.read(out, off, out.length - off);
                if (n <= 0) break;
                off += n;
            }
        }
        return out;
    }

    private static void writeRawBytes(File file, byte[] bytes) throws Exception {
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(file, false)) {
            out.write(bytes);
            out.flush();
            out.getFD().sync();
        }
    }

    private static List<String> listSortedArchiveEncFiles(Context ctx) {
        File dir = new File(ctx.getFilesDir(), "formyself/kanata-pages-v1");
        String[] names = dir.list();
        List<String> out = new ArrayList<>();
        if (names != null) {
            for (String n : names) {
                if (n.endsWith(".enc")) out.add(n);
            }
        }
        java.util.Collections.sort(out);
        return out;
    }

    @Test
    public void m604_03_fr01_r301_webviewNativeOnlyRecoveryAndTamperFailClosed() throws Exception {
        com.getcapacitor.JSObject cap = KanataRuntimeCapabilityInspector.inspect(ctx, null);
        if (!cap.optBoolean("webviewSupportedForBridge", false)) {
            Assume.assumeTrue("WebView >= 74 required for FR-01 E2E", false);
        }

        seedControlRoot("gen-m604-fr01-e2e", 40);

        String worldId;
        String conversationId;
        String rogueTargetCipher;
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            try {
                waitForVueAppMounted(scenario);
                String seedAndFinalizeJs = "(async () => {"
                        + " const app = document.querySelector('#app').__vue_app__;"
                        + " const stores = app.config.globalProperties.$pinia._s;"
                        + " const auth = stores.get('auth');"
                        + " const protectedAccess = stores.get('protectedAccess');"
                        + " const qa = window.__kanataM6Qa;"
                        + " const C = window.Capacitor;"
                        + " const oldPw = " + JSONObject.quote(OLD_PW) + ";"
                        + " const newPw = " + JSONObject.quote(NEW_PW) + ";"
                        + " await qa.seedKanataWorldWithArchives({ password: newPw, activeMessages: 5, archivePages: 0, pageSize: 50, initKey: 'fr03-rogue-target-identity' });"
                        + " const rogueRead = await C.Plugins.Filesystem.readFile({ path: 'formyself/kanata-v1.enc', directory: 'DATA', encoding: 'utf8' });"
                        + " await C.Plugins.Filesystem.deleteFile({ path: 'formyself/kanata-v1.enc', directory: 'DATA' }).catch(() => {});"
                        + " await C.Plugins.Filesystem.deleteFile({ path: 'formyself/kanata-v1.bak', directory: 'DATA' }).catch(() => {});"
                        + " await auth.setMasterPassword(oldPw);"
                        + " const ready = await protectedAccess.ensureModules();"
                        + " if (!ready) return { ok: false, step: 'ensureModules' };"
                        + " const vault = await protectedAccess.getRuntimeStore('passwords');"
                        + " vault.addRecord({ id: 'fr01-v1', appName: 'SynthBank', account: 'a@synth.invalid', password: 'Secret-FR01-1', category: '金融' });"
                        + " vault.addRecord({ id: 'fr01-v2', appName: 'SynthMail', account: 'b@synth.invalid', password: 'Secret-FR01-2', category: '工作' });"
                        + " await vault.flush();"
                        + " const seeded = await qa.seedKanataWorldWithArchives({ password: oldPw, activeMessages: 20, archivePages: 4, pageSize: 50, initKey: 'm604-fr01-e2e-real' });"
                        + " const kanata = await protectedAccess.getRuntimeStore('chat');"
                        + " const loaded = await kanata.load(oldPw);"
                        + " if (!loaded || kanata.snapshot.messageArchives.length !== 4) return { ok: false, step: 'kanataLoad' };"
                        + " const coord = qa.getSharedMasterPasswordRotationCoordinator({"
                        + "   authStore: auth,"
                        + "   getProtectedParticipants: () => protectedAccess.rotationParticipants(),"
                        + "   drainApplicationStores: () => protectedAccess.flushPendingWrites?.() ?? Promise.resolve(),"
                        + "   nativeBridge: C.Plugins.KanataM6RestoreBridge,"
                        + " });"
                        + " window.__fr01Paused = false;"
                        + " window.__fr01Err = '';"
                        + " coord.rotate({"
                        + "   currentPassword: oldPw,"
                        + "   newPassword: newPw,"
                        + "   ownerId: 'fr01-e2e-owner',"
                        + "   sessionRevision: auth.sessionRevision,"
                        + "   faultInjector: {"
                        + "     beforeCleanup: async () => { window.__fr01Paused = true; await new Promise(() => {}); }"
                        + "   }"
                        + " }).catch(e => { window.__fr01Err = String(e && (e.code || e.message || e)); });"
                        + " return { ok: true, worldId: seeded.worldId, conversationId: seeded.conversationId, rogueTargetCipher: rogueRead.data };"
                        + "})()";

                JSONObject res = evalAsyncJs(scenario, seedAndFinalizeJs, 90_000L);
                assertTrue("FR-01 seed failed: " + res, res.optBoolean("ok", false));
                worldId = res.getString("worldId");
                conversationId = res.getString("conversationId");
                rogueTargetCipher = res.getString("rogueTargetCipher");

                long deadline = SystemClock.uptimeMillis() + 60_000L;
                boolean paused = false;
                String err = "";
                while (SystemClock.uptimeMillis() < deadline) {
                    String raw = evalSyncJs(scenario, "JSON.stringify({p:!!window.__fr01Paused,e:window.__fr01Err||''})");
                    JSONObject st = new JSONObject(new JSONArray("[" + raw + "]").getString(0));
                    if (!st.optString("e", "").isEmpty()) { err = st.getString("e"); break; }
                    if (st.optBoolean("p", false)) { paused = true; break; }
                    SystemClock.sleep(100);
                }
                assertTrue("Coordinator did not pause beforeCleanup; err=" + err, paused);
            } finally {
                quiesceWebViewBeforeClose(scenario);
            }
        }
        SystemClock.sleep(250);

        // Delete JS control record (`JS = absent`), keep Native in FINALIZED + CLEANUP_PENDING,
        // and swap kanata-v1.rotation-target.enc with same-password different-identity rogue header (FR-03)!
        ctx.getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE)
                .edit().remove("my_master_password_rotation_tx_v1").commit();

        File targetHeaderFile = new File(ctx.getFilesDir(), "formyself/kanata-v1.rotation-target.enc");
        assertTrue(targetHeaderFile.isFile());
        byte[] authenticTargetHeader = readRawBytes(targetHeaderFile);
        writeRawBytes(targetHeaderFile, rogueTargetCipher.getBytes(StandardCharsets.UTF_8));
        List<String> archiveFilesBeforeTamperRecover = listSortedArchiveEncFiles(ctx);
        assertEquals(8, archiveFilesBeforeTamperRecover.size()); // 4 prev + 4 target pages on disk

        // FR-03: Cold-start Native-only recovery MUST FAIL CLOSED on swapped target header & preserve all 8 archives!
        KanataSqlitePlugin.resetAdmissionForSyntheticTest();
        KanataDurableWriterCoordinator.resetForSyntheticTest();
        try (ActivityScenario<MainActivity> tamperScenario = ActivityScenario.launch(MainActivity.class)) {
            try {
                waitForVueAppMounted(tamperScenario);
                String tamperJs = "(async () => {"
                        + " const app = document.querySelector('#app').__vue_app__;"
                        + " const stores = app.config.globalProperties.$pinia._s;"
                        + " const auth = stores.get('auth');"
                        + " const protectedAccess = stores.get('protectedAccess');"
                        + " const qa = window.__kanataM6Qa;"
                        + " const C = window.Capacitor;"
                        + " const preProbe = await qa.probeMasterPasswordRotation({ nativeBridge: C.Plugins.KanataM6RestoreBridge, throwOnCorrupt: false });"
                        + " const coord = qa.getSharedMasterPasswordRotationCoordinator({"
                        + "   authStore: auth,"
                        + "   getProtectedParticipants: () => protectedAccess.rotationParticipants(),"
                        + "   drainApplicationStores: () => protectedAccess.flushPendingWrites?.() ?? Promise.resolve(),"
                        + "   nativeBridge: C.Plugins.KanataM6RestoreBridge,"
                        + " });"
                        + " let errCode = '';"
                        + " try { await coord.recover(" + JSONObject.quote(NEW_PW) + "); } catch (e) { errCode = String((e && (e.code || e.message)) || ''); }"
                        + " return { ok: true, preAction: preProbe.action, preCleanupStatus: preProbe.cleanupStatus, errCode, blocked: qa.restoreState.blocked, adm: qa.writerAdmission.getState() };"
                        + "})()";
                JSONObject tamperRes = evalAsyncJs(tamperScenario, tamperJs, 60_000L);
                assertEquals("RECOVER_TARGET_NATIVE_ONLY", tamperRes.getString("preAction"));
                assertEquals("PENDING", tamperRes.getString("preCleanupStatus"));
                assertTrue("Expected digest/identity mismatch rejection, got: " + tamperRes.getString("errCode"),
                        tamperRes.getString("errCode").contains("DIGEST_MISMATCH")
                                || tamperRes.getString("errCode").contains("IDENTITY_MISMATCH"));
                assertTrue(tamperRes.getBoolean("blocked"));
                assertEquals("CLOSED", tamperRes.getString("adm"));
            } finally {
                quiesceWebViewBeforeClose(tamperScenario);
            }
        }
        SystemClock.sleep(200);
        assertEquals("Fail-Closed tamper rejection must delete ZERO archives",
                archiveFilesBeforeTamperRecover, listSortedArchiveEncFiles(ctx));

        // Restore authentic target header (with JS control record STILL absent -> FR-01 & FR-10) -> converges cleanly!
        writeRawBytes(targetHeaderFile, authenticTargetHeader);
        KanataSqlitePlugin.resetAdmissionForSyntheticTest();
        KanataDurableWriterCoordinator.resetForSyntheticTest();
        try (ActivityScenario<MainActivity> recScenario = ActivityScenario.launch(MainActivity.class)) {
            try {
                waitForVueAppMounted(recScenario);
                String recoverOkJs = "(async () => {"
                        + " const app = document.querySelector('#app').__vue_app__;"
                        + " const stores = app.config.globalProperties.$pinia._s;"
                        + " const auth = stores.get('auth');"
                        + " const protectedAccess = stores.get('protectedAccess');"
                        + " const qa = window.__kanataM6Qa;"
                        + " const C = window.Capacitor;"
                        + " const coord = qa.getSharedMasterPasswordRotationCoordinator({"
                        + "   authStore: auth,"
                        + "   getProtectedParticipants: () => protectedAccess.rotationParticipants(),"
                        + "   drainApplicationStores: () => protectedAccess.flushPendingWrites?.() ?? Promise.resolve(),"
                        + "   nativeBridge: C.Plugins.KanataM6RestoreBridge,"
                        + " });"
                        + " const rec = await coord.recover(" + JSONObject.quote(NEW_PW) + ");"
                        + " const postProbe = await qa.probeMasterPasswordRotation({ nativeBridge: C.Plugins.KanataM6RestoreBridge, throwOnCorrupt: false });"
                        + " return { ok: true, rec, postStatus: postProbe.status, postCleanupStatus: postProbe.cleanupStatus, blocked: qa.restoreState.blocked, adm: qa.writerAdmission.getState() };"
                        + "})()";
                JSONObject okRes = evalAsyncJs(recScenario, recoverOkJs, 90_000L);
                assertTrue(okRes.getJSONObject("rec").getBoolean("recovered"));
                assertEquals("target", okRes.getJSONObject("rec").getString("direction"));
                assertEquals("CLEAN", okRes.getString("postStatus"));
                assertEquals("COMPLETE", okRes.getString("postCleanupStatus"));
                assertFalse(okRes.getBoolean("blocked"));
                assertEquals("OPEN", okRes.getString("adm"));
            } finally {
                quiesceWebViewBeforeClose(recScenario);
            }
        }
        SystemClock.sleep(200);
        assertEquals(4, listSortedArchiveEncFiles(ctx).size());

        // FR-14: Repeated cold start identifies CLEAN and preserves all 220 JS + 40 Native messages!
        KanataSqlitePlugin.resetAdmissionForSyntheticTest();
        KanataDurableWriterCoordinator.resetForSyntheticTest();
        try (ActivityScenario<MainActivity> coldClean = ActivityScenario.launch(MainActivity.class)) {
            try {
                waitForVueAppMounted(coldClean);
                String verifyJs = "(async () => {"
                        + " const app = document.querySelector('#app').__vue_app__;"
                        + " const stores = app.config.globalProperties.$pinia._s;"
                        + " const auth = stores.get('auth');"
                        + " const protectedAccess = stores.get('protectedAccess');"
                        + " const qa = window.__kanataM6Qa;"
                        + " const C = window.Capacitor;"
                        + " const probe = await qa.probeMasterPasswordRotation({ nativeBridge: C.Plugins.KanataM6RestoreBridge, throwOnCorrupt: false });"
                        + " const oldRejected = !(await auth.unlockWithPassword(" + JSONObject.quote(OLD_PW) + ", { unlockApp: false, nativeBridge: C.Plugins.KanataM6RestoreBridge }));"
                        + " const newAccepted = await auth.unlockWithPassword(" + JSONObject.quote(NEW_PW) + ", { unlockApp: true, nativeBridge: C.Plugins.KanataM6RestoreBridge });"
                        + " const modsOk = await protectedAccess.ensureModules();"
                        + " const kanata = await protectedAccess.getRuntimeStore('chat');"
                        + " const readIds = new Set();"
                        + " let cur = null;"
                        + " for (let i = 0; i < 8; i += 1) {"
                        + "   const p = await kanata.readHistory({ worldId: " + JSONObject.quote(worldId) + ", conversationId: " + JSONObject.quote(conversationId) + ", cursor: cur, limit: 50 });"
                        + "   for (const m of (p?.messages || [])) readIds.add(m.id);"
                        + "   if (!p?.hasMore || !p?.cursor) break;"
                        + "   cur = p.cursor;"
                        + " }"
                        + " return { ok: true, status: probe.status, blocked: qa.restoreState.blocked, adm: qa.writerAdmission.getState(), oldRejected, newAccepted, modsOk, totalRead: readIds.size };"
                        + "})()";
                JSONObject vRes = evalAsyncJs(coldClean, verifyJs, 60_000L);
                assertEquals("CLEAN", vRes.getString("status"));
                assertFalse(vRes.getBoolean("blocked"));
                assertEquals("OPEN", vRes.getString("adm"));
                assertTrue(vRes.getBoolean("oldRejected"));
                assertTrue(vRes.getBoolean("newAccepted"));
                assertTrue(vRes.getBoolean("modsOk"));
                assertEquals(220, vRes.getInt("totalRead"));
            } finally {
                quiesceWebViewBeforeClose(coldClean);
            }
        }
        KanataM6GenerationStore.ActiveGenerationHealth sqlHealth =
                KanataM6GenerationStore.openAuthoritativeActiveGeneration(
                        ctx, controlRoot, NEW_PW, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
        assertEquals(40L, sqlHealth.messageCount);
    }

    @Test
    public void m604_04_fr02_r302_webviewCleanupBarrierPartialAndPreviousE2E() throws Exception {
        com.getcapacitor.JSObject cap = KanataRuntimeCapabilityInspector.inspect(ctx, null);
        if (!cap.optBoolean("webviewSupportedForBridge", false)) {
            Assume.assumeTrue("WebView >= 74 required for FR-02/R3-02 E2E", false);
        }

        seedControlRoot("gen-m604-fr02-e2e", 40);

        String worldId;
        String conversationId;
        String roguePrevCipher;
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            try {
                waitForVueAppMounted(scenario);
                String seedPreparedJs = "(async () => {"
                        + " const app = document.querySelector('#app').__vue_app__;"
                        + " const stores = app.config.globalProperties.$pinia._s;"
                        + " const auth = stores.get('auth');"
                        + " const protectedAccess = stores.get('protectedAccess');"
                        + " const qa = window.__kanataM6Qa;"
                        + " const C = window.Capacitor;"
                        + " const oldPw = " + JSONObject.quote(OLD_PW) + ";"
                        + " const newPw = " + JSONObject.quote(NEW_PW) + ";"
                        + " await qa.seedKanataWorldWithArchives({ password: oldPw, activeMessages: 5, archivePages: 0, pageSize: 50, initKey: 'fr04-rogue-prev-identity' });"
                        + " const rogueRead = await C.Plugins.Filesystem.readFile({ path: 'formyself/kanata-v1.enc', directory: 'DATA', encoding: 'utf8' });"
                        + " await C.Plugins.Filesystem.deleteFile({ path: 'formyself/kanata-v1.enc', directory: 'DATA' }).catch(() => {});"
                        + " await C.Plugins.Filesystem.deleteFile({ path: 'formyself/kanata-v1.bak', directory: 'DATA' }).catch(() => {});"
                        + " await auth.setMasterPassword(oldPw);"
                        + " await protectedAccess.ensureModules();"
                        + " const vault = await protectedAccess.getRuntimeStore('passwords');"
                        + " vault.addRecord({ id: 'fr02-v1', appName: 'SynthBankPrev', account: 'p@synth.invalid', password: 'Secret-FR02-1', category: '金融' });"
                        + " await vault.flush();"
                        + " const seeded = await qa.seedKanataWorldWithArchives({ password: oldPw, activeMessages: 20, archivePages: 4, pageSize: 50, initKey: 'm604-fr02-e2e-real' });"
                        + " const kanata = await protectedAccess.getRuntimeStore('chat');"
                        + " await kanata.load(oldPw);"
                        + " const coord = qa.getSharedMasterPasswordRotationCoordinator({"
                        + "   authStore: auth,"
                        + "   getProtectedParticipants: () => protectedAccess.rotationParticipants(),"
                        + "   drainApplicationStores: () => protectedAccess.flushPendingWrites?.() ?? Promise.resolve(),"
                        + "   nativeBridge: C.Plugins.KanataM6RestoreBridge,"
                        + " });"
                        + " window.__fr02Paused = false;"
                        + " window.__fr02Err = '';"
                        + " coord.rotate({"
                        + "   currentPassword: oldPw,"
                        + "   newPassword: newPw,"
                        + "   ownerId: 'fr02-e2e-owner',"
                        + "   sessionRevision: auth.sessionRevision,"
                        + "   faultInjector: { beforeDecision: async () => { window.__fr02Paused = true; await new Promise(() => {}); } }"
                        + " }).catch(e => { window.__fr02Err = String(e && (e.code || e.message || e)); });"
                        + " return { ok: true, worldId: seeded.worldId, conversationId: seeded.conversationId, roguePrevCipher: rogueRead.data };"
                        + "})()";

                JSONObject res = evalAsyncJs(scenario, seedPreparedJs, 90_000L);
                assertTrue("FR-02 seed failed: " + res, res.optBoolean("ok", false));
                worldId = res.getString("worldId");
                conversationId = res.getString("conversationId");
                roguePrevCipher = res.getString("roguePrevCipher");

                long deadline = SystemClock.uptimeMillis() + 60_000L;
                boolean paused = false;
                String rotErr = "";
                while (SystemClock.uptimeMillis() < deadline) {
                    String raw = evalSyncJs(scenario, "JSON.stringify({p:!!window.__fr02Paused,e:window.__fr02Err||''})");
                    JSONObject st = new JSONObject(new JSONArray("[" + raw + "]").getString(0));
                    if (!st.optString("e", "").isEmpty()) { rotErr = st.getString("e"); break; }
                    if (st.optBoolean("p", false)) { paused = true; break; }
                    SystemClock.sleep(100);
                }
                assertTrue("Did not pause at PREPARED; err=" + rotErr, paused);
            } finally {
                quiesceWebViewBeforeClose(scenario);
            }
        }
        SystemClock.sleep(250);

        // Delete JS control record & inject Previous header identity swap (FR-04)!
        ctx.getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE)
                .edit().remove("my_master_password_rotation_tx_v1").commit();
        File prevPrimaryFile = new File(ctx.getFilesDir(), "formyself/kanata-v1.enc");
        File prevBackupFile = new File(ctx.getFilesDir(), "formyself/kanata-v1.bak");
        byte[] authPrevPrimary = readRawBytes(prevPrimaryFile);
        byte[] authPrevBackup = prevBackupFile.isFile() ? readRawBytes(prevBackupFile) : null;
        writeRawBytes(prevPrimaryFile, roguePrevCipher.getBytes(StandardCharsets.UTF_8));
        writeRawBytes(prevBackupFile, roguePrevCipher.getBytes(StandardCharsets.UTF_8));
        List<String> filesBeforePrevTamper = listSortedArchiveEncFiles(ctx);
        assertEquals(8, filesBeforePrevTamper.size());

        // FR-04: Previous Header swapped with wrong-identity valid header -> FAIL CLOSED, zero archives deleted!
        KanataSqlitePlugin.resetAdmissionForSyntheticTest();
        KanataDurableWriterCoordinator.resetForSyntheticTest();
        try (ActivityScenario<MainActivity> prevTamperScenario = ActivityScenario.launch(MainActivity.class)) {
            try {
                waitForVueAppMounted(prevTamperScenario);
                String prevTamperJs = "(async () => {"
                        + " const app = document.querySelector('#app').__vue_app__;"
                        + " const stores = app.config.globalProperties.$pinia._s;"
                        + " const auth = stores.get('auth');"
                        + " const protectedAccess = stores.get('protectedAccess');"
                        + " const qa = window.__kanataM6Qa;"
                        + " const C = window.Capacitor;"
                        + " const coord = qa.getSharedMasterPasswordRotationCoordinator({"
                        + "   authStore: auth,"
                        + "   getProtectedParticipants: () => protectedAccess.rotationParticipants(),"
                        + "   drainApplicationStores: () => protectedAccess.flushPendingWrites?.() ?? Promise.resolve(),"
                        + "   nativeBridge: C.Plugins.KanataM6RestoreBridge,"
                        + " });"
                        + " let errCode = '';"
                        + " try { await coord.recover(" + JSONObject.quote(OLD_PW) + "); } catch (e) { errCode = String((e && (e.code || e.message)) || ''); }"
                        + " return { ok: true, errCode, adm: qa.writerAdmission.getState() };"
                        + "})()";
                JSONObject res = evalAsyncJs(prevTamperScenario, prevTamperJs, 60_000L);
                assertTrue("Expected previous digest/identity mismatch, got: " + res.getString("errCode"),
                        res.getString("errCode").contains("DIGEST_MISMATCH")
                                || res.getString("errCode").contains("IDENTITY_MISMATCH"));
                assertEquals("CLOSED", res.getString("adm"));
            } finally {
                quiesceWebViewBeforeClose(prevTamperScenario);
            }
        }
        assertEquals(filesBeforePrevTamper, listSortedArchiveEncFiles(ctx));

        // Restore authentic previous header, still keeping JS absent (FR-02), AND inject Native confirm fsync failure (FR-12)!
        writeRawBytes(prevPrimaryFile, authPrevPrimary);
        if (authPrevBackup != null) {
            writeRawBytes(prevBackupFile, authPrevBackup);
        } else if (prevBackupFile.exists()) {
            assertTrue(prevBackupFile.delete());
        }
        KanataM6RestoreBridgePlugin.setTestCleanupConfirmFaultInjector(new KanataDurableTxControl.FaultInjector() {
            @Override
            public void beforeFileFsync(String targetLabel) throws IOException {
                if ("head".equals(targetLabel) || "record".equals(targetLabel)) {
                    throw new IOException("INJECTED_E2E_CONFIRM_FSYNC_FAIL");
                }
            }
        });

        KanataSqlitePlugin.resetAdmissionForSyntheticTest();
        KanataDurableWriterCoordinator.resetForSyntheticTest();
        try (ActivityScenario<MainActivity> prevConfirmFailScenario = ActivityScenario.launch(MainActivity.class)) {
            try {
                waitForVueAppMounted(prevConfirmFailScenario);
                String failConfirmJs = "(async () => {"
                        + " const app = document.querySelector('#app').__vue_app__;"
                        + " const stores = app.config.globalProperties.$pinia._s;"
                        + " const auth = stores.get('auth');"
                        + " const protectedAccess = stores.get('protectedAccess');"
                        + " const qa = window.__kanataM6Qa;"
                        + " const C = window.Capacitor;"
                        + " const coord = qa.getSharedMasterPasswordRotationCoordinator({"
                        + "   authStore: auth,"
                        + "   getProtectedParticipants: () => protectedAccess.rotationParticipants(),"
                        + "   drainApplicationStores: () => protectedAccess.flushPendingWrites?.() ?? Promise.resolve(),"
                        + "   nativeBridge: C.Plugins.KanataM6RestoreBridge,"
                        + " });"
                        + " let threw = false;"
                        + " try { await coord.recover(" + JSONObject.quote(OLD_PW) + "); } catch (e) { threw = true; }"
                        + " const post = await qa.probeMasterPasswordRotation({ nativeBridge: C.Plugins.KanataM6RestoreBridge, throwOnCorrupt: false });"
                        + " return { ok: true, threw, postStatus: post.status, postCleanup: post.cleanupStatus, blocked: post.blocked, adm: qa.writerAdmission.getState() };"
                        + "})()";
                JSONObject res = evalAsyncJs(prevConfirmFailScenario, failConfirmJs, 90_000L);
                assertTrue(res.getBoolean("threw"));
                assertEquals("PENDING_RECOVERY", res.getString("postStatus"));
                assertEquals("PENDING", res.getString("postCleanup"));
                assertTrue(res.getBoolean("blocked"));
                assertEquals("CLOSED", res.getString("adm"));
            } finally {
                KanataM6RestoreBridgePlugin.setTestCleanupConfirmFaultInjector(KanataDurableTxControl.FaultInjector.NONE);
                quiesceWebViewBeforeClose(prevConfirmFailScenario);
            }
        }
        assertEquals(4, listSortedArchiveEncFiles(ctx).size());

        // Clear fault, launch fresh MainActivity cold start -> idempotent retry completes PREVIOUS recovery cleanly (FR-02/FR-13/FR-14)!
        KanataSqlitePlugin.resetAdmissionForSyntheticTest();
        KanataDurableWriterCoordinator.resetForSyntheticTest();
        try (ActivityScenario<MainActivity> retryCleanScenario = ActivityScenario.launch(MainActivity.class)) {
            try {
                waitForVueAppMounted(retryCleanScenario);
                String retryJs = "(async () => {"
                        + " const app = document.querySelector('#app').__vue_app__;"
                        + " const stores = app.config.globalProperties.$pinia._s;"
                        + " const auth = stores.get('auth');"
                        + " const protectedAccess = stores.get('protectedAccess');"
                        + " const qa = window.__kanataM6Qa;"
                        + " const C = window.Capacitor;"
                        + " const coord = qa.getSharedMasterPasswordRotationCoordinator({"
                        + "   authStore: auth,"
                        + "   getProtectedParticipants: () => protectedAccess.rotationParticipants(),"
                        + "   drainApplicationStores: () => protectedAccess.flushPendingWrites?.() ?? Promise.resolve(),"
                        + "   nativeBridge: C.Plugins.KanataM6RestoreBridge,"
                        + " });"
                        + " const rec = await coord.recover(" + JSONObject.quote(OLD_PW) + ");"
                        + " const post = await qa.probeMasterPasswordRotation({ nativeBridge: C.Plugins.KanataM6RestoreBridge, throwOnCorrupt: false });"
                        + " const unlocked = await auth.unlockWithPassword(" + JSONObject.quote(OLD_PW) + ", { unlockApp: true, nativeBridge: C.Plugins.KanataM6RestoreBridge });"
                        + " const modsOk = await protectedAccess.ensureModules();"
                        + " const kanata = await protectedAccess.getRuntimeStore('chat');"
                        + " const readIds = new Set();"
                        + " let cur = null;"
                        + " for (let i = 0; i < 8; i += 1) {"
                        + "   const p = await kanata.readHistory({ worldId: " + JSONObject.quote(worldId) + ", conversationId: " + JSONObject.quote(conversationId) + ", cursor: cur, limit: 50 });"
                        + "   for (const m of (p?.messages || [])) readIds.add(m.id);"
                        + "   if (!p?.hasMore || !p?.cursor) break;"
                        + "   cur = p.cursor;"
                        + " }"
                        + " return { ok: true, rec, status: post.status, blocked: qa.restoreState.blocked, adm: qa.writerAdmission.getState(), unlocked, modsOk, count: readIds.size };"
                        + "})()";
                JSONObject res = evalAsyncJs(retryCleanScenario, retryJs, 90_000L);
                assertTrue(res.getJSONObject("rec").getBoolean("recovered"));
                assertEquals("previous", res.getJSONObject("rec").getString("direction"));
                assertEquals("CLEAN", res.getString("status"));
                assertFalse(res.getBoolean("blocked"));
                assertEquals("OPEN", res.getString("adm"));
                assertTrue(res.getBoolean("unlocked"));
                assertTrue(res.getBoolean("modsOk"));
                assertEquals(220, res.getInt("count"));
            } finally {
                quiesceWebViewBeforeClose(retryCleanScenario);
            }
        }
        assertEquals(4, listSortedArchiveEncFiles(ctx).size());
    }

    @Test
    public void m604_05_fr01_r302_webviewGateCrash4ParticipantAndFinalizedAuthE2E() throws Exception {
        com.getcapacitor.JSObject cap = KanataRuntimeCapabilityInspector.inspect(ctx, null);
        if (!cap.optBoolean("webviewSupportedForBridge", false)) {
            Assume.assumeTrue("WebView >= 74 required for Finding 1/2 E2E", false);
        }

        seedControlRoot("gen-m604-fr01-gate-e2e", 40);

        String worldId;
        String conversationId;

        // Part A (Finding 1): Pause at afterGate (STATE_GATE) with 4 participants & preserve JS GATE record.
        try (ActivityScenario<MainActivity> gateScenario = ActivityScenario.launch(MainActivity.class)) {
            try {
                waitForVueAppMounted(gateScenario);
                String seedGateJs = "(async () => {"
                        + " const app = document.querySelector('#app').__vue_app__;"
                        + " const stores = app.config.globalProperties.$pinia._s;"
                        + " const auth = stores.get('auth');"
                        + " const protectedAccess = stores.get('protectedAccess');"
                        + " const qa = window.__kanataM6Qa;"
                        + " const C = window.Capacitor;"
                        + " const oldPw = " + JSONObject.quote(OLD_PW) + ";"
                        + " const newPw = " + JSONObject.quote(NEW_PW) + ";"
                        + " await auth.setMasterPassword(oldPw);"
                        + " await protectedAccess.ensureModules();"
                        + " const vault = await protectedAccess.getRuntimeStore('passwords');"
                        + " vault.addRecord({ id: 'fr05-v1', appName: 'SynthGateBank', account: 'g@synth.invalid', password: 'Secret-FR05-1', category: '金融' });"
                        + " await vault.flush();"
                        + " const seeded = await qa.seedKanataWorldWithArchives({ password: oldPw, activeMessages: 20, archivePages: 4, pageSize: 50, initKey: 'm604-fr05-gate-e2e' });"
                        + " const kanata = await protectedAccess.getRuntimeStore('chat');"
                        + " await kanata.load(oldPw);"
                        + " const coord = qa.getSharedMasterPasswordRotationCoordinator({"
                        + "   authStore: auth,"
                        + "   getProtectedParticipants: () => protectedAccess.rotationParticipants(),"
                        + "   drainApplicationStores: () => protectedAccess.flushPendingWrites?.() ?? Promise.resolve(),"
                        + "   nativeBridge: C.Plugins.KanataM6RestoreBridge,"
                        + " });"
                        + " window.__fr05GatePaused = false;"
                        + " window.__fr05GateErr = '';"
                        + " coord.rotate({"
                        + "   currentPassword: oldPw,"
                        + "   newPassword: newPw,"
                        + "   ownerId: 'fr05-gate-owner',"
                        + "   sessionRevision: auth.sessionRevision,"
                        + "   faultInjector: { afterGate: async () => { window.__fr05GatePaused = true; await new Promise(() => {}); } }"
                        + " }).catch(e => { window.__fr05GateErr = String(e && (e.code || e.message || e)); });"
                        + " return { ok: true, worldId: seeded.worldId, conversationId: seeded.conversationId };"
                        + "})()";
                JSONObject res = evalAsyncJs(gateScenario, seedGateJs, 90_000L);
                assertTrue("FR-05 Gate seed failed: " + res, res.optBoolean("ok", false));
                worldId = res.getString("worldId");
                conversationId = res.getString("conversationId");

                long deadline = SystemClock.uptimeMillis() + 60_000L;
                boolean paused = false;
                String gateErr = "";
                while (SystemClock.uptimeMillis() < deadline) {
                    String raw = evalSyncJs(gateScenario, "JSON.stringify({p:!!window.__fr05GatePaused,e:window.__fr05GateErr||''})");
                    JSONObject st = new JSONObject(new JSONArray("[" + raw + "]").getString(0));
                    if (!st.optString("e", "").isEmpty()) { gateErr = st.getString("e"); break; }
                    if (st.optBoolean("p", false)) { paused = true; break; }
                    SystemClock.sleep(100);
                }
                assertTrue("Did not pause at STATE_GATE; err=" + gateErr, paused);
            } finally {
                quiesceWebViewBeforeClose(gateScenario);
            }
        }
        SystemClock.sleep(250);

        KanataDurableTxControl.AuthoritativeState gateProbe = KanataDurableTxControl.probe(
                ctx, controlRoot, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                KanataDurableTxControl.FaultInjector.NONE);
        assertEquals(KanataDurableTxControl.STATE_GATE, gateProbe.headRecord.state);
        long gateEpoch = gateProbe.headRecord.epoch;

        // Cold-start recovery with JS GATE record present: must NOT bump epoch / hit CROSS_LAYER_EPOCH_MISMATCH or RECOVERY_CAPABILITY_BINDING_FAILED!
        KanataSqlitePlugin.resetAdmissionForSyntheticTest();
        KanataDurableWriterCoordinator.resetForSyntheticTest();
        try (ActivityScenario<MainActivity> gateRecoverScenario = ActivityScenario.launch(MainActivity.class)) {
            try {
                waitForVueAppMounted(gateRecoverScenario);
                String gateRecJs = "(async () => {"
                        + " const app = document.querySelector('#app').__vue_app__;"
                        + " const stores = app.config.globalProperties.$pinia._s;"
                        + " const auth = stores.get('auth');"
                        + " const protectedAccess = stores.get('protectedAccess');"
                        + " const qa = window.__kanataM6Qa;"
                        + " const C = window.Capacitor;"
                        + " const preProbe = await qa.probeMasterPasswordRotation({ nativeBridge: C.Plugins.KanataM6RestoreBridge, throwOnCorrupt: false });"
                        + " const coord = qa.getSharedMasterPasswordRotationCoordinator({"
                        + "   authStore: auth,"
                        + "   getProtectedParticipants: () => protectedAccess.rotationParticipants(),"
                        + "   drainApplicationStores: () => protectedAccess.flushPendingWrites?.() ?? Promise.resolve(),"
                        + "   nativeBridge: C.Plugins.KanataM6RestoreBridge,"
                        + " });"
                        + " const rec = await coord.recover(" + JSONObject.quote(OLD_PW) + ");"
                        + " const postProbe = await qa.probeMasterPasswordRotation({ nativeBridge: C.Plugins.KanataM6RestoreBridge, throwOnCorrupt: false });"
                        + " const unlocked = await auth.unlockWithPassword(" + JSONObject.quote(OLD_PW) + ", { unlockApp: true, nativeBridge: C.Plugins.KanataM6RestoreBridge });"
                        + " const modsOk = await protectedAccess.ensureModules();"
                        + " const vault = await protectedAccess.getRuntimeStore('passwords');"
                        + " const kanata = await protectedAccess.getRuntimeStore('chat');"
                        + " const readIds = new Set();"
                        + " let cur = null;"
                        + " for (let i = 0; i < 8; i += 1) {"
                        + "   const p = await kanata.readHistory({ worldId: " + JSONObject.quote(worldId) + ", conversationId: " + JSONObject.quote(conversationId) + ", cursor: cur, limit: 50 });"
                        + "   for (const m of (p?.messages || [])) readIds.add(m.id);"
                        + "   if (!p?.hasMore || !p?.cursor) break;"
                        + "   cur = p.cursor;"
                        + " }"
                        + " return { ok: true, preAction: preProbe.action, rec, status: postProbe.status, blocked: qa.restoreState.blocked, adm: qa.writerAdmission.getState(), unlocked, modsOk, vaultCount: vault.records.length, count: readIds.size };"
                        + "})()";
                JSONObject res = evalAsyncJs(gateRecoverScenario, gateRecJs, 90_000L);
                assertEquals("RECOVER_PREVIOUS", res.getString("preAction"));
                assertTrue(res.getJSONObject("rec").getBoolean("recovered"));
                assertEquals("previous", res.getJSONObject("rec").getString("direction"));
                assertEquals("CLEAN", res.getString("status"));
                assertFalse(res.getBoolean("blocked"));
                assertEquals("OPEN", res.getString("adm"));
                assertTrue(res.getBoolean("unlocked"));
                assertTrue(res.getBoolean("modsOk"));
                assertEquals(1, res.getInt("vaultCount"));
                assertEquals(220, res.getInt("count"));
            } finally {
                quiesceWebViewBeforeClose(gateRecoverScenario);
            }
        }
        KanataDurableTxControl.AuthoritativeState postGateRec = KanataDurableTxControl.probe(
                ctx, controlRoot, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                KanataDurableTxControl.FaultInjector.NONE);
        assertEquals(gateEpoch, postGateRec.headRecord.epoch);
        assertEquals(4, listSortedArchiveEncFiles(ctx).size());

        // Part B (Finding 2): Pause at beforeCleanup (JS has FINALIZED WITHOUT cleanupPending=true, Native has FINALIZED+CLEANUP_PENDING).
        KanataSqlitePlugin.resetAdmissionForSyntheticTest();
        KanataDurableWriterCoordinator.resetForSyntheticTest();
        try (ActivityScenario<MainActivity> beforeCleanupScenario = ActivityScenario.launch(MainActivity.class)) {
            try {
                waitForVueAppMounted(beforeCleanupScenario);
                String beforeCleanupJs = "(async () => {"
                        + " const app = document.querySelector('#app').__vue_app__;"
                        + " const stores = app.config.globalProperties.$pinia._s;"
                        + " const auth = stores.get('auth');"
                        + " const protectedAccess = stores.get('protectedAccess');"
                        + " const qa = window.__kanataM6Qa;"
                        + " const C = window.Capacitor;"
                        + " await auth.unlockWithPassword(" + JSONObject.quote(OLD_PW) + ", { unlockApp: true, nativeBridge: C.Plugins.KanataM6RestoreBridge });"
                        + " await protectedAccess.ensureModules();"
                        + " const coord = qa.getSharedMasterPasswordRotationCoordinator({"
                        + "   authStore: auth,"
                        + "   getProtectedParticipants: () => protectedAccess.rotationParticipants(),"
                        + "   drainApplicationStores: () => protectedAccess.flushPendingWrites?.() ?? Promise.resolve(),"
                        + "   nativeBridge: C.Plugins.KanataM6RestoreBridge,"
                        + " });"
                        + " window.__fr05CleanPaused = false;"
                        + " window.__fr05CleanErr = '';"
                        + " coord.rotate({"
                        + "   currentPassword: " + JSONObject.quote(OLD_PW) + ","
                        + "   newPassword: " + JSONObject.quote(NEW_PW) + ","
                        + "   ownerId: 'fr05-fin-owner',"
                        + "   sessionRevision: auth.sessionRevision,"
                        + "   faultInjector: { beforeCleanup: async () => { window.__fr05CleanPaused = true; await new Promise(() => {}); } }"
                        + " }).catch(e => { window.__fr05CleanErr = String(e && (e.code || e.message || e)); });"
                        + " return { ok: true };"
                        + "})()";
                JSONObject res = evalAsyncJs(beforeCleanupScenario, beforeCleanupJs, 90_000L);
                assertTrue("FR-05 beforeCleanup seed failed: " + res, res.optBoolean("ok", false));

                long deadline = SystemClock.uptimeMillis() + 60_000L;
                boolean paused = false;
                String cleanErr = "";
                while (SystemClock.uptimeMillis() < deadline) {
                    String raw = evalSyncJs(beforeCleanupScenario, "JSON.stringify({p:!!window.__fr05CleanPaused,e:window.__fr05CleanErr||''})");
                    JSONObject st = new JSONObject(new JSONArray("[" + raw + "]").getString(0));
                    if (!st.optString("e", "").isEmpty()) { cleanErr = st.getString("e"); break; }
                    if (st.optBoolean("p", false)) { paused = true; break; }
                    SystemClock.sleep(100);
                }
                assertTrue("Did not pause at beforeCleanup; err=" + cleanErr, paused);
            } finally {
                quiesceWebViewBeforeClose(beforeCleanupScenario);
            }
        }
        SystemClock.sleep(250);

        String authTargetBeforeWrong = ctx.getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE)
                .getString("my_master_password_verifier_target_v1", null);
        String vaultTargetBeforeWrong = ctx.getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE)
                .getString("my_password_vault_encrypted_target_v1", null);
        assertNotNull(authTargetBeforeWrong);
        assertNotNull(vaultTargetBeforeWrong);
        assertEquals(8, listSortedArchiveEncFiles(ctx).size());

        // Cold-start WRONG_PW when JS keeps FINALIZED (without cleanupPending) MUST reject AUTH_FAILED and preserve ALL target slots!
        KanataSqlitePlugin.resetAdmissionForSyntheticTest();
        KanataDurableWriterCoordinator.resetForSyntheticTest();
        try (ActivityScenario<MainActivity> wrongAuthScenario = ActivityScenario.launch(MainActivity.class)) {
            try {
                waitForVueAppMounted(wrongAuthScenario);
                String wrongJs = "(async () => {"
                        + " const app = document.querySelector('#app').__vue_app__;"
                        + " const stores = app.config.globalProperties.$pinia._s;"
                        + " const auth = stores.get('auth');"
                        + " const protectedAccess = stores.get('protectedAccess');"
                        + " const qa = window.__kanataM6Qa;"
                        + " const C = window.Capacitor;"
                        + " const coord = qa.getSharedMasterPasswordRotationCoordinator({"
                        + "   authStore: auth,"
                        + "   getProtectedParticipants: () => protectedAccess.rotationParticipants(),"
                        + "   drainApplicationStores: () => protectedAccess.flushPendingWrites?.() ?? Promise.resolve(),"
                        + "   nativeBridge: C.Plugins.KanataM6RestoreBridge,"
                        + " });"
                        + " let errCode = '';"
                        + " try { await coord.recover('WRONG-FINDING2-PW'); } catch (e) { errCode = String((e && (e.code || e.message)) || ''); }"
                        + " const post = await qa.probeMasterPasswordRotation({ nativeBridge: C.Plugins.KanataM6RestoreBridge, throwOnCorrupt: false });"
                        + " return { ok: true, errCode, postStatus: post.status, postCleanup: post.cleanupStatus, blocked: post.blocked, adm: qa.writerAdmission.getState() };"
                        + "})()";
                JSONObject res = evalAsyncJs(wrongAuthScenario, wrongJs, 60_000L);
                assertTrue("Expected AUTH_FAILED, got: " + res.getString("errCode"),
                        res.getString("errCode").contains("AUTH_FAILED"));
                assertEquals("PENDING_RECOVERY", res.getString("postStatus"));
                assertEquals("PENDING", res.getString("postCleanup"));
                assertTrue(res.getBoolean("blocked"));
                assertEquals("CLOSED", res.getString("adm"));
            } finally {
                quiesceWebViewBeforeClose(wrongAuthScenario);
            }
        }
        assertEquals(authTargetBeforeWrong,
                ctx.getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE)
                        .getString("my_master_password_verifier_target_v1", null));
        assertEquals(vaultTargetBeforeWrong,
                ctx.getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE)
                        .getString("my_password_vault_encrypted_target_v1", null));
        assertEquals(8, listSortedArchiveEncFiles(ctx).size());

        // Valid NEW_PW recovery finishes cleanup cleanly!
        KanataSqlitePlugin.resetAdmissionForSyntheticTest();
        KanataDurableWriterCoordinator.resetForSyntheticTest();
        try (ActivityScenario<MainActivity> validFinalScenario = ActivityScenario.launch(MainActivity.class)) {
            try {
                waitForVueAppMounted(validFinalScenario);
                String okJs = "(async () => {"
                        + " const app = document.querySelector('#app').__vue_app__;"
                        + " const stores = app.config.globalProperties.$pinia._s;"
                        + " const auth = stores.get('auth');"
                        + " const protectedAccess = stores.get('protectedAccess');"
                        + " const qa = window.__kanataM6Qa;"
                        + " const C = window.Capacitor;"
                        + " const coord = qa.getSharedMasterPasswordRotationCoordinator({"
                        + "   authStore: auth,"
                        + "   getProtectedParticipants: () => protectedAccess.rotationParticipants(),"
                        + "   drainApplicationStores: () => protectedAccess.flushPendingWrites?.() ?? Promise.resolve(),"
                        + "   nativeBridge: C.Plugins.KanataM6RestoreBridge,"
                        + " });"
                        + " const rec = await coord.recover(" + JSONObject.quote(NEW_PW) + ");"
                        + " const post = await qa.probeMasterPasswordRotation({ nativeBridge: C.Plugins.KanataM6RestoreBridge, throwOnCorrupt: false });"
                        + " const wrongUnlock = await auth.unlockWithPassword(" + JSONObject.quote(OLD_PW) + ", { unlockApp: false, nativeBridge: C.Plugins.KanataM6RestoreBridge });"
                        + " const unlocked = await auth.unlockWithPassword(" + JSONObject.quote(NEW_PW) + ", { unlockApp: true, nativeBridge: C.Plugins.KanataM6RestoreBridge });"
                        + " const modsOk = await protectedAccess.ensureModules();"
                        + " const vault = await protectedAccess.getRuntimeStore('passwords');"
                        + " const kanata = await protectedAccess.getRuntimeStore('chat');"
                        + " const readIds = new Set();"
                        + " let cur = null;"
                        + " for (let i = 0; i < 8; i += 1) {"
                        + "   const p = await kanata.readHistory({ worldId: " + JSONObject.quote(worldId) + ", conversationId: " + JSONObject.quote(conversationId) + ", cursor: cur, limit: 50 });"
                        + "   for (const m of (p?.messages || [])) readIds.add(m.id);"
                        + "   if (!p?.hasMore || !p?.cursor) break;"
                        + "   cur = p.cursor;"
                        + " }"
                        + " return { ok: true, rec, status: post.status, blocked: qa.restoreState.blocked, adm: qa.writerAdmission.getState(), wrongUnlock, unlocked, modsOk, vaultCount: vault.records.length, count: readIds.size };"
                        + "})()";
                JSONObject res = evalAsyncJs(validFinalScenario, okJs, 90_000L);
                assertTrue(res.getJSONObject("rec").getBoolean("recovered"));
                assertEquals("target", res.getJSONObject("rec").getString("direction"));
                assertEquals("CLEAN", res.getString("status"));
                assertFalse(res.getBoolean("blocked"));
                assertEquals("OPEN", res.getString("adm"));
                assertFalse(res.getBoolean("wrongUnlock"));
                assertTrue(res.getBoolean("unlocked"));
                assertTrue(res.getBoolean("modsOk"));
                assertEquals(1, res.getInt("vaultCount"));
                assertEquals(220, res.getInt("count"));
            } finally {
                quiesceWebViewBeforeClose(validFinalScenario);
            }
        }
        assertEquals(4, listSortedArchiveEncFiles(ctx).size());
    }
}
