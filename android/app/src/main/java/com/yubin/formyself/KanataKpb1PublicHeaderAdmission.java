package com.yubin.formyself;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Objects;

/**
 * Structural triage of the M6-01 §2 KPB1 public header ONLY, before any KDF.
 * No outcome admits a file. Production profile 0x0001 remains blocked until the
 * applicable N-01/N-03 exact parameter set has been frozen and integrated.
 */
final class KanataKpb1PublicHeaderAdmission {
    static final int HEADER_BYTES = 64;
    private static final long MAGIC = 0x4b414e4154413100L;
    private static final int FORMAT = 1, SUITE = 1, SCOPE = 1, PAYLOAD = 1;
    private static final int SYNTHETIC_PROFILE = 0xff01, PRODUCTION_PROFILE = 0x0001;

    enum Rejection {
        CANCELLED, TRUNCATED_HEADER, INVALID_STRUCTURE, UNSUPPORTED_FORMAT,
        SYNTHETIC_PROFILE, UNKNOWN_PROFILE, PRODUCTION_PARAMETERS_UNAPPROVED
    }

    private KanataKpb1PublicHeaderAdmission() {}

    /**
     * Owns and closes the selection. Read no more than the public header (not even
     * the envelope), and return no bytes, salt, mutable parse state, or stream.
     * Transport errors are distinct from a structural rejection.
     */
    static Rejection inspectAndClose(InputStream source) throws IOException {
        try (InputStream document = Objects.requireNonNull(source)) {
            byte[] bytes = new byte[HEADER_BYTES];
            int position = 0;
            while (position < bytes.length) {
                int count = document.read(bytes, position, bytes.length - position);
                if (count == -1) return Rejection.TRUNCATED_HEADER;
                if (count <= 0 || count > bytes.length - position) {
                    throw new IOException("P7_KPB1_HEADER_READ_FAILED");
                }
                position += count;
            }
            ByteBuffer head = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN);
            if (head.getLong(0) != MAGIC || u16(head, 8) != FORMAT || u16(head, 10) != SUITE
                || (head.get(52) & 0xff) != SCOPE || (head.get(53) & 0xff) != PAYLOAD) {
                return Rejection.UNSUPPORTED_FORMAT;
            }
            if (u16(head, 14) != 0) return Rejection.INVALID_STRUCTURE;
            for (int i = 58; i < HEADER_BYTES; i++) {
                if (head.get(i) != 0) return Rejection.INVALID_STRUCTURE;
            }
            int profile = u16(head, 12);
            if (profile == SYNTHETIC_PROFILE) return Rejection.SYNTHETIC_PROFILE;
            if (profile == PRODUCTION_PROFILE) return Rejection.PRODUCTION_PARAMETERS_UNAPPROVED;
            return Rejection.UNKNOWN_PROFILE;
        }
    }

    private static int u16(ByteBuffer header, int offset) {
        return header.getShort(offset) & 0xffff;
    }
}
