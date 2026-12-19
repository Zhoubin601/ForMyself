package com.yubin.formyself;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * M6-03 R03-02 / R03-03 Process-wide linearizable Native Writer Admission Coordinator.
 *
 * Shared by:
 * - KanataDurableWriterPlugin (Preferences commit-backed adapter & SecureCredentials leases)
 * - TodoRepository (CAS & widget completion writes)
 * - TodoReminderReceiver (async broadcast & reschedule lifecycle)
 * - TodoWidgetProvider, TodoWidgetAnimation, TodoWidgetSpacing, TodoWidgetService
 *
 * Strict Lock Ordering (Acyclic DAG):
 *   L1: KanataM6RestoreBridgePlugin.WORKER
 *   L2: Domain locks (TodoRepository.LOCK / TodoReminderReceiver.LOCK)
 *   L3: KanataDurableTxControl.control.lock (cross-process FileChannel.lock)
 *   L4: KanataDurableWriterCoordinator.stateLock (strict LEAF lock + drainedCondition)
 *
 * Invariants:
 * - Never acquire control.lock, perform disk/Keystore I/O, or invoke external callbacks/hooks
 *   while holding stateLock.
 * - Uninitialized ordinary production APKs (controlRoot absent) incur ZERO side effects:
 *   never create controlRoot or Keystore keys.
 * - Drain timeout or unknown authoritative state is strictly Fail-Closed (remains CLOSED).
 */
public final class KanataDurableWriterCoordinator {
    public static final long DEFAULT_DRAIN_TIMEOUT_MS = 15_000L;
    public static final long DEFAULT_CREDENTIAL_LEASE_TTL_MS = 60_000L;

    public enum AdmissionState {
        UNINITIALIZED,
        OPEN,
        CLOSING,
        CLOSED
    }

    /** Functional editor callback executed inside control.lock + commit() verification. */
    @FunctionalInterface
    public interface SharedPrefsEdit {
        void apply(SharedPreferences.Editor editor) throws Exception;
    }

    /** Synthetic-only deterministic test hooks; strictly gated by BuildConfig.KANATA_M2_SYNTHETIC. */
    public interface WriterTestHook {
        default void onWriterHoldingLease(String scope) {}
        default boolean shouldFailSharedPreferencesCommit(String prefsName, String scope) { return false; }
    }

    private static final ReentrantLock STATE_LOCK = new ReentrantLock();
    private static final Condition DRAINED_CONDITION = STATE_LOCK.newCondition();

    private static AdmissionState state = AdmissionState.UNINITIALIZED;
    private static long barrierEpoch = 0L;
    private static final Map<String, WriterLease> ACTIVE_LEASES = new LinkedHashMap<>();
    private static final CopyOnWriteArrayList<Runnable> ON_CLOSING_LISTENERS = new CopyOnWriteArrayList<>();

    private static volatile WriterTestHook TEST_HOOK = null;
    private static volatile long TEST_DRAIN_TIMEOUT_OVERRIDE_MS = -1L;

    private KanataDurableWriterCoordinator() {}

    public static final class WriterLease implements AutoCloseable {
        public final String leaseId;
        public final String scope;
        public final String ownerId;
        public final String activeGenerationId;
        public final long epoch;
        public final long barrierEpoch;
        public final long acquiredAtElapsedMs;
        public final long ttlMs;
        private final AtomicBoolean released = new AtomicBoolean(false);

        private WriterLease(
                String leaseId,
                String scope,
                String ownerId,
                String activeGenerationId,
                long epoch,
                long barrierEpoch,
                long ttlMs) {
            this.leaseId = leaseId;
            this.scope = scope;
            this.ownerId = ownerId == null ? "" : ownerId;
            this.activeGenerationId = activeGenerationId == null ? "" : activeGenerationId;
            this.epoch = epoch;
            this.barrierEpoch = barrierEpoch;
            this.acquiredAtElapsedMs = SystemClock.elapsedRealtime();
            this.ttlMs = ttlMs;
        }

        public boolean isReleased() {
            return released.get();
        }

        public void release() {
            if (!released.compareAndSet(false, true)) return;
            STATE_LOCK.lock();
            try {
                ACTIVE_LEASES.remove(leaseId);
                if (ACTIVE_LEASES.isEmpty()) {
                    DRAINED_CONDITION.signalAll();
                }
            } finally {
                STATE_LOCK.unlock();
            }
        }

        @Override
        public void close() {
            release();
        }
    }

    public static void registerOnClosingListener(Runnable listener) {
        if (listener != null) {
            ON_CLOSING_LISTENERS.addIfAbsent(listener);
        }
    }

