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

/** Signed, disposable same-card two-world proof, not a bridge command. */
final class KanataP7NativeWorldIsolationRehearsal {
    private static final int MAX_CHARS=2*1024*1024;
    private static final String REFUSED="{\"ok\":false}";
    private static final java.util.Set<String> IDS=java.util.Set.of(
        "02bf5f2a04680af9429a8324bcf0d414747db84947134658735245b6805ffa50",
        "03ec3ae6ca5767a27851178c1c724aa1fc3a30d3904bb72da4aeb699c075a64d",
        "05e326bcd542a2336ded95139bc8cb42d7ff26e598dbfa5837f56286cc9e9a0d",
        "0712d345c0b9996495ff56e8783d7b6de242339b15ec4991f800995ae2111570",
        "0e1018e2e47c30c68809ffb6c811d5be20038497a56dcafd92c3540549d86975",
        "167248d5fc75e2519c0da3222c3ec3188b0ca71281c18e201743d676e8718b07",
        "18156ca3818824a3c833d77526df80bc59f2039582d3fde8b569aeba992f691f",
        "1900ce967d56fca602b63c23f4b2a7899509c7b96d5269083dd58fdcc3a08b1a",
        "1a16a21bde72ca408375f4607e854f482c3fddc889ff309dd66f645d2794bb31",
        "1b2111de116314627e420804832c24de332ab07fee15c5c44a2a92ddd274d1ea",
        "1decc306b1daaf8298e5d5a04625eef80b20168213774c312568d830cf96fde7",
        "1e46e2ce9775ef4edb0a275d29a7581361a2b5d85a1c923ab9cf34e6824f1125",
        "206e31e4e0c9c0c7a94f1d43008e237175760b1fa8e21c21fd7c54eca1c80264",
        "21285318c584b19415530888f64b6d8691c252f2667860a52f9cd6326ad9653b",
        "223fe1bad3bdcf9283798084bbcdd6a096a330d28754de5f4bc7dab8f6214de5",
        "22baf9a94ae223c7c54970e116d373be199276ad2fd42be512a153d7c081078b",
        "270fcfe848069bd1653455e76470cfa7339812c0ac1462848aaadc40de5e5490",
        "2a6509c31e58d8ac70a40ca323599278babcab5df077e0fc2f4dde2f4633fc4b",
        "2b3cf95d50a879517a25e9f8f20aefaf42c5ee3463925388b344f7ff5497aa47",
        "2c9017be09b90e26666b57094b10a99879c0c9e1f991a7a1d0dc30f4b797f02a",
        "2fee3314bdc0837374739b89e68c562b8dd3d98aaaa139100066fecb21709180",
        "30ed19bc2a6995ac77557ab16305854216086a116e4d5467b2025b93b7c3aa77",
        "334733e883fe7ea90cf13ac6926ca71d42d7c47e7f04383a01442d0bddb8cce2",
        "359d54ef5381193825295a86d487ea5894a433dcb1be80a98a378326d5c7ae6f",
        "368df93b9af85122c9e718d6d420f4fd4dbcdbc5e462845533362e3dbcda47b3",
        "3e85d5118fed63f5eff96070642c4a34b1fb5d50f1fc8f099ea0666bb3a3c4d6",
        "436f4d48e481c5b9564400f74c22a8905d544fbdbbc19df780aa6a85c2acb554",
        "4492bee238f891eb123b37c5cacc7ff6c54b8040cb4ef1c827b8648e0c64c652",
        "457cd57e749c20c698515f74d5d82d98db1deb57f3e13b3d19f8611f491ee8fd",
        "4975075cae7d4b06d33753910490d62a1d86c0e0861ad4c3bb2c2635b319b967",
        "4c7f0f438d33ae6a412107d40ebebd777d0f7f55c088989241cecab71c960c3e",
        "55a0e3662a749b26cecd3137b0451f49beaff87d2fb3afc1dd9997468388c0ff",
        "55c1db61be954205a121deab40205263b8a06a7e8ac80d81500157d556754c2e",
        "590edb7d0ff543404f2602173af5a19c62511fe89e04fda64f9c2fb66bac193e",
        "5972fcc2075c0ad6f1b3cb7f047ce96d44b44a9ced84eb1047866e06552758a1",
        "5b09684a537fec2a904914e7701813e628b14be4254d271e9bb3e7965b04b73a",
        "5d4758b23e9097591893a4cb1ad7dc4d7e29ae0d61b22b5eba242c5b18bc0478",
        "5db8aef9fa976357e6fa24bab5edc6c702202650388c07650a105ba80d7ce23b",
        "5ddf9dfae0de60c447c300533c0975799632fd50d669ccb15bcc748d0433fe6b",
        "5e846c8e878d32663df415d39d073210fb22bf61c9e306dd44f85da62161bea1",
        "5f4ef30b310adbc2cb7368a5a8966710ed427bd4821486eceb2504aea868a281",
        "683fd3dca9e6ced977edf221b4db117c7a1b068a13ec6d4eb5a2ea5a337b6fe9",
        "6afeee80b93675f32a4c0bda1fdee226f59c1e92351f5afce579e652a5ee8171",
        "6ee3e10850aadbc834160bdce3af4f039cd57fda85a14e5f23ff16d934c38be8",
        "70c958993f4ee9529a2cf701bd1948a56579804a0fbb1a42e1bbdc03cbe2e691",
        "7325609405e0f192cc0186829e3019bf4d06c42cfcce0df02ba8d070437d150d",
        "74bbe16a3393d0f5f9f0660a3a89e074415222880ef1a7d5c68cd42ad363807c",
        "7b090e29ca3232841513cdd0af8288e4228d1502d5e3424facb84d3c4b0eccd4",
        "7b2b4aa70fd9cf8fc3ef0ebc211e925578c2f6318070bd5c722c7ce00847e524",
        "7bf8b7873c5007cf713d0c6e69fd748e26b8366c34fc86ea084b40b873eed9bb",
        "7ff34771f00dcc942a7ecda701572d66158f6025b140871227054c4b66802494",
        "8179fdd8eb9ce21a8c6d5fe96c878247365335b6f9dc880e020dadcad3019365",
        "818eb46a20042ee9964c12aeac957d8e7831b8627a734b2e8be65c7554c8657d",
        "86458950448b69e9e6020cc3e1978c869c60eb59bb528b0eac475f650925aecc",
        "8772c38c173327bb7186f490e5860e2e3f6d5f840da9557ceeb8aadabf6b8f59",
        "8b57a71a64ad16ef517ae5e54c8d8b9b335f01c0b3f7e10bb5a2e11b834a77e2",
        "8b689f4150bd095a1c1dea453d2f478027a807985c63e4253b68ec72efefbc2f",
        "8e04f8cc1ee872c2b5b661262a73d1247a55b0449757ee795450b51babfec0f6",
        "9a0c5b6c4d7f052aff8d7f47a7f950087ee53669c0e109db1bd69ad2dbfdd05c",
        "9adca01c0fecfc2d904570e4942f5f02ffd03b7777ac4634d6c3d3c48f54727f",
        "9c274c25b9e98f9fafcfbd54ee2d451f6fb955eb4c019d150d8016335b8ae4f0",
        "9d0173c6b4eed76ccae26817089c9573816308bff98e491775dd41cc39da363f",
        "9f2851f7b2884232edb1070fe2e90dff3296e50937917589e34baee82194f960",
        "a2d73f642ca45b11d3a706dde3f8a6f39a0c4257bb4ad806aae8a83edfd4eb6a",
        "a3eb317ca856619e91b13182baafddf0f862ca5f132829db7719bb3bf50002f0",
        "a7bef5cc91a800281606c004ba5d68a0539f4b7b8112e77c9682bf7f075f9ddc",
        "a8d7ed8bd0ded5493bcf61f6899a87fe997201c5a9927a6fceaf611413043613",
        "adfb71e4b3a6c15bff11a2011b98df59a426caeeb4983a9f2e391cc88bdb7082",
        "b02d2aeeafb00d414d31fed25f73a5cc187c2b5d7b3b89d8284885674dbb7aa6",
        "b239c4e36832abee5d98bd2b6048d32d27b6b63e8f1cba41512e2adcdef8c9a8",
        "b3a06d3f3bc289beadffd69f65bf91e5f42cb3af20f0217a6d5573fb2a552951",
        "be55f6b6d0a60c8db8c31276b7ffed543cbe6073dd9bf7881d12a59b570b2d21",
        "cbe3781f70cf1a5a5b25f34a850d752f8241ea070434f693ac469d513a371e30",
        "cc75ea439329743c6e55b51d43acd8efd7d138902d5b03b9057466bcd8ba93d5",
        "d37b9152de92ad23a47d9de067e679e800797665423fd54bf604ba04ca6f6abe",
        "d85b74dfa6e945da2572060b981181858c21479540ffd91b3b1cdee6dca192b8",
        "db188de442b6dec40efe4e18e64514cecb3c01c675c77129e7c8302258549cbb",
        "dc5c40c37f76d1770f053564d6bd61f5b0def65caa984348ef171308b6669cbd",
        "de029881887249aeef66376d3d52ad640054299b8957f2b7c9f92e7ce35b0fc5",
        "dfbe1cb5c94e1b53f92d371971304b8b0699c832e145aa1813611704c9b99c49",
        "e16e06042f5429bf895d5dd1c3879203dc20fd316e36e762fa3adec9a67ad2af",
        "e1f064445dc9053e2fc34707cef33bdbe271395e52879801a3f7b49cd4344ea3",
        "e5c7eda3b00c9bf6c6f6701cfba0b727f8a5437c55e169d463822b6af2bcd6f6",
        "e64c7b72ab3710f480218c9426b3cd19d0e304710cc0bf9bfc117fe3abc86f8b",
        "eb0ad0955753ec6e8cf4b9d10a4161c5114711ad122582a8974f0c73e6402355",
        "f0ebd0c43d0be5e91ea795b45b10d15bbd81d17873f83aee0d9e9002a0e6bbdb",
        "f7477a99aace17098524dba41f1df27a7c51fe141e7639c4d3f817bfcce4fc52",
        "f7adfff4f67e8ba529d13402176180e7b76d868b6440b3f2a99d8011da02d653",
        "f90a6a41a2b1d19ac997f2e482eee740e1c60023c4b8459864af9265133bd6b5",
        "fe2f04b44650c2bf3f92e1045696a2ef12575f8d0910bacf4117a69cb4fb6fb3",
        "fe625a1b700a09fde32538fd954d095345d669910d97667612da1a871195c668",
        "fedd398295581003d9d3478ca974badbc9d251d38b3efa7d0d4ea58363a18398");
    private static final java.util.Set<String> DDL=java.util.Set.of("5db8aef9fa976357e6fa24bab5edc6c702202650388c07650a105ba80d7ce23b","9c274c25b9e98f9fafcfbd54ee2d451f6fb955eb4c019d150d8016335b8ae4f0","b239c4e36832abee5d98bd2b6048d32d27b6b63e8f1cba41512e2adcdef8c9a8");

