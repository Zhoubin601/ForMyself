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

/** Signed ordinary deterministic one-window execution. The private asset
 * is confined to exact catalog statements on the already-pinned native writer;
 * it cannot access a provider, scheduler, browser page or renderer clock. */
final class KanataP7NativeManualWindow {
    private static final int MAX_CHARS=2*1024*1024;
    private static final String REFUSED="{\"ok\":false}";
    private static final long WINDOW=1800000L,MAX=9007199254740991L;
    private static final Map<String,String> MODES=Map.ofEntries(
        Map.entry("0712d345c0b9996495ff56e8783d7b6de242339b15ec4991f800995ae2111570","query"),
        Map.entry("0d7215f6234ed70bb04c37c82c1e52c7fd94dd558a096dbb1edbb77fc24f2de9","write"),
        Map.entry("13d6db8920fd37a1eaa0a8cb7aec3b396ac16e4e0971d776e9945131fa92de61","query"),
        Map.entry("13f3d50848188668ffadef8a27606705429739696bd51a423eed7231a26a28cf","query"),
        Map.entry("18156ca3818824a3c833d77526df80bc59f2039582d3fde8b569aeba992f691f","query"),
        Map.entry("1e46e2ce9775ef4edb0a275d29a7581361a2b5d85a1c923ab9cf34e6824f1125","write"),
        Map.entry("22baf9a94ae223c7c54970e116d373be199276ad2fd42be512a153d7c081078b","query"),
        Map.entry("2b3cf95d50a879517a25e9f8f20aefaf42c5ee3463925388b344f7ff5497aa47","query"),
        Map.entry("368df93b9af85122c9e718d6d420f4fd4dbcdbc5e462845533362e3dbcda47b3","query"),
        Map.entry("436f4d48e481c5b9564400f74c22a8905d544fbdbbc19df780aa6a85c2acb554","write"),
        Map.entry("4492bee238f891eb123b37c5cacc7ff6c54b8040cb4ef1c827b8648e0c64c652","query"),
        Map.entry("4558b1559f559c5c365b3f6a93cbcc1461fee1034c6aa9227d00b97db2e1f308","query"),
        Map.entry("47676129715b3fc1a90080701a3da5b0c56c75e1db17ce8903e425c02a310a37","query"),
        Map.entry("4975075cae7d4b06d33753910490d62a1d86c0e0861ad4c3bb2c2635b319b967","query"),
        Map.entry("52c4acf29a610c1f7a40a0475a117896a4a5f66a447e91db47e4872b1f7ffb78","query"),
        Map.entry("561bab3fe5aa65ec4bda6bde349f895945d25af6efab046b8f507caa6887b739","query"),
        Map.entry("590edb7d0ff543404f2602173af5a19c62511fe89e04fda64f9c2fb66bac193e","write"),
        Map.entry("5b09684a537fec2a904914e7701813e628b14be4254d271e9bb3e7965b04b73a","query"),
        Map.entry("5db8aef9fa976357e6fa24bab5edc6c702202650388c07650a105ba80d7ce23b","ddl"),
        Map.entry("5e846c8e878d32663df415d39d073210fb22bf61c9e306dd44f85da62161bea1","write"),
        Map.entry("5f4ef30b310adbc2cb7368a5a8966710ed427bd4821486eceb2504aea868a281","write"),
        Map.entry("6afeee80b93675f32a4c0bda1fdee226f59c1e92351f5afce579e652a5ee8171","query"),
        Map.entry("71006c00b9ec553d3f11c3debce5ccf43842cbf66707ee8a07711402f7dbb877","query"),
        Map.entry("72fcfac7fc11519b49072ebe8b1bf358a32352f28a21cea3ec118d5b88ae8673","query"),
        Map.entry("74bbe16a3393d0f5f9f0660a3a89e074415222880ef1a7d5c68cd42ad363807c","write"),
        Map.entry("7b090e29ca3232841513cdd0af8288e4228d1502d5e3424facb84d3c4b0eccd4","write"),
        Map.entry("8179fdd8eb9ce21a8c6d5fe96c878247365335b6f9dc880e020dadcad3019365","query"),
        Map.entry("86458950448b69e9e6020cc3e1978c869c60eb59bb528b0eac475f650925aecc","query"),
        Map.entry("8b57a71a64ad16ef517ae5e54c8d8b9b335f01c0b3f7e10bb5a2e11b834a77e2","query"),
        Map.entry("8e04f8cc1ee872c2b5b661262a73d1247a55b0449757ee795450b51babfec0f6","write"),
        Map.entry("92e25079e4204c178c1e30d58b3bec8f3201af14760eaa146b87b5266b13130a","query"),
        Map.entry("9adca01c0fecfc2d904570e4942f5f02ffd03b7777ac4634d6c3d3c48f54727f","query"),
        Map.entry("9c07aa5699223e4e10edb10ce2cc795dd88780f0742a4453faab72fcb2737cc0","write"),
        Map.entry("a3fb9b3e206eb17cd012fed773ddaef39f13ee5d536b418a24db8d2ffbb0ce1a","write"),
        Map.entry("a455b9ff989bf34ae9a5b3c4be72cda991d589aedb9dec439fa0d91e357f5ad3","query"),
        Map.entry("a7bef5cc91a800281606c004ba5d68a0539f4b7b8112e77c9682bf7f075f9ddc","write"),
        Map.entry("b239c4e36832abee5d98bd2b6048d32d27b6b63e8f1cba41512e2adcdef8c9a8","ddl"),
        Map.entry("bb349e4e17db0a0992aeba55fcad3344928f74b8a43e3913aee5a5900c2286ed","write"),
        Map.entry("c28fe8340d6f3047dafbe9f3b56ba5b8aed717e19ee2e4120b54a628d90ee107","write"),
        Map.entry("cbe3781f70cf1a5a5b25f34a850d752f8241ea070434f693ac469d513a371e30","query"),
        Map.entry("d85b74dfa6e945da2572060b981181858c21479540ffd91b3b1cdee6dca192b8","write"),
        Map.entry("ddb9683681973cadf65ea32641379fbf06cf4fa7646b1a92e46e398b97b3ecf5","query"),
        Map.entry("de029881887249aeef66376d3d52ad640054299b8957f2b7c9f92e7ce35b0fc5","write"),
        Map.entry("e1f064445dc9053e2fc34707cef33bdbe271395e52879801a3f7b49cd4344ea3","query"),
        Map.entry("eb0ad0955753ec6e8cf4b9d10a4161c5114711ad122582a8974f0c73e6402355","write"),
        Map.entry("f7adfff4f67e8ba529d13402176180e7b76d868b6440b3f2a99d8011da02d653","write"),
        Map.entry("f90a6a41a2b1d19ac997f2e482eee740e1c60023c4b8459864af9265133bd6b5","query"));
    private static final java.util.Set<String> IDS=MODES.keySet();
    private static final java.util.Set<String> DDL=java.util.Set.of("5db8aef9fa976357e6fa24bab5edc6c702202650388c07650a105ba80d7ce23b","b239c4e36832abee5d98bd2b6048d32d27b6b63e8f1cba41512e2adcdef8c9a8");
    static final String PROOF=
            "SELECT t.state,t.source_revision,t.attempt,t.not_before,t.lease_until,t.window_task_id,\n" +
            "  json_extract(t.metadata_json,'$.simulationWindow.start') AS start,\n" +
            "  json_extract(t.metadata_json,'$.simulationWindow.end') AS end,\n" +
            "  json_extract(t.metadata_json,'$.simulationWindow.skippedMs') AS skipped,\n" +
            "  json_extract(t.metadata_json,'$.simulationWindow.timeZone') AS zone,\n" +
            "  (SELECT count(*) FROM task_sources s WHERE s.world_id=t.world_id AND s.task_id=t.id) AS sources,\n" +
            "  (SELECT count(*) FROM task_result_memories s WHERE s.world_id=t.world_id AND s.task_id=t.id) AS memories,\n" +
            "  (SELECT count(*) FROM task_social_participants s WHERE s.world_id=t.world_id AND s.task_id=t.id) AS social,\n" +
            "  (SELECT count(*) FROM task_result_events e WHERE e.world_id=t.world_id AND e.task_id=t.id) AS events,\n" +
            "  (SELECT count(*) FROM task_result_events r JOIN world_events e ON e.world_id=r.world_id AND e.id=r.event_id\n" +
            "    WHERE r.world_id=t.world_id AND r.task_id=t.id AND e.status='committed' AND e.kind IN ('move','rest')\n" +
            "      AND e.visibility='private' AND e.causality='explicit' AND e.effective_at=json_extract(t.metadata_json,'$.simulationWindow.end')) AS verified\n" +
            "  FROM background_tasks t WHERE t.world_id=? AND t.kind='world' AND t.idempotency_key=?";

