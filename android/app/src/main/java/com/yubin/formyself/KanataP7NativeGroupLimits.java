package com.yubin.formyself;

import android.content.Context;
import android.database.Cursor;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** Signed ordinary-only group reply policy. Existing catalog statements and
 * owner/world/identity proof; only two limit fields may change, guarded CAS.
 * The independent group-plan validator compares its limits with this exact
 * native DB state. No scheduler, automatic provider call or release grant. */
final class KanataP7NativeGroupLimits {
    static final String OVERVIEW="SELECT c.id,c.type,c.title,c.mode,c.revision,c.last_read_at,c.max_speakers,c.max_messages,c.reply_timing_enabled,c.reply_wait_ms,\n"
            +"  w.id AS world_id,w.name,w.archived,w.default_chat_mode\n"
            +"  FROM conversations c JOIN worlds w ON w.id=c.world_id WHERE c.world_id=? AND c.id=?";
    static final String UPDATE="UPDATE conversations SET title=?,mode=?,last_read_at=?,max_speakers=?,max_messages=?,\n"
            +"    reply_timing_enabled=?,reply_wait_ms=?,revision=revision+1 WHERE world_id=? AND id=? AND revision=?";
    static final String OWNER=KanataP7NativeDirectoryEdit.Statement.ATTACH_WORLD_READ.sql;
    private static final long MAX_REVISION=9007199254740991L;
    private KanataP7NativeGroupLimits(){}
    private static IllegalStateException refused(){return new IllegalStateException("P7_GROUP_LIMITS_REFUSED");}
    private static void need(boolean value){if(!value)throw refused();}
    private static String checked(JSONObject catalog,String sql,String mode,int arity)throws Exception{
        var entry=catalog.getJSONObject("statements").getJSONObject(KanataDurableTxControl.sha256Hex(sql.getBytes(StandardCharsets.UTF_8)));
        need("business".equals(entry.getString("phase"))&&mode.equals(entry.getString("mode"))
                &&sql.equals(entry.getString("sql"))&&arity==entry.getInt("arity"));
        return sql;
    }
    private static long integer(Cursor cursor,int index){
        need(cursor.getType(index)==Cursor.FIELD_TYPE_INTEGER);
        return cursor.getLong(index);
    }
    private static Long nullable(Cursor cursor,int index){return cursor.isNull(index)?null:integer(cursor,index);}
    private static boolean valid(long speakers,long messages){return speakers>=1&&speakers<=8&&messages>=speakers&&messages<=32;}
    record Settings(String world,String conversation,long revision,String title,String mode,long lastRead,Long speakers,Long messages,Long timing,Long waitMs){
        int maxSpeakers(){return speakers==null?2:speakers.intValue();}
        int maxMessages(){return messages==null?8:messages.intValue();}
        Map<String,Object> wire(){return Map.of("worldId",world,"conversationId",conversation,"revision",revision,
                "maxSpeakers",maxSpeakers(),"maxMessages",maxMessages());}
        @Override public String toString(){return "P7GroupLimits[redacted]";}
    }
    // The same native observation is also consumed by the group-plan validator
    // in a pinned read or write transaction, never a renderer-supplied limit.
    static Settings read(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,String world,String conversation)throws Exception{
        need((BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL||BuildConfig.DEBUG&&BuildConfig.KANATA_PRODUCT_INTEGRATION)&&db!=null&&db.isOpen()&&(db.isReadOnly()||db.inTransaction()));
        need(world!=null&&world.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")&&conversation!=null&&conversation.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}"));
        guard.check();
        try(var owner=db.rawQuery(checked(catalog,OWNER,"query",1),new Object[]{world})){
            need(owner.moveToFirst()&&owner.getString(0)!=null&&!owner.moveToNext());
        }
        guard.check();
        try(var row=db.rawQuery(checked(catalog,OVERVIEW,"query",2),new Object[]{world,conversation})){
            need(row.moveToFirst()&&conversation.equals(row.getString(0))&&"group".equals(row.getString(1))
                    &&world.equals(row.getString(10))&&integer(row,12)==0);
            String title=row.getString(2),mode=row.getString(3);
            long revision=integer(row,4),lastRead=integer(row,5);
            Long speakers=nullable(row,6),messages=nullable(row,7),timing=nullable(row,8),wait=nullable(row,9);
            need(title!=null&&!title.isBlank()&&mode!=null&&java.util.Set.of("inherit","daily","roleplay").contains(mode)
                    &&revision>=1&&revision<=MAX_REVISION&&lastRead>=0&&lastRead<=MAX_REVISION
                    &&(speakers==null)==(messages==null)&&(speakers==null||valid(speakers,messages))
                    &&(timing==null)==(wait==null)&&(timing==null||(timing==0L||timing==1L)&&wait>=1000L&&wait<=30000L));
            need(!row.moveToNext());guard.check();
            return new Settings(world,conversation,revision,title,mode,lastRead,speakers,messages,timing,wait);
        }
    }
    static Settings update(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,
                           KanataP7NativeChatCommand.Request request)throws Exception{
        need(db!=null&&!db.isReadOnly()&&db.inTransaction()&&request!=null&&request.kind()==KanataP7NativeChatCommand.Kind.SET_GROUP_LIMITS);
        int speakers=Integer.parseInt(request.text()),messages=Integer.parseInt(request.payload());need(valid(speakers,messages));
        var prior=read(db,catalog,guard,request.worldId(),request.conversationId());
        need(prior.revision()==request.expectedRevision()&&prior.revision()<MAX_REVISION
                &&(prior.maxSpeakers()!=speakers||prior.maxMessages()!=messages));
        guard.check();
        try(var stmt=db.compileStatement(checked(catalog,UPDATE,"write",10))){
            stmt.bindString(1,prior.title());stmt.bindString(2,prior.mode());stmt.bindLong(3,prior.lastRead());
            stmt.bindLong(4,speakers);stmt.bindLong(5,messages);
            if(prior.timing()==null){stmt.bindNull(6);stmt.bindNull(7);}
            else{stmt.bindLong(6,prior.timing());stmt.bindLong(7,prior.waitMs());}
            stmt.bindString(8,prior.world());stmt.bindString(9,prior.conversation());stmt.bindLong(10,prior.revision());
            need(stmt.executeUpdateDelete()==1);
        }
        var after=read(db,catalog,guard,prior.world(),prior.conversation());
        var expected=new Settings(prior.world(),prior.conversation(),prior.revision()+1,prior.title(),prior.mode(),prior.lastRead(),
                (long)speakers,(long)messages,prior.timing(),prior.waitMs());
        need(expected.equals(after));guard.check();return after;
    }
    static final class Write implements KanataP7NativeScopedWrite{
        private final KanataP7NativeChatCommand.Request request;
        private final java.util.function.BooleanSupplier current;
        private Settings receipt;
        Write(KanataP7NativeChatCommand.Request request,java.util.function.BooleanSupplier current){
            need(request!=null&&request.kind()==KanataP7NativeChatCommand.Kind.SET_GROUP_LIMITS&&current!=null);this.request=request;this.current=current;
        }
        @Override public java.util.function.BooleanSupplier current(){return current;}
        @Override public void record(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
            need(context!=null&&"com.yubin.formyself".equals(context.getPackageName())&&receipt==null&&current.getAsBoolean());
            receipt=update(db,catalog,guard,request);
        }
        Settings receipt(){need(receipt!=null);return receipt;}
    }
}
