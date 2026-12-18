package com.yubin.formyself;

import android.os.Looper;
import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONObject;

/**
 * Single-use native, read-only key material. The caller authenticates the captured header,
 * derives outside the durable lock, then rechecks the complete pin under that lock before open.
 * This owns key material only; it grants no session, route, lease or write authority.
 */
final class KanataP7NativeReadOnlyOpenKey implements AutoCloseable {
    private final Thread worker = Thread.currentThread();
    private byte[] rawKey;
    private boolean used;

    private KanataP7NativeReadOnlyOpenKey(byte[] rawKey) {
        this.rawKey = rawKey;
    }

    static KanataP7NativeReadOnlyOpenKey deriveOutsideLock(char[] password, JSONObject capturedHeader)
            throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper() || password == null || password.length < 4
                || password.length > 1024 || capturedHeader == null) {
            throw new IOException("P7_NATIVE_READ_KEY_CONTEXT");
        }
        byte[] kek = null;
        byte[] dek = null;
        try {
            kek = KanataP7NativeCredentialKdf.derive(password, capturedHeader.getString("salt"));
            dek = KanataKeyEnvelope.unwrap(kek, capturedHeader);
            System.loadLibrary("sqlcipher");
            return new KanataP7NativeReadOnlyOpenKey(KanataKeyEnvelope.rawSqlCipherKey(dek));
        } finally {
            if (kek != null) Arrays.fill(kek, (byte) 0);
            if (dek != null) Arrays.fill(dek, (byte) 0);
        }
    }

    SQLiteDatabase openPinnedReadOnly(File database) throws IOException {
        if (Thread.currentThread() != worker || rawKey == null || used || database == null || !database.isAbsolute()) {
            throw new IOException("P7_NATIVE_READ_KEY_INELIGIBLE");
        }
        used = true;
        // Keep the native bytes alive through connection close in case the driver retains them.
        return SQLiteDatabase.openDatabase(database.getPath(), rawKey, null,
                SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                (unused, error) -> {}, null);
    }

    @Override public void close() {
        if (rawKey != null) { Arrays.fill(rawKey, (byte) 0); rawKey = null; }
    }
}
