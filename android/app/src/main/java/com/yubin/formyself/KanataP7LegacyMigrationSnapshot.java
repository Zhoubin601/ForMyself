package com.yubin.formyself;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

/**
 * Binds the complete source inventory to one pinned native read session. The
 * full M5 domain validator and table/digest verifier still own semantic
 * validation; this class refuses wrong file/scope/order/identity before data
 * may be handed to that importer. It never persists a password or plaintext.
 */
final class KanataP7LegacyMigrationSnapshot {
    // Shared signed-disposable source bound, not a production capacity claim.
    // Stage, activation and every later authenticated reopen must use the same
    // bound; otherwise a valid 105-row stage could never be read after activation.
    static final int SIGNED_MAX_ARCHIVES=10;
    static final int SIGNED_MAX_MESSAGES=200;
    static final int SIGNED_MAX_ENCRYPTED_BYTES=2*1024*1024;
    // Actual product archive metadata can exceed 2 MiB before encryption.
    // Only the primary file gets a separate bounded profile; archive files,
    // signed rehearsals and individual writes keep their existing limits.
    static final int PRODUCT_MAX_PRIMARY_ENCRYPTED_BYTES=32*1024*1024;
    static final int PRODUCT_MAX_PRIMARY_PLAINTEXT_BYTES=24*1024*1024;
    static final int PRODUCT_MAX_ARCHIVES=2500;
    static final int PRODUCT_MAX_MESSAGES=100_000;

    private static final long JS_SAFE_INTEGER = 9_007_199_254_740_991L;
    private final KanataP7LegacyMigrationSource source;
    private final KanataP7LegacyMigrationSource.Pin primary;
    private final Map<String, Archive> archives;
    private final String dataset;
    private final long version;
    private final int activeCount;
    private final long archivedCount;
    private final Map<String, byte[]> messageDigests;
    private final JSONObject expectedCounts;
    private final HashSet<String> lifeDigests;

    private record Message(String id, long revision, long createdAt) {}
    private record Archive(String world, String conversation, List<Message> messages,
            KanataP7LegacyMigrationSource.Pin pin) {}

    private KanataP7LegacyMigrationSnapshot(KanataP7LegacyMigrationSource source,
            KanataP7LegacyMigrationSource.Pin primary, Map<String, Archive> archives,
            String dataset, long version, int activeCount, long archivedCount, Map<String, byte[]> messageDigests,
            JSONObject expectedCounts, HashSet<String> lifeDigests) {
        this.source = source;
        this.primary = primary;
        this.archives = new LinkedHashMap<>(archives);
        this.dataset = dataset;
        this.version = version;
        this.activeCount = activeCount;
        this.archivedCount = archivedCount;
        this.messageDigests = messageDigests;
        this.expectedCounts = expectedCounts;
        this.lifeDigests = lifeDigests;
    }

