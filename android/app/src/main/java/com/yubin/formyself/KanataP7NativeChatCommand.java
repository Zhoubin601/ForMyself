package com.yubin.formyself;

import java.util.Map;

/**
 * Syntax-only boundary for the future private native chat transport.
 * A parsed command grants no access: the SQLite worker must separately verify
 * the actual native session and both scope IDs before dispatch and at write commit.
 * This class does not register an entry point or execute SQL.
 */
final class KanataP7NativeChatCommand {
    enum Kind { READ_CONVERSATION, SEND_MESSAGE }

    record Request(Kind kind, String worldId, String conversationId, String text) {
        // Do not place stored chat scope or message content in incidental log output.
        @Override public String toString() {
            return "P7NativeChatRequest[" + kind + "]";
        }
    }

    private KanataP7NativeChatCommand() {}

    static Request parse(Map<?, ?> input) {
        if (input == null) throw invalid();
        Object type = input.get("type");
        if (!"readConversation".equals(type) && !"sendMessage".equals(type)) throw invalid();
        boolean read = "readConversation".equals(type);
        if (input.size() != (read ? 3 : 4)) throw invalid();
        String world = requireText(input.get("worldId"), 128);
        String conversation = requireText(input.get("conversationId"), 128);
        String text = read ? null : requireText(input.get("text"), 16_000);
        return new Request(read ? Kind.READ_CONVERSATION : Kind.SEND_MESSAGE, world, conversation, text);
    }

    private static String requireText(Object value, int maxUnits) {
        if (!(value instanceof String text) || text.isEmpty() || text.length() > maxUnits) throw invalid();
        // Match the renderer's blank check without trimming or rewriting a scope ID.
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (!(c >= '\t' && c <= '\r' || c == ' ' || c == '\u00a0' || c == '\u1680'
                    || c >= '\u2000' && c <= '\u200a' || c == 0x2028 || c == 0x2029
                    || c == '\u202f' || c == '\u205f' || c == '\u3000' || c == '\ufeff')) return text;
        }
        throw invalid();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("P7_NATIVE_CHAT_COMMAND_INVALID");
    }
}
