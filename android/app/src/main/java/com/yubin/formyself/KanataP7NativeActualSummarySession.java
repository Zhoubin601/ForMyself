package com.yubin.formyself;

import org.json.JSONObject;
import org.json.JSONArray;
import java.nio.charset.StandardCharsets;

/** Native-owned actual summary prepared state. Only the disposable offline
 * transport can consume the exact prompt; no renderer-provided plan, text,
 * provider credential or production route. */
final class KanataP7NativeActualSummarySession {
    private static final long MAX=9007199254740991L;
    private static final String MODEL="p7-native-summary-fixture";
    private static final String MEMORY_MODEL="p7-native-memory-fixture";
    private static final String CONTACT_MODEL="p7-native-contact-fixture";
    private enum Organizer { SUMMARY,SUMMARY_AUTO,MEMORY,CONTACT }
    private enum Phase { OPEN, PREPARE_SENT, PREPARED, PENDING_SENT, PENDING,
        DISPATCH_SENT, TRANSPORT_READY, TRANSPORT_CONSUMED, SETTLE_SENT, ACCOUNTED,
        FAILURE_SENT, FAILURE_ACCOUNTED, FAIL_SENT, COMPLETE_SENT, DONE, CLOSED }
    private final String owner,world,conversation,actor,task,signature,state,prompt;
    private final long deadline,attemptNumber;
    private final Organizer organizer;
    private String contactMessage;
    private boolean notificationClaimed,notificationAdmitted,notificationConsumed,notificationSettled;
    private int notificationId;
    private Phase phase=Phase.OPEN;
    private String attemptId,dispatchReceipt,response;
    private String productModel;private boolean productOfficial;
    private KanataP7NativeActualSummarySession(String owner,String world,String conversation,String actor,String task,
        String signature,String state,String prompt,long attemptNumber,long deadline,Organizer organizer){
        this.owner=owner;this.world=world;this.conversation=conversation;this.actor=actor;this.task=task;
        this.signature=signature;this.state=state;this.prompt=prompt;this.attemptNumber=attemptNumber;this.deadline=deadline;this.organizer=organizer;
    }
    private static void need(boolean ok){if(!ok)throw new IllegalStateException("P7_NATIVE_ACTUAL_SUMMARY_SESSION_REFUSED");}
    private static void exact(JSONObject row,String... fields){KanataP7NativeEventReview.exact(row,fields);}
    private static String text(JSONObject row,String k,int max)throws Exception{return KanataP7NativeEventReview.text(row,k,max);}
    private static long num(JSONObject row,String k,long min,long max)throws Exception{return KanataP7NativeEventReview.number(row,k,min,max);}
    private static String id(JSONObject row,String k,int max)throws Exception{return KanataP7NativeEventReview.id(text(row,k,max),max);}
    private static String digest(JSONObject row,String k)throws Exception{String value=text(row,k,64);need(value.matches("[0-9a-f]{64}"));return value;}
    boolean current(long mono){return phase!=Phase.CLOSED&&mono>=0&&mono<deadline;}
    private void require(Phase expected,long mono){need(phase==expected&&current(mono));}
    static JSONObject beginRequest(String world,String conversation,String actor)throws Exception{
        KanataP7NativeEventReview.id(world,128);KanataP7NativeEventReview.id(conversation,200);KanataP7NativeEventReview.id(actor,200);
        return new JSONObject().put("stage","begin").put("worldId",world).put("conversationId",conversation).put("instanceId",actor);
    }
    static KanataP7NativeActualSummarySession begin(JSONObject receipt,String owner,String world,String conversation,String actor,long wall,long mono)throws Exception{
        return begin(receipt,owner,world,conversation,actor,wall,mono,Organizer.SUMMARY);
    }
    static KanataP7NativeActualSummarySession beginAutomaticSummary(JSONObject receipt,String owner,String world,String conversation,String actor,long wall,long mono)throws Exception{
        return begin(receipt,owner,world,conversation,actor,wall,mono,Organizer.SUMMARY_AUTO);
    }
    static KanataP7NativeActualSummarySession beginMemory(JSONObject receipt,String owner,String world,String conversation,String actor,long wall,long mono)throws Exception{
        return begin(receipt,owner,world,conversation,actor,wall,mono,Organizer.MEMORY);
    }
    static KanataP7NativeActualSummarySession beginContact(JSONObject receipt,String owner,String world,String conversation,String actor,long wall,long mono)throws Exception{
        return begin(receipt,owner,world,conversation,actor,wall,mono,Organizer.CONTACT);
    }
    private static KanataP7NativeActualSummarySession begin(JSONObject receipt,String owner,String world,String conversation,String actor,long wall,long mono,Organizer organizer)throws Exception{
        need(wall>=0&&wall<=MAX-120000&&mono>=0&&mono<=MAX-120000);
        exact(receipt,"stage","status","state");need("begin".equals(text(receipt,"stage",12))&&"ready".equals(text(receipt,"status",12)));
        var s=receipt.getJSONObject("state");exact(s,"ownerId","prepared");need(owner.equals(id(s,"ownerId",200)));
        var p=s.getJSONObject("prepared");exact(p,"pin","signature","options","prompt");String signature=digest(p,"signature");
        var pin=p.getJSONObject("pin");exact(pin,"worldId","conversationId","instanceId","taskId","attempt","leaseUntil");
        need(world.equals(id(pin,"worldId",128))&&conversation.equals(id(pin,"conversationId",200))&&actor.equals(id(pin,"instanceId",200)));
        String task=id(pin,"taskId",200);long until=num(pin,"leaseUntil",wall+1,wall+120000);
        var opts=p.getJSONObject("options");exact(opts,"automatic","force");need(Boolean.valueOf(organizer!=Organizer.SUMMARY).equals(opts.get("automatic"))&&Boolean.valueOf(organizer==Organizer.SUMMARY).equals(opts.get("force")));
        var messages=p.getJSONArray("prompt");checkPrompt(messages);
        need(s.toString().length()<=350000);
        return new KanataP7NativeActualSummarySession(owner,world,conversation,actor,task,signature,s.toString(),messages.toString(),num(pin,"attempt",1,MAX),mono+until-wall,organizer);
    }
    private static void checkPrompt(JSONArray messages)throws Exception{
        need(messages.length()==2);
        int bytes=0;
        for(int i=0;i<2;i++){var row=messages.getJSONObject(i);exact(row,"role","content");need((i==0?"system":"user").equals(text(row,"role",9)));
            bytes+=text(row,"content",128000).getBytes(StandardCharsets.UTF_8).length;
        }need(bytes+1<=128000);
    }
    private JSONObject base(String stage)throws Exception{return new JSONObject().put("stage",stage).put("state",new JSONObject(state));}
    JSONObject prepare(long mono)throws Exception{require(Phase.OPEN,mono);phase=Phase.PREPARE_SENT;return base("prepare");}
    void prepared(JSONObject receipt,long mono)throws Exception{
        require(Phase.PREPARE_SENT,mono);exact(receipt,"stage","taskId","signature","messages");
        need("prepare".equals(text(receipt,"stage",12))&&task.equals(id(receipt,"taskId",200))&&signature.equals(digest(receipt,"signature")));
        var actual=receipt.getJSONArray("messages");checkPrompt(actual);var original=new JSONArray(prompt);
        for(int i=0;i<2;i++)need(text(actual.getJSONObject(i),"content",128000).equals(text(original.getJSONObject(i),"content",128000)));
        phase=Phase.PREPARED;
    }
    void bindProductProvider(String model,boolean official,long mono)throws Exception{
        require(Phase.PREPARED,mono);
        need(productModel==null&&model!=null&&model.matches("[a-zA-Z0-9._:/-]{1,100}")&&!model.startsWith("p7-native-"));
        productModel=model;productOfficial=official;
    }
    private void checkAttempt(JSONObject dto,String status)throws Exception{
        exact(dto,"id","model","officialProvider","startedAt","finishedAt","transport","status","errorCode","finishReason","usage","estimatedInputTokens","estimatedOutputTokens");
        String expected=productModel==null?(switch(organizer){case SUMMARY,SUMMARY_AUTO->MODEL;case MEMORY->MEMORY_MODEL;case CONTACT->CONTACT_MODEL;}):productModel;
        need(expected.equals(text(dto,"model",100))&&Boolean.valueOf(productModel!=null&&productOfficial).equals(dto.get("officialProvider"))&&"json".equals(text(dto,"transport",8))&&status.equals(text(dto,"status",12)));
        id(dto,"id",200);num(dto,"startedAt",0,MAX);num(dto,"estimatedInputTokens",0,128000);num(dto,"estimatedOutputTokens",0,1024*1024);
    }
    JSONObject pending(JSONObject dto,long mono)throws Exception{
        require(Phase.PREPARED,mono);checkAttempt(dto,"pending");attemptId=id(dto,"id",200);
        need(dto.isNull("finishedAt")&&dto.isNull("usage")&&text(dto,"errorCode",128).isEmpty()&&text(dto,"finishReason",128).isEmpty());
        phase=Phase.PENDING_SENT;return base("pending").put("attempt",new JSONObject(dto.toString()));
    }
    private void attemptReceipt(JSONObject receipt,String stage,String status)throws Exception{
        exact(receipt,"stage","taskId","attemptId","status");
        need(stage.equals(text(receipt,"stage",12))&&status.equals(text(receipt,"status",12))&&task.equals(id(receipt,"taskId",200))&&attemptId.equals(id(receipt,"attemptId",200)));
    }
    void pendingRecorded(JSONObject receipt,long mono)throws Exception{require(Phase.PENDING_SENT,mono);attemptReceipt(receipt,"pending","pending");phase=Phase.PENDING;}
    JSONObject dispatch(long mono)throws Exception{require(Phase.PENDING,mono);phase=Phase.DISPATCH_SENT;return base("dispatch").put("attemptId",attemptId);}
    void dispatchRecorded(JSONObject receipt,long mono)throws Exception{
        require(Phase.DISPATCH_SENT,mono);exact(receipt,"stage","status","taskId","signature","attemptId","dispatchReceipt");
        need("dispatch".equals(text(receipt,"stage",12))&&"ready".equals(text(receipt,"status",12))&&task.equals(id(receipt,"taskId",200))
            &&signature.equals(digest(receipt,"signature"))&&attemptId.equals(id(receipt,"attemptId",200)));
        dispatchReceipt=digest(receipt,"dispatchReceipt");phase=Phase.TRANSPORT_READY;
    }
    JSONArray consumeOfflineTransport(long mono)throws Exception{require(Phase.TRANSPORT_READY,mono);phase=Phase.TRANSPORT_CONSUMED;return new JSONArray(prompt);}
    JSONObject settleSuccess(JSONObject terminal,String actualResponse,long mono)throws Exception{
        require(Phase.TRANSPORT_CONSUMED,mono);checkAttempt(terminal,"succeeded");need(attemptId.equals(id(terminal,"id",200))&&actualResponse!=null&&actualResponse.length()<=64000);
        response=actualResponse;phase=Phase.SETTLE_SENT;
        return base("settle").put("attempt",new JSONObject(terminal.toString())).put("dispatchReceipt",dispatchReceipt);
    }
    void settled(JSONObject receipt,long mono)throws Exception{require(Phase.SETTLE_SENT,mono);attemptReceipt(receipt,"settle","succeeded");phase=Phase.ACCOUNTED;}
    JSONObject settleFailure(JSONObject terminal)throws Exception{
        need(phase==Phase.PENDING||phase==Phase.DISPATCH_SENT||phase==Phase.TRANSPORT_READY||phase==Phase.TRANSPORT_CONSUMED);
        checkAttempt(terminal,"failed");need(attemptId.equals(id(terminal,"id",200)));response=null;phase=Phase.FAILURE_SENT;
        return base("settle").put("attempt",new JSONObject(terminal.toString()));
    }
    void failureSettled(JSONObject receipt)throws Exception{need(phase==Phase.FAILURE_SENT);attemptReceipt(receipt,"settle","failed");phase=Phase.FAILURE_ACCOUNTED;}
    JSONObject fail()throws Exception{need(phase==Phase.OPEN||phase==Phase.PREPARE_SENT||phase==Phase.PREPARED||phase==Phase.FAILURE_ACCOUNTED||phase==Phase.ACCOUNTED);response=null;phase=Phase.FAIL_SENT;return base("fail");}
    void failureRecorded(JSONObject receipt)throws Exception{need(phase==Phase.FAIL_SENT);exact(receipt,"stage","taskId","status");need("fail".equals(text(receipt,"stage",12))&&task.equals(id(receipt,"taskId",200))&&java.util.Set.of("failed","cancelled").contains(text(receipt,"status",12)));close();}
    JSONObject complete(long mono)throws Exception{require(Phase.ACCOUNTED,mono);phase=Phase.COMPLETE_SENT;return base("complete").put("attemptId",attemptId).put("response",response);}
    boolean completed(JSONObject receipt,long mono)throws Exception{
        require(Phase.COMPLETE_SENT,mono);exact(receipt,"stage","taskId","attempt","state","errorCode");
        need("complete".equals(text(receipt,"stage",12))&&task.equals(id(receipt,"taskId",200))&&attemptNumber==num(receipt,"attempt",1,MAX));
        String result=text(receipt,"state",12);
        if("failed".equals(result)){need(!receipt.isNull("errorCode"));close();return false;}
        need("succeeded".equals(result)&&receipt.isNull("errorCode"));phase=Phase.DONE;return true;
    }
    JSONObject outcome(String currentOwner)throws Exception{need(owner.equals(currentOwner)&&(phase==Phase.COMPLETE_SENT||phase==Phase.DONE));return base("outcome");}
    String outcomeRecorded(JSONObject receipt,String currentOwner)throws Exception{
        need(organizer==Organizer.SUMMARY||organizer==Organizer.SUMMARY_AUTO);
        need(owner.equals(currentOwner)&&(phase==Phase.COMPLETE_SENT||phase==Phase.DONE));
        exact(receipt,"stage","status","taskId","memoryId","summary","sourceCount");
        need("outcome".equals(text(receipt,"stage",12))&&"succeeded".equals(text(receipt,"status",12))&&task.equals(id(receipt,"taskId",200)));
        id(receipt,"memoryId",200);num(receipt,"sourceCount",1,80);phase=Phase.DONE;return text(receipt,"summary",4000);
    }
    int memoryOutcomeRecorded(JSONObject receipt,String currentOwner)throws Exception{
        need(organizer==Organizer.MEMORY&&owner.equals(currentOwner)&&(phase==Phase.COMPLETE_SENT||phase==Phase.DONE));
        exact(receipt,"stage","status","taskId","memoryCount");
        need("outcome".equals(text(receipt,"stage",12))&&"succeeded".equals(text(receipt,"status",12))&&task.equals(id(receipt,"taskId",200)));
        int count=(int)num(receipt,"memoryCount",0,10);phase=Phase.DONE;return count;
    }
    String contactOutcomeRecorded(JSONObject receipt,String currentOwner,String expectedContent)throws Exception{
        need(organizer==Organizer.CONTACT&&owner.equals(currentOwner)&&(phase==Phase.COMPLETE_SENT||phase==Phase.DONE));
        exact(receipt,"stage","status","taskId","messageId","content","notificationId","notificationState");
        need("outcome".equals(text(receipt,"stage",12))&&"succeeded".equals(text(receipt,"status",12))&&task.equals(id(receipt,"taskId",200))
            &&expectedContent.equals(text(receipt,"content",4000)));
        String message=id(receipt,"messageId",200);int candidateId=(int)num(receipt,"notificationId",1,910999999);
        need(java.util.Set.of("none","dispatching","sent","denied","failed").contains(text(receipt,"notificationState",12)));
        if(notificationId!=0)need(notificationId==candidateId);notificationId=candidateId;
        if(contactMessage!=null)need(contactMessage.equals(message));
        contactMessage=message;phase=Phase.DONE;return message;
    }
    JSONObject notificationClaim()throws Exception{
        need(organizer==Organizer.CONTACT&&phase==Phase.DONE&&contactMessage!=null&&!notificationClaimed);
        notificationClaimed=true;return base("notifyClaim").put("messageId",contactMessage);
    }
    boolean notificationClaimRecorded(JSONObject receipt,String currentOwner)throws Exception{
        need(organizer==Organizer.CONTACT&&owner.equals(currentOwner)&&phase==Phase.DONE&&notificationClaimed&&!notificationAdmitted&&!notificationConsumed);
        need("notifyClaim".equals(text(receipt,"stage",12))&&task.equals(id(receipt,"taskId",200)));
        String status=text(receipt,"status",12);
        if("not-needed".equals(status)){exact(receipt,"stage","taskId","status");notificationConsumed=true;return false;}
        exact(receipt,"stage","taskId","status","notificationId","messageId");
        need("dispatching".equals(status)&&contactMessage.equals(id(receipt,"messageId",200))&&notificationId==num(receipt,"notificationId",1,910999999));
        notificationAdmitted=true;return true;
    }
    int consumeNotificationDispatch(String currentOwner)throws Exception{
        need(organizer==Organizer.CONTACT&&owner.equals(currentOwner)&&phase==Phase.DONE&&notificationAdmitted&&!notificationConsumed);
        notificationConsumed=true;return notificationId;
    }
    JSONObject notificationSettle(String outcome)throws Exception{
        need(organizer==Organizer.CONTACT&&phase==Phase.DONE&&notificationAdmitted&&notificationConsumed&&!notificationSettled&&java.util.Set.of("sent","denied","failed").contains(outcome));
        notificationSettled=true;return base("notifySettle").put("messageId",contactMessage).put("outcome",outcome);
    }
    void close(){response=null;dispatchReceipt=null;attemptId=null;contactMessage=null;phase=Phase.CLOSED;}
    @Override public String toString(){return "NativeActualSummarySession[redacted]";}
}
