package com.yubin.formyself;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure wire projection for an already authorized, visible recent-chat page.
 * It owns neither a query nor a connection. Do not pass raw or hidden rows:
 * the caller must enforce message visibility and the exact native session.
 */
final class KanataP7NativeChatReadReply {
    private static final int ROW_LIMIT = 50;
    private static final int TEXT_UNITS = 4096;
    private static final int PAGE_UNITS = 65536;

    record VisibleRow(String worldId, String conversationId, String id, String role,
                      String preview, boolean sourceTruncated) {
        @Override public String toString() { return "P7VisibleChatRow"; }
    }

    private KanataP7NativeChatReadReply() {}

    static Map<String, Object> project(KanataP7NativeChatCommand.Request request, List<VisibleRow> rows) {
        if (request == null || request.kind() != KanataP7NativeChatCommand.Kind.READ_CONVERSATION
                || request.worldId() == null || request.conversationId() == null
                || rows == null || rows.size() > ROW_LIMIT + 1) throw invalid();
        request = KanataP7NativeChatCommand.parse(Map.of(
                "type", "readConversation", "worldId", request.worldId(),
                "conversationId", request.conversationId()));
        var messageIds = new HashSet<String>();
        for (var row : rows) {
            if (row == null || !request.worldId().equals(row.worldId())
                    || !request.conversationId().equals(row.conversationId())
                    || !("user".equals(row.role()) || "assistant".equals(row.role()))
                    || row.preview() == null || row.preview().length() > 2 * TEXT_UNITS) throw invalid();
            KanataP7NativeChatCommand.requireText(row.id(), 128);
            // All selected rows (including the omitted lookahead row) must be unambiguous.
            if (!messageIds.add(row.id())) throw invalid();
        }

        var page = new ArrayList<Map<String, Object>>();
        int remaining = PAGE_UNITS;
        boolean hasMore = rows.size() > ROW_LIMIT;
        for (int i = 0; i < Math.min(rows.size(), ROW_LIMIT); i++) {
            var row = rows.get(i);
            if (remaining == 0) {
                hasMore = true;
                break;
            }
            int allowance = Math.min(TEXT_UNITS, remaining);
            int end = Math.min(row.preview().length(), allowance);
            if (end < row.preview().length() && end > 0
                    && Character.isHighSurrogate(row.preview().charAt(end - 1))
                    && Character.isLowSurrogate(row.preview().charAt(end))) end--;
            var message = new LinkedHashMap<String, Object>();
            message.put("id", row.id());
            message.put("role", row.role());
            message.put("text", row.preview().substring(0, end));
            if (row.sourceTruncated() || end < row.preview().length()) message.put("truncated", true);
            page.add(Map.copyOf(message));
            remaining -= end;
        }
        var data = new LinkedHashMap<String, Object>();
        data.put("worldId", request.worldId());
        data.put("conversationId", request.conversationId());
        data.put("messages", List.copyOf(page));
        if (hasMore) data.put("hasMore", true);
        return Map.of("state", "OK", "data", Map.copyOf(data));
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("P7_NATIVE_CHAT_READ_REPLY_INVALID");
    }
}
