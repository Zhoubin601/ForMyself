package com.yubin.formyself;

import android.content.Context;
import android.content.Intent;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.FixMethodOrder;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.MethodSorters;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.UUID;

import net.zetetic.database.sqlcipher.SQLiteDatabase;

import static org.junit.Assert.*;

/**
 * M6-04 / M6-05 G-07 Native Rotation Fault Matrix:
 * - Real separate OS process (:m6worker) SIGKILL at GATE, PREPARED, DECISION(target),
 *   AFTER_APPLY_BEFORE_FINALIZED, and AFTER_FINALIZED_BEFORE_CLEANUP followed by autonomous
 *   cold-start recovery and repeated cold-start idempotency.
 * - File durability fault injection (write/ENOSPC, fsync, rename, dirFsync, readback).
 * - Multi-owner / stale-epoch CAS rejection & writer barrier enforcement during rotation.
 */
@RunWith(AndroidJUnit4.class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
public class KanataM604RotationFaultMatrixTest {
    private static final String TAG = "KanataM604Fault";
    private static final String OLD_PW = "M604-Fault-Old-2026!";
    private static final String NEW_PW = "M604-Fault-New-2027#";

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
        testRoot = new File(ctx.getNoBackupFilesDir(), "m604-fault-" + suffix);
        assertTrue(testRoot.mkdirs() || testRoot.isDirectory());
        controlRoot = new File(testRoot, "tx-control");
        hmacAlias = "com.yubin.formyself.m604f.hmac." + suffix;
        aeadAlias = "com.yubin.formyself.m604f.aead." + suffix;
        KanataM6RestoreBridgePlugin.setTestControlRootOverride(controlRoot);
    }

    @After
    public void tearDown() {
        KanataM6RestoreBridgePlugin.setTestControlRootOverride(null);
        deleteKeystoreAliasQuiet(hmacAlias);
        deleteKeystoreAliasQuiet(aeadAlias);
        deleteRecursive(testRoot);
    }

    private String seedFreshControlRoot(File subControlRoot, String subHmac, String subAead) throws Exception {
        KanataDurableTxControl.KeyBackend kb = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        KanataDurableTxControl.GenerationRegistration gen0 =
                KanataM6GenerationStore.createInitialGenerationWithPopulator(
                        subControlRoot,
                        "gen-f0-" + UUID.randomUUID().toString().substring(0, 6),
                        OLD_PW,
                        (dbFile, rawKey) -> KanataM6SyntheticDataset.populateUniformDataset(
                                dbFile, rawKey, catalog, 30));
        KanataM6GenerationStore.installRecoveryVerifier(subControlRoot, OLD_PW);
        KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.initializeControlRoot(
                ctx, subControlRoot, subHmac, subAead, gen0.generationId, gen0, kb, KanataDurableTxControl.FaultInjector.NONE);
        return st.headRecord.activeGenerationId;
    }

    private JSONObject launchWorkerAndSigkill(File subControlRoot, String pauseStage) throws Exception {
        File workDir = new File(testRoot, "wk-" + pauseStage + "-" + UUID.randomUUID().toString().substring(0, 6));
        assertTrue(workDir.mkdirs());
        File readyFile = new File(workDir, "worker_ready.json");
        File errFile = new File(workDir, "worker_error.txt");

        Intent intent = new Intent(ctx, KanataM6KillableWorkerService.class);
        intent.setAction(KanataM6KillableWorkerService.ACTION_M604_ROTATION_SIGKILL);
        intent.putExtra(KanataM6KillableWorkerService.EXTRA_WORK_DIR, workDir.getAbsolutePath());
        intent.putExtra(KanataM6KillableWorkerService.EXTRA_TASK_ID, pauseStage.toLowerCase());
        intent.putExtra(KanataM6KillableWorkerService.EXTRA_CONTROL_ROOT, subControlRoot.getAbsolutePath());
        intent.putExtra(KanataM6KillableWorkerService.EXTRA_MASTER_PASSWORD, OLD_PW);
        intent.putExtra(KanataM6KillableWorkerService.EXTRA_NEW_MASTER_PASSWORD, NEW_PW);
        intent.putExtra(KanataM6KillableWorkerService.EXTRA_PAUSE_STAGE, pauseStage);
        intent.putExtra(KanataM6KillableWorkerService.EXTRA_OWNER_ID, "sigkill-worker-" + pauseStage);
        ctx.startService(intent);

        long deadline = SystemClock.elapsedRealtime() + 45_000L;
        while (SystemClock.elapsedRealtime() < deadline) {
            if (errFile.exists()) {
                byte[] raw = KanataM6SchemeCExporter.readSmallFileBounded(errFile, 16384);
                fail("Worker failed at " + pauseStage + ": " + new String(raw, StandardCharsets.UTF_8));
            }
            if (readyFile.exists() && readyFile.length() > 0) break;
            SystemClock.sleep(50L);
        }
        assertTrue("Worker did not reach pauseStage=" + pauseStage, readyFile.exists());
        JSONObject readyInfo = new JSONObject(new String(
                KanataM6SchemeCExporter.readSmallFileBounded(readyFile, 16384), StandardCharsets.UTF_8));
        int workerPid = readyInfo.getInt("pid");
        assertNotEquals("Worker must run in separate OS process", Process.myPid(), workerPid);

        // Issue real OS SIGKILL to separate :m6worker process!
        Process.killProcess(workerPid);
        SystemClock.sleep(300L);
        return readyInfo;
    }

    @Test
    public void m604_f01_separateProcessSigkillAllStagesAndIdempotentColdStart() throws Exception {
        KanataDurableTxControl.KeyBackend kb = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        String[] stages = new String[] {
                KanataM6KillableWorkerService.STAGE_M604_AFTER_GATE,
                KanataM6KillableWorkerService.STAGE_M604_AFTER_PREPARED,
                KanataM6KillableWorkerService.STAGE_M604_AFTER_DECISION_TARGET,
                KanataM6KillableWorkerService.STAGE_M604_AFTER_APPLY_BEFORE_FINALIZED,
                KanataM6KillableWorkerService.STAGE_M604_AFTER_FINALIZED_BEFORE_CLEANUP
        };
        JSONArray ledger = new JSONArray();

        for (String stage : stages) {
            String subSuffix = UUID.randomUUID().toString().substring(0, 6);
            File subRoot = new File(testRoot, "ctrl-" + stage + "-" + subSuffix);
            String subHmac = hmacAlias + "." + subSuffix;
            String subAead = aeadAlias + "." + subSuffix;
            try {
                String gen0Id = seedFreshControlRoot(subRoot, subHmac, subAead);
                KanataM6GenerationStore.ActiveGenerationHealth gen0Health =
                        KanataM6GenerationStore.openAndVerifyGeneration(subRoot, gen0Id, OLD_PW);

                JSONObject killInfo = launchWorkerAndSigkill(subRoot, stage);
                KanataDurableWriterCoordinator.resetForSyntheticTest();
                KanataSqlitePlugin.resetAdmissionForSyntheticTest();

                KanataDurableTxControl.AuthoritativeState afterKill = KanataDurableTxControl.probe(
                        ctx, subRoot, kb, KanataDurableTxControl.FaultInjector.NONE);

                boolean expectTarget = KanataM6KillableWorkerService.STAGE_M604_AFTER_DECISION_TARGET.equals(stage)
                        || KanataM6KillableWorkerService.STAGE_M604_AFTER_APPLY_BEFORE_FINALIZED.equals(stage)
                        || KanataM6KillableWorkerService.STAGE_M604_AFTER_FINALIZED_BEFORE_CLEANUP.equals(stage);

                if (KanataM6KillableWorkerService.STAGE_M604_AFTER_FINALIZED_BEFORE_CLEANUP.equals(stage)) {
                    assertFalse(afterKill.blocked);
                    assertEquals(KanataDurableTxControl.STATE_FINALIZED, afterKill.headRecord.state);
                } else {
                    assertTrue("Process kill at " + stage + " must leave control root blocked", afterKill.blocked);
                    // Ordinary writer must be blocked on cold start before recovery completes!
                    assertNull(KanataDurableWriterCoordinator.tryAcquireLease(ctx, subRoot, "post-kill-ordinary"));
                }

                // Post-DECISION(target): attempting recovery with OLD_PW MUST fail (strict forward-only convergence!)
                if (KanataM6KillableWorkerService.STAGE_M604_AFTER_DECISION_TARGET.equals(stage)
                        || KanataM6KillableWorkerService.STAGE_M604_AFTER_APPLY_BEFORE_FINALIZED.equals(stage)) {
                    try {
                        KanataM6RestoreBridgePlugin.executeAuthoritativeColdStartRecovery(
                                ctx, subRoot, OLD_PW, "wrong-dir-attempt", kb);
                        fail("Old password must NOT recover post-DECISION(target) at " + stage);
                    } catch (KanataDurableTxControl.TxControlException expected) {
                        assertEquals("AUTH_FAILED", expected.code);
                    }
                }

                String recoveryPw = expectTarget ? NEW_PW : OLD_PW;
                JSONObject rec1 = KanataM6RestoreBridgePlugin.executeAuthoritativeColdStartRecovery(
                        ctx, subRoot, recoveryPw, "cold-start-1-" + stage, kb);
                assertTrue(rec1.getBoolean("recovered"));
                assertFalse(rec1.optBoolean("blocked", true));

                // Repeated cold-start recovery MUST be strictly idempotent!
                JSONObject rec2 = KanataM6RestoreBridgePlugin.executeAuthoritativeColdStartRecovery(
                        ctx, subRoot, recoveryPw, "cold-start-2-" + stage, kb);
                assertTrue(rec2.getBoolean("recovered"));
                assertEquals(rec1.getString("activeGenerationId"), rec2.getString("activeGenerationId"));

                // Verify final active generation health & DEK fingerprint invariance!
                KanataM6GenerationStore.ActiveGenerationHealth finalHealth =
                        KanataM6GenerationStore.openAuthoritativeActiveGeneration(ctx, subRoot, recoveryPw, kb);
                assertEquals(gen0Health.dekFingerprintHex, finalHealth.dekFingerprintHex);
                assertEquals(gen0Health.dbSha256Hex, finalHealth.dbSha256Hex);
                assertEquals(30L, finalHealth.messageCount);
                if (expectTarget) {
                    assertNotEquals(gen0Id, finalHealth.activeGenerationId);
                    assertTrue(KanataM6GenerationStore.verifyRecoveryPassword(subRoot, NEW_PW));
                    assertFalse(KanataM6GenerationStore.verifyRecoveryPassword(subRoot, OLD_PW));
                    assertFalse("Retired previous generation must be cleaned up after recovery at " + stage,
                            KanataDurableTxControl.generationDir(subRoot, gen0Id).exists());
                } else {
                    assertEquals(gen0Id, finalHealth.activeGenerationId);
                    assertTrue(KanataM6GenerationStore.verifyRecoveryPassword(subRoot, OLD_PW));
                    assertFalse(KanataM6GenerationStore.verifyRecoveryPassword(subRoot, NEW_PW));
                }

                ledger.put(new JSONObject()
                        .put("faultId", "G07-ROT-SIGKILL-" + stage)
                        .put("injectionPoint", stage)
                        .put("workerPid", killInfo.getInt("pid"))
                        .put("expectedDirection", expectTarget ? "target" : "previous")
                        .put("actualStateAfterKill", afterKill.headRecord.state)
                        .put("authorityHeadActiveGen", finalHealth.activeGenerationId)
                        .put("dekUnchanged", gen0Health.dekFingerprintHex.equals(finalHealth.dekFingerprintHex))
                        .put("restartResult", "PASS"));
            } finally {
                deleteKeystoreAliasQuiet(subHmac);
                deleteKeystoreAliasQuiet(subAead);
            }
        }
        Log.i(TAG, "M604_SIGKILL_MATRIX=" + ledger.toString());
    }

    @Test
    public void m604_f02_ioFaultInjectionEnospcFsyncRenameDirFsyncReadback() throws Exception {
        KanataDurableTxControl.KeyBackend kb = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        String[] faultPoints = new String[] { "write_enospc", "fsync", "rename", "dirFsync", "readback" };
        JSONArray ledger = new JSONArray();

        for (String fp : faultPoints) {
            String subSuffix = UUID.randomUUID().toString().substring(0, 6);
            File subRoot = new File(testRoot, "io-" + fp + "-" + subSuffix);
            String subHmac = hmacAlias + ".io." + subSuffix;
            String subAead = aeadAlias + ".io." + subSuffix;
            try {
                String gen0Id = seedFreshControlRoot(subRoot, subHmac, subAead);
                KanataDurableTxControl.AuthoritativeState init = KanataDurableTxControl.probe(
                        ctx, subRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
                KanataDurableTxControl.ControlRecord gated = KanataM6RestoreBridgePlugin.executeBeginRotationGateAndDrain(
                        ctx, subRoot, "rot-io-" + fp, "owner-io-" + fp, init.headRecord.epoch + 1L,
                        init.headRecord.sequence, init.headRecord.recordDigest,
                        Arrays.asList("passwords", "chat", "auth", "kanata-sqlite"),
                        kb, KanataDurableTxControl.FaultInjector.NONE);

                KanataDurableTxControl.FaultInjector injector = new KanataDurableTxControl.FaultInjector() {
                    @Override
                    public void beforeFileWrite(String targetLabel) throws IOException {
                        if ("write_enospc".equals(fp) && "head".equals(targetLabel)) {
                            throw new IOException("ENOSPC: No space left on device");
                        }
                    }

                    @Override
                    public void beforeFileFsync(String targetLabel) throws IOException {
                        if ("fsync".equals(fp) && "head".equals(targetLabel)) {
                            throw new IOException("INJECTED_FSYNC_FAIL");
                        }
                    }

                    @Override
                    public void beforeRename(String targetLabel) throws IOException {
                        if ("rename".equals(fp) && "head".equals(targetLabel)) {
                            throw new IOException("INJECTED_RENAME_FAIL");
                        }
                    }

                    @Override
                    public void beforeParentDirFsync(String targetLabel) throws IOException {
                        if ("dirFsync".equals(fp) && "head".equals(targetLabel)) {
                            throw new IOException("INJECTED_DIR_FSYNC_FAIL");
                        }
                    }

                    @Override
                    public void afterRenameBeforeReadback(String targetLabel) throws IOException {
                        if ("readback".equals(fp) && "head".equals(targetLabel)) {
                            throw new IOException("INJECTED_READBACK_FAIL");
                        }
                    }
                };

                String thrownCode = "";
                try {
                    KanataM6RestoreBridgePlugin.executePrepareRotationTransaction(
                            ctx, subRoot, gated.txnId, gated.ownerId, gated.epoch,
                            gated.sequence, gated.recordDigest, OLD_PW, NEW_PW,
                            "{}", kb, injector);
                    fail("Expected I/O fault at " + fp);
                } catch (KanataDurableTxControl.TxControlException expected) {
                    thrownCode = expected.code;
                }

                // Cold-start recovery deterministically converges undecided GATE/PREPARED back to gen0!
                JSONObject rec = KanataM6RestoreBridgePlugin.executeAuthoritativeColdStartRecovery(
                        ctx, subRoot, OLD_PW, "recover-io-" + fp, kb);
                assertTrue(rec.getBoolean("recovered"));
                assertEquals("previous", rec.getString("convergedDirection"));
                assertEquals(gen0Id, rec.getString("activeGenerationId"));

                KanataM6GenerationStore.ActiveGenerationHealth health =
                        KanataM6GenerationStore.openAuthoritativeActiveGeneration(ctx, subRoot, OLD_PW, kb);
                assertEquals(30L, health.messageCount);

                ledger.put(new JSONObject()
                        .put("faultId", "G07-ROT-IO-" + fp)
                        .put("injectionPoint", fp)
                        .put("thrownCode", thrownCode)
                        .put("recoveryDirection", "previous")
                        .put("authorityHeadActiveGen", health.activeGenerationId)
                        .put("restartResult", "PASS"));
            } finally {
                deleteKeystoreAliasQuiet(subHmac);
                deleteKeystoreAliasQuiet(subAead);
            }
        }
        // Also inject all 5 I/O faults directly at the DECISION(target) linearization point:
        // - write_enospc / fsync / rename fail BEFORE head.json atomic rename -> cold-start MUST converge back to previous (OLD_PW).
        // - dirFsync / readback fail AFTER head.json atomic rename -> DECISION(target) is already on disk, cold-start MUST converge forward to target (NEW_PW)!
        for (String fp : faultPoints) {
            String subSuffix = UUID.randomUUID().toString().substring(0, 6);
            File subRoot = new File(testRoot, "io-dec-" + fp + "-" + subSuffix);
            String subHmac = hmacAlias + ".iodec." + subSuffix;
            String subAead = aeadAlias + ".iodec." + subSuffix;
            try {
                String gen0Id = seedFreshControlRoot(subRoot, subHmac, subAead);
                KanataDurableTxControl.AuthoritativeState init = KanataDurableTxControl.probe(
                        ctx, subRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
                KanataDurableTxControl.ControlRecord gated = KanataM6RestoreBridgePlugin.executeBeginRotationGateAndDrain(
                        ctx, subRoot, "rot-iodec-" + fp, "owner-iodec-" + fp, init.headRecord.epoch + 1L,
                        init.headRecord.sequence, init.headRecord.recordDigest,
                        Arrays.asList("auth", "passwords", "chat", "kanata-sqlite"),
                        kb, KanataDurableTxControl.FaultInjector.NONE);
                JSONObject prep = KanataM6RestoreBridgePlugin.executePrepareRotationTransaction(
                        ctx, subRoot, gated.txnId, gated.ownerId, gated.epoch,
                        gated.sequence, gated.recordDigest, OLD_PW, NEW_PW,
                        "{}", kb, KanataDurableTxControl.FaultInjector.NONE);

                KanataDurableTxControl.FaultInjector decInjector = new KanataDurableTxControl.FaultInjector() {
                    @Override
                    public void beforeFileWrite(String targetLabel) throws IOException {
                        if ("write_enospc".equals(fp) && "head".equals(targetLabel)) {
                            throw new IOException("ENOSPC_DECISION_HEAD");
                        }
                    }

                    @Override
                    public void beforeFileFsync(String targetLabel) throws IOException {
                        if ("fsync".equals(fp) && "head".equals(targetLabel)) {
                            throw new IOException("FSYNC_DECISION_HEAD");
                        }
                    }

                    @Override
                    public void beforeRename(String targetLabel) throws IOException {
                        if ("rename".equals(fp) && "head".equals(targetLabel)) {
                            throw new IOException("RENAME_DECISION_HEAD");
                        }
                    }

                    @Override
                    public void beforeParentDirFsync(String targetLabel) throws IOException {
                        if ("dirFsync".equals(fp) && "head".equals(targetLabel)) {
                            throw new IOException("DIR_FSYNC_DECISION_HEAD");
                        }
                    }

                    @Override
                    public void afterRenameBeforeReadback(String targetLabel) throws IOException {
                        if ("readback".equals(fp) && "head".equals(targetLabel)) {
                            throw new IOException("READBACK_DECISION_HEAD");
                        }
                    }
                };

                String thrownCode = "";
                try {
                    KanataM6RestoreBridgePlugin.executeCommitRotationDecision(
                            ctx, subRoot, gated.txnId, gated.ownerId, gated.epoch,
                            prep.getLong("sequence"), prep.getString("recordDigest"),
                            prep.getString("preparedDigest"), KanataDurableTxControl.DIR_TARGET,
                            OLD_PW, kb, decInjector);
                    fail("Expected DECISION(target) I/O fault at " + fp);
                } catch (KanataDurableTxControl.TxControlException expected) {
                    thrownCode = expected.code;
                }

                boolean afterRename = "dirFsync".equals(fp) || "readback".equals(fp);
                String expectedDir = afterRename ? "target" : "previous";
                String recoveryPw = afterRename ? NEW_PW : OLD_PW;

                if (afterRename) {
                    // Rename already persisted DECISION(target): OLD_PW must be strictly rejected!
                    try {
                        KanataM6RestoreBridgePlugin.executeAuthoritativeColdStartRecovery(
                                ctx, subRoot, OLD_PW, "wrong-dir-dec-" + fp, kb);
                        fail("OLD_PW must be rejected after DECISION(target) rename at " + fp);
                    } catch (KanataDurableTxControl.TxControlException expected) {
                        assertEquals("AUTH_FAILED", expected.code);
                    }
                }

                JSONObject rec = KanataM6RestoreBridgePlugin.executeAuthoritativeColdStartRecovery(
                        ctx, subRoot, recoveryPw, "recover-iodec-" + fp, kb);
                assertTrue(rec.getBoolean("recovered"));
                assertEquals(expectedDir, rec.getString("convergedDirection"));

                KanataM6GenerationStore.ActiveGenerationHealth health =
                        KanataM6GenerationStore.openAuthoritativeActiveGeneration(ctx, subRoot, recoveryPw, kb);
                assertEquals(30L, health.messageCount);
                if (afterRename) {
                    assertNotEquals(gen0Id, health.activeGenerationId);
                    assertFalse(KanataDurableTxControl.generationDir(subRoot, gen0Id).exists());
                } else {
                    assertEquals(gen0Id, health.activeGenerationId);
                }

                ledger.put(new JSONObject()
                        .put("faultId", "G07-ROT-DECISION-IO-" + fp)
                        .put("injectionPoint", "decision_" + fp)
                        .put("thrownCode", thrownCode)
                        .put("recoveryDirection", expectedDir)
                        .put("authorityHeadActiveGen", health.activeGenerationId)
                        .put("restartResult", "PASS"));
            } finally {
                deleteKeystoreAliasQuiet(subHmac);
                deleteKeystoreAliasQuiet(subAead);
            }
        }
        Log.i(TAG, "M604_IO_FAULT_MATRIX=" + ledger.toString());
    }

    @Test
    public void m604_f03_concurrentOwnerStaleEpochAndWriterBarrierDuringRotation() throws Exception {
        KanataDurableTxControl.KeyBackend kb = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        String gen0Id = seedFreshControlRoot(controlRoot, hmacAlias, aeadAlias);
        KanataDurableTxControl.AuthoritativeState init = KanataDurableTxControl.probe(
                ctx, controlRoot, kb, KanataDurableTxControl.FaultInjector.NONE);

        KanataDurableTxControl.ControlRecord gated = KanataM6RestoreBridgePlugin.executeBeginRotationGateAndDrain(
                ctx, controlRoot, "rot-conc-1", "owner-A", init.headRecord.epoch + 1L,
                init.headRecord.sequence, init.headRecord.recordDigest,
                Arrays.asList("auth", "passwords", "chat", "kanata-sqlite"),
                kb, KanataDurableTxControl.FaultInjector.NONE);

        // Ordinary Native writers & SQLite admission MUST be blocked during GATE!
        assertNull(KanataDurableWriterCoordinator.tryAcquireLease(ctx, controlRoot, "todo-during-rotation"));
        try {
            KanataDurableWriterCoordinator.executeFencedOrdinaryWrite(ctx, controlRoot, "prefs", false, () -> "nope");
            fail("Ordinary fenced write must be blocked during rotation GATE");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("RESTORE_RECOVERY_REQUIRED", expected.code);
        }

        // Competing owner-B attempting PREPARE MUST be rejected BEFORE staging any target verifier/generation!
        try {
            KanataM6RestoreBridgePlugin.executePrepareRotationTransaction(
                    ctx, controlRoot, gated.txnId, "owner-B", gated.epoch,
                    gated.sequence, gated.recordDigest, OLD_PW, NEW_PW,
                    "{}", kb, KanataDurableTxControl.FaultInjector.NONE);
            fail("Competing owner PREPARE must be rejected");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("CAS_OWNER_EPOCH_MISMATCH", expected.code);
        }

        // Stale epoch attempting PREPARE MUST be rejected BEFORE staging!
        try {
            KanataM6RestoreBridgePlugin.executePrepareRotationTransaction(
                    ctx, controlRoot, gated.txnId, "owner-A", gated.epoch - 1L,
                    gated.sequence, gated.recordDigest, OLD_PW, NEW_PW,
                    "{}", kb, KanataDurableTxControl.FaultInjector.NONE);
            fail("Stale epoch PREPARE must be rejected");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("CAS_OWNER_EPOCH_MISMATCH", expected.code);
        }

        // Legitimate owner-A at current epoch succeeds PREPARE!
        JSONObject prep = KanataM6RestoreBridgePlugin.executePrepareRotationTransaction(
                ctx, controlRoot, gated.txnId, "owner-A", gated.epoch,
                gated.sequence, gated.recordDigest, OLD_PW, NEW_PW,
                "{}", kb, KanataDurableTxControl.FaultInjector.NONE);

        // Stale owner-B attempting DECISION(target) must fail!
        try {
            KanataM6RestoreBridgePlugin.executeCommitRotationDecision(
                    ctx, controlRoot, gated.txnId, "owner-B", gated.epoch,
                    prep.getLong("sequence"), prep.getString("recordDigest"),
                    prep.getString("preparedDigest"), KanataDurableTxControl.DIR_TARGET,
                    OLD_PW, kb, KanataDurableTxControl.FaultInjector.NONE);
            fail("Competing owner must be rejected");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertTrue("Unexpected code: " + expected.code,
                    expected.code.contains("CAPABILITY") || expected.code.contains("CAS_"));
        }

        // Stale epoch attempting DECISION(target) must fail!
        try {
            KanataM6RestoreBridgePlugin.executeCommitRotationDecision(
                    ctx, controlRoot, gated.txnId, "owner-A", gated.epoch - 1L,
                    prep.getLong("sequence"), prep.getString("recordDigest"),
                    prep.getString("preparedDigest"), KanataDurableTxControl.DIR_TARGET,
                    OLD_PW, kb, KanataDurableTxControl.FaultInjector.NONE);
            fail("Stale epoch DECISION must be rejected");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertTrue("Unexpected code: " + expected.code,
                    expected.code.contains("CAPABILITY") || expected.code.contains("CAS_"));
        }

        // Tampered preparedDigest must be rejected by immutable PREPARED binding! (API 24-safe 64-char zero hex)
        final String zeroDigest64 = "0000000000000000000000000000000000000000000000000000000000000000";
        try {
            KanataM6RestoreBridgePlugin.executeCommitRotationDecision(
                    ctx, controlRoot, gated.txnId, "owner-A", gated.epoch,
                    prep.getLong("sequence"), prep.getString("recordDigest"),
                    zeroDigest64, KanataDurableTxControl.DIR_TARGET,
                    OLD_PW, kb, KanataDurableTxControl.FaultInjector.NONE);
            fail("Tampered preparedDigest must be rejected");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("CAS_PREPARED_DIGEST_MISMATCH", expected.code);
        }

        // Legitimate owner finishes rotation; capture an APPLY capability before FINALIZED to test post-FINALIZED replay!
        KanataDurableTxControl.ControlRecord decided = KanataM6RestoreBridgePlugin.executeCommitRotationDecision(
                ctx, controlRoot, gated.txnId, "owner-A", gated.epoch,
                prep.getLong("sequence"), prep.getString("recordDigest"),
                prep.getString("preparedDigest"), KanataDurableTxControl.DIR_TARGET,
                OLD_PW, kb, KanataDurableTxControl.FaultInjector.NONE);
        KanataDurableTxControl.RecoveryCapability replayCap = KanataDurableTxControl.issueRecoveryCapability(
                ctx, controlRoot, decided.txnId, "kanata", KanataDurableTxControl.OP_APPLY_GENERATION,
                decided.targetGeneration.generationId, "owner-A", decided.epoch, 60_000L, kb);
        KanataM6RestoreBridgePlugin.executeApplyRotationTarget(
                ctx, controlRoot, decided.txnId, "owner-A", decided.epoch, NEW_PW,
                kb, KanataDurableTxControl.FaultInjector.NONE);
        KanataM6RestoreBridgePlugin.executeFinalizeRotationTransaction(
                ctx, controlRoot, decided.txnId, "owner-A", decided.epoch,
                decided.sequence, decided.recordDigest, decided.preparedDigest,
                NEW_PW, kb, KanataDurableTxControl.FaultInjector.NONE);

        // Replaying the captured capability AFTER FINALIZED MUST be rejected!
        try {
            KanataDurableTxControl.executeRecoveryWriteWithCapability(
                    ctx, controlRoot, replayCap, "kanata", KanataDurableTxControl.OP_APPLY_GENERATION, kb,
                    () -> "should-not-run");
            fail("Stale capability replay after FINALIZED must be rejected");
        } catch (KanataDurableTxControl.TxControlException expected) {
            assertEquals("RECOVERY_CAPABILITY_TX_FINALIZED", expected.code);
        }

        KanataM6RestoreBridgePlugin.executeCleanupRotationRetired(ctx, controlRoot, decided.txnId, "target", kb);

        assertEquals(KanataDurableWriterCoordinator.AdmissionState.OPEN,
                KanataDurableWriterCoordinator.getAdmissionState());
        KanataDurableWriterCoordinator.WriterLease postLease =
                KanataDurableWriterCoordinator.tryAcquireLease(ctx, controlRoot, "post-rotation-ok");
        assertNotNull(postLease);
        postLease.release();

        Log.i(TAG, "M604_CONCURRENCY_AND_CAS=" + new JSONObject()
                .put("status", "PASS")
                .put("previousGenRetired", !KanataDurableTxControl.generationDir(controlRoot, gen0Id).exists())
                .toString());
    }

    /**
     * RV-02 P0: WAL Checkpoint vs. Previous Generation Digest & Crash Consistency Matrix.
     * Tests real SQLCipher Schema 005 DB with committed non-empty -wal sidecar across:
     * - WAL_CHECKPOINT_BUSY & WAL_CHECKPOINT_INCOMPLETE rejections
     * - IO failures during isolated WAL staging / fsync / post-checkpoint promotion
     * - Real separate OS process (:m6worker) SIGKILL right AFTER WAL checkpoint before PREPARED
     * - Failure before PREPARED persistence after full target staging
     * - Verifies ZERO GENERATION_DB_MISMATCH, ZERO Previous mutation, ZERO lost committed WAL rows,
     *   clean integrity_check, and subsequent complete Same-DEK rotation to target.
     */
    @Test
    public void m604_wal_checkpoint_crash_consistency() throws Exception {
        KanataDurableTxControl.KeyBackend kb = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        File walSubRoot = new File(testRoot, "wal-crash-ctrl");
        String subHmac = hmacAlias + ".wal";
        String subAead = aeadAlias + ".wal";
        try {
            KanataDurableTxControl.GenerationRegistration seedReg =
                    KanataM6GenerationStore.createInitialGenerationWithPopulator(
                            walSubRoot,
                            "gen-wal-0",
                            OLD_PW,
                            (dbFile, rawKey) -> KanataM6SyntheticDataset.populateUniformDataset(
                                    dbFile, rawKey, catalog, 30));
            String gen0Id = seedReg.generationId;
            File gen0Dir = KanataDurableTxControl.generationDir(walSubRoot, gen0Id);
            File gen0Db = KanataDurableTxControl.generationDbFile(walSubRoot, gen0Id);
            File gen0Env = KanataDurableTxControl.generationEnvelopeFile(walSubRoot, gen0Id);

            // Unwrap DEK and append 10 committed WAL transactions leaving a real non-empty -wal sidecar on disk!
            org.json.JSONObject envHeader = KanataKeyEnvelope.readHeader(new android.util.AtomicFile(gen0Env));
            byte[] kek = KanataM6GenerationStore.deriveLocalKek(OLD_PW, envHeader.getString("salt"));
            byte[] dek = KanataKeyEnvelope.unwrap(kek, envHeader);
            byte[] rawKey = KanataKeyEnvelope.rawSqlCipherKey(dek);
            Arrays.fill(kek, (byte) 0);
            Arrays.fill(dek, (byte) 0);

            File snapshotDb = new File(testRoot, "snap-pre-checkpoint.db");
            File snapshotWal = new File(testRoot, "snap-pre-checkpoint.db-wal");
            SQLiteDatabase rwDb = SQLiteDatabase.openDatabase(
                    gen0Db.getPath(), rawKey, null,
                    SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.NO_LOCALIZED_COLLATORS, null, null);
            try {
                rwDb.setForeignKeyConstraintsEnabled(true);
                assertTrue(rwDb.enableWriteAheadLogging());
                rwDb.rawExecSQL("PRAGMA wal_autocheckpoint=0");
                rwDb.beginTransaction();
                try {
                    for (int i = 0; i < 10; i++) {
                        String id = String.format("msg-wal-%02d", i);
                        rwDb.execSQL(
                                "INSERT INTO messages VALUES(?, 'w1', 'c1', 'user', 'user', 'id-1', '用户', ?, ?, 1, 'complete', 'turn-wal', 'batch-wal', NULL, NULL, NULL, '{\"wal\":true}')",
                                new Object[] { id, "Committed WAL Message #" + i, 1700000900000L + i });
                    }
                    rwDb.setTransactionSuccessful();
                } finally {
                    rwDb.endTransaction();
                }
                File liveWal = new File(gen0Db.getPath() + "-wal");
                assertTrue("Committed WAL sidecar must exist and be non-empty", liveWal.isFile() && liveWal.length() > 0L);
                copyRawFile(gen0Db, snapshotDb);
                copyRawFile(liveWal, snapshotWal);
            } finally {
                rwDb.close();
                Arrays.fill(rawKey, (byte) 0);
            }

            // Restore exact uncommitted-to-main-db WAL state (kanata.db + non-empty kanata.db-wal) and seal gen0!
            copyRawFile(snapshotDb, gen0Db);
            copyRawFile(snapshotWal, new File(gen0Db.getPath() + "-wal"));
            new File(gen0Db.getPath() + "-shm").delete();

            String preCheckpointDbSha = KanataDurableTxControl.sha256FileHex(gen0Db);
            String preCheckpointWalSha = KanataDurableTxControl.sha256FileHex(new File(gen0Db.getPath() + "-wal"));
            assertTrue("WAL sidecar size must be non-empty", new File(gen0Db.getPath() + "-wal").length() > 0L);

            KanataM6GenerationStore.ActiveGenerationHealth seededWalHealth =
                    KanataM6GenerationStore.openAndVerifyGeneration(walSubRoot, gen0Id, OLD_PW);
            assertEquals(40L, seededWalHealth.messageCount);
            assertEquals("openAndVerifyGeneration must NEVER mutate gen0/kanata.db!", preCheckpointDbSha, seededWalHealth.dbSha256Hex);
            assertEquals(preCheckpointWalSha, KanataDurableTxControl.sha256FileHex(new File(gen0Db.getPath() + "-wal")));

            KanataDurableTxControl.GenerationRegistration walAwareReg =
                    new KanataDurableTxControl.GenerationRegistration(
                            gen0Id, false, "generations/" + gen0Id,
                            preCheckpointDbSha, seededWalHealth.envelopeSha256Hex,
                            seedReg.schemaFingerprint, seedReg.cipherProfile, seedReg.kekBindingDomain,
                            seededWalHealth.datasetIdentity, seededWalHealth.totalBusinessRows, 50);
            KanataDurableTxControl.sealGenerationDirectory(walSubRoot, walAwareReg, KanataDurableTxControl.FaultInjector.NONE);
            KanataM6GenerationStore.installRecoveryVerifier(walSubRoot, OLD_PW);
            KanataDurableTxControl.initializeControlRoot(
                    ctx, walSubRoot, subHmac, subAead, gen0Id, walAwareReg, kb, KanataDurableTxControl.FaultInjector.NONE);

            // 1) Inject WAL_CHECKPOINT_BUSY -> recover previous safely, zero GENERATION_DB_MISMATCH!
            runWalPrepareFaultAndVerifyPreviousRecovery(
                    walSubRoot, kb, gen0Id, preCheckpointDbSha, preCheckpointWalSha, "WAL_CHECKPOINT_BUSY",
                    new KanataM6GenerationStore.WalCheckpointTestHook() {
                        @Override
                        public int[] filterCheckpointResult(int busy, int logFrames, int checkpointedFrames) {
                            return new int[] { 1, logFrames, checkpointedFrames };
                        }
                    },
                    KanataDurableTxControl.FaultInjector.NONE);

            // 2) Inject WAL_CHECKPOINT_INCOMPLETE -> recover previous safely!
            runWalPrepareFaultAndVerifyPreviousRecovery(
                    walSubRoot, kb, gen0Id, preCheckpointDbSha, preCheckpointWalSha, "WAL_CHECKPOINT_INCOMPLETE",
                    new KanataM6GenerationStore.WalCheckpointTestHook() {
                        @Override
                        public int[] filterCheckpointResult(int busy, int logFrames, int checkpointedFrames) {
                            return new int[] { 0, Math.max(2, logFrames), 0 };
                        }
                    },
                    KanataDurableTxControl.FaultInjector.NONE);

            // 3) Inject crash right AFTER isolated wal_checkpoint(TRUNCATE) before promote -> recover previous cleanly!
            runWalPrepareFaultAndVerifyPreviousRecovery(
                    walSubRoot, kb, gen0Id, preCheckpointDbSha, preCheckpointWalSha, "WAL_POST_CKPT_CRASH",
                    new KanataM6GenerationStore.WalCheckpointTestHook() {
                        @Override
                        public void afterWalCheckpointBeforePromote(File stageDb, File targetDb) throws Exception {
                            throw new IOException("SIMULATED_CRASH_AFTER_WAL_CHECKPOINT");
                        }
                    },
                    KanataDurableTxControl.FaultInjector.NONE);

            // 4) Inject FaultInjector failure right BEFORE writing PREPARED record -> recover previous cleanly!
            runWalPrepareFaultAndVerifyPreviousRecovery(
                    walSubRoot, kb, gen0Id, preCheckpointDbSha, preCheckpointWalSha, "BEFORE_PREPARED_RECORD",
                    null,
                    new KanataDurableTxControl.FaultInjector() {
                        @Override
                        public void beforeFileWrite(String targetLabel) throws IOException {
                            if ("record".equals(targetLabel)) {
                                throw new IOException("SIMULATED_PRE_PREPARED_ENOSPC");
                            }
                        }
                    });

            // 5) Real OS process (:m6worker) SIGKILL right AFTER WAL checkpoint before PREPARED!
            JSONObject killedInfo = launchWorkerAndSigkill(
                    walSubRoot, KanataM6KillableWorkerService.STAGE_M604_AFTER_WAL_CHECKPOINT_BEFORE_PREPARED);
            assertEquals(KanataM6KillableWorkerService.STAGE_M604_AFTER_WAL_CHECKPOINT_BEFORE_PREPARED,
                    killedInfo.getString("stage"));
            KanataDurableTxControl.AuthoritativeState postSigkillProbe =
                    KanataDurableTxControl.probe(ctx, walSubRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
            assertEquals(KanataDurableTxControl.STATE_GATE, postSigkillProbe.headRecord.state);
            assertEquals(preCheckpointDbSha, KanataDurableTxControl.sha256FileHex(gen0Db));
            assertEquals(preCheckpointWalSha, KanataDurableTxControl.sha256FileHex(new File(gen0Db.getPath() + "-wal")));
            JSONObject recAfterSigkill = KanataM6RestoreBridgePlugin.executeRecoverRotationAuthoritative(
                    ctx, walSubRoot, OLD_PW, "wal-cold-start-sigkill", kb);
            assertEquals("previous", recAfterSigkill.getString("convergedDirection"));
            assertFalse(recAfterSigkill.getBoolean("blocked"));
            KanataM6GenerationStore.ActiveGenerationHealth postSigkillHealth =
                    KanataM6GenerationStore.openAuthoritativeActiveGeneration(ctx, walSubRoot, OLD_PW, kb);
            assertEquals(40L, postSigkillHealth.messageCount);
            assertTrue(postSigkillHealth.integrityOk);
            assertTrue(postSigkillHealth.cipherIntegrityOk);
            assertTrue(postSigkillHealth.foreignKeysOk);

            // 6) Complete successful Same-DEK rotation starting from non-empty WAL generation!
            KanataDurableTxControl.AuthoritativeState ready =
                    KanataDurableTxControl.probe(ctx, walSubRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
            String dekBefore = postSigkillHealth.dekFingerprintHex;
            KanataDurableTxControl.ControlRecord gated = KanataM6RestoreBridgePlugin.executeBeginRotationGateAndDrain(
                    ctx, walSubRoot, "rot-wal-final-1", "wal-owner", ready.headRecord.epoch + 1L,
                    ready.headRecord.sequence, ready.headRecord.recordDigest,
                    Arrays.asList("passwords", "chat", "auth", "kanata-sqlite"),
                    kb, KanataDurableTxControl.FaultInjector.NONE);
            JSONObject prep = KanataM6RestoreBridgePlugin.executePrepareRotationTransaction(
                    ctx, walSubRoot, gated.txnId, gated.ownerId, gated.epoch,
                    gated.sequence, gated.recordDigest, OLD_PW, NEW_PW,
                    "{}", kb, KanataDurableTxControl.FaultInjector.NONE);
            assertEquals(dekBefore, prep.getString("dekFingerprintBefore"));
            assertEquals(dekBefore, prep.getString("dekFingerprintAfter"));
            KanataDurableTxControl.ControlRecord decided = KanataM6RestoreBridgePlugin.executeCommitRotationDecision(
                    ctx, walSubRoot, gated.txnId, gated.ownerId, gated.epoch,
                    prep.getLong("sequence"), prep.getString("recordDigest"),
                    prep.getString("preparedDigest"), KanataDurableTxControl.DIR_TARGET,
                    OLD_PW, kb, KanataDurableTxControl.FaultInjector.NONE);
            KanataM6RestoreBridgePlugin.executeApplyRotationTarget(
                    ctx, walSubRoot, decided.txnId, decided.ownerId, decided.epoch, NEW_PW,
                    kb, KanataDurableTxControl.FaultInjector.NONE);
            JSONObject fin = KanataM6RestoreBridgePlugin.executeFinalizeRotationTransaction(
                    ctx, walSubRoot, decided.txnId, decided.ownerId, decided.epoch,
                    decided.sequence, decided.recordDigest, decided.preparedDigest, NEW_PW,
                    kb, KanataDurableTxControl.FaultInjector.NONE);
            String targetGenId = fin.getString("activeGenerationId");
            KanataM6RestoreBridgePlugin.executeCleanupRotationRetired(ctx, walSubRoot, decided.txnId, "target", kb);

            KanataM6GenerationStore.ActiveGenerationHealth finalTarget =
                    KanataM6GenerationStore.openAuthoritativeActiveGeneration(ctx, walSubRoot, NEW_PW, kb);
            assertEquals(40L, finalTarget.messageCount);
            assertEquals(dekBefore, finalTarget.dekFingerprintHex);
            assertTrue(finalTarget.integrityOk && finalTarget.cipherIntegrityOk && finalTarget.foreignKeysOk);
            File targetWal = new File(KanataDurableTxControl.generationDbFile(walSubRoot, targetGenId).getPath() + "-wal");
            assertFalse("Target generation must hold self-contained DB with zero pending WAL frames",
                    targetWal.isFile() && targetWal.length() > 0L);

            Log.i(TAG, "M604_WAL_CHECKPOINT_CONSISTENCY=" + new JSONObject()
                    .put("status", "PASS")
                    .put("committedMessagesPreserved", finalTarget.messageCount)
                    .put("preCheckpointPrevShaPreserved", true)
                    .put("sameDekPreserved", dekBefore.equals(finalTarget.dekFingerprintHex))
                    .toString());
        } finally {
            KanataM6GenerationStore.setWalCheckpointTestHookForTest(null);
            deleteKeystoreAliasQuiet(subHmac);
            deleteKeystoreAliasQuiet(subAead);
        }
    }

    private void runWalPrepareFaultAndVerifyPreviousRecovery(
            File walSubRoot,
            KanataDurableTxControl.KeyBackend kb,
            String gen0Id,
            String preCheckpointDbSha,
            String preCheckpointWalSha,
            String faultLabel,
            KanataM6GenerationStore.WalCheckpointTestHook walHook,
            KanataDurableTxControl.FaultInjector fi) throws Exception {
        KanataDurableTxControl.AuthoritativeState st =
                KanataDurableTxControl.probe(ctx, walSubRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
        assertFalse(st.blocked);
        String owner = "wal-fault-" + faultLabel;
        KanataDurableTxControl.ControlRecord gated = KanataM6RestoreBridgePlugin.executeBeginRotationGateAndDrain(
                ctx, walSubRoot, "rot-wal-" + UUID.randomUUID().toString().substring(0, 6),
                owner, st.headRecord.epoch + 1L, st.headRecord.sequence, st.headRecord.recordDigest,
                Arrays.asList("passwords", "chat", "auth", "kanata-sqlite"),
                kb, KanataDurableTxControl.FaultInjector.NONE);
        try {
            KanataM6GenerationStore.setWalCheckpointTestHookForTest(walHook);
            try {
                KanataM6RestoreBridgePlugin.executePrepareRotationTransaction(
                        ctx, walSubRoot, gated.txnId, owner, gated.epoch,
                        gated.sequence, gated.recordDigest, OLD_PW, NEW_PW,
                        "{}", kb, fi);
                fail("Expected fault failure at " + faultLabel);
            } catch (Exception expectedFault) {
                // Expected failure before PREPARED head commit.
            }
        } finally {
            KanataM6GenerationStore.setWalCheckpointTestHookForTest(null);
        }

        // Previous DB & WAL files on disk MUST remain byte-identical to GATE snapshot!
        File gen0Db = KanataDurableTxControl.generationDbFile(walSubRoot, gen0Id);
        File gen0Wal = new File(gen0Db.getPath() + "-wal");
        assertEquals("Previous DB SHA drifted after " + faultLabel, preCheckpointDbSha, KanataDurableTxControl.sha256FileHex(gen0Db));
        assertEquals("Previous WAL SHA drifted after " + faultLabel, preCheckpointWalSha, KanataDurableTxControl.sha256FileHex(gen0Wal));

        // Authoritative recovery to previous MUST succeed with ZERO GENERATION_DB_MISMATCH and ZERO data loss!
        JSONObject recovered = KanataM6RestoreBridgePlugin.executeRecoverRotationAuthoritative(
                ctx, walSubRoot, OLD_PW, "wal-rec-" + faultLabel, kb);
        assertEquals("previous", recovered.getString("convergedDirection"));
        assertFalse(recovered.getBoolean("blocked"));
        KanataM6GenerationStore.ActiveGenerationHealth health =
                KanataM6GenerationStore.openAuthoritativeActiveGeneration(ctx, walSubRoot, OLD_PW, kb);
        assertEquals(gen0Id, health.activeGenerationId);
        assertEquals(40L, health.messageCount);
        assertEquals(preCheckpointDbSha, health.dbSha256Hex);
        assertTrue(health.integrityOk && health.cipherIntegrityOk && health.foreignKeysOk);
    }

    private static void copyRawFile(File src, File dst) throws IOException {
        byte[] buf = new byte[65536];
        try (FileInputStream fis = new FileInputStream(src);
             FileOutputStream fos = new FileOutputStream(dst, false)) {
            int n;
            while ((n = fis.read(buf)) != -1) {
                fos.write(buf, 0, n);
            }
            fos.flush();
            fos.getFD().sync();
        }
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
