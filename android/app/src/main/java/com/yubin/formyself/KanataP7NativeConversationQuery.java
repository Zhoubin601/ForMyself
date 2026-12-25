package com.yubin.formyself;

import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONObject;
import java.util.Map;
import java.util.ArrayList;

/** Shared fixed-catalog projection. Caller owns native authentication and the pinned database. */
final class KanataP7NativeConversationQuery {
    private static final String WORLDS = "SELECT id,substr(name,1,256) AS title FROM worlds WHERE coalesce(archived,0)=0 AND id>? ORDER BY id LIMIT ?";
    private static final String CONVERSATIONS = "SELECT c.id,c.world_id,substr(c.title,1,256) AS title FROM conversations c JOIN worlds w ON w.id=c.world_id WHERE c.world_id=? AND c.id>? AND coalesce(w.archived,0)=0 AND c.type IN ('private','group') ORDER BY c.id LIMIT ?";
    private static final String ACTIVE_CARDS = "SELECT c.id,v.id AS version_id,substr(json_extract(v.definition_json,'$.name'),1,513) AS title,json_type(v.definition_json,'$.name') AS name_type FROM character_cards c JOIN card_versions v ON v.card_id=c.id AND v.id=c.current_version_id WHERE c.archived=0 AND c.id>? ORDER BY c.id LIMIT ?";
    private static final String WORLD_ACTORS = "SELECT i.id,substr(coalesce(json_extract(i.overrides_json,'$.name'),json_extract(v.definition_json,'$.name')),1,513) AS title FROM character_instances i JOIN worlds w ON w.id=i.world_id JOIN card_versions v ON v.card_id=i.card_id AND v.id=i.card_version_id JOIN participants p ON p.world_id=i.world_id AND p.id=i.id AND p.kind='character' AND p.instance_id=i.id WHERE i.world_id=? AND coalesce(w.archived,0)=0 AND i.id>? ORDER BY i.id LIMIT ?";
    private static final String CONVERSATION_KIND = "SELECT c.type FROM conversations c JOIN worlds w ON w.id=c.world_id WHERE c.world_id=? AND c.id=? AND coalesce(w.archived,0)=0 AND c.type IN ('private','group')";
    private KanataP7NativeConversationQuery() {}

