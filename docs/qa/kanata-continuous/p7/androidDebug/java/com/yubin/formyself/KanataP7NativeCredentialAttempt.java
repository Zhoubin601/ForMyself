package com.yubin.formyself;

import android.os.Looper;
import android.content.Context;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;

/**
 * Native-only handoff from the QA prompt to a credential executor, then to the
 * caller's verified SQLite worker. It never grants authority and owns no lease.
 */
final class KanataP7NativeCredentialAttempt implements AutoCloseable {
    enum Outcome { VERIFIED, REFUSED }

    @FunctionalInterface interface WorkerProof {
        /** Reacquire and validate the existing worker scope; called on sqliteWorker only. */
        boolean verify(KanataP7CredentialBridgeAssembly.Offer offer, byte[] candidate) throws Exception;
    }

    @FunctionalInterface interface AuthenticatedWorkerProof {
        boolean verify(KanataP7CredentialBridgeAssembly.Offer offer, byte[] candidate,
                KanataP7PersistedAuthProbe.VerifiedSlotObservation auth) throws Exception;
    }

    private final KanataP7CredentialBridgeAssembly.Offer offer;
    private final Executor credentialWorker, sqliteWorker;
    private final AuthenticatedWorkerProof verifier;
    private final Context persistedAuth;
    private final CompletableFuture<Outcome> result = new CompletableFuture<>();

    private boolean submitted, closed;
    private char[] pendingPassword;
    private byte[] pendingKey;
    private KanataP7PersistedAuthProbe.VerifiedSlotObservation pendingAuth;

    KanataP7NativeCredentialAttempt(KanataP7CredentialBridgeAssembly.Offer offer,
            Executor credentialWorker, Executor sqliteWorker, WorkerProof verifier) {
        this(offer, credentialWorker, sqliteWorker, withoutAuth(verifier), null);
    }

    private static AuthenticatedWorkerProof withoutAuth(WorkerProof verifier) {
        Objects.requireNonNull(verifier);
        return (offer, candidate, unused) -> verifier.verify(offer, candidate);
    }

    /** QA diagnostic only; the supplied proof must be read-only and cannot grant capability. */
    static KanataP7NativeCredentialAttempt forPersistedAuth(Context context,
            KanataP7CredentialBridgeAssembly.Offer offer, Executor credentialWorker,
            Executor sqliteWorker, AuthenticatedWorkerProof verifier) {
        return new KanataP7NativeCredentialAttempt(offer, credentialWorker, sqliteWorker, verifier,
                Objects.requireNonNull(Objects.requireNonNull(context).getApplicationContext()));
    }

    private KanataP7NativeCredentialAttempt(KanataP7CredentialBridgeAssembly.Offer offer,
            Executor credentialWorker, Executor sqliteWorker, AuthenticatedWorkerProof verifier, Context persistedAuth) {
        this.offer = Objects.requireNonNull(offer);
        this.persistedAuth = persistedAuth;
        this.credentialWorker = Objects.requireNonNull(credentialWorker);
        this.sqliteWorker = Objects.requireNonNull(sqliteWorker);
        this.verifier = Objects.requireNonNull(verifier);
        result.whenComplete((outcome, failure) -> { if (result.isCancelled()) close(); });
    }

    Future<Outcome> result() { return result; }

    void whenFinished(java.util.function.Consumer<Outcome> handler) { result.thenAccept(handler); }

    /** Borrowed from the dialog; copy only once and hand the copy directly to the worker. */
    void submit(char[] password) {
        synchronized (this) {
            if (closed || submitted) return;
            submitted = true;
            if (password == null || password.length == 0) {
                close();
                return;
            }
            pendingPassword = password.clone();
        }
        try { credentialWorker.execute(this::derive); }
        catch (RuntimeException refused) { close(); }
    }

    private void derive() {
        char[] password;
        synchronized (this) {
            if (closed || pendingPassword == null) return;
            password = pendingPassword;
            pendingPassword = null;
        }
        byte[] key = null;
        try {
            if (Looper.myLooper() == Looper.getMainLooper()) { close(); return; }
            KanataP7PersistedAuthProbe.VerifiedSlotObservation auth = null;
            try {
                if (persistedAuth != null) {
                    auth = KanataP7PersistedAuthProbe.observeVerifiedSlot(persistedAuth, password);
                    if (auth == null) { close(); return; }
                }
                key = KanataP7NativeCredentialKdf.derive(password, offer.salt());
            } finally {
                Arrays.fill(password, '\0');
            }
            synchronized (this) {
                if (closed) return;
                pendingKey = key;
                pendingAuth = auth;
                key = null;
            }
            sqliteWorker.execute(this::verify);
        } catch (Exception refused) {
            close();
        } finally {
            Arrays.fill(password, '\0');
            if (key != null) Arrays.fill(key, (byte) 0);
        }
    }

    private void verify() {
        byte[] key;
        KanataP7PersistedAuthProbe.VerifiedSlotObservation auth;
        synchronized (this) {
            if (closed || pendingKey == null) return;
            key = pendingKey;
            auth = pendingAuth;
            pendingKey = null;
            pendingAuth = null;
        }
        boolean accepted = false;
        try {
            if (Looper.myLooper() != Looper.getMainLooper() && suppliedAuthStillCurrent(auth)) {
                accepted = verifier.verify(offer, key, auth) && suppliedAuthStillCurrent(auth);
            }
        } catch (Exception refused) {
            // Scope expiry, rejected credentials, and native provider errors expose no details.
        } finally {
            Arrays.fill(key, (byte) 0);
        }
        synchronized (this) {
            if (!closed) {
                closed = true;
                result.complete(accepted ? Outcome.VERIFIED : Outcome.REFUSED);
            }
        }
    }

    private boolean suppliedAuthStillCurrent(KanataP7PersistedAuthProbe.VerifiedSlotObservation auth) {
        return persistedAuth == null || auth != null && auth.stillCurrent();
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        if (pendingPassword != null) {
            Arrays.fill(pendingPassword, '\0');
            pendingPassword = null;
        }
        pendingAuth = null;
        if (pendingKey != null) {
            Arrays.fill(pendingKey, (byte) 0);
            pendingKey = null;
        }
        result.complete(Outcome.REFUSED);
    }
}
