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

/** Signed disposable two-actor rules fixture, authenticated ordinary active
 * database only. No production scheduler, model call or renderer registration. */
final class KanataP7NativeAutonomyRehearsal {
    private static final int MAX_CHARS=2*1024*1024;
    private static final String REFUSED="{\"ok\":false}";
    private static final long WINDOW=1800000L;
    private static final String LOCATION="P7规则验收地点";
    private static final java.util.Set<String> DDL=java.util.Set.of(
        "5db8aef9fa976357e6fa24bab5edc6c702202650388c07650a105ba80d7ce23b",
        "b239c4e36832abee5d98bd2b6048d32d27b6b63e8f1cba41512e2adcdef8c9a8");
    private static final java.util.Set<String> IDS=java.util.Set.of(
        "064fe2789feb40fd08aedb122ec06a872b342f2e4b9aeced8f3d38e0a0ce895f",
        "0712d345c0b9996495ff56e8783d7b6de242339b15ec4991f800995ae2111570",
        "0d7215f6234ed70bb04c37c82c1e52c7fd94dd558a096dbb1edbb77fc24f2de9",
        "13f3d50848188668ffadef8a27606705429739696bd51a423eed7231a26a28cf",
        "18156ca3818824a3c833d77526df80bc59f2039582d3fde8b569aeba992f691f",
        "1e46e2ce9775ef4edb0a275d29a7581361a2b5d85a1c923ab9cf34e6824f1125",
        "22baf9a94ae223c7c54970e116d373be199276ad2fd42be512a153d7c081078b",
        "26612b63e653cf5711a1de6e1e8eafd352266f8a3c81864dfcbe463f25c361b3",
        "2b3cf95d50a879517a25e9f8f20aefaf42c5ee3463925388b344f7ff5497aa47",
        "34e04ff753c896f1b7469874d2a607a03d32783da29e2773631cdf3a4c482870",
        "368df93b9af85122c9e718d6d420f4fd4dbcdbc5e462845533362e3dbcda47b3",
        "436f4d48e481c5b9564400f74c22a8905d544fbdbbc19df780aa6a85c2acb554",
        "4492bee238f891eb123b37c5cacc7ff6c54b8040cb4ef1c827b8648e0c64c652",
        "4558b1559f559c5c365b3f6a93cbcc1461fee1034c6aa9227d00b97db2e1f308",
        "468973a5f05629117d44a591cc11c6fc3ab2ffc99650fe2cff693f8c31686aea",
        "47676129715b3fc1a90080701a3da5b0c56c75e1db17ce8903e425c02a310a37",
        "4975075cae7d4b06d33753910490d62a1d86c0e0861ad4c3bb2c2635b319b967",
        "52c4acf29a610c1f7a40a0475a117896a4a5f66a447e91db47e4872b1f7ffb78",
        "561bab3fe5aa65ec4bda6bde349f895945d25af6efab046b8f507caa6887b739",
        "590edb7d0ff543404f2602173af5a19c62511fe89e04fda64f9c2fb66bac193e",
        "5b09684a537fec2a904914e7701813e628b14be4254d271e9bb3e7965b04b73a",
        "5cf51f5f4425ae68dfeafaa0a25aa64fd86b72337e6a9d1a4d0532f7fe12ab9b",
        "5db8aef9fa976357e6fa24bab5edc6c702202650388c07650a105ba80d7ce23b",
        "5e846c8e878d32663df415d39d073210fb22bf61c9e306dd44f85da62161bea1",
        "5f4ef30b310adbc2cb7368a5a8966710ed427bd4821486eceb2504aea868a281",
        "6afeee80b93675f32a4c0bda1fdee226f59c1e92351f5afce579e652a5ee8171",
        "71006c00b9ec553d3f11c3debce5ccf43842cbf66707ee8a07711402f7dbb877",
        "72fcfac7fc11519b49072ebe8b1bf358a32352f28a21cea3ec118d5b88ae8673",
        "74bbe16a3393d0f5f9f0660a3a89e074415222880ef1a7d5c68cd42ad363807c",
        "7b090e29ca3232841513cdd0af8288e4228d1502d5e3424facb84d3c4b0eccd4",
        "8179fdd8eb9ce21a8c6d5fe96c878247365335b6f9dc880e020dadcad3019365",
        "86458950448b69e9e6020cc3e1978c869c60eb59bb528b0eac475f650925aecc",
        "8b57a71a64ad16ef517ae5e54c8d8b9b335f01c0b3f7e10bb5a2e11b834a77e2",
        "92e25079e4204c178c1e30d58b3bec8f3201af14760eaa146b87b5266b13130a",
        "9adca01c0fecfc2d904570e4942f5f02ffd03b7777ac4634d6c3d3c48f54727f",
        "9c07aa5699223e4e10edb10ce2cc795dd88780f0742a4453faab72fcb2737cc0",
        "a37e487937213c76e5b473eec289c31153c9e9fbe9cbafe47d0b41daed2b44e5",
        "a455b9ff989bf34ae9a5b3c4be72cda991d589aedb9dec439fa0d91e357f5ad3",
        "a7bef5cc91a800281606c004ba5d68a0539f4b7b8112e77c9682bf7f075f9ddc",
        "a90f8bb70cd7c05d2e835442cc0aaa3354cb0a28a9e3480270583c3189173f77",
        "b046aa3325d1e1890af58f34ff0663f2f6cfaf1f8d36a80a20750fb180cb5280",
        "b239c4e36832abee5d98bd2b6048d32d27b6b63e8f1cba41512e2adcdef8c9a8",
        "b9369db1dc19967fba3c29277318c86f22b2d90e09a3f536d02cd5846bd0d6b6",
        "bb349e4e17db0a0992aeba55fcad3344928f74b8a43e3913aee5a5900c2286ed",
        "c28fe8340d6f3047dafbe9f3b56ba5b8aed717e19ee2e4120b54a628d90ee107",
        "cbe3781f70cf1a5a5b25f34a850d752f8241ea070434f693ac469d513a371e30",
        "d4060ee7fdf8d47f409b8b91a0c71ea6049704bad07719dc9a51a7d4901c09c8",
        "d85b74dfa6e945da2572060b981181858c21479540ffd91b3b1cdee6dca192b8",
        "ddb9683681973cadf65ea32641379fbf06cf4fa7646b1a92e46e398b97b3ecf5",
        "de029881887249aeef66376d3d52ad640054299b8957f2b7c9f92e7ce35b0fc5",
        "e1f064445dc9053e2fc34707cef33bdbe271395e52879801a3f7b49cd4344ea3",
        "eb0ad0955753ec6e8cf4b9d10a4161c5114711ad122582a8974f0c73e6402355",
        "f7adfff4f67e8ba529d13402176180e7b76d868b6440b3f2a99d8011da02d653",
        "f90a6a41a2b1d19ac997f2e482eee740e1c60023c4b8459864af9265133bd6b5");
    enum Stage{START,RESUME}
    private record Call(String json,CompletableFuture<String> answer){}
    record State(long watermark,boolean autonomy,boolean proactive,boolean notifications){}
    record Receipt(long watermark,int windows,long skippedMs,long firstStart,int events){}
    record Request(Stage stage,String worldId,String conversationId,long watermark){
        Request{
            for(String id:new String[]{worldId,conversationId})
                if(id==null||!id.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,119}"))throw refused();
            if(stage==null||watermark<0||watermark>9007199254740991L-30*WINDOW)throw refused();
        }
        @Override public String toString(){return "P7AutonomyRequest[redacted]";}
    }
    private KanataP7NativeAutonomyRehearsal(){}
    private static IllegalStateException refused(){return new IllegalStateException("P7_AUTONOMY_NATIVE_REFUSED");}
    private static String ok(Object value)throws Exception{return new JSONObject().put("ok",true).put("value",value).toString();}
    private static void onMain(Runnable action)throws Exception{
        if(Looper.myLooper()==Looper.getMainLooper())throw refused();
        var task=new FutureTask<Void>(action,null);
        if(!new Handler(Looper.getMainLooper()).post(task))throw refused();
        try{task.get(30,TimeUnit.SECONDS);}catch(Exception e){task.cancel(false);throw e;}
    }
    static State observe(SQLiteDatabase db,String world)throws Exception{
        try(var row=db.rawQuery("SELECT w.last_simulated_at,w.autonomy_enabled,w.proactive_enabled,w.notifications_enabled FROM worlds w JOIN world_identities i ON i.world_id=w.id AND i.id=w.identity_id JOIN dataset_metadata d ON d.singleton=1 AND d.user_id=i.user_id WHERE w.id=? AND coalesce(w.archived,0)=0",
                new Object[]{world})){
            if(!row.moveToFirst())throw refused();
            var result=new State(row.getLong(0),row.getInt(1)==1,row.getInt(2)==1,row.getInt(3)==1);
            if(row.moveToNext())throw refused();return result;
        }
    }
    private static java.util.List<String> actors(SQLiteDatabase db,Request request)throws Exception{
        var actors=new java.util.ArrayList<String>();
        try(var row=db.rawQuery("SELECT p.participant_id FROM conversation_participants p JOIN conversations c ON c.world_id=p.world_id AND c.id=p.conversation_id JOIN character_instances i ON i.world_id=p.world_id AND i.id=p.participant_id WHERE p.world_id=? AND p.conversation_id=? AND p.kind='character' AND c.type='group' ORDER BY p.participant_id",
                new Object[]{request.worldId(),request.conversationId()})){
            while(row.moveToNext()){
                String id=row.getString(0);
                if(id==null||!id.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,119}")||actors.size()>=2||actors.contains(id))throw refused();
                actors.add(id);
            }
        }
        if(actors.size()!=2)throw refused();return java.util.List.copyOf(actors);
    }
    // Bounded synthetic-only check: exact rows for all messages/usage and
    // unrelated-world state, never print the row contents.
    static String nonRuleDigest(SQLiteDatabase db,String world)throws Exception{
        var md=java.security.MessageDigest.getInstance("SHA-256");int units=0,rows=0;
        for(String sql:new String[]{"SELECT * FROM messages ORDER BY world_id,id",
                "SELECT * FROM usage_events ORDER BY world_id,id",
                "SELECT * FROM worlds WHERE id<>? ORDER BY id",
                "SELECT * FROM character_instances WHERE world_id<>? ORDER BY world_id,id",
                "SELECT * FROM world_events WHERE world_id<>? ORDER BY world_id,id",
                "SELECT * FROM background_tasks WHERE world_id<>? ORDER BY world_id,id"}){
            md.update(sql.getBytes(StandardCharsets.UTF_8));
            try(var c=db.rawQuery(sql,sql.contains("?")?new Object[]{world}:new Object[0])){
                while(c.moveToNext()){
                    if(++rows>5000)throw refused();
                    var values=new JSONArray();
                    for(int i=0;i<c.getColumnCount();i++)values.put(c.isNull(i)?JSONObject.NULL:c.getString(i));
                    byte[] bytes=values.toString().getBytes(StandardCharsets.UTF_8);
                    units+=bytes.length;if(units>MAX_CHARS)throw refused();
                    md.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());md.update(bytes);
                }
            }
        }
        var hex=new StringBuilder();
        for(byte v:md.digest())hex.append(Character.forDigit((v>>>4)&15,16)).append(Character.forDigit(v&15,16));
        return hex.toString();
    }
    static long verifyWindows(SQLiteDatabase db,String world,long firstStart,long watermark,int count)throws Exception{
        if(count!=6&&count!=7)throw refused();
        int seen=0;long events=0;
        try(var c=db.rawQuery("SELECT t.id,t.state,t.window_task_id,json_extract(t.metadata_json,'$.simulationWindow.start'),json_extract(t.metadata_json,'$.simulationWindow.end'),json_extract(t.metadata_json,'$.simulationWindow.skippedMs'),(SELECT count(*) FROM task_result_events e WHERE e.world_id=t.world_id AND e.task_id=t.id) FROM background_tasks t WHERE t.world_id=? AND t.kind='world' ORDER BY t.not_before,t.id",
                new Object[]{world})){
            while(c.moveToNext()){
                if(seen>=count||!"succeeded".equals(c.getString(1))||!c.isNull(2)||c.isNull(3)||c.isNull(4)||c.isNull(5))throw refused();
                long start=seen==6?watermark-WINDOW:firstStart+seen*WINDOW;
                if(c.getLong(3)!=start||c.getLong(4)!=start+WINDOW||c.getLong(5)!=(seen==0?18*WINDOW:0))throw refused();
                long n=c.getLong(6);
                if(n!=(seen==0?2:0))throw refused();events+=n;seen++;
            }
        }
        if(seen!=count||events!=2)throw refused();
        try(var c=db.rawQuery("SELECT count(*) FROM task_result_events l JOIN background_tasks t ON t.world_id=l.world_id AND t.id=l.task_id JOIN world_events e ON e.world_id=l.world_id AND e.id=l.event_id WHERE l.world_id=? AND t.kind='world' AND e.kind='move' AND e.status='committed' AND e.effective_at=?",
                new Object[]{world,firstStart+WINDOW})){
            if(!c.moveToFirst()||c.getLong(0)!=2||c.moveToNext())throw refused();
        }
        return events;
    }
    static Receipt commitPinned(Context host,Context assets,SQLiteDatabase db,JSONObject catalog,
            KanataP7NativeTurnWrite.Guard guard,Request input)throws Exception{
        if(!BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL||input==null||db.isReadOnly()||!db.inTransaction())throw refused();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(host,assets);
        guard.check();
        var selected=observe(db,input.worldId());var actors=actors(db,input);
        String original=nonRuleDigest(db,input.worldId());
        boolean start=input.stage()==Stage.START;
        if(selected.watermark()!=input.watermark()||(!start&&(selected.autonomy()||!selected.proactive()||selected.notifications())))throw refused();
        if(start){
            try(var c=db.rawQuery("SELECT count(*) FROM background_tasks WHERE world_id=? AND kind='world'",new Object[]{input.worldId()})){
                if(!c.moveToFirst()||c.getLong(0)!=0||c.moveToNext())throw refused();
            }
            for(String actor:actors)try(var c=db.rawQuery("SELECT location FROM character_instances WHERE world_id=? AND id=?",new Object[]{input.worldId(),actor})){
                if(!c.moveToFirst()||LOCATION.equals(c.getString(0))||c.moveToNext())throw refused();
            }
        }else verifyWindows(db,input.worldId(),input.watermark()-6*WINDOW,input.watermark(),6);
        String script;
        try(var in=host.getAssets().open("kanata-sqlite-native-autonomy.js")){
            script=new String(in.readAllBytes(),StandardCharsets.UTF_8);
        }
        try(var in=host.getAssets().open("kanata-sqlite-native-autonomy-statements.json")){
            var allow=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
            var actual=new java.util.HashSet<String>();
            var keys=allow.keys();while(keys.hasNext())actual.add(keys.next());
            if(!actual.equals(IDS))throw refused();
            for(String id:IDS){
                var entry=catalog.getJSONObject("statements").getJSONObject(id);
                String mode=allow.getString(id);
                if(!"business".equals(entry.getString("phase"))||!mode.equals(entry.getString("mode"))
                        ||(!"query".equals(mode)&&!"write".equals(mode)&&!("ddl".equals(mode)&&DDL.contains(id))))throw refused();
            }
        }
        if(script.length()>MAX_CHARS)throw refused();
        var request=new JSONObject().put("worldId",input.worldId()).put("actors",new JSONArray(actors))
                .put("phase",start?"start":"resume").put("watermark",input.watermark());
        var scope=new JSONObject().put("mode","autonomy-rule-fixture")
                .put("operationKey",java.util.UUID.randomUUID().toString()).put("request",request);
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
                web.addJavascriptInterface(bridge,"P7AutonomyFixture");
                web.loadDataWithBaseURL("https://p7-autonomy.invalid/",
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
                        var receipt=verifyReceipt(db,input,actors,req.getJSONObject("receipt"),original);
                        guard.check();call.answer().complete(ok(JSONObject.NULL));return receipt;
                    }else throw refused();
                }catch(Exception e){call.answer().complete(REFUSED);throw refused();}
            }
            throw new IllegalStateException("P7_AUTONOMY_NATIVE_TIMEOUT");
        }finally{
            bridge.open.set(false);
            for(Call pending;(pending=bridge.queue.poll())!=null;)pending.answer().complete(REFUSED);
            onMain(()->{WebView web=view.getAndSet(null);if(web!=null){
                web.removeJavascriptInterface("P7AutonomyFixture");web.stopLoading();web.destroy();
            }});
        }
    }
    private static Receipt verifyReceipt(SQLiteDatabase db,Request input,java.util.List<String> actors,
            JSONObject receipt,String original)throws Exception{
        boolean start=input.stage()==Stage.START;
        long base=((input.watermark()+WINDOW-1)/WINDOW)*WINDOW;
        long finish=start?base+24*WINDOW:input.watermark()+9*WINDOW;
        long first=start?base+18*WINDOW:input.watermark()+8*WINDOW;
        int windows=start?6:1,events=start?2:0;
        if(receipt.length()!=11||!input.worldId().equals(receipt.getString("worldId"))||
                !(start?"start":"resume").equals(receipt.getString("phase"))||receipt.getLong("watermark")!=finish||
                receipt.getInt("windows")!=windows||receipt.getLong("skippedMs")!=(start?18*WINDOW:0)||
                receipt.getInt("events")!=events||receipt.getLong("firstStart")!=first||!receipt.getBoolean("socialBlocked")||
                receipt.getBoolean("autonomyEnabled")==start||receipt.getBoolean("proactiveEnabled")!=start||
                receipt.getBoolean("notificationsEnabled")==start)throw refused();
        var state=observe(db,input.worldId());
        if(state.watermark()!=finish||state.autonomy()==start||state.proactive()!=start||state.notifications()==start||
                !original.equals(nonRuleDigest(db,input.worldId())))throw refused();
        try(var c=db.rawQuery("SELECT daily_dialogue_limit,max_catch_up_hours FROM autonomy_policies WHERE world_id=?",new Object[]{input.worldId()})){
            if(!c.moveToFirst()||c.getInt(0)!=0||c.getInt(1)!=6||c.moveToNext())throw refused();
        }
        for(String actor:actors)try(var c=db.rawQuery("SELECT location,autonomy_enabled,proactive_enabled FROM character_instances WHERE world_id=? AND id=?",new Object[]{input.worldId(),actor})){
            if(!c.moveToFirst()||!LOCATION.equals(c.getString(0))||c.getInt(1)!=1||c.getInt(2)!=0||c.moveToNext())throw refused();
        }
        verifyWindows(db,input.worldId(),start?first:input.watermark()-6*WINDOW,finish,start?6:7);
        return new Receipt(finish,windows,start?18*WINDOW:0,first,events);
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
        if("ddl".equals(mode)&&DDL.contains(id)&&args.length()==0){db.execSQL(sql);return 0;}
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
