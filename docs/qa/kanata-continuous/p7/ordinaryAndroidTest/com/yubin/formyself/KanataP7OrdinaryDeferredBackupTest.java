package com.yubin.formyself;

import android.os.Process;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import static org.junit.Assert.*;

/** Signed disposable first-generation fixture only. The live source keeps
 * its pending/running tasks; the real portable target must pause both. */
@RunWith(AndroidJUnit4.class)
public final class KanataP7OrdinaryDeferredBackupTest {
    private static final String PENDING="P7 backup deferred pending fixture";
    private static final String RUNNING="P7 backup deferred running fixture";
    private static JSONObject data(KanataDurableTxControl.OrdinaryActiveConversationSession session,Map<String,?> command)throws Exception{
        var result=(Map<?,?>)session.execute(KanataP7NativeChatCommand.parse(command));
        var json=new JSONObject(result);assertEquals("OK",json.getString("state"));return json.getJSONObject("data");
    }
    // Exact task/source linkage and no provider dispatch, both before export
    // and after importing the actual portable file. A projected task may
    // retain its prior attempt but never its lease or sending state.
    static String verify(SQLiteDatabase db,boolean projected)throws Exception{
        assertTrue(db.isReadOnly());
        var digest=new org.json.JSONArray();
        for(String text:new String[]{PENDING,RUNNING}){
            try(var row=db.rawQuery("SELECT m.world_id,m.conversation_id,m.id,m.turn_id,t.id,t.state,t.attempt,t.lease_until,t.deferred_revision,t.source_revision,t.deferred_expires_at,t.not_before,ts.message_id,ts.message_revision,t.idempotency_key,t.metadata_json FROM messages m JOIN background_tasks t ON t.world_id=m.world_id AND t.conversation_id=m.conversation_id AND t.deferred_message_id=m.id JOIN task_sources ts ON ts.world_id=t.world_id AND ts.task_id=t.id WHERE m.role='user' AND m.content=? AND m.revision=1 AND t.kind='reply'",new Object[]{text})){
                assertTrue(row.moveToFirst());String world=row.getString(0),conv=row.getString(1),source=row.getString(2),turn=row.getString(3),task=row.getString(4);
                assertEquals(projected?"cancelled":text.equals(PENDING)?"pending":"running",row.getString(5));
                assertEquals(text.equals(PENDING)?0L:1L,row.getLong(6));
                if(projected||text.equals(PENDING))assertEquals(0L,row.getLong(7));else assertTrue(row.getLong(7)>0L);
                assertEquals(1L,row.getLong(8));assertEquals(1L,row.getLong(9));assertTrue(row.getLong(10)>row.getLong(11));
                assertEquals(source,row.getString(12));assertEquals(1L,row.getLong(13));
                assertEquals("deferred-reply-v1:"+source+":1",row.getString(14));
                // The portable library may canonicalize JSON; compare the
                // bounded semantic metadata rather than insignificant spaces.
                var metadata=new JSONObject(row.getString(15));assertEquals(1,metadata.length());
                var deferred=metadata.getJSONObject("deferredReply");assertEquals(1,deferred.length());assertFalse(deferred.getBoolean("activityDelay"));
                long expires=row.getLong(10),due=row.getLong(11),attempt=row.getLong(6);
                assertFalse(row.moveToNext());
                // The projection preserves both source IDs, turns, task IDs,
                // linkage and attempt. Only state/lease may change.
                digest.put(new org.json.JSONArray().put(world).put(conv).put(source).put(turn).put(task).put(due).put(expires).put(attempt));
                try(var replies=db.rawQuery("SELECT count(*) FROM messages WHERE world_id=? AND conversation_id=? AND reply_to_message_id=? AND role='assistant'",new Object[]{world,conv,source})){
                    assertTrue(replies.moveToFirst());assertEquals(0L,replies.getLong(0));assertFalse(replies.moveToNext());
                }
                try(var usage=db.rawQuery("SELECT count(*) FROM usage_events WHERE world_id=? AND conversation_id=? AND turn_id=?",new Object[]{world,conv,turn})){
                    assertTrue(usage.moveToFirst());assertEquals(0L,usage.getLong(0));assertFalse(usage.moveToNext());
                }
            }
        }
        return KanataDurableTxControl.sha256Hex(digest.toString().getBytes(StandardCharsets.UTF_8));
    }
    static void verifyNativeTargetCannotClaim(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
        for(String text:new String[]{PENDING,RUNNING}){
            String world,conversation,source;
            try(var row=db.rawQuery("SELECT world_id,conversation_id,id FROM messages WHERE role='user' AND content=?",new Object[]{text})){
                assertTrue(row.moveToFirst());world=row.getString(0);conversation=row.getString(1);source=row.getString(2);assertFalse(row.moveToNext());
            }
            var tx=KanataP7NativeTurnSqlTransaction.observe(db,catalog);
            var view=KanataP7NativeDeferredReply.inspect(tx,guard,world,conversation);
            assertEquals("cancelled",view.status());assertEquals(source,view.source());assertEquals(0L,view.checkAt());
            assertNull(KanataP7NativeDeferredReply.pending(tx,guard,world,conversation));
        }
    }
    @Test public void createIndependentDeferredBackupFixture()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        assertEquals("true",args.getString("p7DisposableOrdinaryEmulator"));
        var context=instr.getTargetContext();var assets=instr.getContext();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        var root=KanataDurableTxControl.defaultControlRoot(context);var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String initialHash=KanataDurableTxControl.sha256FileHex(file);
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] master="Synthetic-P7-ordinary-stage-4681".toCharArray();String digest;
        try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,master,se,we,()->true)){
            assertNotNull(session);JSONObject catalog;
            try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));}
            var card=data(session,Map.of("type","listCards")).getJSONArray("entries").getJSONObject(0);
            for(String text:new String[]{RUNNING,PENDING}){
                var world=data(session,Map.of("type","createWorld","title",text)).getString("worldId");
                var conversation=data(session,Map.of("type","attachCard","worldId",world,"cardId",card.getString("id"),"versionId",card.getString("versionId"))).getString("conversationId");
                var write=new KanataP7NativeDeferredReply.SourceWrite(world,conversation,text,text.equals(RUNNING)?1000:30000,()->true);
                session.executeScopedWriteRehearsal(assets,write);
                if(text.equals(RUNNING)){
                    var pending=(KanataP7NativeDeferredReply.Pending)session.backup((db,guard)->KanataP7NativeDeferredReply.pending(KanataP7NativeTurnSqlTransaction.observe(db,catalog),guard,world,conversation));
                    assertNotNull(pending);Thread.sleep(Math.max(0,pending.notBefore()-System.currentTimeMillis()+50));
                    var action=new KanataP7NativeDeferredReply.ActionWrite(KanataP7NativeDeferredReply.Action.CLAIM,pending,null,null,()->true);
                    session.executeScopedWriteRehearsal(assets,action);assertNotNull(action.claimed());
                }
            }
            digest=(String)session.backup((db,guard)->{guard.check();return verify(db,false);});
        }finally{java.util.Arrays.fill(master,'\0');}
        assertNotEquals(initialHash,KanataDurableTxControl.sha256FileHex(file));
        assertEquals(before.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        var marker=new android.os.Bundle();marker.putString("ordinaryDeferredBackupFixturePid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryDeferredBackupFixtureDigest",digest);instr.sendStatus(0,marker);
    }
}
