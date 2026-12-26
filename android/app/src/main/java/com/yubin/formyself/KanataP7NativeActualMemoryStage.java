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

/** Fixed signed native-owned actual L3 candidate memory stage candidate. The temporary
 * task signature cache is permitted only in those exact modes; independent
 * cold DB receipt verification is still required. No renderer registration. */
final class KanataP7NativeActualMemoryStage {
    private static final String MANIFEST="0635579ab91bf2a9883c9ef50a8738ee11b5595c6c61f617b54971f5184a2f73";
    private static final Map<String,Integer> COUNTS=Map.of("begin",34,"complete",50,"dispatch",27,"fail",5,"outcome",27,"pending",31,"prepare",26,"settle",5);
    private static final Set<String> TEMP_ONLY=Set.of("prepare","dispatch","outcome");
    private static void need(boolean ok){if(!ok)throw new IllegalStateException("P7_NATIVE_ACTUAL_MEMORY_STAGE_REFUSED");}
    private KanataP7NativeActualMemoryStage(){}
    record Result(long issuedWall,long issuedMonotonic,JSONObject receipt){
        @Override public String toString(){return "NativeActualMemoryStageResult[redacted]";}
    }
    private static Map<String,String> modes(Context context,JSONObject catalog,String stage)throws Exception{
        need(COUNTS.containsKey(stage));String raw;
        try(var in=context.getAssets().open("kanata-sqlite-native-memory-actual-statements.json")){raw=new String(in.readAllBytes(),StandardCharsets.UTF_8);}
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
        var result=KanataP7NativeDetachedEventBridge.run(context,db,catalog,guard,"kanata-sqlite-native-memory-actual.js","P7MemoryActual",
            "https://p7-memory-actual.invalid/",scope,selected,receipt->{
                need(stage.equals(KanataP7NativeEventReview.text(receipt,"stage",12))&&receipt.toString().length()<=500000);
                guard.check();return new JSONObject(receipt.toString());
            });
        return new Result(wall,mono,result);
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
