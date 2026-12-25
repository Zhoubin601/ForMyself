package com.yubin.formyself;

import android.database.Cursor;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import net.zetetic.database.sqlcipher.SQLiteStatement;
import org.json.JSONObject;
import java.util.Map;
import java.util.LinkedHashMap;

/** Fixed business-catalog operations on an already authorized native connection or write transaction.
 * No lease, authorization, transaction creation, or commit is granted by this adapter.
 */
final class KanataP7NativeTurnSqlTransaction {
    private KanataP7NativeTurnSqlTransaction() {}
    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException(reason);
    }
    private static void bindValue(SQLiteStatement command, int index, Object value) {
        if (value == null) command.bindNull(index);
        else if (value instanceof String text) command.bindString(index, text);
        else if (value instanceof Integer || value instanceof Long) command.bindLong(index, ((Number) value).longValue());
        else throw new IllegalArgumentException("STATEMENT_DENIED");
    }

    static KanataP7NativeTurnWrite.Transaction bind(SQLiteDatabase database, JSONObject catalog) {
        return bindMode(database, catalog, true);
    }

    // Context observation is an authenticated read, not a write transaction. This
    // adapter can never execute a write, even if a transaction opens later.
    static KanataP7NativeTurnWrite.Transaction observe(SQLiteDatabase database, JSONObject catalog) {
        return bindMode(database, catalog, false);
    }

    private static KanataP7NativeTurnWrite.Transaction bindMode(SQLiteDatabase database, JSONObject catalog,
            boolean writable) {
        if (database == null || catalog == null || !database.isOpen()
                || (writable && (!database.inTransaction() || database.isReadOnly())))
            throw new IllegalStateException("P7_NATIVE_TURN_TRANSACTION_REQUIRED");
        final Thread owner = Thread.currentThread();
        return new KanataP7NativeTurnWrite.Transaction() {
            private JSONObject entry(KanataP7NativeTurnWrite.Statement statement, boolean write, Object[] args)
                    throws Exception {
                require(Thread.currentThread() == owner && database.isOpen()
                        && (!writable || (database.inTransaction() && !database.isReadOnly()))
                        && (!write || writable) && statement.write == write && statement.arity == args.length,
                        "STATEMENT_DENIED");
                var found = catalog.getJSONObject("statements").getJSONObject(statement.catalogId);
                require("business".equals(found.optString("phase"))
                        && (write ? "write" : "query").equals(found.optString("mode"))
                        && found.getInt("arity") == args.length, "STATEMENT_DENIED");
                return found;
            }
            @Override public Map<String, Object> one(KanataP7NativeTurnWrite.Statement statement,
                    Object... args) throws Exception {
                var item = entry(statement, false, args);
                // Keep all wider world identity/background and extension fields out of this projection.
                String[] fields = switch (statement) {
                    case CONVERSATION -> new String[]{"id", "world_id", "type", "revision"};
                    case STATE, LATEST, NEWEST -> new String[]{"id", "revision", "created_at", "status", "deleted", "sender_id"};
                    case REPLY_SOURCE -> new String[]{"id", "world_id", "conversation_id", "role", "sender_type",
                            "sender_id", "sender_name_snapshot", "content", "created_at", "revision", "status",
                            "turn_id", "batch_id", "deleted", "reply_to_message_id", "reply_to_revision", "content_chunked", "name_chunked"};
                    case SPEAKER -> new String[]{"id", "name"};
                    case SPEAKER_HISTORY -> new String[]{"id", "revision"};
                    case SPEAKER_REVISION -> new String[]{"revision"};
                    case COMPLETED -> new String[]{"id", "revision", "sender_id"};
                    case LIFE_SOURCE -> new String[]{"grant_id","instance_id","module_id","grant_revision","fingerprint"};
                    case MESSAGE_DETAIL -> new String[]{"part"};
                    case IDENTITY -> new String[]{"table_name"};
                    case WORLD -> new String[]{"id", "identity_id", "archived"};
                    case WORLD_IDENTITY -> new String[]{"world_id", "id", "display_name"};
                    case PRIOR -> new String[]{"id", "state"};
                    case PENDING -> new String[]{"id", "deferred_message_id", "deferred_revision", "not_before", "deferred_expires_at"};
                    case DEFERRED_HEADER -> new String[]{"world_id","id","kind","state","source_revision","attempt","not_before","lease_until","conversation_id","idempotency_key","has_reply","source_count"};
                    case DEFERRED_LINK -> new String[]{"id","revision"};
                    default -> throw new IllegalStateException("STATEMENT_DENIED");
                };
                try (Cursor row = database.rawQuery(item.getString("sql"), args)) {
                    if (!row.moveToNext()) return null;
                    var output = new LinkedHashMap<String, Object>();
                    for (String field : fields) {
                        int col = row.getColumnIndexOrThrow(field);
                        output.put(field, switch (row.getType(col)) {
                            case Cursor.FIELD_TYPE_NULL -> null;
                            case Cursor.FIELD_TYPE_INTEGER -> row.getLong(col);
                            case Cursor.FIELD_TYPE_STRING -> row.getString(col);
                            default -> throw new IllegalStateException("STATEMENT_DENIED");
                        });
                    }
                    require(!row.moveToNext(), "P7_NATIVE_TURN_REFUSED");
                    return output;
                }
            }
            @Override public int execute(KanataP7NativeTurnWrite.Statement statement, Object... args) throws Exception {
                var item = entry(statement, true, args);
                try (SQLiteStatement write = database.compileStatement(item.getString("sql"))) {
                    for (int i = 0; i < args.length; i++) bindValue(write, i + 1, args[i]);
                    return write.executeUpdateDelete();
                }
            }
        };
    }

}
