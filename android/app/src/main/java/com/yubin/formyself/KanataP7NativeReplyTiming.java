package com.yubin.formyself;

import android.content.Context;
import android.database.Cursor;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** Ordinary signed native private and group timing policy and exact activity observation.
 * All writes use the existing scoped revision CAS. Only the new narrow world
 * read is added to the business catalog; no schema or portable format changes. */
final class KanataP7NativeReplyTiming {
    static final String WORLD="SELECT id,time_zone,autonomy_enabled,coalesce(archived,0) AS archived FROM worlds WHERE id=?";
    static final String BUSY="SELECT 1 AS busy FROM character_instances i WHERE i.world_id=? AND i.id=? AND i.autonomy_enabled=1\n"
            +"  AND (i.energy<=0.25 OR EXISTS (SELECT 1 FROM virtual_schedules s JOIN virtual_schedule_days d\n"
            +"    ON d.world_id=s.world_id AND d.schedule_id=s.id WHERE s.world_id=i.world_id AND s.instance_id=i.id\n"
            +"    AND d.day=? AND s.start_minute<=? AND ?<s.end_minute))";
    static final String ACCELERATE="UPDATE background_tasks SET not_before=min(not_before,?) WHERE world_id=? AND conversation_id=? AND kind='reply' AND deferred_message_id IS NOT NULL\n"
            +"    AND state='pending' AND json_extract(metadata_json,'$.deferredReply.activityDelay')=1";
    private static final long MAX=9007199254740991L;
    private KanataP7NativeReplyTiming(){}
    private static IllegalStateException refused(){return new IllegalStateException("P7_REPLY_TIMING_REFUSED");}
    private static void need(boolean value){if(!value)throw refused();}
    private static String checked(JSONObject catalog,String sql,String mode,int arity)throws Exception{
        var entry=catalog.getJSONObject("statements").getJSONObject(KanataDurableTxControl.sha256Hex(sql.getBytes(StandardCharsets.UTF_8)));
        need("business".equals(entry.getString("phase"))&&mode.equals(entry.getString("mode"))&&sql.equals(entry.getString("sql"))
                &&arity==entry.getInt("arity"));return sql;
    }
    private static long integer(Cursor c,int column){need(c.getType(column)==Cursor.FIELD_TYPE_INTEGER);return c.getLong(column);}
    private static Long optional(Cursor c,int column){return c.isNull(column)?null:integer(c,column);}
    static boolean valid(long wait){return wait>=1000&&wait<=30000;}
    record Settings(String world,String conversation,String kind,long revision,String title,String mode,long lastRead,
                    Long speakers,Long messages,Long enabledRaw,Long waitRaw){
        boolean enabled(){return enabledRaw!=null&&enabledRaw==1;}
        long waitMs(){return waitRaw==null?5000L:waitRaw;}
        Map<String,Object> wire(){return Map.of("worldId",world,"conversationId",conversation,"revision",revision,"enabled",enabled(),"waitMs",waitMs());}
        @Override public String toString(){return "P7ReplyTiming[redacted]";}
    }
    // Same owner join and exact overview as group limits, preserving all
    // unrelated fields for both private and group configured sends.
    static Settings read(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,String world,String conversation)throws Exception{
        need((BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL||BuildConfig.DEBUG&&BuildConfig.KANATA_PRODUCT_INTEGRATION)&&db!=null&&db.isOpen()&&(db.isReadOnly()||db.inTransaction()));
        KanataP7NativeTurnWrite.context(KanataP7NativeTurnSqlTransaction.observe(db,catalog),guard,world,conversation);
        try(var owner=db.rawQuery(checked(catalog,KanataP7NativeGroupLimits.OWNER,"query",1),new Object[]{world})){
            need(owner.moveToFirst()&&owner.getString(0)!=null&&!owner.moveToNext());
        }
        guard.check();
        try(var row=db.rawQuery(checked(catalog,KanataP7NativeGroupLimits.OVERVIEW,"query",2),new Object[]{world,conversation})){
            need(row.moveToFirst()&&conversation.equals(row.getString(0))&&world.equals(row.getString(10))&&integer(row,12)==0);
            String kind=row.getString(1),title=row.getString(2),mode=row.getString(3);
            long revision=integer(row,4),lastRead=integer(row,5);
            Long speakers=optional(row,6),messages=optional(row,7),enabled=optional(row,8),wait=optional(row,9);
            need(java.util.Set.of("private","group").contains(kind)&&title!=null&&!title.isBlank()&&mode!=null
                    &&java.util.Set.of("inherit","daily","roleplay").contains(mode)&&revision>=1&&revision<=MAX&&lastRead>=0&&lastRead<=MAX
                    &&(speakers==null)==(messages==null)&&("group".equals(kind)?speakers==null||speakers>=1&&speakers<=8&&messages>=speakers&&messages<=32:speakers==null)
                    &&(enabled==null)==(wait==null)&&(enabled==null||(enabled==0L||enabled==1L)&&valid(wait)));
            need(!row.moveToNext());guard.check();return new Settings(world,conversation,kind,revision,title,mode,lastRead,speakers,messages,enabled,wait);
        }
    }
    static Settings update(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,String world,String conversation,
                           long expectedRevision,boolean enabled,long wait,long now)throws Exception{
        need(db!=null&&!db.isReadOnly()&&db.inTransaction()&&valid(wait)&&now>=0&&now<=MAX);
        var prior=read(db,catalog,guard,world,conversation);need(prior.revision()==expectedRevision&&prior.revision()<MAX);
        guard.check();
        try(var stmt=db.compileStatement(checked(catalog,KanataP7NativeGroupLimits.UPDATE,"write",10))){
            stmt.bindString(1,prior.title());stmt.bindString(2,prior.mode());stmt.bindLong(3,prior.lastRead());
            if(prior.speakers()==null){stmt.bindNull(4);stmt.bindNull(5);}else{stmt.bindLong(4,prior.speakers());stmt.bindLong(5,prior.messages());}
            stmt.bindLong(6,enabled?1:0);stmt.bindLong(7,wait);stmt.bindString(8,world);stmt.bindString(9,conversation);stmt.bindLong(10,expectedRevision);
            need(stmt.executeUpdateDelete()==1);
        }
        // Existing repository rule: disabling active timing accelerates only
        // pending activity-created tasks, not explicit/manual waits.
        if(!enabled){
            guard.check();
            try(var stmt=db.compileStatement(checked(catalog,ACCELERATE,"write",3))){
                stmt.bindLong(1,now);stmt.bindString(2,world);stmt.bindString(3,conversation);need(stmt.executeUpdateDelete()>=0);
            }
        }
        var after=read(db,catalog,guard,world,conversation);
        need(after.equals(new Settings(world,conversation,prior.kind(),prior.revision()+1,prior.title(),prior.mode(),prior.lastRead(),
                prior.speakers(),prior.messages(),enabled?1L:0L,wait)));
        guard.check();return after;
    }
    record Slot(int day,int minute){}
    // Intl kanataLocalTime uses Monday=1..Sunday=7 and hourCycle h23.
    // Calendar/TimeZone support API24; reject unrecognized zone IDs instead
    // of TimeZone's silent GMT fallback.
    static Slot localSlot(long now,String zone){
        need(now>=0&&now<=MAX&&zone!=null&&!zone.isBlank()&&zone.length()<=128
                &&java.util.Arrays.asList(java.util.TimeZone.getAvailableIDs()).contains(zone));
        var calendar=new java.util.GregorianCalendar(java.util.TimeZone.getTimeZone(zone),java.util.Locale.ROOT);
        calendar.setTimeInMillis(now);
        return new Slot((calendar.get(java.util.Calendar.DAY_OF_WEEK)+5)%7+1,
                calendar.get(java.util.Calendar.HOUR_OF_DAY)*60+calendar.get(java.util.Calendar.MINUTE));
    }
    private static String enabledZone(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,Settings settings)throws Exception{
        if(!settings.enabled())return null;
        guard.check();
        try(var row=db.rawQuery(checked(catalog,WORLD,"query",1),new Object[]{settings.world()})){
            need(row.moveToFirst()&&settings.world().equals(row.getString(0))&&integer(row,3)==0);
            long enabled=integer(row,2);need(enabled==0||enabled==1);
            String zone=row.getString(1);need(!row.moveToNext());guard.check();
            if(enabled==0)return null;
            need(zone!=null&&!zone.isBlank());return zone;
        }
    }
    private static long selectedDelay(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,
                                      Settings settings,String zone,java.util.List<String> actors,long now)throws Exception{
        if(zone==null)return 0;
        need(actors!=null&&!actors.isEmpty()&&actors.size()<=8&&new java.util.HashSet<>(actors).size()==actors.size());
        var slot=localSlot(now,zone);
        for(String speaker:actors){
            need(speaker!=null&&speaker.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}"));
            guard.check();
            try(var row=db.rawQuery(checked(catalog,BUSY,"query",5),new Object[]{settings.world(),speaker,slot.day(),slot.minute(),slot.minute()})){
                boolean busy=row.moveToFirst();
                if(busy)need(integer(row,0)==1&&!row.moveToNext());
                guard.check();if(busy)return settings.waitMs();
            }
        }
        return 0;
    }
    static long privateDelay(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,
                             String world,String conversation,long now)throws Exception{
        var settings=read(db,catalog,guard,world,conversation);need("private".equals(settings.kind()));
        String zone=enabledZone(db,catalog,guard,settings);if(zone==null)return 0;
        var tx=KanataP7NativeTurnSqlTransaction.observe(db,catalog);
        var actor=tx.one(KanataP7NativeTurnWrite.Statement.SPEAKER,world,conversation,-1,2);
        need(actor!=null&&actor.get("id") instanceof String);
        return selectedDelay(db,catalog,guard,settings,zone,java.util.List.of((String)actor.get("id")),now);
    }
    // Prepared source reservation has already assigned the native ID and
    // written the durable source hint. Respect actual configured timing
    // within the exact same source transaction, never a renderer delay.
    static KanataP7NativeTurnWrite.Receipt schedulePreparedProduct(Context context,SQLiteDatabase db,JSONObject catalog,
            KanataP7NativeTurnWrite.Guard guard,KanataP7NativeTurnWrite.Turn turn,KanataP7NativeTurnWrite.Receipt saved)throws Exception{
        need(KanataP7NativeChatPlugin.productBuild(context)&&db.inTransaction()&&!db.isReadOnly()&&saved.pendingId()==null&&turn.source().equals(saved.sourceId()));
        var settings=read(db,catalog,guard,turn.world(),turn.conversation());long now=System.currentTimeMillis(),delay=0;
        if("private".equals(settings.kind()))delay=privateDelay(db,catalog,guard,turn.world(),turn.conversation(),now);
        else{
            need("group".equals(settings.kind()));
            String zone=enabledZone(db,catalog,guard,settings);
            if(zone!=null){
                var chosen=KanataP7NativeReplyContextRehearsal.timingGroupPlanPinned(context,context.getApplicationContext(),db,catalog,guard,turn.world(),turn.conversation(),saved.sourceId());
                delay=selectedDelay(db,catalog,guard,settings,zone,chosen.speakers(),now);
            }
        }
        if(delay>0)saved=KanataP7NativeTurnWrite.scheduleFreshExisting(KanataP7NativeTurnSqlTransaction.bind(db,catalog),guard,turn.world(),turn.conversation(),saved,delay,now);
        need((saved.pendingId()!=null)==(delay>0));guard.check();return saved;
    }

