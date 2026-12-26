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
    // ActivityScenario.getState may briefly throw while DocumentsUI returns and
    // the activity lifecycle is still STARTED. Wait only for that exact transition;
    // don't swallow unrelated exceptions or accept anything except RESUMED.
    private static void awaitResumed(ActivityScenario<MainActivity> ui) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 60_000;
        for (;;) {
            try {
                if (ui.getState() == Lifecycle.State.RESUMED) return;
            } catch (NullPointerException transition) {
                if (transition.getMessage() == null
                        || !transition.getMessage().contains("due to the transition is incomplete")) throw transition;
            }
            if (SystemClock.elapsedRealtime() >= deadline)
                throw new AssertionError("P7_NATIVE_SETTINGS_ACTIVITY_RESUME_TIMEOUT");
            Thread.sleep(100);
        }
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
            KanataP7OrdinarySafFixtureDriver.openSharedSettings(ui);
            waitDom(ui, BUTTON + "&&!" + BUTTON + ".disabled");
            if (migrated) waitDom(ui, "document.querySelector('[data-test=p7-native-backup-import]')");
            assertEquals("true", eval(ui, "document.querySelector('input[type=password]')===null"));
            eval(ui, BUTTON + ".click()");
            enterDialog(BACKUP_PASSWORD);
            enterDialog(BACKUP_PASSWORD);
            enterDialog(master);
            filename = KanataP7OrdinarySafFixtureDriver.saveGeneratedBackup();
            awaitResumed(ui);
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
    @Test public void exportsFirstGenerationFromActualSettingsUi() throws Exception {
        var instr = InstrumentationRegistry.getInstrumentation();
        var context = instr.getTargetContext();
        var args = InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, instr.getContext());
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")), Process.myPid());
        boolean rotated="true".equals(args.getString("p7FreshRotatedBackup"));
        boolean restored=rotated||"true".equals(args.getString("p7FreshRestoredBackup"));
        boolean initial="true".equals(args.getString("p7FreshInitialRotation"));
        String master = rotated && "target".equals(args.getString("p7FreshRotationDirection"))?"原生改密🙂-fixture-only":"Synthetic-P7-ordinary-stage-4681";
        var root = KanataDurableTxControl.defaultControlRoot(context);
        if(rotated)KanataP7OrdinaryCapacitorChatTest.assertRotatedOrigin(root,initial);
        var before = KanataDurableTxControl.probe(context, root, null, null);
        assertEquals(rotated?"P7_ORDINARY_FIRSTGEN_ROTATION_FINALIZED_VETO":restored?"P7_ORDINARY_FIRSTGEN_RESTORE_FINALIZED_VETO":"P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        assertTrue(rotated?KanataDurableTxControl.isFreshRotatedBackupRehearsal(context,instr.getContext(),before):restored?KanataDurableTxControl.isFreshRestoredBackupRehearsal(context,instr.getContext(),before):
                KanataDurableTxControl.isOrdinaryActiveBackupRehearsal(context,instr.getContext(),before));
        assertEquals(!restored,KanataDurableTxControl.isPortableRestoreRehearsal(context,instr.getContext(),before));
        var selectedDb = KanataDurableTxControl.generationDbFile(root, before.headRecord.activeGenerationId);
        String selectedHash = KanataDurableTxControl.sha256FileHex(selectedDb);
        var preserved=rotated?captureRotatedOriginals(root,before,args.getString("p7FreshRotationOriginal")):java.util.Map.<java.io.File,String>of();
        String filename, refusedFilename;
        try (var ui = ActivityScenario.launch(MainActivity.class)) {
            waitDom(ui, BUTTON + "&&!" + BUTTON + ".disabled");
            if(restored)assertEquals("false",eval(ui,"Boolean(document.querySelector('[data-test=p7-native-backup-import]'))"));
            else waitDom(ui, "document.querySelector('[data-test=p7-native-backup-import]')");
            assertEquals("true", eval(ui, "document.querySelector('input[type=password]')===null"));
            // Refuse the wrong post-picker credential without writing the document.
            eval(ui, BUTTON + ".click()");
            enterDialog(BACKUP_PASSWORD);
            enterDialog(BACKUP_PASSWORD);
            enterDialog(master);
            refusedFilename = KanataP7OrdinarySafFixtureDriver.saveGeneratedBackup();
            awaitResumed(ui);
            enterDialog(rotated?("target".equals(args.getString("p7FreshRotationDirection"))?
                    "Synthetic-P7-ordinary-stage-4681":"原生改密🙂-fixture-only"):"wrong-fixture-password");
            waitDom(ui, STATUS + "&&" + STATUS + ".textContent.includes('备份未确认成功')");
            assertEquals(selectedHash, KanataDurableTxControl.sha256FileHex(selectedDb));
            waitDom(ui, BUTTON + "&&!" + BUTTON + ".disabled");
            eval(ui, BUTTON + ".click()");
            enterDialog(BACKUP_PASSWORD);
            enterDialog(BACKUP_PASSWORD);
            enterDialog(master);
            filename = KanataP7OrdinarySafFixtureDriver.saveGeneratedBackup();
            awaitResumed(ui);
            enterDialog(master);
            waitDom(ui, STATUS + "&&" + STATUS + ".textContent.includes('备份已导出，读回验证成功。')");
            assertEquals("true", eval(ui, "document.querySelector('input[type=password]')===null"));
        }
        var after = KanataDurableTxControl.probe(context, root, null, null);
        assertEquals(before.headRecord.recordDigest, after.headRecord.recordDigest);
        assertEquals(before.reasonCode, after.reasonCode);
        assertEquals(selectedHash, KanataDurableTxControl.sha256FileHex(selectedDb));
        assertNotEquals(refusedFilename, filename);
        assertThrows(KanataDurableTxControl.TxControlException.class, () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker = new android.os.Bundle();
        marker.putString("ordinaryFreshBackupPid", String.valueOf(Process.myPid()));
        if(rotated){
            KanataP7OrdinaryCapacitorChatTest.assertRotatedOrigin(root,initial);
            verifyRotatedOriginals(preserved);
            marker.putString("ordinaryFreshRotatedInitial",String.valueOf(initial));
            marker.putString("ordinaryFreshRotatedBackupUi","true");
        }
        else if(restored)marker.putString("ordinaryFreshRestoredBackupUi","true");
        marker.putString("ordinaryFreshExportFilename", filename);
        marker.putString("ordinaryFreshRefusedFilename", refusedFilename);
        instr.sendStatus(0, marker);
    }
    @Test public void freshGenerationRestoreActualSettingsPrepare() throws Exception {
        var instr=InstrumentationRegistry.getInstrumentation();
        var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        assertEquals("true",args.getString("p7DisposableOrdinaryEmulator"));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        var source=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String sourceHash=KanataDurableTxControl.sha256FileHex(source);
        char[] master="Synthetic-P7-ordinary-stage-4681".toCharArray();
        KanataDurableTxControl.ControlRecord prepared;
        try{
            prepared=KanataP7OrdinarySafFixtureDriver.importViaSettings(context,args.getString("p7ExportedFilename"),
                    BACKUP_PASSWORD,master,"P7_ORDINARY_FIRSTGEN_RESTORE_PREPARED_VETO");
        }finally{java.util.Arrays.fill(master,'\0');}
        assertEquals(KanataDurableTxControl.STATE_PREPARED,prepared.state);
        assertEquals(KanataDurableTxControl.DIR_NONE,prepared.decisionDirection);
        assertEquals(before.headRecord.activeGenerationId,prepared.activeGenerationId);
        assertEquals(sourceHash,KanataDurableTxControl.sha256FileHex(source));
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        String stage=KanataDurableTxControl.freshRestoreStageDigest(context,assets,prepared.recordDigest);
        assertTrue(stage.matches("[a-f0-9]{64}"));
        var marker=new android.os.Bundle();
        marker.putString("ordinaryFreshRestoreStagePid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryFreshRestoreStageDigest",stage);
        marker.putString("ordinaryFreshRestoreStageHead",prepared.recordDigest);
        marker.putString("ordinaryFreshRestoreStageOriginalGen",prepared.activeGenerationId);
        marker.putString("ordinaryFreshRestoreStageOriginalHash",sourceHash);
        marker.putString("ordinaryFreshRestoreActualSettingsPrepared","true");
        instr.sendStatus(0,marker);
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

    @Test public void firstGenerationSettingsExportColdSemanticReadback() throws Exception {
        var instr = InstrumentationRegistry.getInstrumentation();
        var args = InstrumentationRegistry.getArguments();
        var context = instr.getTargetContext();
        var assets = instr.getContext();
        assertEquals("true", args.getString("p7DisposableOrdinaryEmulator"));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")), Process.myPid());
        var root = KanataDurableTxControl.defaultControlRoot(context);
        boolean rotated="true".equals(args.getString("p7FreshRotatedBackup"));
        boolean restored=rotated||"true".equals(args.getString("p7FreshRestoredBackup"));
        boolean initial="true".equals(args.getString("p7FreshInitialRotation"));
        if(rotated)KanataP7OrdinaryCapacitorChatTest.assertRotatedOrigin(root,initial);
        var before = KanataDurableTxControl.probe(context, root, null, null);
        assertEquals(rotated?"P7_ORDINARY_FIRSTGEN_ROTATION_FINALIZED_VETO":restored?"P7_ORDINARY_FIRSTGEN_RESTORE_FINALIZED_VETO":"P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        assertTrue(rotated?KanataDurableTxControl.isFinalizedFreshRotationRehearsal(context,assets):restored?KanataDurableTxControl.isFinalizedFreshRestoreRehearsal(context,assets):KanataDurableTxControl.isActiveOrdinaryConversationRehearsal(context, assets));
        var sourceDb = KanataDurableTxControl.generationDbFile(root, before.headRecord.activeGenerationId);
        String sourceHash = KanataDurableTxControl.sha256FileHex(sourceDb);
        var preserved=rotated?captureRotatedOriginals(root,before,args.getString("p7FreshRotationOriginal")):java.util.Map.<java.io.File,String>of();
        var file = new java.io.File(context.getCacheDir(),rotated?"p7-fresh-rotated-export.kpb1":restored?"p7-fresh-restored-export.kpb1":"p7-fresh-export.kpb1");
        String expectedHash = args.getString("p7ExportedSha");
        assertTrue(expectedHash.matches("[0-9a-f]{64}"));
        assertEquals(expectedHash, KanataDurableTxControl.sha256FileHex(file));
        var dir = new java.io.File(context.getNoBackupFilesDir(),rotated?"p7-fresh-rotated-cold-decode":restored?"p7-fresh-restored-cold-decode":"p7-fresh-cold-decode");
        assertTrue(dir.mkdir());
        var work = new java.io.File(dir, "work");
        assertTrue(work.mkdir());
        var dbFile = new java.io.File(dir, "target.db");
        byte[] dek = new byte[32];
        new java.security.SecureRandom().nextBytes(dek);
        byte[] raw = KanataKeyEnvelope.rawSqlCipherKey(dek);
        java.util.Arrays.fill(dek, (byte) 0);
        char[] password = BACKUP_PASSWORD.toCharArray();
        char[] master = (rotated && "target".equals(args.getString("p7FreshRotationDirection"))?"原生改密🙂-fixture-only":"Synthetic-P7-ordinary-stage-4681").toCharArray();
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
            try (var in = assets.getAssets().open("kanata-p7-send-fixture.json")) {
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
                if(!restored)assertEquals(args.getString("p7DeferredBackupDigest"),KanataP7OrdinaryDeferredBackupTest.verify(db,true));
                if(restored){
                    String fullSource=args.getString("p7FreshRestoredFullSource"),fullReply=args.getString("p7FreshRestoredFullReply");
                    String turn;
                    try(var row=db.rawQuery("SELECT turn_id FROM messages WHERE world_id=? AND conversation_id=? AND id=?",
                            new Object[]{world,conversation,fullSource})){
                        assertTrue(row.moveToFirst());turn=row.getString(0);assertFalse(row.moveToNext());
                    }
                    try(var row=db.rawQuery("SELECT id FROM messages WHERE world_id=? AND conversation_id=? AND role='assistant' AND reply_to_message_id=?",
                            new Object[]{world,conversation,fullSource})){
                        assertTrue(row.moveToFirst());assertEquals(fullReply,row.getString(0));assertFalse(row.moveToNext());
                    }
                    try(var row=db.rawQuery("SELECT status,model,prompt_tokens,completion_tokens FROM usage_events WHERE world_id=? AND conversation_id=? AND turn_id=?",
                            new Object[]{world,conversation,turn})){
                        assertTrue(row.moveToFirst());assertEquals("succeeded",row.getString(0));
                        assertEquals("p7-offline-rehearsal",row.getString(1));assertEquals(12,row.getInt(2));assertEquals(4,row.getInt(3));assertFalse(row.moveToNext());
                    }
                }
                if(rotated){
                    String nativeMessage=args.getString("p7FreshRotationResumeMessage"),nativeReply=args.getString("p7FreshRotationResumeReply"),uiMessage=args.getString("p7FreshRotatedUiMessageId");
                    try(var row=db.rawQuery("SELECT id FROM messages WHERE world_id=? AND conversation_id=? AND id=? AND reply_to_message_id=?",
                            new Object[]{world,conversation,nativeReply,nativeMessage})){assertTrue(row.moveToFirst());assertFalse(row.moveToNext());}
                    try(var row=db.rawQuery("SELECT id FROM messages WHERE world_id=? AND conversation_id=? AND id=? AND content='Fresh rotated native UI message'",
                            new Object[]{world,conversation,uiMessage})){assertTrue(row.moveToFirst());assertFalse(row.moveToNext());}
                }
                String source = args.getString("p7FreshSyntheticUiSourceId");
                String reply = args.getString("p7FreshSyntheticUiReplyId");
                assertTrue(source.matches("[0-9a-f-]{36}"));
                assertTrue(reply.matches("[0-9a-f-]{36}"));
                var verified = KanataP7NativePrivateReply.verifyCold(
                        KanataP7NativeTurnSqlTransaction.observe(db, queryCatalog), () -> {}, world, conversation, source);
                assertEquals(reply, verified.messageId());
                try (var rows = db.rawQuery("SELECT id FROM messages WHERE world_id=? AND conversation_id=? AND role='user' AND content=?",
                        new Object[]{world, conversation, "首次建库原生界面合成回复来源"})) {
                    assertTrue(rows.moveToFirst()); assertEquals(source, rows.getString(0)); assertFalse(rows.moveToNext());
                }
            }
            KanataSqlitePlugin.closeAdmission();
            long se = KanataSqlitePlugin.getAdmissionBarrierEpoch();
            KanataDurableWriterCoordinator.closeAdmission();
            long we = KanataDurableWriterCoordinator.getBarrierEpoch();
            KanataSqlitePlugin.drainAndRevokeAllInstances();
            KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
            try (KanataDurableTxControl.NativeReplySession session = rotated?KanataDurableTxControl.openFreshRotatedConversationSession(context,assets,master,se,we,()->true,null,null):restored?
                    KanataDurableTxControl.openFreshRestoredConversationSession(context,assets,master,se,we,()->true):
                    KanataDurableTxControl.openOrdinaryActiveConversationSession(context, assets, master, se, we, () -> true)) {
                assertNotNull(session);
                var leaked = new java.util.concurrent.atomic.AtomicBoolean(false);
                assertThrows(Exception.class, () -> session.backupPinned(before.headRecord.recordDigest, "0".repeat(64),
                        (db, guard) -> { leaked.set(true); return null; }));
                assertFalse(leaked.get());
            }
            try (KanataDurableTxControl.NativeReplySession session = rotated?KanataDurableTxControl.openFreshRotatedConversationSession(context,assets,master,se,we,()->true,null,null):restored?
                    KanataDurableTxControl.openFreshRestoredConversationSession(context,assets,master,se,we,()->true):
                    KanataDurableTxControl.openOrdinaryActiveConversationSession(context, assets, master, se, we, () -> true)) {
                assertNotNull(session);
                Object sourceRows = session.backupPinned(before.headRecord.recordDigest, sourceHash,
                        (db, guard) -> {
                            guard.check();
                            if(!restored)assertEquals(args.getString("p7DeferredBackupDigest"),KanataP7OrdinaryDeferredBackupTest.verify(db,false));
                            return KanataP7NativeConversationQuery.read(db, queryCatalog, live);
                        });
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
        marker.putString("ordinaryFreshBackupColdPid", String.valueOf(Process.myPid()));
        marker.putString("ordinaryFreshBackupSemanticVerified", "true");
        if(rotated){
            KanataP7OrdinaryCapacitorChatTest.assertRotatedOrigin(root,initial);
            verifyRotatedOriginals(preserved);
            marker.putString("ordinaryFreshRotatedInitial",String.valueOf(initial));
            marker.putString("ordinaryFreshRotatedBackupColdVerified","true");
        }
        else if(restored)marker.putString("ordinaryFreshRestoredBackupColdVerified","true");
        instr.sendStatus(0, marker);
    }

    @Test public void repeatRestoredSettingsExportViaActualPicker()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        assertEquals("true",args.getString("p7DisposableOrdinaryEmulator"));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean rotatedTarget="target".equals(args.getString("p7FreshRotationDirection"));
        String master=rotatedTarget?"原生改密🙂-fixture-only":"Synthetic-P7-ordinary-stage-4681",wrong=rotatedTarget?"Synthetic-P7-ordinary-stage-4681":"原生改密🙂-fixture-only";
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_REPEAT_RESTORE_FINALIZED_VETO",before.reasonCode);
        assertEquals(args.getString("p7RepeatRestoreHead"),before.headRecord.recordDigest);
        assertEquals(args.getString("p7RepeatRestoreSelected"),before.headRecord.activeGenerationId);
        assertTrue(KanataDurableTxControl.isRepeatRestoredBackupRehearsal(context,assets,before));
        assertTrue(KanataDurableTxControl.isPortableBackupRehearsal(context,assets,before));
        assertFalse(KanataDurableTxControl.isPortableRestoreRehearsal(context,assets,before));
        var selected=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String selectedHash=KanataDurableTxControl.sha256FileHex(selected);
        var preserved=captureRepeatBackupOriginals(root,before,args);
        String filename,refusedFilename;
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            waitDom(ui,BUTTON+"&&!"+BUTTON+".disabled");
            assertEquals("false",eval(ui,"Boolean(document.querySelector('[data-test=p7-native-backup-import]'))"));
            assertEquals("true",eval(ui,"document.querySelector('input[type=password]')===null"));
            eval(ui,BUTTON+".click()");enterDialog(BACKUP_PASSWORD);enterDialog(BACKUP_PASSWORD);enterDialog(master);
            refusedFilename=KanataP7OrdinarySafFixtureDriver.saveGeneratedBackup();
            awaitResumed(ui);
            enterDialog(wrong);
            waitDom(ui,STATUS+"&&"+STATUS+".textContent.includes('备份未确认成功')");
            assertEquals(selectedHash,KanataDurableTxControl.sha256FileHex(selected));verifyRotatedOriginals(preserved);
            waitDom(ui,BUTTON+"&&!"+BUTTON+".disabled");
            eval(ui,BUTTON+".click()");enterDialog(BACKUP_PASSWORD);enterDialog(BACKUP_PASSWORD);enterDialog(master);
            filename=KanataP7OrdinarySafFixtureDriver.saveGeneratedBackup();
            awaitResumed(ui);enterDialog(master);
            waitDom(ui,STATUS+"&&"+STATUS+".textContent.includes('备份已导出，读回验证成功。')");
            assertEquals("true",eval(ui,"document.querySelector('input[type=password]')===null"));
        }
        var after=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals(before.reasonCode,after.reasonCode);assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);
        assertEquals(selectedHash,KanataDurableTxControl.sha256FileHex(selected));verifyRotatedOriginals(preserved);
        assertNotEquals(filename,refusedFilename);
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker=new android.os.Bundle();marker.putString("ordinaryRepeatExportPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryRepeatExportFilename",filename);marker.putString("ordinaryRepeatRefusedFilename",refusedFilename);
        marker.putString("ordinaryRepeatExportSelectedHash",selectedHash);marker.putString("ordinaryRepeatExportUiVerified","true");
        instr.sendStatus(0,marker);
    }

    private static java.util.Map<java.io.File,String> captureRepeatBackupOriginals(java.io.File root,
            KanataDurableTxControl.AuthoritativeState state,android.os.Bundle args)throws Exception{
        var preserved=new java.util.LinkedHashMap<>(captureRotatedOriginals(root,state,args.getString("p7FreshRotationSelected")));
        var source=KanataDurableTxControl.generationDbFile(root,args.getString("p7FreshRotationSelected"));
        assertEquals(args.getString("p7RepeatRestoreSourceHash"),preserved.get(source));
        var historical=new java.io.File(root,"ordinary-native-vault-selected-"+args.getString("p7FreshRotationExpectedHead"));
        var current=new java.io.File(root,"ordinary-native-vault-repeat-"+state.headRecord.recordDigest);
        String historicalRevision=args.getString("p7RepeatRestoreVaultDigest"),revision=args.getString("p7RepeatUiVaultRevision");
        var historicalFrame=new java.io.File(historical,"ordinary-native-vault-revision-"+historicalRevision+".v1");
        var frame=new java.io.File(current,"ordinary-native-vault-revision-"+revision+".v1");
        assertEquals(historicalRevision,KanataDurableTxControl.sha256FileHex(historicalFrame));
        assertEquals(revision,KanataDurableTxControl.sha256FileHex(frame));
        for(var file:new java.io.File[]{historicalFrame,frame,new java.io.File(historical,"ordinary-native-vault-revision-head.v1"),
                new java.io.File(current,"ordinary-native-vault-revision-head.v1"),new java.io.File(root,"ordinary-after-rotation-restore-resumed.v1")})
            preserved.put(file,KanataDurableTxControl.sha256FileHex(file));
        return preserved;
    }

    private static void assertRepeatBackupRow(net.zetetic.database.sqlcipher.SQLiteDatabase db,String world,String conversation,
            String id,String parent,String text,int count)throws Exception{
        assertNotNull(id);assertTrue(id.matches("[0-9a-f-]{36}"));
        try(var row=db.rawQuery("SELECT reply_to_message_id,content FROM messages WHERE world_id=? AND conversation_id=? AND id=?",new Object[]{world,conversation,id})){
            if(count==0){assertFalse(row.moveToFirst());return;}
            assertTrue(row.moveToFirst());
            if(parent!=null)assertEquals(parent,row.getString(0));
            if(text!=null)assertEquals(text,row.getString(1));
            assertFalse(row.moveToNext());
        }
    }

    @Test public void repeatRestoredSettingsExportIndependentSemanticReadback()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        assertEquals("true",args.getString("p7DisposableOrdinaryEmulator"));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_REPEAT_RESTORE_FINALIZED_VETO",before.reasonCode);
        assertEquals(args.getString("p7RepeatRestoreHead"),before.headRecord.recordDigest);
        assertEquals(args.getString("p7RepeatRestoreSelected"),before.headRecord.activeGenerationId);
        var selected=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String selectedHash=KanataDurableTxControl.sha256FileHex(selected);
        assertEquals(args.getString("p7RepeatExportSelectedHash"),selectedHash);
        var preserved=captureRepeatBackupOriginals(root,before,args);
        var file=new java.io.File(context.getCacheDir(),"p7-repeat-restored-export.kpb1");
        String fileHash=args.getString("p7ExportedSha");assertTrue(fileHash.matches("[0-9a-f]{64}"));
        assertEquals(fileHash,KanataDurableTxControl.sha256FileHex(file));
        var dir=new java.io.File(context.getNoBackupFilesDir(),"p7-repeat-restored-cold-decode");assertTrue(dir.mkdir());
        var work=new java.io.File(dir,"work");assertTrue(work.mkdir());var target=new java.io.File(dir,"target.db");
        byte[] dek=new byte[32];new java.security.SecureRandom().nextBytes(dek);
        byte[] raw=KanataKeyEnvelope.rawSqlCipherKey(dek);java.util.Arrays.fill(dek,(byte)0);
        char[] backup=BACKUP_PASSWORD.toCharArray(),master=("target".equals(args.getString("p7FreshRotationDirection"))?
                "原生改密🙂-fixture-only":"Synthetic-P7-ordinary-stage-4681").toCharArray();
        try{
            System.loadLibrary("sqlcipher");
            var catalog=KanataM6PortableCatalog.load(assets);
            try(var in=new java.io.FileInputStream(file)){
                var result=KanataM6SchemeCImporter.importBorrowedCredentialToIsolatedTarget(in,backup,catalog,work,target,raw,new java.util.concurrent.atomic.AtomicBoolean(false));
                assertEquals(50,result.footerVerifiers.size());assertTrue(result.totalBusinessRows>0);
            }
            org.json.JSONObject fixture,queryCatalog;
            try(var in=assets.getAssets().open("kanata-p7-send-fixture.json")){fixture=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));}
            try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){queryCatalog=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));}
            String world=fixture.getString("worldId"),conversation=fixture.getString("conversationId");
            var read=KanataP7NativeChatCommand.parse(java.util.Map.of("type","readConversation","worldId",world,"conversationId",conversation));
            Object decoded;
            try(var db=net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(target.getPath(),raw,null,
                    net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY|net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS,(unused,error)->{},null)){
                assertTrue(db.isReadOnly());decoded=KanataP7NativeConversationQuery.read(db,queryCatalog,read);
                assertRepeatBackupRow(db,world,conversation,args.getString("p7FreshRotatedUiMessageId"),null,"Fresh rotated native UI message",1);
                assertRepeatBackupRow(db,world,conversation,args.getString("p7FreshRotationResumeMessage"),null,null,1);
                assertRepeatBackupRow(db,world,conversation,args.getString("p7FreshRotationResumeReply"),args.getString("p7FreshRotationResumeMessage"),null,1);
                assertRepeatBackupRow(db,world,conversation,args.getString("p7RepeatRestoreSourceOnly"),null,null,
                        "target".equals(args.getString("p7RepeatRestoreDirection"))?0:1);
                assertRepeatBackupRow(db,world,conversation,args.getString("p7RepeatResumeMessage"),null,"再次恢复选中库后原生写入",1);
                assertRepeatBackupRow(db,world,conversation,args.getString("p7RepeatResumeReply"),args.getString("p7RepeatResumeMessage"),null,1);
                assertRepeatBackupRow(db,world,conversation,args.getString("p7RepeatUiMessage"),null,"再次恢复选中库后原生界面消息",1);
            }
            long[] epochs=closeWriters();
            try(var session=KanataDurableTxControl.openPortableBackupRehearsal(context,assets,before,master,epochs[0],epochs[1],()->true)){
                assertNotNull(session);var invoked=new java.util.concurrent.atomic.AtomicBoolean(false);
                assertThrows(Exception.class,()->session.backupPinned(before.headRecord.recordDigest,"0".repeat(64),(db,guard)->{invoked.set(true);return null;}));
                assertFalse(invoked.get());
            }
            try(var session=KanataDurableTxControl.openPortableBackupRehearsal(context,assets,before,master,epochs[0],epochs[1],()->true)){
                assertNotNull(session);
                Object live=session.backupPinned(before.headRecord.recordDigest,selectedHash,(db,guard)->{
                    guard.check();return KanataP7NativeConversationQuery.read(db,queryCatalog,read);
                });
                assertEquals(live,decoded);
            }
            // Password records are not exported by this chat-only KPB1 test.
            // They must stay unchanged in the currently selected native vault.
            assertTrue(KanataDurableTxControl.readFreshNativeVaultRehearsal(context,assets,master,epochs[0],epochs[1],()->true,before.headRecord.recordDigest,plain->{
                var records=new org.json.JSONObject(new String(plain,java.nio.charset.StandardCharsets.UTF_8)).getJSONArray("records");
                assertEquals(4,records.length());assertEquals("repeat-epoch-fixture-password",records.getJSONObject(0).getString("password"));
                assertEquals("repeat-ui-fixture-secret-not-real",records.getJSONObject(3).getString("password"));
            }));
        }finally{java.util.Arrays.fill(raw,(byte)0);java.util.Arrays.fill(backup,'\0');java.util.Arrays.fill(master,'\0');}
        assertEquals(selectedHash,KanataDurableTxControl.sha256FileHex(selected));assertEquals(fileHash,KanataDurableTxControl.sha256FileHex(file));
        verifyRotatedOriginals(preserved);
        assertEquals(before.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker=new android.os.Bundle();marker.putString("ordinaryRepeatExportColdPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryRepeatExportSemanticVerified","true");marker.putString("ordinaryRepeatExportColdFileHash",fileHash);
        marker.putString("ordinaryRepeatExportColdSelectedHash",selectedHash);instr.sendStatus(0,marker);
    }

    private static java.util.Map<java.io.File,String> captureRotatedOriginals(java.io.File root,
            KanataDurableTxControl.AuthoritativeState state,String original)throws Exception{
        assertNotNull(original);
        assertTrue(original.matches("gen-[0-9a-f-]{36}"));
        boolean target=KanataDurableTxControl.DIR_TARGET.equals(state.headRecord.decisionDirection);
        var other=target?state.headRecord.previousGeneration:state.headRecord.targetGeneration;
        assertNotEquals(state.headRecord.activeGenerationId,original);
        assertNotEquals(other.generationId,original);
        var source=KanataDurableTxControl.generationDbFile(root,original);
        var unused=KanataDurableTxControl.generationDbFile(root,other.generationId);
        return java.util.Map.of(source,KanataDurableTxControl.sha256FileHex(source),
                unused,KanataDurableTxControl.sha256FileHex(unused));
    }

    private static void verifyRotatedOriginals(java.util.Map<java.io.File,String> preserved)throws Exception{
        for(var entry:preserved.entrySet())
            assertEquals(entry.getValue(),KanataDurableTxControl.sha256FileHex(entry.getKey()));
    }

    private static final String AFTER_EXPORT = "原迁移恢复前新增，仅回退路径保留";
    private static final String AFTER_RESTORE = "原迁移恢复完成后原生写入";
    private static org.json.JSONObject fixture(android.content.Context assets) throws Exception {
        try (var in = assets.getAssets().open("kanata-p7-migrated-chat-fixture.json")) {
            return new org.json.JSONObject(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        }
    }
    private static long[] closeWriters() throws Exception {
        KanataSqlitePlugin.closeAdmission();
        long se = KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();
        long we = KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();
        KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        return new long[]{se, we};
    }
    private static KanataP7NativeChatCommand.Request message(org.json.JSONObject fixture, String text) throws Exception {
        return KanataP7NativeChatCommand.parse(java.util.Map.of("type", "sendMessage",
                "worldId", fixture.getString("worldId"), "conversationId", fixture.getString("conversationId"), "text", text));
    }
    private static void assertCount(net.zetetic.database.sqlcipher.SQLiteDatabase db, org.json.JSONObject fixture,
                                    String text, int count) throws Exception {
        try (var row = db.rawQuery("SELECT count(*) FROM messages WHERE world_id=? AND conversation_id=? AND content=?",
                new Object[]{fixture.getString("worldId"), fixture.getString("conversationId"), text})) {
            assertTrue(row.moveToFirst()); assertEquals(count, row.getInt(0)); assertFalse(row.moveToNext());
        }
    }
    @Test public void beforeRotationRestoreActualSettingsPrepare() throws Exception {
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
        var fixture = fixture(assets);
        char[] master = "字🙂-test-only".toCharArray();
        long[] epochs = closeWriters();
        try {
            try (var session = KanataDurableTxControl.openMigratedConversationSession(context, assets,
                    master, epochs[0], epochs[1], () -> true)) {
                assertNotNull(session);
                assertNotNull(session.execute(message(fixture, AFTER_EXPORT), null));
                session.backup((db, guard) -> { guard.check(); assertCount(db, fixture, AFTER_EXPORT, 1); return null; });
            }
            var source = KanataDurableTxControl.generationDbFile(root, before.headRecord.activeGenerationId);
            String hash = KanataDurableTxControl.sha256FileHex(source);
            boolean preHead = "true".equals(args.getString("p7RestorePreHead"));
            KanataDurableTxControl.ControlRecord prepared;
            if (preHead) {
                // Deliberate interruption of the shared native staging path,
                // using the exact document previously exported and cold-decoded.
                // This is not a simulated Settings OPEN callback.
                var backup = new java.io.File(context.getCacheDir(), "p7-before-rotation-export.kpb1");
                String expected = args.getString("p7ExportedSha");
                assertEquals(expected, KanataDurableTxControl.sha256FileHex(backup));
                var work = new java.io.File(context.getNoBackupFilesDir(), "p7-original-restore-interrupt-work");
                assertTrue(work.mkdir());
                var backupPassword = BACKUP_PASSWORD.toCharArray();
                try {
                    var catalog = KanataM6PortableCatalog.load(assets);
                    prepared = KanataDurableTxControl.prepareMigratedRestoreRehearsal(context, assets,
                            master, epochs[0], epochs[1], () -> true, new java.io.FileInputStream(backup),
                            backup.length(), expected, (input, target, raw) -> {
                                var decoded = KanataM6SchemeCImporter.importBorrowedCredentialToIsolatedTarget(
                                        input, backupPassword, catalog, work, target, raw,
                                        new java.util.concurrent.atomic.AtomicBoolean(false));
                                assertEquals(50, decoded.footerVerifiers.size());
                                return decoded.transcriptHex;
                            }, true, before.headRecord.recordDigest);
                } finally { java.util.Arrays.fill(backupPassword, '\0'); }
                assertEquals(before.headRecord.recordDigest, prepared.recordDigest);
                var pending = KanataDurableTxControl.probe(context, root, null, null);
                assertEquals("P7_MIGRATED_RESTORE_PREPARED_VETO", pending.reasonCode);
                assertEquals(before.headRecord.recordDigest, pending.headRecord.recordDigest);
                assertNull(KanataDurableTxControl.openRestoredConversationSession(context, assets,
                        master, epochs[0], epochs[1], () -> true));
            } else {
                prepared = KanataP7OrdinarySafFixtureDriver.importViaSettings(context,
                        args.getString("p7ExportedFilename"), BACKUP_PASSWORD, master);
                assertEquals(KanataDurableTxControl.STATE_PREPARED, prepared.state);
                assertEquals(KanataDurableTxControl.DIR_NONE, prepared.decisionDirection);
            }
            assertEquals(before.headRecord.activeGenerationId, prepared.activeGenerationId);
            assertEquals(hash, KanataDurableTxControl.sha256FileHex(source));
            var proof = new org.json.JSONObject().put("source", before.headRecord.activeGenerationId)
                    .put("hash", hash).put("prepared", prepared.recordDigest).put("preHead", preHead);
            try (var out = new java.io.FileOutputStream(new java.io.File(context.getNoBackupFilesDir(), "p7-before-rotation-restore-test.json"))) {
                out.write(proof.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)); out.getFD().sync();
            }
            assertThrows(KanataDurableTxControl.TxControlException.class, () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        } finally { java.util.Arrays.fill(master, '\0'); }
        var marker = new android.os.Bundle();
        marker.putString("ordinaryBeforeRotationRestorePreparedPid", String.valueOf(Process.myPid()));
        if ("true".equals(args.getString("p7RestorePreHead")))
            marker.putString("ordinaryBeforeRotationRestorePreHeadUnchanged", "true");
        instr.sendStatus(0, marker);
    }

    @Test public void beforeRotationRestoreDecisionAndColdReadback() throws Exception {
        var instr = InstrumentationRegistry.getInstrumentation();
        var args = InstrumentationRegistry.getArguments();
        var context = instr.getTargetContext();
        var assets = instr.getContext();
        assertEquals("true", args.getString("p7DisposableOrdinaryEmulator"));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")), Process.myPid());
        boolean rollback = "true".equals(args.getString("p7RestorePrevious"));
        String phase = args.getString("p7RestoreOriginalPhase");
        var root = KanataDurableTxControl.defaultControlRoot(context);
        var proof = new org.json.JSONObject(new String(java.nio.file.Files.readAllBytes(
                new java.io.File(context.getNoBackupFilesDir(), "p7-before-rotation-restore-test.json").toPath()),
                java.nio.charset.StandardCharsets.UTF_8));
        var source = KanataDurableTxControl.generationDbFile(root, proof.getString("source"));
        var fixture = fixture(assets);
        assertEquals(proof.getString("hash"), KanataDurableTxControl.sha256FileHex(source));
        var before = KanataDurableTxControl.probe(context, root, null, null);
        long[] epochs = closeWriters();
        char[] master = "字🙂-test-only".toCharArray(), wrong = "wrong-fixture".toCharArray();
        try {
            var live = (java.util.function.BooleanSupplier) () -> true;
            KanataDurableTxControl.ControlRecord outcome;
            switch (phase) {
                case "decide":
                    assertEquals("P7_MIGRATED_RESTORE_PREPARED_VETO", before.reasonCode);
                    assertEquals(proof.getString("prepared"), before.headRecord.recordDigest);
                    assertThrows(Exception.class, () -> KanataDurableTxControl.verifyPreparedMigratedRestoreRehearsal(
                            context, assets, wrong, epochs[0], epochs[1], live));
                    assertEquals(before.headRecord.recordDigest,
                            KanataDurableTxControl.probe(context, root, null, null).headRecord.recordDigest);
                    if (proof.getBoolean("preHead")) {
                        assertTrue(rollback);
                        assertNotEquals(KanataDurableTxControl.STATE_PREPARED, before.headRecord.state);
                        assertThrows(Exception.class, () -> KanataDurableTxControl.recoverMigratedRestorePreviousRehearsal(
                                context, assets, master, epochs[0], epochs[1], live));
                        var resumed = KanataDurableTxControl.verifyPreparedMigratedRestoreRehearsal(
                                context, assets, master, epochs[0], epochs[1], live);
                        assertEquals(KanataDurableTxControl.STATE_PREPARED, resumed.state);
                        assertEquals(KanataDurableTxControl.DIR_NONE, resumed.decisionDirection);
                        assertEquals(proof.getString("source"), resumed.activeGenerationId);
                        assertNotEquals(before.headRecord.recordDigest, resumed.recordDigest);
                        assertNull(KanataDurableTxControl.openRestoredConversationSession(context, assets,
                                master, epochs[0], epochs[1], live));
                        var resumedMarker = new android.os.Bundle();
                        resumedMarker.putString("ordinaryBeforeRotationRestoreColdPrepared", "true");
                        instr.sendStatus(0, resumedMarker);
                    }
                    if (rollback) outcome = KanataDurableTxControl.recoverMigratedRestorePreviousRehearsal(
                            context, assets, master, epochs[0], epochs[1], live);
                    else {
                        var confirmation = KanataDurableTxControl.offerMigratedRestoreTargetRehearsal(
                                context, assets, master, epochs[0], epochs[1], live);
                        outcome = KanataDurableTxControl.confirmMigratedRestoreTargetRehearsal(context, assets, master, confirmation);
                        assertThrows(Exception.class, () -> KanataDurableTxControl.confirmMigratedRestoreTargetRehearsal(context, assets, master, confirmation));
                    }
                    assertEquals(KanataDurableTxControl.STATE_DECISION, outcome.state);
                    break;
                case "verify":
                    assertEquals("P7_MIGRATED_RESTORE_DECIDED_VETO", before.reasonCode);
                    outcome = KanataDurableTxControl.verifyDecidedMigratedRestoreRehearsal(context, assets, master,
                            epochs[0], epochs[1], live, false);
                    assertEquals(KanataDurableTxControl.STATE_DECISION, outcome.state);
                    break;
                case "finalize":
                    assertEquals("P7_MIGRATED_RESTORE_DECIDED_VETO", before.reasonCode);
                    outcome = KanataDurableTxControl.verifyDecidedMigratedRestoreRehearsal(context, assets, master,
                            epochs[0], epochs[1], live, true);
                    assertEquals(KanataDurableTxControl.STATE_FINALIZED, outcome.state);
                    break;
                case "write": case "cold":
                    assertEquals("P7_MIGRATED_RESTORE_FINALIZED_VETO", before.reasonCode);
                    outcome = before.headRecord;
                    assertNull(KanataDurableTxControl.openRestoredConversationSession(context, assets, wrong, epochs[0], epochs[1], live));
                    try (var session = KanataDurableTxControl.openRestoredConversationSession(context, assets, master,
                            epochs[0], epochs[1], live)) {
                        assertNotNull(session);
                        session.backup((db, guard) -> {
                            guard.check(); assertCount(db, fixture, "完整应用界面回复专项来源", 1);
                            assertCount(db, fixture, "完整上下文离线模型回复", 1);
                            assertCount(db, fixture, AFTER_EXPORT, rollback ? 1 : 0);
                            assertCount(db, fixture, AFTER_RESTORE, "cold".equals(phase) ? 1 : 0);
                            return null;
                        });
                        if ("write".equals(phase)) {
                            assertNotNull(session.execute(message(fixture, AFTER_RESTORE), null));
                            session.backup((db, guard) -> { guard.check(); assertCount(db, fixture, AFTER_RESTORE, 1); return null; });
                        }
                    }
                    break;
                default: throw new AssertionError("unknown phase");
            }
            assertEquals(rollback ? KanataDurableTxControl.DIR_PREVIOUS : KanataDurableTxControl.DIR_TARGET, outcome.decisionDirection);
            assertEquals(proof.getString("hash"), KanataDurableTxControl.sha256FileHex(source));
            assertThrows(KanataDurableTxControl.TxControlException.class, () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        } finally { java.util.Arrays.fill(master, '\0'); java.util.Arrays.fill(wrong, '\0'); }
        var marker = new android.os.Bundle();
        marker.putString("ordinaryBeforeRotationRestorePhasePid", String.valueOf(Process.myPid()));
        marker.putString("ordinaryBeforeRotationRestorePhase", phase);
        instr.sendStatus(0, marker);
    }

}
