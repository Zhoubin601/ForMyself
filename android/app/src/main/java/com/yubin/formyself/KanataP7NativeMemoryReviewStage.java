package com.yubin.formyself;

import android.content.Context;
import android.os.SystemClock;
import org.json.JSONObject;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.HashMap;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Fixed signed L3 memory review. Preview/list/next/outcome require
 * independent read-only DB access; only explicit confirm can write. */
final class KanataP7NativeMemoryReviewStage {
    private static final String MANIFEST="196cdf5cef5e187361debc218af66e4b2eb5fa1b7e736312ef283b0309c4e30b";
    private static final Map<String,Integer> COUNTS=Map.of("list",14,"preview",15,"next",14,"confirm",24,"outcome",12,"inspect",6);
    private static void need(boolean ok){if(!ok)throw new IllegalStateException("P7_NATIVE_MEMORY_REVIEW_REFUSED");}
    private KanataP7NativeMemoryReviewStage(){}
    record Result(long issuedMonotonic,JSONObject receipt){}
    private static Map<String,String> modes(Context context,JSONObject catalog,String stage)throws Exception{
        need(COUNTS.containsKey(stage));String raw;
        try(var input=context.getAssets().open("kanata-sqlite-native-memory-review-statements.json")){raw=new String(input.readAllBytes(),StandardCharsets.UTF_8);}
        need(raw.length()<=50000&&MANIFEST.equals(KanataDurableTxControl.sha256Hex(raw.getBytes(StandardCharsets.UTF_8))));
        var all=new JSONObject(raw);need(all.length()==COUNTS.size());for(String key:COUNTS.keySet())need(all.has(key));
        var selected=all.getJSONObject(stage);need(selected.length()==COUNTS.get(stage));Map<String,String> result=new HashMap<>();
        var keys=selected.keys();while(keys.hasNext()){
            String hash=keys.next(),mode=selected.getString(hash);var item=catalog.getJSONObject("statements").getJSONObject(hash);String sql=item.getString("sql");
            need(hash.matches("[0-9a-f]{64}")&&"business".equals(item.getString("phase"))&&item.getString("mode").equals(mode)
                &&Set.of("query","write").contains(mode)&&hash.equals(KanataDurableTxControl.sha256Hex(sql.getBytes(StandardCharsets.UTF_8)))
                &&("confirm".equals(stage)||"query".equals(mode)));
            result.put(hash,mode);
        }
        return Map.copyOf(result);
    }
    private static Result run(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,JSONObject request)throws Exception{
        String stage=KanataP7NativeEventReview.text(request,"stage",12);
        need(COUNTS.containsKey(stage)&&request.toString().length()<=100000);
        if("confirm".equals(stage))need(!db.isReadOnly()&&db.inTransaction());else need(db.isReadOnly());
        var selected=modes(context,catalog,stage);guard.check();long mono=SystemClock.elapsedRealtime();
        var scope=new JSONObject().put("key",java.util.UUID.randomUUID().toString()).put("now",System.currentTimeMillis()).put("request",request);
        var result=KanataP7NativeDetachedEventBridge.run(context,db,catalog,guard,"kanata-sqlite-native-memory-review.js","P7MemoryReview",
            "https://p7-memory-review.invalid/",scope,selected,receipt->{
                need(stage.equals(KanataP7NativeEventReview.text(receipt,"stage",12))&&receipt.toString().length()<=160000);
                guard.check();return new JSONObject(receipt.toString());
            });
        return new Result(mono,result);
    }
    static Result read(Context context,Context assets,KanataDurableTxControl.NativeReplySession worker,JSONObject request,BooleanSupplier current)throws Exception{
        need(BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL&&current.getAsBoolean()&&!"confirm".equals(request.getString("stage")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        var result=(Result)worker.backup((db,guard)->{
            try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                var catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
                return run(context,db,catalog,guard,request);
            }
        });
        need(result!=null&&current.getAsBoolean());return result;
    }
    static final class Write implements KanataP7NativeScopedWrite{
        private final String request;private final BooleanSupplier current;private Result result;
        Write(JSONObject request,BooleanSupplier current)throws Exception{
            need(request!=null&&current!=null&&"confirm".equals(request.getString("stage")));this.request=request.toString();this.current=current;
        }
        @Override public BooleanSupplier current(){return current;}
        @Override public void record(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
            need(result==null&&current.getAsBoolean());result=run(context,db,catalog,guard,new JSONObject(request));
        }
        Result result(){need(result!=null);return result;}
    }
}
