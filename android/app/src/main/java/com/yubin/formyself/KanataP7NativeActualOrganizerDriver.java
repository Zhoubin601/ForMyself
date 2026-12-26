package com.yubin.formyself;

import android.content.Context;
import android.os.SystemClock;
import org.json.JSONObject;
import org.json.JSONArray;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** Worker-confined orchestration of the existing signed organizer stages.
 * The disposable transport is fixed and native-owned; no caller-provided
 * content, prompt, model, attempt receipt, time or owner can enter this path.
 * No automatic replay after an uncertain transaction. */
final class KanataP7NativeActualOrganizerDriver {
    enum Kind { SUMMARY, SUMMARY_AUTO, MEMORY, CONTACT }
    record Receipt(String worldId,String status,int resultCount) {
        Map<String,Object> wire(){return Map.of("worldId",worldId,"status",status,"resultCount",resultCount);}
    }
    record Stage(long wall,long mono,JSONObject receipt){}
    interface Transaction { Stage apply(JSONObject request,BooleanSupplier current)throws Exception; }
    interface OfflineTransport { String complete(Kind kind,JSONArray admittedPrompt)throws Exception; }
    interface NotificationGateway {String deliver(int notificationId,BooleanSupplier current)throws Exception;}
    private final Transaction transaction;
    private final BooleanSupplier current;
    private final OfflineTransport transport;
    private final Kind kind;
    private final NotificationGateway notification;
    interface ProductFactory {KanataP7NativeProductExchange open(String world,String conversation,String actor,BooleanSupplier live)throws Exception;}
    private final ProductFactory productFactory;
    private final long productDeadline;
    private KanataP7NativeActualOrganizerDriver(Kind kind,Transaction transaction,BooleanSupplier current,OfflineTransport transport,NotificationGateway notification){
        this(kind,transaction,current,transport,notification,null,0L);
    }
    private KanataP7NativeActualOrganizerDriver(Kind kind,Transaction transaction,BooleanSupplier current,OfflineTransport transport,NotificationGateway notification,ProductFactory productFactory,long deadline){
        this.kind=kind;this.transaction=transaction;this.current=current;this.transport=transport;this.notification=notification;
        this.productFactory=productFactory;this.productDeadline=deadline;
    }
    private static void need(boolean ok){if(!ok)throw new IllegalStateException("P7_NATIVE_ACTUAL_ORGANIZER_REFUSED");}
    static KanataP7NativeActualOrganizerDriver signed(Context context,Context assets,KanataDurableTxControl.NativeReplySession worker,Kind kind,BooleanSupplier current)throws Exception{
        need(BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL&&context!=null&&assets!=null&&worker!=null&&kind!=null&&current!=null&&current.getAsBoolean());
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        return new KanataP7NativeActualOrganizerDriver(kind,transaction(assets,worker,kind),current,KanataP7NativeActualOrganizerDriver::fixture,(id,live)->KanataP7NativeActualContactNotification.deliver(context,id,live));
    }
    static KanataP7NativeActualOrganizerDriver product(Context context,Context assets,KanataDurableTxControl.ProductActiveConversationSession worker,
            Kind kind,String lease,long revision,BooleanSupplier current,long deadline)throws Exception{
        need(worker!=null&&worker.owns(context,assets)&&current!=null&&current.getAsBoolean()&&kind!=null&&lease!=null);
        ProductFactory factory=(world,conversation,actor,live)->{
            String scope=KanataP7NativeProviderRequestPlan.scopeId("organizer",kind.name(),
                    KanataDurableTxControl.sha256Hex(world.getBytes(StandardCharsets.UTF_8)),
                    KanataDurableTxControl.sha256Hex(conversation.getBytes(StandardCharsets.UTF_8)),
                    KanataDurableTxControl.sha256Hex(actor.getBytes(StandardCharsets.UTF_8)));
            return new KanataP7NativeProductExchange(context,assets,worker,lease,revision,scope,live);
        };
        return new KanataP7NativeActualOrganizerDriver(kind,transaction(assets,worker,kind),current,null,
                (id,live)->KanataP7NativeActualContactNotification.deliver(context,id,live),factory,deadline);
    }
    private static Transaction transaction(Context assets,KanataDurableTxControl.NativeReplySession worker,Kind kind){
        return (request,live)->{
            need(live.getAsBoolean());
            Stage result=switch(kind){
                case SUMMARY,SUMMARY_AUTO->{var w=new KanataP7NativeActualSummaryStage.Write(request,live);worker.executeScopedWriteRehearsal(assets,w);var r=w.result();yield new Stage(r.issuedWall(),r.issuedMonotonic(),r.receipt());}
                case MEMORY->{var w=new KanataP7NativeActualMemoryStage.Write(request,live);worker.executeScopedWriteRehearsal(assets,w);var r=w.result();yield new Stage(r.issuedWall(),r.issuedMonotonic(),r.receipt());}
                case CONTACT->{var w=new KanataP7NativeActualContactStage.Write(request,live);worker.executeScopedWriteRehearsal(assets,w);var r=w.result();yield new Stage(r.issuedWall(),r.issuedMonotonic(),r.receipt());}
            };
            need(live.getAsBoolean());return result;
        };
    }
    
