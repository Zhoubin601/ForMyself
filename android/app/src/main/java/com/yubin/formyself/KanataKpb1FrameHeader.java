package com.yubin.formyself;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * KPB1 v1 / suite 1 fixed frame header. Checks unsigned lengths before a caller
 * allocates frame buffers. The caller must supply the separately approved profile
 * limit and validate frame type/ordering, auth, and total package budgets itself.
 */
final class KanataKpb1FrameHeader {
    static final int SIZE = 20;
    private static final int TAG_SIZE = 16;
    enum Error { HEADER_SIZE, FRAME_LIMIT, CIPHER_LENGTH }

    static final class Rejected extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
        final Error error;

        Rejected(Error error) {
            super(error.name());
            this.error = error;
        }
    }

    final int streamId, type, flags, plainLen, cipherLen;
    // Preserve all 64 wire bits; frame-order policy must compare using its own domain.
    final long index;

    private KanataKpb1FrameHeader(int streamId, int type, int flags, long index, int plainLen, int cipherLen) {
        this.streamId = streamId;
        this.type = type;
        this.flags = flags;
        this.index = index;
        this.plainLen = plainLen;
        this.cipherLen = cipherLen;
    }

    static KanataKpb1FrameHeader parse(byte[] raw, int maxPlainBytes) {
        if (raw == null || raw.length != SIZE) throw new Rejected(Error.HEADER_SIZE);
        if (maxPlainBytes <= 0 || maxPlainBytes > Integer.MAX_VALUE - TAG_SIZE) {
            throw new IllegalArgumentException("KPB1_FRAME_POLICY_INVALID");
        }
        ByteBuffer header = ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN);
        long plain = header.getInt(12) & 0xffff_ffffL;
        long cipher = header.getInt(16) & 0xffff_ffffL;
        if (plain > maxPlainBytes || cipher > maxPlainBytes + TAG_SIZE) {
            throw new Rejected(Error.FRAME_LIMIT);
        }
        if (cipher != plain + TAG_SIZE) throw new Rejected(Error.CIPHER_LENGTH);
        return new KanataKpb1FrameHeader(header.getShort(0) & 0xffff, header.get(2) & 0xff,
            header.get(3) & 0xff, header.getLong(4), (int) plain, (int) cipher);
    }
}
