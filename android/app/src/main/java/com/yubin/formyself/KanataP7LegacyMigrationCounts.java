package com.yubin.formyself;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;

/** Independent native cardinality oracle for authenticated legacy JSON.
 * Canonical table set follows M5 row mapping and schema triggers, not fixture
 * values or renderer-returned counts. No decrypted content is retained. */
final class KanataP7LegacyMigrationCounts {
    private KanataP7LegacyMigrationCounts() {}

    static JSONObject expected(JSONObject source, long archivedMessages, long archivedLifeSources) throws Exception {
        if (source == null || archivedMessages < 0 || archivedLifeSources < 0) throw refused();
        var counts = new JSONObject();
        long worlds = length(source, "worlds"), identities = length(source, "identities"), instances = length(source, "instances");
        if (worlds != identities) throw refused();
        put(counts, "dataset_metadata", 1);
        put(counts, "participants", add(identities, instances));
        put(counts, "worlds", worlds);
        put(counts, "world_identities", identities);
        put(counts, "character_cards", length(source, "cards"));
        put(counts, "card_versions", length(source, "cardVersions"));
        put(counts, "character_instances", instances);
        put(counts, "conversations", length(source, "conversations"));
        put(counts, "conversation_participants", nested(source, "conversations", "participantIds"));
        put(counts, "messages", add(length(source, "messages"), archivedMessages));
        put(counts, "archived_message_marks", archivedMessages);
        put(counts, "lorebook_entries", length(source, "lorebookEntries"));
        put(counts, "lorebook_known_by", nested(source, "lorebookEntries", "knownBy"));
        put(counts, "memories", length(source, "memories"));
        put(counts, "memory_known_by", nested(source, "memories", "knownBy"));
        put(counts, "memory_sources", nested(source, "memories", "sourceRefs"));
        put(counts, "memory_events", nested(source, "memories", "sourceEventIds"));
        long memoryLinks = nested(source, "memories", "conflictWith");
        for (int i = 0; i < length(source, "memories"); i++) {
            var row = array(source, "memories").getJSONObject(i);
            if (stringPresent(row, "sharedFromId")) memoryLinks = add(memoryLinks, 1);
            if (stringPresent(row, "supersededById")) memoryLinks = add(memoryLinks, 1);
        }
        put(counts, "memory_links", memoryLinks);
        put(counts, "relationships", length(source, "relationships"));
        put(counts, "relationship_events", nested(source, "relationships", "sourceEventIds"));
        put(counts, "world_events", length(source, "events"));
        put(counts, "event_participants", nested(source, "events", "participantIds"));
        put(counts, "event_causes", nested(source, "events", "causedByEventIds"));
        put(counts, "event_sources", nested(source, "events", "sourceRefs"));
        put(counts, "world_effects", length(source, "effects"));
        put(counts, "effect_baselines", length(source, "effectBaselines"));
        put(counts, "background_tasks", length(source, "tasks"));
        long taskSources = 0, socialParticipants = 0;
        var tasks = array(source, "tasks");
        for (int i = 0; i < tasks.length(); i++) {
            JSONObject task = tasks.getJSONObject(i);
            var refs = array(task, "sourceRefs");
            taskSources = add(taskSources, refs.length());
            JSONObject deferred = object(task, "deferredReply");
            if (deferred != null) {
                String id = deferred.getString("sourceMessageId");
                long revision = integer(deferred, "sourceRevision");
                boolean found = false;
                for (int j = 0; j < refs.length(); j++) {
                    var ref = refs.getJSONObject(j);
                    if (id.equals(ref.getString("messageId")) && revision == integer(ref, "revision")) {
                        found = true; break;
                    }
                }
                if (!found) taskSources = add(taskSources, 1);
            }
            var social = object(task, "social");
            if (social != null) socialParticipants = add(socialParticipants, length(social, "participantIds"));
        }
        put(counts, "task_sources", taskSources);
        put(counts, "task_result_events", nested(source, "tasks", "resultEventIds"));
        put(counts, "task_result_memories", nested(source, "tasks", "resultMemoryIds"));
        put(counts, "task_social_participants", socialParticipants);
        put(counts, "life_grants", length(source, "lifeGrants"));
        put(counts, "message_life_sources", add(nested(source, "messages", "lifeSources"), archivedLifeSources));
        put(counts, "memory_life_sources", nested(source, "memories", "lifeSources"));
        put(counts, "event_life_sources", nested(source, "events", "lifeSources"));
        put(counts, "preset_applications", length(source, "presetApplications"));
        put(counts, "usage_events", length(source, "usageEvents"));
        put(counts, "virtual_schedules", length(source, "virtualSchedules"));
        put(counts, "virtual_schedule_days", nested(source, "virtualSchedules", "days"));
        put(counts, "memory_policies", length(source, "memoryPolicies"));
        put(counts, "autonomy_policies", length(source, "autonomyPolicies"));
        var roles = object(source, "roleBindings");
        var modules = roles == null ? null : object(roles, "modules");
        put(counts, "role_binding_state", roles == null ? 0 : 1);
        put(counts, "role_bindings", roles == null ? 0 : add(1, modules == null ? 0 : modules.length()));
        put(counts, "message_audits", length(source, "messageAudits"));
        put(counts, "event_audits", length(source, "eventAudits"));
        put(counts, "event_array_order", counts.getLong("world_events"));
        put(counts, "effect_array_order", counts.getLong("world_effects"));
        put(counts, "baseline_array_order", counts.getLong("effect_baselines"));
        put(counts, "domain_command_receipts", 0);
        long entity = 0;
        for(String table : new String[]{"worlds","character_cards","card_versions","world_identities","character_instances",
                "conversations","messages","lorebook_entries","memories","relationships","world_events","world_effects",
                "effect_baselines","background_tasks","life_grants","preset_applications","usage_events","virtual_schedules",
                "message_audits","event_audits"}) entity = add(entity, counts.getLong(table));
        put(counts, "entity_ids", entity);
        if (counts.length() != 50) throw refused();
        return counts;
    }

