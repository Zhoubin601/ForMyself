package com.yubin.formyself;

import android.content.Context;
import android.database.Cursor;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Signed, disposable first-generation preset operation. The plan is built
 * from the existing pure preset and M5's row mapper into the test APK only.
 * This class accepts no renderer plan, SQL, identity or credentials.
 */
final class KanataP7DefaultPresetRehearsal {
    private static final String ASSET = "kanata-p7-default-preset-v1.json";
    private static final int MAX_ASSET = 256 * 1024;
    private static final long MAX_SAFE = 9_007_199_254_740_991L;
    private static final String INITIAL_KEY = "initial-abydos-v1";
    private static final String[] EMPTY_TABLES = (
            "archived_message_marks autonomy_policies background_tasks baseline_array_order card_versions character_cards " +
            "character_instances conversation_participants conversations data_migrations domain_command_receipts effect_array_order " +
            "effect_baselines entity_ids event_array_order event_audits event_causes event_life_sources event_participants " +
            "event_sources life_grants lorebook_entries lorebook_known_by memories memory_events memory_known_by memory_life_sources " +
            "memory_links memory_policies memory_sources message_audits message_life_sources messages participants preset_applications " +
            "relationship_events relationships role_binding_state role_bindings task_result_events task_result_memories " +
            "task_social_participants task_sources usage_events virtual_schedule_days virtual_schedules world_effects world_events " +
            "world_identities worlds").split(" ");
    // Fixed, audited M5 INSERT projections. The asset holds only table enum
    // names and values; it cannot introduce a new statement or column.
    private static final Map<String,String> COLUMNS = Map.ofEntries(
            Map.entry("worlds","id,name,rules,revision,time_zone,created_at,last_simulated_at,autonomy_enabled,proactive_enabled,notifications_enabled,default_chat_mode,archived,identity_id,extensions_json"),
            Map.entry("world_identities","world_id,id,user_id,display_name,background,revision,extensions_json"),
            Map.entry("character_cards","id,current_version_id,archived,preset_key,extensions_json"),
            Map.entry("card_versions","card_id,id,revision,definition_json,raw_data_json,source,imported_json,extensions_json"),
            Map.entry("character_instances","world_id,id,card_id,card_version_id,revision,overrides_json,mood,energy,location,autonomy_enabled,proactive_enabled,extensions_json"),
            Map.entry("conversations","world_id,id,type,title,mode,revision,last_read_at,max_speakers,max_messages,reply_timing_enabled,reply_wait_ms,extensions_json"),
            Map.entry("conversation_participants","world_id,conversation_id,participant_id,kind,ordinal"),
            Map.entry("lorebook_entries","world_id,id,scope,owner_id,owner_instance_id,keys_json,secondary_keys_json,content,priority,activation_rule,visibility,source_tag,revision,enabled,case_sensitive,extensions_json"),
            Map.entry("lorebook_known_by","world_id,entry_id,participant_id"),
            Map.entry("relationships","world_id,id,from_id,to_id,kind,trust_baseline,public_summary,trust,intimacy,understanding,dimension_rule_version,revision,extensions_json"),
            Map.entry("preset_applications","world_id,id,initialization_key,preset_source_id,preset_version,extensions_json"));
    private static final Map<String,Integer> COUNTS = Map.ofEntries(
            Map.entry("worlds",1),Map.entry("world_identities",1),Map.entry("character_cards",5),
            Map.entry("card_versions",5),Map.entry("character_instances",5),Map.entry("conversations",6),
            Map.entry("conversation_participants",16),Map.entry("lorebook_entries",13),
            Map.entry("lorebook_known_by",5),Map.entry("relationships",25),Map.entry("preset_applications",1),
            Map.entry("entity_ids",62),Map.entry("participants",6));
    record Receipt(String worldId,String digest) {}
    private record SeedRow(String table,Object[] values) {}
    private record Plan(String worldId,List<SeedRow> rows) {}