    public static void setTestHookForSyntheticTest(WriterTestHook hook) {
        if (BuildConfig.KANATA_M2_SYNTHETIC) {
            TEST_HOOK = hook;
        }
    }

    public static void setTestDrainTimeoutMsForSyntheticTest(long timeoutMs) {
        if (BuildConfig.KANATA_M2_SYNTHETIC) {
            TEST_DRAIN_TIMEOUT_OVERRIDE_MS = timeoutMs;
        }
    }

    public static void resetForSyntheticTest() {
        if (!BuildConfig.KANATA_M2_SYNTHETIC) return;
        TEST_HOOK = null;
        TEST_DRAIN_TIMEOUT_OVERRIDE_MS = -1L;
        STATE_LOCK.lock();
        try {
            ACTIVE_LEASES.clear();
            state = AdmissionState.UNINITIALIZED;
            barrierEpoch++;
            DRAINED_CONDITION.signalAll();
        } finally {
            STATE_LOCK.unlock();
        }
    }

    public static AdmissionState getAdmissionState() {
        STATE_LOCK.lock();
        try { return state; }
        finally { STATE_LOCK.unlock(); }
    }

    public static boolean isOpen() {
        return getAdmissionState() == AdmissionState.OPEN;
    }

    public static long getBarrierEpoch() {
        STATE_LOCK.lock();
        try { return barrierEpoch; }
        finally { STATE_LOCK.unlock(); }
    }

    public static int getActiveLeaseCount() {
        STATE_LOCK.lock();
        try { return ACTIVE_LEASES.size(); }
        finally { STATE_LOCK.unlock(); }
    }

    /** In-process observation only. Durable callers still need their control-lock and HEAD checks. */
    static boolean isClosedAndDrainedAt(long expectedEpoch) {
        STATE_LOCK.lock();
        try {
            return state == AdmissionState.CLOSED && barrierEpoch == expectedEpoch && ACTIVE_LEASES.isEmpty();
        } finally { STATE_LOCK.unlock(); }
    }

    private static int safeLstatMode(File f) throws ErrnoException {
        try {
            StructStat st = Os.lstat(f.getPath());
            return st.st_mode;
        } catch (ErrnoException e) {
            if (e.errno == OsConstants.ENOENT) return 0;
            throw e;
        }
    }

    /**
     * Evaluate authoritative disk state WITHOUT holding STATE_LOCK.
     * Ordinary uninitialized APK (controlRoot absent) has zero side effects.
     */
    private static AdmissionState evaluateAuthoritativeState(
            Context context,
            File controlRoot,
            KanataDurableTxControl.KeyBackend keyBackend,
            String expectedActiveGenerationId) {
        try {
            if (KanataP7SettingsStorageRoute.blocksOrdinaryWritesForEnrollment(context)) {
                return AdmissionState.CLOSED;
            }
            File root = controlRoot != null ? controlRoot : KanataDurableTxControl.effectiveControlRoot(context);
            KanataDurableTxControl.LegacyInventory legacy = KanataDurableTxControl.inspectLegacyRestoreArtifacts(context);
            if (legacy.orphanOrConflict) {
                return AdmissionState.CLOSED;
            }
            int rootMode = safeLstatMode(root);
            if (rootMode == 0) {
                // Ordinary uninitialized APK: zero control root creation, zero Keystore access.
                // Background writers still check blockOnLegacyPending inside executeOrdinaryWriteUnderFence.
                return AdmissionState.OPEN;
            }
            if (!OsConstants.S_ISDIR(rootMode)) {
                return AdmissionState.CLOSED;
            }
            KanataDurableTxControl.KeyBackend kb = keyBackend != null
                    ? keyBackend : KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
            KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.probe(
                    context, root, kb, KanataDurableTxControl.FaultInjector.NONE);
            if (!st.initialized || st.blocked || !"READY".equals(st.recoveryAction) || st.headRecord == null) {
                return AdmissionState.CLOSED;
            }
            if (!KanataDurableTxControl.STATE_FINALIZED.equals(st.headRecord.state)) {
                return AdmissionState.CLOSED;
            }
            if (st.legacyInventory != null && !st.legacyInventory.clean) {
                return AdmissionState.CLOSED;
            }
            if (expectedActiveGenerationId != null && !expectedActiveGenerationId.isEmpty()) {
                if (!expectedActiveGenerationId.equals(st.headRecord.activeGenerationId)) {
                    return AdmissionState.CLOSED;
                }
            }
            return AdmissionState.OPEN;
        } catch (Throwable t) {
            return AdmissionState.CLOSED;
        }
    }

