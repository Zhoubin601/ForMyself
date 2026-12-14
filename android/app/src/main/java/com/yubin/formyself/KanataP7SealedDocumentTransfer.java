package com.yubin.formyself;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * Byte-only handoff for a privately owned, already sealed spool. Not a file
 * picker, wire policy, encryption boundary, or authority to export. A result
 * other than VERIFIED never implies that the destination was left untouched.
 */
final class KanataP7SealedDocumentTransfer {
    enum Outcome {
        VERIFIED, CANCELLED, SOURCE_UNAVAILABLE, SOURCE_MISMATCH, WRITE_FAILED,
        SHORT_READBACK, TRAILING_DATA, DIGEST_MISMATCH, CANNOT_VERIFY
    }

    interface Transport {
        OutputStream openOutput() throws IOException;
        InputStream openReadback() throws IOException;
    }

    static final class Seal {
        private final long length;
        private final byte[] sha256;

        Seal(long length, byte[] sha256, long approvedMaxBytes) {
            if (length < 1 || length > approvedMaxBytes || sha256 == null || sha256.length != 32) {
                throw new IllegalArgumentException("P7_SEALED_DOCUMENT_METADATA_INVALID");
            }
            this.length = length;
            this.sha256 = sha256.clone();
        }
    }

    private KanataP7SealedDocumentTransfer() {}

    // Takes ownership of the source, including early cancellation. Transport must
    // already be bound to the one owned destination through close and readback.
    static Outcome copy(InputStream source, Seal seal, Transport io, BooleanSupplier current) {
        Objects.requireNonNull(source);
        byte[] chunk = new byte[4096];
        try {
            try (source) {
                Objects.requireNonNull(seal);
                Objects.requireNonNull(io);
                if (!isCurrent(current)) return Outcome.CANCELLED;
                var sourceHash = sha256();
                try (var out = io.openOutput()) {
                    if (out == null) return Outcome.WRITE_FAILED;
                    for (long remaining = seal.length; remaining > 0;) {
                        if (!isCurrent(current)) return Outcome.CANCELLED;
                        int wanted = (int) Math.min(chunk.length, remaining);
                        int count = readSource(source, chunk, wanted);
                        if (!isCurrent(current)) return Outcome.CANCELLED;
                        if (count == -1) return Outcome.SOURCE_MISMATCH;
                        if (count <= 0 || count > wanted) return Outcome.SOURCE_UNAVAILABLE;
                        sourceHash.update(chunk, 0, count);
                        out.write(chunk, 0, count);
                        remaining -= count;
                    }
                    if (!isCurrent(current)) return Outcome.CANCELLED;
                    int tail = readSourceTail(source);
                    if (!isCurrent(current)) return Outcome.CANCELLED;
                    if (tail != -1 || !MessageDigest.isEqual(seal.sha256, sourceHash.digest())) {
                        return Outcome.SOURCE_MISMATCH;
                    }
                    out.flush();
                } catch (SourceReadFailure ignored) {
                    return Outcome.SOURCE_UNAVAILABLE;
                } catch (IOException | RuntimeException ignored) {
                    return Outcome.WRITE_FAILED;
                }
            } catch (IOException | RuntimeException ignored) {
                return Outcome.SOURCE_UNAVAILABLE;
            }

            if (!isCurrent(current)) return Outcome.CANCELLED;
            var readbackHash = sha256();
            try (var in = io.openReadback()) {
                if (in == null) return Outcome.CANNOT_VERIFY;
                for (long remaining = seal.length; remaining > 0;) {
                    if (!isCurrent(current)) return Outcome.CANCELLED;
                    int wanted = (int) Math.min(chunk.length, remaining);
                    int count = in.read(chunk, 0, wanted);
                    if (!isCurrent(current)) return Outcome.CANCELLED;
                    if (count == -1) return Outcome.SHORT_READBACK;
                    if (count <= 0 || count > wanted) return Outcome.CANNOT_VERIFY;
                    readbackHash.update(chunk, 0, count);
                    remaining -= count;
                }
                int tail = in.read();
                if (!isCurrent(current)) return Outcome.CANCELLED;
                if (tail != -1) return Outcome.TRAILING_DATA;
                if (!MessageDigest.isEqual(seal.sha256, readbackHash.digest())) return Outcome.DIGEST_MISMATCH;
            } catch (IOException | RuntimeException ignored) {
                return Outcome.CANNOT_VERIFY;
            }
            return isCurrent(current) ? Outcome.VERIFIED : Outcome.CANCELLED;
        } finally {
            Arrays.fill(chunk, (byte) 0);
        }
    }

    private static boolean isCurrent(BooleanSupplier current) {
        try { return current.getAsBoolean(); }
        catch (RuntimeException ignored) { return false; }
    }

    private static int readSource(InputStream in, byte[] chunk, int wanted) throws SourceReadFailure {
        try { return in.read(chunk, 0, wanted); }
        catch (IOException | RuntimeException ignored) { throw new SourceReadFailure(); }
    }

    private static int readSourceTail(InputStream in) throws SourceReadFailure {
        try { return in.read(); }
        catch (IOException | RuntimeException ignored) { throw new SourceReadFailure(); }
    }

    private static final class SourceReadFailure extends IOException {
        private static final long serialVersionUID = 1L;
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException("P7_SHA256_UNAVAILABLE"); }
    }
}
