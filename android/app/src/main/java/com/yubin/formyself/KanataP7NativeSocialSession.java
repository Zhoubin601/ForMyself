package com.yubin.formyself;

import org.json.JSONArray;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.ArrayList;

/** Native-only retained social scene state. No renderer state, provider
 * credentials or production admission; this candidate permits exactly the
 * signed disposable offline transport, not arbitrary caller responses. */
final class KanataP7NativeSocialSession {
    private static final long MAX=9007199254740991L;
    private static final String MODEL="p7-native-social-fixture";
    private enum Phase { OPEN, PREPARE_SENT, PREPARED, PENDING_SENT, PENDING,
        DISPATCH_SENT, TRANSPORT_READY, TRANSPORT_CONSUMED, SETTLE_SENT, SETTLE_FAILED_SENT, FAILED_ACCOUNTED, SETTLED,
        ACCEPT_SENT, FAIL_SENT, COMPLETE_SENT, DONE, CLOSED }
    private final String world,owner,task,conversation,state;
    private final List<String> speakers;
    private final long deadline;
    private final ArrayList<String> prefix=new ArrayList<>();
    private Phase phase=Phase.OPEN;
    private String digest,attempt,dispatchProof,content,event;
    private String preparedMessages;
    private String productModel;private boolean productOfficial;
    private KanataP7NativeSocialSession(String world,String owner,String task,String conversation,String state,List<String> speakers,long deadline){
        this.world=world;this.owner=owner;this.task=task;this.conversation=conversation;this.state=state;
        this.speakers=List.copyOf(speakers);this.deadline=deadline;
    }
    private static IllegalStateException refused(){return new IllegalStateException("P7_NATIVE_SOCIAL_SESSION_REFUSED");}
    private static void need(boolean ok){if(!ok)throw refused();}
    private static String text(JSONObject row,String key,int max)throws Exception{return KanataP7NativeEventReview.text(row,key,max);}
    private static long num(JSONObject row,String key,long low,long high)throws Exception{return KanataP7NativeEventReview.number(row,key,low,high);}
    private static String id(JSONObject row,String key,int max)throws Exception{String value=text(row,key,max);KanataP7NativeEventReview.id(value,max);return value;}
    private static String digest(JSONObject row,String key)throws Exception{String value=text(row,key,64);need(value.matches("[0-9a-f]{64}"));return value;}
    private static void exact(JSONObject row,String... keys){KanataP7NativeEventReview.exact(row,keys);}
    boolean current(long now){return phase!=Phase.CLOSED&&now>=0&&now<deadline;}
    private void live(long now){need(current(now));}
    private void require(Phase expected,long now){live(now);need(phase==expected);}
    private String speaker(){need(prefix.size()<2);return speakers.get(prefix.size());}
    static JSONObject beginRequest(String world,long worldRevision,long watermark)throws Exception{
        KanataP7NativeEventReview.id(world,128);need(worldRevision>=1&&worldRevision<=MAX&&watermark>=0&&watermark<=MAX);
        return new JSONObject().put("stage","begin").put("worldId",world).put("worldRevision",worldRevision).put("watermark",watermark);
    }
    static KanataP7NativeSocialSession begin(JSONObject receipt,String world,String owner,long trustedWall,long monotonic)throws Exception{
        need(trustedWall>=0&&trustedWall<=MAX-120_000L);exact(receipt,"stage","status","state");need("begin".equals(text(receipt,"stage",8))&&"ready".equals(text(receipt,"status",12)));
        var state=receipt.getJSONObject("state");exact(state,"worldId","ownerId","plan","begun","configDigest");
        need(world.equals(id(state,"worldId",128))&&owner.equals(id(state,"ownerId",200)));digest(state,"configDigest");
        var plan=state.getJSONObject("plan");if(plan.has("conversationId"))exact(plan,"worldId","signature","conversationId","idempotencyKey","social","activities");else exact(plan,"worldId","signature","idempotencyKey","social","activities");need(world.equals(id(plan,"worldId",128)));digest(plan,"signature");
        String planKey=text(plan,"idempotencyKey",256);
        var social=plan.getJSONObject("social");exact(social,"windowTaskId","date","participantIds","location","effectiveAt");
        id(social,"windowTaskId",200);need(text(social,"date",10).matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"));text(social,"location",200);
        num(social,"effectiveAt",0,trustedWall);
        var actors=social.getJSONArray("participantIds");need(actors.length()==2);
        var first=actors.getString(0);var second=actors.getString(1);KanataP7NativeEventReview.id(first,200);KanataP7NativeEventReview.id(second,200);need(!first.equals(second));
        var activities=plan.getJSONObject("activities");exact(activities,first,second);text(activities,first,200);text(activities,second,200);
        var begun=state.getJSONObject("begun");exact(begun,"task","lease");var task=begun.getJSONObject("task");var lease=begun.getJSONObject("lease");
        exact(lease,"attempt","leaseUntil");need(world.equals(id(task,"worldId",128))&&"world".equals(text(task,"kind",10))&&"running".equals(text(task,"state",12))
            &&planKey.equals(text(task,"idempotencyKey",256))&&num(task,"attempt",1,MAX)==num(lease,"attempt",1,MAX));
        String taskId=id(task,"id",200),conversation=id(task,"conversationId",200);
        if(plan.has("conversationId"))need(conversation.equals(id(plan,"conversationId",200)));
        long until=num(task,"leaseUntil",trustedWall+1,Math.min(MAX,trustedWall+120_000L));
        need(until==num(lease,"leaseUntil",trustedWall+1,MAX)&&monotonic>=0&&monotonic<=MAX-120_000L&&state.toString().length()<=32000);
        return new KanataP7NativeSocialSession(world,owner,taskId,conversation,state.toString(),List.of(first,second),monotonic+until-trustedWall);
    }
    private JSONObject base(String stage)throws Exception{
        var entries=new JSONArray();for(String row:prefix)entries.put(new JSONObject(row));
        return new JSONObject().put("stage",stage).put("state",new JSONObject(state)).put("prefix",entries);
    }
    private JSONObject scoped(String stage)throws Exception{return base(stage).put("speakerId",speaker()).put("contextDigest",digest);}
    private void scope(JSONObject receipt,String expected)throws Exception{
        need(expected.equals(text(receipt,"stage",12))&&world.equals(id(receipt,"worldId",128))
            &&conversation.equals(id(receipt,"conversationId",200))&&task.equals(id(receipt,"taskId",200)));
    }
    JSONObject prepare(long now)throws Exception{require(Phase.OPEN,now);need(prefix.size()<2);phase=Phase.PREPARE_SENT;return base("prepare");}
    void prepared(JSONObject receipt,long now)throws Exception{
        require(Phase.PREPARE_SENT,now);exact(receipt,"stage","worldId","conversationId","taskId","speakerId","index","contextDigest","messages");
        scope(receipt,"prepare");need(speaker().equals(id(receipt,"speakerId",200))&&num(receipt,"index",0,1)==prefix.size());
        digest=digest(receipt,"contextDigest");var messages=receipt.getJSONArray("messages");need(messages.length()>=2&&messages.length()<=32);
        int bytes=0;for(int n=0;n<messages.length();n++){
            var message=messages.getJSONObject(n);exact(message,"role","content");
            String role=text(message,"role",9),body=text(message,"content",128000);
            need(n==0?"system".equals(role):"user".equals(role)||"assistant".equals(role));
            bytes+=body.getBytes(StandardCharsets.UTF_8).length+1;need(bytes<=128001);
        }
        preparedMessages=messages.toString();phase=Phase.PREPARED;
    }
    void bindProductProvider(String model,boolean official,long now)throws Exception{
        require(Phase.PREPARED,now);need(productModel==null&&model!=null&&model.matches("[a-zA-Z0-9._:/-]{1,100}")&&!model.startsWith("p7-native-"));
        productModel=model;productOfficial=official;
    }
    private void attemptScope(JSONObject dto,String expected)throws Exception{
        exact(dto,"id","model","officialProvider","startedAt","finishedAt","transport","status","errorCode","finishReason","usage","estimatedInputTokens","estimatedOutputTokens");
        need((productModel==null?MODEL:productModel).equals(text(dto,"model",100))&&Boolean.valueOf(productModel!=null&&productOfficial).equals(dto.get("officialProvider"))&&"json".equals(text(dto,"transport",8))
            &&expected.equals(text(dto,"status",12)));
        id(dto,"id",200);num(dto,"startedAt",0,MAX);num(dto,"estimatedInputTokens",0,128000);num(dto,"estimatedOutputTokens",0,1024*1024);
    }
    JSONObject pending(JSONObject dto,long now)throws Exception{
        require(Phase.PREPARED,now);attemptScope(dto,"pending");attempt=id(dto,"id",200);
        need(dto.isNull("finishedAt")&&dto.isNull("usage")&&text(dto,"errorCode",128).isEmpty()&&text(dto,"finishReason",128).isEmpty());
        phase=Phase.PENDING_SENT;return scoped("pending").put("attempt",new JSONObject(dto.toString()));
    }
    private void attemptReceipt(JSONObject receipt,String stage,String status)throws Exception{
        exact(receipt,"stage","status","attemptId","speakerId","contextDigest");
        need(stage.equals(text(receipt,"stage",12))&&status.equals(text(receipt,"status",12))&&attempt.equals(id(receipt,"attemptId",200))
            &&speaker().equals(id(receipt,"speakerId",200))&&digest.equals(digest(receipt,"contextDigest")));
    }
    void pendingRecorded(JSONObject receipt,long now)throws Exception{require(Phase.PENDING_SENT,now);attemptReceipt(receipt,"pending","pending");phase=Phase.PENDING;}
    JSONObject dispatch(long now)throws Exception{require(Phase.PENDING,now);phase=Phase.DISPATCH_SENT;return scoped("dispatch").put("attemptId",attempt);}
    void dispatchRecorded(JSONObject receipt,long now)throws Exception{
        require(Phase.DISPATCH_SENT,now);exact(receipt,"stage","status","attemptId","speakerId","contextDigest","dispatchReceipt");
        need("dispatch".equals(text(receipt,"stage",12))&&"ready".equals(text(receipt,"status",12))&&attempt.equals(id(receipt,"attemptId",200))
            &&speaker().equals(id(receipt,"speakerId",200))&&digest.equals(digest(receipt,"contextDigest")));
        dispatchProof=digest(receipt,"dispatchReceipt");phase=Phase.TRANSPORT_READY;
    }
    /** Native fixture only, once; the transport cannot run inside a stage transaction. */
    JSONArray consumeOfflineTransport(long now)throws Exception{
        require(Phase.TRANSPORT_READY,now);phase=Phase.TRANSPORT_CONSUMED;
        var value=new JSONArray(preparedMessages);preparedMessages=null;return value;
    }
    JSONObject settleSuccess(JSONObject terminal,String actualFixtureText,long now)throws Exception{
        require(Phase.TRANSPORT_CONSUMED,now);attemptScope(terminal,"succeeded");
        need(attempt.equals(id(terminal,"id",200))&&actualFixtureText!=null&&!actualFixtureText.trim().isEmpty()&&actualFixtureText.length()<=4000);
        content=actualFixtureText;phase=Phase.SETTLE_SENT;
        return scoped("settle").put("attempt",new JSONObject(terminal.toString())).put("dispatchReceipt",dispatchProof);
    }
    // Usage failure may settle after the scene lease or context expires;
    // this records only the native-owned pending attempt, never generated text.
    JSONObject settleFailure(JSONObject terminal)throws Exception{
        need(phase==Phase.PENDING||phase==Phase.DISPATCH_SENT||phase==Phase.TRANSPORT_READY||phase==Phase.TRANSPORT_CONSUMED);
        attemptScope(terminal,"failed");need(attempt.equals(id(terminal,"id",200)));
        preparedMessages=null;content=null;phase=Phase.SETTLE_FAILED_SENT;
        return scoped("settle").put("attempt",new JSONObject(terminal.toString()));
    }
    void failureSettled(JSONObject receipt)throws Exception{
        need(phase==Phase.SETTLE_FAILED_SENT);attemptReceipt(receipt,"settle","failed");phase=Phase.FAILED_ACCOUNTED;
    }
    void settled(JSONObject receipt,long now)throws Exception{require(Phase.SETTLE_SENT,now);attemptReceipt(receipt,"settle","succeeded");phase=Phase.SETTLED;}
    JSONObject accept(long now)throws Exception{require(Phase.SETTLED,now);phase=Phase.ACCEPT_SENT;return scoped("accept").put("attemptId",attempt).put("content",content);}
    void accepted(JSONObject receipt,long now)throws Exception{
        require(Phase.ACCEPT_SENT,now);exact(receipt,"stage","accepted");need("accept".equals(text(receipt,"stage",12)));
        var row=receipt.getJSONObject("accepted");exact(row,"speakerId","contextDigest","attemptId","content");
        need(speaker().equals(id(row,"speakerId",200))&&attempt.equals(id(row,"attemptId",200))&&digest.equals(digest(row,"contextDigest"))&&content.equals(text(row,"content",4000)));
        prefix.add(row.toString());content=null;attempt=null;digest=null;dispatchProof=null;productModel=null;productOfficial=false;phase=Phase.OPEN;
    }
    JSONObject fail()throws Exception{
        need(phase==Phase.OPEN||phase==Phase.PREPARE_SENT||phase==Phase.PREPARED||phase==Phase.FAILED_ACCOUNTED
            ||phase==Phase.SETTLED||phase==Phase.ACCEPT_SENT);
        preparedMessages=null;content=null;phase=Phase.FAIL_SENT;return base("fail");
    }
    void failureRecorded(JSONObject receipt)throws Exception{
        need(phase==Phase.FAIL_SENT);exact(receipt,"stage","worldId","conversationId","taskId","status");
        scope(receipt,"fail");need("failed".equals(text(receipt,"status",12)));close();
    }
    JSONObject complete(long now)throws Exception{require(Phase.OPEN,now);need(prefix.size()==2);phase=Phase.COMPLETE_SENT;return base("complete");}
    void completed(JSONObject receipt,long now)throws Exception{
        require(Phase.COMPLETE_SENT,now);exact(receipt,"stage","worldId","conversationId","taskId","eventId","status");
        scope(receipt,"complete");need("succeeded".equals(text(receipt,"status",12)));event=id(receipt,"eventId",200);phase=Phase.DONE;
    }
    // Completion sent but acknowledgment lost: independent outcome only, never
    // another complete request. Caller must reauthenticate the same owner.
    JSONObject outcome(String currentOwner)throws Exception{
        need(owner.equals(currentOwner)&&(phase==Phase.COMPLETE_SENT||phase==Phase.DONE));return base("outcome");
    }
    String outcomeRecorded(JSONObject receipt,String currentOwner)throws Exception{
        need(owner.equals(currentOwner)&&(phase==Phase.COMPLETE_SENT||phase==Phase.DONE));
        exact(receipt,"stage","worldId","conversationId","taskId","eventId","status","messageIds");scope(receipt,"outcome");
        need("succeeded".equals(text(receipt,"status",12)));String found=id(receipt,"eventId",200);need(event==null||event.equals(found));
        var messages=receipt.getJSONArray("messageIds");need(messages.length()==2&&!messages.getString(0).equals(messages.getString(1)));
        KanataP7NativeEventReview.id(messages.getString(0),200);KanataP7NativeEventReview.id(messages.getString(1),200);
        event=found;phase=Phase.DONE;return event;
    }
    void close(){prefix.clear();preparedMessages=null;content=null;attempt=null;digest=null;dispatchProof=null;phase=Phase.CLOSED;}
    @Override public String toString(){return "NativeSocialSession[redacted]";}
}
