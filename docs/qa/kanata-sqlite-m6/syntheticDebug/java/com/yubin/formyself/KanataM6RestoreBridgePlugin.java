package com.yubin.formyself;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import androidx.activity.result.ActivityResult;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Isolated synthetic-only Capacitor Bridge plugin (com.yubin.formyself.m2qa ONLY; NEVER compiled in ordinary APK).
 *
 * Connects the real SettingsBackup -> PortableRestoreRuntime -> PortableRestoreCoordinator ->
 * RestoreCoordinator JS path directly to Native KanataDurableTxControl (G-04),
 * KanataM6GenerationStore (F06/N-06), and KanataM6StagingRestoreEngine (SQLCipher 4.17.0).
 */
@CapacitorPlugin(name = "KanataM6RestoreBridge")
public final class KanataM6RestoreBridgePlugin extends Plugin {
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final ConcurrentHashMap<String, AtomicBoolean> ACTIVE_STAGING_CANCELS = new ConcurrentHashMap<>();
    private static volatile File OVERRIDE_CONTROL_ROOT = null;
    private static volatile Uri TEST_PICKED_URI = null;
    private static volatile String TEST_PICKED_NAME = "synthetic-backup.kpb1";
    private static final AtomicBoolean TEST_FAIL_NEXT_VERIFY_APPLY = new AtomicBoolean(false);
    private static volatile Runnable TEST_AFTER_DRAIN_BEFORE_GATE_HOOK = null;
    private static volatile KanataDurableTxControl.FaultInjector TEST_GATE_FAULT_INJECTOR =
            KanataDurableTxControl.FaultInjector.NONE;
    private static volatile KanataDurableTxControl.FaultInjector TEST_CLEANUP_CONFIRM_FAULT_INJECTOR =
            KanataDurableTxControl.FaultInjector.NONE;
    private static final java.util.concurrent.CopyOnWriteArrayList<String> NATIVE_CALL_TRACE =
            new java.util.concurrent.CopyOnWriteArrayList<>();
    private static volatile JSONObject LAST_ROTATION_TELEMETRY = new JSONObject();

    public static synchronized void resetRotationTelemetryForTest() {
        LAST_ROTATION_TELEMETRY = new JSONObject();
    }

    public static synchronized JSONObject snapshotRotationTelemetryForTest() {
        try {
            return new JSONObject(LAST_ROTATION_TELEMETRY.toString());
        } catch (Exception ignored) {
            return new JSONObject();
        }
    }

    private static synchronized void updateRotationTelemetry(String key, Object value) {
        try {
            LAST_ROTATION_TELEMETRY.put(key, value);
        } catch (Exception ignored) {}
    }

    public static void setTestControlRootOverride(File controlRoot) {
        OVERRIDE_CONTROL_ROOT = controlRoot;
        KanataDurableTxControl.setTestControlRootOverride(controlRoot);
        KanataSqlitePlugin.resetAdmissionForSyntheticTest();
        KanataDurableWriterCoordinator.resetForSyntheticTest();
    }

    public static void setTestPickedDocument(Uri uri, String name) {
        TEST_PICKED_URI = uri;
        TEST_PICKED_NAME = name != null ? name : "synthetic-backup.kpb1";
    }

    public static void setTestFailNextVerifyApply(boolean fail) {
        TEST_FAIL_NEXT_VERIFY_APPLY.set(fail);
    }

    public static void setTestAfterDrainBeforeGateHook(Runnable hook) {
        TEST_AFTER_DRAIN_BEFORE_GATE_HOOK = hook;
    }

    public static void setTestGateFaultInjector(KanataDurableTxControl.FaultInjector injector) {
        TEST_GATE_FAULT_INJECTOR = injector != null ? injector : KanataDurableTxControl.FaultInjector.NONE;
    }

    public static void setTestCleanupConfirmFaultInjector(KanataDurableTxControl.FaultInjector injector) {
        TEST_CLEANUP_CONFIRM_FAULT_INJECTOR = injector != null ? injector : KanataDurableTxControl.FaultInjector.NONE;
    }

    public static void clearCallTrace() {
        NATIVE_CALL_TRACE.clear();
    }

    public static List<String> snapshotCallTrace() {
        return new ArrayList<>(NATIVE_CALL_TRACE);
    }

    private static void recordCall(String label) {
        NATIVE_CALL_TRACE.add(label);
    }

    private File controlRoot() {
        File ov = OVERRIDE_CONTROL_ROOT;
        return ov != null ? ov : KanataDurableTxControl.effectiveControlRoot(getContext());
    }

    private boolean activated() {
        return BuildConfig.KANATA_M2_SYNTHETIC
                && "com.yubin.formyself.m2qa".equals(getContext().getPackageName());
    }

    private boolean requireActivated(PluginCall call) {
        if (!activated()) {
            scrubSecrets(call);
            call.reject("SQLITE_PLUGIN_NOT_ACTIVATED", "SQLITE_PLUGIN_NOT_ACTIVATED");
            return false;
        }
        return true;
    }

    private static void scrubSecrets(PluginCall call) {
        if (call == null || call.getData() == null) return;
        call.getData().remove("backupPassword");
        call.getData().remove("localMasterPassword");
        call.getData().remove("currentPassword");
        call.getData().remove("newPassword");
        call.getData().remove("password");
    }

    private static String extractErrorCode(Throwable t) {
        if (t instanceof KanataDurableTxControl.TxControlException) {
            return ((KanataDurableTxControl.TxControlException) t).code;
        }
        if (t instanceof KanataM6PortableCrypto.PortableException) {
            return ((KanataM6PortableCrypto.PortableException) t).code;
        }
        String msg = t.getMessage();
        if (msg != null && msg.matches("[A-Z0-9_]{3,64}")) return msg;
        return "IO_FAILED";
    }

