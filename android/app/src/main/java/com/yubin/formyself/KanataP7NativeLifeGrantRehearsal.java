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

/** Signed disposable permission proof. No actual life-data reader or model.
 * Only the ordinary test worker owns the authenticated transaction. */
final class KanataP7NativeLifeGrantRehearsal {
    private static final int MAX_CHARS=2*1024*1024;
    private static final String REFUSED="{\"ok\":false}";
    private static final String BODY="P7 合成生活资料，不读取真实隐私";
    private static final java.util.Set<String> IDS=java.util.Set.of(
        "0d6617bcedb4e1ce7f1af136705675ab049b12fae0c754dcbd447141142c5d08",
        "0da0a9b85e22c59eb1aefc9d92076ee2d37615958287bb8246acd5e9b35bc2a2",
        "112acbecdf311a7d8f1c82f7805b4c81814fa336ecbb1fe0488838dad0d86a55",
        "167248d5fc75e2519c0da3222c3ec3188b0ca71281c18e201743d676e8718b07",
        "1900ce967d56fca602b63c23f4b2a7899509c7b96d5269083dd58fdcc3a08b1a",
        "245249a04aee7507075cee2817b2eaed77228f0063fcc2094218658fe7ee5f59",
        "2cd9da0e21e328be1cc099a6e4fbb1cc71cd72ab9c70c4115881e5822ada1110",
        "334733e883fe7ea90cf13ac6926ca71d42d7c47e7f04383a01442d0bddb8cce2",
        "4ab614ab656d8d4f07307350c4515de407a40892b86ff854e5ff46d81289aabe",
        "4cd559c35e72e31a5553b7a9238a7ae93da73a75a634166fd9c787e1673cf329",
        "4f90bfc43a5d0c9d7c338dae5204187a8d353b8a6586f046d725e7699a85854d",
        "642d99038e3cd19179a91c310ea6d74f1125d79e684fd52f45cf9b945cbd42d0",
        "6533de6047b80b55cbb3b6e329bbaed97dc825dfff51546538f70aea28df7c99",
        "6c3ee703142207e0abfe8e1060e706d3ffba459fc36240ff827e3271fb00a8a8",
        "6cde042516097475b92c71c5970e900f9aaeceb6d1839dfae2dd34d4953d7bdf",
        "7b2b4aa70fd9cf8fc3ef0ebc211e925578c2f6318070bd5c722c7ce00847e524",
        "8179fdd8eb9ce21a8c6d5fe96c878247365335b6f9dc880e020dadcad3019365",
        "86a76c6d0fce2d853cfc85b339ecaf8305c1f6f26f9414367927019fc51c505c",
        "9d8a906953c922f9b65db820f887f8b94ba21f5485ae0ad5102a97145e481c85",
        "a2d73f642ca45b11d3a706dde3f8a6f39a0c4257bb4ad806aae8a83edfd4eb6a",
        "a3eb317ca856619e91b13182baafddf0f862ca5f132829db7719bb3bf50002f0",
        "a8d7ed8bd0ded5493bcf61f6899a87fe997201c5a9927a6fceaf611413043613",
        "ac19d3f9ff2653c4f618cc30707b07296ca5e6f0ec8218244ab00f3a5d305609",
        "be55f6b6d0a60c8db8c31276b7ffed543cbe6073dd9bf7881d12a59b570b2d21",
        "cbe3781f70cf1a5a5b25f34a850d752f8241ea070434f693ac469d513a371e30",
        "d06a7f9f77d076ab0bd75fee0f6a24920823df86c5d8b12da4c357cdc06dc28b",
        "d37b9152de92ad23a47d9de067e679e800797665423fd54bf604ba04ca6f6abe",
        "dab7b6dfdfcb9fe8f4fe2e56d1a58c8774c05a1f67cf29375a34fd2427f446f6",
        "dffd2152aee708b279f68ee792b8e7f2ba48684dbca2cacc043c3ddd9e4aae1a",
        "e16e06042f5429bf895d5dd1c3879203dc20fd316e36e762fa3adec9a67ad2af",
        "e1f064445dc9053e2fc34707cef33bdbe271395e52879801a3f7b49cd4344ea3",
        "eb0ad0955753ec6e8cf4b9d10a4161c5114711ad122582a8974f0c73e6402355",
        "f0ac9119b769561de77fa85b3ba2393f0ed4310a74f649fb1563e9d68216683c",
        "fe2f04b44650c2bf3f92e1045696a2ef12575f8d0910bacf4117a69cb4fb6fb3");
    enum Stage{GRANT,REVOKE,ADDITIONAL,RECURRING,AGGREGATE}
    private record Call(String json,CompletableFuture<String> answer){}
    record Participants(String a,String b,String otherWorld,String otherActor){}
    record Receipt(String grantId,long grantRevision,long roleRevision,String copyId){}
    record Request(Stage stage,String worldId,String groupId,String otherSource,String firstMemoryId,String secondMemoryId,String copyId){
        Request(Stage stage,String worldId,String groupId,String otherSource,String firstMemoryId,String secondMemoryId){
            this(stage,worldId,groupId,otherSource,firstMemoryId,secondMemoryId,null);
        }
        Request{
            for(String id:new String[]{worldId,groupId,otherSource,firstMemoryId,secondMemoryId})
                if(id==null||!id.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,119}"))throw refused();
            if(stage==null||!firstMemoryId.matches("p7-life-first-[0-9a-f-]{36}")
                    ||!secondMemoryId.matches("p7-life-second-[0-9a-f-]{36}")
                    ||((stage==Stage.ADDITIONAL||stage==Stage.RECURRING||stage==Stage.AGGREGATE)?(copyId==null||!copyId.matches("life-grant-[0-9a-f-]{36}-[0-9]+")):copyId!=null))throw refused();
        }
        @Override public String toString(){return "P7LifeGrantRequest[redacted]";}
    }
    private KanataP7NativeLifeGrantRehearsal(){}
    private static IllegalStateException refused(){return new IllegalStateException("P7_LIFE_GRANT_NATIVE_REFUSED");}
    private static String ok(Object value)throws Exception{return new JSONObject().put("ok",true).put("value",value).toString();}
    private static void onMain(Runnable action)throws Exception{
        if(Looper.myLooper()==Looper.getMainLooper())throw refused();
        var task=new FutureTask<Void>(action,null);
        if(!new Handler(Looper.getMainLooper()).post(task))throw refused();
        try{task.get(30,TimeUnit.SECONDS);}catch(Exception e){task.cancel(false);throw e;}
    }
    static Participants participants(SQLiteDatabase db,Request request)throws Exception{
        var actors=new java.util.ArrayList<String>();
        try(var row=db.rawQuery("SELECT p.participant_id FROM conversation_participants p JOIN conversations c ON c.world_id=p.world_id AND c.id=p.conversation_id JOIN character_instances i ON i.world_id=p.world_id AND i.id=p.participant_id JOIN worlds w ON w.id=p.world_id JOIN world_identities wi ON wi.world_id=w.id AND wi.id=w.identity_id JOIN dataset_metadata d ON d.singleton=1 AND d.user_id=wi.user_id WHERE p.world_id=? AND p.conversation_id=? AND p.kind='character' AND c.type='group' AND coalesce(w.archived,0)=0 ORDER BY p.participant_id",
                new Object[]{request.worldId(),request.groupId()})){
            while(row.moveToNext()){
                String id=row.getString(0);
                if(id==null||!id.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,119}")||actors.size()>=2||actors.contains(id))throw refused();
                actors.add(id);
            }
        }
        if(actors.size()!=2)throw refused();
        try(var row=db.rawQuery("SELECT m.world_id,p.participant_id FROM messages m JOIN conversations c ON c.world_id=m.world_id AND c.id=m.conversation_id JOIN conversation_participants p ON p.world_id=c.world_id AND p.conversation_id=c.id JOIN character_instances i ON i.world_id=p.world_id AND i.id=p.participant_id JOIN worlds w ON w.id=m.world_id JOIN world_identities wi ON wi.world_id=w.id AND wi.id=w.identity_id JOIN dataset_metadata d ON d.singleton=1 AND d.user_id=wi.user_id WHERE m.id=? AND m.world_id<>? AND c.type='private' AND p.kind='character' AND coalesce(w.archived,0)=0",
                new Object[]{request.otherSource(),request.worldId()})){
            if(!row.moveToFirst())throw refused();
            String world=row.getString(0),actor=row.getString(1);
            if(world==null||actor==null||!world.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,119}")||!actor.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,119}")
                    ||actors.contains(actor)||row.moveToNext())throw refused();
            return new Participants(actors.get(0),actors.get(1),world,actor);
        }
    }
    // Unrelated rows are fixed in this signed synthetic fixture. Exclude only
    // the two selected TODO grants, explicitly named proof memories and the
    // binding scopes under test. Never expose the underlying row contents.
    static String unchangedDigest(SQLiteDatabase db,Request request,Participants p)throws Exception{
        var md=java.security.MessageDigest.getInstance("SHA-256");int units=0,rows=0;
        String memoryPredicate=" WHERE (world_id<>? OR memory_key NOT LIKE 'p7-life-proof:%')";
        boolean aggregate=request.stage()==Stage.AGGREGATE;
        boolean recurring=request.stage()==Stage.RECURRING||aggregate;
        boolean additional=request.stage()==Stage.ADDITIONAL||recurring;
        String lifeGrants=aggregate?
            "SELECT * FROM life_grants WHERE NOT((world_id=? AND instance_id=? AND module_id='home') OR (world_id=? AND instance_id=? AND module_id IN ('reports','todo'))) ORDER BY world_id,id":
            "SELECT * FROM life_grants WHERE NOT(world_id=? AND "+(additional?
            (recurring?"(module_id='schedule' AND instance_id=?)":"(module_id IN ('mood','savings') AND instance_id=?)"):"((module_id='todo' AND instance_id IN (?,?)) OR (module_id='weight' AND instance_id=?))")+") ORDER BY world_id,id";
        for(String sql:new String[]{"SELECT * FROM messages ORDER BY world_id,id",
                "SELECT * FROM usage_events ORDER BY world_id,id","SELECT * FROM worlds ORDER BY id",
                "SELECT * FROM character_instances ORDER BY world_id,id","SELECT * FROM world_events ORDER BY world_id,id",
                "SELECT * FROM world_effects ORDER BY world_id,id","SELECT * FROM background_tasks ORDER BY world_id,id",
                lifeGrants,
                "SELECT * FROM memories"+(additional?"":memoryPredicate)+" ORDER BY world_id,id",
                "SELECT * FROM role_bindings WHERE scope NOT IN ("+(additional?(aggregate?"'reports'":recurring?"'schedule'":"'mood','savings'"):"'global','todo','mood','reports','home','weight','savings'")+") ORDER BY scope"}){
            md.update(sql.getBytes(StandardCharsets.UTF_8));
            Object[] args=sql.startsWith("SELECT * FROM life_grants")?(aggregate?new Object[]{request.worldId(),p.a(),p.otherWorld(),p.otherActor()}:
                    additional?new Object[]{request.worldId(),p.a()}:new Object[]{request.worldId(),p.a(),p.b(),p.a()}):
                    sql.contains("?")?new Object[]{request.worldId()}:new Object[0];
            try(var c=db.rawQuery(sql,args)){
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
    private static long roleRevision(SQLiteDatabase db)throws Exception{
        try(var c=db.rawQuery("SELECT revision FROM role_binding_state WHERE singleton=1",new Object[0])){
            if(!c.moveToFirst())return 0;
            long value=c.getLong(0);if(c.moveToNext())throw refused();return value;
        }
    }
    private static void assertBinding(SQLiteDatabase db,String scope,String world,String actor,boolean present)throws Exception{
        try(var c=db.rawQuery("SELECT world_id,instance_id FROM role_bindings WHERE scope=?",new Object[]{scope})){
            if(!present){if(c.moveToFirst())throw refused();return;}
            if(!c.moveToFirst()||!java.util.Objects.equals(world,c.getString(0))||
                    !java.util.Objects.equals(actor,c.getString(1))||c.moveToNext())throw refused();
        }
    }
    private static void assertOnlyReadGrant(SQLiteDatabase db,String world,String actor,String module)throws Exception{
        try(var c=db.rawQuery("SELECT can_read,can_remember,can_share FROM life_grants WHERE world_id=? AND instance_id=? AND module_id=?",
                new Object[]{world,actor,module})){
            if(!c.moveToFirst()||c.getInt(0)!=1||c.getInt(1)!=0||c.getInt(2)!=0||c.moveToNext())throw refused();
        }
    }
    private record Grant(String id,long revision,boolean read,boolean remember,boolean share){}
    private static Grant grant(SQLiteDatabase db,String world,String actor)throws Exception{
        try(var c=db.rawQuery("SELECT id,revision,can_read,can_remember,can_share FROM life_grants WHERE world_id=? AND instance_id=? AND module_id='todo'",
                new Object[]{world,actor})){
            if(!c.moveToFirst())throw refused();var grant=new Grant(c.getString(0),c.getLong(1),c.getInt(2)==1,c.getInt(3)==1,c.getInt(4)==1);
            if(c.moveToNext())throw refused();return grant;
        }
    }
    private static void memory(SQLiteDatabase db,String world,String id,String owner,String keyId,String state,long revision)throws Exception{
        try(var c=db.rawQuery("SELECT content,owner_id,memory_key,status,revision,layer,visibility FROM memories WHERE world_id=? AND id=?",new Object[]{world,id})){
            if(!c.moveToFirst()||!BODY.equals(c.getString(0))||!owner.equals(c.getString(1))||!("p7-life-proof:"+keyId).equals(c.getString(2))
                    ||!state.equals(c.getString(3))||revision!=c.getLong(4)||!"L2".equals(c.getString(5))||!"private".equals(c.getString(6))||c.moveToNext())throw refused();
        }
    }
    private static void lifeTags(SQLiteDatabase db,String world,String id,Grant origin,String a,long revision,Grant peer,String b)throws Exception{
        int seen=0;int origins=0,receivers=0;
        try(var c=db.rawQuery("SELECT grant_id,grant_revision,instance_id,module_id,fingerprint FROM memory_life_sources WHERE world_id=? AND memory_id=?",
                new Object[]{world,id})){
            while(c.moveToNext()){
                if(!"todo".equals(c.getString(3))||!"a".repeat(64).equals(c.getString(4)))throw refused();
                seen++;
                if(origin.id().equals(c.getString(0))&&a.equals(c.getString(2))&&revision==c.getLong(1))origins++;
                else if(peer!=null&&peer.id().equals(c.getString(0))&&b.equals(c.getString(2))&&peer.revision()==c.getLong(1))receivers++;
                else throw refused();
            }
        }
        if(origins!=1||receivers!=(peer==null?0:1)||seen!=(peer==null?1:2))throw refused();
    }
    static Receipt verifyProof(SQLiteDatabase db,Request input,Participants p,String copyId)throws Exception{
        boolean aggregate=input.stage()==Stage.AGGREGATE;
        boolean recurring=input.stage()==Stage.RECURRING||aggregate;
        boolean additional=input.stage()==Stage.ADDITIONAL||recurring;
        boolean revoked=input.stage()!=Stage.GRANT;
        var origin=grant(db,input.worldId(),p.a());var peer=grant(db,input.worldId(),p.b());
        if(origin.read()==revoked||!origin.remember()||origin.share()!=revoked||!peer.read()||!peer.remember()||!peer.share())throw refused();
        long role=roleRevision(db);
        if(role<5||origin.revision()<3)throw refused();
        assertBinding(db,"global",input.worldId(),p.a(),true);assertBinding(db,"todo",input.worldId(),p.b(),true);
        assertBinding(db,"mood",additional?input.worldId():p.otherWorld(),additional?p.a():p.otherActor(),true);assertBinding(db,"reports",aggregate?p.otherWorld():null,aggregate?p.otherActor():null,true);assertBinding(db,"home",null,null,false);
        assertBinding(db,"weight",input.worldId(),p.a(),true);assertBinding(db,"savings",additional?input.worldId():null,additional?p.a():null,true);
        if(recurring)assertBinding(db,"schedule",input.worldId(),p.a(),true);
        if(aggregate){
            assertOnlyReadGrant(db,input.worldId(),p.a(),"home");
            assertOnlyReadGrant(db,p.otherWorld(),p.otherActor(),"reports");
            try(var c=db.rawQuery("SELECT can_read FROM life_grants WHERE world_id=? AND instance_id=? AND module_id='todo'",
                    new Object[]{p.otherWorld(),p.otherActor()})){
                if(!c.moveToFirst()||c.getInt(0)!=1||c.moveToNext())throw refused();
            }
            for(String module:java.util.List.of("mood","weight","savings","schedule")){
                try(var c=db.rawQuery("SELECT can_read FROM life_grants WHERE world_id=? AND instance_id=? AND module_id=?",
                        new Object[]{p.otherWorld(),p.otherActor(),module})){
                    if(c.moveToFirst()&&(c.getInt(0)!=0||c.moveToNext()))throw refused();
                }
            }
        }
        if(additional){
            if(!java.util.Objects.equals(input.copyId(),copyId))throw refused();
            for(String module:recurring?java.util.List.of("mood","savings","schedule"):java.util.List.of("mood","savings")){
                try(var c=db.rawQuery("SELECT can_read,can_remember,can_share FROM life_grants WHERE world_id=? AND instance_id=? AND module_id=?",
                        new Object[]{input.worldId(),p.a(),module})){
                    if(!c.moveToFirst()||c.getInt(0)!=1||c.getInt(1)!=0||c.getInt(2)!=0||c.moveToNext())throw refused();
                }
            }
        }
        try(var c=db.rawQuery("SELECT can_read,can_remember,can_share FROM life_grants WHERE world_id=? AND instance_id=? AND module_id='weight'",
                new Object[]{input.worldId(),p.a()})){
            if(!c.moveToFirst()||c.getInt(0)!=1||c.getInt(1)!=0||c.getInt(2)!=0||c.moveToNext())throw refused();
        }
        memory(db,input.worldId(),input.firstMemoryId(),p.a(),input.firstMemoryId(),revoked?"stale":"active",revoked?3:1);
        lifeTags(db,input.worldId(),input.firstMemoryId(),origin,p.a(),origin.revision()-(revoked?2:0),null,null);
        if(revoked){
            if(copyId==null||!copyId.matches("life-grant-[0-9a-f-]{36}-[0-9]+"))throw refused();
            memory(db,input.worldId(),input.secondMemoryId(),p.a(),input.secondMemoryId(),"stale",2);
            memory(db,input.worldId(),copyId,p.b(),input.secondMemoryId(),"stale",2);
            lifeTags(db,input.worldId(),input.secondMemoryId(),origin,p.a(),origin.revision()-1,null,null);
            lifeTags(db,input.worldId(),copyId,origin,p.a(),origin.revision()-1,peer,p.b());
            try(var c=db.rawQuery("SELECT target_memory_id FROM memory_links WHERE world_id=? AND memory_id=? AND kind='shared'",new Object[]{input.worldId(),copyId})){
                if(!c.moveToFirst()||!input.secondMemoryId().equals(c.getString(0))||c.moveToNext())throw refused();
            }
        }else{
            if(copyId!=null)throw refused();
            try(var c=db.rawQuery("SELECT count(*) FROM memories WHERE world_id=? AND memory_key LIKE 'p7-life-proof:%'",new Object[]{input.worldId()})){
                if(!c.moveToFirst()||c.getLong(0)!=1||c.moveToNext())throw refused();
            }
        }
        return new Receipt(origin.id(),origin.revision(),role,copyId);
    }
    static Receipt commitPinned(Context host,Context assets,SQLiteDatabase db,JSONObject catalog,
            KanataP7NativeTurnWrite.Guard guard,Request input)throws Exception{
        if(!BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL||input==null||db.isReadOnly()||!db.inTransaction())throw refused();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(host,assets);
        guard.check();var participants=participants(db,input);
        String original=unchangedDigest(db,input,participants);long priorRole=roleRevision(db);
        boolean start=input.stage()==Stage.GRANT;
        Receipt prior=null;
        if(start){
            try(var c=db.rawQuery("SELECT count(*) FROM memories WHERE world_id=? AND memory_key LIKE 'p7-life-proof:%'",new Object[]{input.worldId()})){
                if(!c.moveToFirst()||c.getLong(0)!=0||c.moveToNext())throw refused();
            }
        }else{
            boolean aggregate=input.stage()==Stage.AGGREGATE;
        boolean recurring=input.stage()==Stage.RECURRING||aggregate;
        boolean additional=input.stage()==Stage.ADDITIONAL||recurring;
            prior=verifyProof(db,new Request(aggregate?Stage.RECURRING:recurring?Stage.ADDITIONAL:additional?Stage.REVOKE:Stage.GRANT,input.worldId(),input.groupId(),input.otherSource(),input.firstMemoryId(),input.secondMemoryId(),recurring?input.copyId():null),participants,additional?input.copyId():null);
        }
        String script;
        try(var in=host.getAssets().open("kanata-sqlite-native-life-grant.js")){
            script=new String(in.readAllBytes(),StandardCharsets.UTF_8);
        }
        try(var in=host.getAssets().open("kanata-sqlite-native-life-grant-statements.json")){
            var allow=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
            var actual=new java.util.HashSet<String>();
            var keys=allow.keys();while(keys.hasNext())actual.add(keys.next());
            if(!actual.equals(IDS))throw refused();
            for(String id:IDS){
                var entry=catalog.getJSONObject("statements").getJSONObject(id);
                String mode=allow.getString(id);
                if(!"business".equals(entry.getString("phase"))||!mode.equals(entry.getString("mode"))
                        ||(!"query".equals(mode)&&!"write".equals(mode)))throw refused();
            }
        }
        if(script.length()>MAX_CHARS)throw refused();
        var request=new JSONObject().put("worldId",input.worldId()).put("actorA",participants.a()).put("actorB",participants.b())
                .put("otherWorldId",participants.otherWorld()).put("otherActor",participants.otherActor())
                .put("stage",input.stage().name().toLowerCase(java.util.Locale.ROOT)).put("firstMemoryId",input.firstMemoryId()).put("secondMemoryId",input.secondMemoryId());
        if(input.stage()==Stage.ADDITIONAL||input.stage()==Stage.RECURRING||input.stage()==Stage.AGGREGATE)request.put("copyId",input.copyId());
        var scope=new JSONObject().put("mode","life-grant-fixture")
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
                web.addJavascriptInterface(bridge,"P7LifeGrantFixture");
                web.loadDataWithBaseURL("https://p7-life-grant.invalid/",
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
                        var receipt=verifyReceipt(db,input,participants,req.getJSONObject("receipt"),original,priorRole,prior);
                        guard.check();call.answer().complete(ok(JSONObject.NULL));return receipt;
                    }else throw refused();
                }catch(Exception e){call.answer().complete(REFUSED);throw refused();}
            }
            throw new IllegalStateException("P7_LIFE_GRANT_NATIVE_TIMEOUT");
        }finally{
            bridge.open.set(false);
            for(Call pending;(pending=bridge.queue.poll())!=null;)pending.answer().complete(REFUSED);
            onMain(()->{WebView web=view.getAndSet(null);if(web!=null){
                web.removeJavascriptInterface("P7LifeGrantFixture");web.stopLoading();web.destroy();
            }});
        }
    }
    private static Receipt verifyReceipt(SQLiteDatabase db,Request input,Participants p,
            JSONObject receipt,String original,long priorRole,Receipt prior)throws Exception{
        boolean aggregate=input.stage()==Stage.AGGREGATE;
        boolean recurring=input.stage()==Stage.RECURRING||aggregate;
        boolean additional=input.stage()==Stage.ADDITIONAL||recurring;
        boolean revoke=input.stage()!=Stage.GRANT;
        if(receipt.length()!=12||!input.worldId().equals(receipt.getString("worldId"))
                ||!input.stage().name().toLowerCase(java.util.Locale.ROOT).equals(receipt.getString("stage"))||!input.firstMemoryId().equals(receipt.getString("firstMemoryId"))
                ||!input.secondMemoryId().equals(receipt.getString("secondMemoryId"))||receipt.getBoolean("read")==revoke
                ||!receipt.getBoolean("remember")||receipt.getBoolean("share")!=revoke||!receipt.getBoolean("permissionChecks"))throw refused();
        String copy=receipt.isNull("copyId")?null:receipt.getString("copyId");
        var actual=verifyProof(db,input,p,copy);
        if(!actual.grantId().equals(receipt.getString("grantId"))||actual.grantRevision()!=receipt.getLong("grantRevision")
                ||actual.roleRevision()!=receipt.getLong("roleRevision")||actual.roleRevision()!=priorRole+(recurring?1:additional?2:revoke?0:7)
                ||(revoke&&(prior==null||!prior.grantId().equals(actual.grantId())||actual.grantRevision()!=prior.grantRevision()+(additional?0:2)))
                ||!original.equals(unchangedDigest(db,input,p)))throw refused();
        return actual;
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
