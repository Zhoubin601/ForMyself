package com.yubin.formyself;

import android.content.Context;
import android.os.SystemClock;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.HashMap;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Fixed signed disposable native social-stage runner. No provider, arbitrary
 * SQL or registration in the ordinary renderer. Stage requests are constructed
 * by the native-owned SocialSession, and each stage closes its transaction
 * before any offline completion can be consumed. */
final class KanataP7NativeSocialStage {
    private static final String MANIFEST="e5c46fde8ab060740fcebf1538220c2b172d30a6b0e364e4741dad120d7f544b";
    private static final Map<String,Integer> COUNTS=Map.of("accept",49,"begin",22,"complete",78,"dispatch",49,"outcome",6,"pending",52,"prepare",49,"settle",7,"fail",7);
    private static final Set<String> TEMP_ONLY=Set.of("prepare","dispatch","accept");
    private static void need(boolean ok){if(!ok)throw new IllegalStateException("P7_NATIVE_SOCIAL_STAGE_REFUSED");}
    private KanataP7NativeSocialStage(){}
    record Result(long issuedWall,long issuedMonotonic,JSONObject receipt){
        @Override public String toString(){return "NativeSocialStageResult[redacted]";}
    }
    private static Map<String,String> modes(Context context,JSONObject catalog,String stage)throws Exception{
        need(COUNTS.containsKey(stage));
        String raw;try(var in=context.getAssets().open("kanata-sqlite-native-social-scene-statements.json")){
            raw=new String(in.readAllBytes(),StandardCharsets.UTF_8);
        }
        need(raw.length()<=100000&&MANIFEST.equals(KanataDurableTxControl.sha256Hex(raw.getBytes(StandardCharsets.UTF_8))));
        var stages=new JSONObject(raw);need(stages.length()==COUNTS.size());
        for(String name:COUNTS.keySet())need(stages.has(name));
        var selected=stages.getJSONObject(stage);need(selected.length()==COUNTS.get(stage));
        Map<String,String> map=new HashMap<>();var keys=selected.keys();
        while(keys.hasNext()){
            String hash=keys.next(),mode=selected.getString(hash);
            var entry=catalog.getJSONObject("statements").getJSONObject(hash);String sql=entry.getString("sql");
            need(hash.matches("[0-9a-f]{64}")&&Set.of("query","write","ddl").contains(mode)&&"business".equals(entry.getString("phase"))
                &&mode.equals(entry.getString("mode"))&&hash.equals(KanataDurableTxControl.sha256Hex(sql.getBytes(StandardCharsets.UTF_8))));
            if("outcome".equals(stage))need("query".equals(mode));
            if(TEMP_ONLY.contains(stage)&&!"query".equals(mode)){
                need("ddl".equals(mode)&&sql.startsWith("CREATE TEMP TABLE IF NOT EXISTS kanata_event_integrity (")
                    ||"write".equals(mode)&&(sql.equals("DELETE FROM temp.kanata_event_integrity")||sql.startsWith("INSERT INTO temp.kanata_event_integrity(")));
            }
            map.put(hash,mode);
        }
        return Map.copyOf(map);
    }
    private static Result run(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,JSONObject request)throws Exception{
        String stage=KanataP7NativeEventReview.text(request,"stage",12);
        need(COUNTS.containsKey(stage)&&request.toString().length()<=80000);
        if("outcome".equals(stage))need(db.isReadOnly());
        else need(!db.isReadOnly()&&db.inTransaction());
        var selected=modes(context,catalog,stage);
        guard.check();long wall=System.currentTimeMillis(),mono=SystemClock.elapsedRealtime();
        var scope=new JSONObject().put("key",java.util.UUID.randomUUID().toString()).put("now",wall).put("request",request);
        var result=KanataP7NativeDetachedEventBridge.run(context,db,catalog,guard,"kanata-sqlite-native-social-scene.js","P7SocialScene",
            "https://p7-social-scene.invalid/",scope,selected,receipt->{
                need(stage.equals(KanataP7NativeEventReview.text(receipt,"stage",12))&&receipt.toString().length()<=200000);
                guard.check();return new JSONObject(receipt.toString());
            });
        return new Result(wall,mono,result);
    }
    static Result outcome(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,KanataP7NativeSocialSession session,String owner)throws Exception{
        return run(context,db,catalog,guard,session.outcome(owner));
    }
    /**
     * Signed disposable instrumentation only. The exact fresh preset has
     * already been configured through ordinary native activity/schedule/policy
     * operations. Rewind only its watermark by two finished windows so the
     * actual manual-window and social repositories can run deterministically.
     * No fixture clock, world data or actor selection comes from a renderer.
     */
    static final class FixtureSeed implements KanataP7NativeScopedWrite {
        private static final long WINDOW=1800000L;
        private static final String ADVANCE="UPDATE worlds SET last_simulated_at=? WHERE id=? AND revision=? AND last_simulated_at=?\n"
            +"  AND autonomy_enabled=1 AND coalesce(archived,0)=0";
        private final String world;
        private final Set<String> actors;
        private final long revision;
        private final int dailyLimit;
        private long anchor=-1;
        FixtureSeed(String world,String first,String second,long revision){this(world,first,second,revision,2);}
        FixtureSeed(String world,String first,String second,long revision,int dailyLimit){
            need(world!=null&&world.matches("world-[0-9a-f]{32}")&&first!=null&&second!=null
                &&first.matches("instance-[0-9a-f]{32}")&&second.matches("instance-[0-9a-f]{32}")&&!first.equals(second)&&revision>=1&&(dailyLimit==0||dailyLimit==2));
            this.world=world;this.actors=Set.of(first,second);this.revision=revision;this.dailyLimit=dailyLimit;
        }
        @Override public BooleanSupplier current(){return ()->true;}
        @Override public void record(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
            need(BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL&&"com.yubin.formyself".equals(context.getPackageName())
                &&anchor<0&&!db.isReadOnly()&&db.inTransaction());
            guard.check();
            for(String table:new String[]{"messages","background_tasks","usage_events","life_grants","world_events"}){
                try(var row=db.rawQuery("SELECT count(*) FROM "+table,new Object[]{})){need(row.moveToFirst()&&row.getLong(0)==0&&!row.moveToNext());}
            }
            try(var row=db.rawQuery("SELECT count(*) FROM worlds",new Object[]{})){need(row.moveToFirst()&&row.getLong(0)==1&&!row.moveToNext());}
            long watermark;
            try(var row=db.rawQuery("SELECT revision,last_simulated_at,autonomy_enabled,proactive_enabled,notifications_enabled FROM worlds WHERE id=? AND coalesce(archived,0)=0",new Object[]{world})){
                need(row.moveToFirst()&&row.getLong(0)==revision&&row.getLong(2)==1&&row.getLong(3)==0&&row.getLong(4)==0);
                watermark=row.getLong(1);need(!row.moveToNext());
            }
            try(var row=db.rawQuery("SELECT daily_dialogue_limit,max_catch_up_hours,freedom,quiet_start_minute,quiet_end_minute,social_channel FROM autonomy_policies WHERE world_id=?",new Object[]{world})){
                need(row.moveToFirst()&&row.getLong(0)==dailyLimit&&row.getLong(1)==6&&"standard".equals(row.getString(2))&&row.getLong(3)==0&&row.getLong(4)==0&&"private".equals(row.getString(5))&&!row.moveToNext());
            }
            var active=new java.util.HashSet<String>();int count=0;
            try(var row=db.rawQuery("SELECT id,autonomy_enabled,proactive_enabled FROM character_instances WHERE world_id=?",new Object[]{world})){
                while(row.moveToNext()){count++;need(row.getLong(2)==0);if(row.getLong(1)==1)need(active.add(row.getString(0)));}
            }
            need(count==5&&active.equals(actors));
            var schedules=new java.util.HashSet<String>();
            try(var row=db.rawQuery("SELECT s.id,s.instance_id,s.start_minute,s.end_minute,s.location,s.activity,s.resting,(SELECT count(*) FROM virtual_schedule_days d WHERE d.world_id=s.world_id AND d.schedule_id=s.id) FROM virtual_schedules s WHERE s.world_id=?",new Object[]{world})){
                while(row.moveToNext())need(schedules.add(row.getString(1))&&row.getLong(2)==0&&row.getLong(3)==1440&&"合成社交地点".equals(row.getString(4))
                    &&"合成社交活动".equals(row.getString(5))&&row.getLong(6)==0&&row.getLong(7)==7);
            }
            need(schedules.equals(actors));
            long proposed=System.currentTimeMillis()/WINDOW*WINDOW-2*WINDOW;need(proposed>=0&&proposed<watermark);
            var entry=catalog.getJSONObject("statements").getJSONObject(KanataDurableTxControl.sha256Hex(ADVANCE.getBytes(StandardCharsets.UTF_8)));
            need("business".equals(entry.getString("phase"))&&"write".equals(entry.getString("mode"))&&ADVANCE.equals(entry.getString("sql"))&&entry.getInt("arity")==4);
            guard.check();try(var stmt=db.compileStatement(ADVANCE)){
                stmt.bindLong(1,proposed);stmt.bindString(2,world);stmt.bindLong(3,revision);stmt.bindLong(4,watermark);need(stmt.executeUpdateDelete()==1);
            }
            guard.check();anchor=proposed;
        }
        long anchor(){need(anchor>=0);return anchor;}
    }
    static final class Write implements KanataP7NativeScopedWrite {
        private final String request;
        private final BooleanSupplier current;
        private Result result;
        Write(JSONObject nativeRequest,BooleanSupplier current)throws Exception{
            need(nativeRequest!=null&&current!=null&&!"outcome".equals(nativeRequest.getString("stage")));
            need(COUNTS.containsKey(nativeRequest.getString("stage")));this.request=nativeRequest.toString();this.current=current;
        }
        @Override public BooleanSupplier current(){return current;}
        @Override public void record(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
            need(result==null&&current.getAsBoolean());result=run(context,db,catalog,guard,new JSONObject(request));
        }
        Result result(){need(result!=null);return result;}
    }
}
