package com.yubin.formyself;

import static org.junit.Assert.*;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.system.Os;
import android.system.StructStat;
import android.util.Log;
import android.widget.RemoteViewsService;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.security.KeyStore;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * KANATA M6-03 R03-03 Deterministic Android Background Writer Barrier Verification Suite (AND-01 ~ AND-18).
 *
 * Zero Thread.sleep usage: all race conditions and linearizability checks use CountDownLatch,
 * CyclicBarrier, and deterministic synthetic WriterTestHook callbacks.
 */
@RunWith(AndroidJUnit4.class)
public class KanataM603R3BackgroundWriterBarrierTest {
    private static final String TAG = "KanataM603R3Bg";
    private static final String MASTER_PW = "Synthetic-M603R3Bg-Master!";
    private static final int TEST_WIDGET_ID = -77331;

    private Context ctx;
    private File testRoot;
    private File controlRoot;
    private String hmacAlias;
    private String aeadAlias;
    private KanataM6PortableCatalog catalog;
    private final List<String> createdAliases = new ArrayList<>();
    private String savedTodoBackup;

    @Before
    public void setUp() throws Exception {
        System.loadLibrary("sqlcipher");
        ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.yubin.formyself.m2qa", ctx.getPackageName());
        catalog = KanataM6PortableCatalog.load(ctx);

        savedTodoBackup = ctx.getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE)
                .getString(TodoRepository.KEY, null);

        String runId = "m603r3bg-" + UUID.randomUUID().toString().substring(0, 8);
        testRoot = new File(ctx.getNoBackupFilesDir(), runId);
        assertTrue(testRoot.mkdirs());
        controlRoot = new File(testRoot, "tx-control");
        hmacAlias = "com.yubin.formyself.r3bg.hmac." + runId;
        aeadAlias = "com.yubin.formyself.r3bg.aead." + runId;
        createdAliases.add(hmacAlias);
        createdAliases.add(aeadAlias);