    enum Stage{SEED,READ,DELETE,DELETED_READ}
    private record Call(String json,CompletableFuture<String> answer){}
    record Scope(String world,String actor,String conversation,String identity,String card,String version){
        Scope{for(String id:new String[]{world,actor,conversation,identity,card,version})if(!valid(id))throw refused();}
        JSONObject json()throws Exception{return new JSONObject().put("worldId",world).put("instanceId",actor).put("conversationId",conversation);}
    }
    record Participants(Scope a,Scope b){}
    record Side(String source,String memory,String relationship,String event){
        Side{
            for(String id:new String[]{source,memory,event})if(id==null||!id.matches("isolation-[0-9a-f-]{36}-[0-9]+"))throw refused();
            if(!valid(relationship)||java.util.Set.of(source,memory,relationship,event).size()!=4)throw refused();
        }
        JSONObject json()throws Exception{return new JSONObject().put("source",source).put("memory",memory).put("relationship",relationship).put("event",event);}
        static Side parse(JSONObject row)throws Exception{
            if(row.length()!=4)throw refused();
            return new Side(row.getString("source"),row.getString("memory"),row.getString("relationship"),row.getString("event"));
        }
    }
    record Proof(Side a,Side b){
        Proof{if(java.util.Set.of(a.source(),a.memory(),a.relationship(),a.event(),b.source(),b.memory(),b.relationship(),b.event()).size()!=8)throw refused();}
        JSONObject json()throws Exception{return new JSONObject().put("a",a.json()).put("b",b.json());}
        static Proof parse(JSONObject row)throws Exception{
            if(row.length()!=2)throw refused();
            return new Proof(Side.parse(row.getJSONObject("a")),Side.parse(row.getJSONObject("b")));
        }
    }
    record Request(Stage stage,String world,String conversation,String otherSource,Proof proof){
        Request{if(stage==null||!valid(world)||!valid(conversation)||!valid(otherSource)||((stage==Stage.SEED)!=(proof==null)))throw refused();}
        boolean writing(){return stage==Stage.SEED||stage==Stage.DELETE;}
        boolean deleted(){return stage==Stage.DELETE||stage==Stage.DELETED_READ;}
        String stageName(){return stage.name().toLowerCase(java.util.Locale.ROOT).replace('_','-');}
        @Override public String toString(){return "P7WorldIsolationRequest[redacted]";}
    }
    record Receipt(Proof proof,String card,String version,String otherDigest){}
    private static boolean valid(String id){return id!=null&&id.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,119}");}
    private KanataP7NativeWorldIsolationRehearsal(){}
    private static IllegalStateException refused(){return new IllegalStateException("P7_WORLD_ISOLATION_NATIVE_REFUSED");}
    private static String ok(Object value)throws Exception{return new JSONObject().put("ok",true).put("value",value).toString();}
    private static void onMain(Runnable action)throws Exception{
        if(Looper.myLooper()==Looper.getMainLooper())throw refused();
        var task=new FutureTask<Void>(action,null);
        if(!new Handler(Looper.getMainLooper()).post(task))throw refused();
        try{task.get(30,TimeUnit.SECONDS);}catch(Exception e){task.cancel(false);throw e;}
    }

