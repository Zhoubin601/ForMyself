package com.yubin.formyself;

import android.content.Context;
import android.os.Process;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONObject;
import org.json.JSONArray;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import static org.junit.Assert.*;

/** Disposable signed ordinary native worker. Real SQLite source edits and
 * group policy revocation between durable pending and physical dispatch.
 * No real provider is invoked. Reopened independent PID verifies only the
 * failed terminal receipts, no assistant write or replay. */
@RunWith(AndroidJUnit4.class)
public final class KanataP7OrdinaryReplyDispatchTest {
    private static JSONObject data(KanataDurableTxControl.OrdinaryActiveConversationSession session,Map<String,?> request)throws Exception{
        Object result=session.execute(KanataP7NativeChatCommand.parse(request));
        assertTrue(result instanceof Map<?,?>);
        var json=new JSONObject((Map<?,?>)result);assertEquals("OK",json.getString("state"));return json.getJSONObject("data");
    }
    private static KanataDurableTxControl.OrdinaryActiveConversationSession open(Context context,Context assets,char[] password,long se,long we)throws Exception{
        var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true);assertNotNull(session);return session;
    }
    private static KanataP7NativeProviderAttempt.Attempt pending(java.util.List<Map<String,String>> messages){
        StringBuilder text=new StringBuilder();
        for(int i=0;i<messages.size();i++){if(i>0)text.append('\n');text.append(messages.get(i).get("content"));}
        return new KanataP7NativeProviderAttempt.Attempt("attempt-"+java.util.UUID.randomUUID(),"p7-offline-rehearsal",false,1L,null,
                "stream","pending","","",null,text.toString().getBytes(StandardCharsets.UTF_8).length,0L);
    }
    private static KanataP7NativeProviderRequestPlan.Binding fixtureBinding(String scope){
        return new KanataP7NativeProviderRequestPlan.Binding("signed-fixture-session",scope,1,1,"signed-fixture-credential",
                "https://p7-provider.invalid/v1/chat/completions","p7-offline-rehearsal");
    }
    private static void assertExactRequest(KanataP7NativeProviderRequestPlan.Permit permit,KanataP7NativeProviderRequestPlan.Binding binding,
            KanataP7NativeProviderAttempt.Attempt pending,java.util.List<Map<String,String>> messages)throws Exception{
        var pin=new KanataP7NativeProviderRequestPlan.Pending(pending.id(),pending.model(),pending.official(),pending.transport(),pending.input());
        var request=permit.consume(binding,pin,()->true);
        assertEquals(pending.id(),request.attemptId());assertEquals(binding,request.binding());
        var json=new JSONObject(request.payload());assertEquals(binding.model(),json.getString("model"));
        assertEquals(1024,json.getInt("max_tokens"));assertEquals(Boolean.TRUE,json.get("stream"));
        assertEquals(Boolean.TRUE,json.getJSONObject("stream_options").get("include_usage"));
        var rows=json.getJSONArray("messages");assertEquals(messages.size(),rows.length());
        for(int i=0;i<rows.length();i++){
            assertEquals(messages.get(i).get("role"),rows.getJSONObject(i).getString("role"));
            assertEquals(messages.get(i).get("content"),rows.getJSONObject(i).getString("content"));
        }
        assertThrows(IllegalStateException.class,()->permit.consume(binding,pin,()->true));
        // No physical transport or credential access: only native request construction.
    }
    private static KanataP7NativeProviderAttempt.Attempt failed(KanataP7NativeProviderAttempt.Attempt pending){
        return new KanataP7NativeProviderAttempt.Attempt(pending.id(),pending.model(),false,1L,2L,
                pending.transport(),"failed","CHAT_CONTEXT_REVISED","",null,pending.input(),0L);
    }
    @Test public void ordinaryNativeReplyDispatchRevocationAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7ReplyDispatchCold"));
        var root=KanataDurableTxControl.defaultControlRoot(context);var state=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",state.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,state.headRecord.activeGenerationId);
        String hash=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7ReplyDispatchBeforeDb"),hash);
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] password="Synthetic-P7-ordinary-stage-4681".toCharArray();
        String[] refs=args.getString("p7ReplyDispatchRefs","none").split(",",-1);
        String digest;
        try{
            if(!cold){
                String world,privateConversation,privateSource,group,groupSource;
                try(var seed=open(context,assets,password,se,we)){
                    world=data(seed,Map.of("type","createWorld","title","回复授权竞态隔离世界")).getString("worldId");
                    var cards=data(seed,Map.of("type","listCards")).getJSONArray("entries");assertTrue(cards.length()>=2);
                    JSONObject a=null,b=null;
                    for(int i=0;i<cards.length();i++){
                        var candidate=cards.getJSONObject(i);String name=candidate.getString("title");
                        if(name.isBlank()||name.contains("@"))continue;
                        if(a==null)a=candidate;
                        else if(!a.getString("title").equals(name)){b=candidate;break;}
                    }
                    assertNotNull(a);assertNotNull(b);
                    var actorA=data(seed,Map.of("type","attachCard","worldId",world,"cardId",a.getString("id"),"versionId",a.getString("versionId")));
                    var actorB=data(seed,Map.of("type","attachCard","worldId",world,"cardId",b.getString("id"),"versionId",b.getString("versionId")));
                    privateConversation=actorA.getString("conversationId");
                    group=data(seed,Map.of("type","createGroup","worldId",world,"title","回复授权竞态群聊","actorIds",
                            actorA.getString("instanceId")+","+actorB.getString("instanceId"))).getString("conversationId");
                    privateSource=data(seed,Map.of("type","sendMessage","worldId",world,"conversationId",privateConversation,"text","私聊待发旧内容")).getString("messageId");
                    String groupText="@"+actorA.getString("title")+" @"+actorB.getString("title")+" 群聊待发旧来源";
                    groupSource=data(seed,Map.of("type","sendMessage","worldId",world,"conversationId",group,"text",groupText)).getString("messageId");
                }
                KanataP7NativeProviderAttempt.Attempt privatePending,groupPending;
                try(var original=open(context,assets,password,se,we)){
                    var prepared=KanataP7NativeReplyContextRehearsal.prepareUi(context,assets,original,world,privateConversation,privateSource);
                    privatePending=pending(prepared.proof().promptMessages());
                    KanataP7NativeReplyContextRehearsal.recordUiUsage(context,assets,original,prepared,null,privatePending);
                    assertTrue(KanataP7NativeReplyContextRehearsal.verifyUiDispatch(context,assets,original,prepared,privatePending));
                    var binding=fixtureBinding(KanataP7NativeProviderRequestSource.privateScope(prepared));
                    var gate=new KanataP7NativeProviderRequestPlan.Gate(binding);
                    assertExactRequest(KanataP7NativeProviderRequestSource.privateReply(gate,binding,prepared,privatePending,null,privatePending.id(),()->true),
                            binding,privatePending,prepared.proof().promptMessages());
                    // A second independently authenticated signed test worker
                    // changes exactly this synthetic source, while the first
                    // still holds its old opaque plan. No provider call.
                    try(var editor=open(context,assets,password,se,we)){
                        var revise=new KanataP7NativeMessageRevisionRehearsal.Request(world,privateConversation,privateSource,1L,"私聊新内容",false);
                        var receipt=editor.reviseMessageRehearsal(revise);assertEquals(2L,receipt.revision());
                    }
                    assertFalse(KanataP7NativeReplyContextRehearsal.verifyUiDispatch(context,assets,original,prepared,privatePending));
                    assertThrows(IllegalStateException.class,()->KanataP7NativeProviderRequestSource.privateReply(gate,binding,prepared,privatePending,null,null,()->true));
                    original.executeScopedWriteRehearsal(assets,new KanataP7NativeTerminalReplyUsage.Write(prepared.plan(),privatePending,failed(privatePending),()->true));
                }
                try(var original=open(context,assets,password,se,we)){
                    var plan=KanataP7NativeReplyContextRehearsal.readGroupPlan(context,assets,original,world,group,groupSource);
                    assertEquals(2,plan.speakers().size());
                    var selected=new KanataP7NativeReplyContextRehearsal.GroupFixtureWrite(world,group,groupSource,plan);
                    var prepared=KanataP7NativeReplyContextRehearsal.prepareGroupRole(context,assets,original,
                        new KanataP7NativeReplyContextRehearsal.GroupRoleRequest(selected,java.util.List.of()));
                    groupPending=pending(prepared.messages());
                    assertEquals(Boolean.TRUE,original.executeGroupRoleRehearsal(assets,new KanataP7NativeReplyContextRehearsal.GroupRoleWrite(prepared,null,null,groupPending)));
                    assertTrue(KanataP7NativeReplyContextRehearsal.verifyGroupDispatch(context,assets,original,prepared,groupPending));
                    var binding=fixtureBinding(KanataP7NativeProviderRequestSource.groupScope(prepared));
                    var gate=new KanataP7NativeProviderRequestPlan.Gate(binding);
                    assertExactRequest(KanataP7NativeProviderRequestSource.groupReply(gate,binding,prepared,groupPending,null,groupPending.id(),()->true),
                            binding,groupPending,prepared.messages());
                    try(var editor=open(context,assets,password,se,we)){
                        var limits=KanataP7NativeChatCommand.parse(Map.of("type","setGroupLimits","worldId",world,"conversationId",group,
                                "expectedRevision",1L,"maxSpeakers",1,"maxMessages",1));
                        var write=new KanataP7NativeGroupLimits.Write(limits,()->true);
                        editor.executeScopedWriteRehearsal(assets,write);assertEquals(1,write.receipt().maxSpeakers());
                    }
                    assertFalse(KanataP7NativeReplyContextRehearsal.verifyGroupDispatch(context,assets,original,prepared,groupPending));
                    assertThrows(IllegalStateException.class,()->KanataP7NativeProviderRequestSource.groupReply(gate,binding,prepared,groupPending,null,null,()->true));
                    assertEquals(Boolean.TRUE,original.executeGroupRoleRehearsal(assets,new KanataP7NativeReplyContextRehearsal.GroupRoleWrite(prepared,null,groupPending,failed(groupPending))));
                }
                refs=new String[]{world,privateConversation,privateSource,group,groupSource,privatePending.id(),groupPending.id()};
            }
            assertEquals(7,refs.length);
            for(int i=0;i<refs.length;i++)assertTrue(refs[i].matches(i<5?"[0-9a-f-]{36}":"attempt-[0-9a-f-]{36}"));
            final String[] fixed=refs;
            try(var read=open(context,assets,password,se,we)){
                digest=(String)read.backup((db,guard)->{
                    var result=new JSONArray();
                    for(int i=0;i<2;i++){
                        String world=fixed[0],conversation=fixed[i==0?1:3],source=fixed[i==0?2:4],attempt=fixed[i==0?5:6];
                        String turn;
                        try(var message=db.rawQuery("SELECT turn_id,revision,content FROM messages WHERE world_id=? AND conversation_id=? AND id=?",new Object[]{world,conversation,source})){
                            assertTrue(message.moveToFirst());turn=message.getString(0);
                            assertEquals(i==0?2L:1L,message.getLong(1));assertTrue(i==0?"私聊新内容".equals(message.getString(2)):message.getString(2).endsWith("群聊待发旧来源"));
                            assertFalse(message.moveToNext());
                        }
                        try(var count=db.rawQuery("SELECT count(*) FROM messages WHERE world_id=? AND conversation_id=? AND reply_to_message_id=?",new Object[]{world,conversation,source})){
                            assertTrue(count.moveToFirst());assertEquals(0L,count.getLong(0));assertFalse(count.moveToNext());
                        }
                        try(var usage=db.rawQuery("SELECT id,turn_id,status,model,official_provider,prompt_tokens,completion_tokens,cache_hit_tokens,error_code,finish_reason,estimated_output_tokens,purpose FROM usage_events WHERE world_id=? AND conversation_id=? AND turn_id=?",new Object[]{world,conversation,turn})){
                            assertTrue(usage.moveToFirst());assertEquals(attempt,usage.getString(0));assertEquals(turn,usage.getString(1));
                            assertEquals("failed",usage.getString(2));assertEquals("p7-offline-rehearsal",usage.getString(3));assertEquals(0,usage.getInt(4));
                            assertTrue(usage.isNull(5));assertTrue(usage.isNull(6));assertTrue(usage.isNull(7));assertEquals("CHAT_CONTEXT_REVISED",usage.getString(8));
                            assertEquals("",usage.getString(9));assertEquals(0L,usage.getLong(10));assertEquals("chat",usage.getString(11));
                            var row=new JSONArray();for(int col=0;col<usage.getColumnCount();col++)row.put(usage.isNull(col)?JSONObject.NULL:usage.getString(col));
                            result.put(row);assertFalse(usage.moveToNext());
                        }
                        guard.check();
                    }
                    try(var policy=db.rawQuery("SELECT revision,max_speakers,max_messages FROM conversations WHERE world_id=? AND id=?",new Object[]{fixed[0],fixed[3]})){
                        assertTrue(policy.moveToFirst());assertEquals(2L,policy.getLong(0));assertEquals(1,policy.getInt(1));assertEquals(1,policy.getInt(2));assertFalse(policy.moveToNext());
                    }
                    guard.check();return KanataDurableTxControl.sha256Hex(result.toString().getBytes(StandardCharsets.UTF_8));
                });
            }
        }finally{java.util.Arrays.fill(password,'\0');}
        String after=KanataDurableTxControl.sha256FileHex(file);
        if(cold){assertEquals(hash,after);assertEquals(args.getString("p7ReplyDispatchDigest"),digest);}
        else assertNotEquals(hash,after);
        assertEquals(state.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        var result=new android.os.Bundle();result.putString("ordinaryReplyDispatchPid",String.valueOf(Process.myPid()));
        result.putString("ordinaryReplyDispatchCold",String.valueOf(cold));result.putString("ordinaryReplyDispatchDb",after);
        result.putString("ordinaryReplyDispatchRefs",String.join(",",refs));result.putString("ordinaryReplyDispatchDigest",digest);
        result.putString("ordinaryReplyDispatchExact","true");
        if(!cold)result.putString("ordinaryNativeProviderPlanChecked","true");
        instr.sendStatus(0,result);
    }
}
