package com.yubin.formyself;

import android.os.Bundle;
import android.os.Process;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Signed ordinary fresh-generation reply and pinned read-only source test. */
@RunWith(AndroidJUnit4.class)
public final class KanataP7OrdinaryFreshReplySessionTest {
    @Test public void freshPrivateReplyColdReadback() throws Exception {
        var instr=InstrumentationRegistry.getInstrumentation();
        var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();
        var assets=instr.getContext();
        assertEquals("true",args.getString("p7DisposableOrdinaryEmulator"));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7FreshReplyCold"));
        String source=args.getString("p7FreshReplySource");
        assertNotNull(source);assertTrue(source.matches("[0-9a-f-]{36}"));
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String hash=KanataDurableTxControl.sha256FileHex(file);
        org.json.JSONObject fixture,catalog;
        try(var in=assets.getAssets().open("kanata-p7-send-fixture.json")){
            fixture=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
        }
        try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
            catalog=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
        }
        String world=fixture.getString("worldId"),conversation=fixture.getString("conversationId");
        KanataSqlitePlugin.closeAdmission();
        long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();
        long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();
        KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] master="Synthetic-P7-ordinary-stage-4681".toCharArray();
        String replyId;
        try {
            try(var wrongPin=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,master,se,we,()->true)){
                assertNotNull(wrongPin);
                var invoked=new AtomicBoolean();
                assertThrows(Exception.class,()->wrongPin.backupPinned(before.headRecord.recordDigest,"0".repeat(64),
                        (db,guard)->{invoked.set(true);return Boolean.TRUE;}));
                assertFalse(invoked.get());
            }
            assertEquals(hash,KanataDurableTxControl.sha256FileHex(file));
            try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,master,se,we,()->true)){
                assertNotNull(session);
                assertEquals(Boolean.TRUE,session.backupPinned(before.headRecord.recordDigest,hash,(db,guard)->{
                    guard.check();assertTrue(db.isReadOnly());assertFalse(db.inTransaction());
                    try(var row=db.rawQuery("SELECT count(*) FROM messages WHERE world_id=? AND conversation_id=? AND id=? AND role='user'",
                            new Object[]{world,conversation,source})){
                        assertTrue(row.moveToFirst());assertEquals(1,row.getInt(0));assertFalse(row.moveToNext());
                    }
                    return Boolean.TRUE;
                }));
                assertEquals(hash,KanataDurableTxControl.sha256FileHex(file));
                if(cold){
                    var actual=(KanataP7NativePrivateReply.Receipt)session.backup((db,guard)->
                            KanataP7NativePrivateReply.verifyCold(KanataP7NativeTurnSqlTransaction.observe(db,catalog),
                                    guard,world,conversation,source));
                    replyId=actual.messageId();
                    assertEquals(args.getString("p7FreshReplyId"),replyId);
                }else{
                    var plan=session.preparePrivateReply(world,conversation,source);
                    assertEquals(source,plan.source());
                    var actual=session.commitPrivateReply(plan);
                    assertEquals(source,actual.sourceId());replyId=actual.messageId();
                    assertThrows(Exception.class,()->session.commitPrivateReply(plan));
                    var readback=(KanataP7NativePrivateReply.Receipt)session.backup((db,guard)->
                            KanataP7NativePrivateReply.verifyCold(KanataP7NativeTurnSqlTransaction.observe(db,catalog),
                                    guard,world,conversation,source));
                    assertEquals(replyId,readback.messageId());
                    assertNotEquals(hash,KanataDurableTxControl.sha256FileHex(file));
                }
            }
        }finally{java.util.Arrays.fill(master,'\0');}
        var after=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",after.reasonCode);
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        Bundle marker=new Bundle();
        marker.putString("ordinaryFreshReplyPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryFreshReplyId",replyId);
        marker.putString("ordinaryFreshReplyCold",String.valueOf(cold));
        instr.sendStatus(0,marker);
    }
}
