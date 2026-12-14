package com.yubin.formyself;

import java.io.IOException;
import java.util.UUID;

/** Unregistered P7 QA connection principal, not an Auth user or a write authorization. */
final class KanataP7ConnectionOwnerPin {
    private static final long MAX_SAFE_INTEGER = 9_007_199_254_740_991L;

    /** Values assembled by the native SQLite worker from private state, never proof arguments. */
    record Scope(String ownerId, long sessionRevision, String connectionLeaseId,
                 long lifecycleEpoch, long admissionEpoch) {}
    record Incarnation(long ownerRevision, long ownerGeneration, String ownerLease, String connectionLease,
                       long lifecycleEpoch, long barrierEpoch, String generationId, long sequence,
                       long controlLockDevice, long controlLockInode) {}
    record Live(Incarnation incarnation, long currentLifecycleEpoch, long operationBarrierEpoch,
                boolean foreground, boolean openAndAuthoritative, boolean operationLeaseLive,
                boolean connectionLeaseLive, boolean barrierOpen, boolean routeAndInventoryClean) {}
    private record Head(String installationId, String generationId, long epoch, long sequence, String digest) {}

    private Incarnation incarnation;
    private Head head;
    private String nativeOwnerId;
    private boolean revoked;

    /** Call under control.lock after SQLCipher open/integrity proof, with an actual native lease. */
    synchronized Scope mintAfterVerifiedOpen(boolean exactP7, Live live,
            KanataDurableTxControl.AuthoritativeState authenticated) throws IOException {
        require(!revoked);
        Head current = validate(exactP7, live, authenticated);
        if (nativeOwnerId == null) {
            incarnation = live.incarnation();
            head = current;
            nativeOwnerId = "native-" + UUID.randomUUID();
        }
        return scope(live, current);
    }

    synchronized Scope requireCurrent(boolean exactP7, Live live,
            KanataDurableTxControl.AuthoritativeState authenticated) throws IOException {
        return scope(live, validate(exactP7, live, authenticated));
    }

    /** Only this projection may cross the future bridge. No original native lease IDs are exposed. */
    synchronized KanataP7ActiveEnvelopeProof.Binding describe(boolean exactP7, Live live,
            KanataDurableTxControl.AuthoritativeState authenticated, String purpose) throws IOException {
        require("rotation-prepare".equals(purpose) || "restore-prepare".equals(purpose) || "backup-export".equals(purpose));
        Head current = validate(exactP7, live, authenticated);
        var owner = scope(live, current);
        return new KanataP7ActiveEnvelopeProof.Binding(purpose, owner.ownerId(), owner.sessionRevision(),
                current.epoch(), current.generationId(), current.sequence(), current.digest());
    }

    synchronized void invalidate() {
        revoked = true;
        nativeOwnerId = null;
        incarnation = null;
        head = null;
    }

    private Scope scope(Live live, Head current) throws IOException {
        require(!revoked && nativeOwnerId != null && incarnation.equals(live.incarnation()) && head.equals(current));
        return new Scope(nativeOwnerId, incarnation.ownerRevision(),
                incarnation.connectionLease(), incarnation.lifecycleEpoch(), incarnation.barrierEpoch());
    }

    private static Head validate(boolean exactP7, Live live, KanataDurableTxControl.AuthoritativeState st)
            throws IOException {
        require(exactP7 && live != null && live.incarnation() != null && live.foreground()
                && live.openAndAuthoritative() && live.operationLeaseLive() && live.connectionLeaseLive()
                && live.barrierOpen() && live.routeAndInventoryClean());
        Incarnation c = live.incarnation();
        require(valid(c.ownerRevision()) && valid(c.ownerGeneration()) && present(c.ownerLease())
                && present(c.connectionLease()) && c.lifecycleEpoch() >= 0
                && c.lifecycleEpoch() == live.currentLifecycleEpoch() && c.barrierEpoch() >= 0
                && c.barrierEpoch() == live.operationBarrierEpoch());
        require(st != null && st.initialized && !st.blocked && "READY".equals(st.recoveryAction)
                && st.installation != null && st.headRecord != null && st.legacyInventory != null
                && st.legacyInventory.clean && !st.legacyInventory.orphanOrConflict);
        String install = st.installation.installationId;
        var rec = st.headRecord;
        require(KanataSqliteActivationPolicy.P7_PACKAGE_NAME.equals(st.installation.packageName)
                && present(install) && install.equals(rec.installationId) && "FINALIZED".equals(rec.state)
                && ("NONE".equals(rec.cleanupStatus) || "COMPLETE".equals(rec.cleanupStatus))
                && rec.cleanupPendingParticipants != null && rec.cleanupPendingParticipants.isEmpty()
                && present(rec.activeGenerationId) && rec.activeGenerationId.equals(c.generationId())
                && valid(rec.epoch) && valid(rec.sequence) && rec.sequence == c.sequence()
                && rec.recordDigest != null && rec.recordDigest.matches("[a-f0-9]{64}"));
        return new Head(install, rec.activeGenerationId, rec.epoch, rec.sequence, rec.recordDigest);
    }

    private static boolean valid(long n) { return n >= 0 && n <= MAX_SAFE_INTEGER; }
    private static boolean present(String s) { return s != null && !s.isEmpty() && s.equals(s.trim()); }
    private static void require(boolean ok) throws IOException {
        if (!ok) throw new IOException("P7_NATIVE_OWNER_REJECTED");
    }
}
