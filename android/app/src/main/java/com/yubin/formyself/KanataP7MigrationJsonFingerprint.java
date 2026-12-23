package com.yubin.formyself;

import java.nio.CharBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Set;
import java.util.HashSet;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

/** Canonical typed JSON comparison, independent of member order and serialization
 * escape spelling. Unknown message properties must survive the legacy migration. */
final class KanataP7MigrationJsonFingerprint {
    private static final Set<String> MAPPED_MESSAGE_FIELDS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "id", "worldId", "conversationId", "role", "senderType", "senderId",
            "senderNameSnapshot", "content", "createdAt", "revision", "status", "turnId",
            "batchId", "deleted", "replyToMessageId", "replyToRevision", "lifeSources")));

    private KanataP7MigrationJsonFingerprint() {}

    static String legacyMessageExtensions(JSONObject row) throws Exception {
        JSONObject extensions = new JSONObject();
        for (var keys = row.keys(); keys.hasNext();) {
            String key = keys.next();
            if (!MAPPED_MESSAGE_FIELDS.contains(key)) extensions.put(key, row.get(key));
        }
        return digest(extensions);
    }

    static String storedMessageExtensions(String json) throws Exception {
        if (json == null) throw refused();
        JSONTokener tokener = new JSONTokener(json);
        Object value = tokener.nextValue();
        if (!(value instanceof JSONObject object) || tokener.nextClean() != 0) throw refused();
        return digest(object);
    }

    static String digest(JSONObject value) throws Exception {
        if (value == null) throw refused();
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update("kanata-native-migration-json-v1".getBytes(StandardCharsets.US_ASCII));
        append(digest, value, 0);
        byte[] result = digest.digest();
        try { return KanataP7MigrationMessageFingerprint.hex(result); }
        finally { Arrays.fill(result, (byte) 0); }
    }

    private static void append(MessageDigest digest, Object value, int depth) throws Exception {
        if (depth > 64) throw refused();
        if (value == null || value == JSONObject.NULL) digest.update((byte) 0);
        else if (value instanceof Boolean flag) digest.update(flag ? (byte) 2 : (byte) 1);
        else if (value instanceof String text) {
            digest.update((byte) 3);
            appendText(digest, text);
        } else if (value instanceof Number number) {
            double n = number.doubleValue();
            if (!Double.isFinite(n)) throw refused();
            // JS JSON numbers are IEEE-754 doubles, and stringify normalizes -0.
            digest.update((byte) 4);
            appendLong(digest, Double.doubleToLongBits(n == 0.0d ? 0.0d : n));
        } else if (value instanceof JSONArray array) {
            digest.update((byte) 5);
            appendLong(digest, array.length());
            for (int i = 0; i < array.length(); i++) append(digest, array.get(i), depth + 1);
        } else if (value instanceof JSONObject object) {
            digest.update((byte) 6);
            var keys = new ArrayList<String>();
            for (var it = object.keys(); it.hasNext();) keys.add(it.next());
            Collections.sort(keys);
            appendLong(digest, keys.size());
            for (String key : keys) {
                appendText(digest, key);
                append(digest, object.get(key), depth + 1);
            }
        } else throw refused();
    }

    private static void appendText(MessageDigest digest, String value) throws Exception {
        var bytes = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(value));
        try { appendLong(digest, bytes.remaining()); digest.update(bytes); }
        finally { if (bytes.hasArray()) Arrays.fill(bytes.array(), (byte) 0); }
    }

    private static void appendLong(MessageDigest digest, long value) {
        for (int shift = 56; shift >= 0; shift -= 8) digest.update((byte) (value >>> shift));
    }

    private static IllegalArgumentException refused() {
        return new IllegalArgumentException("P7_MIGRATION_JSON_FINGERPRINT_REFUSED");
    }
}
