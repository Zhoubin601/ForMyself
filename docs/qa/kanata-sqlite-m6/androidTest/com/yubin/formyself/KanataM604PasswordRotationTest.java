package com.yubin.formyself;

import android.content.Context;
import android.os.Debug;
import android.os.SystemClock;
import android.util.AtomicFile;
import android.util.Base64;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.yubin.formyself.KanataDurableTxControl.RotationHeadBinding;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.FixMethodOrder;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.MethodSorters;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.Collections;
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
                Collections.singletonList("kanata-sqlite"),
                kb, KanataDurableTxControl.FaultInjector.NONE);
        assertEquals(KanataDurableTxControl.STATE_GATE, gated.state);
        assertEquals(KanataDurableWriterCoordinator.AdmissionState.CLOSED,
                KanataDurableWriterCoordinator.getAdmissionState());

        // 2) PREPARED (same-DEK rewrap + dual-slot recovery verifier)
        JSONObject prep = KanataM6RestoreBridgePlugin.executePrepareRotationTransaction(
                ctx, controlRoot, gated.txnId, ownerId, gated.epoch,
                gated.sequence, gated.recordDigest, OLD_PW, NEW_PW,
                "{}",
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
            KanataM6RestoreBridgePlugin.executeCleanupRotationRetired(ctx, controlRoot, currentRotationHead(controlRoot, kb), kb, KanataDurableTxControl.FaultInjector.NONE);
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

        // 5) FINALIZED + duplicate finalize idempotency:
        //    R3-02: Native FINALIZED must keep cleanupStatus=PENDING & AdmissionState.CLOSED until cleanup confirmation!
        JSONObject fin1 = KanataM6RestoreBridgePlugin.executeFinalizeRotationTransaction(
                ctx, controlRoot, txnId, ownerId, decided.epoch,
                decided.sequence, decided.recordDigest, decided.preparedDigest,
                NEW_PW, kb, KanataDurableTxControl.FaultInjector.NONE);
        assertTrue(fin1.getBoolean("finalized"));
        assertFalse(fin1.getBoolean("alreadyFinalized"));
        assertTrue(fin1.getBoolean("blocked"));
        assertEquals("PENDING", fin1.getString("cleanupStatus"));
        KanataDurableTxControl.AuthoritativeState probeAfterFin = KanataDurableTxControl.probe(
                ctx, controlRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
        assertTrue(probeAfterFin.blocked);
        assertEquals("BLOCKED_FINALIZED_CLEANUP_PENDING", probeAfterFin.recoveryAction);
        assertEquals(KanataDurableWriterCoordinator.AdmissionState.CLOSED,
                KanataDurableWriterCoordinator.getAdmissionState());
        assertNull(KanataDurableWriterCoordinator.tryAcquireLease(ctx, controlRoot, "blocked-until-cleanup"));

        JSONObject fin2 = KanataM6RestoreBridgePlugin.executeFinalizeRotationTransaction(
                ctx, controlRoot, txnId, ownerId, decided.epoch,
                decided.sequence, decided.recordDigest, decided.preparedDigest,
                NEW_PW, kb, KanataDurableTxControl.FaultInjector.NONE);
        assertTrue(fin2.getBoolean("finalized"));
        assertTrue(fin2.getBoolean("alreadyFinalized"));
        assertEquals(KanataDurableWriterCoordinator.AdmissionState.CLOSED,
                KanataDurableWriterCoordinator.getAdmissionState());

        // 6) CLEANUP + duplicate cleanup idempotency (old slot retired ONLY after FINALIZED; opens writers once complete)
        assertTrue(KanataDurableTxControl.generationDir(controlRoot, gen0Id).exists());
        JSONObject cln1 = KanataM6RestoreBridgePlugin.executeCleanupRotationRetired(ctx, controlRoot, currentRotationHead(controlRoot, kb), kb, KanataDurableTxControl.FaultInjector.NONE);
        assertTrue(cln1.getBoolean("cleaned"));
        assertTrue(cln1.getBoolean("retiredGenerationRemoved"));
        assertFalse(cln1.getBoolean("blocked"));
        assertEquals("COMPLETE", cln1.getString("cleanupStatus"));
        assertFalse(KanataDurableTxControl.generationDir(controlRoot, gen0Id).exists());
        assertEquals(KanataDurableWriterCoordinator.AdmissionState.OPEN,
                KanataDurableWriterCoordinator.getAdmissionState());
        KanataDurableWriterCoordinator.WriterLease afterCleanupLease =
                KanataDurableWriterCoordinator.tryAcquireLease(ctx, controlRoot, "post-cleanup-open");
        assertNotNull(afterCleanupLease);
        afterCleanupLease.release();

        JSONObject cln2 = KanataM6RestoreBridgePlugin.executeCleanupRotationRetired(ctx, controlRoot, currentRotationHead(controlRoot, kb), kb, KanataDurableTxControl.FaultInjector.NONE);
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
                Collections.singletonList("kanata-sqlite"),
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
                ctx, controlRoot, OLD_PW, currentRotationHead(controlRoot, kb), "recover-wrong-pw", kb);
        assertTrue(recA.getBoolean("recovered"));
        assertEquals("previous", recA.getString("convergedDirection"));
        assertEquals(gen0Id, recA.getString("activeGenerationId"));

        // Case B: Injected SQLite envelope write failure in PREPARE cleans staged target & keeps gen0 untouched.
        KanataDurableTxControl.AuthoritativeState afterA = KanataDurableTxControl.probe(
                ctx, controlRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
        KanataDurableTxControl.ControlRecord gatedB = KanataM6RestoreBridgePlugin.executeBeginRotationGateAndDrain(
                ctx, controlRoot, "rot-env-fail", "owner-env-fail", afterA.headRecord.epoch + 1L,
                afterA.headRecord.sequence, afterA.headRecord.recordDigest,
                Collections.singletonList("kanata-sqlite"),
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
                ctx, controlRoot, OLD_PW, currentRotationHead(controlRoot, kb), "recover-env-fail", kb);
        assertEquals("previous", recB.getString("convergedDirection"));
        assertEquals(gen0Id, recB.getString("activeGenerationId"));

        // Case C: Injected Native recovery verifier write failure in PREPARE cleans staged SQLite target & rolls back cleanly.
        KanataDurableTxControl.AuthoritativeState afterB = KanataDurableTxControl.probe(
                ctx, controlRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
        KanataDurableTxControl.ControlRecord gatedC = KanataM6RestoreBridgePlugin.executeBeginRotationGateAndDrain(
                ctx, controlRoot, "rot-rv-fail", "owner-rv-fail", afterB.headRecord.epoch + 1L,
                afterB.headRecord.sequence, afterB.headRecord.recordDigest,
                Collections.singletonList("kanata-sqlite"),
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
                ctx, controlRoot, OLD_PW, currentRotationHead(controlRoot, kb), "recover-rv-fail", kb);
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
                Collections.singletonList("kanata-sqlite"),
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
                ctx, controlRoot, OLD_PW, currentRotationHead(controlRoot, kb), "recover-excl", kb);
        assertTrue(rec.getBoolean("recovered"));
        assertEquals("previous", rec.getString("convergedDirection"));
    }

    @Test
    public void m604_05_missingTargetVerifierInDecisionTargetFailsClosedWithoutMutatingHead() throws Exception {
        KanataDurableTxControl.KeyBackend kb = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        KanataDurableTxControl.AuthoritativeState init = initSeededControlRoot(8);
        String txnId = "rot-missing-tv-01";
        String ownerId = "owner-missing-tv";
        KanataDurableTxControl.ControlRecord gated = KanataM6RestoreBridgePlugin.executeBeginRotationGateAndDrain(
                ctx, controlRoot, txnId, ownerId, init.headRecord.epoch + 1L,
                init.headRecord.sequence, init.headRecord.recordDigest,
                Arrays.asList("auth", "kanata-sqlite"),
                kb, KanataDurableTxControl.FaultInjector.NONE);

        JSONObject prep = KanataM6RestoreBridgePlugin.executePrepareRotationTransaction(
                ctx, controlRoot, txnId, ownerId, gated.epoch,
                gated.sequence, gated.recordDigest, OLD_PW, NEW_PW,
                "{}", kb, KanataDurableTxControl.FaultInjector.NONE);

        KanataDurableTxControl.ControlRecord decided = KanataM6RestoreBridgePlugin.executeCommitRotationDecision(
                ctx, controlRoot, txnId, ownerId, gated.epoch,
                prep.getLong("sequence"), prep.getString("recordDigest"),
                prep.getString("preparedDigest"), KanataDurableTxControl.DIR_TARGET,
                OLD_PW, kb, KanataDurableTxControl.FaultInjector.NONE);

        // Delete txn-scoped target recovery verifier while head is DECISION(target) and primary verifier still holds OLD_PW.
        File targetFile = KanataM6GenerationStore.targetRecoveryVerifierFile(controlRoot, txnId);
        assertTrue(targetFile.isFile());
        assertTrue(targetFile.delete());

        // Must reject BOTH OLD_PW and NEW_PW (no fallback to OLD_PW primary) and must NOT mutate head owner/epoch!
        assertFalse(KanataM6GenerationStore.verifyRecoveryPasswordForHead(controlRoot, decided, OLD_PW));
        assertFalse(KanataM6GenerationStore.verifyRecoveryPasswordForHead(controlRoot, decided, NEW_PW));

        try {
            KanataM6RestoreBridgePlugin.executeRecoverRotationAuthoritative(
                    ctx, controlRoot, OLD_PW, currentRotationHead(controlRoot, kb), "attacker-new-owner", kb);
            fail("Expected RECOVERY_VERIFIER_TARGET_MISSING when target verifier is deleted under DECISION(target)");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("RECOVERY_VERIFIER_TARGET_MISSING", expected.code);
        }

        KanataDurableTxControl.AuthoritativeState afterFail = KanataDurableTxControl.probe(
                ctx, controlRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
        assertEquals(ownerId, afterFail.headRecord.ownerId);
        assertEquals(decided.epoch, afterFail.headRecord.epoch);
        assertEquals(decided.sequence, afterFail.headRecord.sequence);
        assertEquals(KanataDurableTxControl.STATE_DECISION, afterFail.headRecord.state);
        assertEquals(KanataDurableTxControl.DIR_TARGET, afterFail.headRecord.decisionDirection);
    }

    /**
     * Item 3 P1: Native Transaction Scope Fail-Closed for kind = "kanata-master-password-rotation".
     * Enforces exact scope = "master-password-rotation-v1" and fails closed BEFORE auth, decision,
     * owner takeover, or head/generation/DB mutation when scope is missing, empty, mismatched, or unknown,
     * while preserving legal non-rotation kinds ("genesis", "kanata-portable-restore").
     */
    @Test
    public void m604_06_transaction_scope_fail_closed() throws Exception {
        KanataDurableTxControl.KeyBackend kb = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        KanataDurableTxControl.AuthoritativeState init = initSeededControlRoot(8);
        String gen0Id = init.headRecord.activeGenerationId;
        File gen0Db = KanataDurableTxControl.generationDbFile(controlRoot, gen0Id);
        File gen0Env = KanataDurableTxControl.generationEnvelopeFile(controlRoot, gen0Id);
        String origDbSha = KanataDurableTxControl.sha256FileHex(gen0Db);
        String origEnvSha = KanataDurableTxControl.sha256FileHex(gen0Env);

        // 1) Direct CAS transition must reject empty, null, mismatched, and unknown-version scope for rotation kind,
        //    leaving head and generation completely untouched.
        String origHeadSha = KanataDurableTxControl.sha256FileHex(new File(controlRoot, "head.json"));
        String[] badCasScopes = new String[] {
                "",
                null,
                "kanata-portable-v1",
                "master-password-rotation-v2"
        };
        for (int i = 0; i < badCasScopes.length; i++) {
            String badScope = badCasScopes[i];
            try {
                KanataDurableTxControl.compareAndSetTransition(
                        ctx, controlRoot, "rot-bad-cas-" + i, "owner-bad-cas",
                        init.headRecord.epoch + 1L, init.headRecord.sequence, init.headRecord.recordDigest,
                        KanataDurableTxControl.STATE_GATE, KanataDurableTxControl.DIR_NONE,
                        false, "", init.headRecord.previousGeneration, null, gen0Id, "", "",
                        "bad-scope", KanataDurableTxControl.ROTATION_TX_KIND, badScope,
                        Arrays.asList("auth", "kanata-sqlite"), false, 0L, kb, KanataDurableTxControl.FaultInjector.NONE);
                fail("Expected TX_CONTROL_SCOPE_INVALID for badScope=" + badScope);
            } catch (KanataDurableTxControl.TxControlException expected) {
                assertEquals("TX_CONTROL_SCOPE_INVALID", expected.code);
            }
            assertEquals(origHeadSha, KanataDurableTxControl.sha256FileHex(new File(controlRoot, "head.json")));
        }

        // Legal non-rotation kind ("kanata-portable-restore" with "kanata-portable-v1") must continue to succeed!
        KanataDurableTxControl.ControlRecord legalNonRotGate = KanataDurableTxControl.compareAndSetTransition(
                ctx, controlRoot, "restore-legal-1", "restore-owner",
                init.headRecord.epoch + 1L, init.headRecord.sequence, init.headRecord.recordDigest,
                KanataDurableTxControl.STATE_GATE, KanataDurableTxControl.DIR_NONE,
                false, "", init.headRecord.previousGeneration, null, gen0Id, "", "",
                "restore-gate", "kanata-portable-restore", "kanata-portable-v1",
                Arrays.asList("kanata"), false, 0L, kb, KanataDurableTxControl.FaultInjector.NONE);
        assertEquals("kanata-portable-restore", legalNonRotGate.kind);
        JSONObject restoredBack = KanataM6RestoreBridgePlugin.executeAuthoritativeColdStartRecovery(
                ctx, controlRoot, OLD_PW, "restore-rec", kb);
        assertEquals("FINALIZED", restoredBack.getString("state"));

        // 2) Authentic HMAC-signed on-disk rotation records with missing / empty / mismatched / unknown scope
        //    MUST fail closed at probe AND across ALL rotation entrypoints BEFORE auth, decision, or takeover!
        KanataDurableTxControl.AuthoritativeState baseline =
                KanataDurableTxControl.probe(ctx, controlRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
        assertFalse(baseline.blocked);
        String hmacKeyAlias = baseline.installation.hmacKeyAlias;
        String instId = baseline.installation.installationId;

        String[] forgedModes = new String[] { "OMIT_SCOPE", "EMPTY_SCOPE", "MISMATCH_SCOPE", "UNKNOWN_VERSION_SCOPE" };
        for (int i = 0; i < forgedModes.length; i++) {
            File subRoot = new File(testRoot, "scope-forged-" + i);
            String subHmac = hmacAlias + ".sf" + i;
            String subAead = aeadAlias + ".sf" + i;
            try {
                KanataDurableTxControl.GenerationRegistration subGen =
                        KanataM6GenerationStore.createInitialGenerationWithPopulator(
                                subRoot, "gen-sf-" + i, OLD_PW,
                                (dbFile, rawKey) -> KanataM6SyntheticDataset.populateUniformDataset(dbFile, rawKey, catalog, 8));
                KanataM6GenerationStore.installRecoveryVerifier(subRoot, OLD_PW);
                KanataDurableTxControl.AuthoritativeState subInit = KanataDurableTxControl.initializeControlRoot(
                        ctx, subRoot, subHmac, subAead, subGen.generationId, subGen, kb, KanataDurableTxControl.FaultInjector.NONE);

                String badScopeValue;
                boolean omitScopeKey = false;
                if ("OMIT_SCOPE".equals(forgedModes[i])) {
                    omitScopeKey = true;
                    badScopeValue = "";
                } else if ("EMPTY_SCOPE".equals(forgedModes[i])) {
                    badScopeValue = "";
                } else if ("MISMATCH_SCOPE".equals(forgedModes[i])) {
                    badScopeValue = "kanata-portable-v1";
                } else {
                    badScopeValue = "master-password-rotation-v2";
                }

                // First transition legitimately into DECISION(target) or install validly signed forged scope head.
                String forgedTxnId = "rot-forged-" + i;
                String forgedOwner = "orig-owner-" + i;
                long forgedSeq = subInit.headRecord.sequence + 1L;
                long forgedEpoch = subInit.headRecord.epoch + 1L;
                JSONObject forgedRecJson = new JSONObject();
                forgedRecJson.put("abortOnly", false);
                forgedRecJson.put("activeGenerationId", subGen.generationId);
                forgedRecJson.put("decisionDirection", KanataDurableTxControl.DIR_TARGET);
                forgedRecJson.put("epoch", forgedEpoch);
                forgedRecJson.put("inputDigest", "");
                forgedRecJson.put("installationId", subInit.installation.installationId);
                forgedRecJson.put("kind", KanataDurableTxControl.ROTATION_TX_KIND);
                forgedRecJson.put("ownerId", forgedOwner);
                forgedRecJson.put("participants", new JSONArray(Arrays.asList("auth", "kanata-sqlite")));
                forgedRecJson.put("payloadId", "");
                String dummyPreparedHex = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
                forgedRecJson.put("preparedDigest", dummyPreparedHex);
                forgedRecJson.put("previousGeneration", subGen.toJson());
                forgedRecJson.put("progress", "forged-scope");
                forgedRecJson.put("protocolVersion", KanataDurableTxControl.PROTOCOL_VERSION);
                if (!omitScopeKey) {
                    forgedRecJson.put("scope", badScopeValue);
                }
                forgedRecJson.put("sequence", forgedSeq);
                forgedRecJson.put("state", KanataDurableTxControl.STATE_DECISION);
                forgedRecJson.put("targetGeneration", subGen.toJson());
                forgedRecJson.put("txnId", forgedTxnId);
                forgedRecJson.put("updatedAtMs", System.currentTimeMillis());

                String forgedRecordDigest = writeSignedTestRecordAndHead(
                        subRoot, kb, subInit.installation.hmacKeyAlias,
                        subInit.installation.installationId, forgedSeq, subGen.generationId, forgedRecJson);

                File subHeadFile = new File(subRoot, "head.json");
                File subDbFile = KanataDurableTxControl.generationDbFile(subRoot, subGen.generationId);
                File subEnvFile = KanataDurableTxControl.generationEnvelopeFile(subRoot, subGen.generationId);
                String beforeHeadSha = KanataDurableTxControl.sha256FileHex(subHeadFile);
                String beforeSubDbSha = KanataDurableTxControl.sha256FileHex(subDbFile);
                String beforeSubEnvSha = KanataDurableTxControl.sha256FileHex(subEnvFile);

                // Probe MUST fail closed with BLOCKED_CORRUPT_OR_UNKNOWN + TX_CONTROL_SCOPE_INVALID!
                KanataDurableTxControl.AuthoritativeState badProbe =
                        KanataDurableTxControl.probe(ctx, subRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
                assertTrue(badProbe.blocked);
                assertEquals("BLOCKED_CORRUPT_OR_UNKNOWN", badProbe.recoveryAction);
                assertEquals("TX_CONTROL_SCOPE_INVALID", badProbe.reasonCode);
                assertFalse(KanataM6GenerationStore.verifyRecoveryPasswordForHead(subRoot, badProbe.headRecord, OLD_PW));

                // Passing WRONG password to recovery MUST still fail with TX_CONTROL_SCOPE_INVALID (never reaches AUTH_FAILED!),
                // proving auth, decision, and owner takeover never execute for invalid scope!
                try {
                    KanataM6RestoreBridgePlugin.executeAuthoritativeColdStartRecovery(
                            ctx, subRoot, "DEFINITELY_WRONG_PASSWORD", "attacker-takeover", kb);
                    fail("Expected TX_CONTROL_SCOPE_INVALID before auth on mode=" + forgedModes[i]);
                } catch (KanataDurableTxControl.TxControlException expected) {
                    assertEquals("TX_CONTROL_SCOPE_INVALID", expected.code);
                }

                try {
                    KanataM6RestoreBridgePlugin.executeRecoverRotationAuthoritative(
                            ctx, subRoot, OLD_PW, currentRotationHead(subRoot, kb), "attacker-takeover", kb);
                    fail("Expected TX_CONTROL_SCOPE_INVALID on recoverRotationAuthoritative mode=" + forgedModes[i]);
                } catch (KanataDurableTxControl.TxControlException expected) {
                    assertEquals("TX_CONTROL_SCOPE_INVALID", expected.code);
                }

                try {
                    KanataM6RestoreBridgePlugin.executeApplyRotationTarget(
                            ctx, subRoot, forgedTxnId, forgedOwner, forgedEpoch, OLD_PW,
                            kb, KanataDurableTxControl.FaultInjector.NONE);
                    fail("Expected TX_CONTROL_SCOPE_INVALID on applyRotationTarget");
                } catch (KanataDurableTxControl.TxControlException expected) {
                    assertEquals("TX_CONTROL_SCOPE_INVALID", expected.code);
                }

                try {
                    KanataM6RestoreBridgePlugin.executeFinalizeRotationTransaction(
                            ctx, subRoot, forgedTxnId, forgedOwner, forgedEpoch, forgedSeq,
                            forgedRecordDigest, "aa".repeat(32), OLD_PW, kb, KanataDurableTxControl.FaultInjector.NONE);
                    fail("Expected TX_CONTROL_SCOPE_INVALID on finalizeRotationTransaction");
                } catch (KanataDurableTxControl.TxControlException expected) {
                    assertEquals("TX_CONTROL_SCOPE_INVALID", expected.code);
                }

                try {
                    KanataM6RestoreBridgePlugin.executeCleanupRotationRetired(
                            ctx, subRoot, currentRotationHead(subRoot, kb), kb, KanataDurableTxControl.FaultInjector.NONE);
                    fail("Expected TX_CONTROL_SCOPE_INVALID on cleanupRotationRetired");
                } catch (KanataDurableTxControl.TxControlException expected) {
                    assertEquals("TX_CONTROL_SCOPE_INVALID", expected.code);
                }

                // Head, generation, DB, and envelope MUST remain byte-identical!
                assertEquals(beforeHeadSha, KanataDurableTxControl.sha256FileHex(subHeadFile));
                assertEquals(beforeSubDbSha, KanataDurableTxControl.sha256FileHex(subDbFile));
                assertEquals(beforeSubEnvSha, KanataDurableTxControl.sha256FileHex(subEnvFile));
                KanataDurableTxControl.AuthoritativeState afterRefusal =
                        KanataDurableTxControl.probe(ctx, subRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
                assertEquals(forgedOwner, afterRefusal.headRecord.ownerId);
                assertEquals(forgedEpoch, afterRefusal.headRecord.epoch);
                assertEquals(forgedSeq, afterRefusal.headRecord.sequence);
            } finally {
                deleteKeystoreAliasQuiet(subHmac);
                deleteKeystoreAliasQuiet(subAead);
            }
        }
        assertEquals(origDbSha, KanataDurableTxControl.sha256FileHex(gen0Db));
        assertEquals(origEnvSha, KanataDurableTxControl.sha256FileHex(gen0Env));
        Log.i(TAG, "M604_TRANSACTION_SCOPE_FAIL_CLOSED=" + new JSONObject()
                .put("status", "PASS")
                .put("rejectedModes", new JSONArray(Arrays.asList(forgedModes)))
                .toString());
    }

    @Test
    public void m604_07_r301_nativeAuthorityChatIdentityBindingAndFailClosed() throws Exception {
        KanataDurableTxControl.KeyBackend kb = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        KanataDurableTxControl.AuthoritativeState init = initSeededControlRoot(24);
        String gen0Id = init.headRecord.activeGenerationId;

        final String prevDigest = KanataDurableTxControl.sha256Hex("chat-prev-header-v1".getBytes(StandardCharsets.UTF_8));
        final String targetDigest = KanataDurableTxControl.sha256Hex("chat-target-header-v1".getBytes(StandardCharsets.UTF_8));
        final String identityDigest = KanataDurableTxControl.sha256Hex("chat-identity-world-v1".getBytes(StandardCharsets.UTF_8));
        final String prevKeyA = KanataDurableTxControl.sha256Hex("prev-arch-a".getBytes(StandardCharsets.UTF_8));
        final String prevKeyB = KanataDurableTxControl.sha256Hex("prev-arch-b".getBytes(StandardCharsets.UTF_8));
        final String targetKeyA = KanataDurableTxControl.sha256Hex("target-arch-a".getBytes(StandardCharsets.UTF_8));
        final String targetKeyB = KanataDurableTxControl.sha256Hex("target-arch-b".getBytes(StandardCharsets.UTF_8));
        final String authPrevDigest = KanataDurableTxControl.sha256Hex("auth-prev".getBytes(StandardCharsets.UTF_8));
        final String authTargetDigest = KanataDurableTxControl.sha256Hex("auth-target".getBytes(StandardCharsets.UTF_8));

        String txnId = "rot-r301-01";
        String ownerId = "owner-r301-01";
        long epoch = init.headRecord.epoch + 1L;
        java.util.List<String> fullParts = Arrays.asList("auth", "passwords", "chat", "kanata-sqlite");

        // 1) Pre-gate GATE without chat binding when 'chat' is a participant MUST FAIL CLOSED in PREPARE!
        // And providing target digests in GATE mode MUST be rejected cleanly!
        JSONObject invalidGateWithTarget = new JSONObject()
                .put("version", 1)
                .put("kind", KanataM6RestoreBridgePlugin.ROTATION_TX_KIND)
                .put("scope", KanataM6RestoreBridgePlugin.ROTATION_TX_SCOPE)
                .put("txnId", txnId)
                .put("ownerId", ownerId)
                .put("epoch", epoch)
                .put("chat", new JSONObject()
                        .put("hasPreviousHeader", true)
                        .put("previousDigest", prevDigest)
                        .put("previousIdentityDigest", identityDigest)
                        .put("previousArchiveKeys", new JSONArray(Arrays.asList(prevKeyA, prevKeyB)))
                        .put("hasTargetHeader", true)
                        .put("targetDigest", targetDigest));
        try {
            KanataM6RestoreBridgePlugin.executeBeginRotationGateAndDrain(
                    ctx, controlRoot, txnId, ownerId, epoch,
                    init.headRecord.sequence, init.headRecord.recordDigest,
                    fullParts, invalidGateWithTarget.toString(), kb, KanataDurableTxControl.FaultInjector.NONE);
            fail("GATE payload with hasTargetHeader=true must fail closed");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("ROTATION_CHAT_BINDING_INVALID", expected.code);
        }

        // 2) Valid pre-gate Chat binding enters STATE_GATE and stores encrypted payload recoverable even if GATE aborts!
        JSONObject validGatePayload = new JSONObject()
                .put("version", 1)
                .put("kind", KanataM6RestoreBridgePlugin.ROTATION_TX_KIND)
                .put("scope", KanataM6RestoreBridgePlugin.ROTATION_TX_SCOPE)
                .put("txnId", txnId)
                .put("ownerId", ownerId)
                .put("epoch", epoch)
                .put("chat", new JSONObject()
                        .put("hasPreviousHeader", true)
                        .put("previousDigest", prevDigest)
                        .put("previousIdentityDigest", identityDigest)
                        .put("previousArchiveKeys", new JSONArray(Arrays.asList(prevKeyB, prevKeyA)))
                        .put("hasTargetHeader", false)
                        .put("targetDigest", "")
                        .put("targetIdentityDigest", "")
                        .put("targetArchiveKeys", new JSONArray()))
                .put("auth", new JSONObject().put("previousDigest", authPrevDigest).put("targetDigest", ""));
        KanataDurableTxControl.ControlRecord gated = KanataM6RestoreBridgePlugin.executeBeginRotationGateAndDrain(
                ctx, controlRoot, txnId, ownerId, epoch,
                init.headRecord.sequence, init.headRecord.recordDigest,
                fullParts, validGatePayload.toString(), kb, KanataDurableTxControl.FaultInjector.NONE);
        assertEquals(ownerId, gated.payloadOwnerId);
        assertEquals(epoch, gated.payloadEpoch);

        JSONObject gateMat = KanataM6RestoreBridgePlugin.executeReadRotationRecoveryMaterial(
                ctx, controlRoot, txnId, ownerId, epoch, kb);
        assertEquals(prevDigest, gateMat.getJSONObject("chat").getString("previousDigest"));
        assertEquals(identityDigest, gateMat.getJSONObject("chat").getString("previousIdentityDigest"));
        assertEquals(2, gateMat.getJSONObject("chat").getJSONArray("previousArchiveKeys").length());

        // Finding 4 negative checks: empty txnId / ownerId / epoch <= 0 MUST Fail-Closed!
        try {
            KanataM6RestoreBridgePlugin.executeReadRotationRecoveryMaterial(ctx, controlRoot, "", ownerId, epoch, kb);
            fail("Empty txnId must fail closed");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("ROTATION_RECOVERY_TXN_MISMATCH", expected.code);
        }
        try {
            KanataM6RestoreBridgePlugin.executeReadRotationRecoveryMaterial(ctx, controlRoot, txnId, "", epoch, kb);
            fail("Empty ownerId must fail closed");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("ROTATION_RECOVERY_OWNER_MISMATCH", expected.code);
        }
        try {
            KanataM6RestoreBridgePlugin.executeReadRotationRecoveryMaterial(ctx, controlRoot, txnId, ownerId, 0L, kb);
            fail("Zero epoch must fail closed");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("ROTATION_RECOVERY_EPOCH_MISMATCH", expected.code);
        }

        // 3) PREPARE without 'chat' binding in participantPayloadJson MUST be refused!
        try {
            KanataM6RestoreBridgePlugin.executePrepareRotationTransaction(
                    ctx, controlRoot, gated.txnId, ownerId, gated.epoch,
                    gated.sequence, gated.recordDigest, OLD_PW, NEW_PW,
                    "{}", kb, KanataDurableTxControl.FaultInjector.NONE);
            fail("PREPARE without chat binding must be refused");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("ROTATION_CHAT_BINDING_REQUIRED", expected.code);
        }

        // Finding 4 pre-gate consistency check: PREPARE whose chat.previousDigest drifted from GATE MUST Fail-Closed!
        String driftedPrevDigest = KanataDurableTxControl.sha256Hex("drifted-prev-digest".getBytes(StandardCharsets.UTF_8));
        JSONObject driftedPreparedPayload = new JSONObject()
                .put("version", 1)
                .put("kind", KanataM6RestoreBridgePlugin.ROTATION_TX_KIND)
                .put("scope", KanataM6RestoreBridgePlugin.ROTATION_TX_SCOPE)
                .put("txnId", txnId)
                .put("ownerId", ownerId)
                .put("epoch", epoch)
                .put("chat", new JSONObject()
                        .put("hasPreviousHeader", true)
                        .put("previousDigest", driftedPrevDigest)
                        .put("previousIdentityDigest", identityDigest)
                        .put("previousArchiveKeys", new JSONArray(Arrays.asList(prevKeyA, prevKeyB)))
                        .put("hasTargetHeader", true)
                        .put("targetDigest", targetDigest)
                        .put("targetIdentityDigest", identityDigest)
                        .put("targetArchiveKeys", new JSONArray(Arrays.asList(targetKeyB, targetKeyA))))
                .put("auth", new JSONObject().put("previousDigest", authPrevDigest).put("targetDigest", authTargetDigest));
        try {
            KanataM6RestoreBridgePlugin.executePrepareRotationTransaction(
                    ctx, controlRoot, gated.txnId, ownerId, gated.epoch,
                    gated.sequence, gated.recordDigest, OLD_PW, NEW_PW,
                    driftedPreparedPayload.toString(), kb, KanataDurableTxControl.FaultInjector.NONE);
            fail("PREPARE with drifted pre-gate previousDigest must be refused");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("ROTATION_CHAT_PREGATE_MISMATCH", expected.code);
        }

        // 4) PREPARE with full symmetric chat + auth + passwords payload binds payloadOwnerId/Epoch & HMAC inputDigest!
        JSONObject fullPreparedPayload = new JSONObject()
                .put("version", 1)
                .put("kind", KanataM6RestoreBridgePlugin.ROTATION_TX_KIND)
                .put("scope", KanataM6RestoreBridgePlugin.ROTATION_TX_SCOPE)
                .put("txnId", txnId)
                .put("ownerId", ownerId)
                .put("epoch", epoch)
                .put("chat", new JSONObject()
                        .put("hasPreviousHeader", true)
                        .put("previousDigest", prevDigest)
                        .put("previousIdentityDigest", identityDigest)
                        .put("previousArchiveKeys", new JSONArray(Arrays.asList(prevKeyA, prevKeyB)))
                        .put("hasTargetHeader", true)
                        .put("targetDigest", targetDigest)
                        .put("targetIdentityDigest", identityDigest)
                        .put("targetArchiveKeys", new JSONArray(Arrays.asList(targetKeyB, targetKeyA))))
                .put("auth", new JSONObject().put("previousDigest", authPrevDigest).put("targetDigest", authTargetDigest))
                .put("passwords", new JSONObject()
                        .put("previousDigest", KanataDurableTxControl.sha256Hex("vault-prev".getBytes(StandardCharsets.UTF_8)))
                        .put("targetDigest", KanataDurableTxControl.sha256Hex("vault-target".getBytes(StandardCharsets.UTF_8)))
                        .put("identityDigest", KanataDurableTxControl.sha256Hex("vault-id".getBytes(StandardCharsets.UTF_8))));

        JSONObject prep = KanataM6RestoreBridgePlugin.executePrepareRotationTransaction(
                ctx, controlRoot, gated.txnId, ownerId, gated.epoch,
                gated.sequence, gated.recordDigest, OLD_PW, NEW_PW,
                fullPreparedPayload.toString(), kb, KanataDurableTxControl.FaultInjector.NONE);

        // Requesting material with wrong txnId / ownerId / epoch MUST FAIL CLOSED!
        try {
            KanataM6RestoreBridgePlugin.executeReadRotationRecoveryMaterial(ctx, controlRoot, "wrong-txn", ownerId, epoch, kb);
            fail("Wrong txnId must fail closed");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("ROTATION_RECOVERY_TXN_MISMATCH", expected.code);
        }
        try {
            KanataM6RestoreBridgePlugin.executeReadRotationRecoveryMaterial(ctx, controlRoot, txnId, "wrong-owner", epoch, kb);
            fail("Wrong ownerId must fail closed");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("ROTATION_RECOVERY_OWNER_MISMATCH", expected.code);
        }

        // Authentic read recovers full canonical Chat + Auth + Vault identity material even after owner takeover!
        KanataDurableTxControl.ControlRecord decided = KanataM6RestoreBridgePlugin.executeCommitRotationDecision(
                ctx, controlRoot, txnId, ownerId, epoch,
                prep.getLong("sequence"), prep.getString("recordDigest"),
                prep.getString("preparedDigest"), KanataDurableTxControl.DIR_TARGET,
                OLD_PW, kb, KanataDurableTxControl.FaultInjector.NONE);
        KanataM6RestoreBridgePlugin.executeRecoverRotationAuthoritative(
                ctx, controlRoot, NEW_PW, currentRotationHead(controlRoot, kb), "takeover-recovery-owner", kb);

        KanataDurableTxControl.AuthoritativeState takenOver = KanataDurableTxControl.probe(
                ctx, controlRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
        assertEquals("takeover-recovery-owner", takenOver.headRecord.ownerId);
        assertEquals(ownerId, takenOver.headRecord.payloadOwnerId);
        assertEquals(epoch, takenOver.headRecord.payloadEpoch);

        JSONObject postTakeoverMat = KanataM6RestoreBridgePlugin.executeReadRotationRecoveryMaterial(
                ctx, controlRoot, txnId, "takeover-recovery-owner", takenOver.headRecord.epoch, kb);
        assertEquals(prevDigest, postTakeoverMat.getJSONObject("chat").getString("previousDigest"));
        assertEquals(targetDigest, postTakeoverMat.getJSONObject("chat").getString("targetDigest"));
        assertEquals(authTargetDigest, postTakeoverMat.getJSONObject("auth").getString("targetDigest"));

        // Corrupting AEAD encrypted payload on disk MUST cause readRotationRecoveryMaterial to Fail-Closed!
        File encPayload = new File(new File(controlRoot, "payloads"),
                takenOver.headRecord.payloadId + ".aead.json");
        assertTrue("Expected encrypted payload file at " + encPayload.getAbsolutePath(), encPayload.isFile());
        byte[] origBytes = new byte[(int) encPayload.length()];
        try (java.io.FileInputStream fis = new java.io.FileInputStream(encPayload)) {
            assertEquals(origBytes.length, fis.read(origBytes));
        }
        JSONObject payloadObj = new JSONObject(new String(origBytes, StandardCharsets.UTF_8));
        String origCipherB64 = payloadObj.getString("ciphertextBase64");
        char flippedChar = origCipherB64.charAt(0) == 'A' ? 'B' : 'A';
        payloadObj.put("ciphertextBase64", flippedChar + origCipherB64.substring(1));
        byte[] corrupted = payloadObj.toString().getBytes(StandardCharsets.UTF_8);
        try (FileOutputStream fos = new FileOutputStream(encPayload, false)) {
            fos.write(corrupted);
            fos.flush();
            fos.getFD().sync();
        }
        try {
            KanataM6RestoreBridgePlugin.executeReadRotationRecoveryMaterial(
                    ctx, controlRoot, txnId, "takeover-recovery-owner", takenOver.headRecord.epoch, kb);
            fail("Corrupted encrypted recovery material must fail closed");
        } catch (Exception expected) {
            // AEAD auth/tamper failure
        } finally {
            try (FileOutputStream fos = new FileOutputStream(encPayload, false)) {
                fos.write(origBytes);
                fos.flush();
                fos.getFD().sync();
            }
        }

        // Complete cleanup confirmation for remaining JS participants -> unlocks cleanly!
        KanataM6RestoreBridgePlugin.executeConfirmRotationCleanup(
                ctx, controlRoot, new RotationHeadBinding(takenOver.headRecord),
                Arrays.asList("auth", "passwords", "chat"), kb, KanataDurableTxControl.FaultInjector.NONE);
        assertEquals(KanataDurableWriterCoordinator.AdmissionState.OPEN,
                KanataDurableWriterCoordinator.getAdmissionState());
        assertNotEquals(gen0Id, KanataM6GenerationStore.openAuthoritativeActiveGeneration(ctx, controlRoot, NEW_PW, kb).activeGenerationId);

        // Finding 3 negative check: GATE with 'chat' participant and empty chatPreGatePayloadJson MUST Fail-Closed!
        KanataDurableTxControl.AuthoritativeState postReady = KanataDurableTxControl.probe(
                ctx, controlRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
        try {
            KanataM6RestoreBridgePlugin.executeBeginRotationGateAndDrain(
                    ctx, controlRoot, "rot-missing-chat-gate", "owner-missing-chat",
                    postReady.headRecord.epoch + 1L,
                    postReady.headRecord.sequence, postReady.headRecord.recordDigest,
                    fullParts, "{}", kb, KanataDurableTxControl.FaultInjector.NONE);
            fail("GATE with chat participant missing chatPreGatePayloadJson must fail closed");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("ROTATION_CHAT_BINDING_REQUIRED", expected.code);
        }
        assertEquals(KanataDurableWriterCoordinator.AdmissionState.OPEN,
                KanataDurableWriterCoordinator.getAdmissionState());
    }

    @Test
    public void m604_08_r302_finalizedCleanupBarrierAndPersistentFaults() throws Exception {
        KanataDurableTxControl.KeyBackend kb = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        KanataDurableTxControl.AuthoritativeState init = initSeededControlRoot(20);
        assertFalse(init.blocked);
        assertEquals(1, readStoredHead().getInt("protocolVersion"));
        // An authenticated v2 tag must not turn a normal v1 genesis into a supported rotation head.
        writeFixtureHeadVersion(kb, init.installation.installationId, 2);
        KanataDurableTxControl.AuthoritativeState mismatched = KanataDurableTxControl.probe(
                ctx, controlRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
        assertTrue(mismatched.blocked);
        assertEquals("TX_CONTROL_HEAD_RECORD_MISMATCH", mismatched.reasonCode);
        assertNull(mismatched.headRecord);
        writeFixtureHeadVersion(kb, init.installation.installationId, 1);

        String txnId = "rot-r302-01";
        String ownerId = "owner-r302-01";
        long epoch = init.headRecord.epoch + 1L;
        java.util.List<String> fullParts = Arrays.asList("auth", "passwords", "chat", "kanata-sqlite");

        String hex1 = KanataDurableTxControl.sha256Hex("r302-1".getBytes(StandardCharsets.UTF_8));
        String hex2 = KanataDurableTxControl.sha256Hex("r302-2".getBytes(StandardCharsets.UTF_8));
        JSONObject gatePayload = new JSONObject()
                .put("version", 1)
                .put("kind", KanataM6RestoreBridgePlugin.ROTATION_TX_KIND)
                .put("scope", KanataM6RestoreBridgePlugin.ROTATION_TX_SCOPE)
                .put("txnId", txnId).put("ownerId", ownerId).put("epoch", epoch)
                .put("chat", new JSONObject()
                        .put("hasPreviousHeader", true).put("previousDigest", hex1).put("previousIdentityDigest", hex2)
                        .put("previousArchiveKeys", new JSONArray())
                        .put("hasTargetHeader", false).put("targetDigest", "").put("targetIdentityDigest", "")
                        .put("targetArchiveKeys", new JSONArray()));
        JSONObject prepPayload = new JSONObject()
                .put("version", 1)
                .put("kind", KanataM6RestoreBridgePlugin.ROTATION_TX_KIND)
                .put("scope", KanataM6RestoreBridgePlugin.ROTATION_TX_SCOPE)
                .put("txnId", txnId).put("ownerId", ownerId).put("epoch", epoch)
                .put("chat", new JSONObject()
                        .put("hasPreviousHeader", true).put("previousDigest", hex1).put("previousIdentityDigest", hex2)
                        .put("previousArchiveKeys", new JSONArray())
                        .put("hasTargetHeader", true).put("targetDigest", hex2).put("targetIdentityDigest", hex2)
                        .put("targetArchiveKeys", new JSONArray()))
                .put("auth", new JSONObject().put("previousDigest", hex1).put("targetDigest", hex2));

        KanataDurableWriterCoordinator.AdmissionState admissionBeforeRejection =
                KanataDurableWriterCoordinator.getAdmissionState();
        try {
            KanataM6RestoreBridgePlugin.executeBeginRotationGateAndDrain(
                    ctx, controlRoot, txnId, ownerId, epoch, init.headRecord.sequence, init.headRecord.recordDigest,
                    Collections.singletonList("auth"), "{}", kb, KanataDurableTxControl.FaultInjector.NONE);
            fail("A Native rotation cannot omit its Native cleanup participant");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("CAS_ROTATION_NATIVE_PARTICIPANT_REQUIRED", expected.code);
        }
        assertEquals(admissionBeforeRejection,
                KanataDurableWriterCoordinator.getAdmissionState());

        KanataDurableTxControl.ControlRecord gated = KanataM6RestoreBridgePlugin.executeBeginRotationGateAndDrain(
                ctx, controlRoot, txnId, ownerId, epoch, init.headRecord.sequence, init.headRecord.recordDigest,
                fullParts, gatePayload.toString(), kb, KanataDurableTxControl.FaultInjector.NONE);
        assertR1RejectsStoredHeadVersion();
        JSONObject prep = KanataM6RestoreBridgePlugin.executePrepareRotationTransaction(
                ctx, controlRoot, txnId, ownerId, epoch, gated.sequence, gated.recordDigest,
                OLD_PW, NEW_PW, prepPayload.toString(), kb, KanataDurableTxControl.FaultInjector.NONE);
        assertR1RejectsStoredHeadVersion();
        KanataDurableTxControl.ControlRecord decided = KanataM6RestoreBridgePlugin.executeCommitRotationDecision(
                ctx, controlRoot, txnId, ownerId, epoch, prep.getLong("sequence"), prep.getString("recordDigest"),
                prep.getString("preparedDigest"), KanataDurableTxControl.DIR_TARGET,
                OLD_PW, kb, KanataDurableTxControl.FaultInjector.NONE);
        assertR1RejectsStoredHeadVersion();
        KanataM6RestoreBridgePlugin.executeApplyRotationTarget(
                ctx, controlRoot, txnId, ownerId, epoch, NEW_PW, kb, KanataDurableTxControl.FaultInjector.NONE);
        JSONObject fin = KanataM6RestoreBridgePlugin.executeFinalizeRotationTransaction(
                ctx, controlRoot, txnId, ownerId, epoch, decided.sequence, decided.recordDigest,
                decided.preparedDigest, NEW_PW, kb, KanataDurableTxControl.FaultInjector.NONE);
        assertTrue(fin.getBoolean("blocked"));
        assertEquals("PENDING", fin.getString("cleanupStatus"));
        assertR1RejectsStoredHeadVersion();

        // Simulate the head produced by the previous candidate using the same authenticated immutable record.
        writeFixtureHeadVersion(kb, init.installation.installationId, 1);
        KanataDurableTxControl.FaultInjector beforeMigrationRename = new KanataDurableTxControl.FaultInjector() {
            @Override
            public void beforeRename(String label) throws IOException {
                if ("head".equals(label)) throw new IOException("INJECTED_HEAD_ADOPTION_RENAME");
            }
        };
        KanataDurableTxControl.AuthoritativeState beforeRename = KanataDurableTxControl.probe(
                ctx, controlRoot, kb, beforeMigrationRename);
        assertTrue(beforeRename.blocked);
        assertEquals("DURABILITY_UNCONFIRMED", beforeRename.reasonCode);
        assertNull(beforeRename.headRecord);
        assertEquals(1, readStoredHead().getInt("protocolVersion"));

        KanataDurableTxControl.FaultInjector afterMigrationRename = new KanataDurableTxControl.FaultInjector() {
            @Override
            public void beforeParentDirFsync(String label) throws IOException {
                if ("head".equals(label)) throw new IOException("INJECTED_HEAD_ADOPTION_DIR_FSYNC");
            }
        };
        KanataDurableTxControl.AuthoritativeState afterRename = KanataDurableTxControl.probe(
                ctx, controlRoot, kb, afterMigrationRename);
        assertTrue(afterRename.blocked);
        assertEquals("DURABILITY_UNCONFIRMED", afterRename.reasonCode);
        assertNull(afterRename.headRecord);
        assertR1RejectsStoredHeadVersion();

        KanataDurableWriterCoordinator.resetForSyntheticTest();
        KanataDurableTxControl.AuthoritativeState adopted = KanataDurableTxControl.probe(
                ctx, controlRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
        assertTrue(adopted.blocked);
        assertEquals("BLOCKED_FINALIZED_CLEANUP_PENDING", adopted.recoveryAction);
        assertEquals(fin.getString("txnId"), adopted.headRecord.txnId);
        assertEquals(fin.getString("ownerId"), adopted.headRecord.ownerId);
        assertEquals(fin.getLong("epoch"), adopted.headRecord.epoch);
        assertEquals(fin.getLong("sequence"), adopted.headRecord.sequence);
        assertEquals(fin.getString("recordDigest"), adopted.headRecord.recordDigest);
        assertEquals(KanataDurableTxControl.DIR_TARGET, adopted.headRecord.decisionDirection);
        assertEquals(1, adopted.headRecord.protocolVersion);
        assertEquals(1, adopted.installation.protocolVersion);

        // 1) During FINALIZED + CLEANUP_PENDING: ordinary writes MUST FAIL CLOSED while bound OP_EXCLUSIVE_TX_WRITE SUCCEEDS!
        assertNull(KanataDurableWriterCoordinator.tryAcquireLease(ctx, controlRoot, "blocked-during-cleanup"));
        try {
            KanataDurableWriterCoordinator.commitSharedPreferencesUnderFence(
                    ctx, controlRoot, "ordinary-cleanup-blocked", "M604R302Prefs", false,
                    editor -> editor.putString("k", "fail"));
            fail("Ordinary fenced write must remain blocked during CLEANUP_PENDING");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("RESTORE_RECOVERY_REQUIRED", expected.code);
        }
        KanataDurableWriterCoordinator.commitSharedPreferencesForExclusiveTx(
                ctx, controlRoot, txnId, ownerId, epoch, "cleanup-progress-lease", "M604R302Prefs", false,
                editor -> editor.putString("k", "controlled-cleanup-ok"));
        KanataDurableWriterCoordinator.commitSharedPreferencesForExclusiveTx(
                ctx, controlRoot, txnId, ownerId, epoch, "cleanup-clear", "M604R302Prefs", false,
                android.content.SharedPreferences.Editor::clear);

        RotationHeadBinding pending = currentRotationHead(controlRoot, kb);
        for (String participant : Arrays.asList("kanata-sqlite", "not-registered")) {
            try {
                KanataM6RestoreBridgePlugin.executeConfirmRotationCleanup(
                        ctx, controlRoot, pending, Arrays.asList("auth", participant), kb,
                        KanataDurableTxControl.FaultInjector.NONE);
                fail("Only registered JS participants may be acknowledged by the cross-layer endpoint");
            } catch (KanataDurableTxControl.TxControlException expected) {
                assertEquals("kanata-sqlite".equals(participant)
                        ? "CAS_CLEANUP_NATIVE_PARTICIPANT" : "CAS_CLEANUP_PARTICIPANT_INVALID", expected.code);
            }
        }
        RotationHeadBinding[] staleBindings = {
                new RotationHeadBinding("another-rotation", ownerId, epoch, pending.sequence, pending.recordDigest),
                new RotationHeadBinding(txnId, "stale-owner", epoch, pending.sequence, pending.recordDigest),
                new RotationHeadBinding(txnId, ownerId, epoch - 1, pending.sequence, pending.recordDigest),
                new RotationHeadBinding(txnId, ownerId, epoch, pending.sequence - 1, pending.recordDigest),
                new RotationHeadBinding(txnId, ownerId, epoch, pending.sequence, "stale-digest"),
        };
        String[] errors = {"CAS_TXN_MISMATCH", "CAS_OWNER_OR_EPOCH_MISMATCH",
                "CAS_OWNER_OR_EPOCH_MISMATCH", "CAS_SEQUENCE_MISMATCH", "CAS_DIGEST_MISMATCH"};
        for (int i = 0; i < staleBindings.length; i++) {
            try {
                KanataM6RestoreBridgePlugin.executeConfirmRotationCleanup(
                        ctx, controlRoot, staleBindings[i], Collections.singletonList("auth"), kb,
                        KanataDurableTxControl.FaultInjector.NONE);
                fail("Cleanup must reject stale binding " + i);
            } catch (KanataDurableTxControl.TxControlException expected) {
                assertEquals(errors[i], expected.code);
            }
            try {
                KanataM6RestoreBridgePlugin.executeRecoverRotationAuthoritative(
                        ctx, controlRoot, NEW_PW, staleBindings[i], "recovery-owner", kb);
                fail("Recovery takeover must reject stale binding " + i);
            } catch (KanataDurableTxControl.TxControlException expected) {
                assertEquals(errors[i], expected.code);
            }
        }
        assertEquals(pending.recordDigest, currentRotationHead(controlRoot, kb).recordDigest);
        assertTrue(KanataM6GenerationStore.targetRecoveryVerifierFile(controlRoot, txnId).isFile());

        // Losing durability during the Native deletion must not confirm the participant or reopen.
        KanataDurableTxControl.FaultInjector nativeFault = new KanataDurableTxControl.FaultInjector() {
            @Override
            public void beforeParentDirFsync(String label) throws IOException {
                if ("rotation-retired-verifier".equals(label)) throw new IOException("INJECTED_NATIVE_RETIRE_SYNC");
            }
        };
        try {
            KanataM6RestoreBridgePlugin.executeCleanupRotationRetired(ctx, controlRoot, pending, kb, nativeFault);
            fail("Native cleanup must propagate failed verifier-directory fsync");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("TX_NATIVE_CLEANUP_FAILED", expected.code);
        }
        KanataDurableWriterCoordinator.resetForSyntheticTest();
        KanataDurableTxControl.AuthoritativeState afterNativeFault = KanataDurableTxControl.probe(
                ctx, controlRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
        assertTrue(afterNativeFault.blocked);
        assertTrue(afterNativeFault.headRecord.cleanupPendingParticipants.contains("kanata-sqlite"));
        assertEquals(pending.recordDigest, afterNativeFault.headRecord.recordDigest);
        assertNull(KanataDurableWriterCoordinator.tryAcquireLease(ctx, controlRoot, "blocked-after-native-fault"));

        // 2) Native cleanupRetired confirms ONLY 'kanata-sqlite'; partial JS confirm ('chat', 'auth') keeps 'passwords' PENDING!
        JSONObject sqlCln = KanataM6RestoreBridgePlugin.executeCleanupRotationRetired(ctx, controlRoot, currentRotationHead(controlRoot, kb), kb, KanataDurableTxControl.FaultInjector.NONE);
        assertTrue(sqlCln.getBoolean("blocked"));
        assertEquals("PENDING", sqlCln.getString("cleanupStatus"));

        JSONObject partCln = KanataM6RestoreBridgePlugin.executeConfirmRotationCleanup(
                ctx, controlRoot, currentRotationHead(controlRoot, kb), Arrays.asList("chat", "auth"),
                kb, KanataDurableTxControl.FaultInjector.NONE);
        assertTrue(partCln.getBoolean("blocked"));
        assertFalse(partCln.getBoolean("ready"));
        assertEquals("PENDING", partCln.getString("cleanupStatus"));
        assertR1RejectsStoredHeadVersion();
        assertEquals(KanataDurableWriterCoordinator.AdmissionState.CLOSED,
                KanataDurableWriterCoordinator.getAdmissionState());

        // 3) Native control fault injection during durable confirmation of the last JS participant:
        String[] faultPoints = new String[] { "write", "fsync", "rename", "dir-fsync", "readback" };
        for (String fp : faultPoints) {
            KanataDurableTxControl.FaultInjector inj = new KanataDurableTxControl.FaultInjector() {
                @Override
                public void beforeFileWrite(String targetLabel) throws IOException {
                    if ("write".equals(fp) && ("head".equals(targetLabel) || "record".equals(targetLabel))) {
                        throw new IOException("INJECTED_CONFIRM_WRITE_" + fp);
                    }
                }
                @Override
                public void beforeFileFsync(String targetLabel) throws IOException {
                    if ("fsync".equals(fp) && ("head".equals(targetLabel) || "record".equals(targetLabel))) {
                        throw new IOException("INJECTED_CONFIRM_FSYNC_" + fp);
                    }
                }
                @Override
                public void beforeRename(String targetLabel) throws IOException {
                    if ("rename".equals(fp) && ("head".equals(targetLabel) || "record".equals(targetLabel))) {
                        throw new IOException("INJECTED_CONFIRM_RENAME_" + fp);
                    }
                }

                @Override
                public void beforeParentDirFsync(String targetLabel) throws IOException {
                    if ("dir-fsync".equals(fp) && "head".equals(targetLabel)) {
                        throw new IOException("INJECTED_CONFIRM_DIR_FSYNC");
                    }
                }
                @Override
                public void afterRenameBeforeReadback(String targetLabel) throws IOException {
                    if ("readback".equals(fp) && "head".equals(targetLabel)) {
                        throw new IOException("INJECTED_CONFIRM_READBACK");
                    }
                }
            };
            try {
                KanataM6RestoreBridgePlugin.executeConfirmRotationCleanup(
                        ctx, controlRoot, currentRotationHead(controlRoot, kb), Collections.singletonList("passwords"), kb, inj);
                fail("Expected injected fault during confirmRotationCleanup fp=" + fp);
            } catch (KanataDurableTxControl.TxControlException expected) {
                assertFalse(expected.code.isEmpty());
            }
            KanataDurableTxControl.AuthoritativeState midProbe = KanataDurableTxControl.probe(
                    ctx, controlRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
            assertTrue(midProbe.blocked);
            assertEquals(KanataDurableTxControl.CLEANUP_PENDING, midProbe.headRecord.cleanupStatus);
            assertEquals("BLOCKED_FINALIZED_CLEANUP_PENDING", midProbe.recoveryAction);
            assertR1RejectsStoredHeadVersion();
            assertEquals(KanataDurableWriterCoordinator.AdmissionState.CLOSED,
                    KanataDurableWriterCoordinator.getAdmissionState());
        }

        try {
            KanataM6RestoreBridgePlugin.executeRecoverRotationAuthoritative(
                    ctx, controlRoot, NEW_PW, pending, "stale-recovery-owner", kb);
            fail("A version from before partial cleanup must not take ownership");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("CAS_SEQUENCE_MISMATCH", expected.code);
        }

        // 4) Once fault clears, idempotent retry confirms 'passwords' -> COMPLETE & OPEN & READY across repeated cold probes!
        JSONObject done = KanataM6RestoreBridgePlugin.executeConfirmRotationCleanup(
                ctx, controlRoot, currentRotationHead(controlRoot, kb), Collections.singletonList("passwords"),
                kb, KanataDurableTxControl.FaultInjector.NONE);
        assertFalse(done.getBoolean("blocked"));
        assertTrue(done.getBoolean("ready"));
        assertEquals("COMPLETE", done.getString("cleanupStatus"));
        assertEquals("Completed rotations restore a v1 head", 1, readStoredHead().getInt("protocolVersion"));
        assertEquals(KanataDurableWriterCoordinator.AdmissionState.OPEN,
                KanataDurableWriterCoordinator.getAdmissionState());

        for (int i = 0; i < 3; i++) {
            KanataDurableWriterCoordinator.resetForSyntheticTest();
            KanataDurableTxControl.AuthoritativeState cold = KanataDurableTxControl.probe(
                    ctx, controlRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
            assertFalse(cold.blocked);
            assertEquals("READY", cold.recoveryAction);
            assertEquals(KanataDurableTxControl.CLEANUP_COMPLETE, cold.headRecord.cleanupStatus);
        }
    }

    private JSONObject readStoredHead() throws Exception {
        File file = new File(controlRoot, "head.json");
        byte[] raw = KanataM6SchemeCExporter.readSmallFileBounded(file, 4096);
        JSONObject envelope = new JSONObject(new String(raw, StandardCharsets.UTF_8));
        return new JSONObject(new String(Base64.decode(envelope.getString("canonical"), Base64.NO_WRAP),
                StandardCharsets.UTF_8));
    }

    private void assertR1RejectsStoredHeadVersion() throws Exception {
        // R1's authenticated head check at 8f2dfbe requires MIN_SUPPORTED_VERSION == MAX_SUPPORTED_VERSION == 1.
        assertEquals("An unfinished rotation must publish a head outside R1's supported range",
                2, readStoredHead().getInt("protocolVersion"));
    }

    private void writeFixtureHeadVersion(
            KanataDurableTxControl.KeyBackend kb, String installationId, int version) throws Exception {
        JSONObject head = readStoredHead().put("protocolVersion", version);
        KanataDurableTxControl.writeAtomicDurableVerified(new File(controlRoot, "head.json"),
                buildSignedTestEnvelope(kb, hmacAlias, installationId, "head", head), "test-head-fixture",
                KanataDurableTxControl.FaultInjector.NONE);
    }

    private static String writeSignedTestRecordAndHead(
            File controlRoot,
            KanataDurableTxControl.KeyBackend kb,
            String hmacAlias,
            String installationId,
            long sequence,
            String activeGenId,
            JSONObject recordCanonical) throws Exception {
        byte[] recBytes = buildSignedTestEnvelope(kb, hmacAlias, installationId, "record", recordCanonical);
        String recDigest = KanataDurableTxControl.sha256Hex(recBytes);
        File recDest = new File(new File(controlRoot, "records"), recDigest + ".json");
        try (FileOutputStream fos = new FileOutputStream(recDest, false)) {
            fos.write(recBytes);
            fos.flush();
            fos.getFD().sync();
        }
        JSONObject headCanonical = new JSONObject();
        headCanonical.put("activeGenerationId", activeGenId);
        headCanonical.put("installationId", installationId);
        headCanonical.put("protocolVersion", KanataDurableTxControl.PROTOCOL_VERSION);
        headCanonical.put("recordDigest", recDigest);
        headCanonical.put("sequence", sequence);
        headCanonical.put("updatedAtMs", System.currentTimeMillis());
        byte[] headBytes = buildSignedTestEnvelope(kb, hmacAlias, installationId, "head", headCanonical);
        File headDest = new File(controlRoot, "head.json");
        try (FileOutputStream fos = new FileOutputStream(headDest, false)) {
            fos.write(headBytes);
            fos.flush();
            fos.getFD().sync();
        }
        return recDigest;
    }

    private static byte[] buildSignedTestEnvelope(
            KanataDurableTxControl.KeyBackend kb,
            String hmacAlias,
            String installationId,
            String purpose,
            JSONObject canonicalJson) throws Exception {
        byte[] canonicalBytes = canonicalJson.toString().getBytes(StandardCharsets.UTF_8);
        byte[] prefix = ("ForMyself/TxControl/v1\0" + installationId + "\0" + purpose + "\0")
                .getBytes(StandardCharsets.UTF_8);
        byte[] macInput = new byte[prefix.length + canonicalBytes.length];
        System.arraycopy(prefix, 0, macInput, 0, prefix.length);
        System.arraycopy(canonicalBytes, 0, macInput, prefix.length, canonicalBytes.length);
        byte[] mac = kb.hmacSha256(hmacAlias, macInput);
        StringBuilder hex = new StringBuilder(mac.length * 2);
        for (byte b : mac) {
            hex.append(Character.forDigit((b >>> 4) & 0xF, 16));
            hex.append(Character.forDigit(b & 0xF, 16));
        }
        JSONObject env = new JSONObject();
        env.put("canonical", Base64.encodeToString(canonicalBytes, Base64.NO_WRAP));
        env.put("macHex", hex.toString());
        return env.toString().getBytes(StandardCharsets.UTF_8);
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
                Collections.singletonList("kanata-sqlite"),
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
        KanataM6RestoreBridgePlugin.executeCleanupRotationRetired(ctx, controlRoot, currentRotationHead(controlRoot, kb), kb, KanataDurableTxControl.FaultInjector.NONE);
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
    private RotationHeadBinding currentRotationHead(File root, KanataDurableTxControl.KeyBackend kb)
            throws KanataDurableTxControl.TxControlException {
        return new RotationHeadBinding(KanataDurableTxControl.probe(ctx, root, kb, KanataDurableTxControl.FaultInjector.NONE).headRecord);
    }

}