    private static String fingerprint(String sql) throws Exception {
        var bytes = java.security.MessageDigest.getInstance("SHA-256").digest(sql.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var hex = new StringBuilder();
        for (byte b : bytes) hex.append(Character.forDigit((b >>> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
        return hex.toString();
    }

    private static Map<String, Object> directory(SQLiteDatabase db, JSONObject catalog,
            KanataP7NativeChatCommand.Request request) throws Exception {
        boolean worlds = request.kind() == KanataP7NativeChatCommand.Kind.LIST_WORLDS;
        var input = new java.util.LinkedHashMap<String, Object>();
        input.put("type", worlds ? "listWorlds" : "listConversations");
        if (!worlds) input.put("worldId", request.worldId());
        if (request.cursor() != null) input.put("cursor", request.cursor());
        var checked = KanataP7NativeChatCommand.parse(input);
        String sql = worlds ? WORLDS : CONVERSATIONS;
        var entry = catalog.getJSONObject("statements").getJSONObject(fingerprint(sql));
        String after = checked.cursor() == null ? "" : checked.cursor();
        Object[] args = worlds ? new Object[]{after, 51} : new Object[]{checked.worldId(), after, 51};
        if (!"business".equals(entry.getString("phase")) || !"query".equals(entry.getString("mode"))
                || !sql.equals(entry.getString("sql")) || args.length != entry.getInt("arity"))
            throw new IllegalStateException("P7_DIRECTORY_REFUSED");
        var entries = new ArrayList<Map<String, Object>>();
        var seen = new java.util.HashSet<String>();
        boolean more = false;
        try (var rows = db.rawQuery(sql, args)) {
            while (rows.moveToNext()) {
                String id = KanataP7NativeChatCommand.requireText(rows.getString(rows.getColumnIndexOrThrow("id")), 128);
                String title = rows.getString(rows.getColumnIndexOrThrow("title"));
                if (!seen.add(id) || id.equals(after)
                        || (!worlds && !checked.worldId().equals(rows.getString(rows.getColumnIndexOrThrow("world_id"))))
                        || (title != null && title.length() > 512)) throw new IllegalStateException("P7_DIRECTORY_REFUSED");
                if (entries.size() == 50) {
                    if (rows.moveToNext()) throw new IllegalStateException("P7_DIRECTORY_REFUSED");
                    more = true;
                    break;
                }
                entries.add(Map.of("id", id, "title", title == null ? "" : title));
            }
        }
        var data = new java.util.LinkedHashMap<String, Object>();
        if (!worlds) data.put("worldId", checked.worldId());
        data.put("entries", java.util.List.copyOf(entries));
        if (more) data.put("cursor", entries.get(entries.size() - 1).get("id"));
        return Map.of("state", "OK", "data", Map.copyOf(data));
    }
    // Authenticated caller owns the pinned read-only connection and guard.
    // No raw definitions, credentials, histories or other world state cross the bridge.
    static Map<String,Object> activeCards(SQLiteDatabase db,JSONObject catalog,String cursor)throws Exception{
        if(db==null||!db.isOpen()||!db.isReadOnly())throw new IllegalStateException("P7_CARD_LIST_REFUSED");
        String after=cursor==null?"":cardId(cursor);
        var entry=catalog.getJSONObject("statements").getJSONObject(fingerprint(ACTIVE_CARDS));
        if(!"business".equals(entry.getString("phase"))||!"query".equals(entry.getString("mode"))
                ||!ACTIVE_CARDS.equals(entry.getString("sql"))||entry.getInt("arity")!=2)
            throw new IllegalStateException("P7_CARD_LIST_REFUSED");
        var entries=new ArrayList<Map<String,Object>>();var seen=new java.util.HashSet<String>();boolean more=false;
        try(var rows=db.rawQuery(ACTIVE_CARDS,new Object[]{after,51})){
            while(rows.moveToNext()){
                String id=cardId(rows.getString(0)),version=cardId(rows.getString(1));
                String title=KanataP7NativeChatCommand.requireText(rows.getString(2),512);
                if(!"text".equals(rows.getString(3))||id.equals(after)||!seen.add(id)||title.indexOf(0)>=0
                        ||title.codePoints().anyMatch(c->c>=0xd800&&c<=0xdfff))
                    throw new IllegalStateException("P7_CARD_LIST_REFUSED");
                if(entries.size()==50){if(rows.moveToNext())throw new IllegalStateException("P7_CARD_LIST_REFUSED");more=true;break;}
                entries.add(Map.of("id",id,"versionId",version,"title",title));
            }
        }
        var data=new java.util.LinkedHashMap<String,Object>();data.put("entries",java.util.List.copyOf(entries));
        if(more)data.put("cursor",entries.get(entries.size()-1).get("id"));
        return Map.of("state","OK","data",Map.copyOf(data));
    }
    static Map<String,Object> worldActors(SQLiteDatabase db,JSONObject catalog,String world,String cursor)throws Exception{
        if(db==null||!db.isOpen()||!db.isReadOnly())throw new IllegalStateException("P7_ACTOR_LIST_REFUSED");
        String scope=KanataP7NativeChatCommand.requireText(world,128),after=cursor==null?"":cardId(cursor);
        var entry=catalog.getJSONObject("statements").getJSONObject(fingerprint(WORLD_ACTORS));
        if(!"business".equals(entry.getString("phase"))||!"query".equals(entry.getString("mode"))
                ||!WORLD_ACTORS.equals(entry.getString("sql"))||entry.getInt("arity")!=3)
            throw new IllegalStateException("P7_ACTOR_LIST_REFUSED");
        var entries=new ArrayList<Map<String,Object>>();var seen=new java.util.HashSet<String>();boolean more=false;
        try(var rows=db.rawQuery(WORLD_ACTORS,new Object[]{scope,after,51})){
            while(rows.moveToNext()){
                String id=cardId(rows.getString(0));
                String title=KanataP7NativeChatCommand.requireText(rows.getString(1),512);
                if(id.equals(after)||!seen.add(id)||title.indexOf(0)>=0||title.codePoints().anyMatch(c->c>=0xd800&&c<=0xdfff))
                    throw new IllegalStateException("P7_ACTOR_LIST_REFUSED");
                if(entries.size()==50){if(rows.moveToNext())throw new IllegalStateException("P7_ACTOR_LIST_REFUSED");more=true;break;}
                entries.add(Map.of("id",id,"title",title));
            }
        }
        var data=new java.util.LinkedHashMap<String,Object>();data.put("worldId",scope);data.put("entries",java.util.List.copyOf(entries));
        if(more)data.put("cursor",entries.get(entries.size()-1).get("id"));
        return Map.of("state","OK","data",Map.copyOf(data));
    }
    private static String cardId(String id){
        if(id==null||!id.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}"))throw new IllegalArgumentException("P7_CARD_LIST_REFUSED");
        return id;
    }
    private static Map<String,Object> conversationKind(SQLiteDatabase db,JSONObject catalog,KanataP7NativeChatCommand.Request request)throws Exception{
        if(!db.isOpen()||!db.isReadOnly())throw new IllegalStateException("P7_KIND_REFUSED");
        var entry=catalog.getJSONObject("statements").getJSONObject(fingerprint(CONVERSATION_KIND));
        if(!"business".equals(entry.getString("phase"))||!"query".equals(entry.getString("mode"))
                ||!CONVERSATION_KIND.equals(entry.getString("sql"))||entry.getInt("arity")!=2)throw new IllegalStateException("P7_KIND_REFUSED");
        String kind;
        try(var rows=db.rawQuery(CONVERSATION_KIND,new Object[]{request.worldId(),request.conversationId()})){
            if(!rows.moveToFirst())throw new IllegalArgumentException("P7_KIND_REFUSED");
            kind=rows.getString(0);
            if(!("private".equals(kind)||"group".equals(kind))||rows.moveToNext())throw new IllegalStateException("P7_KIND_REFUSED");
        }
        return Map.of("state","OK","data",Map.of("worldId",request.worldId(),"conversationId",request.conversationId(),"kind",kind));
    }
    static Map<String,Object> readAuthenticated(SQLiteDatabase db,JSONObject catalog,KanataP7NativeChatCommand.Request request,
            android.content.Context context,KanataP7NativeTurnWrite.Guard guard)throws Exception{
        if(request==null||request.kind()!=KanataP7NativeChatCommand.Kind.INSPECT_USAGE_TOTALS)return read(db,catalog,request);
        guard.check();var reply=read(db,catalog,request);
        var dataset=(Map<?,?>)reply.get("data");
        var data=new java.util.LinkedHashMap<String,Object>();
        data.put("groups",dataset.get("groups"));data.put("priceVersion",dataset.get("priceVersion"));
        data.put("installation",KanataP7NativeInstallationUsage.read(context,guard));
        guard.check();return Map.of("state","OK","data",Map.copyOf(data));
    }
    static Map<String, Object> read(SQLiteDatabase readDb, JSONObject catalog,
            KanataP7NativeChatCommand.Request checked) throws Exception {
        if(checked!=null&&checked.kind()==KanataP7NativeChatCommand.Kind.INSPECT_USAGE_TOTALS)
            return KanataP7NativeUsageQuery.read(readDb,catalog,checked);
        if(checked!=null&&checked.kind()==KanataP7NativeChatCommand.Kind.INSPECT_LIFE_BINDING)
            return KanataP7NativeLifeBindingQuery.inspect(readDb,catalog,checked);
        if(checked!=null&&checked.kind()==KanataP7NativeChatCommand.Kind.LIST_ACTORS)
            return worldActors(readDb,catalog,checked.worldId(),checked.cursor());
        if(checked!=null&&checked.kind()==KanataP7NativeChatCommand.Kind.INSPECT_CONVERSATION_KIND)
            return conversationKind(readDb,catalog,checked);
        if(checked!=null&&checked.kind()==KanataP7NativeChatCommand.Kind.LIST_CARDS)
            return activeCards(readDb,catalog,checked.cursor());
        if (checked != null && (checked.kind() == KanataP7NativeChatCommand.Kind.LIST_WORLDS
                || checked.kind() == KanataP7NativeChatCommand.Kind.LIST_CONVERSATIONS))
            return directory(readDb, catalog, checked);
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

