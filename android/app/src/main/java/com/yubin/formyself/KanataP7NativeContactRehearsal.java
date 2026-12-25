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

/** Signed synthetic proactive lifecycle. Generation, claim and settlement
 * use different native transactions. No platform effect is performed inside
 * the worker; caller must independently observe actual commit before dispatch.
 * No production renderer, scheduler, provider or M2 bridge registration. */
final class KanataP7NativeContactRehearsal {
    private static final int MAX_CHARS=2*1024*1024;
    private static final String REFUSED="{\"ok\":false}";
    private static final String GREETING="P7 原生主动联系合成问候";
    private static final java.util.Set<String> IDS=java.util.Set.of(
        "02fb8e7a40bf205aabac163964afcdb783e3f8af0d6d32e44edd45ca9d921a19",
        "0d7215f6234ed70bb04c37c82c1e52c7fd94dd558a096dbb1edbb77fc24f2de9",
        "100b2d2b98b9bff7531b7865f532ffb53de7de7489d4da165143c916fe6f65fa",
        "18585095f60c66c82eae136518dd9438c665208a57066ece147ddef9c3938418",
        "26612b63e653cf5711a1de6e1e8eafd352266f8a3c81864dfcbe463f25c361b3",
        "29411444c7cc46d60bc4e4590e8cc18b4698b66755c44ba4cbf3c866a665b6e0",
        "2a6e11244b27a5e9db9acc67829cc9c209aef6e196a480dd82d9aadbce28d6d8",
        "2b3cf95d50a879517a25e9f8f20aefaf42c5ee3463925388b344f7ff5497aa47",
        "2f215c475ebfc9edff8d3062d5f72be6bf4c3d65bf082b5e7c3900677029f679",
        "34e04ff753c896f1b7469874d2a607a03d32783da29e2773631cdf3a4c482870",
        "4558b1559f559c5c365b3f6a93cbcc1461fee1034c6aa9227d00b97db2e1f308",
        "468973a5f05629117d44a591cc11c6fc3ab2ffc99650fe2cff693f8c31686aea",
        "5972fcc2075c0ad6f1b3cb7f047ce96d44b44a9ced84eb1047866e06552758a1",
        "5cf51f5f4425ae68dfeafaa0a25aa64fd86b72337e6a9d1a4d0532f7fe12ab9b",
        "631a926394408b3d729daa23106ed149773e4126b278c1c30a3756c4abfb34b4",
        "6afeee80b93675f32a4c0bda1fdee226f59c1e92351f5afce579e652a5ee8171",
        "71006c00b9ec553d3f11c3debce5ccf43842cbf66707ee8a07711402f7dbb877",
        "7bf8b7873c5007cf713d0c6e69fd748e26b8366c34fc86ea084b40b873eed9bb",
        "86458950448b69e9e6020cc3e1978c869c60eb59bb528b0eac475f650925aecc",
        "87af39d236477384724856adae6b1df49b4d3fa3291e127bb70fee28d9467ee9",
        "a37e487937213c76e5b473eec289c31153c9e9fbe9cbafe47d0b41daed2b44e5",
        "a455b9ff989bf34ae9a5b3c4be72cda991d589aedb9dec439fa0d91e357f5ad3",
        "a90f8bb70cd7c05d2e835442cc0aaa3354cb0a28a9e3480270583c3189173f77",
        "ab856d050a1b937da85904308537cbe20649d4fee0b319addc25e6aa49fac7fd",
        "b046aa3325d1e1890af58f34ff0663f2f6cfaf1f8d36a80a20750fb180cb5280",
        "b4ab4a04113eef722bcc1402efaff918180caa868e1c8bac1d78b3a7a823329b",
        "b9369db1dc19967fba3c29277318c86f22b2d90e09a3f536d02cd5846bd0d6b6",
        "bc80f9a1b8d7e4b92b2097a9130cfd157721b1bd11c6daf78d9e395e7f805e2b",
        "c3eafca69c66e3820784fe489b5cbd1f825441920732c0856b9b9d107878d7b2",
        "cbe3781f70cf1a5a5b25f34a850d752f8241ea070434f693ac469d513a371e30",
        "d4060ee7fdf8d47f409b8b91a0c71ea6049704bad07719dc9a51a7d4901c09c8",
        "e1f064445dc9053e2fc34707cef33bdbe271395e52879801a3f7b49cd4344ea3",
        "e5b609f30c4c1b61a92d16c6a1b08c2895ef4d68f2a8870d5ea345518b0624a1",
        "e64c7b72ab3710f480218c9426b3cd19d0e304710cc0bf9bfc117fe3abc86f8b",
        "eb8080f58f689765bbee552f7faad052b43b9429edbc21b041301f3297db48ae");
    enum Stage{GENERATE,CLAIM,SETTLE,READ}
    private record Call(String json,CompletableFuture<String> answer){}
    record Request(Stage stage,String worldId,String conversationId,long now,boolean notifications,
            String taskId,String messageId,String outcome){
        Request{
            for(String id:new String[]{worldId,conversationId})
                if(id==null||!id.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,119}"))throw refused();
            if(stage==null||now<0||now>9007199254740991L-7200000L
                    ||!java.util.Set.of("none","dispatching","sent","denied","failed").contains(outcome))throw refused();
            if(stage==Stage.GENERATE){
                if(taskId!=null||messageId!=null||!"none".equals(outcome))throw refused();
            }else{
                for(String id:new String[]{taskId,messageId})if(!fixtureId(id))throw refused();
                if(stage==Stage.CLAIM&&(!notifications||!"dispatching".equals(outcome)))throw refused();
                if(stage==Stage.SETTLE&&(!notifications||!java.util.Set.of("sent","denied","failed").contains(outcome)))throw refused();
            }
        }
        String phase(){return stage.name().toLowerCase(java.util.Locale.ROOT);}
        @Override public String toString(){return "P7ContactRequest[redacted]";}
    }
    record Receipt(String task,String message,int notificationId,String outcome,long generatedAt,String otherDigest){}
    private KanataP7NativeContactRehearsal(){}
    private static IllegalStateException refused(){return new IllegalStateException("P7_CONTACT_NATIVE_REFUSED");}
    private static boolean fixtureId(String id){return id!=null&&id.matches("contact-[0-9a-f-]{36}-[1-9][0-9]{0,5}");}
    private static String ok(Object value)throws Exception{return new JSONObject().put("ok",true).put("value",value).toString();}
    private static void onMain(Runnable action)throws Exception{
        if(Looper.myLooper()==Looper.getMainLooper())throw refused();
        var task=new FutureTask<Void>(action,null);
        if(!new Handler(Looper.getMainLooper()).post(task))throw refused();
        try{task.get(30,TimeUnit.SECONDS);}catch(Exception e){task.cancel(false);throw e;}
    }
    static String actor(SQLiteDatabase db,String world,String conversation)throws Exception{
        try(var c=db.rawQuery("SELECT p.participant_id FROM conversations c JOIN worlds w ON w.id=c.world_id JOIN world_identities i ON i.world_id=w.id AND i.id=w.identity_id JOIN dataset_metadata d ON d.singleton=1 AND d.user_id=i.user_id JOIN conversation_participants p ON p.world_id=c.world_id AND p.conversation_id=c.id JOIN character_instances a ON a.world_id=p.world_id AND a.id=p.participant_id WHERE c.world_id=? AND c.id=? AND c.type='private' AND coalesce(w.archived,0)=0 AND p.kind='character' AND (SELECT count(*) FROM conversation_participants q WHERE q.world_id=c.world_id AND q.conversation_id=c.id)=2 AND EXISTS (SELECT 1 FROM conversation_participants q WHERE q.world_id=c.world_id AND q.conversation_id=c.id AND q.kind='user' AND q.participant_id=w.identity_id)",
                new Object[]{world,conversation})){
            if(!c.moveToFirst())throw refused();String id=c.getString(0);
            if(id==null||!id.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,119}")||c.moveToNext())throw refused();return id;
        }
    }
    static long nextTime(SQLiteDatabase db,String world,String conversation)throws Exception{
        actor(db,world,conversation);
        try(var c=db.rawQuery("SELECT max(w.created_at,w.last_simulated_at,coalesce((SELECT max(m.created_at) FROM messages m WHERE m.world_id=w.id),0)) FROM worlds w WHERE w.id=?",new Object[]{world})){
            if(!c.moveToFirst()||c.isNull(0))throw refused();long latest=c.getLong(0);
            if(latest<0||latest>9007199254740991L-86400000L-7200000L||c.moveToNext())throw refused();
            return latest+86400000L;
        }
    }
    // Unrelated world, existing messages/tasks, all usage and schedules must
    // remain byte-exact in each signed transaction. Synthetic bounded rows.
    static String protectedDigest(SQLiteDatabase db,String world,String exclusion)throws Exception{
        var md=java.security.MessageDigest.getInstance("SHA-256");long bytes=0;int rows=0;
        for(String sql:new String[]{
                "SELECT * FROM worlds WHERE id<>? ORDER BY id",
                "SELECT * FROM world_identities WHERE world_id<>? ORDER BY world_id,id",
                "SELECT * FROM character_instances WHERE world_id<>? ORDER BY world_id,id",
                "SELECT * FROM conversations WHERE world_id<>? ORDER BY world_id,id",
                "SELECT * FROM memories WHERE world_id<>? ORDER BY world_id,id",
                "SELECT * FROM relationships WHERE world_id<>? ORDER BY world_id,id",
                "SELECT * FROM world_events WHERE world_id<>? ORDER BY world_id,id",
                "SELECT * FROM world_effects WHERE world_id<>? ORDER BY world_id,id",
                "SELECT * FROM autonomy_policies WHERE world_id<>? ORDER BY world_id",
                "SELECT * FROM virtual_schedules WHERE ? IS NOT NULL ORDER BY world_id,id",
                "SELECT * FROM virtual_schedule_days WHERE ? IS NOT NULL ORDER BY world_id,schedule_id,day",
                "SELECT * FROM usage_events WHERE ? IS NOT NULL ORDER BY world_id,id",
                "SELECT * FROM messages WHERE world_id<>? OR turn_id<>? ORDER BY world_id,id",
                "SELECT * FROM background_tasks WHERE world_id<>? OR id<>? ORDER BY world_id,id"}){
            md.update(sql.getBytes(StandardCharsets.UTF_8));
            try(var c=db.rawQuery(sql,sql.contains("OR ")?new Object[]{world,exclusion}:new Object[]{world})){
                while(c.moveToNext()){
                    if(++rows>10000)throw refused();var values=new JSONArray();
                    for(int i=0;i<c.getColumnCount();i++)values.put(c.isNull(i)?JSONObject.NULL:c.getString(i));
                    byte[] body=values.toString().getBytes(StandardCharsets.UTF_8);
                    bytes+=body.length;if(bytes>8L*MAX_CHARS)throw refused();
                    md.update(java.nio.ByteBuffer.allocate(4).putInt(body.length).array());md.update(body);
                }
            }
        }
        var out=new StringBuilder();
        for(byte v:md.digest())out.append(Character.forDigit((v>>>4)&15,16)).append(Character.forDigit(v&15,16));
        return out.toString();
    }
    static Receipt verify(SQLiteDatabase db,Request input,String task,String message,String expected)throws Exception{
        if(!fixtureId(task)||!fixtureId(message))throw refused();
        String actor=actor(db,input.worldId(),input.conversationId());
        int id;long at;
        try(var row=db.rawQuery("SELECT t.notification_id,json_extract(t.metadata_json,'$.contact.notificationId'),json_extract(t.metadata_json,'$.contact.notificationState'),t.state,t.kind,t.attempt,t.lease_until,t.not_before,m.id,m.role,m.sender_type,m.sender_id,m.content,m.created_at,m.revision,m.status,m.batch_id,coalesce(m.deleted,0),m.reply_to_message_id,t.instance_id FROM background_tasks t JOIN messages m ON m.world_id=t.world_id AND m.conversation_id=t.conversation_id AND m.turn_id=t.id WHERE t.world_id=? AND t.conversation_id=? AND t.id=?",
                new Object[]{input.worldId(),input.conversationId(),task})){
            if(!row.moveToFirst())throw refused();id=row.getInt(0);at=row.getLong(13);
            if(id<910000000||id>=911000000||row.getInt(1)!=id||!expected.equals(row.getString(2))
                    ||!"succeeded".equals(row.getString(3))||!"proactive".equals(row.getString(4))||row.getInt(5)!=1||row.getLong(6)!=0
                    ||at!=row.getLong(7)+1||!message.equals(row.getString(8))||!"assistant".equals(row.getString(9))
                    ||!"character".equals(row.getString(10))||!actor.equals(row.getString(11))||!GREETING.equals(row.getString(12))
                    ||row.getInt(14)!=1||!"complete".equals(row.getString(15))||!task.equals(row.getString(16))||row.getInt(17)!=0
                    ||!row.isNull(18)||!actor.equals(row.getString(19))||row.moveToNext())throw refused();
        }
        if(at!=(input.stage()==Stage.GENERATE?input.now()+120001L:input.now()))throw refused();
        try(var row=db.rawQuery("SELECT autonomy_enabled,proactive_enabled,notifications_enabled FROM worlds WHERE id=?",new Object[]{input.worldId()})){
            if(!row.moveToFirst()||row.getInt(0)!=0||row.getInt(1)!=1
                    ||(row.getInt(2)==1)!=input.notifications()||row.moveToNext())throw refused();
        }
        try(var row=db.rawQuery("SELECT count(*) FROM messages WHERE world_id=? AND turn_id=?",new Object[]{input.worldId(),task})){
            if(!row.moveToFirst()||row.getLong(0)!=1||row.moveToNext())throw refused();
        }
        try(var row=db.rawQuery("SELECT count(*) FROM usage_events WHERE world_id=? AND turn_id=?",new Object[]{input.worldId(),task})){
            if(!row.moveToFirst()||row.getLong(0)!=0||row.moveToNext())throw refused();
        }
        return new Receipt(task,message,id,expected,at,protectedDigest(db,input.worldId(),task));
    }
    static Receipt commitPinned(Context host,Context assets,SQLiteDatabase db,JSONObject catalog,
            KanataP7NativeTurnWrite.Guard guard,Request input)throws Exception{
        if(!BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL||input==null||input.stage()==Stage.READ||db.isReadOnly()||!db.inTransaction())throw refused();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(host,assets);guard.check();
        String actor=actor(db,input.worldId(),input.conversationId());
        boolean seed=input.stage()==Stage.GENERATE;
        if(seed){if(input.now()!=nextTime(db,input.worldId(),input.conversationId()))throw refused();}
        else verify(db,input,input.taskId(),input.messageId(),input.stage()==Stage.CLAIM?"none":"dispatching");
        String original=protectedDigest(db,input.worldId(),seed?"":input.taskId());
        String script;
        try(var in=host.getAssets().open("kanata-sqlite-native-contact.js")){script=new String(in.readAllBytes(),StandardCharsets.UTF_8);}
        try(var in=host.getAssets().open("kanata-sqlite-native-contact-statements.json")){
            var manifest=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
            var actual=new java.util.HashSet<String>();var keys=manifest.keys();while(keys.hasNext())actual.add(keys.next());
            if(!actual.equals(IDS))throw refused();
            for(String id:IDS){
                var entry=catalog.getJSONObject("statements").getJSONObject(id);
                String mode=manifest.getString(id);
                if(!"business".equals(entry.getString("phase"))||!mode.equals(entry.getString("mode"))
                        ||!("query".equals(mode)||"write".equals(mode)))throw refused();
            }
        }
        if(script.length()>MAX_CHARS)throw refused();
        var request=new JSONObject().put("worldId",input.worldId()).put("conversationId",input.conversationId()).put("instanceId",actor)
            .put("now",input.now()).put("notificationsEnabled",input.notifications()).put("phase",input.phase())
            .put("taskId",input.taskId()==null?JSONObject.NULL:input.taskId()).put("messageId",input.messageId()==null?JSONObject.NULL:input.messageId()).put("outcome",input.outcome());
        var scope=new JSONObject().put("mode","contact-lifecycle-fixture").put("operationKey",java.util.UUID.randomUUID().toString()).put("request",request);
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
                web.addJavascriptInterface(bridge,"P7ContactFixture");
                web.loadDataWithBaseURL("https://p7-contact.invalid/",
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
                        var receipt=verifyReceipt(db,input,actor,req.getJSONObject("receipt"),original);
                        guard.check();call.answer().complete(ok(JSONObject.NULL));return receipt;
                    }else throw refused();
                }catch(Exception e){call.answer().complete(REFUSED);throw refused();}
            }
            throw new IllegalStateException("P7_CONTACT_NATIVE_TIMEOUT");
        }finally{
            bridge.open.set(false);
            for(Call pending;(pending=bridge.queue.poll())!=null;)pending.answer().complete(REFUSED);
            onMain(()->{WebView web=view.getAndSet(null);if(web!=null){
                web.removeJavascriptInterface("P7ContactFixture");web.stopLoading();web.destroy();
            }});
        }
    }
    private static Receipt verifyReceipt(SQLiteDatabase db,Request input,String actor,JSONObject value,String original)throws Exception{
        if(value.length()!=10||!input.worldId().equals(value.getString("worldId"))||!input.conversationId().equals(value.getString("conversationId"))
                ||!actor.equals(value.getString("instanceId"))||!input.phase().equals(value.getString("phase"))
                ||input.now()!=value.getLong("now")||input.notifications()!=value.getBoolean("notificationsEnabled")
                ||!input.outcome().equals(value.getString("outcome")))throw refused();
        String task=value.getString("taskId"),message=value.getString("messageId");
        if(input.stage()!=Stage.GENERATE&&(!input.taskId().equals(task)||!input.messageId().equals(message)))throw refused();
        var receipt=verify(db,input,task,message,input.outcome());
        if(receipt.notificationId()!=value.getInt("notificationId")||!original.equals(receipt.otherDigest()))throw refused();
        return receipt;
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
