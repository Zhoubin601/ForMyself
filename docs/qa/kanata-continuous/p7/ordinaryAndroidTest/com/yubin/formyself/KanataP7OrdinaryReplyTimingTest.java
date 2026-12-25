package com.yubin.formyself;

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

/** Actual ordinary Android SQLCipher store after the all-day activity fixture.
 * Native determines busy/idle from the existing schedule and world flags, not
 * renderer clocks or supplied actor IDs. No provider is called. */
@RunWith(AndroidJUnit4.class)
public final class KanataP7OrdinaryReplyTimingTest {
    private static JSONObject data(KanataDurableTxControl.OrdinaryActiveConversationSession session,Map<String,?> command)throws Exception{
        Object result=session.execute(KanataP7NativeChatCommand.parse(command));assertTrue(result instanceof Map<?,?>);
        var json=new JSONObject((Map<?,?>)result);assertEquals("OK",json.getString("state"));return json.getJSONObject("data");
    }
    private static KanataP7NativeReplyTiming.Settings policy(KanataDurableTxControl.NativeReplySession session,JSONObject catalog,String w,String c)throws Exception{
        return (KanataP7NativeReplyTiming.Settings)session.backup((db,guard)->KanataP7NativeReplyTiming.read(db,catalog,guard,w,c));
    }
    private static KanataP7NativeDeferredReply.Pending pending(KanataDurableTxControl.NativeReplySession session,JSONObject catalog,String w,String c)throws Exception{
        var value=(java.util.Optional<?>)session.backup((db,guard)->java.util.Optional.ofNullable(
                KanataP7NativeDeferredReply.pending(KanataP7NativeTurnSqlTransaction.observe(db,catalog),guard,w,c)));
        return (KanataP7NativeDeferredReply.Pending)value.orElse(null);
    }
    @Test public void ordinaryNativeReplyTimingAndCold()throws Exception{
        var i=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context=i.getTargetContext();var assets=i.getContext();KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7TimingCold"));
        String world=args.getString("p7TimingWorld"),group=args.getString("p7TimingGroup");
        var root=KanataDurableTxControl.defaultControlRoot(context);var head=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",head.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,head.headRecord.activeGenerationId);
        String before=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7TimingBeforeDb"),before);
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] password="Synthetic-P7-ordinary-stage-4681".toCharArray();
        String[] refs=args.getString("p7TimingRefs","none").split(",",-1);String digest;
        try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
            assertNotNull(session);JSONObject catalog;
            try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));}
            if(!cold){
                // An actual previously configured group actor has an independent
                // private conversation, current all-day activity and native Auth.
                String conversation=(String)session.backup((db,guard)->{
                    try(var row=db.rawQuery("SELECT c.id FROM conversations c JOIN conversation_participants p ON p.world_id=c.world_id AND p.conversation_id=c.id AND p.kind='character' JOIN conversation_participants g ON g.world_id=p.world_id AND g.participant_id=p.participant_id AND g.kind='character' WHERE c.world_id=? AND c.type='private' AND g.conversation_id=? ORDER BY c.id LIMIT 1",new Object[]{world,group})){
                        assertTrue(row.moveToFirst());String id=row.getString(0);assertFalse(row.moveToNext());guard.check();return id;
                    }
                });
                var prior=policy(session,catalog,world,conversation);
                var enable=new KanataP7NativeReplyTiming.Write(world,conversation,prior.revision(),true,30000,()->true);
                session.executeScopedWriteRehearsal(assets,enable);assertTrue(enable.receipt().enabled());assertEquals(30000L,enable.receipt().waitMs());
                // Stale CAS must be refused on its own native authenticated
                // worker, preserving the main worker and exact file bytes.
                String hash=KanataDurableTxControl.sha256FileHex(file);
                try(var denied=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
                    assertNotNull(denied);assertThrows(IllegalStateException.class,()->denied.executeScopedWriteRehearsal(assets,
                            new KanataP7NativeReplyTiming.Write(world,conversation,prior.revision(),false,5000,()->true)));
                }
                assertEquals(hash,KanataDurableTxControl.sha256FileHex(file));
                var busy=new KanataP7NativeReplyTiming.ConfiguredWrite(world,conversation,"角色忙碌自动等待",()->true);
                session.executeScopedWriteRehearsal(assets,busy);assertTrue(busy.receipt().deferred());
                var task=pending(session,catalog,world,conversation);assertNotNull(task);assertEquals(busy.receipt().source().sourceId(),task.source());
                assertTrue("fixture must still be before the original due time",System.currentTimeMillis()<task.notBefore());
                var disable=new KanataP7NativeReplyTiming.Write(world,conversation,enable.receipt().revision(),false,30000,()->true);
                session.executeScopedWriteRehearsal(assets,disable);
                var accelerated=pending(session,catalog,world,conversation);assertNotNull(accelerated);assertEquals(task.id(),accelerated.id());
                assertTrue(accelerated.notBefore()<task.notBefore()&&accelerated.notBefore()<=System.currentTimeMillis());
                session.executeScopedWriteRehearsal(assets,new KanataP7NativeDeferredReply.ActionWrite(KanataP7NativeDeferredReply.Action.CANCEL,accelerated,null,null,()->true));
                var manual=new KanataP7NativeDeferredReply.SourceWrite(world,conversation,"手动等待不受活动开关影响",30000,()->true);
                session.executeScopedWriteRehearsal(assets,manual);
                var hand=pending(session,catalog,world,conversation);assertNotNull(hand);
                var toggle=new KanataP7NativeReplyTiming.Write(world,conversation,disable.receipt().revision(),false,5000,()->true);
                session.executeScopedWriteRehearsal(assets,toggle);
                assertEquals(hand,pending(session,catalog,world,conversation));
                session.executeScopedWriteRehearsal(assets,new KanataP7NativeDeferredReply.ActionWrite(KanataP7NativeDeferredReply.Action.CANCEL,hand,null,null,()->true));
                // A separate world has no autonomy. Enabled settings alone must
                // not create a busy task or invent an assistant.
                String idleWorld=data(session,Map.of("type","createWorld","title","非忙碌等待隔离世界")).getString("worldId");
                var card=data(session,Map.of("type","listCards")).getJSONArray("entries").getJSONObject(0);
                String idleConv=data(session,Map.of("type","attachCard","worldId",idleWorld,"cardId",card.getString("id"),"versionId",card.getString("versionId"))).getString("conversationId");
                var idlePolicy=policy(session,catalog,idleWorld,idleConv);
                session.executeScopedWriteRehearsal(assets,new KanataP7NativeReplyTiming.Write(idleWorld,idleConv,idlePolicy.revision(),true,30000,()->true));
                var idle=new KanataP7NativeReplyTiming.ConfiguredWrite(idleWorld,idleConv,"非忙碌无需等待",()->true);
                session.executeScopedWriteRehearsal(assets,idle);assertFalse(idle.receipt().deferred());
                assertEquals("none",session.backup((db,guard)->KanataP7NativeDeferredReply.inspect(KanataP7NativeTurnSqlTransaction.observe(db,catalog),guard,idleWorld,idleConv).status()));
                // Group timing must use the actual selected native roles and
                // keep the group policy limits unchanged.
                var groupPrior=policy(session,catalog,world,group);
                var groupEnable=new KanataP7NativeReplyTiming.Write(world,group,groupPrior.revision(),true,30000,()->true);
                session.executeScopedWriteRehearsal(assets,groupEnable);
                assertEquals(groupPrior.speakers(),groupEnable.receipt().speakers());
                assertEquals(groupPrior.messages(),groupEnable.receipt().messages());
                var groupBusy=new KanataP7NativeReplyTiming.ConfiguredWrite(world,group,"群聊按实际活动等待",()->true,assets);
                session.executeScopedWriteRehearsal(assets,groupBusy);assertTrue(groupBusy.receipt().deferred());
                var groupTask=pending(session,catalog,world,group);assertNotNull(groupTask);
                assertEquals(groupBusy.receipt().source().sourceId(),groupTask.source());
                assertTrue(System.currentTimeMillis()<groupTask.notBefore());
                var groupDisable=new KanataP7NativeReplyTiming.Write(world,group,groupEnable.receipt().revision(),false,30000,()->true);
                session.executeScopedWriteRehearsal(assets,groupDisable);
                assertEquals(groupPrior.speakers(),groupDisable.receipt().speakers());
                assertEquals(groupPrior.messages(),groupDisable.receipt().messages());
                var acceleratedGroup=pending(session,catalog,world,group);assertNotNull(acceleratedGroup);
                assertEquals(groupTask.id(),acceleratedGroup.id());
                assertTrue(acceleratedGroup.notBefore()<groupTask.notBefore()&&acceleratedGroup.notBefore()<=System.currentTimeMillis());
                session.executeScopedWriteRehearsal(assets,new KanataP7NativeDeferredReply.ActionWrite(KanataP7NativeDeferredReply.Action.CANCEL,acceleratedGroup,null,null,()->true));
                refs=new String[]{conversation,task.source(),task.id(),hand.source(),hand.id(),idleWorld,idleConv,idle.receipt().source().sourceId(),groupTask.source(),groupTask.id()};
            }
            assertEquals(10,refs.length);
            final String[] fixed=refs;
            var configured=policy(session,catalog,world,fixed[0]);assertFalse(configured.enabled());assertEquals(5000L,configured.waitMs());
            var idle=policy(session,catalog,fixed[5],fixed[6]);assertTrue(idle.enabled());assertEquals(30000L,idle.waitMs());
            var groupPolicy=policy(session,catalog,world,group);assertFalse(groupPolicy.enabled());assertEquals(30000L,groupPolicy.waitMs());
            digest=(String)session.backup((db,guard)->{
                var result=new JSONArray().put(configured.revision()).put(idle.revision()).put(groupPolicy.revision()).put(groupPolicy.speakers()).put(groupPolicy.messages());
                for(int index=0;index<4;index++){
                    String w=index==2?fixed[5]:world,c=index==2?fixed[6]:index==3?group:fixed[0],source=fixed[index==0?1:index==1?3:index==2?7:8];
                    try(var row=db.rawQuery("SELECT id,state,attempt,lease_until,not_before,json_extract(metadata_json,'$.deferredReply.activityDelay') FROM background_tasks WHERE world_id=? AND conversation_id=? AND deferred_message_id=?",new Object[]{w,c,source})){
                        if(index==2)assertFalse(row.moveToFirst());
                        else{
                            assertTrue(row.moveToFirst());assertEquals(fixed[index==0?2:index==1?4:9],row.getString(0));assertEquals("cancelled",row.getString(1));
                            assertEquals(0L,row.getLong(2));assertEquals(0L,row.getLong(3));assertEquals(index==0||index==3?1:0,row.getInt(5));
                            var v=new JSONArray();for(int col=0;col<row.getColumnCount();col++)v.put(row.getString(col));result.put(v);assertFalse(row.moveToNext());
                        }
                    }
                    try(var row=db.rawQuery("SELECT turn_id,role,revision FROM messages WHERE world_id=? AND conversation_id=? AND id=?",new Object[]{w,c,source})){
                        assertTrue(row.moveToFirst());String turn=row.getString(0);assertEquals("user",row.getString(1));assertEquals(1L,row.getLong(2));assertFalse(row.moveToNext());
                        try(var count=db.rawQuery("SELECT count(*) FROM usage_events WHERE world_id=? AND conversation_id=? AND turn_id=?",new Object[]{w,c,turn})){
                            assertTrue(count.moveToFirst());assertEquals(0L,count.getLong(0));assertFalse(count.moveToNext());
                        }
                    }
                    guard.check();
                }
                return KanataDurableTxControl.sha256Hex(result.toString().getBytes(StandardCharsets.UTF_8));
            });
        }finally{java.util.Arrays.fill(password,'\0');}
        String after=KanataDurableTxControl.sha256FileHex(file);
        if(cold){assertEquals(before,after);assertEquals(args.getString("p7TimingDigest"),digest);}else assertNotEquals(before,after);
        assertEquals(head.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        var marker=new android.os.Bundle();marker.putString("ordinaryTimingPid",String.valueOf(Process.myPid()));marker.putString("ordinaryTimingCold",String.valueOf(cold));
        marker.putString("ordinaryTimingDb",after);marker.putString("ordinaryTimingRefs",String.join(",",refs));marker.putString("ordinaryTimingDigest",digest);
        marker.putString("ordinaryTimingExact","true");i.sendStatus(0,marker);
    }
}
