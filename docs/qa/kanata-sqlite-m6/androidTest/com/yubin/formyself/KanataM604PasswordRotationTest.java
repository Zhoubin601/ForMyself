package com.yubin.formyself;

import android.content.Context;
import android.os.Debug;
import android.os.SystemClock;
import android.util.AtomicFile;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.FixMethodOrder;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.MethodSorters;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.UUID;

import static org.junit.Assert.*;

/**
 * M6-04 Native Master Password & Local KEK Rotation Verification Suite:
 * - Same-DEK KEK rewrap invariant (DEK_before == DEK_after, fresh salt/nonce, unchanged DB SHA-256 & Schema 005)
 * - Dual-slot Native recovery verifier (stage -> DECISION(target) -> switch -> FINALIZED -> cleanup)
 * - Wrong password, pre-DECISION rollback, pre-FINALIZED cleanup rejection, duplicate finalize/cleanup idempotency
 * - 100k synthetic SQLCipher dataset full rotation benchmark (threshold <= 120s, Android RSS <= 512 MiB)
 */
@RunWith(AndroidJUnit4.class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
public class KanataM604PasswordRotationTest {
    private static final String TAG = "KanataM604";
    private static final String BENCH_TAG = "KanataM604Bench";
    private static final String OLD_PW = "M604-Old-Master-Pass-2026!";
    private static final String NEW_PW = "M604-New-Master-Pass-2027#";
    private static final String THIRD_PW = "M604-Third-Master-Pass-2028$";

    private Context ctx;
    private File testRoot;
    private File controlRoot;
    private String hmacAlias;
    private String aeadAlias;
    private KanataM6PortableCatalog catalog;

    @Before
    public void setUp() throws Exception {
        ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        System.loadLibrary("sqlcipher");
        catalog = KanataM6PortableCatalog.load(ctx);
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        testRoot = new File(ctx.getNoBackupFilesDir(), "m604-rot-" + suffix);
        assertTrue(testRoot.mkdirs() || testRoot.isDirectory());
        controlRoot = new File(testRoot, "tx-control");
        hmacAlias = "com.yubin.formyself.m604.hmac." + suffix;
        aeadAlias = "com.yubin.formyself.m604.aead." + suffix;
        KanataM6RestoreBridgePlugin.setTestControlRootOverride(controlRoot);
    }

    @After
    public void tearDown() {
        KanataM6RestoreBridgePlugin.setTestControlRootOverride(null);
        KanataDurableWriterCoordinator.resetForSyntheticTest();
        KanataSqlitePlugin.resetAdmissionForSyntheticTest();
        deleteKeystoreAliasQuiet(hmacAlias);
        deleteKeystoreAliasQuiet(aeadAlias);
        deleteRecursive(testRoot);
    }

    private KanataDurableTxControl.AuthoritativeState initSeededControlRoot(int messageCount) throws Exception {
        KanataDurableTxControl.KeyBackend kb = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        KanataDurableTxControl.GenerationRegistration gen0 =
                KanataM6GenerationStore.createInitialGenerationWithPopulator(
                        controlRoot,
                        "gen-init-" + UUID.randomUUID().toString().substring(0, 6),
                        OLD_PW,
                        (dbFile, rawKey) -> KanataM6SyntheticDataset.populateUniformDataset(
                                dbFile, rawKey, catalog, messageCount));
        KanataM6GenerationStore.installRecoveryVerifier(controlRoot, OLD_PW);
        return KanataDurableTxControl.initializeControlRoot(
                ctx, controlRoot, hmacAlias, aeadAlias, gen0.generationId, gen0, kb, KanataDurableTxControl.FaultInjector.NONE);
    }

    private static long readProcStatusKiB(String fieldName) {
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/self/status"))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith(fieldName + ":")) {
                    String num = line.replaceAll("[^0-9]", "");
                    if (!num.isEmpty()) return Long.parseLong(num);
                }
            }
        } catch (Exception ignored) {}
        return -1L;
    }

    @Test
    public void m604_01_sameDekRewrapAndVerifierDualSlot() throws Exception {
        KanataDurableTxControl.KeyBackend kb = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        KanataDurableTxControl.AuthoritativeState init = initSeededControlRoot(50);
        String gen0Id = init.headRecord.activeGenerationId;
        KanataM6GenerationStore.ActiveGenerationHealth beforeHealth =
                KanataM6GenerationStore.openAndVerifyGeneration(controlRoot, gen0Id, OLD_PW);
        JSONObject prevEnvHeader = KanataKeyEnvelope.readHeader(
                new AtomicFile(KanataDurableTxControl.generationEnvelopeFile(controlRoot, gen0Id)));

        String txnId = "rot-m604-01";
        String ownerId = "m604-test-owner";

        // 1) GATE
        KanataDurableTxControl.ControlRecord gated = KanataM6RestoreBridgePlugin.executeBeginRotationGateAndDrain(
                ctx, controlRoot, txnId, ownerId, init.headRecord.epoch + 1L,
                init.headRecord.sequence, init.headRecord.recordDigest,
                Arrays.asList("passwords", "chat", "auth", "kanata-sqlite"),
                kb, KanataDurableTxControl.FaultInjector.NONE);
        assertEquals(KanataDurableTxControl.STATE_GATE, gated.state);
        assertEquals(KanataDurableWriterCoordinator.AdmissionState.CLOSED,
                KanataDurableWriterCoordinator.getAdmissionState());

        // 2) PREPARED (same-DEK rewrap + dual-slot recovery verifier)
        JSONObject prep = KanataM6RestoreBridgePlugin.executePrepareRotationTransaction(
                ctx, controlRoot, gated.txnId, ownerId, gated.epoch,
                gated.sequence, gated.recordDigest, OLD_PW, NEW_PW,
                "{\"participants\":[\"passwords\",\"chat\",\"auth\",\"kanata-sqlite\"]}",
                kb, KanataDurableTxControl.FaultInjector.NONE);
        String targetGenId = prep.getString("targetGenerationId");
        assertNotEquals(gen0Id, targetGenId);
        assertEquals(beforeHealth.dekFingerprintHex, prep.getString("dekFingerprintBefore"));
        assertEquals(prep.getString("dekFingerprintBefore"), prep.getString("dekFingerprintAfter"));
        assertEquals(beforeHealth.dbSha256Hex, prep.getString("dbSha256Hex"));

        // Fresh salt & nonce must never reuse previous envelope salt or nonce.
        JSONObject targetEnvHeader = KanataKeyEnvelope.readHeader(
                new AtomicFile(KanataDurableTxControl.generationEnvelopeFile(controlRoot, targetGenId)));
        assertNotEquals(prevEnvHeader.getString("salt"), targetEnvHeader.getString("salt"));
        assertNotEquals(prevEnvHeader.getString("nonce"), targetEnvHeader.getString("nonce"));
        assertNotEquals(prevEnvHeader.getString("ciphertext"), targetEnvHeader.getString("ciphertext"));

        // Previous slot & primary recovery verifier remain completely untouched before DECISION!
        assertTrue(KanataM6GenerationStore.verifyRecoveryPassword(controlRoot, OLD_PW));
        assertFalse(KanataM6GenerationStore.verifyRecoveryPassword(controlRoot, NEW_PW));
        assertTrue(KanataM6GenerationStore.verifyTargetRecoveryPassword(controlRoot, gated.txnId, NEW_PW));
        assertTrue(KanataDurableTxControl.generationDbFile(controlRoot, gen0Id).isFile());

        // Cleanup before FINALIZED MUST be strictly refused!
        try {
            KanataM6RestoreBridgePlugin.executeCleanupRotationRetired(ctx, controlRoot, txnId, "target", kb);
            fail("Expected cleanup before FINALIZED to be rejected");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("ROTATION_CLEANUP_BEFORE_FINALIZED", expected.code);
        }

        // 3) DECISION(target) — single irreversible linearization point
        KanataDurableTxControl.ControlRecord decided = KanataM6RestoreBridgePlugin.executeCommitRotationDecision(
                ctx, controlRoot, txnId, ownerId, gated.epoch,
                prep.getLong("sequence"), prep.getString("recordDigest"),
                prep.getString("preparedDigest"), KanataDurableTxControl.DIR_TARGET,
                OLD_PW, kb, KanataDurableTxControl.FaultInjector.NONE);
        assertEquals(KanataDurableTxControl.STATE_DECISION, decided.state);
        assertEquals(KanataDurableTxControl.DIR_TARGET, decided.decisionDirection);
        assertEquals(targetGenId, decided.activeGenerationId);

        // 4) APPLY target (promote recovery verifier + verify target generation & record receipt)
        JSONObject applied = KanataM6RestoreBridgePlugin.executeApplyRotationTarget(
                ctx, controlRoot, txnId, ownerId, decided.epoch, NEW_PW,
                kb, KanataDurableTxControl.FaultInjector.NONE);
        assertTrue(applied.getBoolean("applied"));
        assertTrue(KanataM6GenerationStore.verifyRecoveryPassword(controlRoot, NEW_PW));
        assertFalse(KanataM6GenerationStore.verifyRecoveryPassword(controlRoot, OLD_PW));

        // 5) FINALIZED + duplicate finalize idempotency
        JSONObject fin1 = KanataM6RestoreBridgePlugin.executeFinalizeRotationTransaction(
                ctx, controlRoot, txnId, ownerId, decided.epoch,
                decided.sequence, decided.recordDigest, decided.preparedDigest,
                NEW_PW, kb, KanataDurableTxControl.FaultInjector.NONE);
        assertTrue(fin1.getBoolean("finalized"));
        assertFalse(fin1.getBoolean("alreadyFinalized"));
        assertEquals(KanataDurableWriterCoordinator.AdmissionState.OPEN,
                KanataDurableWriterCoordinator.getAdmissionState());

        JSONObject fin2 = KanataM6RestoreBridgePlugin.executeFinalizeRotationTransaction(
                ctx, controlRoot, txnId, ownerId, decided.epoch,
                decided.sequence, decided.recordDigest, decided.preparedDigest,
                NEW_PW, kb, KanataDurableTxControl.FaultInjector.NONE);
        assertTrue(fin2.getBoolean("finalized"));
        assertTrue(fin2.getBoolean("alreadyFinalized"));

        // 6) CLEANUP + duplicate cleanup idempotency (old slot retired ONLY after FINALIZED)
        assertTrue(KanataDurableTxControl.generationDir(controlRoot, gen0Id).exists());
        JSONObject cln1 = KanataM6RestoreBridgePlugin.executeCleanupRotationRetired(ctx, controlRoot, txnId, "target", kb);
        assertTrue(cln1.getBoolean("cleaned"));
        assertTrue(cln1.getBoolean("retiredGenerationRemoved"));
        assertFalse(KanataDurableTxControl.generationDir(controlRoot, gen0Id).exists());

        JSONObject cln2 = KanataM6RestoreBridgePlugin.executeCleanupRotationRetired(ctx, controlRoot, txnId, "target", kb);
        assertTrue(cln2.getBoolean("cleaned"));
        assertFalse(cln2.getBoolean("retiredGenerationRemoved"));

        // 7) Independent active generation verification with NEW_PW vs rejection with OLD_PW
        KanataM6GenerationStore.ActiveGenerationHealth afterHealth =
                KanataM6GenerationStore.openAuthoritativeActiveGeneration(ctx, controlRoot, NEW_PW, kb);
        assertEquals(targetGenId, afterHealth.activeGenerationId);
        assertEquals(beforeHealth.dekFingerprintHex, afterHealth.dekFingerprintHex);
        assertEquals(beforeHealth.dbSha256Hex, afterHealth.dbSha256Hex);
        assertEquals(beforeHealth.messageCount, afterHealth.messageCount);
        assertTrue(afterHealth.integrityOk && afterHealth.cipherIntegrityOk && afterHealth.foreignKeysOk);

        try {
            KanataM6GenerationStore.openAuthoritativeActiveGeneration(ctx, controlRoot, OLD_PW, kb);
            fail("Old password must be rejected after rotation");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("UNLOCK_FAILED", expected.code);
        }

        Log.i(TAG, "M604_01_SAME_DEK_REWRAP=" + new JSONObject()
                .put("status", "PASS")
                .put("dekBefore", beforeHealth.dekFingerprintHex)
                .put("dekAfter", afterHealth.dekFingerprintHex)
                .put("dbShaMatches", beforeHealth.dbSha256Hex.equals(afterHealth.dbSha256Hex))
                .put("messageCount", afterHealth.messageCount)
                .toString());
    }

    @Test
    public void m604_02_wrongPasswordAndPreDecisionFailureRollback() throws Exception {
        KanataDurableTxControl.KeyBackend kb = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        KanataDurableTxControl.AuthoritativeState init = initSeededControlRoot(25);
        String gen0Id = init.headRecord.activeGenerationId;

        // Case A: Wrong old password rejected in PREPARE, cold-start recovery converges back to previous cleanly.
        KanataDurableTxControl.ControlRecord gated = KanataM6RestoreBridgePlugin.executeBeginRotationGateAndDrain(
                ctx, controlRoot, "rot-wrong-pw", "owner-wrong-pw", init.headRecord.epoch + 1L,
                init.headRecord.sequence, init.headRecord.recordDigest,
                Arrays.asList("passwords", "chat", "auth", "kanata-sqlite"),
                kb, KanataDurableTxControl.FaultInjector.NONE);
        try {
            KanataM6RestoreBridgePlugin.executePrepareRotationTransaction(
                    ctx, controlRoot, gated.txnId, gated.ownerId, gated.epoch,
                    gated.sequence, gated.recordDigest, "Wrong-Old-Password!", NEW_PW,
                    "{}", kb, KanataDurableTxControl.FaultInjector.NONE);
            fail("Wrong old password must fail");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("AUTH_FAILED", expected.code);
        }

        JSONObject recA = KanataM6RestoreBridgePlugin.executeRecoverRotationAuthoritative(
                ctx, controlRoot, OLD_PW, "recover-wrong-pw", kb);
        assertTrue(recA.getBoolean("recovered"));
        assertEquals("previous", recA.getString("convergedDirection"));
        assertEquals(gen0Id, recA.getString("activeGenerationId"));

        // Case B: Injected SQLite envelope write failure in PREPARE cleans staged target & keeps gen0 untouched.
        KanataDurableTxControl.AuthoritativeState afterA = KanataDurableTxControl.probe(
                ctx, controlRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
        KanataDurableTxControl.ControlRecord gatedB = KanataM6RestoreBridgePlugin.executeBeginRotationGateAndDrain(
                ctx, controlRoot, "rot-env-fail", "owner-env-fail", afterA.headRecord.epoch + 1L,
                afterA.headRecord.sequence, afterA.headRecord.recordDigest,
                Arrays.asList("passwords", "chat", "auth", "kanata-sqlite"),
                kb, KanataDurableTxControl.FaultInjector.NONE);
        try {
            KanataM6RestoreBridgePlugin.executePrepareRotationTransaction(
                    ctx, controlRoot, gatedB.txnId, gatedB.ownerId, gatedB.epoch,
                    gatedB.sequence, gatedB.recordDigest, OLD_PW, NEW_PW,
                    "{}", kb, new KanataDurableTxControl.FaultInjector() {
                        @Override
                        public void beforeFileWrite(String targetLabel) throws IOException {
                            if ("rotation-envelope".equals(targetLabel)) {
                                throw new IOException("INJECTED_ROTATION_ENVELOPE_WRITE_FAILED");
                            }
                        }
                    });
            fail("Expected injected envelope failure");
        } catch (IOException expected) {
            assertTrue(expected.getMessage() != null && expected.getMessage().contains("INJECTED_ROTATION_ENVELOPE_WRITE_FAILED"));
        }
        JSONObject recB = KanataM6RestoreBridgePlugin.executeRecoverRotationAuthoritative(
                ctx, controlRoot, OLD_PW, "recover-env-fail", kb);
        assertEquals("previous", recB.getString("convergedDirection"));
        assertEquals(gen0Id, recB.getString("activeGenerationId"));

        // Case C: Injected Native recovery verifier write failure in PREPARE cleans staged SQLite target & rolls back cleanly.
        KanataDurableTxControl.AuthoritativeState afterB = KanataDurableTxControl.probe(
                ctx, controlRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
        KanataDurableTxControl.ControlRecord gatedC = KanataM6RestoreBridgePlugin.executeBeginRotationGateAndDrain(
                ctx, controlRoot, "rot-rv-fail", "owner-rv-fail", afterB.headRecord.epoch + 1L,
                afterB.headRecord.sequence, afterB.headRecord.recordDigest,
                Arrays.asList("auth", "passwords", "chat", "kanata-sqlite"),
                kb, KanataDurableTxControl.FaultInjector.NONE);
        try {
            KanataM6RestoreBridgePlugin.executePrepareRotationTransaction(
                    ctx, controlRoot, gatedC.txnId, gatedC.ownerId, gatedC.epoch,
                    gatedC.sequence, gatedC.recordDigest, OLD_PW, NEW_PW,
                    "{}", kb, new KanataDurableTxControl.FaultInjector() {
                        @Override
                        public void beforeFileWrite(String targetLabel) throws IOException {
                            if ("recovery-verifier-target".equals(targetLabel)) {
                                throw new IOException("INJECTED_RECOVERY_VERIFIER_WRITE_FAILED");
                            }
                        }
                    });
            fail("Expected injected recovery verifier failure");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertNotNull(expected.code);
            assertFalse(expected.code.isEmpty());
        }
        JSONObject recC = KanataM6RestoreBridgePlugin.executeRecoverRotationAuthoritative(
                ctx, controlRoot, OLD_PW, "recover-rv-fail", kb);
        assertEquals("previous", recC.getString("convergedDirection"));
        assertEquals(gen0Id, recC.getString("activeGenerationId"));
        assertTrue(KanataM6GenerationStore.verifyRecoveryPassword(controlRoot, OLD_PW));
        KanataM6GenerationStore.ActiveGenerationHealth health =
                KanataM6GenerationStore.openAuthoritativeActiveGeneration(ctx, controlRoot, OLD_PW, kb);
        assertEquals(25L, health.messageCount);

        Log.i(TAG, "M604_02_PRE_DECISION_ROLLBACK=" + new JSONObject()
                .put("status", "PASS")
                .put("activeGenerationId", health.activeGenerationId)
                .put("messageCount", health.messageCount)
                .toString());
    }

    @Test
    public void m604_04_nonEmptyWalSnapshotPreservesPreviousGenerationAndCommittedPages() throws Exception {
        KanataDurableTxControl.KeyBackend kb = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        KanataDurableTxControl.AuthoritativeState init = initSeededControlRoot(50);
        String previousId = init.headRecord.activeGenerationId;
        File previousDb = KanataDurableTxControl.generationDbFile(controlRoot, previousId);
        File previousWal = new File(previousDb.getPath() + "-wal");
        android.database.sqlite.SQLiteDatabase previous = null;
        android.database.sqlite.SQLiteDatabase target = null;
        try {
            previous = KanataM6GenerationStore.openGenerationForWalTest(controlRoot, previousId, OLD_PW);
            previous.execSQL("PRAGMA journal_mode=WAL");
            previous.execSQL("PRAGMA wal_autocheckpoint=0");
            previous.beginTransaction();
            try {
                previous.execSQL("UPDATE messages SET content = content || ' [M604-WAL-COMMITTED]' WHERE rowid = (SELECT MIN(rowid) FROM messages)");
                previous.setTransactionSuccessful();
            } finally {
                previous.endTransaction();
            }
            assertTrue("fixture must retain a non-empty committed WAL", previousWal.isFile() && previousWal.length() > 0L);
            String previousDbSha = KanataDurableTxControl.sha256FileHex(previousDb);
            String previousWalSha = KanataDurableTxControl.sha256FileHex(previousWal);

            KanataDurableTxControl.ControlRecord gated = KanataM6RestoreBridgePlugin.executeBeginRotationGateAndDrain(
                    ctx, controlRoot, "rot-m604-wal", "m604-wal-owner", init.headRecord.epoch + 1L,
                    init.headRecord.sequence, init.headRecord.recordDigest,
                    Arrays.asList("auth", "passwords", "chat", "kanata-sqlite"),
                    kb, KanataDurableTxControl.FaultInjector.NONE);
            assertEquals(KanataDurableTxControl.STATE_GATE, gated.state);
            assertEquals(previousDbSha, KanataDurableTxControl.sha256FileHex(previousDb));
            assertEquals(previousWalSha, KanataDurableTxControl.sha256FileHex(previousWal));

            JSONObject prepared = KanataM6RestoreBridgePlugin.executePrepareRotationTransaction(
                    ctx, controlRoot, gated.txnId, "m604-wal-owner", gated.epoch,
                    gated.sequence, gated.recordDigest, OLD_PW, NEW_PW,
                    "{\"participants\":[\"auth\",\"passwords\",\"chat\",\"kanata-sqlite\"]}",
                    kb, KanataDurableTxControl.FaultInjector.NONE);
            String targetId = prepared.getString("targetGenerationId");
            File targetDb = KanataDurableTxControl.generationDbFile(controlRoot, targetId);
            File targetWal = new File(targetDb.getPath() + "-wal");
            assertEquals(previousDbSha, KanataDurableTxControl.sha256FileHex(targetDb));
            assertTrue(targetWal.isFile() && targetWal.length() > 0L);
            assertEquals(previousWalSha, KanataDurableTxControl.sha256FileHex(targetWal));
            assertEquals(previousDbSha, KanataDurableTxControl.sha256FileHex(previousDb));
            assertEquals(previousWalSha, KanataDurableTxControl.sha256FileHex(previousWal));

            KanataDurableTxControl.AuthoritativeState afterPrepare = KanataDurableTxControl.probe(
                    ctx, controlRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
            KanataDurableTxControl.verifyGenerationMaterialsOnDisk(controlRoot, afterPrepare.headRecord.targetGeneration);
            KanataM6GenerationStore.ActiveGenerationHealth health =
                    KanataM6GenerationStore.openAndVerifyGeneration(controlRoot, targetId, NEW_PW);
            assertEquals(50L, health.messageCount);

            target = KanataM6GenerationStore.openGenerationForWalTest(controlRoot, targetId, NEW_PW);
            try (android.database.Cursor c = target.rawQuery("SELECT content FROM messages ORDER BY created_at ASC LIMIT 1", null)) {
                assertTrue(c.moveToFirst());
                assertTrue("committed WAL page must be visible in the target generation",
                        c.getString(0).contains("[M604-WAL-COMMITTED]"));
            }
            assertEquals("Previous Generation primary DB must remain byte-identical", previousDbSha,
                    KanataDurableTxControl.sha256FileHex(previousDb));
            assertEquals("Previous Generation WAL must remain byte-identical", previousWalSha,
                    KanataDurableTxControl.sha256FileHex(previousWal));
            Log.i(TAG, "M604_WAL_SNAPSHOT=" + new JSONObject()
                    .put("status", "PASS")
                    .put("previousDbSha256", previousDbSha)
                    .put("previousWalSha256", previousWalSha)
                    .put("targetDbSha256", KanataDurableTxControl.sha256FileHex(targetDb))
                    .put("targetWalSha256", KanataDurableTxControl.sha256FileHex(targetWal))
                    .put("messageCount", health.messageCount)
                    .toString());
        } finally {
            if (target != null) target.close();
            if (previous != null) previous.close();
        }
    }

    @Test
    public void m604_03_100kSyntheticDatasetRotationPerformanceBenchmark() throws Exception {
        KanataDurableTxControl.KeyBackend kb = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        KanataDurableTxControl.AuthoritativeState init = initSeededControlRoot(100_000);
        KanataM6GenerationStore.ActiveGenerationHealth baselineHealth =
                KanataM6GenerationStore.openAuthoritativeActiveGeneration(ctx, controlRoot, OLD_PW, kb);
        assertEquals(100_000L, baselineHealth.messageCount);

        // Cold run: OLD_PW -> NEW_PW
        JSONObject coldSample = runTimedRotation("cold", init, OLD_PW, NEW_PW, kb);
        // Warm run: NEW_PW -> THIRD_PW
        KanataDurableTxControl.AuthoritativeState afterCold = KanataDurableTxControl.probe(
                ctx, controlRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
        JSONObject warmSample = runTimedRotation("warm", afterCold, NEW_PW, THIRD_PW, kb);

        KanataM6GenerationStore.ActiveGenerationHealth finalHealth =
                KanataM6GenerationStore.openAuthoritativeActiveGeneration(ctx, controlRoot, THIRD_PW, kb);
        assertEquals(100_000L, finalHealth.messageCount);
        assertEquals(baselineHealth.dekFingerprintHex, finalHealth.dekFingerprintHex);
        assertEquals(baselineHealth.dbSha256Hex, finalHealth.dbSha256Hex);

        long coldMs = coldSample.getLong("totalMs");
        long warmMs = warmSample.getLong("totalMs");
        long peakRssKiB = Math.max(coldSample.getLong("peakRssKiB"), warmSample.getLong("peakRssKiB"));

        JSONObject summary = new JSONObject()
                .put("scaleMessages", 100_000)
                .put("thresholdMs", 120_000)
                .put("rssThresholdKiB", 524_288)
                .put("cold", coldSample)
                .put("warm", warmSample)
                .put("dekFingerprintUnchanged", baselineHealth.dekFingerprintHex.equals(finalHealth.dekFingerprintHex))
                .put("dbShaUnchanged", baselineHealth.dbSha256Hex.equals(finalHealth.dbSha256Hex))
                .put("status", (coldMs <= 120_000L && warmMs <= 120_000L && peakRssKiB <= 524_288L) ? "PASS" : "FAIL");
        Log.i(BENCH_TAG, "M604_100K_ROTATION_BENCH=" + summary.toString());

        assertTrue("Cold 100k rotation exceeded 120s: " + coldMs + "ms", coldMs <= 120_000L);
        assertTrue("Warm 100k rotation exceeded 120s: " + warmMs + "ms", warmMs <= 120_000L);
        assertTrue("Failed to read Android VmHWM/VmRSS from /proc/self/status", peakRssKiB > 0L);
        assertTrue("Android peak RSS exceeded 512 MiB: " + peakRssKiB + " KiB", peakRssKiB <= 524_288L);
    }

    @Test
    public void m604_04_exclusiveTxWriteChannelBlocksOrdinaryAndForgedWhilePermittingBoundRotationTx() throws Exception {
        KanataDurableTxControl.KeyBackend kb = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        KanataDurableTxControl.AuthoritativeState init = initSeededControlRoot(20);
        KanataDurableTxControl.ControlRecord gated = KanataM6RestoreBridgePlugin.executeBeginRotationGateAndDrain(
                ctx, controlRoot, "rot-excl-1", "owner-excl-1", init.headRecord.epoch + 1L,
                init.headRecord.sequence, init.headRecord.recordDigest,
                Arrays.asList("auth", "passwords", "chat", "kanata-sqlite"),
                kb, KanataDurableTxControl.FaultInjector.NONE);

        // 1) Ordinary fenced SharedPreferences write MUST be rejected while Native admission is CLOSED.
        try {
            KanataDurableWriterCoordinator.commitSharedPreferencesUnderFence(
                    ctx, controlRoot, "ordinary-blocked", "M604ExclTestPrefs", false,
                    editor -> editor.putString("k", "should-fail"));
            fail("Ordinary fenced write must be blocked in STATE_GATE");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("RESTORE_RECOVERY_REQUIRED", expected.code);
        }

        // 2) Forged / wrong-owner / stale-epoch exclusiveTx MUST be rejected by AndroidKeyStore HMAC capability binding.
        try {
            KanataDurableWriterCoordinator.commitSharedPreferencesForExclusiveTx(
                    ctx, controlRoot, gated.txnId, "wrong-owner", gated.epoch,
                    "forged-owner", "M604ExclTestPrefs", false,
                    editor -> editor.putString("k", "forged"));
            fail("Forged owner exclusiveTx must be rejected");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("RECOVERY_CAPABILITY_BINDING_FAILED", expected.code);
        }
        try {
            KanataDurableWriterCoordinator.commitSharedPreferencesForExclusiveTx(
                    ctx, controlRoot, gated.txnId, gated.ownerId, gated.epoch - 1L,
                    "stale-epoch", "M604ExclTestPrefs", false,
                    editor -> editor.putString("k", "stale"));
            fail("Stale epoch exclusiveTx must be rejected");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("RECOVERY_CAPABILITY_BINDING_FAILED", expected.code);
        }

        // 3) Legitimate exclusiveTx matching persisted head (txnId, ownerId, epoch) succeeds for both SharedPreferences & credential lease!
        KanataDurableWriterCoordinator.commitSharedPreferencesForExclusiveTx(
                ctx, controlRoot, gated.txnId, gated.ownerId, gated.epoch,
                "rotation-control-record", "M604ExclTestPrefs", false,
                editor -> editor.putString("rotation_tx", "state_gate_verified"));
        assertEquals("state_gate_verified",
                ctx.getSharedPreferences("M604ExclTestPrefs", android.content.Context.MODE_PRIVATE)
                        .getString("rotation_tx", null));

        KanataDurableWriterCoordinator.WriterLease exclCredLease =
                KanataDurableWriterCoordinator.acquireExclusiveCredentialLease(
                        ctx, controlRoot, gated.txnId, gated.ownerId, gated.epoch, "biometric-refresh");
        assertNotNull(exclCredLease);
        assertEquals(gated.ownerId, exclCredLease.ownerId);
        assertEquals(gated.epoch, exclCredLease.epoch);
        exclCredLease.release();

        // Clean up test prefs & converge cleanly back to previous.
        KanataDurableWriterCoordinator.commitSharedPreferencesForExclusiveTx(
                ctx, controlRoot, gated.txnId, gated.ownerId, gated.epoch,
                "rotation-control-cleanup", "M604ExclTestPrefs", false,
                android.content.SharedPreferences.Editor::clear);
        JSONObject rec = KanataM6RestoreBridgePlugin.executeRecoverRotationAuthoritative(
                ctx, controlRoot, OLD_PW, "recover-excl", kb);
        assertTrue(rec.getBoolean("recovered"));
        assertEquals("previous", rec.getString("convergedDirection"));
    }

    private JSONObject runTimedRotation(
            String label,
            KanataDurableTxControl.AuthoritativeState startState,
            String fromPw,
            String toPw,
            KanataDurableTxControl.KeyBackend kb) throws Exception {
        long t0 = SystemClock.elapsedRealtime();
        String txnId = "rot-100k-" + label;
        String ownerId = "bench-" + label;

        long tGateStart = SystemClock.elapsedRealtime();
        KanataDurableTxControl.ControlRecord gated = KanataM6RestoreBridgePlugin.executeBeginRotationGateAndDrain(
                ctx, controlRoot, txnId, ownerId, startState.headRecord.epoch + 1L,
                startState.headRecord.sequence, startState.headRecord.recordDigest,
                Arrays.asList("passwords", "chat", "auth", "kanata-sqlite"),
                kb, KanataDurableTxControl.FaultInjector.NONE);
        long gateMs = SystemClock.elapsedRealtime() - tGateStart;

        long tPrepStart = SystemClock.elapsedRealtime();
        JSONObject prep = KanataM6RestoreBridgePlugin.executePrepareRotationTransaction(
                ctx, controlRoot, gated.txnId, ownerId, gated.epoch,
                gated.sequence, gated.recordDigest, fromPw, toPw,
                "{}", kb, KanataDurableTxControl.FaultInjector.NONE);
        long prepMs = SystemClock.elapsedRealtime() - tPrepStart;

        long tDecStart = SystemClock.elapsedRealtime();
        KanataDurableTxControl.ControlRecord decided = KanataM6RestoreBridgePlugin.executeCommitRotationDecision(
                ctx, controlRoot, txnId, ownerId, gated.epoch,
                prep.getLong("sequence"), prep.getString("recordDigest"),
                prep.getString("preparedDigest"), KanataDurableTxControl.DIR_TARGET,
                fromPw, kb, KanataDurableTxControl.FaultInjector.NONE);
        long decisionMs = SystemClock.elapsedRealtime() - tDecStart;

        long tApplyStart = SystemClock.elapsedRealtime();
        KanataM6RestoreBridgePlugin.executeApplyRotationTarget(
                ctx, controlRoot, txnId, ownerId, decided.epoch, toPw,
                kb, KanataDurableTxControl.FaultInjector.NONE);
        long applyMs = SystemClock.elapsedRealtime() - tApplyStart;

        long tFinStart = SystemClock.elapsedRealtime();
        KanataM6RestoreBridgePlugin.executeFinalizeRotationTransaction(
                ctx, controlRoot, txnId, ownerId, decided.epoch,
                decided.sequence, decided.recordDigest, decided.preparedDigest,
                toPw, kb, KanataDurableTxControl.FaultInjector.NONE);
        KanataM6RestoreBridgePlugin.executeCleanupRotationRetired(ctx, controlRoot, txnId, "target", kb);
        long finalizeCleanupMs = SystemClock.elapsedRealtime() - tFinStart;

        long totalMs = SystemClock.elapsedRealtime() - t0;
        long vmRssKiB = readProcStatusKiB("VmRSS");
        long vmHwmKiB = readProcStatusKiB("VmHWM");
        long peakRssKiB = Math.max(vmRssKiB, vmHwmKiB);
        long nativeHeapBytes = Debug.getNativeHeapAllocatedSize();
        Runtime rt = Runtime.getRuntime();
        long javaHeapBytes = rt.totalMemory() - rt.freeMemory();

        return new JSONObject()
                .put("label", label)
                .put("totalMs", totalMs)
                .put("gateMs", gateMs)
                .put("prepareMs", prepMs)
                .put("kdfMs", prep.optLong("kdfMs", -1L))
                .put("rewrapMs", prep.optLong("rewrapMs", -1L))
                .put("dbCopyMs", prep.optLong("dbCopyMs", -1L))
                .put("verifyMs", prep.optLong("verifyMs", -1L))
                .put("decisionMs", decisionMs)
                .put("applyMs", applyMs)
                .put("finalizeCleanupMs", finalizeCleanupMs)
                .put("vmRssKiB", vmRssKiB)
                .put("vmHwmKiB", vmHwmKiB)
                .put("peakRssKiB", peakRssKiB)
                .put("nativeHeapBytes", nativeHeapBytes)
                .put("javaHeapBytes", javaHeapBytes);
    }

    private static void deleteKeystoreAliasQuiet(String alias) {
        try {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            if (ks.containsAlias(alias)) ks.deleteEntry(alias);
        } catch (Exception ignored) {}
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) deleteRecursive(c);
        }
        f.delete();
    }
}
