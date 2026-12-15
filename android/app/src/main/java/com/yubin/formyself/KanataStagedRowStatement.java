package com.yubin.formyself;

import net.zetetic.database.sqlcipher.SQLiteDatabase;
import net.zetetic.database.sqlcipher.SQLiteStatement;

/**
 * Binding only, not a validator or transaction owner. The native caller must
 * supply an isolated encrypted staging connection and validated row bytes.
 */
final class KanataStagedRowStatement implements AutoCloseable {
    private final SQLiteStatement statement;

    KanataStagedRowStatement(SQLiteDatabase staging) {
        statement = staging.compileStatement(
            "INSERT INTO staged_rows(table_id, seq, body) VALUES(?, ?, ?)");
    }

    void append(int tableId, long sequence, byte[] body) {
        statement.clearBindings();
        statement.bindLong(1, tableId);
        statement.bindLong(2, sequence);
        statement.bindBlob(3, body);
        statement.executeInsert();
    }

    @Override public void close() {
        statement.close();
    }
}