        cleanLegacyArtifacts();
        cleanWidgetAndReminderPrefs();
        KanataM6RestoreBridgePlugin.setTestAfterDrainBeforeGateHook(null);
        KanataM6RestoreBridgePlugin.setTestGateFaultInjector(KanataDurableTxControl.FaultInjector.NONE);
        KanataM6RestoreBridgePlugin.setTestControlRootOverride(controlRoot);
    }

    @After
    public void tearDown() {
        KanataDurableWriterCoordinator.resetForSyntheticTest();
        KanataM6RestoreBridgePlugin.setTestAfterDrainBeforeGateHook(null);
        KanataM6RestoreBridgePlugin.setTestGateFaultInjector(KanataDurableTxControl.FaultInjector.NONE);
        KanataM6RestoreBridgePlugin.setTestControlRootOverride(null);
        KanataSqlitePlugin.resetAdmissionForSyntheticTest();
        cleanLegacyArtifacts();
        cleanWidgetAndReminderPrefs();
        SharedPreferences.Editor ed = ctx.getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE).edit();
        if (savedTodoBackup == null) ed.remove(TodoRepository.KEY);
        else ed.putString(TodoRepository.KEY, savedTodoBackup);
        ed.remove("r3bg_test_pref").commit();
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
                "restore-v1.enc.commit", "restore-v1.enc.tmp"
        }) {
            new File(dir, name).delete();
        }
    }

    private void cleanWidgetAndReminderPrefs() {
        ctx.getSharedPreferences("TodoWidgetDisplay", Context.MODE_PRIVATE).edit()
                .remove("initialized-" + TEST_WIDGET_ID)
                .remove("layout-version-" + TEST_WIDGET_ID)
                .remove("ratio-" + TEST_WIDGET_ID)
                .remove("spacing-width-" + TEST_WIDGET_ID)
                .remove("spacing-height-" + TEST_WIDGET_ID)
                .remove("spacing-landscape-" + TEST_WIDGET_ID)
                .remove("spacing-reference-" + TEST_WIDGET_ID)
                .commit();
        ctx.getSharedPreferences("TodoReminders", Context.MODE_PRIVATE).edit()
                .remove("ids")
                .commit();
    }

    private static void deleteQuiet(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteQuiet(k);
        }
        f.delete();
    }

    private KanataDurableTxControl.AuthoritativeState seedInitializedControlRoot(String genId) throws Exception {
        KanataDurableTxControl.GenerationRegistration initGen =
                KanataM6GenerationStore.createInitialGenerationWithPopulator(
                        controlRoot, genId, MASTER_PW,
                        (dbFile, rawKey) -> KanataM6SyntheticDataset.populateUniformDataset(dbFile, rawKey, catalog, 5));
        KanataM6GenerationStore.installRecoveryVerifier(controlRoot, MASTER_PW);
        KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.initializeControlRoot(
                ctx, controlRoot, hmacAlias, aeadAlias, initGen.generationId, initGen,
                KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                KanataDurableTxControl.FaultInjector.NONE);
        assertFalse(st.blocked);
        return st;
    }

    private JSONObject seedTodoFixture(long revision) throws Exception {
        String today = TodoRepository.today();
        String futureTime = new SimpleDateFormat("HH:mm", Locale.US)
                .format(new Date(System.currentTimeMillis() + 600_000L));
        JSONObject fixture = new JSONObject()
                .put("version", 1)
                .put("revision", revision)
                .put("tasks", new JSONArray().put(new JSONObject()
                        .put("id", "bg-task-1")
                        .put("title", "Background Barrier Task")
                        .put("startDate", today)
                        .put("time", futureTime)
                        .put("reminder", true)
                        .put("createdAt", 1L)
                        .put("recurrence", new JSONObject().put("type", "none"))))
                .put("overrides", new JSONArray())
                .put("completions", new JSONArray());
        assertTrue(ctx.getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE)
                .edit().putString(TodoRepository.KEY, fixture.toString()).commit());
        return fixture;
    }

    private KanataDurableTxControl.ControlRecord enterGate(KanataDurableTxControl.AuthoritativeState st, String txnId) throws Exception {
        return KanataM6RestoreBridgePlugin.executeBeginGateAndDrain(
                ctx, controlRoot, txnId, "test-gate-owner", st.headRecord.epoch + 1L,
                st.headRecord.sequence, st.headRecord.recordDigest, "",
                KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                KanataDurableTxControl.FaultInjector.NONE);
    }

    private Bundle validWidgetOptions() {
        Bundle b = new Bundle();
        b.putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 240);
        b.putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 300);
        return b;
    }

    /**
     * AND-01 + AND-02 + AND-03:
     * Deterministic race between an in-flight Native writer holding a lease and GATE establishment
     * (in-flight completes before GATE persists; new write during CLOSING/GATE is rejected;
     * rejected Todo writes leave revision and JSON unchanged).
     */
    @Test
    public void and01_02_03_ordinaryWriterRaceLinearizationAndPostGateTodoProtection() throws Exception {
        KanataDurableTxControl.AuthoritativeState st = seedInitializedControlRoot("gen-and01");
        seedTodoFixture(0L);

        CountDownLatch writerInsideLease = new CountDownLatch(1);
        CountDownLatch releaseWriter = new CountDownLatch(1);
        AtomicBoolean gateFinishedBeforeWriter = new AtomicBoolean(false);
        AtomicBoolean writerFinished = new AtomicBoolean(false);

        KanataDurableWriterCoordinator.setTestHookForSyntheticTest(new KanataDurableWriterCoordinator.WriterTestHook() {
            @Override
            public void onWriterHoldingLease(String scope) {
                if ("preference:set:r3bg_test_pref".equals(scope)) {
                    writerInsideLease.countDown();
                    try {
                        assertTrue("Release signal timed out", releaseWriter.await(15, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
        });

        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            // 1) Start an ordinary commit-backed preference write that holds a Native WriterLease.
            Future<?> inFlightWriter = pool.submit(() -> {
                try {
                    KanataDurableWriterCoordinator.commitSharedPreferencesUnderFence(
                            ctx, controlRoot, "preference:set:r3bg_test_pref", "CapacitorStorage", false,
                            editor -> editor.putString("r3bg_test_pref", "committed-before-gate"));
                    writerFinished.set(true);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });

            assertTrue("In-flight writer must reach lease", writerInsideLease.await(10, TimeUnit.SECONDS));

            // 2) Start GATE while in-flight writer holds lease -> GATE MUST wait for drain!
            Future<KanataDurableTxControl.ControlRecord> gateFuture = pool.submit(() -> {
                KanataDurableTxControl.ControlRecord rec = enterGate(st, "txn-and01");
                if (!writerFinished.get()) gateFinishedBeforeWriter.set(true);
                return rec;
            });

            // Wait deterministically until coordinator enters CLOSING (no sleep: spin on state with bounded deadline)
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (KanataDurableWriterCoordinator.getAdmissionState() != KanataDurableWriterCoordinator.AdmissionState.CLOSING) {
                assertTrue("Timed out waiting for CLOSING", System.nanoTime() < deadline);
                Thread.yield();
            }

            // 3) While CLOSING, a NEW ordinary write MUST be rejected immediately!
            try {
                KanataDurableWriterCoordinator.commitSharedPreferencesUnderFence(
                        ctx, controlRoot, "preference:set:r3bg_blocked_closing", "CapacitorStorage", false,
                        editor -> editor.putString("r3bg_blocked_closing", "must-not-write"));
                fail("New ordinary write during CLOSING must fail");
            } catch (KanataDurableTxControl.TxControlException expected) {
                assertEquals("RESTORE_RECOVERY_REQUIRED", expected.code);
            }

            // 4) Release in-flight writer -> writer commits BEFORE GATE persists!
            releaseWriter.countDown();
            inFlightWriter.get(15, TimeUnit.SECONDS);
            KanataDurableTxControl.ControlRecord gated = gateFuture.get(15, TimeUnit.SECONDS);
            assertEquals(KanataDurableTxControl.STATE_GATE, gated.state);
            assertFalse("GATE must NOT persist before in-flight writer finishes", gateFinishedBeforeWriter.get());
            assertEquals("committed-before-gate",
                    ctx.getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE).getString("r3bg_test_pref", null));
            assertNull(ctx.getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE).getString("r3bg_blocked_closing", null));

            // AND-02 & AND-03: After GATE persists, ALL TodoRepository writes are rejected and revision stays 0!
            JSONObject nextTodo = new JSONObject(TodoRepository.read(ctx).toString()).put("revision", 1L);
            try {
                TodoRepository.compareAndSet(ctx, controlRoot, 0L, nextTodo);
                fail("TodoRepository.compareAndSet must fail under GATE");
            } catch (KanataDurableTxControl.TxControlException expected) {
                assertEquals("RESTORE_RECOVERY_REQUIRED", expected.code);
            }
            try {
                TodoRepository.toggleCompleted(ctx, controlRoot, "bg-task-1", TodoRepository.today());
                fail("TodoRepository.toggleCompleted must fail under GATE");
            } catch (KanataDurableTxControl.TxControlException expected) {
                assertEquals("RESTORE_RECOVERY_REQUIRED", expected.code);
            }
            try {
                TodoRepository.setCompleted(ctx, controlRoot, "bg-task-1", TodoRepository.today(), true);
                fail("TodoRepository.setCompleted must fail under GATE");
            } catch (KanataDurableTxControl.TxControlException expected) {
                assertEquals("RESTORE_RECOVERY_REQUIRED", expected.code);
            }

            JSONObject afterTodo = TodoRepository.read(ctx);
            assertEquals("Todo revision must NOT increment on rejected writes", 0L, afterTodo.optLong("revision"));
            assertEquals(0, afterTodo.getJSONArray("completions").length());
        } finally {
            KanataDurableWriterCoordinator.setTestHookForSyntheticTest(null);
            pool.shutdownNow();
        }
        Log.i(TAG, "AND01_02_03=PASS");
    }

    /**
     * AND-04 + AND-05:
     * TodoReminderReceiver in-flight drain before GATE, safe post-GATE rejection, and reschedule zero lockless writes.
     */
    @Test
    public void and04_05_reminderReceiverInFlightDrainAndRescheduleFence() throws Exception {
        KanataDurableTxControl.AuthoritativeState st = seedInitializedControlRoot("gen-and04");
        seedTodoFixture(0L);

        CountDownLatch receiverHoldingLease = new CountDownLatch(1);
        CountDownLatch releaseReceiver = new CountDownLatch(1);
        AtomicBoolean receiverCompleted = new AtomicBoolean(false);
        AtomicBoolean gateBeforeReceiver = new AtomicBoolean(false);

        KanataDurableWriterCoordinator.setTestHookForSyntheticTest(new KanataDurableWriterCoordinator.WriterTestHook() {
            @Override
            public void onWriterHoldingLease(String scope) {
                if ("todo_reminder:reschedule_commit".equals(scope)) {
                    receiverHoldingLease.countDown();
                    try {
                        assertTrue(releaseReceiver.await(15, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
        });

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Intent reminderIntent = new Intent(ctx, TodoReminderReceiver.class)
                    .setAction("com.yubin.formyself.TODO_REMINDER")
                    .putExtra("taskId", "bg-task-1")
                    .putExtra("date", TodoRepository.today());

            Future<Boolean> receiverFuture = pool.submit(() -> {
                boolean ok = TodoReminderReceiver.handleReceiveSync(ctx, reminderIntent, controlRoot);
                receiverCompleted.set(ok);
                return ok;
            });

            assertTrue(receiverHoldingLease.await(10, TimeUnit.SECONDS));

            Future<KanataDurableTxControl.ControlRecord> gateFuture = pool.submit(() -> {
                KanataDurableTxControl.ControlRecord rec = enterGate(st, "txn-and04");
                if (!receiverCompleted.get()) gateBeforeReceiver.set(true);
                return rec;
            });

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (KanataDurableWriterCoordinator.getAdmissionState() != KanataDurableWriterCoordinator.AdmissionState.CLOSING) {
                assertTrue(System.nanoTime() < deadline);
                Thread.yield();
            }

            releaseReceiver.countDown();
            assertTrue("In-flight receiver must finish cleanly before GATE", receiverFuture.get(15, TimeUnit.SECONDS));
            KanataDurableTxControl.ControlRecord gated = gateFuture.get(15, TimeUnit.SECONDS);
            assertEquals(KanataDurableTxControl.STATE_GATE, gated.state);
            assertFalse("GATE must wait for in-flight TodoReminderReceiver", gateBeforeReceiver.get());

            // Clear ids sentinel to verify post-GATE receiver / reschedule CANNOT write TodoReminders/ids!
            ctx.getSharedPreferences("TodoReminders", Context.MODE_PRIVATE).edit()
                    .putStringSet("ids", Collections.singleton("sentinel-before-gate")).commit();

            // Post-GATE handleReceiveSync -> safely returns false with zero writes!
            assertFalse(TodoReminderReceiver.handleReceiveSync(ctx, reminderIntent, controlRoot));

            // AND-05: Direct reschedule() under GATE -> throws RESTORE_RECOVERY_REQUIRED, zero lockless write!
            try {
                TodoReminderReceiver.reschedule(ctx, controlRoot);
                fail("TodoReminderReceiver.reschedule must fail under GATE");
            } catch (KanataDurableTxControl.TxControlException expected) {
                assertEquals("RESTORE_RECOVERY_REQUIRED", expected.code);
            }
            Set<String> afterIds = ctx.getSharedPreferences("TodoReminders", Context.MODE_PRIVATE)
                    .getStringSet("ids", Collections.emptySet());
            assertEquals(Collections.singleton("sentinel-before-gate"), afterIds);
        } finally {
            KanataDurableWriterCoordinator.setTestHookForSyntheticTest(null);
            pool.shutdownNow();
        }
        Log.i(TAG, "AND04_05=PASS");
    }

    /**
     * AND-06 + AND-07 + AND-08 + AND-09:
     * TodoWidgetProvider, TodoWidgetAnimation, TodoWidgetSpacing, and TodoWidgetService all obey Native fence.
     */
    @Test
    public void and06_07_08_09_widgetProviderAnimationSpacingAndServiceObeyFence() throws Exception {
        KanataDurableTxControl.AuthoritativeState st = seedInitializedControlRoot("gen-and06");
        seedTodoFixture(0L);

        // Positive control BEFORE GATE (proves AND-09 TodoWidgetService truly persists spacing when OPEN!)
        final int positiveWidgetId = TEST_WIDGET_ID + 1;
        SharedPreferences displayPrefs = ctx.getSharedPreferences("TodoWidgetDisplay", Context.MODE_PRIVATE);
        displayPrefs.edit()
                .remove("spacing-width-" + positiveWidgetId)
                .remove("spacing-height-" + positiveWidgetId)
                .remove("spacing-landscape-" + positiveWidgetId)
                .remove("spacing-reference-" + positiveWidgetId)
                .commit();
        TodoWidgetService positiveService = createTestWidgetService(validWidgetOptions());
        RemoteViewsService.RemoteViewsFactory positiveFactory = positiveService.onGetViewFactory(
                new Intent().putExtra(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_ID, positiveWidgetId));
        positiveFactory.onDataSetChanged();
        assertTrue("Positive control: TodoWidgetService MUST persist spacing while OPEN",
                displayPrefs.contains("spacing-width-" + positiveWidgetId));
        displayPrefs.edit()
                .remove("spacing-width-" + positiveWidgetId)
                .remove("spacing-height-" + positiveWidgetId)
                .remove("spacing-landscape-" + positiveWidgetId)
                .remove("spacing-reference-" + positiveWidgetId)
                .commit();

        // Persist GATE
        KanataDurableTxControl.ControlRecord gated = enterGate(st, "txn-and06");
        assertEquals(KanataDurableTxControl.STATE_GATE, gated.state);

        assertFalse(displayPrefs.contains("initialized-" + TEST_WIDGET_ID));
        assertFalse(displayPrefs.contains("ratio-" + TEST_WIDGET_ID));
        assertFalse(displayPrefs.contains("spacing-width-" + TEST_WIDGET_ID));

        // AND-06: TodoWidgetProvider.refreshWithFence obeys fence and writes NOTHING to TodoWidgetDisplay!
        assertFalse("TodoWidgetProvider.refreshWithFence must be rejected under GATE",
                TodoWidgetProvider.refreshWithFence(ctx, controlRoot, new int[] { TEST_WIDGET_ID }, false, true));
        assertFalse(displayPrefs.contains("initialized-" + TEST_WIDGET_ID));
        assertFalse(displayPrefs.contains("layout-version-" + TEST_WIDGET_ID));

        // AND-07: TodoWidgetAnimation startBatchChecked / executeTickOnce (with genuine active transition) / forgetChecked obey fence!
        Map<Integer, Double> starts = new HashMap<>();
        starts.put(TEST_WIDGET_ID, 0.25);
        try {
            TodoWidgetAnimation.startBatchChecked(ctx, controlRoot, starts, 0.75, false);
            fail("TodoWidgetAnimation.startBatchChecked must fail under GATE");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("RESTORE_RECOVERY_REQUIRED", expected.code);
        }
        assertFalse(displayPrefs.contains("ratio-" + TEST_WIDGET_ID));

        // Seed a genuine active transition that would otherwise finish & persist ratio, then verify executeTickOnce is fenced!
        TodoWidgetAnimation.seedActiveTransitionForSyntheticTest(TEST_WIDGET_ID, 0.25, 0.90);
        assertTrue("Active transition must be present before executeTickOnce fence test",
                TodoWidgetAnimation.hasActiveTransitionForSyntheticTest(TEST_WIDGET_ID));
        assertFalse("executeTickOnce must be rejected under GATE", TodoWidgetAnimation.executeTickOnce(ctx, controlRoot));
        assertFalse("executeTickOnce must clear active transition when fenced",
                TodoWidgetAnimation.hasActiveTransitionForSyntheticTest(TEST_WIDGET_ID));
        assertFalse("executeTickOnce must NOT persist ratio under GATE", displayPrefs.contains("ratio-" + TEST_WIDGET_ID));

        displayPrefs.edit().putString("ratio-" + TEST_WIDGET_ID, "0.5").commit();
        try {
            TodoWidgetAnimation.forgetChecked(ctx, controlRoot, TEST_WIDGET_ID);
            fail("TodoWidgetAnimation.forgetChecked must fail under GATE");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("RESTORE_RECOVERY_REQUIRED", expected.code);
        }
        assertEquals("0.5", displayPrefs.getString("ratio-" + TEST_WIDGET_ID, null));

        // AND-08: TodoWidgetSpacing forWidgetChecked / forWidget / forgetChecked obey fence!
        Bundle opts = validWidgetOptions();
        try {
            TodoWidgetSpacing.forWidgetChecked(ctx, controlRoot, TEST_WIDGET_ID, opts);
            fail("TodoWidgetSpacing.forWidgetChecked must fail under GATE");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("RESTORE_RECOVERY_REQUIRED", expected.code);
        }
        assertFalse(displayPrefs.contains("spacing-width-" + TEST_WIDGET_ID));

        // Non-throwing forWidget returns in-memory layout without polluting disk!
        TodoWidgetSpacing spacing = TodoWidgetSpacing.forWidget(ctx, controlRoot, TEST_WIDGET_ID, opts);
        assertNotNull(spacing);
        assertFalse("forWidget must NOT write disk under GATE", displayPrefs.contains("spacing-width-" + TEST_WIDGET_ID));

        // AND-09: TodoWidgetService.onGetViewFactory().onDataSetChanged() with REAL valid widget options cannot bypass fence!
        TodoWidgetService fencedService = createTestWidgetService(validWidgetOptions());
        Intent svcIntent = new Intent().putExtra(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_ID, TEST_WIDGET_ID);
        RemoteViewsService.RemoteViewsFactory factory = fencedService.onGetViewFactory(svcIntent);
        factory.onDataSetChanged();
        assertFalse("TodoWidgetService must NOT persist spacing under GATE",
                displayPrefs.contains("spacing-width-" + TEST_WIDGET_ID));
        Log.i(TAG, "AND06_07_08_09=PASS");
    }

    private TodoWidgetService createTestWidgetService(final Bundle widgetOptions) {
        return new TodoWidgetService() {
            @Override
            protected Bundle resolveWidgetOptions(int id) { return widgetOptions; }
            @Override
            public Context getBaseContext() { return ctx; }
            @Override
            public Context getApplicationContext() { return ctx.getApplicationContext(); }
            @Override
            public SharedPreferences getSharedPreferences(String name, int mode) {
                return ctx.getSharedPreferences(name, mode);
            }
            @Override
            public android.content.res.Resources getResources() { return ctx.getResources(); }
            @Override
            public Object getSystemService(String name) { return ctx.getSystemService(name); }
            @Override
            public File getNoBackupFilesDir() { return ctx.getNoBackupFilesDir(); }
            @Override
            public File getFilesDir() { return ctx.getFilesDir(); }
            @Override
            public String getPackageName() { return ctx.getPackageName(); }
        };
    }

    /**
     * AND-10 + AND-11 + AND-12:
     * SharedPreferences commit() failure explicitly fails; WriterLease repeat release is idempotent;
     * Native drain timeout stays Fail-Closed (CLOSED).
     */
    @Test
    public void and10_11_12_commitFailureLeaseIdempotencyAndDrainTimeoutFailClosed() throws Exception {
        seedInitializedControlRoot("gen-and10");
        seedTodoFixture(0L);

        // AND-10: SharedPreferences.commit() failure explicitly throws SHARED_PREFERENCES_COMMIT_FAILED!
        KanataDurableWriterCoordinator.setTestHookForSyntheticTest(new KanataDurableWriterCoordinator.WriterTestHook() {
            @Override
            public boolean shouldFailSharedPreferencesCommit(String prefsName, String scope) {
                return true;
            }
        });
        try {
            try {
                KanataDurableWriterCoordinator.commitSharedPreferencesUnderFence(
                        ctx, controlRoot, "preference:set:fail_key", "CapacitorStorage", false,
                        editor -> editor.putString("fail_key", "bad"));
                fail("Commit failure must throw");
            } catch (KanataDurableTxControl.TxControlException expected) {
                assertEquals("SHARED_PREFERENCES_COMMIT_FAILED", expected.code);
            }
            try {
                TodoReminderReceiver.reschedule(ctx, controlRoot);
                fail("Reschedule commit failure must throw");
            } catch (KanataDurableTxControl.TxControlException expected) {
                assertEquals("SHARED_PREFERENCES_COMMIT_FAILED", expected.code);
            }
            try {
                TodoWidgetSpacing.forWidgetChecked(ctx, controlRoot, TEST_WIDGET_ID, validWidgetOptions());
                fail("Spacing commit failure must throw");
            } catch (KanataDurableTxControl.TxControlException expected) {
                assertEquals("SHARED_PREFERENCES_COMMIT_FAILED", expected.code);
            }
            assertEquals("All leases must be released on commit failure",
                    0, KanataDurableWriterCoordinator.getActiveLeaseCount());
        } finally {
            KanataDurableWriterCoordinator.setTestHookForSyntheticTest(null);
        }

        // AND-11: WriterLease repeated release() and releaseLeaseById() are idempotent!
        KanataDurableWriterCoordinator.WriterLease lease =
                KanataDurableWriterCoordinator.acquireCredentialLease(ctx, controlRoot, "credential:api_key");
        assertEquals(1, KanataDurableWriterCoordinator.getActiveLeaseCount());
        lease.release();
        lease.release();
        lease.close();
        assertFalse(KanataDurableWriterCoordinator.releaseLeaseById(lease.leaseId));
        assertTrue(lease.isReleased());
        assertEquals(0, KanataDurableWriterCoordinator.getActiveLeaseCount());

        // AND-12: Drain timeout keeps coordinator strictly CLOSED (Fail-Closed)!
        KanataDurableWriterCoordinator.WriterLease stuck =
                KanataDurableWriterCoordinator.tryAcquireLease(ctx, controlRoot, "stuck-writer");
        assertNotNull(stuck);
        KanataDurableWriterCoordinator.closeAdmission();
        try {
            KanataDurableWriterCoordinator.awaitInFlightWritersDrained(40L);
            fail("Drain timeout must throw WRITER_DRAIN_TIMEOUT");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("WRITER_DRAIN_TIMEOUT", expected.code);
        }
        assertEquals("Coordinator must stay CLOSED after drain timeout",
                KanataDurableWriterCoordinator.AdmissionState.CLOSED,
                KanataDurableWriterCoordinator.getAdmissionState());
        long fencedEpoch = KanataDurableWriterCoordinator.getBarrierEpoch();
        assertFalse("Closed is not proof of drain while a lease remains",
                KanataDurableWriterCoordinator.isClosedAndDrainedAt(fencedEpoch));
        stuck.release();
        assertEquals(0, KanataDurableWriterCoordinator.getActiveLeaseCount());
        assertTrue("The same epoch may be observed only after the lease is released",
                KanataDurableWriterCoordinator.isClosedAndDrainedAt(fencedEpoch));
        KanataDurableWriterCoordinator.markClosed();
        assertFalse("A later barrier invalidates an older drained observation",
                KanataDurableWriterCoordinator.isClosedAndDrainedAt(fencedEpoch));
        assertTrue(KanataDurableWriterCoordinator.isClosedAndDrainedAt(
                KanataDurableWriterCoordinator.getBarrierEpoch()));
        assertEquals("Releasing stuck lease must NOT auto-reopen CLOSED coordinator",
                KanataDurableWriterCoordinator.AdmissionState.CLOSED,
                KanataDurableWriterCoordinator.getAdmissionState());
        Log.i(TAG, "AND10_11_12=PASS");
    }

    /**
     * AND-13 + AND-14 + AND-15:
     * Cold-start with durable GATE / PREPARED / DECISION on disk rejects all background & bridge writes.
     */
    @Test
    public void and13_14_15_coldStartRejectsBackgroundWritesInGatePreparedAndDecision() throws Exception {
        KanataDurableTxControl.AuthoritativeState st = seedInitializedControlRoot("gen-and13");
        seedTodoFixture(0L);
        KanataDurableTxControl.KeyBackend kb = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;

        // 1) Persist GATE -> simulate cold start (reset in-memory coordinator to UNINITIALIZED!)
        KanataDurableTxControl.ControlRecord gateRec = enterGate(st, "txn-and13");
        assertEquals(KanataDurableTxControl.STATE_GATE, gateRec.state);
        assertColdStartBlocksAllWriters("AND-13 GATE");

        // 2) Persist PREPARED(abortOnly) -> simulate cold start!
        KanataDurableTxControl.ControlRecord prepRec = KanataDurableTxControl.compareAndSetTransition(
                ctx, controlRoot, gateRec.txnId, gateRec.ownerId, gateRec.epoch,
                gateRec.sequence, gateRec.recordDigest,
                KanataDurableTxControl.STATE_PREPARED, KanataDurableTxControl.DIR_NONE,
                true, "", gateRec.previousGeneration, null, gateRec.activeGenerationId,
                "", "", "prepared-cold-test", gateRec.kind, gateRec.scope, gateRec.participants,
                false, 0L, kb, KanataDurableTxControl.FaultInjector.NONE);
        assertEquals(KanataDurableTxControl.STATE_PREPARED, prepRec.state);
        assertColdStartBlocksAllWriters("AND-14 PREPARED");

        // 3) Persist DECISION(previous) -> simulate cold start!
        KanataDurableTxControl.ControlRecord decRec = KanataDurableTxControl.compareAndSetTransition(
                ctx, controlRoot, prepRec.txnId, prepRec.ownerId, prepRec.epoch,
                prepRec.sequence, prepRec.recordDigest,
                KanataDurableTxControl.STATE_DECISION, KanataDurableTxControl.DIR_PREVIOUS,
                true, prepRec.preparedDigest, prepRec.previousGeneration, prepRec.targetGeneration,
                prepRec.previousGeneration.generationId, prepRec.inputDigest, prepRec.payloadId,
                "decided-cold-test", prepRec.kind, prepRec.scope, prepRec.participants,
                false, 0L, kb, KanataDurableTxControl.FaultInjector.NONE);
        assertEquals(KanataDurableTxControl.STATE_DECISION, decRec.state);
        assertColdStartBlocksAllWriters("AND-15 DECISION");
        Log.i(TAG, "AND13_14_15=PASS");
    }

    private void assertColdStartBlocksAllWriters(String stageLabel) throws Exception {
        KanataDurableWriterCoordinator.resetForSyntheticTest();
        assertEquals(KanataDurableWriterCoordinator.AdmissionState.UNINITIALIZED,
                KanataDurableWriterCoordinator.getAdmissionState());

        // First write attempt triggers cold-start authoritative disk probe -> enters CLOSED and rejects!
        try {
            TodoRepository.toggleCompleted(ctx, controlRoot, "bg-task-1", TodoRepository.today());
            fail(stageLabel + ": TodoRepository must reject on cold start");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("RESTORE_RECOVERY_REQUIRED", expected.code);
        }
        assertEquals(KanataDurableWriterCoordinator.AdmissionState.CLOSED,
                KanataDurableWriterCoordinator.getAdmissionState());

        try {
            TodoReminderReceiver.reschedule(ctx, controlRoot);
            fail(stageLabel + ": TodoReminderReceiver.reschedule must reject on cold start");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("RESTORE_RECOVERY_REQUIRED", expected.code);
        }

        assertFalse(stageLabel + ": TodoWidgetProvider must reject on cold start",
                TodoWidgetProvider.refreshWithFence(ctx, controlRoot, new int[] { TEST_WIDGET_ID }, false, true));

        try {
            TodoWidgetSpacing.forWidgetChecked(ctx, controlRoot, TEST_WIDGET_ID, validWidgetOptions());
            fail(stageLabel + ": TodoWidgetSpacing must reject on cold start");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("RESTORE_RECOVERY_REQUIRED", expected.code);
        }

        try {
            KanataDurableWriterCoordinator.acquireCredentialLease(ctx, controlRoot, "credential:api_key");
            fail(stageLabel + ": Credential lease must reject on cold start");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("WRITER_ADMISSION_CLOSED", expected.code);
        }
    }

    /**
     * AND-16 + AND-17 + AND-18:
     * Uninitialized ordinary APK has ZERO side effects; control.lock inode stays stable and is NEVER unlinked;
     * concurrent multi-threaded lock contention completes with ZERO deadlocks.
     */
    @Test
    public void and16_17_18_uninitializedZeroSideEffectsLockInodeAndContentionNoDeadlock() throws Exception {
        // AND-16: Uninitialized ordinary APK (controlRoot does NOT exist!) -> zero side effects!
        File absentRoot = new File(testRoot, "absent-ordinary-apk-control");
        assertFalse(absentRoot.exists());
        KanataM6RestoreBridgePlugin.setTestControlRootOverride(absentRoot);
        seedTodoFixture(0L);

        KanataDurableWriterCoordinator.commitSharedPreferencesUnderFence(
                ctx, absentRoot, "preference:set:r3bg_test_pref", "CapacitorStorage", false,
                editor -> editor.putString("r3bg_test_pref", "ordinary-ok"));
        assertEquals("ordinary-ok",
                ctx.getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE).getString("r3bg_test_pref", null));

        KanataDurableWriterCoordinator.WriterLease credLease =
                KanataDurableWriterCoordinator.acquireCredentialLease(ctx, absentRoot, "credential:api_key");
        assertNotNull(credLease);
        credLease.release();

        JSONObject toggled = TodoRepository.toggleCompleted(ctx, absentRoot, "bg-task-1", TodoRepository.today());
        assertEquals(1L, toggled.optLong("revision"));
        TodoReminderReceiver.reschedule(ctx, absentRoot);
        TodoWidgetSpacing.forWidgetChecked(ctx, absentRoot, TEST_WIDGET_ID, validWidgetOptions());

        assertFalse("Uninitialized ordinary APK must NEVER create control root directory!", absentRoot.exists());

        // AND-17: control.lock inode remains stable and is NEVER unlinked across operations & GATE!
        KanataM6RestoreBridgePlugin.setTestControlRootOverride(controlRoot);
        KanataDurableTxControl.AuthoritativeState st = seedInitializedControlRoot("gen-and17");
        File lockFile = new File(controlRoot, "control.lock");
        assertTrue(lockFile.isFile());
        StructStat statBefore = Os.lstat(lockFile.getPath());

        // AND-18: Multi-threaded lock contention across all background/bridge writers + GATE -> ZERO deadlocks!
        seedTodoFixture(0L);
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            CyclicBarrier startBarrier = new CyclicBarrier(6);
            AtomicInteger completedWorkers = new AtomicInteger(0);
            AtomicReference<Throwable> unexpectedError = new AtomicReference<>(null);

            Runnable prefWorker = () -> {
                try {
                    startBarrier.await(10, TimeUnit.SECONDS);
                    for (int i = 0; i < 5; i++) {
                        final int idx = i;
                        try {
                            KanataDurableWriterCoordinator.commitSharedPreferencesUnderFence(
                                    ctx, controlRoot, "preference:set:r3bg_test_pref", "CapacitorStorage", false,
                                    editor -> editor.putString("r3bg_test_pref", "v-" + idx));
                        } catch (KanataDurableTxControl.TxControlException expected) {}
                    }
                    completedWorkers.incrementAndGet();
                } catch (Throwable t) { unexpectedError.compareAndSet(null, t); }
            };
            Runnable todoWorker = () -> {
                try {
                    startBarrier.await(10, TimeUnit.SECONDS);
                    for (int i = 0; i < 4; i++) {
                        try {
                            TodoRepository.toggleCompleted(ctx, controlRoot, "bg-task-1", TodoRepository.today());
                        } catch (KanataDurableTxControl.TxControlException expected) {}
                    }
                    completedWorkers.incrementAndGet();
                } catch (Throwable t) { unexpectedError.compareAndSet(null, t); }
            };
            Runnable reminderWorker = () -> {
                try {
                    startBarrier.await(10, TimeUnit.SECONDS);
                    for (int i = 0; i < 3; i++) {
                        try {
                            TodoReminderReceiver.reschedule(ctx, controlRoot);
                        } catch (KanataDurableTxControl.TxControlException expected) {}
                    }
                    completedWorkers.incrementAndGet();
                } catch (Throwable t) { unexpectedError.compareAndSet(null, t); }
            };
            Runnable spacingWorker = () -> {
                try {
                    startBarrier.await(10, TimeUnit.SECONDS);
                    for (int i = 0; i < 4; i++) {
                        try {
                            TodoWidgetSpacing.forWidgetChecked(ctx, controlRoot, TEST_WIDGET_ID, validWidgetOptions());
                            TodoWidgetSpacing.forgetChecked(ctx, controlRoot, TEST_WIDGET_ID);
                        } catch (KanataDurableTxControl.TxControlException expected) {}
                    }
                    completedWorkers.incrementAndGet();
                } catch (Throwable t) { unexpectedError.compareAndSet(null, t); }
            };
            Runnable animWorker = () -> {
                try {
                    startBarrier.await(10, TimeUnit.SECONDS);
                    Map<Integer, Double> m = Collections.singletonMap(TEST_WIDGET_ID, 0.5);
                    for (int i = 0; i < 4; i++) {
                        try {
                            TodoWidgetAnimation.startBatchChecked(ctx, controlRoot, m, 0.5, false);
                        } catch (KanataDurableTxControl.TxControlException expected) {}
                    }
                    completedWorkers.incrementAndGet();
                } catch (Throwable t) { unexpectedError.compareAndSet(null, t); }
            };
            Runnable gateWorker = () -> {
                try {
                    startBarrier.await(10, TimeUnit.SECONDS);
                    KanataDurableTxControl.ControlRecord rec = enterGate(st, "txn-and18");
                    assertEquals(KanataDurableTxControl.STATE_GATE, rec.state);
                    completedWorkers.incrementAndGet();
                } catch (Throwable t) { unexpectedError.compareAndSet(null, t); }
            };

            List<Future<?>> futures = Arrays.asList(
                    pool.submit(prefWorker),
                    pool.submit(todoWorker),
                    pool.submit(reminderWorker),
                    pool.submit(spacingWorker),
                    pool.submit(animWorker),
                    pool.submit(gateWorker));
            for (Future<?> f : futures) {
                f.get(30, TimeUnit.SECONDS);
            }
            if (unexpectedError.get() != null) {
                throw new AssertionError("Contention worker threw unexpected error", unexpectedError.get());
            }
            assertEquals(6, completedWorkers.get());
            assertEquals(0, KanataDurableWriterCoordinator.getActiveLeaseCount());
            assertEquals(KanataDurableWriterCoordinator.AdmissionState.CLOSED,
                    KanataDurableWriterCoordinator.getAdmissionState());
        } finally {
            pool.shutdownNow();
        }

        // Verify control.lock was NEVER unlinked and retains exact same (dev, ino)!
        assertTrue("control.lock must still exist", lockFile.isFile());
        StructStat statAfter = Os.lstat(lockFile.getPath());
        assertEquals("control.lock st_dev must not change", statBefore.st_dev, statAfter.st_dev);
        assertEquals("control.lock st_ino must not change (never unlinked)", statBefore.st_ino, statAfter.st_ino);
        Log.i(TAG, "AND16_17_18=PASS");
    }
}
