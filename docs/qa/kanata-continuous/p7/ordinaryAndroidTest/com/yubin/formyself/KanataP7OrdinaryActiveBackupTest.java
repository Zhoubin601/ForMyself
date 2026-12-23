package com.yubin.formyself;

import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Process;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Map;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class KanataP7OrdinaryActiveBackupTest {
    // Synthetic profile only; not ordinary production KPB1 or SAF authority.
    private static final String BACKUP_PASSWORD = "隔离备份🙂-fixture-only";
    private static final String MESSAGE = "ordinary-rotation-resumed-session-message";
    private static final String TEXT = "改密完成后恢复业务写入";
    private static final String AFTER_BACKUP_MESSAGE = "ordinary-post-backup-only-message";
    private static final String AFTER_BACKUP_TEXT = "备份之后才写入的消息";


    private static void guard(KanataP7NativeTurnWrite.Guard guard) throws IOException {
        try { guard.check(); }
        catch (Exception denied) { throw new IOException("P7_ACTIVE_BACKUP_REVOKED", denied); }
    }

    private static JSONObject asset(Context context, String path) throws Exception {
        try (var in = context.getAssets().open(path)) {
            return new JSONObject(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static byte[] targetKey() throws Exception {
        // Deterministic independent key ONLY for cross-process synthetic fixtures.
        byte[] dek = MessageDigest.getInstance("SHA-256").digest(
                "P7 ordinary active backup target fixture only".getBytes(StandardCharsets.UTF_8));
        try { return KanataKeyEnvelope.rawSqlCipherKey(dek); }
        finally { Arrays.fill(dek, (byte) 0); }
    }

    @SuppressWarnings("unchecked")
    private static void verifyMessage(Object reply) {
        Map<String,Object> response = (Map<String,Object>) reply;
        assertEquals("OK", response.get("state"));
        var data = (Map<String,Object>) response.get("data");
        var rows = (List<Map<String,Object>>) data.get("messages");
        assertEquals(1L, rows.stream().filter(row -> MESSAGE.equals(row.get("id"))
                && TEXT.equals(row.get("text"))).count());
    }

    @Test public void ordinaryActiveBackupRoundTrip() throws Exception {
        var instr = InstrumentationRegistry.getInstrumentation();
        var args = InstrumentationRegistry.getArguments();
        var assets = instr.getContext();
        var context = instr.getTargetContext();
        assertEquals("true", args.getString("p7DisposableOrdinaryEmulator"));
        assertTrue(BuildConfig.DEBUG);
        assertFalse(BuildConfig.KANATA_M2_SYNTHETIC);
        assertFalse(BuildConfig.KANATA_P7_SYNTHETIC);
        assertEquals(34, Build.VERSION.SDK_INT);
        assertTrue(Build.PRODUCT.startsWith("sdk_gphone"));
        assertTrue("ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE));
        assertEquals("com.yubin.formyself", context.getPackageName());
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")), Process.myPid());
        boolean rollback = "true".equals(args.getString("p7MigratedRotationRollback"));
        String phase = args.getString("p7ActiveBackupPhase");
        assertTrue(List.of("export", "import", "cold").contains(phase));
        char[] password = (rollback ? "字🙂-test-only" : "轮换🙂-next-only").toCharArray();
        char[] wrong = (rollback ? "轮换🙂-next-only" : "字🙂-test-only").toCharArray();
        var root = KanataDurableTxControl.defaultControlRoot(context);
        var before = KanataDurableTxControl.probe(context, root, null, null);
        assertTrue(before.blocked);
        assertEquals("P7_MIGRATED_ROTATION_FINALIZED_VETO", before.reasonCode);
        var chosen = rollback ? before.headRecord.previousGeneration : before.headRecord.targetGeneration;
        var unchosen = rollback ? before.headRecord.targetGeneration : before.headRecord.previousGeneration;
        assertEquals(chosen.generationId, before.headRecord.activeGenerationId);
        var live = KanataDurableTxControl.generationDbFile(root, chosen.generationId);
        var other = KanataDurableTxControl.generationDbFile(root, unchosen.generationId);
        String liveHash = KanataDurableTxControl.sha256FileHex(live);
        String otherHash = KanataDurableTxControl.sha256FileHex(other);
        var legacy = context.getFilesDir().toPath().resolve("formyself/kanata-v1.enc");
        String legacyHash = KanataDurableTxControl.sha256FileHex(legacy.toFile());
        File dir = new File(context.getNoBackupFilesDir(), "ordinary-p7-active-backup-rehearsal");
        if (phase.equals("export")) assertTrue(dir.mkdir());
        else assertTrue(dir.isDirectory());
        File backup = new File(dir, "current.kpb1"), receipt = new File(dir, "export.json");
        File target = new File(dir, "unpublished-restored.db");
        var fixture = asset(assets, "kanata-p7-migrated-chat-fixture.json");
        var scope = KanataP7NativeChatCommand.parse(Map.of("type", "readConversation",
                "worldId", fixture.getString("worldId"), "conversationId", fixture.getString("conversationId")));
        var catalog = KanataM6PortableCatalog.load(assets);
        var queryCatalog = asset(context, "kanata-sqlite-catalog.json");
        var cancelled = new AtomicBoolean(false);
        var foreground = new AtomicBoolean(true);
        KanataSqlitePlugin.closeAdmission();
        long sqliteEpoch = KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();
        long writerEpoch = KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();
        KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        try {
            assertNull(KanataDurableTxControl.openRotatedConversationSession(context, assets, wrong,
                    sqliteEpoch, writerEpoch, foreground::get));
            try (var session = KanataDurableTxControl.openRotatedConversationSession(context, assets, password,
                    sqliteEpoch, writerEpoch, foreground::get)) {
                assertNotNull(session);
                Object expected = session.execute(scope, null);
                verifyMessage(expected);
                if (phase.equals("export")) {
                    assertFalse(backup.exists());
                    assertFalse(target.exists());
                    char[] backupCredential = BACKUP_PASSWORD.toCharArray();
                    KanataM6SchemeCExporter.ExportMetrics metrics;
                    try {
                        byte[] a = KanataM6PortableCrypto.encodeStrictPasswordUtf8(BACKUP_PASSWORD);
                        byte[] b = KanataM6PortableCrypto.encodeStrictBorrowedPasswordUtf8(backupCredential);
                        try { assertArrayEquals(a, b); }
                        finally { Arrays.fill(a, (byte) 0); Arrays.fill(b, (byte) 0); }
                        metrics = KanataP7OrdinaryPortableRehearsalCodec.export(context, assets, session,
                                backupCredential, dir, backup, cancelled);
                    } finally { Arrays.fill(backupCredential, '\0'); }
                    assertEquals("COMMITTED", metrics.commitState);
                    assertEquals(50, metrics.verifiers.size());
                    assertTrue(metrics.finalFileBytes > 0);
                    assertEquals(metrics.packageSha256Hex, KanataDurableTxControl.sha256FileHex(backup));
                    var json = new JSONObject().put("hash", metrics.packageSha256Hex)
                            .put("transcript", metrics.transcriptHex).put("head", before.headRecord.recordDigest)
                            .put("chosenDb", liveHash);
                    try (var output = new java.io.FileOutputStream(receipt)) {
                        output.write(json.toString().getBytes(StandardCharsets.UTF_8));
                        output.getFD().sync();
                    }
                    KanataM6SchemeCExporter.fsyncDirectoryStrict(dir);
                    assertEquals(expected, session.execute(scope, null));
                } else {
                    var exported = new JSONObject(new String(Files.readAllBytes(receipt.toPath()), StandardCharsets.UTF_8));
                    assertEquals(exported.getString("hash"), KanataDurableTxControl.sha256FileHex(backup));
                    assertEquals(exported.getString("head"), before.headRecord.recordDigest);
                    assertEquals(exported.getString("chosenDb"), liveHash);
                    byte[] raw = targetKey();
                    try {
                        if (phase.equals("import")) {
                            assertFalse(target.exists());
                            File work = new File(dir, "import-work");
                            assertTrue(work.mkdir());
                            try (var input = new FileInputStream(backup)) {
                                var refused = assertThrows(KanataM6PortableCrypto.PortableException.class,
                                        () -> KanataM6SchemeCImporter.importAndVerifyToIsolatedTarget(input, "wrong-fixture-backup-password",
                                                catalog, work, target, raw, cancelled));
                                assertEquals(KanataM6PortableCrypto.ERR_AUTH_FAILED, refused.code);
                            }
                            assertFalse(target.exists());
                            try (var input = new FileInputStream(backup)) {
                                var result = KanataM6SchemeCImporter.importAndVerifyToIsolatedTarget(input, BACKUP_PASSWORD,
                                        catalog, work, target, raw, cancelled);
                                assertEquals(exported.getString("transcript"), result.transcriptHex);
                                assertEquals(50, result.footerVerifiers.size());
                                assertTrue(result.totalBusinessRows > 0);
                            }
                        }
                        assertTrue(target.isFile());
                        try (var db = SQLiteDatabase.openDatabase(target.getPath(), raw, null,
                                SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                                (unused, error) -> {}, null)) {
                            assertTrue(db.isReadOnly());
                            Object readback = KanataP7NativeConversationQuery.read(db, queryCatalog, scope);
                            verifyMessage(readback);
                            assertEquals(expected, readback);
                        }
                    } finally { Arrays.fill(raw, (byte) 0); }
                }
            }
            if (!rollback && phase.equals("export")) {
                var exported = new JSONObject(new String(Files.readAllBytes(receipt.toPath()), StandardCharsets.UTF_8));
                String filename = KanataP7OrdinarySafFixtureDriver.export(backup, exported.getString("hash"),
                        liveHash, before.headRecord, password, wrong, sqliteEpoch, writerEpoch);
                exported.put("safFilename", filename);
                try (var output = new java.io.FileOutputStream(receipt)) {
                    output.write(exported.toString().getBytes(StandardCharsets.UTF_8));
                    output.getFD().sync();
                }
                KanataM6SchemeCExporter.fsyncDirectoryStrict(dir);
                var saf = new Bundle();
                saf.putString("ordinaryActiveBackupSafVerifiedPid", Integer.toString(Process.myPid()));
                instr.sendStatus(0, saf);
            }
        } finally {
            foreground.set(false);
            Arrays.fill(password, '\0');
            Arrays.fill(wrong, '\0');
        }
        var after = KanataDurableTxControl.probe(context, root, null, null);
        assertTrue(after.blocked);
        assertEquals(before.headRecord.recordDigest, after.headRecord.recordDigest);
        assertEquals(liveHash, KanataDurableTxControl.sha256FileHex(live));
        assertEquals(otherHash, KanataDurableTxControl.sha256FileHex(other));
        assertEquals(legacyHash, KanataDurableTxControl.sha256FileHex(legacy.toFile()));
        assertThrows(KanataDurableTxControl.TxControlException.class,
                () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker = new Bundle();
        marker.putString("ordinaryActiveBackup" + Character.toUpperCase(phase.charAt(0))
                + phase.substring(1) + "Pid", Integer.toString(Process.myPid()));
        instr.sendStatus(0, marker);
    }
    @Test public void ordinaryActiveBackupNativeStage() throws Exception {
        var instr = InstrumentationRegistry.getInstrumentation();
        var args = InstrumentationRegistry.getArguments();
        var assets = instr.getContext();
        var context = instr.getTargetContext();
        assertEquals("true", args.getString("p7DisposableOrdinaryEmulator"));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")), Process.myPid());
        boolean rollback = "true".equals(args.getString("p7MigratedRotationRollback"));
        boolean cold = "stageCold".equals(args.getString("p7ActiveBackupPhase"));
        char[] password = (rollback ? "字🙂-test-only" : "轮换🙂-next-only").toCharArray();
        char[] wrong = (rollback ? "轮换🙂-next-only" : "字🙂-test-only").toCharArray();
        var root = KanataDurableTxControl.defaultControlRoot(context);
        var before = KanataDurableTxControl.probe(context, root, null, null);
        assertTrue(before.blocked);
        assertEquals(cold ? "P7_MIGRATED_RESTORE_PREPARED_VETO" : "P7_MIGRATED_ROTATION_FINALIZED_VETO", before.reasonCode);
        String active = before.headRecord.activeGenerationId;
        File live = KanataDurableTxControl.generationDbFile(root, active);
        String liveHash = KanataDurableTxControl.sha256FileHex(live);
        String liveEnvHash = KanataDurableTxControl.sha256FileHex(KanataDurableTxControl.generationEnvelopeFile(root, active));
        File dir = new File(context.getNoBackupFilesDir(), "ordinary-p7-active-backup-rehearsal");
        File backup = new File(dir, "current.kpb1"), receipt = new File(dir, "export.json");
        var exported = new JSONObject(new String(Files.readAllBytes(receipt.toPath()), StandardCharsets.UTF_8));
        assertEquals(exported.getString("hash"), KanataDurableTxControl.sha256FileHex(backup));
        if (cold) assertNotEquals(exported.getString("chosenDb"), liveHash);
        else assertEquals(exported.getString("chosenDb"), liveHash);
        var foreground = new AtomicBoolean(true);
        KanataSqlitePlugin.closeAdmission();
        long sqliteEpoch = KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();
        long writerEpoch = KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();
        KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        try {
            if (!cold) {
                // Make PREVIOUS and TARGET observably different. A later live
                // message must survive rollback, but must not appear in a
                // restored snapshot made before that write.
                var fixture = asset(assets, "kanata-p7-migrated-chat-fixture.json");
                var scope = KanataP7NativeChatCommand.parse(Map.of("type", "readConversation",
                        "worldId", fixture.getString("worldId"), "conversationId", fixture.getString("conversationId")));
                var turn = new KanataP7NativeTurnWrite.Turn(fixture.getString("worldId"), fixture.getString("conversationId"),
                        fixture.getLong("conversationRevision"), fixture.getString("senderId"), fixture.getString("senderName"),
                        AFTER_BACKUP_MESSAGE, 1, false, AFTER_BACKUP_TEXT, "ordinary-after-backup-turn",
                        System.currentTimeMillis(), null, null, null);
                try (var session = KanataDurableTxControl.openRotatedConversationSession(context, assets,
                        password, sqliteEpoch, writerEpoch, foreground::get)) {
                    assertNotNull(session);
                    assertAfterBackupMessage(session.execute(scope, null), false);
                    assertNotNull(session.execute(null, turn));
                    assertAfterBackupMessage(session.execute(scope, null), true);
                }
                liveHash = KanataDurableTxControl.sha256FileHex(live);
                assertNotEquals(exported.getString("chosenDb"), liveHash);
                var catalog = KanataM6PortableCatalog.load(assets);
                var cancelled = new AtomicBoolean(false);
                KanataDurableTxControl.MigratedRestoreDecoder decode = (source, target, key) -> {
                    File work = new File(dir, "native-restore-work");
                    assertTrue(work.mkdir());
                    char[] backupCredential = BACKUP_PASSWORD.toCharArray();
                    KanataM6SchemeCImporter.ImportResult decoded;
                    try { decoded = KanataP7OrdinaryPortableRehearsalCodec.decode(context, assets, source,
                            backupCredential, work, target, key, cancelled); }
                    finally { Arrays.fill(backupCredential, '\0'); }
                    assertEquals(50, decoded.footerVerifiers.size());
                    assertEquals(exported.getString("transcript"), decoded.transcriptHex);
                    return decoded.transcriptHex;
                };
                assertThrows(IOException.class, () -> KanataDurableTxControl.prepareMigratedRestoreRehearsal(
                        context, assets, wrong, sqliteEpoch, writerEpoch, foreground::get,
                        new FileInputStream(backup), backup.length(), exported.getString("hash"), decode, rollback));
                // TARGET uses the real system OPEN_DOCUMENT callback and native
                // reauthentication; PREVIOUS retains the prior interrupted-head fixture.
                var staged = rollback
                        ? KanataDurableTxControl.prepareMigratedRestoreRehearsal(context, assets,
                            password, sqliteEpoch, writerEpoch, foreground::get,
                            new FileInputStream(backup), backup.length(), exported.getString("hash"), decode, true)
                        : KanataP7OrdinarySafFixtureDriver.importViaSettings(context, exported.getString("safFilename"),
                            BACKUP_PASSWORD, password);
                if (!rollback) {
                    // The actual native probe authenticated the exact staged
                    // envelope and HEAD; independently compare the recorded
                    // ciphertext identity with the earlier verified CREATE.
                    var envelope = new JSONObject(new String(Files.readAllBytes(
                            new File(root, "ordinary-migrated-restore-stage.v1").toPath()), StandardCharsets.UTF_8));
                    var body = new JSONObject(new String(android.util.Base64.decode(
                            envelope.getString("canonical"), android.util.Base64.NO_WRAP), StandardCharsets.UTF_8));
                    assertEquals(exported.getString("hash"), body.getString("backupHash"));
                    assertEquals(exported.getString("transcript"), body.getString("transcript"));
                    var saf = new Bundle();
                    saf.putString("ordinaryActiveRestoreSafStagePid", Integer.toString(Process.myPid()));
                    instr.sendStatus(0, saf);
                }
                if (rollback) {
                    assertEquals(before.headRecord.recordDigest, staged.recordDigest);
                } else {
                    assertEquals(KanataDurableTxControl.STATE_PREPARED, staged.state);
                    assertEquals(KanataDurableTxControl.DIR_NONE, staged.decisionDirection);
                    assertEquals(active, staged.activeGenerationId);
                }
            } else {
                assertThrows(IOException.class, () -> KanataDurableTxControl.verifyPreparedMigratedRestoreRehearsal(
                        context, assets, wrong, sqliteEpoch, writerEpoch, foreground::get));
                var staged = KanataDurableTxControl.verifyPreparedMigratedRestoreRehearsal(context, assets,
                        password, sqliteEpoch, writerEpoch, foreground::get);
                assertEquals(KanataDurableTxControl.STATE_PREPARED, staged.state);
                assertEquals(KanataDurableTxControl.DIR_NONE, staged.decisionDirection);
                assertEquals(active, staged.activeGenerationId);
                assertNotEquals(staged.previousGeneration.generationId, staged.targetGeneration.generationId);
                assertEquals(liveHash, staged.previousGeneration.dbSha256Hex);
                assertNotEquals(liveEnvHash, staged.targetGeneration.envelopeSha256Hex);
                var target = KanataDurableTxControl.generationDbFile(root, staged.targetGeneration.generationId);
                var env = KanataKeyEnvelope.readHeader(new android.util.AtomicFile(
                        KanataDurableTxControl.generationEnvelopeFile(root, staged.targetGeneration.generationId)));
                byte[] kek = null, dek = null, raw = null;
                try {
                    kek = KanataP7NativeCredentialKdf.derive(password, env.getString("salt"));
                    dek = KanataKeyEnvelope.unwrap(kek, env);
                    raw = KanataKeyEnvelope.rawSqlCipherKey(dek);
                    var fixture = asset(assets, "kanata-p7-migrated-chat-fixture.json");
                    var scope = KanataP7NativeChatCommand.parse(Map.of("type", "readConversation",
                            "worldId", fixture.getString("worldId"), "conversationId", fixture.getString("conversationId")));
                    try (var db = SQLiteDatabase.openDatabase(target.getPath(), raw, null,
                            SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS, (unused, error) -> {}, null)) {
                        Object readback = KanataP7NativeConversationQuery.read(db, asset(context, "kanata-sqlite-catalog.json"), scope);
                        verifyMessage(readback);
                        assertAfterBackupMessage(readback, false);
                    }
                } finally {
                    for (var secret : new byte[][] {kek, dek, raw}) if (secret != null) Arrays.fill(secret, (byte) 0);
                }
                var replay = KanataDurableTxControl.verifyPreparedMigratedRestoreRehearsal(context, assets,
                        password, sqliteEpoch, writerEpoch, foreground::get);
                assertEquals(staged.recordDigest, replay.recordDigest);
            }
        } finally {
            foreground.set(false);
            Arrays.fill(password, '\0');
            Arrays.fill(wrong, '\0');
        }
        var after = KanataDurableTxControl.probe(context, root, null, null);
        assertTrue(after.blocked);
        assertEquals("P7_MIGRATED_RESTORE_PREPARED_VETO", after.reasonCode);
        assertEquals(active, after.headRecord.activeGenerationId);
        assertEquals(liveHash, KanataDurableTxControl.sha256FileHex(live));
        assertEquals(liveEnvHash, KanataDurableTxControl.sha256FileHex(KanataDurableTxControl.generationEnvelopeFile(root, active)));
        assertThrows(KanataDurableTxControl.TxControlException.class, () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker = new Bundle();
        marker.putString(cold ? "ordinaryActiveRestoreStageColdPid" : "ordinaryActiveRestoreStagePid", Integer.toString(Process.myPid()));
        instr.sendStatus(0, marker);
    }

    @SuppressWarnings("unchecked")
    private static void assertAfterBackupMessage(Object result, boolean expected) {
        verifyMessage(result);
        Map<String,Object> response = (Map<String,Object>) result;
        var data = (Map<String,Object>) response.get("data");
        var rows = (List<Map<String,Object>>) data.get("messages");
        assertEquals(expected ? 1L : 0L, rows.stream().filter(row -> AFTER_BACKUP_MESSAGE.equals(row.get("id"))
                && AFTER_BACKUP_TEXT.equals(row.get("text"))).count());
    }

    @Test public void ordinaryActiveRestoreDecisionRecovery() throws Exception {
        var instr = InstrumentationRegistry.getInstrumentation();
        var args = InstrumentationRegistry.getArguments();
        var assets = instr.getContext();
        var context = instr.getTargetContext();
        assertEquals("true", args.getString("p7DisposableOrdinaryEmulator"));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")), Process.myPid());
        boolean rollback = "true".equals(args.getString("p7MigratedRotationRollback"));
        String phase = args.getString("p7ActiveBackupPhase");
        assertTrue(List.of("decide", "verify", "finalize", "readback").contains(phase));
        char[] password = (rollback ? "字🙂-test-only" : "轮换🙂-next-only").toCharArray();
        char[] wrong = (rollback ? "轮换🙂-next-only" : "字🙂-test-only").toCharArray();
        var root = KanataDurableTxControl.defaultControlRoot(context);
        var before = KanataDurableTxControl.probe(context, root, null, null);
        assertTrue(before.blocked);
        assertEquals(phase.equals("decide") ? "P7_MIGRATED_RESTORE_PREPARED_VETO"
                : phase.equals("readback") ? "P7_MIGRATED_RESTORE_FINALIZED_VETO" : "P7_MIGRATED_RESTORE_DECIDED_VETO", before.reasonCode);
        var previous = before.headRecord.previousGeneration;
        var target = before.headRecord.targetGeneration;
        var selected = rollback ? previous : target;
        String previousHash = KanataDurableTxControl.sha256FileHex(KanataDurableTxControl.generationDbFile(root, previous.generationId));
        String targetHash = KanataDurableTxControl.sha256FileHex(KanataDurableTxControl.generationDbFile(root, target.generationId));
        assertEquals(previous.dbSha256Hex, previousHash);
        assertEquals(target.dbSha256Hex, targetHash);
        assertNotEquals(previousHash, targetHash);
        var fixture = asset(assets, "kanata-p7-migrated-chat-fixture.json");
        var scope = KanataP7NativeChatCommand.parse(Map.of("type", "readConversation",
                "worldId", fixture.getString("worldId"), "conversationId", fixture.getString("conversationId")));
        var foreground = new AtomicBoolean(true);
        KanataSqlitePlugin.closeAdmission();
        long sqliteEpoch = KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();
        long writerEpoch = KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();
        KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        String direction = rollback ? KanataDurableTxControl.DIR_PREVIOUS : KanataDurableTxControl.DIR_TARGET;
        KanataDurableTxControl.ControlRecord result;
        try {
            switch (phase) {
                case "decide":
                    assertThrows(IOException.class, () -> KanataDurableTxControl.confirmMigratedRestoreTargetRehearsal(context, assets, password, null));
                    assertThrows(IOException.class, () -> KanataDurableTxControl.recoverMigratedRestorePreviousRehearsal(
                            context, assets, wrong, sqliteEpoch, writerEpoch, foreground::get));
                    assertThrows(IOException.class, () -> KanataDurableTxControl.offerMigratedRestoreTargetRehearsal(
                            context, assets, wrong, sqliteEpoch, writerEpoch, foreground::get));
                    // Revocation consumes the offer and cannot choose the target.
                    var revoked = new AtomicBoolean(true);
                    var stale = KanataDurableTxControl.offerMigratedRestoreTargetRehearsal(context, assets,
                            password, sqliteEpoch, writerEpoch, revoked::get);
                    revoked.set(false);
                    assertThrows(IOException.class, () -> KanataDurableTxControl.confirmMigratedRestoreTargetRehearsal(context, assets, password, stale));
                    revoked.set(true);
                    assertThrows(IOException.class, () -> KanataDurableTxControl.confirmMigratedRestoreTargetRehearsal(context, assets, password, stale));
                    assertEquals(before.headRecord.recordDigest, KanataDurableTxControl.probe(context, root, null, null).headRecord.recordDigest);
                    if (rollback) {
                        result = KanataDurableTxControl.recoverMigratedRestorePreviousRehearsal(context, assets,
                                password, sqliteEpoch, writerEpoch, foreground::get);
                    } else {
                        result = KanataP7OrdinaryRecoveryUiDriver.selectTarget(context, before.headRecord, wrong, password);
                        var nativeDecision = new Bundle();
                        nativeDecision.putString("ordinaryActiveRestoreNativeDecisionUiPid", Integer.toString(Process.myPid()));
                        instr.sendStatus(0, nativeDecision);
                    }
                    assertEquals(KanataDurableTxControl.STATE_DECISION, result.state);
                    long decisionSqliteEpoch = KanataSqlitePlugin.getAdmissionBarrierEpoch();
                    long decisionWriterEpoch = KanataDurableWriterCoordinator.getBarrierEpoch();
                    assertThrows(IOException.class, () -> KanataDurableTxControl.verifyDecidedMigratedRestoreRehearsal(
                            context, assets, password, decisionSqliteEpoch, decisionWriterEpoch, foreground::get, true));
                    assertThrows(IOException.class, () -> KanataDurableTxControl.readFinalizedMigratedRestoreRehearsal(
                            context, assets, password, decisionSqliteEpoch, decisionWriterEpoch, foreground::get, scope));
                    break;
                case "verify":
                    assertThrows(IOException.class, () -> KanataDurableTxControl.verifyDecidedMigratedRestoreRehearsal(
                            context, assets, wrong, sqliteEpoch, writerEpoch, foreground::get, false));
                    assertThrows(IOException.class, () -> KanataDurableTxControl.verifyDecidedMigratedRestoreRehearsal(
                            context, assets, password, sqliteEpoch, writerEpoch, foreground::get, true));
                    result = KanataDurableTxControl.verifyDecidedMigratedRestoreRehearsal(context, assets, password,
                            sqliteEpoch, writerEpoch, foreground::get, false);
                    assertEquals(before.headRecord.recordDigest, result.recordDigest);
                    assertEquals(KanataDurableTxControl.STATE_DECISION, result.state);
                    break;
                case "finalize":
                    assertThrows(IOException.class, () -> KanataDurableTxControl.verifyDecidedMigratedRestoreRehearsal(
                            context, assets, wrong, sqliteEpoch, writerEpoch, foreground::get, true));
                    result = KanataDurableTxControl.verifyDecidedMigratedRestoreRehearsal(context, assets, password,
                            sqliteEpoch, writerEpoch, foreground::get, true);
                    assertEquals(KanataDurableTxControl.STATE_FINALIZED, result.state);
                    break;
                default:
                    assertThrows(IOException.class, () -> KanataDurableTxControl.readFinalizedMigratedRestoreRehearsal(
                            context, assets, wrong, sqliteEpoch, writerEpoch, foreground::get, scope));
                    Object actual = KanataDurableTxControl.readFinalizedMigratedRestoreRehearsal(context, assets, password,
                            sqliteEpoch, writerEpoch, foreground::get, scope);
                    assertAfterBackupMessage(actual, rollback);
                    result = KanataDurableTxControl.verifyDecidedMigratedRestoreRehearsal(context, assets, password,
                            sqliteEpoch, writerEpoch, foreground::get, true);
                    assertEquals(before.headRecord.recordDigest, result.recordDigest);
                    assertEquals(KanataDurableTxControl.STATE_FINALIZED, result.state);
                    break;
            }
            // Once a direction is durable no new confirmation/recovery can change it.
            long currentSqliteEpoch = KanataSqlitePlugin.getAdmissionBarrierEpoch();
            long currentWriterEpoch = KanataDurableWriterCoordinator.getBarrierEpoch();
            assertThrows(IOException.class, () -> KanataDurableTxControl.offerMigratedRestoreTargetRehearsal(
                    context, assets, password, currentSqliteEpoch, currentWriterEpoch, foreground::get));
            assertThrows(IOException.class, () -> KanataDurableTxControl.recoverMigratedRestorePreviousRehearsal(
                    context, assets, password, currentSqliteEpoch, currentWriterEpoch, foreground::get));
            assertEquals(direction, result.decisionDirection);
            assertEquals(selected.generationId, result.activeGenerationId);
            assertEquals(previousHash, KanataDurableTxControl.sha256FileHex(KanataDurableTxControl.generationDbFile(root, previous.generationId)));
            assertEquals(targetHash, KanataDurableTxControl.sha256FileHex(KanataDurableTxControl.generationDbFile(root, target.generationId)));
            var after = KanataDurableTxControl.probe(context, root, null, null);
            assertTrue(after.blocked);
            assertEquals(result.recordDigest, after.headRecord.recordDigest);
            assertEquals(phase.equals("finalize") || phase.equals("readback") ? "P7_MIGRATED_RESTORE_FINALIZED_VETO" : "P7_MIGRATED_RESTORE_DECIDED_VETO", after.reasonCode);
            assertThrows(KanataDurableTxControl.TxControlException.class, () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        } finally {
            foreground.set(false);
            Arrays.fill(password, '\0');
            Arrays.fill(wrong, '\0');
        }
        var marker = new Bundle();
        marker.putString("ordinaryActiveRestore" + Character.toUpperCase(phase.charAt(0)) + phase.substring(1) + "Pid",
                Integer.toString(Process.myPid()));
        instr.sendStatus(0, marker);
    }

}
