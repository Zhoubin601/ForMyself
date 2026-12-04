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
import java.util.List;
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

            persistenceAttempted = true;
            return KanataDurableTxControl.compareAndSetTransition(
                    context, root, txnId, ownerId, epoch, expectedSeq, expectedDigest,
                    KanataDurableTxControl.STATE_GATE, KanataDurableTxControl.DIR_NONE,
                    false, "", curPrev, null, activeGenId, "", "", "rotation-gate-drained",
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

    private static String computeRotationInputDigest(
            String txnId,
            String prevGenId,
            String targetGenId,
            String recoveryVerifierDigest) throws Exception {
        return KanataDurableTxControl.sha256Hex(
                ("ForMyself/RotationPrepared/v1\0" + txnId + "\0" + prevGenId + "\0"
                        + targetGenId + "\0" + recoveryVerifierDigest).getBytes(StandardCharsets.UTF_8));
    }

    private static void verifyTargetRecoveryVerifierBinding(
            File root,
            KanataDurableTxControl.ControlRecord rec) throws Exception {
        String prevGenId = rec.previousGeneration != null ? rec.previousGeneration.generationId : "";
        String targetGenId = rec.targetGeneration != null ? rec.targetGeneration.generationId : "";
        String actualDigest = KanataM6GenerationStore.targetRecoveryVerifierDigestHex(root, rec.txnId);
        String expectedInput = computeRotationInputDigest(rec.txnId, prevGenId, targetGenId, actualDigest);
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

            String safePayload = participantPayloadJson != null ? participantPayloadJson : "{}";
            String payloadId = KanataDurableTxControl.writeEncryptedPayload(
                    context, root, txnId, "rotation-state", targetGen.generationId,
                    safePayload.getBytes(StandardCharsets.UTF_8), kb, fi);

            String inputDigest = computeRotationInputDigest(txnId, prevGen.generationId, targetGen.generationId, recoveryVerifierDigest);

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
            verifyTargetRecoveryVerifierBinding(root, st.headRecord);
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
                    verifyTargetRecoveryVerifierBinding(root, cur);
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
            // Idempotent duplicate finalize call!
            KanataSqlitePlugin.reopenAfterVerifiedFinalized(context, root, st.headRecord.activeGenerationId, kb);
            if (!KanataDurableWriterCoordinator.reopenAfterVerifiedFinalized(context, root, st.headRecord.activeGenerationId, kb)) {
                throw new KanataDurableTxControl.TxControlException("WRITER_ADMISSION_REOPEN_FAILED",
                        "Failed to reopen Native writer admission on duplicate rotation FINALIZED");
            }
            return st.headRecord.toSummaryJson().put("finalized", true).put("alreadyFinalized", true);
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
                cur.activeGenerationId, cur.inputDigest, cur.payloadId, "rotation-finalized",
                cur.kind, cur.scope, cur.participants, false, 0L, kb, fi);

        KanataSqlitePlugin.reopenAfterVerifiedFinalized(context, root, fin.activeGenerationId, kb);
        if (!KanataDurableWriterCoordinator.reopenAfterVerifiedFinalized(context, root, fin.activeGenerationId, kb)) {
            throw new KanataDurableTxControl.TxControlException("WRITER_ADMISSION_REOPEN_FAILED",
                    "Failed to reopen Native writer admission after rotation FINALIZED");
        }
        return fin.toSummaryJson().put("finalized", true).put("alreadyFinalized", false);
    }

    public static JSONObject executeCleanupRotationRetired(
            Context context,
            File root,
            String txnId,
            String direction,
            KanataDurableTxControl.KeyBackend keyBackend) throws Exception {
        KanataDurableTxControl.KeyBackend kb = keyBackend != null
                ? keyBackend : KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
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
        return new JSONObject()
                .put("cleaned", true)
                .put("txnId", fin.txnId)
                .put("retiredGenerationRemoved", genRemoved)
                .put("targetVerifierRemoved", targetVerifierRemoved);
    }

    /**
     * Authoritative cold-start recovery for an interrupted M6-04 rotation transaction:
     * - GATE / PREPARED -> converges strictly to previous (old password), preserves original DB & verifier, cleans target.
     * - DECISION(target) -> converges strictly forward to target (new password), NEVER rolls back to previous!
     * - DECISION(previous) -> converges strictly to previous (old password).
     * - FINALIZED -> idempotent cleanup (including retired generation) + admission reopen.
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

        if (KanataDurableTxControl.STATE_DECISION.equals(cur.state)
                && KanataDurableTxControl.DIR_TARGET.equals(cur.decisionDirection)) {
            verifyTargetRecoveryVerifierBinding(controlRoot, cur);
        }
        if (!KanataM6GenerationStore.verifyRecoveryPasswordForHead(controlRoot, cur, password)) {
            throw new KanataDurableTxControl.TxControlException("AUTH_FAILED",
                    "Rotation recovery password rejected for state=" + cur.state + " dir=" + cur.decisionDirection);
        }

        KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        KanataSqlitePlugin.awaitInFlightOperationsDrained();
        KanataSqlitePlugin.drainAndRevokeAllInstances();

        if (KanataDurableTxControl.STATE_GATE.equals(cur.state)) {
            KanataDurableTxControl.GenerationRegistration prevGen = cur.previousGeneration != null
                    ? cur.previousGeneration
                    : KanataDurableTxControl.GenerationRegistration.absentGeneration("gen-prev-absent");
            cur = KanataDurableTxControl.compareAndSetTransition(
                    context, controlRoot, cur.txnId, recoveryOwnerId, cur.epoch,
                    cur.sequence, cur.recordDigest,
                    KanataDurableTxControl.STATE_PREPARED, KanataDurableTxControl.DIR_NONE,
                    true, "", prevGen, null, cur.activeGenerationId,
                    cur.inputDigest, cur.payloadId, "rotation-recovery-abort-gate",
                    cur.kind, cur.scope, cur.participants, true, cur.epoch + 1L,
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
                            verifyTargetRecoveryVerifierBinding(controlRoot, decisionCur);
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

            JSONObject finOut = executeFinalizeRotationTransaction(
                    context, controlRoot, decisionCur.txnId, decisionCur.ownerId, decisionCur.epoch,
                    decisionCur.sequence, decisionCur.recordDigest, decisionCur.preparedDigest, password,
                    kb, KanataDurableTxControl.FaultInjector.NONE);

            String cleanupError = "";
            try {
                executeCleanupRotationRetired(context, controlRoot, decisionCur.txnId, decisionCur.decisionDirection, kb);
            } catch (Exception gcErr) {
                cleanupError = extractErrorCode(gcErr);
            }

            finOut.put("recovered", true);
            finOut.put("blocked", false);
            finOut.put("convergedDirection", decisionCur.decisionDirection);
            finOut.put("cleanupError", cleanupError);
            if (health != null) {
                finOut.put("activeHealth", health.toJson());
            }
            return finOut;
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
                        participants, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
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
