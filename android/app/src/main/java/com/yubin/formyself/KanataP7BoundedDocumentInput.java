package com.yubin.formyself;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Objects;

/** Only a byte-bound, sequential read. This is not a KPB1 parser or a wire policy. */
final class KanataP7BoundedDocumentInput extends InputStream {
    @FunctionalInterface
    interface OwnerGuard { void assertCurrent() throws IOException; }

    private final InputStream source;
    private final OwnerGuard guard;
    private final byte[] single = new byte[1];
    private long remaining;
    private boolean closed;
    private boolean eof;

    KanataP7BoundedDocumentInput(InputStream source, long approvedMaxBytes, OwnerGuard guard) {
        this.source = Objects.requireNonNull(source);
        this.guard = Objects.requireNonNull(guard);
        if (approvedMaxBytes <= 0) throw new IllegalArgumentException("P7_DOCUMENT_LIMIT_REQUIRED");
        this.remaining = approvedMaxBytes;
    }

    @Override
    public synchronized int read() throws IOException {
        return read(single, 0, 1) < 0 ? -1 : single[0] & 0xff;
    }

    @Override
    public synchronized int read(byte[] buffer, int offset, int length) throws IOException {
        Objects.requireNonNull(buffer);
        if (offset < 0 || length < 0 || offset > buffer.length - length) throw new IndexOutOfBoundsException();
        if (closed) throw new IOException("P7_DOCUMENT_CLOSED");
        if (length == 0) return 0;
        int requested = (int) Math.min(length, remaining);
        try {
            guard.assertCurrent();
            if (eof) return -1;
            if (requested == 0) {
                // Distinguish exactly-at-limit from truncated over-limit; never deliver the extra byte.
                int extra = source.read();
                guard.assertCurrent();
                if (extra != -1) throw new IOException("P7_DOCUMENT_TOO_LARGE");
                eof = true;
                return -1;
            }
            int count = source.read(buffer, offset, requested);
            guard.assertCurrent();
            if (count == -1) {
                eof = true;
                return -1;
            }
            if (count <= 0 || count > requested) throw new IOException("P7_DOCUMENT_NO_PROGRESS");
            remaining -= count;
            return count;
        } catch (IOException | RuntimeException error) {
            Arrays.fill(buffer, offset, offset + requested, (byte) 0);
            try { close(); } catch (IOException ignored) { /* Already closed locally. */ }
            if (error instanceof IOException && ("P7_DOCUMENT_TOO_LARGE".equals(error.getMessage())
                || "P7_DOCUMENT_NO_PROGRESS".equals(error.getMessage()))) throw (IOException) error;
            throw new IOException("P7_DOCUMENT_READ_FAILED");
        }
    }

    @Override
    public synchronized void close() throws IOException {
        if (closed) return;
        closed = true;
        Arrays.fill(single, (byte) 0);
        try { source.close(); }
        catch (IOException | RuntimeException ignored) { throw new IOException("P7_DOCUMENT_CLOSE_FAILED"); }
    }
}
