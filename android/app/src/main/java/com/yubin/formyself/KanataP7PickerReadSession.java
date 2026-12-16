package com.yubin.formyself;

import java.io.IOException;

/**
 * In-memory, single-request native lifecycle binding for a document read.
 * Not an OS grant, package approval, write authority, or persisted resume token.
 */
final class KanataP7PickerReadSession {
    static final class Ticket {
        private Ticket() {}
    }

    private enum Phase { IDLE, PICKER, MATCHED, READING, CLOSED }
    private Phase phase = Phase.IDLE;
    private boolean foreground;
    private Ticket ticket;

    synchronized void onForeground() {
        if (phase != Phase.CLOSED) foreground = true;
    }

    synchronized void onBackground() {
        if (foreground && (phase == Phase.MATCHED || phase == Phase.READING)) close();
        foreground = false;
    }

    synchronized Ticket begin() throws IOException {
        if (!foreground || phase != Phase.IDLE) throw refused();
        ticket = new Ticket();
        phase = Phase.PICKER;
        return ticket;
    }

    synchronized void acceptMatchingResult(Ticket incoming, boolean hasSelection) {
        if (incoming == null || incoming != ticket) return;
        if (phase != Phase.PICKER || !hasSelection) {
            close();
            return;
        }
        // Android may deliver onActivityResult before onResume. No work is
        // authorized until the same Activity returns to the foreground.
        phase = Phase.MATCHED;
    }

    synchronized KanataP7BoundedDocumentInput.OwnerGuard claim(Ticket incoming) throws IOException {
        if (incoming == null || incoming != ticket || !foreground || phase != Phase.MATCHED) throw refused();
        phase = Phase.READING;
        return () -> assertReading(incoming);
    }

    synchronized void close() {
        phase = Phase.CLOSED;
        foreground = false;
        ticket = null;
    }

    private synchronized void assertReading(Ticket incoming) throws IOException {
        if (!foreground || incoming != ticket || phase != Phase.READING) throw refused();
    }

    private static IOException refused() { return new IOException("P7_PICKER_READ_SESSION_INACTIVE"); }
}
