package com.yubin.formyself;

import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONObject;
import java.util.Map;
import java.util.ArrayList;

/** Shared fixed-catalog projection. Caller owns native authentication and the pinned database. */
final class KanataP7NativeConversationQuery {
    private KanataP7NativeConversationQuery() {}
    static Map<String, Object> read(SQLiteDatabase readDb, JSONObject catalog,
            KanataP7NativeChatCommand.Request checked) throws Exception {
        if (checked == null || checked.kind() != KanataP7NativeChatCommand.Kind.READ_CONVERSATION)
            throw new IllegalArgumentException("P7_PREVIEW_REFUSED");
        checked = KanataP7NativeChatCommand.parse(Map.of("type", "readConversation",
                "worldId", checked.worldId(), "conversationId", checked.conversationId()));
        // Fixed catalog ID of messageQueries.recentTranscript, not caller-supplied SQL.
        var query = catalog.getJSONObject("statements")
                .getJSONObject("9467aa84265e5ef2202eaed8462887bac4fa20cd8ada2a809b804b0d9d15410e");
        if (!("business".equals(query.optString("phase")) && "query".equals(query.optString("mode"))
                && query.getInt("arity") == 3)) throw new IllegalStateException("P7_PREVIEW_REFUSED");
        var rows = new ArrayList<KanataP7NativeChatReadReply.VisibleRow>();
        try (var cursor = readDb.rawQuery(query.getString("sql"),
                new Object[] {checked.worldId(), checked.conversationId(), 51})) {
            int world = cursor.getColumnIndexOrThrow("world_id");
            int conversation = cursor.getColumnIndexOrThrow("conversation_id");
            int id = cursor.getColumnIndexOrThrow("id");
            int role = cursor.getColumnIndexOrThrow("role");
            int deleted = cursor.getColumnIndexOrThrow("deleted");
            int text = cursor.getColumnIndexOrThrow("content");
            int clipped = cursor.getColumnIndexOrThrow("content_chunked");
            while (cursor.moveToNext()) {
                if (!(rows.size() < 51)) throw new IllegalStateException("P7_PREVIEW_REFUSED");
                boolean redacted = cursor.getInt(deleted) != 0;
                rows.add(new KanataP7NativeChatReadReply.VisibleRow(cursor.getString(world),
                        cursor.getString(conversation), cursor.getString(id), cursor.getString(role),
                        redacted ? "（已删除的原始记录）" : cursor.getString(text),
                        !redacted && cursor.getInt(clipped) != 0));
            }
        }
        return KanataP7NativeChatReadReply.project(checked, rows);
    }

}