    public static AdmissionState initializeFromAuthoritativeState(
            Context context,
            File controlRoot,
            KanataDurableTxControl.KeyBackend keyBackend) {
        long observedEpoch;
        STATE_LOCK.lock();
        try {
            if (state != AdmissionState.UNINITIALIZED) {
                return state;
            }
            observedEpoch = barrierEpoch;
        } finally {
            STATE_LOCK.unlock();
        }

        AdmissionState target = evaluateAuthoritativeState(context, controlRoot, keyBackend, null);

        STATE_LOCK.lock();
        try {
            if (state != AdmissionState.UNINITIALIZED || barrierEpoch != observedEpoch) {
                return state;
            }
            state = target;
            barrierEpoch++;
            return state;
        } finally {
            STATE_LOCK.unlock();
        }
    }

    public static WriterLease tryAcquireLease(Context context, File controlRoot, String scope) {
        return tryAcquireLease(context, controlRoot, scope, 0L);
    }

    public static WriterLease tryAcquireLease(Context context, File controlRoot, String scope, long ttlMs) {
        if (getAdmissionState() == AdmissionState.UNINITIALIZED) {
            File root = controlRoot != null ? controlRoot : KanataDurableTxControl.effectiveControlRoot(context);
            initializeFromAuthoritativeState(context, root, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
        }
        STATE_LOCK.lock();
        try {
            if (state != AdmissionState.OPEN) {
                return null;
            }
            String leaseId = "nw-" + UUID.randomUUID();
            WriterLease lease = new WriterLease(leaseId, scope != null ? scope : "ordinary",
                    "native", "", 0L, barrierEpoch, ttlMs);
            ACTIVE_LEASES.put(leaseId, lease);
            return lease;
        } finally {
            STATE_LOCK.unlock();
        }
    }

    /**
     * Acquire a Native WriterLease for SecureCredentials spanning BOTH credential write and readback verification.
     * Binds authoritative (ownerId, scope, activeGenerationId, epoch) from disk control root when initialized,
     * while preserving zero side effects on uninitialized ordinary production APKs.
     */
    public static WriterLease acquireCredentialLease(
            Context context,
            File controlRoot,
            String scope) throws KanataDurableTxControl.TxControlException {
        File root = controlRoot != null ? controlRoot : KanataDurableTxControl.effectiveControlRoot(context);
        if (getAdmissionState() == AdmissionState.UNINITIALIZED) {
            initializeFromAuthoritativeState(context, root, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
        }
        // Step 1: Acquire an in-flight lease atomically under STATE_LOCK while OPEN.
        WriterLease preliminary = tryAcquireLease(context, root, scope, DEFAULT_CREDENTIAL_LEASE_TTL_MS);
        if (preliminary == null) {
            throw KanataDurableTxControl.TxControlException.withExactCodeMessage(
                    "WRITER_ADMISSION_CLOSED",
                    "Native writer admission is not OPEN for credential scope=" + scope);
        }
        // Step 2: Verify authoritative disk fence OUTSIDE STATE_LOCK (zero nested locks).
        String boundOwner = "ordinary-legacy";
        String boundActiveGen = "";
        long boundEpoch = 0L;
        try {
            // This lease gates SecureCredentials directly, rather than executing the
            // ordinary write wrapper. Check the same durable enrollment refusal here.
            KanataDurableTxControl.requireNoOrdinaryEnrollmentIntent(context);
            KanataDurableTxControl.LegacyInventory legacy = KanataDurableTxControl.inspectLegacyRestoreArtifacts(context);
            if (legacy.orphanOrConflict) {
                throw KanataDurableTxControl.TxControlException.withExactCodeMessage(
                        "RESTORE_RECOVERY_REQUIRED",
                        "Legacy restore artifact conflict/orphan: " + legacy.status);
            }
            int rootMode = safeLstatMode(root);
            if (rootMode != 0) {
                if (!OsConstants.S_ISDIR(rootMode)) {
                    throw new KanataDurableTxControl.TxControlException("TX_CONTROL_CORRUPT", "Control root is not a directory");
                }
                KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.probe(
                        context, root, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                        KanataDurableTxControl.FaultInjector.NONE);
                if (!st.initialized || st.blocked || !"READY".equals(st.recoveryAction) || st.headRecord == null) {
                    throw KanataDurableTxControl.TxControlException.withExactCodeMessage(
                            "RESTORE_RECOVERY_REQUIRED",
                            "Durable tx control fence active for credential write: " + st.reasonCode);
                }
                boundOwner = st.headRecord.ownerId != null ? st.headRecord.ownerId : "native";
                boundActiveGen = st.headRecord.activeGenerationId != null ? st.headRecord.activeGenerationId : "";
                boundEpoch = st.headRecord.epoch;
            }
        } catch (KanataDurableTxControl.TxControlException e) {
            preliminary.release();
            throw e;
        } catch (Exception e) {
            preliminary.release();
            throw new KanataDurableTxControl.TxControlException("TX_CONTROL_BLOCKED", "Credential fence check failed", e);
        }

        // Step 3: Atomically swap in the bound metadata record under the same leaseId.
        STATE_LOCK.lock();
        try {
            if (preliminary.isReleased() || !ACTIVE_LEASES.containsKey(preliminary.leaseId)) {
                throw KanataDurableTxControl.TxControlException.withExactCodeMessage(
                        "WRITER_ADMISSION_CLOSED", "Credential lease was invalidated during bind");
            }
            WriterLease bound = new WriterLease(
                    preliminary.leaseId,
                    preliminary.scope,
                    boundOwner,
                    boundActiveGen,
                    boundEpoch,
                    preliminary.barrierEpoch,
                    preliminary.ttlMs);
            ACTIVE_LEASES.put(bound.leaseId, bound);
            return bound;
        } finally {
            STATE_LOCK.unlock();
        }
    }

    /** Idempotent lease release by leaseId (used by Capacitor bridge calls). */
    public static boolean releaseLeaseById(String leaseId) {
        if (leaseId == null || leaseId.isEmpty()) return false;
        WriterLease lease;
        STATE_LOCK.lock();
        try {
            lease = ACTIVE_LEASES.get(leaseId);
        } finally {
            STATE_LOCK.unlock();
        }
        if (lease == null) return false;
        lease.release();
        return true;
    }

    /**
     * Execute an ordinary persistent write with BOTH:
     * 1) Process-wide Native WriterLease admission/drain tracking
     * 2) Atomic KanataDurableTxControl.executeOrdinaryWriteUnderFence (same control.lock holds check + write)
     */
    public static <T> T executeFencedOrdinaryWrite(
            Context context,
            File controlRoot,
            String scope,
            boolean blockOnLegacyPending,
            KanataDurableTxControl.LockedWork<T> work) throws Exception {
        File root = controlRoot != null ? controlRoot : KanataDurableTxControl.effectiveControlRoot(context);
        WriterLease lease = tryAcquireLease(context, root, scope);
        if (lease == null) {
            throw KanataDurableTxControl.TxControlException.withExactCodeMessage(
                    "RESTORE_RECOVERY_REQUIRED",
                    "Native writer admission blocked (" + getAdmissionState() + ") for " + scope);
        }
        try {
            return executeWithExistingLeaseUnderFence(lease, context, root, scope, blockOnLegacyPending, work);
        } finally {
            lease.release();
        }
    }

    private static void assertActiveLease(WriterLease lease, String scope) throws KanataDurableTxControl.TxControlException {
        STATE_LOCK.lock();
        try {
            if (lease == null || lease.isReleased() || ACTIVE_LEASES.get(lease.leaseId) != lease) {
                throw KanataDurableTxControl.TxControlException.withExactCodeMessage(
                        "WRITER_ADMISSION_CLOSED",
                        "Missing or released WriterLease for " + scope);
            }
        } finally {
            STATE_LOCK.unlock();
        }
    }

    /**
     * Execute an atomic fenced write on behalf of a caller that ALREADY holds an active WriterLease
     * (e.g. an already-accepted TodoReminderReceiver.onReceive or TodoWidgetProvider.refresh batch).
     * Package-private and requires the live WriterLease token to prevent external bypass.
     */
    static <T> T executeWithExistingLeaseUnderFence(
            WriterLease lease,
            Context context,
            File controlRoot,
            String scope,
            boolean blockOnLegacyPending,
            KanataDurableTxControl.LockedWork<T> work) throws Exception {
        assertActiveLease(lease, scope);
        File root = controlRoot != null ? controlRoot : KanataDurableTxControl.effectiveControlRoot(context);
        if (BuildConfig.KANATA_M2_SYNTHETIC) {
            WriterTestHook hook = TEST_HOOK;
            if (hook != null) {
                hook.onWriterHoldingLease(scope);
            }
        }
        return KanataDurableTxControl.executeOrdinaryWriteUnderFence(context, root, blockOnLegacyPending, work);
    }

    /** Commit a SharedPreferences.Editor checking synthetic failure hook and boolean return value. */
    public static void commitEditorChecked(
            SharedPreferences.Editor editor,
            String prefsName,
            String scope) throws KanataDurableTxControl.TxControlException {
        if (BuildConfig.KANATA_M2_SYNTHETIC) {
            WriterTestHook hook = TEST_HOOK;
            if (hook != null && hook.shouldFailSharedPreferencesCommit(prefsName, scope)) {
                throw new KanataDurableTxControl.TxControlException(
                        "SHARED_PREFERENCES_COMMIT_FAILED",
                        "Injected SharedPreferences.commit() failure for " + prefsName + " (" + scope + ")");
            }
        }
        if (!editor.commit()) {
            throw new KanataDurableTxControl.TxControlException(
                    "SHARED_PREFERENCES_COMMIT_FAILED",
                    "SharedPreferences.commit() returned false for " + prefsName + " (" + scope + ")");
        }
    }

    /**
     * Atomically verify Native fence under control.lock AND persist SharedPreferences with commit() check.
     */
    public static void commitSharedPreferencesUnderFence(
            Context context,
            File controlRoot,
            String scope,
            String prefsName,
            boolean blockOnLegacyPending,
            SharedPrefsEdit edit) throws Exception {
        executeFencedOrdinaryWrite(context, controlRoot, scope, blockOnLegacyPending, () -> {
            SharedPreferences prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE);
            SharedPreferences.Editor editor = prefs.edit();
            edit.apply(editor);
            commitEditorChecked(editor, prefsName, scope);
            return null;
        });
    }

    /**
     * Execute an exclusive control-plane transaction write (e.g. M6-04 dual-slot rotation / recovery)
     * while ordinary writer admission is CLOSED.
     *
     * Security guarantee:
     * - Uninitialized ordinary APKs (controlRoot absent) delegate cleanly to executeFencedOrdinaryWrite.
     * - Initialized control roots require cryptographic verification under control.lock via
     *   KanataDurableTxControl.issueRecoveryCapability + executeRecoveryWriteWithCapability binding
     *   (txnId, ownerId, epoch) to the persisted HMAC-authenticated authoritative head.
     * - Any ordinary write without valid (txnId, ownerId, epoch), or any stale epoch / competing owner,
     *   is strictly rejected.
     */
    public static <T> T executeExclusiveTxWrite(
            Context context,
            File controlRoot,
            String txnId,
            String ownerId,
            long epoch,
            String scope,
            boolean blockOnLegacyPending,
            KanataDurableTxControl.LockedWork<T> work) throws Exception {
        File root = controlRoot != null ? controlRoot : KanataDurableTxControl.effectiveControlRoot(context);
        int rootMode = safeLstatMode(root);
        if (rootMode == 0) {
            return executeFencedOrdinaryWrite(context, root, scope, blockOnLegacyPending, work);
        }
        if (!OsConstants.S_ISDIR(rootMode)) {
            throw new KanataDurableTxControl.TxControlException("TX_CONTROL_CORRUPT", "Control root is not a directory");
        }
        if (txnId == null || txnId.isEmpty() || ownerId == null || ownerId.isEmpty() || epoch <= 0L) {
            throw KanataDurableTxControl.TxControlException.withExactCodeMessage(
                    "RECOVERY_CAPABILITY_BINDING_FAILED",
                    "Missing exclusive transaction binding (txnId/ownerId/epoch) for " + scope);
        }
        KanataDurableTxControl.KeyBackend kb = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        try {
            KanataDurableTxControl.RecoveryCapability cap = KanataDurableTxControl.issueRecoveryCapability(
                    context,
                    root,
                    txnId,
                    "exclusive-tx-writer",
                    "EXCLUSIVE_TX_WRITE",
                    "",
                    ownerId,
                    epoch,
                    30_000L,
                    kb);
            return KanataDurableTxControl.executeRecoveryWriteWithCapability(
                    context,
                    root,
                    cap,
                    "exclusive-tx-writer",
                    "EXCLUSIVE_TX_WRITE",
                    kb,
                    work);
        } catch (KanataDurableTxControl.TxControlException e) {
            // Post-FINALIZED cleanup phase: head is already FINALIZED and matches this exact (txnId, ownerId, epoch).
            if ("RECOVERY_CAPABILITY_NO_ACTIVE_TX".equals(e.code)) {
                KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.probe(
                        context, root, kb, KanataDurableTxControl.FaultInjector.NONE);
                if (st.initialized && !st.blocked && st.headRecord != null
                        && KanataDurableTxControl.STATE_FINALIZED.equals(st.headRecord.state)
                        && txnId.equals(st.headRecord.txnId)
                        && ownerId.equals(st.headRecord.ownerId)
                        && st.headRecord.epoch == epoch) {
                    return executeFencedOrdinaryWrite(context, root, scope, blockOnLegacyPending, work);
                }
            }
            throw e;
        }
    }

    /**
     * Commit SharedPreferences inside an authorized exclusive transaction (rotation/recovery) while
     * ordinary writer admission is CLOSED.
     */
    public static void commitSharedPreferencesForExclusiveTx(
            Context context,
            File controlRoot,
            String txnId,
            String ownerId,
            long epoch,
            String scope,
            String prefsName,
            boolean blockOnLegacyPending,
            SharedPrefsEdit edit) throws Exception {
        executeExclusiveTxWrite(context, controlRoot, txnId, ownerId, epoch, scope, blockOnLegacyPending, () -> {
            SharedPreferences prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE);
            SharedPreferences.Editor editor = prefs.edit();
            edit.apply(editor);
            commitEditorChecked(editor, prefsName, scope);
            return null;
        });
    }