    // A new source's wait decision and persistence share the same authenticated
    // native SQLite transaction; no renderer can supply busy flags or clock.
    record SourceReceipt(KanataP7NativeTurnWrite.Receipt source,boolean deferred){}
    static final class ConfiguredWrite implements KanataP7NativeScopedWrite{
        private final String world,conversation,text;
        private final java.util.function.BooleanSupplier current;
        private final Context rehearsalAssets;
        private SourceReceipt receipt;
        ConfiguredWrite(String world,String conversation,String text,java.util.function.BooleanSupplier current){
            this(world,conversation,text,current,null);
        }
        ConfiguredWrite(String world,String conversation,String text,java.util.function.BooleanSupplier current,Context rehearsalAssets){
            need(world!=null&&conversation!=null&&text!=null&&current!=null);
            this.world=world;this.conversation=conversation;this.text=text;this.current=current;this.rehearsalAssets=rehearsalAssets;
        }
        @Override public java.util.function.BooleanSupplier current(){return current;}
        @Override public void record(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
            need(context!=null&&"com.yubin.formyself".equals(context.getPackageName())&&receipt==null&&current.getAsBoolean()&&!db.isReadOnly()&&db.inTransaction());
            var settings=read(db,catalog,guard,world,conversation);
            var tx=KanataP7NativeTurnSqlTransaction.bind(db,catalog);guard.check();
            KanataP7NativeTurnWrite.Receipt saved;
            long delay=0;
            if("private".equals(settings.kind())){
                long now=System.currentTimeMillis();delay=privateDelay(db,catalog,guard,world,conversation,now);
                saved=delay==0?KanataP7NativeTurnWrite.saveFreshImmediate(tx,guard,world,conversation,text):
                        KanataP7NativeTurnWrite.saveFreshDeferred(tx,guard,world,conversation,text,delay,true,now);
            }else{
                need("group".equals(settings.kind())&&rehearsalAssets!=null);
                KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,rehearsalAssets);
                String zone=enabledZone(db,catalog,guard,settings);
                saved=KanataP7NativeTurnWrite.saveFreshImmediate(tx,guard,world,conversation,text);
                if(zone!=null){
                    var selected=KanataP7NativeReplyContextRehearsal.timingGroupPlanPinned(context,rehearsalAssets,db,catalog,guard,world,conversation,saved.sourceId());
                    long now=System.currentTimeMillis();
                    delay=selectedDelay(db,catalog,guard,settings,zone,selected.speakers(),now);
                    if(delay>0)saved=KanataP7NativeTurnWrite.scheduleFreshExisting(tx,guard,world,conversation,saved,delay,now);
                }
            }
            need((saved.pendingId()!=null)==(delay>0));receipt=new SourceReceipt(saved,delay>0);guard.check();
        }
        SourceReceipt receipt(){need(receipt!=null);return receipt;}
    }
    static final class Write implements KanataP7NativeScopedWrite{
        private final String world,conversation;
        private final long revision,wait;
        private final boolean enabled;
        private final java.util.function.BooleanSupplier current;
        private Settings receipt;
        Write(String world,String conversation,long revision,boolean enabled,long wait,java.util.function.BooleanSupplier current){
            need(world!=null&&conversation!=null&&revision>=1&&valid(wait)&&current!=null);
            this.world=world;this.conversation=conversation;this.revision=revision;this.enabled=enabled;this.wait=wait;this.current=current;
        }
        @Override public java.util.function.BooleanSupplier current(){return current;}
        @Override public void record(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
            need(context!=null&&"com.yubin.formyself".equals(context.getPackageName())&&receipt==null&&current.getAsBoolean());
            receipt=update(db,catalog,guard,world,conversation,revision,enabled,wait,System.currentTimeMillis());
        }
        Settings receipt(){need(receipt!=null);return receipt;}
    }
}
