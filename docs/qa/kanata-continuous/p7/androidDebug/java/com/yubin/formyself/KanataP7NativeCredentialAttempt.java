package com.yubin.formyself;

import android.os.Looper;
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

    private final KanataP7CredentialBridgeAssembly.Offer offer;
    private final Executor credentialWorker, sqliteWorker;
    private final WorkerProof verifier;
    private final CompletableFuture<Outcome> result = new CompletableFuture<>();

    private boolean submitted, closed;
    private char[] pendingPassword;
    private byte[] pendingKey;

    KanataP7NativeCredentialAttempt(KanataP7CredentialBridgeAssembly.Offer offer,
            Executor credentialWorker, Executor sqliteWorker, WorkerProof verifier) {
        this.offer = Objects.requireNonNull(offer);
        this.credentialWorker = Objects.requireNonNull(credentialWorker);
        this.sqliteWorker = Objects.requireNonNull(sqliteWorker);
        this.verifier = Objects.requireNonNull(verifier);
        result.whenComplete((outcome, failure) -> { if (result.isCancelled()) close(); });
    }

    Future<Outcome> result() { return result; }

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
            try {
                key = KanataP7NativeCredentialKdf.derive(password, offer.salt());
            } finally {
                Arrays.fill(password, '\0');
            }
            synchronized (this) {
                if (closed) return;
                pendingKey = key;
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
        synchronized (this) {
            if (closed || pendingKey == null) return;
            key = pendingKey;
            pendingKey = null;
        }
        boolean accepted = false;
        try {
            if (Looper.myLooper() != Looper.getMainLooper()) accepted = verifier.verify(offer, key);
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

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        if (pendingPassword != null) {
            Arrays.fill(pendingPassword, '\0');
            pendingPassword = null;
        }
        if (pendingKey != null) {
            Arrays.fill(pendingKey, (byte) 0);
            pendingKey = null;
        }
        result.complete(Outcome.REFUSED);
    }
}
