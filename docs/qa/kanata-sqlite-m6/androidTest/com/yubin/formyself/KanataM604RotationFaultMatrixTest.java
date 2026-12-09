package com.yubin.formyself;

import android.content.Context;
import android.content.Intent;
import android.os.Process;
import android.os.SystemClock;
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

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import android.database.Cursor;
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
                    // R3-02: FINALIZED before cleanup completion MUST stay blocked with CLEANUP_PENDING!
                    assertTrue("Process kill at " + stage + " must preserve CLEANUP_PENDING barrier", afterKill.blocked);
                    assertEquals(KanataDurableTxControl.STATE_FINALIZED, afterKill.headRecord.state);
                    assertEquals(KanataDurableTxControl.CLEANUP_PENDING, afterKill.headRecord.cleanupStatus);
                    assertEquals("BLOCKED_FINALIZED_CLEANUP_PENDING", afterKill.recoveryAction);
                    assertNull(KanataDurableWriterCoordinator.tryAcquireLease(ctx, subRoot, "post-kill-cleanup-pending"));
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
                        Collections.singletonList("kanata-sqlite"),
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
                        Collections.singletonList("kanata-sqlite"),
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
                Collections.singletonList("kanata-sqlite"),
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

        KanataM6RestoreBridgePlugin.executeCleanupRotationRetired(ctx, controlRoot, currentRotationHead(controlRoot, kb), kb, KanataDurableTxControl.FaultInjector.NONE);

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
    /**
     * RV-02 4.1: Full-Table Deterministic Logical Checksum (51 data tables) & Separate Schema Integrity Check.
     * Proves any non-boundary message edit, non-message business table edit, numeric/type change, or rogue
     * schema object alters verification appropriately without counting-only blind spots.
     */
    @Test
    public void m604_full_table_logical_checksum_and_schema_verification() throws Exception {
        KanataDurableTxControl.KeyBackend kb = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        File root = new File(testRoot, "checksum-ctrl");
        String hAlias = hmacAlias + ".chk";
        String aAlias = aeadAlias + ".chk";
        try {
            KanataDurableTxControl.GenerationRegistration gen0 =
                    KanataM6GenerationStore.createInitialGenerationWithPopulator(
                            root, "gen-chk-0", OLD_PW,
                            (dbFile, rawKey) -> KanataM6SyntheticDataset.populateUniformDataset(dbFile, rawKey, catalog, 30));
            KanataM6GenerationStore.installRecoveryVerifier(root, OLD_PW);
            KanataDurableTxControl.initializeControlRoot(
                    ctx, root, hAlias, aAlias, gen0.generationId, gen0, kb, KanataDurableTxControl.FaultInjector.NONE);

            KanataM6GenerationStore.ActiveGenerationHealth h1 =
                    KanataM6GenerationStore.openAndVerifyGeneration(root, gen0.generationId, OLD_PW);
            KanataM6GenerationStore.ActiveGenerationHealth h2 =
                    KanataM6GenerationStore.openAndVerifyGeneration(root, gen0.generationId, OLD_PW);
            assertEquals(51, h1.coveredTableCount);
            assertEquals(KanataM6GenerationStore.LOGICAL_CHECKSUM_SCOPE, h1.logicalChecksumScope);
            assertTrue(h1.logicalChecksumHex.matches("[a-f0-9]{64}"));
            assertTrue(h1.schemaDigestHex.matches("[a-f0-9]{64}"));
            assertEquals(h1.logicalChecksumHex, h2.logicalChecksumHex);
            assertEquals(h1.schemaDigestHex, h2.schemaDigestHex);
            assertTrue(h1.totalAllTablesRows > h1.messageCount);

            File dbFile = KanataDurableTxControl.generationDbFile(root, gen0.generationId);
            File envFile = KanataDurableTxControl.generationEnvelopeFile(root, gen0.generationId);
            org.json.JSONObject envHeader = KanataKeyEnvelope.readHeader(new android.util.AtomicFile(envFile));
            byte[] kek = KanataM6GenerationStore.deriveLocalKek(OLD_PW, envHeader.getString("salt"));
            byte[] dek = KanataKeyEnvelope.unwrap(kek, envHeader);
            byte[] rawKey = KanataKeyEnvelope.rawSqlCipherKey(dek);
            Arrays.fill(kek, (byte) 0);
            Arrays.fill(dek, (byte) 0);
            try {
                // 1) Mutate middle message (msg-000015: neither first, last, nor row count changes; obey Schema 005 revision trigger).
                mutateGenerationDb(dbFile, rawKey, db ->
                        db.execSQL("UPDATE messages SET content = 'Tampered Middle Message', revision = revision + 1 WHERE id = 'msg-000015'"));
                KanataM6GenerationStore.ActiveGenerationHealth afterMidMsg =
                        KanataM6GenerationStore.openAndVerifyGeneration(root, gen0.generationId, OLD_PW);
                assertEquals(h1.schemaDigestHex, afterMidMsg.schemaDigestHex);
                assertEquals(h1.messageCount, afterMidMsg.messageCount);
                assertNotEquals("Middle message edit MUST alter full-table checksum", h1.logicalChecksumHex, afterMidMsg.logicalChecksumHex);

                // 2) Mutate non-messages business table (memories.content, obeying Schema 005 schema & revision).
                mutateGenerationDb(dbFile, rawKey, db ->
                        db.execSQL("UPDATE memories SET content = 'Tampered Memory Content', revision = revision + 1 WHERE id = 'mem-1'"));
                KanataM6GenerationStore.ActiveGenerationHealth afterMemory =
                        KanataM6GenerationStore.openAndVerifyGeneration(root, gen0.generationId, OLD_PW);
                assertEquals(h1.schemaDigestHex, afterMemory.schemaDigestHex);
                assertNotEquals("memories table edit MUST alter full-table checksum", afterMidMsg.logicalChecksumHex, afterMemory.logicalChecksumHex);

                // 3a) Mutate INTEGER field in data_migrations (one of 51 checksum-covered tables).
                mutateGenerationDb(dbFile, rawKey, db ->
                        db.execSQL("UPDATE data_migrations SET imported_count = imported_count + 7 WHERE id = 'dm-1'"));
                KanataM6GenerationStore.ActiveGenerationHealth afterRuntimeInt =
                        KanataM6GenerationStore.openAndVerifyGeneration(root, gen0.generationId, OLD_PW);
                assertEquals(h1.schemaDigestHex, afterRuntimeInt.schemaDigestHex);
                assertEquals(h1.totalAllTablesRows, afterRuntimeInt.totalAllTablesRows);
                assertNotEquals("data_migrations integer edit MUST alter full-table checksum", afterMemory.logicalChecksumHex, afterRuntimeInt.logicalChecksumHex);

                // 3b) Mutate FLOAT field in relationships (obeying [-1, 1] check constraint).
                mutateGenerationDb(dbFile, rawKey, db ->
                        db.execSQL("UPDATE relationships SET trust = 0.25, revision = revision + 1 WHERE id = 'rel-1'"));
                KanataM6GenerationStore.ActiveGenerationHealth afterFloat =
                        KanataM6GenerationStore.openAndVerifyGeneration(root, gen0.generationId, OLD_PW);
                assertEquals(h1.schemaDigestHex, afterFloat.schemaDigestHex);
                assertNotEquals("FLOAT edit MUST alter full-table checksum", afterRuntimeInt.logicalChecksumHex, afterFloat.logicalChecksumHex);

                // 3c) Trigger-maintained derived tables (world_effects + effect_array_order + entity_ids = +3 rows).
                mutateGenerationDb(dbFile, rawKey, db ->
                        db.execSQL("INSERT INTO world_effects VALUES('eff-2', 'w1', 'evt-1', 'instance', 'inst-1', 'inst-1', NULL, 'set', 'state.location', '\"park\"', 1, '{}')"));
                KanataM6GenerationStore.ActiveGenerationHealth afterDerived =
                        KanataM6GenerationStore.openAndVerifyGeneration(root, gen0.generationId, OLD_PW);
                assertEquals(h1.schemaDigestHex, afterDerived.schemaDigestHex);
                assertEquals(afterFloat.totalAllTablesRows + 3L, afterDerived.totalAllTablesRows);
                assertNotEquals("Derived table mutation MUST alter full-table checksum", afterFloat.logicalChecksumHex, afterDerived.logicalChecksumHex);

                // 4) Schema tampering (unexpected rogue table) MUST be rejected cleanly by SCHEMA_INVALID!
                mutateGenerationDb(dbFile, rawKey, db ->
                        db.execSQL("CREATE TABLE rogue_shadow_table(id TEXT PRIMARY KEY)"));
                try {
                    KanataM6GenerationStore.openAndVerifyGeneration(root, gen0.generationId, OLD_PW);
                    fail("Unexpected rogue table must fail Schema 005 verification");
                } catch (KanataDurableTxControl.TxControlException expected) {
                    assertEquals("SCHEMA_INVALID", expected.code);
                }
            } finally {
                Arrays.fill(rawKey, (byte) 0);
            }
        } finally {
            KanataM6GenerationStore.setWalCheckpointTestHookForTest(null);
            deleteKeystoreAliasQuiet(hAlias);
            deleteKeystoreAliasQuiet(aAlias);
        }
    }

    /**
     * RV-02 Group A: Real SQLite WAL Checkpoint Faults (NO filterCheckpointResult spoofing!).
     * Uses real concurrent SQLCipher connections inside isolated .wal-stage to manufacture genuine
     * SQLite WAL_CHECKPOINT_BUSY (active writer transaction) and WAL_CHECKPOINT_INCOMPLETE
     * (active read snapshot at earlier frame + newer committed WAL frames: 0 < ckpt < log).
     */
    @Test
    public void m604_wal_real_sqlite_checkpoint_faults() throws Exception {
        KanataDurableTxControl.KeyBackend kb = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        File walSubRoot = new File(testRoot, "wal-real-ctrl");
        String subHmac = hmacAlias + ".walreal";
        String subAead = aeadAlias + ".walreal";
        try {
            WalSeededState seeded = seedNonEmptyWalControlRoot(walSubRoot, subHmac, subAead);
            String gen0Id = seeded.gen0Id;
            String preCheckpointDbSha = seeded.preCheckpointDbSha;
            String preCheckpointWalSha = seeded.preCheckpointWalSha;
            KanataM6GenerationStore.ActiveGenerationHealth seededWalHealth = seeded.health;
            String dekBefore = seededWalHealth.dekFingerprintHex;

            // Real SQLite Fault A1: Active writer transaction holds WAL_WRITE_LOCK -> real busy != 0 -> WAL_CHECKPOINT_BUSY
            final AtomicBoolean busyHookTriggered = new AtomicBoolean(false);
            final AtomicReference<String> busyStage = new AtomicReference<>("");
            final AtomicReference<int[]> busyRawTuple = new AtomicReference<>(null);
            final AtomicReference<SQLiteDatabase> busyBlockerRef = new AtomicReference<>(null);
            try {
                runWalPrepareFaultStrictAssert(
                        walSubRoot, kb, gen0Id, preCheckpointDbSha, preCheckpointWalSha,
                        dekBefore, seededWalHealth.logicalChecksumHex,
                        "REAL_SQLITE_WRITER_BUSY",
                        "WAL_CHECKPOINT_BUSY",
                        "beforeWalCheckpoint",
                        busyHookTriggered, busyStage,
                        new KanataM6GenerationStore.WalCheckpointTestHook() {
                            @Override
                            public void beforeWalCheckpoint(File stageDb, File stageWal) throws Exception {
                                busyStage.set("beforeWalCheckpoint");
                                busyHookTriggered.set(true);
                                byte[] rk = KanataKeyEnvelope.rawSqlCipherKey(seeded.dek);
                                try {
                                    SQLiteDatabase blocker = SQLiteDatabase.openDatabase(
                                            stageDb.getPath(), rk, null,
                                            SQLiteDatabase.OPEN_READWRITE
                                                    | SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING
                                                    | SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                                            null, null);
                                    blocker.beginTransaction();
                                    blocker.execSQL("INSERT OR REPLACE INTO domain_command_receipts VALUES('cmd-real-busy', '5555555555555555555555555555555555555555555555555555555555555555', 'busy-hold')");
                                    busyBlockerRef.set(blocker);
                                } finally {
                                    Arrays.fill(rk, (byte) 0);
                                }
                            }

                            @Override
                            public void onCheckpointRawResult(int busy, int logFrames, int checkpointedFrames) {
                                busyRawTuple.set(new int[] { busy, logFrames, checkpointedFrames });
                            }
                        },
                        KanataDurableTxControl.FaultInjector.NONE,
                        null);
            } finally {
                SQLiteDatabase b = busyBlockerRef.getAndSet(null);
                if (b != null) {
                    try { b.endTransaction(); } catch (Exception ignored) {}
                    try { b.close(); } catch (Exception ignored) {}
                }
            }
            int[] rawBusy = busyRawTuple.get();
            assertNotNull("Real SQLite WAL checkpoint result must be observed", rawBusy);
            assertTrue("Real SQLite active writer must produce non-zero busy", rawBusy[0] != 0);

            // Real SQLite Fault A2: Open deferred read snapshot + newer committed frames -> real partial checkpoint (0 < ckpt < log)
            final AtomicBoolean incompleteHookTriggered = new AtomicBoolean(false);
            final AtomicReference<String> incompleteStage = new AtomicReference<>("");
            final AtomicReference<int[]> incompleteRawTuple = new AtomicReference<>(null);
            final AtomicReference<SQLiteDatabase> readerDbRef = new AtomicReference<>(null);
            final AtomicReference<Cursor> readerCursorRef = new AtomicReference<>(null);
            try {
                runWalPrepareFaultStrictAssert(
                        walSubRoot, kb, gen0Id, preCheckpointDbSha, preCheckpointWalSha,
                        dekBefore, seededWalHealth.logicalChecksumHex,
                        "REAL_SQLITE_READER_PARTIAL",
                        "WAL_CHECKPOINT_INCOMPLETE",
                        "beforeWalCheckpoint",
                        incompleteHookTriggered, incompleteStage,
                        new KanataM6GenerationStore.WalCheckpointTestHook() {
                            @Override
                            public void beforeWalCheckpoint(File stageDb, File stageWal) throws Exception {
                                incompleteStage.set("beforeWalCheckpoint");
                                incompleteHookTriggered.set(true);
                                byte[] rk = KanataKeyEnvelope.rawSqlCipherKey(seeded.dek);
                                try {
                                    // 1) Acquire pure READ snapshot at current WAL mxFrame (no WAL_WRITE_LOCK!).
                                    SQLiteDatabase reader = SQLiteDatabase.openDatabase(
                                            stageDb.getPath(), rk, null,
                                            SQLiteDatabase.OPEN_READWRITE
                                                    | SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING
                                                    | SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                                            null, null);
                                    reader.rawExecSQL("PRAGMA wal_autocheckpoint=0");
                                    reader.rawExecSQL("BEGIN DEFERRED");
                                    Cursor rc = reader.rawQuery("SELECT COUNT(*) FROM messages", null);
                                    assertTrue(rc.moveToFirst());
                                    readerDbRef.set(reader);
                                    readerCursorRef.set(rc);

                                    // 2) Commit additional frames on another writer connection AFTER reader's snapshot mark.
                                    SQLiteDatabase writer = SQLiteDatabase.openDatabase(
                                            stageDb.getPath(), rk, null,
                                            SQLiteDatabase.OPEN_READWRITE
                                                    | SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING
                                                    | SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                                            null, null);
                                    try {
                                        writer.rawExecSQL("PRAGMA wal_autocheckpoint=0");
                                        writer.beginTransactionNonExclusive();
                                        try {
                                            writer.execSQL("INSERT OR REPLACE INTO domain_command_receipts VALUES('cmd-real-part', '6666666666666666666666666666666666666666666666666666666666666666', 'after-snap')");
                                            writer.setTransactionSuccessful();
                                        } finally {
                                            writer.endTransaction();
                                        }
                                    } finally {
                                        writer.close();
                                    }
                                } finally {
                                    Arrays.fill(rk, (byte) 0);
                                }
                            }

                            @Override
                            public void onCheckpointRawResult(int busy, int logFrames, int checkpointedFrames) {
                                incompleteRawTuple.set(new int[] { busy, logFrames, checkpointedFrames });
                            }
                        },
                        KanataDurableTxControl.FaultInjector.NONE,
                        null);
            } finally {
                Cursor rc = readerCursorRef.getAndSet(null);
                if (rc != null) {
                    try { rc.close(); } catch (Exception ignored) {}
                }
                SQLiteDatabase rdb = readerDbRef.getAndSet(null);
                if (rdb != null) {
                    try { rdb.rawExecSQL("ROLLBACK"); } catch (Exception ignored) {}
                    try { rdb.close(); } catch (Exception ignored) {}
                }
            }
            int[] rawIncomplete = incompleteRawTuple.get();
            assertNotNull("Real SQLite partial checkpoint tuple must be recorded", rawIncomplete);
            assertTrue("Real SQLite partial checkpoint must report busy!=0 & 0<ckpt<log, got " + Arrays.toString(rawIncomplete),
                    rawIncomplete[0] != 0 && rawIncomplete[2] > 0 && rawIncomplete[2] < rawIncomplete[1]);

            Log.i(TAG, "M604_WAL_REAL_SQLITE_FAULTS=" + new JSONObject()
                    .put("status", "PASS")
                    .put("realBusyTuple", new JSONArray(rawBusy))
                    .put("realIncompleteTuple", new JSONArray(rawIncomplete))
                    .put("sameDekPreserved", true)
                    .toString());
        } finally {
            KanataM6GenerationStore.setWalCheckpointTestHookForTest(null);
            deleteKeystoreAliasQuiet(subHmac);
            deleteKeystoreAliasQuiet(subAead);
        }
    }

    /**
     * RV-02 Group B: Synthetic Hook Error Injection, File Faults, OS SIGKILL & Full Parity Completion.
     */
    @Test
    public void m604_wal_checkpoint_crash_consistency() throws Exception {
        KanataDurableTxControl.KeyBackend kb = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        File walSubRoot = new File(testRoot, "wal-crash-ctrl");
        String subHmac = hmacAlias + ".wal";
        String subAead = aeadAlias + ".wal";
        try {
            WalSeededState seeded = seedNonEmptyWalControlRoot(walSubRoot, subHmac, subAead);
            String gen0Id = seeded.gen0Id;
            File gen0Db = KanataDurableTxControl.generationDbFile(walSubRoot, gen0Id);
            String preCheckpointDbSha = seeded.preCheckpointDbSha;
            String preCheckpointWalSha = seeded.preCheckpointWalSha;
            KanataM6GenerationStore.ActiveGenerationHealth seededWalHealth = seeded.health;
            String dekBefore = seededWalHealth.dekFingerprintHex;

            // Synthetic Hook B1: filterCheckpointResult -> WAL_CHECKPOINT_BUSY
            final AtomicBoolean synBusyHook = new AtomicBoolean(false);
            final AtomicReference<String> synBusyStage = new AtomicReference<>("");
            runWalPrepareFaultStrictAssert(
                    walSubRoot, kb, gen0Id, preCheckpointDbSha, preCheckpointWalSha,
                    dekBefore, seededWalHealth.logicalChecksumHex,
                    "SYNTHETIC_WAL_CHECKPOINT_BUSY",
                    "WAL_CHECKPOINT_BUSY",
                    "filterCheckpointResult",
                    synBusyHook, synBusyStage,
                    new KanataM6GenerationStore.WalCheckpointTestHook() {
                        @Override
                        public int[] filterCheckpointResult(int busy, int logFrames, int checkpointedFrames) {
                            synBusyStage.set("filterCheckpointResult");
                            synBusyHook.set(true);
                            return new int[] { 1, logFrames, checkpointedFrames };
                        }
                    },
                    KanataDurableTxControl.FaultInjector.NONE,
                    null);

            // Synthetic Hook B2: filterCheckpointResult -> WAL_CHECKPOINT_INCOMPLETE
            final AtomicBoolean synIncHook = new AtomicBoolean(false);
            final AtomicReference<String> synIncStage = new AtomicReference<>("");
            runWalPrepareFaultStrictAssert(
                    walSubRoot, kb, gen0Id, preCheckpointDbSha, preCheckpointWalSha,
                    dekBefore, seededWalHealth.logicalChecksumHex,
                    "SYNTHETIC_WAL_CHECKPOINT_INCOMPLETE",
                    "WAL_CHECKPOINT_INCOMPLETE",
                    "filterCheckpointResult",
                    synIncHook, synIncStage,
                    new KanataM6GenerationStore.WalCheckpointTestHook() {
                        @Override
                        public int[] filterCheckpointResult(int busy, int logFrames, int checkpointedFrames) {
                            synIncStage.set("filterCheckpointResult");
                            synIncHook.set(true);
                            return new int[] { 0, Math.max(2, logFrames), 0 };
                        }
                    },
                    KanataDurableTxControl.FaultInjector.NONE,
                    null);

            // Synthetic Hook B3: afterWalCheckpointBeforePromote crash -> SIMULATED_CRASH_AFTER_WAL_CHECKPOINT
            final AtomicBoolean postCkptHook = new AtomicBoolean(false);
            final AtomicReference<String> postCkptStage = new AtomicReference<>("");
            runWalPrepareFaultStrictAssert(
                    walSubRoot, kb, gen0Id, preCheckpointDbSha, preCheckpointWalSha,
                    dekBefore, seededWalHealth.logicalChecksumHex,
                    "SYNTHETIC_WAL_POST_CKPT_CRASH",
                    null,
                    "afterWalCheckpointBeforePromote",
                    postCkptHook, postCkptStage,
                    new KanataM6GenerationStore.WalCheckpointTestHook() {
                        @Override
                        public void afterWalCheckpointBeforePromote(File stageDb, File targetDb) throws Exception {
                            postCkptStage.set("afterWalCheckpointBeforePromote");
                            postCkptHook.set(true);
                            throw new IOException("SIMULATED_CRASH_AFTER_WAL_CHECKPOINT");
                        }
                    },
                    KanataDurableTxControl.FaultInjector.NONE,
                    "SIMULATED_CRASH_AFTER_WAL_CHECKPOINT");

            // Synthetic FaultInjector B4: beforeFileWrite("record") -> SIMULATED_PRE_PREPARED_ENOSPC
            final AtomicBoolean prePrepHook = new AtomicBoolean(false);
            final AtomicReference<String> prePrepStage = new AtomicReference<>("");
            runWalPrepareFaultStrictAssert(
                    walSubRoot, kb, gen0Id, preCheckpointDbSha, preCheckpointWalSha,
                    dekBefore, seededWalHealth.logicalChecksumHex,
                    "SYNTHETIC_BEFORE_PREPARED_RECORD",
                    null,
                    "beforeFileWrite:record",
                    prePrepHook, prePrepStage,
                    null,
                    new KanataDurableTxControl.FaultInjector() {
                        @Override
                        public void beforeFileWrite(String targetLabel) throws IOException {
                            if ("record".equals(targetLabel)) {
                                prePrepStage.set("beforeFileWrite:record");
                                prePrepHook.set(true);
                                throw new IOException("SIMULATED_PRE_PREPARED_ENOSPC");
                            }
                        }
                    },
                    "SIMULATED_PRE_PREPARED_ENOSPC");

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
                    ctx, walSubRoot, OLD_PW, currentRotationHead(walSubRoot, kb), "wal-cold-start-sigkill", kb);
            assertEquals("previous", recAfterSigkill.getString("convergedDirection"));
            assertFalse(recAfterSigkill.getBoolean("blocked"));
            assertFalse(recAfterSigkill.toString().contains("GENERATION_DB_MISMATCH"));
            KanataM6GenerationStore.ActiveGenerationHealth postSigkillHealth =
                    KanataM6GenerationStore.openAuthoritativeActiveGeneration(ctx, walSubRoot, OLD_PW, kb);
            assertEquals(40L, postSigkillHealth.messageCount);
            assertEquals(dekBefore, postSigkillHealth.dekFingerprintHex);
            assertEquals(seededWalHealth.logicalChecksumHex, postSigkillHealth.logicalChecksumHex);
            assertTrue(postSigkillHealth.integrityOk);
            assertTrue(postSigkillHealth.cipherIntegrityOk);
            assertTrue(postSigkillHealth.foreignKeysOk);

            // 6) Complete successful Same-DEK rotation starting from non-empty WAL generation!
            KanataDurableTxControl.AuthoritativeState ready =
                    KanataDurableTxControl.probe(ctx, walSubRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
            KanataDurableTxControl.ControlRecord gated = KanataM6RestoreBridgePlugin.executeBeginRotationGateAndDrain(
                    ctx, walSubRoot, "rot-wal-final-1", "wal-owner", ready.headRecord.epoch + 1L,
                    ready.headRecord.sequence, ready.headRecord.recordDigest,
                    Collections.singletonList("kanata-sqlite"),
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
            KanataM6RestoreBridgePlugin.executeCleanupRotationRetired(ctx, walSubRoot, currentRotationHead(walSubRoot, kb), kb, KanataDurableTxControl.FaultInjector.NONE);

            KanataM6GenerationStore.ActiveGenerationHealth finalTarget =
                    KanataM6GenerationStore.openAuthoritativeActiveGeneration(ctx, walSubRoot, NEW_PW, kb);
            assertEquals(40L, finalTarget.messageCount);
            assertEquals(dekBefore, finalTarget.dekFingerprintHex);
            assertEquals(seededWalHealth.logicalChecksumHex, finalTarget.logicalChecksumHex);
            assertEquals(seededWalHealth.schemaDigestHex, finalTarget.schemaDigestHex);
            assertTrue(finalTarget.integrityOk && finalTarget.cipherIntegrityOk && finalTarget.foreignKeysOk);
            File targetWal = new File(KanataDurableTxControl.generationDbFile(walSubRoot, targetGenId).getPath() + "-wal");
            assertFalse("Target generation must hold self-contained DB with zero pending WAL frames",
                    targetWal.isFile() && targetWal.length() > 0L);

            Log.i(TAG, "M604_WAL_CHECKPOINT_CONSISTENCY=" + new JSONObject()
                    .put("status", "PASS")
                    .put("committedMessagesPreserved", finalTarget.messageCount)
                    .put("coveredTableCount", finalTarget.coveredTableCount)
                    .put("fullLogicalChecksumMatched", seededWalHealth.logicalChecksumHex.equals(finalTarget.logicalChecksumHex))
                    .put("preCheckpointPrevShaPreserved", true)
                    .put("sameDekPreserved", dekBefore.equals(finalTarget.dekFingerprintHex))
                    .toString());
        } finally {
            KanataM6GenerationStore.setWalCheckpointTestHookForTest(null);
            deleteKeystoreAliasQuiet(subHmac);
            deleteKeystoreAliasQuiet(subAead);
        }
    }

    private interface DbMutator {
        void mutate(SQLiteDatabase db) throws Exception;
    }

    private static void mutateGenerationDb(File dbFile, byte[] rawKey, DbMutator mutator) throws Exception {
        SQLiteDatabase db = SQLiteDatabase.openDatabase(
                dbFile.getPath(), rawKey, null,
                SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.NO_LOCALIZED_COLLATORS, null, null);
        try {
            db.setForeignKeyConstraintsEnabled(true);
            mutator.mutate(db);
            try (Cursor c = db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null)) {
                c.moveToFirst();
            }
        } finally {
            db.close();
        }
        new File(dbFile.getPath() + "-wal").delete();
        new File(dbFile.getPath() + "-shm").delete();
    }

    private static final class WalSeededState {
        final String gen0Id;
        final byte[] dek;
        final String preCheckpointDbSha;
        final String preCheckpointWalSha;
        final KanataM6GenerationStore.ActiveGenerationHealth health;

        WalSeededState(
                String gen0Id,
                byte[] dek,
                String preCheckpointDbSha,
                String preCheckpointWalSha,
                KanataM6GenerationStore.ActiveGenerationHealth health) {
            this.gen0Id = gen0Id;
            this.dek = dek;
            this.preCheckpointDbSha = preCheckpointDbSha;
            this.preCheckpointWalSha = preCheckpointWalSha;
            this.health = health;
        }
    }

    private WalSeededState seedNonEmptyWalControlRoot(File walSubRoot, String subHmac, String subAead) throws Exception {
        KanataDurableTxControl.KeyBackend kb = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        KanataDurableTxControl.GenerationRegistration seedReg =
                KanataM6GenerationStore.createInitialGenerationWithPopulator(
                        walSubRoot,
                        "gen-wal-0",
                        OLD_PW,
                        (dbFile, rawKey) -> KanataM6SyntheticDataset.populateUniformDataset(
                                dbFile, rawKey, catalog, 30));
        String gen0Id = seedReg.generationId;
        File gen0Db = KanataDurableTxControl.generationDbFile(walSubRoot, gen0Id);
        File gen0Env = KanataDurableTxControl.generationEnvelopeFile(walSubRoot, gen0Id);

        org.json.JSONObject envHeader = KanataKeyEnvelope.readHeader(new android.util.AtomicFile(gen0Env));
        byte[] kek = KanataM6GenerationStore.deriveLocalKek(OLD_PW, envHeader.getString("salt"));
        byte[] dek = KanataKeyEnvelope.unwrap(kek, envHeader);
        byte[] rawKey = KanataKeyEnvelope.rawSqlCipherKey(dek);
        Arrays.fill(kek, (byte) 0);

        File snapshotDb = new File(testRoot, "snap-" + UUID.randomUUID().toString().substring(0, 6) + ".db");
        File snapshotWal = new File(snapshotDb.getPath() + "-wal");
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
        return new WalSeededState(gen0Id, dek, preCheckpointDbSha, preCheckpointWalSha, seededWalHealth);
    }

    private static boolean hasThrowableOrMessageInChain(Throwable t, String codeOrMsg) {
        Throwable cur = t;
        while (cur != null) {
            if (cur instanceof KanataDurableTxControl.TxControlException) {
                if (codeOrMsg.equals(((KanataDurableTxControl.TxControlException) cur).code)) {
                    return true;
                }
            }
            String msg = cur.getMessage();
            if (msg != null && msg.contains(codeOrMsg)) {
                return true;
            }
            cur = cur.getCause();
        }
        return false;
    }

    private void runWalPrepareFaultStrictAssert(
            File walSubRoot,
            KanataDurableTxControl.KeyBackend kb,
            String gen0Id,
            String preCheckpointDbSha,
            String preCheckpointWalSha,
            String dekBefore,
            String expectedLogicalChecksumHex,
            String faultLabel,
            String expectedTxCode,
            String expectedStage,
            AtomicBoolean hookTriggered,
            AtomicReference<String> actualStage,
            KanataM6GenerationStore.WalCheckpointTestHook walHook,
            KanataDurableTxControl.FaultInjector fi,
            String expectedCauseSubstring) throws Exception {
        KanataDurableTxControl.AuthoritativeState st =
                KanataDurableTxControl.probe(ctx, walSubRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
        assertFalse(st.blocked);
        String owner = "wal-fault-" + faultLabel;
        KanataDurableTxControl.ControlRecord gated = KanataM6RestoreBridgePlugin.executeBeginRotationGateAndDrain(
                ctx, walSubRoot, "rot-wal-" + UUID.randomUUID().toString().substring(0, 6),
                owner, st.headRecord.epoch + 1L, st.headRecord.sequence, st.headRecord.recordDigest,
                Collections.singletonList("kanata-sqlite"),
                kb, KanataDurableTxControl.FaultInjector.NONE);
        Throwable caughtFault = null;
        try {
            KanataM6GenerationStore.setWalCheckpointTestHookForTest(walHook);
            try {
                KanataM6RestoreBridgePlugin.executePrepareRotationTransaction(
                        ctx, walSubRoot, gated.txnId, owner, gated.epoch,
                        gated.sequence, gated.recordDigest, OLD_PW, NEW_PW,
                        "{}", kb, fi);
                fail("Expected fault failure at " + faultLabel);
            } catch (Throwable fault) {
                caughtFault = fault;
            }
        } finally {
            KanataM6GenerationStore.setWalCheckpointTestHookForTest(null);
        }

        // Strict fault-injection assertions (Requirement 4.3):
        assertNotNull("Expected fault exception for " + faultLabel, caughtFault);
        assertTrue("Hook must trigger for " + faultLabel, hookTriggered.get());
        assertEquals("Fault stage mismatch for " + faultLabel, expectedStage, actualStage.get());
        if (expectedTxCode != null) {
            assertTrue("Expected TxControl code/message " + expectedTxCode + " for " + faultLabel + ", got " + caughtFault,
                    hasThrowableOrMessageInChain(caughtFault, expectedTxCode));
        }
        if (expectedCauseSubstring != null) {
            assertTrue("Expected cause " + expectedCauseSubstring + " for " + faultLabel + ", got " + caughtFault,
                    hasThrowableOrMessageInChain(caughtFault, expectedCauseSubstring));
        }

        // Previous DB & WAL files on disk MUST remain byte-identical to GATE snapshot!
        File gen0Db = KanataDurableTxControl.generationDbFile(walSubRoot, gen0Id);
        File gen0Wal = new File(gen0Db.getPath() + "-wal");
        assertEquals("Previous DB SHA drifted after " + faultLabel, preCheckpointDbSha, KanataDurableTxControl.sha256FileHex(gen0Db));
        assertEquals("Previous WAL SHA drifted after " + faultLabel, preCheckpointWalSha, KanataDurableTxControl.sha256FileHex(gen0Wal));

        // Authoritative recovery to previous MUST succeed with ZERO GENERATION_DB_MISMATCH and ZERO data loss!
        JSONObject recovered = KanataM6RestoreBridgePlugin.executeRecoverRotationAuthoritative(
                ctx, walSubRoot, OLD_PW, currentRotationHead(walSubRoot, kb), "wal-rec-" + faultLabel, kb);
        assertEquals("previous", recovered.getString("convergedDirection"));
        assertFalse(recovered.getBoolean("blocked"));
        assertFalse("Recovered response must never contain GENERATION_DB_MISMATCH",
                recovered.toString().contains("GENERATION_DB_MISMATCH"));
        KanataM6GenerationStore.ActiveGenerationHealth health =
                KanataM6GenerationStore.openAuthoritativeActiveGeneration(ctx, walSubRoot, OLD_PW, kb);
        assertEquals(gen0Id, health.activeGenerationId);
        assertEquals(40L, health.messageCount);
        assertEquals(preCheckpointDbSha, health.dbSha256Hex);
        assertEquals("Same-DEK invariant broken after " + faultLabel, dekBefore, health.dekFingerprintHex);
        assertEquals("Full-table logical checksum diverged after " + faultLabel,
                expectedLogicalChecksumHex, health.logicalChecksumHex);
        assertTrue(health.integrityOk && health.cipherIntegrityOk && health.foreignKeysOk);
    }

    @Test
    public void m604_f07_crossProcessSigkillFinalizedCleanupPendingFourParticipants() throws Exception {
        KanataDurableTxControl.KeyBackend kb = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        String suffix = UUID.randomUUID().toString().substring(0, 6);
        File subRoot = new File(testRoot, "ctrl-fr-4p-" + suffix);
        String subHmac = hmacAlias + ".fr4p." + suffix;
        String subAead = aeadAlias + ".fr4p." + suffix;
        try {
            String gen0Id = seedFreshControlRoot(subRoot, subHmac, subAead);
            KanataDurableTxControl.AuthoritativeState initProbe = KanataDurableTxControl.probe(
                    ctx, subRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
            KanataM6GenerationStore.ActiveGenerationHealth gen0Health =
                    KanataM6GenerationStore.openAndVerifyGeneration(subRoot, gen0Id, OLD_PW);

            String ownerId = "fr4p-worker-owner";
            long nextEpoch = initProbe.headRecord.epoch + 1L;
            String taskId = "m604_after_finalized_before_cleanup";
            String predictedTxnId = "rot-sigkill-" + taskId;
            String prevDigest = KanataDurableTxControl.sha256Hex("fr4p-chat-prev".getBytes(StandardCharsets.UTF_8));
            String targetDigest = KanataDurableTxControl.sha256Hex("fr4p-chat-target".getBytes(StandardCharsets.UTF_8));
            String idDigest = KanataDurableTxControl.sha256Hex("fr4p-chat-id".getBytes(StandardCharsets.UTF_8));
            String kPrev = KanataDurableTxControl.sha256Hex("fr4p-k-prev".getBytes(StandardCharsets.UTF_8));
            String kTarget = KanataDurableTxControl.sha256Hex("fr4p-k-target".getBytes(StandardCharsets.UTF_8));
            String authPrev = KanataDurableTxControl.sha256Hex("fr4p-auth-prev".getBytes(StandardCharsets.UTF_8));
            String authTarget = KanataDurableTxControl.sha256Hex("fr4p-auth-target".getBytes(StandardCharsets.UTF_8));

            JSONObject preGatePayload = new JSONObject()
                    .put("version", 1)
                    .put("kind", KanataM6RestoreBridgePlugin.ROTATION_TX_KIND)
                    .put("scope", KanataM6RestoreBridgePlugin.ROTATION_TX_SCOPE)
                    .put("txnId", predictedTxnId).put("ownerId", ownerId).put("epoch", nextEpoch)
                    .put("chat", new JSONObject()
                            .put("hasPreviousHeader", true).put("previousDigest", prevDigest).put("previousIdentityDigest", idDigest)
                            .put("previousArchiveKeys", new JSONArray(Collections.singletonList(kPrev)))
                            .put("hasTargetHeader", false).put("targetDigest", "").put("targetIdentityDigest", "")
                            .put("targetArchiveKeys", new JSONArray()));
            JSONObject prepPayload = new JSONObject()
                    .put("version", 1)
                    .put("kind", KanataM6RestoreBridgePlugin.ROTATION_TX_KIND)
                    .put("scope", KanataM6RestoreBridgePlugin.ROTATION_TX_SCOPE)
                    .put("txnId", predictedTxnId).put("ownerId", ownerId).put("epoch", nextEpoch)
                    .put("chat", new JSONObject()
                            .put("hasPreviousHeader", true).put("previousDigest", prevDigest).put("previousIdentityDigest", idDigest)
                            .put("previousArchiveKeys", new JSONArray(Collections.singletonList(kPrev)))
                            .put("hasTargetHeader", true).put("targetDigest", targetDigest).put("targetIdentityDigest", idDigest)
                            .put("targetArchiveKeys", new JSONArray(Collections.singletonList(kTarget))))
                    .put("auth", new JSONObject().put("previousDigest", authPrev).put("targetDigest", authTarget));

            File workDir = new File(testRoot, "wk-fr4p-" + suffix);
            assertTrue(workDir.mkdirs());
            File readyFile = new File(workDir, "worker_ready.json");
            File errFile = new File(workDir, "worker_error.txt");

            Intent intent = new Intent(ctx, KanataM6KillableWorkerService.class);
            intent.setAction(KanataM6KillableWorkerService.ACTION_M604_ROTATION_SIGKILL);
            intent.putExtra(KanataM6KillableWorkerService.EXTRA_WORK_DIR, workDir.getAbsolutePath());
            intent.putExtra(KanataM6KillableWorkerService.EXTRA_TASK_ID, taskId);
            intent.putExtra(KanataM6KillableWorkerService.EXTRA_CONTROL_ROOT, subRoot.getAbsolutePath());
            intent.putExtra(KanataM6KillableWorkerService.EXTRA_MASTER_PASSWORD, OLD_PW);
            intent.putExtra(KanataM6KillableWorkerService.EXTRA_NEW_MASTER_PASSWORD, NEW_PW);
            intent.putExtra(KanataM6KillableWorkerService.EXTRA_PAUSE_STAGE,
                    KanataM6KillableWorkerService.STAGE_M604_AFTER_FINALIZED_BEFORE_CLEANUP);
            intent.putExtra(KanataM6KillableWorkerService.EXTRA_OWNER_ID, ownerId);
            intent.putExtra(KanataM6KillableWorkerService.EXTRA_PARTICIPANTS,
                    new String[] { "auth", "passwords", "chat", "kanata-sqlite" });
            intent.putExtra(KanataM6KillableWorkerService.EXTRA_CHAT_PREGATE_JSON, preGatePayload.toString());
            intent.putExtra(KanataM6KillableWorkerService.EXTRA_PARTICIPANT_PAYLOAD_JSON, prepPayload.toString());
            ctx.startService(intent);

            long deadline = SystemClock.elapsedRealtime() + 45_000L;
            while (SystemClock.elapsedRealtime() < deadline) {
                if (errFile.exists()) {
                    fail("Worker failed: " + new String(
                            KanataM6SchemeCExporter.readSmallFileBounded(errFile, 16384), StandardCharsets.UTF_8));
                }
                if (readyFile.exists() && readyFile.length() > 0) break;
                SystemClock.sleep(50L);
            }
            assertTrue("Worker did not pause at FINALIZED+CLEANUP_PENDING", readyFile.exists());
            JSONObject ready = new JSONObject(new String(
                    KanataM6SchemeCExporter.readSmallFileBounded(readyFile, 16384), StandardCharsets.UTF_8));
            int workerPid = ready.getInt("pid");
            assertNotEquals(Process.myPid(), workerPid);
            Process.killProcess(workerPid);
            SystemClock.sleep(350L);

            KanataDurableWriterCoordinator.resetForSyntheticTest();
            KanataSqlitePlugin.resetAdmissionForSyntheticTest();

            KanataDurableTxControl.AuthoritativeState afterKill = KanataDurableTxControl.probe(
                    ctx, subRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
            assertTrue(afterKill.blocked);
            assertEquals(KanataDurableTxControl.STATE_FINALIZED, afterKill.headRecord.state);
            assertEquals(KanataDurableTxControl.CLEANUP_PENDING, afterKill.headRecord.cleanupStatus);
            assertEquals("BLOCKED_FINALIZED_CLEANUP_PENDING", afterKill.recoveryAction);
            assertNull(KanataDurableWriterCoordinator.tryAcquireLease(ctx, subRoot, "sigkill-fr4p-blocked"));

            JSONObject mat = KanataM6RestoreBridgePlugin.executeReadRotationRecoveryMaterial(
                    ctx, subRoot, predictedTxnId, ownerId, nextEpoch, kb);
            assertEquals(targetDigest, mat.getJSONObject("chat").getString("targetDigest"));
            assertEquals(kTarget, mat.getJSONObject("chat").getJSONArray("targetArchiveKeys").getString(0));

            JSONObject rec1 = KanataM6RestoreBridgePlugin.executeRecoverRotationAuthoritative(
                    ctx, subRoot, NEW_PW, currentRotationHead(subRoot, kb), "fr4p-cold-recover", kb);
            assertTrue("Recovery must remain blocked until JS participants confirm", rec1.getBoolean("blocked"));
            assertFalse(rec1.getBoolean("recovered"));
            assertEquals("PENDING", rec1.getString("cleanupStatus"));

            KanataDurableTxControl.AuthoritativeState afterSqlOnly = KanataDurableTxControl.probe(
                    ctx, subRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
            assertTrue(afterSqlOnly.headRecord.cleanupCompletedParticipants.contains("kanata-sqlite"));
            assertTrue(afterSqlOnly.headRecord.cleanupPendingParticipants.contains("chat"));
            assertNull(KanataDurableWriterCoordinator.tryAcquireLease(ctx, subRoot, "still-blocked-pending-js"));

            JSONObject partRes = KanataM6RestoreBridgePlugin.executeConfirmRotationCleanup(
                    ctx, subRoot, currentRotationHead(subRoot, kb),
                    Arrays.asList("chat", "auth"), kb, KanataDurableTxControl.FaultInjector.NONE);
            assertTrue(partRes.getBoolean("blocked"));
            assertEquals("PENDING", partRes.getString("cleanupStatus"));

            JSONObject finalRes = KanataM6RestoreBridgePlugin.executeConfirmRotationCleanup(
                    ctx, subRoot, currentRotationHead(subRoot, kb),
                    Collections.singletonList("passwords"), kb, KanataDurableTxControl.FaultInjector.NONE);
            assertFalse(finalRes.getBoolean("blocked"));
            assertTrue(finalRes.getBoolean("ready"));
            assertEquals("COMPLETE", finalRes.getString("cleanupStatus"));
            assertEquals(KanataDurableWriterCoordinator.AdmissionState.OPEN,
                    KanataDurableWriterCoordinator.getAdmissionState());

            KanataM6GenerationStore.ActiveGenerationHealth afterHealth =
                    KanataM6GenerationStore.openAuthoritativeActiveGeneration(ctx, subRoot, NEW_PW, kb);
            assertNotEquals(gen0Id, afterHealth.activeGenerationId);
            assertEquals(gen0Health.dekFingerprintHex, afterHealth.dekFingerprintHex);
            assertEquals(30L, afterHealth.messageCount);
            assertFalse(KanataDurableTxControl.generationDir(subRoot, gen0Id).exists());
        } finally {
            deleteKeystoreAliasQuiet(subHmac);
            deleteKeystoreAliasQuiet(subAead);
        }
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
    private RotationHeadBinding currentRotationHead(File root, KanataDurableTxControl.KeyBackend kb)
            throws KanataDurableTxControl.TxControlException {
        return new RotationHeadBinding(KanataDurableTxControl.probe(ctx, root, kb, KanataDurableTxControl.FaultInjector.NONE).headRecord);
    }

}
