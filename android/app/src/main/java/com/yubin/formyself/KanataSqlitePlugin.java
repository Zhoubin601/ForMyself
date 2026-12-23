package com.yubin.formyself;

import android.content.Context;
import android.database.Cursor;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import android.util.AtomicFile;
import android.util.Log;
import android.util.Xml;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import org.json.JSONArray;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

import net.zetetic.database.sqlcipher.SQLiteDatabase;
import net.zetetic.database.sqlcipher.SQLiteStatement;
import net.zetetic.database.Logger;
import net.zetetic.database.LogTarget;

@CapacitorPlugin(name = "KanataSqlite")
public final class KanataSqlitePlugin extends Plugin {
    private static final long MAX_SAFE_INTEGER = 9007199254740991L;
    private static final long DEFAULT_DRAIN_TIMEOUT_MS = 15_000L;
    private static final java.util.Set<KanataSqlitePlugin> ACTIVE_INSTANCES =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());

    public enum AdmissionState {
        UNINITIALIZED,
        OPEN,
        CLOSING,
        CLOSED
    }

    /**
     * Deterministic test hook for isolated synthetic QA verification ONLY.
     * Strictly gated by BuildConfig.KANATA_M2_SYNTHETIC; never invoked in Release builds.
     */
    public interface OperationTestHook {
        default void onOperationRunning(String operationName) {}
        default void onCloseStorage() throws Exception {}
    }

    /**
     * Process-wide linearizable Native SQLite Admission Barrier.
     *
     * Lock ordering invariant:
     *   stateLock is strictly a LEAF lock. Never acquire KanataDurableTxControl control.lock,
     *   perform disk/Keystore I/O, invoke external callbacks, or wait on SQLite worker executors
     *   while holding stateLock. Condition.awaitNanos atomically releases stateLock while waiting
     *   so active operations can always release their leases without circular wait.
     */
    public static final class AdmissionManager {
        private final ReentrantLock stateLock = new ReentrantLock();
        private final Condition drainedCondition = stateLock.newCondition();

        private AdmissionState state = AdmissionState.UNINITIALIZED;
        private long barrierEpoch = 0L;
        private long operationSerial;
        private final Map<String, OperationLease> activeOperations = new LinkedHashMap<>();
        private final Map<String, ConnectionLease> activeConnections = new LinkedHashMap<>();
        private final Map<String, TransactionLease> activeTransactions = new LinkedHashMap<>();

        public final class OperationLease {
            public final String leaseId;
            public final String operationName;
            public final long acquiredBarrierEpoch;
            private final AtomicBoolean released = new AtomicBoolean(false);

            private final long serial;

            private OperationLease(String leaseId, String operationName, long acquiredBarrierEpoch, long serial) {
                this.serial = serial;
                this.leaseId = leaseId;
                this.operationName = operationName;
                this.acquiredBarrierEpoch = acquiredBarrierEpoch;
            }

            public boolean isReleased() {
                return released.get();
            }

            public void release() {
                if (!released.compareAndSet(false, true)) return;
                stateLock.lock();
                try {
                    activeOperations.remove(leaseId);
                    if (activeOperations.isEmpty()) {
                        drainedCondition.signalAll();
                    }
                } finally {
                    stateLock.unlock();
                }
            }
        }

        public final class ConnectionLease {
            public final String leaseId;
            public final long acquiredBarrierEpoch;
            private final AtomicBoolean released = new AtomicBoolean(false);

            private ConnectionLease(String leaseId, long acquiredBarrierEpoch) {
                this.leaseId = leaseId;
                this.acquiredBarrierEpoch = acquiredBarrierEpoch;
            }

            public boolean isReleased() {
                return released.get();
            }

            public void release() {
                if (!released.compareAndSet(false, true)) return;
                stateLock.lock();
                try {
                    activeConnections.remove(leaseId);
                } finally {
                    stateLock.unlock();
                }
            }
        }

        public final class TransactionLease {
            public final String transactionId;
            public final long acquiredBarrierEpoch;
            private final AtomicBoolean released = new AtomicBoolean(false);

            private TransactionLease(String transactionId, long acquiredBarrierEpoch) {
                this.transactionId = transactionId;
                this.acquiredBarrierEpoch = acquiredBarrierEpoch;
            }

            public boolean isReleased() {
                return released.get();
            }

            public void release() {
                if (!released.compareAndSet(false, true)) return;
                stateLock.lock();
                try {
                    activeTransactions.remove(transactionId);
                } finally {
                    stateLock.unlock();
                }
            }
        }

        public AdmissionState getState() {
            stateLock.lock();
            try { return state; }
            finally { stateLock.unlock(); }
        }

        public boolean isOpen() {
            return getState() == AdmissionState.OPEN;
        }

        public long getBarrierEpoch() {
            stateLock.lock();
            try { return barrierEpoch; }
            finally { stateLock.unlock(); }
        }

        boolean isClosedAndDrainedAt(long expectedEpoch) {
            stateLock.lock();
            try {
                return state == AdmissionState.CLOSED && barrierEpoch == expectedEpoch
                        && activeOperations.isEmpty() && activeConnections.isEmpty()
                        && activeTransactions.isEmpty();
            } finally {
                stateLock.unlock();
            }
        }

        public int getActiveOperationCount() {
            stateLock.lock();
            try { return activeOperations.size(); }
            finally { stateLock.unlock(); }
        }

        public int getActiveConnectionCount() {
            stateLock.lock();
            try { return activeConnections.size(); }
            finally { stateLock.unlock(); }
        }

        public int getActiveTransactionCount() {
            stateLock.lock();
            try { return activeTransactions.size(); }
            finally { stateLock.unlock(); }
        }

        /**
         * Cold-start initialization from authoritative durable control state.
         * Never defaults to OPEN without verifying disk state (I-07).
         * Performs disk/control.lock probe OUTSIDE stateLock to prevent circular locking.
         */
        public AdmissionState initializeFromAuthoritativeState(
                Context context,
                File controlRoot,
                KanataDurableTxControl.KeyBackend keyBackend) {
            long observedEpoch;
            stateLock.lock();
            try {
                if (state != AdmissionState.UNINITIALIZED) {
                    return state;
                }
                observedEpoch = barrierEpoch;
            } finally {
                stateLock.unlock();
            }

            AdmissionState targetState = evaluateAuthoritativeAdmissionState(context, controlRoot, keyBackend, null);

            stateLock.lock();
            try {
                // Respect any concurrent closeAdmission() or state transition that occurred during probe.
                if (state != AdmissionState.UNINITIALIZED || barrierEpoch != observedEpoch) {
                    return state;
                }
                state = targetState;
                barrierEpoch++;
                return state;
            } finally {
                stateLock.unlock();
            }
        }

        /**
         * Atomically acquire an OperationLease if and only if Admission is OPEN.
         * If currently UNINITIALIZED, initializes from authoritative disk state first.
         */
        public OperationLease tryAcquireOperationLease(Context context, String operationName) {
            if (!BuildConfig.KANATA_M2_SYNTHETIC && !isP7IdentityAllowedForContext(context)) {
                return null;
            }
            AdmissionState current = getState();
            if (current == AdmissionState.UNINITIALIZED) {
                File ctrlRoot = context != null ? KanataDurableTxControl.effectiveControlRoot(context) : null;
                initializeFromAuthoritativeState(context, ctrlRoot, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
            }
            stateLock.lock();
            try {
                if (state != AdmissionState.OPEN) {
                    return null;
                }
                return addOperationLocked(operationName);
            } finally {
                stateLock.unlock();
            }
        }

        /**
         * Verify Admission is still OPEN at the exact same barrier epoch before establishing
         * new connections, issuing challenges, or starting new transactions (I-03).
         */
        public boolean isStillOpenForEpoch(long acquiredBarrierEpoch) {
            stateLock.lock();
            try {
                return state == AdmissionState.OPEN && barrierEpoch == acquiredBarrierEpoch;
            } finally {
                stateLock.unlock();
            }
        }

        public ConnectionLease tryRegisterConnectionLease(long acquiredBarrierEpoch) {
            stateLock.lock();
            try {
                if (state != AdmissionState.OPEN || barrierEpoch != acquiredBarrierEpoch) {
                    return null;
                }
                String leaseId = "conn-" + UUID.randomUUID();
                ConnectionLease lease = new ConnectionLease(leaseId, acquiredBarrierEpoch);
                activeConnections.put(leaseId, lease);
                return lease;
            } finally {
                stateLock.unlock();
            }
        }

        private OperationLease addOperationLocked(String name) {
            String id = "op-" + UUID.randomUUID();
            OperationLease lease = new OperationLease(id, name, barrierEpoch, ++operationSerial);
            activeOperations.put(id, lease);
            return lease;
        }

        OperationLease tryBorrowCapacityObservation() {
            stateLock.lock();
            try {
                if (state != AdmissionState.OPEN || !activeOperations.isEmpty()
                        || activeConnections.size() != 1 || !activeTransactions.isEmpty()) return null;
                return addOperationLocked("p7-capacity-advisory");
            } finally {
                stateLock.unlock();
            }
        }

        boolean retainsCapacityObservation(OperationLease op, ConnectionLease conn) {
            stateLock.lock();
            try {
                return state == AdmissionState.OPEN && op != null && conn != null
                        && !op.isReleased() && !conn.isReleased()
                        && op.acquiredBarrierEpoch == barrierEpoch && conn.acquiredBarrierEpoch == barrierEpoch
                        && op.serial == operationSerial && "p7-capacity-advisory".equals(op.operationName)
                        && activeOperations.size() == 1 && activeConnections.size() == 1 && activeTransactions.isEmpty()
                        && activeOperations.get(op.leaseId) == op && activeConnections.get(conn.leaseId) == conn;
            } finally {
                stateLock.unlock();
            }
        }

        public TransactionLease tryRegisterTransactionLease(String transactionId, long acquiredBarrierEpoch) {
            stateLock.lock();
            try {
                if (state != AdmissionState.OPEN || barrierEpoch != acquiredBarrierEpoch) {
                    return null;
                }
                TransactionLease lease = new TransactionLease(transactionId, acquiredBarrierEpoch);
                activeTransactions.put(transactionId, lease);
                return lease;
            } finally {
                stateLock.unlock();
            }
        }

        /**
         * Atomically close new ordinary SQLite admission (I-01).
         * Idempotent: repeated calls from CLOSING or CLOSED never corrupt state or regress CLOSED -> CLOSING.
         */
        public void closeAdmission() {
            stateLock.lock();
            try {
                if (state == AdmissionState.CLOSED) {
                    return;
                }
                if (state != AdmissionState.CLOSING) {
                    state = AdmissionState.CLOSING;
                    barrierEpoch++;
                }
            } finally {
                stateLock.unlock();
            }
        }

        /**
         * Wait deterministically using Condition (never Thread.sleep) until all in-flight
         * operations accepted prior to closeAdmission() have finished and released their leases.
         */
        public void awaitInFlightOperationsDrained(long timeoutMs) throws Exception {
            long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(1L, timeoutMs));
            stateLock.lock();
            try {
                if (state == AdmissionState.OPEN || state == AdmissionState.UNINITIALIZED) {
                    closeAdmission();
                }
                while (!activeOperations.isEmpty()) {
                    long remainingNanos = deadlineNanos - System.nanoTime();
                    if (remainingNanos <= 0L) {
                        throw new IllegalStateException("KANATA_SQLITE_ADMISSION_DRAIN_TIMEOUT");
                    }
                    drainedCondition.awaitNanos(remainingNanos);
                }
            } finally {
                stateLock.unlock();
            }
        }

        /**
         * Complete transition CLOSING -> CLOSED after all in-flight operations, connections,
         * and transactions have been deterministically drained and closed.
         */
        void markClosedAfterDrain(boolean forceClosedOnFailure) {
            stateLock.lock();
            try {
                if (state == AdmissionState.CLOSED) return;
                if (forceClosedOnFailure) {
                    state = AdmissionState.CLOSED;
                    barrierEpoch++;
                    return;
                }
                if (state != AdmissionState.CLOSING) {
                    throw new IllegalStateException("KANATA_SQLITE_ADMISSION_STATE_INVALID:" + state);
                }
                if (!activeOperations.isEmpty() || !activeConnections.isEmpty() || !activeTransactions.isEmpty()) {
                    throw new IllegalStateException("KANATA_SQLITE_ADMISSION_LEASES_REMAINING:"
                            + "ops=" + activeOperations.size()
                            + ",conns=" + activeConnections.size()
                            + ",txs=" + activeTransactions.size());
                }
                state = AdmissionState.CLOSED;
            } finally {
                stateLock.unlock();
            }
        }

        /**
         * Reopen ordinary SQLite admission ONLY after proving durable control state is FINALIZED (READY)
         * and the active generation route is verified on disk (I-05).
         */
        public void reopenAfterVerifiedFinalized(
                Context context,
                File controlRoot,
                String expectedActiveGenerationId,
                KanataDurableTxControl.KeyBackend keyBackend) throws Exception {
            long observedEpoch;
            stateLock.lock();
            try {
                if (state == AdmissionState.CLOSING) {
                    throw new IllegalStateException("KANATA_SQLITE_ADMISSION_CLOSING");
                }
                observedEpoch = barrierEpoch;
            } finally {
                stateLock.unlock();
            }

            AdmissionState verified = evaluateAuthoritativeAdmissionState(
                    context, controlRoot, keyBackend, expectedActiveGenerationId);
            if (verified != AdmissionState.OPEN) {
                stateLock.lock();
                try {
                    if (state != AdmissionState.CLOSING) {
                        state = AdmissionState.CLOSED;
                    }
                } finally {
                    stateLock.unlock();
                }
                throw new IllegalStateException("KANATA_SQLITE_ADMISSION_REOPEN_REFUSED");
            }

            stateLock.lock();
            try {
                // If a new closeAdmission() raced while probing, stay fail-closed!
                if (barrierEpoch != observedEpoch || state == AdmissionState.CLOSING) {
                    throw new IllegalStateException("KANATA_SQLITE_ADMISSION_EPOCH_CHANGED");
                }
                state = AdmissionState.OPEN;
                barrierEpoch++;
            } finally {
                stateLock.unlock();
            }
        }

        /**
         * Fail-closed safe recovery check when a restore attempt fails BEFORE GATE persistence (I-06).
         * Reopens ONLY if caller proves no I/O persistence ambiguity occurred AND disk state is
         * still verified READY at the exact pre-gate (expectedSeq, expectedDigest) with intact routing.
         * Otherwise strictly remains CLOSED.
         */
        public boolean reopenIfVerifiedUnchangedReady(
                Context context,
                File controlRoot,
                long expectedSeq,
                String expectedDigest,
                KanataDurableTxControl.KeyBackend keyBackend) {
            long observedEpoch;
            stateLock.lock();
            try {
                if (state != AdmissionState.CLOSED) {
                    return false;
                }
                observedEpoch = barrierEpoch;
            } finally {
                stateLock.unlock();
            }

            if (!BuildConfig.KANATA_M2_SYNTHETIC) {
                if (!isP7IdentityAllowedForContext(context) || controlRoot == null) {
                    return false;
                }
                try {
                    if (!isP7LegacyAndRecoveryInventoryClean(context)) {
                        return false;
                    }
                    KanataDurableTxControl.KeyBackend kb = keyBackend != null
                            ? keyBackend : KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
                    KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.probe(
                            context, controlRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
                    if (!evaluateP7AdmissionDecision(controlRoot, st, null).open) {
                        return false;
                    }
                    if (st.headRecord.sequence != expectedSeq) {
                        return false;
                    }
                    if (expectedDigest == null || !expectedDigest.equals(st.headRecord.recordDigest)) {
                        return false;
                    }
                } catch (Exception ignored) {
                    return false;
                }
            } else {
                try {
                    KanataDurableTxControl.KeyBackend kb = keyBackend != null
                            ? keyBackend : KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
                    KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.probe(
                            context, controlRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
                    if (st.blocked || !st.initialized || !"READY".equals(st.recoveryAction) || st.headRecord == null) {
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
                    if (!verifyActiveGenerationRouteOnDisk(controlRoot, st.headRecord.activeGenerationId)) {
                        return false;
                    }
                } catch (Exception ignored) {
                    return false;
                }
            }

            stateLock.lock();
            try {
                if (state != AdmissionState.CLOSED || barrierEpoch != observedEpoch) {
                    return false;
                }
                state = AdmissionState.OPEN;
                barrierEpoch++;
                return true;
            } finally {
                stateLock.unlock();
            }
        }

        void resetForSyntheticTest() {
            if (!BuildConfig.KANATA_M2_SYNTHETIC) return;
            stateLock.lock();
            try {
                state = AdmissionState.UNINITIALIZED;
                barrierEpoch++;
                activeOperations.clear();
                activeConnections.clear();
                activeTransactions.clear();
                drainedCondition.signalAll();
            } finally {
                stateLock.unlock();
            }
        }
    }

    private static final AdmissionManager ADMISSION = new AdmissionManager();
    private static volatile OperationTestHook TEST_OPERATION_HOOK = null;
    private static volatile long TEST_DRAIN_TIMEOUT_MS = DEFAULT_DRAIN_TIMEOUT_MS;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicLong epoch = new AtomicLong();
    // A self-initiated storage drain revokes the connection epoch but is not an Activity pause.
    private final AtomicLong p7HostLifecycle = new AtomicLong();
    private final AtomicBoolean p7MaintenanceDrainStarted = new AtomicBoolean();
    // Shadow proof only: not returned on the bridge, not an Auth identity and not a write permit.
    private final AtomicReference<KanataP7ConnectionOwnerPin> p7ConnectionOwner = new AtomicReference<>();
    // Worker-confined, allocated only by the unregistered, on-demand exchange.
    private volatile Thread p7VerifiedConnectionThread;
    private P7CredentialFrame p7CredentialFrame;
    // .p7qa diagnostic only; the pinned handle, refs and timer are worker-confined.
    private P7SyntheticSnapshot p7SyntheticSnapshot;
    private KanataP7CredentialBridgeAssembly p7CredentialAssembly;
    private volatile boolean foreground;
    private Challenge challenge;
    private StorageTarget activeTarget;
    private SQLiteDatabase database;
    private byte[] rawKey;
    private Owner owner;
    private AdmissionManager.ConnectionLease connectionLease;
    private String transaction;
    private AdmissionManager.TransactionLease transactionLease;
    private boolean transactionFailed;
    private boolean poisoned;
    private boolean creating;
    private boolean ready;
    private JSONObject catalog;

    private record Identity(long revision, long generation) {}
    private record StorageTarget(File rootDir, File db, AtomicFile env, String activeGenerationId, long headSequence, boolean authoritative) {}
    private record Challenge(Identity identity, long epoch, String token, long expires, JSONObject header, boolean create, StorageTarget target) {}
    private record Owner(Identity identity, long epoch, String lease) {}

    private static final class Refusal extends RuntimeException {
        final String code;
        Refusal(String code) { this.code = code; }
    }

    @FunctionalInterface private interface Work { JSObject run(long requestedEpoch, AdmissionManager.OperationLease opLease) throws Exception; }

    private static void require(boolean ok, String code) {
        if (!ok) throw new Refusal(code);
    }

    private static void deny(PluginCall call, String code) {
        String fixed = code.startsWith("KANATA_SCHEMA_") ? code : "KANATA_SQLITE_" + code;
        call.reject(fixed, fixed);
    }

    private static AdmissionState evaluateAuthoritativeAdmissionState(
            Context context,
            File controlRoot,
            KanataDurableTxControl.KeyBackend keyBackend,
            String expectedActiveGenerationId) {
        if (!BuildConfig.KANATA_M2_SYNTHETIC) {
            return evaluateP7AuthoritativeAdmissionState(
                    context, controlRoot, keyBackend, expectedActiveGenerationId);
        }
        try {
            KanataDurableTxControl.KeyBackend kb = keyBackend != null
                    ? keyBackend : KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
            KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.probe(
                    context, controlRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
            if (st.blocked) {
                return AdmissionState.CLOSED;
            }
            if (!st.initialized) {
                // Legacy uninitialized environment: allow ONLY when 5-path legacy inventory is completely clean.
                return ("UNINITIALIZED".equals(st.recoveryAction)
                        && st.legacyInventory != null
                        && st.legacyInventory.clean
                        && !st.legacyInventory.orphanOrConflict
                        && (expectedActiveGenerationId == null || expectedActiveGenerationId.isEmpty()))
                        ? AdmissionState.OPEN
                        : AdmissionState.CLOSED;
            }
            if (!"READY".equals(st.recoveryAction)
                    || st.headRecord == null
                    || !KanataDurableTxControl.STATE_FINALIZED.equals(st.headRecord.state)) {
                return AdmissionState.CLOSED;
            }
            String activeGenId = st.headRecord.activeGenerationId != null ? st.headRecord.activeGenerationId : "";
            if (expectedActiveGenerationId != null && !expectedActiveGenerationId.equals(activeGenId)) {
                return AdmissionState.CLOSED;
            }
            if (!verifyActiveGenerationRouteOnDisk(controlRoot, activeGenId)) {
                return AdmissionState.CLOSED;
            }
            return AdmissionState.OPEN;
        } catch (Exception failure) {
            return AdmissionState.CLOSED;
        }
    }

    private static KanataSqliteActivationPolicy.AdmissionDecision evaluateP7AdmissionDecision(
            File controlRoot,
            KanataDurableTxControl.AuthoritativeState st,
            String expectedActiveGenerationId) {
        boolean hasHeadRecord = st != null && st.headRecord != null;
        String headState = hasHeadRecord ? st.headRecord.state : null;
        String cleanupStatus = hasHeadRecord ? st.headRecord.cleanupStatus : null;
        boolean hasPendingCleanup = hasHeadRecord
                && st.headRecord.cleanupPendingParticipants != null
                && !st.headRecord.cleanupPendingParticipants.isEmpty();
        String activeGenId = (hasHeadRecord && st.headRecord.activeGenerationId != null)
                ? st.headRecord.activeGenerationId
                : "";
        String installPkg = (st != null && st.installation != null) ? st.installation.packageName : null;
        boolean legacyClean = st != null
                && st.legacyInventory != null
                && st.legacyInventory.clean
                && !st.legacyInventory.orphanOrConflict;
        boolean routeVerified = st != null
                && st.initialized
                && !st.blocked
                && "READY".equals(st.recoveryAction)
                && hasHeadRecord
                && KanataDurableTxControl.STATE_FINALIZED.equals(headState)
                && !activeGenId.trim().isEmpty()
                && verifyP7AuthoritativeGenerationRouteOnDisk(controlRoot, activeGenId);
        return KanataSqliteActivationPolicy.evaluateP7Admission(
                true,
                KanataSqliteActivationPolicy.P7_PACKAGE_NAME.equals(installPkg),
                st != null && st.initialized,
                st != null && st.blocked,
                st != null ? st.recoveryAction : null,
                hasHeadRecord,
                headState,
                cleanupStatus,
                hasPendingCleanup,
                activeGenId,
                expectedActiveGenerationId,
                routeVerified,
                legacyClean);
    }

    private static KanataSqliteActivationPolicy.AdmissionDecision observeP7AuthoritativeAdmission(
            Context context, File controlRoot, KanataDurableTxControl.KeyBackend keyBackend,
            String expectedActiveGenerationId) {
        if (!isP7IdentityAllowedForContext(context) || controlRoot == null) {
            return KanataSqliteActivationPolicy.AdmissionDecision.refuse("P7_IDENTITY_INVALID");
        }
        try {
            KanataDurableTxControl.KeyBackend kb = keyBackend != null
                    ? keyBackend : KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
            // Native ordinary preference commits use this same stable control lock. Do not
            // treat SharedPreferences' transient .bak during such a commit as an orphan.
            return KanataDurableTxControl.observeExistingUnderControlLock(context, controlRoot, kb, st -> {
                P7LegacyInventoryState inventory = observeP7LegacyAndRecoveryInventory(context);
                if (inventory != P7LegacyInventoryState.CLEAN) {
                    // Fixed enum only: no file paths, preference names, values, or exception text.
                    android.util.Log.i("KanataP7AuthorityProbe", "INVENTORY_" + inventory.name());
                    return KanataSqliteActivationPolicy.AdmissionDecision.refuse("LEGACY_OR_RECOVERY_PRESENT");
                }
                return evaluateP7AdmissionDecision(controlRoot, st, expectedActiveGenerationId);
            }, KanataSqliteActivationPolicy.AdmissionDecision.refuse("TX_CONTROL_UNINITIALIZED"));
        } catch (Exception failure) {
            return KanataSqliteActivationPolicy.AdmissionDecision.refuse("AUTHORITY_OBSERVATION_FAILED");
        }
    }

    private static AdmissionState evaluateP7AuthoritativeAdmissionState(
            Context context, File controlRoot, KanataDurableTxControl.KeyBackend keyBackend,
            String expectedActiveGenerationId) {
        return observeP7AuthoritativeAdmission(context, controlRoot, keyBackend, expectedActiveGenerationId).open
                ? AdmissionState.OPEN : AdmissionState.CLOSED;
    }

    static boolean isP7AuthoritativeBridgeReady(Context context) {
        if (!isP7IdentityAllowedForContext(context)) return false;
        try {
            AdmissionState current = ADMISSION.getState();
            if (current == AdmissionState.CLOSING || current == AdmissionState.CLOSED) {
                android.util.Log.i("KanataP7AuthorityProbe", "IN_MEMORY_FENCE");
                return false;
            }
            var decision = observeP7AuthoritativeAdmission(context, KanataDurableTxControl.effectiveControlRoot(context),
                    KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE, null);
            android.util.Log.i("KanataP7AuthorityProbe", decision.reasonCode);
            return decision.open;
        } catch (Throwable ignored) {
            android.util.Log.i("KanataP7AuthorityProbe", "AUTHORITY_OBSERVATION_FAILED");
            return false;
        }
    }

    private static boolean verifyActiveGenerationRouteOnDisk(File controlRoot, String activeGenId) {
        if (activeGenId == null || activeGenId.isEmpty()) {
            return true;
        }
        try {
            File genDir = KanataDurableTxControl.generationDir(controlRoot, activeGenId);
            int dirMode = mode(genDir);
            if (dirMode == 0 || !OsConstants.S_ISDIR(dirMode)) {
                return false;
            }
            int dbMode = mode(new File(genDir, "kanata.db"));
            int envMode = mode(new File(genDir, "envelope.json"));
            if (dbMode == 0 || !OsConstants.S_ISREG(dbMode)) {
                return false;
            }
            if (envMode == 0 || !OsConstants.S_ISREG(envMode)) {
                return false;
            }
            if (exists(new File(genDir, "envelope.json.bak")) || exists(new File(genDir, "envelope.json.new"))) {
                return false;
            }
            return true;
        } catch (Exception failure) {
            return false;
        }
    }

    private static boolean verifyP7AuthoritativeGenerationRouteOnDisk(File controlRoot, String activeGenId) {
        if (controlRoot == null || activeGenId == null || activeGenId.isEmpty() || !activeGenId.equals(activeGenId.trim())) {
            return false;
        }
        try {
            int rootMode = mode(controlRoot);
            if (rootMode == 0 || !OsConstants.S_ISDIR(rootMode)) {
                return false;
            }
            int gensMode = mode(new File(controlRoot, "generations"));
            if (gensMode == 0 || !OsConstants.S_ISDIR(gensMode)) {
                return false;
            }
            File genDir = KanataDurableTxControl.generationDir(controlRoot, activeGenId);
            int dirMode = mode(genDir);
            if (dirMode == 0 || !OsConstants.S_ISDIR(dirMode)) {
                return false;
            }
            StructStat dbStat = stat(new File(genDir, "kanata.db"));
            StructStat envStat = stat(new File(genDir, "envelope.json"));
            if (dbStat == null || !OsConstants.S_ISREG(dbStat.st_mode) || dbStat.st_size <= 0L) {
                return false;
            }
            if (envStat == null || !OsConstants.S_ISREG(envStat.st_mode) || envStat.st_size <= 0L) {
                return false;
            }
            if (exists(new File(genDir, "envelope.json.bak")) || exists(new File(genDir, "envelope.json.new"))) {
                return false;
            }
            for (String optionalRegularFile : new String[] {
                    "kanata.db-wal", "kanata.db-shm", "kanata.db-journal", "generation-manifest.json"
            }) {
                int optMode = mode(new File(genDir, optionalRegularFile));
                if (optMode != 0 && !OsConstants.S_ISREG(optMode)) {
                    return false;
                }
            }
            return true;
        } catch (Exception failure) {
            return false;
        }
    }

    public static AdmissionState initializeAdmissionFromAuthoritativeState(Context context) {
        File ctrlRoot = KanataDurableTxControl.effectiveControlRoot(context);
        return ADMISSION.initializeFromAuthoritativeState(
                context, ctrlRoot, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
    }

    public static AdmissionState initializeAdmissionFromAuthoritativeState(
            Context context,
            File controlRoot,
            KanataDurableTxControl.KeyBackend keyBackend) {
        return ADMISSION.initializeFromAuthoritativeState(context, controlRoot, keyBackend);
    }

    public static void closeAdmission() {
        ADMISSION.closeAdmission();
        if (BuildConfig.KANATA_P7_SYNTHETIC) {
            // Admission stateLock is no longer held; invalidate before waiting for workers.
            for (KanataSqlitePlugin inst : ACTIVE_INSTANCES) inst.invalidateP7ConnectionOwner();
        }
    }

    public static void awaitInFlightOperationsDrained() throws Exception {
        long timeoutMs = BuildConfig.KANATA_M2_SYNTHETIC ? TEST_DRAIN_TIMEOUT_MS : DEFAULT_DRAIN_TIMEOUT_MS;
        ADMISSION.awaitInFlightOperationsDrained(timeoutMs);
    }

    public static void reopenAfterVerifiedFinalized(
            Context context,
            File controlRoot,
            String expectedActiveGenerationId,
            KanataDurableTxControl.KeyBackend keyBackend) throws Exception {
        ADMISSION.reopenAfterVerifiedFinalized(context, controlRoot, expectedActiveGenerationId, keyBackend);
    }

    public static void reopenAfterVerifiedFinalized(
            Context context,
            File controlRoot,
            KanataDurableTxControl.KeyBackend keyBackend) throws Exception {
        ADMISSION.reopenAfterVerifiedFinalized(context, controlRoot, null, keyBackend);
    }

    public static boolean reopenIfVerifiedUnchangedReady(
            Context context,
            File controlRoot,
            long expectedSeq,
            String expectedDigest,
            KanataDurableTxControl.KeyBackend keyBackend) {
        return ADMISSION.reopenIfVerifiedUnchangedReady(context, controlRoot, expectedSeq, expectedDigest, keyBackend);
    }

    public static AdmissionState getAdmissionState() {
        return ADMISSION.getState();
    }

    public static int getActiveOperationCount() {
        return ADMISSION.getActiveOperationCount();
    }

    public static int getActiveConnectionCount() {
        return ADMISSION.getActiveConnectionCount();
    }

    public static int getActiveTransactionCount() {
        return ADMISSION.getActiveTransactionCount();
    }

    public static long getAdmissionBarrierEpoch() {
        return ADMISSION.getBarrierEpoch();
    }

    static boolean isSqliteAdmissionClosedAndDrainedAt(long expectedEpoch) {
        return ADMISSION.isClosedAndDrainedAt(expectedEpoch);
    }

    static AdmissionManager admissionManagerForSyntheticTest() {
        if (!BuildConfig.KANATA_M2_SYNTHETIC) {
            throw new IllegalStateException("Synthetic-only test API");
        }
        return ADMISSION;
    }

    public static void resetAdmissionForSyntheticTest() {
        if (!BuildConfig.KANATA_M2_SYNTHETIC) return;
        TEST_OPERATION_HOOK = null;
        TEST_DRAIN_TIMEOUT_MS = DEFAULT_DRAIN_TIMEOUT_MS;
        ADMISSION.resetForSyntheticTest();
    }

    public static void setTestOperationHook(OperationTestHook hook) {
        if (!BuildConfig.KANATA_M2_SYNTHETIC) return;
        TEST_OPERATION_HOOK = hook;
    }

    public static void setTestDrainTimeoutMs(long timeoutMs) {
        if (!BuildConfig.KANATA_M2_SYNTHETIC) return;
        TEST_DRAIN_TIMEOUT_MS = timeoutMs > 0L ? timeoutMs : DEFAULT_DRAIN_TIMEOUT_MS;
    }

    private static boolean isP7IdentityAllowedForContext(Context context) {
        String packageName = context != null ? context.getPackageName() : null;
        return KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(
                BuildConfig.DEBUG,
                BuildConfig.KANATA_P7_SYNTHETIC,
                BuildConfig.KANATA_M2_SYNTHETIC,
                packageName);
    }

    private boolean isP7ExactIsolatedIdentity() {
        return isP7IdentityAllowedForContext(getContext());
    }

    private boolean activated() {
        Context context = getContext();
        String packageName = context != null ? context.getPackageName() : null;
        return KanataSqliteActivationPolicy.isSqliteBridgeDispatchActivated(
                BuildConfig.DEBUG,
                BuildConfig.KANATA_P7_SYNTHETIC,
                BuildConfig.KANATA_M2_SYNTHETIC,
                packageName);
    }

    private void dispatch(PluginCall call, String operationName, String failureCode, Runnable beforeEnqueue, Work work) {
        if (!activated()) {
            call.getData().remove("kek");
            deny(call, "NOT_ACTIVATED");
            return;
        }
        AdmissionManager.OperationLease opLease = ADMISSION.tryAcquireOperationLease(getContext(), operationName);
        if (opLease == null) {
            call.getData().remove("kek");
            deny(call, "ADMISSION_CLOSED");
            return;
        }
        if (beforeEnqueue != null) {
            try {
                beforeEnqueue.run();
            } catch (RuntimeException failure) {
                opLease.release();
                call.getData().remove("kek");
                deny(call, failureCode);
                return;
            }
        }
        long requestedEpoch = epoch.get();
        try {
            worker.execute(() -> {
                JSObject result = null;
                String errorCode = null;
                try {
                    if (BuildConfig.KANATA_M2_SYNTHETIC) {
                        OperationTestHook hook = TEST_OPERATION_HOOK;
                        if (hook != null) hook.onOperationRunning(operationName);
                    }
                    result = work.run(requestedEpoch, opLease);
                } catch (Refusal failure) {
                    errorCode = failure.code;
                } catch (Exception | LinkageError failure) {
                    errorCode = failureCode;
                } finally {
                    opLease.release();
                    call.getData().remove("kek");
                }
                if (errorCode != null) {
                    deny(call, errorCode);
                } else if (result != null) {
                    call.resolve(result);
                } else {
                    call.resolve();
                }
            });
        } catch (RejectedExecutionException destroyed) {
            opLease.release();
            call.getData().remove("kek");
            deny(call, "LEASE_REVOKED");
        }
    }

    private void dispatch(PluginCall call, String operationName, String failureCode, Work work) {
        dispatch(call, operationName, failureCode, null, work);
    }

    @Override public void load() {
        ACTIVE_INSTANCES.add(this);
        if (activated()) {
            initializeAdmissionFromAuthoritativeState(getContext());
        }
    }

    @Override protected void handleOnResume() { foreground = true; }
    @Override protected void handleOnPause() {
        p7HostLifecycle.incrementAndGet();
        revoke();
    }
    @Override protected void handleOnDestroy() {
        p7HostLifecycle.incrementAndGet();
        foreground = false;
        advanceLifecycleEpoch();
        try {
            worker.execute(() -> {
                try { closeStorage(); }
                catch (Refusal failure) { poisoned = true; }
                finally { ACTIVE_INSTANCES.remove(this); }
            });
        } catch (RejectedExecutionException destroyed) {
            ACTIVE_INSTANCES.remove(this);
        }
        worker.shutdown();
    }

    /**
     * Deterministically close admission, drain all in-flight operations, revoke leases,
     * rollback/close all active SQLite instances, and transition Admission CLOSING -> CLOSED.
     * Never uses sleep-based polling.
     */
    static void drainAndRevokeAllInstances() throws Exception {
        closeAdmission();
        awaitInFlightOperationsDrained();
        long timeoutMs = BuildConfig.KANATA_M2_SYNTHETIC ? TEST_DRAIN_TIMEOUT_MS : DEFAULT_DRAIN_TIMEOUT_MS;
        List<KanataSqlitePlugin> snapshot = new ArrayList<>(ACTIVE_INSTANCES);
        Exception firstFailure = null;
        for (KanataSqlitePlugin inst : snapshot) {
            inst.advanceLifecycleEpoch();
            CountDownLatch drained = new CountDownLatch(1);
            final Exception[] err = new Exception[1];
            boolean rejected = false;
            try {
                inst.worker.execute(() -> {
                    try { inst.closeStorage(); }
                    catch (Exception failure) { err[0] = failure; }
                    finally { drained.countDown(); }
                });
            } catch (RejectedExecutionException destroyed) {
                rejected = true;
                drained.countDown();
            }
            if (rejected) {
                if (!inst.worker.awaitTermination(timeoutMs, TimeUnit.MILLISECONDS)) {
                    firstFailure = new IllegalStateException("KANATA_SQLITE_DRAIN_TIMEOUT");
                    break;
                }
            } else {
                if (!drained.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                    firstFailure = new IllegalStateException("KANATA_SQLITE_DRAIN_TIMEOUT");
                    break;
                }
            }
            if (err[0] != null) {
                firstFailure = err[0];
                break;
            }
        }
        if (firstFailure != null) {
            // Fail-closed: remain non-OPEN (CLOSED) on any drain/rollback/close failure.
            ADMISSION.markClosedAfterDrain(true);
            throw firstFailure;
        }
        ADMISSION.markClosedAfterDrain(false);
    }

    private void revoke() {
        foreground = false;
        advanceLifecycleEpoch();
        try {
            worker.execute(() -> {
                try { closeStorage(); }
                catch (Refusal failure) { poisoned = true; }
            });
        } catch (RejectedExecutionException destroyed) {
            // Destruction already queued the last close on this executor.
        }
    }

    private void advanceLifecycleEpoch() {
        epoch.incrementAndGet();
        invalidateP7ConnectionOwner();
    }

    private void invalidateP7ConnectionOwner() {
        var prior = p7ConnectionOwner.getAndSet(null);
        if (prior != null) prior.invalidate();
    }

    private void closeStorage() {
        p7VerifiedConnectionThread = null;
        invalidateP7ConnectionOwner();
        if (p7CredentialAssembly != null) {
            p7CredentialAssembly.invalidate();
            p7CredentialAssembly = null;
        }
        challenge = null;
        owner = null;
        ready = creating = false;
        transactionFailed = false;
        boolean rollbackFailed = false;
        boolean p7ReadCloseFailed = !closeP7SyntheticSnapshot(P7SnapshotClose.STORAGE_CLOSED);
        Exception injectedCloseFailure = null;
        try {
            if (BuildConfig.KANATA_M2_SYNTHETIC) {
                OperationTestHook hook = TEST_OPERATION_HOOK;
                if (hook != null) {
                    try { hook.onCloseStorage(); }
                    catch (Exception injected) { injectedCloseFailure = injected; }
                }
            }
            if (transaction != null) {
                transaction = null;
                try {
                    if (database != null) database.endTransaction();
                } catch (RuntimeException error) {
                    rollbackFailed = true;
                }
            }
            if (database != null) database.close();
        } catch (RuntimeException failure) {
            poisoned = true;
            throw new Refusal("CLOSE_FAILED");
        } finally {
            database = null;
            activeTarget = null;
            if (rawKey != null) Arrays.fill(rawKey, (byte) 0);
            rawKey = null;
            AdmissionManager.TransactionLease txLease = transactionLease;
            transactionLease = null;
            if (txLease != null) txLease.release();
            AdmissionManager.ConnectionLease connLease = connectionLease;
            connectionLease = null;
            if (connLease != null) connLease.release();
        }
        if (injectedCloseFailure != null) {
            poisoned = true;
            if (injectedCloseFailure instanceof Refusal r) throw r;
            throw new Refusal("CLOSE_FAILED");
        }
        if (rollbackFailed || p7ReadCloseFailed) {
            poisoned = true;
            throw new Refusal(rollbackFailed ? "ROLLBACK_FAILED" : "CLOSE_FAILED");
        }
    }

    static final String FALLBACK_ROOT_NAME = "kanata-sqlite-v1";

    private File root() { return new File(getContext().getNoBackupFilesDir(), FALLBACK_ROOT_NAME); }
    private File dbFile() {
        if (activeTarget != null) {
            if (isP7ExactIsolatedIdentity() && !activeTarget.authoritative()) {
                throw new Refusal("STATE_UNKNOWN");
            }
            return activeTarget.db();
        }
        if (isP7ExactIsolatedIdentity()) {
            throw new Refusal("STATE_UNKNOWN");
        }
        return new File(root(), "kanata.db");
    }
    private AtomicFile envelope() {
        if (activeTarget != null) {
            if (isP7ExactIsolatedIdentity() && !activeTarget.authoritative()) {
                throw new Refusal("STATE_UNKNOWN");
            }
            return activeTarget.env();
        }
        if (isP7ExactIsolatedIdentity()) {
            throw new Refusal("STATE_UNKNOWN");
        }
        return new AtomicFile(new File(root(), "envelope.json"));
    }
    private AtomicFile marker() { return new AtomicFile(new File(root(), "creation.pending")); }

    /**
     * R03.1 & R03.2: Resolve authoritative SQLite DB + envelope storage target.
     * - When KanataDurableTxControl is initialized in the isolated candidate build, obeys
     *   `head.activeGenerationId` strictly (`controlRoot/generations/<activeGenerationId>/{kanata.db,envelope.json}`).
     * - Blocks immediately if the durable transaction fence is active or control root is corrupt.
     * - In P7 exact isolated identity, rejects any non-authoritative fallback and requires an
     *   initialized, non-blocked, READY, FINALIZED head with non-empty activeGenerationId and
     *   on-disk verification via {@link #verifyP7AuthoritativeGenerationRouteOnDisk(File, String)}.
     * - Falls back to legacy candidate `no_backup/kanata-sqlite-v1` only in non-P7 builds when
     *   control root is uninitialized.
     */
    private StorageTarget resolveStorageTarget(boolean create) throws Exception {
        return resolveStorageTarget(create, null);
    }

    private StorageTarget resolveStorageTarget(
            boolean create,
            KanataDurableTxControl.AuthoritativeState preProbed) throws Exception {
        boolean p7ExactIdentity = isP7ExactIsolatedIdentity();
        File ctrlRoot = KanataDurableTxControl.effectiveControlRoot(getContext());
        KanataDurableTxControl.AuthoritativeState st = preProbed != null
                ? preProbed
                : KanataDurableTxControl.probe(
                        getContext(), ctrlRoot,
                        KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                        KanataDurableTxControl.FaultInjector.NONE);
        boolean hasHeadRecord = st.headRecord != null;
        String headState = hasHeadRecord ? st.headRecord.state : null;
        String activeGenId = (hasHeadRecord && st.headRecord.activeGenerationId != null)
                ? st.headRecord.activeGenerationId
                : "";
        boolean routeVerifiedOnDisk = false;
        if (p7ExactIdentity) {
            boolean installOk = st.installation != null
                    && KanataSqliteActivationPolicy.P7_PACKAGE_NAME.equals(st.installation.packageName);
            boolean cleanupOk = hasHeadRecord
                    && st.headRecord.cleanupPendingParticipants != null
                    && st.headRecord.cleanupPendingParticipants.isEmpty()
                    && (KanataDurableTxControl.CLEANUP_NONE.equals(st.headRecord.cleanupStatus)
                            || KanataDurableTxControl.CLEANUP_COMPLETE.equals(st.headRecord.cleanupStatus));
            if (st.initialized
                    && !st.blocked
                    && installOk
                    && "READY".equals(st.recoveryAction)
                    && hasHeadRecord
                    && KanataDurableTxControl.STATE_FINALIZED.equals(headState)
                    && cleanupOk
                    && !activeGenId.trim().isEmpty()) {
                routeVerifiedOnDisk = verifyP7AuthoritativeGenerationRouteOnDisk(ctrlRoot, activeGenId);
            }
        }
        KanataSqliteActivationPolicy.StorageTargetDecision decision =
                KanataSqliteActivationPolicy.evaluateStorageTarget(
                        p7ExactIdentity,
                        create,
                        st.initialized,
                        st.blocked,
                        st.recoveryAction,
                        hasHeadRecord,
                        headState,
                        activeGenId,
                        routeVerifiedOnDisk);
        if (decision.kind == KanataSqliteActivationPolicy.StorageTargetKind.REFUSE) {
            throw new Refusal(decision.refusalCode);
        }
        if (decision.kind == KanataSqliteActivationPolicy.StorageTargetKind.AUTHORITATIVE) {
            File genDir = KanataDurableTxControl.generationDir(ctrlRoot, activeGenId);
            return new StorageTarget(
                    genDir,
                    new File(genDir, "kanata.db"),
                    new AtomicFile(new File(genDir, "envelope.json")),
                    activeGenId,
                    st.headRecord.sequence,
                    true);
        }
        if (p7ExactIdentity) {
            throw new Refusal("STATE_UNKNOWN");
        }
        File fallbackRoot = root();
        return new StorageTarget(
                fallbackRoot,
                new File(fallbackRoot, "kanata.db"),
                new AtomicFile(new File(fallbackRoot, "envelope.json")),
                "",
                -1L,
                false);
    }

    private void verifyPinnedAuthoritativeRoute() throws Exception {
        File ctrlRoot = KanataDurableTxControl.effectiveControlRoot(getContext());
        KanataDurableTxControl.AuthoritativeState st;
        try {
            st = KanataDurableTxControl.probe(
                    getContext(), ctrlRoot,
                    KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                    KanataDurableTxControl.FaultInjector.NONE);
        } catch (KanataDurableTxControl.TxControlException blocked) {
            throw new Refusal("STATE_UNKNOWN");
        }
        if (st.blocked || st.legacyInventory == null || !st.legacyInventory.clean) {
            throw new Refusal("STATE_UNKNOWN");
        }
        if (isP7ExactIsolatedIdentity()) {
            require(activeTarget != null && activeTarget.authoritative(), "STATE_UNKNOWN");
            require(st.initialized && "READY".equals(st.recoveryAction) && st.headRecord != null
                    && KanataDurableTxControl.STATE_FINALIZED.equals(st.headRecord.state)
                    && st.installation != null
                    && KanataSqliteActivationPolicy.P7_PACKAGE_NAME.equals(st.installation.packageName)
                    && st.headRecord.cleanupPendingParticipants.isEmpty()
                    && (KanataDurableTxControl.CLEANUP_NONE.equals(st.headRecord.cleanupStatus)
                            || KanataDurableTxControl.CLEANUP_COMPLETE.equals(st.headRecord.cleanupStatus)),
                    "STATE_UNKNOWN");
            String activeGenId = st.headRecord.activeGenerationId != null ? st.headRecord.activeGenerationId : "";
            require(!activeGenId.trim().isEmpty() && activeGenId.equals(activeGenId.trim()), "STATE_UNKNOWN");
            require(activeTarget.activeGenerationId().equals(activeGenId)
                    && activeTarget.headSequence() == st.headRecord.sequence, "LEASE_REVOKED");
            require(verifyP7AuthoritativeGenerationRouteOnDisk(ctrlRoot, activeGenId), "STATE_UNKNOWN");
            return;
        }
        if (activeTarget != null && activeTarget.authoritative()) {
            require(!st.blocked && st.initialized && st.headRecord != null
                    && activeTarget.activeGenerationId().equals(st.headRecord.activeGenerationId)
                    && activeTarget.headSequence() == st.headRecord.sequence, "LEASE_REVOKED");
        }
    }

    private static StructStat stat(File file) throws ErrnoException {
        try { return Os.lstat(file.getPath()); }
        catch (ErrnoException error) {
            if (error.errno == OsConstants.ENOENT) return null;
            throw error;
        }
    }

    private static int mode(File file) throws ErrnoException {
        StructStat st = stat(file);
        return st != null ? st.st_mode : 0;
    }

    private static boolean exists(File file) throws ErrnoException { return mode(file) != 0; }

    private static boolean atomicExists(AtomicFile file) throws ErrnoException {
        File base = file.getBaseFile();
        return exists(base) || exists(new File(base.getPath() + ".bak")) || exists(new File(base.getPath() + ".new"));
    }

    enum P7LegacyInventoryState {
        CLEAN, LEGACY_PRESENT, ROTATION_PENDING, PREFERENCES_BACKUP_PRESENT, UNVERIFIED
    }

    // Native files are a separate input to ordinary fresh-only enrollment. No positive
    // result here can authorize enrollment or replace the locked preferences check.
    static void requireOrdinaryFreshChatFiles(File privateFilesDir) throws Exception {
        require(privateFilesDir != null, "STATE_UNKNOWN");
        int parentMode = mode(privateFilesDir);
        if (parentMode == 0) return;
        require(OsConstants.S_ISDIR(parentMode), "STATE_UNKNOWN");
        File chatRoot = new File(privateFilesDir, "formyself");
        int chatMode = mode(chatRoot);
        if (chatMode == 0) return;
        require(OsConstants.S_ISDIR(chatMode), "STATE_UNKNOWN");
        String[] entries = chatRoot.list();
        require(entries != null, "STATE_UNKNOWN");
        // Includes older warm-home files and orphaned rotation targets, even if the
        // active Kanata file is missing. Unknown entries are not proof of freshness.
        require(entries.length == 0, "P7_ORDINARY_LEGACY_CHAT_FILES_PRESENT");
    }

    static boolean isP7LegacyAndRecoveryInventoryClean(Context context) {
        return observeP7LegacyAndRecoveryInventory(context) == P7LegacyInventoryState.CLEAN;
    }

    static P7LegacyInventoryState observeP7LegacyAndRecoveryInventory(Context context) {
        if (context == null) return P7LegacyInventoryState.UNVERIFIED;
        try {
            File files = context.getFilesDir();
            if (files == null) return P7LegacyInventoryState.UNVERIFIED;
            int parentMode = mode(new File(files, "formyself"));
            if (parentMode != 0) {
                if (!OsConstants.S_ISDIR(parentMode)) return P7LegacyInventoryState.UNVERIFIED;
                for (String path : new String[] {
                    "kanata-v1.enc", "kanata-v1.enc.bak", "kanata-v1.enc.tmp", "kanata-pages-v1",
                    "restore-v1.enc", "restore-v1.commit", "restore-v1.tmp",
                    "restore-v1.enc.commit", "restore-v1.enc.tmp",
                }) {
                    if (exists(new File(files, "formyself/" + path))) return P7LegacyInventoryState.LEGACY_PRESENT;
                }
            }
            verifyRecoveryPreferences(context);
            return P7LegacyInventoryState.CLEAN;
        } catch (Refusal failure) {
            return switch (failure.code) {
                case "LEGACY_PRESENT" -> P7LegacyInventoryState.LEGACY_PRESENT;
                case "LEGACY_OR_ROTATION_PENDING" -> P7LegacyInventoryState.ROTATION_PENDING;
                case "PREFERENCES_BACKUP_PRESENT" -> P7LegacyInventoryState.PREFERENCES_BACKUP_PRESENT;
                default -> P7LegacyInventoryState.UNVERIFIED;
            };
        } catch (Exception failure) {
            return P7LegacyInventoryState.UNVERIFIED;
        }
    }

    private StorageTarget verifyInventory(boolean create) throws Exception {
        File files = getContext().getFilesDir();
        int parentMode = mode(new File(files, "formyself"));
        require(parentMode == 0 || OsConstants.S_ISDIR(parentMode), "STATE_UNKNOWN");
        if (parentMode != 0) {
            for (String path : new String[] {
                "kanata-v1.enc", "kanata-v1.enc.bak", "kanata-v1.enc.tmp", "kanata-pages-v1",
                "restore-v1.enc", "restore-v1.commit", "restore-v1.tmp",
                "restore-v1.enc.commit", "restore-v1.enc.tmp",
            }) require(!exists(new File(files, "formyself/" + path)), "LEGACY_PRESENT");
        }
        KanataDurableTxControl.AuthoritativeState st;
        try {
            st = KanataDurableTxControl.probe(
                    getContext(), KanataDurableTxControl.effectiveControlRoot(getContext()),
                    KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                    KanataDurableTxControl.FaultInjector.NONE);
        } catch (KanataDurableTxControl.TxControlException blocked) {
            throw new Refusal("STATE_UNKNOWN");
        }
        require(!st.blocked && st.legacyInventory != null && st.legacyInventory.clean, "STATE_UNKNOWN");
        verifyRecoveryPreferences(getContext());
        StorageTarget target = resolveStorageTarget(create, st);
        if (!target.authoritative()) {
            require(!atomicExists(marker()), "INCOMPLETE_CREATION");
        }
        int directoryMode = mode(target.rootDir());
        require(directoryMode == 0 || OsConstants.S_ISDIR(directoryMode), "STATE_UNKNOWN");
        int databaseMode = mode(target.db());
        int envelopeMode = mode(target.env().getBaseFile());
        boolean hasDb = databaseMode != 0;
        boolean hasEnvelope = envelopeMode != 0;
        require(hasDb == hasEnvelope, "INCOMPLETE_CREATION");
        require(!exists(new File(target.rootDir(), "envelope.json.bak"))
                && !exists(new File(target.rootDir(), "envelope.json.new")),
            "INCOMPLETE_CREATION");
        if (hasDb) {
            require(OsConstants.S_ISREG(databaseMode) && OsConstants.S_ISREG(envelopeMode), "STATE_UNKNOWN");
            require(!create, "INCOMPLETE_CREATION");
        } else {
            for (String suffix : new String[] { "-wal", "-shm", "-journal" }) {
                require(!exists(new File(target.db().getPath() + suffix)), "INCOMPLETE_CREATION");
            }
            require(create, "DATABASE_ABSENT");
        }
        return target;
    }

    private static void verifyRecoveryPreferences(Context context) throws Exception {
        if (context == null || context.getApplicationInfo() == null || context.getApplicationInfo().dataDir == null) {
            throw new Refusal("STATE_UNKNOWN");
        }
        // SharedPreferences may turn malformed XML into an empty map. Check the
        // stored inventory without triggering its backup recovery or reading any value.
        verifyRecoveryPreferenceInventory(new File(context.getApplicationInfo().dataDir,
                "shared_prefs/CapacitorStorage.xml"), isP7IdentityAllowedForContext(context));
    }

    // Presence alone is a refusal: P7 must not replay or erase cross-layer rotation state using
    // an older coordinator, including an orphaned prepared slot without a control record.
    static void verifyRecoveryPreferenceInventory(File preferences, boolean p7) throws Exception {
        verifyRecoveryPreferenceInventory(preferences, p7, false);
    }

    // One input to ordinary fresh-only enrollment, not a claim that the install is fresh.
    // The caller must hold the ordinary publication lock with both writer lanes closed/drained.
    static void requireOrdinaryFreshPreferences(File preferences) throws Exception {
        verifyRecoveryPreferenceInventory(preferences, true, true);
    }

    private static void verifyRecoveryPreferenceInventory(File preferences, boolean p7,
            boolean ordinaryFreshOnly) throws Exception {
        require(!exists(new File(preferences.getPath() + ".bak")), p7 ? "PREFERENCES_BACKUP_PRESENT" : "STATE_UNKNOWN");
        if (ordinaryFreshOnly) {
            require(!exists(new File(preferences.getPath() + ".new")), "PREFERENCES_BACKUP_PRESENT");
        }
        int fileMode = mode(preferences);
        if (fileMode == 0) return;
        require(OsConstants.S_ISREG(fileMode), "STATE_UNKNOWN");
        try (InputStream stream = new FileInputStream(preferences)) {
            XmlPullParser parser = Xml.newPullParser();
            parser.setInput(stream, "UTF-8");
            require(parser.nextTag() == XmlPullParser.START_TAG && "map".equals(parser.getName()), "STATE_UNKNOWN");
            for (int event = parser.next(); event != XmlPullParser.END_DOCUMENT; event = parser.next()) {
                if (event == XmlPullParser.START_TAG && parser.getDepth() == 2) {
                    String key = parser.getAttributeValue(null, "name");
                    require(key != null, "STATE_UNKNOWN");
                    if (ordinaryFreshOnly && KanataP7OrdinaryPreferenceKeys.requiresMigration(key)) {
                        throw new Refusal("P7_ORDINARY_LEGACY_PREFERENCES_PRESENT");
                    }
                    switch (key) {
                        case "my_kanata_recovery_encrypted_v1":
                            throw new Refusal("LEGACY_PRESENT");
                        case "my_master_password_rotation_tx_v1",
                             "my_master_password_verifier_target_v1",
                             "my_password_vault_encrypted_target_v1",
                             "my_password_vault_categories_encrypted_target_v1":
                            if (p7) throw new Refusal("LEGACY_OR_ROTATION_PENDING");
                            break;
                        default:
                            break;
                    }
                }
            }
        }
    }

    private static long identityField(PluginCall call, String field) {
        Object value = call.getData().opt(field);
        require(value instanceof Integer || value instanceof Long, "LEASE_REVOKED");
        long number = ((Number) value).longValue();
        require(number >= 0 && number <= MAX_SAFE_INTEGER, "LEASE_REVOKED");
        return number;
    }

    private static Identity identity(PluginCall call) {
        return new Identity(identityField(call, "sessionRevision"), identityField(call, "ownerGeneration"));
    }

    private void front(long requestedEpoch, String code) {
        require(foreground && !poisoned && requestedEpoch == epoch.get(), code);
    }

    private void authorize(PluginCall call, long requestedEpoch) {
        front(requestedEpoch, "LEASE_REVOKED");
        require(owner != null && owner.epoch() == requestedEpoch && owner.lease().equals(call.getString("lease"))
            && owner.identity().equals(identity(call)), "LEASE_REVOKED");
    }

    @PluginMethod public void prepare(PluginCall call) {
        dispatch(call, "prepare", "STATE_UNKNOWN", (requestedEpoch, opLease) -> {
            challenge = null;
            front(requestedEpoch, "CHALLENGE_INVALID");
            require(ADMISSION.isStillOpenForEpoch(opLease.acquiredBarrierEpoch), "ADMISSION_CLOSED");
            require(database == null, "TRANSACTION_BUSY");
            boolean create = Boolean.TRUE.equals(call.getBoolean("create"));
            StorageTarget target = verifyInventory(create);
            require(ADMISSION.isStillOpenForEpoch(opLease.acquiredBarrierEpoch), "ADMISSION_CLOSED");
            JSONObject header;
            try { header = create ? KanataKeyEnvelope.newHeader() : KanataKeyEnvelope.readHeader(target.env()); }
            catch (Exception failure) { throw new Refusal("UNLOCK_FAILED"); }
            String token = UUID.randomUUID().toString();
            challenge = new Challenge(identity(call), requestedEpoch, token,
                SystemClock.elapsedRealtime() + 30000, header, create, target);
            return new JSObject().put("token", token).put("salt", header.getString("salt"))
                .put("activeGenerationId", target.activeGenerationId());
        });
    }

    @PluginMethod public void unlock(PluginCall call) {
        dispatch(call, "unlock", "UNLOCK_FAILED", (requestedEpoch, opLease) -> {
            Challenge pending = challenge;
            challenge = null;
            front(requestedEpoch, "CHALLENGE_INVALID");
            require(ADMISSION.isStillOpenForEpoch(opLease.acquiredBarrierEpoch), "ADMISSION_CLOSED");
            require(pending != null && pending.epoch() == requestedEpoch && database == null
                && pending.token().equals(call.getString("token")) && pending.identity().equals(identity(call))
                && SystemClock.elapsedRealtime() < pending.expires(), "CHALLENGE_INVALID");
            StorageTarget verifiedTarget;
            try { verifiedTarget = verifyInventory(pending.create()); }
            catch (Refusal failure) { throw failure; }
            catch (Exception failure) { throw new Refusal("STATE_UNKNOWN"); }
            require(verifiedTarget.activeGenerationId().equals(pending.target().activeGenerationId())
                && verifiedTarget.headSequence() == pending.target().headSequence(), "CHALLENGE_INVALID");
            if (isP7ExactIsolatedIdentity()) {
                require(!pending.create() && verifiedTarget.authoritative(), "STATE_UNKNOWN");
            }
            byte[] kek = new byte[32];
            try {
                KanataKeyEnvelope.decodeKek(call.getString("kek"), kek);
                call.getData().remove("kek");
                var opened = openVerifiedConnection(pending, verifiedTarget, requestedEpoch, opLease, kek);
                return new JSObject().put("lease", opened.lease())
                    .put("activeGenerationId", verifiedTarget.activeGenerationId());
            } catch (Exception | LinkageError failure) {
                closeStorage();
                throw failure;
            } finally {
                Arrays.fill(kek, (byte) 0);
            }
        });
    }

    // Only on the existing worker, after the challenge and inventory checks above.
    // The caller owns the KEK and must wipe it and close incomplete storage on failure.
    private Owner openVerifiedConnection(Challenge pending, StorageTarget verifiedTarget, long requestedEpoch,
            AdmissionManager.OperationLease opLease, byte[] kek) throws Exception {
        openVerifiedStorage(pending.header(), pending.create(), verifiedTarget, requestedEpoch, opLease, kek);
        owner = new Owner(pending.identity(), requestedEpoch, UUID.randomUUID().toString());
        return owner;
    }

    // Establish storage on this worker without creating a Web-facing owner or returning a lease.
    // Native callers must independently authenticate, pin existing storage, and close on failure.
    private void openVerifiedStorage(JSONObject header, boolean create, StorageTarget verifiedTarget,
            long requestedEpoch, AdmissionManager.OperationLease opLease, byte[] kek) throws Exception {
        byte[] dek = null;
        try {
            AdmissionManager.ConnectionLease connLease =
                    ADMISSION.tryRegisterConnectionLease(opLease.acquiredBarrierEpoch);
            require(connLease != null, "ADMISSION_CLOSED");
            connectionLease = connLease;
            activeTarget = verifiedTarget;
            if (create) {
                if (!verifiedTarget.rootDir().mkdirs() && !verifiedTarget.rootDir().isDirectory()) throw new IOException();
                KanataKeyEnvelope.writeVerified(marker(), new byte[] { 1 });
                dek = KanataKeyEnvelope.create(verifiedTarget.env(), header, kek);
            } else dek = KanataKeyEnvelope.unwrap(kek, header);
            rawKey = KanataKeyEnvelope.rawSqlCipherKey(dek);
            openStorage(create);
            require(ADMISSION.isStillOpenForEpoch(opLease.acquiredBarrierEpoch), "ADMISSION_CLOSED");
            front(requestedEpoch, "LEASE_REVOKED");
            creating = create;
            if (BuildConfig.KANATA_P7_SYNTHETIC && isP7ExactIsolatedIdentity()) {
                p7VerifiedConnectionThread = Thread.currentThread();
            }
        } finally {
            if (dek != null) Arrays.fill(dek, (byte) 0);
        }
    }

    private void openStorage(boolean create) {
        System.loadLibrary("sqlcipher");
        Logger.setTarget(new LogTarget() {
            @Override public boolean isLoggable(String tag, int priority) { return false; }
            @Override public void log(int priority, String tag, String message, Throwable failure) {}
        });
        int flags = SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.NO_LOCALIZED_COLLATORS;
        if (create) flags |= SQLiteDatabase.CREATE_IF_NECESSARY;
        if (!create) preflightExisting();
        // The default corruption handler can delete files. Keep all original material.
        database = SQLiteDatabase.openDatabase(dbFile().getPath(), rawKey, null, flags, (db, error) -> {}, null);
        database.setForeignKeyConstraintsEnabled(true);
        require(database.enableWriteAheadLogging(), "INTEGRITY_FAILED");
        // Reply provenance and other SQLite work sets may contain protected metadata.
        database.rawExecSQL("PRAGMA temp_store=MEMORY");
        database.rawExecSQL("PRAGMA synchronous=FULL");
        database.rawExecSQL("PRAGMA cache_size=-2048");
        database.rawExecSQL("PRAGMA wal_autocheckpoint=1000");
        database.rawExecSQL("PRAGMA busy_timeout=5000");
    }

    private void preflightExisting() {
        File sourceDb = dbFile();
        File sourceWal = new File(sourceDb.getPath() + "-wal");
        File walSandboxDir = null;
        File openTarget = sourceDb;
        try {
            if (sourceWal.isFile() && sourceWal.length() > 0L) {
                // Non-empty WAL sidecar exists (e.g., recovered Previous Generation): checkpoint inside
                // a private cache sandbox BEFORE read-only schema/integrity verification so original DB+WAL
                // remain byte-identical on disk until openStorage() explicitly opens read-write.
                walSandboxDir = new File(getContext().getCacheDir(), "kanata-preflight-" + UUID.randomUUID().toString());
                if (!walSandboxDir.mkdirs() && !walSandboxDir.isDirectory()) {
                    throw new Refusal("INTEGRITY_FAILED");
                }
                File sandboxDb = new File(walSandboxDir, "kanata.db");
                File sandboxWal = new File(walSandboxDir, "kanata.db-wal");
                copyFileBytes(sourceDb, sandboxDb);
                copyFileBytes(sourceWal, sandboxWal);
                SQLiteDatabase rwSandbox = SQLiteDatabase.openDatabase(
                        sandboxDb.getPath(), rawKey, null,
                        SQLiteDatabase.OPEN_READWRITE
                                | SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING
                                | SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                        (db, error) -> {}, null);
                try {
                    if (!rwSandbox.isWriteAheadLoggingEnabled()) {
                        require(rwSandbox.enableWriteAheadLogging(), "INTEGRITY_FAILED");
                    }
                    try (Cursor wc = rwSandbox.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", new Object[0])) {
                        require(wc.moveToFirst() && wc.getInt(0) == 0 && wc.getInt(1) >= 0 && wc.getInt(2) == wc.getInt(1),
                                "INTEGRITY_FAILED");
                    }
                } finally {
                    try { rwSandbox.close(); } catch (RuntimeException ignored) {}
                }
                if (sandboxWal.isFile() && sandboxWal.length() == 0L) {
                    sandboxWal.delete();
                }
                new File(sandboxDb.getPath() + "-shm").delete();
                openTarget = sandboxDb;
            }
            int flags = SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS;
            database = SQLiteDatabase.openDatabase(openTarget.getPath(), rawKey, null, flags, (db, error) -> {}, null);
            int version = Integer.parseInt(scalar("PRAGMA user_version"));
            int applicationId = Integer.parseInt(scalar("PRAGMA application_id"));
            JSONObject known = catalog();
            require(version <= known.getInt("version"), "KANATA_SCHEMA_FUTURE_VERSION");
            require(version >= 0, "KANATA_SCHEMA_METADATA_INVALID");
            require(applicationId == (version == 0 ? 0 : known.getInt("applicationId")), "KANATA_SCHEMA_WRONG_DATABASE");
            verifyReadOnlySchema(known, version);
            noRows("PRAGMA cipher_integrity_check");
            noRows("SELECT * FROM pragma_foreign_key_check LIMIT 1");
            require("ok".equals(scalar("PRAGMA integrity_check(1)")), "INTEGRITY_FAILED");
        } catch (Refusal failure) { throw failure; }
        catch (Exception failure) { throw new Refusal("INTEGRITY_FAILED"); }
        finally {
            if (database != null) {
                try { database.close(); }
                catch (RuntimeException failure) {
                    poisoned = true;
                    throw new Refusal("CLOSE_FAILED");
                } finally { database = null; }
            }
            if (walSandboxDir != null) {
                deleteDirRecursiveQuiet(walSandboxDir);
            }
        }
    }

    private static void copyFileBytes(File src, File dst) throws IOException {
        byte[] buf = new byte[65536];
        try (FileInputStream fis = new FileInputStream(src);
             FileOutputStream fos = new FileOutputStream(dst, false)) {
            int n;
            while ((n = fis.read(buf)) != -1) {
                fos.write(buf, 0, n);
            }
            fos.flush();
        }
    }

    private static void deleteDirRecursiveQuiet(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) {
                deleteDirRecursiveQuiet(c);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private void verifyReadOnlySchema(JSONObject known, int version) throws Exception {
        JSONObject objects = known.getJSONArray("schemas").getJSONObject(version);
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        int count = 0;
        try (Cursor rows = database.rawQuery(
            "SELECT type,name,sql FROM sqlite_schema WHERE name NOT GLOB 'sqlite_*' ORDER BY name LIMIT 1025", new Object[0])) {
            while (rows.moveToNext()) {
                count++;
                JSONArray expected = objects.optJSONArray(rows.getString(1));
                String sql = rows.getString(2);
                require(expected != null && sql != null && expected.getString(0).equals(rows.getString(0)),
                    "KANATA_SCHEMA_STRUCTURE_MISMATCH");
                sql = sql.trim().replaceFirst(";$", "");
                StringBuilder digest = new StringBuilder(64);
                for (byte value : sha.digest(sql.getBytes(StandardCharsets.UTF_8))) {
                    digest.append(Character.forDigit((value & 255) >>> 4, 16)).append(Character.forDigit(value & 15, 16));
                }
                require(expected.getString(1).contentEquals(digest), "KANATA_SCHEMA_STRUCTURE_MISMATCH");
            }
        }
        require(count == objects.length(), "KANATA_SCHEMA_STRUCTURE_MISMATCH");
        if (version == 0) return;
        JSONArray journal = known.getJSONArray("journal");
        try (Cursor rows = database.rawQuery(
            "SELECT version,name,checksum FROM schema_migrations ORDER BY version LIMIT 1025", new Object[0])) {
            for (int index = 0; index < version; index++) {
                JSONObject expected = journal.getJSONObject(index);
                require(rows.moveToNext() && rows.getInt(0) == expected.getInt("version")
                    && expected.getString("name").equals(rows.getString(1))
                    && expected.getString("checksum").equals(rows.getString(2)), "KANATA_SCHEMA_JOURNAL_MISMATCH");
            }
            require(!rows.moveToNext(), "KANATA_SCHEMA_JOURNAL_MISMATCH");
        }
        if (version < 3) {
            verifyLegacyQueries(known.getJSONArray("legacyAuditChecks"), "KANATA_SCHEMA_AUDIT_CONFLICT");
            verifyLegacyQueries(known.getJSONArray("legacyRegistryChecks"), "KANATA_SCHEMA_ENTITY_REGISTRY_CONFLICT");
            return;
        }
        try (Cursor rows = database.rawQuery(
            "SELECT version,applied_at,time_source FROM schema_migration_applications ORDER BY version LIMIT 1025", new Object[0])) {
            for (int index = 0; index < version; index++) {
                require(rows.moveToNext() && rows.getInt(0) == index + 1, "KANATA_SCHEMA_TIME_JOURNAL_MISMATCH");
                String source = rows.getString(2);
                require(("legacy-unrecorded".equals(source) && index < 2 && rows.isNull(1))
                    || ("js-wall-clock-utc-ms".equals(source) && rows.getType(1) == Cursor.FIELD_TYPE_INTEGER
                        && rows.getLong(1) >= 0 && rows.getLong(1) <= MAX_SAFE_INTEGER),
                    "KANATA_SCHEMA_TIME_JOURNAL_MISMATCH");
            }
            require(!rows.moveToNext(), "KANATA_SCHEMA_TIME_JOURNAL_MISMATCH");
        }
    }

    private void verifyLegacyQueries(JSONArray checks, String code) throws Exception {
        for (int index = 0; index < checks.length(); index++) {
            try (Cursor rows = database.rawQuery(checks.getString(index), new Object[0])) {
                require(!rows.moveToNext(), code);
            }
        }
    }

    @PluginMethod public void close(PluginCall call) {
        if (!activated()) { call.resolve(); return; }
        dispatch(call, "close", "CLOSE_FAILED", this::advanceLifecycleEpoch, (ignored, opLease) -> {
            closeStorage();
            return null;
        });
    }

    @PluginMethod public void begin(PluginCall call) {
        dispatch(call, "begin", "TRANSACTION_BUSY", (requestedEpoch, opLease) -> {
            authorize(call, requestedEpoch);
            require(ADMISSION.isStillOpenForEpoch(opLease.acquiredBarrierEpoch), "ADMISSION_CLOSED");
            verifyPinnedAuthoritativeRoute();
            require(transaction == null, "TRANSACTION_BUSY");
            String txId = UUID.randomUUID().toString();
            AdmissionManager.TransactionLease txLease =
                    ADMISSION.tryRegisterTransactionLease(txId, opLease.acquiredBarrierEpoch);
            require(txLease != null, "ADMISSION_CLOSED");
            try {
                database.beginTransactionNonExclusive(); // Pins the primary writer with BEGIN IMMEDIATE.
            } catch (RuntimeException failure) {
                txLease.release();
                throw failure;
            }
            transactionLease = txLease;
            transactionFailed = false;
            transaction = txId;
            return new JSObject().put("transaction", transaction);
        });
    }

    private void authorizeTransaction(PluginCall call, long requestedEpoch) {
        authorize(call, requestedEpoch);
        require(transaction != null && transaction.equals(call.getString("transaction")), "TRANSACTION_BUSY");
    }

    private void profileStatement(PluginCall call, long start, int rows) {
        if (BuildConfig.KANATA_M2_SYNTHETIC && Log.isLoggable("KanataSqliteQA", Log.DEBUG)) {
            Log.d("KanataSqliteQA", call.getString("statement", "COMMIT")
                + " elapsedNs=" + (SystemClock.elapsedRealtimeNanos() - start) + " rows=" + rows);
        }
    }

    @PluginMethod public void commit(PluginCall call) {
        dispatch(call, "commit", "TRANSACTION_FAILED", (requestedEpoch, opLease) -> {
            authorizeTransaction(call, requestedEpoch);
            if (transactionFailed) {
                endRollback();
                throw new Refusal("TRANSACTION_FAILED");
            }
            if (isP7ExactIsolatedIdentity()) {
                if (!ADMISSION.isStillOpenForEpoch(opLease.acquiredBarrierEpoch)) {
                    endRollback();
                    throw new Refusal("ADMISSION_CLOSED");
                }
                try {
                    verifyPinnedAuthoritativeRoute();
                } catch (Refusal failure) {
                    endRollback();
                    throw failure;
                } catch (Exception failure) {
                    endRollback();
                    throw new Refusal("STATE_UNKNOWN");
                }
            }
            database.setTransactionSuccessful();
            transaction = null;
            AdmissionManager.TransactionLease activeTxLease = transactionLease;
            transactionLease = null;
            long start = SystemClock.elapsedRealtimeNanos();
            try {
                KanataDurableTxControl.executeOrdinaryWriteUnderFence(
                        getContext(),
                        KanataDurableTxControl.effectiveControlRoot(getContext()),
                        true,
                        () -> {
                            database.endTransaction();
                            return null;
                        });
            } catch (KanataDurableTxControl.TxControlException fenceBlocked) {
                try { database.rawExecSQL("ROLLBACK"); } catch (RuntimeException ignored) {}
                throw new Refusal("STATE_UNKNOWN");
            } catch (RuntimeException failure) {
                // SQLCipher 4.17 ends the Java session and returns its writer to the pool
                // on failed COMMIT. The raw path bypasses session transaction handling
                // and reacquires that primary writer; nothing else can interleave here.
                try { database.rawExecSQL("ROLLBACK"); }
                catch (RuntimeException rollbackFailure) {
                    poisoned = true;
                    closeStorage();
                    throw new Refusal("ROLLBACK_FAILED");
                }
                throw new Refusal("TRANSACTION_FAILED");
            } finally {
                if (activeTxLease != null) activeTxLease.release();
            }
            profileStatement(call, start, 0);
            front(requestedEpoch, "LEASE_REVOKED");
            return null;
        });
    }

    @PluginMethod public void rollback(PluginCall call) {
        dispatch(call, "rollback", "ROLLBACK_FAILED", (requestedEpoch, opLease) -> {
            authorizeTransaction(call, requestedEpoch);
            endRollback();
            return null;
        });
    }

    private void endRollback() {
        transaction = null;
        AdmissionManager.TransactionLease activeTxLease = transactionLease;
        transactionLease = null;
        try { database.endTransaction(); }
        catch (RuntimeException failure) {
            poisoned = true;
            closeStorage();
            throw new Refusal("ROLLBACK_FAILED");
        } finally {
            if (activeTxLease != null) activeTxLease.release();
        }
    }

    private JSONObject catalog() throws Exception {
        if (catalog == null) {
            try (InputStream stream = getContext().getAssets().open("kanata-sqlite-catalog.json")) {
                ByteArrayOutputStream contents = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int read;
                while ((read = stream.read(buffer)) != -1) contents.write(buffer, 0, read);
                catalog = new JSONObject(contents.toString(StandardCharsets.UTF_8.name()));
            }
        }
        return catalog;
    }

    private JSONObject statement(PluginCall call, boolean query) throws Exception {
        return statement(call.getString("statement", ""), query);
    }

    private JSONObject statement(String id, boolean query) throws Exception {
        JSONObject entry = catalog().getJSONObject("statements").optJSONObject(id);
        require(entry != null && (ready ? "business" : "schema").equals(entry.optString("phase"))
            && query == "query".equals(entry.optString("mode")), "STATEMENT_DENIED");
        return entry;
    }

    private static Object[] parameters(PluginCall call, int arity) throws Exception {
        return parameters(call.getArray("parameters"), arity);
    }

    private static Object[] parameters(JSONArray values, int arity) throws Exception {
        require(values != null && values.length() == arity && arity <= 256, "STATEMENT_DENIED");
        Object[] result = new Object[values.length()];
        for (int index = 0; index < result.length; index++) {
            Object value = values.get(index);
            if (values.isNull(index)) continue;
            require((value instanceof String && ((String) value).length() <= 262144)
                || (value instanceof Number && Math.abs(((Number) value).doubleValue()) <= MAX_SAFE_INTEGER), "STATEMENT_DENIED");
            result[index] = value;
        }
        return result;
    }

    @PluginMethod public void query(PluginCall call) {
        dispatch(call, "query", "TRANSACTION_FAILED", (requestedEpoch, opLease) -> {
            authorizeTransaction(call, requestedEpoch);
            if (isP7ExactIsolatedIdentity()) {
                require(activeTarget != null && activeTarget.authoritative(), "STATE_UNKNOWN");
            }
            boolean successful = false;
            try {
                JSONObject entry = statement(call, true);
                String sql = entry.getString("sql");
                long start = SystemClock.elapsedRealtimeNanos();
                JSArray rows = new JSArray();
                try (Cursor cursor = database.rawQuery(sql, parameters(call, entry.getInt("arity")))) {
                    String[] names = cursor.getColumnNames();
                    while (cursor.moveToNext()) {
                        require(rows.length() < (ready ? 256 : 1025), "STATEMENT_DENIED");
                        JSONObject row = new JSONObject();
                        for (int col = 0; col < names.length; col++) {
                            Object value = switch (cursor.getType(col)) {
                                case Cursor.FIELD_TYPE_NULL -> JSONObject.NULL;
                                case Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(col);
                                case Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(col);
                                case Cursor.FIELD_TYPE_STRING -> cursor.getString(col);
                                default -> throw new Refusal("STATEMENT_DENIED");
                            };
                            row.put(names[col], value);
                        }
                        rows.put(row);
                    }
                }
                front(requestedEpoch, "LEASE_REVOKED");
                successful = true;
                profileStatement(call, start, rows.length());
                return new JSObject().put("rows", rows);
            } finally { if (!successful) transactionFailed = true; }
        });
    }

    @PluginMethod public void execute(PluginCall call) {
        dispatch(call, "execute", "TRANSACTION_FAILED", (requestedEpoch, opLease) -> {
            authorizeTransaction(call, requestedEpoch);
            if (isP7ExactIsolatedIdentity()) {
                require(ADMISSION.isStillOpenForEpoch(opLease.acquiredBarrierEpoch), "ADMISSION_CLOSED");
            }
            verifyPinnedAuthoritativeRoute();
            boolean successful = false;
            try {
                JSONObject entry = statement(call, false);
                String sql = entry.getString("sql");
                Object[] args = parameters(call, entry.getInt("arity"));
                long start = SystemClock.elapsedRealtimeNanos();
                int affected = 0;
                if ("ddl".equals(entry.getString("mode"))) {
                    require(args.length == 0, "STATEMENT_DENIED");
                    database.execSQL(sql);
                } else {
                    try (SQLiteStatement command = database.compileStatement(sql)) {
                        for (int i = 0; i < args.length; i++) bind(command, i + 1, args[i]);
                        affected = command.executeUpdateDelete();
                    }
                }
                front(requestedEpoch, "LEASE_REVOKED");
                successful = true;
                profileStatement(call, start, affected);
                return new JSObject().put("affectedRows", affected);
            } finally { if (!successful) transactionFailed = true; }
        });
    }

    // For the isolated migration only. Reuse the live transaction and existing statement whitelist.
    @PluginMethod public void executeBatch(PluginCall call) {
        dispatch(call, "executeBatch", "TRANSACTION_FAILED", (requestedEpoch, opLease) -> {
            authorizeTransaction(call, requestedEpoch);
            final int maxWrites = 64;
            final int maxTextUnits = 1024 * 1024;
            boolean successful = false;
            Map<String, SQLiteStatement> compiled = new LinkedHashMap<>();
            try {
                require(activated() && ready, "STATEMENT_DENIED");
                if (isP7ExactIsolatedIdentity()) {
                    require(ADMISSION.isStillOpenForEpoch(opLease.acquiredBarrierEpoch), "ADMISSION_CLOSED");
                }
                verifyPinnedAuthoritativeRoute();
                JSONArray statements = call.getArray("statements");
                require(statements != null && statements.length() > 0 && statements.length() <= maxWrites,
                    "STATEMENT_DENIED");
                int textUnits = 0;
                final long start = SystemClock.elapsedRealtimeNanos();
                for (int row = 0; row < statements.length(); row++) {
                    front(requestedEpoch, "LEASE_REVOKED");
                    JSONObject input = statements.getJSONObject(row);
                    String id = input.getString("statement");
                    JSONObject entry = statement(id, false);
                    require(!"ddl".equals(entry.getString("mode")), "STATEMENT_DENIED");
                    Object[] args = parameters(input.getJSONArray("parameters"), entry.getInt("arity"));
                    for (Object arg : args) {
                        if (arg instanceof String text) {
                            textUnits += text.length();
                            require(textUnits <= maxTextUnits, "STATEMENT_DENIED");
                        }
                    }
                    SQLiteStatement command = compiled.get(id);
                    if (command == null) {
                        command = database.compileStatement(entry.getString("sql"));
                        compiled.put(id, command);
                    }
                    // All placeholders are overwritten, including nulls.
                    for (int i = 0; i < args.length; i++) bind(command, i + 1, args[i]);
                    require(command.executeUpdateDelete() == 1, "TRANSACTION_FAILED");
                }
                front(requestedEpoch, "LEASE_REVOKED");
                for (SQLiteStatement command : compiled.values()) command.close();
                compiled.clear();
                profileStatement(call, start, statements.length());
                JSObject result = new JSObject().put("applied", statements.length());
                successful = true;
                return result;
            } finally {
                try {
                    // A partially applied batch is never eligible for commit.
                    for (SQLiteStatement command : compiled.values()) command.close();

                } finally {

                    if (!successful) transactionFailed = true;
                }
            }
        });
    }

    private static void bind(SQLiteStatement command, int index, Object value) {
        if (value == null) command.bindNull(index);
        else if (value instanceof String text) command.bindString(index, text);
        else if (value instanceof Integer || value instanceof Long) command.bindLong(index, ((Number) value).longValue());
        else command.bindDouble(index, ((Number) value).doubleValue());
    }

    private String scalar(String sql) {
        try (Cursor cursor = database.rawQuery(sql, new Object[0])) {
            require(cursor.moveToNext(), "INTEGRITY_FAILED");
            String result = cursor.getString(0);
            require(!cursor.moveToNext(), "INTEGRITY_FAILED");
            return result;
        }
    }

    private void noRows(String sql) {
        try (Cursor cursor = database.rawQuery(sql, new Object[0])) {
            require(!cursor.moveToNext(), "INTEGRITY_FAILED");
        }
    }

    private JSObject inspect() {
        require(transaction == null, "TRANSACTION_BUSY");
        database.beginTransactionNonExclusive();
        try {
            String cipher = scalar("PRAGMA cipher_version");
            require(cipher.startsWith("4.17.0") && "wal".equals(scalar("PRAGMA journal_mode"))
                && "2".equals(scalar("PRAGMA synchronous")) && "1".equals(scalar("PRAGMA foreign_keys"))
                && "2".equals(scalar("PRAGMA temp_store"))
                && "-2048".equals(scalar("PRAGMA cache_size")) && "1000".equals(scalar("PRAGMA wal_autocheckpoint"))
                && "5000".equals(scalar("PRAGMA busy_timeout")), "INTEGRITY_FAILED");
            noRows("PRAGMA cipher_integrity_check");
            noRows("SELECT * FROM pragma_foreign_key_check LIMIT 1");
            require("ok".equals(scalar("PRAGMA integrity_check(1)")), "INTEGRITY_FAILED");
            return new JSObject().put("cipher", cipher).put("journalMode", "wal").put("synchronous", 2)
                .put("foreignKeys", 1).put("cacheSize", -2048).put("checkpoint", 1000).put("busyTimeout", 5000);
        } finally {
            try { database.endTransaction(); }
            catch (RuntimeException failure) {
                poisoned = true;
                closeStorage();
                throw new Refusal("ROLLBACK_FAILED");
            }
        }
    }

    /** Native .p7qa diagnostic only. Caller awaits with a timeout off the main thread. */
    Future<KanataP7CapacitySnapshot.Result> observeP7Capacity() {
        var unavailable = new KanataP7CapacitySnapshot.Result(KanataP7CapacitySnapshot.State.UNAVAILABLE, null, null);
        return observeP7Readiness(unavailable, (control, source, unused) ->
                KanataP7CapacityFsSampler.observe(control, source));
    }

    /**
     * Exact .p7qa only: independent read-only open using the retained owner's own native key.
     * One bounded scalar, not authorization, key handoff, or a transferable snapshot handle.
     */
    Future<Integer> observeP7SyntheticMessageCount() {
        return observeP7Readiness(-1, (unused, source, retainedKey) -> {
            try (var readOnly = openP7SyntheticReadOnly(source, retainedKey)) {
                return countP7SyntheticMessages(readOnly.db());
            }
        });
    }

    /**
     * Three-row native turn fixture, with overflow refused rather than silently
     * saturated. Preserve the original two-row snapshot probe independently.
     */
    Future<Integer> observeP7NativeTurnFixtureMessageCount() {
        return observeP7Readiness(-1, (unused, source, retainedKey) -> {
            try (var readOnly = openP7SyntheticReadOnly(source, retainedKey);
                 var row = readOnly.db().rawQuery(
                         "SELECT count(*) FROM (SELECT 1 FROM messages LIMIT 4)", new Object[0])) {
                if (!row.moveToFirst()) return -1;
                int count = row.getInt(0);
                return count >= 0 && count <= 3 && !row.moveToNext() ? count : -1;
            }
        });
    }

    // The isolated native host must authenticate in the current foreground and
    // connection epoch. A persisted-slot observation alone is not a session.
    static final class P7ChatAuth {
        private final KanataSqlitePlugin plugin;
        private final KanataP7PersistedAuthProbe.VerifiedSlotObservation slot;
        private final long lifecycle, epoch, expires;

        private P7ChatAuth(KanataSqlitePlugin plugin,
                KanataP7PersistedAuthProbe.VerifiedSlotObservation slot, long lifecycle, long epoch, long expires) {
            this.plugin = plugin;
            this.slot = slot;
            this.lifecycle = lifecycle;
            this.epoch = epoch;
            this.expires = expires;
        }
    }

    // Native-only. Called off the UI thread; the caller owns and wipes the password.
    P7ChatAuth verifyP7SyntheticChatAuth(MainActivity host, char[] password) {
        long lifecycle = p7HostLifecycle.get(), connectionEpoch = epoch.get();
        long expires = SystemClock.elapsedRealtime() + 30_000;
        if (!p7WorkerHostCurrent(host)) return null;
        var slot = KanataP7PersistedAuthProbe.observeVerifiedSlot(host, password);
        if (slot == null) return null;
        var auth = new P7ChatAuth(this, slot, lifecycle, connectionEpoch, expires);
        return isP7ChatAuthCurrent(host, auth) ? auth : null;
    }

    private boolean isP7ChatAuthCurrent(MainActivity host, P7ChatAuth auth) {
        return auth != null && auth.plugin == this && auth.lifecycle == p7HostLifecycle.get()
                && auth.epoch == epoch.get() && SystemClock.elapsedRealtime() < auth.expires
                && p7WorkerHostCurrent(host) && auth.slot.stillCurrentFor(host)
                && auth.lifecycle == p7HostLifecycle.get() && auth.epoch == epoch.get();
    }

    /** Package-private, isolated native read fixture. Never a Settings or write grant. */
    static final class P7ChatReadScope {
        private final KanataP7CredentialBridgeAssembly.Scope owner;
        private final P7ChatAuth auth;
        private final KanataP7NativeChatCommand.Request request;
        private final long hostLifecycle;
        private final long expires;

        private P7ChatReadScope(KanataP7CredentialBridgeAssembly.Scope owner,
                P7ChatAuth auth,
                KanataP7NativeChatCommand.Request request, long hostLifecycle) {
            this.owner = owner;
            this.auth = auth;
            this.request = request;
            this.hostLifecycle = hostLifecycle;
            this.expires = SystemClock.elapsedRealtime() + 30_000;
        }
    }

    CompletableFuture<P7ChatReadScope> prepareP7SyntheticChatRead(MainActivity host,
            P7ChatAuth auth,
            KanataP7NativeChatCommand.Request request) {
        if (auth == null || request == null || request.kind() != KanataP7NativeChatCommand.Kind.READ_CONVERSATION
                || !p7WorkerHostCurrent(host)) return CompletableFuture.completedFuture(null);
        long lifecycle = p7HostLifecycle.get();
        return dispatchP7HostProof(host, null, frame -> {
            require(isP7ChatAuthCurrent(host, auth)
                    && lifecycle == p7HostLifecycle.get(), "P7_PREVIEW_REFUSED");
            var checked = KanataP7NativeChatCommand.parse(Map.of("type", "readConversation",
                    "worldId", request.worldId(), "conversationId", request.conversationId()));
            return new P7ChatReadScope(requireCurrentP7CredentialScope(frame), auth, checked, lifecycle);
        });
    }

    /**
     * Resolve a typed preview on the exact pinned worker. The durable installation
     * and HEAD are checked under the stable control lock by dispatchP7HostProof.
     * The caller cannot supply another world, conversation, SQL, or a Settings grant.
     */
    CompletableFuture<Map<String, Object>> readP7SyntheticChatPreview(MainActivity host, P7ChatReadScope lease) {
        if (lease == null || !p7WorkerHostCurrent(host)) return CompletableFuture.completedFuture(null);
        return dispatchP7HostProof(host, null, frame -> {
            requireP7ChatReadScope(host, frame, lease);
            var projected = readP7PreviewOnWorker(lease.request);
            requireP7ChatReadScope(host, frame, lease);
            return projected;
        });
    }

    private void requireP7ChatReadScope(MainActivity host, P7CredentialFrame frame, P7ChatReadScope scope)
            throws IOException {
        require(scope.hostLifecycle == p7HostLifecycle.get() && SystemClock.elapsedRealtime() < scope.expires
                && p7WorkerHostCurrent(host) && scope.owner.equals(requireCurrentP7CredentialScope(frame))
                && isP7ChatAuthCurrent(host, scope.auth), "P7_PREVIEW_REFUSED");
    }

    /** Isolated native one-shot turn capability; unlike a preview it is bound to one write command. */
    static final class P7SyntheticTurnScope {
        private final KanataP7CredentialBridgeAssembly.Scope owner;
        private final P7ChatAuth auth;
        private final KanataP7NativeTurnWrite.Turn turn;
        private final long expires = SystemClock.elapsedRealtime() + 30_000;
        private final AtomicBoolean used = new AtomicBoolean(false);
        private P7SyntheticTurnScope(KanataP7CredentialBridgeAssembly.Scope owner,
                P7ChatAuth auth, KanataP7NativeTurnWrite.Turn turn) {
            this.owner = owner; this.auth = auth; this.turn = turn;
        }
    }

    // A read of the native plan context only, pinned to the foreground Auth and current worker.
    CompletableFuture<KanataP7NativeTurnWrite.TurnContext> observeP7SyntheticTurnContext(MainActivity host,
            P7ChatAuth auth, String world, String conversation) {
        if (auth == null || !p7WorkerHostCurrent(host)) return CompletableFuture.completedFuture(null);
        return dispatchP7HostProof(host, null, frame -> KanataP7NativeTurnWrite.context(
                nativeTurnTransaction(), () -> {
                    requireCurrentP7CredentialScope(frame);
                    require(isP7ChatAuthCurrent(host, auth), "P7_NATIVE_TURN_REFUSED");
                }, world, conversation));
    }

    CompletableFuture<P7SyntheticTurnScope> prepareP7SyntheticChatTurn(MainActivity host, P7ChatAuth auth,
            KanataP7NativeTurnWrite.Turn turn) {
        if (auth == null || !p7WorkerHostCurrent(host)) return CompletableFuture.completedFuture(null);
        try { KanataP7NativeTurnWrite.validate(turn); }
        catch (IllegalArgumentException refused) { return CompletableFuture.completedFuture(null); }
        return dispatchP7HostProof(host, null, frame -> {
            require(isP7ChatAuthCurrent(host, auth), "P7_NATIVE_TURN_REFUSED");
            return new P7SyntheticTurnScope(requireCurrentP7CredentialScope(frame), auth, turn);
        });
    }

    // This private QA route cannot be invoked via Capacitor; the native auth and
    // exact live worker remain necessary. A null result is unconfirmed, not a
    // declaration that a COMMIT rolled back. The one-shot scope cannot be replayed.
    CompletableFuture<KanataP7NativeTurnWrite.Receipt> saveP7SyntheticChatTurn(MainActivity host,
            P7SyntheticTurnScope scope) {
        if (scope == null || !p7WorkerHostCurrent(host) || !scope.used.compareAndSet(false, true))
            return CompletableFuture.completedFuture(null);
        return dispatchP7HostProof(host, null, "p7-native-typed-turn", frame -> {
            KanataP7NativeTurnWrite.Guard guard = () -> {
                require(SystemClock.elapsedRealtime() < scope.expires
                        && isP7ChatAuthCurrent(host, scope.auth)
                        && scope.owner.equals(requireCurrentP7CredentialScope(frame))
                        && ADMISSION.isStillOpenForEpoch(frame.operationLease().acquiredBarrierEpoch)
                        && isP7LegacyAndRecoveryInventoryClean(getContext()), "P7_NATIVE_TURN_REFUSED");
                KanataDurableTxControl.requireNoOrdinaryEnrollmentIntent(getContext());
                var inventory = KanataDurableTxControl.inspectLegacyRestoreArtifacts(getContext());
                require(inventory.clean && !inventory.orphanOrConflict && !frame.head().blocked,
                        "P7_NATIVE_TURN_REFUSED");
                var lock = stat(new File(frame.root(), "control.lock"));
                require(lock != null && OsConstants.S_ISREG(lock.st_mode)
                        && lock.st_dev == frame.controlLockDevice() && lock.st_ino == frame.controlLockInode(),
                        "P7_NATIVE_TURN_REFUSED");
            };
            return executeP7NativeTurnTransaction(frame.operationLease(), guard, scope.turn);
        });
    }

    // Both native-only and already-open worker entry points share identical transaction semantics.
    private KanataP7NativeTurnWrite.Receipt executeP7NativeTurnTransaction(
            AdmissionManager.OperationLease lease, KanataP7NativeTurnWrite.Guard guard,
            KanataP7NativeTurnWrite.Turn turn) throws Exception {
        guard.check();
        require(transaction == null && database != null && !database.inTransaction(), "TRANSACTION_BUSY");
        var txLease = ADMISSION.tryRegisterTransactionLease("native-turn-" + UUID.randomUUID(),
                lease.acquiredBarrierEpoch);
        require(txLease != null, "ADMISSION_CLOSED");
        try {
            database.beginTransactionNonExclusive();
            boolean marked = false;
            KanataP7NativeTurnWrite.Receipt result;
            try {
                result = KanataP7NativeTurnWrite.save(nativeTurnTransaction(), guard, turn);
                guard.check();
                // The caller holds the verified stable durable control.lock
                // across this entire transaction and rechecks it before returning.
                database.setTransactionSuccessful();
                marked = true;
            } finally {
                try { database.endTransaction(); }
                catch (RuntimeException failure) {
                    if (marked) {
                        try { database.rawExecSQL("ROLLBACK"); }
                        catch (RuntimeException rollbackFailure) {
                            poisoned = true;
                            closeStorage();
                            throw new Refusal("ROLLBACK_FAILED");
                        }
                        throw new Refusal("TRANSACTION_FAILED");
                    }
                    poisoned = true;
                    closeStorage();
                    throw new Refusal("ROLLBACK_FAILED");
                }
            }
            guard.check();
            return result;
        } finally { txLease.release(); }
    }

    private KanataP7NativeTurnWrite.Transaction nativeTurnTransaction() {
        return new KanataP7NativeTurnWrite.Transaction() {
            private JSONObject entry(KanataP7NativeTurnWrite.Statement statement, boolean write, Object[] args)
                    throws Exception {
                require(statement.write == write && statement.arity == args.length, "STATEMENT_DENIED");
                var found = catalog().getJSONObject("statements").getJSONObject(statement.catalogId);
                require("business".equals(found.optString("phase"))
                        && (write ? "write" : "query").equals(found.optString("mode"))
                        && found.getInt("arity") == args.length, "STATEMENT_DENIED");
                return found;
            }
            @Override public Map<String, Object> one(KanataP7NativeTurnWrite.Statement statement,
                    Object... args) throws Exception {
                var item = entry(statement, false, args);
                // Keep all wider world identity/background and extension fields out of this projection.
                String[] fields = switch (statement) {
                    case CONVERSATION -> new String[]{"id", "world_id", "type", "revision"};
                    case STATE, LATEST -> new String[]{"id", "revision", "created_at", "status", "deleted", "sender_id"};
                    case IDENTITY -> new String[]{"table_name"};
                    case WORLD -> new String[]{"id", "identity_id", "archived"};
                    case WORLD_IDENTITY -> new String[]{"world_id", "id", "display_name"};
                    case PRIOR -> new String[]{"id", "state"};
                    case PENDING -> new String[]{"id", "deferred_message_id", "deferred_revision"};
                    default -> throw new Refusal("STATEMENT_DENIED");
                };
                try (Cursor row = database.rawQuery(item.getString("sql"), args)) {
                    if (!row.moveToNext()) return null;
                    var output = new LinkedHashMap<String, Object>();
                    for (String field : fields) {
                        int col = row.getColumnIndexOrThrow(field);
                        output.put(field, switch (row.getType(col)) {
                            case Cursor.FIELD_TYPE_NULL -> null;
                            case Cursor.FIELD_TYPE_INTEGER -> row.getLong(col);
                            case Cursor.FIELD_TYPE_STRING -> row.getString(col);
                            default -> throw new Refusal("STATEMENT_DENIED");
                        });
                    }
                    require(!row.moveToNext(), "P7_NATIVE_TURN_REFUSED");
                    return output;
                }
            }
            @Override public int execute(KanataP7NativeTurnWrite.Statement statement, Object... args) throws Exception {
                var item = entry(statement, true, args);
                try (SQLiteStatement write = database.compileStatement(item.getString("sql"))) {
                    for (int i = 0; i < args.length; i++) bind(write, i + 1, args[i]);
                    return write.executeUpdateDelete();
                }
            }
        };
    }

    private record P7ColdChatPin(String installation, String generation, long sequence, String digest, String dataset,
            File database, File envelope, StructStat lockStat, StructStat dbStat, StructStat envStat) {
        boolean sameIdentity(P7ColdChatPin other) {
            return other != null && installation.equals(other.installation) && generation.equals(other.generation)
                    && sequence == other.sequence && digest.equals(other.digest) && dataset.equals(other.dataset)
                    && database.equals(other.database) && envelope.equals(other.envelope)
                    && sameP7FileIdentity(lockStat, other.lockStat)
                    && sameP7FileIdentity(dbStat, other.dbStat) && sameP7FileSnapshot(envStat, other.envStat);
        }

        boolean same(P7ColdChatPin other) {
            return sameIdentity(other) && sameP7FileSnapshot(dbStat, other.dbStat);
        }
    }

    private P7ColdChatPin captureClosedP7ChatPin(File root, KanataDurableTxControl.AuthoritativeState state)
            throws Exception {
        if (!isP7LegacyAndRecoveryInventoryClean(getContext()) || !state.initialized || state.blocked
                || state.installation == null || state.headRecord == null) return null;
        var head = state.headRecord;
        if (!evaluateP7AdmissionDecision(root, state, head.activeGenerationId).open) return null;
        var target = resolveStorageTarget(false, state);
        if (!target.authoritative() || !p7RotationDbHasNoJournal(target.db())) return null;
        File envelope = target.env().getBaseFile();
        StructStat lock = stat(new File(root, "control.lock")), db = stat(target.db()), env = stat(envelope);
        if (lock == null || db == null || env == null || !OsConstants.S_ISREG(lock.st_mode)
                || !OsConstants.S_ISREG(db.st_mode) || !OsConstants.S_ISREG(env.st_mode)
                || db.st_size <= 0 || db.st_size > 64L * 1024 * 1024) return null;
        var registered = head.targetGeneration;
        if (registered == null || registered.absent || !head.activeGenerationId.equals(registered.generationId)) {
            registered = head.previousGeneration;
        }
        if (registered == null || registered.absent || !head.activeGenerationId.equals(registered.generationId)
                || registered.datasetIdentity.isEmpty() || env.st_size <= 0 || env.st_size > 65536
                || !registered.envelopeSha256Hex.equals(KanataDurableTxControl.sha256FileHex(envelope))
                || !sameP7FileSnapshot(env, stat(envelope))) return null;
        return new P7ColdChatPin(state.installation.installationId, head.activeGenerationId, head.sequence,
                head.recordDigest, registered.datasetIdentity, target.db(), envelope, lock, db, env);
    }

    private boolean p7ColdChatStillIdle(MainActivity host, P7ChatAuth auth, AdmissionManager.OperationLease lease) {
        return isP7ChatAuthCurrent(host, auth) && !poisoned && lease != null && !lease.isReleased()
                && ADMISSION.isStillOpenForEpoch(lease.acquiredBarrierEpoch)
                && ADMISSION.getActiveConnectionCount() == 0 && ADMISSION.getActiveOperationCount() == 1
                && database == null && owner == null && challenge == null && !ready;
    }

    // Native-only read of a bounded, disposable image of the exact closed active QA generation.
    // No Web unlock, live connection or session is created. The source is opened O_RDONLY.
    CompletableFuture<Map<String, Object>> readP7SyntheticColdChat(MainActivity host, char[] password,
            KanataP7NativeChatCommand.Request request) {
        return readP7SyntheticColdChat(host, password, request, false);
    }

    CompletableFuture<Map<String, Object>> readP7SyntheticColdWorker(MainActivity host, char[] password,
            KanataP7NativeChatCommand.Request request) {
        return readP7SyntheticColdChat(host, password, request, true);
    }

    private CompletableFuture<Map<String, Object>> readP7SyntheticColdChat(MainActivity host, char[] password,
            KanataP7NativeChatCommand.Request request, boolean openWorker) {
        if (!p7WorkerHostCurrent(host) || password == null || password.length < 4 || password.length > 1024
                || request == null || request.kind() != KanataP7NativeChatCommand.Kind.READ_CONVERSATION) {
            return CompletableFuture.completedFuture(null);
        }
        long requestedEpoch = epoch.get(), requestedLifecycle = p7HostLifecycle.get();
        char[] owned = password.clone();
        var answer = new CompletableFuture<Map<String, Object>>();
        try {
            worker.execute(() -> {
                Map<String, Object> result = null;
                AdmissionManager.OperationLease lease = null;
                File scratch = null;
                P7ChatAuth finalAuth = null;
                try {
                    if (answer.isCancelled() || requestedEpoch != epoch.get()
                            || requestedLifecycle != p7HostLifecycle.get()) return;
                    var auth = verifyP7SyntheticChatAuth(host, owned);
                    if (auth == null) return;
                    finalAuth = auth;
                    var root = KanataDurableTxControl.effectiveControlRoot(getContext());
                    var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
                    if (!OsConstants.S_ISREG(mode(new File(root, "control.lock")))) return;
                    lease = ADMISSION.tryAcquireOperationLease(getContext(), "p7-close-image-preview");
                    if (!p7ColdChatStillIdle(host, auth, lease)) return;
                    var pin = KanataDurableTxControl.observeExistingUnderControlLock(getContext(), root, keys,
                            state -> captureClosedP7ChatPin(root, state), (P7ColdChatPin) null);
                    if (pin == null) return;
                    var header = KanataKeyEnvelope.readHeader(new AtomicFile(pin.envelope()));
                    if (openWorker) {
                        // Neither a detached proof nor a Web-supplied identity can enter this branch.
                        byte[] kek = KanataP7NativeCredentialKdf.derive(owned, header.getString("salt"));
                        final var currentLease = lease;
                        try {
                            if (answer.isCancelled() || !p7ColdChatStillIdle(host, auth, currentLease)) return;
                            result = KanataDurableTxControl.observeExistingUnderControlLock(getContext(), root, keys,
                                    state -> answer.isCancelled() ? null
                                            : readP7NativeWorkerUnderPin(host, auth, currentLease, pin, root, state,
                                                    header, kek, request), (Map<String, Object>) null);
                            if (!p7ColdChatStillIdle(host, auth, lease)) result = null;
                        } finally {
                            Arrays.fill(kek, (byte) 0);
                        }
                        return;
                    }
                    var ownedScratch = new File(getContext().getCacheDir(), "kanata-p7-cold-" + UUID.randomUUID());
                    if (!ownedScratch.mkdir()) return;
                    scratch = ownedScratch;
                    var copy = new File(ownedScratch, "kanata.db");
                    final var currentLease = lease;
                    try (var key = KanataP7NativeReadOnlyOpenKey.deriveOutsideLock(owned, header)) {
                        boolean copied = KanataDurableTxControl.observeExistingUnderControlLock(getContext(), root, keys,
                                state -> !answer.isCancelled() && p7ColdChatStillIdle(host, auth, currentLease)
                                        && pin.same(captureClosedP7ChatPin(root, state))
                                        && copyP7ColdImage(pin, copy)
                                        && pin.same(captureClosedP7ChatPin(root, state)), false);
                        if (!copied || answer.isCancelled() || !p7ColdChatStillIdle(host, auth, lease)) return;
                        Map<String, Object> preview;
                        try (var db = key.openPinnedReadOnly(copy);
                             var application = db.rawQuery("PRAGMA application_id", new Object[0]);
                             var schema = db.rawQuery("PRAGMA user_version", new Object[0]);
                             var dataset = db.rawQuery("SELECT user_id FROM dataset_metadata WHERE singleton=1", new Object[0]);
                             var pageCheck = db.rawQuery("PRAGMA cipher_integrity_check", new Object[0]);
                             var structure = db.rawQuery("PRAGMA quick_check(1)", new Object[0])) {
                            if (!application.moveToFirst() || application.getInt(0) != catalog().getInt("applicationId")
                                    || !schema.moveToFirst() || schema.getInt(0) != catalog().getInt("version")
                                    || !dataset.moveToFirst() || !pin.dataset().equals(dataset.getString(0)) || dataset.moveToNext()
                                    || pageCheck.moveToFirst() || !structure.moveToFirst()
                                    || !"ok".equals(structure.getString(0)) || structure.moveToNext()) return;
                            var checked = KanataP7NativeChatCommand.parse(Map.of("type", "readConversation",
                                    "worldId", request.worldId(), "conversationId", request.conversationId()));
                            preview = readP7PreviewFromBusinessDatabase(db, checked);
                        }
                        boolean current = KanataDurableTxControl.observeExistingUnderControlLock(getContext(), root, keys,
                                state -> p7ColdChatStillIdle(host, auth, currentLease)
                                        && pin.same(captureClosedP7ChatPin(root, state)), false);
                        if (current && p7ColdChatStillIdle(host, auth, lease)) result = preview;
                    }
                } catch (Exception | LinkageError refused) {
                    // Fixed refusal only. No path, storage key, or partial preview crosses this boundary.
                    result = null;
                } finally {
                    try {
                        deleteDirRecursiveQuiet(scratch);
                        if (scratch != null && scratch.exists()) result = null;
                    } catch (RuntimeException refused) {
                        result = null;
                    } finally {
                        Arrays.fill(owned, '\0');
                        if (lease != null) lease.release();
                    }
                    // A canceled call never hands back results. Re-check the original live
                    // Auth observation after cleanup (not just its foreground epoch).
                    if (result != null && (answer.isCancelled() || requestedEpoch != epoch.get()
                            || requestedLifecycle != p7HostLifecycle.get() || !isP7ChatAuthCurrent(host, finalAuth))) {
                        result = null;
                    }
                    answer.complete(result);
                }
            });
        } catch (RejectedExecutionException refused) {
            Arrays.fill(owned, '\0');
            answer.complete(null);
        }
        return answer;
    }

    // Execute an actual worker open/read/close under the verified existing control lock.
    // The worker's Web owner stays null throughout; no JS request or lease can be used here.
    // SQLite may update its ordinary journal/header as part of a normal connection open/close;
    // no business data is inserted or modified.
    private Map<String, Object> readP7NativeWorkerUnderPin(MainActivity host, P7ChatAuth auth,
            AdmissionManager.OperationLease lease, P7ColdChatPin pin, File root,
            KanataDurableTxControl.AuthoritativeState state, JSONObject header, byte[] kek,
            KanataP7NativeChatCommand.Request request) throws Exception {
        if (!p7ColdChatStillIdle(host, auth, lease) || !pin.same(captureClosedP7ChatPin(root, state))) return null;
        var target = resolveStorageTarget(false, state);
        if (!target.authoritative() || !target.db().equals(pin.database()) || !target.env().getBaseFile().equals(pin.envelope()))
            return null;
        Map<String, Object> preview;
        try {
            openVerifiedStorage(header, false, target, auth.epoch, lease, kek);
            finishVerifiedWorkerOpen(auth.epoch, lease);
            require(owner == null && ready && connectionLease != null && !connectionLease.isReleased()
                    && ADMISSION.getActiveConnectionCount() == 1 && ADMISSION.getActiveOperationCount() == 1
                    && isP7ChatAuthCurrent(host, auth), "P7_PREVIEW_REFUSED");
            try (var dataset = database.rawQuery("SELECT user_id FROM dataset_metadata WHERE singleton=1", new Object[0])) {
                require(dataset.moveToFirst() && pin.dataset().equals(dataset.getString(0)) && !dataset.moveToNext(),
                        "P7_PREVIEW_REFUSED");
            }
            var checked = KanataP7NativeChatCommand.parse(Map.of("type", "readConversation",
                    "worldId", request.worldId(), "conversationId", request.conversationId()));
            preview = readP7PreviewOnWorker(checked);
            require(owner == null && isP7ChatAuthCurrent(host, auth)
                    && ADMISSION.isStillOpenForEpoch(lease.acquiredBarrierEpoch), "P7_PREVIEW_REFUSED");
            verifyPinnedAuthoritativeRoute();
        } finally {
            closeStorage();
        }
        // Re-read the control record after the actual close; retain file identity rather than
        // pre-open ctime, because the normal SQLite open/close may update the journal header.
        var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        var after = KanataDurableTxControl.probe(getContext(), root, keys, KanataDurableTxControl.FaultInjector.NONE);
        return p7ColdChatStillIdle(host, auth, lease) && pin.sameIdentity(captureClosedP7ChatPin(root, after))
                ? preview : null;
    }

    private final AtomicBoolean p7NativeColdPromptPending = new AtomicBoolean();

    /** Unregistered native UI boundary. The renderer never receives a password or a write lease. */
    android.app.AlertDialog promptP7SyntheticColdTurn(MainActivity host, KanataP7NativeTurnWrite.Turn turn,
            java.util.function.Consumer<KanataP7NativeTurnWrite.Receipt> onResult) {
        java.util.Objects.requireNonNull(onResult);
        if (Looper.myLooper() != Looper.getMainLooper() || !p7WorkerHostCurrent(host)
                || !host.getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
            onResult.accept(null);
            return null;
        }
        try { KanataP7NativeTurnWrite.validate(turn); }
        catch (IllegalArgumentException refused) { onResult.accept(null); return null; }
        if (!p7NativeColdPromptPending.compareAndSet(false, true)) {
            onResult.accept(null);
            return null;
        }
        long lifecycle = p7HostLifecycle.get(), requestedEpoch = epoch.get();
        var done = new AtomicBoolean();
        java.util.function.Consumer<KanataP7NativeTurnWrite.Receipt> finish = receipt -> {
            if (!done.compareAndSet(false, true)) return;
            host.runOnUiThread(() -> {
                p7NativeColdPromptPending.set(false);
                boolean current = p7WorkerHostCurrent(host) && lifecycle == p7HostLifecycle.get()
                        && requestedEpoch == epoch.get()
                        && host.getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED);
                onResult.accept(current ? receipt : null);
            });
        };
        try {
            return KanataNativePasswordDialog.show(host, "验证主密码并保存消息", borrowed -> {
                if (lifecycle != p7HostLifecycle.get() || requestedEpoch != epoch.get()
                        || !p7WorkerHostCurrent(host)
                        || !host.getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                    finish.accept(null);
                    return;
                }
                // save clones the borrowed password before returning; dialog wipes the original.
                saveP7SyntheticColdTurn(host, borrowed, turn)
                        .whenComplete((receipt, error) -> finish.accept(error == null ? receipt : null));
            }, () -> finish.accept(null));
        } catch (RuntimeException refused) {
            finish.accept(null);
            return null;
        }
    }

    // Exact isolated native-only operation: authenticated existing worker, no Web
    // owner, no create path, not a bridge method. Unknown commit outcome is not retry authority.
    CompletableFuture<KanataP7NativeTurnWrite.Receipt> saveP7SyntheticColdTurn(
            MainActivity host, char[] password, KanataP7NativeTurnWrite.Turn turn) {
        if (!p7WorkerHostCurrent(host) || password == null || password.length < 4 || password.length > 1024)
            return CompletableFuture.completedFuture(null);
        try { KanataP7NativeTurnWrite.validate(turn); }
        catch (IllegalArgumentException refused) { return CompletableFuture.completedFuture(null); }
        long requestedEpoch = epoch.get(), lifecycle = p7HostLifecycle.get();
        char[] owned = password.clone();
        var answer = new CompletableFuture<KanataP7NativeTurnWrite.Receipt>();
        try {
            worker.execute(() -> {
                AdmissionManager.OperationLease lease = null;
                P7ChatAuth auth = null;
                KanataP7NativeTurnWrite.Receipt result = null;
                try {
                    if (answer.isCancelled() || requestedEpoch != epoch.get() || lifecycle != p7HostLifecycle.get()) return;
                    auth = verifyP7SyntheticChatAuth(host, owned);
                    if (auth == null) return;
                    var root = KanataDurableTxControl.effectiveControlRoot(getContext());
                    var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
                    lease = ADMISSION.tryAcquireOperationLease(getContext(), "p7-native-cold-turn");
                    if (!p7ColdChatStillIdle(host, auth, lease)) return;
                    // Initial observation is strictly read-only. Writer admission and mutation
                    // use a separately acquired existing stable control.lock below.
                    var pin = KanataDurableTxControl.observeExistingUnderControlLock(getContext(), root, keys,
                            state -> captureClosedP7ChatPin(root, state), (P7ColdChatPin) null);
                    if (pin == null) return;
                    var header = KanataKeyEnvelope.readHeader(new AtomicFile(pin.envelope()));
                    byte[] kek = KanataP7NativeCredentialKdf.derive(owned, header.getString("salt"));
                    try {
                        if (answer.isCancelled() || !p7ColdChatStillIdle(host, auth, lease)) return;
                        result = writeP7NativeColdTurnUnderLock(host, auth, lease, pin, root, header, kek, turn, answer);
                    } finally { Arrays.fill(kek, (byte) 0); }
                } catch (Exception | LinkageError refused) {
                    result = null;
                } finally {
                    Arrays.fill(owned, '\0');
                    if (lease != null) lease.release();
                    if (result != null && (answer.isCancelled() || requestedEpoch != epoch.get()
                            || lifecycle != p7HostLifecycle.get() || !isP7ChatAuthCurrent(host, auth))) result = null;
                    answer.complete(result);
                }
            });
        } catch (RejectedExecutionException refused) {
            Arrays.fill(owned, '\0');
            answer.complete(null);
        }
        return answer;
    }

    private KanataP7NativeTurnWrite.Receipt writeP7NativeColdTurnUnderLock(MainActivity host,
            P7ChatAuth auth, AdmissionManager.OperationLease lease, P7ColdChatPin pin, File root,
            JSONObject header, byte[] kek, KanataP7NativeTurnWrite.Turn turn,
            CompletableFuture<?> answer) throws Exception {
        var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        var faults = KanataDurableTxControl.FaultInjector.NONE;
        try (var lock = KanataDurableTxControl.acquireExistingControlLock(root)) {
            if (answer.isCancelled() || !p7ColdChatStillIdle(host, auth, lease)
                    || lock.dev != pin.lockStat().st_dev || lock.ino != pin.lockStat().st_ino) return null;
            var state = KanataDurableTxControl.probe(getContext(), root, keys, faults);
            if (!pin.same(captureClosedP7ChatPin(root, state))) return null;
            KanataDurableTxControl.requireNoOrdinaryEnrollmentIntent(getContext());
            var target = resolveStorageTarget(false, state);
            if (!target.authoritative() || !target.db().equals(pin.database())
                    || !target.env().getBaseFile().equals(pin.envelope())) return null;
            KanataP7NativeTurnWrite.Receipt result;
            try {
                openVerifiedStorage(header, false, target, auth.epoch, lease, kek);
                finishVerifiedWorkerOpen(auth.epoch, lease);
                var guard = (KanataP7NativeTurnWrite.Guard) () -> {
                    require(!answer.isCancelled() && !poisoned && ready && owner == null && challenge == null
                            && activeTarget == target && database != null
                            && connectionLease != null && !connectionLease.isReleased()
                            && Thread.currentThread() == p7VerifiedConnectionThread
                            && ADMISSION.getActiveConnectionCount() == 1 && ADMISSION.getActiveOperationCount() == 1
                            && ADMISSION.isStillOpenForEpoch(lease.acquiredBarrierEpoch)
                            && isP7ChatAuthCurrent(host, auth)
                            && isP7LegacyAndRecoveryInventoryClean(getContext()), "P7_NATIVE_TURN_REFUSED");
                    KanataDurableTxControl.requireNoOrdinaryEnrollmentIntent(getContext());
                    var inventory = KanataDurableTxControl.inspectLegacyRestoreArtifacts(getContext());
                    require(inventory.clean && !inventory.orphanOrConflict && !state.blocked,
                            "P7_NATIVE_TURN_REFUSED");
                    require(sameP7FileIdentity(pin.lockStat(), stat(new File(root, "control.lock")))
                            && sameP7FileIdentity(pin.dbStat(), stat(pin.database()))
                            && sameP7FileSnapshot(pin.envStat(), stat(pin.envelope())), "P7_NATIVE_TURN_REFUSED");
                };
                guard.check();
                try (var dataset = database.rawQuery("SELECT user_id FROM dataset_metadata WHERE singleton=1", new Object[0])) {
                    require(dataset.moveToFirst() && pin.dataset().equals(dataset.getString(0)) && !dataset.moveToNext(),
                            "P7_NATIVE_TURN_REFUSED");
                }
                result = executeP7NativeTurnTransaction(lease, guard, turn);
                verifyPinnedAuthoritativeRoute();
            } finally {
                closeStorage();
            }
            var after = KanataDurableTxControl.probe(getContext(), root, keys, faults);
            return p7ColdChatStillIdle(host, auth, lease) && pin.sameIdentity(captureClosedP7ChatPin(root, after))
                    ? result : null;
        }
    }

    private static boolean copyP7ColdImage(P7ColdChatPin pin, File copy) throws Exception {
        var fd = Os.open(pin.database().getPath(), OsConstants.O_RDONLY | OsConstants.O_NOFOLLOW, 0);
        try (var input = new FileInputStream(fd); var output = new FileOutputStream(copy)) {
            if (!sameP7FileSnapshot(pin.dbStat(), Os.fstat(fd))) return false;
            byte[] buffer = new byte[16384];
            long remaining = pin.dbStat().st_size;
            while (remaining > 0) {
                int count = input.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                if (count <= 0) return false;
                output.write(buffer, 0, count);
                remaining -= count;
            }
            return input.read() == -1 && sameP7FileSnapshot(pin.dbStat(), Os.fstat(fd));
        }
    }

    private Map<String, Object> readP7PreviewOnWorker(KanataP7NativeChatCommand.Request checked) throws Exception {
        require(ready && database != null, "P7_PREVIEW_REFUSED");
        return readP7PreviewFromBusinessDatabase(database, checked);
    }

    private Map<String, Object> readP7PreviewFromBusinessDatabase(SQLiteDatabase readDb,
            KanataP7NativeChatCommand.Request checked) throws Exception {
        // Fixed catalog ID of messageQueries.recentTranscript, not caller-supplied SQL.
        var query = catalog().getJSONObject("statements")
                .getJSONObject("9467aa84265e5ef2202eaed8462887bac4fa20cd8ada2a809b804b0d9d15410e");
        require("business".equals(query.optString("phase")) && "query".equals(query.optString("mode"))
                && query.getInt("arity") == 3, "P7_PREVIEW_REFUSED");
        var rows = new ArrayList<KanataP7NativeChatReadReply.VisibleRow>();
        try (var cursor = readDb.rawQuery(query.getString("sql"),
                new Object[] {checked.worldId(), checked.conversationId(), 51})) {
            int world = cursor.getColumnIndexOrThrow("world_id");
            int conversation = cursor.getColumnIndexOrThrow("conversation_id");
            int id = cursor.getColumnIndexOrThrow("id");
            int role = cursor.getColumnIndexOrThrow("role");
            int deleted = cursor.getColumnIndexOrThrow("deleted");
            int text = cursor.getColumnIndexOrThrow("content");
            int clipped = cursor.getColumnIndexOrThrow("content_chunked");
            while (cursor.moveToNext()) {
                require(rows.size() < 51, "P7_PREVIEW_REFUSED");
                boolean redacted = cursor.getInt(deleted) != 0;
                rows.add(new KanataP7NativeChatReadReply.VisibleRow(cursor.getString(world),
                        cursor.getString(conversation), cursor.getString(id), cursor.getString(role),
                        redacted ? "（已删除的原始记录）" : cursor.getString(text),
                        !redacted && cursor.getInt(clipped) != 0));
            }
        }
        return KanataP7NativeChatReadReply.project(checked, rows);
    }

    // Opaque lifecycle receipt for the isolated instrumentation only; it contains no data,
    // native pointer, path, or action authority. No method in this section is a PluginMethod.
    enum P7SnapshotClose { STORAGE_CLOSED, EXPIRED, REFUSED, CLOSE_FAILED }
    static final class P7SyntheticSnapshotToken {
        private final CompletableFuture<P7SnapshotClose> closed = new CompletableFuture<>();
        P7SnapshotClose awaitClosed(long timeout, TimeUnit unit) throws Exception {
            return closed.get(timeout, unit);
        }
    }
    @FunctionalInterface
    interface P7SyntheticBeginDeferred { void begin(SQLiteDatabase db); }
    private record P7SyntheticSnapshot(P7SyntheticSnapshotToken token, P7SyntheticReader reader,
            Owner owner, AdmissionManager.ConnectionLease connection, StorageTarget target,
            long epoch, long deadline, Handler handler, Runnable expire) {}

    Future<P7SyntheticSnapshotToken> pinP7SyntheticSnapshot(P7SyntheticBeginDeferred beginDeferred) {
        return observeP7Readiness(null, (unused, source, retainedKey) -> {
            if (p7SyntheticSnapshot != null) return null;
            P7SyntheticReader reader = openP7SyntheticReadOnly(source, retainedKey);
            boolean kept = false;
            try {
                require(reader.db().isReadOnly(), "P7_SNAPSHOT_REFUSED");
                // The API-34 QA-only AAR session adapter lives outside production sources.
                // Only the independent readonly handle ever reaches it, not key or writer.
                beginDeferred.begin(reader.db());
                require(reader.db().inTransaction() && countP7SyntheticMessages(reader.db()) == 0, "P7_SNAPSHOT_REFUSED");
                var token = new P7SyntheticSnapshotToken();
                long duration = 30_000L; // Diagnostic bound, NOT a release/export lifetime.
                long deadline = SystemClock.elapsedRealtime() + duration;
                var handler = new Handler(Looper.getMainLooper());
                Runnable expire = () -> {
                    try {
                        worker.execute(() -> dropP7SyntheticSnapshot(token, P7SnapshotClose.EXPIRED));
                    } catch (RejectedExecutionException ignored) {
                        // onDestroy already queues its final close before shutting down the worker.
                    }
                };
                require(handler.postDelayed(expire, duration), "P7_SNAPSHOT_REFUSED");
                p7SyntheticSnapshot = new P7SyntheticSnapshot(token, reader, owner, connectionLease,
                        activeTarget, epoch.get(), deadline, handler, expire);
                kept = true;
                return token;
            } finally {
                if (!kept && !closeP7SyntheticReader(reader)) poisoned = true;
            }
        });
    }

    Future<Integer> readP7SyntheticSnapshot(P7SyntheticSnapshotToken token) {
        return observeP7Readiness(-1, (unused, source, retainedKey) -> {
            var pin = p7SyntheticSnapshot;
            if (pin == null || token == null || token != pin.token()) return -1;
            if (pin.epoch() != epoch.get() || pin.owner() != owner
                    || pin.connection() != connectionLease || pin.target() != activeTarget
                    || SystemClock.elapsedRealtime() > pin.deadline()) {
                dropP7SyntheticSnapshot(token, P7SnapshotClose.REFUSED);
                return -1;
            }
            return countP7SyntheticMessages(pin.reader().db());
        });
    }

    private void dropP7SyntheticSnapshot(P7SyntheticSnapshotToken token, P7SnapshotClose reason) {
        if (p7SyntheticSnapshot != null && p7SyntheticSnapshot.token() == token && !closeP7SyntheticSnapshot(reason)) {
            poisoned = true;
        }
    }

    private boolean closeP7SyntheticSnapshot(P7SnapshotClose reason) {
        var pin = p7SyntheticSnapshot;
        if (pin == null) return true;
        p7SyntheticSnapshot = null;
        pin.handler().removeCallbacks(pin.expire());
        boolean closed = closeP7SyntheticReader(pin.reader());
        pin.token().closed.complete(closed ? reason : P7SnapshotClose.CLOSE_FAILED);
        return closed;
    }

    private static boolean closeP7SyntheticReader(P7SyntheticReader reader) {
        try {
            reader.close();
            return true;
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    private record P7SyntheticReader(SQLiteDatabase db, byte[] localKey) implements AutoCloseable {
        @Override public void close() {
            try {
                if (db.inTransaction()) db.endTransaction();
            } finally {
                try { db.close(); }
                finally { Arrays.fill(localKey, (byte) 0); }
            }
        }
    }

    private static P7SyntheticReader openP7SyntheticReadOnly(File source, byte[] retainedKey) {
        var flags = SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS;
        // Keep an independent disposable buffer on the worker until the reader is closed.
        var readKey = retainedKey.clone();
        boolean opened = false;
        try {
            var reader = new P7SyntheticReader(
                    SQLiteDatabase.openDatabase(source.getPath(), readKey, null, flags, (db, error) -> {}, null), readKey);
            opened = true;
            return reader;
        } finally {
            if (!opened) Arrays.fill(readKey, (byte) 0);
        }
    }

    private static int countP7SyntheticMessages(SQLiteDatabase readOnly) {
        try (var row = readOnly.rawQuery("SELECT count(*) FROM (SELECT 1 FROM messages LIMIT 2)", new Object[0])) {
            if (!row.moveToFirst()) return -1;
            int count = row.getInt(0);
            return count >= 0 && count <= 2 && !row.moveToNext() ? count : -1;
        }
    }

    @FunctionalInterface
    private interface P7ReadinessRead<T> { T read(File controlRoot, File source, byte[] retainedKey); }

    // Reuse the exact nonoverlap guard only for short read-only QA calls. No operation
    // is retained after completion or across a separate UI write.
    private <T> Future<T> observeP7Readiness(T unavailable, P7ReadinessRead<T> observation) {
        if (!isP7ExactIsolatedIdentity() || !foreground) return CompletableFuture.completedFuture(unavailable);
        long requestedEpoch = epoch.get();
        long deadline = SystemClock.elapsedRealtime() + 2000L;
        var loan = ADMISSION.tryBorrowCapacityObservation();
        if (loan == null) return CompletableFuture.completedFuture(unavailable);
        var answer = new CompletableFuture<T>();
        try {
            worker.execute(() -> {
                var result = unavailable;
                try {
                    var retainedOwner = owner;
                    var retainedConnection = connectionLease;
                    var retainedTarget = activeTarget;
                    var retainedDatabase = database;
                    var retainedKey = rawKey;
                    var retainedCatalog = catalog; // Only the catalog already used by completeOpen.
                    java.util.function.BooleanSupplier current = () ->
                            !answer.isCancelled() && SystemClock.elapsedRealtime() <= deadline
                            && isP7ExactIsolatedIdentity() && Thread.currentThread() == p7VerifiedConnectionThread
                            && foreground && epoch.get() == requestedEpoch && ready && !creating && !poisoned
                            && transaction == null && transactionLease == null && !transactionFailed
                            && challenge == null && p7CredentialFrame == null
                            && retainedOwner != null && owner == retainedOwner && owner.epoch() == requestedEpoch
                            && connectionLease == retainedConnection && ADMISSION.retainsCapacityObservation(loan, retainedConnection)
                            && retainedDatabase != null && retainedDatabase == database && retainedDatabase.isOpen()
                            && retainedKey != null && retainedKey == rawKey
                            && retainedCatalog != null && retainedCatalog == catalog
                            && retainedTarget != null && retainedTarget == activeTarget && retainedTarget.authoritative()
                            && foreground && epoch.get() == requestedEpoch;
                    if (current.getAsBoolean()) {
                        // Existing generation route from normal completeOpen only; no new authoritative proof.
                        var generation = retainedTarget.rootDir();
                        var generations = generation.getParentFile();
                        var control = generations == null ? null : generations.getParentFile();
                        if (control != null && "generations".equals(generations.getName())
                                && generation.getName().equals(retainedTarget.activeGenerationId())
                                && new File(generation, "kanata.db").equals(retainedTarget.db())) {
                            T observed = observation.read(control, retainedTarget.db(), retainedKey);
                            if (current.getAsBoolean()) result = observed;
                            else if (observed instanceof P7SyntheticSnapshotToken token) {
                                dropP7SyntheticSnapshot(token, P7SnapshotClose.REFUSED);
                            }
                        }
                    }
                } catch (RuntimeException | LinkageError refused) {
                    // Fail closed without returning exception details or file identities.
                } finally {
                    loan.release();
                }
                answer.complete(result);
            });
        } catch (RejectedExecutionException refused) {
            loan.release();
            answer.complete(unavailable);
        }
        return answer;
    }

    @PluginMethod public void health(PluginCall call) {
        dispatch(call, "health", "INTEGRITY_FAILED", (requestedEpoch, opLease) -> {
            authorize(call, requestedEpoch);
            if (isP7ExactIsolatedIdentity()) {
                require(ADMISSION.isStillOpenForEpoch(opLease.acquiredBarrierEpoch), "ADMISSION_CLOSED");
                require(activeTarget != null && activeTarget.authoritative(), "STATE_UNKNOWN");
            }
            JSObject health = inspect();
            front(requestedEpoch, "LEASE_REVOKED");
            return health;
        });
    }

    private record P7CredentialFrame(File root, KanataDurableTxControl.AuthoritativeState head,
            KanataP7ConnectionOwnerPin pin, long epoch, AdmissionManager.OperationLease operationLease,
            boolean cleanRoute, long controlLockDevice, long controlLockInode) {}

    @FunctionalInterface
    private interface P7CredentialWork<T> {
        T run(P7CredentialFrame frame) throws Exception;
    }

    private KanataP7CredentialBridgeAssembly.Scope requireCurrentP7CredentialScope(P7CredentialFrame frame)
            throws IOException {
        require(frame != null && p7ConnectionOwner.get() == frame.pin(), "LEASE_REVOKED");
        var scope = frame.pin().requireCurrent(true,
                p7OwnerLiveUnderVerifiedLock(frame.epoch(), frame.operationLease(), frame.cleanRoute(),
                        frame.controlLockDevice(), frame.controlLockInode()), frame.head());
        return new KanataP7CredentialBridgeAssembly.Scope(scope.ownerId(), scope.sessionRevision(),
                scope.connectionLeaseId(), scope.lifecycleEpoch(), scope.admissionEpoch());
    }

    /**
     * The adapter uses the single, already-held native lock. It is not a second control probe
     * and it cannot use a caller-supplied owner, synthetic verifier or legacy storage.
     */
    private KanataP7CredentialBridgeAssembly p7CredentialExchangeUnderVerifiedWorkerLock() {
        require(p7CredentialFrame != null, "P7_ACTIVE_CREDENTIAL_REJECTED");
        if (p7CredentialAssembly == null) {
            p7CredentialAssembly = new KanataP7CredentialBridgeAssembly(
                    new KanataP7CredentialBridgeAssembly.NativeGuard() {
                        @Override public KanataP7CredentialBridgeAssembly.Scope requireCurrent() throws IOException {
                            return requireCurrentP7CredentialScope(p7CredentialFrame);
                        }
                        @Override public boolean routeAndInventoryVerified(File root,
                                KanataDurableTxControl.AuthoritativeState state) {
                            var frame = p7CredentialFrame;
                            return frame != null && frame.cleanRoute() && frame.root().equals(root)
                                    && frame.head() == state;
                        }
                    },
                    new KanataP7CredentialBridgeAssembly.Authority() {
                        @Override public <T> T readLocked(KanataP7CredentialBridgeAssembly.LockedWork<T> work)
                                throws Exception {
                            var frame = p7CredentialFrame;
                            requireCurrentP7CredentialScope(frame);
                            return work.run(frame.root(), frame.head());
                        }
                    }, SystemClock::elapsedRealtime);
        }
        return p7CredentialAssembly;
    }

    /** Exact synthetic native host only. Never registered, never a write or release capability. */
    CompletableFuture<KanataP7CredentialBridgeAssembly.Offer> beginP7HostReauthentication(MainActivity host) {
        return beginP7HostProofForPurpose(host, "rotation-prepare");
    }

    CompletableFuture<KanataP7CredentialBridgeAssembly.Offer> beginP7HostRestoreReviewProof(MainActivity host) {
        return beginP7HostProofForPurpose(host, "restore-prepare");
    }

    private CompletableFuture<KanataP7CredentialBridgeAssembly.Offer> beginP7HostProofForPurpose(
            MainActivity host, String purpose) {
        return dispatchP7HostProof(host, null, frame -> {
            var binding = frame.pin().describe(true,
                    p7OwnerLiveUnderVerifiedLock(frame.epoch(), frame.operationLease(), frame.cleanRoute(),
                            frame.controlLockDevice(), frame.controlLockInode()),
                    frame.head(), purpose);
            var request = new KanataP7CredentialBridgeAssembly.Request(
                    KanataP7CredentialBridgeAssembly.PROTOCOL, UUID.randomUUID().toString(), binding);
            return p7CredentialExchangeUnderVerifiedWorkerLock().beginCurrentCredentialProof(request);
        });
    }

    CompletableFuture<Boolean> finishP7HostReauthentication(
            MainActivity host, KanataP7CredentialBridgeAssembly.Offer offer, byte[] candidate,
            KanataP7PersistedAuthProbe.VerifiedSlotObservation auth) {
        if (!hasP7ProofPurpose(offer, "rotation-prepare") || auth == null
                || candidate == null || candidate.length != 32) {
            return CompletableFuture.completedFuture(false);
        }
        byte[] ownedCandidate = candidate.clone();
        return dispatchP7HostProof(host, ownedCandidate, ignored ->
                auth.stillCurrentFor(host)
                && p7CredentialExchangeUnderVerifiedWorkerLock().verifyNativeCurrentCredentialProof(
                        offer.request(), offer.challengeId(), ownedCandidate).verified()
                && auth.stillCurrentFor(host)).thenApply(Boolean.TRUE::equals);
    }

    private static boolean hasP7ProofPurpose(KanataP7CredentialBridgeAssembly.Offer offer, String purpose) {
        return offer != null && offer.request() != null && offer.request().binding() != null
                && purpose.equals(offer.request().binding().purpose());
    }

    /** Used only by the same isolated native worker. Neither a picker grant nor a write capability. */
    static final class P7RestoreReviewOwner {
        private final KanataP7RestoreStageReview.Scope scope;
        private final KanataP7PersistedAuthProbe.VerifiedSlotObservation auth;
        private final long connectionEpoch;

        private P7RestoreReviewOwner(KanataP7RestoreStageReview.Scope scope,
                KanataP7PersistedAuthProbe.VerifiedSlotObservation auth, long connectionEpoch) {
            this.scope = scope;
            this.auth = auth;
            this.connectionEpoch = connectionEpoch;
        }
    }

    private KanataP7RestoreStageReview.Scope p7RestoreReviewScope(P7CredentialFrame frame) throws IOException {
        var owner = requireCurrentP7CredentialScope(frame);
        var state = frame.head();
        require(state.installation != null && state.headRecord != null, "STATE_UNKNOWN");
        var current = state.headRecord;
        return new KanataP7RestoreStageReview.Scope(state.installation.installationId, owner.ownerId(),
                owner.sessionRevision(), owner.lifecycleEpoch(), owner.admissionEpoch(),
                current.activeGenerationId, current.recordDigest);
    }

    CompletableFuture<P7RestoreReviewOwner> finishP7HostRestoreReviewProof(MainActivity host,
            KanataP7CredentialBridgeAssembly.Offer offer, byte[] candidate,
            KanataP7PersistedAuthProbe.VerifiedSlotObservation auth) {
        if (!hasP7ProofPurpose(offer, "restore-prepare") || auth == null
                || candidate == null || candidate.length != 32) return CompletableFuture.completedFuture(null);
        byte[] owned = candidate.clone();
        return dispatchP7HostProof(host, owned, frame -> {
            if (!auth.stillCurrentFor(host) || !p7CredentialExchangeUnderVerifiedWorkerLock()
                    .verifyNativeCurrentCredentialProof(offer.request(), offer.challengeId(), owned).verified()
                    || !auth.stillCurrentFor(host)) return null;
            return new P7RestoreReviewOwner(p7RestoreReviewScope(frame), auth, frame.epoch());
        });
    }

    CompletableFuture<KanataP7RestoreStageReview.Scope> recheckP7HostRestoreReviewOwner(
            MainActivity host, P7RestoreReviewOwner previous) {
        if (previous == null) return CompletableFuture.completedFuture(null);
        return dispatchP7HostProof(host, null, frame -> {
            if (frame.epoch() != previous.connectionEpoch || !previous.auth.stillCurrentFor(host)) return null;
            var current = p7RestoreReviewScope(frame);
            return previous.scope.equals(current) && previous.auth.stillCurrentFor(host) ? current : null;
        });
    }

    /**
     * Read-only continuity after an Activity/connection has been replaced. The caller still
     * needs the separately owned picker result and exact staged bytes. This never renews
     * the old owner or converts it into a permit to open a file or commit a restore.
     */
    CompletableFuture<Boolean> verifyP7RestoreReviewStoreContinuity(MainActivity host,
            P7RestoreReviewOwner beforePause, P7RestoreReviewOwner independentlyReauthenticated) {
        if (beforePause == null || independentlyReauthenticated == null
                || beforePause == independentlyReauthenticated) return CompletableFuture.completedFuture(false);
        return dispatchP7HostProof(host, null, frame -> {
            if (frame.epoch() != independentlyReauthenticated.connectionEpoch
                    || !beforePause.auth.sameCurrentSlotFor(host, independentlyReauthenticated.auth)) return false;
            var current = p7RestoreReviewScope(frame);
            var previous = beforePause.scope;
            return independentlyReauthenticated.scope.equals(current)
                    && !current.ownerId().equals(previous.ownerId())
                    && current.installationId().equals(previous.installationId())
                    && current.activeGenerationId().equals(previous.activeGenerationId())
                    && current.headDigest().equals(previous.headDigest())
                    && beforePause.auth.sameCurrentSlotFor(host, independentlyReauthenticated.auth);
        }).thenApply(Boolean.TRUE::equals);
    }

    /** Status-only QA view. No credential proof, settings mutation or authorizing token is returned. */
    CompletableFuture<Boolean> probeP7HostRestorePreview(MainActivity host) {
        return dispatchP7HostProof(host, null, frame -> {
            p7RestoreReviewScope(frame);
            return true;
        }).thenApply(Boolean.TRUE::equals);
    }

    private record P7MaintenanceSource(File root, long sequence, String digest, long connectionEpoch,
            long lockDevice, long lockInode, String nativeOwnerId, StructStat authorizedDbIdentity) {}

    /**
     * Isolated, native-only rehearsal: verify the current credential, then drain both real writer
     * queues. The QA process stays fenced until it exits. No durable transition or write lease.
     */
    CompletableFuture<Boolean> rehearseP7MaintenanceDrain(MainActivity host,
            KanataP7CredentialBridgeAssembly.Offer offer, byte[] candidate,
            KanataP7PersistedAuthProbe.VerifiedSlotObservation auth) {
        return finishP7Maintenance(host, offer, candidate, auth, null, () -> true);
    }

    /** Isolated native-only start. Writes only GATE, not a new credential or a write capability. */
    CompletableFuture<Boolean> beginP7SyntheticRotationGate(MainActivity host,
            KanataP7CredentialBridgeAssembly.Offer offer, byte[] candidate,
            KanataP7PersistedAuthProbe.VerifiedSlotObservation auth) {
        return beginP7SyntheticRotationGateCheckpoint(host, offer, candidate, auth)
                .thenApply(java.util.Objects::nonNull);
    }

    /**
     * Prepare boundary for the native Settings rotation runner. A checkpoint is
     * returned only after the old credential, both writer fences, durable GATE
     * publication and authenticated readback pass. Null means no confirmed
     * checkpoint (the caller must not infer no mutation and retry blindly).
     * This worker remains locked to the exact isolated Android identity.
     */
    CompletableFuture<P7RotationGateCheckpoint> beginP7SyntheticRotationGateCheckpoint(MainActivity host,
            KanataP7CredentialBridgeAssembly.Offer offer, byte[] candidate,
            KanataP7PersistedAuthProbe.VerifiedSlotObservation auth) {
        return beginP7SyntheticRotationGateCheckpoint(host, offer, candidate, auth, () -> true);
    }

    CompletableFuture<P7RotationGateCheckpoint> beginP7SyntheticRotationGateCheckpoint(MainActivity host,
            KanataP7CredentialBridgeAssembly.Offer offer, byte[] candidate,
            KanataP7PersistedAuthProbe.VerifiedSlotObservation auth, java.util.function.BooleanSupplier ownerCurrent) {
        var verified = new AtomicReference<P7RotationGateCheckpoint>();
        return finishP7Maintenance(host, offer, candidate, auth, verified, ownerCurrent)
                .thenApply(ok -> Boolean.TRUE.equals(ok) ? verified.get() : null);
    }

    /** The host lifecycle does not change when only the writer gates close. */
    java.util.function.BooleanSupplier pinP7SettingsRotationHost(MainActivity host) {
        long lifecycle = p7HostLifecycle.get();
        boolean eligible = p7WorkerHostCurrent(host);
        return () -> eligible && lifecycle == p7HostLifecycle.get() && p7WorkerHostCurrent(host);
    }

    /** Evidence of a fenced GATE, not a write lease, password result or permission to decide. */
    static final class P7RotationGateCheckpoint {
        private final KanataDurableTxControl.RotationHeadBinding binding;
        private final String installationId;
        private final String previousGenerationId;

        private P7RotationGateCheckpoint(KanataDurableTxControl.ControlRecord publication) {
            this.binding = new KanataDurableTxControl.RotationHeadBinding(publication);
            this.installationId = publication.installationId;
            this.previousGenerationId = publication.activeGenerationId;
        }

        KanataDurableTxControl.RotationHeadBinding binding() { return binding; }
        String previousGenerationId() { return previousGenerationId; }

        void requireStillPublished(KanataDurableTxControl.AuthoritativeState observed)
                throws IOException, KanataDurableTxControl.TxControlException {
            if (observed == null || !observed.initialized || !observed.blocked
                    || !"BLOCKED_ABORT_GATE".equals(observed.recoveryAction)
                    || observed.installation == null || !installationId.equals(observed.installation.installationId)
                    || observed.legacyInventory == null || !observed.legacyInventory.clean
                    || observed.headRecord == null) {
                throw new IOException("P7_ROTATION_GATE_READBACK_UNCONFIRMED");
            }
            var head = observed.headRecord;
            binding.requireMatch(head);
            if (!installationId.equals(head.installationId) || !previousGenerationId.equals(head.activeGenerationId)
                    || !KanataDurableTxControl.STATE_GATE.equals(head.state)
                    || !KanataDurableTxControl.DIR_NONE.equals(head.decisionDirection) || head.abortOnly
                    || !KanataDurableTxControl.ROTATION_TX_KIND.equals(head.kind)
                    || !KanataDurableTxControl.ROTATION_TX_SCOPE.equals(head.scope)
                    || !java.util.List.of("auth", "passwords", "kanata-sqlite").equals(head.participants)
                    || head.previousGeneration == null || head.previousGeneration.absent
                    || !previousGenerationId.equals(head.previousGeneration.generationId)
                    || head.targetGeneration != null || !head.payloadId.isEmpty()
                    || head.inputDigest == null || !head.inputDigest.matches("[a-f0-9]{64}")) {
                throw new IOException("P7_ROTATION_GATE_READBACK_UNCONFIRMED");
            }
        }
    }

    private CompletableFuture<Boolean> finishP7Maintenance(MainActivity host,
            KanataP7CredentialBridgeAssembly.Offer offer, byte[] candidate,
            KanataP7PersistedAuthProbe.VerifiedSlotObservation auth,
            AtomicReference<P7RotationGateCheckpoint> checkpoint, java.util.function.BooleanSupplier ownerCurrent) {
        boolean persistGate = checkpoint != null;
        if (ownerCurrent == null || !ownerCurrent.getAsBoolean() || !p7WorkerHostCurrent(host) || !hasP7ProofPurpose(offer, "rotation-prepare") || auth == null
                || candidate == null || candidate.length != 32) {
            return CompletableFuture.completedFuture(false);
        }
        long lifecycle = p7HostLifecycle.get();
        Context appContext = host.getApplicationContext();
        byte[] owned = candidate.clone();
        return dispatchP7HostProof(host, owned, frame -> {
            if (!ownerCurrent.getAsBoolean() || p7MaintenanceDrainStarted.get() || !auth.stillCurrentFor(host)
                    || !p7CredentialExchangeUnderVerifiedWorkerLock().verifyNativeCurrentCredentialProof(
                            offer.request(), offer.challengeId(), owned).verified()
                    || !auth.stillCurrentFor(host)) return null;
            var head = frame.head().headRecord;
            var nativeBinding = offer.request().binding();
            StructStat dbIdentity = null;
            if (persistGate) {
                var authorizedDb = KanataDurableTxControl.generationDbFile(frame.root(), head.activeGenerationId);
                if (activeTarget == null || !authorizedDb.equals(activeTarget.db())) return null;
                dbIdentity = stat(authorizedDb);
                if (dbIdentity == null || !OsConstants.S_ISREG(dbIdentity.st_mode)) return null;
            }
            return new P7MaintenanceSource(frame.root(), head.sequence, head.recordDigest, frame.epoch(),
                    frame.controlLockDevice(), frame.controlLockInode(), nativeBinding.ownerId(), dbIdentity);
        }).thenApplyAsync(source -> {
            // dispatchP7HostProof releases the ordinary operation lease before completing its
            // future. This continuation must not run on the SQLite worker, where drain queues close.
            if (Thread.currentThread() == p7VerifiedConnectionThread || source == null
                    || !ownerCurrent.getAsBoolean() || !p7WorkerHostCurrent(host) || lifecycle != p7HostLifecycle.get()
                    || source.connectionEpoch() != epoch.get() || !auth.stillCurrentFor(host)
                    || !p7MaintenanceDrainStarted.compareAndSet(false, true)) return false;
            try {
                closeAdmission();
                KanataDurableWriterCoordinator.closeAdmission();
                long sqliteBarrierEpoch = getAdmissionBarrierEpoch();
                drainAndRevokeAllInstances();
                KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
                long writerBarrierEpoch = KanataDurableWriterCoordinator.getBarrierEpoch();
                var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
                try (var lock = KanataDurableTxControl.acquireControlLock(source.root())) {
                    if (lock.dev != source.lockDevice() || lock.ino != source.lockInode()) return false;
                    var state = KanataDurableTxControl.probe(appContext, source.root(), keys,
                            KanataDurableTxControl.FaultInjector.NONE);
                    if (!ownerCurrent.getAsBoolean() || !p7MaintenanceHostFenced(host, lifecycle, sqliteBarrierEpoch, writerBarrierEpoch, auth)
                            || !state.initialized || state.blocked || !"READY".equals(state.recoveryAction)
                            || state.headRecord == null || state.headRecord.sequence != source.sequence()
                            || !source.digest().equals(state.headRecord.recordDigest)) return false;
                    if (!persistGate) return true;

                    var head = state.headRecord;
                    var prior = KanataDurableTxControl.DIR_TARGET.equals(head.decisionDirection)
                            ? head.targetGeneration : head.previousGeneration;
                    if (prior == null || prior.absent || !prior.generationId.equals(head.activeGenerationId)
                            || head.epoch == Long.MAX_VALUE) return false;
                    // The READY registration predates ordinary writes. Bind the *current*, drained
                    // database image to GATE, without editing READY or its original manifest.
                    File db = KanataDurableTxControl.generationDbFile(source.root(), head.activeGenerationId);
                    var closedImage = stat(db);
                    if (!sameP7FileIdentity(source.authorizedDbIdentity(), closedImage)
                            || !p7RotationDbHasNoJournal(db)) return false;
                    String dbDigest;
                    var descriptor = Os.open(db.getPath(), OsConstants.O_RDONLY | OsConstants.O_NOFOLLOW, 0);
                    try (var input = new FileInputStream(descriptor)) {
                        if (!sameP7FileSnapshot(closedImage, Os.fstat(descriptor))) return false;
                        Os.fsync(descriptor);
                        var digest = MessageDigest.getInstance("SHA-256");
                        byte[] buffer = new byte[16384];
                        int count;
                        while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
                        if (!sameP7FileSnapshot(closedImage, Os.fstat(descriptor))) return false;
                        var hex = new StringBuilder(64);
                        for (byte value : digest.digest()) {
                            hex.append(Character.forDigit((value >>> 4) & 15, 16));
                            hex.append(Character.forDigit(value & 15, 16));
                        }
                        dbDigest = hex.toString();
                    }
                    KanataDurableTxControl.fsyncDirectoryStrict(db.getParentFile());
                    if (!prior.envelopeSha256Hex.matches("[a-f0-9]{64}")) return false;
                    var frozenPrior = new KanataDurableTxControl.GenerationRegistration(
                            prior.generationId, false, prior.relativeDir, dbDigest, prior.envelopeSha256Hex,
                            prior.schemaFingerprint, prior.cipherProfile, prior.kekBindingDomain,
                            prior.datasetIdentity, prior.totalBusinessRows, prior.tableCount);
                    KanataDurableTxControl.verifyGenerationMaterialsOnDisk(source.root(), frozenPrior);
                    String txnId = "txn-" + UUID.randomUUID();
                    String installationId = state.installation.installationId;
                    String oldCredentials = KanataP7PreviousCredentialBinding.capture(appContext, installationId, txnId);
                    if (oldCredentials == null) return false;
                    var publicationGuard = new KanataDurableTxControl.FaultInjector() {
                        @Override public void beforeRename(String label) throws IOException {
                            if (!"head".equals(label)) return;
                            try {
                                if (ownerCurrent.getAsBoolean() && p7MaintenanceHostFenced(host, lifecycle, sqliteBarrierEpoch, writerBarrierEpoch, auth)
                                        && sameP7FileSnapshot(closedImage, stat(db))
                                        && p7RotationDbHasNoJournal(db)
                                        && oldCredentials.equals(KanataP7PreviousCredentialBinding.capture(
                                                appContext, installationId, txnId))) return;
                            } catch (ErrnoException refused) {
                                throw new IOException("P7_ROTATION_IMAGE_NOT_CURRENT", refused);
                            }
                            throw new IOException("P7_ROTATION_IMAGE_NOT_CURRENT");
                        }
                    };
                    // This is the verified connection's private native transaction principal, not a JS Auth ID.
                    var gate = KanataDurableTxControl.compareAndSetTransition(appContext, source.root(),
                            txnId, source.nativeOwnerId(), head.epoch + 1L,
                            source.sequence(), source.digest(), KanataDurableTxControl.STATE_GATE,
                            KanataDurableTxControl.DIR_NONE, false, "", frozenPrior, null, head.activeGenerationId,
                            oldCredentials, "", "", KanataDurableTxControl.ROTATION_TX_KIND,
                            KanataDurableTxControl.ROTATION_TX_SCOPE, java.util.List.of("auth", "passwords", "kanata-sqlite"),
                            false, 0L, keys, publicationGuard);
                    var receipt = new P7RotationGateCheckpoint(gate);
                    // Same stable control lock as publication, before exposing any checkpoint.
                    receipt.requireStillPublished(KanataDurableTxControl.probe(
                            appContext, source.root(), keys, KanataDurableTxControl.FaultInjector.NONE));
                    if (!ownerCurrent.getAsBoolean() || !p7MaintenanceHostFenced(host, lifecycle, sqliteBarrierEpoch, writerBarrierEpoch, auth)
                            || !oldCredentials.equals(KanataP7PreviousCredentialBinding.capture(
                                    appContext, installationId, txnId))) return false;
                    checkpoint.set(receipt);
                    return true;
                }
            } catch (Exception | LinkageError refused) {
                return false; // Do not reopen a partially drained or unconfirmed process.
            }
        });
    }

    private static boolean sameP7FileIdentity(StructStat expected, StructStat observed) {
        return expected != null && observed != null && OsConstants.S_ISREG(observed.st_mode)
                && observed.st_dev == expected.st_dev && observed.st_ino == expected.st_ino;
    }

    private static boolean sameP7FileSnapshot(StructStat expected, StructStat observed) {
        return sameP7FileIdentity(expected, observed) && observed.st_size == expected.st_size
                && observed.st_mtime == expected.st_mtime && observed.st_ctime == expected.st_ctime;
    }

    private static boolean p7RotationDbHasNoJournal(File db) throws ErrnoException {
        return stat(new File(db.getPath() + "-wal")) == null
                && stat(new File(db.getPath() + "-shm")) == null
                && stat(new File(db.getPath() + "-journal")) == null;
    }

    private boolean p7MaintenanceHostFenced(MainActivity host, long lifecycle, long sqliteBarrierEpoch,
            long writerBarrierEpoch, KanataP7PersistedAuthProbe.VerifiedSlotObservation auth) {
        return lifecycle == p7HostLifecycle.get() && p7WorkerHostCurrent(host) && auth.stillCurrentFor(host)
                && isSqliteAdmissionClosedAndDrainedAt(sqliteBarrierEpoch)
                && KanataDurableWriterCoordinator.isClosedAndDrainedAt(writerBarrierEpoch);
    }

    /** No Web bridge: authenticate the old credential while both ordinary writers remain fenced. */
    CompletableFuture<Boolean> decideP7SyntheticAbortToPrevious(MainActivity host, char[] currentPassword) {
        if (!p7WorkerHostCurrent(host) || currentPassword == null || currentPassword.length == 0
                || currentPassword.length > 1024) return CompletableFuture.completedFuture(false);
        long lifecycle = p7HostLifecycle.get();
        Context context = host.getApplicationContext();
        char[] owned = currentPassword.clone();
        return CompletableFuture.supplyAsync(() -> {
            try {
                KanataDurableWriterCoordinator.initializeFromAuthoritativeState(context,
                        KanataDurableTxControl.effectiveControlRoot(context),
                        KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE);
                return KanataP7NativeAbortGate.decidePrevious(context, owned, () ->
                        lifecycle == p7HostLifecycle.get() && p7WorkerHostCurrent(host)
                        && getAdmissionState() == AdmissionState.CLOSED && getActiveOperationCount() == 0
                        && getActiveConnectionCount() == 0 && getActiveTransactionCount() == 0
                        && KanataDurableWriterCoordinator.getAdmissionState()
                                == KanataDurableWriterCoordinator.AdmissionState.CLOSED
                        && KanataDurableWriterCoordinator.getActiveLeaseCount() == 0);
            } finally {
                Arrays.fill(owned, '\0');
            }
        });
    }

    private boolean p7WorkerHostCurrent(MainActivity host) {
        if (host == null || getActivity() != host || !isP7ExactIsolatedIdentity() || !foreground) return false;
        var bridge = host.getBridge();
        var handle = bridge == null ? null : bridge.getPlugin("KanataSqlite");
        return handle != null && handle.getInstance() == this;
    }

    private <T> CompletableFuture<T> dispatchP7HostProof(MainActivity host, byte[] ownedCandidate,
            P7CredentialWork<T> proof) {
        return dispatchP7HostProof(host, ownedCandidate, "p7-native-readonly-reauthentication", proof);
    }

    private <T> CompletableFuture<T> dispatchP7HostProof(MainActivity host, byte[] ownedCandidate,
            String operationName, P7CredentialWork<T> proof) {
        var answer = new CompletableFuture<T>();
        if (!p7WorkerHostCurrent(host)) {
            if (ownedCandidate != null) Arrays.fill(ownedCandidate, (byte) 0);
            answer.complete(null);
            return answer;
        }
        long requestedEpoch = epoch.get();
        long requestedHostLifecycle = p7HostLifecycle.get();
        try {
            worker.execute(() -> {
                T result = null;
                AdmissionManager.OperationLease lease = null;
                try {
                    if (!answer.isCancelled() && p7WorkerHostCurrent(host) && ready
                            && p7HostLifecycle.get() == requestedHostLifecycle
                            && epoch.get() == requestedEpoch && Thread.currentThread() == p7VerifiedConnectionThread) {
                        lease = ADMISSION.tryAcquireOperationLease(getContext(), operationName);
                        if (lease != null) {
                            result = withP7CredentialWorkerLease(requestedEpoch, lease, proof);
                        }
                    }
                } catch (Exception | LinkageError refused) {
                    // Intentionally return only refusal; no credential, provider path or raw error.
                } finally {
                    if (lease != null) lease.release();
                    if (ownedCandidate != null) Arrays.fill(ownedCandidate, (byte) 0);
                }
                // Do not hand off proof from a previous foreground/connection epoch after release.
                if (result != null && (epoch.get() != requestedEpoch
                        || p7HostLifecycle.get() != requestedHostLifecycle || !p7WorkerHostCurrent(host))) {
                    if (p7CredentialAssembly != null) p7CredentialAssembly.invalidate();
                    result = null;
                }
                answer.complete(result);
            });
        } catch (RejectedExecutionException refused) {
            if (ownedCandidate != null) Arrays.fill(ownedCandidate, (byte) 0);
            answer.complete(null);
        }
        return answer;
    }

    private <T> T withP7CredentialWorkerLease(long requestedEpoch,
            AdmissionManager.OperationLease opLease, P7CredentialWork<T> work) {
        require(Thread.currentThread() == p7VerifiedConnectionThread, "P7_ACTIVE_CREDENTIAL_REJECTED");
        require(p7CredentialFrame == null, "P7_ACTIVE_CREDENTIAL_REJECTED");
        var existingPin = p7ConnectionOwner.get();
        var candidate = existingPin != null ? existingPin : new KanataP7ConnectionOwnerPin();
        boolean pinEstablished = false;
        try {
            require(isP7ExactIsolatedIdentity(), "NOT_ACTIVATED");
            front(requestedEpoch, "LEASE_REVOKED");
            require(ready && opLease != null && !opLease.isReleased(), "LEASE_REVOKED");
            File controlRoot = KanataDurableTxControl.effectiveControlRoot(getContext());
            var lockPath = new File(controlRoot, "control.lock");
            // A read-only proof cannot initialize a missing authority.
            StructStat existingLock = stat(lockPath);
            require(OsConstants.S_ISDIR(mode(controlRoot)) && existingLock != null
                    && OsConstants.S_ISREG(existingLock.st_mode), "STATE_UNKNOWN");
            try (var lock = KanataDurableTxControl.acquireControlLock(controlRoot)) {
                require(existingLock.st_dev == lock.dev && existingLock.st_ino == lock.ino, "STATE_UNKNOWN");
                var state = KanataDurableTxControl.probe(
                        getContext(), controlRoot, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                        KanataDurableTxControl.FaultInjector.NONE);
                boolean cleanRoute = isP7LegacyAndRecoveryInventoryClean(getContext()) && activeTarget != null
                        && evaluateP7AdmissionDecision(controlRoot, state, activeTarget.activeGenerationId()).open;
                var live = p7OwnerLiveUnderVerifiedLock(requestedEpoch, opLease, cleanRoute, lock.dev, lock.ino);
                if (existingPin == null) {
                    candidate.mintAfterVerifiedOpen(true, live, state);
                    require(p7ConnectionOwner.compareAndSet(null, candidate), "LEASE_REVOKED");
                }
                StructStat current = stat(lockPath);
                require(current != null && OsConstants.S_ISREG(current.st_mode)
                        && current.st_dev == lock.dev && current.st_ino == lock.ino, "STATE_UNKNOWN");
                var frame = new P7CredentialFrame(controlRoot, state, candidate, requestedEpoch, opLease, cleanRoute,
                        lock.dev, lock.ino);
                requireCurrentP7CredentialScope(frame);
                pinEstablished = true;
                p7CredentialFrame = frame;
                T result;
                try {
                    result = work.run(frame);
                    requireCurrentP7CredentialScope(frame);
                    current = stat(lockPath);
                    require(current != null && OsConstants.S_ISREG(current.st_mode)
                            && current.st_dev == lock.dev && current.st_ino == lock.ino, "STATE_UNKNOWN");
                } finally {
                    p7CredentialFrame = null;
                }
                return result;
            }
        } catch (Exception refused) {
            // An offer may already have been created by work.run() before an outer
            // scope/inode check denied it. Do not leave any such challenge usable.
            if (p7CredentialAssembly != null) p7CredentialAssembly.invalidate();
            // Keep any installed, now terminal pin until the connection closes. A failed pin
            // must not mint a fresh identity against the same open connection on a later call.
            if (!pinEstablished) candidate.invalidate();
            throw new Refusal("P7_ACTIVE_CREDENTIAL_REJECTED");
        }
    }

    private KanataP7ConnectionOwnerPin.Live p7OwnerLiveUnderVerifiedLock(long requestedEpoch,
            AdmissionManager.OperationLease opLease, boolean cleanRoute, long controlLockDevice, long controlLockInode) {
        front(requestedEpoch, "LEASE_REVOKED");
        require(cleanRoute && owner != null && connectionLease != null && opLease != null && ready && !creating
                && database != null && database.isOpen() && activeTarget != null && activeTarget.authoritative()
                && transaction == null, "LEASE_REVOKED");
        var snapshot = new KanataP7ConnectionOwnerPin.Incarnation(owner.identity().revision(),
                owner.identity().generation(), owner.lease(), connectionLease.leaseId, owner.epoch(),
                connectionLease.acquiredBarrierEpoch, activeTarget.activeGenerationId(), activeTarget.headSequence(),
                controlLockDevice, controlLockInode);
        return new KanataP7ConnectionOwnerPin.Live(snapshot, epoch.get(), opLease.acquiredBarrierEpoch,
                foreground, true, !opLease.isReleased(), !connectionLease.isReleased(),
                ADMISSION.isStillOpenForEpoch(connectionLease.acquiredBarrierEpoch), cleanRoute);
    }

    @PluginMethod public void completeOpen(PluginCall call) {
        dispatch(call, "completeOpen", "INTEGRITY_FAILED", (requestedEpoch, opLease) -> {
            authorize(call, requestedEpoch);
            finishVerifiedWorkerOpen(requestedEpoch, opLease);
            return null;
        });
    }

    // Internal completion on the owning worker. The caller must authenticate its own
    // request before entering; this method neither issues nor accepts an Auth grant.
    private void finishVerifiedWorkerOpen(long requestedEpoch, AdmissionManager.OperationLease opLease)
            throws Exception {
        require(ADMISSION.isStillOpenForEpoch(opLease.acquiredBarrierEpoch), "ADMISSION_CLOSED");
        require(!ready && transaction == null, "TRANSACTION_BUSY");
        boolean isolatedP7 = isP7ExactIsolatedIdentity();
        if (isolatedP7) {
            require(!creating, "INCOMPLETE_CREATION");
            require(Thread.currentThread() == p7VerifiedConnectionThread
                    && connectionLease != null && !connectionLease.isReleased(), "LEASE_REVOKED");
            verifyPinnedAuthoritativeRoute();
        }
        inspect();
        require(catalog().getString("applicationId").equals(scalar("PRAGMA application_id"))
            && catalog().getString("version").equals(scalar("PRAGMA user_version")), "INTEGRITY_FAILED");
        // Integrity inspection can outlast the initial route observation. Recheck the
        // exact P7 generation and HEAD before this connection can receive requests.
        if (isolatedP7) verifyPinnedAuthoritativeRoute();
        require(ADMISSION.isStillOpenForEpoch(opLease.acquiredBarrierEpoch), "ADMISSION_CLOSED");
        front(requestedEpoch, "LEASE_REVOKED");
        if (creating) {
            marker().delete();
            require(!atomicExists(marker()), "INCOMPLETE_CREATION");
        }
        creating = false;
        ready = true;
    }
}
