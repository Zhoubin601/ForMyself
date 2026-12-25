package com.yubin.formyself;

import android.content.Context;
import android.database.Cursor;
import android.os.SystemClock;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.FutureTask;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;
import net.zetetic.database.sqlcipher.SQLiteDatabase;

/** Signed disposable one-source summary fixture under the original native
 * authenticated transaction. Not a production planner, provider or Web API. */
final class KanataP7NativeSummaryRehearsal {
    private static final int MAX_CHARS=2*1024*1024;
    private static final String REFUSED="{\"ok\":false}";
    private static final String DDL="4181ac7bb07d62e677f3378b394a46f96c3379f22cb98ecdf4ea4a2be3b40645";
    private static final java.util.Set<String> IDS=java.util.Set.of(
        "0058b11ce43ad424c6a3c390cdc9bd5f0e24f33c04477f0b29cc1850e3ce13ec",
        "02bf5f2a04680af9429a8324bcf0d414747db84947134658735245b6805ffa50",
        "03ec3ae6ca5767a27851178c1c724aa1fc3a30d3904bb72da4aeb699c075a64d",
        "0d7215f6234ed70bb04c37c82c1e52c7fd94dd558a096dbb1edbb77fc24f2de9",
        "0ed71b3d4d9f2c20a4e91c47cf0db6898675bcb206693e304ed7f2e5650ea220",
        "2f215c475ebfc9edff8d3062d5f72be6bf4c3d65bf082b5e7c3900677029f679",
        "334733e883fe7ea90cf13ac6926ca71d42d7c47e7f04383a01442d0bddb8cce2",
        "4181ac7bb07d62e677f3378b394a46f96c3379f22cb98ecdf4ea4a2be3b40645",
        "4558b1559f559c5c365b3f6a93cbcc1461fee1034c6aa9227d00b97db2e1f308",
        "631a926394408b3d729daa23106ed149773e4126b278c1c30a3756c4abfb34b4",
        "6499efb7517aa0f3c41475617ab91b14589cbcac24f7af64a70ff5b19aa7c402",
        "8179fdd8eb9ce21a8c6d5fe96c878247365335b6f9dc880e020dadcad3019365",
        "88f6d69ab62de59146519cf0000a6290b6bf1436f990260b4c0eca2a4088f286",
        "8b689f4150bd095a1c1dea453d2f478027a807985c63e4253b68ec72efefbc2f",
        "98d07428524f13289a6abc7d14c959f4e95fc680777da2be9a9633121c7c2b10",
        "9d0173c6b4eed76ccae26817089c9573816308bff98e491775dd41cc39da363f",
        "a2d73f642ca45b11d3a706dde3f8a6f39a0c4257bb4ad806aae8a83edfd4eb6a",
        "ab856d050a1b937da85904308537cbe20649d4fee0b319addc25e6aa49fac7fd",
        "af54b45dd3ebcb2eabfb1883f6ce9e7b4224ad7194778a23b3f787a245e81f9d",
        "c954b0bda344a06f320b7f3f70e15bd0de93dd610908e3b80aa088935038a279",
        "cbe3781f70cf1a5a5b25f34a850d752f8241ea070434f693ac469d513a371e30",
        "cc86d0a45bb3a3500a54d68fe87791b2ca698a713ba0bfd91df34f0937213ec8",
        "cf3912f253695baa6b44463fb8b5cae64b42f8ff3db0f5bc1c34c449b660e56d",
        "dfbe1cb5c94e1b53f92d371971304b8b0699c832e145aa1813611704c9b99c49",
        "e16e06042f5429bf895d5dd1c3879203dc20fd316e36e762fa3adec9a67ad2af",
        "e1f064445dc9053e2fc34707cef33bdbe271395e52879801a3f7b49cd4344ea3",
        "eb0ad0955753ec6e8cf4b9d10a4161c5114711ad122582a8974f0c73e6402355",
        "f78b19c602ba7347d6b47ff532a967a1b9603006cc97976b702259893eca7e15",
        "faa418dd85853c03ee41d14e6da907902d933930850c4d91710a2ad473fbefd7",
        "fe2f04b44650c2bf3f92e1045696a2ef12575f8d0910bacf4117a69cb4fb6fb3",
        "fe48fa13c245726acab51573c6cff2c9fa5fbb18c85c2ce48fbcd4925d6fa055",
        "fe4c5b427a14c631f3d1315668070a979e02a361cf9ab631028ae8c2973079f6");
    private static final String PRIOR="之前有效的摘要",SUMMARY="保留原文的新摘要";
    enum Stage{SEED,RETRY,INVALID,PROVIDER_FAILED,SUCCESS}
    private record Call(String json,CompletableFuture<String> answer){}
    record Receipt(String taskId,long attempt,long leaseUntil,String state,String errorCode){}
    record Request(Stage stage,String worldId,String conversationId,String instanceId,String taskId,String priorId,
                   String sourceId,long sourceRevision,long attempt,long leaseUntil){
        Request{
            for(String id:new String[]{worldId,conversationId,instanceId,taskId,priorId,sourceId})
                if(id==null||!id.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,119}"))throw refused();
            if(stage==null||taskId.equals(priorId)||!taskId.matches("p7-summary-task-[0-9a-f-]{36}")
                    ||!priorId.matches("p7-summary-prior-[0-9a-f-]{36}")||sourceRevision<1
                    ||sourceRevision>=9007199254740991L||attempt<0||attempt>=9007199254740991L
                    ||leaseUntil<0||leaseUntil>=9007199254740991L
                    ||(stage==Stage.SEED?attempt!=0||leaseUntil!=0:attempt<1)
                    ||(stage==Stage.RETRY?leaseUntil!=0:stage!=Stage.SEED&&leaseUntil==0))throw refused();
        }
        @Override public String toString(){return "P7SummaryRequest[redacted]";}
    }
    private KanataP7NativeSummaryRehearsal(){}
    private static IllegalStateException refused(){return new IllegalStateException("P7_SUMMARY_NATIVE_REFUSED");}
    private static String ok(Object value)throws Exception{return new JSONObject().put("ok",true).put("value",value).toString();}
    private static void onMain(Runnable action)throws Exception{
        if(Looper.myLooper()==Looper.getMainLooper())throw refused();
        var task=new FutureTask<Void>(action,null);
        if(!new Handler(Looper.getMainLooper()).post(task))throw refused();
        try{task.get(30,TimeUnit.SECONDS);}catch(Exception e){task.cancel(false);throw e;}
    }
    private static String source(SQLiteDatabase db,Request r)throws Exception{
        try(var c=db.rawQuery("SELECT m.content FROM messages m JOIN conversations c ON c.world_id=m.world_id AND c.id=m.conversation_id JOIN worlds w ON w.id=c.world_id JOIN world_identities i ON i.world_id=w.id AND i.id=w.identity_id JOIN dataset_metadata d ON d.singleton=1 AND d.user_id=i.user_id JOIN conversation_participants p ON p.world_id=c.world_id AND p.conversation_id=c.id AND p.participant_id=? AND p.kind='character' WHERE m.world_id=? AND m.conversation_id=? AND m.id=? AND m.revision=? AND coalesce(m.deleted,0)=0 AND m.status='complete' AND m.role='user' AND coalesce(w.archived,0)=0 AND c.type='private' AND NOT EXISTS(SELECT 1 FROM message_life_sources l WHERE l.world_id=m.world_id AND l.message_id=m.id)",
                new Object[]{r.instanceId(),r.worldId(),r.conversationId(),r.sourceId(),r.sourceRevision()})){
            if(!c.moveToFirst())throw refused();String text=c.getString(0);
            if(text==null||text.length()>16000||c.moveToNext())throw refused();return text;
        }
    }
    private static void prior(SQLiteDatabase db,Request r)throws Exception{
        try(var c=db.rawQuery("SELECT m.content,m.revision,m.status,m.layer,m.visibility,m.owner_id,m.conversation_id,s.message_id,s.message_revision FROM memories m JOIN memory_sources s ON s.world_id=m.world_id AND s.memory_id=m.id WHERE m.world_id=? AND m.id=?",
                new Object[]{r.worldId(),r.priorId()})){
            if(!c.moveToFirst()||!PRIOR.equals(c.getString(0))||c.getLong(1)!=1||!"active".equals(c.getString(2))||!"L2".equals(c.getString(3))||!"private".equals(c.getString(4))||!r.instanceId().equals(c.getString(5))||!r.conversationId().equals(c.getString(6))||!r.sourceId().equals(c.getString(7))||c.getLong(8)!=r.sourceRevision()||c.moveToNext())throw refused();
        }
    }
    private static void task(SQLiteDatabase db,Request r,String state,long attempt,long lease,String error)throws Exception{
        try(var c=db.rawQuery("SELECT t.kind,t.state,t.attempt,t.lease_until,t.error_code,t.conversation_id,t.instance_id,t.source_revision,t.idempotency_key,s.message_id,s.message_revision FROM background_tasks t JOIN task_sources s ON s.world_id=t.world_id AND s.task_id=t.id WHERE t.world_id=? AND t.id=?",
                new Object[]{r.worldId(),r.taskId()})){
            if(!c.moveToFirst()||!"summary".equals(c.getString(0))||!state.equals(c.getString(1))||attempt!=c.getLong(2)||lease!=c.getLong(3)
                    ||!java.util.Objects.equals(error,c.getString(4))||!r.conversationId().equals(c.getString(5))||!r.instanceId().equals(c.getString(6))
                    ||r.sourceRevision()!=c.getLong(7)||!("p7-summary:"+r.taskId()).equals(c.getString(8))||!r.sourceId().equals(c.getString(9))||r.sourceRevision()!=c.getLong(10)||c.moveToNext())throw refused();
        }
    }
    static Receipt commitPinned(Context host,Context assets,SQLiteDatabase db,JSONObject catalog,
            KanataP7NativeTurnWrite.Guard guard,Request input)throws Exception{
        if(!BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL||input==null||db.isReadOnly()||!db.inTransaction())throw refused();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(host,assets);
        guard.check();String original=source(db,input);long now=System.currentTimeMillis();
        boolean prepare=input.stage()==Stage.SEED||input.stage()==Stage.RETRY;
        if(input.stage()==Stage.RETRY){
            prior(db,input);
            // Both allowed fixture failure codes must come from the persisted task, not caller.
            String failure;
            try(var row=db.rawQuery("SELECT error_code FROM background_tasks WHERE world_id=? AND id=?",new Object[]{input.worldId(),input.taskId()})){
                if(!row.moveToFirst())throw refused();failure=row.getString(0);if(row.moveToNext())throw refused();
            }
            if(!"INVALID_MEMORY_RESPONSE".equals(failure)&&!"MEMORY_GENERATION_FAILED".equals(failure))throw refused();
            task(db,input,"failed",input.attempt(),0,failure);
        }else if(!prepare){
            if(input.leaseUntil()<=now)throw refused();
            prior(db,input);task(db,input,"running",input.attempt(),input.leaseUntil(),null);
        }
        String script;
        try(var in=host.getAssets().open("kanata-sqlite-native-summary.js")){
            script=new String(in.readAllBytes(),StandardCharsets.UTF_8);
        }
        try(var in=host.getAssets().open("kanata-sqlite-native-summary-statements.json")){
            var allow=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
            var actual=new java.util.HashSet<String>();
            var keys=allow.keys();while(keys.hasNext())actual.add(keys.next());
            if(!actual.equals(IDS))throw refused();
            for(String id:IDS){
                var entry=catalog.getJSONObject("statements").getJSONObject(id);
                String mode=allow.getString(id);
                if(!"business".equals(entry.getString("phase"))||!mode.equals(entry.getString("mode"))
                        ||(!"query".equals(mode)&&!"write".equals(mode)&&!("ddl".equals(mode)&&DDL.equals(id))))throw refused();
            }
        }
        if(script.length()>MAX_CHARS)throw refused();
        var pin=new JSONObject().put("worldId",input.worldId()).put("conversationId",input.conversationId())
                .put("instanceId",input.instanceId()).put("taskId",input.taskId());
        var scope=new JSONObject().put("mode",prepare?"summary-fixture-prepare":"summary-fixture-settle")
                .put("operationKey",java.util.UUID.randomUUID().toString()).put("now",now);
        if(prepare){scope.put("binding",pin.put("priorId",input.priorId()).put("sourceId",input.sourceId())
                    .put("sourceRevision",input.sourceRevision())).put("seed",input.stage()==Stage.SEED);}
        else{scope.put("pin",pin.put("attempt",input.attempt()).put("leaseUntil",input.leaseUntil()));
            scope.put("response",input.stage()==Stage.INVALID?"{bad":input.stage()==Stage.PROVIDER_FAILED?JSONObject.NULL:
                    new JSONObject().put("summary",SUMMARY).toString());}
        var bridge=new Bridge();
        var view=new AtomicReference<WebView>();
        long deadline=SystemClock.elapsedRealtime()+180000L;
        try{
            onMain(()->{
                WebView web=new WebView(host);
                view.set(web);
                var settings=web.getSettings();
                settings.setJavaScriptEnabled(true);settings.setBlockNetworkLoads(true);
                settings.setAllowFileAccess(false);settings.setAllowContentAccess(false);
                settings.setJavaScriptCanOpenWindowsAutomatically(false);
                web.setWebViewClient(new WebViewClient(){
                    @Override public boolean shouldOverrideUrlLoading(WebView ignored,WebResourceRequest request){return true;}
                    @Override public boolean shouldOverrideUrlLoading(WebView ignored,String url){return true;}
                });
                web.addJavascriptInterface(bridge,"P7SummaryFixture");
                web.loadDataWithBaseURL("https://p7-summary.invalid/",
                    "<!doctype html><meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; script-src 'unsafe-inline'\"><script>"
                         +script.replace("</script","<\\/script")+"</script>","text/html","UTF-8",null);
            });
            boolean issued=false;int calls=0,writes=0;
            while(SystemClock.elapsedRealtime()<deadline){
                guard.check();
                Call call=bridge.queue.poll(200,TimeUnit.MILLISECONDS);
                if(call==null)continue;
                try{
                    if(++calls>10000)throw refused();
                    var req=new JSONObject(call.json());String op=req.getString("op");
                    if("scope".equals(op)&&!issued&&req.length()==1){
                        issued=true;call.answer().complete(ok(scope));continue;
                    }
                    if(!issued)throw refused();
                    if("current".equals(op)&&req.length()==1){
                        guard.check();call.answer().complete(ok(JSONObject.NULL));
                    }else if(("query".equals(op)||"execute".equals(op))&&req.length()==3){
                        String id=req.getString("id");if(!IDS.contains(id))throw refused();
                        guard.check();Object value;
                        if("query".equals(op))value=query(db,catalog,id,req.getJSONArray("args"));
                        else {writes++;value=new JSONObject().put("affectedRows",execute(db,catalog,id,req.getJSONArray("args")));}
                        guard.check();call.answer().complete(ok(value));
                    }else if("finish".equals(op)&&req.length()==2&&writes>0){
                        var receipt=verifyReceipt(db,input,req.getJSONObject("receipt"),now,original);
                        guard.check();call.answer().complete(ok(JSONObject.NULL));return receipt;
                    }else throw refused();
                }catch(Exception e){call.answer().complete(REFUSED);throw refused();}
            }
            throw new IllegalStateException("P7_SUMMARY_NATIVE_TIMEOUT");
        }finally{
            bridge.open.set(false);
            for(Call pending;(pending=bridge.queue.poll())!=null;)pending.answer().complete(REFUSED);
            onMain(()->{WebView web=view.getAndSet(null);if(web!=null){
                web.removeJavascriptInterface("P7SummaryFixture");web.stopLoading();web.destroy();
            }});
        }
    }
    private static Receipt verifyReceipt(SQLiteDatabase db,Request input,JSONObject receipt,long now,String original)throws Exception{
        boolean prepare=input.stage()==Stage.SEED||input.stage()==Stage.RETRY;
        long attempt=prepare?input.attempt()+1:input.attempt(),lease=prepare?now+120000:0;
        String state=prepare?"running":input.stage()==Stage.SUCCESS?"succeeded":"failed";
        String error=input.stage()==Stage.INVALID?"INVALID_MEMORY_RESPONSE":input.stage()==Stage.PROVIDER_FAILED?"MEMORY_GENERATION_FAILED":null;
        if(receipt.length()!=4||!input.taskId().equals(receipt.getString("taskId"))||receipt.getLong("attempt")!=attempt
                ||!state.equals(receipt.getString("state"))||(prepare?receipt.getLong("leaseUntil")!=lease:
                    error==null?!receipt.isNull("errorCode"):!error.equals(receipt.getString("errorCode"))))throw refused();
        if(!original.equals(source(db,input)))throw refused();
        prior(db,input);task(db,input,state,attempt,lease,error);
        try(var c=db.rawQuery("SELECT m.id,m.content,m.status,m.layer,m.owner_id,m.conversation_id,s.message_id,s.message_revision FROM task_result_memories t JOIN memories m ON m.world_id=t.world_id AND m.id=t.memory_id JOIN memory_sources s ON s.world_id=m.world_id AND s.memory_id=m.id WHERE t.world_id=? AND t.task_id=?",
                new Object[]{input.worldId(),input.taskId()})){
            if(input.stage()==Stage.SUCCESS){
                if(!c.moveToFirst()||input.priorId().equals(c.getString(0))||!SUMMARY.equals(c.getString(1))
                        ||!"active".equals(c.getString(2))||!"L2".equals(c.getString(3))||!input.instanceId().equals(c.getString(4))
                        ||!input.conversationId().equals(c.getString(5))||!input.sourceId().equals(c.getString(6))
                        ||input.sourceRevision()!=c.getLong(7)||c.moveToNext())throw refused();
            }else if(c.moveToFirst())throw refused();
        }
        return new Receipt(input.taskId(),attempt,lease,state,error);
    }
    private static JSONArray query(SQLiteDatabase db,JSONObject catalog,String id,JSONArray parameters) throws Exception {
        if((!db.isReadOnly() && !db.inTransaction()) || !id.matches("[0-9a-f]{64}") || parameters.length()>128)throw refused();
        JSONObject entry=catalog.getJSONObject("statements").getJSONObject(id);
        if(!"business".equals(entry.getString("phase")) || !"query".equals(entry.getString("mode"))
                || entry.getInt("arity")!=parameters.length())throw refused();
        Object[] args=new Object[parameters.length()];
        for(int i=0;i<args.length;i++){
            Object value=parameters.get(i);
            if(value==JSONObject.NULL)args[i]=null;
            else if(value instanceof String text && text.length()<=350000)args[i]=text;
            else if(value instanceof Number number && Double.isFinite(number.doubleValue())
                    && Math.abs(number.doubleValue())<=9_007_199_254_740_991d)args[i]=number;
            else throw refused();
        }
        JSONArray rows=new JSONArray();
        long units=0;
        try(Cursor cursor=db.rawQuery(entry.getString("sql"),args)){
            if(cursor.getColumnCount()>64)throw refused();
            while(cursor.moveToNext()){
                if(rows.length()>=128)throw refused();
                JSONObject row=new JSONObject();
                for(int i=0;i<cursor.getColumnCount();i++){
                    Object value=switch(cursor.getType(i)){
                        case Cursor.FIELD_TYPE_NULL->JSONObject.NULL;
                        case Cursor.FIELD_TYPE_INTEGER->cursor.getLong(i);
                        case Cursor.FIELD_TYPE_FLOAT->cursor.getDouble(i);
                        case Cursor.FIELD_TYPE_STRING->cursor.getString(i);
                        default->throw refused();
                    };
                    if(value instanceof String text){
                        if(text.length()>350000)throw refused();
                        units+=text.length();
                    }
                    if(units>MAX_CHARS)throw refused();
                    row.put(cursor.getColumnName(i),value);
                }
                rows.put(row);
            }
        }
        return rows;
    }

