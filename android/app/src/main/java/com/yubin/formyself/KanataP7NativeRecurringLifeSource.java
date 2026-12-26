package com.yubin.formyself;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Signed ordinary native reader for actual upcoming schedule / today's todo.
 * A detached network-blocked WebView runs the exact shared product recurrence
 * helpers. Only bounded chunks of the selected CE source cross this private
 * bridge; the normal renderer never receives the raw source. */
final class KanataP7NativeRecurringLifeSource {
    private static final int MAX_SOURCE=12*1024*1024,MAX_RESULT=12000,CHUNK=32768,MAX_REQUEST=24576;
    private static final String REFUSED="{\"ok\":false}";
    enum Module {
        SCHEDULE("schedule"),TODO("todo");
        final String key;
        Module(String key){this.key=key;}
    }
    record Projection(Module module,String sourceDigest,String json){
        @Override public String toString(){return "P7RecurringLifeProjection[redacted]";}
    }
    record Admission(String status,KanataP7NativeLifeBindingQuery.Scope scope,Projection projection){
        @Override public String toString(){return "P7RecurringLifeAdmission[redacted]";}
    }
    private record Call(String json,CompletableFuture<String> answer){}
    private KanataP7NativeRecurringLifeSource(){}
    private static IllegalStateException refused(){return new IllegalStateException("P7_RECURRING_LIFE_SOURCE_UNAVAILABLE");}
    private static KanataP7NativeLifeBindingQuery.Scope scope(Module module,SQLiteDatabase db,JSONObject catalog,
            KanataP7NativeTurnWrite.Guard guard,boolean committing,KanataP7NativeLifeBindingQuery.Scope aggregate)throws Exception{
        if(aggregate!=null)return KanataP7NativeLifeBindingQuery.readAggregateSource(db,catalog,aggregate,module.key,guard,committing);
        return committing?KanataP7NativeLifeBindingQuery.readScopeForCommit(db,catalog,module.key,guard):
            KanataP7NativeLifeBindingQuery.readScope(db,catalog,module.key);
    }
    static Admission read(Context context,Module module,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
        return readChecked(context,module,db,catalog,guard,false,null);
    }
    static Admission readForAggregate(Context context,Module module,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,
            KanataP7NativeLifeBindingQuery.Scope aggregate,boolean committing)throws Exception{
        if(aggregate==null)throw refused();
        return readChecked(context,module,db,catalog,guard,committing,aggregate);
    }
    static Admission readForCommit(Context context,Module module,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
        return readChecked(context,module,db,catalog,guard,true,null);
    }
    private static String raw(File prefs,Module module)throws Exception{
        return module==Module.SCHEDULE?KanataP7NativeInstallationUsage.readPinnedScheduleXml(prefs):
            KanataP7NativeInstallationUsage.readPinnedTodoXml(prefs);
    }
    private static Admission readChecked(Context context,Module module,SQLiteDatabase db,JSONObject catalog,
            KanataP7NativeTurnWrite.Guard guard,boolean committing,KanataP7NativeLifeBindingQuery.Scope aggregate)throws Exception{
        if(module==null)throw refused();guard.check();
        var admitted=scope(module,db,catalog,guard,committing,aggregate);guard.check();
        if(!"ready".equals(admitted.status())||!admitted.read())return new Admission(admitted.status(),admitted,null);
        try{
            if(context==null||context.isDeviceProtectedStorage()||(!BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL&&!KanataP7NativeChatPlugin.productBuild(context))
                    ||!"com.yubin.formyself".equals(context.getPackageName()))throw refused();
            File data=context.getDataDir();if(data==null||!data.isAbsolute())throw refused();
            File prefs=new File(data.getCanonicalFile(),"shared_prefs");
            String value=raw(prefs,module);String digest=KanataP7NativeLifeSource.digest(value);
            if(value!=null&&value.length()>MAX_SOURCE)throw refused();
            guard.check();
            String result=projectPinned(context,module,value,System.currentTimeMillis(),guard);
            guard.check();
            if(!digest.equals(KanataP7NativeLifeSource.digest(raw(prefs,module)))||!admitted.equals(scope(module,db,catalog,guard,committing,aggregate)))throw refused();
            guard.check();return new Admission("ready",admitted,new Projection(module,digest,result));
        }catch(Exception|LinkageError invalid){guard.check();throw refused();}
    }
    private static void main(Runnable action)throws Exception{
        if(Looper.myLooper()==Looper.getMainLooper())throw refused();
        var task=new FutureTask<Void>(action,null);
        if(!new Handler(Looper.getMainLooper()).post(task))throw refused();
        try{task.get(15,TimeUnit.SECONDS);}catch(Exception error){task.cancel(false);throw error;}
    }
    private static String ok(Object value)throws Exception{return new JSONObject().put("ok",true).put("value",value).toString();}
    private static void exact(JSONObject row,String... names)throws Exception{
        if(row.length()!=names.length)throw refused();
        for(String name:names)if(!row.has(name))throw refused();
    }
    private static int integer(JSONObject row,String name,int maximum)throws Exception{
        Object value=row.get(name);if(!(value instanceof Number number))throw refused();
        double n=number.doubleValue();if(!Double.isFinite(n)||n<0||n>maximum||n!=number.intValue())throw refused();
        return number.intValue();
    }
    private static String string(JSONObject row,String name,int limit,boolean empty)throws Exception{
        Object value=row.get(name);if(!(value instanceof String text)||text.length()>limit||(!empty&&text.isBlank())
                ||text.indexOf(0)>=0||text.codePoints().anyMatch(cp->cp>=0xd800&&cp<=0xdfff))throw refused();
        return text;
    }
    private static String date(JSONObject row,String name)throws Exception{
        String text=string(row,name,10,false);if(!KanataP7NativeLifeSource.validDate(text))throw refused();return text;
    }
    private static void time(JSONObject row,String name,boolean allowEmpty)throws Exception{
        String text=string(row,name,5,allowEmpty);
        if(!(allowEmpty&&text.isEmpty())&&!text.matches("([01][0-9]|2[0-3]):[0-5][0-9]"))throw refused();
    }
    private static void bool(JSONObject row,String name)throws Exception{if(!(row.get(name) instanceof Boolean))throw refused();}
    private static JSONArray array(JSONObject row,String name)throws Exception{
        var result=row.getJSONArray(name);if(result.length()>14)throw refused();return result;
    }
    private static final String SCHEDULE_NOTICE="未来一周内最多14条尚未结束的实际日程；不表示所有历史或全部未来日程。";
    private static final String TODO_NOTICE="今日完成状态来自现有待办仓库规则；计划定义不表示尚未完成的事实。最多展示各14项，不据此推断全部历史。";
    static String validate(Module module,JSONObject result,long referenceMs)throws Exception{
        if(module==null||result==null||result.toString().length()>MAX_RESULT)throw refused();
        String reference=new java.text.SimpleDateFormat("yyyy-MM-dd",java.util.Locale.ROOT).format(new java.util.Date(referenceMs));
        if(!reference.equals(date(result,"referenceDate")))throw refused();
        var ids=new java.util.HashSet<String>();
        if(module==Module.SCHEDULE){
            exact(result,"referenceDate","upcoming","notice");
            if(!SCHEDULE_NOTICE.equals(string(result,"notice",200,false)))throw refused();
            var rows=array(result,"upcoming");
            for(int i=0;i<rows.length();i++){
                var row=rows.getJSONObject(i);exact(row,"key","title","occurrenceDate","occurrenceEndDate","startTime","endTime","allDay","note");
                if(!ids.add(string(row,"key",120,false)))throw refused();
                string(row,"title",160,false);string(row,"note",420,true);String a=date(row,"occurrenceDate"),b=date(row,"occurrenceEndDate");
                if(a.compareTo(b)>0)throw refused();time(row,"startTime",false);time(row,"endTime",false);bool(row,"allDay");
            }
        }else{
            exact(result,"referenceDate","todayItems","planDefinitions","notice");
            if(!TODO_NOTICE.equals(string(result,"notice",200,false)))throw refused();
            var rows=array(result,"todayItems");
            for(int i=0;i<rows.length();i++){
                var row=rows.getJSONObject(i);exact(row,"id","taskId","key","title","note","date","time","completed");
                String id=string(row,"id",120,false),task=string(row,"taskId",120,false),key=string(row,"key",120,false);
                if(!id.equals(task)||!key.equals(task+"@"+reference)||!ids.add(key)||!reference.equals(date(row,"date")))throw refused();
                string(row,"title",160,false);string(row,"note",420,true);time(row,"time",true);bool(row,"completed");
            }
            ids.clear();var plans=array(result,"planDefinitions");
            for(int i=0;i<plans.length();i++){
                var row=plans.getJSONObject(i);exact(row,"id","title","startDate","time");
                if(!ids.add(string(row,"id",120,false)))throw refused();
                string(row,"title",160,false);date(row,"startDate");time(row,"time",true);
            }
        }
        return result.toString();
    }
    private static String projectPinned(Context context,Module module,String raw,long referenceMs,KanataP7NativeTurnWrite.Guard guard)throws Exception{
        if(Looper.myLooper()==Looper.getMainLooper())throw refused();
        String script;try(var input=context.getAssets().open("kanata-sqlite-native-recurring-life.js")){
            script=new String(input.readAllBytes(),StandardCharsets.UTF_8);
        }
        if(script.length()>512000)throw refused();
        int size=raw==null?0:raw.length();
        var token=UUID.randomUUID().toString();
        var lease=new JSONObject().put("moduleId",module.key).put("referenceMs",referenceMs).put("absent",raw==null).put("length",size).put("token",token);
        var bridge=new Bridge();var view=new AtomicReference<WebView>();long deadline=SystemClock.elapsedRealtime()+60_000L;
        try{
            main(()->{
                var web=new WebView(context);view.set(web);
                var settings=web.getSettings();settings.setJavaScriptEnabled(true);settings.setBlockNetworkLoads(true);
                settings.setAllowFileAccess(false);settings.setAllowContentAccess(false);settings.setJavaScriptCanOpenWindowsAutomatically(false);
                web.setWebViewClient(new WebViewClient(){
                    @Override public boolean shouldOverrideUrlLoading(WebView ignored,WebResourceRequest request){return true;}
                    @Override public boolean shouldOverrideUrlLoading(WebView ignored,String url){return true;}
                });
                web.addJavascriptInterface(bridge,"P7RecurringLifeSource");
                web.loadDataWithBaseURL("https://p7-recurring-life.invalid/",
                    "<!doctype html><meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; script-src 'unsafe-inline'\"><script>"
                        +script.replace("</script","<\\/script")+"</script>","text/html","UTF-8",null);
            });
            boolean issued=false;int offset=0,calls=0;
            while(SystemClock.elapsedRealtime()<deadline){
                guard.check();var call=bridge.queue.poll(200,TimeUnit.MILLISECONDS);if(call==null)continue;
                try{
                    if(++calls>4500)throw refused();
                    var req=new JSONObject(call.json());String op=req.getString("op");
                    if("scope".equals(op)&&!issued){
                        exact(req,"op");issued=true;call.answer().complete(ok(lease));continue;
                    }
                    if(!issued||!token.equals(req.optString("token")))throw refused();
                    if("current".equals(op)){
                        exact(req,"op","token");guard.check();call.answer().complete(ok(JSONObject.NULL));
                    }else if("chunk".equals(op)){
                        exact(req,"op","token","offset","length");
                        if(raw==null||integer(req,"offset",MAX_SOURCE)!=offset||offset>=size||integer(req,"length",CHUNK)!=Math.min(CHUNK,size-offset))throw refused();
                        int next=Math.min(offset+CHUNK,size);String chunk=raw.substring(offset,next);offset=next;
                        guard.check();call.answer().complete(ok(chunk));
                    }else if("finish".equals(op)){
                        exact(req,"op","token","moduleId","projection");
                        if(offset!=size||!module.key.equals(req.getString("moduleId")))throw refused();
                        String result=validate(module,req.getJSONObject("projection"),referenceMs);
                        guard.check();call.answer().complete(ok(JSONObject.NULL));return result;
                    }else throw refused();
                }catch(Exception invalid){call.answer().complete(REFUSED);throw refused();}
            }
            throw refused();
        }finally{
            bridge.open.set(false);
            for(Call queued;(queued=bridge.queue.poll())!=null;)queued.answer().complete(REFUSED);
            main(()->{var web=view.getAndSet(null);if(web!=null){web.removeJavascriptInterface("P7RecurringLifeSource");web.stopLoading();web.destroy();}});
        }
    }
    public static final class Bridge{
        private final AtomicBoolean open=new AtomicBoolean(true);
        private final ArrayBlockingQueue<Call> queue=new ArrayBlockingQueue<>(1);
        @JavascriptInterface public String invoke(String json){
            if(!open.get()||json==null||json.length()>MAX_REQUEST)return REFUSED;
            var call=new Call(json,new CompletableFuture<>());
            if(!queue.offer(call))return REFUSED;
            try{return call.answer().get(30,TimeUnit.SECONDS);}catch(Exception refused){return REFUSED;}
        }
    }
}
