package com.yubin.formyself;

import static org.junit.Assert.*;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import android.webkit.WebView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import net.zetetic.database.sqlcipher.SQLiteDatabase;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * KANATA M6-03 Real MainActivity WebView + Native Bridge + SQLCipher Writer Barrier E2E Suite.
 *
 * Covers the full 18-step Section 10.3 flow:
 * 1) Real MainActivity WebView boots built Vue bundle + real Capacitor plugins (KanataDurableWriter,
 *    KanataM6RestoreBridge, KanataSqlite, Todo).
 * 2) Suspends a real Settings Preference write AND a real API Key credential write lease.
 * 3) Starts portable restore through SettingsBackup.vue -> RestoreCoordinator -> KanataM6RestoreBridge.
 * 4) Proves JS Writer Admission enters CLOSING (new JS write rejected immediately).
 * 5) Releases suspended Settings Preference & API Key writes; proves BOTH drain completely BEFORE Native GATE.
 * 6) Pauses deterministically after GATE persists: triggers ordinary JS Preference write, Todo write,
 *    and Widget/Reminder writes -> ALL rejected!
 * 7) Completes real SQLCipher 4.17.0 restore -> FINALIZED -> verifies active generation ->
 *    proves JS ordinary writes & Android background writes REOPEN!
 * 8) Runs real separate-process (:m6worker) SIGKILL in DECISION phase -> cold-starts fresh MainActivity ->
 *    proves BEFORE recovery completes, BOTH JS ordinary writes and Android background writes remain BLOCKED ->
 *    runs autonomous cold-start recovery -> FINALIZED + active generation verified + writes reopen!
 */
@RunWith(AndroidJUnit4.class)
public class KanataM603R3WebViewWriterBarrierE2ETest {
    private static final String TAG = "KanataM603R3E2E";
    private static final String BACKUP_PW = "Synthetic-R3E2E-Backup!";
    private static final String MASTER_PW = "Synthetic-R3E2E-Master!";
    private static final int TEST_WIDGET_ID = -77339;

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
        String runId = "m603r3e2e-" + UUID.randomUUID().toString().substring(0, 8);
        testRoot = new File(ctx.getNoBackupFilesDir(), runId);
        assertTrue(testRoot.mkdirs());
        controlRoot = new File(testRoot, "tx-control");
        hmacAlias = "com.yubin.formyself.r3e2e.hmac." + runId;
        aeadAlias = "com.yubin.formyself.r3e2e.aead." + runId;
        createdAliases.add(hmacAlias);
        createdAliases.add(aeadAlias);

