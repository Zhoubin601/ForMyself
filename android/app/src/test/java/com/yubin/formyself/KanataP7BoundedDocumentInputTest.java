package com.yubin.formyself;

import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.Assert.*;

public class KanataP7BoundedDocumentInputTest {
    private static final class Tracked extends ByteArrayInputStream {
        int calls;
        int requested;
        boolean closed;
        Tracked(byte... data) { super(data); }
        @Override public synchronized int read(byte[] b, int off, int len) {
            calls++;
            requested = len;
            return super.read(b, off, len);
        }
        @Override public void close() { closed = true; }
    }

    @Test public void exactCapIsNotTruncatedAndEofIsStable() throws Exception {
        Tracked raw = new Tracked((byte) 4, (byte) 5);
        try (KanataP7BoundedDocumentInput in = new KanataP7BoundedDocumentInput(raw, 2, () -> {})) {
            byte[] buffer = new byte[8];
            assertEquals(2, in.read(buffer, 2, 5));
            assertEquals(2, raw.requested);
            assertEquals(4, buffer[2]);
            assertEquals(5, buffer[3]);
            assertEquals(-1, in.read());
            assertEquals(-1, in.read());
        }
        assertTrue(raw.closed);
    }

    @Test public void extraByteFailsRatherThanReturningAnApparentlyCompleteDocument() throws Exception {
        Tracked raw = new Tracked((byte) 6, (byte) 7);
        KanataP7BoundedDocumentInput in = new KanataP7BoundedDocumentInput(raw, 1, () -> {});
        assertEquals(6, in.read());
        assertEquals("P7_DOCUMENT_TOO_LARGE", assertThrows(IOException.class, in::read).getMessage());
        assertTrue(raw.closed);
        assertEquals("P7_DOCUMENT_CLOSED", assertThrows(IOException.class, in::read).getMessage());
    }

    @Test public void staleOwnerIsRejectedBeforeProviderIo() throws Exception {
        Tracked raw = new Tracked((byte) 1);
        KanataP7BoundedDocumentInput in = new KanataP7BoundedDocumentInput(raw, 2,
            () -> { throw new IOException("private owner state"); });
        assertEquals("P7_DOCUMENT_READ_FAILED", assertThrows(IOException.class, in::read).getMessage());
        assertEquals(0, raw.calls);
        assertTrue(raw.closed);
    }

    @Test public void ownerLostDuringReadClearsCallerBufferAndCloses() throws Exception {
        Tracked raw = new Tracked((byte) 5);
        AtomicBoolean first = new AtomicBoolean(true);
        KanataP7BoundedDocumentInput in = new KanataP7BoundedDocumentInput(raw, 1,
            () -> { if (!first.getAndSet(false)) throw new IOException("changed"); });
        byte[] b = new byte[]{9, 9, 9};
        assertThrows(IOException.class, () -> in.read(b, 1, 1));
        assertArrayEquals(new byte[]{9, 0, 9}, b);
        assertTrue(raw.closed);
    }

    @Test public void providerZeroProgressFailsWithoutRetryLoop() throws Exception {
        KanataP7BoundedDocumentInput in = new KanataP7BoundedDocumentInput(new java.io.InputStream() {
            @Override public int read() { return -1; }
            @Override public int read(byte[] b, int off, int len) { return 0; }
        }, 10, () -> {});
        assertEquals("P7_DOCUMENT_NO_PROGRESS", assertThrows(IOException.class, in::read).getMessage());
    }

    @Test public void callerMustSupplyPositiveBound() {
        assertThrows(IllegalArgumentException.class,
            () -> new KanataP7BoundedDocumentInput(new Tracked(), 0, () -> {}));
    }
}
