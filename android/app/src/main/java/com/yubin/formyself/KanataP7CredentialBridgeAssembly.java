package com.yubin.formyself;

import android.content.Context;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.function.LongSupplier;

/**
 * Unregistered adapter for the P7 read-only credential exchange. No PluginMethod, fallback,
 * mutation, or future write capability. Call only on the existing SQLite worker with an
 * ordinary-operation lease, never while holding Admission's leaf lock or control.lock.
 */
final class KanataP7CredentialBridgeAssembly {
    static final String PROTOCOL = "kanata-p7-active-credential-v1";

    record Request(String protocol, String nonce, KanataP7ActiveEnvelopeProof.Binding binding) {}
    record Offer(Request request, String challengeId, String salt) {}
    record Verified(Request request, String challengeId, boolean verified) {}

    /** Native-only owner mapping and stable SQLite connection/worker scope, NOT request fields. */
    record Scope(String ownerId, long sessionRevision, String connectionLeaseId,
                 long lifecycleEpoch, long admissionEpoch) {}

    interface NativeGuard {
        /**
         * Returns only while foreground, on the correct worker, with an unreleased
         * ordinary operation and current connection lease at the same OPEN barrier.
         * Owner ID must be mapped from verified Auth, not provided by this proof's sender.
         */
        Scope requireCurrent() throws Exception;

        /** Reuse exact P7 route and legacy/recovery inventory checks INSIDE control.lock. */
        boolean routeAndInventoryVerified(File root, KanataDurableTxControl.AuthoritativeState state) throws Exception;
    }

    @FunctionalInterface
    interface LockedWork<T> {
        T run(File root, KanataDurableTxControl.AuthoritativeState state) throws Exception;
    }
    interface Authority {
        <T> T readLocked(LockedWork<T> work) throws Exception;
    }

    private record Ticket(Request request, String challengeId, String installationId, Scope scope) {}
    private final KanataP7ActiveEnvelopeProof envelope = new KanataP7ActiveEnvelopeProof();
    private final NativeGuard nativeGuard;
    private final Authority authority;
    private final LongSupplier clock;
    private Ticket ticket;

    /** Not used by app startup. Requires a real native owner mapping before any future wiring. */
    static KanataP7CredentialBridgeAssembly forExactP7(Context context, NativeGuard nativeGuard) {
        return new KanataP7CredentialBridgeAssembly(nativeGuard, new Authority() {
            @Override public <T> T readLocked(LockedWork<T> work) throws Exception {
                require(context != null && KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(
                        BuildConfig.DEBUG, BuildConfig.KANATA_P7_SYNTHETIC, BuildConfig.KANATA_M2_SYNTHETIC,
                        context.getPackageName()));
                File controlRoot = KanataDurableTxControl.effectiveControlRoot(context);
                // Do not use the lock API to initialize a missing root/lock on this read-only lane.
                File lockFile = new File(controlRoot, "control.lock");
                require(OsConstants.S_ISDIR(Os.lstat(controlRoot.getPath()).st_mode));
                StructStat original = Os.lstat(lockFile.getPath());
                require(OsConstants.S_ISREG(original.st_mode));
                try (KanataDurableTxControl.StableControlLock lock = KanataDurableTxControl.acquireControlLock(controlRoot)) {
                    require(original.st_dev == lock.dev && original.st_ino == lock.ino);
                    // probe() re-enters the same thread's StableControlLock; the outer lock remains held.
                    var state = KanataDurableTxControl.probe(context, controlRoot,
                            KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE, KanataDurableTxControl.FaultInjector.NONE);
                    T result = work.run(controlRoot, state);
                    StructStat current = Os.lstat(lockFile.getPath());
                    require(OsConstants.S_ISREG(current.st_mode) && current.st_dev == lock.dev && current.st_ino == lock.ino);
                    return result;
                }
            }
        }, SystemClock::elapsedRealtime);
    }

    // Package-private host/instrumentation seam. It is never exposed to the WebView.
    KanataP7CredentialBridgeAssembly(NativeGuard nativeGuard, Authority authority, LongSupplier clock) {
        this.nativeGuard = nativeGuard;
        this.authority = authority;
        this.clock = clock;
    }

