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
import java.util.Map;

/** Package-private fixed detached event bridge. Callers supply code-owned
 * exact statement maps, never renderer-provided SQL, paths, or callbacks.
 * Existing authenticated native transaction and guard are required. */
final class KanataP7NativeDetachedEventBridge {
    private static final int MAX_CHARS=2*1024*1024;
    private static final String REFUSED="{\"ok\":false}";
    private record Call(String json,CompletableFuture<String> answer){}
    private KanataP7NativeDetachedEventBridge(){}
    private static IllegalStateException refused(){return new IllegalStateException("P7_EVENT_MANAGEMENT_REFUSED");}
    private static void need(boolean ok){if(!ok)throw refused();}
    private static String ok(Object value)throws Exception{return new JSONObject().put("ok",true).put("value",value).toString();}
    private static void onMain(Runnable action)throws Exception{
        if(Looper.myLooper()==Looper.getMainLooper())throw refused();
        var task=new FutureTask<Void>(action,null);
        if(!new Handler(Looper.getMainLooper()).post(task))throw refused();
        try{task.get(30,TimeUnit.SECONDS);}catch(Exception e){task.cancel(false);throw e;}
    }
    interface Finish<T>{T verify(JSONObject receipt)throws Exception;}
    static <T> T run(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,
            String asset,String name,String baseUrl,JSONObject scope,Map<String,String> selected,Finish<T> finish)throws Exception{
        need(BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL&&context!=null&&"com.yubin.formyself".equals(context.getPackageName())
            &&db!=null&&db.isOpen()&&(db.isReadOnly()||db.inTransaction())&&selected!=null&&!selected.isEmpty()&&finish!=null
            &&asset.matches("kanata-sqlite-native-[a-z-]+\\.js")&&name.matches("P7[A-Za-z]+")
            &&baseUrl.matches("https://p7-[a-z-]+\\.invalid/"));
        for(var mode:selected.entrySet()){
            need(mode.getKey().matches("[0-9a-f]{64}")&&java.util.Set.of("query","write","ddl").contains(mode.getValue()));
            var entry=catalog.getJSONObject("statements").getJSONObject(mode.getKey());
            need("business".equals(entry.getString("phase"))&&mode.getValue().equals(entry.getString("mode"))
                &&mode.getKey().equals(KanataDurableTxControl.sha256Hex(entry.getString("sql").getBytes(StandardCharsets.UTF_8))));
            if(db.isReadOnly())need("query".equals(mode.getValue()));
        }
        String script;try(var in=context.getAssets().open(asset)){script=new String(in.readAllBytes(),StandardCharsets.UTF_8);}
        need(script.length()<=MAX_CHARS);
        var bridge=new Bridge();var view=new AtomicReference<WebView>();long deadline=SystemClock.elapsedRealtime()+150000L;
        try{
            onMain(()->{
                WebView web=new WebView(context);view.set(web);
                var settings=web.getSettings();settings.setJavaScriptEnabled(true);settings.setBlockNetworkLoads(true);
                settings.setAllowFileAccess(false);settings.setAllowContentAccess(false);settings.setJavaScriptCanOpenWindowsAutomatically(false);
                web.setWebViewClient(new WebViewClient(){
                    @Override public boolean shouldOverrideUrlLoading(WebView ignored,WebResourceRequest req){return true;}
                    @Override public boolean shouldOverrideUrlLoading(WebView ignored,String url){return true;}
                });
                web.addJavascriptInterface(bridge,name);
                web.loadDataWithBaseURL(baseUrl,
                    "<!doctype html><meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; script-src 'unsafe-inline'\"><script>"
                    +script.replace("</script","<\\/script")+"</script>","text/html","UTF-8",null);
            });
            boolean issued=false;int calls=0;
            while(SystemClock.elapsedRealtime()<deadline){
                guard.check();Call call=bridge.queue.poll(200,TimeUnit.MILLISECONDS);if(call==null)continue;
                try{
                    need(++calls<=10000);var req=new JSONObject(call.json());String op=req.getString("op");
                    if("scope".equals(op)&&!issued&&req.length()==1){issued=true;call.answer().complete(ok(scope));continue;}
                    need(issued);
                    if("current".equals(op)&&req.length()==1){guard.check();call.answer().complete(ok(JSONObject.NULL));}
                    else if(("query".equals(op)||"execute".equals(op))&&req.length()==3){
                        String id=req.getString("id"),mode=selected.get(id);need(mode!=null);
                        guard.check();Object value;
                        if("query".equals(op)){need("query".equals(mode));value=query(db,catalog,selected,id,req.getJSONArray("args"));}
                        else{need("ddl".equals(mode)||"write".equals(mode));value=new JSONObject().put("affectedRows",execute(db,catalog,selected,id,req.getJSONArray("args")));}
                        guard.check();call.answer().complete(ok(value));
                    }else if("finish".equals(op)&&req.length()==2){
                        T result=finish.verify(req.getJSONObject("receipt"));need(result!=null);
                        guard.check();call.answer().complete(ok(JSONObject.NULL));return result;
                    }else throw refused();
                }catch(Exception e){call.answer().complete(REFUSED);throw refused();}
            }
            throw refused();
        }finally{
            bridge.open.set(false);for(Call pending;(pending=bridge.queue.poll())!=null;)pending.answer().complete(REFUSED);
            onMain(()->{WebView web=view.getAndSet(null);if(web!=null){web.removeJavascriptInterface(name);web.stopLoading();web.destroy();}});
        }
    }

    private static JSONArray query(SQLiteDatabase db,JSONObject catalog,Map<String,String> allowed,String id,JSONArray parameters) throws Exception {
        if((!db.isReadOnly() && !db.inTransaction()) || !"query".equals(allowed.get(id)) || !id.matches("[0-9a-f]{64}") || parameters.length()>128)throw refused();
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

    private static int execute(SQLiteDatabase db,JSONObject catalog,Map<String,String> allowed,String id,JSONArray args)throws Exception{
        if(db.isReadOnly()||!db.inTransaction()||!allowed.containsKey(id)||args.length()>128)throw refused();
        var entry=catalog.getJSONObject("statements").getJSONObject(id);
        if(!"business".equals(entry.getString("phase"))||entry.getInt("arity")!=args.length())throw refused();
        String mode=entry.getString("mode"),sql=entry.getString("sql");
        if(!mode.equals(allowed.get(id)))throw refused();
        if("ddl".equals(mode)&&args.length()==0){db.execSQL(sql);return 0;}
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
