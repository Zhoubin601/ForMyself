package com.yubin.formyself;

import org.junit.Test;
import java.nio.ByteBuffer;
import java.util.Arrays;
import static com.yubin.formyself.KanataKpb1FrameHeader.Error.*;
import static org.junit.Assert.*;

public class KanataKpb1FrameHeaderTest {
    // Node M6-01 node_interop_populated.kpb1, frame headers at 124, 200, 2104.
    static final String MANIFEST = "0000010000000000000000000000002800000038";
    static final String DATA = "0001020100000000000000000000074c0000075c";
    static final String FOOTER = "0000030000000000000000000000086800000878";

    static byte[] bytes(String hex) {
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) out[i] = (byte) Integer.parseInt(hex.substring(2*i, 2*i+2), 16);
        return out;
    }

    @Test public void m6GoldenFramesHaveExpectedFields() {
        String[] hex = { MANIFEST, DATA, FOOTER };
        int[][] expected = { {0,1,0,40,56}, {1,2,1,1868,1884}, {0,3,0,2152,2168} };
        for (int i = 0; i < hex.length; i++) {
            var h = KanataKpb1FrameHeader.parse(bytes(hex[i]), 65536);
            assertArrayEquals(expected[i], new int[]{h.streamId,h.type,h.flags,h.plainLen,h.cipherLen});
            assertEquals(0L, h.index);
        }
    }

    @Test public void exactSizeAndExplicitBoundAreRequired() {
        assertEquals(HEADER_SIZE, assertThrows(KanataKpb1FrameHeader.Rejected.class,
            () -> KanataKpb1FrameHeader.parse(Arrays.copyOf(bytes(DATA), 19), 65536)).error);
        assertEquals(HEADER_SIZE, assertThrows(KanataKpb1FrameHeader.Rejected.class,
            () -> KanataKpb1FrameHeader.parse(Arrays.copyOf(bytes(DATA), 21), 65536)).error);
        assertThrows(IllegalArgumentException.class, () -> KanataKpb1FrameHeader.parse(bytes(DATA), 0));
        assertThrows(IllegalArgumentException.class, () -> KanataKpb1FrameHeader.parse(bytes(DATA), Integer.MAX_VALUE));
    }

    @Test public void unsignedBudgetFailurePrecedesLengthMismatch() {
        var raw = ByteBuffer.wrap(bytes(DATA));
        raw.putInt(16, -1);
        assertEquals(FRAME_LIMIT, assertThrows(KanataKpb1FrameHeader.Rejected.class,
            () -> KanataKpb1FrameHeader.parse(raw.array(), 65536)).error);
        raw.putInt(16, 1883);
        assertEquals(CIPHER_LENGTH, assertThrows(KanataKpb1FrameHeader.Rejected.class,
            () -> KanataKpb1FrameHeader.parse(raw.array(), 65536)).error);
    }

    @Test public void acceptsBoundAndPreservesUnsignedIndexBitsForCallerPolicy() {
        var raw = ByteBuffer.wrap(bytes(DATA)).putLong(4, Long.MIN_VALUE).putInt(12, 65536).putInt(16, 65552);
        var h = KanataKpb1FrameHeader.parse(raw.array(), 65536);
        assertEquals(65536, h.plainLen);
        assertEquals(65552, h.cipherLen);
        assertEquals(Long.MIN_VALUE, h.index);
    }
}