    static KanataP7LegacyMigrationSnapshot open(KanataP7LegacyMigrationSource source, char[] password,
            int maxArchives, long maxMessages) throws IOException {
        if (source == null || maxArchives < 0 || maxMessages < 0) throw refused();
        byte[] header = null;
        try {
            var primary = source.pinPrimary();
            header = source.read(primary, password);
            JSONObject root = parse(header);
            String dataset = string(root, "userId");
            long version = integer(root, "version", 1);
            if (version != 1 && version != 2) throw refused();

            Map<String, String> scopes = new HashMap<>();
            HashSet<String> worlds = new HashSet<>();
            JSONArray worldRows = root.getJSONArray("worlds");
            for (int i = 0; i < worldRows.length(); i++) {
                if (!worlds.add(string(worldRows.getJSONObject(i), "id"))) throw refused();
            }
            JSONArray conversationRows = root.getJSONArray("conversations");
            for (int i = 0; i < conversationRows.length(); i++) {
                JSONObject row = conversationRows.getJSONObject(i);
                String world = string(row, "worldId");
                if (!worlds.contains(world) || scopes.put(string(row, "id"), world) != null) throw refused();
            }
            HashSet<String> messageIds = new HashSet<>();
            Map<String, byte[]> messageDigests = new LinkedHashMap<>();
            HashSet<String> lifeDigests = new HashSet<>();
            JSONArray active = root.getJSONArray("messages");
            if (active.length() > maxMessages) throw refused();
            for (int i = 0; i < active.length(); i++) {
                JSONObject row = active.getJSONObject(i);
                requireScope(scopes, string(row, "worldId"), string(row, "conversationId"));
                String id = message(row).id();
                if (!messageIds.add(id)) throw refused();
                messageDigests.put(id, legacyMessageDigest(row, false));
                addLifeSources(row, lifeDigests);
            }

            JSONArray descriptors = root.has("messageArchives") ? root.getJSONArray("messageArchives") : new JSONArray();
            if (descriptors.length() > maxArchives) throw refused();
            long archivedCount = 0;
            Map<String, Archive> archives = new LinkedHashMap<>();
            for (int i = 0; i < descriptors.length(); i++) {
                JSONObject page = descriptors.getJSONObject(i);
                String key = string(page, "key"), world = string(page, "worldId"), conversation = string(page, "conversationId");
                if (integer(page, "version", 1) != 1 || !key.matches("[a-f0-9]{64}")
                        || !string(page, "index").matches("[a-f0-9]{1024}") || archives.containsKey(key)) throw refused();
                requireScope(scopes, world, conversation);
                JSONArray rows = page.getJSONArray("messages");
                if (rows.length() < 1 || rows.length() > 50) throw refused();
                archivedCount = Math.addExact(archivedCount, rows.length());
                if (archivedCount > maxMessages - active.length()) throw refused();
                List<Message> messages = new ArrayList<>(rows.length());
                for (int j = 0; j < rows.length(); j++) {
                    Message m = message(rows.getJSONObject(j));
                    if (!messageIds.add(m.id())) throw refused();
                    // The authoritative JS importer also verifies the Bloom index,
                    // descriptor ordering and all relationship/entity constraints.
                    messages.add(m);
                }
                var pin = source.pinArchive(key, integer(page, "bytes", 44));
                archives.put(key, new Archive(world, conversation, new ArrayList<>(messages), pin));
            }
            JSONObject expectedCounts = KanataP7LegacyMigrationCounts.expected(root, archivedCount, 0);
            var snapshot = new KanataP7LegacyMigrationSnapshot(source, primary, archives, dataset,
                    version, active.length(), archivedCount, messageDigests, expectedCounts, lifeDigests);
            long archivedLife = 0;
            // Preflight every archive plaintext before target creation, no cache.
            for (String key : archives.keySet()) {
                byte[] page = snapshot.readArchive(key, password);
                try {
                    JSONArray rows = parse(page).getJSONArray("messages");
                    for (int i = 0; i < rows.length(); i++) {
                        JSONObject row = rows.getJSONObject(i);
                        String id = message(row).id();
                        if (messageDigests.put(id, legacyMessageDigest(row, true)) != null) throw refused();
                        archivedLife = Math.addExact(archivedLife, KanataP7LegacyMigrationCounts.lifeSourceCount(row));
                        addLifeSources(row, lifeDigests);
                    }
                } finally { Arrays.fill(page, (byte) 0); }
            }
            if (messageDigests.size() != active.length() + archivedCount) throw refused();
            expectedCounts.put("message_life_sources", Math.addExact(expectedCounts.getLong("message_life_sources"), archivedLife));
            if (lifeDigests.size() != expectedCounts.getLong("message_life_sources")) throw refused();
            snapshot.verifyAll();
            return snapshot;
        } catch (Exception e) { throw refused(); }
        finally { if (header != null) Arrays.fill(header, (byte) 0); }
    }

    String primaryFingerprint() { return primary.fingerprint(); }
    String dataset() { return dataset; }
    long version() { return version; }
    int activeCount() { return activeCount; }
    long archivedCount() { return archivedCount; }
    JSONObject expectedCounts() throws Exception { return new JSONObject(expectedCounts.toString()); }
    List<String> archiveKeys() { return new ArrayList<>(archives.keySet()); }

