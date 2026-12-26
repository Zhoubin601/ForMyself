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

/** Fixed signed native-owned actual proactive contact stage candidate. The temporary
 * task signature cache is permitted only in those exact modes; independent
 * cold DB receipt verification is still required. No renderer registration. */
final class KanataP7NativeActualContactStage {
    private static final String MANIFEST="252b72b4f5ea1af262216cb78eb3d04a48c5a06b4dac5b2db39d480c95579211";
    private static final Map<String,Integer> COUNTS=Map.ofEntries(Map.entry("plan",10),Map.entry("begin",34),Map.entry("prepare",30),Map.entry("pending",34),Map.entry("dispatch",31),Map.entry("settle",9),Map.entry("complete",38),Map.entry("fail",8),Map.entry("outcome",7),Map.entry("notifyClaim",10),Map.entry("notifySettle",9));
    private static final Set<String> TEMP_ONLY=Set.of("prepare","dispatch","outcome");
    private static void need(boolean ok){if(!ok)throw new IllegalStateException("P7_NATIVE_ACTUAL_CONTACT_STAGE_REFUSED");}
    private KanataP7NativeActualContactStage(){}
    record Result(long issuedWall,long issuedMonotonic,JSONObject receipt){
        @Override public String toString(){return "NativeActualContactStageResult[redacted]";}
    }
    private static Map<String,String> modes(Context context,JSONObject catalog,String stage)throws Exception{
        need(COUNTS.containsKey(stage));String raw;
        try(var in=context.getAssets().open("kanata-sqlite-native-contact-actual-statements.json")){raw=new String(in.readAllBytes(),StandardCharsets.UTF_8);}
        need(raw.length()<=100000&&MANIFEST.equals(KanataDurableTxControl.sha256Hex(raw.getBytes(StandardCharsets.UTF_8))));
        var stages=new JSONObject(raw);need(stages.length()==COUNTS.size());for(String name:COUNTS.keySet())need(stages.has(name));
        var selected=stages.getJSONObject(stage);need(selected.length()==COUNTS.get(stage));Map<String,String> map=new HashMap<>();
        var keys=selected.keys();while(keys.hasNext()){
            String hash=keys.next(),mode=selected.getString(hash);var entry=catalog.getJSONObject("statements").getJSONObject(hash);String sql=entry.getString("sql");
            need(hash.matches("[0-9a-f]{64}")&&Set.of("query","write","ddl").contains(mode)&&"business".equals(entry.getString("phase"))
                &&mode.equals(entry.getString("mode"))&&hash.equals(KanataDurableTxControl.sha256Hex(sql.getBytes(StandardCharsets.UTF_8))));
            if(TEMP_ONLY.contains(stage)&&!"query".equals(mode))need(
                "ddl".equals(mode)&&sql.startsWith("CREATE TEMP TABLE IF NOT EXISTS kanata_task_read_signature (")
                ||"write".equals(mode)&&(sql.equals("DELETE FROM temp.kanata_task_read_signature")||sql.startsWith("INSERT INTO temp.kanata_task_read_signature(")));
            map.put(hash,mode);
        }
        return Map.copyOf(map);
    }
    private static Result run(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,JSONObject request)throws Exception{
        String stage=KanataP7NativeEventReview.text(request,"stage",12);
        need(COUNTS.containsKey(stage)&&request.toString().length()<=500000&&!db.isReadOnly()&&db.inTransaction());
        var selected=modes(context,catalog,stage);guard.check();
        long wall=System.currentTimeMillis(),mono=SystemClock.elapsedRealtime();
        var scope=new JSONObject().put("key",java.util.UUID.randomUUID().toString()).put("now",wall).put("request",request);
        var result=KanataP7NativeDetachedEventBridge.run(context,db,catalog,guard,"kanata-sqlite-native-contact-actual.js","P7ContactActual",
            "https://p7-contact-actual.invalid/",scope,selected,receipt->{
                need(stage.equals(KanataP7NativeEventReview.text(receipt,"stage",12))&&receipt.toString().length()<=500000);
                guard.check();return new JSONObject(receipt.toString());
            });
        return new Result(wall,mono,result);
    }
    /** Signed disposable setup creates a historical synthetic world via the
     * existing actual directory repository. Trusted due planning is never accelerated. */
    static final class HistoricalWorldSeed implements KanataP7NativeScopedWrite {
        private String world;
        @Override public BooleanSupplier current(){return ()->true;}
        @Override public void record(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
            need(world==null&&BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL&&context!=null&&"com.yubin.formyself".equals(context.getPackageName()));
            long historical=System.currentTimeMillis()-7*3600000L;need(historical>=0);
            guard.check();
            var entry=KanataP7NativeDirectoryEdit.createWorld(KanataP7NativeDirectorySqlTransaction.bind(db,catalog),guard::check,
                java.util.UUID.randomUUID().toString(),java.util.UUID.randomUUID().toString(),"P7 合成历史主动联系世界","UTC",historical);
            guard.check();world=entry.id();
        }
        String world(){need(world!=null);return world;}
    }
    static final class Write implements KanataP7NativeScopedWrite {
        private final String request;private final BooleanSupplier current;private Result result;
        Write(JSONObject nativeRequest,BooleanSupplier current)throws Exception{
            need(nativeRequest!=null&&current!=null&&COUNTS.containsKey(nativeRequest.getString("stage")));
            this.request=nativeRequest.toString();this.current=current;
        }
        @Override public BooleanSupplier current(){return current;}
        @Override public void record(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
            need(result==null&&current.getAsBoolean());result=run(context,db,catalog,guard,new JSONObject(request));
        }
        Result result(){need(result!=null);return result;}
    }
}
