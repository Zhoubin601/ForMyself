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

/** Signed disposable owner activity proof. No product renderer or model.
 * Only the ordinary test worker owns the authenticated transaction. */
final class KanataP7NativeActivityRehearsal {
    private static final int MAX_CHARS=2*1024*1024;
    private static final String REFUSED="{\"ok\":false}";
    private static final java.util.Set<String> IDS=java.util.Set.of(
        "18c4f238de79fe1c7ad98f5c1805d75c04303984a884e7376707715ce71483ed",
        "76e8ed8cb1ded5e35334886769f6aee4a7b646e7a3fc1a304b0d7da5c766df3a",
        "9467aa84265e5ef2202eaed8462887bac4fa20cd8ada2a809b804b0d9d15410e",
        "b7b050d7f79043307344dec0778f975a053a7de22cf16490959b6c761d6bdb3c",

        "8920533216317f97b292cfe32a172c8ce91086485b1c1b8bb6794e56cbaa07bc",
        "3216bfe814ae47d37729a58e9e26828bcbbc75f56f7ce59b997d71ef0b3ce940",
        "b17d56cd986ef3f9ae403ccc578c540d0f1906a0ccad7447da6dcee04fcc55e4",
        "0058b11ce43ad424c6a3c390cdc9bd5f0e24f33c04477f0b29cc1850e3ce13ec",
        "02050f722d1000a9b5c175d0333f7dd006352741652db73696e3019bd4244e5d",
        "03ec3ae6ca5767a27851178c1c724aa1fc3a30d3904bb72da4aeb699c075a64d",
        "041acd0d636fc3c31912f9e314e999ed031a8d43c7ecc8a42cc72104ec04532c",
        "05e326bcd542a2336ded95139bc8cb42d7ff26e598dbfa5837f56286cc9e9a0d",
        "064fe2789feb40fd08aedb122ec06a872b342f2e4b9aeced8f3d38e0a0ce895f",
        "0712d345c0b9996495ff56e8783d7b6de242339b15ec4991f800995ae2111570",
        "0d7215f6234ed70bb04c37c82c1e52c7fd94dd558a096dbb1edbb77fc24f2de9",
        "0e1018e2e47c30c68809ffb6c811d5be20038497a56dcafd92c3540549d86975",
        "13f3d50848188668ffadef8a27606705429739696bd51a423eed7231a26a28cf",
        "13f5f07fcee667dea39cf9110ca992f6c7ab6eb8da41799b30fbf61611ac8984",
        "18156ca3818824a3c833d77526df80bc59f2039582d3fde8b569aeba992f691f",
        "1900ce967d56fca602b63c23f4b2a7899509c7b96d5269083dd58fdcc3a08b1a",
        "1a16a21bde72ca408375f4607e854f482c3fddc889ff309dd66f645d2794bb31",
        "1b2111de116314627e420804832c24de332ab07fee15c5c44a2a92ddd274d1ea",
        "1decc306b1daaf8298e5d5a04625eef80b20168213774c312568d830cf96fde7",
        "1e46e2ce9775ef4edb0a275d29a7581361a2b5d85a1c923ab9cf34e6824f1125",
        "21285318c584b19415530888f64b6d8691c252f2667860a52f9cd6326ad9653b",
        "18a3315aef38639250521c3ce7ed0d779646a2141122e3ad8a6c472670454139",
        "22baf9a94ae223c7c54970e116d373be199276ad2fd42be512a153d7c081078b",
        "26612b63e653cf5711a1de6e1e8eafd352266f8a3c81864dfcbe463f25c361b3",
        "270fcfe848069bd1653455e76470cfa7339812c0ac1462848aaadc40de5e5490",
        "29411444c7cc46d60bc4e4590e8cc18b4698b66755c44ba4cbf3c866a665b6e0",
        "2b3cf95d50a879517a25e9f8f20aefaf42c5ee3463925388b344f7ff5497aa47",
        "2c9017be09b90e26666b57094b10a99879c0c9e1f991a7a1d0dc30f4b797f02a",
        "2f215c475ebfc9edff8d3062d5f72be6bf4c3d65bf082b5e7c3900677029f679",
        "30ed19bc2a6995ac77557ab16305854216086a116e4d5467b2025b93b7c3aa77",
        "34e04ff753c896f1b7469874d2a607a03d32783da29e2773631cdf3a4c482870",
        "368df93b9af85122c9e718d6d420f4fd4dbcdbc5e462845533362e3dbcda47b3",
        "3e85d5118fed63f5eff96070642c4a34b1fb5d50f1fc8f099ea0666bb3a3c4d6",
        "3ec144ae84d0d475b33ba9e0d775c900a894c4d12d767fb40ec7854f5b6f09ac",
        "436f4d48e481c5b9564400f74c22a8905d544fbdbbc19df780aa6a85c2acb554",
        "4492bee238f891eb123b37c5cacc7ff6c54b8040cb4ef1c827b8648e0c64c652",
        "4558b1559f559c5c365b3f6a93cbcc1461fee1034c6aa9227d00b97db2e1f308",
        "468973a5f05629117d44a591cc11c6fc3ab2ffc99650fe2cff693f8c31686aea",
        "47676129715b3fc1a90080701a3da5b0c56c75e1db17ce8903e425c02a310a37",
        "48c3355dbb6d4312f263dba4a4ca1e548d4fb362de1bd37b8ad25182dd498cec",
        "4975075cae7d4b06d33753910490d62a1d86c0e0861ad4c3bb2c2635b319b967",
        "1202aa813714129d07ecb588c23d68935b921ac1dd33ee846aaf3e86c88a92b5",
        "52c4acf29a610c1f7a40a0475a117896a4a5f66a447e91db47e4872b1f7ffb78",
        "530b4c53f4b22a564393980f7cb4938c286dc830975ba2825482059675d8862b",
        "561bab3fe5aa65ec4bda6bde349f895945d25af6efab046b8f507caa6887b739",
        "590edb7d0ff543404f2602173af5a19c62511fe89e04fda64f9c2fb66bac193e",
        "5972fcc2075c0ad6f1b3cb7f047ce96d44b44a9ced84eb1047866e06552758a1",
        "5b09684a537fec2a904914e7701813e628b14be4254d271e9bb3e7965b04b73a",
        "5cf51f5f4425ae68dfeafaa0a25aa64fd86b72337e6a9d1a4d0532f7fe12ab9b",
        "5d4758b23e9097591893a4cb1ad7dc4d7e29ae0d61b22b5eba242c5b18bc0478",
        "5db8aef9fa976357e6fa24bab5edc6c702202650388c07650a105ba80d7ce23b",
        "5e846c8e878d32663df415d39d073210fb22bf61c9e306dd44f85da62161bea1",
        "5f4ef30b310adbc2cb7368a5a8966710ed427bd4821486eceb2504aea868a281",
        "60994dbae62a241d66edf060fbecbfdb9708b83bf37d3c865bef81e7b12aae5d",
        "60cb8ecb75438363bece0fedac4264f3e1f00d886dfecd1a4db8088f22179d66",
        "683fd3dca9e6ced977edf221b4db117c7a1b068a13ec6d4eb5a2ea5a337b6fe9",
        "6afeee80b93675f32a4c0bda1fdee226f59c1e92351f5afce579e652a5ee8171",
        "6ee3e10850aadbc834160bdce3af4f039cd57fda85a14e5f23ff16d934c38be8",
        "71006c00b9ec553d3f11c3debce5ccf43842cbf66707ee8a07711402f7dbb877",
        "72fcfac7fc11519b49072ebe8b1bf358a32352f28a21cea3ec118d5b88ae8673",
        "7325609405e0f192cc0186829e3019bf4d06c42cfcce0df02ba8d070437d150d",
        "74bbe16a3393d0f5f9f0660a3a89e074415222880ef1a7d5c68cd42ad363807c",
        "76dc2144587069f93907e988178bb0d4658e7fd29e6ba7f5664945127282864e",
        "7b090e29ca3232841513cdd0af8288e4228d1502d5e3424facb84d3c4b0eccd4",
        "7bf8b7873c5007cf713d0c6e69fd748e26b8366c34fc86ea084b40b873eed9bb",
        "7ff34771f00dcc942a7ecda701572d66158f6025b140871227054c4b66802494",
        "8179fdd8eb9ce21a8c6d5fe96c878247365335b6f9dc880e020dadcad3019365",
        "86458950448b69e9e6020cc3e1978c869c60eb59bb528b0eac475f650925aecc",
        "8b57a71a64ad16ef517ae5e54c8d8b9b335f01c0b3f7e10bb5a2e11b834a77e2",
        "8b689f4150bd095a1c1dea453d2f478027a807985c63e4253b68ec72efefbc2f",
        "8c3790a41d1a99ca83d3e160cbf3219d6880dff18299e0a1128cdf19e921bf53",
        "92e25079e4204c178c1e30d58b3bec8f3201af14760eaa146b87b5266b13130a",
        "9adca01c0fecfc2d904570e4942f5f02ffd03b7777ac4634d6c3d3c48f54727f",
        "9c07aa5699223e4e10edb10ce2cc795dd88780f0742a4453faab72fcb2737cc0",
        "9c274c25b9e98f9fafcfbd54ee2d451f6fb955eb4c019d150d8016335b8ae4f0",
        "9d0173c6b4eed76ccae26817089c9573816308bff98e491775dd41cc39da363f",
        "9f2851f7b2884232edb1070fe2e90dff3296e50937917589e34baee82194f960",
        "a37e487937213c76e5b473eec289c31153c9e9fbe9cbafe47d0b41daed2b44e5",
        "a455b9ff989bf34ae9a5b3c4be72cda991d589aedb9dec439fa0d91e357f5ad3",
        "a7bef5cc91a800281606c004ba5d68a0539f4b7b8112e77c9682bf7f075f9ddc",
        "a90f8bb70cd7c05d2e835442cc0aaa3354cb0a28a9e3480270583c3189173f77",
        "ab856d050a1b937da85904308537cbe20649d4fee0b319addc25e6aa49fac7fd",
        "adfb71e4b3a6c15bff11a2011b98df59a426caeeb4983a9f2e391cc88bdb7082",
        "b02d2aeeafb00d414d31fed25f73a5cc187c2b5d7b3b89d8284885674dbb7aa6",
        "b046aa3325d1e1890af58f34ff0663f2f6cfaf1f8d36a80a20750fb180cb5280",
        "b239c4e36832abee5d98bd2b6048d32d27b6b63e8f1cba41512e2adcdef8c9a8",
        "b3a06d3f3bc289beadffd69f65bf91e5f42cb3af20f0217a6d5573fb2a552951",
        "b4ab4a04113eef722bcc1402efaff918180caa868e1c8bac1d78b3a7a823329b",
        "b9369db1dc19967fba3c29277318c86f22b2d90e09a3f536d02cd5846bd0d6b6",
        "bb349e4e17db0a0992aeba55fcad3344928f74b8a43e3913aee5a5900c2286ed",
        "c28fe8340d6f3047dafbe9f3b56ba5b8aed717e19ee2e4120b54a628d90ee107",
        "cbe3781f70cf1a5a5b25f34a850d752f8241ea070434f693ac469d513a371e30",
        "d0cf4e022108e22ca5ed41f8d8c8ff3ae94a2595cddb55f76e909b01417fc261",
        "d4060ee7fdf8d47f409b8b91a0c71ea6049704bad07719dc9a51a7d4901c09c8",
        "d7a33c888aa788bce4715f9899866311f182aee77fca3b92d80f4a4c0d33106a",
        "d85b74dfa6e945da2572060b981181858c21479540ffd91b3b1cdee6dca192b8",
        "db188de442b6dec40efe4e18e64514cecb3c01c675c77129e7c8302258549cbb",
        "dc5c40c37f76d1770f053564d6bd61f5b0def65caa984348ef171308b6669cbd",
        "ddb9683681973cadf65ea32641379fbf06cf4fa7646b1a92e46e398b97b3ecf5",
        "de029881887249aeef66376d3d52ad640054299b8957f2b7c9f92e7ce35b0fc5",
        "e1f064445dc9053e2fc34707cef33bdbe271395e52879801a3f7b49cd4344ea3",
        "e64c7b72ab3710f480218c9426b3cd19d0e304710cc0bf9bfc117fe3abc86f8b",
        "eb0ad0955753ec6e8cf4b9d10a4161c5114711ad122582a8974f0c73e6402355",
        "f7477a99aace17098524dba41f1df27a7c51fe141e7639c4d3f817bfcce4fc52",
        "f7adfff4f67e8ba529d13402176180e7b76d868b6440b3f2a99d8011da02d653",
        "f90a6a41a2b1d19ac997f2e482eee740e1c60023c4b8459864af9265133bd6b5",
        "f926310d0dd2dd4868c8a2a38297c8c2794e9ee98a8fffa79f69facff911f402",
        "fe625a1b700a09fde32538fd954d095345d669910d97667612da1a871195c668",
        "fedd398295581003d9d3478ca974badbc9d251d38b3efa7d0d4ea58363a18398");
    private static final java.util.Set<String> DDL=java.util.Set.of("5db8aef9fa976357e6fa24bab5edc6c702202650388c07650a105ba80d7ce23b","9c274c25b9e98f9fafcfbd54ee2d451f6fb955eb4c019d150d8016335b8ae4f0","b239c4e36832abee5d98bd2b6048d32d27b6b63e8f1cba41512e2adcdef8c9a8");
    enum Stage{SEED,READ,DELETE,DELETED_READ}
    private record Call(String json,CompletableFuture<String> answer){}
    record Participants(String a,String b,String otherWorld,String otherActor){}
    record Proof(String publicId,String memberId,String hiddenId,String sceneId,String messageId,String conversationId){
        Proof{
            for(String id:new String[]{publicId,memberId,hiddenId,sceneId,messageId})
                if(id==null||!id.matches("activity-[0-9a-f-]{36}-[0-9]+"))throw refused();
            if(conversationId==null||!conversationId.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,119}"))throw refused();
            if(java.util.Set.of(publicId,memberId,hiddenId,sceneId,messageId).size()!=5)throw refused();
        }
        JSONObject json()throws Exception{return new JSONObject().put("publicId",publicId).put("memberId",memberId)
            .put("hiddenId",hiddenId).put("sceneId",sceneId).put("messageId",messageId).put("conversationId",conversationId);}
        static Proof parse(JSONObject row)throws Exception{
            if(row.length()!=6)throw refused();
            return new Proof(row.getString("publicId"),row.getString("memberId"),row.getString("hiddenId"),row.getString("sceneId"),row.getString("messageId"),row.getString("conversationId"));
        }
    }
    record Receipt(Proof proof,String unchanged,long usageCount){}
    record Request(Stage stage,String worldId,String groupId,String otherSource,String channel,Proof proof){
        Request{
            for(String id:new String[]{worldId,groupId,otherSource})
                if(id==null||!id.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,119}"))throw refused();
            if(stage==null||(!"private".equals(channel)&&!"group".equals(channel))||((stage==Stage.SEED)!=(proof==null)))throw refused();
        }
        @Override public String toString(){return "P7ActivityRequest[redacted]";}
        String stageName(){return stage.name().toLowerCase(java.util.Locale.ROOT).replace('_','-');}
        boolean group(){return "group".equals(channel);}
        String suffix(){return group()?"（群聊）":"";}
        boolean writing(){return stage==Stage.SEED||stage==Stage.DELETE;}
        boolean deleted(){return stage==Stage.DELETE||stage==Stage.DELETED_READ;}
    }
    private KanataP7NativeActivityRehearsal(){}
    private static IllegalStateException refused(){return new IllegalStateException("P7_ACTIVITY_NATIVE_REFUSED");}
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
    // Entire other world plus shared non-target business tables stay identical.
    static String unchangedDigest(SQLiteDatabase db,Participants p)throws Exception{
        var md=java.security.MessageDigest.getInstance("SHA-256");int units=0,rows=0;
        for(String sql:new String[]{"SELECT * FROM worlds WHERE id=? ORDER BY id",
                "SELECT * FROM character_instances WHERE world_id=? ORDER BY id",
                "SELECT * FROM world_events WHERE world_id=? ORDER BY id",
                "SELECT * FROM world_effects WHERE world_id=? ORDER BY id",
                "SELECT * FROM messages WHERE world_id=? ORDER BY id",
                "SELECT * FROM conversations WHERE world_id=? ORDER BY id",
                "SELECT * FROM background_tasks WHERE world_id=? ORDER BY id",
                "SELECT * FROM event_participants WHERE world_id=? ORDER BY event_id,participant_id",
                "SELECT * FROM event_sources WHERE world_id=? ORDER BY event_id,message_id",
                "SELECT * FROM usage_events ORDER BY world_id,id",
                "SELECT * FROM life_grants ORDER BY world_id,id",
                "SELECT * FROM memories ORDER BY world_id,id",
                "SELECT * FROM role_bindings ORDER BY scope"}){
            md.update(sql.getBytes(StandardCharsets.UTF_8));
            try(var c=db.rawQuery(sql,sql.contains("?")?new Object[]{p.otherWorld()}:new Object[0])){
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
    private static void event(SQLiteDatabase db,String world,String id,String summary,String visibility,boolean userMember)throws Exception{
        try(var c=db.rawQuery("SELECT e.summary,e.visibility,e.status,EXISTS(SELECT 1 FROM event_participants p JOIN worlds w ON w.id=p.world_id AND w.identity_id=p.participant_id WHERE p.world_id=e.world_id AND p.event_id=e.id) FROM world_events e WHERE e.world_id=? AND e.id=?",new Object[]{world,id})){
            if(!c.moveToFirst()||!summary.equals(c.getString(0))||!visibility.equals(c.getString(1))||!"committed".equals(c.getString(2))
                    ||(c.getInt(3)==1)!=userMember||c.moveToNext())throw refused();
        }
    }
    static void verifyProof(SQLiteDatabase db,Request input,Participants p,Proof proof,boolean deleted)throws Exception{
        String world=input.worldId();
        event(db,world,proof.publicId(),"P7 合成公开动态"+input.suffix(),"public",false);
        event(db,world,proof.memberId(),"P7 合成用户参与动态"+input.suffix(),"private",true);
        event(db,world,proof.hiddenId(),"P7 合成角色私密动态"+input.suffix(),"private",false);
        if(input.group()!=proof.conversationId().equals(input.groupId()))throw refused();
        if(input.group())try(var c=db.rawQuery("SELECT count(*) FROM conversation_participants p JOIN worlds w ON w.id=p.world_id AND w.identity_id=p.participant_id JOIN world_identities i ON i.world_id=w.id AND i.id=w.identity_id JOIN dataset_metadata d ON d.singleton=1 AND d.user_id=i.user_id WHERE p.world_id=? AND p.conversation_id=? AND p.kind='user'",new Object[]{world,proof.conversationId()})){
            if(!c.moveToFirst()||c.getInt(0)!=1||c.moveToNext())throw refused();
        }
        String task;
        try(var c=db.rawQuery("SELECT t.id,e.status,e.visibility FROM task_result_events r JOIN background_tasks t ON t.world_id=r.world_id AND t.id=r.task_id JOIN world_events e ON e.world_id=r.world_id AND e.id=r.event_id JOIN conversations cv ON cv.world_id=t.world_id AND cv.id=t.conversation_id WHERE r.world_id=? AND r.event_id=? AND t.conversation_id=? AND t.kind='world' AND t.state='succeeded' AND json_type(t.metadata_json,'$.social')='object' AND cv.type=?",new Object[]{world,proof.sceneId(),proof.conversationId(),input.group()?"group":"character"})){
            if(!c.moveToFirst()||(!deleted&&!"committed".equals(c.getString(1)))||!"participants".equals(c.getString(2)))throw refused();
            task=c.getString(0);if(c.moveToNext())throw refused();
        }
        int count=0,first=0,second=0;
        try(var c=db.rawQuery("SELECT id,content,revision,coalesce(deleted,0),sender_id FROM messages WHERE world_id=? AND conversation_id=? AND turn_id=? AND batch_id=? ORDER BY rowid",new Object[]{world,proof.conversationId(),task,task})){
            while(c.moveToNext()){
                if(++count>2||(!p.a().equals(c.getString(4))&&!p.b().equals(c.getString(4))))throw refused();
                if(proof.messageId().equals(c.getString(0))){
                    if(c.getLong(2)!=(deleted?2:1)||(c.getInt(3)==1)!=deleted||(!deleted&&! ("P7 合成角色交流第一段"+input.suffix()).equals(c.getString(1))))throw refused();
                    first++;
                }else{
                    if(c.getLong(2)!=1||c.getInt(3)!=0||!("P7 合成角色交流第二段"+input.suffix()).equals(c.getString(1)))throw refused();
                    second++;
                }
            }
        }
        if(count!=2||first!=1||second!=1)throw refused();
        // Independent current-source check. When deleted, the proof must no
        // longer have both live source rows; a stale event cannot be followed.
        try(var c=db.rawQuery("SELECT count(*) FROM event_sources s JOIN task_sources ts ON ts.world_id=s.world_id AND ts.message_id=s.message_id AND ts.message_revision=s.message_revision JOIN messages m ON m.world_id=s.world_id AND m.id=s.message_id AND m.revision=s.message_revision WHERE s.world_id=? AND s.event_id=? AND ts.task_id=? AND m.conversation_id=? AND m.turn_id=? AND m.batch_id=? AND m.role='assistant' AND m.status='complete' AND coalesce(m.deleted,0)=0",
                new Object[]{world,proof.sceneId(),task,proof.conversationId(),task,task})){
            if(!c.moveToFirst()||(deleted?c.getInt(0)>=2:c.getInt(0)!=2)||c.moveToNext())throw refused();
        }
        try(var c=db.rawQuery("SELECT count(*) FROM world_events WHERE world_id=? AND id IN (?,?,?,?)",new Object[]{p.otherWorld(),proof.publicId(),proof.memberId(),proof.hiddenId(),proof.sceneId()})){
            if(!c.moveToFirst()||c.getInt(0)!=0||c.moveToNext())throw refused();
        }
    }
    static Receipt commitPinned(Context host,Context assets,SQLiteDatabase db,JSONObject catalog,
            KanataP7NativeTurnWrite.Guard guard,Request input)throws Exception{
        if(!BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL||input==null||db.isReadOnly()||!db.inTransaction())throw refused();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(host,assets);
        guard.check();var participants=participants(db,input);
        String original=unchangedDigest(db,participants);
        if(input.stage()!=Stage.SEED)verifyProof(db,input,participants,input.proof(),input.stage()==Stage.DELETED_READ);
        else try(var c=db.rawQuery("SELECT count(*) FROM world_events WHERE world_id=? AND summary IN (?,?,?)",new Object[]{input.worldId(),"P7 合成公开动态"+input.suffix(),"P7 合成用户参与动态"+input.suffix(),"P7 合成角色私密动态"+input.suffix()})){
            if(!c.moveToFirst()||c.getInt(0)!=0||c.moveToNext())throw refused();
        }
        String script;
        try(var in=host.getAssets().open("kanata-sqlite-native-activity.js")){
            script=new String(in.readAllBytes(),StandardCharsets.UTF_8);
        }
        try(var in=host.getAssets().open("kanata-sqlite-native-activity-statements.json")){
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
        var request=new JSONObject().put("worldId",input.worldId()).put("otherWorldId",participants.otherWorld())
                .put("actors",new JSONArray().put(participants.a()).put(participants.b())).put("stage",input.stageName())
                .put("channel",input.channel()).put("groupId",input.groupId());
        if(input.proof()!=null)request.put("proof",input.proof().json());
        var scope=new JSONObject().put("mode","activity-fixture")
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
                web.addJavascriptInterface(bridge,"P7ActivityFixture");
                web.loadDataWithBaseURL("https://p7-activity.invalid/",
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
            throw new IllegalStateException("P7_ACTIVITY_NATIVE_TIMEOUT");
        }finally{
            bridge.open.set(false);
            for(Call pending;(pending=bridge.queue.poll())!=null;)pending.answer().complete(REFUSED);
            onMain(()->{WebView web=view.getAndSet(null);if(web!=null){
                web.removeJavascriptInterface("P7ActivityFixture");web.stopLoading();web.destroy();
            }});
        }
    }
    private static Receipt verifyReceipt(SQLiteDatabase db,Request input,Participants p,JSONObject receipt,String original)throws Exception{
        if(receipt.length()!=9||!input.channel().equals(receipt.getString("channel"))||!input.stageName().equals(receipt.getString("stage"))||!receipt.getBoolean("ordinaryHidden")
                ||!receipt.getBoolean("godExplicit")||!receipt.getBoolean("foreignDenied")||!receipt.getBoolean("actorDenied")
                ||input.deleted()!=receipt.getBoolean("deleted"))throw refused();
        var proof=Proof.parse(receipt.getJSONObject("proof"));
        if(input.proof()!=null&&!input.proof().equals(proof))throw refused();
        verifyProof(db,input,p,proof,input.deleted());
        if(!original.equals(unchangedDigest(db,p)))throw refused();
        return new Receipt(proof,original,verifyUsage(db,receipt.getJSONObject("usage")));
    }
    // Independent bounded native row scan for the disposable fixture only.
    // Production aggregation uses grouped SQL, not this assertion oracle.
    private static final String[] PURPOSES={"chat","memory","summary","world","proactive","life","legacy"};
    private static final String[] COUNTS={"count","succeeded","failed","pending","actualCount","estimatedCount",
            "actualInput","actualOutput","estimatedInput","estimatedOutput","unpriced"};
    private static final class UsageTotals {
        final long[] counts=new long[COUNTS.length];
        final long[] priced=new long[2];
        final double[] low=new double[2],high=new double[2];
        void add(Cursor c)throws Exception{
            counts[0]++;
            switch(c.getString(1)){case "succeeded"->counts[1]++;case "failed"->counts[2]++;case "pending"->counts[3]++;default->throw refused();}
            boolean actual=!c.isNull(6);
            if(actual==c.isNull(7))throw refused();
            long input=c.getLong(actual?6:4),output=c.getLong(actual?7:5);
            if(input<0||output<0)throw refused();
            counts[actual?4:5]++;
            counts[actual?6:8]=Math.addExact(counts[actual?6:8],input);
            counts[actual?7:9]=Math.addExact(counts[actual?7:9],output);
            double hit,miss,out;
            String model=c.getString(2);
            if(c.getInt(3)!=1){counts[10]++;return;}
            switch(model){
                case "deepseek-flash","deepseek-v4-flash","deepseek-v4-flash-vision-exp"->{hit=.04;miss=2;out=8;}
                case "deepseek-v4-pro"->{hit=.30;miss=9;out=27;}
                default->{counts[10]++;return;}
            }
            if("pending".equals(c.getString(1)))return;
            double minInput,maxInput;
            if(actual&&!c.isNull(8)){
                long cache=c.getLong(8);
                if(cache<0||cache>input)throw refused();
                minInput=maxInput=cache*hit+(input-cache)*miss;
            }else{minInput=input*hit;maxInput=input*miss;}
            int b=actual?0:1;
            priced[b]++;
            low[b]+=(minInput+output*out)/2e6;high[b]+=(maxInput+output*out)/1e6;
        }
        void verify(JSONObject dto)throws Exception{
            if(dto.length()!=COUNTS.length+2)throw refused();
            for(int i=0;i<COUNTS.length;i++)if(dto.getLong(COUNTS[i])!=counts[i])throw refused();
            for(int i=0;i<2;i++){
                var cost=dto.getJSONObject(i==0?"actualCost":"estimatedCost");
                if(cost.length()!=3||cost.getLong("count")!=priced[i]
                    ||!close(cost.getDouble("minimumCny"),low[i])||!close(cost.getDouble("maximumCny"),high[i]))throw refused();
            }
        }
        private static boolean close(double a,double b){return Double.isFinite(a)&&Math.abs(a-b)<=Math.max(1e-12,Math.abs(b)*1e-10);}
    }
    private static long verifyUsage(SQLiteDatabase db,JSONObject report)throws Exception{
        if(report.length()!=4||!"deepseek-cny-20261028-range-v1".equals(report.getString("priceVersion"))
                ||!"https://api-docs.deepseek.com/zh-cn/quick_start/pricing/".equals(report.getString("priceSource")))throw refused();
        var total=new UsageTotals();var per=new java.util.LinkedHashMap<String,UsageTotals>();
        for(String purpose:PURPOSES)per.put(purpose,new UsageTotals());
        try(var c=db.rawQuery("SELECT coalesce(purpose,'legacy'),status,model,official_provider,estimated_input_tokens,estimated_output_tokens,prompt_tokens,completion_tokens,cache_hit_tokens FROM usage_events ORDER BY world_id,id",new Object[0])){
            while(c.moveToNext()){
                if(total.counts[0]>=5000)throw refused();
                var bucket=per.get(c.getString(0));if(bucket==null)throw refused();
                total.add(c);bucket.add(c);
            }
        }
        if(total.counts[0]==0)throw refused();
        total.verify(report.getJSONObject("total"));
        var list=report.getJSONArray("purposes");
        if(list.length()!=PURPOSES.length)throw refused();
        for(int i=0;i<PURPOSES.length;i++){
            var row=list.getJSONObject(i);
            if(row.length()!=2||!PURPOSES[i].equals(row.getString("purpose")))throw refused();
            per.get(PURPOSES[i]).verify(row.getJSONObject("totals"));
        }
        return total.counts[0];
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
