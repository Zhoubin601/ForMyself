package com.yubin.formyself;

import android.app.AlertDialog;
import android.content.Context;
import android.widget.EditText;
import android.os.Build;
import android.os.SystemClock;
import net.zetetic.database.sqlcipher.KanataP7ReadOnlySnapshotProbe;
import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

/** Capacity and independent WAL-reader evidence with the actual foreground synthetic app. */
@RunWith(AndroidJUnit4.class)
public class KanataP7CapacityOpenUiTest {
    private static final String PACKAGE = "com.yubin.formyself.p7qa";
    // Keep the cold write fixture's existing synthetic-only credential format.
    private static final String COLD_TARGET_PASSWORD = "Synthetic-P7-7db203a1e4cb910d";
    private static final String COLD_FIXTURE_PASSWORD = "Synthetic-P7-c01d20a710ab0271";

    @Test public void observesLiveCapacityAndVerifiesSnapshotDuringSend() throws Exception {
        exerciseLiveApp(false, false, false, false);
    }

    private static final String CHAT_COLD_CHECKPOINT = "p7-chat-preview-cold-test";

    private static boolean requiresChatColdCheckpoint() {
        return "true".equals(InstrumentationRegistry.getArguments().getString("p7ColdChat"));
    }

    @Test public void freshProcessAuthenticatesAndReadsBothCommittedChatMessages() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals(PACKAGE, context.getPackageName());
        assertEquals(34, Build.VERSION.SDK_INT);
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        assertTrue(requiresChatColdCheckpoint());
        var checkpoint = new java.io.File(context.getCacheDir(), CHAT_COLD_CHECKPOINT);
        try (var input = new java.io.DataInputStream(new java.io.FileInputStream(checkpoint))) {
            assertNotEquals(input.readInt(), android.os.Process.myPid());
            String generation = input.readUTF(), digest = input.readUTF();
            assertEquals(-1, input.read());
            var root = KanataDurableTxControl.effectiveControlRoot(context);
            var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
            var faults = KanataDurableTxControl.FaultInjector.NONE;
            var before = KanataDurableTxControl.probe(context, root, keys, faults);
            assertEquals("READY", before.recoveryAction);
            assertEquals(generation, before.headRecord.activeGenerationId);
            assertEquals(digest, before.headRecord.recordDigest);
            try (var scenario = ActivityScenario.launch(MainActivity.class)) {
                awaitReadiness(scenario, "cold chat routes to the existing store", """
                    return performance.getEntriesByName('kanata:p7:boot:p7-ready', 'mark').length > 0
                        && !performance.getEntriesByName('kanata:p7:boot:p7-fresh', 'mark').length;
                    """);
                var host = new AtomicReference<MainActivity>();
                var worker = new AtomicReference<KanataSqlitePlugin>();
                scenario.onActivity(activity -> {
                    host.set(activity);
                    var handle = activity.getBridge().getPlugin("KanataSqlite");
                    assertNotNull(handle);
                    worker.set((KanataSqlitePlugin) handle.getInstance());
                });
                var request = fixtureChatPreviewRequest();
                assertEquals("No live worker may be open before the native-only preview", Integer.valueOf(-1),
                        worker.get().observeP7SyntheticMessageCount().get(5, TimeUnit.SECONDS));
                char[] bad = "wrong-cold-fixture-password".toCharArray();
                char[] correct = COLD_FIXTURE_PASSWORD.toCharArray();
                try {
                    assertNull(worker.get().readP7SyntheticColdChat(host.get(), bad, request).get(20, TimeUnit.SECONDS));
                    assertTwoChatPreviewMessages(request,
                            worker.get().readP7SyntheticColdChat(host.get(), correct, request)
                                    .get(40, TimeUnit.SECONDS));
                    assertEquals("Native preview may not leave a live worker connection", Integer.valueOf(-1),
                            worker.get().observeP7SyntheticMessageCount().get(5, TimeUnit.SECONDS));
                    runReplayStage("P7_COLD_NATIVE_ONLY_CLOSED_IMAGE_READBACK");
                    assertNull(worker.get().readP7SyntheticColdWorker(host.get(), bad, request).get(20, TimeUnit.SECONDS));
                    assertTwoChatPreviewMessages(request,
                            worker.get().readP7SyntheticColdWorker(host.get(), correct, request)
                                    .get(40, TimeUnit.SECONDS));
                    assertEquals("The native-owned worker must close without a Web session", Integer.valueOf(-1),
                            worker.get().observeP7SyntheticMessageCount().get(5, TimeUnit.SECONDS));
                    runReplayStage("P7_COLD_NATIVE_WORKER_READBACK_NO_WEB");
                } finally {
                    java.util.Arrays.fill(bad, '\0');
                    java.util.Arrays.fill(correct, '\0');
                }
                openKanataFromRestoreSettings(scenario, COLD_FIXTURE_PASSWORD, "fresh chat process");
                assertNull(worker.get().prepareP7SyntheticChatRead(host.get(), null, request)
                        .get(5, TimeUnit.SECONDS));
                var auth = verifyFixtureChatAuth(host.get(), worker.get(), COLD_FIXTURE_PASSWORD);
                assertTwoChatPreviewMessages(request, readFixtureChatPreview(host.get(), worker.get(), auth, request));
                assertEquals(Integer.valueOf(2), worker.get().observeP7SyntheticMessageCount().get(5, TimeUnit.SECONDS));
                var after = KanataDurableTxControl.probe(context, root, keys, faults);
                assertEquals("READY", after.recoveryAction);
                assertEquals(generation, after.headRecord.activeGenerationId);
                assertEquals(digest, after.headRecord.recordDigest);
                runReplayStage("P7_COLD_WORKER_AUTH_TYPED_CHAT_READBACK_VERIFIED");
                long revision = verifyNativeTurnAfterReauth(host.get(), worker.get(), request);
                var nativeCheckpoint = new java.io.File(context.getCacheDir(), CHAT_NATIVE_TURN_CHECKPOINT);
                assertTrue(nativeCheckpoint.createNewFile());
                try (var stream = new java.io.FileOutputStream(nativeCheckpoint);
                        var out = new java.io.DataOutputStream(stream)) {
                    out.writeInt(android.os.Process.myPid());
                    out.writeUTF(generation);
                    out.writeUTF(digest);
                    out.writeLong(revision);
                    out.flush();
                    stream.getFD().sync();
                }
                runReplayStage("P7_NATIVE_AUTH_TURN_COLD_CHECKPOINT");
            }
        }
    }

    private static final String CHAT_NATIVE_TURN_CHECKPOINT = "p7-native-turn-cold-test";
    private static final String NATIVE_TURN_ID = "p7-native-auth-typed-turn-1";
    private static final String NATIVE_TURN_TEXT = "P7 independently authenticated native turn";

    private static long verifyNativeTurnAfterReauth(MainActivity host, KanataSqlitePlugin worker,
            KanataP7NativeChatCommand.Request read) throws Exception {
        var fixture = InstrumentationRegistry.getInstrumentation().getContext();
        org.json.JSONObject ids;
        try (var input = fixture.getAssets().open("kanata-p7-send-fixture.json")) {
            ids = new org.json.JSONObject(new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        }
        var initialAuth = verifyFixtureChatAuth(host, worker, COLD_FIXTURE_PASSWORD);
        var owner = worker.observeP7SyntheticTurnContext(host, initialAuth, read.worldId(), read.conversationId())
                .get(5, TimeUnit.SECONDS);
        assertNotNull(owner);
        assertEquals(ids.getString("senderId"), owner.senderId());
        assertEquals(ids.getString("senderName"), owner.senderName());
        assertTrue(owner.conversationRevision() >= ids.getLong("conversationRevision"));
        long revision = owner.conversationRevision();
        String sender = owner.senderId(), senderName = owner.senderName();
        long created = System.currentTimeMillis() + 1000;
        var turn = new KanataP7NativeTurnWrite.Turn(read.worldId(), read.conversationId(), revision,
                sender, senderName, NATIVE_TURN_ID, 1, false, NATIVE_TURN_TEXT,
                "p7-native-auth-typed-turn-batch", created, null, null, null);
        assertNull(worker.prepareP7SyntheticChatTurn(host, null, turn).get(5, TimeUnit.SECONDS));
        var auth = verifyFixtureChatAuth(host, worker, COLD_FIXTURE_PASSWORD);
        var stale = new KanataP7NativeTurnWrite.Turn(read.worldId(), read.conversationId(), revision+1,
                sender, senderName, NATIVE_TURN_ID, 1, false, NATIVE_TURN_TEXT,
                "p7-native-auth-typed-turn-batch", created, null, null, null);
        var staleScope = worker.prepareP7SyntheticChatTurn(host, auth, stale).get(5, TimeUnit.SECONDS);
        assertNotNull(staleScope);
        assertNull(worker.saveP7SyntheticChatTurn(host, staleScope).get(10, TimeUnit.SECONDS));
        assertEquals(Integer.valueOf(2), worker.observeP7NativeTurnFixtureMessageCount().get(5, TimeUnit.SECONDS));

        var current = verifyFixtureChatAuth(host, worker, COLD_FIXTURE_PASSWORD);
        var writeScope = worker.prepareP7SyntheticChatTurn(host, current, turn).get(5, TimeUnit.SECONDS);
        assertNotNull(writeScope);
        var committed = worker.saveP7SyntheticChatTurn(host, writeScope).get(10, TimeUnit.SECONDS);
        assertNotNull(committed);
        assertEquals(NATIVE_TURN_ID, committed.sourceId());
        assertEquals(1L, committed.sourceRevision());
        assertNull(committed.pendingId());
        assertNull("A used write scope cannot be replayed", worker.saveP7SyntheticChatTurn(host, writeScope)
                .get(5, TimeUnit.SECONDS));
        assertEquals(Integer.valueOf(3), worker.observeP7NativeTurnFixtureMessageCount().get(5, TimeUnit.SECONDS));
        assertThreeNativeTurnMessages(read, readFixtureChatPreview(host, worker,
                verifyFixtureChatAuth(host, worker, COLD_FIXTURE_PASSWORD), read));
        runReplayStage("P7_NATIVE_AUTH_LIVE_WORKER_TURN_COMMITTED");
        return revision;
    }

    private static void assertThreeNativeTurnMessages(KanataP7NativeChatCommand.Request read,
            java.util.Map<String, Object> preview) {
        assertNotNull(preview);
        var data = (java.util.Map<?, ?>) preview.get("data");
        assertEquals(read.worldId(), data.get("worldId"));
        assertEquals(read.conversationId(), data.get("conversationId"));
        var rows = (java.util.List<?>) data.get("messages");
        assertEquals(3, rows.size());
        assertEquals(NATIVE_TURN_ID, ((java.util.Map<?, ?>) rows.get(0)).get("id"));
        assertEquals(NATIVE_TURN_TEXT, ((java.util.Map<?, ?>) rows.get(0)).get("text"));
        assertEquals("P7 synthetic send after resume", ((java.util.Map<?, ?>) rows.get(1)).get("text"));
        assertEquals("P7 synthetic WAL snapshot proof", ((java.util.Map<?, ?>) rows.get(2)).get("text"));
    }

    @Test public void independentProcessReadsNativeCommittedTurnBeforeWebUnlock() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals(PACKAGE, context.getPackageName());
        assertEquals(34, Build.VERSION.SDK_INT);
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        assertTrue(requiresChatColdCheckpoint());
        var checkpoint = new java.io.File(context.getCacheDir(), CHAT_NATIVE_TURN_CHECKPOINT);
        try (var input = new java.io.DataInputStream(new java.io.FileInputStream(checkpoint))) {
            assertNotEquals(input.readInt(), android.os.Process.myPid());
            String generation = input.readUTF(), digest = input.readUTF();
            long revision = input.readLong();
            assertEquals(-1, input.read());
            var root = KanataDurableTxControl.effectiveControlRoot(context);
            var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
            var faults = KanataDurableTxControl.FaultInjector.NONE;
            try (var scenario = ActivityScenario.launch(MainActivity.class)) {
                awaitReadiness(scenario, "cold native turn routes to same store", """
                    return performance.getEntriesByName('kanata:p7:boot:p7-ready', 'mark').length > 0
                        && !performance.getEntriesByName('kanata:p7:boot:p7-fresh', 'mark').length;
                    """);
                var host = new AtomicReference<MainActivity>();
                var worker = new AtomicReference<KanataSqlitePlugin>();
                scenario.onActivity(activity -> {
                    host.set(activity);
                    var handle = activity.getBridge().getPlugin("KanataSqlite");
                    assertNotNull(handle);
                    worker.set((KanataSqlitePlugin) handle.getInstance());
                });
                var request = fixtureChatPreviewRequest();
                char[] correct = COLD_FIXTURE_PASSWORD.toCharArray();
                try {
                    assertThreeNativeTurnMessages(request, worker.get().readP7SyntheticColdWorker(
                            host.get(), correct, request).get(40, TimeUnit.SECONDS));
                } finally { java.util.Arrays.fill(correct, (char) 0); }
                var after = KanataDurableTxControl.probe(context, root, keys, faults);
                assertEquals("READY", after.recoveryAction);
                assertEquals(generation, after.headRecord.activeGenerationId);
                assertEquals(digest, after.headRecord.recordDigest);
                runReplayStage("P7_NATIVE_AUTH_TURN_INDEPENDENT_COLD_READBACK");
                var fixture = InstrumentationRegistry.getInstrumentation().getContext();
                org.json.JSONObject ids;
                try (var asset = fixture.getAssets().open("kanata-p7-send-fixture.json")) {
                    ids = new org.json.JSONObject(new String(asset.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                }
                long time = System.currentTimeMillis() + 1000;
                var turn = new KanataP7NativeTurnWrite.Turn(request.worldId(), request.conversationId(), revision,
                        ids.getString("senderId"), ids.getString("senderName"), NATIVE_COLD_TURN_ID, 1, false,
                        NATIVE_COLD_TURN_TEXT, "p7-native-closed-worker-turn-batch", time, null, null, null);
                var stale = new KanataP7NativeTurnWrite.Turn(request.worldId(), request.conversationId(), revision + 1,
                        ids.getString("senderId"), ids.getString("senderName"), NATIVE_COLD_TURN_ID, 1, false,
                        NATIVE_COLD_TURN_TEXT, "p7-native-closed-worker-turn-batch", time, null, null, null);
                var cancelled = new CompletableFuture<KanataP7NativeTurnWrite.Receipt>();
                var parallel = new CompletableFuture<KanataP7NativeTurnWrite.Receipt>();
                scenario.onActivity(activity -> {
                    var dialog = worker.get().promptP7SyntheticColdTurn(activity, turn, cancelled::complete);
                    assertNotNull(dialog);
                    assertNull("A second pending native prompt must not be admitted",
                            worker.get().promptP7SyntheticColdTurn(activity, turn, parallel::complete));
                    dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
                });
                assertNull(cancelled.get(5, TimeUnit.SECONDS));
                assertNull(parallel.get(5, TimeUnit.SECONDS));
                char[] password = COLD_FIXTURE_PASSWORD.toCharArray();
                try {
                    assertNull(submitColdTurnPrompt(scenario, worker.get(), turn, "wrong-cold-fixture-password"));
                    assertNull(worker.get().saveP7SyntheticColdTurn(host.get(), password, stale).get(40, TimeUnit.SECONDS));
                    assertThreeNativeTurnMessages(request, worker.get().readP7SyntheticColdWorker(host.get(), password, request)
                            .get(40, TimeUnit.SECONDS));
                    assertEquals(Integer.valueOf(-1), worker.get().observeP7SyntheticMessageCount().get(5, TimeUnit.SECONDS));
                    var receipt = submitColdTurnPrompt(scenario, worker.get(), turn, COLD_FIXTURE_PASSWORD);
                    assertNotNull(receipt);
                    assertEquals(NATIVE_COLD_TURN_ID, receipt.sourceId());
                    assertEquals(1L, receipt.sourceRevision());
                    assertNull(receipt.pendingId());
                    assertEquals(Integer.valueOf(-1), worker.get().observeP7SyntheticMessageCount().get(5, TimeUnit.SECONDS));
                    assertNull(worker.get().saveP7SyntheticColdTurn(host.get(), password, turn).get(40, TimeUnit.SECONDS));
                    assertFourNativeTurnMessages(request, worker.get().readP7SyntheticColdWorker(host.get(), password, request)
                            .get(40, TimeUnit.SECONDS));
                } finally {
                    java.util.Arrays.fill(password, '\0');
                }
                var written = KanataDurableTxControl.probe(context, root, keys, faults);
                assertEquals("READY", written.recoveryAction);
                assertEquals(generation, written.headRecord.activeGenerationId);
                assertEquals(digest, written.headRecord.recordDigest);
                runReplayStage("P7_NATIVE_COLD_TURN_REAL_PASSWORD_PROMPT_VERIFIED");
                runReplayStage("P7_NATIVE_COLD_WORKER_TURN_COMMITTED_NO_WEB");
                var next = new java.io.File(context.getCacheDir(), CHAT_NATIVE_COLD_TURN_CHECKPOINT);
                assertTrue(next.createNewFile());
                try (var stream = new java.io.FileOutputStream(next); var out = new java.io.DataOutputStream(stream)) {
                    out.writeInt(android.os.Process.myPid());
                    out.writeUTF(generation);
                    out.writeUTF(digest);
                    out.flush();
                    stream.getFD().sync();
                }
                runReplayStage("P7_NATIVE_COLD_WORKER_TURN_CHECKPOINT");

            }
        }
    }

    private static KanataP7NativeTurnWrite.Receipt submitColdTurnPrompt(ActivityScenario<MainActivity> scenario,
            KanataSqlitePlugin worker, KanataP7NativeTurnWrite.Turn turn, String syntheticPassword) throws Exception {
        var result = new CompletableFuture<KanataP7NativeTurnWrite.Receipt>();
        scenario.onActivity(activity -> {
            var dialog = worker.promptP7SyntheticColdTurn(activity, turn, result::complete);
            assertNotNull(dialog);
            assertTrue((dialog.getWindow().getAttributes().flags
                    & android.view.WindowManager.LayoutParams.FLAG_SECURE) != 0);
            EditText input = findCredentialInput(dialog.getWindow().getDecorView());
            assertNotNull("Native credential editor must be shown", input);
            input.setText(syntheticPassword);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            assertEquals("Borrowed credential must be removed promptly", 0, input.getText().length());
        });
        return result.get(40, TimeUnit.SECONDS);
    }

    private static final String CHAT_NATIVE_COLD_TURN_CHECKPOINT = "p7-native-cold-turn-test";
    private static final String NATIVE_COLD_TURN_ID = "p7-native-cold-typed-turn-2";
    private static final String NATIVE_COLD_TURN_TEXT = "P7 native-only cold source turn";

    private static void assertFourNativeTurnMessages(KanataP7NativeChatCommand.Request read,
            java.util.Map<String, Object> preview) {
        assertNotNull(preview);
        var data = (java.util.Map<?, ?>) preview.get("data");
        assertEquals(read.worldId(), data.get("worldId"));
        assertEquals(read.conversationId(), data.get("conversationId"));
        var rows = (java.util.List<?>) data.get("messages");
        assertEquals(4, rows.size());
        assertEquals(NATIVE_COLD_TURN_ID, ((java.util.Map<?, ?>) rows.get(0)).get("id"));
        assertEquals(NATIVE_COLD_TURN_TEXT, ((java.util.Map<?, ?>) rows.get(0)).get("text"));
        assertEquals(NATIVE_TURN_ID, ((java.util.Map<?, ?>) rows.get(1)).get("id"));
        assertEquals(NATIVE_TURN_TEXT, ((java.util.Map<?, ?>) rows.get(1)).get("text"));
        assertEquals("P7 synthetic send after resume", ((java.util.Map<?, ?>) rows.get(2)).get("text"));
        assertEquals("P7 synthetic WAL snapshot proof", ((java.util.Map<?, ?>) rows.get(3)).get("text"));
    }

    @Test public void independentProcessReadsNativeColdTurn() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals(PACKAGE, context.getPackageName());
        assertEquals(34, Build.VERSION.SDK_INT);
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        assertTrue(requiresChatColdCheckpoint());
        var checkpoint = new java.io.File(context.getCacheDir(), CHAT_NATIVE_COLD_TURN_CHECKPOINT);
        try (var input = new java.io.DataInputStream(new java.io.FileInputStream(checkpoint))) {
            assertNotEquals(input.readInt(), android.os.Process.myPid());
            String generation = input.readUTF(), digest = input.readUTF();
            assertEquals(-1, input.read());
            var root = KanataDurableTxControl.effectiveControlRoot(context);
            var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
            var faults = KanataDurableTxControl.FaultInjector.NONE;
            try (var scenario = ActivityScenario.launch(MainActivity.class)) {
                awaitReadiness(scenario, "native cold turn remains on the same store", """
                    return performance.getEntriesByName('kanata:p7:boot:p7-ready', 'mark').length > 0
                        && !performance.getEntriesByName('kanata:p7:boot:p7-fresh', 'mark').length;
                    """);
                var host = new AtomicReference<MainActivity>();
                var worker = new AtomicReference<KanataSqlitePlugin>();
                scenario.onActivity(activity -> {
                    host.set(activity);
                    var handle = activity.getBridge().getPlugin("KanataSqlite");
                    assertNotNull(handle);
                    worker.set((KanataSqlitePlugin) handle.getInstance());
                });
                var request = fixtureChatPreviewRequest();
                char[] password = COLD_FIXTURE_PASSWORD.toCharArray();
                try {
                    assertFourNativeTurnMessages(request, worker.get().readP7SyntheticColdWorker(host.get(), password, request)
                            .get(40, TimeUnit.SECONDS));
                    assertEquals(Integer.valueOf(-1), worker.get().observeP7SyntheticMessageCount().get(5, TimeUnit.SECONDS));
                } finally { java.util.Arrays.fill(password, '\0'); }
                var after = KanataDurableTxControl.probe(context, root, keys, faults);
                assertEquals("READY", after.recoveryAction);
                assertEquals(generation, after.headRecord.activeGenerationId);
                assertEquals(digest, after.headRecord.recordDigest);
                runReplayStage("P7_NATIVE_COLD_WORKER_TURN_INDEPENDENT_READBACK");
            }
        }
    }

    @Test public void drainsBothLiveWriterGatesOnlyAfterReauthentication() throws Exception {
        exerciseLiveApp(true, false, false, false);
    }

    @Test public void stoppingActivityDuringDrainRefusesCompletionWithoutChangingReady() throws Exception {
        exerciseLiveApp(true, true, false, false);
    }

    @Test public void nativeProofAndDrainPublishOnlyDurableRotationGate() throws Exception {
        exerciseLiveApp(true, false, true, false);
    }

    @Test public void nativeFirstRunRotationPreservesAbsentVaultThroughPromotion() throws Exception {
        exerciseLiveApp(true, false, true, false, true);
    }

    @Test public void freshEligibilityRereadsTransientPreferencesButPreservesPersistentBackup() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals(PACKAGE, context.getPackageName());
        assertEquals(34, Build.VERSION.SDK_INT);
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        // Keep inventory under a disposable synthetic root. Framework preference readers
        // can consume .bak in the real package directory even without launching its activity.
        var fixture = java.nio.file.Files.createTempDirectory(context.getCacheDir().toPath(), "p7-prefs-");
        var preferences = fixture.resolve("shared_prefs");
        var backup = preferences.resolve("CapacitorStorage.xml.bak");
        var files = fixture.resolve("files");
        var noBackup = fixture.resolve("no_backup");
        var inventoryContext = new android.content.ContextWrapper(context) {
            @Override public java.io.File getFilesDir() { return files.toFile(); }
            @Override public java.io.File getNoBackupFilesDir() { return noBackup.toFile(); }
            @Override public android.content.pm.ApplicationInfo getApplicationInfo() {
                var copy = new android.content.pm.ApplicationInfo(super.getApplicationInfo());
                copy.dataDir = fixture.toString();
                return copy;
            }
        };
        var root = KanataDurableTxControl.defaultControlRoot(inventoryContext);
        assertFalse(root.exists());
        try {
            java.nio.file.Files.createDirectory(preferences);
            java.nio.file.Files.createDirectory(files);
            java.nio.file.Files.createDirectory(noBackup);
            for (boolean finishes : new boolean[] {true, false}) {
                java.nio.file.Files.createFile(backup);
                var checks = new java.util.concurrent.atomic.AtomicInteger();
                boolean eligible = KanataP7FirstGenerationPublisher.canInitializeAfterPreferencesSettle(inventoryContext, () -> {
                    if (checks.incrementAndGet() == 2 && finishes) {
                        // Simulate the synthetic writer finishing after the first observation.
                        try { java.nio.file.Files.delete(backup); }
                        catch (java.io.IOException failure) { throw new AssertionError(failure); }
                    }
                });
                assertEquals("eligibility when the synthetic write finishes=" + finishes, finishes, eligible);
                assertTrue("inventory must be checked again", checks.get() >= 2);
                assertEquals("persistent backup must be left intact", !finishes, java.nio.file.Files.exists(backup));
                assertFalse("read-only polling must not create a control root", root.exists());
                java.nio.file.Files.deleteIfExists(backup);
            }
        } finally {
            java.nio.file.Files.deleteIfExists(backup);
            java.nio.file.Files.deleteIfExists(preferences);
            java.nio.file.Files.deleteIfExists(files);
            if (!root.exists()) {
                java.nio.file.Files.deleteIfExists(noBackup);
                java.nio.file.Files.deleteIfExists(fixture);
            }
        }
        runReplayStage("FIRST_INSTALL_PREFS_RECHECK_TRANSIENT_AND_PERSISTENT_VERIFIED");
    }

    @Test public void nativeSettingsDialogRunsDurableRotationFixture() throws Exception {
        exerciseLiveApp(false, false, false, false, false, true);
    }

    @Test public void nativeSettingsDialogPreservesFreshCategoryOnlyVault() throws Exception {
        exerciseLiveApp(false, false, false, false, false, true, true);
    }

    @Test public void stoppingLiveHostBeforeGateKeepsAuthoritativeReady() throws Exception {
        exerciseLiveApp(true, true, true, false);
    }

    @Test public void publishesGateAndRecordsColdStartCheckpoint() throws Exception {
        exerciseLiveApp(true, false, true, true);
    }

    @Test public void freshProcessBlocksOrdinaryWritersAtSameGate() throws Exception {
        verifyColdRotationGate(false);
    }

    @Test public void freshProcessDecidesPreviousOnlyWithOldPassword() throws Exception {
        verifyColdRotationGate(true);
    }

    @Test public void freshProcessPreservesDecidedPreviousUntilReplay() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals(34, Build.VERSION.SDK_INT);
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        assertEquals(PACKAGE, context.getPackageName());
        var checkpoint = new java.io.File(context.getCacheDir(), "p7-rotation-decision-cold-test");
        assertTrue("Missing decided checkpoint", checkpoint.isFile());
        char[] old = COLD_FIXTURE_PASSWORD.toCharArray();
        runReplayStage("COLD_ENTER");
        try (var input = new java.io.DataInputStream(new java.io.FileInputStream(checkpoint))) {
            assertNotEquals("Expected a separate replay-start process", input.readInt(), android.os.Process.myPid());
            var root = KanataDurableTxControl.effectiveControlRoot(context);
            var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
            runReplayStage("HEAD");
            var state = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
            assertTrue(state.blocked);
            assertEquals("BLOCKED_REPLAY_PREVIOUS", state.recoveryAction);
            var head = state.headRecord;
            assertNotNull(head);
            assertEquals(KanataDurableTxControl.STATE_DECISION, head.state);
            assertEquals(KanataDurableTxControl.DIR_PREVIOUS, head.decisionDirection);
            assertTrue(head.abortOnly);
            assertNull(head.targetGeneration);
            assertTrue(head.payloadId.isEmpty());
            assertEquals(input.readLong(), head.sequence);
            assertEquals(input.readUTF(), head.recordDigest);
            assertEquals(input.readUTF(), head.activeGenerationId);
            var vaultBinding = KanataP7TestPreviousVault.readBinding(input);
            assertEquals(-1, input.read());
            runReplayStage("AUTH");
            assertNotNull(KanataP7PersistedAuthProbe.observeVerifiedSlot(context, old));
            try (var lock = KanataDurableTxControl.acquireControlLock(root)) {
                var beforeRead = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
                assertEquals(head.recordDigest, beforeRead.headRecord.recordDigest);
                runReplayStage("CREDENTIAL_BINDING");
                assertTrue(head.inputDigest.matches("[a-f0-9]{64}"));
                assertEquals(head.inputDigest, KanataP7PreviousCredentialBinding.capture(
                        context, state.installation.installationId, head.txnId));
                KanataDurableTxControl.verifyGenerationMaterialsOnDisk(root, head.previousGeneration);
                verifySelectedDatabaseReadOnly(context, root, head.previousGeneration, old);
                runReplayStage("VAULT");
                KanataP7TestPreviousVault.verify(context, COLD_FIXTURE_PASSWORD, vaultBinding);
                KanataDurableTxControl.verifyGenerationMaterialsOnDisk(root, head.previousGeneration);
            }
            runReplayStage("NATIVE_FENCES");
            assertEquals(KanataSqlitePlugin.AdmissionState.CLOSED,
                    KanataSqlitePlugin.initializeAdmissionFromAuthoritativeState(context, root, keys));
            assertEquals(KanataDurableWriterCoordinator.AdmissionState.CLOSED,
                    KanataDurableWriterCoordinator.initializeFromAuthoritativeState(context, root, keys));
            assertThrows(KanataDurableTxControl.TxControlException.class,
                () -> KanataDurableWriterCoordinator.acquireCredentialLease(context, root, "p7-qa-before-replay"));
            assertEquals(KanataDurableWriterCoordinator.AdmissionState.CLOSED,
                KanataDurableWriterCoordinator.getAdmissionState());
            runReplayStage("DATABASE_RECEIPT");
            var expected = new KanataDurableTxControl.RotationHeadBinding(head);
            var stale = new KanataDurableTxControl.RotationHeadBinding(head.txnId, head.ownerId, head.epoch,
                    head.sequence + 1, head.recordDigest);
            char[] wrong = "Synthetic-P7-Not-The-Old-Password".toCharArray();
            try {
                assertFalse(KanataP7PreviousReplayDatabaseVerifier.verifyAndRecord(context, old, stale));
                assertFalse(KanataP7PreviousReplayDatabaseVerifier.verifyAndRecord(context, wrong, expected));
            } finally {
                java.util.Arrays.fill(wrong, '\0');
            }
            assertFalse(KanataP7PreviousReplayFinalize.publishCleanupPending(context, old, expected));
            var missingReceipt = assertThrows(KanataDurableTxControl.TxControlException.class,
                    () -> KanataDurableTxControl.assertDecisionGenerationVerified(context, root, head, keys));
            assertEquals("FINALIZE_UNVERIFIED_GENERATION", missingReceipt.code);
            assertTrue(KanataP7PreviousReplayDatabaseVerifier.verifyAndRecord(context, old, expected));
            KanataDurableTxControl.assertDecisionGenerationVerified(context, root, head, keys);
            runReplayStage("DATABASE_RECEIPT_VERIFIED");
            runReplayStage("UI_LAUNCH");
            try (var scenario = ActivityScenario.launch(MainActivity.class)) {
                assertEquals(KanataSqlitePlugin.AdmissionState.CLOSED, KanataSqlitePlugin.getAdmissionState());
                assertEquals(KanataDurableWriterCoordinator.AdmissionState.CLOSED,
                        KanataDurableWriterCoordinator.getAdmissionState());
                var rechecked = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
                assertEquals(head.recordDigest, rechecked.headRecord.recordDigest);
                runReplayStage("UI_FENCES");
                char[] badPassword = "Synthetic-P7-Not-The-Old-Password".toCharArray();
                try {
                    assertFalse(KanataP7PreviousReplayFinalize.publishCleanupPending(context, badPassword, expected));
                    assertFalse(KanataP7PreviousReplayFinalize.publishCleanupPending(context, old, stale));
                } finally {
                    java.util.Arrays.fill(badPassword, '\0');
                }
                assertEquals(head.recordDigest, KanataDurableTxControl.probe(context, root, keys,
                        KanataDurableTxControl.FaultInjector.NONE).headRecord.recordDigest);
                runReplayStage("FINALIZE_PREVIOUS");
                assertTrue(KanataP7PreviousReplayFinalize.publishCleanupPending(context, old, expected));
                var pending = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
                assertTrue(pending.blocked);
                assertEquals("BLOCKED_FINALIZED_CLEANUP_PENDING", pending.recoveryAction);
                assertEquals(KanataDurableTxControl.STATE_FINALIZED, pending.headRecord.state);
                assertEquals(KanataDurableTxControl.DIR_PREVIOUS, pending.headRecord.decisionDirection);
                assertEquals(head.txnId, pending.headRecord.txnId);
                assertEquals(head.sequence + 1, pending.headRecord.sequence);
                assertEquals(head.inputDigest, pending.headRecord.inputDigest);
                assertEquals(head.activeGenerationId, pending.headRecord.activeGenerationId);
                assertEquals(head.participants, pending.headRecord.cleanupPendingParticipants);
                assertTrue(pending.headRecord.cleanupCompletedParticipants.isEmpty());
                assertTrue(KanataP7PreviousReplayDatabaseVerifier.writersFenced());
                assertThrows(KanataDurableTxControl.TxControlException.class,
                        () -> KanataDurableWriterCoordinator.acquireCredentialLease(context, root, "p7-qa-after-finalize"));
                runReplayStage("CLEANUP_PENDING_FENCED");
                var pendingBinding = new KanataDurableTxControl.RotationHeadBinding(pending.headRecord);
                assertFalse(KanataP7PreviousReplayCleanup.cleanNativePrevious(context, old, expected));
                runReplayStage("NATIVE_CLEANUP");
                assertTrue(KanataP7PreviousReplayCleanup.cleanNativePrevious(context, old, pendingBinding));
                var partial = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
                assertEquals("BLOCKED_FINALIZED_CLEANUP_PENDING", partial.recoveryAction);
                assertEquals(java.util.List.of("kanata-sqlite"), partial.headRecord.cleanupCompletedParticipants);
                assertEquals(java.util.List.of("auth", "passwords"), partial.headRecord.cleanupPendingParticipants);
                assertTrue(KanataP7PreviousReplayCleanup.cleanNativePrevious(context, old,
                        new KanataDurableTxControl.RotationHeadBinding(partial.headRecord)));
                assertEquals(partial.headRecord.recordDigest, KanataDurableTxControl.probe(context, root, keys,
                        KanataDurableTxControl.FaultInjector.NONE).headRecord.recordDigest);
                assertTrue(KanataP7PreviousReplayDatabaseVerifier.writersFenced());
                runReplayStage("NATIVE_CLEANUP_FENCED");
                var cleanupCheckpoint = new java.io.File(context.getCacheDir(), "p7-rotation-cleanup-cold-test");
                assertTrue(cleanupCheckpoint.createNewFile());
                try (var file = new java.io.FileOutputStream(cleanupCheckpoint);
                     var out = new java.io.DataOutputStream(file)) {
                    out.writeInt(android.os.Process.myPid());
                    out.writeUTF(partial.headRecord.recordDigest);
                    KanataP7TestPreviousVault.writeBinding(out, vaultBinding);
                    out.flush();
                    file.getFD().sync();
                }
            }
        } finally {
            java.util.Arrays.fill(old, '\0');
            assertTrue("Owned decision checkpoint was not cleaned up", checkpoint.delete());
        }
    }

    // Prove the selected encrypted snapshot is readable before replay. This test never
    // opens the authoritative database itself and acquires no ordinary writer lease.
    private static void verifySelectedDatabaseReadOnly(android.content.Context context, java.io.File root,
            KanataDurableTxControl.GenerationRegistration previous, char[] old) throws Exception {
        var source = KanataDurableTxControl.generationDbFile(root, previous.generationId);
        var envelope = KanataDurableTxControl.generationEnvelopeFile(root, previous.generationId);
        var dir = java.nio.file.Files.createTempDirectory(context.getCacheDir().toPath(), "p7-previous-read-");
        var copy = dir.resolve("snapshot.db");
        byte[] kek = null, dek = null, rawKey = null;
        try {
            runReplayStage("COPY");
            java.nio.file.Files.copy(source.toPath(), copy);
            assertEquals(previous.dbSha256Hex, KanataDurableTxControl.sha256FileHex(copy.toFile()));
            assertFalse(new java.io.File(envelope.getPath() + ".bak").exists());
            assertFalse(new java.io.File(envelope.getPath() + ".new").exists());
            runReplayStage("ENVELOPE");
            var header = KanataKeyEnvelope.readHeader(new android.util.AtomicFile(envelope));
            kek = KanataP7NativeCredentialKdf.derive(old, header.getString("salt"));
            dek = KanataKeyEnvelope.unwrap(kek, header);
            assertEquals(32, dek.length);
            rawKey = KanataKeyEnvelope.rawSqlCipherKey(dek);
            // The deliberately fenced cold process has never opened the normal store.
            runReplayStage("JNI_LOAD");
            System.loadLibrary("sqlcipher");
            var flags = net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY
                    | net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS;
            runReplayStage("OPEN");
            var snapshot = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(
                    copy.toString(), rawKey, null, flags, (db, error) -> {}, null);
            try {
                runReplayStage("INTEGRITY");
                try (var check = snapshot.rawQuery("PRAGMA integrity_check(1)", new Object[0])) {
                    assertTrue(check.moveToFirst());
                    assertEquals("ok", check.getString(0));
                }
                runReplayStage("READ");
                try (var messages = snapshot.rawQuery("SELECT 1 FROM messages LIMIT 1", new Object[0])) {
                    assertFalse("Fresh synthetic store should have no messages", messages.moveToFirst());
                }
            } finally {
                runReplayStage("CLOSE");
                snapshot.close();
            }
        } finally {
            if (kek != null) java.util.Arrays.fill(kek, (byte) 0);
            if (dek != null) java.util.Arrays.fill(dek, (byte) 0);
            if (rawKey != null) java.util.Arrays.fill(rawKey, (byte) 0);
            try (var paths = java.nio.file.Files.newDirectoryStream(dir)) {
                for (var file : paths) java.nio.file.Files.delete(file);
            } finally {
                java.nio.file.Files.delete(dir);
            }
        }
    }

    @Test public void freshProcessCompletesVerifiedPreviousCleanupWithoutOpeningWriters() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals(PACKAGE, context.getPackageName());
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        assertEquals(34, Build.VERSION.SDK_INT);
        var checkpoint = new java.io.File(context.getCacheDir(), "p7-rotation-cleanup-cold-test");
        char[] old = COLD_FIXTURE_PASSWORD.toCharArray();
        char[] wrong = "Synthetic-P7-Not-The-Old-Password".toCharArray();
        try (var input = new java.io.DataInputStream(new java.io.FileInputStream(checkpoint))) {
            runReplayStage("COLD_CREDENTIAL_CLEANUP");
            assertNotEquals(input.readInt(), android.os.Process.myPid());
            var root = KanataDurableTxControl.effectiveControlRoot(context);
            var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
            var state = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
            assertTrue(state.blocked);
            assertEquals("BLOCKED_FINALIZED_CLEANUP_PENDING", state.recoveryAction);
            var current = state.headRecord;
            assertEquals(input.readUTF(), current.recordDigest);
            var vault = KanataP7TestPreviousVault.readBinding(input);
            assertEquals(-1, input.read());
            assertEquals(java.util.List.of("kanata-sqlite"), current.cleanupCompletedParticipants);
            assertEquals(KanataSqlitePlugin.AdmissionState.CLOSED,
                    KanataSqlitePlugin.initializeAdmissionFromAuthoritativeState(context, root, keys));
            assertEquals(KanataDurableWriterCoordinator.AdmissionState.CLOSED,
                    KanataDurableWriterCoordinator.initializeFromAuthoritativeState(context, root, keys));
            var expected = new KanataDurableTxControl.RotationHeadBinding(current);
            assertFalse(KanataP7PreviousReplayCleanup.confirmRetainedCredentials(context, wrong, expected));
            assertEquals(current.recordDigest, KanataDurableTxControl.probe(context, root, keys,
                    KanataDurableTxControl.FaultInjector.NONE).headRecord.recordDigest);
            assertTrue(KanataP7PreviousReplayCleanup.confirmRetainedCredentials(context, old, expected));
            var ready = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
            assertFalse(ready.blocked);
            assertEquals("READY", ready.recoveryAction);
            assertEquals(current.activeGenerationId, ready.headRecord.activeGenerationId);
            assertEquals(current.sequence + 1, ready.headRecord.sequence);
            assertEquals(current.participants, ready.headRecord.cleanupCompletedParticipants);
            assertTrue(ready.headRecord.cleanupPendingParticipants.isEmpty());
            assertNotNull(KanataP7PersistedAuthProbe.observeVerifiedSlot(context, old));
            KanataP7TestPreviousVault.verify(context, COLD_FIXTURE_PASSWORD, vault);
            KanataDurableTxControl.verifyGenerationMaterialsOnDisk(root, ready.headRecord.previousGeneration);
            assertTrue(KanataP7PreviousReplayDatabaseVerifier.writersFenced());
            runReplayStage("CREDENTIAL_CLEANUP_READY_FENCED");
            var writeCheckpoint = new java.io.File(context.getCacheDir(), "p7-rotation-ready-cold-test");
            assertTrue(writeCheckpoint.createNewFile());
            try (var file = new java.io.FileOutputStream(writeCheckpoint); var out = new java.io.DataOutputStream(file)) {
                out.writeInt(android.os.Process.myPid());
                out.writeUTF(ready.headRecord.recordDigest);
                out.writeUTF(ready.headRecord.activeGenerationId);
                KanataP7TestPreviousVault.writeBinding(out, vault);
                out.flush();
                file.getFD().sync();
            }
        } finally {
            java.util.Arrays.fill(old, '\0');
            java.util.Arrays.fill(wrong, '\0');
            assertTrue(checkpoint.delete());
        }
    }

    @Test public void coldReadyPreviousAcceptsOrdinaryWrite() throws Exception {
        exerciseReadyPrevious(false);
    }

    @Test public void independentlyReopenedPreviousReadsOrdinaryWrite() throws Exception {
        exerciseReadyPrevious(true);
    }

    @Test public void coldReadyTargetAcceptsOrdinaryWrite() throws Exception {
        exerciseReadyRotation(false, true);
    }

    @Test public void independentlyReopenedTargetReadsOrdinaryWrite() throws Exception {
        exerciseReadyRotation(true, true);
    }

    private static void exerciseReadyPrevious(boolean readback) throws Exception {
        exerciseReadyRotation(readback, false);
    }

    private static void exerciseReadyRotation(boolean readback, boolean target) throws Exception {
        var ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals(PACKAGE, ctx.getPackageName());
        assertEquals(34, Build.VERSION.SDK_INT);
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        String lane = target ? "p7-target" : "p7-rotation";
        String password = target ? COLD_TARGET_PASSWORD : COLD_FIXTURE_PASSWORD;
        var checkpoint = new java.io.File(ctx.getCacheDir(), lane
                + (readback ? "-written-cold-test" : "-ready-cold-test"));
        char[] selected = password.toCharArray();
        try (var input = new java.io.DataInputStream(new java.io.FileInputStream(checkpoint))) {
            runReplayStage(readback ? "COLD_ORDINARY_READBACK" : "COLD_ORDINARY_WRITE");
            assertNotEquals(input.readInt(), android.os.Process.myPid());
            var root = KanataDurableTxControl.effectiveControlRoot(ctx);
            var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
            var state = KanataDurableTxControl.probe(ctx, root, keys, KanataDurableTxControl.FaultInjector.NONE);
            assertEquals("READY", state.recoveryAction);
            assertFalse(state.blocked);
            var head = state.headRecord;
            assertEquals(input.readUTF(), head.recordDigest);
            assertEquals(input.readUTF(), head.activeGenerationId);
            assertEquals(target ? KanataDurableTxControl.DIR_TARGET : KanataDurableTxControl.DIR_PREVIOUS,
                    head.decisionDirection);
            assertEquals(KanataDurableTxControl.CLEANUP_COMPLETE, head.cleanupStatus);
            var vault = KanataP7TestPreviousVault.readBinding(input);
            assertEquals(-1, input.read());
            assertNotNull(KanataP7PersistedAuthProbe.observeVerifiedSlot(ctx, selected));
            if (target) {
                char[] old = COLD_FIXTURE_PASSWORD.toCharArray();
                try { assertNull(KanataP7PersistedAuthProbe.observeVerifiedSlot(ctx, old)); }
                finally { java.util.Arrays.fill(old, '\0'); }
            }
            KanataP7TestPreviousVault.verify(ctx, password, vault);
            // Let normal startup open both writers after READY; do not initialize or reopen them from the test.
            try (var scenario = ActivityScenario.launch(MainActivity.class)) {
                awaitAction(scenario, "unlock with the selected password", """
                    if (!performance.getEntriesByName('kanata:p7:boot:p7-ready', 'mark').length) return false;
                    const input = document.querySelector('input[type=password][placeholder="输入主密码"]');
                    const submit = [...document.querySelectorAll('button.lock-btn')]
                        .find(b => visible(b) && !b.disabled && !b.textContent.includes('初始化'));
                    if (!input || !visible(input) || input.disabled || !submit) return false;
                    input.value = '%s';
                    input.dispatchEvent(new Event('input', {bubbles: true}));
                    submit.click();
                    return true;
                    """.formatted(password));
                awaitAction(scenario, "open navigation after rotation recovery", """
                    const menu = document.querySelector('button[aria-label="打开导航菜单"]');
                    if (!menu || !visible(menu) || menu.disabled) return false;
                    menu.click();
                    return true;
                    """);
                // Boot routing and the native writer queue settle independently after cold start.
                // Observe only: do not reopen either admission or repeat a WebView action.
                long admissionDeadline = SystemClock.elapsedRealtime() + 10000L;
                boolean openForChat = false;
                while (SystemClock.elapsedRealtime() < admissionDeadline) {
                    if (KanataSqlitePlugin.AdmissionState.OPEN == KanataSqlitePlugin.getAdmissionState()
                            && KanataDurableWriterCoordinator.AdmissionState.OPEN
                                    == KanataDurableWriterCoordinator.getAdmissionState()
                            && KanataSqlitePlugin.isP7AuthoritativeBridgeReady(ctx)) {
                        openForChat = true;
                        break;
                    }
                    SystemClock.sleep(100);
                }
                assertTrue("Cold process did not observe both native admissions and verified authority before navigation",
                        openForChat);
                // Check that the renderer can see the enabled route before dispatching.
                awaitReadiness(scenario, "enabled selected Kanata store entry", """
                    const entry = [...document.querySelectorAll('aside.drawer.open [role=button]')]
                        .find(n => visible(n) && n.querySelector('.drawer-item-label')?.textContent.trim() === '彼方 · Kanata');
                    return Boolean(entry && entry.getAttribute('aria-disabled') !== 'true');
                    """);
                try {
                    awaitAction(scenario, "open selected Kanata store", """
                        const entry = [...document.querySelectorAll('aside.drawer.open [role=button]')]
                            .find(n => visible(n) && n.querySelector('.drawer-item-label')?.textContent.trim() === '彼方 · Kanata');
                        if (!entry || entry.getAttribute('aria-disabled') === 'true') return false;
                        entry.click();
                        return true;
                        """);
                } catch (UiActionCallbackTimeout lostNavigationCallback) {
                    // Navigation can already have committed in the renderer. Never dispatch a second click.
                    // A missing callback is not a pass: the independent view & subsequent data assertions remain required.
                    runReplayStage("ORDINARY_NAVIGATION_CALLBACK_LOST");
                }
                awaitReadiness(scenario, "ready selected store", """
                    return Boolean(document.querySelector('[data-test="kanata-p7-sqlite-view"][aria-busy=false]'));
                    """);
                var plugin = new AtomicReference<KanataSqlitePlugin>();
                scenario.onActivity(activity -> plugin.set((KanataSqlitePlugin) activity.getBridge()
                        .getPlugin("KanataSqlite").getInstance()));
                assertEquals(KanataSqlitePlugin.AdmissionState.OPEN, KanataSqlitePlugin.getAdmissionState());
                assertEquals(KanataDurableWriterCoordinator.AdmissionState.OPEN,
                        KanataDurableWriterCoordinator.getAdmissionState());
                try (var lease = KanataDurableWriterCoordinator.acquireCredentialLease(ctx, root, "p7-qa-ordinary-after-ready")) {
                    assertNotNull(lease);
                    KanataP7TestPreviousVault.verify(ctx, password, vault);
                }
                runReplayStage("ORDINARY_ADMISSION_VERIFIED");
                if (!readback) {
                    assertEquals(Integer.valueOf(0), plugin.get().observeP7SyntheticMessageCount().get(5, TimeUnit.SECONDS));
                    verifySnapshotDuringOrdinarySend(scenario, ctx, password, plugin.get());
                } else {
                    verifyExactRetainedMessage(scenario, "same ordinary message survives cold reopen");
                }
                assertEquals(Integer.valueOf(1), plugin.get().observeP7SyntheticMessageCount().get(5, TimeUnit.SECONDS));
                assertEquals(head.recordDigest, KanataDurableTxControl.probe(ctx, root, keys,
                        KanataDurableTxControl.FaultInjector.NONE).headRecord.recordDigest);
                runReplayStage((target ? "TARGET_" : "")
                        + (readback ? "ORDINARY_READBACK_VERIFIED" : "ORDINARY_WRITE_VERIFIED"));
            }
            if (!readback) {
                var next = new java.io.File(ctx.getCacheDir(), lane + "-written-cold-test");
                assertTrue(next.createNewFile());
                try (var file = new java.io.FileOutputStream(next); var out = new java.io.DataOutputStream(file)) {
                    out.writeInt(android.os.Process.myPid());
                    out.writeUTF(head.recordDigest);
                    out.writeUTF(head.activeGenerationId);
                    KanataP7TestPreviousVault.writeBinding(out, vault);
                    out.flush();
                    file.getFD().sync();
                }
            }
        } finally {
            java.util.Arrays.fill(selected, '\0');
            assertTrue(checkpoint.delete());
        }
    }

    private static void verifyExactRetainedMessage(ActivityScenario<MainActivity> scenario, String stage)
            throws Exception {
        chooseRetainedFixture(scenario, "P7 Send QA World");
        chooseRetainedFixture(scenario, "P7 Send QA Conversation");
        awaitReadiness(scenario, stage, """
            const rows = document.querySelectorAll('[aria-label="最近消息"] li p');
            return rows.length === 1 && rows[0].textContent === 'P7 synthetic WAL snapshot proof';
            """);
    }

    private static void chooseRetainedFixture(ActivityScenario<MainActivity> scenario, String label) throws Exception {
        awaitAction(scenario, "select retained fixture", """
            const button = [...document.querySelectorAll('[data-test=kanata-p7-sqlite-view] button')]
                .find(n => visible(n) && n.textContent.trim() === '%s');
            if (!button) return false;
            button.click();
            return true;
            """.formatted(label));
    }

    private static void runReplayStage(String stage) {
        android.util.Log.i("KanataP7ReplayProbe", stage);
        var status = new android.os.Bundle();
        status.putString("p7_replay_stage", stage);
        InstrumentationRegistry.getInstrumentation().sendStatus(2, status);
    }

    private static void verifyColdRotationGate(boolean authenticateAbort) throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals(34, Build.VERSION.SDK_INT);
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        assertEquals(PACKAGE, context.getPackageName());
        var checkpoint = new java.io.File(context.getCacheDir(), "p7-rotation-gate-cold-test");
        assertTrue("Missing prior process checkpoint", checkpoint.isFile());
        var exitDiagnostic = new android.os.Bundle();
        exitDiagnostic.putInt("p7_exit_probe_pid", android.os.Process.myPid());
        InstrumentationRegistry.getInstrumentation().sendStatus(1, exitDiagnostic);
        runReplayStage("GATE_RESTART_ENTER");
        try (var input = new java.io.DataInputStream(new java.io.FileInputStream(checkpoint));
             var scenario = ActivityScenario.launch(MainActivity.class)) {
            runReplayStage("GATE_RESTART_HOST_STARTED");
            assertNotEquals("Expected a new Android app process", input.readInt(), android.os.Process.myPid());
            var root = KanataDurableTxControl.effectiveControlRoot(context);
            var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
            var state = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
            assertTrue(state.blocked);
            assertEquals("BLOCKED_ABORT_GATE", state.recoveryAction);
            assertEquals(KanataDurableTxControl.STATE_GATE, state.headRecord.state);
            assertEquals(KanataDurableTxControl.DIR_NONE, state.headRecord.decisionDirection);
            assertEquals(input.readLong(), state.headRecord.sequence);
            assertEquals(input.readUTF(), state.headRecord.recordDigest);
            assertEquals(input.readUTF(), state.headRecord.activeGenerationId);
            var vaultBinding = KanataP7TestPreviousVault.readBinding(input);
            assertEquals(-1, input.read());
            assertTrue(state.headRecord.payloadId.isEmpty());
            assertNull(state.headRecord.targetGeneration);
            var plugin = new AtomicReference<KanataSqlitePlugin>();
            var host = new AtomicReference<MainActivity>();
            scenario.onActivity(activity -> {
                host.set(activity);
                plugin.set((KanataSqlitePlugin) activity.getBridge().getPlugin("KanataSqlite").getInstance());
            });
            assertEquals(KanataSqlitePlugin.AdmissionState.CLOSED, KanataSqlitePlugin.getAdmissionState());
            assertNull(plugin.get().beginP7HostReauthentication(host.get()).get(5, TimeUnit.SECONDS));
            assertThrows(KanataDurableTxControl.TxControlException.class,
                () -> KanataDurableWriterCoordinator.acquireCredentialLease(context, root, "p7-qa-cold-gate"));
            assertEquals(KanataDurableWriterCoordinator.AdmissionState.CLOSED,
                KanataDurableWriterCoordinator.getAdmissionState());
            var after = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
            assertEquals(state.headRecord.sequence, after.headRecord.sequence);
            assertEquals(state.headRecord.recordDigest, after.headRecord.recordDigest);
            runReplayStage("GATE_RESTART_DURABLE_FENCES_CHECKED");
            verifyUnpublishedRotationSummary(context, root, after.headRecord, vaultBinding);
            if (authenticateAbort) verifyOldAbort(context, root, host.get(), plugin.get(), after, vaultBinding);
            else verifyColdGateCopyRewrap(context, root, after.headRecord, vaultBinding);
        } finally {
            assertTrue("Owned checkpoint was not cleaned up", checkpoint.delete());
        }
    }

    private static void verifyUnpublishedRotationSummary(Context context, java.io.File root,
            KanataDurableTxControl.ControlRecord gate, KanataP7TestPreviousVault.Binding vaultBinding)
            throws Exception {
        var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        var expected = new KanataDurableTxControl.RotationHeadBinding(gate);
        char[] password = COLD_FIXTURE_PASSWORD.toCharArray();
        try {
            // Use only the same fixed stage labels retained for cold QA failures.
            runReplayStage("AUTH");
            var proof = KanataP7PersistedAuthProbe.observeVerifiedSlot(context, password);
            assertNotNull(proof);
            runReplayStage("CREDENTIAL_BINDING");
            var lease = KanataDurableTxControl.issueRecoveryCapability(context, root, gate.txnId,
                    "kanata-sqlite", KanataDurableTxControl.OP_EXCLUSIVE_TX_WRITE, gate.activeGenerationId,
                    gate.ownerId, gate.epoch, 30000L, keys);
            runReplayStage("UNPUBLISHED_CAPABILITY_ISSUED");
            String auth = "1".repeat(64);
            String vault = "2".repeat(64);
            var stale = new KanataDurableTxControl.RotationHeadBinding(gate.txnId, gate.ownerId, gate.epoch,
                    gate.sequence + 1L, gate.recordDigest);
            assertThrows(KanataDurableTxControl.TxControlException.class,
                    () -> KanataP7UnpublishedRotationSummary.seal(context, lease, stale, proof, auth, vault, keys));
            runReplayStage("UNPUBLISHED_STALE_REFUSED");
            var sealed = KanataP7UnpublishedRotationSummary.seal(context, lease, expected, proof, auth, vault, keys);
            runReplayStage("UNPUBLISHED_SUMMARY_SEALED");
            assertTrue(KanataP7UnpublishedRotationSummary.matches(
                    context, lease, expected, proof, sealed, auth, vault, keys));
            assertFalse(KanataP7UnpublishedRotationSummary.matches(
                    context, lease, expected, proof, sealed, auth, "3".repeat(64), keys));
            assertFalse(KanataP7UnpublishedRotationSummary.matches(
                    context, lease, stale, proof, sealed, auth, vault, keys));
            runReplayStage("UNPUBLISHED_SUMMARY_MATCHED");
            assertEquals("TX_PAYLOAD_BINDING_MISMATCH", assertThrows(KanataDurableTxControl.TxControlException.class,
                    () -> KanataDurableTxControl.readEncryptedPayload(context, root, sealed.payloadId(), gate.txnId,
                            KanataDurableTxControl.P7_JS_ROTATION_SUMMARY_ROLE, gate.activeGenerationId, keys,
                            KanataDurableTxControl.FaultInjector.NONE)).code);
            runReplayStage("VAULT");
            var next = ("Synthetic-P7-Candidate-" + UUID.randomUUID()).toCharArray();
            try {
                String nextAuth = KanataP7StagedNativeRewrapTest.fixtureVerifier(next).toString();
                String records = KanataP7TestPreviousVault.wrap(KanataP7TestPreviousVault.SAMPLE_RECORD, new String(next));
                String cats = KanataP7TestPreviousVault.wrap(KanataP7TestPreviousVault.SAMPLE_CATEGORIES, new String(next));
                String differentCats = KanataP7TestPreviousVault.wrap("[\"different\"]", new String(next));
                // These are three independent validation cases against the same fenced gate.
                // Keep the real 30 s expiry and do not reuse one lease across fixture work and cases.
                var mismatchedVaultLease = issueUnpublishedCandidateTestCapability(context, root, gate, keys);
                assertNotEquals("RECOVERY_CAPABILITY_EXPIRED",
                        assertThrows(KanataDurableTxControl.TxControlException.class,
                                () -> KanataP7UnpublishedRotationSummary.sealVerifiedCandidate(
                                        context, mismatchedVaultLease, expected, password, next, nextAuth,
                                        records, differentCats, keys)).code);
                var samePasswordLease = issueUnpublishedCandidateTestCapability(context, root, gate, keys);
                assertNotEquals("RECOVERY_CAPABILITY_EXPIRED",
                        assertThrows(KanataDurableTxControl.TxControlException.class,
                                () -> KanataP7UnpublishedRotationSummary.sealVerifiedCandidate(
                                        context, samePasswordLease, expected, password, password, nextAuth,
                                        records, cats, keys)).code);
                var validCandidateLease = issueUnpublishedCandidateTestCapability(context, root, gate, keys);
                var candidate = KanataP7UnpublishedRotationSummary.sealVerifiedCandidate(
                        context, validCandidateLease, expected, password, next, nextAuth, records, cats, keys);
                runReplayStage("READ");
                byte[] readback = KanataDurableTxControl.readEncryptedPayload(context, root, candidate.payloadId(),
                        gate.txnId, KanataP7UnpublishedRotationSummary.CANDIDATE_ROLE, gate.activeGenerationId, keys,
                        KanataDurableTxControl.FaultInjector.NONE);
                try {
                    assertTrue(candidate.summaryDigest().equals(KanataDurableTxControl.sha256Hex(readback)));
                    var json = new org.json.JSONObject(new String(readback, java.nio.charset.StandardCharsets.UTF_8));
                    assertEquals(2, json.getInt("version"));
                    assertEquals(gate.recordDigest, json.getString("gateRecordDigest"));
                    assertEquals(gate.inputDigest, json.getString("previousCredentialDigest"));
                    assertTrue(nextAuth.equals(json.getString("authVerifier")));
                    assertTrue(records.equals(json.getString("vaultRecords")));
                    assertTrue(cats.equals(json.getString("vaultCategories")));
                } finally {
                    java.util.Arrays.fill(readback, (byte) 0);
                }
            } finally {
                java.util.Arrays.fill(next, '\0');
            }
            var after = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
            expected.requireMatch(after.headRecord);
            assertEquals("BLOCKED_ABORT_GATE", after.recoveryAction);
            assertTrue(after.headRecord.payloadId.isEmpty());
            assertTrue(proof.stillCurrent());
            KanataP7TestPreviousVault.verify(context, COLD_FIXTURE_PASSWORD, vaultBinding);
            assertTrue(KanataP7PreviousReplayDatabaseVerifier.writersFenced());
            runReplayStage("UNPUBLISHED_SUMMARY_PRESERVED_GATE");
            runReplayStage("UNPUBLISHED_CREDENTIAL_CANDIDATE_PRESERVED_GATE");
        } finally {
            java.util.Arrays.fill(password, '\0');
        }
    }

    private static KanataDurableTxControl.RecoveryCapability issueUnpublishedCandidateTestCapability(
            Context context, java.io.File root, KanataDurableTxControl.ControlRecord gate,
            KanataDurableTxControl.AndroidKeyStoreBackend keys) throws Exception {
        return KanataDurableTxControl.issueRecoveryCapability(context, root, gate.txnId,
                "kanata-sqlite", KanataDurableTxControl.OP_EXCLUSIVE_TX_WRITE, gate.activeGenerationId,
                gate.ownerId, gate.epoch, 30000L, keys);
    }

    // Use the real, drained installation as the source, but never publish the
    // disposable trial envelope or hand it to an application writer.
    private static void verifyColdGateCopyRewrap(Context context, java.io.File root,
            KanataDurableTxControl.ControlRecord gate, KanataP7TestPreviousVault.Binding vaultBinding)
            throws Exception {
        var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        var expected = new KanataDurableTxControl.RotationHeadBinding(gate);
        var stage = java.nio.file.Files.createTempDirectory(context.getCacheDir().toPath(), "p7-cold-rewrap-");
        char[] old = COLD_FIXTURE_PASSWORD.toCharArray();
        char[] next = COLD_TARGET_PASSWORD.toCharArray();
        byte[] oldKek = null, newKek = null, dek = null, verified = null;
        try (var lock = KanataDurableTxControl.acquireControlLock(root)) {
            var state = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
            assertTrue(state.blocked);
            expected.requireMatch(state.headRecord);
            var oldAuth = KanataP7PersistedAuthProbe.observeVerifiedSlot(context, old);
            assertNotNull(oldAuth);
            assertNull(KanataP7PersistedAuthProbe.observeVerifiedSlot(context, next));
            assertEquals(gate.inputDigest, KanataP7PreviousCredentialBinding.capture(
                    context, state.installation.installationId, gate.txnId));
            KanataP7TestPreviousVault.verify(context, COLD_FIXTURE_PASSWORD, vaultBinding);
            var prior = gate.previousGeneration;
            KanataDurableTxControl.verifyGenerationMaterialsOnDisk(root, prior);
            var source = KanataDurableTxControl.generationDbFile(root, gate.activeGenerationId);
            var sourceEnvelope = new android.util.AtomicFile(
                    KanataDurableTxControl.generationEnvelopeFile(root, gate.activeGenerationId));
            var header = KanataKeyEnvelope.readHeader(sourceEnvelope);
            var copy = java.nio.file.Files.copy(source.toPath(), stage.resolve("trial.db")).toFile();
            assertEquals(prior.dbSha256Hex, KanataDurableTxControl.sha256FileHex(copy));
            var trial = new android.util.AtomicFile(stage.resolve("trial-envelope.json").toFile());
            var newHeader = KanataKeyEnvelope.newHeader();
            oldKek = KanataP7NativeCredentialKdf.derive(old, header.getString("salt"));
            newKek = KanataP7NativeCredentialKdf.derive(next, newHeader.getString("salt"));
            dek = KanataKeyEnvelope.unwrap(oldKek, header);
            verified = KanataKeyEnvelope.rewrap(trial, newHeader, dek, newKek);
            assertTrue(java.security.MessageDigest.isEqual(dek, verified));
            System.loadLibrary("sqlcipher");
            KanataP7StagedNativeRewrapTest.assertDataset(copy, trial, newKek, prior.datasetIdentity);
            // The old password is checked against the new salt, not the old KEK.
            java.util.Arrays.fill(oldKek, (byte) 0);
            oldKek = KanataP7NativeCredentialKdf.derive(old, newHeader.getString("salt"));
            KanataP7StagedNativeRewrapTest.assertRejected(trial, oldKek);
            assertEquals(prior.dbSha256Hex, KanataDurableTxControl.sha256FileHex(copy));
            KanataDurableTxControl.verifyGenerationMaterialsOnDisk(root, prior);
            var after = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
            expected.requireMatch(after.headRecord);
            assertEquals("BLOCKED_ABORT_GATE", after.recoveryAction);
            assertNull(after.headRecord.targetGeneration);
            assertTrue(oldAuth.stillCurrent());
            assertEquals(gate.inputDigest, KanataP7PreviousCredentialBinding.capture(
                    context, state.installation.installationId, gate.txnId));
            KanataP7TestPreviousVault.verify(context, COLD_FIXTURE_PASSWORD, vaultBinding);
            assertTrue(KanataP7PreviousReplayDatabaseVerifier.writersFenced());
            runReplayStage("COLD_GATE_COPY_REWRAP_VERIFIED");
            verifyPreparedFromColdGateCandidate(context, root, gate, expected, old, next, prior);
        } finally {
            java.util.Arrays.fill(old, '\0');
            java.util.Arrays.fill(next, '\0');
            for (byte[] value : new byte[][]{oldKek, newKek, dek, verified}) {
                if (value != null) java.util.Arrays.fill(value, (byte) 0);
            }
            try (var files = java.nio.file.Files.newDirectoryStream(stage)) {
                for (var file : files) java.nio.file.Files.delete(file);
            } finally {
                java.nio.file.Files.delete(stage);
            }
        }
    }

    private static void verifyPreparedFromColdGateCandidate(Context context, java.io.File root,
            KanataDurableTxControl.ControlRecord gate, KanataDurableTxControl.RotationHeadBinding expected,
            char[] old, char[] next, KanataDurableTxControl.GenerationRegistration prior) throws Exception {
        var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        assertThrows(java.io.IOException.class,
                () -> KanataP7SettingsRotationPrepare.sealFromCurrentCredentialSlots(
                        context, expected, old, old));
        var candidate = KanataP7SettingsRotationPrepare.sealFromCurrentCredentialSlots(context, expected, old, next);
        runReplayStage("SETTINGS_ROTATION_NATIVE_CREDENTIAL_CANDIDATE_SEALED");
        var incorrect = new KanataP7UnpublishedRotationSummary.SealedSummary(candidate.payloadId(), "0".repeat(64));
        assertThrows(KanataDurableTxControl.TxControlException.class,
                () -> KanataP7SettingsRotationPrepare.prepareSealedCandidate(
                        context, expected, old, next, incorrect));
        expected.requireMatch(KanataDurableTxControl.probe(context, root, keys,
                KanataDurableTxControl.FaultInjector.NONE).headRecord);
        var prepared = KanataP7SettingsRotationPrepare.prepareSealedCandidate(
                context, expected, old, next, candidate);
        String targetId = prepared.targetGeneration.generationId;
        runReplayStage("SETTINGS_ROTATION_NATIVE_PREPARED_VERIFIED");
        var reread = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
        new KanataDurableTxControl.RotationHeadBinding(prepared).requireMatch(reread.headRecord);
        assertEquals(KanataDurableTxControl.STATE_PREPARED, prepared.state);
        assertEquals(KanataDurableTxControl.DIR_NONE, prepared.decisionDirection);
        assertEquals("BLOCKED_ROLLBACK_PREPARED", reread.recoveryAction);
        assertEquals(prior.generationId, prepared.activeGenerationId);
        assertEquals(targetId, prepared.targetGeneration.generationId);
        assertEquals(candidate.summaryDigest(), prepared.inputDigest);
        assertNotEquals(candidate.payloadId(), prepared.payloadId);
        byte[] payload = KanataDurableTxControl.readEncryptedPayload(context, root, prepared.payloadId, gate.txnId,
                KanataP7UnpublishedRotationSummary.PREPARED_ROLE, targetId, keys,
                KanataDurableTxControl.FaultInjector.NONE);
        try {
            assertTrue(prepared.inputDigest.equals(KanataDurableTxControl.sha256Hex(payload)));
            var json = new org.json.JSONObject(new String(payload, java.nio.charset.StandardCharsets.UTF_8));
            assertEquals(gate.inputDigest, json.getString("previousCredentialDigest"));
            assertEquals(gate.recordDigest, json.getString("gateRecordDigest"));
        } finally {
            java.util.Arrays.fill(payload, (byte) 0);
        }
        assertEquals(gate.inputDigest, KanataP7PreviousCredentialBinding.capture(
                context, reread.installation.installationId, gate.txnId));
        assertTrue(KanataP7PreviousReplayDatabaseVerifier.writersFenced());
        var checkpoint = new java.io.File(context.getCacheDir(), "p7-prepared-decision-cold-test");
        assertTrue("Prepared cold-start checkpoint must be new", checkpoint.createNewFile());
        try (var raw = new java.io.FileOutputStream(checkpoint); var out = new java.io.DataOutputStream(raw)) {
            out.writeInt(android.os.Process.myPid());
            out.writeLong(prepared.sequence);
            out.writeUTF(prepared.recordDigest);
            out.writeUTF(prepared.activeGenerationId);
            out.flush();
            raw.getFD().sync();
        }
        runReplayStage("PREPARED_TARGET_BOUND_OLD_STILL_ACTIVE");
    }

    @Test public void coldPreparedAcceptsOnlyOldCredentialAndDecidesPrevious() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals(34, Build.VERSION.SDK_INT);
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        assertEquals(PACKAGE, context.getPackageName());
        var checkpoint = new java.io.File(context.getCacheDir(), "p7-prepared-decision-cold-test");
        assertTrue(checkpoint.isFile());
        char[] current = COLD_FIXTURE_PASSWORD.toCharArray();
        char[] wrong = "Synthetic-P7-Wrong-Prepared".toCharArray();
        try (var input = new java.io.DataInputStream(new java.io.FileInputStream(checkpoint));
             var scenario = ActivityScenario.launch(MainActivity.class)) {
            assertNotEquals("Requires independent process after PREPARED", input.readInt(), android.os.Process.myPid());
            var root = KanataDurableTxControl.effectiveControlRoot(context);
            var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
            var initial = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
            var head = initial.headRecord;
            assertEquals("BLOCKED_ROLLBACK_PREPARED", initial.recoveryAction);
            assertEquals(input.readLong(), head.sequence);
            assertEquals(input.readUTF(), head.recordDigest);
            assertEquals(input.readUTF(), head.activeGenerationId);
            assertEquals(-1, input.read());
            var plugin = new AtomicReference<KanataSqlitePlugin>();
            var host = new AtomicReference<MainActivity>();
            scenario.onActivity(activity -> {
                host.set(activity);
                plugin.set((KanataSqlitePlugin) activity.getBridge().getPlugin("KanataSqlite").getInstance());
            });
            assertFalse(plugin.get().decideP7SyntheticAbortToPrevious(host.get(), wrong).get(25, TimeUnit.SECONDS));
            var stillPrepared = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
            new KanataDurableTxControl.RotationHeadBinding(head).requireMatch(stillPrepared.headRecord);
            assertTrue(plugin.get().decideP7SyntheticAbortToPrevious(host.get(), current).get(25, TimeUnit.SECONDS));
            var decided = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
            assertEquals("BLOCKED_REPLAY_PREVIOUS", decided.recoveryAction);
            assertEquals(head.sequence + 1L, decided.headRecord.sequence);
            assertEquals(head.preparedDigest, decided.headRecord.preparedDigest);
            assertEquals(head.activeGenerationId, decided.headRecord.activeGenerationId);
            assertEquals(head.targetGeneration.generationId, decided.headRecord.targetGeneration.generationId);
            assertEquals(KanataDurableTxControl.DIR_PREVIOUS, decided.headRecord.decisionDirection);
            assertFalse(decided.headRecord.abortOnly);
            assertTrue(KanataP7PreviousReplayDatabaseVerifier.writersFenced());
            var replay = new java.io.File(context.getCacheDir(), "p7-prepared-replay-cold-test");
            assertTrue(replay.createNewFile());
            try (var raw = new java.io.FileOutputStream(replay); var out = new java.io.DataOutputStream(raw)) {
                out.writeInt(android.os.Process.myPid());
                out.writeLong(decided.headRecord.sequence);
                out.writeUTF(decided.headRecord.recordDigest);
                out.writeUTF(decided.headRecord.activeGenerationId);
                out.flush();
                raw.getFD().sync();
            }
            runReplayStage("COLD_PREPARED_DECIDED_PREVIOUS");
        } finally {
            java.util.Arrays.fill(current, '\0');
            java.util.Arrays.fill(wrong, '\0');
            assertTrue(checkpoint.delete());
        }
    }

    @Test public void coldPreparedPreviousReplaysOriginalAndRecordsVerification() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals(34, Build.VERSION.SDK_INT);
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        assertEquals(PACKAGE, context.getPackageName());
        var checkpoint = new java.io.File(context.getCacheDir(), "p7-prepared-replay-cold-test");
        assertTrue(checkpoint.isFile());
        char[] current = COLD_FIXTURE_PASSWORD.toCharArray();
        char[] wrong = "Synthetic-P7-Wrong-Replay".toCharArray();
        try (var input = new java.io.DataInputStream(new java.io.FileInputStream(checkpoint));
             var scenario = ActivityScenario.launch(MainActivity.class)) {
            assertNotEquals(input.readInt(), android.os.Process.myPid());
            var root = KanataDurableTxControl.effectiveControlRoot(context);
            var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
            KanataDurableWriterCoordinator.initializeFromAuthoritativeState(context, root, keys);
            var state = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
            var head = state.headRecord;
            assertEquals("BLOCKED_REPLAY_PREVIOUS", state.recoveryAction);
            assertEquals(input.readLong(), head.sequence);
            assertEquals(input.readUTF(), head.recordDigest);
            assertEquals(input.readUTF(), head.activeGenerationId);
            assertEquals(-1, input.read());
            var expected = new KanataDurableTxControl.RotationHeadBinding(head);
            var stale = new KanataDurableTxControl.RotationHeadBinding(head.txnId, head.ownerId, head.epoch,
                    head.sequence + 1L, head.recordDigest);
            assertFalse(KanataP7UnpublishedRotationSummary.verifyPreparedPreviousAndRecord(context, wrong, expected));
            assertFalse(KanataP7UnpublishedRotationSummary.verifyPreparedPreviousAndRecord(context, current, stale));
            assertThrows(KanataDurableTxControl.TxControlException.class,
                    () -> KanataDurableTxControl.assertDecisionGenerationVerified(context, root, head, keys));
            assertFalse(KanataP7UnpublishedRotationSummary.publishPreparedPreviousCleanupPending(context, current, expected));
            assertTrue(KanataP7UnpublishedRotationSummary.verifyPreparedPreviousAndRecord(context, current, expected));
            KanataDurableTxControl.assertDecisionGenerationVerified(context, root, head, keys);
            var after = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
            expected.requireMatch(after.headRecord);
            assertEquals("BLOCKED_REPLAY_PREVIOUS", after.recoveryAction);
            assertTrue(KanataP7PreviousReplayDatabaseVerifier.writersFenced());
            var ready = new java.io.File(context.getCacheDir(), "p7-prepared-finalize-cold-test");
            assertTrue(ready.createNewFile());
            try (var raw = new java.io.FileOutputStream(ready); var out = new java.io.DataOutputStream(raw)) {
                out.writeInt(android.os.Process.myPid());
                out.writeUTF(head.recordDigest);
                out.flush();
                raw.getFD().sync();
            }
            runReplayStage("COLD_PREPARED_PREVIOUS_DATABASE_RECEIPT");
        } finally {
            java.util.Arrays.fill(current, '\0');
            java.util.Arrays.fill(wrong, '\0');
            assertTrue(checkpoint.delete());
        }
    }

    @Test public void coldPreparedPreviousFinalizesWithCleanupStillPending() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals(34, Build.VERSION.SDK_INT);
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        assertEquals(PACKAGE, context.getPackageName());
        var checkpoint = new java.io.File(context.getCacheDir(), "p7-prepared-finalize-cold-test");
        assertTrue(checkpoint.isFile());
        char[] current = COLD_FIXTURE_PASSWORD.toCharArray();
        char[] wrong = "Synthetic-P7-Wrong-Finalize".toCharArray();
        try (var input = new java.io.DataInputStream(new java.io.FileInputStream(checkpoint));
             var scenario = ActivityScenario.launch(MainActivity.class)) {
            assertNotEquals(input.readInt(), android.os.Process.myPid());
            var root = KanataDurableTxControl.effectiveControlRoot(context);
            var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
            KanataDurableWriterCoordinator.initializeFromAuthoritativeState(context, root, keys);
            var before = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
            var head = before.headRecord;
            assertEquals(input.readUTF(), head.recordDigest);
            assertEquals(-1, input.read());
            assertEquals("BLOCKED_REPLAY_PREVIOUS", before.recoveryAction);
            KanataDurableTxControl.assertDecisionGenerationVerified(context, root, head, keys);
            var expected = new KanataDurableTxControl.RotationHeadBinding(head);
            assertFalse(KanataP7UnpublishedRotationSummary.publishPreparedPreviousCleanupPending(context, wrong, expected));
            expected.requireMatch(KanataDurableTxControl.probe(context, root, keys,
                    KanataDurableTxControl.FaultInjector.NONE).headRecord);
            assertTrue(KanataP7UnpublishedRotationSummary.publishPreparedPreviousCleanupPending(context, current, expected));
            var after = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
            assertEquals("BLOCKED_FINALIZED_CLEANUP_PENDING", after.recoveryAction);
            assertEquals(head.sequence + 1L, after.headRecord.sequence);
            assertEquals(head.preparedDigest, after.headRecord.preparedDigest);
            assertEquals(head.payloadId, after.headRecord.payloadId);
            assertEquals(head.activeGenerationId, after.headRecord.activeGenerationId);
            assertEquals(head.participants, after.headRecord.cleanupPendingParticipants);
            assertTrue(after.headRecord.cleanupCompletedParticipants.isEmpty());
            assertTrue(KanataP7PreviousReplayDatabaseVerifier.writersFenced());
            var retirement = new java.io.File(context.getCacheDir(), "p7-prepared-retirement-cold-test");
            assertTrue(retirement.createNewFile());
            try (var raw = new java.io.FileOutputStream(retirement); var out = new java.io.DataOutputStream(raw)) {
                out.writeInt(android.os.Process.myPid());
                out.writeUTF(after.headRecord.recordDigest);
                out.flush();
                raw.getFD().sync();
            }
            runReplayStage("COLD_PREPARED_PREVIOUS_FINALIZED_PENDING");
        } finally {
            java.util.Arrays.fill(current, '\0');
            java.util.Arrays.fill(wrong, '\0');
            assertTrue(checkpoint.delete());
        }
    }

    @Test public void coldPreparedPreviousRetiresOnlyTargetAndKeepsCredentialFences() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals(34, Build.VERSION.SDK_INT);
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        assertEquals(PACKAGE, context.getPackageName());
        var checkpoint = new java.io.File(context.getCacheDir(), "p7-prepared-retirement-cold-test");
        assertTrue(checkpoint.isFile());
        char[] current = COLD_FIXTURE_PASSWORD.toCharArray();
        char[] wrong = "Synthetic-P7-Wrong-Retire".toCharArray();
        try (var input = new java.io.DataInputStream(new java.io.FileInputStream(checkpoint));
             var scenario = ActivityScenario.launch(MainActivity.class)) {
            assertNotEquals(input.readInt(), android.os.Process.myPid());
            var root = KanataDurableTxControl.effectiveControlRoot(context);
            var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
            KanataDurableWriterCoordinator.initializeFromAuthoritativeState(context, root, keys);
            var before = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
            var head = before.headRecord;
            assertEquals(input.readUTF(), head.recordDigest);
            assertEquals(-1, input.read());
            assertEquals("BLOCKED_FINALIZED_CLEANUP_PENDING", before.recoveryAction);
            var expected = new KanataDurableTxControl.RotationHeadBinding(head);
            var target = KanataDurableTxControl.generationDir(root, head.targetGeneration.generationId);
            assertTrue(target.isDirectory());
            assertFalse(KanataP7UnpublishedRotationSummary.retirePreparedPreviousTarget(context, wrong, expected));
            assertTrue(target.isDirectory());
            assertTrue(KanataP7UnpublishedRotationSummary.retirePreparedPreviousTarget(context, current, expected));
            var after = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
            assertEquals("BLOCKED_FINALIZED_CLEANUP_PENDING", after.recoveryAction);
            assertEquals(head.activeGenerationId, after.headRecord.activeGenerationId);
            assertEquals(head.payloadId, after.headRecord.payloadId);
            assertEquals(java.util.List.of("kanata-sqlite"), after.headRecord.cleanupCompletedParticipants);
            assertEquals(java.util.List.of("auth", "passwords"), after.headRecord.cleanupPendingParticipants);
            assertFalse(java.nio.file.Files.exists(target.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS));
            assertTrue(KanataP7PreviousReplayDatabaseVerifier.writersFenced());
            var retry = new KanataDurableTxControl.RotationHeadBinding(after.headRecord);
            assertTrue(KanataP7UnpublishedRotationSummary.retirePreparedPreviousTarget(context, current, retry));
            var currentHead = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
            var credentials = new java.io.File(context.getCacheDir(), "p7-prepared-credentials-cold-test");
            assertTrue(credentials.createNewFile());
            try (var raw = new java.io.FileOutputStream(credentials); var out = new java.io.DataOutputStream(raw)) {
                out.writeInt(android.os.Process.myPid());
                out.writeUTF(currentHead.headRecord.recordDigest);
                out.flush();
                raw.getFD().sync();
            }
            runReplayStage("COLD_PREPARED_PREVIOUS_TARGET_RETIRED");
        } finally {
            java.util.Arrays.fill(current, '\0');
            java.util.Arrays.fill(wrong, '\0');
            assertTrue(checkpoint.delete());
        }
    }

    @Test public void coldPreparedPreviousConfirmsRetainedCredentialsWithoutOpeningWriters() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals(34, Build.VERSION.SDK_INT);
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        assertEquals(PACKAGE, context.getPackageName());
        var checkpoint = new java.io.File(context.getCacheDir(), "p7-prepared-credentials-cold-test");
        assertTrue(checkpoint.isFile());
        char[] current = COLD_FIXTURE_PASSWORD.toCharArray();
        char[] wrong = "Synthetic-P7-Wrong-Retained-Credentials".toCharArray();
        try (var input = new java.io.DataInputStream(new java.io.FileInputStream(checkpoint));
             var scenario = ActivityScenario.launch(MainActivity.class)) {
            assertNotEquals(input.readInt(), android.os.Process.myPid());
            var root = KanataDurableTxControl.effectiveControlRoot(context);
            var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
            KanataDurableWriterCoordinator.initializeFromAuthoritativeState(context, root, keys);
            var before = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
            var head = before.headRecord;
            assertEquals(input.readUTF(), head.recordDigest);
            assertEquals(-1, input.read());
            assertEquals("BLOCKED_FINALIZED_CLEANUP_PENDING", before.recoveryAction);
            var expected = new KanataDurableTxControl.RotationHeadBinding(head);
            var auth = KanataP7PersistedAuthProbe.observeVerifiedSlot(context, current);
            assertNotNull(auth);
            var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
            var snapshot = prefs.getAll();
            assertFalse(KanataP7UnpublishedRotationSummary.retireTerminalPreparedCredentialPayload(
                    context, expected, KanataDurableTxControl.FaultInjector.NONE));
            assertFalse(KanataP7UnpublishedRotationSummary.confirmPreparedPreviousRetainedCredentials(context, wrong, expected));
            expected.requireMatch(KanataDurableTxControl.probe(context, root, keys,
                    KanataDurableTxControl.FaultInjector.NONE).headRecord);
            assertTrue(KanataP7UnpublishedRotationSummary.confirmPreparedPreviousRetainedCredentials(context, current, expected));
            var ready = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
            assertEquals("READY", ready.recoveryAction);
            assertEquals(head.activeGenerationId, ready.headRecord.activeGenerationId);
            assertEquals(head.participants, ready.headRecord.cleanupCompletedParticipants);
            assertTrue(auth.stillCurrent());
            assertTrue(snapshot.equals(prefs.getAll()));
            assertTrue(KanataP7PreviousReplayDatabaseVerifier.writersFenced());
            var vault = new KanataP7TestPreviousVault.Binding(
                    KanataDurableTxControl.sha256Hex(prefs.getString("my_password_vault_encrypted", null)
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                    KanataDurableTxControl.sha256Hex(prefs.getString("my_password_vault_categories_encrypted", null)
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            KanataP7TestPreviousVault.verify(context, COLD_FIXTURE_PASSWORD, vault);
            var writeCheckpoint = new java.io.File(context.getCacheDir(), "p7-rotation-ready-cold-test");
            assertTrue(writeCheckpoint.createNewFile());
            try (var raw = new java.io.FileOutputStream(writeCheckpoint); var out = new java.io.DataOutputStream(raw)) {
                out.writeInt(android.os.Process.myPid());
                out.writeUTF(ready.headRecord.recordDigest);
                out.writeUTF(ready.headRecord.activeGenerationId);
                KanataP7TestPreviousVault.writeBinding(out, vault);
                out.flush();
                raw.getFD().sync();
            }
            assertTerminalPreparedPayloadRetired(context, root, ready.headRecord);
            runReplayStage("COLD_PREPARED_PREVIOUS_CREDENTIALS_READY_FENCED");
        } finally {
            java.util.Arrays.fill(current, '\0');
            java.util.Arrays.fill(wrong, '\0');
            assertTrue(checkpoint.delete());
        }
    }

    @Test public void coldPreparedSelectsTargetButLeavesCredentialsAndWritersUnchanged() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals(34, Build.VERSION.SDK_INT);
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        assertEquals(PACKAGE, context.getPackageName());
        var checkpoint = new java.io.File(context.getCacheDir(), "p7-prepared-decision-cold-test");
        assertTrue(checkpoint.isFile());
        char[] old = COLD_FIXTURE_PASSWORD.toCharArray();
        char[] next = COLD_TARGET_PASSWORD.toCharArray();
        try (var input = new java.io.DataInputStream(new java.io.FileInputStream(checkpoint));
             var scenario = ActivityScenario.launch(MainActivity.class)) {
            assertNotEquals(input.readInt(), android.os.Process.myPid());
            var root = KanataDurableTxControl.effectiveControlRoot(context);
            var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
            KanataDurableWriterCoordinator.initializeFromAuthoritativeState(context, root, keys);
            var before = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
            var head = before.headRecord;
            assertEquals("BLOCKED_ROLLBACK_PREPARED", before.recoveryAction);
            assertEquals(input.readLong(), head.sequence);
            assertEquals(input.readUTF(), head.recordDigest);
            assertEquals(input.readUTF(), head.activeGenerationId);
            assertEquals(-1, input.read());
            var expected = new KanataDurableTxControl.RotationHeadBinding(head);
            var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
            var snapshot = prefs.getAll();
            java.util.function.BooleanSupplier foreground = () -> scenario.getState() == Lifecycle.State.RESUMED;
            assertFalse(KanataP7UnpublishedRotationSummary.decidePreparedTarget(context, expected, old, old, foreground));
            expected.requireMatch(KanataDurableTxControl.probe(context, root, keys,
                    KanataDurableTxControl.FaultInjector.NONE).headRecord);
            assertTrue(KanataP7UnpublishedRotationSummary.decidePreparedTarget(context, expected, old, next, foreground));
            var after = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
            assertEquals("BLOCKED_REPLAY_TARGET", after.recoveryAction);
            assertEquals(head.targetGeneration.generationId, after.headRecord.activeGenerationId);
            assertEquals(head.preparedDigest, after.headRecord.preparedDigest);
            assertEquals(head.sequence + 1L, after.headRecord.sequence);
            assertFalse(KanataP7NativeAbortGate.decidePrevious(context, old, foreground));
            new KanataDurableTxControl.RotationHeadBinding(after.headRecord).requireMatch(KanataDurableTxControl.probe(
                    context, root, keys, KanataDurableTxControl.FaultInjector.NONE).headRecord);
            assertTrue(snapshot.equals(prefs.getAll()));
            assertTrue(KanataP7PreviousReplayDatabaseVerifier.writersFenced());
            var replay = new java.io.File(context.getCacheDir(), "p7-target-replay-cold-test");
            assertTrue(replay.createNewFile());
            try (var raw = new java.io.FileOutputStream(replay); var out = new java.io.DataOutputStream(raw)) {
                out.writeInt(android.os.Process.myPid());
                out.writeUTF(after.headRecord.recordDigest);
                out.flush();
                raw.getFD().sync();
            }
            runReplayStage("COLD_PREPARED_TARGET_DECIDED_FENCED");
        } finally {
            java.util.Arrays.fill(old, '\0');
            java.util.Arrays.fill(next, '\0');
            assertTrue(checkpoint.delete());
        }
    }

    @Test public void coldDecidedTargetPromotesExactCredentialsWithoutOpeningWriters() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals(34, Build.VERSION.SDK_INT);
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        assertEquals(PACKAGE, context.getPackageName());
        var checkpoint = new java.io.File(context.getCacheDir(), "p7-target-replay-cold-test");
        assertTrue(checkpoint.isFile());
        char[] old = COLD_FIXTURE_PASSWORD.toCharArray();
        char[] next = COLD_TARGET_PASSWORD.toCharArray();
        try (var input = new java.io.DataInputStream(new java.io.FileInputStream(checkpoint));
             var scenario = ActivityScenario.launch(MainActivity.class)) {
            assertNotEquals(input.readInt(), android.os.Process.myPid());
            var root = KanataDurableTxControl.effectiveControlRoot(context);
            var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
            KanataDurableWriterCoordinator.initializeFromAuthoritativeState(context, root, keys);
            var before = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
            var head = before.headRecord;
            assertEquals(input.readUTF(), head.recordDigest);
            assertEquals(-1, input.read());
            assertEquals("BLOCKED_REPLAY_TARGET", before.recoveryAction);
            var expected = new KanataDurableTxControl.RotationHeadBinding(head);
            var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
            var original = prefs.getAll();
            assertTrue(KanataP7PersistedAuthProbe.verifyPersisted(context, old));
            assertFalse(KanataP7UnpublishedRotationSummary.replayPreparedTargetCredentials(context, old, expected));
            assertTrue(original.equals(prefs.getAll()));
            assertTrue(KanataP7UnpublishedRotationSummary.replayPreparedTargetCredentials(context, next, expected));
            var promoted = prefs.getAll();
            assertFalse(original.equals(promoted));
            assertTrue(KanataP7UnpublishedRotationSummary.replayPreparedTargetCredentials(context, next, expected));
            assertTrue(promoted.equals(prefs.getAll()));
            assertFalse(KanataP7PersistedAuthProbe.verifyPersisted(context, old));
            assertTrue(KanataP7PersistedAuthProbe.verifyPersisted(context, next));
            assertTrue(KanataP7TestPreviousVault.SAMPLE_RECORD.equals(KanataP7TestPreviousVault.unwrap(
                    prefs.getString("my_password_vault_encrypted", null), COLD_TARGET_PASSWORD)));
            assertTrue(KanataP7TestPreviousVault.SAMPLE_CATEGORIES.equals(KanataP7TestPreviousVault.unwrap(
                    prefs.getString("my_password_vault_categories_encrypted", null), COLD_TARGET_PASSWORD)));
            var after = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
            expected.requireMatch(after.headRecord);
            assertEquals("BLOCKED_REPLAY_TARGET", after.recoveryAction);
            assertTrue(KanataP7PreviousReplayDatabaseVerifier.writersFenced());
            var verify = new java.io.File(context.getCacheDir(), "p7-target-verify-cold-test");
            assertTrue(verify.createNewFile());
            try (var raw = new java.io.FileOutputStream(verify); var out = new java.io.DataOutputStream(raw)) {
                out.writeInt(android.os.Process.myPid());
                out.writeUTF(after.headRecord.recordDigest);
                out.flush();
                raw.getFD().sync();
            }
            runReplayStage("COLD_TARGET_CREDENTIALS_PROMOTED_FENCED");
        } finally {
            java.util.Arrays.fill(old, '\0');
            java.util.Arrays.fill(next, '\0');
            assertTrue(checkpoint.delete());
        }
    }

    @Test public void coldPromotedTargetVerifiesNewStoreAndFinalizesPending() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals(34, Build.VERSION.SDK_INT);
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        assertEquals(PACKAGE, context.getPackageName());
        var checkpoint = new java.io.File(context.getCacheDir(), "p7-target-verify-cold-test");
        assertTrue(checkpoint.isFile());
        char[] old = COLD_FIXTURE_PASSWORD.toCharArray();
        char[] next = COLD_TARGET_PASSWORD.toCharArray();
        try (var input = new java.io.DataInputStream(new java.io.FileInputStream(checkpoint));
             var scenario = ActivityScenario.launch(MainActivity.class)) {
            assertNotEquals(input.readInt(), android.os.Process.myPid());
            var root = KanataDurableTxControl.effectiveControlRoot(context);
            var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
            KanataDurableWriterCoordinator.initializeFromAuthoritativeState(context, root, keys);
            var before = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
            var head = before.headRecord;
            assertEquals(input.readUTF(), head.recordDigest);
            assertEquals(-1, input.read());
            assertEquals("BLOCKED_REPLAY_TARGET", before.recoveryAction);
            var expected = new KanataDurableTxControl.RotationHeadBinding(head);
            var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
            var exact = prefs.getAll();
            assertFalse(KanataP7UnpublishedRotationSummary.recordPreparedTargetVerification(context, old, expected));
            assertFalse(KanataP7UnpublishedRotationSummary.publishPreparedTargetCleanupPending(context, next, expected));
            expected.requireMatch(KanataDurableTxControl.probe(context, root, keys,
                    KanataDurableTxControl.FaultInjector.NONE).headRecord);
            assertTrue(KanataP7UnpublishedRotationSummary.recordPreparedTargetVerification(context, next, expected));
            KanataDurableTxControl.assertDecisionGenerationVerified(context, root, head, keys);
            runReplayStage("COLD_TARGET_DATABASE_RECEIPT");
            assertTrue(KanataP7UnpublishedRotationSummary.publishPreparedTargetCleanupPending(context, next, expected));
            var after = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
            assertEquals("BLOCKED_FINALIZED_CLEANUP_PENDING", after.recoveryAction);
            assertEquals(head.activeGenerationId, after.headRecord.activeGenerationId);
            assertEquals(head.participants, after.headRecord.cleanupPendingParticipants);
            assertTrue(after.headRecord.cleanupCompletedParticipants.isEmpty());
            assertTrue(exact.equals(prefs.getAll()));
            assertTrue(KanataP7PreviousReplayDatabaseVerifier.writersFenced());
            try (var output = new java.io.DataOutputStream(new java.io.FileOutputStream(
                    new java.io.File(context.getCacheDir(), "p7-target-retire-cold-test")))) {
                output.writeInt(android.os.Process.myPid());
                output.writeUTF(after.headRecord.recordDigest);
            }
            runReplayStage("COLD_TARGET_FINALIZED_PENDING");
        } finally {
            java.util.Arrays.fill(old, '\0');
            java.util.Arrays.fill(next, '\0');
            assertTrue(checkpoint.delete());
        }
    }

    @Test public void coldFinalizedTargetRetiresPreviousAndKeepsWritersClosed() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals(34, Build.VERSION.SDK_INT);
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        assertEquals(PACKAGE, context.getPackageName());
        var checkpoint = new java.io.File(context.getCacheDir(), "p7-target-retire-cold-test");
        assertTrue(checkpoint.isFile());
        char[] old = COLD_FIXTURE_PASSWORD.toCharArray();
        char[] next = COLD_TARGET_PASSWORD.toCharArray();
        try (var input = new java.io.DataInputStream(new java.io.FileInputStream(checkpoint));
             var scenario = ActivityScenario.launch(MainActivity.class)) {
            assertNotEquals(input.readInt(), android.os.Process.myPid());
            var root = KanataDurableTxControl.effectiveControlRoot(context);
            var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
            var faults = KanataDurableTxControl.FaultInjector.NONE;
            KanataDurableWriterCoordinator.initializeFromAuthoritativeState(context, root, keys);
            var head = KanataDurableTxControl.probe(context, root, keys, faults).headRecord;
            assertEquals(input.readUTF(), head.recordDigest);
            assertEquals(-1, input.read());
            var expected = new KanataDurableTxControl.RotationHeadBinding(head);
            var previous = KanataDurableTxControl.generationDir(root, head.previousGeneration.generationId);
            var target = KanataDurableTxControl.generationDir(root, head.targetGeneration.generationId);
            var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
            var exact = prefs.getAll();
            assertTrue(previous.isDirectory() && target.isDirectory());
            assertFalse(KanataP7UnpublishedRotationSummary.confirmPreparedTargetInstalledCredentials(context, next, expected));
            assertFalse(KanataP7UnpublishedRotationSummary.retirePreparedTargetPrevious(context, old, expected));
            expected.requireMatch(KanataDurableTxControl.probe(context, root, keys, faults).headRecord);
            assertTrue(previous.isDirectory());
            assertTrue(KanataP7UnpublishedRotationSummary.retirePreparedTargetPrevious(context, next, expected));
            var after = KanataDurableTxControl.probe(context, root, keys, faults);
            assertEquals("BLOCKED_FINALIZED_CLEANUP_PENDING", after.recoveryAction);
            assertEquals(head.activeGenerationId, after.headRecord.activeGenerationId);
            assertEquals(java.util.List.of("auth", "passwords"), after.headRecord.cleanupPendingParticipants);
            assertEquals(java.util.List.of("kanata-sqlite"), after.headRecord.cleanupCompletedParticipants);
            assertFalse(java.nio.file.Files.exists(previous.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS));
            assertTrue(target.isDirectory());
            assertFalse(KanataP7UnpublishedRotationSummary.retirePreparedTargetPrevious(context, next, expected));
            var retry = new KanataDurableTxControl.RotationHeadBinding(after.headRecord);
            assertTrue(KanataP7UnpublishedRotationSummary.retirePreparedTargetPrevious(context, next, retry));
            retry.requireMatch(KanataDurableTxControl.probe(context, root, keys, faults).headRecord);
            assertTrue(exact.equals(prefs.getAll()));
            assertTrue(KanataP7PreviousReplayDatabaseVerifier.writersFenced());
            writeTargetHeadCheckpoint(context, "p7-target-credentials-cold-test", after.headRecord, null);
            runReplayStage("COLD_TARGET_PREVIOUS_RETIRED_FENCED");
        } finally {
            java.util.Arrays.fill(old, '\0');
            java.util.Arrays.fill(next, '\0');
            assertTrue(checkpoint.delete());
        }
    }

    @Test public void coldTargetConfirmsInstalledCredentialsWithoutReopeningWriters() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals(34, Build.VERSION.SDK_INT);
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        assertEquals(PACKAGE, context.getPackageName());
        var checkpoint = new java.io.File(context.getCacheDir(), "p7-target-credentials-cold-test");
        assertTrue(checkpoint.isFile());
        char[] old = COLD_FIXTURE_PASSWORD.toCharArray();
        char[] next = COLD_TARGET_PASSWORD.toCharArray();
        try (var input = new java.io.DataInputStream(new java.io.FileInputStream(checkpoint));
             var scenario = ActivityScenario.launch(MainActivity.class)) {
            assertNotEquals(input.readInt(), android.os.Process.myPid());
            var root = KanataDurableTxControl.effectiveControlRoot(context);
            var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
            var faults = KanataDurableTxControl.FaultInjector.NONE;
            KanataDurableWriterCoordinator.initializeFromAuthoritativeState(context, root, keys);
            var head = KanataDurableTxControl.probe(context, root, keys, faults).headRecord;
            assertEquals(input.readUTF(), head.recordDigest);
            assertEquals(-1, input.read());
            var expected = new KanataDurableTxControl.RotationHeadBinding(head);
            var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
            var exact = prefs.getAll();
            assertFalse(KanataP7UnpublishedRotationSummary.retireTerminalPreparedCredentialPayload(context, expected, faults));
            assertFalse(KanataP7UnpublishedRotationSummary.confirmPreparedTargetInstalledCredentials(context, old, expected));
            expected.requireMatch(KanataDurableTxControl.probe(context, root, keys, faults).headRecord);
            assertTrue(KanataP7UnpublishedRotationSummary.confirmPreparedTargetInstalledCredentials(context, next, expected));
            var ready = KanataDurableTxControl.probe(context, root, keys, faults);
            assertEquals("READY", ready.recoveryAction);
            assertEquals(head.activeGenerationId, ready.headRecord.activeGenerationId);
            assertEquals(head.participants, ready.headRecord.cleanupCompletedParticipants);
            assertTrue(exact.equals(prefs.getAll()));
            assertTrue(KanataP7PreviousReplayDatabaseVerifier.writersFenced());
            var vault = new KanataP7TestPreviousVault.Binding(
                    KanataDurableTxControl.sha256Hex(prefs.getString("my_password_vault_encrypted", null)
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                    KanataDurableTxControl.sha256Hex(prefs.getString("my_password_vault_categories_encrypted", null)
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            KanataP7TestPreviousVault.verify(context, COLD_TARGET_PASSWORD, vault);
            writeTargetHeadCheckpoint(context, "p7-target-ready-cold-test", ready.headRecord, vault);
            assertTerminalPreparedPayloadRetired(context, root, ready.headRecord);
            runReplayStage("COLD_TARGET_CREDENTIALS_READY_FENCED");
        } finally {
            java.util.Arrays.fill(old, '\0');
            java.util.Arrays.fill(next, '\0');
            assertTrue(checkpoint.delete());
        }
    }

    private static void assertTerminalPreparedPayloadRetired(Context context, java.io.File root,
            KanataDurableTxControl.ControlRecord head) throws Exception {
        var dir = new java.io.File(root, "payloads");
        var file = new java.io.File(dir, head.payloadId + ".aead.json");
        assertTrue(file.isFile());
        var expected = new KanataDurableTxControl.RotationHeadBinding(head);
        var faults = KanataDurableTxControl.FaultInjector.NONE;
        // Absence before a valid retirement intent must not be accepted as successful cleanup.
        var held = new java.io.File(dir, "p7-test-held-payload");
        assertTrue(file.renameTo(held));
        try {
            assertFalse(KanataP7UnpublishedRotationSummary.retireTerminalPreparedCredentialPayload(
                    context, expected, faults));
        } finally {
            assertTrue(held.renameTo(file));
        }
        var remaining = new java.util.HashSet<>(java.util.Arrays.asList(dir.list()));
        remaining.remove(file.getName());
        assertFalse(KanataP7UnpublishedRotationSummary.retireTerminalPreparedCredentialPayload(
                context, expected, new KanataDurableTxControl.FaultInjector() {
                    @Override public void beforeParentDirFsync(String label) throws java.io.IOException {
                        if ("p7-prepared-payload-retirement".equals(label)) throw new java.io.IOException("test stop after unlink");
                    }
                }));
        assertFalse(java.nio.file.Files.exists(file.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS));
        assertTrue(KanataP7UnpublishedRotationSummary.retireTerminalPreparedCredentialPayload(context, expected, faults));
        var actual = new java.util.HashSet<>(java.util.Arrays.asList(dir.list()));
        assertTrue(actual.remove("p7-prepared-payload-retirement-" + head.recordDigest + ".json"));
        assertEquals(remaining, actual);
        var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        var reread = KanataDurableTxControl.probe(context, root, keys, faults);
        assertEquals("READY", reread.recoveryAction);
        expected.requireMatch(reread.headRecord);
        assertTrue(KanataP7PreviousReplayDatabaseVerifier.writersFenced());
        runReplayStage("TERMINAL_PREPARED_PAYLOAD_RETIRED_FENCED");
    }

    private static void writeTargetHeadCheckpoint(Context context, String name, KanataDurableTxControl.ControlRecord head,
            KanataP7TestPreviousVault.Binding vault) throws Exception {
        var file = new java.io.File(context.getCacheDir(), name);
        assertTrue(file.createNewFile());
        try (var raw = new java.io.FileOutputStream(file); var output = new java.io.DataOutputStream(raw)) {
            output.writeInt(android.os.Process.myPid());
            output.writeUTF(head.recordDigest);
            if (vault != null) {
                output.writeUTF(head.activeGenerationId);
                KanataP7TestPreviousVault.writeBinding(output, vault);
            }
            output.flush();
            raw.getFD().sync();
        }
    }

    private static void verifyOldAbort(Context context, java.io.File root, MainActivity host,
            KanataSqlitePlugin plugin, KanataDurableTxControl.AuthoritativeState gate,
            KanataP7TestPreviousVault.Binding vaultBinding) throws Exception {
        var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        char[] wrong = "Synthetic-P7-Not-The-Old-Password".toCharArray();
        char[] current = COLD_FIXTURE_PASSWORD.toCharArray();
        try {
            assertFalse(plugin.decideP7SyntheticAbortToPrevious(host, wrong).get(20, TimeUnit.SECONDS));
            var unchanged = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
            assertEquals(gate.headRecord.sequence, unchanged.headRecord.sequence);
            assertEquals(gate.headRecord.recordDigest, unchanged.headRecord.recordDigest);
            KanataP7TestPreviousVault.verify(context, COLD_FIXTURE_PASSWORD, vaultBinding);
            // Attribute a denial to persisted Auth, sealed generation, or the guarded transition.
            // Keep the original end-to-end assertion; log only fixed synthetic test categories.
            var auth = KanataP7PersistedAuthProbe.observeVerifiedSlot(context, current);
            assertNotNull("P7_ABORT_TEST_OLD_AUTH_REFUSED", auth);
            assertTrue("P7_ABORT_TEST_OLD_AUTH_CHANGED", auth.stillCurrent());
            try (var lock = KanataDurableTxControl.acquireControlLock(root)) {
                try {
                    KanataDurableTxControl.verifyGenerationMaterialsOnDisk(root, gate.headRecord.previousGeneration);
                } catch (KanataDurableTxControl.TxControlException refused) {
                    String category = switch (refused.code) {
                        case "GENERATION_DB_MISMATCH" -> "DB_CHANGED";
                        case "GENERATION_ENVELOPE_MISMATCH" -> "ENVELOPE_CHANGED";
                        case "GENERATION_MATERIAL_MISSING" -> "MATERIAL_MISSING";
                        default -> "UNVERIFIED";
                    };
                    org.junit.Assert.fail("P7_ABORT_TEST_GENERATION_" + category);
                }
            }
            boolean applied = plugin.decideP7SyntheticAbortToPrevious(host, current).get(25, TimeUnit.SECONDS);
            if (!applied) {
                var refused = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
                String phase = refused.headRecord == null ? "UNKNOWN"
                        : KanataDurableTxControl.STATE_PREPARED.equals(refused.headRecord.state) ? "AFTER_PREPARED"
                        : KanataDurableTxControl.STATE_GATE.equals(refused.headRecord.state) ? "BEFORE_PREPARED"
                        : "OTHER";
                org.junit.Assert.fail("P7_ABORT_TEST_TRANSITION_REFUSED_" + phase);
            }
            var decided = KanataDurableTxControl.probe(context, root, keys, KanataDurableTxControl.FaultInjector.NONE);
            assertTrue(decided.blocked);
            assertEquals("BLOCKED_REPLAY_PREVIOUS", decided.recoveryAction);
            assertEquals(KanataDurableTxControl.STATE_DECISION, decided.headRecord.state);
            assertEquals(KanataDurableTxControl.DIR_PREVIOUS, decided.headRecord.decisionDirection);
            assertTrue(decided.headRecord.abortOnly);
            assertEquals(gate.headRecord.txnId, decided.headRecord.txnId);
            assertEquals(gate.headRecord.sequence + 2L, decided.headRecord.sequence);
            assertEquals(gate.headRecord.activeGenerationId, decided.headRecord.activeGenerationId);
            assertTrue(gate.headRecord.inputDigest.matches("[a-f0-9]{64}"));
            assertEquals(gate.headRecord.inputDigest, decided.headRecord.inputDigest);
            assertNull(decided.headRecord.targetGeneration);
            assertTrue(decided.headRecord.payloadId.isEmpty());
            assertNotNull(KanataP7PersistedAuthProbe.observeVerifiedSlot(context, current));
            assertFalse(plugin.decideP7SyntheticAbortToPrevious(host, current).get(20, TimeUnit.SECONDS));
            assertThrows(KanataDurableTxControl.TxControlException.class,
                () -> KanataDurableWriterCoordinator.acquireCredentialLease(context, root, "p7-qa-abort-decision"));
            var checkpoint = new java.io.File(context.getCacheDir(), "p7-rotation-decision-cold-test");
            assertTrue("Decision checkpoint must be new", checkpoint.createNewFile());
            try (var file = new java.io.FileOutputStream(checkpoint);
                 var output = new java.io.DataOutputStream(file)) {
                output.writeInt(android.os.Process.myPid());
                output.writeLong(decided.headRecord.sequence);
                output.writeUTF(decided.headRecord.recordDigest);
                output.writeUTF(decided.headRecord.activeGenerationId);
                KanataP7TestPreviousVault.writeBinding(output, vaultBinding);
                output.flush();
                file.getFD().sync();
            }
        } finally {
            java.util.Arrays.fill(wrong, '\0');
            java.util.Arrays.fill(current, '\0');
        }
    }

    private static void exerciseLiveApp(boolean maintenance, boolean stopDuringDrain, boolean persistGate,
            boolean coldCheckpoint) throws Exception {
        exerciseLiveApp(maintenance, stopDuringDrain, persistGate, coldCheckpoint, false);
    }

    private static void exerciseLiveApp(boolean maintenance, boolean stopDuringDrain, boolean persistGate,
            boolean coldCheckpoint, boolean absentVault) throws Exception {
        exerciseLiveApp(maintenance, stopDuringDrain, persistGate, coldCheckpoint, absentVault, false);
    }

    private static void exerciseLiveApp(boolean maintenance, boolean stopDuringDrain, boolean persistGate,
            boolean coldCheckpoint, boolean absentVault, boolean settingsRotationFixture) throws Exception {
        exerciseLiveApp(maintenance, stopDuringDrain, persistGate, coldCheckpoint, absentVault,
                settingsRotationFixture, false);
    }

    private static void exerciseLiveApp(boolean maintenance, boolean stopDuringDrain, boolean persistGate,
            boolean coldCheckpoint, boolean absentVault, boolean settingsRotationFixture, boolean categoryOnlyVault)
            throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var context = instrumentation.getTargetContext();
        assertEquals(34, Build.VERSION.SDK_INT);
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        assertEquals(PACKAGE, context.getPackageName());
        assertEquals(PACKAGE, BuildConfig.APPLICATION_ID);
        var exactRoot = KanataDurableTxControl.defaultControlRoot(context);
        assertFalse("Requires fresh isolated install, never clear or reuse existing storage", exactRoot.exists());
        var lockPath = new java.io.File(exactRoot, KanataDurableTxControl.LOCK_FILE_NAME);
        var priorEnrollmentLock = new AtomicReference<android.system.StructStat>();
        boolean preserveExistingEnrollmentLock = !maintenance && !settingsRotationFixture;
        var plugin = new AtomicReference<KanataSqlitePlugin>();
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            // The Android accessibility action + physical Enter did not reach the home UI
            // in CI. Drive the same bundled Vue form and buttons inside this exact WebView
            // instead. No direct API unlock, credentials from disk, DOM dump or test bridge.
            String password = (coldCheckpoint || requiresChatColdCheckpoint()) ? COLD_FIXTURE_PASSWORD
                : "Synthetic-P7-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
            if (preserveExistingEnrollmentLock) {
                scenario.onActivity(activity -> {
                    var firstInstall = activity.getBridge().getPlugin("KanataP7FirstInstall");
                    assertNotNull(firstInstall);
                    var fixture = (KanataP7FirstInstallPlugin) firstInstall.getInstance();
                    fixture.armFixtureBeforeBegin(() -> {
                        char[] borrowed = password.toCharArray();
                        try {
                            if (KanataP7PersistedAuthProbe.observeVerifiedSlot(context, borrowed) == null
                                    || !KanataDurableTxControl.onlyVerifiedP7QaUninitializedRootEntries(exactRoot)) {
                                throw new IllegalStateException("P7_BOOTSTRAP_FIXTURE_AUTH_NOT_READY");
                            }
                            try (var lock = KanataDurableTxControl.acquireControlLock(exactRoot)) {
                                var stat = android.system.Os.lstat(lockPath.getPath());
                                if (lock.dev != stat.st_dev || lock.ino != stat.st_ino) {
                                    throw new IllegalStateException("P7_BOOTSTRAP_FIXTURE_NOT_ARMED");
                                }
                                priorEnrollmentLock.set(stat);
                            }
                        } catch (Exception rejected) {
                            throw new IllegalStateException("P7_BOOTSTRAP_FIXTURE_AUTH_NOT_READY", rejected);
                        } finally {
                            java.util.Arrays.fill(borrowed, '\0');
                        }
                    });
                });
            }
            // Establish a responding, eligible renderer before the first mutating
            // action. Missing callbacks can retry this read-only observation only.
            awaitReadiness(scenario, "initial auth ready", """
                if (!performance.getEntriesByName('kanata:p7:boot:p7-fresh', 'mark').length
                    || performance.getEntriesByName('kanata:p7:boot:blocked', 'mark').length) return false;
                const input = document.querySelector('input[type=password][placeholder="输入主密码"]');
                const submit = [...document.querySelectorAll('button.lock-btn')]
                    .find(b => b.textContent.trim() === '初始化并进入' && visible(b) && !b.disabled);
                return Boolean(input && visible(input) && !input.disabled && submit);
                """);
            UiActionCallbackTimeout initialAuthCallbackLost = null;
            try {
                awaitAction(scenario, "initial auth submit", """
                    if (!performance.getEntriesByName('kanata:p7:boot:p7-fresh', 'mark').length
                        || performance.getEntriesByName('kanata:p7:boot:blocked', 'mark').length) return false;
                    const input = document.querySelector('input[type=password][placeholder="输入主密码"]');
                    const submit = [...document.querySelectorAll('button.lock-btn')]
                        .find(b => b.textContent.trim() === '初始化并进入' && visible(b) && !b.disabled);
                    if (!input || !visible(input) || input.disabled || !submit) return false;
                    input.value = '%s';
                    input.dispatchEvent(new Event('input', {bubbles: true}));
                    submit.click();
                    return true;
                    """.formatted(password));
            } catch (UiActionCallbackTimeout lost) {
                // The WebView may execute the click before losing its callback.
                // Never issue another submit. Only accept independent observation of
                // the home state and exact persisted Auth, then run every downstream
                // native lifecycle and data assertion unchanged.
                initialAuthCallbackLost = lost;
                runReplayStage("FIRST_INSTALL_AUTH_ACTION_ACK_MISSING");
            }
            try {
                // Wait for the WebView to answer a read-only readiness check before issuing the single navigation tap.
                awaitReadiness(scenario, "home navigation ready", """
                    const menu = document.querySelector('button[aria-label="打开导航菜单"]');
                    return Boolean(menu && visible(menu) && !menu.disabled);
                    """);
                if (initialAuthCallbackLost != null) {
                    char[] borrowed = password.toCharArray();
                    try {
                        assertNotNull("Lost initial Auth callback requires verified persisted Auth",
                            KanataP7PersistedAuthProbe.observeVerifiedSlot(context, borrowed));
                    } finally {
                        java.util.Arrays.fill(borrowed, (char) 0);
                    }
                    runReplayStage("FIRST_INSTALL_AUTH_ACTION_OBSERVED_WITHOUT_ACK");
                }
            } catch (Exception | AssertionError unverified) {
                if (initialAuthCallbackLost != null) unverified.addSuppressed(initialAuthCallbackLost);
                throw unverified;
            }
            awaitAction(scenario, "home navigation", """
                const menu = document.querySelector('button[aria-label="打开导航菜单"]');
                if (!menu || !visible(menu) || menu.disabled) return false;
                menu.click();
                return true;
                """);
            awaitAction(scenario, "Kanata navigation", """
                const drawer = document.querySelector('aside.drawer.open[aria-label="主导航"]');
                const entry = [...(drawer?.querySelectorAll('[role=button]') ?? [])]
                    .find(n => visible(n) && n.querySelector('.drawer-item-label')?.textContent.trim() === '彼方 · Kanata');
                if (!entry || entry.getAttribute('aria-disabled') === 'true') return false;
                const rect = entry.getBoundingClientRect();
                const hit = document.elementFromPoint(rect.left + rect.width / 2, rect.top + rect.height / 2);
                if (!hit || !entry.contains(hit)) return false;
                entry.click();
                return true;
                """);
            awaitReadiness(scenario, "ready empty SQLite view", """
                const view = document.querySelector('[data-test="kanata-p7-sqlite-view"][aria-busy=false]');
                const state = view?.querySelector('[role=status]');
                return Boolean(state && visible(state) && state.textContent.trim() === '新库中暂无世界。');
                """);
            if (preserveExistingEnrollmentLock) {
                var snapshot = priorEnrollmentLock.get();
                assertNotNull("The exact native first-install fixture ran after persisted Auth", snapshot);
                var bootLock = android.system.Os.lstat(lockPath.getPath());
                assertEquals(snapshot.st_dev, bootLock.st_dev);
                assertEquals(snapshot.st_ino, bootLock.st_ino);
                runReplayStage("FIRST_INSTALL_VERIFIED_EXISTING_LOCK_INODE_RETAINED");
            }

            scenario.onActivity(activity -> {
                var bridge = activity.getBridge();
                assertNotNull(bridge);
                var handle = bridge.getPlugin("KanataSqlite");
                assertNotNull(handle);
                assertTrue(handle.getInstance() instanceof KanataSqlitePlugin);
                plugin.set((KanataSqlitePlugin) handle.getInstance());
            });
            var host = new AtomicReference<MainActivity>();
            scenario.onActivity(host::set);
            if (settingsRotationFixture) {
                verifyDurableSettingsDialogFixture(scenario, context, password, categoryOnlyVault);
                return;
            }
            if (maintenance) {
                if (absentVault) {
                    assertTrue(persistGate && !stopDuringDrain && !coldCheckpoint);
                    var root = KanataDurableTxControl.effectiveControlRoot(context);
                    String previousLayout = KanataP7TestPreviousVault.establishAbsentPair(context, root, password);
                    runReplayStage("SETTINGS_ROTATION_FIRST_UNLOCK_VAULT_" + previousLayout);
                }
                verifyAuthenticatedMaintenanceDrain(scenario, host.get(), plugin.get(), password, stopDuringDrain, persistGate, coldCheckpoint);
                if (absentVault) verifyAbsentVaultNativePromotion(scenario, context, password);
                return;
            }
            verifyNativePromptAgainstOpenWorker(scenario, host.get(), plugin.get(), password);
            verifyIsolatedRestorePreviewBridge(scenario);
            var restoreOwner = verifyRestoreReviewOwner(host.get(), plugin.get(), password);
            assertFalse("An owner cannot serve as its own post-pause proof",
                    plugin.get().verifyP7RestoreReviewStoreContinuity(host.get(), restoreOwner, restoreOwner)
                        .get(5, TimeUnit.SECONDS));
            var observed = plugin.get().observeP7Capacity().get(5, TimeUnit.SECONDS);
            assertEquals(KanataP7CapacitySnapshot.State.ADVISORY_ONLY, observed.state());
            assertNotNull(observed.observedSourceBytes());
            assertTrue(observed.observedSourceBytes() > 0L);
            assertNotNull(observed.observedAvailableBytes());
            assertTrue(observed.observedAvailableBytes() >= 0L);

            assertEquals("independent reader using the current native session key sees empty source",
                Integer.valueOf(0), plugin.get().observeP7SyntheticMessageCount().get(5, TimeUnit.SECONDS));
            var pin = verifySnapshotDuringOrdinarySend(scenario, context, password, plugin.get());
            assertEquals("independent reader using the current native session key sees committed message",
                Integer.valueOf(1), plugin.get().observeP7SyntheticMessageCount().get(5, TimeUnit.SECONDS));

            var stale = plugin.get().beginP7HostReauthentication(host.get()).get(5, TimeUnit.SECONDS);
            assertNotNull("A live worker issued the second read-only challenge", stale);
            char[] stalePassword = password.toCharArray();
            KanataP7PersistedAuthProbe.VerifiedSlotObservation staleAuth;
            byte[] staleKey;
            try {
                staleAuth = KanataP7PersistedAuthProbe.observeVerifiedSlot(host.get(), stalePassword);
                assertNotNull(staleAuth);
                staleKey = KanataP7NativeCredentialKdf.derive(stalePassword, stale.salt());
            } finally {
                java.util.Arrays.fill(stalePassword, '\0');
            }
            scenario.moveToState(Lifecycle.State.CREATED);
            assertNull("A stopped Activity cannot issue another challenge",
                plugin.get().beginP7HostReauthentication(host.get()).get(5, TimeUnit.SECONDS));
            assertNull("Stopping the live host invalidates its existing restore review owner",
                plugin.get().recheckP7HostRestoreReviewOwner(host.get(), restoreOwner).get(5, TimeUnit.SECONDS));
            assertFalse(plugin.get().probeP7HostRestorePreview(host.get()).get(5, TimeUnit.SECONDS));
            try {
                assertFalse("A stopped Activity cannot finish the former challenge even with valid credentials",
                    plugin.get().finishP7HostReauthentication(host.get(), stale, staleKey, staleAuth)
                            .get(5, TimeUnit.SECONDS));
            } finally {
                java.util.Arrays.fill(staleKey, (byte) 0);
            }
            var paused = plugin.get().observeP7Capacity().get(5, TimeUnit.SECONDS);
            assertEquals(KanataP7CapacitySnapshot.State.UNAVAILABLE, paused.state());
            assertNull(paused.observedSourceBytes());
            assertNull(paused.observedAvailableBytes());
            assertEquals("original native session must refuse another open after backgrounding",
                Integer.valueOf(-1), plugin.get().observeP7SyntheticMessageCount().get(5, TimeUnit.SECONDS));
            assertEquals("backgrounding closes the actual pinned worker reader",
                KanataSqlitePlugin.P7SnapshotClose.STORAGE_CLOSED, pin.awaitClosed(5, TimeUnit.SECONDS));
            assertEquals("the old pin cannot be read after backgrounding",
                Integer.valueOf(-1), plugin.get().readP7SyntheticSnapshot(pin).get(5, TimeUnit.SECONDS));
            verifyReplacementRestoreOwner(scenario, password, restoreOwner, host.get());
        }
    }

    private static void verifyDurableSettingsDialogFixture(ActivityScenario<MainActivity> scenario,
            Context context, String previousPassword, boolean categoryOnlyVault) throws Exception {
        var root = KanataDurableTxControl.effectiveControlRoot(context);
        var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        var faults = KanataDurableTxControl.FaultInjector.NONE;
        var ready = KanataDurableTxControl.probe(context, root, keys, faults);
        assertEquals("READY", ready.recoveryAction);
        var readyBinding = new KanataDurableTxControl.RotationHeadBinding(ready.headRecord);
        var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
        String records = "my_password_vault_encrypted", categories = "my_password_vault_categories_encrypted";
        if (categoryOnlyVault) {
            // Observe what the actual first-launch Vue route wrote. Never seed,
            // clear, or convert either slot for the v4 scenario.
            long deadline = SystemClock.elapsedRealtime() + 15_000L;
            while (!prefs.contains(categories) && SystemClock.elapsedRealtime() < deadline) {
                assertFalse("Fresh category-only scenario must never create a record slot", prefs.contains(records));
                SystemClock.sleep(50L);
            }
            assertFalse("Expected true first launch without a record slot", prefs.contains(records));
            assertTrue("Expected actual first-unlock default categories", prefs.contains(categories)
                    && KanataP7TestPreviousVault.EMPTY_INSTALL_CATEGORIES.equals(
                            KanataP7TestPreviousVault.unwrap(prefs.getString(categories, ""), previousPassword)));
            readyBinding.requireMatch(KanataDurableTxControl.probe(context, root, keys, faults).headRecord);
            runReplayStage("SETTINGS_ROTATION_OBSERVED_FIRST_UNLOCK_CATEGORY_ONLY");
        } else {
            KanataP7TestPreviousVault.seed(context, root, previousPassword);
        }
        awaitAction(scenario, "open navigation for durable Settings fixture", """
            const menu = document.querySelector('button[aria-label="打开导航菜单"]');
            if (!menu || !visible(menu) || menu.disabled) return false;
            menu.click();
            return true;
            """);
        awaitAction(scenario, "open Settings for armed-only durable fixture", """
            const drawer = document.querySelector('aside.drawer.open[aria-label="主导航"]');
            const entry = [...(drawer?.querySelectorAll('[role=button]') ?? [])]
                .find(n => visible(n) && n.querySelector('.drawer-item-label')?.textContent.trim() === '通用配置');
            if (!entry || entry.getAttribute('aria-disabled') === 'true') return false;
            entry.click();
            return true;
            """);
        clickDurableSettingsFixture(scenario);
        awaitReadiness(scenario, "unarmed durable action must refuse", """
            return document.querySelector('[data-test="p7-native-rotation-fixture-result"]')
                ?.dataset.testResult === 'not-started';
            """);
        readyBinding.requireMatch(KanataDurableTxControl.probe(context, root, keys, faults).headRecord);
        scenario.onActivity(activity -> {
            var plugin = (KanataP7SettingsCredentialRehearsalPlugin) activity.getBridge()
                    .getPlugin("KanataP7SettingsCredentialRehearsal").getInstance();
            assertTrue("Only native instrumentation can arm the isolated fixture", plugin.armDurableForInstrumentation(activity));
            assertFalse("Cannot arm a second time", plugin.armDurableForInstrumentation(activity));
        });
        clickDurableSettingsFixture(scenario);
        String replacementPassword = "Synthetic-P7-Target-" + UUID.randomUUID();
        assertTrue("Expected secure native dialog; no rotation passwords supplied to WebView",
                KanataP7SettingsCredentialDialogActions.submit(
                        InstrumentationRegistry.getInstrumentation(), previousPassword, replacementPassword));
        awaitUi(scenario, "runner reply must not claim transaction complete", """
            const result = document.querySelector('[data-test="p7-native-rotation-fixture-result"]');
            return result?.dataset.testResult === 'verified-fenced'
                && !document.querySelector('input[type=password]');
            """, true, 180000L);
        var replay = KanataDurableTxControl.probe(context, root, keys, faults);
        assertTrue(replay.blocked);
        assertEquals("BLOCKED_REPLAY_TARGET", replay.recoveryAction);
        var decided = replay.headRecord;
        assertNotNull(decided);
        assertEquals(KanataDurableTxControl.STATE_DECISION, decided.state);
        assertEquals(KanataDurableTxControl.DIR_TARGET, decided.decisionDirection);
        assertNotNull(decided.targetGeneration);
        assertNotEquals(ready.headRecord.activeGenerationId, decided.activeGenerationId);
        assertEquals(decided.targetGeneration.generationId, decided.activeGenerationId);
        assertTrue(KanataP7PreviousReplayDatabaseVerifier.writersFenced());
        char[] old = previousPassword.toCharArray(), next = replacementPassword.toCharArray();
        try {
            assertTrue(KanataP7PersistedAuthProbe.verifyPersisted(context, next));
            assertFalse(KanataP7PersistedAuthProbe.verifyPersisted(context, old));
            if (categoryOnlyVault) {
                assertFalse("Auth + categories promotion must not create a record slot", prefs.contains(records));
                String verifiedCategories = prefs.getString(categories, null);
                assertNotNull(verifiedCategories);
                assertTrue("Default categories changed while rewrapping",
                        KanataP7TestPreviousVault.EMPTY_INSTALL_CATEGORIES.equals(
                                KanataP7TestPreviousVault.unwrap(verifiedCategories, replacementPassword)));
                byte[] payload = KanataDurableTxControl.readEncryptedPayload(context, root, decided.payloadId,
                        decided.txnId, KanataP7UnpublishedRotationSummary.PREPARED_ROLE,
                        decided.activeGenerationId, keys, faults);
                try {
                    var body = new org.json.JSONObject(new String(payload, java.nio.charset.StandardCharsets.UTF_8));
                    assertEquals(4, body.getInt("version"));
                    assertSame(org.json.JSONObject.NULL, body.get("vaultRecords"));
                    assertTrue("Published category ciphertext differs from active category slot",
                            verifiedCategories.equals(body.getString("vaultCategories")));
                } finally {
                    java.util.Arrays.fill(payload, (byte) 0);
                }
                var binding = new KanataDurableTxControl.RotationHeadBinding(decided);
                assertFalse("Old password must not be allowed to replay v4",
                        KanataP7UnpublishedRotationSummary.replayPreparedTargetCredentials(context, old, binding));
                assertTrue("Same-decided replay must be idempotent",
                        KanataP7UnpublishedRotationSummary.replayPreparedTargetCredentials(context, next, binding));
                assertFalse(prefs.contains(records));
                assertTrue("Replay should not re-encrypt or rewrite the active category slot",
                        verifiedCategories.equals(prefs.getString(categories, null)));
                runReplayStage("SETTINGS_ROTATION_NATIVE_DIALOG_CATEGORY_ONLY_VERIFIED_FENCED");
            } else {
                assertEquals(KanataP7TestPreviousVault.SAMPLE_RECORD,
                        KanataP7TestPreviousVault.unwrap(prefs.getString(records, ""), replacementPassword));
                assertEquals(KanataP7TestPreviousVault.SAMPLE_CATEGORIES,
                        KanataP7TestPreviousVault.unwrap(prefs.getString(categories, ""), replacementPassword));
            }
            verifySelectedDatabaseReadOnly(context, root, decided.targetGeneration, next);
            new KanataDurableTxControl.RotationHeadBinding(decided).requireMatch(
                    KanataDurableTxControl.probe(context, root, keys, faults).headRecord);
        } finally {
            java.util.Arrays.fill(old, '\0');
            java.util.Arrays.fill(next, '\0');
        }
        runReplayStage("SETTINGS_ROTATION_NATIVE_DIALOG_DURABLE_TARGET_VERIFIED_FENCED");
    }

    private static void clickDurableSettingsFixture(ActivityScenario<MainActivity> scenario) throws Exception {
        awaitAction(scenario, "open native durable fixture dialog from Settings", """
            const button = document.querySelector('[data-test="p7-native-rotation-fixture"]');
            if (!button || !visible(button) || button.disabled) return false;
            button.click();
            return true;
            """);
    }

    private static void verifyIsolatedRestorePreviewBridge(ActivityScenario<MainActivity> scenario) throws Exception {
        awaitAction(scenario, "live restore preview bridge exposes status only", """
            const cap = window.Capacitor;
            if (!cap || typeof cap.nativePromise !== 'function'
                || !cap.isPluginAvailable?.('KanataP7RestorePreview')) return false;
            if (!window.__p7RestorePreviewBridgeCheck) {
                window.__p7RestorePreviewBridgeCheck = {done: false};
                const probe = args => cap.nativePromise('KanataP7RestorePreview', 'probe', args);
                const malformed = cap.nativePromise('KanataP7RestorePreview', 'verifyReadOnly', {ownerId: 'foreign'});
                const invalidPicker = payload => cap.nativePromise('KanataP7RestorePreview', 'checkSystemPicker', payload);
                const fixtureProbe = cap.nativePromise('KanataP7RestorePreview', 'probeOwnedFixture', {});
                const unarmed = cap.nativePromise('KanataP7RestorePreview', 'stageOwnedFixture', {});
                Promise.all([probe({}), probe({ownerId: 'foreign'}), malformed,
                    invalidPicker({uri: 'foreign'}), invalidPicker({allowRead: true}), fixtureProbe, unarmed])
                    .then(([current, foreign, auth, picker, allowRead, fixture, stage]) => {
                    const safe = (value, state) => value?.state === state && value.canCommit === false
                        && Object.keys(value).sort().join(',') === 'canCommit,state';
                    window.__p7RestorePreviewBridgeCheck.done = safe(current, 'NATIVE_REAUTHENTICATION_REQUIRED')
                        && safe(foreign, 'UNAVAILABLE') && safe(auth, 'UNAVAILABLE') && safe(picker, 'UNAVAILABLE')
                        && safe(allowRead, 'UNAVAILABLE') && safe(fixture, 'UNAVAILABLE') && safe(stage, 'UNAVAILABLE');
                }).catch(() => {});
            }
            return window.__p7RestorePreviewBridgeCheck.done;
            """);
        runReplayStage("RESTORE_PREVIEW_BRIDGE_STATUS_ONLY");
    }

    private static void verifyReplacementRestoreOwner(ActivityScenario<MainActivity> scenario, String password,
            KanataSqlitePlugin.P7RestoreReviewOwner previous, MainActivity previousHost) throws Exception {
        // Exercise the pause/replacement boundary without synthesizing a picker result.
        // Stock DocumentsUI and its real URI grant are covered by the separate OPEN lane.
        scenario.moveToState(Lifecycle.State.RESUMED);
        scenario.recreate();
        awaitAction(scenario, "reauthenticate after host replacement", """
            if (!performance.getEntriesByName('kanata:p7:boot:p7-ready', 'mark').length) return false;
            const input = document.querySelector('input[type=password][placeholder="输入主密码"]');
            const submit = [...document.querySelectorAll('button.lock-btn')]
                .find(b => visible(b) && !b.disabled && !b.textContent.includes('初始化'));
            if (!input || !visible(input) || input.disabled || !submit) return false;
            input.value = '%s';
            input.dispatchEvent(new Event('input', {bubbles: true}));
            submit.click();
            return true;
            """.formatted(password));
        awaitAction(scenario, "navigate after replacement", """
            const menu = document.querySelector('button[aria-label="打开导航菜单"]');
            if (!menu || !visible(menu) || menu.disabled) return false;
            menu.click();
            return true;
            """);
        awaitAction(scenario, "open Kanata after replacement", """
            const drawer = document.querySelector('aside.drawer.open[aria-label="主导航"]');
            const entry = [...(drawer?.querySelectorAll('[role=button]') ?? [])]
                .find(n => visible(n) && n.querySelector('.drawer-item-label')?.textContent.trim() === '彼方 · Kanata');
            if (!entry || entry.getAttribute('aria-disabled') === 'true') return false;
            entry.click();
            return true;
            """);
        awaitReadiness(scenario, "ready replacement SQLite worker", """
            return Boolean(document.querySelector('[data-test="kanata-p7-sqlite-view"][aria-busy=false]'));
            """);
        var replacement = new AtomicReference<MainActivity>();
        var worker = new AtomicReference<KanataSqlitePlugin>();
        scenario.onActivity(activity -> {
            assertNotSame(previousHost, activity);
            replacement.set(activity);
            var handle = activity.getBridge().getPlugin("KanataSqlite");
            assertNotNull(handle);
            worker.set((KanataSqlitePlugin) handle.getInstance());
        });
        assertNull(worker.get().recheckP7HostRestoreReviewOwner(replacement.get(), previous)
                .get(5, TimeUnit.SECONDS));
        var current = verifyRestoreReviewOwner(replacement.get(), worker.get(), password);
        assertTrue(worker.get().verifyP7RestoreReviewStoreContinuity(replacement.get(), previous, current)
                .get(5, TimeUnit.SECONDS));
        assertNull("Checking the same store did not restore the revoked proof",
                worker.get().recheckP7HostRestoreReviewOwner(replacement.get(), previous).get(5, TimeUnit.SECONDS));
        assertEquals(Integer.valueOf(1), worker.get().observeP7SyntheticMessageCount().get(5, TimeUnit.SECONDS));
        verifyExactRetainedMessage(scenario, "fresh native owner reads the exact committed message after host replacement");
        assertNull("Exact readback must not revive the previous host's proof",
                worker.get().recheckP7HostRestoreReviewOwner(replacement.get(), previous).get(5, TimeUnit.SECONDS));
        runReplayStage("RESTORE_REVIEW_REAUTH_EXACT_MESSAGE_READBACK");
        runReplayStage("RESTORE_REVIEW_REAUTH_AFTER_NEW_HOST_NO_WRITE");
        verifyIsolatedSettingsRestorePreview(scenario, password);
        verifySameActivityRestoreResume(scenario, replacement.get(), worker.get(), password);
    }

    private static void openKanataFromRestoreSettings(ActivityScenario<MainActivity> scenario,
            String password, String stage) throws Exception {
        String unlockAttempt = UUID.randomUUID().toString();
        awaitAction(scenario, stage + ": unlock if needed and open navigation", """
            const menu = document.querySelector('button[aria-label="打开导航菜单"]');
            if (menu && visible(menu) && !menu.disabled) {
                menu.click();
                return true;
            }
            const input = document.querySelector('input[type=password][placeholder="输入主密码"]');
            const submit = [...document.querySelectorAll('button.lock-btn')]
                .find(b => visible(b) && !b.disabled && !b.textContent.includes('初始化'));
            if (input && visible(input) && !input.disabled && submit && window.__p7SameHostUnlockSubmitted !== '%s') {
                window.__p7SameHostUnlockSubmitted = '%s';
                input.value = '%s';
                input.dispatchEvent(new Event('input', {bubbles:true}));
                submit.click();
            }
            return false;
            """.formatted(unlockAttempt, unlockAttempt, password));
        awaitAction(scenario, stage + ": open Kanata", """
            const drawer = document.querySelector('aside.drawer.open[aria-label="主导航"]');
            const entry = [...(drawer?.querySelectorAll('[role=button]') ?? [])]
                .find(n => visible(n) && n.querySelector('.drawer-item-label')?.textContent.trim() === '彼方 · Kanata');
            if (!entry || entry.getAttribute('aria-disabled') === 'true') return false;
            entry.click();
            return true;
            """);
        awaitReadiness(scenario, stage + ": wait for protected view", """
            return Boolean(document.querySelector('[data-test="kanata-p7-sqlite-view"][aria-busy=false]'));
            """);
    }

    private static void verifySameActivityRestoreResume(ActivityScenario<MainActivity> scenario,
            MainActivity sameHost, KanataSqlitePlugin samePlugin, String password) throws Exception {
        openKanataFromRestoreSettings(scenario, password, "before same-host interruption");
        var before = verifyRestoreReviewOwner(sameHost, samePlugin, password);
        var previewRequest = fixtureChatPreviewRequest();
        var previewAuth = verifyFixtureChatAuth(sameHost, samePlugin, password);
        var previewLease = samePlugin.prepareP7SyntheticChatRead(sameHost, previewAuth, previewRequest)
                .get(5, TimeUnit.SECONDS);
        assertNotNull(previewLease);
        assertNotNull(samePlugin.readP7SyntheticChatPreview(sameHost, previewLease).get(5, TimeUnit.SECONDS));
        // Exercise the same-host lifecycle without injecting a result or passing a URI.
        // Visit settings before pausing so returning through the normal chat entry remounts the protected view.
        awaitAction(scenario, "navigate out before same-host interruption", """
            const menu = document.querySelector('button[aria-label="打开导航菜单"]');
            if (!menu || !visible(menu) || menu.disabled) return false;
            menu.click();
            return true;
            """);
        awaitAction(scenario, "open settings before same-host interruption", """
            const drawer = document.querySelector('aside.drawer.open[aria-label="主导航"]');
            const entry = [...(drawer?.querySelectorAll('[role=button]') ?? [])]
                .find(n => visible(n) && n.querySelector('.drawer-item-label')?.textContent.trim() === '通用配置');
            if (!entry || entry.getAttribute('aria-disabled') === 'true') return false;
            entry.click();
            return true;
            """);
        scenario.moveToState(Lifecycle.State.CREATED);
        assertNull(samePlugin.recheckP7HostRestoreReviewOwner(sameHost, before).get(5, TimeUnit.SECONDS));
        assertNull("A backgrounded host cannot use its previously accepted chat scope",
                samePlugin.readP7SyntheticChatPreview(sameHost, previewLease).get(5, TimeUnit.SECONDS));
        runReplayStage("P7_LIVE_WORKER_CHAT_BACKGROUND_REFUSED");
        scenario.moveToState(Lifecycle.State.RESUMED);
        scenario.onActivity(activity -> org.junit.Assert.assertSame(sameHost, activity));
        openKanataFromRestoreSettings(scenario, password, "after same-host interruption");
        assertNull("Returning to foreground must not revive the read scope",
                samePlugin.readP7SyntheticChatPreview(sameHost, previewLease).get(5, TimeUnit.SECONDS));
        assertNull("Pre-background native verification must not mint a new chat scope",
                samePlugin.prepareP7SyntheticChatRead(sameHost, previewAuth, previewRequest)
                        .get(5, TimeUnit.SECONDS));
        runReplayStage("P7_LIVE_WORKER_CHAT_OLD_NATIVE_AUTH_REFUSED");
        assertNotNull(readFixtureChatPreview(sameHost, samePlugin, verifyFixtureChatAuth(sameHost, samePlugin, password),
                previewRequest));
        runReplayStage("P7_LIVE_WORKER_CHAT_OLD_NATIVE_SCOPE_REFUSED");
        var fresh = verifyRestoreReviewOwner(sameHost, samePlugin, password);
        assertNull(samePlugin.recheckP7HostRestoreReviewOwner(sameHost, before).get(5, TimeUnit.SECONDS));
        assertTrue(samePlugin.verifyP7RestoreReviewStoreContinuity(sameHost, before, fresh).get(5, TimeUnit.SECONDS));
        assertEquals(Integer.valueOf(1), samePlugin.observeP7SyntheticMessageCount().get(5, TimeUnit.SECONDS));
        runReplayStage("RESTORE_REVIEW_SAME_ACTIVITY_NEW_OWNER_NO_WRITE");
        var afterOpen = verifyRealPickerFixtureOnLiveHost(scenario, sameHost, samePlugin, fresh, password);
        verifyRealPickerCancellationOnLiveHost(scenario, sameHost, samePlugin, afterOpen);
        verifyOrdinarySendAfterPickerResume(scenario, sameHost, samePlugin, afterOpen, password);
    }

    private static void verifyOrdinarySendAfterPickerResume(ActivityScenario<MainActivity> scenario,
            MainActivity host, KanataSqlitePlugin plugin, KanataSqlitePlugin.P7RestoreReviewOwner revoked,
            String password) throws Exception {
        openKanataFromRestoreSettings(scenario, password, "reauthenticate after picker cancellation");
        scenario.onActivity(activity -> assertSame(host, activity));
        var replacement = verifyRestoreReviewOwner(host, plugin, password);
        assertNull("Resume must not reactivate the pre-picker owner",
                plugin.recheckP7HostRestoreReviewOwner(host, revoked).get(5, TimeUnit.SECONDS));
        assertTrue(plugin.verifyP7RestoreReviewStoreContinuity(host, revoked, replacement).get(5, TimeUnit.SECONDS));
        verifyExactRetainedMessage(scenario, "exact committed message before resumed send");
        assertEquals(Integer.valueOf(1), plugin.observeP7SyntheticMessageCount().get(5, TimeUnit.SECONDS));
        awaitAction(scenario, "enter one message after resumed native verification", """
            const input = document.querySelector('[data-test=kanata-p7-send-textarea]');
            if (!input || !visible(input) || input.disabled) return false;
            input.value = 'P7 synthetic send after resume';
            input.dispatchEvent(new Event('input', {bubbles: true}));
            return true;
            """);
        try {
            awaitAction(scenario, "send once after resumed native verification", """
                const button = document.querySelector('[data-test=kanata-p7-send-submit]');
                if (!button || !visible(button) || button.disabled) return false;
                button.click();
                return true;
                """);
        } catch (UiActionCallbackTimeout lostCallback) {
            // Do not send again: the native write may already have committed.
            runReplayStage("RESUMED_SEND_CALLBACK_LOST");
        }
        awaitReadiness(scenario, "verify both exact messages after resumed send", """
            const form = document.querySelector('[data-test=kanata-p7-send-form]');
            const texts = [...document.querySelectorAll('[aria-label="最近消息"] li p')]
                .map(row => row.textContent);
            return form?.getAttribute('aria-busy') === 'false' && texts.length === 2
                && texts.includes('P7 synthetic WAL snapshot proof')
                && texts.includes('P7 synthetic send after resume');
            """);
        assertEquals(Integer.valueOf(2), plugin.observeP7SyntheticMessageCount().get(5, TimeUnit.SECONDS));
        var read = fixtureChatPreviewRequest();
        String world = read.worldId(), conversation = read.conversationId();
        assertNull("A live worker alone is not a native persisted-Auth observation",
                plugin.prepareP7SyntheticChatRead(host, null, read).get(5, TimeUnit.SECONDS));
        runReplayStage("P7_LIVE_WORKER_CHAT_NO_NATIVE_AUTH_REFUSED");
        var auth = verifyFixtureChatAuth(host, plugin, password);
        var preview = readFixtureChatPreview(host, plugin, auth, read);
        assertTwoChatPreviewMessages(read, preview);
        var other = KanataP7NativeChatCommand.parse(java.util.Map.of("type", "readConversation",
                "worldId", "p7-nonexistent-fixture-world", "conversationId", conversation));
        var empty = readFixtureChatPreview(host, plugin, auth, other);
        assertNotNull(empty);
        assertEquals(java.util.List.of(), ((java.util.Map<?, ?>) empty.get("data")).get("messages"));
        runReplayStage("P7_LIVE_WORKER_TYPED_CHAT_READBACK_VERIFIED");
        assertNull("Successful resumed write must not reactivate the old owner",
                plugin.recheckP7HostRestoreReviewOwner(host, revoked).get(5, TimeUnit.SECONDS));
        runReplayStage("RESTORE_REVIEW_RESUMED_ORDINARY_WRITE_VERIFIED");
        if (requiresChatColdCheckpoint()) {
            var context = host.getApplicationContext();
            var root = KanataDurableTxControl.effectiveControlRoot(context);
            var state = KanataDurableTxControl.probe(context, root,
                    KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE, KanataDurableTxControl.FaultInjector.NONE);
            assertEquals("READY", state.recoveryAction);
            var checkpoint = new java.io.File(context.getCacheDir(), CHAT_COLD_CHECKPOINT);
            assertTrue(checkpoint.createNewFile());
            try (var stream = new java.io.FileOutputStream(checkpoint);
                    var out = new java.io.DataOutputStream(stream)) {
                out.writeInt(android.os.Process.myPid());
                out.writeUTF(state.headRecord.activeGenerationId);
                out.writeUTF(state.headRecord.recordDigest);
                out.flush();
                stream.getFD().sync();
            }
            runReplayStage("P7_COMMITTED_CHAT_COLD_CHECKPOINT");
        }
    }

    private static java.util.Map<String, Object> readFixtureChatPreview(MainActivity host, KanataSqlitePlugin plugin,
            KanataSqlitePlugin.P7ChatAuth auth, KanataP7NativeChatCommand.Request request)
            throws Exception {
        var lease = plugin.prepareP7SyntheticChatRead(host, auth, request).get(5, TimeUnit.SECONDS);
        assertNotNull("Native Auth and the current SQLite worker did not establish the read scope", lease);
        return plugin.readP7SyntheticChatPreview(host, lease).get(5, TimeUnit.SECONDS);
    }

    private static void assertTwoChatPreviewMessages(KanataP7NativeChatCommand.Request read,
            java.util.Map<String, Object> preview) {
        assertNotNull("The existing live QA worker produced a bounded native chat reply", preview);
        var previewData = (java.util.Map<?, ?>) preview.get("data");
        assertEquals(read.worldId(), previewData.get("worldId"));
        assertEquals(read.conversationId(), previewData.get("conversationId"));
        var rows = (java.util.List<?>) previewData.get("messages");
        assertEquals(2, rows.size());
        assertEquals("P7 synthetic send after resume", ((java.util.Map<?, ?>) rows.get(0)).get("text"));
        assertEquals("P7 synthetic WAL snapshot proof", ((java.util.Map<?, ?>) rows.get(1)).get("text"));
    }

    private static KanataSqlitePlugin.P7ChatAuth verifyFixtureChatAuth(
            MainActivity host, KanataSqlitePlugin plugin, String password) {
        char[] input = password.toCharArray();
        try {
            var auth = plugin.verifyP7SyntheticChatAuth(host, input);
            assertNotNull("The persisted Auth slot was independently verified on the native side", auth);
            return auth;
        } finally {
            java.util.Arrays.fill(input, (char) 0);
        }
    }

    private static KanataP7NativeChatCommand.Request fixtureChatPreviewRequest() throws Exception {
        var fixture = InstrumentationRegistry.getInstrumentation().getContext();
        org.json.JSONObject ids;
        try (var input = fixture.getAssets().open("kanata-p7-send-fixture.json")) {
            ids = new org.json.JSONObject(new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        }
        String world = ids.getString("worldId"), conversation = ids.getString("conversationId");
        return KanataP7NativeChatCommand.parse(java.util.Map.of("type", "readConversation",
                "worldId", world, "conversationId", conversation));
    }

    private static KanataSqlitePlugin.P7RestoreReviewOwner verifyRealPickerFixtureOnLiveHost(
            ActivityScenario<MainActivity> scenario, MainActivity host, KanataSqlitePlugin worker,
            KanataSqlitePlugin.P7RestoreReviewOwner before, String password) throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var fixture = instrumentation.getContext();
        var resolver = host.getContentResolver();
        var downloads = android.os.Environment.DIRECTORY_DOWNLOADS;
        String title = "p7-host-owned-" + UUID.randomUUID() + ".kpb1";
        var activeHead = currentSettingsHead(scenario);
        byte[] expected;
        try (var source = fixture.getAssets().open("node_interop_populated.kpb1")) {
            expected = source.readNBytes(65537);
            assertTrue(expected.length > 64 && expected.length <= 65536);
            assertEquals(-1, source.read());
        }
        var values = new android.content.ContentValues();
        values.put(android.provider.MediaStore.Downloads.DISPLAY_NAME, title);
        values.put(android.provider.MediaStore.Downloads.MIME_TYPE, "application/octet-stream");
        values.put(android.provider.MediaStore.Downloads.RELATIVE_PATH, downloads + "/");
        values.put(android.provider.MediaStore.Downloads.IS_PENDING, 1);
        var seed = resolver.insert(android.provider.MediaStore.Downloads.getContentUri(
                android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY), values);
        assertNotNull(seed);
        var holder = new AtomicReference<KanataP7MainHostPickerCancel>();
        var preview = new AtomicReference<KanataP7RestorePreviewPlugin>();
        var fixtureRun = new AtomicReference<KanataP7RestorePreviewPlugin.FixtureRun>();
        var ui = instrumentation.getUiAutomation();
        var service = ui.getServiceInfo();
        int priorFlags = service.flags;
        try {
            try (var out = resolver.openOutputStream(seed, "w")) {
                assertNotNull(out);
                out.write(expected);
            }
            var published = new android.content.ContentValues();
            published.put(android.provider.MediaStore.Downloads.IS_PENDING, 0);
            assertEquals(1, resolver.update(seed, published, null, null));
            String authority = "com.android.providers.downloads.documents";
            var media = android.provider.DocumentsContract.buildDocumentUri(authority,
                    "msf:" + android.content.ContentUris.parseId(seed));
            var raw = android.provider.DocumentsContract.buildDocumentUri(authority,
                    "raw:" + new java.io.File(android.os.Environment.getExternalStoragePublicDirectory(downloads), title));
            for (var candidate : new android.net.Uri[] {media, raw}) {
                assertEquals(android.content.pm.PackageManager.PERMISSION_DENIED, host.checkUriPermission(candidate,
                        android.os.Process.myPid(), android.os.Process.myUid(), android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION));
            }
            scenario.onActivity(activity -> {
                assertSame(host, activity);
                var bridge = (KanataP7RestorePreviewPlugin) activity.getBridge()
                        .getPlugin("KanataP7RestorePreview").getInstance();
                preview.set(bridge);
                fixtureRun.set(bridge.armOwnedFixtureForInstrumentation(activity));
            });
            awaitAction(scenario, "navigate before real picker", """
                const menu = document.querySelector('button[aria-label="打开导航菜单"]');
                if (!menu || !visible(menu) || menu.disabled) return false;
                menu.click();
                return true;
                """);
            awaitAction(scenario, "select general settings before real picker", """
                const drawer = document.querySelector('aside.drawer.open[aria-label="主导航"]');
                const entry = [...(drawer?.querySelectorAll('[role=button]') ?? [])]
                    .find(n => visible(n) && n.querySelector('.drawer-item-label')?.textContent.trim() === '通用配置');
                if (!entry || entry.getAttribute('aria-disabled') === 'true') return false;
                entry.click();
                return true;
                """);
            awaitAction(scenario, "start owned isolated fixture from actual Settings", """
                const button = document.querySelector('[data-test="p7-stage-owned-fixture"]');
                const cap = window.Capacitor;
                if (!button || !visible(button) || button.disabled || typeof cap?.nativePromise !== 'function') return false;
                const native = cap.nativePromise;
                cap.nativePromise = function(plugin, method, args) {
                    const result = native.call(this, plugin, method, args);
                    if (plugin === 'KanataP7RestorePreview' && method === 'stageOwnedFixture') {
                        cap.nativePromise = native;
                        result.then(value => {
                            window.__p7FixtureStage = Object.keys(value ?? {}).sort().join(',') === 'canCommit,state'
                                && value.canCommit === false && value.state === 'FIXTURE_STAGED_NO_COMMIT';
                        }).catch(() => { window.__p7FixtureStage = false; });
                    }
                    return result;
                };
                button.click();
                return true;
                """);
            assertTrue("Settings staging requires native confirmation before picker",
                    useNativeRestoreDialog(instrumentation, password));
            var picker = fixtureRun.get().launched.get(12, TimeUnit.SECONDS);
            assertNotNull("Settings did not launch the stock owned-fixture picker", picker);
            holder.set(picker);
            service.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
            ui.setServiceInfo(service);
            KanataP7SyntheticSafStockOpenActionTest.activateExactDocumentOnce(ui, picker.packageName(), "Downloads", title);
            assertTrue(picker.selectedNativeDocument().get(15, TimeUnit.SECONDS));
            assertNull(worker.recheckP7HostRestoreReviewOwner(host, before).get(5, TimeUnit.SECONDS));
            assertFalse(picker.verifyFixtureAfterReauth(worker, before, media, raw, expected, null));
            openKanataFromRestoreSettings(scenario, password, "after selecting real system document");
            var fresh = verifyRestoreReviewOwnerViaNativePrompt(scenario, host, worker, password);
            assertTrue(picker.verifyFixtureAfterReauth(worker, fresh, media, raw, expected,
                    (bytes, liveOwner) -> {
                        runReplayStage("RESTORE_REVIEW_MAIN_ACTIVITY_REAL_GRANT_AFTER_FRESH_OWNER");
                        var review = new KanataP7RestoreStageReview();
                        liveOwner.assertCurrent();
                        var initial = worker.recheckP7HostRestoreReviewOwner(host, fresh).get(5, TimeUnit.SECONDS);
                        assertNotNull(initial);
                        var ownedSource = KanataP7RestoreStageReview.fingerprintOwnedSyntheticSource(bytes);
                        assertNotNull(ownedSource);
                        var ticket = review.begin(initial, ownedSource, SystemClock.elapsedRealtime());
                        assertNotNull(ticket);
                        try {
                            KanataP7AuthenticatedReferenceStagingTest.verifyLiveOwnerIsolatedFixture(
                                    host.getApplicationContext(), fixture, bytes, liveOwner, (consumed, verified, observed) -> {
                                        var sealScope = worker.recheckP7HostRestoreReviewOwner(host, fresh)
                                                .get(5, TimeUnit.SECONDS);
                                        assertEquals(initial, sealScope);
                                        var stageSource = KanataP7RestoreStageReview.verifyConsumedSource(ownedSource, consumed);
                                        assertNotNull(stageSource);
                                        var receipt = review.seal(ticket, sealScope, stageSource,
                                                verified, SystemClock.elapsedRealtime());
                                        assertNotNull(receipt);
                                        liveOwner.assertCurrent();
                                        var reviewScope = worker.recheckP7HostRestoreReviewOwner(host, fresh)
                                                .get(5, TimeUnit.SECONDS);
                                        assertEquals(initial, reviewScope);
                                        assertTrue(review.takeForReview(receipt.reviewId(), reviewScope,
                                                stageSource, observed, SystemClock.elapsedRealtime()));
                                        assertFalse(review.takeForReview(receipt.reviewId(), reviewScope,
                                                stageSource, observed, SystemClock.elapsedRealtime()));
                                        return true; // Explicit test consent for this single owned detached generation.
                                    });
                        } finally {
                            review.revoke();
                        }
                        runReplayStage("RESTORE_REVIEW_MAIN_ACTIVITY_ISOLATED_STAGE_READBACK");
                        runReplayStage("RESTORE_REVIEW_MAIN_ACTIVITY_ONE_SHOT_STAGE_RECEIPT");
                        runReplayStage("SETTINGS_RESTORE_OWNED_SOURCE_BOUND_TO_STAGE");
                    }));
            assertFalse(picker.verifyFixtureAfterReauth(worker, fresh, media, raw, expected, null));
            assertEquals(Integer.valueOf(1), worker.observeP7SyntheticMessageCount().get(5, TimeUnit.SECONDS));
            activeHead.requireMatch(readSettingsControlHead(scenario));
            assertTrue(fixtureRun.get().staged.complete(true));
            awaitReadiness(scenario, "Settings bridge returns only the isolated stage status", """
                return window.__p7FixtureStage === true;
                """);
            runReplayStage("SETTINGS_RESTORE_OWNED_FIXTURE_STAGED_NO_COMMIT");
            runReplayStage("RESTORE_REVIEW_MAIN_ACTIVITY_REAL_GRANT_AFTER_FRESH_OWNER");
            return fresh;
        } finally {
            try {
                var picker = holder.get();
                if (picker != null) {
                    // The accessibility root can still describe the departed picker after
                    // delivery. Never send Back into the host after a terminal picker result.
                    if (!picker.selectedNativeDocument().isDone()
                            && awaitSystemPicker(instrumentation, picker.packageName(), 500L)
                            && !picker.selectedNativeDocument().isDone()) {
                        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
                    }
                    instrumentation.runOnMainSync(picker::close);
                }
            } finally {
                if (preview.get() != null) instrumentation.runOnMainSync(() ->
                        preview.get().disarmOwnedFixtureForInstrumentation(fixtureRun.get()));
                service.flags = priorFlags;
                ui.setServiceInfo(service);
                resolver.delete(seed, null, null);
                java.util.Arrays.fill(expected, (byte) 0);
            }
        }
    }

    private static void verifyRealPickerCancellationOnLiveHost(ActivityScenario<MainActivity> scenario,
            MainActivity host, KanataSqlitePlugin plugin,
            KanataSqlitePlugin.P7RestoreReviewOwner prePickerOwner) throws Exception {
        var instrument = InstrumentationRegistry.getInstrumentation();
        var result = new AtomicReference<KanataP7MainHostPickerCancel>();
        scenario.onActivity(activity -> {
            assertSame(host, activity);
            result.set(KanataP7MainHostPickerCancel.launch(activity));
        });
        var picker = result.get();
        try {
            assertTrue("stock system picker must become active", awaitSystemPicker(instrument, picker.packageName(), 10000L));
            assertNull("picker background revokes the old SQLite authorization",
                    plugin.recheckP7HostRestoreReviewOwner(host, prePickerOwner).get(5, TimeUnit.SECONDS));
            instrument.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
            assertTrue("real Android cancellation must have no selected document",
                    picker.cancelledWithoutSelection().get(10, TimeUnit.SECONDS));
        } finally {
            try {
                if (!picker.cancelledWithoutSelection().isDone()
                        && awaitSystemPicker(instrument, picker.packageName(), 500L)
                        && !picker.cancelledWithoutSelection().isDone()) {
                    instrument.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
                }
            } finally {
                instrument.runOnMainSync(picker::close);
            }
        }
        scenario.onActivity(activity -> assertSame(host, activity));
        assertNull("cancellation must not restore the revoked owner",
                plugin.recheckP7HostRestoreReviewOwner(host, prePickerOwner).get(5, TimeUnit.SECONDS));
        // Cancellation must leave durable admission READY.
        var ctx = host.getApplicationContext();
        var state = KanataDurableTxControl.probe(ctx, KanataDurableTxControl.effectiveControlRoot(ctx),
                KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE, KanataDurableTxControl.FaultInjector.NONE);
        assertEquals("READY", state.recoveryAction);
        runReplayStage("RESTORE_REVIEW_MAIN_ACTIVITY_STOCK_PICKER_CANCEL_REVOKED");
    }

    private static boolean awaitSystemPicker(android.app.Instrumentation instrumentation, String packageName,
            long timeoutMs) {
        var ui = instrumentation.getUiAutomation();
        long until = SystemClock.elapsedRealtime() + timeoutMs;
        do {
            var node = ui.getRootInActiveWindow();
            if (node != null) {
                try {
                    if (node.getPackageName() != null && packageName.contentEquals(node.getPackageName())) return true;
                } finally {
                    node.recycle();
                }
            }
            SystemClock.sleep(100L);
        } while (SystemClock.elapsedRealtime() < until);
        return false;
    }

    private static void verifyIsolatedSettingsRestorePreview(ActivityScenario<MainActivity> scenario,
            String fixturePassword) throws Exception {
        awaitAction(scenario, "open navigation for isolated settings", """
            const menu = document.querySelector('button[aria-label="打开导航菜单"]');
            if (!menu || !visible(menu) || menu.disabled) return false;
            menu.click();
            return true;
            """);
        awaitAction(scenario, "open actual general settings", """
            const drawer = document.querySelector('aside.drawer.open[aria-label="主导航"]');
            const entry = [...(drawer?.querySelectorAll('[role=button]') ?? [])]
                .find(n => visible(n) && n.querySelector('.drawer-item-label')?.textContent.trim() === '通用配置');
            if (!entry || entry.getAttribute('aria-disabled') === 'true') return false;
            entry.click();
            return true;
            """);
        awaitAction(scenario, "click isolated restore readiness", """
            const settings = document.querySelector('[data-test="p7-settings-restore-preview"]');
            const button = settings?.querySelector('[data-test="p7-check-restore-readiness"]');
            if (!button || !visible(button) || button.disabled) return false;
            if (document.querySelector('[data-testid="select-portable-file-btn"]')) return false;
            button.click();
            return true;
            """);
        awaitReadiness(scenario, "display readonly outcome with no legacy restore", """
            const settings = document.querySelector('[data-test="p7-settings-restore-preview"][aria-busy=false]');
            const status = settings?.querySelector('[role=status]');
            return Boolean(status && visible(status)
                && ['reauth', 'unavailable'].includes(status.getAttribute('data-test-result'))
                && status.textContent.includes('预检不会读取文件，也不会更改当前库')
                && !settings.querySelector('input[type=file]')
                && !document.querySelector('[data-testid="start-portable-restore-btn"], [data-testid="confirm-portable-restore-btn"]'));
            """);
        runReplayStage("SETTINGS_RESTORE_PREVIEW_NO_LEGACY_PICKER");
        if (!settingsCanVerifyRestoreIdentity(scenario)) {
            runReplayStage("SETTINGS_RESTORE_NATIVE_VERIFICATION_WITHOUT_WORKER_BLOCKED");
            return;
        }
        clickSettingsRestoreVerification(scenario);
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        assertTrue("Native password dialog could not be cancelled", useNativeRestoreDialog(instrumentation, null));
        awaitSettingsRestoreOutcome(scenario, "unavailable");
        runReplayStage("SETTINGS_RESTORE_NATIVE_VERIFICATION_CANCELLED");
        var before = currentSettingsHead(scenario);
        repeatSettingsRestoreProbe(scenario);
        clickSettingsRestoreVerification(scenario);
        assertTrue("Native wrong synthetic credential confirmation did not complete",
                useNativeRestoreDialog(instrumentation, fixturePassword + "-wrong"));
        awaitSettingsRestoreOutcome(scenario, "unavailable");
        before.requireMatch(readSettingsControlHead(scenario));
        runReplayStage("SETTINGS_RESTORE_NATIVE_WRONG_PASSWORD_NO_WRITE");
        repeatSettingsRestoreProbe(scenario);
        clickSettingsRestoreVerification(scenario);
        assertTrue("Native synthetic credential confirmation did not complete", useNativeRestoreDialog(instrumentation, fixturePassword));
        awaitSettingsRestoreOutcome(scenario, "verified");
        before.requireMatch(readSettingsControlHead(scenario));
        runReplayStage("SETTINGS_RESTORE_NATIVE_VERIFIED_READ_ONLY");
        verifySettingsCredentialRehearsal(scenario, fixturePassword, before);
        verifySettingsDiscardsSyntheticDocument(scenario, fixturePassword, before);
        verifySettingsCredentialPause(scenario, fixturePassword, before);
    }

    private static void verifySettingsCredentialRehearsal(ActivityScenario<MainActivity> scenario,
            String synthetic, KanataDurableTxControl.RotationHeadBinding before) throws Exception {
        var instrument = InstrumentationRegistry.getInstrumentation();
        awaitAction(scenario, "malformed isolated credential bridge arguments are refused", """
            const cap = window.Capacitor;
            if (!cap?.isPluginAvailable?.('KanataP7SettingsCredentialRehearsal')
                || typeof cap.nativePromise !== 'function') return false;
            if (!window.__p7MalformedRotationCredential) {
                window.__p7MalformedRotationCredential = 'pending';
                cap.nativePromise('KanataP7SettingsCredentialRehearsal','begin',{password:'synthetic-rejected-argument'})
                    .then(result => {
                        window.__p7MalformedRotationCredential = result?.state === 'UNAVAILABLE'
                            && result.canCommit === false && Object.keys(result).sort().join(',') === 'canCommit,state';
                    }).catch(() => { window.__p7MalformedRotationCredential = false; });
            }
            return window.__p7MalformedRotationCredential === true;
            """);
        clickSettingsCredentialRehearsal(scenario);
        assertTrue("Native rotation credential dialog did not open or cancel",
                KanataP7SettingsCredentialDialogActions.cancel(instrument));
        awaitSettingsCredentialRehearsal(scenario, "cancelled-no-write");
        before.requireMatch(readSettingsControlHead(scenario));
        runReplayStage("SETTINGS_ROTATION_NATIVE_DIALOG_CANCELLED_NO_WRITE");

        String replacement = synthetic + "-new-ui-only";
        clickSettingsCredentialRehearsal(scenario);
        assertTrue("Native rotation dialog did not take wrong synthetic credentials",
                KanataP7SettingsCredentialDialogActions.submit(instrument, synthetic + "-wrong", replacement));
        awaitSettingsCredentialRehearsal(scenario, "unavailable");
        before.requireMatch(readSettingsControlHead(scenario));
        runReplayStage("SETTINGS_ROTATION_NATIVE_DIALOG_WRONG_OLD_NO_WRITE");

        clickSettingsCredentialRehearsal(scenario);
        assertTrue("Native rotation dialog did not take synthetic credentials",
                KanataP7SettingsCredentialDialogActions.submit(instrument, synthetic, replacement));
        awaitSettingsCredentialRehearsal(scenario, "verified-current-no-write");
        before.requireMatch(readSettingsControlHead(scenario));
        runReplayStage("SETTINGS_ROTATION_NATIVE_DIALOG_CURRENT_PROOF_NO_WRITE");
    }

    private static void verifySettingsCredentialPause(ActivityScenario<MainActivity> scenario, String synthetic,
            KanataDurableTxControl.RotationHeadBinding before) throws Exception {
        openKanataFromRestoreSettings(scenario, synthetic, "before credential dialog pause");
        awaitAction(scenario, "open navigation for Settings credential pause", """
            const menu = document.querySelector('button[aria-label="打开导航菜单"]');
            if (!menu || !visible(menu) || menu.disabled) return false;
            menu.click();
            return true;
            """);
        awaitAction(scenario, "open actual Settings for credential pause", """
            const drawer = document.querySelector('aside.drawer.open[aria-label="主导航"]');
            const entry = [...(drawer?.querySelectorAll('[role=button]') ?? [])]
                .find(n => visible(n) && n.querySelector('.drawer-item-label')?.textContent.trim() === '通用配置');
            if (!entry || entry.getAttribute('aria-disabled') === 'true') return false;
            entry.click();
            return true;
            """);
        clickSettingsCredentialRehearsal(scenario);
        var instrument = InstrumentationRegistry.getInstrumentation();
        assertTrue("Expected actual foreground credential dialog before pause",
                KanataP7SettingsCredentialDialogActions.awaitVisible(instrument));
        var original = new AtomicReference<MainActivity>();
        scenario.onActivity(original::set);
        scenario.moveToState(Lifecycle.State.CREATED);
        scenario.moveToState(Lifecycle.State.RESUMED);
        scenario.onActivity(activity -> {
            assertSame(original.get(), activity);
            var plugin = (KanataP7SettingsCredentialRehearsalPlugin) activity.getBridge()
                    .getPlugin("KanataP7SettingsCredentialRehearsal").getInstance();
            assertFalse("The old native dialog request survived backgrounding",
                    plugin.hasPendingRehearsalForInstrumentation());
        });
        before.requireMatch(readSettingsControlHead(scenario));
        runReplayStage("SETTINGS_ROTATION_NATIVE_DIALOG_PAUSE_REVOKED_NO_WRITE");
    }

    private static void clickSettingsCredentialRehearsal(ActivityScenario<MainActivity> scenario) throws Exception {
        awaitAction(scenario, "open native rotation credential rehearsal from actual Settings", """
            const button = document.querySelector('[data-test="p7-native-rotation-credential-rehearsal"]');
            if (!button || !visible(button) || button.disabled) return false;
            button.click();
            return true;
            """);
    }

    private static void awaitSettingsCredentialRehearsal(ActivityScenario<MainActivity> scenario,
            String expected) throws Exception {
        awaitReadiness(scenario, "check status-only native credential rehearsal", """
            const settings = document.querySelector('[data-test="p7-settings-restore-preview"][aria-busy=false]');
            const status = settings?.querySelector('[data-test="p7-native-rotation-credential-result"]');
            return Boolean(status && visible(status) && status.getAttribute('data-test-result') === '%s'
                && !settings.querySelector('input[type=password]'));
            """.formatted(expected));
    }

    private static void verifySettingsDiscardsSyntheticDocument(ActivityScenario<MainActivity> scenario,
            String password, KanataDurableTxControl.RotationHeadBinding before) throws Exception {
        var instrument = InstrumentationRegistry.getInstrumentation();
        var resolver = instrument.getTargetContext().getContentResolver();
        String title = "p7-no-read-" + UUID.randomUUID() + ".kpb1";
        var entry = new android.content.ContentValues();
        entry.put(android.provider.MediaStore.Downloads.DISPLAY_NAME, title);
        entry.put(android.provider.MediaStore.Downloads.MIME_TYPE, "application/octet-stream");
        entry.put(android.provider.MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS + "/");
        entry.put(android.provider.MediaStore.Downloads.IS_PENDING, 1);
        var seed = resolver.insert(android.provider.MediaStore.Downloads.getContentUri(
                android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY), entry);
        assertNotNull(seed);
        var ui = instrument.getUiAutomation();
        var service = ui.getServiceInfo();
        int priorFlags = service.flags;
        try {
            try (var out = resolver.openOutputStream(seed, "w")) {
                assertNotNull(out);
                out.write("deliberately not a backup; no bytes should be parsed".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            }
            var published = new android.content.ContentValues();
            published.put(android.provider.MediaStore.Downloads.IS_PENDING, 0);
            assertEquals(1, resolver.update(seed, published, null, null));
            awaitAction(scenario, "tap Settings no-read picker and observe fixed result", """
                const button = document.querySelector('[data-test="p7-check-system-picker"]');
                const cap = window.Capacitor;
                if (!button || !visible(button) || button.disabled || typeof cap?.nativePromise !== 'function') return false;
                const native = cap.nativePromise;
                cap.nativePromise = function(plugin, method, args) {
                    const result = native.call(this, plugin, method, args);
                    if (plugin === 'KanataP7RestorePreview' && method === 'checkSystemPicker') {
                        cap.nativePromise = native;
                        result.then(value => {
                            window.__p7SettingsPickerDiscarded = (Object.keys(value ?? {}).sort().join(',') === 'canCommit,state'
                                && value.canCommit === false && value.state === 'PICKER_SELECTION_DISCARDED');
                        }).catch(() => { window.__p7SettingsPickerDiscarded = false; });
                    }
                    return result;
                };
                button.click();
                return true;
                """);
            assertTrue("Actual no-read Settings picker requires fresh native confirmation", useNativeRestoreDialog(instrument, password));
            String browser = awaitSystemPicker(instrument, "com.android.documentsui", 6000L) ? "com.android.documentsui"
                    : awaitSystemPicker(instrument, "com.google.android.documentsui", 4000L) ? "com.google.android.documentsui" : null;
            assertNotNull("System picker didn't appear", browser);
            service.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
            ui.setServiceInfo(service);
            KanataP7SyntheticSafStockOpenActionTest.activateExactDocumentOnce(ui, browser, "Downloads", title);
            awaitReadiness(scenario, "selected document result exposes only discarded status", """
                return window.__p7SettingsPickerDiscarded === true;
                """);
            before.requireMatch(readSettingsControlHead(scenario));
            runReplayStage("SETTINGS_RESTORE_SELECTED_DOCUMENT_DISCARDED_NO_WRITE");
        } finally {
            try {
                service.flags = priorFlags;
                ui.setServiceInfo(service);
            } finally {
                resolver.delete(seed, null, null);
            }
        }
    }

    private static KanataDurableTxControl.ControlRecord readSettingsControlHead(
            ActivityScenario<MainActivity> scenario) throws Exception {
        var ctx = new AtomicReference<Context>();
        scenario.onActivity(activity -> ctx.set(activity.getApplicationContext()));
        var app = ctx.get();
        var view = KanataDurableTxControl.probe(app, KanataDurableTxControl.effectiveControlRoot(app),
                KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE, KanataDurableTxControl.FaultInjector.NONE);
        assertEquals("READY", view.recoveryAction);
        assertNotNull(view.headRecord);
        return view.headRecord;
    }

    private static KanataDurableTxControl.RotationHeadBinding currentSettingsHead(
            ActivityScenario<MainActivity> scenario) throws Exception {
        return new KanataDurableTxControl.RotationHeadBinding(readSettingsControlHead(scenario));
    }

    private static void repeatSettingsRestoreProbe(ActivityScenario<MainActivity> scenario) throws Exception {
        awaitAction(scenario, "repeat read-only Settings probe after a completed prompt", """
            const button = document.querySelector('[data-test="p7-check-restore-readiness"]');
            if (!button || !visible(button) || button.disabled) return false;
            button.click();
            return true;
            """);
        awaitSettingsRestoreOutcome(scenario, "reauth");
    }

    private static boolean settingsCanVerifyRestoreIdentity(ActivityScenario<MainActivity> scenario) throws Exception {
        var outcome = new CompletableFuture<String>();
        scenario.onActivity(activity -> activity.getBridge().getWebView().evaluateJavascript("""
            (() => {
                const state = document.querySelector('[data-test="p7-settings-restore-preview"] [role=status]');
                const button = document.querySelector('[data-test="p7-verify-restore-identity"]');
                if (state?.getAttribute('data-test-result') === 'reauth' && button && !button.disabled) return 'ready';
                if (state?.getAttribute('data-test-result') === 'unavailable' && !button) return 'blocked';
                return 'unknown';
            })()
            """, outcome::complete));
        String verified = outcome.get(5, TimeUnit.SECONDS);
        assertTrue("\"ready\"".equals(verified) || "\"blocked\"".equals(verified));
        return "\"ready\"".equals(verified);
    }

    private static void clickSettingsRestoreVerification(ActivityScenario<MainActivity> scenario) throws Exception {
        awaitAction(scenario, "tap actual Settings native verification button", """
            const button = document.querySelector('[data-test="p7-verify-restore-identity"]');
            if (!button || !visible(button) || button.disabled) return false;
            button.click();
            return true;
            """);
    }

    private static void awaitSettingsRestoreOutcome(ActivityScenario<MainActivity> scenario, String state) throws Exception {
        awaitReadiness(scenario, "settled Settings native verification: " + state, """
            const settings = document.querySelector('[data-test="p7-settings-restore-preview"][aria-busy=false]');
            const status = settings?.querySelector('[role=status]');
            return Boolean(status && visible(status) && status.getAttribute('data-test-result') === '%s'
                && !settings.querySelector('input[type=file]')
                && !document.querySelector('[data-testid="confirm-portable-restore-btn"]'));
            """.formatted(state));
    }

    private static boolean useNativeRestoreDialog(android.app.Instrumentation instrumentation, String synthetic) {
        var ui = instrumentation.getUiAutomation();
        long until = SystemClock.elapsedRealtime() + 8000L;
        while (SystemClock.elapsedRealtime() < until) {
            var root = ui.getRootInActiveWindow();
            if (root == null) {
                SystemClock.sleep(100L);
                continue;
            }
            var editors = new java.util.ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>();
            editors.add(root);
            boolean entered = false;
            android.view.accessibility.AccessibilityNodeInfo confirm = null;
            while (!editors.isEmpty()) {
                var node = editors.removeFirst();
                for (int i = 0; i < node.getChildCount(); i++) {
                    var child = node.getChild(i);
                    if (child != null) editors.add(child);
                }
                boolean appNode = PACKAGE.contentEquals(String.valueOf(node.getPackageName())) && node.isVisibleToUser();
                if (appNode && node.isPassword() && node.isEditable()
                        && "android.widget.EditText".contentEquals(String.valueOf(node.getClassName()))) {
                    if (synthetic == null) entered = true;
                    else {
                        var parameters = new android.os.Bundle();
                        parameters.putCharSequence(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, synthetic);
                        entered = node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, parameters);
                    }
                }
                if (appNode && confirm == null && (synthetic == null ? "取消" : "确认").contentEquals(String.valueOf(node.getText()))
                        && node.isClickable() && node.isEnabled()) confirm = node;
                else node.recycle();
            }
            if (confirm != null) {
                try {
                    if (entered && confirm.performAction(
                            android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)) return true;
                } finally {
                    confirm.recycle();
                }
            }
            SystemClock.sleep(100L);
        }
        return false;
    }

    private static void verifyAbsentVaultNativePromotion(ActivityScenario<MainActivity> scenario,
            Context context, String previousPassword) throws Exception {
        var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
        String records = "my_password_vault_encrypted", categories = "my_password_vault_categories_encrypted";
        assertFalse("The explicit pre-GATE unconfigured fixture must still have both vault slots absent",
                prefs.contains(records) || prefs.contains(categories));
        var root = KanataDurableTxControl.effectiveControlRoot(context);
        var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        var faults = KanataDurableTxControl.FaultInjector.NONE;
        var gate = KanataDurableTxControl.probe(context, root, keys, faults).headRecord;
        var binding = new KanataDurableTxControl.RotationHeadBinding(gate);
        char[] old = previousPassword.toCharArray(), next = COLD_TARGET_PASSWORD.toCharArray();
        try {
            var candidate = KanataP7SettingsRotationPrepare.sealFromCurrentCredentialSlots(context, binding, old, next);
            var prepared = KanataP7SettingsRotationPrepare.prepareSealedCandidate(context, binding, old, next, candidate);
            assertTrue(KanataP7PersistedAuthProbe.verifyPersisted(context, old));
            assertFalse(prefs.contains(records) || prefs.contains(categories));
            byte[] payload = KanataDurableTxControl.readEncryptedPayload(context, root, prepared.payloadId,
                    prepared.txnId, KanataP7UnpublishedRotationSummary.PREPARED_ROLE,
                    prepared.targetGeneration.generationId, keys, faults);
            try {
                var json = new org.json.JSONObject(new String(payload, java.nio.charset.StandardCharsets.UTF_8));
                assertEquals(3, json.getInt("version"));
                assertSame(org.json.JSONObject.NULL, json.get("vaultRecords"));
                assertSame(org.json.JSONObject.NULL, json.get("vaultCategories"));
            } finally { java.util.Arrays.fill(payload, (byte) 0); }
            assertTrue(KanataP7UnpublishedRotationSummary.decidePreparedTarget(context,
                    new KanataDurableTxControl.RotationHeadBinding(prepared), old, next,
                    () -> scenario.getState() == Lifecycle.State.RESUMED));
            var decided = KanataDurableTxControl.probe(context, root, keys, faults).headRecord;
            var decidedBinding = new KanataDurableTxControl.RotationHeadBinding(decided);
            assertTrue(KanataP7UnpublishedRotationSummary.replayPreparedTargetCredentials(
                    context, next, decidedBinding));
            assertTrue(KanataP7PersistedAuthProbe.verifyPersisted(context, next));
            assertFalse(KanataP7PersistedAuthProbe.verifyPersisted(context, old));
            assertFalse("Promoting Auth must not create placeholder vault data", prefs.contains(records) || prefs.contains(categories));
            assertTrue(KanataP7UnpublishedRotationSummary.recordPreparedTargetVerification(context, next, decidedBinding));
            assertTrue(KanataP7PreviousReplayDatabaseVerifier.writersFenced());
            runReplayStage("SETTINGS_ROTATION_FIRST_RUN_VAULT_ABSENCE_PRESERVED");
        } finally {
            java.util.Arrays.fill(old, '\0');
            java.util.Arrays.fill(next, '\0');
        }
    }

    private static void verifyAuthenticatedMaintenanceDrain(ActivityScenario<MainActivity> scenario,
            MainActivity host, KanataSqlitePlugin plugin, String fixturePassword, boolean stopDuringDrain, boolean persistGate, boolean coldCheckpoint)
            throws Exception {
        var offer = plugin.beginP7HostReauthentication(host).get(5, TimeUnit.SECONDS);
        assertNotNull(offer);
        char[] password = fixturePassword.toCharArray();
        byte[] key = null;
        try {
            var auth = KanataP7PersistedAuthProbe.observeVerifiedSlot(host, password);
            assertNotNull(auth);
            key = KanataP7NativeCredentialKdf.derive(password, offer.salt());
            assertFalse(plugin.rehearseP7MaintenanceDrain(host, offer, key, null).get(5, TimeUnit.SECONDS));
            assertEquals(KanataSqlitePlugin.AdmissionState.OPEN, KanataSqlitePlugin.getAdmissionState());
            var ctx = host.getApplicationContext();
            var root = KanataDurableTxControl.effectiveControlRoot(ctx);
            var previous = KanataDurableTxControl.probe(ctx, root,
                    KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                    KanataDurableTxControl.FaultInjector.NONE);
            assertEquals("READY", previous.recoveryAction);
            var vaultBinding = coldCheckpoint ? KanataP7TestPreviousVault.seed(ctx, root, fixturePassword) : null;
            java.util.concurrent.CompletableFuture<Boolean> drain;
            var checkpointReceipt = new AtomicReference<KanataSqlitePlugin.P7RotationGateCheckpoint>();
            try (var heldWriter = KanataDurableWriterCoordinator.acquireCredentialLease(
                    ctx, root, "p7-qa-drain-held-credential")) {
                drain = persistGate ? plugin.beginP7SyntheticRotationGateCheckpoint(host, offer, key, auth)
                    .thenApply(receipt -> {
                        checkpointReceipt.set(receipt);
                        return receipt != null;
                    }) : plugin.rehearseP7MaintenanceDrain(host, offer, key, auth);
                long until = android.os.SystemClock.elapsedRealtime() + 5000;
                while (KanataDurableWriterCoordinator.getAdmissionState()
                        == KanataDurableWriterCoordinator.AdmissionState.OPEN
                        && !drain.isDone() && android.os.SystemClock.elapsedRealtime() < until) {
                    android.os.SystemClock.sleep(20);
                }
                assertEquals(KanataDurableWriterCoordinator.AdmissionState.CLOSING,
                        KanataDurableWriterCoordinator.getAdmissionState());
                assertFalse("Held credential writer must delay completion", drain.isDone());
                assertNull("Closed SQLite gate must reject a second live challenge",
                        plugin.beginP7HostReauthentication(host).get(5, TimeUnit.SECONDS));
                assertThrows(KanataDurableTxControl.TxControlException.class,
                        () -> KanataDurableWriterCoordinator.acquireCredentialLease(ctx, root, "p7-qa-duplicate"));
                if (stopDuringDrain) {
                    scenario.moveToState(Lifecycle.State.CREATED);
                    assertNull("Background Activity cannot start a replacement challenge",
                            plugin.beginP7HostReauthentication(host).get(5, TimeUnit.SECONDS));
                }
            }
            assertEquals("Stopping cancels the request, not the durable READY state",
                    !stopDuringDrain, drain.get(25, TimeUnit.SECONDS));
            var after = KanataDurableTxControl.probe(ctx, root,
                    KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                    KanataDurableTxControl.FaultInjector.NONE);
            assertTrue("Current persisted Auth remains unchanged", auth.stillCurrent());
            if (persistGate && !stopDuringDrain) {
                var receipt = checkpointReceipt.get();
                assertNotNull("Expected a native, authenticated GATE checkpoint", receipt);
                receipt.requireStillPublished(after);
                assertThrows(java.io.IOException.class, () -> receipt.requireStillPublished(previous));
                runReplayStage("SETTINGS_ROTATION_GATE_NATIVE_CHECKPOINT_VERIFIED");
                assertEquals("BLOCKED_ABORT_GATE", after.recoveryAction);
                assertTrue(after.blocked);
                assertEquals(KanataDurableTxControl.STATE_GATE, after.headRecord.state);
                assertEquals(KanataDurableTxControl.DIR_NONE, after.headRecord.decisionDirection);
                assertEquals(previous.headRecord.sequence + 1L, after.headRecord.sequence);
                assertEquals(previous.headRecord.activeGenerationId, after.headRecord.activeGenerationId);
                assertEquals(java.util.List.of("auth", "passwords", "kanata-sqlite"), after.headRecord.participants);
                assertTrue(after.headRecord.ownerId.startsWith("native-"));
                assertTrue(after.headRecord.payloadId.isEmpty());
                assertNull(after.headRecord.targetGeneration);
                if (coldCheckpoint) {
                    var checkpoint = new java.io.File(ctx.getCacheDir(), "p7-rotation-gate-cold-test");
                    assertTrue("Refusing a stale checkpoint", checkpoint.createNewFile());
                    try (var raw = new java.io.FileOutputStream(checkpoint);
                         var out = new java.io.DataOutputStream(raw)) {
                        out.writeInt(android.os.Process.myPid());
                        out.writeLong(receipt.binding().sequence);
                        out.writeUTF(receipt.binding().recordDigest);
                        out.writeUTF(receipt.previousGenerationId());
                        KanataP7TestPreviousVault.writeBinding(out, vaultBinding);
                        out.flush();
                        raw.getFD().sync();
                    }
                }
                assertFalse(plugin.beginP7SyntheticRotationGate(host, offer, key, auth).get(5, TimeUnit.SECONDS));
            } else {
                assertEquals("READY", after.recoveryAction);
                assertEquals(previous.headRecord.sequence, after.headRecord.sequence);
                assertEquals(previous.headRecord.recordDigest, after.headRecord.recordDigest);
            }
            assertEquals(KanataSqlitePlugin.AdmissionState.CLOSED, KanataSqlitePlugin.getAdmissionState());
            assertEquals(KanataDurableWriterCoordinator.AdmissionState.CLOSED,
                    KanataDurableWriterCoordinator.getAdmissionState());
            assertFalse("A consumed offer cannot start a second maintenance request",
                    plugin.rehearseP7MaintenanceDrain(host, offer, key, auth).get(5, TimeUnit.SECONDS));
        } finally {
            java.util.Arrays.fill(password, '\0');
            if (key != null) java.util.Arrays.fill(key, (byte) 0);
        }
    }

    private static KanataSqlitePlugin.P7RestoreReviewOwner verifyRestoreReviewOwner(
            MainActivity host, KanataSqlitePlugin plugin, String fixturePassword) throws Exception {
        var context = host.getApplicationContext();
        var root = KanataDurableTxControl.effectiveControlRoot(context);
        var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        var faults = KanataDurableTxControl.FaultInjector.NONE;
        var before = KanataDurableTxControl.probe(context, root, keys, faults).headRecord;
        var offer = plugin.beginP7HostRestoreReviewProof(host).get(5, TimeUnit.SECONDS);
        assertNotNull(offer);
        assertEquals("restore-prepare", offer.request().binding().purpose());
        char[] password = fixturePassword.toCharArray();
        byte[] key = null;
        try {
            key = KanataP7NativeCredentialKdf.derive(password, offer.salt());
            var auth = KanataP7PersistedAuthProbe.observeVerifiedSlot(host, password);
            assertNotNull(auth);
            assertNull(plugin.finishP7HostRestoreReviewProof(host, offer, key, null).get(5, TimeUnit.SECONDS));
            assertFalse(plugin.finishP7HostReauthentication(host, offer, key, auth).get(5, TimeUnit.SECONDS));
            assertFalse(plugin.beginP7SyntheticRotationGate(host, offer, key, auth).get(5, TimeUnit.SECONDS));
            var owner = plugin.finishP7HostRestoreReviewProof(host, offer, key, auth).get(5, TimeUnit.SECONDS);
            assertNotNull(owner);
            assertNull(plugin.finishP7HostRestoreReviewProof(host, offer, key, auth).get(5, TimeUnit.SECONDS));
            var actual = plugin.recheckP7HostRestoreReviewOwner(host, owner).get(5, TimeUnit.SECONDS);
            assertNotNull(actual);
            assertEquals(before.activeGenerationId, actual.activeGenerationId());
            assertEquals(before.recordDigest, actual.headDigest());
            new KanataDurableTxControl.RotationHeadBinding(before)
                    .requireMatch(KanataDurableTxControl.probe(context, root, keys, faults).headRecord);
            assertEquals(KanataSqlitePlugin.AdmissionState.OPEN, KanataSqlitePlugin.getAdmissionState());
            runReplayStage("RESTORE_REVIEW_LIVE_OWNER_VERIFIED_NO_WRITE");
            return owner;
        } finally {
            java.util.Arrays.fill(password, '\0');
            if (key != null) java.util.Arrays.fill(key, (byte) 0);
        }
    }

    private static KanataSqlitePlugin.P7RestoreReviewOwner verifyRestoreReviewOwnerViaNativePrompt(
            ActivityScenario<MainActivity> scenario, MainActivity host, KanataSqlitePlugin worker,
            String fixturePassword) throws Exception {
        var offer = worker.beginP7HostRestoreReviewProof(host).get(5, TimeUnit.SECONDS);
        assertNotNull("Verified foreground worker did not issue restore-prepare proof", offer);
        assertEquals("restore-prepare", offer.request().binding().purpose());
        var executor = Executors.newSingleThreadExecutor();
        var result = new AtomicReference<KanataSqlitePlugin.P7RestoreReviewOwner>();
        try (var attempt = KanataP7NativeCredentialAttempt.forPersistedAuth(host, offer, executor, Runnable::run,
                (challenge, candidate, auth) -> {
                    var proof = worker.finishP7HostRestoreReviewProof(host, challenge, candidate, auth)
                            .get(5, TimeUnit.SECONDS);
                    result.set(proof);
                    return proof != null;
                })) {
            scenario.onActivity(activity -> {
                assertSame(host, activity);
                var dialog = KanataP7NativeCredentialPrompt.show(activity, attempt::submit);
                var content = (android.view.ViewGroup) dialog.findViewById(android.R.id.content);
                EditText input = findCredentialInput(content);
                assertNotNull("Restore proof must use the native password editor", input);
                input.setText(fixturePassword);
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            });
            assertEquals(KanataP7NativeCredentialAttempt.Outcome.VERIFIED, attempt.result().get(15, TimeUnit.SECONDS));
            var proof = result.get();
            assertNotNull(proof);
            assertNotNull(worker.recheckP7HostRestoreReviewOwner(host, proof).get(5, TimeUnit.SECONDS));
            runReplayStage("RESTORE_REVIEW_MAIN_ACTIVITY_NATIVE_PROMPT_REAUTH");
            return proof;
        } finally {
            executor.shutdownNow();
        }
    }

    private static void verifyNativePromptAgainstOpenWorker(ActivityScenario<MainActivity> scenario,
            MainActivity host, KanataSqlitePlugin plugin, String fixturePassword) throws Exception {
        var issued = plugin.beginP7HostReauthentication(host).get(5, TimeUnit.SECONDS);
        assertNotNull("Live Activity's registered worker did not issue a read-only challenge", issued);
        char[] synthetic = fixturePassword.toCharArray();
        byte[] keyOnly = null;
        try {
            keyOnly = KanataP7NativeCredentialKdf.derive(synthetic, issued.salt());
            assertFalse("Valid envelope key alone is insufficient without current persisted Auth proof",
                    plugin.finishP7HostReauthentication(host, issued, keyOnly, null).get(5, TimeUnit.SECONDS));
        } finally {
            java.util.Arrays.fill(synthetic, '\0');
            if (keyOnly != null) java.util.Arrays.fill(keyOnly, (byte) 0);
        }
        var authWorker = Executors.newSingleThreadExecutor();
        try (var attempt = KanataP7NativeCredentialAttempt.forPersistedAuth(host, issued, authWorker, Runnable::run,
                (offer, key, auth) -> plugin.finishP7HostReauthentication(host, offer, key, auth).get(5, TimeUnit.SECONDS))) {
            scenario.onActivity(activity -> {
                assertSame(host, activity);
                var dialog = KanataP7NativeCredentialPrompt.show(activity, attempt::submit);
                var content = (android.view.ViewGroup) dialog.findViewById(android.R.id.content);
                EditText input = findCredentialInput(content);
                assertNotNull("Native password editor was not shown", input);
                input.setText(fixturePassword);
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            });
            assertEquals(KanataP7NativeCredentialAttempt.Outcome.VERIFIED,
                    attempt.result().get(15, TimeUnit.SECONDS));
        } finally {
            authWorker.shutdownNow();
        }
    }

    private static EditText findCredentialInput(android.view.View view) {
        if (view instanceof EditText editor) return editor;
        if (view instanceof android.view.ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                var editor = findCredentialInput(group.getChildAt(i));
                if (editor != null) return editor;
            }
        }
        return null;
    }

    // The synthetic fixture is created by the known test helper only. The pinned reader is
    // subsequently opened by the live native worker with its own retained key and references.
    private static KanataSqlitePlugin.P7SyntheticSnapshotToken verifySnapshotDuringOrdinarySend(
            ActivityScenario<MainActivity> scenario, Context context, String password, KanataSqlitePlugin plugin)
            throws Exception {
        KanataP7SendFixtureSeedTest.seedPreviouslyOpenedEmptyAppDatabase(context, password, null);

        // Re-enter the already selected view so the read observes the new fixture.
        awaitAction(scenario, "navigate away from empty fixture view", """
            const button = document.querySelector('button[aria-label="打开导航菜单"]');
            if (!button || !visible(button)) return false;
            button.click();
            return true;
            """);
        awaitAction(scenario, "select home before reloading fixture", """
            const entry = [...document.querySelectorAll('.drawer [role=button]')]
                .find(n => visible(n) && n.querySelector('.drawer-item-label')?.textContent.trim() === '首页总览');
            if (!entry) return false;
            entry.click();
            return true;
            """);
        awaitAction(scenario, "open navigation for seeded fixture", """
            const button = document.querySelector('button[aria-label="打开导航菜单"]');
            if (!button || !visible(button)) return false;
            button.click();
            return true;
            """);
        awaitAction(scenario, "re-enter Kanata with seeded fixture", """
            const entry = [...document.querySelectorAll('.drawer [role=button]')]
                .find(n => visible(n) && n.querySelector('.drawer-item-label')?.textContent.trim() === '彼方 · Kanata');
            if (!entry) return false;
            entry.click();
            return true;
            """);
        awaitAction(scenario, "select synthetic snapshot world", """
            const button = [...document.querySelectorAll('[data-test=kanata-p7-sqlite-view] button')]
                .find(n => visible(n) && n.textContent.trim() === 'P7 Send QA World');
            if (!button) return false;
            button.click();
            return true;
            """);
        // The conversation list is rendered only after its repository query returns.
        // Pin before selecting a conversation: selecting one starts readRecent, and
        // the diagnostic correctly rejects while another operation is in flight.
        awaitAction(scenario, "seeded conversation visible before pin", """
            return [...document.querySelectorAll('[data-test=kanata-p7-sqlite-view] button')]
                .some(n => visible(n) && n.textContent.trim() === 'P7 Send QA Conversation');
            """);
        var pin = plugin.pinP7SyntheticSnapshot(KanataP7ReadOnlySnapshotProbe::beginDeferred)
                .get(5, TimeUnit.SECONDS);
        assertNotNull("live owner must pin an independent readonly snapshot", pin);
        assertEquals("pinned message count", Integer.valueOf(0),
            plugin.readP7SyntheticSnapshot(pin).get(5, TimeUnit.SECONDS));
        awaitAction(scenario, "select synthetic snapshot conversation", """
            const button = [...document.querySelectorAll('[data-test=kanata-p7-sqlite-view] button')]
                .find(n => visible(n) && n.textContent.trim() === 'P7 Send QA Conversation');
            if (!button) return false;
            button.click();
            return true;
            """);

        awaitAction(scenario, "enter one synthetic snapshot message", """
            const input = document.querySelector('[data-test=kanata-p7-send-textarea]');
            if (!input || !visible(input) || input.disabled) return false;
            input.value = 'P7 synthetic WAL snapshot proof';
            input.dispatchEvent(new Event('input', {bubbles: true}));
            return true;
            """);
        awaitAction(scenario, "send one synthetic snapshot message", """
            const button = document.querySelector('[data-test=kanata-p7-send-submit]');
            if (!button || !visible(button) || button.disabled) return false;
            button.click();
            return true;
            """);
        awaitAction(scenario, "ordinary writer committed while snapshot pinned", """
            const rows = document.querySelectorAll('[aria-label="最近消息"] li p');
            const form = document.querySelector('[data-test=kanata-p7-send-form]');
            return form?.getAttribute('aria-busy') === 'false' && rows.length === 1
                && rows[0].textContent === 'P7 synthetic WAL snapshot proof';
            """);
        assertEquals("old snapshot must not see committed message", Integer.valueOf(0),
            plugin.readP7SyntheticSnapshot(pin).get(5, TimeUnit.SECONDS));
        return pin;
    }

    private static final class UiActionCallbackTimeout extends AssertionError {
        UiActionCallbackTimeout(String stage, Throwable cause) {
            super("P7 UI action callback timed out: " + stage, cause);
        }
    }

    private static void awaitAction(ActivityScenario<MainActivity> scenario, String stage,
                                    String action) throws Exception {
        awaitUi(scenario, stage, action, false);
    }

    // A renderer may miss a callback while establishing the new WebView. Only a side-effect-free
    // observation can retry a lost callback; login/nav/send commands never do.
    private static void awaitReadiness(ActivityScenario<MainActivity> scenario, String stage,
                                       String observation) throws Exception {
        awaitUi(scenario, stage, observation, true);
    }

    private static void awaitUi(ActivityScenario<MainActivity> scenario, String stage,
                                String action, boolean readOnly) throws Exception {
        awaitUi(scenario, stage, action, readOnly, 25000L);
    }

    private static void awaitUi(ActivityScenario<MainActivity> scenario, String stage,
                                String action, boolean readOnly, long timeoutMillis) throws Exception {
        String script = """
            (() => {
                if (location.origin !== 'https://localhost') return false;
                const visible = n => n.getClientRects().length > 0;
                %s
            })()
            """.formatted(action);
        long deadline = SystemClock.elapsedRealtime() + timeoutMillis;
        while (SystemClock.elapsedRealtime() < deadline) {
            var result = new CompletableFuture<String>();
            scenario.onActivity(activity -> {
                var bridge = activity.getBridge();
                assertNotNull(bridge);
                var view = bridge.getWebView();
                assertNotNull(view);
                String url = view.getUrl();
                if (url == null || !url.startsWith("https://localhost/")) {
                    result.complete("false");
                    return;
                }
                view.evaluateJavascript(script, result::complete);
            });
            try {
                if ("true".equals(result.get(5, TimeUnit.SECONDS))) return;
            } catch (java.util.concurrent.TimeoutException noCallback) {
                if (!readOnly) throw new UiActionCallbackTimeout(stage, noCallback);
            }
            Thread.sleep(200);
        }
        // Only a fixed positional bitmap from the isolated fixture is retained, never DOM or inputs.
        var bits = new CompletableFuture<String>();
        scenario.onActivity(activity -> {
            var bridge = activity.getBridge();
            if (bridge == null || bridge.getWebView() == null) {
                bits.complete("");
                return;
            }
            bridge.getWebView().evaluateJavascript("""
                (() => {
                    if (location.origin !== 'https://localhost') return '';
                    const visible = n => Boolean(n?.getClientRects().length);
                    const view = document.querySelector('[data-test="kanata-p7-sqlite-view"]');
                    const dialogs = [...document.querySelectorAll('[role=dialog]')].filter(visible);
                    const approved = new Map([
                        ['数据加载失败', 'protected-load-failed'],
                        ['数据尚未保存', 'protected-save-failed'],
                        ['主密码太短', 'enrollment-too-short'],
                        ['暂时无法初始化', 'enrollment-rejected'],
                        ['暂时无法解锁', 'unlock-rejected'],
                        ['安全验证', 'protected-auth-prompt'],
                        ['验证身份', 'protected-auth-choice']
                    ]);
                    const title = dialogs[0]?.querySelector('h2')?.textContent.trim();
                    const modal = dialogs.length ? (approved.get(title) ?? 'other') : 'none';
                    const codes = [
                        'KANATA_P7_FIRST_INSTALL_FAILED', 'KANATA_P7_FIRST_INSTALL_UNAVAILABLE',
                        'KANATA_P7_FIRST_INSTALL_STALE', 'P7_SQLITE_AUTHORITY_UNAVAILABLE',
                        'KANATA_ENTRY_IDENTITY_UNAVAILABLE', 'KANATA_P7_RUNTIME_UNAVAILABLE',
                        'P7_SQLITE_SESSION_UNAVAILABLE', 'KANATA_SQLITE_SESSION_CHANGED',
                        'P7_CHAT_LOAD_FAILED', 'P7_HANDSHAKE_TIMEOUT',
                        'P7_ADAPTER_IMPORT_FAILED', 'INVALID_P7_PROTECTED_RUNTIME',
                        'KANATA_SQLITE_ADMISSION_CLOSED', 'KANATA_SQLITE_BRIDGE_FAILED',
                        'KANATA_SQLITE_CHALLENGE_INVALID', 'KANATA_SQLITE_CLOSE_FAILED',
                        'KANATA_SQLITE_DATABASE_ABSENT', 'KANATA_SQLITE_INCOMPLETE_CREATION',
                        'KANATA_SQLITE_INTEGRITY_FAILED', 'KANATA_SQLITE_LEASE_REVOKED',
                        'KANATA_SQLITE_LEGACY_PRESENT', 'KANATA_SQLITE_NOT_ACTIVATED',
                        'KANATA_SQLITE_ROLLBACK_FAILED', 'KANATA_SQLITE_STATE_UNKNOWN',
                        'KANATA_SQLITE_STATEMENT_DENIED', 'KANATA_SQLITE_TRANSACTION_BUSY',
                        'KANATA_SQLITE_TRANSACTION_FAILED', 'KANATA_SQLITE_UNLOCK_FAILED', 'KANATA_SQLITE_PREFERENCES_BACKUP_PRESENT',
                        'KANATA_SQLITE_LEGACY_OR_ROTATION_PENDING',
                        'KANATA_SCHEMA_FUTURE_VERSION', 'KANATA_SCHEMA_METADATA_INVALID',
                        'KANATA_SCHEMA_WRONG_DATABASE', 'KANATA_SCHEMA_STRUCTURE_MISMATCH',
                        'KANATA_SCHEMA_JOURNAL_MISMATCH', 'KANATA_SCHEMA_TIME_JOURNAL_MISMATCH',
                        'KANATA_SCHEMA_AUDIT_CONFLICT', 'KANATA_SCHEMA_ENTITY_REGISTRY_CONFLICT',
                    ];
                    const has = mark => performance.getEntriesByName(mark, 'mark').length > 0;
                    const failure = ['passwords', 'chat'].flatMap(m =>
                        ['resolve', 'read', 'ready-check', 'post-load'].map(s => m + '-' + s))
                        .find(s => has('kanata:p7:protected-failure:' + s.replace(/-/, ':'))) ?? 'none';
                    const firstInstall = ['NONCE_GENERATION_FAILED', 'NONCE_INVALID', 'STATUS_FAILED',
                        'BEGIN_FAILED', 'KDF_FAILED', 'KDF_OUTPUT_INVALID', 'COMMIT_FAILED']
                        .find(c => has('kanata:p7:first-install-failure:' + c)) ?? 'none';
                    const lastApproved = (prefix, approved) => performance.getEntriesByType('mark')
                        .map(entry => entry.name).reverse().find(name => approved.some(code => name === prefix + code))
                        ?.slice(prefix.length) ?? 'none';
                    const code = lastApproved('kanata:p7:load-error:', codes);
                    const bridgeStage = lastApproved('kanata:p7:load-bridge-stage:',
                        ['none', 'prepare', 'unlock', 'complete-open', 'health']);
                    const authority = lastApproved('kanata:p7:authority-probe:',
                        ['BRIDGE_UNAVAILABLE', 'INVALID_REPLY', 'IDENTITY_INACTIVE', 'STORE_NOT_READY', 'READY']);
                    const installStatus = lastApproved('kanata:p7:install-status:',
                        ['NOT_CONFIGURED', 'ELIGIBLE', 'INELIGIBLE', 'REJECTED']);
                    return [
                        Boolean(performance.getEntriesByName('kanata:p7:boot:p7-fresh', 'mark').length),
                        Boolean(performance.getEntriesByName('kanata:p7:boot:blocked', 'mark').length),
                        visible(document.querySelector('.lock-screen')),
                        Boolean(document.querySelector('aside.drawer.open[aria-label="主导航"]')),
                        visible(view),
                        view?.getAttribute('aria-busy') === 'true',
                        dialogs.length !== 0
                    ].map(v => v ? '1' : '0').join('') + ':' + modal + ':' + failure + ':' + code + ':' + firstInstall + ':' + authority + ':' + installStatus + ':' + bridgeStage;
                })()
                """, bits::complete);
        });
        String safe = "";
        try {
            String value = bits.get(2, TimeUnit.SECONDS);
            if (value != null && value.matches("\\\"[01]{7}:(none|other|protected-load-failed|protected-save-failed|enrollment-rejected|enrollment-too-short|unlock-rejected|protected-auth-prompt|protected-auth-choice):(none|(passwords|chat)-(resolve|read|ready-check|post-load)):(none|KANATA_P7_FIRST_INSTALL_FAILED|KANATA_P7_FIRST_INSTALL_UNAVAILABLE|KANATA_P7_FIRST_INSTALL_STALE|P7_SQLITE_AUTHORITY_UNAVAILABLE|KANATA_ENTRY_IDENTITY_UNAVAILABLE|KANATA_P7_RUNTIME_UNAVAILABLE|P7_SQLITE_SESSION_UNAVAILABLE|KANATA_SQLITE_SESSION_CHANGED|P7_CHAT_LOAD_FAILED|P7_HANDSHAKE_TIMEOUT|P7_ADAPTER_IMPORT_FAILED|INVALID_P7_PROTECTED_RUNTIME|KANATA_SQLITE_ADMISSION_CLOSED|KANATA_SQLITE_BRIDGE_FAILED|KANATA_SQLITE_CHALLENGE_INVALID|KANATA_SQLITE_CLOSE_FAILED|KANATA_SQLITE_DATABASE_ABSENT|KANATA_SQLITE_INCOMPLETE_CREATION|KANATA_SQLITE_INTEGRITY_FAILED|KANATA_SQLITE_LEASE_REVOKED|KANATA_SQLITE_LEGACY_PRESENT|KANATA_SQLITE_NOT_ACTIVATED|KANATA_SQLITE_ROLLBACK_FAILED|KANATA_SQLITE_STATE_UNKNOWN|KANATA_SQLITE_STATEMENT_DENIED|KANATA_SQLITE_TRANSACTION_BUSY|KANATA_SQLITE_TRANSACTION_FAILED|KANATA_SQLITE_UNLOCK_FAILED|KANATA_SQLITE_PREFERENCES_BACKUP_PRESENT|KANATA_SQLITE_LEGACY_OR_ROTATION_PENDING|KANATA_SCHEMA_FUTURE_VERSION|KANATA_SCHEMA_METADATA_INVALID|KANATA_SCHEMA_WRONG_DATABASE|KANATA_SCHEMA_STRUCTURE_MISMATCH|KANATA_SCHEMA_JOURNAL_MISMATCH|KANATA_SCHEMA_TIME_JOURNAL_MISMATCH|KANATA_SCHEMA_AUDIT_CONFLICT|KANATA_SCHEMA_ENTITY_REGISTRY_CONFLICT):(none|NONCE_GENERATION_FAILED|NONCE_INVALID|STATUS_FAILED|BEGIN_FAILED|KDF_FAILED|KDF_OUTPUT_INVALID|COMMIT_FAILED):(none|BRIDGE_UNAVAILABLE|INVALID_REPLY|IDENTITY_INACTIVE|STORE_NOT_READY|READY):(none|NOT_CONFIGURED|ELIGIBLE|INELIGIBLE|REJECTED):(none|prepare|unlock|complete-open|health)\\\"")) safe = value.substring(1, value.length() - 1);
        } catch (java.util.concurrent.TimeoutException ignored) {
            // Do not obscure the original timeout.
        }
        throw new AssertionError("Expected P7 UI state not observed: " + stage + " [ui=" + safe + "]");
    }
}
