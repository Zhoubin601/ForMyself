package com.yubin.formyself;

import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONObject;
import java.util.Map;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Binds the native-only directory mutation to the fixed packaged SQL catalog.
 * Caller opens, fences, and commits the actual encrypted transaction. */
final class KanataP7NativeDirectorySqlTransaction {
    private KanataP7NativeDirectorySqlTransaction(){}
    static KanataP7NativeDirectoryEdit.Transaction bind(SQLiteDatabase db,JSONObject catalog){
        return bindMode(db,catalog,true);
    }
    private static KanataP7NativeDirectoryEdit.Transaction bindMode(SQLiteDatabase db,JSONObject catalog,boolean writable){
        if(db==null||catalog==null||!db.isOpen()||(writable?db.isReadOnly()||!db.inTransaction():!db.isReadOnly()))throw denied();
        Thread owner=Thread.currentThread();
        return new KanataP7NativeDirectoryEdit.Transaction(){
            private String checked(KanataP7NativeDirectoryEdit.Statement s,boolean write,Object[] args)throws Exception{
                if(Thread.currentThread()!=owner||!db.isOpen()||(writable?db.isReadOnly()||!db.inTransaction():!db.isReadOnly())
                        ||(write&&!writable)||s==null||s.write!=write||s.arity!=args.length)throw denied();
                var digest=MessageDigest.getInstance("SHA-256").digest(s.sql.getBytes(StandardCharsets.UTF_8));
                var hex=new StringBuilder();
                for(byte b:digest)hex.append(Character.forDigit((b>>>4)&15,16)).append(Character.forDigit(b&15,16));
                String hash=hex.toString();
                var entry=catalog.getJSONObject("statements").getJSONObject(hash);
                if(!"business".equals(entry.getString("phase"))||!(write?"write":"query").equals(entry.getString("mode"))
                        ||!s.sql.equals(entry.getString("sql"))||s.arity!=entry.getInt("arity"))throw denied();
                return s.sql;
            }
            @Override public Map<String,Object> one(KanataP7NativeDirectoryEdit.Statement s,Object... args)throws Exception{
                try(var rows=db.rawQuery(checked(s,false,args),args)){
                    if(!rows.moveToFirst())return null;
                    var entry=switch(s){
                        case OWNER_READ -> Map.<String,Object>of("user_id",rows.getString(0));
                        case ATTACH_WORLD_READ -> Map.<String,Object>of("identity_id",rows.getString(0));
                        case GROUP_ACTOR_READ,GROUP_MEMBER_READ -> Map.<String,Object>of("id",rows.getString(0));
                        case ATTACH_CARD_READ -> Map.<String,Object>of("id",rows.getString(0),"version_id",rows.getString(1),"title",rows.getString(2));
                        default -> Map.<String,Object>of("id",rows.getString(0),"title",rows.getString(1),"revision",rows.getLong(2));
                    };
                    if(rows.moveToNext())throw denied();
                    return entry;
                }
            }
            @Override public int execute(KanataP7NativeDirectoryEdit.Statement s,Object... args)throws Exception{
                try(var stmt=db.compileStatement(checked(s,true,args))){
                    for(int i=0;i<args.length;i++){
                        if(args[i]==null&&s==KanataP7NativeDirectoryEdit.Statement.PRIVATE_INSERT&&i>=7&&i<=10)stmt.bindNull(i+1);
                        else if(args[i] instanceof String value)stmt.bindString(i+1,value);
                        else if(args[i] instanceof Long value)stmt.bindLong(i+1,value);
                        else throw denied();
                    }
                    return stmt.executeUpdateDelete();
                }
            }
        };
    }
    // Native entry point. No production authority
    // is granted by this method. Caller still owns the pinned transaction.
    static Map<String,Object> createWorld(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,
            String title)throws Exception{
        String zone=java.util.TimeZone.getDefault().getID();
        if(!java.util.Arrays.asList(java.util.TimeZone.getAvailableIDs()).contains(zone))zone="UTC";
        var entry=KanataP7NativeDirectoryEdit.createWorld(bind(db,catalog),guard::check,
                java.util.UUID.randomUUID().toString(),java.util.UUID.randomUUID().toString(),title,zone,System.currentTimeMillis());
        return Map.of("state","OK","data",Map.of("worldId",entry.id(),"title",entry.title(),"revision",entry.revision()));
    }
    // Native current-card attachment. Caller owns the pinned transaction and authority.
    static Map<String,Object> attachCard(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,
            String world,String card,String version)throws Exception{
        String instance=java.util.UUID.randomUUID().toString(),conversation=java.util.UUID.randomUUID().toString();
        var entry=KanataP7NativeDirectoryEdit.attachCard(bind(db,catalog),guard::check,world,card,version,instance,conversation);
        return Map.of("state","OK","data",Map.of("worldId",world,"instanceId",instance,"conversationId",entry.id(),"title",entry.title(),"revision",entry.revision()));
    }
    // Native group creation; caller holds the exact authenticated transaction.
    static Map<String,Object> createGroup(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,
            String world,String title,java.util.List<String> actors)throws Exception{
        var entry=KanataP7NativeDirectoryEdit.createGroup(bind(db,catalog),guard::check,world,title,
                actors,java.util.UUID.randomUUID().toString());
        return Map.of("state","OK","data",Map.of("worldId",world,"conversationId",entry.id(),"title",entry.title(),"revision",entry.revision()));
    }
    static Map<String,Object> execute(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,
            KanataP7NativeChatCommand.Request command)throws Exception{
        if(command!=null&&command.kind()==KanataP7NativeChatCommand.Kind.CREATE_WORLD){
            if(command.worldId()!=null||command.conversationId()!=null||command.expectedRevision()!=0L)throw denied();
            return createWorld(db,catalog,guard,command.text());
        }
        if(command!=null&&command.kind()==KanataP7NativeChatCommand.Kind.ATTACH_CARD){
            if(command.worldId()==null||command.conversationId()!=null||command.cursor()!=null||command.expectedRevision()!=0L)throw denied();
            return attachCard(db,catalog,guard,command.worldId(),command.text(),command.payload());
        }
        if(command!=null&&command.kind()==KanataP7NativeChatCommand.Kind.CREATE_GROUP){
            if(command.worldId()==null||command.conversationId()!=null||command.cursor()!=null||command.expectedRevision()!=0L)throw denied();
            return createGroup(db,catalog,guard,command.worldId(),command.text(),KanataP7NativeChatCommand.parseActorIds(command.payload()));
        }
        boolean rename=KanataP7NativeChatCommand.isDirectoryRename(command);
        if(!rename&&!KanataP7NativeChatCommand.isDirectoryInspect(command))throw denied();
        boolean world=command.kind()==KanataP7NativeChatCommand.Kind.RENAME_WORLD
                ||command.kind()==KanataP7NativeChatCommand.Kind.INSPECT_WORLD_TITLE;
        var kind=world?KanataP7NativeDirectoryEdit.Kind.WORLD:KanataP7NativeDirectoryEdit.Kind.CONVERSATION;
        var tx=bindMode(db,catalog,rename);
        var entry=rename?KanataP7NativeDirectoryEdit.rename(tx,guard::check,new KanataP7NativeDirectoryEdit.Request(
                kind,command.worldId(),command.conversationId(),command.expectedRevision(),command.text())):
                KanataP7NativeDirectoryEdit.inspect(tx,guard::check,kind,command.worldId(),command.conversationId());
        var data=new java.util.LinkedHashMap<String,Object>();
        data.put("worldId",command.worldId());if(!world)data.put("conversationId",command.conversationId());
        data.put("title",entry.title());data.put("revision",entry.revision());
        return Map.of("state","OK","data",Map.copyOf(data));
    }
    private static IllegalStateException denied(){return new IllegalStateException("P7_NATIVE_DIRECTORY_CATALOG_REFUSED");}
}
