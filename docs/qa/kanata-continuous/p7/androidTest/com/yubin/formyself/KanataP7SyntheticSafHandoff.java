package com.yubin.formyself;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.function.BooleanSupplier;

/** Transport proof for test bytes only. Its limits are unrelated to KPB1 release policy. */
final class KanataP7SyntheticSafHandoff {
    static final int FIXTURE_BYTES = 8197;
    private static final int CHUNK = 4096;

    enum Outcome {
        VERIFIED, CANCELLED, REJECTED_SELECTION, WRITE_FAILED, SHORT_READBACK,
        TRAILING_DATA, DIGEST_MISMATCH, CANNOT_VERIFY
    }

    interface Transport {
        OutputStream openOutput() throws IOException;
        InputStream openReadback() throws IOException;
    }

    private KanataP7SyntheticSafHandoff() {}

    static Outcome copy(Transport io, BooleanSupplier current) {
        if (!current.getAsBoolean()) return Outcome.CANCELLED;
        byte[] chunk = new byte[CHUNK];
        MessageDigest expected = sha256();
        try (OutputStream out = io.openOutput()) {
            if (out == null) return Outcome.WRITE_FAILED;
            for (int total = 0; total < FIXTURE_BYTES;) {
                if (!current.getAsBoolean()) return Outcome.CANCELLED;
                int count = Math.min(chunk.length, FIXTURE_BYTES - total);
                for (int i = 0; i < count; i++) chunk[i] = (byte) (0x5a ^ ((total + i) % 253));
                out.write(chunk, 0, count);
                expected.update(chunk, 0, count);
                total += count;
            }
            if (!current.getAsBoolean()) return Outcome.CANCELLED;
            out.flush();
        } catch (IOException | RuntimeException ignored) {
            return Outcome.WRITE_FAILED;
        }

        if (!current.getAsBoolean()) return Outcome.CANCELLED;
        MessageDigest actual = sha256();
        try (InputStream in = io.openReadback()) {
            if (in == null) return Outcome.CANNOT_VERIFY;
            for (int total = 0; total < FIXTURE_BYTES;) {
                if (!current.getAsBoolean()) return Outcome.CANCELLED;
                int wanted = Math.min(chunk.length, FIXTURE_BYTES - total);
                int count = in.read(chunk, 0, wanted);
                if (!current.getAsBoolean()) return Outcome.CANCELLED;
                if (count == -1) return Outcome.SHORT_READBACK;
                if (count <= 0 || count > wanted) return Outcome.CANNOT_VERIFY;
                actual.update(chunk, 0, count);
                total += count;
            }
            int tail = in.read();
            if (!current.getAsBoolean()) return Outcome.CANCELLED;
            if (tail != -1) return Outcome.TRAILING_DATA;
            if (!MessageDigest.isEqual(expected.digest(), actual.digest())) return Outcome.DIGEST_MISMATCH;
        } catch (IOException | RuntimeException ignored) {
            return Outcome.CANNOT_VERIFY;
        }
        return current.getAsBoolean() ? Outcome.VERIFIED : Outcome.CANCELLED;
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException("P7_QA_SHA256_UNAVAILABLE"); }
    }
}
