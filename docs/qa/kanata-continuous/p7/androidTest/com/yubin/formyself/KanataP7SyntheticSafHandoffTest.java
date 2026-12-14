package com.yubin.formyself;

import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.UnaryOperator;

import static org.junit.Assert.*;
import static com.yubin.formyself.KanataP7SyntheticSafHandoff.Outcome.*;

public class KanataP7SyntheticSafHandoffTest {
    private static class Memory implements KanataP7SyntheticSafHandoff.Transport {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        boolean writeClosed, readClosed, readOpened;
        UnaryOperator<byte[]> transform = bytes -> bytes;
        @Override public OutputStream openOutput() {
            return new OutputStream() {
                @Override public void write(int value) { bytes.write(value); }
                @Override public void close() { writeClosed = true; }
            };
        }
        @Override public InputStream openReadback() throws IOException {
            assertTrue(writeClosed);
            readOpened = true;
            return new ByteArrayInputStream(transform.apply(bytes.toByteArray())) {
                @Override public int read(byte[] b, int off, int len) { return super.read(b, off, Math.min(7, len)); }
                @Override public void close() { readClosed = true; }
            };
        }
    }

    @Test public void verifiesExactBoundedDigestAndEofWithShortProviderReads() {
        Memory io = new Memory();
        assertEquals(VERIFIED, KanataP7SyntheticSafHandoff.copy(io, () -> true));
        assertEquals(KanataP7SyntheticSafHandoff.FIXTURE_BYTES, io.bytes.size());
        assertEquals(0x5a, io.bytes.toByteArray()[0]);
        assertTrue(io.writeClosed && io.readClosed);
    }

    @Test public void detectsShortWriteEvenWhenWriteAcknowledged() {
        Memory io = new Memory();
        io.transform = bytes -> Arrays.copyOf(bytes, bytes.length - 1);
        assertEquals(SHORT_READBACK, KanataP7SyntheticSafHandoff.copy(io, () -> true));
        assertTrue(io.readClosed);
    }

    @Test public void detectsTrailingOutputAndDigestMismatch() {
        Memory io = new Memory();
        io.transform = bytes -> Arrays.copyOf(bytes, bytes.length + 1);
        assertEquals(TRAILING_DATA, KanataP7SyntheticSafHandoff.copy(io, () -> true));
        assertTrue(io.readClosed);
        io = new Memory();
        io.transform = bytes -> { bytes[7] ^= 1; return bytes; };
        assertEquals(DIGEST_MISMATCH, KanataP7SyntheticSafHandoff.copy(io, () -> true));
        assertTrue(io.readClosed);
    }

    @Test public void missingOutputOrReadbackNotSuccess() {
        Memory failedWrite = new Memory() {
            @Override public OutputStream openOutput() { return null; }
        };
        assertEquals(WRITE_FAILED, KanataP7SyntheticSafHandoff.copy(failedWrite, () -> true));
        assertFalse(failedWrite.readOpened);
        Memory failedRead = new Memory() {
            @Override public InputStream openReadback() { throw new SecurityException("provider detail must not escape"); }
        };
        assertEquals(CANNOT_VERIFY, KanataP7SyntheticSafHandoff.copy(failedRead, () -> true));
        assertTrue(failedRead.writeClosed);
    }

    @Test public void cancellationDuringWriteOrReadNeverVerifies() {
        AtomicBoolean live = new AtomicBoolean(true);
        Memory interrupted = new Memory() {
            @Override public OutputStream openOutput() {
                OutputStream delegate = super.openOutput();
                return new OutputStream() {
                    @Override public void write(int value) throws IOException { delegate.write(value); live.set(false); }
                    @Override public void close() throws IOException { delegate.close(); }
                };
            }
        };
        assertEquals(CANCELLED, KanataP7SyntheticSafHandoff.copy(interrupted, live::get));
        assertTrue(interrupted.writeClosed);
        assertFalse(interrupted.readOpened);
        live.set(true);
        Memory readCancelled = new Memory() {
            @Override public InputStream openReadback() throws IOException {
                InputStream read = super.openReadback();
                live.set(false);
                return read;
            }
        };
        assertEquals(CANCELLED, KanataP7SyntheticSafHandoff.copy(readCancelled, live::get));
        assertTrue(readCancelled.writeClosed && readCancelled.readClosed);
    }

    @Test public void readCloseFailureOverridesOtherwiseSuccessfulVerification() {
        Memory io = new Memory() {
            @Override public InputStream openReadback() {
                return new ByteArrayInputStream(bytes.toByteArray()) {
                    @Override public void close() throws IOException { throw new IOException("provider close failed"); }
                };
            }
        };
        assertEquals(CANNOT_VERIFY, KanataP7SyntheticSafHandoff.copy(io, () -> true));
    }

    @Test public void zeroProgressFailsAndClosesWithoutRetryLoop() {
        AtomicBoolean closed = new AtomicBoolean();
        Memory io = new Memory() {
            @Override public InputStream openReadback() {
                return new InputStream() {
                    @Override public int read() { return -1; }
                    @Override public int read(byte[] b, int off, int len) { return 0; }
                    @Override public void close() { closed.set(true); }
                };
            }
        };
        assertEquals(CANNOT_VERIFY, KanataP7SyntheticSafHandoff.copy(io, () -> true));
        assertTrue(closed.get());
    }
}
