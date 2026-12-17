package com.yubin.formyself;

import java.io.IOException;
import java.util.Arrays;
import java.util.Objects;

/** Single-use native credential borrowing; owns all arrays passed to capture. No authority or IPC. */
final class KanataP7RotationCredentialBorrow implements AutoCloseable {
    static final int MAX_PASSWORD_CHARS = 1024;

    @FunctionalInterface
    interface Handler {
        /** Synchronous borrow only. The handler must not retain the arrays or dispatch them elsewhere. */
        void accept(char[] current, char[] replacement,
                KanataP7BoundedDocumentInput.OwnerGuard stillCurrent) throws Exception;
    }

    private final char[] current;
    private final char[] replacement;
    private volatile boolean live = true;
    private boolean borrowed;

    private KanataP7RotationCredentialBorrow(char[] current, char[] replacement) {
        this.current = current;
        this.replacement = replacement;
    }

    /** Takes ownership of the three distinct UI copies; confirms and erases the confirmation immediately. */
    static KanataP7RotationCredentialBorrow capture(char[] current, char[] replacement, char[] confirmation) {
        boolean accepted = false;
        try {
            if (current == null || replacement == null || confirmation == null
                    || current == replacement || current == confirmation || replacement == confirmation
                    || current.length == 0 || replacement.length == 0
                    || current.length > MAX_PASSWORD_CHARS || replacement.length > MAX_PASSWORD_CHARS
                    || confirmation.length > MAX_PASSWORD_CHARS
                    || !Arrays.equals(replacement, confirmation)) return null;
            var borrow = new KanataP7RotationCredentialBorrow(current, replacement);
            accepted = true;
            return borrow;
        } finally {
            erase(confirmation);
            if (!accepted) {
                erase(current);
                erase(replacement);
            }
        }
    }

    void run(KanataP7BoundedDocumentInput.OwnerGuard owner, Handler handler) throws Exception {
        Objects.requireNonNull(owner);
        Objects.requireNonNull(handler);
        synchronized (this) {
            requireLive();
            if (borrowed) throw new IOException("P7_CREDENTIAL_BORROW_USED");
            borrowed = true;
        }
        KanataP7BoundedDocumentInput.OwnerGuard guard = () -> {
            requireLive();
            owner.assertCurrent();
            requireLive();
        };
        try {
            guard.assertCurrent();
            handler.accept(current, replacement, guard);
            guard.assertCurrent();
        } finally {
            synchronized (this) {
                live = false;
                erase(current);
                erase(replacement);
            }
        }
    }

    private void requireLive() throws IOException {
        if (!live) throw new IOException("P7_CREDENTIAL_BORROW_REVOKED");
    }

    /** Invalidate immediately; do not race erasure with a synchronous in-flight borrower. */
    @Override public synchronized void close() {
        live = false;
        if (!borrowed) {
            erase(current);
            erase(replacement);
        }
    }

    private static void erase(char[] chars) {
        if (chars != null) Arrays.fill(chars, '\0');
    }
}
