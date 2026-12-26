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

/** Signed disposable native revision. Caller owns the authenticated worker,
 * transaction, scope admission and commit. No generic SQL or Web registration. */
final class KanataP7NativeMessageRevisionRehearsal {
    private static final int MAX_CHARS=2*1024*1024;
    private static final String REFUSED="{\"ok\":false}";
    private static final String DDL="9c274c25b9e98f9fafcfbd54ee2d451f6fb955eb4c019d150d8016335b8ae4f0";
    private static final java.util.Set<String> IDS=java.util.Set.of(
        "1a16a21bde72ca408375f4607e854f482c3fddc889ff309dd66f645d2794bb31",
        "1b2111de116314627e420804832c24de332ab07fee15c5c44a2a92ddd274d1ea",
        "1decc306b1daaf8298e5d5a04625eef80b20168213774c312568d830cf96fde7",
        "21285318c584b19415530888f64b6d8691c252f2667860a52f9cd6326ad9653b",
        "22baf9a94ae223c7c54970e116d373be199276ad2fd42be512a153d7c081078b",
        "270fcfe848069bd1653455e76470cfa7339812c0ac1462848aaadc40de5e5490",
        "2a6509c31e58d8ac70a40ca323599278babcab5df077e0fc2f4dde2f4633fc4b",
        "2c9017be09b90e26666b57094b10a99879c0c9e1f991a7a1d0dc30f4b797f02a",
        "30ed19bc2a6995ac77557ab16305854216086a116e4d5467b2025b93b7c3aa77",
        "4492bee238f891eb123b37c5cacc7ff6c54b8040cb4ef1c827b8648e0c64c652",
        "4975075cae7d4b06d33753910490d62a1d86c0e0861ad4c3bb2c2635b319b967",
        "4c7f0f438d33ae6a412107d40ebebd777d0f7f55c088989241cecab71c960c3e",
        "5d4758b23e9097591893a4cb1ad7dc4d7e29ae0d61b22b5eba242c5b18bc0478",
        "683fd3dca9e6ced977edf221b4db117c7a1b068a13ec6d4eb5a2ea5a337b6fe9",
        "74bbe16a3393d0f5f9f0660a3a89e074415222880ef1a7d5c68cd42ad363807c",
        "7bf8b7873c5007cf713d0c6e69fd748e26b8366c34fc86ea084b40b873eed9bb",
        "7ff34771f00dcc942a7ecda701572d66158f6025b140871227054c4b66802494",
        "8772c38c173327bb7186f490e5860e2e3f6d5f840da9557ceeb8aadabf6b8f59",
        "8e04f8cc1ee872c2b5b661262a73d1247a55b0449757ee795450b51babfec0f6",
        "9c274c25b9e98f9fafcfbd54ee2d451f6fb955eb4c019d150d8016335b8ae4f0",
        "9f2851f7b2884232edb1070fe2e90dff3296e50937917589e34baee82194f960",
        "a3fb9b3e206eb17cd012fed773ddaef39f13ee5d536b418a24db8d2ffbb0ce1a",
        "b024b37b985bb1c20ea7c66d7f0743385265f4a88ba2791c0272386c46d5711f",
        "b3a06d3f3bc289beadffd69f65bf91e5f42cb3af20f0217a6d5573fb2a552951",
        "c28fe8340d6f3047dafbe9f3b56ba5b8aed717e19ee2e4120b54a628d90ee107",
        "cbe3781f70cf1a5a5b25f34a850d752f8241ea070434f693ac469d513a371e30",
        "db188de442b6dec40efe4e18e64514cecb3c01c675c77129e7c8302258549cbb",
        "dfcbc67605abd13da538b24f6e7c55a0c512a883a75ff7594db7602d7d4de7e1",
        "e08d07657b6fe2a4b3a8c9129ed4e958ceebf893e867b88d82b20ab3681e0f82",
        "e1f064445dc9053e2fc34707cef33bdbe271395e52879801a3f7b49cd4344ea3",
        "f7477a99aace17098524dba41f1df27a7c51fe141e7639c4d3f817bfcce4fc52",
        "fe625a1b700a09fde32538fd954d095345d669910d97667612da1a871195c668",
        "fedd398295581003d9d3478ca974badbc9d251d38b3efa7d0d4ea58363a18398");
    private record Call(String json,CompletableFuture<String> answer){}
    record Receipt(String id,long revision,boolean deleted){}
    record Request(String worldId,String conversationId,String messageId,long expectedRevision,String content,boolean deleted){
        Request {
            for(String id:new String[]{worldId,conversationId,messageId})
                if(id==null||!id.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}"))throw refused();
            if(expectedRevision<1||expectedRevision>=9007199254740991L||content==null||content.length()>64000
                    ||(deleted&&!content.isEmpty()))throw refused();
            if(!deleted)KanataP7NativeChatCommand.requireText(content,64000);
            if(content.codePoints().anyMatch(cp->cp>=0xd800&&cp<=0xdfff))throw refused();
        }
        @Override public String toString(){return "P7MessageRevisionRequest[redacted]";}
    }
    // The host supplies signed instrumentation assets, never renderer data.
    // All lifecycle routes use the same guarded, atomic repository operation.
    static final class Write implements KanataP7NativeScopedWrite{
        private final Context assets;
        private final Request request;
        private final java.util.function.BooleanSupplier current;
        private Receipt receipt;
        Write(Context assets,Request request,java.util.function.BooleanSupplier current){
            if(assets==null||request==null||current==null)throw refused();
            this.assets=assets;this.request=request;this.current=current;
        }
        @Override public java.util.function.BooleanSupplier current(){return current;}
        @Override public void record(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
            if(receipt!=null||!current.getAsBoolean())throw refused();
            receipt=commitPinned(context,assets,db,catalog,guard,request);
        }
        Receipt receipt(){if(receipt==null)throw refused();return receipt;}
    }
    private KanataP7NativeMessageRevisionRehearsal(){}
    private static IllegalStateException refused(){return new IllegalStateException("P7_MESSAGE_REVISION_NATIVE_REFUSED");}
    private static String ok(Object value)throws Exception{return new JSONObject().put("ok",true).put("value",value).toString();}
    private static void onMain(Runnable action)throws Exception{
        if(Looper.myLooper()==Looper.getMainLooper())throw refused();
        var task=new FutureTask<Void>(action,null);
        if(!new Handler(Looper.getMainLooper()).post(task))throw refused();
        try{task.get(30,TimeUnit.SECONDS);}catch(Exception e){task.cancel(false);throw e;}
    }
    // Bounded source inspection for the signed ordinary rehearsal UI. The
    // worker owns the authenticated read connection and guard in both calls.
    static java.util.Map<String,Object> inspectPinned(SQLiteDatabase db,KanataP7NativeTurnWrite.Guard guard,
            String world,String conversation,String message)throws Exception{
        if(!(BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL||BuildConfig.DEBUG&&BuildConfig.KANATA_PRODUCT_INTEGRATION)||!db.isReadOnly())throw refused();
        guard.check();
        try(var row=db.rawQuery("SELECT m.revision,coalesce(m.deleted,0),substr(m.content,1,4001) FROM messages m JOIN conversations c ON c.world_id=m.world_id AND c.id=m.conversation_id JOIN worlds w ON w.id=c.world_id JOIN world_identities i ON i.world_id=w.id AND i.id=w.identity_id JOIN dataset_metadata d ON d.singleton=1 AND d.user_id=i.user_id WHERE m.world_id=? AND m.conversation_id=? AND m.id=? AND m.role='user' AND coalesce(w.archived,0)=0 AND c.type IN ('private','group')",
                new Object[]{world,conversation,message})){
            if(!row.moveToFirst())throw refused();
            long revision=row.getLong(0);boolean deleted=row.getInt(1)!=0;
            String content=deleted?"":row.getString(2);
            if(revision<1||revision>=9007199254740991L||content==null||content.length()>4000
                    ||content.indexOf(0)>=0||content.codePoints().anyMatch(cp->cp>=0xd800&&cp<=0xdfff)||row.moveToNext())throw refused();
            guard.check();
            return java.util.Map.of("worldId",world,"conversationId",conversation,"messageId",message,
                    "revision",revision,"deleted",deleted,"content",content);
        }
    }
    static Receipt commitPinned(Context host,Context assets,SQLiteDatabase db,JSONObject catalog,
            KanataP7NativeTurnWrite.Guard guard,Request input)throws Exception{
        if(input==null||db.isReadOnly()||!db.inTransaction())throw refused();
        if(!(KanataP7NativeChatPlugin.productBuild(host)&&assets==host.getApplicationContext())){
            if(!BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL)throw refused();
            KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(host,assets);
        }
        guard.check();
        // Fix the exact active conversation and dataset owner before the asset
        // sees any data. An arbitrary or stale message ID cannot enter it.
        try(var cursor=db.rawQuery("SELECT m.revision FROM messages m JOIN conversations c ON c.world_id=m.world_id AND c.id=m.conversation_id JOIN worlds w ON w.id=c.world_id JOIN world_identities i ON i.world_id=w.id AND i.id=w.identity_id JOIN dataset_metadata d ON d.singleton=1 AND d.user_id=i.user_id WHERE m.world_id=? AND m.conversation_id=? AND m.id=? AND m.role='user' AND coalesce(m.deleted,0)=0 AND coalesce(w.archived,0)=0 AND c.type IN ('private','group')",
                new Object[]{input.worldId(),input.conversationId(),input.messageId()})){
            if(!cursor.moveToFirst()||cursor.getLong(0)!=input.expectedRevision()||cursor.moveToNext())throw refused();
        }
        String script;
        try(var in=host.getAssets().open("kanata-sqlite-native-revision.js")){
            script=new String(in.readAllBytes(),StandardCharsets.UTF_8);
        }
        try(var in=host.getAssets().open("kanata-sqlite-native-revision-statements.json")){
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
        var pin=new JSONObject().put("worldId",input.worldId()).put("conversationId",input.conversationId());
        var request=new JSONObject(pin.toString()).put("messageId",input.messageId())
                .put("expectedRevision",input.expectedRevision()).put("content",input.content()).put("deleted",input.deleted());
        var operationKey=java.util.UUID.randomUUID().toString();
        var scope=new JSONObject().put("mode","message-revision-rehearsal").put("scope",pin)
                .put("request",request).put("operationKey",operationKey).put("now",System.currentTimeMillis());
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
                web.addJavascriptInterface(bridge,"P7MessageRevisionFixture");
                web.loadDataWithBaseURL("https://p7-revision.invalid/",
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
                        var receipt=verifyReceipt(db,input,req.getJSONObject("receipt"),operationKey);
                        guard.check();call.answer().complete(ok(JSONObject.NULL));return receipt;
                    }else throw refused();
                }catch(Exception e){call.answer().complete(REFUSED);throw refused();}
            }
            throw new IllegalStateException("P7_MESSAGE_REVISION_NATIVE_TIMEOUT");
        }finally{
            bridge.open.set(false);
            for(Call pending;(pending=bridge.queue.poll())!=null;)pending.answer().complete(REFUSED);
            onMain(()->{WebView web=view.getAndSet(null);if(web!=null){
                web.removeJavascriptInterface("P7MessageRevisionFixture");web.stopLoading();web.destroy();
            }});
        }
    }
    private static Receipt verifyReceipt(SQLiteDatabase db,Request input,JSONObject receipt,String operationKey)throws Exception{
        long revision=input.expectedRevision()+1;
        if(receipt.length()!=3||!input.messageId().equals(receipt.getString("id"))
                ||revision!=receipt.getLong("revision")||input.deleted()!=receipt.getBoolean("deleted"))throw refused();
        String content=input.deleted()?"（已删除的原始记录）":input.content();
        try(var cursor=db.rawQuery("SELECT m.content,m.deleted,m.revision,json_extract(a.next_json,'$.content'),json_extract(a.next_json,'$.deleted'),json_extract(a.next_json,'$.revision') FROM messages m JOIN message_audits a ON a.world_id=m.world_id AND a.message_id=m.id AND a.previous_revision=? AND a.next_revision=m.revision WHERE m.world_id=? AND m.conversation_id=? AND m.id=? AND a.id GLOB ?",
                new Object[]{input.expectedRevision(),input.worldId(),input.conversationId(),input.messageId(),"revision-"+operationKey+"-*"})){
            if(!cursor.moveToFirst()||!content.equals(cursor.getString(0))||cursor.getInt(1)!=(input.deleted()?1:0)
                    ||cursor.getLong(2)!=revision||!content.equals(cursor.getString(3))
                    ||cursor.getInt(4)!=(input.deleted()?1:0)||cursor.getLong(5)!=revision||cursor.moveToNext())throw refused();
        }
        try(var cursor=db.rawQuery("SELECT 1 FROM temp.kanata_message_audit_stage LIMIT 1",new Object[]{})){
            if(cursor.moveToFirst())throw refused();
        }
        return new Receipt(input.messageId(),revision,input.deleted());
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
