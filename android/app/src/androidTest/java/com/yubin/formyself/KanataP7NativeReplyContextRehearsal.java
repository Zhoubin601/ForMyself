package com.yubin.formyself;

import android.content.Context;
import android.database.Cursor;
import android.os.SystemClock;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import androidx.test.platform.app.InstrumentationRegistry;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;
import net.zetetic.database.sqlcipher.SQLiteDatabase;

/** Signed disposable instrumentation only. A detached offline WebView runs the
 * exact existing M5 context builder. The database remains on the authenticated
 * native worker under its stable lock, before/after digest and read-only key.
 * This broad fixed query-ID bridge is NOT registered in ordinary application
 * WebView, does not accept SQL, and is not production authorization. */
public final class KanataP7NativeReplyContextRehearsal {
    record Proof(String fingerprint,int history,int prompt,int memories,int events,int queries) {}
    private record Call(String json, CompletableFuture<String> answer) {}
    private static final int MAX_REPLY_CHARS=2*1024*1024;
    private static final String REFUSED="{\"ok\":false}";
    private KanataP7NativeReplyContextRehearsal() {}

    static Proof read(Context host, Context assets, KanataDurableTxControl.RotatedConversationSession session,
                      String world, String conversation, String source) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(host,assets);
        String script;
        JSONObject catalog;
        try (var in=assets.getAssets().open("kanata-p7-native-reply-context-device.js")) {
            script=new String(in.readAllBytes(),StandardCharsets.UTF_8);
        }
        try (var in=host.getAssets().open("kanata-sqlite-catalog.json")) {
            catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }
        if(session==null || script.length()>MAX_REPLY_CHARS)throw refused();
        return (Proof)session.backup((db,guard)->{
            if(!db.isReadOnly() || db.inTransaction())throw refused();
            var plan=KanataP7NativePrivateReply.prepare(KanataP7NativeTurnSqlTransaction.observe(db,catalog),
                    guard,world,conversation,source);
            return runPinned(host,db,guard,catalog,plan,script);
        });
    }

    private static Proof runPinned(Context host,SQLiteDatabase db,KanataP7NativeTurnWrite.Guard guard,
                                   JSONObject catalog,KanataP7NativePrivateReply.Plan plan,String script) throws Exception {
        var instrument=InstrumentationRegistry.getInstrumentation();
        var bridge=new Bridge();
        AtomicReference<WebView> view=new AtomicReference<>();
        final long deadline=SystemClock.elapsedRealtime()+180_000L;
        try {
            instrument.runOnMainSync(()->{
                WebView web=new WebView(host);
                view.set(web);
                var settings=web.getSettings();
                settings.setJavaScriptEnabled(true);
                settings.setBlockNetworkLoads(true);
                settings.setAllowFileAccess(false);
                settings.setAllowContentAccess(false);
                settings.setJavaScriptCanOpenWindowsAutomatically(false);
                web.setWebViewClient(new WebViewClient(){
                    @Override public boolean shouldOverrideUrlLoading(WebView ignored,WebResourceRequest request){return true;}
                    @Override public boolean shouldOverrideUrlLoading(WebView ignored,String url){return true;}
                });
                web.addJavascriptInterface(bridge,"P7ReplyContextFixture");
                web.loadDataWithBaseURL("https://p7-context.invalid/",
                        "<!doctype html><meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; script-src 'unsafe-inline'\"><script>"
                                +script.replace("</script","<\\/script")+"</script>",
                        "text/html","UTF-8",null);
            });
            int queries=0;
            boolean scopeIssued=false;
            while(SystemClock.elapsedRealtime()<deadline){
                guard.check();
                Call call=bridge.queue.poll(200,TimeUnit.MILLISECONDS);
                if(call==null)continue;
                try{
                    JSONObject request=new JSONObject(call.json());
                    String op=request.getString("op");
                    if("scope".equals(op)){
                        if(scopeIssued || request.length()!=1)throw refused();
                        scopeIssued=true;
                        call.answer().complete(ok(new JSONObject().put("worldId",plan.world())
                                .put("conversationId",plan.conversation()).put("sourceId",plan.source())
                                .put("sourceRevision",plan.sourceRevision()).put("conversationRevision",plan.conversationRevision())
                                .put("speakerId",plan.speaker())));
                    }else if("current".equals(op) && request.length()==1 && scopeIssued){
                        guard.check();call.answer().complete(ok(JSONObject.NULL));
                    }else if("query".equals(op) && request.length()==3 && scopeIssued){
                        if(++queries>5000)throw refused();
                        JSONArray rows=query(db,catalog,request.getString("id"),request.getJSONArray("args"));
                        guard.check();call.answer().complete(ok(rows));
                    }else if("finish".equals(op) && request.length()==8 && scopeIssued){
                        String fingerprint=request.getString("fingerprint");
                        if(!fingerprint.matches("[0-9a-f]{64}") || !plan.source().equals(request.getString("sourceId"))
                                || !plan.speaker().equals(request.getString("speakerId")) || queries<1)throw refused();
                        int history=bounded(request,"historyCount",1,50), prompt=bounded(request,"promptCount",2,51);
                        int memories=bounded(request,"memoryCount",1,250), events=bounded(request,"eventCount",1,12);
                        guard.check();call.answer().complete(ok(JSONObject.NULL));
                        return new Proof(fingerprint,history,prompt,memories,events,queries);
                    }else if("fail".equals(op) && request.length()==2){
                        String code=request.optString("code");
                        // Only a fixed sanitized status code may leave the test bridge.
                        throw new IllegalStateException(code.matches("[A-Z0-9_]{1,96}")?code:"P7_REPLY_CONTEXT_FIXTURE_FAILED");
                    }else throw refused();
                }catch(Exception failure){call.answer().complete(REFUSED);throw failure;}
            }
            throw new IllegalStateException("P7_REPLY_CONTEXT_FIXTURE_TIMEOUT");
        }finally{
            bridge.open.set(false);
            for(Call pending; (pending=bridge.queue.poll())!=null;)pending.answer().complete(REFUSED);
            instrument.runOnMainSync(()->{
                WebView web=view.getAndSet(null);
                if(web!=null){web.removeJavascriptInterface("P7ReplyContextFixture");web.stopLoading();web.destroy();}
            });
        }
    }

    private static JSONArray query(SQLiteDatabase db,JSONObject catalog,String id,JSONArray parameters) throws Exception {
        if(!db.isReadOnly() || !id.matches("[0-9a-f]{64}") || parameters.length()>128)throw refused();
        JSONObject entry=catalog.getJSONObject("statements").getJSONObject(id);
        if(!"business".equals(entry.getString("phase")) || !"query".equals(entry.getString("mode"))
                || entry.getInt("arity")!=parameters.length())throw refused();
        Object[] args=new Object[parameters.length()];
        for(int i=0;i<args.length;i++){
            Object value=parameters.get(i);
            if(value==JSONObject.NULL)args[i]=null;
            else if(value instanceof String text && text.length()<=65536)args[i]=text;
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
                        if(text.length()>65536)throw refused();
                        units+=text.length();
                    }
                    if(units>MAX_REPLY_CHARS)throw refused();
                    row.put(cursor.getColumnName(i),value);
                }
                rows.put(row);
            }
        }
        return rows;
    }

    private static int bounded(JSONObject row,String key,int min,int max)throws Exception{
        Object value=row.get(key);
        if(!(value instanceof Number number) || number.doubleValue()!=number.intValue()
                || number.intValue()<min || number.intValue()>max)throw refused();
        return number.intValue();
    }
    private static String ok(Object value)throws Exception{
        String json=new JSONObject().put("ok",true).put("value",value).toString();
        if(json.length()>MAX_REPLY_CHARS)throw refused();
        return json;
    }
    private static IllegalStateException refused(){return new IllegalStateException("P7_REPLY_CONTEXT_NATIVE_REFUSED");}
    public static final class Bridge{
        private final AtomicBoolean open=new AtomicBoolean(true);
        private final ArrayBlockingQueue<Call> queue=new ArrayBlockingQueue<>(1);
        @JavascriptInterface public String invoke(String json){
            if(!open.get() || json==null || json.length()>MAX_REPLY_CHARS)return REFUSED;
            var call=new Call(json,new CompletableFuture<>());
            if(!queue.offer(call))return REFUSED;
            try{return call.answer().get(60,TimeUnit.SECONDS);}
            catch(Exception refused){return REFUSED;}
        }
    }
}
