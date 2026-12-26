package com.yubin.formyself;

import android.content.Context;
import android.os.SystemClock;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** Signed native foreground candidate for actual rule-window advancement and
 * two-speaker autonomous interaction. Scope, revisions, watermark, time,
 * context, usage and final event all belong to the current native worker.
 * The only transport here is a deterministic offline rehearsal response. */
final class KanataP7NativeSocialDriver {
    record Receipt(String worldId,int windows,int ruleEvents,int socialScenes,String status){
        Map<String,Object> wire(){return Map.of("worldId",worldId,"windows",windows,"ruleEvents",ruleEvents,"socialScenes",socialScenes,"status",status);}
    }
    private final Context context,assets;
    private final KanataDurableTxControl.NativeReplySession worker;
    private final BooleanSupplier current;
    private final KanataDurableTxControl.ProductActiveConversationSession product;
    private final String lease;private final long revision,deadline;
    private KanataP7NativeSocialDriver(Context context,Context assets,KanataDurableTxControl.NativeReplySession worker,BooleanSupplier current){
        this(context,assets,worker,current,null,null,0,0);
    }
    private KanataP7NativeSocialDriver(Context context,Context assets,KanataDurableTxControl.NativeReplySession worker,BooleanSupplier current,
            KanataDurableTxControl.ProductActiveConversationSession product,String lease,long revision,long deadline){
        this.context=context;this.assets=assets;this.worker=worker;this.current=current;this.product=product;this.lease=lease;this.revision=revision;this.deadline=deadline;
    }
    private static void need(boolean ok){if(!ok)throw new IllegalStateException("P7_NATIVE_SOCIAL_DRIVER_REFUSED");}
    static KanataP7NativeSocialDriver signed(Context context,Context assets,KanataDurableTxControl.NativeReplySession worker,BooleanSupplier current)throws Exception{
        need(BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL&&context!=null&&assets!=null&&worker!=null&&current!=null&&current.getAsBoolean());
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        return new KanataP7NativeSocialDriver(context,assets,worker,current);
    }
    static KanataP7NativeSocialDriver product(Context context,Context assets,KanataDurableTxControl.ProductActiveConversationSession worker,
            String lease,long revision,BooleanSupplier current,long deadline)throws Exception{
        need(worker!=null&&worker.owns(context,assets)&&lease!=null&&current.getAsBoolean());
        return new KanataP7NativeSocialDriver(context,assets,worker,current,worker,lease,revision,deadline);
    }
    private KanataP7NativeActivityControl.World activity(String world)throws Exception{
        need(current.getAsBoolean());
        var request=KanataP7NativeChatCommand.parse(Map.of("type","inspectWorldActivity","worldId",world));
        var value=(KanataP7NativeActivityControl.Receipt)worker.backup((db,guard)->{
            try(var input=context.getAssets().open("kanata-sqlite-catalog.json")){
                var catalog=new JSONObject(new String(input.readAllBytes(),StandardCharsets.UTF_8));
                return KanataP7NativeActivitySql.inspect(db,catalog,guard,request);
            }
        });
        need(current.getAsBoolean()&&value!=null&&!value.changed()&&value.projection().actor()==null&&world.equals(value.projection().world().id()));
        return value.projection().world();
    }
    private KanataP7NativeSocialStage.Result stage(JSONObject request,BooleanSupplier live)throws Exception{
        need(current.getAsBoolean()&&live.getAsBoolean());
        var write=new KanataP7NativeSocialStage.Write(request,live);
        worker.executeScopedWriteRehearsal(assets,write);
        need(current.getAsBoolean()&&live.getAsBoolean());return write.result();
    }
    Receipt run(String world)throws Exception{
        KanataP7NativeEventReview.id(world,128);
        var before=activity(world);
        if(!before.autonomy())return new Receipt(world,0,0,0,"not-needed");
        var rule=new KanataP7NativeManualWindow.Write(KanataP7NativeChatCommand.parse(Map.of("type","advanceManualWindow","worldId",world,
            "worldRevision",before.revision(),"watermark",before.watermark())),current);
        worker.executeScopedWriteRehearsal(assets,rule);need(current.getAsBoolean());
        var advanced=rule.receipt();var fresh=activity(world);
        need(world.equals(advanced.world())&&fresh.autonomy()&&advanced.revision()==fresh.revision()&&advanced.watermark()==fresh.watermark());
        // A prior completed window is not permission to synthesize a social
        // scene after an off/lock interval. Only the newly committed native
        // rule window of this invocation can lead to a social claim.
        if(advanced.windows()==0){need(advanced.events()==0);return new Receipt(world,0,0,0,"not-needed");}
        var begun=stage(KanataP7NativeSocialSession.beginRequest(world,fresh.revision(),fresh.watermark()),current);
        var receipt=begun.receipt();
        if("not-ready".equals(receipt.getString("status"))){
            KanataP7NativeEventReview.exact(receipt,"stage","status","worldId");need("begin".equals(receipt.getString("stage"))&&world.equals(receipt.getString("worldId")));
            return new Receipt(world,advanced.windows(),advanced.events(),0,advanced.windows()>0?"completed":"not-needed");
        }
        String owner=receipt.getJSONObject("state").getString("ownerId");
        var session=KanataP7NativeSocialSession.begin(receipt,world,owner,begun.issuedWall(),begun.issuedMonotonic());
        BooleanSupplier live=()->current.getAsBoolean()&&session.current(SystemClock.elapsedRealtime());
        try{
            String first="原生角色交流封闭验收第一段",second="原生角色交流封闭验收第二段";
            for(int index=0;index<2;index++){
                var prepared=stage(session.prepare(SystemClock.elapsedRealtime()),live);
                session.prepared(prepared.receipt(),SystemClock.elapsedRealtime());
                var prompt=prepared.receipt().getJSONArray("messages");
                KanataP7NativeProductExchange exchange=null;
                try{
                    JSONObject pending;
                    if(product!=null){
                        try{
                            String scope=KanataP7NativeProviderRequestPlan.scopeId("social",
                                    KanataDurableTxControl.sha256Hex(world.getBytes(StandardCharsets.UTF_8)),
                                    KanataDurableTxControl.sha256Hex(owner.getBytes(StandardCharsets.UTF_8)),String.valueOf(index));
                            exchange=new KanataP7NativeProductExchange(context,assets,product,lease,revision,scope,live);
                            session.bindProductProvider(exchange.model(),exchange.official(),SystemClock.elapsedRealtime());
                            pending=exchange.pending(prompt);
                        }catch(Exception unavailable){
                            need(live.getAsBoolean());session.failureRecorded(stage(session.fail(),live).receipt());
                            return new Receipt(world,advanced.windows(),advanced.events(),0,"completed");
                        }
                    }else pending=new JSONObject().put("id","p7-native-social-"+java.util.UUID.randomUUID()).put("model","p7-native-social-fixture").put("officialProvider",false)
                            .put("startedAt",System.currentTimeMillis()).put("finishedAt",JSONObject.NULL).put("transport","json").put("status","pending")
                            .put("errorCode","").put("finishReason","").put("usage",JSONObject.NULL)
                            .put("estimatedInputTokens",(prompt.getJSONObject(0).getString("content")+"\n"+prompt.getJSONObject(1).getString("content")).getBytes(StandardCharsets.UTF_8).length).put("estimatedOutputTokens",0);
                    session.pendingRecorded(stage(session.pending(pending,SystemClock.elapsedRealtime()),live).receipt(),SystemClock.elapsedRealtime());
                    session.dispatchRecorded(stage(session.dispatch(SystemClock.elapsedRealtime()),live).receipt(),SystemClock.elapsedRealtime());
                    var admitted=session.consumeOfflineTransport(SystemClock.elapsedRealtime());
                    need(live.getAsBoolean()&&admitted.length()==2);
                    String content;JSONObject terminal;boolean success=true;
                    if(exchange!=null){
                        try{
                            long remaining=Math.min(60_000L,deadline-SystemClock.elapsedRealtime());need(remaining>0);
                            var actual=exchange.dispatch(pending,admitted,KanataP7NativeProviderRequestPlan.Purpose.ORGANIZER,remaining);
                            content=actual.response();terminal=actual.terminal();success=actual.succeeded();
                        }catch(Exception failed){
                            need(live.getAsBoolean());content="";success=false;
                            terminal=new JSONObject(pending.toString()).put("status","failed").put("finishedAt",System.currentTimeMillis()).put("errorCode","P7_PRODUCT_SOCIAL_TRANSPORT_FAILED");
                        }
                    }else{
                        content=index==0?first:second;if(index==1)need(admitted.toString().contains(first));
                        terminal=new JSONObject(pending.toString()).put("status","succeeded").put("finishedAt",System.currentTimeMillis()).put("finishReason","stop")
                            .put("estimatedOutputTokens",content.getBytes(StandardCharsets.UTF_8).length).put("usage",JSONObject.NULL);
                    }
                    if(success&&content.length()>4000){
                        // Terminal use is retained as failed, but no overlong content
                        // enters the scene. No truncation or fabricated reply.
                        terminal.put("status","failed").put("errorCode","OUTPUT_TOO_LARGE");success=false;
                    }
                    if(!success){
                        session.failureSettled(stage(session.settleFailure(terminal),live).receipt());
                        session.failureRecorded(stage(session.fail(),live).receipt());
                        return new Receipt(world,advanced.windows(),advanced.events(),0,"completed");
                    }
                    session.settled(stage(session.settleSuccess(terminal,content,SystemClock.elapsedRealtime()),live).receipt(),SystemClock.elapsedRealtime());
                    session.accepted(stage(session.accept(SystemClock.elapsedRealtime()),live).receipt(),SystemClock.elapsedRealtime());
                }finally{if(exchange!=null)exchange.close();}
            }
            session.completed(stage(session.complete(SystemClock.elapsedRealtime()),live).receipt(),SystemClock.elapsedRealtime());
            need(current.getAsBoolean());
            // The social outcome manifest is read-only. Use the native
            // independent backup reader, never the scoped write adapter.
            var proof=(KanataP7NativeSocialStage.Result)worker.backup((db,guard)->{
                try(var input=context.getAssets().open("kanata-sqlite-catalog.json")){
                    var catalog=new JSONObject(new String(input.readAllBytes(),StandardCharsets.UTF_8));
                    return KanataP7NativeSocialStage.outcome(context,db,catalog,guard,session,owner);
                }
            });
            need(current.getAsBoolean()&&proof!=null);session.outcomeRecorded(proof.receipt(),owner);
            return new Receipt(world,advanced.windows(),advanced.events(),1,"completed");
        }finally{session.close();}
    }
}
