package com.yubin.formyself;

import android.database.Cursor;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONObject;
import java.util.Map;
import java.util.LinkedHashMap;

/** Bounded role/grant observation under the already-authenticated native
 * session's pinned read-only worker. No generic SQL, life rows, card body,
 * credential, history, or raw style leaves inspect(). */
final class KanataP7NativeLifeBindingQuery {
    // Same byte-identical catalog statement as kanataLifeBindingProjection.js.
    static final String SQL = "WITH selected AS (\n  SELECT scope,world_id,instance_id FROM role_bindings\n  WHERE scope IN (?,'global') ORDER BY CASE WHEN scope='global' THEN 1 ELSE 0 END LIMIT 1\n)\nSELECT coalesce(bs.revision,0) AS binding_revision,s.scope,s.world_id,s.instance_id,\n  CASE WHEN v.id IS NOT NULL THEN 1 ELSE 0 END AS available,\n  CASE WHEN json_type(i.overrides_json,'$.name') IS NULL THEN json_type(v.definition_json,'$.name') ELSE json_type(i.overrides_json,'$.name') END AS name_type,\n  substr(CASE WHEN json_type(i.overrides_json,'$.name') IS NULL THEN json_extract(v.definition_json,'$.name') ELSE json_extract(i.overrides_json,'$.name') END,1,128) AS role_name,\n  i.revision AS actor_revision,i.card_version_id,g.id AS grant_id,g.revision AS grant_revision,\n  coalesce(g.can_read,0) AS can_read,coalesce(g.can_remember,0) AS can_remember,coalesce(g.can_share,0) AS can_share,\n  c.id AS conversation_id,c.revision AS conversation_revision,wi.id AS identity_id,\n  CASE WHEN g.can_read=1 AND c.id IS NOT NULL THEN CASE WHEN json_type(i.overrides_json,'$.speechStyle') IS NULL THEN json_type(v.definition_json,'$.speechStyle') ELSE json_type(i.overrides_json,'$.speechStyle') END END AS style_type,\n  CASE WHEN g.can_read=1 AND c.id IS NOT NULL THEN substr(CASE WHEN json_type(i.overrides_json,'$.speechStyle') IS NULL THEN json_extract(v.definition_json,'$.speechStyle') ELSE json_extract(i.overrides_json,'$.speechStyle') END,1,500) END AS speech_style\nFROM dataset_metadata d\nLEFT JOIN role_binding_state bs ON bs.singleton=1\nLEFT JOIN selected s ON 1=1\nLEFT JOIN worlds w ON w.id=s.world_id AND coalesce(w.archived,0)=0\nLEFT JOIN world_identities wi ON wi.world_id=w.id AND wi.id=w.identity_id AND wi.user_id=d.user_id\nLEFT JOIN participants up ON up.world_id=w.id AND up.id=wi.id AND up.kind='user' AND up.identity_id=wi.id\nLEFT JOIN character_instances i ON i.world_id=w.id AND i.id=s.instance_id AND up.id IS NOT NULL\nLEFT JOIN participants ap ON ap.world_id=w.id AND ap.id=i.id AND ap.kind='character' AND ap.instance_id=i.id\nLEFT JOIN card_versions v ON v.card_id=i.card_id AND v.id=i.card_version_id AND ap.id IS NOT NULL\nLEFT JOIN life_grants g ON g.world_id=w.id AND g.instance_id=i.id AND g.module_id=? AND v.id IS NOT NULL\nLEFT JOIN conversations c ON c.world_id=w.id AND c.type='private' AND g.can_read=1\n  AND EXISTS(SELECT 1 FROM conversation_participants p WHERE p.world_id=c.world_id AND p.conversation_id=c.id AND p.kind='user' AND p.participant_id=wi.id)\n  AND EXISTS(SELECT 1 FROM conversation_participants p WHERE p.world_id=c.world_id AND p.conversation_id=c.id AND p.kind='character' AND p.participant_id=i.id)\n  AND (SELECT count(*) FROM conversation_participants p WHERE p.world_id=c.world_id AND p.conversation_id=c.id)=2\nWHERE d.singleton=1 LIMIT 2";
    private static final long MAX_REVISION = 9_007_199_254_740_991L;
    private KanataP7NativeLifeBindingQuery(){}
    private static IllegalStateException refused(){return new IllegalStateException("P7_LIFE_BINDING_QUERY_REFUSED");}
    private static String id(String value){
        if(value==null||!value.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}"))throw refused();
        return value;
    }
    private static String text(String value,int max){
        KanataP7NativeChatCommand.requireText(value,max);
        if(value.indexOf(0)>=0
                ||value.codePoints().anyMatch(cp->cp>=0xd800&&cp<=0xdfff))throw refused();
        return value;
    }
    private static long revision(Cursor rows,String column,long min){
        int index=rows.getColumnIndexOrThrow(column);
        if(rows.isNull(index)||rows.getType(index)!=Cursor.FIELD_TYPE_INTEGER)throw refused();
        long value=rows.getLong(index);if(value<min||value>MAX_REVISION)throw refused();return value;
    }
    private static boolean flag(Cursor rows,String column){
        long v=revision(rows,column,0);if(v>1)throw refused();return v==1;
    }
    private static String get(Cursor rows,String column){return rows.getString(rows.getColumnIndexOrThrow(column));}
    private static String fingerprint(String sql)throws Exception{
        byte[] bytes=java.security.MessageDigest.getInstance("SHA-256").digest(sql.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var hex=new StringBuilder();for(byte b:bytes)hex.append(Character.forDigit((b>>>4)&15,16)).append(Character.forDigit(b&15,16));return hex.toString();
    }
    record Role(String worldId,String instanceId,String name){
        @Override public String toString(){return "P7LifeRole[redacted]";}
        Map<String,Object> wire(){return Map.of("worldId",worldId,"instanceId",instanceId,"name",name);}
    }
    // The ready-only private projection remains on the worker. The renderer
    // receives only the safe metadata below, not the grant ID or prompt style.
    record Scope(String module,String source,long bindingRevision,String status,Role role,
            boolean read,boolean remember,boolean share,long grantRevision,String grantId,
            long actorRevision,String cardVersionId,String conversationId,long conversationRevision,
            String identityId,String speechStyle){
        @Override public String toString(){return "P7LifeScope[redacted]";}
        Map<String,Object> inspect(){
            var value=new LinkedHashMap<String,Object>();
            value.put("moduleId",module);value.put("source",source);value.put("bindingRevision",bindingRevision);value.put("status",status);
            if(role!=null){
                value.put("role",role.wire());value.put("read",read);value.put("remember",remember);
                value.put("share",share);value.put("grantRevision",grantRevision);
            }
            return Map.copyOf(value);
        }
    }
    private static Scope absent(String module,String source,long revision,String status){
        return new Scope(module,source,revision,status,null,false,false,false,0,null,0,null,null,0,null,null);
    }
    static Scope readScope(SQLiteDatabase db,JSONObject catalog,String module)throws Exception{
        if(db==null||!db.isOpen()||!db.isReadOnly()||db.inTransaction())throw refused();
        return readChecked(db,catalog,module,module);
    }
    // Native-internal transaction recheck for a future role reminder attempt.
    // A read-only projection is not permission to commit; this path requires
    // the same writable pinned transaction and guard as the attempt record.
    static Scope readScopeForCommit(SQLiteDatabase db,JSONObject catalog,String module,
            KanataP7NativeTurnWrite.Guard guard)throws Exception{
        if(db==null||!db.isOpen()||db.isReadOnly()||!db.inTransaction()||guard==null)throw refused();
        guard.check();var result=readChecked(db,catalog,module,module);guard.check();return result;
    }
    static boolean aggregateModule(String module){return "home".equals(module)||"reports".equals(module);}
    static boolean sourceModule(String module){return module!=null&&java.util.Set.of("mood","weight","savings","schedule","todo").contains(module);}
    // Select the aggregate role ONCE. Never resolve a different module's
    // independent role setting as the owner of home/report data. Reuse the
    // exact fixed catalog query's separate selection and grant parameters.
    static Scope readAggregateSource(SQLiteDatabase db,JSONObject catalog,Scope aggregate,String module,
            KanataP7NativeTurnWrite.Guard guard,boolean committing)throws Exception{
        if(aggregate==null||!aggregateModule(aggregate.module())||!sourceModule(module)||!"ready".equals(aggregate.status())
                ||aggregate.role()==null||guard==null)throw refused();
        guard.check();
        var current=committing?readScopeForCommit(db,catalog,aggregate.module(),guard):readScope(db,catalog,aggregate.module());
        if(!aggregate.equals(current))throw refused();
        var source=readChecked(db,catalog,aggregate.module(),module);guard.check();
        if(!aggregate.role().equals(source.role())||aggregate.bindingRevision()!=source.bindingRevision()||!aggregate.source().equals(source.source()))throw refused();
        if("ready".equals(source.status())){
            if(aggregate.actorRevision()!=source.actorRevision()||!aggregate.cardVersionId().equals(source.cardVersionId())
                ||!aggregate.conversationId().equals(source.conversationId())||aggregate.conversationRevision()!=source.conversationRevision()
                ||!aggregate.identityId().equals(source.identityId())||!aggregate.speechStyle().equals(source.speechStyle()))throw refused();
        }else if(!"permission-required".equals(source.status())||source.read())throw refused();
        var after=committing?readScopeForCommit(db,catalog,aggregate.module(),guard):readScope(db,catalog,aggregate.module());
        if(!aggregate.equals(after))throw refused();
        guard.check();return source;
    }
    private static Scope readChecked(SQLiteDatabase db,JSONObject catalog,String selection,String module)throws Exception{
        if(!KanataP7NativeChatCommand.isLifeModule(selection)||!KanataP7NativeChatCommand.isLifeModule(module)
                ||!selection.equals(module)&&(!aggregateModule(selection)||!sourceModule(module)))throw refused();
        var entry=catalog.getJSONObject("statements").getJSONObject(fingerprint(SQL));
        if(!"business".equals(entry.getString("phase"))||!"query".equals(entry.getString("mode"))
                ||!SQL.equals(entry.getString("sql"))||entry.getInt("arity")!=2)throw refused();
        try(var rows=db.rawQuery(SQL,new Object[]{selection,module})){
            if(!rows.moveToFirst())throw refused();
            long rev=revision(rows,"binding_revision",0);
            String scope=get(rows,"scope"),world=get(rows,"world_id"),instance=get(rows,"instance_id");
            if(scope!=null&&!selection.equals(scope)&&!"global".equals(scope))throw refused();
            String source=scope==null?"none":"global".equals(scope)?"global":"module";
            if(scope!=null&&rev==0)throw refused();
            if(world==null&&instance==null){
                if(rows.moveToNext())throw refused();
                return absent(module,source,rev,"unselected");
            }
            if(scope==null)throw refused();
            id(world);id(instance);
            if(!flag(rows,"available")){
                if(rows.moveToNext())throw refused();
                return absent(module,source,rev,"unavailable");
            }
            if(!"text".equals(get(rows,"name_type")))throw refused();
            var role=new Role(world,instance,text(get(rows,"role_name"),256));
            boolean read=flag(rows,"can_read"),remember=flag(rows,"can_remember"),share=flag(rows,"can_share");
            String grant=get(rows,"grant_id");long grantRevision=0;
            if(grant!=null){id(grant);grantRevision=revision(rows,"grant_revision",1);}
            else if(read||remember||share||get(rows,"grant_revision")!=null)throw refused();
            String conversation=get(rows,"conversation_id");
            if(!read){
                if(conversation!=null||get(rows,"speech_style")!=null||get(rows,"style_type")!=null||rows.moveToNext())throw refused();
                return new Scope(module,source,rev,"permission-required",role,read,remember,share,grantRevision,
                    null,0,null,null,0,null,null);
            }
            if(conversation==null){
                if(rows.moveToNext())throw refused();
                return absent(module,source,rev,"unavailable");
            }
            if(grantRevision==0||!"text".equals(get(rows,"style_type")))throw refused();
            String identity=id(get(rows,"identity_id"));if(identity.equals(instance))throw refused();
            var result=new Scope(module,source,rev,"ready",role,read,remember,share,grantRevision,grant,
                    revision(rows,"actor_revision",1),id(get(rows,"card_version_id")),id(conversation),
                    revision(rows,"conversation_revision",1),identity,text(get(rows,"speech_style"),1000));
            if(rows.moveToNext())return absent(module,source,rev,"unavailable"); // ambiguous private conversation
            return result;
        }
    }
    static Map<String,Object> inspect(SQLiteDatabase db,JSONObject catalog,KanataP7NativeChatCommand.Request request)throws Exception{
        if(request==null||request.kind()!=KanataP7NativeChatCommand.Kind.INSPECT_LIFE_BINDING)throw refused();
        var checked=KanataP7NativeChatCommand.parse(Map.of("type","inspectLifeBinding","moduleId",request.text()));
        return Map.of("state","OK","data",readScope(db,catalog,checked.text()).inspect());
    }
}