    private static int execute(SQLiteDatabase db,JSONObject catalog,String id,JSONArray args)throws Exception{
        if(db.isReadOnly()||!db.inTransaction()||!IDS.contains(id)||args.length()>128)throw refused();
        var entry=catalog.getJSONObject("statements").getJSONObject(id);
        if(!"business".equals(entry.getString("phase"))||entry.getInt("arity")!=args.length())throw refused();
        String mode=entry.getString("mode"),sql=entry.getString("sql");
        if("ddl".equals(mode)&&DDL.equals(id)&&args.length()==0){db.execSQL(sql);return 0;}
        if(!"write".equals(mode))throw refused();
        try(var statement=db.compileStatement(sql)){
            for(int i=0;i<args.length();i++){
                Object value=args.get(i);
                if(value==JSONObject.NULL)statement.bindNull(i+1);
                else if(value instanceof String text&&text.length()<=350000)statement.bindString(i+1,text);
                else if(value instanceof Number number&&Double.isFinite(number.doubleValue())
                        &&Math.abs(number.doubleValue())<=9_007_199_254_740_991d){
                    if(number.doubleValue()==number.longValue())statement.bindLong(i+1,number.longValue());
                    else statement.bindDouble(i+1,number.doubleValue());
                }else throw refused();
            }
            return statement.executeUpdateDelete();
        }
    }

    public static final class Bridge{
        private final AtomicBoolean open=new AtomicBoolean(true);
        private final ArrayBlockingQueue<Call> queue=new ArrayBlockingQueue<>(1);
        @JavascriptInterface public String invoke(String json){
            if(!open.get() || json==null || json.length()>MAX_CHARS)return REFUSED;
            var call=new Call(json,new CompletableFuture<>());
            if(!queue.offer(call))return REFUSED;
            try{return call.answer().get(60,TimeUnit.SECONDS);}
            catch(Exception refused){return REFUSED;}
        }
    }
}