    static void requireSameTables(JSONObject counts, JSONObject catalog) throws Exception {
        if (counts == null || catalog == null || counts.length() != 50 || catalog.length() != counts.length()) throw refused();
        for (var keys = counts.keys(); keys.hasNext();) if (!catalog.has(keys.next())) throw refused();
    }

    static long lifeSourceCount(JSONObject message) throws Exception { return length(message, "lifeSources"); }

    private static long add(long a, long b) { return Math.addExact(a,b); }
    private static void put(JSONObject counts, String table, long value) throws Exception {
        if (value < 0 || counts.has(table)) throw refused();
        counts.put(table, value);
    }
    private static JSONArray array(JSONObject row, String key) throws Exception {
        if (row.isNull(key)) return new JSONArray();
        Object value = row.get(key);
        if (!(value instanceof JSONArray list)) throw refused();
        return list;
    }
    private static JSONObject object(JSONObject row, String key) throws Exception {
        if (row.isNull(key)) return null;
        Object value = row.get(key);
        if (!(value instanceof JSONObject item)) throw refused();
        return item;
    }
    private static int length(JSONObject row, String key) throws Exception { return array(row, key).length(); }
    private static long nested(JSONObject source, String parent, String child) throws Exception {
        var list = array(source, parent);
        long value = 0;
        for (int i=0; i<list.length(); i++) value = add(value, length(list.getJSONObject(i), child));
        return value;
    }
    private static boolean stringPresent(JSONObject row, String key) throws Exception {
        if (row.isNull(key)) return false;
        Object value = row.get(key);
        if (!(value instanceof String text)) throw refused();
        return !text.isEmpty();
    }
    private static long integer(JSONObject row, String key) throws Exception {
        Object value = row.get(key);
        if (!(value instanceof Number number)) throw refused();
        long n = number.longValue();
        if (n < 0 || n > 9_007_199_254_740_991L || number.doubleValue() != (double)n) throw refused();
        return n;
    }
    private static IOException refused() { return new IOException("P7_LEGACY_DYNAMIC_COUNTS_REFUSED"); }
}
