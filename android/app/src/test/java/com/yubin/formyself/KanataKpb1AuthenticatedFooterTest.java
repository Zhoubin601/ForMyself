package com.yubin.formyself;

import static org.junit.Assert.*;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.Test;

public final class KanataKpb1AuthenticatedFooterTest {
    private static final byte[] KEY = new byte[32], AAD = new byte[32], TRANSCRIPT = new byte[32];
    private static final int PLAIN = 2152, WIRE = PLAIN + 36;

    @Test public void opensAuthenticatedFooterAndChecksEofOnSameStream() throws Exception {
        byte[] wire = fixture(false);
        var chunked = new ByteArrayInputStream(wire) {
            @Override public synchronized int read(byte[] out, int off, int len) {
                return super.read(out, off, Math.min(len, 7));
            }
        };
        var found = read(chunked, WIRE, TRANSCRIPT, new AtomicBoolean());
        assertEquals(50, found.size());
        assertEquals(11, found.get(0).tableId());
        assertEquals(60, found.get(49).tableId());
        assertEquals(49L, found.get(49).rowCountBits());
        assertEquals(0, chunked.available());
    }

    @Test public void rejectsTamperTruncationTrailingBytesAndBudgetOverrun() throws Exception {
        byte[] valid = fixture(false), modified = valid.clone();
        modified[modified.length - 1] ^= 1;
        reject("footer-decrypt", modified, WIRE, TRANSCRIPT);
        reject("unexpected-eof", Arrays.copyOf(valid, valid.length - 1), WIRE, TRANSCRIPT);
        reject("trailing-data", Arrays.copyOf(valid, valid.length + 1), WIRE + 1, TRANSCRIPT);
        reject("package-size", valid, WIRE - 1, TRANSCRIPT);
    }

    @Test public void requiresMatchingAuthenticatedTranscriptAndTrustedTableOrder() throws Exception {
        byte[] changed = TRANSCRIPT.clone();
        changed[0] = 1;
        reject("footer-transcript-mismatch", fixture(false), WIRE, changed);
        reject("footer-table-order", fixture(true), WIRE, TRANSCRIPT);
    }

    @Test public void boundedReadRejectsZeroProgressAndCancellationWithoutAcceptingFooter() throws Exception {
        int[] reads = {0};
        var silent = new InputStream() {
            @Override public int read() { fail("single-byte API should not be used"); return -1; }
            @Override public int read(byte[] out, int off, int len) { reads[0]++; return 0; }
        };
        assertEquals("reader-zero-progress", assertThrows(KanataKpb1AuthenticatedFooter.Rejected.class,
                () -> read(silent, WIRE, TRANSCRIPT, new AtomicBoolean())).stage);
        assertEquals(8, reads[0]);
        assertEquals("cancelled", assertThrows(KanataKpb1AuthenticatedFooter.Rejected.class,
                () -> read(silent, WIRE, TRANSCRIPT, new AtomicBoolean(true))).stage);
        assertEquals(8, reads[0]);
    }

    private static byte[] fixture(boolean wrongRoster) throws Exception {
        byte[] header = ByteBuffer.allocate(20).putShort((short) 0).put((byte) 3).put((byte) 0)
                .putLong(0).putInt(PLAIN).putInt(PLAIN + 16).array();
        var body = ByteBuffer.allocate(PLAIN).putInt(4).putLong(792).putLong(856).put(TRANSCRIPT);
        for (int i = 0; i < 50; i++) {
            body.putShort((short) (wrongRoster && i == 49 ? 61 : i + 11)).putLong(i).put(new byte[32]);
        }
        byte[] nonce = new byte[12];
        nonce[2] = 3;
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(KEY, "AES"), new GCMParameterSpec(128, nonce));
        cipher.updateAAD(AAD);
        cipher.updateAAD(header);
        return ByteBuffer.allocate(WIRE).put(header).put(cipher.doFinal(body.array())).array();
    }

    private static List<KanataKpb1FooterRoster.Entry> read(InputStream source,
            long budget, byte[] transcript, AtomicBoolean cancelled) {
        return KanataKpb1AuthenticatedFooter.read(source, KEY, AAD, budget, 65536, 4, 792, 856,
                transcript, i -> i + 11, cancelled);
    }

    private static void reject(String stage, byte[] fixture, long budget, byte[] transcript) {
        assertEquals(stage, assertThrows(KanataKpb1AuthenticatedFooter.Rejected.class,
                () -> read(new ByteArrayInputStream(fixture), budget, transcript, new AtomicBoolean())).stage);
    }
}