    /**
     * Acquire a tracked Native WriterLease for SecureCredentials during an authorized exclusive
     * transaction (e.g. biometric binding refresh during M6-04 rotation) while ordinary writers
     * remain strictly blocked.
     */
    public static WriterLease acquireExclusiveCredentialLease(
            Context context,
            File controlRoot,
            String txnId,
            String ownerId,
            long epoch,
            String scope) throws KanataDurableTxControl.TxControlException {
        File root = controlRoot != null ? controlRoot : KanataDurableTxControl.effectiveControlRoot(context);
        int rootMode;
        try {
            rootMode = safeLstatMode(root);
        } catch (Exception e) {
            throw new KanataDurableTxControl.TxControlException("TX_CONTROL_BLOCKED", "Unable to inspect control root", e);
        }
        if (rootMode == 0) {
            return acquireCredentialLease(context, root, scope);
        }
        if (!OsConstants.S_ISDIR(rootMode)) {
            throw new KanataDurableTxControl.TxControlException("TX_CONTROL_CORRUPT", "Control root is not a directory");
        }
        if (txnId == null || txnId.isEmpty() || ownerId == null || ownerId.isEmpty() || epoch <= 0L) {
            throw KanataDurableTxControl.TxControlException.withExactCodeMessage(
                    "RECOVERY_CAPABILITY_BINDING_FAILED",
                    "Missing exclusive transaction binding for credential lease");
        }
        KanataDurableTxControl.KeyBackend kb = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        String boundActiveGen = "";
        try {
            KanataDurableTxControl.RecoveryCapability cap = KanataDurableTxControl.issueRecoveryCapability(
                    context, root, txnId, "exclusive-tx-writer", "EXCLUSIVE_TX_WRITE", "",
                    ownerId, epoch, DEFAULT_CREDENTIAL_LEASE_TTL_MS, kb);
            KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.probe(
                    context, root, kb, KanataDurableTxControl.FaultInjector.NONE);
            if (st.headRecord != null && st.headRecord.activeGenerationId != null) {
                boundActiveGen = st.headRecord.activeGenerationId;
            }
            // Verify cap is still valid before binding.
            if (cap == null || cap.macHex == null || cap.macHex.isEmpty()) {
                throw new KanataDurableTxControl.TxControlException("RECOVERY_CAPABILITY_REQUIRED", "Invalid capability");
            }
        } catch (KanataDurableTxControl.TxControlException e) {
            if ("RECOVERY_CAPABILITY_NO_ACTIVE_TX".equals(e.code)) {
                KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.probe(
                        context, root, kb, KanataDurableTxControl.FaultInjector.NONE);
                if (st.initialized && !st.blocked && st.headRecord != null
                        && KanataDurableTxControl.STATE_FINALIZED.equals(st.headRecord.state)
                        && txnId.equals(st.headRecord.txnId)
                        && ownerId.equals(st.headRecord.ownerId)
                        && st.headRecord.epoch == epoch) {
                    return acquireCredentialLease(context, root, scope);
                }
            }
            throw e;
        }
        STATE_LOCK.lock();
        try {
            String leaseId = "nwx-" + UUID.randomUUID();
            WriterLease lease = new WriterLease(
                    leaseId,
                    scope != null ? scope : "exclusive_credential",
                    ownerId,
                    boundActiveGen,
                    epoch,
                    barrierEpoch,
                    DEFAULT_CREDENTIAL_LEASE_TTL_MS);
            ACTIVE_LEASES.put(leaseId, lease);
            return lease;
        } finally {
            STATE_LOCK.unlock();
        }
    }

