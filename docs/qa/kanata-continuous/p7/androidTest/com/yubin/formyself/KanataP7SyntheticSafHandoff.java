package com.yubin.formyself;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.function.BooleanSupplier;

/** Synthetic fixture adapter. The digest is sealed independently of both streams. */
final class KanataP7SyntheticSafHandoff {
    static final int FIXTURE_BYTES = 8197;
    private static final KanataP7SealedDocumentTransfer.Seal SEAL =
        new KanataP7SealedDocumentTransfer.Seal(FIXTURE_BYTES, fixtureDigest(), FIXTURE_BYTES);

    enum Outcome {
        VERIFIED, CANCELLED, REJECTED_SELECTION, SOURCE_UNAVAILABLE, SOURCE_MISMATCH,
        WRITE_FAILED, SHORT_READBACK, TRAILING_DATA, DIGEST_MISMATCH, CANNOT_VERIFY
    }

    interface Transport extends KanataP7SealedDocumentTransfer.Transport {}

    private KanataP7SyntheticSafHandoff() {}

    static byte[] fixtureBytes() {
        byte[] bytes = new byte[FIXTURE_BYTES];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) (0x5a ^ (i % 253));
        return bytes;
    }

    static Outcome copy(Transport io, BooleanSupplier current) {
        return copy(new ByteArrayInputStream(fixtureBytes()), io, current);
    }

    static Outcome copy(InputStream source, Transport io, BooleanSupplier current) {
        return switch (KanataP7SealedDocumentTransfer.copy(source, SEAL, io, current)) {
            case VERIFIED -> Outcome.VERIFIED;
            case CANCELLED -> Outcome.CANCELLED;
            case SOURCE_UNAVAILABLE -> Outcome.SOURCE_UNAVAILABLE;
            case SOURCE_MISMATCH -> Outcome.SOURCE_MISMATCH;
            case WRITE_FAILED -> Outcome.WRITE_FAILED;
            case SHORT_READBACK -> Outcome.SHORT_READBACK;
            case TRAILING_DATA -> Outcome.TRAILING_DATA;
            case DIGEST_MISMATCH -> Outcome.DIGEST_MISMATCH;
            case CANNOT_VERIFY -> Outcome.CANNOT_VERIFY;
        };
    }

    private static byte[] fixtureDigest() {
        String hex = "4dbd78154057a7d8e8777941f1ae07c9d35a23dc16b8b5cab71123ab820697da";
        byte[] digest = new byte[32];
        for (int i = 0; i < digest.length; i++) {
            digest[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        }
        return digest;
    }
}
