package com.yubin.formyself;

import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;
import static com.yubin.formyself.KanataKpb1PublicHeaderAdmission.Rejection.*;
import static org.junit.Assert.*;

public class KanataKpb1PublicHeaderAdmissionTest {
    /** First 64 bytes of M6-01 portable/node_interop_populated.kpb1. */
    private static final String M6_VECTOR =
        "4b414e415441310000010001ff010000000927c0101112131415161718191a1b1c1d1e1f"
        + "202122232425262728292a2b2c2d2e2f010100010000000000000000";

    private static byte[] golden() {
        byte[] raw = new byte[M6_VECTOR.length() / 2];
        for (int i = 0; i < raw.length; i++) raw[i] = (byte) Integer.parseInt(M6_VECTOR.substring(2 * i, 2 * i + 2), 16);
        return raw;
    }

    private static final class Tracked extends ByteArrayInputStream {
        int total;
        boolean closed;
        Tracked(byte[] raw) { super(raw); }
        @Override public synchronized int read(byte[] bytes, int offset, int length) {
            int count = super.read(bytes, offset, Math.min(3, length));
            if (count > 0) total += count;
            return count;
        }
        @Override public void close() { closed = true; }
    }

    private static KanataKpb1PublicHeaderAdmission.Rejection probe(byte[] bytes) throws IOException {
        Tracked raw = new Tracked(bytes);
        var result = KanataKpb1PublicHeaderAdmission.inspectAndClose(
            new KanataP7BoundedDocumentInput(raw, KanataKpb1PublicHeaderAdmission.HEADER_BYTES, () -> {}));
        assertTrue(raw.closed);
        assertEquals(Math.min(bytes.length, 64), raw.total);
        return result;
    }

    @Test public void fullGoldenStreamStopsBeforeTheEnvelopeAndRejectsSynthetic() throws Exception {
        byte[] header = golden();
        assertEquals(64, header.length);
        assertEquals(SYNTHETIC_PROFILE, probe(Arrays.copyOf(header, 124)));
    }

    @Test public void changingOnlyProfileCannotAuthorizeTheSyntheticFixture() throws Exception {
        byte[] header = golden();
        header[12] = 0;
        assertEquals(PRODUCTION_PARAMETERS_UNAPPROVED, probe(header));
        Arrays.fill(header, 16, 20, (byte) 0xff);
        Arrays.fill(header, 54, 58, (byte) 0xff);
        assertEquals(PRODUCTION_PARAMETERS_UNAPPROVED, probe(header));
    }

    @Test public void unknownProfileHasSeparateRejection() throws Exception {
        byte[] header = golden();
        header[12] = 0;
        header[13] = 2;
        assertEquals(UNKNOWN_PROFILE, probe(header));
    }

    @Test public void allTruncationLengthsCloseAndFail() throws Exception {
        for (int count = 0; count < 64; count++) assertEquals(TRUNCATED_HEADER, probe(Arrays.copyOf(golden(), count)));
    }

    @Test public void structuralChecksPrecedeAnyProfileDecision() throws Exception {
        for (int offset : new int[]{0, 7, 8, 9, 10, 11, 52, 53}) {
            byte[] header = golden();
            header[12] = 0;
            header[offset] ^= 1;
            assertEquals(UNSUPPORTED_FORMAT, probe(header));
        }
        for (int offset : new int[]{14, 15, 58, 59, 60, 61, 62, 63}) {
            byte[] header = golden();
            header[12] = 0;
            header[offset] = 1;
            assertEquals(INVALID_STRUCTURE, probe(header));
        }
    }

    @Test public void ownerLossStopsBeforeAnyProviderBytes() throws Exception {
        Tracked raw = new Tracked(golden());
        var bounded = new KanataP7BoundedDocumentInput(raw, 64, () -> { throw new IOException("private"); });
        assertEquals("P7_DOCUMENT_READ_FAILED",
            assertThrows(IOException.class, () -> KanataKpb1PublicHeaderAdmission.inspectAndClose(bounded)).getMessage());
        assertEquals(0, raw.total);
        assertTrue(raw.closed);
    }
}