    /**
     * Same as commitSharedPreferencesUnderFence, for callers already holding an active WriterLease.
     * Package-private and validates the caller's live WriterLease before entering control.lock.
     */
    static void commitSharedPreferencesWithExistingLease(
            WriterLease lease,
            Context context,
            File controlRoot,
            String scope,
            String prefsName,
            boolean blockOnLegacyPending,
            SharedPrefsEdit edit) throws Exception {
        executeWithExistingLeaseUnderFence(lease, context, controlRoot, scope, blockOnLegacyPending, () -> {
            SharedPreferences prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE);
            SharedPreferences.Editor editor = prefs.edit();
            edit.apply(editor);
            commitEditorChecked(editor, prefsName, scope);
            return null;
        });
    }

    /**
     * Atomically transition admission to CLOSING (idempotent on CLOSING/CLOSED) so no new
     * ordinary Native writers can start. Always bumps barrierEpoch to invalidate any concurrent
     * reopen* probe observing a prior epoch. Notifies closing listeners OUTSIDE STATE_LOCK.
     */
    public static void closeAdmission() {
        boolean notifyListeners = false;
        STATE_LOCK.lock();
        try {
            barrierEpoch++;
            if (state == AdmissionState.CLOSED || state == AdmissionState.CLOSING) {
                return;
            }
            state = AdmissionState.CLOSING;
            notifyListeners = true;
        } finally {
            STATE_LOCK.unlock();
        }
        if (notifyListeners) {
            List<Runnable> snapshot = new ArrayList<>(ON_CLOSING_LISTENERS);
            for (Runnable listener : snapshot) {
                try { listener.run(); } catch (Throwable ignored) {}
            }
        }
    }

    public static void markClosed() {
        boolean notifyListeners = false;
        STATE_LOCK.lock();
        try {
            barrierEpoch++;
            if (state != AdmissionState.CLOSED) {
                state = AdmissionState.CLOSED;
                notifyListeners = true;
            }
        } finally {
            STATE_LOCK.unlock();
        }
        if (notifyListeners) {
            List<Runnable> snapshot = new ArrayList<>(ON_CLOSING_LISTENERS);
            for (Runnable listener : snapshot) {
                try { listener.run(); } catch (Throwable ignored) {}
            }
        }
    }

    private static long pruneExpiredLeasesAndComputeNextExpiryNanosLocked() {
        long now = SystemClock.elapsedRealtime();
        long minRemainingMs = Long.MAX_VALUE;
        java.util.Iterator<Map.Entry<String, WriterLease>> it = ACTIVE_LEASES.entrySet().iterator();
        while (it.hasNext()) {
            WriterLease lease = it.next().getValue();
            if (lease.ttlMs > 0L) {
                long elapsed = Math.max(0L, now - lease.acquiredAtElapsedMs);
                if (elapsed >= lease.ttlMs) {
                    lease.released.set(true);
                    it.remove();
                } else {
                    long rem = lease.ttlMs - elapsed;
                    if (rem < minRemainingMs) minRemainingMs = rem;
                }
            }
        }
        return minRemainingMs == Long.MAX_VALUE
                ? Long.MAX_VALUE
                : TimeUnit.MILLISECONDS.toNanos(Math.max(1L, minRemainingMs));
    }

    public static void awaitInFlightWritersDrained() throws KanataDurableTxControl.TxControlException {
        long override = BuildConfig.KANATA_M2_SYNTHETIC ? TEST_DRAIN_TIMEOUT_OVERRIDE_MS : -1L;
        awaitInFlightWritersDrained(override > 0L ? override : DEFAULT_DRAIN_TIMEOUT_MS);
    }

    /**
     * Deterministically wait on Condition until all active WriterLeases are released (ZERO Thread.sleep).
     * Automatically prunes TTL-expired credential leases (ttlMs > 0) while preserving deterministic
     * timeout behavior for ordinary leases (ttlMs == 0).
     * Transitions CLOSING -> CLOSED on success.
     * On timeout: transitions to CLOSED (Fail-Closed!) and throws WRITER_DRAIN_TIMEOUT.
     */
    public static void awaitInFlightWritersDrained(long timeoutMs) throws KanataDurableTxControl.TxControlException {
        long nanosRemaining = TimeUnit.MILLISECONDS.toNanos(Math.max(1L, timeoutMs));
        STATE_LOCK.lock();
        try {
            if (state == AdmissionState.OPEN || state == AdmissionState.UNINITIALIZED) {
                state = AdmissionState.CLOSING;
                barrierEpoch++;
            }
            while (!ACTIVE_LEASES.isEmpty()) {
                long nextExpiryNanos = pruneExpiredLeasesAndComputeNextExpiryNanosLocked();
                if (ACTIVE_LEASES.isEmpty()) {
                    break;
                }
                if (nanosRemaining <= 0L) {
                    // Fail-Closed: remain CLOSED on drain timeout, NEVER reopen.
                    state = AdmissionState.CLOSED;
                    barrierEpoch++;
                    throw new KanataDurableTxControl.TxControlException(
                            "WRITER_DRAIN_TIMEOUT",
                            "Timed out waiting for " + ACTIVE_LEASES.size() + " in-flight native writer(s) to drain");
                }
                try {
                    long waitSlice = Math.min(nanosRemaining, nextExpiryNanos);
                    long leftInSlice = DRAINED_CONDITION.awaitNanos(waitSlice);
                    long waited = waitSlice - Math.max(0L, leftInSlice);
                    nanosRemaining -= waited;
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    state = AdmissionState.CLOSED;
                    barrierEpoch++;
                    throw new KanataDurableTxControl.TxControlException(
                            "WRITER_DRAIN_INTERRUPTED",
                            "Interrupted while draining in-flight native writers", ie);
                }
            }
            state = AdmissionState.CLOSED;
        } finally {
            STATE_LOCK.unlock();
        }
    }

    /**
     * Reopen ordinary Native writer admission ONLY after verifying authoritative FINALIZED + active route on disk.
     * Disk probe runs OUTSIDE STATE_LOCK to prevent circular locking.
     */
    public static boolean reopenAfterVerifiedFinalized(
            Context context,
            File controlRoot,
            String expectedActiveGenerationId,
            KanataDurableTxControl.KeyBackend keyBackend) {
        if (getAdmissionState() == AdmissionState.UNINITIALIZED) {
            File root = controlRoot != null ? controlRoot : KanataDurableTxControl.effectiveControlRoot(context);
            initializeFromAuthoritativeState(context, root, keyBackend);
        }
        long observedEpoch;
        STATE_LOCK.lock();
        try {
            if (state == AdmissionState.OPEN) return true;
            if (state != AdmissionState.CLOSED || !ACTIVE_LEASES.isEmpty()) return false;
            observedEpoch = barrierEpoch;
        } finally {
            STATE_LOCK.unlock();
        }

        AdmissionState verified = evaluateAuthoritativeState(
                context, controlRoot, keyBackend, expectedActiveGenerationId);
        if (verified != AdmissionState.OPEN) {
            return false;
        }

        STATE_LOCK.lock();
        try {
            if (state != AdmissionState.CLOSED || barrierEpoch != observedEpoch || !ACTIVE_LEASES.isEmpty()) {
                return false;
            }
            state = AdmissionState.OPEN;
            barrierEpoch++;
            return true;
        } finally {
            STATE_LOCK.unlock();
        }
    }

    /**
     * Pre-GATE read-only CAS rejection safe reopen: verifies head is STILL unchanged READY at
     * (expectedSeq, expectedDigest) before reopening.
     */
    public static boolean reopenIfVerifiedUnchangedReady(
            Context context,
            File controlRoot,
            long expectedSeq,
            String expectedDigest,
            KanataDurableTxControl.KeyBackend keyBackend) {
        long observedEpoch;
        STATE_LOCK.lock();
        try {
            if (state == AdmissionState.OPEN) return true;
            if (state != AdmissionState.CLOSED || !ACTIVE_LEASES.isEmpty()) return false;
            observedEpoch = barrierEpoch;
        } finally {
            STATE_LOCK.unlock();
        }

        try {
            File root = controlRoot != null ? controlRoot : KanataDurableTxControl.effectiveControlRoot(context);
            KanataDurableTxControl.KeyBackend kb = keyBackend != null
                    ? keyBackend : KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
            KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.probe(
                    context, root, kb, KanataDurableTxControl.FaultInjector.NONE);
            if (!st.initialized || st.blocked || !"READY".equals(st.recoveryAction) || st.headRecord == null) {
                return false;
            }
            if (!KanataDurableTxControl.STATE_FINALIZED.equals(st.headRecord.state)) {
                return false;
            }
            if (st.headRecord.sequence != expectedSeq) {
                return false;
            }
            if (expectedDigest == null || !expectedDigest.equals(st.headRecord.recordDigest)) {
                return false;
            }
        } catch (Throwable t) {
            return false;
        }

        STATE_LOCK.lock();
        try {
            if (state != AdmissionState.CLOSED || barrierEpoch != observedEpoch || !ACTIVE_LEASES.isEmpty()) {
                return false;
            }
            state = AdmissionState.OPEN;
            barrierEpoch++;
            return true;
        } finally {
            STATE_LOCK.unlock();
        }
    }
}
