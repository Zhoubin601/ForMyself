package com.yubin.formyself;

import android.content.Context;
import android.database.Cursor;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONObject;
import org.json.JSONArray;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.nio.charset.StandardCharsets;

/** Signed ordinary native role controls. User explicitly elects a role,
 * or edits exactly the already-elected actor's grant. The existing SQL
 * repository performs revision CAS and derived-memory invalidation; the
 * native worker verifies the safe receipt in the same transaction. */
final class KanataP7NativeRoleControls {
    private static final int MAX_CHARS=2*1024*1024;
    private static final String REFUSED="{\"ok\":false}";
    private static final Map<String,String> MODES=Map.ofEntries(
        Map.entry("0da0a9b85e22c59eb1aefc9d92076ee2d37615958287bb8246acd5e9b35bc2a2","write"),
        Map.entry("112acbecdf311a7d8f1c82f7805b4c81814fa336ecbb1fe0488838dad0d86a55","write"),
        Map.entry("1900ce967d56fca602b63c23f4b2a7899509c7b96d5269083dd58fdcc3a08b1a","query"),
        Map.entry("245249a04aee7507075cee2817b2eaed77228f0063fcc2094218658fe7ee5f59","query"),
        Map.entry("2cd9da0e21e328be1cc099a6e4fbb1cc71cd72ab9c70c4115881e5822ada1110","write"),
        Map.entry("4ab614ab656d8d4f07307350c4515de407a40892b86ff854e5ff46d81289aabe","query"),
        Map.entry("4f90bfc43a5d0c9d7c338dae5204187a8d353b8a6586f046d725e7699a85854d","query"),
        Map.entry("8179fdd8eb9ce21a8c6d5fe96c878247365335b6f9dc880e020dadcad3019365","query"),
        Map.entry("86a76c6d0fce2d853cfc85b339ecaf8305c1f6f26f9414367927019fc51c505c","write"),
        Map.entry("9d8a906953c922f9b65db820f887f8b94ba21f5485ae0ad5102a97145e481c85","write"),
        Map.entry("ac19d3f9ff2653c4f618cc30707b07296ca5e6f0ec8218244ab00f3a5d305609","query"),
        Map.entry("cade49129037acbefa008aa39112538845144613868c49d7437afbc062dd39d8","query"),
        Map.entry("cbe3781f70cf1a5a5b25f34a850d752f8241ea070434f693ac469d513a371e30","query"),
        Map.entry("d06a7f9f77d076ab0bd75fee0f6a24920823df86c5d8b12da4c357cdc06dc28b","write"),
        Map.entry("dab7b6dfdfcb9fe8f4fe2e56d1a58c8774c05a1f67cf29375a34fd2427f446f6","write"),
        Map.entry("e1f064445dc9053e2fc34707cef33bdbe271395e52879801a3f7b49cd4344ea3","query"),
        Map.entry("eb0ad0955753ec6e8cf4b9d10a4161c5114711ad122582a8974f0c73e6402355","write"));
    private static final Set<String> IDS=MODES.keySet();
    private record Call(String json,CompletableFuture<String> answer){}
    private KanataP7NativeRoleControls(){}
    private static IllegalStateException refused(){return new IllegalStateException("P7_ROLE_CONTROL_REFUSED");}
    static final class Write implements KanataP7NativeScopedWrite{
        private final KanataP7NativeChatCommand.Request request;
        private final java.util.function.BooleanSupplier current;
        private Map<String,Object> receipt;
        Write(KanataP7NativeChatCommand.Request request,java.util.function.BooleanSupplier current){
            if(!KanataP7NativeChatCommand.isRoleControl(request)||current==null)throw refused();
            this.request=request;this.current=current;
        }
        @Override public java.util.function.BooleanSupplier current(){return current;}
        @Override public void record(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
            if(receipt!=null||!current.getAsBoolean())throw refused();
            receipt=commitPinned(context,db,catalog,guard,request);
        }
        Map<String,Object> receipt(){if(receipt==null)throw refused();return receipt;}
    }
    private static void exact(JSONObject row,String... names)throws Exception{
        if(row.length()!=names.length)throw refused();for(String name:names)if(!row.has(name))throw refused();
    }
    private static void sameProjection(JSONObject observed,Map<String,Object> exact)throws Exception{
        if(observed.length()!=exact.size())throw refused();
        for(var entry:exact.entrySet()){
            Object value=observed.get(entry.getKey()),wanted=entry.getValue();
            if(wanted instanceof Map<?,?> role){
                if(!(value instanceof JSONObject actual)||actual.length()!=role.size())throw refused();
                for(var item:role.entrySet())if(!item.getValue().equals(actual.get((String)item.getKey())))throw refused();
            }else if(wanted instanceof Number number){
                if(!(value instanceof Number actual)||actual.doubleValue()!=number.doubleValue())throw refused();
            }else if(!wanted.equals(value))throw refused();
        }
    }
    private static Map<String,Object> commitPinned(Context context,SQLiteDatabase db,JSONObject catalog,
            KanataP7NativeTurnWrite.Guard guard,KanataP7NativeChatCommand.Request input)throws Exception{
        if((!BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL&&!KanataP7NativeChatPlugin.productBuild(context))||context==null||!"com.yubin.formyself".equals(context.getPackageName())
                ||input==null||!KanataP7NativeChatCommand.isRoleControl(input)||db.isReadOnly()||!db.inTransaction())throw refused();
        guard.check();String module=input.text();
        var before=KanataP7NativeLifeBindingQuery.readScopeForCommit(db,catalog,module,guard);
        if(before.bindingRevision()!=input.expectedRevision())throw refused();
        boolean binding=input.kind()==KanataP7NativeChatCommand.Kind.SET_LIFE_BINDING;
        JSONObject request=new JSONObject().put("type",binding?"binding":"grant").put("moduleId",module).put("bindingRevision",before.bindingRevision());
        long grantRevision=-1;
        if(binding){
            if("actor".equals(input.cursor())){
                request.put("selection",new JSONObject().put("worldId",input.worldId()).put("instanceId",input.conversationId()));
            }else if("inherit".equals(input.cursor())||"none".equals(input.cursor()))request.put("selection",input.cursor());
            else throw refused();
        }else{
            if(before.role()==null||input.cursor()==null||!input.cursor().matches("[01]{3}")||before.grantRevision()!=Long.parseLong(input.payload()))throw refused();
            grantRevision=before.grantRevision();
            request.put("actor",new JSONObject().put("worldId",before.role().worldId()).put("instanceId",before.role().instanceId()))
                .put("grantRevision",grantRevision).put("flags",new JSONObject().put("read",input.cursor().charAt(0)=='1')
                    .put("remember",input.cursor().charAt(1)=='1').put("share",input.cursor().charAt(2)=='1'));
        }
        String script;try(var in=context.getAssets().open("kanata-sqlite-native-role-controls.js")){
            script=new String(in.readAllBytes(),StandardCharsets.UTF_8);
        }
        try(var in=context.getAssets().open("kanata-sqlite-native-role-control-statements.json")){
            var allow=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
            if(allow.length()!=MODES.size())throw refused();
            for(var entry:MODES.entrySet()){
                if(!entry.getValue().equals(allow.getString(entry.getKey())))throw refused();
                var statement=catalog.getJSONObject("statements").getJSONObject(entry.getKey());
                if(!"business".equals(statement.getString("phase"))||!entry.getValue().equals(statement.getString("mode")))throw refused();
            }
        }
        if(script.length()>MAX_CHARS)throw refused();
        var scope=new JSONObject().put("key",java.util.UUID.randomUUID().toString()).put("request",request);
        var bridge=new Bridge();var view=new AtomicReference<WebView>();long deadline=SystemClock.elapsedRealtime()+120000L;
        try{
            onMain(()->{
                WebView web=new WebView(context);view.set(web);var settings=web.getSettings();
                settings.setJavaScriptEnabled(true);settings.setBlockNetworkLoads(true);settings.setAllowFileAccess(false);settings.setAllowContentAccess(false);
                settings.setJavaScriptCanOpenWindowsAutomatically(false);
                web.setWebViewClient(new WebViewClient(){
                    @Override public boolean shouldOverrideUrlLoading(WebView ignored,WebResourceRequest req){return true;}
                    @Override public boolean shouldOverrideUrlLoading(WebView ignored,String url){return true;}
                });
                web.addJavascriptInterface(bridge,"P7RoleControls");
                web.loadDataWithBaseURL("https://p7-role-controls.invalid/","<!doctype html><meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; script-src 'unsafe-inline'\"><script>"
                    +script.replace("</script","<\\/script")+"</script>","text/html","UTF-8",null);
            });
            boolean issued=false;int calls=0,writes=0;
            while(SystemClock.elapsedRealtime()<deadline){
                guard.check();Call call=bridge.queue.poll(200,TimeUnit.MILLISECONDS);if(call==null)continue;
                try{
                    if(++calls>128)throw refused();
                    var req=new JSONObject(call.json());String op=req.getString("op");
                    if("scope".equals(op)&&!issued){exact(req,"op");issued=true;call.answer().complete(ok(scope));continue;}
                    if(!issued)throw refused();
                    if("current".equals(op)){exact(req,"op");guard.check();call.answer().complete(ok(JSONObject.NULL));}
                    else if("query".equals(op)||"execute".equals(op)){
                        exact(req,"op","id","args");String id=req.getString("id");
                        if(!("query".equals(op)?"query":"write").equals(MODES.get(id)))throw refused();
                        guard.check();Object result;
                        if("query".equals(op))result=query(db,catalog,id,req.getJSONArray("args"));
                        else{writes++;result=new JSONObject().put("affectedRows",execute(db,catalog,id,req.getJSONArray("args")));}
                        guard.check();call.answer().complete(ok(result));
                    }else if("finish".equals(op)){
                        exact(req,"op","receipt");JSONObject receipt=req.getJSONObject("receipt");exact(receipt,"changed","projection");
                        if(!(receipt.get("changed") instanceof Boolean changed)||(changed?writes==0:writes!=0))throw refused();
                        var after=KanataP7NativeLifeBindingQuery.readScopeForCommit(db,catalog,module,guard);
                        sameProjection(receipt.getJSONObject("projection"),after.inspect());
                        if(binding){
                            if(!changed||after.bindingRevision()!=before.bindingRevision()+1)throw refused();
                            if("actor".equals(input.cursor())){
                                if(after.role()==null||!input.worldId().equals(after.role().worldId())||!input.conversationId().equals(after.role().instanceId())||!"module".equals(after.source()))throw refused();
                            }else if("none".equals(input.cursor())){
                                if(!"unselected".equals(after.status())||!"module".equals(after.source()))throw refused();
                            }else if("module".equals(after.source()))throw refused();
                        }else{
                            if(!java.util.Objects.equals(before.role(),after.role())||after.bindingRevision()!=before.bindingRevision()
                                    ||after.grantRevision()!=grantRevision+(changed?1:0)||after.read()!=(input.cursor().charAt(0)=='1')
                                    ||after.remember()!=(input.cursor().charAt(1)=='1')||after.share()!=(input.cursor().charAt(2)=='1'))throw refused();
                        }
                        guard.check();call.answer().complete(ok(JSONObject.NULL));
                        return Map.of("changed",changed,"projection",after.inspect());
                    }else throw refused();
                }catch(Exception error){call.answer().complete(REFUSED);throw refused();}
            }
            throw refused();
        }finally{
            bridge.open.set(false);for(Call pending;(pending=bridge.queue.poll())!=null;)pending.answer().complete(REFUSED);
            onMain(()->{WebView web=view.getAndSet(null);if(web!=null){web.removeJavascriptInterface("P7RoleControls");web.stopLoading();web.destroy();}});
        }
    }
    private static String ok(Object value)throws Exception{return new JSONObject().put("ok",true).put("value",value).toString();}
    private static void onMain(Runnable action)throws Exception{
        if(Looper.myLooper()==Looper.getMainLooper())throw refused();
        var task=new FutureTask<Void>(action,null);
        if(!new Handler(Looper.getMainLooper()).post(task))throw refused();
        try{task.get(30,TimeUnit.SECONDS);}catch(Exception e){task.cancel(false);throw e;}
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
