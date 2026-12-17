package com.yubin.formyself;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Objects;

/**
 * Seals an already-owned source on the exact sequential stream a native stage consumes.
 * It never accepts a URI, authenticates a backup, changes a profile or grants restore authority.
 */
final class KanataP7RestoreSourceSeal extends InputStream {
    static final class Fingerprint {
        private final String sha256;
        private final long bytes;

        private Fingerprint(String sha256, long bytes) {
            this.sha256 = sha256;
            this.bytes = bytes;
        }

        boolean matches(String expectedSha256, long expectedBytes) {
            return bytes == expectedBytes && sha256.equals(expectedSha256);
        }
    }

    private final KanataP7BoundedDocumentInput source;
    private final KanataP7BoundedDocumentInput.OwnerGuard guard;
    private final MessageDigest digest = sha256();
    private final byte[] single = new byte[1];
    private long count;
    private boolean eof;
    private boolean closed;

    KanataP7RestoreSourceSeal(InputStream alreadyOwnedSource, long maxBytes,
            KanataP7BoundedDocumentInput.OwnerGuard guard) {
        this.guard = Objects.requireNonNull(guard);
        this.source = new KanataP7BoundedDocumentInput(alreadyOwnedSource, maxBytes, guard);
    }

    @Override public synchronized int read() throws IOException {
        return read(single, 0, 1) < 0 ? -1 : single[0] & 0xff;
    }

    @Override public synchronized int read(byte[] bytes, int start, int length) throws IOException {
        if (closed) throw new IOException("P7_RESTORE_SOURCE_CLOSED");
        try {
            int read = source.read(bytes, start, length);
            if (read < 0) eof = true;
            else if (read > 0) {
                digest.update(bytes, start, read);
                count += read;
            }
            return read;
        } catch (IOException failure) {
            try { close(); } catch (IOException ignored) { /* Original read failure wins. */ }
            throw failure;
        }
    }

    /** A fingerprint is issued once, only after the parser reached real EOF and close succeeded. */
    synchronized Fingerprint finish() throws IOException {
        if (closed) throw new IOException("P7_RESTORE_SOURCE_CLOSED");
        try {
            guard.assertCurrent();
            if (!eof || count == 0) throw new IOException("P7_RESTORE_SOURCE_INCOMPLETE");
            byte[] hash = digest.digest();
            var hex = new StringBuilder(64);
            for (byte value : hash) {
                hex.append(Character.forDigit((value >>> 4) & 15, 16))
                        .append(Character.forDigit(value & 15, 16));
            }
            close();
            guard.assertCurrent();
            return new Fingerprint(hex.toString(), count);
        } finally {
            close();
        }
    }

    @Override public synchronized void close() throws IOException {
        if (closed) return;
        closed = true;
        Arrays.fill(single, (byte) 0);
        digest.reset();
        source.close();
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException("P7_SHA256_UNAVAILABLE", impossible); }
    }
}