    private KanataP7DefaultPresetRehearsal() {}
    private static void need(boolean condition) throws IOException {
        if (!condition) throw new IOException("P7_PRESET_PROOF_REFUSED");
    }
    private static boolean exact(JSONObject value,String... keys) {
        if (value.length()!=keys.length) return false;
        for (String key:keys) if (!value.has(key)) return false;
        return true;
    }
    private static String fixedId(String kind,String... parts) throws Exception {
        var key = new JSONArray();
        for (String part:parts) {
            need(part!=null && part.matches("[a-zA-Z0-9._-]{1,128}"));
            key.put(part);
        }
        return kind+"-"+KanataDurableTxControl.sha256Hex(key.toString().getBytes(StandardCharsets.UTF_8)).substring(0,32);
    }
    private static JSONObject asset(Context context,Context testAssets) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,testAssets);
        need(BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL);
        byte[] own, companion;
        try (var input=context.getAssets().open(ASSET)) { own=input.readNBytes(MAX_ASSET+1); }
        try (var input=testAssets.getAssets().open(ASSET)) { companion=input.readNBytes(MAX_ASSET+1); }
        need(own.length>0 && own.length<=MAX_ASSET && companion.length>0 && companion.length<=MAX_ASSET);
        // Both APKs must be from the same canonical preset build; the signed
        // companion remains the rehearsal identity and independent byte proof.
        KanataP7BootstrapAssetBinding.requireSame(own,companion);
        var value=new JSONObject(new String(own,StandardCharsets.UTF_8));
        need(exact(value,"format","worldId","rows") && "kanata-p7-default-preset-v1".equals(value.getString("format"))
                && fixedId("world",INITIAL_KEY).equals(value.getString("worldId")));
        return value;
    }
    private static String owner(SQLiteDatabase db) throws Exception {
        try (var cursor=db.rawQuery("SELECT singleton,user_id,data_version,extensions_json FROM dataset_metadata",new Object[0])) {
            need(cursor.moveToFirst() && cursor.getLong(0)==1 && cursor.getLong(2)==1 && "{}".equals(cursor.getString(3)));
            String owner=cursor.getString(1);
            need(owner!=null && owner.matches("p7-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}") && !cursor.moveToNext());
            return owner;
        }
    }
    private static long count(SQLiteDatabase db,String table) throws Exception {
        // No unbounded count on an accidentally nonempty database: every
        // exact expected count is <=62, so 84 is a definitive rejection.
        try (var cursor=db.rawQuery("SELECT count(*) FROM (SELECT 1 FROM "+table+" LIMIT 84)",new Object[0])) {
            need(cursor.moveToFirst());
            long number=cursor.getLong(0);
            need(!cursor.moveToNext());
            return number;
        }
    }
    private static void schemaTables(SQLiteDatabase db) throws Exception {
        Set<String> expected=new HashSet<>(List.of(EMPTY_TABLES));
        expected.add("dataset_metadata");expected.add("schema_migrations");expected.add("schema_migration_applications");
        Set<String> actual=new HashSet<>();
        try (var cursor=db.rawQuery("SELECT name FROM sqlite_schema WHERE type='table' AND name NOT GLOB 'sqlite_*' LIMIT 54",new Object[0])) {
            while(cursor.moveToNext()) need(actual.add(cursor.getString(0)));
        }
        need(actual.equals(expected));
    }
    static void requireEmpty(SQLiteDatabase db,String expectedOwner,KanataP7NativeTurnWrite.Guard guard) throws Exception {
        guard.check();schemaTables(db);need(expectedOwner.equals(owner(db)));
        for(String table:EMPTY_TABLES) {
            guard.check();
            if(count(db,table)!=0) throw new IllegalArgumentException("P7_PRESET_NOT_EMPTY");
        }
        guard.check();
    }
    static boolean available(Context context,Context testAssets,SQLiteDatabase db,String expectedOwner,
                             KanataP7NativeTurnWrite.Guard guard) throws Exception {
        need(db!=null&&db.isReadOnly()&&!db.inTransaction());
        asset(context,testAssets);
        try { requireEmpty(db,expectedOwner,guard); return true; }
        catch(IllegalArgumentException nonempty) {
            if(!"P7_PRESET_NOT_EMPTY".equals(nonempty.getMessage()))throw nonempty;
            guard.check();return false;
        }
    }
    private static Plan materialize(JSONObject asset,String owner,long now,String zone) throws Exception {
        need(now>=0 && now<=MAX_SAFE && zone!=null && zone.matches("[a-zA-Z0-9_+/:.-]{1,80}"));
        String world=asset.getString("worldId"), identity=fixedId("identity",world,owner);
        var rows=asset.getJSONArray("rows");
        need(rows.length()==83);
        List<SeedRow> plan=new ArrayList<>();
        Map<String,Integer> counts=new HashMap<>();
        int ownerSlots=0, timeSlots=0, zoneSlots=0, identitySlots=0, teacherSlots=0;
        for(int i=0;i<rows.length();i++) {
            var row=rows.getJSONObject(i);need(exact(row,"table","params"));
            String table=row.getString("table"),columns=COLUMNS.get(table);
            need(columns!=null);
            String[] fields=columns.split(",");
            var source=row.getJSONArray("params");need(source.length()==fields.length);
            Object[] values=new Object[fields.length];
            for(int j=0;j<fields.length;j++) {
                Object value=source.get(j);
                if(value==JSONObject.NULL) values[j]=null;
                else if(value instanceof String text) {need(text.length()<=32768 && text.indexOf(0)<0);values[j]=text;}
                else if(value instanceof Number number) {
                    need(Double.isFinite(number.doubleValue()) && number.doubleValue()==number.longValue()
                            && Math.abs(number.doubleValue())<=MAX_SAFE);
                    values[j]=number.longValue();
                } else if(value instanceof JSONObject slot) {
                    String name=slot.getString("slot"), field=fields[j];
                    switch(name) {
                        case "owner" -> {need(exact(slot,"slot")&&table.equals("world_identities")&&field.equals("user_id"));values[j]=owner;ownerSlots++;}
                        case "time" -> {need(exact(slot,"slot")&&table.equals("worlds")&&Set.of("created_at","last_simulated_at").contains(field));values[j]=now;timeSlots++;}
                        case "zone" -> {need(exact(slot,"slot")&&table.equals("worlds")&&field.equals("time_zone"));values[j]=zone;zoneSlots++;}
                        case "identity" -> {
                            need(exact(slot,"slot") && ((table.equals("worlds")&&field.equals("identity_id"))
                                    ||(table.equals("world_identities")&&field.equals("id"))
                                    ||(table.equals("conversation_participants")&&field.equals("participant_id"))
                                    ||(table.equals("relationships")&&field.equals("to_id"))));
                            values[j]=identity;identitySlots++;
                        }
                        case "teacher" -> {
                            String from=slot.getString("from");
                            need(exact(slot,"slot","from")&&table.equals("relationships")&&field.equals("id")
                                    &&from.matches("instance-[0-9a-f]{32}")&&from.equals(source.getString(2))&&"teacher".equals(source.getString(4)));
                            values[j]=fixedId("relationship",world,from,identity);teacherSlots++;
                        }
                        default -> throw new IOException("P7_PRESET_SLOT_REFUSED");
                    }
                } else throw new IOException("P7_PRESET_VALUE_REFUSED");
            }
            if(table.equals("preset_applications")) need(INITIAL_KEY.equals(values[2])
                    && "builtin.abydos-taskforce.v1".equals(values[3]) && Long.valueOf(1L).equals(values[4]));
            counts.merge(table,1,Integer::sum);plan.add(new SeedRow(table,values));
        }
        need(ownerSlots==1&&timeSlots==2&&zoneSlots==1&&identitySlots==13&&teacherSlots==5);
        for(String table:COLUMNS.keySet()) need(COUNTS.get(table).equals(counts.get(table)));
        return new Plan(world,plan);
    }
    private static boolean same(Cursor cursor,int col,Object expected) {
        if(expected==null) return cursor.isNull(col);
        if(expected instanceof String str) return cursor.getType(col)==Cursor.FIELD_TYPE_STRING && str.equals(cursor.getString(col));
        if(expected instanceof Number number) {
            int type=cursor.getType(col);
            return (type==Cursor.FIELD_TYPE_INTEGER||type==Cursor.FIELD_TYPE_FLOAT)
                    && cursor.getDouble(col)==number.doubleValue();
        }
        return false;
    }
    private static Receipt verify(SQLiteDatabase db,String expectedOwner,Plan plan,KanataP7NativeTurnWrite.Guard guard) throws Exception {
        guard.check();schemaTables(db);need(expectedOwner.equals(owner(db)));
        var entityMap=new HashMap<String,String>();
        var expectedParticipants=new HashMap<String,String>();
        var canonical=new JSONArray();
        for(String table:EMPTY_TABLES) {guard.check();need(count(db,table)==COUNTS.getOrDefault(table,0));}
        Map<String,List<SeedRow>> byTable=new LinkedHashMap<>();
        for(SeedRow row:plan.rows) {
            byTable.computeIfAbsent(row.table,k->new ArrayList<>()).add(row);
            var values=new JSONArray();
            for(Object value:row.values) values.put(value==null?JSONObject.NULL:value);
            canonical.put(new JSONArray().put(row.table).put(values));
            if(Set.of("worlds","world_identities","character_cards","card_versions","character_instances","conversations","lorebook_entries","relationships","preset_applications").contains(row.table)){
                int index=List.of(COLUMNS.get(row.table).split(",")).indexOf("id");
                need(index>=0 && row.values[index] instanceof String && entityMap.put((String)row.values[index],row.table)==null);
                if(row.table.equals("world_identities"))expectedParticipants.put((String)row.values[index],"user");
                if(row.table.equals("character_instances"))expectedParticipants.put((String)row.values[index],"character");
            }
        }
        for(var entry:byTable.entrySet()){
            guard.check();String table=entry.getKey();
            try(var cursor=db.rawQuery("SELECT "+COLUMNS.get(table)+" FROM "+table+" ORDER BY rowid",new Object[0])){
                for(SeedRow row:entry.getValue()) {
                    need(cursor.moveToNext()&&cursor.getColumnCount()==row.values.length);
                    for(int i=0;i<row.values.length;i++)need(same(cursor,i,row.values[i]));
                }
                need(!cursor.moveToNext());
            }
        }
        try(var cursor=db.rawQuery("SELECT id,table_name FROM entity_ids",new Object[0])){
            while(cursor.moveToNext())need(cursor.getString(1).equals(entityMap.remove(cursor.getString(0))));
            need(entityMap.isEmpty());
        }
        try(var cursor=db.rawQuery("SELECT world_id,id,kind,identity_id,instance_id FROM participants",new Object[0])){
            while(cursor.moveToNext()){
                String id=cursor.getString(1),kind=cursor.getString(2);
                need(plan.worldId.equals(cursor.getString(0))&&kind.equals(expectedParticipants.remove(id)));
                if(kind.equals("user"))need(id.equals(cursor.getString(3))&&cursor.isNull(4));
                else need(cursor.isNull(3)&&id.equals(cursor.getString(4)));
            }
            need(expectedParticipants.isEmpty());
        }
        try(var cursor=db.rawQuery("PRAGMA foreign_key_check",new Object[0])){need(!cursor.moveToFirst());}
        guard.check();
        return new Receipt(plan.worldId,KanataDurableTxControl.sha256Hex(canonical.toString().getBytes(StandardCharsets.UTF_8)));
    }
    static Receipt seed(Context context,Context testAssets,SQLiteDatabase db,String expectedOwner,
                        KanataP7NativeTurnWrite.Guard guard) throws Exception {
        need(db!=null&&!db.isReadOnly()&&db.inTransaction());
        var template=asset(context,testAssets);
        requireEmpty(db,expectedOwner,guard);
        Plan plan=materialize(template,expectedOwner,System.currentTimeMillis(),java.util.TimeZone.getDefault().getID());
        for(SeedRow row:plan.rows) {
            guard.check();
            String placeholders=String.join(",",java.util.Collections.nCopies(row.values.length,"?"));
            db.execSQL("INSERT INTO "+row.table+"("+COLUMNS.get(row.table)+") VALUES("+placeholders+")",row.values);
        }
        return verify(db,expectedOwner,plan,guard);
    }
    // No writes, no claims, and no role/provider release on reopen. The
    // independent signed process verifies the exact authentic seeded rows.
    static Receipt verifyCold(Context context,Context testAssets,SQLiteDatabase db,KanataP7NativeTurnWrite.Guard guard) throws Exception {
        need(db!=null&&db.isReadOnly()&&!db.inTransaction());
        var template=asset(context,testAssets);
        guard.check();
        String owner=owner(db),zone;long now;
        try(var row=db.rawQuery("SELECT created_at,time_zone FROM worlds WHERE id=?",new Object[]{template.getString("worldId")})){
            need(row.moveToFirst());now=row.getLong(0);zone=row.getString(1);need(!row.moveToNext());
        }
        return verify(db,owner,materialize(template,owner,now,zone),guard);
    }
}
