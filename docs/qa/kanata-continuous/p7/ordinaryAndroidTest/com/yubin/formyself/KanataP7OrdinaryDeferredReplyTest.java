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

/** Signed ordinary native-only deferred task foundation. Three independent
 * processes: persist source and wait, claim after due and settle exact
 * failure, then read back. No provider request or scheduler is registered. */
@RunWith(AndroidJUnit4.class)
public final class KanataP7OrdinaryDeferredReplyTest {
    private static JSONObject data(KanataDurableTxControl.OrdinaryActiveConversationSession session,Map<String,?> command)throws Exception{
        Object result=session.execute(KanataP7NativeChatCommand.parse(command));
        assertTrue(result instanceof Map<?,?>);
        var json=new JSONObject((Map<?,?>)result);assertEquals("OK",json.getString("state"));return json.getJSONObject("data");
    }
    private static KanataP7NativeDeferredReply.Pending pending(KanataDurableTxControl.OrdinaryActiveConversationSession session,
            JSONObject catalog,String world,String conversation)throws Exception{
        // Native session treats a null backup result as a refused operation and
        // intentionally revokes the session. Box an actually empty result.
        Object boxed=session.backup((db,guard)->java.util.Optional.ofNullable(
            KanataP7NativeDeferredReply.pending(KanataP7NativeTurnSqlTransaction.observe(db,catalog),guard,world,conversation)));
        assertTrue(boxed instanceof java.util.Optional<?>);
        return (KanataP7NativeDeferredReply.Pending)((java.util.Optional<?>)boxed).orElse(null);
    }
    @Test public void ordinaryNativeDeferredReplyFoundation()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        String phase=args.getString("p7DeferredPhase");assertTrue(java.util.Set.of("seed","claim","read").contains(phase));
        var root=KanataDurableTxControl.defaultControlRoot(context);var head=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",head.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,head.headRecord.activeGenerationId);
        String before=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7DeferredBeforeDb"),before);
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] password="Synthetic-P7-ordinary-stage-4681".toCharArray();
        String[] refs=args.getString("p7DeferredRefs","none").split(",",-1);String digest;
        try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
            assertNotNull(session);
            JSONObject catalog;try(var input=context.getAssets().open("kanata-sqlite-catalog.json")){
                catalog=new JSONObject(new String(input.readAllBytes(),StandardCharsets.UTF_8));
            }
            if("seed".equals(phase)){
                String world=data(session,Map.of("type","createWorld","title","延迟回复隔离专项世界")).getString("worldId");
                var cards=data(session,Map.of("type","listCards")).getJSONArray("entries");assertTrue(cards.length()>=2);
                var a=cards.getJSONObject(0);var b=cards.getJSONObject(1);
                String c1=data(session,Map.of("type","attachCard","worldId",world,"cardId",a.getString("id"),"versionId",a.getString("versionId"))).getString("conversationId");
                String c2=data(session,Map.of("type","attachCard","worldId",world,"cardId",b.getString("id"),"versionId",b.getString("versionId"))).getString("conversationId");
                var write1=new KanataP7NativeDeferredReply.SourceWrite(world,c1,"等待已保存的消息",10000L,()->true);
                var write2=new KanataP7NativeDeferredReply.SourceWrite(world,c2,"取消已保存的消息",10000L,()->true);
                session.executeScopedWriteRehearsal(assets,write1);session.executeScopedWriteRehearsal(assets,write2);
                var one=write1.receipt();var two=write2.receipt();assertEquals(1L,one.sourceRevision());assertEquals(1L,two.sourceRevision());
                var p1=pending(session,catalog,world,c1);var p2=pending(session,catalog,world,c2);
                assertNotNull(p1);assertNotNull(p2);assertEquals(one.pendingId(),p1.id());assertEquals(two.pendingId(),p2.id());
                assertEquals(one.sourceId(),p1.source());assertEquals(two.sourceId(),p2.source());
                // Refusals revoke their native worker by design. Exercise them
                // on a separate authenticated disposable session.
                try(var refused=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
                    assertNotNull(refused);
                    assertThrows(IllegalArgumentException.class,()->pending(refused,catalog,world,c1+"-wrong"));
                }
                var cancel=new KanataP7NativeDeferredReply.ActionWrite(KanataP7NativeDeferredReply.Action.CANCEL,p2,null,null,()->true);
                session.executeScopedWriteRehearsal(assets,cancel);assertTrue(cancel.applied());assertNull(pending(session,catalog,world,c2));
                refs=new String[]{world,c1,one.sourceId(),one.pendingId(),c2,two.sourceId(),two.pendingId()};
            }
            assertEquals(7,refs.length);
            for(int i=0;i<refs.length;i++)assertTrue(refs[i].matches(i==3||i==6?"deferred-[0-9a-f-]{36}":"[0-9a-f-]{36}"));
            if("claim".equals(phase)){
                var p=pending(session,catalog,refs[0],refs[1]);assertNotNull(p);
                assertEquals(refs[2],p.source());assertEquals(refs[3],p.id());
                long wait=p.notBefore()-System.currentTimeMillis();
                if(wait>0){assertTrue(wait<=30000L);Thread.sleep(wait+20);}
                var claim=new KanataP7NativeDeferredReply.ActionWrite(KanataP7NativeDeferredReply.Action.CLAIM,p,null,null,()->true);
                session.executeScopedWriteRehearsal(assets,claim);var owned=claim.claimed();assertNotNull(owned);assertEquals(1L,owned.attempt());
                assertNull(pending(session,catalog,refs[0],refs[1]));
                var repeat=new KanataP7NativeDeferredReply.ActionWrite(KanataP7NativeDeferredReply.Action.CLAIM,p,null,null,()->true);
                session.executeScopedWriteRehearsal(assets,repeat);assertNull(repeat.claimed());
                String runningHash=KanataDurableTxControl.sha256FileHex(file);
                var forged=new KanataP7NativeDeferredReply.ActionWrite(KanataP7NativeDeferredReply.Action.FINISH_SUCCEEDED,null,owned,"nonexistent-reply",()->true);
                try(var refused=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
                    assertNotNull(refused);
                    assertThrows(IllegalStateException.class,()->refused.executeScopedWriteRehearsal(assets,forged));
                }
                assertEquals(runningHash,KanataDurableTxControl.sha256FileHex(file));
                var fail=new KanataP7NativeDeferredReply.ActionWrite(KanataP7NativeDeferredReply.Action.FINISH_FAILED,null,owned,null,()->true);
                session.executeScopedWriteRehearsal(assets,fail);assertTrue(fail.applied());
            }
            final String[] fixed=refs;final boolean seeded="seed".equals(phase);
            digest=(String)session.backup((db,guard)->{
                var values=new JSONArray();
                for(int i=0;i<2;i++){
                    String world=fixed[0],conversation=fixed[i==0?1:4],source=fixed[i==0?2:5],task=fixed[i==0?3:6];
                    try(var row=db.rawQuery("SELECT state,attempt,lease_until,deferred_message_id,deferred_revision,not_before,deferred_expires_at,error_code FROM background_tasks WHERE world_id=? AND conversation_id=? AND id=?",new Object[]{world,conversation,task})){
                        assertTrue(row.moveToFirst());assertEquals(i==1?"cancelled":seeded?"pending":"failed",row.getString(0));
                        assertEquals(i==0&&!seeded?1L:0L,row.getLong(1));assertEquals(0L,row.getLong(2));
                        assertEquals(source,row.getString(3));assertEquals(1L,row.getLong(4));assertTrue(row.getLong(6)>=row.getLong(5));
                        if(i==0&&!seeded)assertEquals("DEFERRED_REPLY_FAILED",row.getString(7));
                        var value=new JSONArray().put(task);for(int col=0;col<row.getColumnCount();col++)value.put(row.isNull(col)?JSONObject.NULL:row.getString(col));values.put(value);
                        assertFalse(row.moveToNext());
                    }
                    try(var sourceRow=db.rawQuery("SELECT revision,content FROM messages WHERE world_id=? AND conversation_id=? AND id=?",new Object[]{world,conversation,source})){
                        assertTrue(sourceRow.moveToFirst());assertEquals(1L,sourceRow.getLong(0));assertEquals(i==0?"等待已保存的消息":"取消已保存的消息",sourceRow.getString(1));assertFalse(sourceRow.moveToNext());
                    }
                    try(var count=db.rawQuery("SELECT count(*) FROM messages WHERE world_id=? AND conversation_id=? AND role='assistant'",new Object[]{world,conversation})){
                        assertTrue(count.moveToFirst());assertEquals(0L,count.getLong(0));assertFalse(count.moveToNext());
                    }
                    guard.check();
                }
                return KanataDurableTxControl.sha256Hex(values.toString().getBytes(StandardCharsets.UTF_8));
            });
        }finally{java.util.Arrays.fill(password,'\0');}
        String after=KanataDurableTxControl.sha256FileHex(file);
        if("read".equals(phase)){assertEquals(before,after);assertEquals(args.getString("p7DeferredDigest"),digest);}
        else assertNotEquals(before,after);
        assertEquals(head.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        var result=new android.os.Bundle();result.putString("ordinaryDeferredPid",String.valueOf(Process.myPid()));
        result.putString("ordinaryDeferredPhase",phase);result.putString("ordinaryDeferredDb",after);
        result.putString("ordinaryDeferredRefs",String.join(",",refs));result.putString("ordinaryDeferredDigest",digest);
        result.putString("ordinaryDeferredExact","true");instr.sendStatus(0,result);
    }
}