    private record Call(String json,CompletableFuture<String> answer){}
    private KanataP7NativeManualWindow(){}
    private static IllegalStateException refused(){return new IllegalStateException("P7_MANUAL_WINDOW_REFUSED");}
    private static void need(boolean ok){if(!ok)throw refused();}
    private static String ok(Object value)throws Exception{return new JSONObject().put("ok",true).put("value",value).toString();}
    private static void onMain(Runnable action)throws Exception{
        if(Looper.myLooper()==Looper.getMainLooper())throw refused();
        var task=new FutureTask<Void>(action,null);
        if(!new Handler(Looper.getMainLooper()).post(task))throw refused();
        try{task.get(30,TimeUnit.SECONDS);}catch(Exception e){task.cancel(false);throw e;}
    }
    record Expected(long from,long start,long end,long skipped,boolean due,boolean more){
        static Expected calculate(long from,long now,long catchUpHours){
            need(from>=0&&from<=MAX&&now>=0&&now<=MAX&&catchUpHours>=1&&catchUpHours<=24);
            long latest=(now/WINDOW)*WINDOW;
            if(now<=from||latest<=from)return new Expected(from,from,from,0,false,false);
            long start=Math.max(from,latest-Math.min(catchUpHours*3600000L,6*WINDOW));
            long end=Math.min((start/WINDOW+1)*WINDOW,latest);
            need(end>start&&end-start<=WINDOW);
            return new Expected(from,start,end,start-from,true,end<latest);
        }
        String key(){return "world-window-v1:"+(start/WINDOW)+":"+end;}
    }
    record Receipt(String world,long revision,long from,long watermark,int windows,int events,long skipped,boolean more){
        Map<String,Object> wire(){return Map.of("worldId",world,"worldRevision",revision,"from",from,"watermark",watermark,
                "windows",windows,"events",events,"skippedMs",skipped,"more",more);}
        @Override public String toString(){return "ManualWindowReceipt[redacted]";}
    }
    private static long integer(Cursor row,int column){need(row.getType(column)==Cursor.FIELD_TYPE_INTEGER);return row.getLong(column);}
    private static long number(JSONObject value,String key,long min,long max)throws Exception{
        Object raw=value.get(key);need(raw instanceof Number);Number n=(Number)raw;long v=n.longValue();
        need(n.doubleValue()==(double)v&&v>=min&&v<=max);return v;
    }
    private static String checkedProof(JSONObject catalog)throws Exception{
        var entry=catalog.getJSONObject("statements").getJSONObject(KanataDurableTxControl.sha256Hex(PROOF.getBytes(StandardCharsets.UTF_8)));
        need("business".equals(entry.getString("phase"))&&"query".equals(entry.getString("mode"))
            &&entry.getInt("arity")==2&&PROOF.equals(entry.getString("sql")));return PROOF;
    }
    private static int verifyWindow(SQLiteDatabase db,JSONObject catalog,String world,long revision,String zone,Expected expected,boolean committed)throws Exception{
        need(expected.due());
        try(var row=db.rawQuery(checkedProof(catalog),new Object[]{world,expected.key()})){
            if(!committed){need(!row.moveToFirst());return 0;}
            need(row.moveToFirst()&&"succeeded".equals(row.getString(0))&&integer(row,1)==revision&&integer(row,2)==1
                &&integer(row,3)==expected.start()&&integer(row,4)==0&&row.isNull(5)&&integer(row,6)==expected.start()
                &&integer(row,7)==expected.end()&&integer(row,8)==expected.skipped()&&zone.equals(row.getString(9))
                &&integer(row,10)==0&&integer(row,11)==0&&integer(row,12)==0);
            long count=integer(row,13);need(count>=0&&count<=16&&integer(row,14)==count&&!row.moveToNext());return (int)count;
        }
    }
    private static Receipt verify(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,
            KanataP7NativeWorldPolicy.Projection before,Expected expected,JSONObject receipt,int writes)throws Exception{
        var w=before.world();guard.check();
        var after=KanataP7NativeWorldPolicy.read(KanataP7NativeWorldPolicySql.bind(db,catalog,guard),guard::check,w.id());
        need(before.policyRevision()==after.policyRevision()&&before.persisted()==after.persisted()&&before.fields().equals(after.fields()));
        var expectedWorld=new KanataP7NativeActivityControl.World(w.id(),w.revision(),w.timeZone(),expected.end(),w.autonomy(),w.proactive(),w.notifications());
        need(expectedWorld.equals(after.world()));
        int events=expected.due()?verifyWindow(db,catalog,w.id(),w.revision(),w.timeZone(),expected,true):0;
        int windows=expected.due()?1:0;
        need((expected.due()?writes>0:writes==0)&&receipt.length()==8&&w.id().equals(receipt.getString("worldId"))
            &&number(receipt,"worldRevision",1,MAX)==w.revision()&&number(receipt,"from",0,MAX)==expected.from()
            &&number(receipt,"watermark",0,MAX)==expected.end()&&number(receipt,"windows",0,1)==windows
            &&number(receipt,"events",0,16)==events&&number(receipt,"skippedMs",0,MAX)==expected.skipped()
            &&receipt.get("more") instanceof Boolean more&&more==expected.more());
        guard.check();return new Receipt(w.id(),w.revision(),expected.from(),expected.end(),windows,events,expected.skipped(),expected.more());
    }
    private static Receipt commitPinned(Context context,SQLiteDatabase db,JSONObject catalog,
            KanataP7NativeTurnWrite.Guard guard,KanataP7NativeChatCommand.Request request)throws Exception{
        need((BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL||KanataP7NativeChatPlugin.productBuild(context))&&context!=null&&"com.yubin.formyself".equals(context.getPackageName())
            &&request!=null&&request.kind()==KanataP7NativeChatCommand.Kind.ADVANCE_MANUAL_WINDOW&&request.conversationId()==null
            &&request.cursor()==null&&request.payload()==null&&request.expectedRevision()>=1&&!db.isReadOnly()&&db.inTransaction());
        guard.check();
        var before=KanataP7NativeWorldPolicy.read(KanataP7NativeWorldPolicySql.bind(db,catalog,guard),guard::check,request.worldId());
        var w=before.world();need(request.text()!=null&&w.revision()==request.expectedRevision()&&w.watermark()==Long.parseLong(request.text())&&w.autonomy());
        long now=System.currentTimeMillis();var expected=Expected.calculate(w.watermark(),now,before.fields().catchup());
        if(expected.due())verifyWindow(db,catalog,w.id(),w.revision(),w.timeZone(),expected,false);
        String script;try(var in=context.getAssets().open("kanata-sqlite-native-manual-window.js")){script=new String(in.readAllBytes(),StandardCharsets.UTF_8);}
        try(var in=context.getAssets().open("kanata-sqlite-native-manual-window-statements.json")){
            var allow=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));need(allow.length()==MODES.size());
            for(var entry:MODES.entrySet()){
                need(entry.getValue().equals(allow.getString(entry.getKey())));
                var statement=catalog.getJSONObject("statements").getJSONObject(entry.getKey());
                need("business".equals(statement.getString("phase"))&&entry.getValue().equals(statement.getString("mode"))
                    &&entry.getKey().equals(KanataDurableTxControl.sha256Hex(statement.getString("sql").getBytes(StandardCharsets.UTF_8))));
            }
        }
        need(script.length()<=MAX_CHARS);
        var scope=new JSONObject().put("key",java.util.UUID.randomUUID().toString()).put("now",now)
            .put("request",new JSONObject().put("worldId",w.id()).put("worldRevision",w.revision()).put("watermark",w.watermark()));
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
                web.addJavascriptInterface(bridge,"P7ManualWindow");
                web.loadDataWithBaseURL("https://p7-manual-window.invalid/",
                    "<!doctype html><meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; script-src 'unsafe-inline'\"><script>"
                    +script.replace("</script","<\\/script")+"</script>","text/html","UTF-8",null);
            });
            boolean issued=false;int calls=0,writes=0;
            while(SystemClock.elapsedRealtime()<deadline){
                guard.check();Call call=bridge.queue.poll(200,TimeUnit.MILLISECONDS);if(call==null)continue;
                try{
                    need(++calls<=10000);var req=new JSONObject(call.json());String op=req.getString("op");
                    if("scope".equals(op)&&!issued&&req.length()==1){issued=true;call.answer().complete(ok(scope));continue;}
                    need(issued);
                    if("current".equals(op)&&req.length()==1){guard.check();call.answer().complete(ok(JSONObject.NULL));}
                    else if(("query".equals(op)||"execute".equals(op))&&req.length()==3){
                        String id=req.getString("id");need(IDS.contains(id));guard.check();Object result;
                        if("query".equals(op))result=query(db,catalog,id,req.getJSONArray("args"));
                        else{writes++;result=new JSONObject().put("affectedRows",execute(db,catalog,id,req.getJSONArray("args")));}
                        guard.check();call.answer().complete(ok(result));
                    }else if("finish".equals(op)&&req.length()==2){
                        var receipt=verify(db,catalog,guard,before,expected,req.getJSONObject("receipt"),writes);
                        guard.check();call.answer().complete(ok(JSONObject.NULL));return receipt;
                    }else throw refused();
                }catch(Exception e){call.answer().complete(REFUSED);throw refused();}
            }
            throw refused();
        }finally{
            bridge.open.set(false);for(Call pending;(pending=bridge.queue.poll())!=null;)pending.answer().complete(REFUSED);
            onMain(()->{WebView web=view.getAndSet(null);if(web!=null){web.removeJavascriptInterface("P7ManualWindow");web.stopLoading();web.destroy();}});
        }
    }
    static final class Write implements KanataP7NativeScopedWrite{
        private final KanataP7NativeChatCommand.Request request;private final java.util.function.BooleanSupplier current;
        private Receipt receipt;
        Write(KanataP7NativeChatCommand.Request request,java.util.function.BooleanSupplier current){
            need(request!=null&&request.kind()==KanataP7NativeChatCommand.Kind.ADVANCE_MANUAL_WINDOW&&current!=null);this.request=request;this.current=current;
        }
        @Override public java.util.function.BooleanSupplier current(){return current;}
        @Override public void record(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
            need(receipt==null&&current.getAsBoolean());receipt=commitPinned(context,db,catalog,guard,request);
        }
        Receipt receipt(){need(receipt!=null);return receipt;}
    }
    /** Instrumentation-only history setup for the exact disposable seeded
     * ordinary fixture. There is deliberately no renderer command for this.
     * It never accepts a clock or target watermark, and refuses populated data. */
    static final class FixtureSeed implements KanataP7NativeScopedWrite{
        private static final String ADVANCE="UPDATE worlds SET last_simulated_at=? WHERE id=? AND revision=? AND last_simulated_at=?\n"
                +"  AND autonomy_enabled=1 AND coalesce(archived,0)=0";
        private final String world,actor,schedule;
        private long anchor=-1;
        FixtureSeed(String world,String actor,String schedule){
            need(world!=null&&world.matches("world-[0-9a-f]{32}")&&actor!=null&&actor.matches("instance-[0-9a-f]{32}")
                &&schedule!=null&&schedule.matches("[0-9a-f-]{36}"));this.world=world;this.actor=actor;this.schedule=schedule;
        }
        @Override public java.util.function.BooleanSupplier current(){return ()->true;}
        @Override public void record(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
            need(BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL&&context!=null&&"com.yubin.formyself".equals(context.getPackageName())
                &&anchor<0&&!db.isReadOnly()&&db.inTransaction());
            guard.check();var policy=KanataP7NativeWorldPolicy.read(KanataP7NativeWorldPolicySql.bind(db,catalog,guard),guard::check,world);
            var w=policy.world();need(w.revision()==9&&w.autonomy()&&!w.proactive()&&w.notifications()&&policy.policyRevision()==2
                &&policy.fields().equals(new KanataP7NativeWorldPolicy.Fields(2,6,"standard",1300,420,"group")));
            var scoped=KanataP7NativeActivityControl.read(KanataP7NativeActivitySql.bind(db,catalog),guard::check,world,actor);
            need(scoped.actor().revision()==2&&scoped.actor().autonomy()&&scoped.actor().proactive());
            for(String table:new String[]{"messages","background_tasks","usage_events","life_grants","world_events"}){
                guard.check();try(var row=db.rawQuery("SELECT count(*) FROM "+table,new Object[]{})){
                    need(row.moveToFirst()&&integer(row,0)==0&&!row.moveToNext());
                }
            }
            try(var row=db.rawQuery("SELECT count(*) FROM worlds",new Object[]{})){need(row.moveToFirst()&&integer(row,0)==1&&!row.moveToNext());}
            try(var row=db.rawQuery("SELECT count(*) FROM character_instances WHERE world_id=?",new Object[]{world})){need(row.moveToFirst()&&integer(row,0)==5&&!row.moveToNext());}
            try(var row=db.rawQuery("SELECT revision,start_minute,end_minute,location,activity,resting FROM virtual_schedules WHERE world_id=? AND instance_id=? AND id=?",
                new Object[]{world,actor,schedule})){
                need(row.moveToFirst()&&integer(row,0)==3&&integer(row,1)==0&&integer(row,2)==1440
                  &&"合成补算地点".equals(row.getString(3))&&"合成补算活动".equals(row.getString(4))&&integer(row,5)==1&&!row.moveToNext());
            }
            try(var row=db.rawQuery("SELECT count(*) FROM virtual_schedule_days WHERE world_id=? AND schedule_id=?",new Object[]{world,schedule})){need(row.moveToFirst()&&integer(row,0)==7&&!row.moveToNext());}
            long proposed=(System.currentTimeMillis()/WINDOW)*WINDOW-24*WINDOW;need(proposed>=0&&proposed<w.watermark());
            var entry=catalog.getJSONObject("statements").getJSONObject(KanataDurableTxControl.sha256Hex(ADVANCE.getBytes(StandardCharsets.UTF_8)));
            need("business".equals(entry.getString("phase"))&&"write".equals(entry.getString("mode"))&&ADVANCE.equals(entry.getString("sql"))&&entry.getInt("arity")==4);
            guard.check();try(var stmt=db.compileStatement(ADVANCE)){
                stmt.bindLong(1,proposed);stmt.bindString(2,world);stmt.bindLong(3,w.revision());stmt.bindLong(4,w.watermark());need(stmt.executeUpdateDelete()==1);
            }
            var after=KanataP7NativeActivityControl.read(KanataP7NativeActivitySql.bind(db,catalog),guard::check,world,actor);
            need(after.world().watermark()==proposed&&after.world().revision()==w.revision()&&after.actor().equals(scoped.actor()));
            guard.check();anchor=proposed;
        }
        long anchor(){need(anchor>=0);return anchor;}
    }
    private static JSONArray query(SQLiteDatabase db,JSONObject catalog,String id,JSONArray parameters) throws Exception {
        if((!db.isReadOnly() && !db.inTransaction()) || !"query".equals(MODES.get(id)) || !id.matches("[0-9a-f]{64}") || parameters.length()>128)throw refused();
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
        if(!mode.equals(MODES.get(id)))throw refused();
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
