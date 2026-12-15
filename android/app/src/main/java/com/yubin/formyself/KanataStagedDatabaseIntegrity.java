package com.yubin.formyself;

import android.database.Cursor;

import net.zetetic.database.sqlcipher.SQLiteDatabase;

/** Read-only checks on a caller-owned, isolated staging database. No install authority. */
final class KanataStagedDatabaseIntegrity {
    private KanataStagedDatabaseIntegrity() {}

    /** Returns the first logical failure in check order; driver errors propagate to the owner. */
    static String firstFailure(SQLiteDatabase db) {
        try (Cursor cursor = db.rawQuery("PRAGMA integrity_check", new Object[0])) {
            if (!cursor.moveToFirst()) return "empty-scalar:PRAGMA integrity_check";
            if (!"ok".equals(cursor.getString(0))) return "staging-integrity";
        }
        try (Cursor cursor = db.rawQuery("PRAGMA cipher_integrity_check", new Object[0])) {
            if (cursor.moveToNext()) return "staging-cipher-integrity";
        }
        try (Cursor cursor = db.rawQuery("SELECT * FROM pragma_foreign_key_check", new Object[0])) {
            if (cursor.moveToNext()) return "staging-fk";
        }
        return null;
    }
}