    // Exact current private conversation and its two owner/character members.
    // The other-world conversation is derived from the actual same card/version,
    // not presumed to be the first role in the source message's world.
    private static final String SCOPE_SQL="SELECT c.world_id,p.participant_id,c.id,w.identity_id,i.card_id,i.card_version_id FROM conversations c "
      +"JOIN worlds w ON w.id=c.world_id JOIN world_identities wi ON wi.world_id=w.id AND wi.id=w.identity_id "
      +"JOIN dataset_metadata d ON d.singleton=1 AND d.user_id=wi.user_id JOIN conversation_participants p ON p.world_id=c.world_id AND p.conversation_id=c.id "
      +"JOIN character_instances i ON i.world_id=p.world_id AND i.id=p.participant_id WHERE c.type='private' AND p.kind='character' AND coalesce(w.archived,0)=0 "
      +"AND (SELECT count(*) FROM conversation_participants x WHERE x.world_id=c.world_id AND x.conversation_id=c.id)=2 "
      +"AND EXISTS(SELECT 1 FROM conversation_participants x WHERE x.world_id=c.world_id AND x.conversation_id=c.id AND x.kind='user' AND x.participant_id=w.identity_id) ";
    private static Scope oneScope(SQLiteDatabase db,String sql,Object[] args)throws Exception{
        try(var c=db.rawQuery(sql,args)){
            if(!c.moveToFirst())throw refused();
            var out=new Scope(c.getString(0),c.getString(1),c.getString(2),c.getString(3),c.getString(4),c.getString(5));
            if(c.moveToNext())throw refused();return out;
        }
    }
    static Participants participants(SQLiteDatabase db,Request request)throws Exception{
        var a=oneScope(db,SCOPE_SQL+"AND c.world_id=? AND c.id=?",new Object[]{request.world(),request.conversation()});
        String other;
        try(var c=db.rawQuery("SELECT world_id FROM messages WHERE id=? AND role='user' AND coalesce(deleted,0)=0",new Object[]{request.otherSource()})){
            if(!c.moveToFirst())throw refused();other=c.getString(0);if(!valid(other)||other.equals(a.world())||c.moveToNext())throw refused();
        }
        var b=oneScope(db,SCOPE_SQL+"AND c.world_id=? AND i.card_id=? AND i.card_version_id=?",new Object[]{other,a.card(),a.version()});
        if(a.actor().equals(b.actor())||!a.card().equals(b.card())||!a.version().equals(b.version()))throw refused();
        return new Participants(a,b);
    }
    static String otherDigest(SQLiteDatabase db,Participants p)throws Exception{
        var md=java.security.MessageDigest.getInstance("SHA-256");int count=0,units=0;
        // B's actual world data, not just the created proof rows; global
        // card definitions aren't writable through the fixed isolation asset.
        for(String table:new String[]{"world_events","event_sources","event_participants","memories","memory_sources","memory_known_by",
                "relationships","relationship_events","world_effects","effect_baselines","messages","character_instances","conversations","conversation_participants"}){
            md.update(table.getBytes(StandardCharsets.UTF_8));
            try(var c=db.rawQuery("SELECT * FROM "+table+" WHERE world_id=? ORDER BY rowid",new Object[]{p.b().world()})){
                while(c.moveToNext()){
                    if(++count>5000)throw refused();var row=new JSONArray();
                    for(int i=0;i<c.getColumnCount();i++)row.put(c.isNull(i)?JSONObject.NULL:c.getString(i));
                    byte[] bytes=row.toString().getBytes(StandardCharsets.UTF_8);
                    units+=bytes.length;if(units>MAX_CHARS)throw refused();
                    md.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());md.update(bytes);
                }
            }
        }
        var hex=new StringBuilder();for(byte v:md.digest())hex.append(Character.forDigit((v>>>4)&15,16)).append(Character.forDigit(v&15,16));return hex.toString();
    }
    private static void side(SQLiteDatabase db,Scope s,Side own,Side foreign,String label,boolean deleted,double trust,double understanding)throws Exception{
        try(var c=db.rawQuery("SELECT content,revision,coalesce(deleted,0),sender_id FROM messages WHERE world_id=? AND conversation_id=? AND id=? AND role='user'",new Object[]{s.world(),s.conversation(),own.source()})){
            if(!c.moveToFirst()||c.getInt(1)!=(deleted?2:1)||(c.getInt(2)==1)!=deleted||(!deleted&&!(label+" 消息来源").equals(c.getString(0)))
                    ||!s.identity().equals(c.getString(3))||c.moveToNext())throw refused();
        }
        try(var c=db.rawQuery("SELECT content,status,owner_id,conversation_id FROM memories WHERE world_id=? AND id=?",new Object[]{s.world(),own.memory()})){
            if(!c.moveToFirst()||!(label+" 私有记忆").equals(c.getString(0))||!(deleted?"stale":"active").equals(c.getString(1))
                    ||!s.actor().equals(c.getString(2))||!s.conversation().equals(c.getString(3))||c.moveToNext())throw refused();
        }
        try(var c=db.rawQuery("SELECT count(*) FROM memory_sources WHERE world_id=? AND memory_id=? AND message_id=? AND message_revision=1",new Object[]{s.world(),own.memory(),own.source()})){
            if(!c.moveToFirst()||c.getInt(0)!=1||c.moveToNext())throw refused();
        }
        try(var c=db.rawQuery("SELECT from_id,to_id,trust,intimacy,understanding FROM relationships WHERE world_id=? AND id=?",new Object[]{s.world(),own.relationship()})){
            if(!c.moveToFirst()||!s.actor().equals(c.getString(0))||!s.identity().equals(c.getString(1))||Math.abs(c.getDouble(2)-trust)>1e-9
                    ||Math.abs(c.getDouble(3))>1e-9||Math.abs(c.getDouble(4)-understanding)>1e-9||c.moveToNext())throw refused();
        }
        try(var c=db.rawQuery("SELECT status,summary,action_relationship_id FROM world_events WHERE world_id=? AND id=?",new Object[]{s.world(),own.event()})){
            if(!c.moveToFirst()||("committed".equals(c.getString(0))==deleted)||!(label+" 关系事件").equals(c.getString(1))
                    ||!own.relationship().equals(c.getString(2))||c.moveToNext())throw refused();
        }
        try(var c=db.rawQuery("SELECT count(*) FROM event_sources r JOIN messages m ON m.world_id=r.world_id AND m.id=r.message_id AND m.revision=r.message_revision WHERE r.world_id=? AND r.event_id=? AND r.message_id=? AND coalesce(m.deleted,0)=0",new Object[]{s.world(),own.event(),own.source()})){
            if(!c.moveToFirst()||c.getInt(0)!=(deleted?0:1)||c.moveToNext())throw refused();
        }
        for(String[] spec:new String[][]{{"messages",foreign.source()},{"memories",foreign.memory()},{"relationships",foreign.relationship()},{"world_events",foreign.event()}}){
            try(var c=db.rawQuery("SELECT count(*) FROM "+spec[0]+" WHERE world_id=? AND id=?",new Object[]{s.world(),spec[1]})){
                if(!c.moveToFirst()||c.getInt(0)!=0||c.moveToNext())throw refused();
            }
        }
    }
    static void verifyProof(SQLiteDatabase db,Participants p,Proof proof,boolean deleted)throws Exception{
        side(db,p.a(),proof.a(),proof.b(),"P7 合成世界甲",deleted,deleted?0:.03,deleted?0:.02);
        side(db,p.b(),proof.b(),proof.a(),"P7 合成世界乙",false,-.03,-.01);
    }
    static Receipt commitPinned(Context host,Context assets,SQLiteDatabase db,JSONObject catalog,
            KanataP7NativeTurnWrite.Guard guard,Request input)throws Exception{
        if(!BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL||input==null||db.isReadOnly()||!db.inTransaction())throw refused();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(host,assets);
        guard.check();var participants=participants(db,input);
        String original=otherDigest(db,participants);
        if(input.stage()!=Stage.SEED)verifyProof(db,participants,input.proof(),input.stage()==Stage.DELETED_READ);
        String script;
        try(var in=host.getAssets().open("kanata-sqlite-native-world-isolation.js")){
            script=new String(in.readAllBytes(),StandardCharsets.UTF_8);
        }
        try(var in=host.getAssets().open("kanata-sqlite-native-world-isolation-statements.json")){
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
        var request=new JSONObject().put("a",participants.a().json()).put("b",participants.b().json()).put("stage",input.stageName());
        if(input.proof()!=null)request.put("proof",input.proof().json());
        var scope=new JSONObject().put("mode","world-isolation-fixture").put("now",System.currentTimeMillis())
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
                web.addJavascriptInterface(bridge,"P7WorldIsolationFixture");
                web.loadDataWithBaseURL("https://p7-world-isolation.invalid/",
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
                        else {if(!input.writing())throw refused();writes++;value=new JSONObject().put("affectedRows",execute(db,catalog,id,req.getJSONArray("args")));}
                        guard.check();call.answer().complete(ok(value));
                    }else if("finish".equals(op)&&req.length()==2&&(input.writing()?writes>0:writes==0)){
                        var receipt=verifyReceipt(db,input,participants,req.getJSONObject("receipt"),original);
                        guard.check();call.answer().complete(ok(JSONObject.NULL));return receipt;
                    }else throw refused();
                }catch(Exception e){call.answer().complete(REFUSED);throw refused();}
            }
            throw new IllegalStateException("P7_WORLD_ISOLATION_NATIVE_TIMEOUT");
        }finally{
            bridge.open.set(false);
            for(Call pending;(pending=bridge.queue.poll())!=null;)pending.answer().complete(REFUSED);
            onMain(()->{WebView web=view.getAndSet(null);if(web!=null){
                web.removeJavascriptInterface("P7WorldIsolationFixture");web.stopLoading();web.destroy();
            }});
        }
    }

    private static Receipt verifyReceipt(SQLiteDatabase db,Request input,Participants p,JSONObject receipt,String original)throws Exception{
        if(receipt.length()!=6||!input.stageName().equals(receipt.getString("stage"))||!receipt.getBoolean("isolated")
                ||input.deleted()!=receipt.getBoolean("deleted")||!p.a().card().equals(receipt.getString("cardId"))
                ||!p.a().version().equals(receipt.getString("cardVersionId")))throw refused();
        var proof=Proof.parse(receipt.getJSONObject("proof"));
        if(input.proof()!=null&&!input.proof().equals(proof))throw refused();
        verifyProof(db,p,proof,input.deleted());
        String after=otherDigest(db,p);
        if(input.stage()!=Stage.SEED&&!original.equals(after))throw refused();
        return new Receipt(proof,p.a().card(),p.a().version(),after);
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