    private static String fixture(Kind kind,JSONArray prompt)throws Exception {
        need(prompt.length()==2);
        // This is a signed rehearsal, not an external model or production output.
        return switch(kind){
            case SUMMARY,SUMMARY_AUTO->new JSONObject().put("summary","原生真实摘要封闭验收").toString();
            case MEMORY->new JSONObject().put("memories",new JSONArray().put(new JSONObject().put("key","原生封闭候选").put("content","原生封闭候选记忆").put("confidence","statement"))).toString();
            case CONTACT->"原生真实主动联系合成问候";
        };
    }
    private Stage apply(JSONObject request,BooleanSupplier active)throws Exception{
        need(current.getAsBoolean()&&active.getAsBoolean());var r=transaction.apply(request,active);
        need(r!=null&&current.getAsBoolean()&&active.getAsBoolean());return r;
    }
    private static String id(JSONObject row,String key,int max)throws Exception{
        String value=KanataP7NativeEventReview.text(row,key,max);return KanataP7NativeEventReview.id(value,max);
    }
    Receipt run(String world,String conversation,String actor)throws Exception{
        KanataP7NativeEventReview.id(world,128);
        Stage started;
        if(kind==Kind.CONTACT){
            need(conversation==null&&actor==null);
            var planned=apply(new JSONObject().put("stage","plan").put("worldId",world),current);
            var p=planned.receipt();String status=KanataP7NativeEventReview.text(p,"status",12);
            if("not-needed".equals(status)){KanataP7NativeEventReview.exact(p,"stage","status","worldId");need("plan".equals(p.getString("stage"))&&world.equals(id(p,"worldId",128)));return new Receipt(world,"not-needed",0);}
            KanataP7NativeEventReview.exact(p,"stage","status","waiting");need("plan".equals(p.getString("stage"))&&"waiting".equals(status));
            var waiting=p.getJSONObject("waiting");KanataP7NativeEventReview.exact(waiting,"ownerId","worldId","conversationId","instanceId","taskId","checkAt");
            need(world.equals(id(waiting,"worldId",128)));id(waiting,"ownerId",200);id(waiting,"taskId",200);
            conversation=id(waiting,"conversationId",200);actor=id(waiting,"instanceId",200);
            long at=KanataP7NativeEventReview.number(waiting,"checkAt",0,9007199254740991L);
            if(at>planned.wall())return new Receipt(world,"waiting",0);
            started=apply(new JSONObject().put("stage","begin").put("waiting",waiting),current);
            if("not-ready".equals(started.receipt().getString("status"))){
                KanataP7NativeEventReview.exact(started.receipt(),"stage","status");need("begin".equals(started.receipt().getString("stage")));return new Receipt(world,"waiting",0);
            }
            need(id(started.receipt().getJSONObject("state"),"ownerId",200).equals(id(waiting,"ownerId",200)));
        }else{
            var request=KanataP7NativeActualSummarySession.beginRequest(world,conversation,actor);
            if(kind==Kind.SUMMARY_AUTO)request.put("automatic",true);
            started=apply(request,current);
            if("not-needed".equals(started.receipt().getString("status"))){
                var p=started.receipt();KanataP7NativeEventReview.exact(p,"stage","status","worldId","conversationId","instanceId");
                need("begin".equals(p.getString("stage"))&&world.equals(id(p,"worldId",128))&&conversation.equals(id(p,"conversationId",200))&&actor.equals(id(p,"instanceId",200)));
                return new Receipt(world,"not-needed",0);
            }
        }
        String owner=id(started.receipt().getJSONObject("state"),"ownerId",200);
        var session=switch(kind){
            case CONTACT->KanataP7NativeActualSummarySession.beginContact(started.receipt(),owner,world,conversation,actor,started.wall(),started.mono());
            case MEMORY->KanataP7NativeActualSummarySession.beginMemory(started.receipt(),owner,world,conversation,actor,started.wall(),started.mono());
            case SUMMARY->KanataP7NativeActualSummarySession.begin(started.receipt(),owner,world,conversation,actor,started.wall(),started.mono());
            case SUMMARY_AUTO->KanataP7NativeActualSummarySession.beginAutomaticSummary(started.receipt(),owner,world,conversation,actor,started.wall(),started.mono());
        };
        BooleanSupplier live=()->current.getAsBoolean()&&session.current(SystemClock.elapsedRealtime());
        KanataP7NativeProductExchange productExchange=null;
        try{
            var prepared=apply(session.prepare(SystemClock.elapsedRealtime()),live);
            session.prepared(prepared.receipt(),SystemClock.elapsedRealtime());
            var prompt=prepared.receipt().getJSONArray("messages");
            JSONObject pending;
            if(productFactory!=null){
                try{
                    productExchange=productFactory.open(world,conversation,actor,live);
                    session.bindProductProvider(productExchange.model(),productExchange.official(),SystemClock.elapsedRealtime());
                    pending=productExchange.pending(prompt);
                }catch(Exception unavailable){
                    need(live.getAsBoolean());session.failureRecorded(apply(session.fail(),live).receipt());
                    return new Receipt(world,"failed",0);
                }
            }else{
                String model=switch(kind){case SUMMARY,SUMMARY_AUTO->"p7-native-summary-fixture";case MEMORY->"p7-native-memory-fixture";case CONTACT->"p7-native-contact-fixture";};
                pending=new JSONObject().put("id","p7-organizer-"+java.util.UUID.randomUUID()).put("model",model).put("officialProvider",false)
                    .put("startedAt",System.currentTimeMillis()).put("finishedAt",JSONObject.NULL).put("transport","json").put("status","pending")
                    .put("errorCode","").put("finishReason","").put("usage",JSONObject.NULL).put("estimatedInputTokens",(prompt.getJSONObject(0).getString("content")+"\n"+prompt.getJSONObject(1).getString("content")).getBytes(StandardCharsets.UTF_8).length).put("estimatedOutputTokens",0);
            }
            session.pendingRecorded(apply(session.pending(pending,SystemClock.elapsedRealtime()),live).receipt(),SystemClock.elapsedRealtime());
            session.dispatchRecorded(apply(session.dispatch(SystemClock.elapsedRealtime()),live).receipt(),SystemClock.elapsedRealtime());
            var admitted=session.consumeOfflineTransport(SystemClock.elapsedRealtime());
            need(live.getAsBoolean());
            String response;JSONObject terminal;boolean physicalSuccess=true;
            try{
                if(productExchange!=null){
                    long remaining=Math.min(120000L,productDeadline-SystemClock.elapsedRealtime());need(remaining>0);
                    var actual=productExchange.dispatch(pending,admitted,kind==Kind.CONTACT?KanataP7NativeProviderRequestPlan.Purpose.REMINDER:KanataP7NativeProviderRequestPlan.Purpose.ORGANIZER,remaining);
                    physicalSuccess=actual.succeeded();response=actual.response();terminal=actual.terminal();
                }else{
                    response=transport.complete(kind,admitted);
                    terminal=new JSONObject(pending.toString()).put("status","succeeded").put("finishedAt",System.currentTimeMillis()).put("finishReason","stop")
                        .put("estimatedOutputTokens",response.getBytes(StandardCharsets.UTF_8).length).put("usage",JSONObject.NULL);
                }
            }catch(Exception failure){
                // Native transport failed. Never replay a dispatched/uncertain attempt.
                need(live.getAsBoolean());
                var failed=new JSONObject(pending.toString()).put("status","failed").put("finishedAt",System.currentTimeMillis())
                        .put("errorCode",productFactory==null?"OFFLINE_TRANSPORT_FAILED":"P7_PRODUCT_ORGANIZER_TRANSPORT_FAILED");
                session.failureSettled(apply(session.settleFailure(failed),live).receipt());
                session.failureRecorded(apply(session.fail(),live).receipt());
                return new Receipt(world,"failed",0);
            }
            need(live.getAsBoolean());
            if(!physicalSuccess){
                session.failureSettled(apply(session.settleFailure(terminal),live).receipt());
                session.failureRecorded(apply(session.fail(),live).receipt());return new Receipt(world,"failed",0);
            }
            session.settled(apply(session.settleSuccess(terminal,response,SystemClock.elapsedRealtime()),live).receipt(),SystemClock.elapsedRealtime());
            var complete=apply(session.complete(SystemClock.elapsedRealtime()),live);
            if(!session.completed(complete.receipt(),SystemClock.elapsedRealtime()))return new Receipt(world,"failed",0);
            var outcome=apply(session.outcome(owner),current).receipt();
            int count=switch(kind){
                case SUMMARY,SUMMARY_AUTO->{session.outcomeRecorded(outcome,owner);yield 1;}
                case MEMORY->session.memoryOutcomeRecorded(outcome,owner);
                case CONTACT->{
                    session.contactOutcomeRecorded(outcome,owner,response);
                    var claim=apply(session.notificationClaim(),current).receipt();
                    if(session.notificationClaimRecorded(claim,owner)){
                        int notificationId=session.consumeNotificationDispatch(owner);
                        need(current.getAsBoolean());
                        String delivered=notification.deliver(notificationId,current);
                        var settled=apply(session.notificationSettle(delivered),current).receipt();
                        KanataP7NativeEventReview.exact(settled,"stage","taskId","status");
                        need("notifySettle".equals(settled.getString("stage"))&&outcome.getString("taskId").equals(settled.getString("taskId"))&&delivered.equals(settled.getString("status")));
                    }
                    yield 1;
                }
            };
            return new Receipt(world,"completed",count);
        }finally{if(productExchange!=null)productExchange.close();session.close();}
    }
}
