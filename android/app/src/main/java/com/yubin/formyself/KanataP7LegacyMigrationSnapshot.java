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
    private static final long JS_SAFE_INTEGER = 9_007_199_254_740_991L;
    private final KanataP7LegacyMigrationSource source;
    private final KanataP7LegacyMigrationSource.Pin primary;
    private final Map<String, Archive> archives;
    private final String dataset;
    private final long version;
    private final int activeCount;
    private final long archivedCount;

    private record Message(String id, long revision, long createdAt) {}
    private record Archive(String world, String conversation, List<Message> messages,
            KanataP7LegacyMigrationSource.Pin pin) {}

    private KanataP7LegacyMigrationSnapshot(KanataP7LegacyMigrationSource source,
            KanataP7LegacyMigrationSource.Pin primary, Map<String, Archive> archives,
            String dataset, long version, int activeCount, long archivedCount) {
        this.source = source;
        this.primary = primary;
        this.archives = new LinkedHashMap<>(archives);
        this.dataset = dataset;
        this.version = version;
        this.activeCount = activeCount;
        this.archivedCount = archivedCount;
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
            JSONArray active = root.getJSONArray("messages");
            if (active.length() > maxMessages) throw refused();
            for (int i = 0; i < active.length(); i++) {
                JSONObject row = active.getJSONObject(i);
                requireScope(scopes, string(row, "worldId"), string(row, "conversationId"));
                if (!messageIds.add(message(row).id())) throw refused();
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
            var snapshot = new KanataP7LegacyMigrationSnapshot(source, primary, archives, dataset,
                    version, active.length(), archivedCount);
            // Preflight every archive plaintext before target creation, no cache.
            for (String key : archives.keySet()) {
                byte[] page = snapshot.readArchive(key, password);
                Arrays.fill(page, (byte) 0);
            }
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