    @PluginMethod
    public void pickBackupDocument(PluginCall call) {
        if (!requireActivated(call)) return;
        recordCall("pickBackupDocument");
        Uri syntheticPicked = TEST_PICKED_URI;
        if (syntheticPicked != null) {
            JSObject out = new JSObject();
            out.put("uri", syntheticPicked.toString());
            out.put("name", TEST_PICKED_NAME);
            call.resolve(out);
            return;
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivityForResult(call, intent, "handlePickBackupResult");
    }

    @ActivityCallback
    private void handlePickBackupResult(PluginCall call, ActivityResult result) {
        if (call == null) return;
        if (result.getResultCode() != Activity.RESULT_OK || result.getData() == null || result.getData().getData() == null) {
            call.reject("CANCELLED", "CANCELLED");
            return;
        }
        Uri uri = result.getData().getData();
        JSObject out = new JSObject();
        out.put("uri", uri.toString());
        out.put("name", uri.getLastPathSegment() != null ? uri.getLastPathSegment() : "backup.kpb1");
        call.resolve(out);
    }

    @PluginMethod
    public void probeState(PluginCall call) {
        if (!requireActivated(call)) return;
        recordCall("probeState");
        WORKER.execute(() -> {
            try {
                File root = controlRoot();
                KanataDurableTxControl.KeyBackend kb = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
                KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.probe(
                        getContext(), root, kb, KanataDurableTxControl.FaultInjector.NONE);
                if (KanataSqlitePlugin.getAdmissionState() == KanataSqlitePlugin.AdmissionState.UNINITIALIZED) {
                    KanataSqlitePlugin.initializeAdmissionFromAuthoritativeState(getContext(), root, kb);
                }
                if (KanataDurableWriterCoordinator.getAdmissionState() == KanataDurableWriterCoordinator.AdmissionState.UNINITIALIZED) {
                    KanataDurableWriterCoordinator.initializeFromAuthoritativeState(getContext(), root, kb);
                }
                List<KanataM6StagingRestoreEngine.UnconfirmedEntry> unconfirmed =
                        KanataM6StagingRestoreEngine.inspectUnconfirmedTasks(new File(root, "unconfirmed-journals"));
                JSONArray uncArr = new JSONArray();
                for (KanataM6StagingRestoreEngine.UnconfirmedEntry e : unconfirmed) {
                    uncArr.put(unconfirmedEntryToJson(e));
                }
                JSONObject out = st.toJson();
                out.put("unconfirmed", uncArr);
                call.resolve(JSObject.fromJSONObject(out));
            } catch (Exception e) {
                call.reject(e.getMessage(), extractErrorCode(e));
            }
        });
    }

    @PluginMethod
    public void stageBackup(PluginCall call) {
        if (!requireActivated(call)) return;
        recordCall("stageBackup");
        final String sourceUriStr = call.getString("sourceUri", "");
        final String sourcePath = call.getString("sourcePath", "");
        final String backupPassword = call.getString("backupPassword", "");
        final String localMasterPassword = call.getString("localMasterPassword", "");
        final String ownerId = call.getString("ownerId", "ui-owner");
        final long sessionRevision = call.getData().optLong("sessionRevision", 0L);
        final long epoch = call.getData().optLong("epoch", 1L);
        final String taskId = call.getString("taskId", "m603-" + UUID.randomUUID().toString().substring(0, 12));
        final int batchSize = call.getInt("batchSize", KanataM6StagingRestoreEngine.DEFAULT_BATCH_SIZE);
        scrubSecrets(call);

        // R02.5: Atomic non-overwriting taskId registration in ACTIVE_STAGING_CANCELS!
        AtomicBoolean cancelFlag = new AtomicBoolean(false);
        if (ACTIVE_STAGING_CANCELS.putIfAbsent(taskId, cancelFlag) != null) {
            call.reject("Duplicate active staging taskId: " + taskId, "DUPLICATE_TASK_ID");
            return;
        }

        WORKER.execute(() -> {
            try {
                File root = controlRoot();
                KanataM6PortableCatalog catalog = KanataM6PortableCatalog.load(getContext());
                Uri uri = (sourceUriStr != null && !sourceUriStr.isEmpty()) ? Uri.parse(sourceUriStr) : null;
                File file = (sourcePath != null && !sourcePath.isEmpty()) ? new File(sourcePath) : null;

                KanataM6GenerationStore.StagedGenerationResult staged = KanataM6GenerationStore.stageKpb1IntoGeneration(
                        getContext(),
                        root,
                        uri,
                        file,
                        backupPassword,
                        localMasterPassword,
                        taskId,
                        ownerId,
                        sessionRevision,
                        epoch,
                        catalog,
                        batchSize,
                        cancelFlag,
                        new KanataM6StagingRestoreEngine.StagingHooks() {},
                        KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);

                JSONObject descriptor = new JSONObject()
                        .put("kind", "kanata-sqlite-generation-v1")
                        .put("generationId", staged.registration.generationId)
                        .put("taskId", taskId)
                        .put("absent", false)
                        .put("dbPath", KanataDurableTxControl.generationDbFile(root, staged.registration.generationId).getAbsolutePath())
                        .put("dbSha256Hex", staged.registration.dbSha256Hex)
                        .put("envelopePath", KanataDurableTxControl.generationEnvelopeFile(root, staged.registration.generationId).getAbsolutePath())
                        .put("envelopeSha256Hex", staged.registration.envelopeSha256Hex)
                        .put("stagingHandle", staged.stagingHandle)
                        .put("ownerId", ownerId)
                        .put("sessionRevision", sessionRevision)
                        .put("epoch", epoch)
                        .put("schemaVersion", 5)
                        .put("applicationId", 0x4b4e5441)
                        .put("schemaFingerprint", staged.registration.schemaFingerprint)
                        .put("datasetIdentity", staged.registration.datasetIdentity)
                        .put("totalBusinessRows", staged.registration.totalBusinessRows)
                        .put("tableCount", staged.registration.tableCount)
                        .put("transcriptHex", staged.artifact.transcriptHex)
                        .put("verified", true);

                JSONObject summary = new JSONObject()
                        .put("datasetIdentity", staged.artifact.datasetIdentity)
                        .put("worldCount", staged.artifact.worldCount)
                        .put("messageCount", staged.artifact.messageCount)
                        .put("totalBusinessRows", staged.artifact.metrics.totalBusinessRows)
                        .put("tableCount", staged.artifact.footerVerifiers.size())
                        .put("dekFingerprintHex", staged.dekFingerprintHex);

                JSONObject out = new JSONObject()
                        .put("stagingHandle", staged.stagingHandle)
                        .put("descriptor", descriptor)
                        .put("summary", summary)
                        .put("metrics", staged.artifact.metrics.toJson());
                call.resolve(JSObject.fromJSONObject(out));
            } catch (Exception e) {
                call.reject(e.getMessage(), extractErrorCode(e));
            } finally {
                ACTIVE_STAGING_CANCELS.remove(taskId, cancelFlag);
            }
        });
    }

    @PluginMethod
    public void cancelOrDestroyStaging(PluginCall call) {
        if (!requireActivated(call)) return;
        recordCall("cancelOrDestroyStaging");
        final String taskId = call.getString("taskId", "");
        final String generationId = call.getString("generationId", "");
        final String stagingHandle = call.getString("stagingHandle", "");
        AtomicBoolean active = ACTIVE_STAGING_CANCELS.get(taskId);
        if (active != null) active.set(true);

        WORKER.execute(() -> {
            try {
                boolean removed = false;
                if (generationId != null && !generationId.isEmpty()) {
                    removed = KanataDurableTxControl.destroyUnreferencedGeneration(
                            getContext(), controlRoot(), generationId, stagingHandle,
                            KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
                }
                JSObject out = new JSObject();
                out.put("cancelled", true);
                out.put("removed", removed);
                call.resolve(out);
            } catch (Exception e) {
                call.reject(e.getMessage(), extractErrorCode(e));
            }
        });
    }

    private static boolean isPrePersistenceReadOnlyRejection(Throwable error) {
        if (!(error instanceof KanataDurableTxControl.TxControlException txErr)) {
            return false;
        }
        String code = txErr.code;
        return "CAS_SEQUENCE_MISMATCH".equals(code)
                || "CAS_DIGEST_MISMATCH".equals(code)
                || "CAS_OWNER_OR_EPOCH_MISMATCH".equals(code)
                || "CAS_TXN_MISMATCH".equals(code)
                || "CAS_EPOCH_STALE".equals(code);
    }

    /**
     * Reusable linearizable Gate-and-Drain sequence:
     * closeAdmission -> awaitInFlightOperationsDrained -> drainAndRevokeAllInstances ->
     * probeAuthoritativeHead -> verifyPreviousGeneration -> prepareGateMaterials -> persist GATE ->
     * keep Admission CLOSED.
     */
    public static KanataDurableTxControl.ControlRecord executeBeginGateAndDrain(
            Context context,
            File root,
            String txnId,
            String ownerId,
            long epoch,
            long expectedSeq,
            String expectedDigest,
            String inputDigest,
            KanataDurableTxControl.KeyBackend keyBackend,
            KanataDurableTxControl.FaultInjector gateFaults) throws Exception {
        KanataDurableTxControl.KeyBackend kb = keyBackend != null
                ? keyBackend : KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        KanataDurableTxControl.FaultInjector fi = gateFaults != null
                ? gateFaults : KanataDurableTxControl.FaultInjector.NONE;

        boolean drainCompleted = false;
        boolean persistenceAttempted = false;
        try {
            // 1) Atomically close BOTH Native Writer (Preferences/Credentials/Todo/Reminder/Widget)
            //    and Native SQLite admission BEFORE draining (I-01 / I-04 / R03-02 / R03-03).
            KanataDurableWriterCoordinator.closeAdmission();
            KanataSqlitePlugin.closeAdmission();
            // 2) Wait deterministically on Condition for all in-flight Native writers and SQLite ops to finish (no sleep).
            KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
            KanataSqlitePlugin.awaitInFlightOperationsDrained();
            // 3) Revoke leases, safely rollback/close all active SQLite instances, and enter CLOSED.
            KanataSqlitePlugin.drainAndRevokeAllInstances();
            drainCompleted = true;

            // Synthetic-only deterministic test hook: pauses strictly AFTER drain and BEFORE GATE persistence.
            Runnable hook = TEST_AFTER_DRAIN_BEFORE_GATE_HOOK;
            if (hook != null) {
                hook.run();
            }

            // 4) Probe authoritative head while Admission stays CLOSED.
            KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.probe(
                    context, root, kb, KanataDurableTxControl.FaultInjector.NONE);
            if (!st.initialized || st.blocked || !"READY".equals(st.recoveryAction) || st.headRecord == null
                    || !KanataDurableTxControl.STATE_FINALIZED.equals(st.headRecord.state)) {
                throw new KanataDurableTxControl.TxControlException(
                        st.reasonCode != null && !st.reasonCode.isEmpty() ? st.reasonCode : "TX_CONTROL_BLOCKED",
                        "Cannot enter GATE from non-READY authoritative state: " + st.recoveryAction);
            }

            // 5) Verify previousGeneration & prepare GATE materials while no SQLite writer can enter.
            KanataDurableTxControl.GenerationRegistration curPrev = st.headRecord.previousGeneration;
            String activeGenId = st.headRecord.activeGenerationId != null ? st.headRecord.activeGenerationId : "";
            if (!activeGenId.isEmpty()) {
                File db = KanataDurableTxControl.generationDbFile(root, activeGenId);
                File env = KanataDurableTxControl.generationEnvelopeFile(root, activeGenId);
                if (!db.isFile() || !env.isFile()) {
                    throw new KanataDurableTxControl.TxControlException("GENERATION_MATERIAL_MISSING",
                            "Active generation materials missing for previousGeneration: " + activeGenId);
                }
                String dbSha = KanataDurableTxControl.sha256FileHex(db);
                String envSha = KanataDurableTxControl.sha256FileHex(env);
                if (curPrev == null || !activeGenId.equals(curPrev.generationId)
                        || !dbSha.equals(curPrev.dbSha256Hex) || !envSha.equals(curPrev.envelopeSha256Hex)) {
                    String datasetId = (st.headRecord.targetGeneration != null
                            && activeGenId.equals(st.headRecord.targetGeneration.generationId))
                            ? st.headRecord.targetGeneration.datasetIdentity
                            : (curPrev != null && activeGenId.equals(curPrev.generationId)
                                    ? curPrev.datasetIdentity : "active");
                    String schemaFp = (curPrev != null && !curPrev.schemaFingerprint.isEmpty())
                            ? curPrev.schemaFingerprint
                            : "8d4ede29039ca2958146250e618ee78e76163490e47eeaaab74b02dde852f39a";
                    String cipherProfile = (curPrev != null && !curPrev.cipherProfile.isEmpty())
                            ? curPrev.cipherProfile : "sqlcipher-4.17.0";
                    String kekDomain = (curPrev != null && !curPrev.kekBindingDomain.isEmpty())
                            ? curPrev.kekBindingDomain : "ForMyself/Kanata/KEK/v1";
                    long totalRows = (curPrev != null && activeGenId.equals(curPrev.generationId))
                            ? curPrev.totalBusinessRows : 0L;
                    int tableCount = (curPrev != null && curPrev.tableCount > 0) ? curPrev.tableCount : 50;
                    curPrev = new KanataDurableTxControl.GenerationRegistration(
                            activeGenId, false, "generations/" + activeGenId,
                            dbSha, envSha, schemaFp, cipherProfile, kekDomain, datasetId, totalRows, tableCount);
                }
            }

            // 6) Persist GATE atomically under control.lock. Admission remains strictly CLOSED afterward (I-04/I-05).
            persistenceAttempted = true;
            return KanataDurableTxControl.compareAndSetTransition(
                    context, root, txnId, ownerId, epoch, expectedSeq, expectedDigest,
                    KanataDurableTxControl.STATE_GATE, KanataDurableTxControl.DIR_NONE,
                    false, "", curPrev, null, activeGenId, inputDigest, "", "gate-drained",
                    "kanata-portable-restore", "kanata-portable-v1",
                    Arrays.asList("kanata", "todo", "settings", "vault"),
                    false, 0L, kb, fi);
        } catch (Exception e) {
            // I-06 Fail-Closed:
            // - Drain timeout / drain failure -> NEVER reopen; force Native Writer CLOSED.
            // - GATE persistence I/O failure or ambiguous outcome -> NEVER reopen.
            // - Only pure pre-persistence read-only CAS rejections whose disk state is verified
            //   unchanged READY at (expectedSeq, expectedDigest) with valid active route may reopen.
            if (!drainCompleted) {
                KanataDurableWriterCoordinator.markClosed();
                KanataSqlitePlugin.closeAdmission();
            } else if (!persistenceAttempted || isPrePersistenceReadOnlyRejection(e)) {
                KanataSqlitePlugin.reopenIfVerifiedUnchangedReady(context, root, expectedSeq, expectedDigest, kb);
                KanataDurableWriterCoordinator.reopenIfVerifiedUnchangedReady(context, root, expectedSeq, expectedDigest, kb);
            }
            throw e;
        }
    }

    @PluginMethod
    public void beginGateAndDrain(PluginCall call) {
        if (!requireActivated(call)) return;
        recordCall("beginGateAndDrain");
        final String txnId = call.getString("txnId", "txn-" + UUID.randomUUID().toString().substring(0, 12));
        final String ownerId = call.getString("ownerId", "ui-owner");
        final long epoch = call.getData().optLong("epoch", 1L);
        final long expectedSeq = call.getData().optLong("expectedSeq", 0L);
        final String expectedDigest = call.getString("expectedDigest", "");
        final String inputDigest = call.getString("inputDigest", "");

        WORKER.execute(() -> {
            try {
                File root = controlRoot();
                KanataDurableTxControl.ControlRecord gated = executeBeginGateAndDrain(
                        getContext(), root, txnId, ownerId, epoch, expectedSeq, expectedDigest, inputDigest,
                        KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                        TEST_GATE_FAULT_INJECTOR);
                call.resolve(JSObject.fromJSONObject(gated.toSummaryJson()));
            } catch (Exception e) {
                call.reject(e.getMessage(), extractErrorCode(e));
            }
        });
    }

    @PluginMethod
    public void prepareTransaction(PluginCall call) {
        if (!requireActivated(call)) return;
        recordCall("prepareTransaction");
        final String txnId = call.getString("txnId", "");
        final String ownerId = call.getString("ownerId", "");
        final long epoch = call.getData().optLong("epoch", 0L);
        final long expectedSeq = call.getData().optLong("expectedSeq", 0L);
        final String expectedDigest = call.getString("expectedDigest", "");
        final String stagingHandle = call.getString("stagingHandle", "");
        final long sessionRevision = call.getData().optLong("sessionRevision", 0L);
        final long stagingEpoch = call.getData().optLong("stagingEpoch", epoch);
        final String participantPayload = call.getString("participantPayloadJson", "{}");
        scrubSecrets(call);

        WORKER.execute(() -> {
            try {
                File root = controlRoot();
                // Verify Native HMAC-authenticated staging registration (rejects forged external descriptors!)
                JSONObject regCan = KanataDurableTxControl.verifyStagingRegistration(
                        getContext(), root, stagingHandle, ownerId, sessionRevision, stagingEpoch,
                        KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
                KanataDurableTxControl.GenerationRegistration targetGen =
                        KanataDurableTxControl.GenerationRegistration.fromJson(regCan.getJSONObject("generation"));
                String inputDigest = regCan.optString("inputDigest", "");

                KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.probe(
                        getContext(), root,
                        KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                        KanataDurableTxControl.FaultInjector.NONE);
                KanataDurableTxControl.GenerationRegistration prevGen = st.headRecord.previousGeneration != null
                        ? st.headRecord.previousGeneration
                        : KanataDurableTxControl.GenerationRegistration.absentGeneration("gen-prev-absent");

                // Persist encrypted sensitive recovery payload under independent AndroidKeyStore AES-256-GCM key.
                String payloadId = KanataDurableTxControl.writeEncryptedPayload(
                        getContext(), root, txnId, "recovery-state", targetGen.generationId,
                        participantPayload.getBytes(StandardCharsets.UTF_8),
                        KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                        KanataDurableTxControl.FaultInjector.NONE);

                KanataDurableTxControl.ControlRecord prepared = KanataDurableTxControl.compareAndSetTransition(
                        getContext(), root, txnId, ownerId, epoch, expectedSeq, expectedDigest,
                        KanataDurableTxControl.STATE_PREPARED, KanataDurableTxControl.DIR_NONE,
                        false, "", prevGen, targetGen, st.headRecord.activeGenerationId,
                        inputDigest, payloadId, "prepared-durable",
                        "kanata-portable-restore", "kanata-portable-v1",
                        st.headRecord.participants, false, 0L,
                        KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                        KanataDurableTxControl.FaultInjector.NONE);
                call.resolve(JSObject.fromJSONObject(prepared.toSummaryJson()));
            } catch (Exception e) {
                call.reject(e.getMessage(), extractErrorCode(e));
            }
        });
    }

    @PluginMethod
    public void authenticateAndIssueCapability(PluginCall call) {
        if (!requireActivated(call)) return;
        final String localMasterPassword = call.getString("localMasterPassword", "");
        final String txnId = call.getString("txnId", "");
        final String participantId = call.getString("participantId", "kanata");
        final String operation = call.getString("operation", KanataDurableTxControl.OP_COMMIT_DECISION);
        recordCall("authenticateAndIssueCapability:" + operation);
        final String generationId = call.getString("generationId", "");
        final String ownerId = call.getString("ownerId", "");
        final long epoch = call.getData().optLong("epoch", 0L);
        scrubSecrets(call);

        WORKER.execute(() -> {
            try {
                File root = controlRoot();
                // Recovery-dedicated authentication bypassing damaged Vault, legacy Kanata, and Settings!
                if (!KanataM6GenerationStore.verifyRecoveryPassword(root, localMasterPassword)) {
                    call.reject("AUTH_FAILED", "AUTH_FAILED");
                    return;
                }
                KanataDurableTxControl.RecoveryCapability cap = KanataDurableTxControl.issueRecoveryCapability(
                        getContext(), root, txnId, participantId, operation, generationId,
                        ownerId, epoch, KanataDurableTxControl.DEFAULT_CAPABILITY_TTL_MS,
                        KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
                call.resolve(JSObject.fromJSONObject(cap.toJson()));
            } catch (Exception e) {
                call.reject(e.getMessage(), extractErrorCode(e));
            }
        });
    }

    @PluginMethod
    public void commitDecision(PluginCall call) {
        if (!requireActivated(call)) return;
        final String txnId = call.getString("txnId", "");
        final String ownerId = call.getString("ownerId", "");
        final long epoch = call.getData().optLong("epoch", 0L);
        final long expectedSeq = call.getData().optLong("expectedSeq", 0L);
        final String expectedDigest = call.getString("expectedDigest", "");
        final String preparedDigest = call.getString("preparedDigest", "");
        final String direction = call.getString("direction", "");
        recordCall("commitDecision:" + direction);
        final JSONObject capObj = call.getObject("capability");

        WORKER.execute(() -> {
            try {
                File root = controlRoot();
                KanataDurableTxControl.RecoveryCapability cap = KanataDurableTxControl.RecoveryCapability.fromJson(capObj);
                try (KanataDurableTxControl.StableControlLock ignored = KanataDurableTxControl.acquireControlLock(root)) {
                    KanataDurableTxControl.verifyRecoveryCapabilityLocked(
                            getContext(), root, cap, "kanata", KanataDurableTxControl.OP_COMMIT_DECISION,
                            KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
                }
                KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.probe(
                        getContext(), root,
                        KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                        KanataDurableTxControl.FaultInjector.NONE);
                KanataDurableTxControl.GenerationRegistration chosen = KanataDurableTxControl.DIR_TARGET.equals(direction)
                        ? st.headRecord.targetGeneration : st.headRecord.previousGeneration;
                String activeGen = (chosen != null && !chosen.absent) ? chosen.generationId : "";
                KanataDurableTxControl.ControlRecord decided = KanataDurableTxControl.compareAndSetTransition(
                        getContext(), root, txnId, ownerId, epoch, expectedSeq, expectedDigest,
                        KanataDurableTxControl.STATE_DECISION, direction,
                        false, preparedDigest, st.headRecord.previousGeneration, st.headRecord.targetGeneration,
                        activeGen, st.headRecord.inputDigest, st.headRecord.payloadId, "decided-" + direction,
                        st.headRecord.kind, st.headRecord.scope, st.headRecord.participants,
                        false, 0L,
                        KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                        KanataDurableTxControl.FaultInjector.NONE);
                call.resolve(JSObject.fromJSONObject(decided.toSummaryJson()));
            } catch (Exception e) {
                call.reject(e.getMessage(), extractErrorCode(e));
            }
        });
    }

    @PluginMethod
    public void verifyAndApplyGeneration(PluginCall call) {
        if (!requireActivated(call)) return;
        recordCall("verifyAndApplyGeneration");
        final String localMasterPassword = call.getString("localMasterPassword", "");
        final JSONObject capObj = call.getObject("capability");
        scrubSecrets(call);

        WORKER.execute(() -> {
            try {
                if (TEST_FAIL_NEXT_VERIFY_APPLY.compareAndSet(true, false)) {
                    throw new KanataDurableTxControl.TxControlException("IO_FAILED",
                            "Injected post-DECISION interruption during verifyAndApplyGeneration");
                }
                File root = controlRoot();
                KanataDurableTxControl.RecoveryCapability cap = KanataDurableTxControl.RecoveryCapability.fromJson(capObj);
                KanataDurableTxControl.ControlRecord cur;
                try (KanataDurableTxControl.StableControlLock ignored = KanataDurableTxControl.acquireControlLock(root)) {
                    cur = KanataDurableTxControl.verifyRecoveryCapabilityLocked(
                            getContext(), root, cap, "kanata", KanataDurableTxControl.OP_APPLY_GENERATION,
                            KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
                }
                if (!KanataDurableTxControl.STATE_DECISION.equals(cur.state)) {
                    throw new KanataDurableTxControl.TxControlException("RECOVERY_CAPABILITY_STATE_INVALID",
                            "verifyAndApplyGeneration is strictly forbidden outside STATE_DECISION; current=" + cur.state);
                }
                KanataDurableTxControl.GenerationRegistration chosen = KanataDurableTxControl.DIR_TARGET.equals(cur.decisionDirection)
                        ? cur.targetGeneration : cur.previousGeneration;
                if (chosen == null || chosen.absent) {
                    call.resolve(new JSObject().put("absent", true).put("verified", true));
                    return;
                }
                KanataDurableTxControl.verifyGenerationMaterialsOnDisk(root, chosen);
                KanataM6GenerationStore.ActiveGenerationHealth health =
                        KanataM6GenerationStore.openAndVerifyGeneration(root, chosen.generationId, localMasterPassword);
                // R01.4 & R01.5: Persist HMAC-authenticated verification receipt required before FINALIZED!
                KanataDurableTxControl.recordDecisionGenerationVerified(
                        getContext(), root, cur, chosen,
                        KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
                call.resolve(JSObject.fromJSONObject(health.toJson()));
            } catch (Exception e) {
                call.reject(e.getMessage(), extractErrorCode(e));
            }
        });
    }

    @PluginMethod
    public void finalizeTransaction(PluginCall call) {
        if (!requireActivated(call)) return;
        recordCall("finalizeTransaction");
        final String txnId = call.getString("txnId", "");
        final String ownerId = call.getString("ownerId", "");
        final long epoch = call.getData().optLong("epoch", 0L);
        final long expectedSeq = call.getData().optLong("expectedSeq", 0L);
        final String expectedDigest = call.getString("expectedDigest", "");
        final String preparedDigest = call.getString("preparedDigest", "");
        final boolean gcRetired = Boolean.TRUE.equals(call.getBoolean("gcRetired", true));
        final JSONObject capObj = call.getObject("capability");

        WORKER.execute(() -> {
            try {
                File root = controlRoot();
                KanataDurableTxControl.RecoveryCapability cap = KanataDurableTxControl.RecoveryCapability.fromJson(capObj);
                KanataDurableTxControl.ControlRecord cur;
                try (KanataDurableTxControl.StableControlLock ignored = KanataDurableTxControl.acquireControlLock(root)) {
                    cur = KanataDurableTxControl.verifyRecoveryCapabilityLocked(
                            getContext(), root, cap, "kanata", KanataDurableTxControl.OP_FINALIZE,
                            KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
                }
                // R01.5: Prove the selected generation completed verification under DECISION before FINALIZED!
                KanataDurableTxControl.assertDecisionGenerationVerified(
                        getContext(), root, cur,
                        KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
                KanataDurableTxControl.ControlRecord fin = KanataDurableTxControl.compareAndSetTransition(
                        getContext(), root, txnId, ownerId, epoch, expectedSeq, expectedDigest,
                        KanataDurableTxControl.STATE_FINALIZED, cur.decisionDirection,
                        cur.abortOnly, preparedDigest, cur.previousGeneration, cur.targetGeneration,
                        cur.activeGenerationId, cur.inputDigest, cur.payloadId, "finalized",
                        cur.kind, cur.scope, cur.participants, false, 0L,
                        KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                        KanataDurableTxControl.FaultInjector.NONE);

                // I-05 / 4.5: Reopen ordinary SQLite & Native Writer admission ONLY after FINALIZED is persisted
                // and active generation routing is verified on disk!
                KanataSqlitePlugin.reopenAfterVerifiedFinalized(
                        getContext(), root, fin.activeGenerationId,
                        KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
                if (!KanataDurableWriterCoordinator.reopenAfterVerifiedFinalized(
                        getContext(), root, fin.activeGenerationId,
                        KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE)) {
                    throw new KanataDurableTxControl.TxControlException(
                            "WRITER_ADMISSION_REOPEN_FAILED",
                            "Failed to reopen Native writer admission after FINALIZED");
                }

                // F04: Separate GC cleanup outcome from FINALIZED commit success!
                String cleanupError = "";
                if (gcRetired) {
                    KanataDurableTxControl.GenerationRegistration retired =
                            KanataDurableTxControl.DIR_TARGET.equals(fin.decisionDirection)
                                    ? fin.previousGeneration : fin.targetGeneration;
                    if (retired != null && !retired.absent && !retired.generationId.equals(fin.activeGenerationId)) {
                        try {
                            KanataDurableTxControl.destroyUnreferencedGeneration(
                                    getContext(), root, retired.generationId, null,
                                    KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
                        } catch (Exception gcErr) {
                            cleanupError = extractErrorCode(gcErr);
                        }
                    }
                }
                JSONObject out = fin.toSummaryJson();
                out.put("finalized", true);
                out.put("cleanupError", cleanupError);
                call.resolve(JSObject.fromJSONObject(out));
            } catch (Exception e) {
                call.reject(e.getMessage(), extractErrorCode(e));
            }
        });
    }

    /**
     * Authoritative cold-start recovery entry point (F02 / G-04 / B-01).
     * Authenticates local master password directly against recovery verifier (bypassing damaged Vault,
     * legacy Kanata, and Settings), inspects authoritative head, and deterministically converges:
     * - GATE -> PREPARED(abortOnly) -> DECISION(previous) -> verify -> FINALIZED
     * - PREPARED -> DECISION(previous) -> verify -> FINALIZED
     * - DECISION(previous|target) -> verify/replay same irreversible direction -> FINALIZED
     * - FINALIZED -> no-op READY
     * - Corrupt / missing head / missing key / unknown version / legacy conflict -> stays BLOCKED!
     */
    /**
     * R01.7: Step 1 of Coordinator-driven Native cold-start recovery (`RestoreCoordinator.recover()`).
     * Authenticates local master password via recovery verifier (bypassing damaged Vault/Kanata/Settings),
     * drains active SQLite instances, advances undecided GATE/PREPARED to DECISION(previous) or takes over
     * epoch on irreversible DECISION(target|previous), and returns the authoritative DECISION state so
     * RestoreCoordinator executes `apply(selected)` (verifyAndApplyGeneration) -> `clear()` (finalizeTransaction).
     */
    @PluginMethod
    public void prepareRecoveryDecision(PluginCall call) {
        if (!requireActivated(call)) return;
        recordCall("prepareRecoveryDecision");
        final String localMasterPassword = call.getString("localMasterPassword", "");
        final String ownerId = call.getString("ownerId", "cold-start-recovery");
        scrubSecrets(call);

        WORKER.execute(() -> {
            try {
                File root = controlRoot();
                KanataDurableTxControl.KeyBackend kb = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
                KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.probe(
                        getContext(), root, kb, KanataDurableTxControl.FaultInjector.NONE);
                if (!st.initialized || st.headRecord == null
                        || "BLOCKED_CORRUPT_OR_UNKNOWN".equals(st.recoveryAction)
                        || "BLOCKED_LEGACY_CONFLICT".equals(st.recoveryAction)
                        || "BLOCKED_LEGACY_PENDING".equals(st.recoveryAction)) {
                    KanataSqlitePlugin.closeAdmission();
                    KanataDurableWriterCoordinator.closeAdmission();
                    throw new KanataDurableTxControl.TxControlException(st.reasonCode,
                            "Authoritative control state cannot auto-converge: " + st.recoveryAction);
                }
                if ("READY".equals(st.recoveryAction)) {
                    KanataSqlitePlugin.reopenAfterVerifiedFinalized(
                            getContext(), root, st.headRecord.activeGenerationId, kb);
                    if (!KanataDurableWriterCoordinator.reopenAfterVerifiedFinalized(
                            getContext(), root, st.headRecord.activeGenerationId, kb)) {
                        throw new KanataDurableTxControl.TxControlException(
                                "WRITER_ADMISSION_REOPEN_FAILED",
                                "Failed to reopen Native writer admission on READY head");
                    }
                    JSONObject out = st.toJson();
                    out.put("alreadyFinalized", true);
                    out.put("direction", "none");
                    call.resolve(JSObject.fromJSONObject(out));
                    return;
                }
                KanataSqlitePlugin.closeAdmission();
                KanataDurableWriterCoordinator.closeAdmission();
                if (!KanataM6GenerationStore.verifyRecoveryPassword(root, localMasterPassword)) {
                    throw new KanataDurableTxControl.TxControlException("AUTH_FAILED",
                            "Recovery password verification failed");
                }
                KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
                KanataSqlitePlugin.awaitInFlightOperationsDrained();
                KanataSqlitePlugin.drainAndRevokeAllInstances();
                KanataDurableTxControl.ControlRecord cur = st.headRecord;
                long takeoverEpoch = cur.epoch + 1L;
                if (KanataDurableTxControl.STATE_GATE.equals(cur.state)) {
                    KanataDurableTxControl.GenerationRegistration prevGen = cur.previousGeneration != null
                            ? cur.previousGeneration
                            : KanataDurableTxControl.GenerationRegistration.absentGeneration("gen-prev-absent");
                    cur = KanataDurableTxControl.compareAndSetTransition(
                            getContext(), root, cur.txnId, ownerId, cur.epoch,
                            cur.sequence, cur.recordDigest,
                            KanataDurableTxControl.STATE_PREPARED, KanataDurableTxControl.DIR_NONE,
                            true, "", prevGen, null, cur.activeGenerationId,
                            cur.inputDigest, cur.payloadId, "recovery-abort-gate",
                            cur.kind, cur.scope, cur.participants, true, takeoverEpoch,
                            kb, KanataDurableTxControl.FaultInjector.NONE);
                }
                if (KanataDurableTxControl.STATE_PREPARED.equals(cur.state)) {
                    boolean needTakeover = !ownerId.equals(cur.ownerId);
                    long nextEpoch = needTakeover ? cur.epoch + 1L : cur.epoch;
                    String prevActive = (cur.previousGeneration != null && !cur.previousGeneration.absent)
                            ? cur.previousGeneration.generationId : "";
                    cur = KanataDurableTxControl.compareAndSetTransition(
                            getContext(), root, cur.txnId, ownerId, cur.epoch,
                            cur.sequence, cur.recordDigest,
                            KanataDurableTxControl.STATE_DECISION, KanataDurableTxControl.DIR_PREVIOUS,
                            cur.abortOnly, cur.preparedDigest, cur.previousGeneration, cur.targetGeneration,
                            prevActive, cur.inputDigest, cur.payloadId, "recovery-decided-previous",
                            cur.kind, cur.scope, cur.participants, needTakeover, nextEpoch,
                            kb, KanataDurableTxControl.FaultInjector.NONE);
                }
                if (KanataDurableTxControl.STATE_DECISION.equals(cur.state)) {
                    if (!ownerId.equals(cur.ownerId)) {
                        cur = KanataDurableTxControl.compareAndSetTransition(
                                getContext(), root, cur.txnId, ownerId, cur.epoch,
                                cur.sequence, cur.recordDigest,
                                KanataDurableTxControl.STATE_DECISION, cur.decisionDirection,
                                cur.abortOnly, cur.preparedDigest, cur.previousGeneration, cur.targetGeneration,
                                cur.activeGenerationId, cur.inputDigest, cur.payloadId, "recovery-owner-takeover",
                                cur.kind, cur.scope, cur.participants, true, cur.epoch + 1L,
                                kb, KanataDurableTxControl.FaultInjector.NONE);
                    }
                    JSONObject out = cur.toSummaryJson();
                    out.put("alreadyFinalized", false);
                    out.put("direction", cur.decisionDirection);
                    out.put("headRecord", cur.toCanonicalJson());
                    call.resolve(JSObject.fromJSONObject(out));
                    return;
                }
                throw new KanataDurableTxControl.TxControlException("TX_CONTROL_UNKNOWN_STATE",
                        "Unexpected recovery state: " + cur.state);
            } catch (Exception e) {
                call.reject(e.getMessage(), extractErrorCode(e));
            }
        });
    }

    @PluginMethod
    public void recoverAuthoritative(PluginCall call) {
        if (!requireActivated(call)) return;
        recordCall("recoverAuthoritative");
        final String localMasterPassword = call.getString("localMasterPassword", "");
        final String ownerId = call.getString("ownerId", "cold-start-recovery");
        scrubSecrets(call);

        WORKER.execute(() -> {
            try {
                JSONObject result = executeAuthoritativeColdStartRecovery(
                        getContext(), controlRoot(), localMasterPassword, ownerId,
                        KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
                call.resolve(JSObject.fromJSONObject(result));
            } catch (Exception e) {
                call.reject(e.getMessage(), extractErrorCode(e));
            }
        });
    }

    /** Reusable product recovery convergence called by both Capacitor Bridge and real Android cold-start tests. */
    public static JSONObject executeAuthoritativeColdStartRecovery(
            Context context,
            File controlRoot,
            String localMasterPassword,
            String recoveryOwnerId,
            KanataDurableTxControl.KeyBackend keyBackend) throws Exception {
        KanataDurableTxControl.KeyBackend kb = keyBackend != null
                ? keyBackend : KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;

        // 1) Probe authoritative head first.
        KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.probe(
                context, controlRoot, kb, KanataDurableTxControl.FaultInjector.NONE);

        if (!st.initialized || st.headRecord == null || "BLOCKED_CORRUPT_OR_UNKNOWN".equals(st.recoveryAction)
                || "BLOCKED_LEGACY_CONFLICT".equals(st.recoveryAction)
                || "BLOCKED_LEGACY_PENDING".equals(st.recoveryAction)) {
            KanataSqlitePlugin.closeAdmission();
            KanataDurableWriterCoordinator.closeAdmission();
            throw new KanataDurableTxControl.TxControlException(st.reasonCode,
                    "Authoritative control state cannot auto-converge: " + st.recoveryAction);
        }

        if ("kanata-master-password-rotation".equals(st.headRecord.kind)) {
            return executeRecoverRotationAuthoritative(
                    context, controlRoot, localMasterPassword, recoveryOwnerId, kb);
        }

        if ("READY".equals(st.recoveryAction)) {
            KanataSqlitePlugin.reopenAfterVerifiedFinalized(
                    context, controlRoot, st.headRecord.activeGenerationId, kb);
            if (!KanataDurableWriterCoordinator.reopenAfterVerifiedFinalized(
                    context, controlRoot, st.headRecord.activeGenerationId, kb)) {
                throw new KanataDurableTxControl.TxControlException(
                        "WRITER_ADMISSION_REOPEN_FAILED",
                        "Failed to reopen Native writer admission on READY head");
            }
            JSONObject out = st.toJson();
            out.put("recovered", true);
            out.put("convergedDirection", "none");
            return out;
        }

        // Ensure ordinary SQLite & Native Writer admission stay strictly closed during cold-start recovery (I-07).
        KanataSqlitePlugin.closeAdmission();
        KanataDurableWriterCoordinator.closeAdmission();

        // 2) Recovery-dedicated authentication bypassing Vault / legacy Kanata / Settings (B-01).
        if (!KanataM6GenerationStore.verifyRecoveryPassword(controlRoot, localMasterPassword)) {
            throw new KanataDurableTxControl.TxControlException("AUTH_FAILED",
                    "Recovery password verification failed");
        }

        // 3) Drain all active Native writers and SQLite workers deterministically before taking over.
        KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        KanataSqlitePlugin.awaitInFlightOperationsDrained();
        KanataSqlitePlugin.drainAndRevokeAllInstances();

        KanataDurableTxControl.ControlRecord cur = st.headRecord;
        long takeoverEpoch = cur.epoch + 1L;

        // 4) GATE -> PREPARED(abortOnly=true) -> DECISION(previous)
        if (KanataDurableTxControl.STATE_GATE.equals(cur.state)) {
            KanataDurableTxControl.GenerationRegistration prevGen = cur.previousGeneration != null
                    ? cur.previousGeneration
                    : KanataDurableTxControl.GenerationRegistration.absentGeneration("gen-prev-absent");
            cur = KanataDurableTxControl.compareAndSetTransition(
                    context, controlRoot, cur.txnId, recoveryOwnerId, cur.epoch,
                    cur.sequence, cur.recordDigest,
                    KanataDurableTxControl.STATE_PREPARED, KanataDurableTxControl.DIR_NONE,
                    true, "", prevGen, null, cur.activeGenerationId,
                    cur.inputDigest, cur.payloadId, "recovery-abort-gate",
                    cur.kind, cur.scope, cur.participants, true, takeoverEpoch,
                    kb, KanataDurableTxControl.FaultInjector.NONE);
        }

        // 5) PREPARED (undecided) -> DECISION(previous)
        if (KanataDurableTxControl.STATE_PREPARED.equals(cur.state)) {
            boolean needTakeover = !recoveryOwnerId.equals(cur.ownerId);
            long nextEpoch = needTakeover ? cur.epoch + 1L : cur.epoch;
            String prevActive = (cur.previousGeneration != null && !cur.previousGeneration.absent)
                    ? cur.previousGeneration.generationId : "";
            cur = KanataDurableTxControl.compareAndSetTransition(
                    context, controlRoot, cur.txnId, recoveryOwnerId, cur.epoch,
                    cur.sequence, cur.recordDigest,
                    KanataDurableTxControl.STATE_DECISION, KanataDurableTxControl.DIR_PREVIOUS,
                    cur.abortOnly, cur.preparedDigest, cur.previousGeneration, cur.targetGeneration,
                    prevActive, cur.inputDigest, cur.payloadId, "recovery-decided-previous",
                    cur.kind, cur.scope, cur.participants, needTakeover, nextEpoch,
                    kb, KanataDurableTxControl.FaultInjector.NONE);
        }

        // 6) DECISION(previous | target): irreversible direction! Take over epoch if needed, issue Native capability, verify generation, FINALIZED.
        if (KanataDurableTxControl.STATE_DECISION.equals(cur.state)) {
            if (!recoveryOwnerId.equals(cur.ownerId)) {
                cur = KanataDurableTxControl.compareAndSetTransition(
                        context, controlRoot, cur.txnId, recoveryOwnerId, cur.epoch,
                        cur.sequence, cur.recordDigest,
                        KanataDurableTxControl.STATE_DECISION, cur.decisionDirection,
                        cur.abortOnly, cur.preparedDigest, cur.previousGeneration, cur.targetGeneration,
                        cur.activeGenerationId, cur.inputDigest, cur.payloadId, "recovery-owner-takeover",
                        cur.kind, cur.scope, cur.participants, true, cur.epoch + 1L,
                        kb, KanataDurableTxControl.FaultInjector.NONE);
            }

            KanataDurableTxControl.GenerationRegistration chosen =
                    KanataDurableTxControl.DIR_TARGET.equals(cur.decisionDirection)
                            ? cur.targetGeneration : cur.previousGeneration;
            String chosenGenId = (chosen != null && !chosen.absent) ? chosen.generationId : "";

            // Issue & verify genuine Native capability before touching/verifying the chosen generation
            KanataDurableTxControl.RecoveryCapability applyCap = KanataDurableTxControl.issueRecoveryCapability(
                    context, controlRoot, cur.txnId, "kanata", KanataDurableTxControl.OP_APPLY_GENERATION,
                    chosenGenId, cur.ownerId, cur.epoch, KanataDurableTxControl.DEFAULT_CAPABILITY_TTL_MS, kb);
            try (KanataDurableTxControl.StableControlLock ignored = KanataDurableTxControl.acquireControlLock(controlRoot)) {
                KanataDurableTxControl.verifyRecoveryCapabilityLocked(
                        context, controlRoot, applyCap, "kanata", KanataDurableTxControl.OP_APPLY_GENERATION, kb);
            }

            KanataM6GenerationStore.ActiveGenerationHealth health = null;
            if (!chosenGenId.isEmpty()) {
                KanataDurableTxControl.verifyGenerationMaterialsOnDisk(controlRoot, chosen);
                health = KanataM6GenerationStore.openAndVerifyGeneration(
                        controlRoot, chosenGenId, localMasterPassword);
                KanataDurableTxControl.recordDecisionGenerationVerified(context, controlRoot, cur, chosen, kb);
            }

            KanataDurableTxControl.RecoveryCapability finCap = KanataDurableTxControl.issueRecoveryCapability(
                    context, controlRoot, cur.txnId, "kanata", KanataDurableTxControl.OP_FINALIZE,
                    chosenGenId, cur.ownerId, cur.epoch, KanataDurableTxControl.DEFAULT_CAPABILITY_TTL_MS, kb);
            try (KanataDurableTxControl.StableControlLock ignored = KanataDurableTxControl.acquireControlLock(controlRoot)) {
                KanataDurableTxControl.verifyRecoveryCapabilityLocked(
                        context, controlRoot, finCap, "kanata", KanataDurableTxControl.OP_FINALIZE, kb);
            }
            KanataDurableTxControl.assertDecisionGenerationVerified(context, controlRoot, cur, kb);

            cur = KanataDurableTxControl.compareAndSetTransition(
                    context, controlRoot, cur.txnId, cur.ownerId, cur.epoch,
                    cur.sequence, cur.recordDigest,
                    KanataDurableTxControl.STATE_FINALIZED, cur.decisionDirection,
                    cur.abortOnly, cur.preparedDigest, cur.previousGeneration, cur.targetGeneration,
                    chosenGenId, cur.inputDigest, cur.payloadId, "recovery-finalized",
                    cur.kind, cur.scope, cur.participants, false, 0L,
                    kb, KanataDurableTxControl.FaultInjector.NONE);

            // I-05 / 4.5: Reopen ordinary SQLite & Native Writer admission ONLY after FINALIZED is persisted
            // and active generation routing is verified on disk!
            KanataSqlitePlugin.reopenAfterVerifiedFinalized(context, controlRoot, cur.activeGenerationId, kb);
            if (!KanataDurableWriterCoordinator.reopenAfterVerifiedFinalized(context, controlRoot, cur.activeGenerationId, kb)) {
                throw new KanataDurableTxControl.TxControlException(
                        "WRITER_ADMISSION_REOPEN_FAILED",
                        "Failed to reopen Native writer admission after recovery FINALIZED");
            }

            // Safe post-FINALIZED GC of unreferenced non-active generation
            KanataDurableTxControl.GenerationRegistration retired =
                    KanataDurableTxControl.DIR_TARGET.equals(cur.decisionDirection)
                            ? cur.previousGeneration : cur.targetGeneration;
            String cleanupError = "";
            if (retired != null && !retired.absent && !retired.generationId.equals(cur.activeGenerationId)) {
                try {
                    KanataDurableTxControl.destroyUnreferencedGeneration(
                            context, controlRoot, retired.generationId, null, kb);
                } catch (Exception gcErr) {
                    cleanupError = extractErrorCode(gcErr);
                }
            }

            JSONObject out = cur.toSummaryJson();
            out.put("recovered", true);
            out.put("blocked", false);
            out.put("convergedDirection", cur.decisionDirection);
            out.put("cleanupError", cleanupError);
            if (health != null) {
                out.put("activeHealth", health.toJson());
            }
            return out;
        }

        throw new KanataDurableTxControl.TxControlException("TX_CONTROL_UNKNOWN_STATE",
                "Unexpected recovery state: " + cur.state);
    }

    @PluginMethod
    public void openActiveGenerationHealth(PluginCall call) {
        if (!requireActivated(call)) return;
        final String localMasterPassword = call.getString("localMasterPassword", "");
        scrubSecrets(call);
        WORKER.execute(() -> {
            try {
                KanataM6GenerationStore.ActiveGenerationHealth health =
                        KanataM6GenerationStore.openAuthoritativeActiveGeneration(
                                getContext(), controlRoot(), localMasterPassword,
                                KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
                call.resolve(JSObject.fromJSONObject(health.toJson()));
            } catch (Exception e) {
                call.reject(e.getMessage(), extractErrorCode(e));
            }
        });
    }

    @PluginMethod
    public void reverifyUnconfirmed(PluginCall call) {
        if (!requireActivated(call)) return;
        final String taskId = call.getString("taskId", "");
        WORKER.execute(() -> {
            try {
                File journalDir = new File(controlRoot(), "unconfirmed-journals");
                KanataM6StagingRestoreEngine.ManualActionResult res =
                        KanataM6StagingRestoreEngine.reverifyUnconfirmedTask(taskId, journalDir);
                call.resolve(JSObject.fromJSONObject(manualResultToJson(res)));
            } catch (Exception e) {
                call.reject(e.getMessage(), extractErrorCode(e));
            }
        });
    }

    @PluginMethod
    public void manualCleanupUnconfirmed(PluginCall call) {
        if (!requireActivated(call)) return;
        final String taskId = call.getString("taskId", "");
        final boolean confirmed = Boolean.TRUE.equals(call.getBoolean("confirmed", false));
        WORKER.execute(() -> {
            try {
                File root = controlRoot();
                KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.probe(
                        getContext(), root,
                        KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                        KanataDurableTxControl.FaultInjector.NONE);
                boolean pendingRestore = st.blocked;
                File journalDir = new File(root, "unconfirmed-journals");
                KanataM6StagingRestoreEngine.ManualActionResult res =
                        KanataM6StagingRestoreEngine.manualSafeCleanupUnconfirmedTask(
                                taskId, confirmed, pendingRestore, journalDir);
                call.resolve(JSObject.fromJSONObject(manualResultToJson(res)));
            } catch (Exception e) {
                call.reject(e.getMessage(), extractErrorCode(e));
            }
        });
    }

    private static JSONObject unconfirmedEntryToJson(KanataM6StagingRestoreEngine.UnconfirmedEntry e) throws Exception {
        return new JSONObject()
                .put("taskId", e.taskId)
                .put("kind", e.kind)
                .put("state", e.state)
                .put("journalPath", e.journalPath)
                .put("targetPath", e.targetPath)
                .put("expectedSha256Hex", e.expectedSha256Hex)
                .put("actualTargetSha256Hex", e.actualTargetSha256Hex)
                .put("targetExists", e.targetExists)
                .put("lockActive", e.lockActive)
                .put("shaMatches", e.shaMatches)
                .put("reason", e.reason);
    }

    private static JSONObject manualResultToJson(KanataM6StagingRestoreEngine.ManualActionResult r) throws Exception {
        return new JSONObject()
                .put("taskId", r.taskId)
                .put("resolved", r.resolved)
                .put("outcome", r.outcome)
                .put("reason", r.reason);
    }

    // ---- M6-04 Master Password & Local KEK Rotation (Same-DEK Rewrap) ----

    public static final String ROTATION_TX_KIND = "kanata-master-password-rotation";
    public static final String ROTATION_TX_SCOPE = "master-password-rotation-v1";

    public static KanataDurableTxControl.ControlRecord executeBeginRotationGateAndDrain(
            Context context,
            File root,
            String txnId,
            String ownerId,
            long epoch,
            long expectedSeq,
            String expectedDigest,
            List<String> participants,
            KanataDurableTxControl.KeyBackend keyBackend,
            KanataDurableTxControl.FaultInjector gateFaults) throws Exception {
        return executeBeginRotationGateAndDrain(
                context, root, txnId, ownerId, epoch, expectedSeq, expectedDigest,
                participants, null, keyBackend, gateFaults);
    }

    public static KanataDurableTxControl.ControlRecord executeBeginRotationGateAndDrain(
            Context context,
            File root,
            String txnId,
            String ownerId,
            long epoch,
            long expectedSeq,
            String expectedDigest,
            List<String> participants,
            String chatPreGatePayloadJson,
            KanataDurableTxControl.KeyBackend keyBackend,
            KanataDurableTxControl.FaultInjector gateFaults) throws Exception {
        KanataDurableTxControl.KeyBackend kb = keyBackend != null
                ? keyBackend : KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        KanataDurableTxControl.FaultInjector fi = gateFaults != null
                ? gateFaults : KanataDurableTxControl.FaultInjector.NONE;
        List<String> safeParticipants = (participants != null && !participants.isEmpty())
                ? participants
                : Arrays.asList("passwords", "chat", "auth", "kanata-sqlite");

        boolean drainCompleted = false;
        boolean persistenceAttempted = false;
        try {
            KanataDurableWriterCoordinator.closeAdmission();
            KanataSqlitePlugin.closeAdmission();
            KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
            KanataSqlitePlugin.awaitInFlightOperationsDrained();
            KanataSqlitePlugin.drainAndRevokeAllInstances();
            drainCompleted = true;

            KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.probe(
                    context, root, kb, KanataDurableTxControl.FaultInjector.NONE);
            if (!st.initialized || st.blocked || !"READY".equals(st.recoveryAction) || st.headRecord == null
                    || !KanataDurableTxControl.STATE_FINALIZED.equals(st.headRecord.state)) {
                throw new KanataDurableTxControl.TxControlException(
                        st.reasonCode != null && !st.reasonCode.isEmpty() ? st.reasonCode : "TX_CONTROL_BLOCKED",
                        "Cannot enter rotation GATE from non-READY state: " + st.recoveryAction);
            }

            KanataDurableTxControl.GenerationRegistration curPrev = st.headRecord.previousGeneration;
            String activeGenId = st.headRecord.activeGenerationId != null ? st.headRecord.activeGenerationId : "";
            if (!activeGenId.isEmpty()) {
                File db = KanataDurableTxControl.generationDbFile(root, activeGenId);
                File env = KanataDurableTxControl.generationEnvelopeFile(root, activeGenId);
                if (!db.isFile() || !env.isFile()) {
                    throw new KanataDurableTxControl.TxControlException("GENERATION_MATERIAL_MISSING",
                            "Active generation materials missing for rotation GATE: " + activeGenId);
                }
                String dbSha = KanataDurableTxControl.sha256FileHex(db);
                String envSha = KanataDurableTxControl.sha256FileHex(env);
                if (curPrev == null || !activeGenId.equals(curPrev.generationId)
                        || !dbSha.equals(curPrev.dbSha256Hex) || !envSha.equals(curPrev.envelopeSha256Hex)) {
                    String datasetId = (st.headRecord.targetGeneration != null
                            && activeGenId.equals(st.headRecord.targetGeneration.generationId))
                            ? st.headRecord.targetGeneration.datasetIdentity
                            : (curPrev != null && activeGenId.equals(curPrev.generationId) ? curPrev.datasetIdentity : "active");
                    long businessRows = (st.headRecord.targetGeneration != null
                            && activeGenId.equals(st.headRecord.targetGeneration.generationId))
                            ? st.headRecord.targetGeneration.totalBusinessRows
                            : (curPrev != null && activeGenId.equals(curPrev.generationId) ? curPrev.totalBusinessRows : 0L);
                    curPrev = new KanataDurableTxControl.GenerationRegistration(
                            activeGenId, false, "generations/" + activeGenId,
                            dbSha, envSha,
                            "8d4ede29039ca2958146250e618ee78e76163490e47eeaaab74b02dde852f39a",
                            "sqlcipher-4.17.0", "ForMyself/Kanata/KEK/v1", datasetId,
                            businessRows, 50);
                }
            } else {
                curPrev = KanataDurableTxControl.GenerationRegistration.absentGeneration("gen-prev-absent");
            }

            String gateInputDigest = "";
            String gatePayloadId = "";
            boolean hasGatePayload = chatPreGatePayloadJson != null
                    && !chatPreGatePayloadJson.trim().isEmpty()
                    && !"{}".equals(chatPreGatePayloadJson.trim())
                    && !"null".equalsIgnoreCase(chatPreGatePayloadJson.trim());
            if (safeParticipants.contains("chat") && !hasGatePayload) {
                throw new KanataDurableTxControl.TxControlException("ROTATION_CHAT_BINDING_REQUIRED",
                        "Rotation transaction with chat participant requires pre-gate chat binding");
            }
            if (hasGatePayload) {
                CanonicalParticipantPayload parsedGate = canonicalizeAndValidateRotationPayload(
                        chatPreGatePayloadJson, txnId, ownerId, epoch, safeParticipants.contains("chat"), true);
                JSONObject gateEnvelope = new JSONObject();
                gateEnvelope.put("auth", parsedGate.auth != null ? parsedGate.auth : JSONObject.NULL);
                gateEnvelope.put("chat", parsedGate.chat != null ? parsedGate.chat : JSONObject.NULL);
                gateEnvelope.put("epoch", epoch);
                gateEnvelope.put("kind", ROTATION_TX_KIND);
                gateEnvelope.put("ownerId", ownerId);
                gateEnvelope.put("participantBindingDigest", parsedGate.bindingDigest);
                gateEnvelope.put("passwords", parsedGate.passwords != null ? parsedGate.passwords : JSONObject.NULL);
                gateEnvelope.put("scope", ROTATION_TX_SCOPE);
                gateEnvelope.put("txnId", txnId);
                gateEnvelope.put("version", 1);
                gateInputDigest = computeRotationGateChatDigest(txnId, parsedGate.bindingDigest);
                persistenceAttempted = true;
                gatePayloadId = KanataDurableTxControl.writeEncryptedPayload(
                        context, root, txnId, "rotation-gate-chat", "",
                        gateEnvelope.toString().getBytes(StandardCharsets.UTF_8), kb, fi);
            }

            persistenceAttempted = true;
            return KanataDurableTxControl.compareAndSetTransition(
                    context, root, txnId, ownerId, epoch, expectedSeq, expectedDigest,
                    KanataDurableTxControl.STATE_GATE, KanataDurableTxControl.DIR_NONE,
                    false, "", curPrev, null, activeGenId, gateInputDigest, gatePayloadId, "rotation-gate-drained",
                    ROTATION_TX_KIND, ROTATION_TX_SCOPE, safeParticipants,
                    false, 0L, kb, fi);
        } catch (Exception e) {
            if (!drainCompleted) {
                KanataDurableWriterCoordinator.markClosed();
                KanataSqlitePlugin.closeAdmission();
            } else if (!persistenceAttempted || isPrePersistenceReadOnlyRejection(e)) {
                KanataSqlitePlugin.reopenIfVerifiedUnchangedReady(context, root, expectedSeq, expectedDigest, kb);
                KanataDurableWriterCoordinator.reopenIfVerifiedUnchangedReady(context, root, expectedSeq, expectedDigest, kb);
            }
            throw e;
        }
    }

    private static final class CanonicalParticipantPayload {
        final JSONObject canonicalBinding;
        final JSONObject chat;
        final JSONObject auth;
        final JSONObject passwords;
        final String bindingDigest;

        CanonicalParticipantPayload(
                JSONObject canonicalBinding,
                JSONObject chat,
                JSONObject auth,
                JSONObject passwords,
                String bindingDigest) {
            this.canonicalBinding = canonicalBinding;
            this.chat = chat;
            this.auth = auth;
            this.passwords = passwords;
            this.bindingDigest = bindingDigest;
        }
    }

    private static boolean isHexSha256(String value) {
        return value != null && value.matches("[a-f0-9]{64}");
    }

    private static JSONArray canonicalizeSortedHexArray(JSONArray raw, String errorCode) throws Exception {
        if (raw == null) {
            return new JSONArray();
        }
        TreeSet<String> sorted = new TreeSet<>();
        for (int i = 0; i < raw.length(); i++) {
            Object item = raw.get(i);
            if (!(item instanceof String) || !isHexSha256((String) item)) {
                throw new KanataDurableTxControl.TxControlException(errorCode,
                        "Invalid SHA-256 hex entry in rotation participant binding");
            }
            if (!sorted.add((String) item)) {
                throw new KanataDurableTxControl.TxControlException(errorCode,
                        "Duplicate SHA-256 hex entry in rotation participant binding");
            }
        }
        JSONArray out = new JSONArray();
        for (String key : sorted) {
            out.put(key);
        }
        return out;
    }

    private static JSONObject canonicalizeChatBinding(Object rawObj, boolean gateMode) throws Exception {
        if (!(rawObj instanceof JSONObject)) {
            throw new KanataDurableTxControl.TxControlException("ROTATION_CHAT_BINDING_INVALID",
                    "Missing or malformed chat binding object");
        }
        JSONObject raw = (JSONObject) rawObj;
        Object rawHasPrev = raw.opt("hasPreviousHeader");
        Object rawHasTarget = raw.opt("hasTargetHeader");
        if (!(rawHasPrev instanceof Boolean) || !(rawHasTarget instanceof Boolean)) {
            throw new KanataDurableTxControl.TxControlException("ROTATION_CHAT_BINDING_INVALID",
                    "Chat binding requires boolean hasPreviousHeader and hasTargetHeader");
        }
        boolean hasPrev = (Boolean) rawHasPrev;
        boolean hasTarget = (Boolean) rawHasTarget;
        String prevDigest = raw.isNull("previousDigest") ? "" : raw.optString("previousDigest", "");
        String prevIdentityDigest = raw.isNull("previousIdentityDigest") ? "" : raw.optString("previousIdentityDigest", "");
        JSONArray prevKeys = canonicalizeSortedHexArray(
                raw.has("previousArchiveKeys") && !raw.isNull("previousArchiveKeys")
                        ? raw.getJSONArray("previousArchiveKeys") : null,
                "ROTATION_CHAT_ARCHIVE_KEY_INVALID");

        if (hasPrev) {
            if (!isHexSha256(prevDigest) || !isHexSha256(prevIdentityDigest)) {
                throw new KanataDurableTxControl.TxControlException("ROTATION_CHAT_BINDING_INVALID",
                        "Previous chat header digest and identityDigest must be valid SHA-256 hex");
            }
        } else {
            if (!prevDigest.isEmpty() || !prevIdentityDigest.isEmpty() || prevKeys.length() > 0) {
                throw new KanataDurableTxControl.TxControlException("ROTATION_CHAT_BINDING_INVALID",
                        "Absent previous chat header must not carry digests or archive keys");
            }
        }

        String targetDigest = raw.isNull("targetDigest") ? "" : raw.optString("targetDigest", "");
        String targetIdentityDigest = raw.isNull("targetIdentityDigest") ? "" : raw.optString("targetIdentityDigest", "");
        JSONArray targetKeys = canonicalizeSortedHexArray(
                raw.has("targetArchiveKeys") && !raw.isNull("targetArchiveKeys")
                        ? raw.getJSONArray("targetArchiveKeys") : null,
                "ROTATION_CHAT_ARCHIVE_KEY_INVALID");

        if (gateMode) {
            if (hasTarget || !targetDigest.isEmpty() || !targetIdentityDigest.isEmpty() || targetKeys.length() > 0) {
                throw new KanataDurableTxControl.TxControlException("ROTATION_CHAT_BINDING_INVALID",
                        "Pre-gate chat binding must not claim target header state");
            }
        } else if (hasTarget) {
            if (!isHexSha256(targetDigest) || !isHexSha256(targetIdentityDigest)) {
                throw new KanataDurableTxControl.TxControlException("ROTATION_CHAT_BINDING_INVALID",
                        "Target chat header digest and identityDigest must be valid SHA-256 hex");
            }
            if (hasPrev) {
                if (!prevIdentityDigest.equals(targetIdentityDigest)) {
                    throw new KanataDurableTxControl.TxControlException("ROTATION_CHAT_IDENTITY_MISMATCH",
                            "Target chat identityDigest does not match previous chat identityDigest");
                }
                if (prevKeys.length() != targetKeys.length()) {
                    throw new KanataDurableTxControl.TxControlException("ROTATION_CHAT_ARCHIVE_COUNT_MISMATCH",
                            "Target chat archive page count does not match previous archive page count");
                }
            }
        } else {
            if (hasPrev || !targetDigest.isEmpty() || !targetIdentityDigest.isEmpty() || targetKeys.length() > 0) {
                throw new KanataDurableTxControl.TxControlException("ROTATION_CHAT_BINDING_INVALID",
                        "Absent target chat header cannot pair with active previous header");
            }
        }

        JSONObject canonical = new JSONObject();
        canonical.put("hasPreviousHeader", hasPrev);
        canonical.put("hasTargetHeader", hasTarget);
        canonical.put("previousArchiveKeys", prevKeys);
        canonical.put("previousDigest", prevDigest);
        canonical.put("previousIdentityDigest", prevIdentityDigest);
        canonical.put("targetArchiveKeys", targetKeys);
        canonical.put("targetDigest", targetDigest);
        canonical.put("targetIdentityDigest", targetIdentityDigest);
        return canonical;
    }

    private static JSONObject canonicalizeAuthBinding(Object rawObj, boolean gateMode) throws Exception {
        if (!(rawObj instanceof JSONObject)) {
            throw new KanataDurableTxControl.TxControlException("ROTATION_PARTICIPANT_BINDING_INVALID",
                    "Malformed auth binding object");
        }
        JSONObject raw = (JSONObject) rawObj;
        String prevDigest = raw.isNull("previousDigest") ? "" : raw.optString("previousDigest", "");
        String targetDigest = raw.isNull("targetDigest") ? "" : raw.optString("targetDigest", "");
        if (!prevDigest.isEmpty() && !isHexSha256(prevDigest)) {
            throw new KanataDurableTxControl.TxControlException("ROTATION_PARTICIPANT_BINDING_INVALID",
                    "Invalid auth previousDigest");
        }
        if (gateMode) {
            if (!targetDigest.isEmpty()) {
                throw new KanataDurableTxControl.TxControlException("ROTATION_PARTICIPANT_BINDING_INVALID",
                        "Pre-gate auth binding must not set targetDigest");
            }
        } else if (!isHexSha256(targetDigest)) {
            throw new KanataDurableTxControl.TxControlException("ROTATION_PARTICIPANT_BINDING_INVALID",
                    "Prepared auth binding requires valid SHA-256 targetDigest");
        }
        JSONObject canonical = new JSONObject();
        canonical.put("previousDigest", prevDigest);
        canonical.put("targetDigest", targetDigest);
        return canonical;
    }

    private static JSONObject canonicalizePasswordsBinding(Object rawObj, boolean gateMode) throws Exception {
        if (!(rawObj instanceof JSONObject)) {
            throw new KanataDurableTxControl.TxControlException("ROTATION_PARTICIPANT_BINDING_INVALID",
                    "Malformed passwords binding object");
        }
        JSONObject raw = (JSONObject) rawObj;
        String prevDigest = raw.isNull("previousDigest") ? "" : raw.optString("previousDigest", "");
        String targetDigest = raw.isNull("targetDigest") ? "" : raw.optString("targetDigest", "");
        String identityDigest = raw.isNull("identityDigest") ? "" : raw.optString("identityDigest", "");
        if (!prevDigest.isEmpty() && !isHexSha256(prevDigest)) {
            throw new KanataDurableTxControl.TxControlException("ROTATION_PARTICIPANT_BINDING_INVALID",
                    "Invalid passwords previousDigest");
        }
        if (!identityDigest.isEmpty() && !isHexSha256(identityDigest)) {
            throw new KanataDurableTxControl.TxControlException("ROTATION_PARTICIPANT_BINDING_INVALID",
                    "Invalid passwords identityDigest");
        }
        if (gateMode) {
            if (!targetDigest.isEmpty()) {
                throw new KanataDurableTxControl.TxControlException("ROTATION_PARTICIPANT_BINDING_INVALID",
                        "Pre-gate passwords binding must not set targetDigest");
            }
        } else if (!targetDigest.isEmpty() && !isHexSha256(targetDigest)) {
            throw new KanataDurableTxControl.TxControlException("ROTATION_PARTICIPANT_BINDING_INVALID",
                    "Invalid passwords targetDigest");
        }
        JSONObject canonical = new JSONObject();
        canonical.put("identityDigest", identityDigest);
        canonical.put("previousDigest", prevDigest);
        canonical.put("targetDigest", targetDigest);
        return canonical;
    }

    private static CanonicalParticipantPayload canonicalizeAndValidateRotationPayload(
            String rawJson,
            String expectedTxnId,
            String expectedOwnerId,
            long expectedEpoch,
            boolean requireChat,
            boolean gateMode) throws Exception {
        JSONObject obj;
        try {
            obj = new JSONObject(rawJson);
        } catch (Exception e) {
            throw new KanataDurableTxControl.TxControlException("ROTATION_PARTICIPANT_BINDING_INVALID",
                    "Malformed rotation participant binding JSON", e);
        }
        if (obj.optInt("version", -1) != 1) {
            throw new KanataDurableTxControl.TxControlException("ROTATION_PARTICIPANT_BINDING_VERSION_UNSUPPORTED",
                    "Unsupported participant binding version");
        }
        if (obj.has("kind") && !ROTATION_TX_KIND.equals(obj.optString("kind", ""))) {
            throw new KanataDurableTxControl.TxControlException("ROTATION_PARTICIPANT_BINDING_INVALID",
                    "Participant binding kind mismatch");
        }
        if (obj.has("scope") && !ROTATION_TX_SCOPE.equals(obj.optString("scope", ""))) {
            throw new KanataDurableTxControl.TxControlException("ROTATION_PARTICIPANT_BINDING_INVALID",
                    "Participant binding scope mismatch");
        }
        if (!expectedTxnId.equals(obj.optString("txnId", ""))
                || !expectedOwnerId.equals(obj.optString("ownerId", ""))
                || obj.optLong("epoch", -1L) != expectedEpoch) {
            throw new KanataDurableTxControl.TxControlException("ROTATION_PARTICIPANT_IDENTITY_MISMATCH",
                    "Participant binding txnId/ownerId/epoch mismatch");
        }
        JSONObject canonicalChat = null;
        if (obj.has("chat") && !obj.isNull("chat")) {
            canonicalChat = canonicalizeChatBinding(obj.get("chat"), gateMode);
        } else if (requireChat) {
            throw new KanataDurableTxControl.TxControlException("ROTATION_CHAT_BINDING_REQUIRED",
                    "Rotation transaction with chat participant requires authoritative chat binding");
        }
        JSONObject canonicalAuth = null;
        if (obj.has("auth") && !obj.isNull("auth")) {
            canonicalAuth = canonicalizeAuthBinding(obj.get("auth"), gateMode);
        }
        JSONObject canonicalPasswords = null;
        if (obj.has("passwords") && !obj.isNull("passwords")) {
            canonicalPasswords = canonicalizePasswordsBinding(obj.get("passwords"), gateMode);
        }
        JSONObject canonical = buildCanonicalBindingObject(
                expectedTxnId, expectedOwnerId, expectedEpoch, canonicalChat, canonicalAuth, canonicalPasswords);
        String digest = KanataDurableTxControl.sha256Hex(canonical.toString().getBytes(StandardCharsets.UTF_8));
        return new CanonicalParticipantPayload(canonical, canonicalChat, canonicalAuth, canonicalPasswords, digest);
    }

    private static JSONObject buildCanonicalBindingObject(
            String txnId,
            String ownerId,
            long epoch,
            JSONObject canonicalChat,
            JSONObject canonicalAuth,
            JSONObject canonicalPasswords) throws Exception {
        JSONObject canonical = new JSONObject();
        if (canonicalAuth != null) {
            canonical.put("auth", canonicalAuth);
        }
        if (canonicalChat != null) {
            canonical.put("chat", canonicalChat);
        }
        canonical.put("epoch", epoch);
        canonical.put("ownerId", ownerId);
        if (canonicalPasswords != null) {
            canonical.put("passwords", canonicalPasswords);
        }
        canonical.put("txnId", txnId);
        canonical.put("version", 1);
        return canonical;
    }

    private static String computeRotationGateChatDigest(String txnId, String bindingDigest) throws Exception {
        return KanataDurableTxControl.sha256Hex(
                ("ForMyself/RotationGateChat/v1\0" + txnId + "\0" + bindingDigest).getBytes(StandardCharsets.UTF_8));
    }

    private static String computeRotationInputDigest(
            String txnId,
            String prevGenId,
            String targetGenId,
            String recoveryVerifierDigest,
            String participantBindingDigest) throws Exception {
        String raw = "ForMyself/RotationPrepared/v1\0" + txnId + "\0" + prevGenId + "\0"
                + targetGenId + "\0" + recoveryVerifierDigest;
        if (participantBindingDigest != null && !participantBindingDigest.isEmpty()) {
            raw = raw + "\0" + participantBindingDigest;
        }
        return KanataDurableTxControl.sha256Hex(raw.getBytes(StandardCharsets.UTF_8));
    }

    private static JSONObject readAndVerifyRotationPayloadLocked(
            Context context,
            File root,
            KanataDurableTxControl.ControlRecord rec,
            KanataDurableTxControl.KeyBackend kb) throws Exception {
        if (rec == null) {
            throw new KanataDurableTxControl.TxControlException("ROTATION_RECOVERY_MATERIAL_MISSING",
                    "Missing rotation control record");
        }
        boolean requireChat = rec.participants.contains("chat");
        boolean gatePayloadMode = KanataDurableTxControl.STATE_GATE.equals(rec.state) || rec.abortOnly;
        String expectedRole = gatePayloadMode ? "rotation-gate-chat" : "rotation-state";
        if (rec.payloadId == null || rec.payloadId.isEmpty() || rec.inputDigest == null || rec.inputDigest.isEmpty()) {
            if (!requireChat && rec.payloadId.isEmpty()) {
                return null;
            }
            throw new KanataDurableTxControl.TxControlException("ROTATION_RECOVERY_MATERIAL_MISSING",
                    "Authoritative rotation recovery payload missing");
        }
        if (rec.payloadOwnerId == null || rec.payloadOwnerId.isEmpty() || rec.payloadEpoch <= 0L) {
            throw new KanataDurableTxControl.TxControlException("ROTATION_RECOVERY_BINDING_CORRUPT",
                    "Missing authoritative payloadOwnerId/payloadEpoch on rotation control record");
        }
        String expectedGenId = gatePayloadMode
                ? ""
                : (rec.targetGeneration != null ? rec.targetGeneration.generationId : "");
        byte[] plain = KanataDurableTxControl.readEncryptedPayload(
                context, root, rec.payloadId, rec.txnId, expectedRole, expectedGenId, kb,
                KanataDurableTxControl.FaultInjector.NONE);
        JSONObject payloadObj;
        try {
            payloadObj = new JSONObject(new String(plain, StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new KanataDurableTxControl.TxControlException("ROTATION_RECOVERY_MATERIAL_CORRUPT",
                    "Malformed decrypted rotation payload JSON", e);
        }
        if (payloadObj.optInt("version", -1) != 1
                || !ROTATION_TX_KIND.equals(payloadObj.optString("kind", ""))
                || !ROTATION_TX_SCOPE.equals(payloadObj.optString("scope", ""))
                || !rec.txnId.equals(payloadObj.optString("txnId", ""))
                || !rec.payloadOwnerId.equals(payloadObj.optString("ownerId", ""))
                || payloadObj.optLong("epoch", -1L) != rec.payloadEpoch) {
            throw new KanataDurableTxControl.TxControlException("ROTATION_RECOVERY_IDENTITY_MISMATCH",
                    "Decrypted rotation payload failed txnId/ownerId/epoch/scope verification");
        }
        JSONObject chat = payloadObj.has("chat") && !payloadObj.isNull("chat")
                ? canonicalizeChatBinding(payloadObj.get("chat"), gatePayloadMode) : null;
        if (requireChat && chat == null) {
            throw new KanataDurableTxControl.TxControlException("ROTATION_CHAT_BINDING_REQUIRED",
                    "Decrypted rotation payload missing required chat binding");
        }
        JSONObject auth = payloadObj.has("auth") && !payloadObj.isNull("auth")
                ? canonicalizeAuthBinding(payloadObj.get("auth"), gatePayloadMode) : null;
        JSONObject passwords = payloadObj.has("passwords") && !payloadObj.isNull("passwords")
                ? canonicalizePasswordsBinding(payloadObj.get("passwords"), gatePayloadMode) : null;

        JSONObject canonicalBinding = buildCanonicalBindingObject(
                rec.txnId, rec.payloadOwnerId, rec.payloadEpoch, chat, auth, passwords);
        String recomputedBindingDigest = KanataDurableTxControl.sha256Hex(
                canonicalBinding.toString().getBytes(StandardCharsets.UTF_8));
        String storedBindingDigest = payloadObj.optString("participantBindingDigest", "");
        if (!storedBindingDigest.isEmpty() && !recomputedBindingDigest.equals(storedBindingDigest)) {
            throw new KanataDurableTxControl.TxControlException("ROTATION_RECOVERY_DIGEST_MISMATCH",
                    "Decrypted participantBindingDigest mismatch");
        }
        String effectiveBindingDigest = storedBindingDigest.isEmpty()
                ? (chat == null && auth == null && passwords == null ? "" : recomputedBindingDigest)
                : storedBindingDigest;
        if (gatePayloadMode) {
            if (!recomputedBindingDigest.equals(storedBindingDigest)) {
                throw new KanataDurableTxControl.TxControlException("ROTATION_RECOVERY_DIGEST_MISMATCH",
                        "Gate chat binding digest mismatch");
            }
            String expectedInput = computeRotationGateChatDigest(rec.txnId, recomputedBindingDigest);
            if (!expectedInput.equals(rec.inputDigest)) {
                throw new KanataDurableTxControl.TxControlException("ROTATION_RECOVERY_INPUT_DIGEST_MISMATCH",
                        "Gate inputDigest drifted from encrypted chat binding");
            }
        } else {
            String prevGenId = rec.previousGeneration != null ? rec.previousGeneration.generationId : "";
            String targetGenId = rec.targetGeneration != null ? rec.targetGeneration.generationId : "";
            if (!prevGenId.equals(payloadObj.optString("previousGenerationId", ""))
                    || !targetGenId.equals(payloadObj.optString("targetGenerationId", ""))) {
                throw new KanataDurableTxControl.TxControlException("ROTATION_RECOVERY_GENERATION_MISMATCH",
                        "Payload generation IDs do not match authoritative ControlRecord");
            }
            String storedVerifierDigest = payloadObj.optString("recoveryVerifierDigest", "");
            if (!isHexSha256(storedVerifierDigest)) {
                throw new KanataDurableTxControl.TxControlException("ROTATION_RECOVERY_MATERIAL_CORRUPT",
                        "Missing recoveryVerifierDigest in rotation payload");
            }
            String expectedInput = computeRotationInputDigest(
                    rec.txnId, prevGenId, targetGenId, storedVerifierDigest, effectiveBindingDigest);
            if (!expectedInput.equals(rec.inputDigest)) {
                throw new KanataDurableTxControl.TxControlException("ROTATION_RECOVERY_INPUT_DIGEST_MISMATCH",
                        "Rotation inputDigest drifted from decrypted payload binding");
            }
        }
        JSONObject verified = new JSONObject();
        verified.put("participantBindingDigest", effectiveBindingDigest);
        verified.put("recoveryVerifierDigest", payloadObj.optString("recoveryVerifierDigest", ""));
        verified.put("chat", chat != null ? chat : JSONObject.NULL);
        verified.put("auth", auth != null ? auth : JSONObject.NULL);
        verified.put("passwords", passwords != null ? passwords : JSONObject.NULL);
        return verified;
    }

    private static void verifyTargetRecoveryVerifierBinding(
            Context context,
            File root,
            KanataDurableTxControl.ControlRecord rec,
            KanataDurableTxControl.KeyBackend kb) throws Exception {
        String prevGenId = rec.previousGeneration != null ? rec.previousGeneration.generationId : "";
        String targetGenId = rec.targetGeneration != null ? rec.targetGeneration.generationId : "";
        String actualDigest = KanataM6GenerationStore.targetRecoveryVerifierDigestHex(root, rec.txnId);
        String bindingDigest = "";
        JSONObject payloadVerified = readAndVerifyRotationPayloadLocked(context, root, rec, kb);
        if (payloadVerified != null) {
            bindingDigest = payloadVerified.optString("participantBindingDigest", "");
        }
        String expectedInput = computeRotationInputDigest(
                rec.txnId, prevGenId, targetGenId, actualDigest, bindingDigest);
        if (!expectedInput.equals(rec.inputDigest)) {
            throw new KanataDurableTxControl.TxControlException("RECOVERY_VERIFIER_DIGEST_MISMATCH",
                    "Target recovery verifier digest drifted from PREPARED inputDigest binding");
        }
    }

    public static JSONObject executePrepareRotationTransaction(
            Context context,
            File root,
            String txnId,
            String ownerId,
            long epoch,
            long expectedSeq,
            String expectedDigest,
            String currentPassword,
            String newPassword,
            String participantPayloadJson,
            KanataDurableTxControl.KeyBackend keyBackend,
            KanataDurableTxControl.FaultInjector faults) throws Exception {
        KanataDurableTxControl.KeyBackend kb = keyBackend != null
                ? keyBackend : KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        KanataDurableTxControl.FaultInjector fi = faults != null
                ? faults : KanataDurableTxControl.FaultInjector.NONE;

        KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.probe(
                context, root, kb, KanataDurableTxControl.FaultInjector.NONE);
        if (!st.initialized || st.headRecord == null
                || !ROTATION_TX_KIND.equals(st.headRecord.kind)) {
            throw new KanataDurableTxControl.TxControlException("CAS_STATE_DRIFT",
                    "Expected rotation GATE state before PREPARE");
        }
        KanataDurableTxControl.requireValidTransactionScope(st.headRecord.kind, st.headRecord.scope);
        if (!KanataDurableTxControl.STATE_GATE.equals(st.headRecord.state)) {
            throw new KanataDurableTxControl.TxControlException("CAS_STATE_DRIFT",
                    "Expected rotation GATE state before PREPARE");
        }
        if (!KanataM6GenerationStore.verifyRecoveryPassword(root, currentPassword)) {
            throw new KanataDurableTxControl.TxControlException("AUTH_FAILED",
                    "Current master password verification failed before rotation PREPARE");
        }
        // Reject stale owner / stale epoch / mismatched txnId / stale sequence BEFORE staging any target materials.
        if (!st.headRecord.txnId.equals(txnId)
                || !st.headRecord.ownerId.equals(ownerId)
                || st.headRecord.epoch != epoch
                || st.headRecord.sequence != expectedSeq
                || !st.headRecord.recordDigest.equals(expectedDigest)) {
            throw new KanataDurableTxControl.TxControlException("CAS_OWNER_EPOCH_MISMATCH",
                    "Competing owner, stale epoch, or mismatched CAS cursor rejected before rotation PREPARE");
        }
        boolean requireChatBinding = st.headRecord.participants.contains("chat");
        boolean hasParticipantPayload = participantPayloadJson != null
                && !participantPayloadJson.trim().isEmpty()
                && !"{}".equals(participantPayloadJson.trim())
                && !"null".equalsIgnoreCase(participantPayloadJson.trim());
        CanonicalParticipantPayload parsedBinding = null;
        if (requireChatBinding || hasParticipantPayload) {
            if (!hasParticipantPayload) {
                throw new KanataDurableTxControl.TxControlException("ROTATION_CHAT_BINDING_REQUIRED",
                        "Prepared rotation with chat participant requires participantPayloadJson");
            }
            parsedBinding = canonicalizeAndValidateRotationPayload(
                    participantPayloadJson, txnId, ownerId, epoch, requireChatBinding, false);
        }
        if (st.headRecord.payloadId != null && !st.headRecord.payloadId.isEmpty()) {
            JSONObject gateVerified = readAndVerifyRotationPayloadLocked(context, root, st.headRecord, kb);
            JSONObject gateChat = gateVerified != null ? gateVerified.optJSONObject("chat") : null;
            if (requireChatBinding && gateChat == null) {
                throw new KanataDurableTxControl.TxControlException("ROTATION_CHAT_BINDING_REQUIRED",
                        "GATE rotation record lacks authoritative chat binding");
            }
            if (gateChat != null && parsedBinding != null && parsedBinding.chat != null) {
                boolean prevMatch = gateChat.optBoolean("hasPreviousHeader") == parsedBinding.chat.optBoolean("hasPreviousHeader")
                        && gateChat.optString("previousDigest", "").equals(parsedBinding.chat.optString("previousDigest", ""))
                        && gateChat.optString("previousIdentityDigest", "").equals(parsedBinding.chat.optString("previousIdentityDigest", ""))
                        && gateChat.getJSONArray("previousArchiveKeys").toString()
                                .equals(parsedBinding.chat.getJSONArray("previousArchiveKeys").toString());
                if (!prevMatch) {
                    throw new KanataDurableTxControl.TxControlException("ROTATION_CHAT_PREGATE_MISMATCH",
                            "Prepared chat previous binding does not match GATE authoritative snapshot");
                }
            }
        }
        KanataDurableTxControl.GenerationRegistration prevGen = st.headRecord.previousGeneration != null
                ? st.headRecord.previousGeneration
                : KanataDurableTxControl.GenerationRegistration.absentGeneration("gen-prev-absent");

        KanataM6GenerationStore.RewrappedGenerationResult rewrapped = null;
        KanataDurableTxControl.GenerationRegistration targetGen;
        if (!prevGen.absent && prevGen.generationId != null && !prevGen.generationId.isEmpty()) {
            rewrapped = KanataM6GenerationStore.stageSameDekRewrapGeneration(
                    context, root, prevGen.generationId, currentPassword, newPassword,
                    txnId, ownerId, 0L, epoch, kb, fi);
            targetGen = rewrapped.registration;
        } else {
            targetGen = KanataDurableTxControl.GenerationRegistration.absentGeneration("gen-rot-target-absent");
        }

        boolean verifierStaged = false;
        try {
            String recoveryVerifierDigest = KanataM6GenerationStore.stageTargetRecoveryVerifier(root, txnId, newPassword, fi);
            verifierStaged = true;

            String bindingDigest = parsedBinding != null ? parsedBinding.bindingDigest : "";
            JSONObject statePayload = new JSONObject();
            statePayload.put("version", 1);
            statePayload.put("kind", ROTATION_TX_KIND);
            statePayload.put("scope", ROTATION_TX_SCOPE);
            statePayload.put("txnId", txnId);
            statePayload.put("ownerId", ownerId);
            statePayload.put("epoch", epoch);
            statePayload.put("previousGenerationId", prevGen.generationId);
            statePayload.put("targetGenerationId", targetGen.generationId);
            statePayload.put("recoveryVerifierDigest", recoveryVerifierDigest);
            statePayload.put("participantBindingDigest", bindingDigest);
            JSONArray pArr = new JSONArray();
            for (String p : st.headRecord.participants) pArr.put(p);
            statePayload.put("participants", pArr);
            if (parsedBinding != null && parsedBinding.chat != null) {
                statePayload.put("chat", parsedBinding.chat);
            }
            if (parsedBinding != null && parsedBinding.auth != null) {
                statePayload.put("auth", parsedBinding.auth);
            }
            if (parsedBinding != null && parsedBinding.passwords != null) {
                statePayload.put("passwords", parsedBinding.passwords);
            }
            String payloadId = KanataDurableTxControl.writeEncryptedPayload(
                    context, root, txnId, "rotation-state", targetGen.generationId,
                    statePayload.toString().getBytes(StandardCharsets.UTF_8), kb, fi);

            String inputDigest = computeRotationInputDigest(
                    txnId, prevGen.generationId, targetGen.generationId, recoveryVerifierDigest, bindingDigest);

            KanataDurableTxControl.ControlRecord prepared = KanataDurableTxControl.compareAndSetTransition(
                    context, root, txnId, ownerId, epoch, expectedSeq, expectedDigest,
                    KanataDurableTxControl.STATE_PREPARED, KanataDurableTxControl.DIR_NONE,
                    false, "", prevGen, targetGen, st.headRecord.activeGenerationId,
                    inputDigest, payloadId, "rotation-prepared-durable",
                    ROTATION_TX_KIND, ROTATION_TX_SCOPE, st.headRecord.participants,
                    false, 0L, kb, fi);

            JSONObject out = prepared.toSummaryJson();
            out.put("previousGenerationId", prevGen.absent ? "" : prevGen.generationId);
            out.put("targetGenerationId", targetGen.absent ? "" : targetGen.generationId);
            out.put("recoveryVerifierDigest", recoveryVerifierDigest);
            if (rewrapped != null) {
                out.put("stagingHandle", rewrapped.stagingHandle);
                out.put("dekFingerprintBefore", rewrapped.dekFingerprintBeforeHex);
                out.put("dekFingerprintAfter", rewrapped.dekFingerprintAfterHex);
                out.put("previousEnvelopeSha256Hex", rewrapped.previousEnvelopeSha256Hex);
                out.put("targetEnvelopeSha256Hex", rewrapped.targetEnvelopeSha256Hex);
                out.put("dbSha256Hex", rewrapped.dbSha256Hex);
                out.put("kdfMs", rewrapped.kdfMs);
                out.put("rewrapMs", rewrapped.rewrapMs);
                out.put("dbCopyMs", rewrapped.dbCopyMs);
                out.put("verifyMs", rewrapped.verifyMs);
            }
            return out;
        } catch (Exception prepErr) {
            // Only remove unreferenced staged target artifacts if head never advanced to STATE_PREPARED.
            try {
                KanataDurableTxControl.AuthoritativeState after = KanataDurableTxControl.probe(
                        context, root, kb, KanataDurableTxControl.FaultInjector.NONE);
                boolean stillAtGate = after.initialized && after.headRecord != null
                        && KanataDurableTxControl.STATE_GATE.equals(after.headRecord.state)
                        && txnId.equals(after.headRecord.txnId);
                if (stillAtGate) {
                    if (verifierStaged) {
                        KanataM6GenerationStore.retireTargetRecoveryVerifier(root, txnId);
                    }
                    if (rewrapped != null) {
                        KanataDurableTxControl.destroyUnreferencedGeneration(
                                context, root, rewrapped.targetGenerationId, rewrapped.stagingHandle, kb);
                    }
                }
            } catch (Exception ignoredCleanup) {}
            throw prepErr;
        }
    }

    public static KanataDurableTxControl.ControlRecord executeCommitRotationDecision(
            Context context,
            File root,
            String txnId,
            String ownerId,
            long epoch,
            long expectedSeq,
            String expectedDigest,
            String preparedDigest,
            String direction,
            String authPassword,
            KanataDurableTxControl.KeyBackend keyBackend,
            KanataDurableTxControl.FaultInjector faults) throws Exception {
        KanataDurableTxControl.KeyBackend kb = keyBackend != null
                ? keyBackend : KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        KanataDurableTxControl.FaultInjector fi = faults != null
                ? faults : KanataDurableTxControl.FaultInjector.NONE;
        KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.probe(
                context, root, kb, KanataDurableTxControl.FaultInjector.NONE);
        if (!st.initialized || st.headRecord == null
                || !ROTATION_TX_KIND.equals(st.headRecord.kind)) {
            throw new KanataDurableTxControl.TxControlException("CAS_STATE_DRIFT",
                    "Rotation DECISION requires STATE_PREPARED with rotation kind");
        }
        KanataDurableTxControl.requireValidTransactionScope(st.headRecord.kind, st.headRecord.scope);
        if (!KanataDurableTxControl.STATE_PREPARED.equals(st.headRecord.state)) {
            throw new KanataDurableTxControl.TxControlException("CAS_STATE_DRIFT",
                    "Rotation DECISION requires STATE_PREPARED with rotation kind");
        }
        if (!st.headRecord.txnId.equals(txnId)
                || !st.headRecord.ownerId.equals(ownerId)
                || st.headRecord.epoch != epoch
                || st.headRecord.sequence != expectedSeq
                || !st.headRecord.recordDigest.equals(expectedDigest)) {
            throw new KanataDurableTxControl.TxControlException("CAS_OWNER_EPOCH_MISMATCH",
                    "Rotation DECISION identity or CAS cursor mismatch");
        }
        if (preparedDigest == null || !preparedDigest.equals(st.headRecord.preparedDigest)) {
            throw new KanataDurableTxControl.TxControlException("CAS_PREPARED_DIGEST_MISMATCH",
                    "Rotation DECISION preparedDigest mismatch");
        }
        if (!KanataM6GenerationStore.verifyRecoveryPassword(root, authPassword)) {
            throw new KanataDurableTxControl.TxControlException("AUTH_FAILED", "Rotation decision auth failed");
        }
        if (KanataDurableTxControl.DIR_TARGET.equals(direction)) {
            // Re-verify txn-scoped target recovery verifier digest matches PREPARED HMAC-authenticated binding before DECISION(target).
            verifyTargetRecoveryVerifierBinding(context, root, st.headRecord, kb);
        }
        KanataDurableTxControl.GenerationRegistration chosen = KanataDurableTxControl.DIR_TARGET.equals(direction)
                ? st.headRecord.targetGeneration : st.headRecord.previousGeneration;
        String activeGen = (chosen != null && !chosen.absent) ? chosen.generationId : "";
        KanataDurableTxControl.RecoveryCapability cap = KanataDurableTxControl.issueRecoveryCapability(
                context, root, txnId, "kanata", KanataDurableTxControl.OP_COMMIT_DECISION,
                activeGen, ownerId, epoch, KanataDurableTxControl.DEFAULT_CAPABILITY_TTL_MS, kb);
        try (KanataDurableTxControl.StableControlLock ignored = KanataDurableTxControl.acquireControlLock(root)) {
            KanataDurableTxControl.verifyRecoveryCapabilityLocked(
                    context, root, cap, "kanata", KanataDurableTxControl.OP_COMMIT_DECISION, kb);
        }
        return KanataDurableTxControl.compareAndSetTransition(
                context, root, txnId, ownerId, epoch, expectedSeq, expectedDigest,
                KanataDurableTxControl.STATE_DECISION, direction,
                false, preparedDigest, st.headRecord.previousGeneration, st.headRecord.targetGeneration,
                activeGen, st.headRecord.inputDigest, st.headRecord.payloadId, "rotation-decided-" + direction,
                st.headRecord.kind, st.headRecord.scope, st.headRecord.participants,
                false, 0L, kb, fi);
    }

    public static JSONObject executeApplyRotationTarget(
            Context context,
            File root,
            String txnId,
            String ownerId,
            long epoch,
            String newPassword,
            KanataDurableTxControl.KeyBackend keyBackend,
            KanataDurableTxControl.FaultInjector faults) throws Exception {
        KanataDurableTxControl.KeyBackend kb = keyBackend != null
                ? keyBackend : KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        KanataDurableTxControl.FaultInjector fi = faults != null
                ? faults : KanataDurableTxControl.FaultInjector.NONE;
        KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.probe(
                context, root, kb, KanataDurableTxControl.FaultInjector.NONE);
        if (!st.initialized || st.headRecord == null) {
            throw new KanataDurableTxControl.TxControlException("RECOVERY_CAPABILITY_STATE_INVALID",
                    "applyRotationTarget requires initialized head");
        }
        if (!ROTATION_TX_KIND.equals(st.headRecord.kind)) {
            throw new KanataDurableTxControl.TxControlException("RECOVERY_CAPABILITY_STATE_INVALID",
                    "applyRotationTarget requires rotation transaction kind");
        }
        KanataDurableTxControl.requireValidTransactionScope(st.headRecord.kind, st.headRecord.scope);
        if (!KanataDurableTxControl.STATE_DECISION.equals(st.headRecord.state)
                || !KanataDurableTxControl.DIR_TARGET.equals(st.headRecord.decisionDirection)) {
            throw new KanataDurableTxControl.TxControlException("RECOVERY_CAPABILITY_STATE_INVALID",
                    "applyRotationTarget requires STATE_DECISION(target)");
        }
        KanataDurableTxControl.ControlRecord cur = st.headRecord;
        if (txnId == null || !cur.txnId.equals(txnId)) {
            throw new KanataDurableTxControl.TxControlException("RECOVERY_CAPABILITY_TXN_MISMATCH",
                    "applyRotationTarget txnId does not match authoritative head");
        }
        if (!KanataM6GenerationStore.verifyRecoveryPasswordForHead(root, cur, newPassword)) {
            throw new KanataDurableTxControl.TxControlException("AUTH_FAILED",
                    "New password failed target recovery verifier check");
        }
        KanataDurableTxControl.GenerationRegistration targetGen = cur.targetGeneration;
        String targetGenId = (targetGen != null && !targetGen.absent) ? targetGen.generationId : "";
        KanataDurableTxControl.RecoveryCapability cap = KanataDurableTxControl.issueRecoveryCapability(
                context, root, txnId, "kanata", KanataDurableTxControl.OP_APPLY_GENERATION,
                targetGenId, ownerId, epoch, KanataDurableTxControl.DEFAULT_CAPABILITY_TTL_MS, kb);

        // 1) Atomically promote staged recovery verifier inside control.lock under verified RecoveryCapability.
        KanataDurableTxControl.executeRecoveryWriteWithCapability(
                context, root, cap, "kanata", KanataDurableTxControl.OP_APPLY_GENERATION, kb,
                () -> {
                    verifyTargetRecoveryVerifierBinding(context, root, cur, kb);
                    KanataM6GenerationStore.commitTargetRecoveryVerifier(root, cur.txnId, null, newPassword, fi);
                    return null;
                });

        // 2) Independently verify target SQLite generation & record HMAC-authenticated decision verification receipt.
        JSONObject out = new JSONObject().put("applied", true).put("txnId", cur.txnId);
        if (!targetGenId.isEmpty()) {
            KanataDurableTxControl.verifyGenerationMaterialsOnDisk(root, targetGen);
            KanataM6GenerationStore.ActiveGenerationHealth health =
                    KanataM6GenerationStore.openAndVerifyGeneration(root, targetGenId, newPassword);
            KanataDurableTxControl.recordDecisionGenerationVerified(context, root, cur, targetGen, kb);
            out.put("activeHealth", health.toJson());
        }
        return out;
    }

    public static JSONObject executeFinalizeRotationTransaction(
            Context context,
            File root,
            String txnId,
            String ownerId,
            long epoch,
            long expectedSeq,
            String expectedDigest,
            String preparedDigest,
            String password,
            KanataDurableTxControl.KeyBackend keyBackend,
            KanataDurableTxControl.FaultInjector faults) throws Exception {
        KanataDurableTxControl.KeyBackend kb = keyBackend != null
                ? keyBackend : KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        KanataDurableTxControl.FaultInjector fi = faults != null
                ? faults : KanataDurableTxControl.FaultInjector.NONE;
        KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.probe(
                context, root, kb, KanataDurableTxControl.FaultInjector.NONE);
        if (!st.initialized || st.headRecord == null) {
            throw new KanataDurableTxControl.TxControlException("TX_CONTROL_CORRUPT", "Control root unreadable");
        }
        if (!ROTATION_TX_KIND.equals(st.headRecord.kind)) {
            throw new KanataDurableTxControl.TxControlException("CAS_STATE_DRIFT",
                    "Finalize rotation requires rotation transaction kind");
        }
        KanataDurableTxControl.requireValidTransactionScope(st.headRecord.kind, st.headRecord.scope);
        if (KanataDurableTxControl.STATE_FINALIZED.equals(st.headRecord.state)
                && txnId != null && txnId.equals(st.headRecord.txnId)) {
            if (!KanataM6GenerationStore.verifyRecoveryPasswordForHead(root, st.headRecord, password)) {
                throw new KanataDurableTxControl.TxControlException("AUTH_FAILED",
                        "Duplicate finalize rotation password verification failed");
            }
            boolean stillBlocked = KanataDurableTxControl.CLEANUP_PENDING.equals(st.headRecord.cleanupStatus);
            if (!stillBlocked) {
                KanataSqlitePlugin.reopenAfterVerifiedFinalized(context, root, st.headRecord.activeGenerationId, kb);
                if (!KanataDurableWriterCoordinator.reopenAfterVerifiedFinalized(context, root, st.headRecord.activeGenerationId, kb)) {
                    throw new KanataDurableTxControl.TxControlException("WRITER_ADMISSION_REOPEN_FAILED",
                            "Failed to reopen Native writer admission on duplicate rotation FINALIZED");
                }
            }
            return st.headRecord.toSummaryJson()
                    .put("finalized", true)
                    .put("alreadyFinalized", true)
                    .put("blocked", stillBlocked);
        }
        KanataDurableTxControl.ControlRecord cur = st.headRecord;
        if (!KanataM6GenerationStore.verifyRecoveryPasswordForHead(root, cur, password)) {
            throw new KanataDurableTxControl.TxControlException("AUTH_FAILED", "Finalize rotation password verification failed");
        }
        KanataDurableTxControl.RecoveryCapability finCap = KanataDurableTxControl.issueRecoveryCapability(
                context, root, txnId, "kanata", KanataDurableTxControl.OP_FINALIZE,
                cur.activeGenerationId, ownerId, epoch, KanataDurableTxControl.DEFAULT_CAPABILITY_TTL_MS, kb);
        try (KanataDurableTxControl.StableControlLock ignored = KanataDurableTxControl.acquireControlLock(root)) {
            KanataDurableTxControl.verifyRecoveryCapabilityLocked(
                    context, root, finCap, "kanata", KanataDurableTxControl.OP_FINALIZE, kb);
        }
        KanataDurableTxControl.assertDecisionGenerationVerified(context, root, cur, kb);

        KanataDurableTxControl.ControlRecord fin = KanataDurableTxControl.compareAndSetTransition(
                context, root, txnId, ownerId, epoch, expectedSeq, expectedDigest,
                KanataDurableTxControl.STATE_FINALIZED, cur.decisionDirection,
                cur.abortOnly, preparedDigest, cur.previousGeneration, cur.targetGeneration,
                cur.activeGenerationId, cur.inputDigest, cur.payloadId, "rotation-finalized-cleanup-pending",
                cur.kind, cur.scope, cur.participants, false, 0L, kb, fi);

        boolean stillBlocked = KanataDurableTxControl.CLEANUP_PENDING.equals(fin.cleanupStatus);
        if (!stillBlocked) {
            KanataSqlitePlugin.reopenAfterVerifiedFinalized(context, root, fin.activeGenerationId, kb);
            if (!KanataDurableWriterCoordinator.reopenAfterVerifiedFinalized(context, root, fin.activeGenerationId, kb)) {
                throw new KanataDurableTxControl.TxControlException("WRITER_ADMISSION_REOPEN_FAILED",
                        "Failed to reopen Native writer admission after rotation FINALIZED");
            }
        }
        return fin.toSummaryJson()
                .put("finalized", true)
                .put("alreadyFinalized", false)
                .put("blocked", stillBlocked);
    }

    public static JSONObject executeCleanupRotationRetired(
            Context context,
            File root,
            String txnId,
            String direction,
            KanataDurableTxControl.KeyBackend keyBackend) throws Exception {
        return executeCleanupRotationRetiredInternal(
                context, root, txnId, direction, null, keyBackend, TEST_CLEANUP_CONFIRM_FAULT_INJECTOR);
    }

    public static JSONObject executeCleanupRotationRetiredInternal(
            Context context,
            File root,
            String txnId,
            String direction,
            String takeoverOwnerId,
            KanataDurableTxControl.KeyBackend keyBackend,
            KanataDurableTxControl.FaultInjector faults) throws Exception {
        KanataDurableTxControl.KeyBackend kb = keyBackend != null
                ? keyBackend : KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        KanataDurableTxControl.FaultInjector fi = faults != null
                ? faults : KanataDurableTxControl.FaultInjector.NONE;
        KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.probe(
                context, root, kb, KanataDurableTxControl.FaultInjector.NONE);
        if (!st.initialized || st.headRecord == null) {
            throw new KanataDurableTxControl.TxControlException("TX_CONTROL_CORRUPT",
                    "Cannot retire rotation slots on unreadable control root");
        }
        if (ROTATION_TX_KIND.equals(st.headRecord.kind)) {
            KanataDurableTxControl.requireValidTransactionScope(st.headRecord.kind, st.headRecord.scope);
        }
        if (!KanataDurableTxControl.STATE_FINALIZED.equals(st.headRecord.state)) {
            throw new KanataDurableTxControl.TxControlException("ROTATION_CLEANUP_BEFORE_FINALIZED",
                    "Refusing to retire rotation slots before STATE_FINALIZED");
        }
        KanataDurableTxControl.ControlRecord fin = st.headRecord;
        if (txnId != null && !txnId.isEmpty() && !txnId.equals(fin.txnId)) {
            throw new KanataDurableTxControl.TxControlException("ROTATION_CLEANUP_TXN_MISMATCH",
                    "Cleanup txnId does not match finalized authoritative head");
        }
        // Always trust authoritative persisted decisionDirection, never caller-supplied direction.
        String authoritativeDir = fin.decisionDirection;
        KanataDurableTxControl.GenerationRegistration retired = KanataDurableTxControl.DIR_TARGET.equals(authoritativeDir)
                ? fin.previousGeneration : fin.targetGeneration;
        boolean genRemoved = false;
        if (retired != null && !retired.absent && !retired.generationId.equals(fin.activeGenerationId)) {
            genRemoved = KanataDurableTxControl.destroyUnreferencedGeneration(
                    context, root, retired.generationId, null, kb);
        }
        boolean targetVerifierRemoved;
        try (KanataDurableTxControl.StableControlLock ignored = KanataDurableTxControl.acquireControlLock(root)) {
            targetVerifierRemoved = KanataM6GenerationStore.retireTargetRecoveryVerifier(root, fin.txnId);
        }

        KanataDurableTxControl.ControlRecord updated = fin;
        if (ROTATION_TX_KIND.equals(fin.kind) && fin.participants.contains("kanata-sqlite")) {
            String effectiveOwner = (takeoverOwnerId != null && !takeoverOwnerId.isEmpty())
                    ? takeoverOwnerId : fin.ownerId;
            boolean needTakeover = !effectiveOwner.equals(fin.ownerId);
            updated = KanataDurableTxControl.confirmCleanupParticipants(
                    context, root, fin.txnId, effectiveOwner, fin.epoch,
                    fin.sequence, fin.recordDigest,
                    Collections.singletonList("kanata-sqlite"),
                    needTakeover, needTakeover ? fin.epoch + 1L : 0L, kb, fi);
        }

        boolean stillBlocked = KanataDurableTxControl.CLEANUP_PENDING.equals(updated.cleanupStatus);
        if (!stillBlocked) {
            KanataSqlitePlugin.reopenAfterVerifiedFinalized(context, root, updated.activeGenerationId, kb);
            if (!KanataDurableWriterCoordinator.reopenAfterVerifiedFinalized(context, root, updated.activeGenerationId, kb)) {
                throw new KanataDurableTxControl.TxControlException("WRITER_ADMISSION_REOPEN_FAILED",
                        "Failed to reopen Native writer admission after rotation cleanup completion");
            }
        }
        JSONObject out = updated.toSummaryJson();
        out.put("cleaned", true);
        out.put("retiredGenerationRemoved", genRemoved);
        out.put("targetVerifierRemoved", targetVerifierRemoved);
        out.put("blocked", stillBlocked);
        return out;
    }

    public static JSONObject executeReadRotationRecoveryMaterial(
            Context context,
            File root,
            String expectedTxnId,
            String expectedOwnerId,
            long expectedEpoch,
            KanataDurableTxControl.KeyBackend keyBackend) throws Exception {
        KanataDurableTxControl.KeyBackend kb = keyBackend != null
                ? keyBackend : KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.probe(
                context, root, kb, KanataDurableTxControl.FaultInjector.NONE);
        if (!st.initialized || st.headRecord == null) {
            throw new KanataDurableTxControl.TxControlException(
                    st.reasonCode != null && !st.reasonCode.isEmpty() ? st.reasonCode : "TX_CONTROL_CORRUPT",
                    "Rotation recovery material unavailable on unreadable or uninitialized head");
        }
        KanataDurableTxControl.ControlRecord cur = st.headRecord;
        if (!ROTATION_TX_KIND.equals(cur.kind)) {
            throw new KanataDurableTxControl.TxControlException("CAS_STATE_DRIFT",
                    "Authoritative head is not a rotation transaction");
        }
        KanataDurableTxControl.requireValidTransactionScope(cur.kind, cur.scope);
        if ("BLOCKED_CORRUPT_OR_UNKNOWN".equals(st.recoveryAction)
                || "BLOCKED_LEGACY_CONFLICT".equals(st.recoveryAction)
                || "BLOCKED_LEGACY_PENDING".equals(st.recoveryAction)) {
            throw new KanataDurableTxControl.TxControlException(
                    st.reasonCode != null && !st.reasonCode.isEmpty() ? st.reasonCode : "TX_CONTROL_CORRUPT",
                    "Refusing rotation material read in corrupt or conflicted state: " + st.recoveryAction);
        }
        if (expectedTxnId == null || expectedTxnId.trim().isEmpty() || !cur.txnId.equals(expectedTxnId)) {
            throw new KanataDurableTxControl.TxControlException("ROTATION_RECOVERY_TXN_MISMATCH",
                    "Requested recovery material txnId does not match authoritative head");
        }
        if (expectedOwnerId == null || expectedOwnerId.trim().isEmpty() || !cur.ownerId.equals(expectedOwnerId)) {
            throw new KanataDurableTxControl.TxControlException("ROTATION_RECOVERY_OWNER_MISMATCH",
                    "Requested recovery material ownerId does not match authoritative head");
        }
        if (expectedEpoch <= 0L || cur.epoch != expectedEpoch) {
            throw new KanataDurableTxControl.TxControlException("ROTATION_RECOVERY_EPOCH_MISMATCH",
                    "Requested recovery material epoch does not match authoritative head");
        }

        JSONObject verifiedPayload = readAndVerifyRotationPayloadLocked(context, root, cur, kb);
        if (verifiedPayload == null) {
            throw new KanataDurableTxControl.TxControlException("ROTATION_RECOVERY_MATERIAL_MISSING",
                    "No encrypted rotation recovery material registered for transaction");
        }
        if (cur.participants.contains("chat")
                && (verifiedPayload.isNull("chat") || verifiedPayload.optJSONObject("chat") == null)) {
            throw new KanataDurableTxControl.TxControlException("ROTATION_CHAT_BINDING_REQUIRED",
                    "Authoritative recovery material lacks verified chat participant binding");
        }

        JSONObject out = new JSONObject();
        out.put("version", 1);
        out.put("kind", cur.kind);
        out.put("scope", cur.scope);
        out.put("txnId", cur.txnId);
        out.put("ownerId", cur.ownerId);
        out.put("epoch", cur.epoch);
        out.put("payloadOwnerId", cur.payloadOwnerId);
        out.put("payloadEpoch", cur.payloadEpoch);
        out.put("state", cur.state);
        out.put("direction", cur.decisionDirection);
        out.put("abortOnly", cur.abortOnly);
        out.put("blocked", st.blocked);
        out.put("recoveryAction", st.recoveryAction);
        out.put("cleanupStatus", cur.cleanupStatus);
        JSONArray participantsArr = new JSONArray();
        for (String p : cur.participants) participantsArr.put(p);
        out.put("participants", participantsArr);
        JSONArray pendingArr = new JSONArray();
        for (String p : cur.cleanupPendingParticipants) pendingArr.put(p);
        out.put("cleanupPendingParticipants", pendingArr);
        JSONArray doneArr = new JSONArray();
        for (String p : cur.cleanupCompletedParticipants) doneArr.put(p);
        out.put("cleanupCompletedParticipants", doneArr);
        out.put("participantBindingDigest", verifiedPayload.optString("participantBindingDigest", ""));
        out.put("chat", verifiedPayload.isNull("chat") ? JSONObject.NULL : verifiedPayload.optJSONObject("chat"));
        out.put("auth", verifiedPayload.isNull("auth") ? JSONObject.NULL : verifiedPayload.optJSONObject("auth"));
        out.put("passwords", verifiedPayload.isNull("passwords") ? JSONObject.NULL : verifiedPayload.optJSONObject("passwords"));
        return out;
    }

    public static JSONObject executeConfirmRotationCleanup(
            Context context,
            File root,
            String txnId,
            String ownerId,
            long epoch,
            List<String> completedParticipants,
            boolean allowOwnerTakeover,
            KanataDurableTxControl.KeyBackend keyBackend,
            KanataDurableTxControl.FaultInjector faults) throws Exception {
        KanataDurableTxControl.KeyBackend kb = keyBackend != null
                ? keyBackend : KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        KanataDurableTxControl.FaultInjector fi = faults != null
                ? faults : KanataDurableTxControl.FaultInjector.NONE;
        KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.probe(
                context, root, kb, KanataDurableTxControl.FaultInjector.NONE);
        if (!st.initialized || st.headRecord == null) {
            throw new KanataDurableTxControl.TxControlException("TX_CONTROL_CORRUPT",
                    "Cannot confirm rotation cleanup on unreadable control root");
        }
        KanataDurableTxControl.ControlRecord cur = st.headRecord;
        if (!ROTATION_TX_KIND.equals(cur.kind)) {
            throw new KanataDurableTxControl.TxControlException("CAS_STATE_DRIFT",
                    "Cleanup confirmation requires rotation transaction kind");
        }
        KanataDurableTxControl.requireValidTransactionScope(cur.kind, cur.scope);
        boolean needTakeover = allowOwnerTakeover && !cur.ownerId.equals(ownerId);
        KanataDurableTxControl.ControlRecord updated = KanataDurableTxControl.confirmCleanupParticipants(
                context, root, txnId, ownerId, epoch,
                cur.sequence, cur.recordDigest,
                completedParticipants, needTakeover, needTakeover ? cur.epoch + 1L : 0L,
                kb, fi);
        KanataDurableTxControl.AuthoritativeState after = KanataDurableTxControl.probe(
                context, root, kb, KanataDurableTxControl.FaultInjector.NONE);
        if (!after.initialized || after.headRecord == null) {
            throw new KanataDurableTxControl.TxControlException("TX_CONTROL_CORRUPT",
                    "Control root unreadable after cleanup confirmation");
        }
        boolean stillBlocked = after.blocked || KanataDurableTxControl.CLEANUP_PENDING.equals(updated.cleanupStatus);
        if (!stillBlocked && "READY".equals(after.recoveryAction)) {
            KanataSqlitePlugin.reopenAfterVerifiedFinalized(context, root, updated.activeGenerationId, kb);
            if (!KanataDurableWriterCoordinator.reopenAfterVerifiedFinalized(context, root, updated.activeGenerationId, kb)) {
                throw new KanataDurableTxControl.TxControlException("WRITER_ADMISSION_REOPEN_FAILED",
                        "Failed to reopen Native writer admission after full rotation cleanup");
            }
        }
        JSONObject out = updated.toSummaryJson();
        out.put("confirmed", true);
        out.put("blocked", stillBlocked);
        out.put("ready", !stillBlocked && "READY".equals(after.recoveryAction));
        out.put("recoveryAction", after.recoveryAction);
        return out;
    }

    /**
     * Authoritative cold-start recovery for an interrupted M6-04 rotation transaction:
     * - GATE / PREPARED -> converges strictly to previous (old password), preserves original DB & verifier, cleans target.
     * - DECISION(target) -> converges strictly forward to target (new password), NEVER rolls back to previous!
     * - DECISION(previous) -> converges strictly to previous (old password).
     * - FINALIZED(CLEANUP_PENDING) -> finishes Native retired cleanup & keeps writers CLOSED until JS confirms!
     * - FINALIZED(CLEANUP_COMPLETE) -> idempotent READY convergence + admission reopen.
     */
    public static JSONObject executeRecoverRotationAuthoritative(
            Context context,
            File controlRoot,
            String password,
            String recoveryOwnerId,
            KanataDurableTxControl.KeyBackend keyBackend) throws Exception {
        KanataDurableTxControl.KeyBackend kb = keyBackend != null
                ? keyBackend : KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.probe(
                context, controlRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
        if (!st.initialized || st.headRecord == null
                || "BLOCKED_CORRUPT_OR_UNKNOWN".equals(st.recoveryAction)
                || "BLOCKED_LEGACY_CONFLICT".equals(st.recoveryAction)
                || "BLOCKED_LEGACY_PENDING".equals(st.recoveryAction)) {
            KanataSqlitePlugin.closeAdmission();
            KanataDurableWriterCoordinator.closeAdmission();
            throw new KanataDurableTxControl.TxControlException(st.reasonCode,
                    "Authoritative rotation state cannot auto-converge: " + st.recoveryAction);
        }
        if ("READY".equals(st.recoveryAction)) {
            KanataSqlitePlugin.reopenAfterVerifiedFinalized(context, controlRoot, st.headRecord.activeGenerationId, kb);
            if (!KanataDurableWriterCoordinator.reopenAfterVerifiedFinalized(context, controlRoot, st.headRecord.activeGenerationId, kb)) {
                throw new KanataDurableTxControl.TxControlException("WRITER_ADMISSION_REOPEN_FAILED",
                        "Failed to reopen Native writer admission on READY rotation head");
            }
            // Idempotent post-FINALIZED cleanup: retire both txn-scoped target verifier AND retired generation directory.
            boolean retiredGenRemoved = false;
            try {
                JSONObject cleanOut = executeCleanupRotationRetired(
                        context, controlRoot, st.headRecord.txnId, st.headRecord.decisionDirection, kb);
                retiredGenRemoved = cleanOut.optBoolean("retiredGenerationRemoved", false);
            } catch (Exception ignoredCleanup) {
                KanataM6GenerationStore.retireTargetRecoveryVerifier(controlRoot, st.headRecord.txnId);
            }
            JSONObject out = st.toJson();
            out.put("recovered", true);
            out.put("blocked", false);
            out.put("retiredGenerationRemoved", retiredGenRemoved);
            out.put("convergedDirection", st.headRecord.decisionDirection.isEmpty() ? "none" : st.headRecord.decisionDirection);
            return out;
        }

        KanataSqlitePlugin.closeAdmission();
        KanataDurableWriterCoordinator.closeAdmission();
        KanataDurableTxControl.ControlRecord cur = st.headRecord;
        if (!ROTATION_TX_KIND.equals(cur.kind)) {
            throw new KanataDurableTxControl.TxControlException("CAS_STATE_DRIFT",
                    "Rotation authoritative recovery requires rotation kind");
        }
        KanataDurableTxControl.requireValidTransactionScope(cur.kind, cur.scope);

        if ("BLOCKED_FINALIZED_CLEANUP_PENDING".equals(st.recoveryAction)
                && KanataDurableTxControl.STATE_FINALIZED.equals(cur.state)) {
            if (!KanataM6GenerationStore.verifyRecoveryPasswordForHead(controlRoot, cur, password)) {
                throw new KanataDurableTxControl.TxControlException("AUTH_FAILED",
                        "Rotation recovery password rejected for FINALIZED cleanup pending state");
            }
            KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
            KanataSqlitePlugin.awaitInFlightOperationsDrained();
            KanataSqlitePlugin.drainAndRevokeAllInstances();

            boolean retiredGenRemoved = false;
            String cleanupError = "";
            String effectiveOwner = (recoveryOwnerId != null && !recoveryOwnerId.isEmpty())
                    ? recoveryOwnerId : cur.ownerId;
            try {
                JSONObject cleanOut = executeCleanupRotationRetiredInternal(
                        context, controlRoot, cur.txnId, cur.decisionDirection, effectiveOwner, kb,
                        TEST_CLEANUP_CONFIRM_FAULT_INJECTOR);
                retiredGenRemoved = cleanOut.optBoolean("retiredGenerationRemoved", false);
            } catch (Exception gcErr) {
                cleanupError = extractErrorCode(gcErr);
            }
            if (!effectiveOwner.equals(cur.ownerId) && !cur.participants.contains("kanata-sqlite")
                    && !cur.participants.isEmpty()) {
                String anchor = !cur.cleanupCompletedParticipants.isEmpty()
                        ? cur.cleanupCompletedParticipants.get(0) : "";
                if (!anchor.isEmpty()) {
                    try {
                        KanataDurableTxControl.confirmCleanupParticipants(
                                context, controlRoot, cur.txnId, effectiveOwner, cur.epoch,
                                cur.sequence, cur.recordDigest, Collections.singletonList(anchor),
                                true, cur.epoch + 1L, kb, TEST_CLEANUP_CONFIRM_FAULT_INJECTOR);
                    } catch (Exception ignoredTakeover) {}
                }
            }
            KanataDurableTxControl.AuthoritativeState after = KanataDurableTxControl.probe(
                    context, controlRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
            boolean stillBlocked = after.blocked || !"READY".equals(after.recoveryAction);
            if (!stillBlocked) {
                KanataSqlitePlugin.reopenAfterVerifiedFinalized(context, controlRoot, after.headRecord.activeGenerationId, kb);
                if (!KanataDurableWriterCoordinator.reopenAfterVerifiedFinalized(context, controlRoot, after.headRecord.activeGenerationId, kb)) {
                    throw new KanataDurableTxControl.TxControlException("WRITER_ADMISSION_REOPEN_FAILED",
                            "Failed to reopen Native writer admission after FINALIZED cleanup completion");
                }
            }
            JSONObject out = after.toJson();
            out.put("recovered", !stillBlocked);
            out.put("nativeConverged", cleanupError.isEmpty());
            out.put("blocked", stillBlocked);
            out.put("retiredGenerationRemoved", retiredGenRemoved);
            out.put("cleanupError", cleanupError);
            out.put("convergedDirection", cur.decisionDirection.isEmpty() ? "none" : cur.decisionDirection);
            return out;
        }

        if (KanataDurableTxControl.STATE_DECISION.equals(cur.state)
                && KanataDurableTxControl.DIR_TARGET.equals(cur.decisionDirection)) {
            verifyTargetRecoveryVerifierBinding(context, controlRoot, cur, kb);
        }
        if (!KanataM6GenerationStore.verifyRecoveryPasswordForHead(controlRoot, cur, password)) {
            throw new KanataDurableTxControl.TxControlException("AUTH_FAILED",
                    "Rotation recovery password rejected for state=" + cur.state + " dir=" + cur.decisionDirection);
        }

        KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        KanataSqlitePlugin.awaitInFlightOperationsDrained();
        KanataSqlitePlugin.drainAndRevokeAllInstances();

        if (KanataDurableTxControl.STATE_GATE.equals(cur.state)) {
            boolean needTakeover = !recoveryOwnerId.equals(cur.ownerId);
            long nextEpoch = needTakeover ? cur.epoch + 1L : cur.epoch;
            KanataDurableTxControl.GenerationRegistration prevGen = cur.previousGeneration != null
                    ? cur.previousGeneration
                    : KanataDurableTxControl.GenerationRegistration.absentGeneration("gen-prev-absent");
            cur = KanataDurableTxControl.compareAndSetTransition(
                    context, controlRoot, cur.txnId, recoveryOwnerId, cur.epoch,
                    cur.sequence, cur.recordDigest,
                    KanataDurableTxControl.STATE_PREPARED, KanataDurableTxControl.DIR_NONE,
                    true, "", prevGen, null, cur.activeGenerationId,
                    cur.inputDigest, cur.payloadId, "rotation-recovery-abort-gate",
                    cur.kind, cur.scope, cur.participants, needTakeover, nextEpoch,
                    kb, KanataDurableTxControl.FaultInjector.NONE);
        }
        if (KanataDurableTxControl.STATE_PREPARED.equals(cur.state)) {
            boolean needTakeover = !recoveryOwnerId.equals(cur.ownerId);
            long nextEpoch = needTakeover ? cur.epoch + 1L : cur.epoch;
            String prevActive = (cur.previousGeneration != null && !cur.previousGeneration.absent)
                    ? cur.previousGeneration.generationId : "";
            cur = KanataDurableTxControl.compareAndSetTransition(
                    context, controlRoot, cur.txnId, recoveryOwnerId, cur.epoch,
                    cur.sequence, cur.recordDigest,
                    KanataDurableTxControl.STATE_DECISION, KanataDurableTxControl.DIR_PREVIOUS,
                    cur.abortOnly, cur.preparedDigest, cur.previousGeneration, cur.targetGeneration,
                    prevActive, cur.inputDigest, cur.payloadId, "rotation-recovery-decided-previous",
                    cur.kind, cur.scope, cur.participants, needTakeover, nextEpoch,
                    kb, KanataDurableTxControl.FaultInjector.NONE);
        }
        if (KanataDurableTxControl.STATE_DECISION.equals(cur.state)) {
            if (!recoveryOwnerId.equals(cur.ownerId)) {
                cur = KanataDurableTxControl.compareAndSetTransition(
                        context, controlRoot, cur.txnId, recoveryOwnerId, cur.epoch,
                        cur.sequence, cur.recordDigest,
                        KanataDurableTxControl.STATE_DECISION, cur.decisionDirection,
                        cur.abortOnly, cur.preparedDigest, cur.previousGeneration, cur.targetGeneration,
                        cur.activeGenerationId, cur.inputDigest, cur.payloadId, "rotation-recovery-owner-takeover",
                        cur.kind, cur.scope, cur.participants, true, cur.epoch + 1L,
                        kb, KanataDurableTxControl.FaultInjector.NONE);
            }
            final KanataDurableTxControl.ControlRecord decisionCur = cur;
            boolean toTarget = KanataDurableTxControl.DIR_TARGET.equals(decisionCur.decisionDirection);
            KanataDurableTxControl.GenerationRegistration chosen = toTarget
                    ? decisionCur.targetGeneration : decisionCur.previousGeneration;
            String chosenGenId = (chosen != null && !chosen.absent) ? chosen.generationId : "";

            KanataDurableTxControl.RecoveryCapability applyCap = KanataDurableTxControl.issueRecoveryCapability(
                    context, controlRoot, decisionCur.txnId, "kanata", KanataDurableTxControl.OP_APPLY_GENERATION,
                    chosenGenId, decisionCur.ownerId, decisionCur.epoch, KanataDurableTxControl.DEFAULT_CAPABILITY_TTL_MS, kb);

            KanataDurableTxControl.executeRecoveryWriteWithCapability(
                    context, controlRoot, applyCap, "kanata", KanataDurableTxControl.OP_APPLY_GENERATION, kb,
                    () -> {
                        if (toTarget) {
                            verifyTargetRecoveryVerifierBinding(context, controlRoot, decisionCur, kb);
                            KanataM6GenerationStore.commitTargetRecoveryVerifier(
                                    controlRoot, decisionCur.txnId, null, password, KanataDurableTxControl.FaultInjector.NONE);
                        }
                        return null;
                    });

            KanataM6GenerationStore.ActiveGenerationHealth health = null;
            if (!chosenGenId.isEmpty()) {
                KanataDurableTxControl.verifyGenerationMaterialsOnDisk(controlRoot, chosen);
                health = KanataM6GenerationStore.openAndVerifyGeneration(controlRoot, chosenGenId, password);
                KanataDurableTxControl.recordDecisionGenerationVerified(context, controlRoot, decisionCur, chosen, kb);
            }

            executeFinalizeRotationTransaction(
                    context, controlRoot, decisionCur.txnId, decisionCur.ownerId, decisionCur.epoch,
                    decisionCur.sequence, decisionCur.recordDigest, decisionCur.preparedDigest, password,
                    kb, KanataDurableTxControl.FaultInjector.NONE);

            String cleanupError = "";
            boolean retiredGenRemoved = false;
            try {
                JSONObject cleanOut = executeCleanupRotationRetiredInternal(
                        context, controlRoot, decisionCur.txnId, decisionCur.decisionDirection,
                        decisionCur.ownerId, kb, TEST_CLEANUP_CONFIRM_FAULT_INJECTOR);
                retiredGenRemoved = cleanOut.optBoolean("retiredGenerationRemoved", false);
            } catch (Exception gcErr) {
                cleanupError = extractErrorCode(gcErr);
            }

            KanataDurableTxControl.AuthoritativeState after = KanataDurableTxControl.probe(
                    context, controlRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
            boolean stillBlocked = after.blocked || !"READY".equals(after.recoveryAction);
            JSONObject out = after.toJson();
            out.put("recovered", !stillBlocked);
            out.put("nativeConverged", cleanupError.isEmpty());
            out.put("blocked", stillBlocked);
            out.put("finalized", true);
            out.put("retiredGenerationRemoved", retiredGenRemoved);
            out.put("convergedDirection", decisionCur.decisionDirection);
            out.put("cleanupError", cleanupError);
            if (health != null) {
                out.put("activeHealth", health.toJson());
            }
            return out;
        }
        throw new KanataDurableTxControl.TxControlException("TX_CONTROL_UNKNOWN_STATE",
                "Unexpected rotation recovery state: " + cur.state);
    }

    @PluginMethod
    public void beginRotationGateAndDrain(PluginCall call) {
        if (!requireActivated(call)) return;
        recordCall("beginRotationGateAndDrain");
        final String txnId = call.getString("txnId", "rot-" + UUID.randomUUID().toString().substring(0, 12));
        final String ownerId = call.getString("ownerId", "ui-password-rotation");
        final long epoch = call.getData().optLong("epoch", 1L);
        final long expectedSeq = call.getData().optLong("expectedSeq", 0L);
        final String expectedDigest = call.getString("expectedDigest", "");
        final String chatPreGatePayloadJson = call.getString("chatPreGatePayloadJson", "");
        final JSArray participantsArr = call.getArray("participants");
        final List<String> participants = new ArrayList<>();
        if (participantsArr != null) {
            for (int i = 0; i < participantsArr.length(); i++) {
                String p = participantsArr.optString(i, "");
                if (!p.isEmpty()) participants.add(p);
            }
        }
        WORKER.execute(() -> {
            try {
                long t0 = android.os.SystemClock.elapsedRealtime();
                KanataDurableTxControl.ControlRecord gated = executeBeginRotationGateAndDrain(
                        getContext(), controlRoot(), txnId, ownerId, epoch, expectedSeq, expectedDigest,
                        participants, chatPreGatePayloadJson,
                        KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                        TEST_GATE_FAULT_INJECTOR);
                updateRotationTelemetry("nativeGateMs", android.os.SystemClock.elapsedRealtime() - t0);
                call.resolve(JSObject.fromJSONObject(gated.toSummaryJson()));
            } catch (Exception e) {
                call.reject(e.getMessage(), extractErrorCode(e));
            }
        });
    }

    @PluginMethod
    public void prepareRotationTransaction(PluginCall call) {
        if (!requireActivated(call)) return;
        recordCall("prepareRotationTransaction");
        final String txnId = call.getString("txnId", "");
        final String ownerId = call.getString("ownerId", "");
        final long epoch = call.getData().optLong("epoch", 0L);
        final long expectedSeq = call.getData().optLong("expectedSeq", 0L);
        final String expectedDigest = call.getString("expectedDigest", "");
        final String currentPassword = call.getString("currentPassword", "");
        final String newPassword = call.getString("newPassword", "");
        final String participantPayloadJson = call.getString("participantPayloadJson", "{}");
        scrubSecrets(call);
        WORKER.execute(() -> {
            try {
                long t0 = android.os.SystemClock.elapsedRealtime();
                JSONObject res = executePrepareRotationTransaction(
                        getContext(), controlRoot(), txnId, ownerId, epoch, expectedSeq, expectedDigest,
                        currentPassword, newPassword, participantPayloadJson,
                        KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                        KanataDurableTxControl.FaultInjector.NONE);
                updateRotationTelemetry("nativePrepareMs", android.os.SystemClock.elapsedRealtime() - t0);
                updateRotationTelemetry("kdfMs", res.optLong("kdfMs", -1L));
                updateRotationTelemetry("rewrapMs", res.optLong("rewrapMs", -1L));
                updateRotationTelemetry("dbCopyMs", res.optLong("dbCopyMs", -1L));
                updateRotationTelemetry("verifyMs", res.optLong("verifyMs", -1L));
                updateRotationTelemetry("dekFingerprintBefore", res.optString("dekFingerprintBefore", ""));
                updateRotationTelemetry("dekFingerprintAfter", res.optString("dekFingerprintAfter", ""));
                updateRotationTelemetry("dbSha256Hex", res.optString("dbSha256Hex", ""));
                updateRotationTelemetry("previousGenerationId", res.optString("previousGenerationId", ""));
                updateRotationTelemetry("targetGenerationId", res.optString("targetGenerationId", ""));
                call.resolve(JSObject.fromJSONObject(res));
            } catch (Exception e) {
                call.reject(e.getMessage(), extractErrorCode(e));
            }
        });
    }

    @PluginMethod
    public void commitRotationDecision(PluginCall call) {
        if (!requireActivated(call)) return;
        recordCall("commitRotationDecision");
        final String txnId = call.getString("txnId", "");
        final String ownerId = call.getString("ownerId", "");
        final long epoch = call.getData().optLong("epoch", 0L);
        final long expectedSeq = call.getData().optLong("expectedSeq", 0L);
        final String expectedDigest = call.getString("expectedDigest", "");
        final String preparedDigest = call.getString("preparedDigest", "");
        final String direction = call.getString("direction", KanataDurableTxControl.DIR_TARGET);
        final String currentPassword = call.getString("currentPassword", "");
        scrubSecrets(call);
        WORKER.execute(() -> {
            try {
                long t0 = android.os.SystemClock.elapsedRealtime();
                KanataDurableTxControl.ControlRecord decided = executeCommitRotationDecision(
                        getContext(), controlRoot(), txnId, ownerId, epoch, expectedSeq, expectedDigest,
                        preparedDigest, direction, currentPassword,
                        KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                        KanataDurableTxControl.FaultInjector.NONE);
                updateRotationTelemetry("nativeDecisionMs", android.os.SystemClock.elapsedRealtime() - t0);
                call.resolve(JSObject.fromJSONObject(decided.toSummaryJson()));
            } catch (Exception e) {
                call.reject(e.getMessage(), extractErrorCode(e));
            }
        });
    }

    @PluginMethod
    public void applyRotationTarget(PluginCall call) {
        if (!requireActivated(call)) return;
        recordCall("applyRotationTarget");
        final String txnId = call.getString("txnId", "");
        final String ownerId = call.getString("ownerId", "");
        final long epoch = call.getData().optLong("epoch", 0L);
        final String newPassword = call.getString("newPassword", "");
        scrubSecrets(call);
        WORKER.execute(() -> {
            try {
                long t0 = android.os.SystemClock.elapsedRealtime();
                JSONObject applied = executeApplyRotationTarget(
                        getContext(), controlRoot(), txnId, ownerId, epoch, newPassword,
                        KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                        KanataDurableTxControl.FaultInjector.NONE);
                updateRotationTelemetry("nativeApplyMs", android.os.SystemClock.elapsedRealtime() - t0);
                call.resolve(JSObject.fromJSONObject(applied));
            } catch (Exception e) {
                call.reject(e.getMessage(), extractErrorCode(e));
            }
        });
    }

    @PluginMethod
    public void finalizeRotationTransaction(PluginCall call) {
        if (!requireActivated(call)) return;
        recordCall("finalizeRotationTransaction");
        final String txnId = call.getString("txnId", "");
        final String ownerId = call.getString("ownerId", "");
        final long epoch = call.getData().optLong("epoch", 0L);
        final long expectedSeq = call.getData().optLong("expectedSeq", 0L);
        final String expectedDigest = call.getString("expectedDigest", "");
        final String preparedDigest = call.getString("preparedDigest", "");
        final String password = call.getString("password", "");
        scrubSecrets(call);
        WORKER.execute(() -> {
            try {
                long t0 = android.os.SystemClock.elapsedRealtime();
                JSONObject fin = executeFinalizeRotationTransaction(
                        getContext(), controlRoot(), txnId, ownerId, epoch, expectedSeq, expectedDigest,
                        preparedDigest, password,
                        KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                        KanataDurableTxControl.FaultInjector.NONE);
                updateRotationTelemetry("nativeFinalizeMs", android.os.SystemClock.elapsedRealtime() - t0);
                call.resolve(JSObject.fromJSONObject(fin));
            } catch (Exception e) {
                call.reject(e.getMessage(), extractErrorCode(e));
            }
        });
    }

    @PluginMethod
    public void cleanupRotationRetired(PluginCall call) {
        if (!requireActivated(call)) return;
        recordCall("cleanupRotationRetired");
        final String txnId = call.getString("txnId", "");
        final String direction = call.getString("direction", "");
        WORKER.execute(() -> {
            try {
                long t0 = android.os.SystemClock.elapsedRealtime();
                JSONObject cleaned = executeCleanupRotationRetired(
                        getContext(), controlRoot(), txnId, direction,
                        KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
                updateRotationTelemetry("nativeCleanupMs", android.os.SystemClock.elapsedRealtime() - t0);
                call.resolve(JSObject.fromJSONObject(cleaned));
            } catch (Exception e) {
                call.reject(e.getMessage(), extractErrorCode(e));
            }
        });
    }

    @PluginMethod
    public void readRotationRecoveryMaterial(PluginCall call) {
        if (!requireActivated(call)) return;
        recordCall("readRotationRecoveryMaterial");
        final String txnId = call.getString("txnId", "");
        final String ownerId = call.getString("ownerId", "");
        final long epoch = call.getData().optLong("epoch", 0L);
        WORKER.execute(() -> {
            try {
                JSONObject res = executeReadRotationRecoveryMaterial(
                        getContext(), controlRoot(), txnId, ownerId, epoch,
                        KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
                call.resolve(JSObject.fromJSONObject(res));
            } catch (Exception e) {
                call.reject(e.getMessage(), extractErrorCode(e));
            }
        });
    }

    @PluginMethod
    public void confirmRotationCleanup(PluginCall call) {
        if (!requireActivated(call)) return;
        recordCall("confirmRotationCleanup");
        final String txnId = call.getString("txnId", "");
        final String ownerId = call.getString("ownerId", "");
        final long epoch = call.getData().optLong("epoch", 0L);
        final boolean allowOwnerTakeover = Boolean.TRUE.equals(call.getBoolean("allowOwnerTakeover", false));
        final JSArray completedArr = call.getArray("completedParticipants");
        final List<String> completed = new ArrayList<>();
        if (completedArr != null) {
            for (int i = 0; i < completedArr.length(); i++) {
                String p = completedArr.optString(i, "");
                if (!p.isEmpty()) completed.add(p);
            }
        }
        WORKER.execute(() -> {
            try {
                JSONObject res = executeConfirmRotationCleanup(
                        getContext(), controlRoot(), txnId, ownerId, epoch,
                        completed, allowOwnerTakeover,
                        KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                        TEST_CLEANUP_CONFIRM_FAULT_INJECTOR);
                call.resolve(JSObject.fromJSONObject(res));
            } catch (Exception e) {
                call.reject(e.getMessage(), extractErrorCode(e));
            }
        });
    }

    @PluginMethod
    public void recoverRotationAuthoritative(PluginCall call) {
        if (!requireActivated(call)) return;
        recordCall("recoverRotationAuthoritative");
        final String password = call.getString("password", "");
        final String ownerId = call.getString("ownerId", "cold-start-rotation-recovery");
        scrubSecrets(call);
        WORKER.execute(() -> {
            try {
                JSONObject res = executeRecoverRotationAuthoritative(
                        getContext(), controlRoot(), password, ownerId,
                        KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
                call.resolve(JSObject.fromJSONObject(res));
            } catch (Exception e) {
                call.reject(e.getMessage(), extractErrorCode(e));
            }
        });
    }
}