    /** Returned bytes remain owned by the caller; no source password is exposed. */
    byte[] readHeader(char[] password) throws IOException {
        return source.read(primary, password);
    }

    byte[] readArchive(String key, char[] password) throws IOException {
        Archive archive = archives.get(key);
        if (archive == null) throw refused();
        byte[] raw = null;
        boolean delivered = false;
        try {
            raw = source.read(archive.pin(), password);
            JSONObject page = parse(raw);
            if (!"kanata-message-page".equals(string(page, "type")) || integer(page, "version", 1) != 1
                    || !archive.world().equals(string(page, "worldId"))
                    || !archive.conversation().equals(string(page, "conversationId"))) throw refused();
            JSONArray rows = page.getJSONArray("messages");
            if (rows.length() != archive.messages().size()) throw refused();
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.getJSONObject(i);
                if (!archive.world().equals(string(row, "worldId"))
                        || !archive.conversation().equals(string(row, "conversationId"))
                        || !archive.messages().get(i).equals(message(row))) throw refused();
            }
            delivered = true;
            return raw;
        } catch (Exception e) { throw refused(); }
        finally { if (!delivered && raw != null) Arrays.fill(raw, (byte) 0); }
    }

    /** Hash actual bytes again before a future authenticated promotion. */
    void verifyAll() throws IOException {
        source.verifyPinned(primary);
        for (Archive archive : archives.values()) source.verifyPinned(archive.pin());
        source.verifyPinned(primary);
    }

    /** Compare every migrated logical message and its archive mark against
     * the actual authenticated source. This is independent from renderer-provided
     * row counts and avoids assuming a sample fixture message. */
    void verifyImportedMessages(net.zetetic.database.sqlcipher.SQLiteDatabase db, Runnable fence) throws Exception {
        if (db == null || fence == null) throw refused();
        fence.run();
        var seen = new HashSet<String>();
        long archived = 0;
        try (var rows = db.rawQuery("SELECT m.id,m.world_id,m.conversation_id,m.role,m.sender_type,m.sender_id,"
                + "m.sender_name_snapshot,m.content,m.created_at,m.revision,m.status,m.turn_id,m.batch_id,m.deleted,"
                + "m.reply_to_message_id,m.reply_to_revision,CASE WHEN a.message_id IS NULL THEN 0 ELSE 1 END,m.extensions_json "
                + "FROM messages m LEFT JOIN archived_message_marks a ON a.message_id=m.id AND a.world_id=m.world_id "
                + "AND a.conversation_id=m.conversation_id", new Object[0])) {
            while (rows.moveToNext()) {
                if (seen.size() >= messageDigests.size()) throw refused();
                Object[] fields = new Object[18];
                for (int i = 0; i < 17; i++) {
                    fields[i] = switch (rows.getType(i)) {
                        case android.database.Cursor.FIELD_TYPE_NULL -> null;
                        case android.database.Cursor.FIELD_TYPE_INTEGER -> rows.getLong(i);
                        case android.database.Cursor.FIELD_TYPE_STRING -> rows.getString(i);
                        default -> throw refused();
                    };
                }
                fields[17] = KanataP7MigrationJsonFingerprint.storedMessageExtensions(rows.getString(17));
                if (!(fields[0] instanceof String id) || !seen.add(id)) throw refused();
                byte[] expected = messageDigests.get(id);
                byte[] actual = KanataP7MigrationMessageFingerprint.digest(fields);
                try {
                    if (expected == null || !java.security.MessageDigest.isEqual(expected, actual)) throw refused();
                } finally { Arrays.fill(actual, (byte) 0); }
                if (Long.valueOf(1).equals(fields[16])) archived++;
                if ((seen.size() & 255) == 0) fence.run();
            }
        }
        if (seen.size() != messageDigests.size() || archived != archivedCount
                || messageDigests.size() != activeCount + archivedCount) throw refused();
        var seenLife = new HashSet<String>();
        try (var rows = db.rawQuery("SELECT world_id,message_id,grant_id,instance_id,module_id,grant_revision,fingerprint FROM message_life_sources", new Object[0])) {
            while (rows.moveToNext()) {
                if (seenLife.size() >= lifeDigests.size()) throw refused();
                String actual = KanataP7MigrationMessageFingerprint.lifeSourceDigest(
                        rows.getString(0), rows.getString(1), rows.getString(2), rows.getString(3),
                        rows.getString(4), rows.getLong(5), rows.getString(6));
                if (!lifeDigests.contains(actual) || !seenLife.add(actual)) throw refused();
                if ((seenLife.size() & 255) == 0) fence.run();
            }
        }
        if (seenLife.size() != lifeDigests.size()) throw refused();
        fence.run();
    }

    private static byte[] legacyMessageDigest(JSONObject row, boolean archived) throws Exception {
        Object deleted = row.opt("deleted");
        Long flag;
        if (deleted == null) flag = null; // missing property maps to SQL NULL
        else if (deleted == JSONObject.NULL) flag = 0L; // explicit null follows legacy Number(null)
        else if (deleted instanceof Boolean value) flag = value ? 1L : 0L;
        else throw refused();
        return KanataP7MigrationMessageFingerprint.digest(
                exactText(row, "id"), exactText(row, "worldId"), exactText(row, "conversationId"),
                exactText(row, "role"), exactText(row, "senderType"), exactText(row, "senderId"),
                exactText(row, "senderNameSnapshot"), exactText(row, "content"),
                integer(row, "createdAt", 0), integer(row, "revision", 1),
                exactText(row, "status"), exactText(row, "turnId"), exactText(row, "batchId"),
                flag, row.isNull("replyToMessageId") ? null : exactText(row, "replyToMessageId"),
                row.isNull("replyToRevision") ? null : integer(row, "replyToRevision", 0),
                archived ? 1L : 0L, KanataP7MigrationJsonFingerprint.legacyMessageExtensions(row));
    }

    private static void addLifeSources(JSONObject row, HashSet<String> digests) throws Exception {
        if (row.isNull("lifeSources")) return;
        JSONArray sources = row.getJSONArray("lifeSources");
        for (int i = 0; i < sources.length(); i++) {
            JSONObject item = sources.getJSONObject(i);
            String digest = KanataP7MigrationMessageFingerprint.lifeSourceDigest(
                    exactText(row, "worldId"), exactText(row, "id"), exactText(item, "grantId"),
                    exactText(item, "instanceId"), exactText(item, "moduleId"),
                    integer(item, "revision", 1), exactText(item, "fingerprint"));
            if (!digests.add(digest)) throw refused();
        }
    }

    private static String exactText(JSONObject row, String key) throws Exception {
        Object value = row.get(key);
        if (!(value instanceof String text)) throw refused();
        return text;
    }

    private static void requireScope(Map<String, String> scopes, String world, String conversation) throws IOException {
        if (!world.equals(scopes.get(conversation))) throw refused();
    }

    private static Message message(JSONObject row) throws Exception {
        return new Message(string(row, "id"), integer(row, "revision", 1), integer(row, "createdAt", 0));
    }

    private static JSONObject parse(byte[] raw) throws Exception {
        JSONTokener tokener = new JSONTokener(new String(raw, StandardCharsets.UTF_8));
        Object parsed = tokener.nextValue();
        if (!(parsed instanceof JSONObject root) || tokener.nextClean() != 0) throw refused();
        return root;
    }

    private static String string(JSONObject row, String key) throws Exception {
        Object value = row.get(key);
        if (!(value instanceof String text) || text.isEmpty()) throw refused();
        return text;
    }

    private static long integer(JSONObject row, String key, long min) throws Exception {
        Object value = row.get(key);
        if (!(value instanceof Number number)) throw refused();
        long result = number.longValue();
        if (result < min || result > JS_SAFE_INTEGER || number.doubleValue() != (double) result) throw refused();
        return result;
    }

    private static IOException refused() { return new IOException("P7_LEGACY_SNAPSHOT_REFUSED"); }
}
