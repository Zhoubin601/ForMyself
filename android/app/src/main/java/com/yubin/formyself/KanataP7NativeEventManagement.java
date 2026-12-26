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

/** Signed disposable owner-event mutation. Only the worker's reviewed plan is
 * passed to a network-disabled fixed asset; preview can execute only exact
 * temporary plan statements and never write persistent events or memories. */
final class KanataP7NativeEventManagement {
    private static final int MAX_CHARS=2*1024*1024;
    private static final String REFUSED="{\"ok\":false}";
    private static final long MAX=9007199254740991L;
    private static final Map<String,String> MODES=Map.ofEntries(
        Map.entry("00255b3d85419289b074cb54b9e248ef68f467cd50e659c5cbd99febf8ab46f2","query"),
        Map.entry("03ec3ae6ca5767a27851178c1c724aa1fc3a30d3904bb72da4aeb699c075a64d","query"),
        Map.entry("05af21e4ffde4242fd948075899ef5776e46bef4a6e6000420cf6df8043080e4","write"),
        Map.entry("0689c2b5d7a6f59069bb66416958be18471c7729ef944a31dec7b7388f97f29b","write"),
        Map.entry("0712d345c0b9996495ff56e8783d7b6de242339b15ec4991f800995ae2111570","query"),
        Map.entry("0ad3adbd90c6e28568708b864f9964bf94c54ec7518e45af365f07997f148492","write"),
        Map.entry("0cfc7a7821255124206b0cf80519dcb1a419d77327415274c1d4cfe38c120c0b","query"),
        Map.entry("0d73258c7c50b363b3e26157d14d95ab93eaf6cc986796c1994f2c17bae192e9","query"),
        Map.entry("14493dfe80397165427ca24823ebc23d1e57c03d582868a9c2d5da772a20d4db","query"),
        Map.entry("149c9fe34e0d56d8a79d0dd77d704e79d4da244148ca59525f77635dba850056","write"),
        Map.entry("18156ca3818824a3c833d77526df80bc59f2039582d3fde8b569aeba992f691f","query"),
        Map.entry("2080b0eb5965bb4c587d686871c4e19d45ce58696e5f05b35ce5a825db2979e4","query"),
        Map.entry("216053d7122cd3047fafeb318310c74c46b780f35d6527338e9e169f7398d797","ddl"),
        Map.entry("22baf9a94ae223c7c54970e116d373be199276ad2fd42be512a153d7c081078b","query"),
        Map.entry("2a6509c31e58d8ac70a40ca323599278babcab5df077e0fc2f4dde2f4633fc4b","write"),
        Map.entry("2fba067cedc648651e3b983b38257fa4d19266142970e8d895664c4869ef581b","query"),
        Map.entry("378bbba5a000356815e65d579d67134dea33bfa0b6a54151ec9200ca484d84ae","query"),
        Map.entry("3bf60b07bfd10f9896e2184cced316acfb3c9855e257c862fbe57137186c99fb","query"),
        Map.entry("40cc5486e57b2b0e6c684f32b1363cee780f10f88085b27cfd34141b33341d90","query"),
        Map.entry("416010a310fa8c494299ba97a8ade892c1e789aeb9e5df10efd29aa08448fa87","query"),
        Map.entry("436f4d48e481c5b9564400f74c22a8905d544fbdbbc19df780aa6a85c2acb554","write"),
        Map.entry("439ff31154e005d76f91d846d7915f5c49e5d032c71e70c233abd1a87e861a33","write"),
        Map.entry("4492bee238f891eb123b37c5cacc7ff6c54b8040cb4ef1c827b8648e0c64c652","query"),
        Map.entry("48c3355dbb6d4312f263dba4a4ca1e548d4fb362de1bd37b8ad25182dd498cec","query"),
        Map.entry("4975075cae7d4b06d33753910490d62a1d86c0e0861ad4c3bb2c2635b319b967","query"),
        Map.entry("4aa75670297d9172a4240c6ab04e24bd2e227d57407ac89c18207a10e965f2d7","query"),
        Map.entry("4c7f0f438d33ae6a412107d40ebebd777d0f7f55c088989241cecab71c960c3e","write"),
        Map.entry("51a8b0449bccdfa6a4bb44186910ca1d4325ff22aba1de2fc56e4c3a73e2fba3","query"),
        Map.entry("5db8aef9fa976357e6fa24bab5edc6c702202650388c07650a105ba80d7ce23b","ddl"),
        Map.entry("5e930de6b99610d90a26477ebf3e1f97ca0ee1a8a0e561bae2516cceb4e01b01","write"),
        Map.entry("62a7b51a497cf60cd0b0c900a49aa2688394565ed664f4df2779cca970805360","query"),
        Map.entry("6b852579bbb7421d1d8c42645e42ec8e519b38f66aedd050ca536c4fbdd55447","query"),
        Map.entry("74bbe16a3393d0f5f9f0660a3a89e074415222880ef1a7d5c68cd42ad363807c","write"),
        Map.entry("76e6d2ac1c709b0db955f1ca8d72ac438c52e1867c66b222b303c35bee2ce10d","write"),
        Map.entry("7edc19f239b5681b22bacf359a7e2a8f822f85da93e00d88a9dac85613d7b626","query"),
        Map.entry("8179fdd8eb9ce21a8c6d5fe96c878247365335b6f9dc880e020dadcad3019365","query"),
        Map.entry("83403a1c31f81d97f3fb27692a1e9e98fa5e772f0057ef2252756365d93fd9a8","ddl"),
        Map.entry("853b05126557006d3555b3011a409797d9c4a6700b83e3d4341c32d1b1a1ecf8","ddl"),
        Map.entry("854d7ec9c07dc872d91e08cdaac89172182365e661c8f635b5928a17b9c9d08c","ddl"),
        Map.entry("8772c38c173327bb7186f490e5860e2e3f6d5f840da9557ceeb8aadabf6b8f59","write"),
        Map.entry("87fc1785c867593b5ad63d6f3899c91a8db06d64eaec0759a94f80dd882c0c21","query"),
        Map.entry("8e04f8cc1ee872c2b5b661262a73d1247a55b0449757ee795450b51babfec0f6","write"),
        Map.entry("8e2ccba4195dc849d6905cd412a2bec147f05687d6feecd151c770aae3574b70","write"),
        Map.entry("8f1155315c2d33db14eb083de3f6cda52ffb90cc7b01c95e8a4ea14e8a9db0f4","write"),
        Map.entry("9834eeaf16a5c60267ba13995956cf8bd27b6f31718700a5fbe2a10b741b6138","query"),
        Map.entry("9d0173c6b4eed76ccae26817089c9573816308bff98e491775dd41cc39da363f","query"),
        Map.entry("9f72129b256fce7044749ec791511ab374e22fa1722a1a3bcec1c701073050a3","ddl"),
        Map.entry("a3fb9b3e206eb17cd012fed773ddaef39f13ee5d536b418a24db8d2ffbb0ce1a","write"),
        Map.entry("a6991b3ebd85aa81a281771358014ebcdc8cc6458aa3f0f94c1c8142ab4d403e","query"),
        Map.entry("b239c4e36832abee5d98bd2b6048d32d27b6b63e8f1cba41512e2adcdef8c9a8","ddl"),
        Map.entry("b4b664525ca4912085eb838d50196b10e1638c07429fbf2efd8007fcc9b0efe7","query"),
        Map.entry("b687049ddef1a64bdff42405c19f6a650612d2e82020aa5e4ce80ee8c6303694","query"),
        Map.entry("bf8d7a6b08b5a24847c1d33137beff6baf69f47af508f1626fb9b3496e3695c8","ddl"),
        Map.entry("c1172940b51d546601fa8fcd52e00d99f65120c0fc7e20a7a2d25024676ba8cb","write"),
        Map.entry("c28fe8340d6f3047dafbe9f3b56ba5b8aed717e19ee2e4120b54a628d90ee107","write"),
        Map.entry("c82394fbdc64494005b0fab66847aaf509232adf1d1884878507c369d9de886b","ddl"),
        Map.entry("cbe3781f70cf1a5a5b25f34a850d752f8241ea070434f693ac469d513a371e30","query"),
        Map.entry("cc10b369c978a5c66119c56aa8cfc953eaeab8f46568ddc0b846361557674959","query"),
        Map.entry("ccb32770f08bd8d13c1ddd74e2205e214f9bbd5f7f89c3aadd66388d0721ddbb","query"),
        Map.entry("cf27c20c06208ea8113cd2f51ad8660e0bf326e771ee45ebd6e519afee821caa","query"),
        Map.entry("d0fa049544505870c74878e82e788499f56205d5bc7ccd9dd084b56ab86a1ebd","write"),
        Map.entry("d5f0423be751d13abefa7fe4078a807875975256c29f32c509e3af3d12413a39","query"),
        Map.entry("d747b817de7ad24c33268a93ee3977357943f7a31488ffe6a8f6345f74624e6c","query"),
        Map.entry("d85b74dfa6e945da2572060b981181858c21479540ffd91b3b1cdee6dca192b8","write"),
        Map.entry("dad9653b2cbe70bf0009e7d157e3a41901ed190846b9dde0a7b5c0d3e79f23d7","write"),
        Map.entry("df2fd0c123ebdbba456390ec8f6c306bafd3cc150393d3e25227bd80282439bc","ddl"),
        Map.entry("e1f064445dc9053e2fc34707cef33bdbe271395e52879801a3f7b49cd4344ea3","query"),
        Map.entry("e23c637479cefd1bf2941297d10d2b8df4f1c2bd127da53a9d3daf55d96567fc","ddl"),
        Map.entry("e7ccdb0ab5451cc107f6dbfb832d415d5b52af96a7e3c9b93fd41616772ac566","query"),
        Map.entry("e7f6ffce30c9cd75eb99deb470f6110f296135fc3905f2f1f4286898f839e6ec","query"),
        Map.entry("eb0ad0955753ec6e8cf4b9d10a4161c5114711ad122582a8974f0c73e6402355","write"),
        Map.entry("f7015d0ca763ed1e57fffa9bc4e582b8cc1fc73fb8176f67978c7805c9f175b0","write"));
    private static final Map<String,String> PREVIEW_MODES=Map.ofEntries(
        Map.entry("0689c2b5d7a6f59069bb66416958be18471c7729ef944a31dec7b7388f97f29b","write"),
        Map.entry("14493dfe80397165427ca24823ebc23d1e57c03d582868a9c2d5da772a20d4db","query"),
        Map.entry("149c9fe34e0d56d8a79d0dd77d704e79d4da244148ca59525f77635dba850056","write"),
        Map.entry("2080b0eb5965bb4c587d686871c4e19d45ce58696e5f05b35ce5a825db2979e4","query"),
        Map.entry("216053d7122cd3047fafeb318310c74c46b780f35d6527338e9e169f7398d797","ddl"),
        Map.entry("378bbba5a000356815e65d579d67134dea33bfa0b6a54151ec9200ca484d84ae","query"),
        Map.entry("3bf60b07bfd10f9896e2184cced316acfb3c9855e257c862fbe57137186c99fb","query"),
        Map.entry("40cc5486e57b2b0e6c684f32b1363cee780f10f88085b27cfd34141b33341d90","query"),
        Map.entry("416010a310fa8c494299ba97a8ade892c1e789aeb9e5df10efd29aa08448fa87","query"),
        Map.entry("48c3355dbb6d4312f263dba4a4ca1e548d4fb362de1bd37b8ad25182dd498cec","query"),
        Map.entry("4aa75670297d9172a4240c6ab04e24bd2e227d57407ac89c18207a10e965f2d7","query"),
        Map.entry("51a8b0449bccdfa6a4bb44186910ca1d4325ff22aba1de2fc56e4c3a73e2fba3","query"),
        Map.entry("5e930de6b99610d90a26477ebf3e1f97ca0ee1a8a0e561bae2516cceb4e01b01","write"),
        Map.entry("62a7b51a497cf60cd0b0c900a49aa2688394565ed664f4df2779cca970805360","query"),
        Map.entry("6b852579bbb7421d1d8c42645e42ec8e519b38f66aedd050ca536c4fbdd55447","query"),
        Map.entry("83403a1c31f81d97f3fb27692a1e9e98fa5e772f0057ef2252756365d93fd9a8","ddl"),
        Map.entry("853b05126557006d3555b3011a409797d9c4a6700b83e3d4341c32d1b1a1ecf8","ddl"),
        Map.entry("854d7ec9c07dc872d91e08cdaac89172182365e661c8f635b5928a17b9c9d08c","ddl"),
        Map.entry("9f72129b256fce7044749ec791511ab374e22fa1722a1a3bcec1c701073050a3","ddl"),
        Map.entry("a6991b3ebd85aa81a281771358014ebcdc8cc6458aa3f0f94c1c8142ab4d403e","query"),
        Map.entry("b4b664525ca4912085eb838d50196b10e1638c07429fbf2efd8007fcc9b0efe7","query"),
        Map.entry("bf8d7a6b08b5a24847c1d33137beff6baf69f47af508f1626fb9b3496e3695c8","ddl"),
        Map.entry("c82394fbdc64494005b0fab66847aaf509232adf1d1884878507c369d9de886b","ddl"),
        Map.entry("cbe3781f70cf1a5a5b25f34a850d752f8241ea070434f693ac469d513a371e30","query"),
        Map.entry("cc10b369c978a5c66119c56aa8cfc953eaeab8f46568ddc0b846361557674959","query"),
        Map.entry("ccb32770f08bd8d13c1ddd74e2205e214f9bbd5f7f89c3aadd66388d0721ddbb","query"),
        Map.entry("d5f0423be751d13abefa7fe4078a807875975256c29f32c509e3af3d12413a39","query"),
        Map.entry("dad9653b2cbe70bf0009e7d157e3a41901ed190846b9dde0a7b5c0d3e79f23d7","write"),
        Map.entry("df2fd0c123ebdbba456390ec8f6c306bafd3cc150393d3e25227bd80282439bc","ddl"),
        Map.entry("e1f064445dc9053e2fc34707cef33bdbe271395e52879801a3f7b49cd4344ea3","query"),
        Map.entry("e23c637479cefd1bf2941297d10d2b8df4f1c2bd127da53a9d3daf55d96567fc","ddl"),
        Map.entry("e7f6ffce30c9cd75eb99deb470f6110f296135fc3905f2f1f4286898f839e6ec","query"));
    private static final java.util.Set<String> DDL=java.util.Set.of("216053d7122cd3047fafeb318310c74c46b780f35d6527338e9e169f7398d797","5db8aef9fa976357e6fa24bab5edc6c702202650388c07650a105ba80d7ce23b","83403a1c31f81d97f3fb27692a1e9e98fa5e772f0057ef2252756365d93fd9a8","853b05126557006d3555b3011a409797d9c4a6700b83e3d4341c32d1b1a1ecf8","854d7ec9c07dc872d91e08cdaac89172182365e661c8f635b5928a17b9c9d08c","9f72129b256fce7044749ec791511ab374e22fa1722a1a3bcec1c701073050a3","b239c4e36832abee5d98bd2b6048d32d27b6b63e8f1cba41512e2adcdef8c9a8","bf8d7a6b08b5a24847c1d33137beff6baf69f47af508f1626fb9b3496e3695c8","c82394fbdc64494005b0fab66847aaf509232adf1d1884878507c369d9de886b","df2fd0c123ebdbba456390ec8f6c306bafd3cc150393d3e25227bd80282439bc","e23c637479cefd1bf2941297d10d2b8df4f1c2bd127da53a9d3daf55d96567fc");
    private static final java.util.Set<String> IDS=MODES.keySet();
    private record Call(String json,CompletableFuture<String> answer){}
    private KanataP7NativeEventManagement(){}
    private static IllegalStateException refused(){return new IllegalStateException("P7_EVENT_MANAGEMENT_REFUSED");}
    private static void need(boolean ok){if(!ok)throw refused();}
    private static String ok(Object value)throws Exception{return new JSONObject().put("ok",true).put("value",value).toString();}
    private static void onMain(Runnable action)throws Exception{
        if(Looper.myLooper()==Looper.getMainLooper())throw refused();
        var task=new FutureTask<Void>(action,null);
        if(!new Handler(Looper.getMainLooper()).post(task))throw refused();
        try{task.get(30,TimeUnit.SECONDS);}catch(Exception e){task.cancel(false);throw e;}
    }
    private static final String ROOT="SELECT revision,status FROM world_events WHERE world_id=? AND id=?";
    private static final String REPLACEMENT="SELECT status,revision,replaces_event_id,substr(summary,1,2001) AS summary FROM world_events WHERE world_id=? AND id=?";
    private static final String RECEIPT="SELECT fingerprint,result_id FROM domain_command_receipts WHERE command_key=?";
    private static final String OUTCOME_AUDIT="SELECT count(*) AS n FROM event_audits WHERE world_id=? AND event_id=? AND previous_revision=? AND next_revision=? AND json_extract(next_json,'$.status')='revoked' AND json_extract(extensions_json,'$.revocationSignature') IS NOT NULL";
    private static final String OUTCOME_REPLACEMENT="SELECT status,revision,replaces_event_id FROM world_events WHERE world_id=? AND id=?";
    private static final String AUDIT="SELECT count(*) AS n FROM event_audits WHERE world_id=? AND event_id=? AND previous_revision=? AND next_revision=? AND json_extract(extensions_json,'$.revocationSignature')=?";
    private static String checked(JSONObject catalog,String sql,int arity)throws Exception{
        var e=catalog.getJSONObject("statements").getJSONObject(KanataDurableTxControl.sha256Hex(sql.getBytes(StandardCharsets.UTF_8)));
        need("business".equals(e.getString("phase"))&&"query".equals(e.getString("mode"))&&arity==e.getInt("arity")&&sql.equals(e.getString("sql")));
        return sql;
    }
    private record Root(long revision,String status){}
    private static Root root(SQLiteDatabase db,JSONObject catalog,String world,String event)throws Exception{
        try(var row=db.rawQuery(checked(catalog,ROOT,2),new Object[]{world,event})){
            need(row.moveToFirst()&&row.getType(0)==Cursor.FIELD_TYPE_INTEGER&&row.getType(1)==Cursor.FIELD_TYPE_STRING);
            long rev=row.getLong(0);String status=row.getString(1);
            need(rev>=1&&rev<=MAX&&java.util.Set.of("candidate","committed","revoked","needsReview").contains(status)&&!row.moveToNext());
            return new Root(rev,status);
        }
    }
    record Action(String world,String event,boolean preview,KanataP7NativeEventReview.State prior,String decision,String summary){
        Action{
            KanataP7NativeEventReview.id(world,128);KanataP7NativeEventReview.id(event,200);
            need(prior==null||prior.plan().worldId().equals(world)&&prior.plan().eventId().equals(event));
            if(preview)need(decision==null&&summary==null&&(prior==null||!prior.complete()));
            else KanataP7NativeEventReview.decision(prior,decision,summary);
        }
        JSONObject wire()throws Exception{
            var req=new JSONObject().put("stage",preview?"preview":"confirm").put("worldId",world).put("eventId",event);
            if(preview&&prior!=null)req.put("cursor",prior.cursorJson());
            if(!preview){
                req.put("plan",new JSONObject(prior.plan().wire()));
                if(decision!=null)req.put("decision",decision);
                if(summary!=null)req.put("summary",summary);
            }
            return req;
        }
    }
    record Commit(String world,String event,String ticket,long revoked,long needsReview,String replacementId,long rootRevision){
        Map<String,Object> wire(){
            if(replacementId==null)return Map.of("worldId",world,"eventId",event,"ticket",ticket,"revoked",revoked,"needsReview",needsReview,"rootRevision",rootRevision);
            return Map.of("worldId",world,"eventId",event,"ticket",ticket,"revoked",revoked,"needsReview",needsReview,"rootRevision",rootRevision,"replacementId",replacementId);
        }
        @Override public String toString(){return "EventManagementCommit[redacted]";}
    }
    record Result(KanataP7NativeEventReview.Page page,Commit commit){}
    private static Result verify(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,Action action,Root before,JSONObject receipt)throws Exception{
        guard.check();var after=root(db,catalog,action.world,action.event);
        if(action.preview){
            var page=KanataP7NativeEventReview.Page.parse(receipt);var plan=page.plan();
            need(after.equals(before)&&action.world.equals(plan.worldId())&&action.event.equals(plan.eventId())&&plan.rootRevision()==before.revision
                &&(action.prior==null||action.prior.plan().equals(plan)));
            guard.check();return new Result(page,null);
        }
        var plan=action.prior.plan();
        long wantReview="mark-needs-review".equals(action.decision)?plan.uncertainCount():0;
        if(action.summary==null)KanataP7NativeEventReview.exact(receipt,"stage","worldId","eventId","revoked","needsReview");
        else KanataP7NativeEventReview.exact(receipt,"stage","worldId","eventId","revoked","needsReview","id");
        need("confirm".equals(KanataP7NativeEventReview.text(receipt,"stage",8))
            &&action.world.equals(KanataP7NativeEventReview.text(receipt,"worldId",128))&&action.event.equals(KanataP7NativeEventReview.text(receipt,"eventId",200))
            &&KanataP7NativeEventReview.number(receipt,"revoked",1,MAX)==plan.revokeCount()
            &&KanataP7NativeEventReview.number(receipt,"needsReview",0,MAX)==wantReview
            &&after.status.equals("revoked")&&after.revision==before.revision+1);
        guard.check();try(var row=db.rawQuery(checked(catalog,AUDIT,5),new Object[]{action.world,action.event,before.revision,after.revision,plan.signature()})){
            need(row.moveToFirst()&&row.getType(0)==Cursor.FIELD_TYPE_INTEGER&&row.getLong(0)==1&&!row.moveToNext());
        }
        String replacement=null;
        if(action.summary!=null){
            replacement=KanataP7NativeEventReview.id(KanataP7NativeEventReview.text(receipt,"id",200),200);
            need(!replacement.equals(action.event));guard.check();
            try(var row=db.rawQuery(checked(catalog,REPLACEMENT,2),new Object[]{action.world,replacement})){
                need(row.moveToFirst()&&"candidate".equals(row.getString(0))&&row.getLong(1)==1&&action.event.equals(row.getString(2))
                    &&action.summary.equals(row.getString(3))&&!row.moveToNext());
            }
        }
        guard.check();return new Result(null,new Commit(action.world,action.event,action.prior.ticket(),plan.revokeCount(),wantReview,replacement,after.revision));
    }
    static Map<String,Object> inspectOutcome(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,KanataP7NativeChatCommand.Request request)throws Exception{
        need(BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL&&request!=null&&request.kind()==KanataP7NativeChatCommand.Kind.INSPECT_WORLD_EVENT_REVIEW_OUTCOME
            &&request.payload()==null&&request.expectedRevision()>=1&&request.expectedRevision()<MAX);
        String world=request.worldId(),event=request.conversationId(),ticket=KanataP7NativeEventReview.ticket(request.text());
        boolean correction="correct".equals(request.cursor());need(correction||"revoke".equals(request.cursor()));
        KanataP7NativeWorldActivityView.identity(KanataP7NativeWorldActivityViewSql.bindForEventReview(db,catalog,guard),guard::check,world);
        guard.check();var current=root(db,catalog,world,event);
        String key=new JSONArray().put(correction?"event:correct-confirmed":"event:revoke-confirmed").put(world).put(event).put("event-management-"+ticket).toString();
        String resultId=null;
        try(var row=db.rawQuery(checked(catalog,RECEIPT,1),new Object[]{key})){
            if(row.moveToFirst()){
                need(row.getType(0)==Cursor.FIELD_TYPE_STRING&&row.getString(0).matches("[a-f0-9]{64}"));
                resultId=KanataP7NativeEventReview.id(row.getString(1),200);need(!row.moveToNext());
            }
        }
        guard.check();
        if(resultId==null)return Map.of("worldId",world,"eventId",event,"ticket",ticket,"rootRevision",request.expectedRevision(),
            "currentRevision",current.revision,"currentStatus",current.status,"status","notRecorded");
        need(current.status.equals("revoked")&&current.revision==request.expectedRevision()+1);
        try(var row=db.rawQuery(checked(catalog,OUTCOME_AUDIT,4),new Object[]{world,event,request.expectedRevision(),current.revision})){
            need(row.moveToFirst()&&row.getType(0)==Cursor.FIELD_TYPE_INTEGER&&row.getLong(0)==1&&!row.moveToNext());
        }
        if(correction){
            need(!resultId.equals(event));guard.check();
            try(var row=db.rawQuery(checked(catalog,OUTCOME_REPLACEMENT,2),new Object[]{world,resultId})){
                need(row.moveToFirst()&&java.util.Set.of("candidate","committed","revoked","needsReview").contains(row.getString(0))
                    &&row.getLong(1)>=1&&event.equals(row.getString(2))&&!row.moveToNext());
            }
            guard.check();return Map.of("worldId",world,"eventId",event,"ticket",ticket,"rootRevision",request.expectedRevision(),
                "currentRevision",current.revision,"currentStatus",current.status,"status","confirmed","replacementId",resultId);
        }
        need(resultId.equals(event));guard.check();
        return Map.of("worldId",world,"eventId",event,"ticket",ticket,"rootRevision",request.expectedRevision(),
            "currentRevision",current.revision,"currentStatus",current.status,"status","confirmed");
    }
    private static void checkedManifest(Context context,JSONObject catalog,String file,Map<String,String> modes)throws Exception{
        try(var in=context.getAssets().open(file)){
            var allow=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));need(allow.length()==modes.size());
            for(var mode:modes.entrySet()){
                need(mode.getValue().equals(allow.getString(mode.getKey())));
                var statement=catalog.getJSONObject("statements").getJSONObject(mode.getKey());
                need("business".equals(statement.getString("phase"))&&mode.getValue().equals(statement.getString("mode"))
                    &&mode.getKey().equals(KanataDurableTxControl.sha256Hex(statement.getString("sql").getBytes(StandardCharsets.UTF_8))));
            }
        }
    }
    private static Result executePinned(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,Action action)throws Exception{
        need(BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL&&context!=null&&"com.yubin.formyself".equals(context.getPackageName())
            &&action!=null&&!db.isReadOnly()&&db.inTransaction());
        KanataP7NativeWorldActivityView.identity(KanataP7NativeWorldActivityViewSql.bindForEventReview(db,catalog,guard),guard::check,action.world);
        guard.check();var before=root(db,catalog,action.world,action.event);need(!before.status.equals("revoked")&&before.revision<MAX
            &&(action.prior==null||action.prior.plan().rootRevision()==before.revision));
        String script;try(var in=context.getAssets().open("kanata-sqlite-native-event-management.js")){script=new String(in.readAllBytes(),StandardCharsets.UTF_8);}
        checkedManifest(context,catalog,"kanata-sqlite-native-event-management-statements.json",MODES);
        checkedManifest(context,catalog,"kanata-sqlite-native-event-management-preview-statements.json",PREVIEW_MODES);
        need(script.length()<=MAX_CHARS);
        var scope=new JSONObject().put("key",action.preview?java.util.UUID.randomUUID().toString():action.prior.ticket()).put("now",System.currentTimeMillis()).put("request",action.wire());
        var bridge=new Bridge();var view=new AtomicReference<WebView>();long deadline=SystemClock.elapsedRealtime()+150000L;
        Map<String,String> selected=action.preview?PREVIEW_MODES:MODES;
        try{
            onMain(()->{
                WebView web=new WebView(context);view.set(web);
                var settings=web.getSettings();settings.setJavaScriptEnabled(true);settings.setBlockNetworkLoads(true);
                settings.setAllowFileAccess(false);settings.setAllowContentAccess(false);settings.setJavaScriptCanOpenWindowsAutomatically(false);
                web.setWebViewClient(new WebViewClient(){
                    @Override public boolean shouldOverrideUrlLoading(WebView ignored,WebResourceRequest req){return true;}
                    @Override public boolean shouldOverrideUrlLoading(WebView ignored,String url){return true;}
                });
                web.addJavascriptInterface(bridge,"P7EventManagement");
                web.loadDataWithBaseURL("https://p7-event-management.invalid/",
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
                        String id=req.getString("id");String mode=selected.get(id);
                        need(mode!=null);guard.check();Object value;
                        if("query".equals(op)){need("query".equals(mode));value=query(db,catalog,id,req.getJSONArray("args"));}
                        else{need("ddl".equals(mode)||"write".equals(mode));value=new JSONObject().put("affectedRows",execute(db,catalog,id,req.getJSONArray("args")));}
                        guard.check();call.answer().complete(ok(value));
                    }else if("finish".equals(op)&&req.length()==2){
                        var result=verify(db,catalog,guard,action,before,req.getJSONObject("receipt"));
                        guard.check();call.answer().complete(ok(JSONObject.NULL));return result;
                    }else throw refused();
                }catch(Exception e){call.answer().complete(REFUSED);throw refused();}
            }
            throw refused();
        }finally{
            bridge.open.set(false);for(Call pending;(pending=bridge.queue.poll())!=null;)pending.answer().complete(REFUSED);
            onMain(()->{WebView web=view.getAndSet(null);if(web!=null){web.removeJavascriptInterface("P7EventManagement");web.stopLoading();web.destroy();}});
        }
    }
    static final class Write implements KanataP7NativeScopedWrite{
        private final Action action;private final java.util.function.BooleanSupplier current;
        private Result result;
        Write(Action action,java.util.function.BooleanSupplier current){need(action!=null&&current!=null);this.action=action;this.current=current;}
        @Override public java.util.function.BooleanSupplier current(){return current;}
        @Override public void record(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
            need(result==null&&current.getAsBoolean());result=executePinned(context,db,catalog,guard,action);
        }
        Result result(){need(result!=null);return result;}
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