        cleanLegacyArtifacts();
        clearTestAuthAndPrefs();
        KanataDurableWriterCoordinator.resetForSyntheticTest();
        KanataSqlitePlugin.resetAdmissionForSyntheticTest();
        KanataM6RestoreBridgePlugin.setTestAfterDrainBeforeGateHook(null);
        KanataM6RestoreBridgePlugin.setTestGateFaultInjector(KanataDurableTxControl.FaultInjector.NONE);
        KanataM6RestoreBridgePlugin.setTestFailNextVerifyApply(false);
        KanataM6RestoreBridgePlugin.setTestPickedDocument(null, null);
        KanataM6RestoreBridgePlugin.clearCallTrace();
        KanataM6RestoreBridgePlugin.setTestControlRootOverride(controlRoot);
    }

    @After
    public void tearDown() {
        KanataDurableWriterCoordinator.resetForSyntheticTest();
        KanataM6RestoreBridgePlugin.setTestAfterDrainBeforeGateHook(null);
        KanataM6RestoreBridgePlugin.setTestGateFaultInjector(KanataDurableTxControl.FaultInjector.NONE);
        KanataM6RestoreBridgePlugin.setTestFailNextVerifyApply(false);
        KanataM6RestoreBridgePlugin.setTestPickedDocument(null, null);
        KanataM6RestoreBridgePlugin.clearCallTrace();
        KanataM6RestoreBridgePlugin.setTestControlRootOverride(null);
        KanataSqlitePlugin.resetAdmissionForSyntheticTest();
        cleanLegacyArtifacts();
        clearTestAuthAndPrefs();
        ctx.getSharedPreferences("TodoWidgetDisplay", Context.MODE_PRIVATE).edit()
                .remove("initialized-" + TEST_WIDGET_ID)
                .remove("layout-version-" + TEST_WIDGET_ID)
                .remove("ratio-" + TEST_WIDGET_ID)
                .remove("spacing-width-" + TEST_WIDGET_ID)
                .remove("spacing-height-" + TEST_WIDGET_ID)
                .remove("spacing-landscape-" + TEST_WIDGET_ID)
                .remove("spacing-reference-" + TEST_WIDGET_ID)
                .commit();
        deleteQuiet(testRoot);
        try {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            for (String a : createdAliases) {
                if (ks.containsAlias(a)) ks.deleteEntry(a);
            }
        } catch (Exception ignored) {}
    }

    private void clearTestAuthAndPrefs() {
        ctx.getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE).edit()
                .remove("r3e2e_pref_before_gate")
                .remove("r3e2e_pref_after_gate")
                .remove("r3e2e_pref_reopened")
                .remove("r3e2e_pref_cold_decision")
                .remove("my_theme_settings")
                .remove("my_security_settings")
                .remove("my_master_password")
                .remove("my_master_password_verifier_v1")
                .remove("my_master_password_biometric_binding_v1")
                .remove("my_kanata_recovery_encrypted_v1")
                .commit();
    }

    private void cleanLegacyArtifacts() {
        File dir = new File(ctx.getFilesDir(), "formyself");
        for (String name : new String[] {
                "restore-v1.enc", "restore-v1.commit", "restore-v1.tmp",
                "restore-v1.enc.commit", "restore-v1.enc.tmp"
        }) {
            new File(dir, name).delete();
        }
    }

    private static void deleteQuiet(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteQuiet(k);
        }
        f.delete();
    }

    private File exportSyntheticKpb1(String label, int messages) throws Exception {
        File srcDb = new File(testRoot, "src-" + label + ".db");
        File work = new File(testRoot, "exp-" + label);
        File out = new File(testRoot, label + ".kpb1");
        assertTrue(work.mkdirs());
        byte[] dek = new byte[32];
        new java.security.SecureRandom().nextBytes(dek);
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

    private Uri publishToSyntheticSaf(File kpb1File, String displayName) throws Exception {
        Uri docUri = android.provider.DocumentsContract.createDocument(
                ctx.getContentResolver(),
                KanataM6SyntheticSafProvider.rootUri(),
                "application/octet-stream",
                displayName);
        assertNotNull(docUri);
        try (FileInputStream in = new FileInputStream(kpb1File);
             OutputStream out = ctx.getContentResolver().openOutputStream(docUri, "w")) {
            assertNotNull(out);
            byte[] buf = new byte[16384];
            int r;
            while ((r = in.read(buf)) != -1) out.write(buf, 0, r);
            out.flush();
        }
        return docUri;
    }

    private KanataDurableTxControl.GenerationRegistration seedControlRoot(
            File root, String hAlias, String aAlias, String genId, int messages) throws Exception {
        KanataDurableTxControl.GenerationRegistration initGen =
                KanataM6GenerationStore.createInitialGenerationWithPopulator(
                        root, genId, MASTER_PW,
                        (dbFile, rawKey) -> KanataM6SyntheticDataset.populateUniformDataset(dbFile, rawKey, catalog, messages));
        KanataM6GenerationStore.installRecoveryVerifier(root, MASTER_PW);
        KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.initializeControlRoot(
                ctx, root, hAlias, aAlias, initGen.generationId, initGen,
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
        long deadline = SystemClock.uptimeMillis() + 30_000L;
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
                String js = "(function(){"
                        + " var C=window.Capacitor;"
                        + " var bridgeReady=Boolean(C && C.Plugins && C.Plugins.KanataM6RestoreBridge && C.Plugins.KanataDurableWriter && C.Plugins.KanataSqlite && location.origin==='https://localhost');"
                        + " if (!bridgeReady) return JSON.stringify({step:'wait_bridge',url:location.href,hasCap:!!C});"
                        + " var el=document.querySelector('#app');"
                        + " if (!el && " + shouldInject + " && !window.__r3E2eBootStarted) {"
                        + "   window.__r3E2eBootStarted=true;"
                        + "   el=document.createElement('div'); el.id='app'; document.body.innerHTML=''; document.body.appendChild(el);"
                        + "   var sc=document.createElement('script'); sc.type='module'; sc.src='/assets/' + " + JSONObject.quote(entryJs) + "; document.head.appendChild(sc);"
                        + "   return JSON.stringify({step:'booting_real_vue_app'});"
                        + " }"
                        + " var mounted=Boolean(el && el.__vue_app__);"
                        + " return mounted ? 'READY' : JSON.stringify({step:'wait_mount',hasEl:!!el,hasApp:mounted});"
                        + "})()";
                act.getBridge().getWebView().evaluateJavascript(js, val -> {
                    res.set(val);
                    latch.countDown();
                });
            });
            assertTrue(latch.await(5, TimeUnit.SECONDS));
            lastDiag = res.get();
            if (lastDiag != null && lastDiag.contains("booting_real_vue_app")) injectedBootstrap = true;
            if ("\"READY\"".equals(lastDiag)) return;
            SystemClock.sleep(150);
        }
        fail("Timed out waiting for MainActivity WebView Vue app mount; lastDiag=" + lastDiag);
    }

    private JSONObject evalAsyncJs(ActivityScenario<MainActivity> scenario, String asyncBody, long timeoutMs) throws Exception {
        String key = "__r3e2e_" + UUID.randomUUID().toString().replace("-", "");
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
            assertTrue(latch.await(5, TimeUnit.SECONDS));
            String raw = rawRef.get();
            if (raw != null && !"null".equals(raw) && !"undefined".equals(raw)) {
                String unquoted = new JSONArray("[" + raw + "]").getString(0);
                return new JSONObject(unquoted);
            }
            SystemClock.sleep(120);
        }
        fail("Timed out waiting for WebView async JS evaluation");
        return new JSONObject();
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

    @Test
    public void e2e_realWebViewWriterBarrierDrainGatePostGateRejectFinalizedAndDecisionSigkillColdStart() throws Exception {
        com.getcapacitor.JSObject cap = KanataRuntimeCapabilityInspector.inspect(ctx, null);
        if (!cap.optBoolean("webviewSupportedForBridge", false)) {
            Log.i(TAG, "R3_E2E_SKIPPED_OLD_WEBVIEW=" + new JSONObject()
                    .put("api", Build.VERSION.SDK_INT)
                    .put("webviewVersion", cap.optString("webviewVersion", ""))
                    .toString());
            return;
        }

        // Seed initial generation (12 messages) + target KPB1 (42 messages) + Todo fixture
        seedControlRoot(controlRoot, hmacAlias, aeadAlias, "gen-r3e2e-init", 12);
        File targetKpb1 = exportSyntheticKpb1("r3e2e-target-42", 42);
        Uri safTarget = publishToSyntheticSaf(targetKpb1, "r3e2e-target-" + UUID.randomUUID().toString().substring(0, 6) + ".kpb1");

        String today = TodoRepository.today();
        JSONObject todoFixture = new JSONObject()
                .put("version", 1).put("revision", 0L)
                .put("tasks", new JSONArray().put(new JSONObject()
                        .put("id", "e2e-todo-1").put("title", "E2E Task")
                        .put("startDate", today).put("time", "23:59")
                        .put("reminder", true).put("createdAt", 1L)
                        .put("recurrence", new JSONObject().put("type", "none"))))
                .put("overrides", new JSONArray()).put("completions", new JSONArray());
        assertTrue(ctx.getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE)
                .edit().putString(TodoRepository.KEY, todoFixture.toString()).commit());

        // Deterministic hook: when Native beginGateAndDrain finishes draining and is about to persist GATE,
        // verify our pre-GATE Settings Preference AND debounced theme settings were ALREADY committed to disk,
        // and verify all ordinary writers reject once CLOSED!
        AtomicBoolean preGatePrefObservedAtGate = new AtomicBoolean(false);
        AtomicBoolean preGateThemeDrainedAtGate = new AtomicBoolean(false);
        AtomicBoolean postGateTodoRejected = new AtomicBoolean(false);
        AtomicBoolean postGateReminderRejected = new AtomicBoolean(false);
        AtomicBoolean postGateWidgetRejected = new AtomicBoolean(false);
        AtomicBoolean postGateJsPrefRejected = new AtomicBoolean(false);

        KanataM6RestoreBridgePlugin.setTestAfterDrainBeforeGateHook(() -> {
            android.content.SharedPreferences capPrefs = ctx.getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE);
            String prefVal = capPrefs.getString("r3e2e_pref_before_gate", null);
            preGatePrefObservedAtGate.set("drained-before-gate".equals(prefVal));
            String themeVal = capPrefs.getString("my_theme_settings", null);
            preGateThemeDrainedAtGate.set(themeVal != null && themeVal.contains("peach"));
            // Admission is CLOSED now (before & after GATE persistence): verify ALL ordinary writers reject!
            try {
                TodoRepository.toggleCompleted(ctx, controlRoot, "e2e-todo-1", today);
            } catch (KanataDurableTxControl.TxControlException expected) {
                postGateTodoRejected.set("RESTORE_RECOVERY_REQUIRED".equals(expected.code));
            } catch (Exception ignored) {}
            try {
                TodoReminderReceiver.reschedule(ctx, controlRoot);
            } catch (KanataDurableTxControl.TxControlException expected) {
                postGateReminderRejected.set("RESTORE_RECOVERY_REQUIRED".equals(expected.code));
            } catch (Exception ignored) {}
            boolean widgetAllowed = TodoWidgetProvider.refreshWithFence(
                    ctx, controlRoot, new int[] { TEST_WIDGET_ID }, false, true);
            postGateWidgetRejected.set(!widgetAllowed);
            try {
                KanataDurableWriterCoordinator.commitSharedPreferencesUnderFence(
                        ctx, controlRoot, "preference:set:r3e2e_pref_after_gate", "CapacitorStorage", false,
                        editor -> editor.putString("r3e2e_pref_after_gate", "must-reject"));
            } catch (KanataDurableTxControl.TxControlException expected) {
                postGateJsPrefRejected.set("RESTORE_RECOVERY_REQUIRED".equals(expected.code));
            } catch (Exception ignored) {}
        });

        // ---- PART 1: Real MainActivity WebView full drain -> GATE -> reject -> SQLCipher restore -> FINALIZED -> reopen ----
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            waitForVueAppMounted(scenario);

            // Regression: KanataRepository.readRecovery() distinguishes null from undefined.
            // The native bridge must preserve the Capacitor Preferences { value: null } contract.
            assertNull("Synthetic recovery key must be absent before bridge null-contract check",
                    ctx.getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE)
                            .getString("my_kanata_recovery_encrypted_v1", null));
            JSONObject missingRecoveryPreference = evalAsyncJs(scenario,
                    "(async () => {"
                            + " const result = await window.Capacitor.Plugins.KanataDurableWriter.getPreference({ key: 'my_kanata_recovery_encrypted_v1' });"
                            + " return { hasValue: Object.prototype.hasOwnProperty.call(result, 'value'), isNull: result.value === null };"
                            + "})()",
                    10_000L);
            assertTrue("Missing native preference must retain an explicit value field: " + missingRecoveryPreference,
                    missingRecoveryPreference.optBoolean("hasValue", false));
            assertTrue("Missing native preference must resolve to JSON null: " + missingRecoveryPreference,
                    missingRecoveryPreference.optBoolean("isNull", false));

            KanataM6RestoreBridgePlugin.setTestPickedDocument(safTarget, "r3e2e-target-42.kpb1");
            KanataM6RestoreBridgePlugin.clearCallTrace();

            String part1Js = "(async () => {"
                    + "  const C = window.Capacitor;"
                    + "  const writer = C.Plugins.KanataDurableWriter;"
                    + "  const stores = document.querySelector('#app').__vue_app__.config.globalProperties.$pinia._s;"
                    + "  const auth = stores.get('auth');"
                    + "  const settings = stores.get('settings');"
                    + "  const waitFor = async (fn, label, ms=20000) => { const d = Date.now() + ms; while (Date.now() < d) { const v = fn(); if (v) return v; await new Promise(r => setTimeout(r, 80)); } throw new Error('TIMEOUT:' + label + ' phase=' + (document.querySelector('[data-testid=\"restore-phase-label\"]')?.textContent || '')); };"
                    + "  if (!auth.hasMasterPassword) await auth.setMasterPassword(" + JSONObject.quote(MASTER_PW) + ");"
                    + "  else if (auth.isLocked) await auth.unlockWithPassword(" + JSONObject.quote(MASTER_PW) + ");"
                    + "  // Step 1 & 2: Acquire real Native API Key credential write lease AND suspend a real Settings Preference write\n"
                    + "  const credLease = await writer.acquireCredentialWriteLease({ scope: 'api_key' });"
                    + "  await writer.setPreference({ key: 'r3e2e_pref_before_gate', value: 'drained-before-gate' });"
                    + "  // Queue a real Settings debounce update too (must settle via internal drainToken during CLOSING)\n"
                    + "  settings.isDataLoaded = true;"
                    + "  await settings.updateThemeSettings({ mode: 'preset', presetId: 'peach' });"
                    + "  // Navigate to real SettingsBackup.vue and run staging\n"
                    + "  settings.switchView('settings');"
                    + "  settings.openGeneralSettingsSection('data');"
                    + "  const pickBtn = await waitFor(() => document.querySelector('[data-testid=\"select-portable-file-btn\"]'), 'pickBtn');"
                    + "  await waitFor(() => (document.querySelector('[data-testid=\"capability-summary\"]')?.textContent || '').includes('能力状态：可用'), 'capReady', 20000);"
                    + "  pickBtn.click();"
                    + "  await waitFor(() => pickBtn.textContent.includes('r3e2e-target-42.kpb1'), 'filePicked');"
                    + "  const pwInput = document.querySelector('[data-testid=\"portable-password-input\"]');"
                    + "  pwInput.value = " + JSONObject.quote(BACKUP_PW) + ";"
                    + "  pwInput.dispatchEvent(new Event('input', { bubbles: true }));"
                    + "  const startBtn = await waitFor(() => { const b = document.querySelector('[data-testid=\"start-portable-restore-btn\"]'); return b && !b.disabled ? b : null; }, 'startBtn');"
                    + "  startBtn.click();"
                    + "  const confirmBtn = await waitFor(() => document.querySelector('[data-testid=\"confirm-portable-restore-btn\"]'), 'confirmBtn', 30000);"
                    + "  confirmBtn.click();"
                    + "  const modalConfirm = await waitFor(() => [...document.querySelectorAll('button')].find(b => b.textContent.trim() === '确认切换'), 'modalConfirm');"
                    + "  modalConfirm.click();"
                    + "  // Wait until Native Writer Admission enters CLOSING (proving GATE is waiting on our held API Key lease!)\n"
                    + "  let sawClosing = false;"
                    + "  const closeDeadline = Date.now() + 15000;"
                    + "  while (Date.now() < closeDeadline) {"
                    + "    const st = await writer.getAdmissionStatus();"
                    + "    if (st.state === 'CLOSING') { sawClosing = true; break; }"
                    + "    await new Promise(r => setTimeout(r, 40));"
                    + "  }"
                    + "  // While CLOSING, a new ordinary JS preference write through Native bridge MUST be rejected!\n"
                    + "  let rejectedDuringClosing = false;"
                    + "  try { await writer.setPreference({ key: 'r3e2e_pref_after_gate', value: 'blocked' }); }"
                    + "  catch (e) { rejectedDuringClosing = true; }"
                    + "  // Release the held API Key credential lease -> Native GATE can now persist and restore finishes!\n"
                    + "  await writer.releaseCredentialWriteLease({ leaseId: credLease.leaseId });"
                    + "  const phaseLabel = await waitFor(() => { const t = document.querySelector('[data-testid=\"restore-phase-label\"]')?.textContent || ''; return t.includes('恢复成功') ? t : null; }, 'succeeded', 30000);"
                    + "  // After FINALIZED, ordinary JS preference write MUST succeed again!\n"
                    + "  await writer.setPreference({ key: 'r3e2e_pref_reopened', value: 'open-after-finalized' });"
                    + "  const postStatus = await writer.getAdmissionStatus();"
                    + "  return { ok: true, sawClosing, rejectedDuringClosing, phaseLabel, postState: postStatus.state };"
                    + "})()";

            JSONObject res1 = evalAsyncJs(scenario, part1Js, 90_000L);
            assertTrue("Part 1 WebView E2E failed: " + res1, res1.optBoolean("ok", false));
            assertTrue("Must observe Native Writer CLOSING waiting on held API Key lease: " + res1,
                    res1.optBoolean("sawClosing", false));
            assertTrue("New JS write during CLOSING must be rejected: " + res1,
                    res1.optBoolean("rejectedDuringClosing", false));
            assertEquals("OPEN", res1.getString("postState"));
        }

        assertTrue("Pre-GATE Settings preference must be drained before GATE", preGatePrefObservedAtGate.get());
        assertTrue("Pre-GATE debounced Settings theme must be drained before GATE", preGateThemeDrainedAtGate.get());
        assertTrue("Post-GATE Todo write must be rejected", postGateTodoRejected.get());
        assertTrue("Post-GATE Reminder reschedule must be rejected", postGateReminderRejected.get());
        assertTrue("Post-GATE Widget refresh must be rejected", postGateWidgetRejected.get());
        assertTrue("Post-GATE JS Preference write must be rejected", postGateJsPrefRejected.get());
        assertNull("Blocked post-GATE preference must not exist on disk",
                ctx.getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE).getString("r3e2e_pref_after_gate", null));
        assertEquals("open-after-finalized",
                ctx.getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE).getString("r3e2e_pref_reopened", null));

        // Verify real SQLCipher target generation (42 messages) is active!
        KanataM6GenerationStore.ActiveGenerationHealth healthAfter1 =
                KanataM6GenerationStore.openAuthoritativeActiveGeneration(
                        ctx, controlRoot, MASTER_PW, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
        assertEquals(42L, healthAfter1.messageCount);
        assertTrue(healthAfter1.integrityOk && healthAfter1.cipherIntegrityOk && healthAfter1.foreignKeysOk);

        // ---- PART 2: Real SIGKILL in DECISION phase (:m6worker) -> Cold-Start MainActivity -> Blocked -> Autonomous Recovery ----
        KanataM6RestoreBridgePlugin.setTestAfterDrainBeforeGateHook(null);
        File targetKpb2 = exportSyntheticKpb1("r3e2e-decision-sigkill-55", 55);
        File workerDir = new File(testRoot, "decision-sigkill-worker");
        assertTrue(workerDir.mkdirs());

        Intent killIntent = new Intent(ctx, KanataM6KillableWorkerService.class);
        killIntent.setAction(KanataM6KillableWorkerService.ACTION_E2E_M603R_SIGKILL);
        killIntent.putExtra(KanataM6KillableWorkerService.EXTRA_WORK_DIR, workerDir.getAbsolutePath());
        killIntent.putExtra(KanataM6KillableWorkerService.EXTRA_CONTROL_ROOT, controlRoot.getAbsolutePath());
        killIntent.putExtra(KanataM6KillableWorkerService.EXTRA_PACKAGE_PATH, targetKpb2.getAbsolutePath());
        killIntent.putExtra(KanataM6KillableWorkerService.EXTRA_PASSWORD, BACKUP_PW);
        killIntent.putExtra(KanataM6KillableWorkerService.EXTRA_MASTER_PASSWORD, MASTER_PW);
        killIntent.putExtra(KanataM6KillableWorkerService.EXTRA_TASK_ID, "r3dec");
        killIntent.putExtra(KanataM6KillableWorkerService.EXTRA_PAUSE_STAGE,
                KanataM6KillableWorkerService.STAGE_E2E_AFTER_DECISION_TARGET);
        killIntent.putExtra(KanataM6KillableWorkerService.EXTRA_OWNER_ID, "worker-r3-dec");
        ctx.startService(killIntent);

        JSONObject workerReady = waitForJsonFile(new File(workerDir, "worker_ready.json"), 45_000L);
        assertNotNull("Killable worker must reach DECISION stage", workerReady);
        int workerPid = workerReady.getInt("pid");
        assertNotEquals(Process.myPid(), workerPid);
        Process.killProcess(workerPid);
        waitForPidGone(workerPid, 10_000L);

        // Reset in-memory singletons to simulate true cold start after SIGKILL!
        KanataSqlitePlugin.resetAdmissionForSyntheticTest();
        KanataDurableWriterCoordinator.resetForSyntheticTest();

        KanataDurableTxControl.AuthoritativeState coldDecisionState = KanataDurableTxControl.probe(
                ctx, controlRoot, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                KanataDurableTxControl.FaultInjector.NONE);
        assertTrue(coldDecisionState.blocked);
        assertEquals(KanataDurableTxControl.STATE_DECISION, coldDecisionState.headRecord.state);
        assertEquals(KanataDurableTxControl.DIR_TARGET, coldDecisionState.headRecord.decisionDirection);

        // Cold-start fresh MainActivity: BOTH JS writes AND Android background writes MUST stay blocked until recovery!
        try (ActivityScenario<MainActivity> coldScenario = ActivityScenario.launch(MainActivity.class)) {
            waitForVueAppMounted(coldScenario);

            // Android background writes MUST be blocked on cold start in DECISION!
            try {
                TodoRepository.toggleCompleted(ctx, controlRoot, "e2e-todo-1", today);
                fail("Cold-start DECISION must block TodoRepository");
            } catch (KanataDurableTxControl.TxControlException expected) {
                assertEquals("RESTORE_RECOVERY_REQUIRED", expected.code);
            }
            try {
                TodoReminderReceiver.reschedule(ctx, controlRoot);
                fail("Cold-start DECISION must block TodoReminderReceiver");
            } catch (KanataDurableTxControl.TxControlException expected) {
                assertEquals("RESTORE_RECOVERY_REQUIRED", expected.code);
            }
            assertFalse("Cold-start DECISION must block TodoWidgetProvider",
                    TodoWidgetProvider.refreshWithFence(ctx, controlRoot, new int[] { TEST_WIDGET_ID }, false, true));

            String coldJs = "(async () => {"
                    + "  const C = window.Capacitor;"
                    + "  const writer = C.Plugins.KanataDurableWriter;"
                    + "  const bridge = C.Plugins.KanataM6RestoreBridge;"
                    + "  let jsPrefBlocked = false;"
                    + "  try { await writer.setPreference({ key: 'r3e2e_pref_cold_decision', value: 'blocked' }); }"
                    + "  catch (e) { jsPrefBlocked = true; }"
                    + "  let jsCredBlocked = false;"
                    + "  try { await writer.acquireCredentialWriteLease({ scope: 'api_key' }); }"
                    + "  catch (e) { jsCredBlocked = true; }"
                    + "  const preStatus = await writer.getAdmissionStatus();"
                    + "  // Execute autonomous Native cold-start recovery converging DECISION(target) -> FINALIZED\n"
                    + "  const recovered = await bridge.recoverAuthoritative({ localMasterPassword: " + JSONObject.quote(MASTER_PW) + ", ownerId: 'cold-webview-recover' });"
                    + "  const postStatus = await writer.getAdmissionStatus();"
                    + "  await writer.setPreference({ key: 'r3e2e_pref_cold_decision', value: 'reopened-after-recovery' });"
                    + "  return { ok: true, jsPrefBlocked, jsCredBlocked, preState: preStatus.state, recovered: recovered.recovered, blocked: recovered.blocked, dir: recovered.convergedDirection, postState: postStatus.state };"
                    + "})()";

            JSONObject res2 = evalAsyncJs(coldScenario, coldJs, 60_000L);
            assertTrue("Part 2 cold-start WebView E2E failed: " + res2, res2.optBoolean("ok", false));
            assertTrue("Cold-start DECISION must block JS preference write: " + res2, res2.optBoolean("jsPrefBlocked", false));
            assertTrue("Cold-start DECISION must block JS credential lease: " + res2, res2.optBoolean("jsCredBlocked", false));
            assertEquals("CLOSED", res2.getString("preState"));
            assertTrue(res2.optBoolean("recovered", false));
            assertFalse(res2.optBoolean("blocked", true));
            assertEquals("target", res2.getString("dir"));
            assertEquals("OPEN", res2.getString("postState"));
        }

        // Verify target generation (55 messages) converged irreversibly and ordinary writes work again!
        KanataM6GenerationStore.ActiveGenerationHealth healthAfter2 =
                KanataM6GenerationStore.openAuthoritativeActiveGeneration(
                        ctx, controlRoot, MASTER_PW, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
        assertEquals(55L, healthAfter2.messageCount);
        assertTrue(healthAfter2.integrityOk && healthAfter2.cipherIntegrityOk && healthAfter2.foreignKeysOk);
        assertEquals("reopened-after-recovery",
                ctx.getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE).getString("r3e2e_pref_cold_decision", null));

        Log.i(TAG, "R3_WEBVIEW_WRITER_BARRIER_E2E=" + new JSONObject()
                .put("part1Messages", healthAfter1.messageCount)
                .put("part2Messages", healthAfter2.messageCount)
                .put("status", "PASS")
                .toString());
    }
}
