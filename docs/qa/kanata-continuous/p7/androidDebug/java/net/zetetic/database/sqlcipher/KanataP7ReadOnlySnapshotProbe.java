package net.zetetic.database.sqlcipher;

/**
 * API-34 .p7qa instrumentation aid only. Same pinned-AAR session entry used by M6 N02;
 * public beginTransactionReadOnly does not supply this true DEFERRED mode in this AAR.
 */
public final class KanataP7ReadOnlySnapshotProbe {
    private KanataP7ReadOnlySnapshotProbe() {}

    public static void beginDeferred(SQLiteDatabase readOnly) {
        if (!readOnly.isReadOnly()) throw new IllegalArgumentException("Read-only connection required");
        readOnly.getThreadSession().beginTransaction(SQLiteSession.TRANSACTION_MODE_DEFERRED, null,
                readOnly.getThreadDefaultConnectionFlags(true), null);
    }
}
