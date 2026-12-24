package com.yubin.formyself;

import android.os.Process;
import android.os.SystemClock;
import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;
import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.matcher.RootMatchers.isDialog;
import static androidx.test.espresso.matcher.ViewMatchers.*;
import static androidx.test.espresso.action.ViewActions.*;

/** Actual gated Settings button -> native backup credential + master prompt
 * -> real system CREATE -> fresh master prompt -> verified same-document readback. */
@RunWith(AndroidJUnit4.class)
public final class KanataP7OrdinaryPortableSettingsUiTest {
    private static final String BACKUP_PASSWORD = "界面备份🙂-fixture-only";
    private static final String BUTTON = "document.querySelector('[data-test=p7-native-backup-export]')";
    private static final String STATUS = "document.querySelector('[data-test=p7-native-backup-status]')";
    private static String eval(ActivityScenario<MainActivity> ui, String js) throws Exception {
        var answer = new CompletableFuture<String>();
        ui.onActivity(a -> a.getBridge().getWebView().evaluateJavascript(js, answer::complete));
        return answer.get(30, TimeUnit.SECONDS);
    }
    private static void waitDom(ActivityScenario<MainActivity> ui, String predicate) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 90_000;
        while (SystemClock.elapsedRealtime() < deadline) {
            if ("true".equals(eval(ui, "Boolean(" + predicate + ")"))) return;
            Thread.sleep(100);
        }
        throw new AssertionError("P7_NATIVE_SETTINGS_UI_STATE_TIMEOUT: " + predicate);
    }
    private static void enterDialog(String password) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 30_000;
        for (;;) {
            try {
                onView(isAssignableFrom(android.widget.EditText.class)).inRoot(isDialog()).perform(replaceText(password));
                break;
            } catch (RuntimeException | AssertionError notYet) {
                if (SystemClock.elapsedRealtime() >= deadline) throw notYet;
                Thread.sleep(150);
            }
        }
        onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click());
    }

    @Test public void exportsCurrentRestoredDatabaseFromActualSettingsUi() throws Exception {
        var instr = InstrumentationRegistry.getInstrumentation();
        var context = instr.getTargetContext();
        var args = InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, instr.getContext());
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")), Process.myPid());
        boolean rollback = "true".equals(args.getString("p7MigratedRotationRollback"));
        boolean migrated = "true".equals(args.getString("p7BeforeRotation"));
        String master = migrated || rollback ? "字🙂-test-only" : "轮换🙂-next-only";
        var root = KanataDurableTxControl.defaultControlRoot(context);
        var before = KanataDurableTxControl.probe(context, root, null, null);
        assertEquals(migrated ? "P7_ORDINARY_LEGACY_MIGRATION_VETO" : "P7_MIGRATED_RESTORE_FINALIZED_VETO", before.reasonCode);
        var selected = migrated || rollback ? before.headRecord.previousGeneration : before.headRecord.targetGeneration;
        var unchosen = migrated ? null : rollback ? before.headRecord.targetGeneration : before.headRecord.previousGeneration;
        var selectedDb = KanataDurableTxControl.generationDbFile(root, selected.generationId);
        var otherDb = unchosen == null ? null : KanataDurableTxControl.generationDbFile(root, unchosen.generationId);
        String selectedHash = KanataDurableTxControl.sha256FileHex(selectedDb);
        String otherHash = otherDb == null ? null : KanataDurableTxControl.sha256FileHex(otherDb);
        String filename;
        try (var ui = ActivityScenario.launch(MainActivity.class)) {
            waitDom(ui, BUTTON + "&&!" + BUTTON + ".disabled");
            if (migrated) assertEquals("true", eval(ui, "document.querySelector('[data-test=p7-native-backup-import]')===null"));
            assertEquals("true", eval(ui, "document.querySelector('input[type=password]')===null"));
            eval(ui, BUTTON + ".click()");
            enterDialog(BACKUP_PASSWORD);
            enterDialog(BACKUP_PASSWORD);
            enterDialog(master);
            filename = KanataP7OrdinarySafFixtureDriver.saveGeneratedBackup();
            long deadline = SystemClock.elapsedRealtime() + 60_000;
            while (ui.getState() != Lifecycle.State.RESUMED && SystemClock.elapsedRealtime() < deadline)
                Thread.sleep(100);
            assertEquals(Lifecycle.State.RESUMED, ui.getState());
            enterDialog(master);
            waitDom(ui, STATUS + "&&" + STATUS + ".textContent.includes('备份已导出，读回验证成功。')");
            assertEquals("true", eval(ui, "document.querySelector('input[type=password]')===null"));
        }
        var after = KanataDurableTxControl.probe(context, root, null, null);
        assertEquals(before.headRecord.recordDigest, after.headRecord.recordDigest);
        assertEquals(before.reasonCode, after.reasonCode);
        assertEquals(selectedHash, KanataDurableTxControl.sha256FileHex(selectedDb));
        if (otherDb != null) assertEquals(otherHash, KanataDurableTxControl.sha256FileHex(otherDb));
        assertThrows(KanataDurableTxControl.TxControlException.class, () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker = new android.os.Bundle();
        marker.putString("ordinaryNativeSettingsBackupPid", String.valueOf(Process.myPid()));
        if (migrated) marker.putString("ordinaryBeforeRotationExportFilename", filename);
        instr.sendStatus(0, marker);
    }
    // The emulator runner copies only the freshly generated exact-named SAF
    // document into private cache. A different process decodes its actual bytes
    // into an unpublished synthetic target, without granting active restore.
    @Test public void beforeRotationSettingsExportColdSemanticReadback() throws Exception {
        var instr = InstrumentationRegistry.getInstrumentation();
        var args = InstrumentationRegistry.getArguments();
        var context = instr.getTargetContext();
        var assets = instr.getContext();
        assertEquals("true", args.getString("p7DisposableOrdinaryEmulator"));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")), Process.myPid());
        var root = KanataDurableTxControl.defaultControlRoot(context);
        var before = KanataDurableTxControl.probe(context, root, null, null);
        assertEquals("P7_ORDINARY_LEGACY_MIGRATION_VETO", before.reasonCode);
        assertTrue(KanataDurableTxControl.isActiveMigratedConversationRehearsal(context, assets));
        var sourceDb = KanataDurableTxControl.generationDbFile(root, before.headRecord.activeGenerationId);
        String sourceHash = KanataDurableTxControl.sha256FileHex(sourceDb);
        var file = new java.io.File(context.getCacheDir(), "p7-before-rotation-export.kpb1");
        String expectedHash = args.getString("p7ExportedSha");
        assertTrue(expectedHash.matches("[0-9a-f]{64}"));
        assertEquals(expectedHash, KanataDurableTxControl.sha256FileHex(file));
        var dir = new java.io.File(context.getNoBackupFilesDir(), "p7-before-rotation-cold-decode");
        assertTrue(dir.mkdir());
        var work = new java.io.File(dir, "work");
        assertTrue(work.mkdir());
        var dbFile = new java.io.File(dir, "target.db");
        byte[] dek = new byte[32];
        new java.security.SecureRandom().nextBytes(dek);
        byte[] raw = KanataKeyEnvelope.rawSqlCipherKey(dek);
        java.util.Arrays.fill(dek, (byte) 0);
        char[] password = BACKUP_PASSWORD.toCharArray();
        char[] master = "字🙂-test-only".toCharArray();
        try {
            System.loadLibrary("sqlcipher");
            var cancelled = new java.util.concurrent.atomic.AtomicBoolean(false);
            var catalog = KanataM6PortableCatalog.load(assets);
            try (var in = new java.io.FileInputStream(file)) {
                var result = KanataM6SchemeCImporter.importBorrowedCredentialToIsolatedTarget(in, password,
                        catalog, work, dbFile, raw, cancelled);
                assertEquals(50, result.footerVerifiers.size());
                assertTrue(result.totalBusinessRows > 0);
            }
            org.json.JSONObject fixture;
            try (var in = assets.getAssets().open("kanata-p7-migrated-chat-fixture.json")) {
                fixture = new org.json.JSONObject(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            }
            String world = fixture.getString("worldId"), conversation = fixture.getString("conversationId");
            var live = KanataP7NativeChatCommand.parse(java.util.Map.of("type", "readConversation", "worldId", world, "conversationId", conversation));
            org.json.JSONObject queryCatalog;
            try (var in = context.getAssets().open("kanata-sqlite-catalog.json")) {
                queryCatalog = new org.json.JSONObject(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            }
            Object decodedRows;
            try (var db = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(dbFile.getPath(), raw, null,
                    net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY | net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                    (unused, error) -> {}, null)) {
                assertTrue(db.isReadOnly());
                decodedRows = KanataP7NativeConversationQuery.read(db, queryCatalog, live);
                String source, turn;
                try (var rows = db.rawQuery("SELECT id,turn_id FROM messages WHERE world_id=? AND conversation_id=? AND role='user' AND content=?",
                        new Object[]{world, conversation, "完整应用界面回复专项来源"})) {
                    assertTrue(rows.moveToFirst()); source = rows.getString(0); turn = rows.getString(1); assertFalse(rows.moveToNext());
                }
                try (var rows = db.rawQuery("SELECT id FROM messages WHERE world_id=? AND conversation_id=? AND role='assistant' AND reply_to_message_id=? AND content=?",
                        new Object[]{world, conversation, source, "完整上下文离线模型回复"})) {
                    assertTrue(rows.moveToFirst()); assertFalse(rows.moveToNext());
                }
                try (var rows = db.rawQuery("SELECT status,prompt_tokens,completion_tokens FROM usage_events WHERE world_id=? AND conversation_id=? AND turn_id=?",
                        new Object[]{world, conversation, turn})) {
                    assertTrue(rows.moveToFirst()); assertEquals("succeeded", rows.getString(0));
                    assertEquals(12, rows.getInt(1)); assertEquals(4, rows.getInt(2)); assertFalse(rows.moveToNext());
                }
            }
            KanataSqlitePlugin.closeAdmission();
            long se = KanataSqlitePlugin.getAdmissionBarrierEpoch();
            KanataDurableWriterCoordinator.closeAdmission();
            long we = KanataDurableWriterCoordinator.getBarrierEpoch();
            KanataSqlitePlugin.drainAndRevokeAllInstances();
            KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
            try (var session = KanataDurableTxControl.openMigratedConversationSession(context, assets, master, se, we, () -> true)) {
                assertNotNull(session);
                var leaked = new java.util.concurrent.atomic.AtomicBoolean(false);
                assertThrows(Exception.class, () -> session.backupPinned(before.headRecord.recordDigest, "0".repeat(64),
                        (db, guard) -> { leaked.set(true); return null; }));
                assertFalse(leaked.get());
            }
            try (var session = KanataDurableTxControl.openMigratedConversationSession(context, assets, master, se, we, () -> true)) {
                assertNotNull(session);
                Object sourceRows = session.backupPinned(before.headRecord.recordDigest, sourceHash,
                        (db, guard) -> { guard.check(); return KanataP7NativeConversationQuery.read(db, queryCatalog, live); });
                assertEquals(sourceRows, decodedRows);
            }
        } finally {
            java.util.Arrays.fill(raw, (byte) 0);
            java.util.Arrays.fill(password, '\0');
            java.util.Arrays.fill(master, '\0');
        }
        assertEquals(sourceHash, KanataDurableTxControl.sha256FileHex(sourceDb));
        assertEquals(expectedHash, KanataDurableTxControl.sha256FileHex(file));
        assertEquals(before.headRecord.recordDigest, KanataDurableTxControl.probe(context, root, null, null).headRecord.recordDigest);
        assertThrows(KanataDurableTxControl.TxControlException.class, () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker = new android.os.Bundle();
        marker.putString("ordinaryBeforeRotationSettingsBackupColdPid", String.valueOf(Process.myPid()));
        marker.putString("ordinaryBeforeRotationSettingsBackupSemanticVerified", "true");
        instr.sendStatus(0, marker);
    }

}
