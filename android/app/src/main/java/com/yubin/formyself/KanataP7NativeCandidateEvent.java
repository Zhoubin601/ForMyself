package com.yubin.formyself;

import android.content.Context;
import android.database.Cursor;
import java.nio.charset.StandardCharsets;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONObject;
import org.json.JSONArray;
import java.util.Map;

/** Actual signed candidate event domain operation on the pinned native
 * worker. Review state is generated natively; no renderer SQL, effect values
 * or current target state are admitted as authority. */
final class KanataP7NativeCandidateEvent {
    private KanataP7NativeCandidateEvent(){}
    private static final long MAX=9007199254740991L;
    private static void need(boolean ok){if(!ok)throw new IllegalStateException("P7_CANDIDATE_EVENT_REFUSED");}
    private static final Map<String,String> PREVIEW_MODES=Map.ofEntries(
        Map.entry("38dc5f97d7e9ac5cf694a63f0a3e317435d5fb18ae8a84ef70693f45941ef157","query"),
        Map.entry("41b23091450e6464c44a68145d272a51aa4808f3c800374a0f3e9b985a8966ba","query"),
        Map.entry("48c3355dbb6d4312f263dba4a4ca1e548d4fb362de1bd37b8ad25182dd498cec","query"),
        Map.entry("86458950448b69e9e6020cc3e1978c869c60eb59bb528b0eac475f650925aecc","query"),
        Map.entry("8b57a71a64ad16ef517ae5e54c8d8b9b335f01c0b3f7e10bb5a2e11b834a77e2","query"),
        Map.entry("94102deffdf51e19dcc194283d8abd8a99f9a396a4e61f521f78f50bea648e13","query"),
        Map.entry("cbe3781f70cf1a5a5b25f34a850d752f8241ea070434f693ac469d513a371e30","query"),
        Map.entry("e1f064445dc9053e2fc34707cef33bdbe271395e52879801a3f7b49cd4344ea3","query"),
        Map.entry("e5c7eda3b00c9bf6c6f6701cfba0b727f8a5437c55e169d463822b6af2bcd6f6","query"));
    private static final Map<String,String> CONFIRM_MODES=Map.ofEntries(
        Map.entry("03ec3ae6ca5767a27851178c1c724aa1fc3a30d3904bb72da4aeb699c075a64d","query"),
        Map.entry("05e326bcd542a2336ded95139bc8cb42d7ff26e598dbfa5837f56286cc9e9a0d","query"),
        Map.entry("0712d345c0b9996495ff56e8783d7b6de242339b15ec4991f800995ae2111570","query"),
        Map.entry("0e1018e2e47c30c68809ffb6c811d5be20038497a56dcafd92c3540549d86975","query"),
        Map.entry("18156ca3818824a3c833d77526df80bc59f2039582d3fde8b569aeba992f691f","query"),
        Map.entry("1e46e2ce9775ef4edb0a275d29a7581361a2b5d85a1c923ab9cf34e6824f1125","write"),
        Map.entry("22baf9a94ae223c7c54970e116d373be199276ad2fd42be512a153d7c081078b","query"),
        Map.entry("2a6509c31e58d8ac70a40ca323599278babcab5df077e0fc2f4dde2f4633fc4b","write"),
        Map.entry("368df93b9af85122c9e718d6d420f4fd4dbcdbc5e462845533362e3dbcda47b3","query"),
        Map.entry("38dc5f97d7e9ac5cf694a63f0a3e317435d5fb18ae8a84ef70693f45941ef157","query"),
        Map.entry("41b23091450e6464c44a68145d272a51aa4808f3c800374a0f3e9b985a8966ba","query"),
        Map.entry("436f4d48e481c5b9564400f74c22a8905d544fbdbbc19df780aa6a85c2acb554","write"),
        Map.entry("4492bee238f891eb123b37c5cacc7ff6c54b8040cb4ef1c827b8648e0c64c652","query"),
        Map.entry("48c3355dbb6d4312f263dba4a4ca1e548d4fb362de1bd37b8ad25182dd498cec","query"),
        Map.entry("4975075cae7d4b06d33753910490d62a1d86c0e0861ad4c3bb2c2635b319b967","query"),
        Map.entry("4c7f0f438d33ae6a412107d40ebebd777d0f7f55c088989241cecab71c960c3e","write"),
        Map.entry("55a0e3662a749b26cecd3137b0451f49beaff87d2fb3afc1dd9997468388c0ff","write"),
        Map.entry("5b09684a537fec2a904914e7701813e628b14be4254d271e9bb3e7965b04b73a","query"),
        Map.entry("5db8aef9fa976357e6fa24bab5edc6c702202650388c07650a105ba80d7ce23b","ddl"),
        Map.entry("5e846c8e878d32663df415d39d073210fb22bf61c9e306dd44f85da62161bea1","write"),
        Map.entry("5f4ef30b310adbc2cb7368a5a8966710ed427bd4821486eceb2504aea868a281","write"),
        Map.entry("74bbe16a3393d0f5f9f0660a3a89e074415222880ef1a7d5c68cd42ad363807c","write"),
        Map.entry("7b090e29ca3232841513cdd0af8288e4228d1502d5e3424facb84d3c4b0eccd4","write"),
        Map.entry("8179fdd8eb9ce21a8c6d5fe96c878247365335b6f9dc880e020dadcad3019365","query"),
        Map.entry("86458950448b69e9e6020cc3e1978c869c60eb59bb528b0eac475f650925aecc","query"),
        Map.entry("8772c38c173327bb7186f490e5860e2e3f6d5f840da9557ceeb8aadabf6b8f59","write"),
        Map.entry("8b57a71a64ad16ef517ae5e54c8d8b9b335f01c0b3f7e10bb5a2e11b834a77e2","query"),
        Map.entry("8e04f8cc1ee872c2b5b661262a73d1247a55b0449757ee795450b51babfec0f6","write"),
        Map.entry("8e2ccba4195dc849d6905cd412a2bec147f05687d6feecd151c770aae3574b70","write"),
        Map.entry("94102deffdf51e19dcc194283d8abd8a99f9a396a4e61f521f78f50bea648e13","query"),
        Map.entry("9834eeaf16a5c60267ba13995956cf8bd27b6f31718700a5fbe2a10b741b6138","query"),
        Map.entry("9adca01c0fecfc2d904570e4942f5f02ffd03b7777ac4634d6c3d3c48f54727f","query"),
        Map.entry("9d0173c6b4eed76ccae26817089c9573816308bff98e491775dd41cc39da363f","query"),
        Map.entry("a3fb9b3e206eb17cd012fed773ddaef39f13ee5d536b418a24db8d2ffbb0ce1a","write"),
        Map.entry("b02d2aeeafb00d414d31fed25f73a5cc187c2b5d7b3b89d8284885674dbb7aa6","query"),
        Map.entry("b239c4e36832abee5d98bd2b6048d32d27b6b63e8f1cba41512e2adcdef8c9a8","ddl"),
        Map.entry("b687049ddef1a64bdff42405c19f6a650612d2e82020aa5e4ce80ee8c6303694","query"),
        Map.entry("bc7bc4cc4dbb2d315f3aaea4865733133dc5629dc545e0a6145c22c0508f7eb1","query"),
        Map.entry("c28fe8340d6f3047dafbe9f3b56ba5b8aed717e19ee2e4120b54a628d90ee107","write"),
        Map.entry("cbe3781f70cf1a5a5b25f34a850d752f8241ea070434f693ac469d513a371e30","query"),
        Map.entry("de029881887249aeef66376d3d52ad640054299b8957f2b7c9f92e7ce35b0fc5","write"),
        Map.entry("deeb77287ba308d1d585f973ae38687f3f42180aac1ed282de1bcab9b462781e","query"),
        Map.entry("e1f064445dc9053e2fc34707cef33bdbe271395e52879801a3f7b49cd4344ea3","query"),
        Map.entry("e5c7eda3b00c9bf6c6f6701cfba0b727f8a5437c55e169d463822b6af2bcd6f6","query"),
        Map.entry("eb0ad0955753ec6e8cf4b9d10a4161c5114711ad122582a8974f0c73e6402355","write"),
        Map.entry("f7adfff4f67e8ba529d13402176180e7b76d868b6440b3f2a99d8011da02d653","write"),
        Map.entry("f90a6a41a2b1d19ac997f2e482eee740e1c60023c4b8459864af9265133bd6b5","query"));
    private static final Map<String,String> OUTCOME_MODES=Map.ofEntries(
        Map.entry("48c3355dbb6d4312f263dba4a4ca1e548d4fb362de1bd37b8ad25182dd498cec","query"),
        Map.entry("8179fdd8eb9ce21a8c6d5fe96c878247365335b6f9dc880e020dadcad3019365","query"),
        Map.entry("94102deffdf51e19dcc194283d8abd8a99f9a396a4e61f521f78f50bea648e13","query"),
        Map.entry("deeb77287ba308d1d585f973ae38687f3f42180aac1ed282de1bcab9b462781e","query"));
    private static final String PREVIEW="SELECT status,revision,kind,visibility,effective_at,action_instance_id,action_relationship_id,action_location,substr(summary,1,2001) AS summary FROM world_events WHERE world_id=? AND id=?";
    private static final String ACTOR="SELECT revision,mood,energy,location FROM character_instances WHERE world_id=? AND id=?";
    private static final String RELATIONSHIP="SELECT revision,trust,intimacy,understanding FROM relationships WHERE world_id=? AND id=?";
    private static final String ORIGIN="SELECT from_id FROM relationships WHERE world_id=? AND id=?";
    private static final String AUDIT="SELECT count(*) AS n FROM event_audits WHERE world_id=? AND event_id=? AND previous_revision=? AND next_revision=? AND json_extract(previous_json,'$.status')='candidate' AND json_extract(next_json,'$.status')='committed'";
    private static final String EFFECT_COUNT="SELECT count(*) AS n FROM world_effects WHERE world_id=? AND event_id=?";
    private static final String EFFECTS="SELECT target_type,target_id,path,operation,json_extract(value_json,'$') AS value,rule_version FROM world_effects WHERE world_id=? AND event_id=? ORDER BY target_type,target_id,path";
    private static final String RECEIPT="SELECT fingerprint,result_id FROM domain_command_receipts WHERE command_key=?";
    private static String checked(JSONObject catalog,String sql,int arity)throws Exception{
        var entry=catalog.getJSONObject("statements").getJSONObject(KanataDurableTxControl.sha256Hex(sql.getBytes(StandardCharsets.UTF_8)));
        need("business".equals(entry.getString("phase"))&&"query".equals(entry.getString("mode"))&&arity==entry.getInt("arity")&&sql.equals(entry.getString("sql")));
        return sql;
    }
    private static void manifest(Context context,JSONObject catalog)throws Exception{
        try(var in=context.getAssets().open("kanata-sqlite-native-candidate-event-statements.json")){
            var manifest=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
            need(manifest.length()==3);
            for(var stage:Map.of("preview",PREVIEW_MODES,"confirm",CONFIRM_MODES,"outcome",OUTCOME_MODES).entrySet()){
                var expected=stage.getValue();var actual=manifest.getJSONObject(stage.getKey());need(actual.length()==expected.size());
                for(var entry:expected.entrySet()){
                    need(entry.getValue().equals(actual.getString(entry.getKey())));
                    var stmt=catalog.getJSONObject("statements").getJSONObject(entry.getKey());
                    need("business".equals(stmt.getString("phase"))&&entry.getValue().equals(stmt.getString("mode"))
                        &&entry.getKey().equals(KanataDurableTxControl.sha256Hex(stmt.getString("sql").getBytes(StandardCharsets.UTF_8))));
                }
            }
        }
    }
    private static void base(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,String world)throws Exception{
        need((BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL||KanataP7NativeChatPlugin.productBuild(context))&&context!=null&&"com.yubin.formyself".equals(context.getPackageName())
            &&db!=null&&db.isOpen()&&(db.isReadOnly()||db.inTransaction()));
        KanataP7NativeWorldActivityView.identity(KanataP7NativeWorldActivityViewSql.bindForEventReview(db,catalog,guard),guard::check,world);
        guard.check();
    }
    private static boolean scalarEquals(Cursor row,int col,Object value){
        if(value instanceof String s)return row.getType(col)==Cursor.FIELD_TYPE_STRING&&s.equals(row.getString(col));
        if(value instanceof Number n)return (row.getType(col)==Cursor.FIELD_TYPE_INTEGER||row.getType(col)==Cursor.FIELD_TYPE_FLOAT)
            &&row.getDouble(col)==n.doubleValue();
        return false;
    }
    private static void verifyProjection(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,KanataP7NativeCandidateReview.Projection p)throws Exception{
        guard.check();
        try(var row=db.rawQuery(checked(catalog,PREVIEW,2),new Object[]{p.worldId(),p.eventId()})){
            need(row.moveToFirst()&&"candidate".equals(row.getString(0))&&row.getLong(1)==p.revision()
                &&(row.isNull(2)?"note":row.getString(2)).equals(p.kind())&&p.visibility().equals(row.getString(3))
                &&p.effectiveAt()==row.getLong(4)&&p.summary().equals(row.getString(8)));
            for(int i=0;i<3;i++){
                String key=ListNames.ACTION[i];int col=5+i;String expected=p.action().get(key);
                need(expected==null?row.isNull(col):expected.equals(row.getString(col)));
            }
            need(!row.moveToNext());
        }
        for(var effect:p.effects()){
            guard.check();boolean actor="instance".equals(effect.targetType());
            try(var row=db.rawQuery(checked(catalog,actor?ACTOR:RELATIONSHIP,2),new Object[]{p.worldId(),effect.targetId()})){
                int col=actor?switch(effect.path()){case "state.mood"->1;case "state.energy"->2;case "state.location"->3;default->-1;}:
                    switch(effect.path()){case "dimensions.trust"->1;case "dimensions.understanding"->3;default->-1;};
                need(col>0&&row.moveToFirst()&&row.getLong(0)==effect.targetRevision()&&scalarEquals(row,col,effect.current())&&!row.moveToNext());
            }
        }
        if("support".equals(p.kind())||"conflict".equals(p.kind())){
            String from;
            try(var row=db.rawQuery(checked(catalog,ORIGIN,2),new Object[]{p.worldId(),p.action().get("relationshipId")})){
                need(row.moveToFirst());from=KanataP7NativeEventReview.id(row.getString(0),200);need(!row.moveToNext());
            }
            try(var row=db.rawQuery(checked(catalog,ACTOR,2),new Object[]{p.worldId(),from})){
                boolean actor=row.moveToFirst();need(p.effects().size()==(actor?3:2));
                if(actor)need(from.equals(p.effects().get(2).targetId())&&!row.moveToNext());
            }
        }
        guard.check();try(var row=db.rawQuery(checked(catalog,EFFECT_COUNT,2),new Object[]{p.worldId(),p.eventId()})){
            need(row.moveToFirst()&&row.getLong(0)==0&&!row.moveToNext());
        }
    }
    private static final class ListNames{private static final String[] ACTION={"instanceId","relationshipId","location"};}
    private static JSONObject scope(String stage,String world,String event,long revision,KanataP7NativeCandidateReview.Projection projection)throws Exception{
        var req=new JSONObject().put("stage",stage).put("worldId",world).put("eventId",event).put("revision",revision);
        if(projection!=null)req.put("expected",new JSONObject(projection.wire()));
        return new JSONObject().put("key",java.util.UUID.randomUUID().toString()).put("now",System.currentTimeMillis()).put("request",req);
    }
    static KanataP7NativeCandidateReview.Projection preview(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,
            KanataP7NativeChatCommand.Request request)throws Exception{
        need(request!=null&&request.kind()==KanataP7NativeChatCommand.Kind.PREVIEW_CANDIDATE_EVENT&&"god".equals(request.text())
            &&request.cursor()==null&&request.payload()==null&&request.expectedRevision()>=1&&request.expectedRevision()<MAX);
        String world=request.worldId(),event=request.conversationId();base(context,db,catalog,guard,world);manifest(context,catalog);
        return KanataP7NativeDetachedEventBridge.run(context,db,catalog,guard,"kanata-sqlite-native-candidate-event.js","P7CandidateEvent",
            "https://p7-candidate-event.invalid/",scope("preview",world,event,request.expectedRevision(),null),PREVIEW_MODES,receipt->{
                var p=KanataP7NativeCandidateReview.Projection.parse(receipt);
                need(world.equals(p.worldId())&&event.equals(p.eventId())&&p.revision()==request.expectedRevision());
                verifyProjection(db,catalog,guard,p);return p;
            });
    }
    private static String receiptKey(String world,String event,long revision){
        return new JSONArray().put("event:commit").put(world).put(event).put(Long.toString(revision)).toString();
    }
    private static boolean receiptExists(SQLiteDatabase db,JSONObject catalog,String world,String event,long revision)throws Exception{
        try(var row=db.rawQuery(checked(catalog,RECEIPT,1),new Object[]{receiptKey(world,event,revision)})){
            if(!row.moveToFirst())return false;
            String fingerprint=KanataDurableTxControl.sha256Hex(Long.toString(revision).getBytes(StandardCharsets.UTF_8));
            need(fingerprint.equals(row.getString(0))&&event.equals(row.getString(1))&&!row.moveToNext());return true;
        }
    }
    private static void audit(SQLiteDatabase db,JSONObject catalog,String world,String event,long revision)throws Exception{
        try(var row=db.rawQuery(checked(catalog,AUDIT,4),new Object[]{world,event,revision,revision+1})){
            need(row.moveToFirst()&&row.getLong(0)==1&&!row.moveToNext());
        }
    }
    private static void verifyEffects(SQLiteDatabase db,JSONObject catalog,KanataP7NativeCandidateReview.Projection p)throws Exception{
        var remaining=new java.util.ArrayList<>(p.effects());
        try(var row=db.rawQuery(checked(catalog,EFFECTS,2),new Object[]{p.worldId(),p.eventId()})){
            while(row.moveToNext()){
                int index=-1;
                for(int i=0;i<remaining.size();i++){
                    var effect=remaining.get(i);
                    if(effect.targetType().equals(row.getString(0))&&effect.targetId().equals(row.getString(1))
                        &&effect.path().equals(row.getString(2))&&effect.operation().equals(row.getString(3))
                        &&scalarEquals(row,4,effect.value())&&effect.ruleVersion()==row.getLong(5)){index=i;break;}
                }
                need(index>=0);remaining.remove(index);
            }
        }
        need(remaining.isEmpty());
    }
    record Commit(String worldId,String eventId,String ticket,long revision,int effectCount){
        Map<String,Object> wire(){return Map.of("worldId",worldId,"eventId",eventId,"ticket",ticket,"revision",revision,"effectCount",effectCount);}
    }
    private static Commit confirm(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,
            KanataP7NativeCandidateReview.State state)throws Exception{
        var projection=state.projection();String world=projection.worldId(),event=projection.eventId();long revision=projection.revision();
        base(context,db,catalog,guard,world);need(!db.isReadOnly()&&db.inTransaction());manifest(context,catalog);
        verifyProjection(db,catalog,guard,projection);need(!receiptExists(db,catalog,world,event,revision));
        return KanataP7NativeDetachedEventBridge.run(context,db,catalog,guard,"kanata-sqlite-native-candidate-event.js","P7CandidateEvent",
            "https://p7-candidate-event.invalid/",scope("confirm",world,event,revision,projection),CONFIRM_MODES,receipt->{
                KanataP7NativeEventReview.exact(receipt,"stage","worldId","eventId","revision","effectCount");
                need("confirm".equals(KanataP7NativeEventReview.text(receipt,"stage",8))&&world.equals(KanataP7NativeEventReview.text(receipt,"worldId",128))
                    &&event.equals(KanataP7NativeEventReview.text(receipt,"eventId",200))&&KanataP7NativeEventReview.number(receipt,"revision",1,MAX)==revision+1
                    &&KanataP7NativeEventReview.number(receipt,"effectCount",0,3)==projection.effects().size());
                guard.check();try(var row=db.rawQuery(checked(catalog,PREVIEW,2),new Object[]{world,event})){
                    need(row.moveToFirst()&&"committed".equals(row.getString(0))&&row.getLong(1)==revision+1&&!row.moveToNext());
                }
                need(receiptExists(db,catalog,world,event,revision));audit(db,catalog,world,event,revision);verifyEffects(db,catalog,projection);
                guard.check();return new Commit(world,event,state.ticket(),revision+1,projection.effects().size());
            });
    }
    static Map<String,Object> outcome(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,
            KanataP7NativeChatCommand.Request request)throws Exception{
        need(request!=null&&request.kind()==KanataP7NativeChatCommand.Kind.INSPECT_CANDIDATE_EVENT_OUTCOME&&"god".equals(request.text())
            &&request.cursor()==null&&request.payload()==null&&request.expectedRevision()>=1&&request.expectedRevision()<MAX);
        String world=request.worldId(),event=request.conversationId();long revision=request.expectedRevision();
        base(context,db,catalog,guard,world);
        String status;long current;
        try(var row=db.rawQuery(checked(catalog,PREVIEW,2),new Object[]{world,event})){
            need(row.moveToFirst());status=row.getString(0);current=row.getLong(1);
            need(java.util.Set.of("candidate","committed","revoked","needsReview").contains(status)&&current>=1&&current<=MAX&&!row.moveToNext());
        }
        guard.check();boolean recorded=receiptExists(db,catalog,world,event,revision);
        if(recorded){need("committed".equals(status)&&current==revision+1);audit(db,catalog,world,event,revision);}
        guard.check();return Map.of("worldId",world,"eventId",event,"revision",revision,"status",recorded?"confirmed":"notRecorded","currentRevision",current,"currentStatus",status);
    }
    static final class Write implements KanataP7NativeScopedWrite{
        private final KanataP7NativeCandidateReview.State state;private final java.util.function.BooleanSupplier current;
        private Commit receipt;
        Write(KanataP7NativeCandidateReview.State state,java.util.function.BooleanSupplier current){need(state!=null&&current!=null);this.state=state;this.current=current;}
        @Override public java.util.function.BooleanSupplier current(){return current;}
        @Override public void record(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
            need(receipt==null&&current.getAsBoolean());receipt=confirm(context,db,catalog,guard,state);
        }
        Commit receipt(){need(receipt!=null);return receipt;}
    }
}