    synchronized Offer beginCurrentCredentialProof(Request request) throws IOException {
        invalidate();
        try {
            Scope initial = requireScope(request);
            return authority.readLocked((root, state) -> {
                require(initial.equals(requireScope(request)) && state != null && state.installation != null);
                require(nativeGuard.routeAndInventoryVerified(root, state));
                require(initial.equals(requireScope(request)));
                var offer = envelope.beginLocked(true, true, root, state, owner(initial),
                        request.binding(), request.nonce(), clock.getAsLong());
                require(initial.equals(requireScope(request)));
                ticket = new Ticket(request, offer.challengeId(), state.installation.installationId, initial);
                return new Offer(request, offer.challengeId(), offer.salt());
            });
        } catch (Exception ignored) {
            invalidate();
            throw refused();
        }
    }

    synchronized Verified verifyCurrentCredentialProof(Request request, String challengeId, String candidateKekHex)
            throws IOException {
        return verifyScoped(request, challengeId, (root, state, scopedOwner) ->
                envelope.verifyLocked(true, true, root, state, scopedOwner, request.binding(), request.nonce(),
                        challengeId, candidateKekHex, clock.getAsLong()));
    }

    /** A private native caller transfers its candidate to this one-use operation. */
    synchronized Verified verifyNativeCurrentCredentialProof(Request request, String challengeId, byte[] candidate)
            throws IOException {
        try {
            return verifyScoped(request, challengeId, (root, state, scopedOwner) ->
                    envelope.verifyNativeLocked(true, true, root, state, scopedOwner, request.binding(), request.nonce(),
                            challengeId, candidate, clock.getAsLong()));
        } finally {
            if (candidate != null) Arrays.fill(candidate, (byte) 0);
        }
    }

    @FunctionalInterface
    private interface ProofWork {
        void run(File root, KanataDurableTxControl.AuthoritativeState state,
                 KanataP7ActiveEnvelopeProof.LiveOwner owner) throws Exception;
    }

    private Verified verifyScoped(Request request, String challengeId, ProofWork verify) throws IOException {
        Ticket issued = ticket;
        ticket = null;
        try {
            Scope initial = requireScope(request);
            require(issued != null && issued.scope().equals(initial) && issued.request().equals(request)
                    && issued.challengeId().equals(challengeId));
            return authority.readLocked((root, state) -> {
                require(initial.equals(requireScope(request)) && state != null && state.installation != null
                        && issued.installationId().equals(state.installation.installationId));
                require(nativeGuard.routeAndInventoryVerified(root, state));
                require(initial.equals(requireScope(request)));
                verify.run(root, state, owner(initial));
                require(initial.equals(requireScope(request)));
                return new Verified(request, challengeId, true);
            });
        } catch (Exception ignored) {
            throw refused();
        } finally {
            invalidate();
        }
    }

    synchronized void cancelCurrentCredentialProof(Request request, String challengeId) {
        // A timed-out previous exchange must not cancel a newer challenge.
        if (ticket != null && ticket.request().equals(request) && ticket.challengeId().equals(challengeId)) invalidate();
    }

    /** Invalidate on lifecycle/owner transitions on the SQLite worker, outside the Admission leaf lock. */
    synchronized void invalidate() {
        ticket = null;
        envelope.invalidate();
    }

    private Scope requireScope(Request request) throws Exception {
        require(request != null && PROTOCOL.equals(request.protocol()) && request.binding() != null);
        Scope current = nativeGuard.requireCurrent();
        require(current != null && current.ownerId() != null && current.ownerId().equals(request.binding().ownerId())
                && current.sessionRevision() == request.binding().sessionRevision()
                && current.connectionLeaseId() != null && !current.connectionLeaseId().isEmpty()
                && current.lifecycleEpoch() >= 0 && current.admissionEpoch() >= 0);
        return current;
    }

    private static KanataP7ActiveEnvelopeProof.LiveOwner owner(Scope scope) {
        return new KanataP7ActiveEnvelopeProof.LiveOwner(scope.ownerId(), scope.sessionRevision());
    }

    private static IOException refused() {
        return new IOException("P7_ACTIVE_CREDENTIAL_REJECTED");
    }

    private static void require(boolean condition) throws IOException {
        if (!condition) throw refused();
    }
}
