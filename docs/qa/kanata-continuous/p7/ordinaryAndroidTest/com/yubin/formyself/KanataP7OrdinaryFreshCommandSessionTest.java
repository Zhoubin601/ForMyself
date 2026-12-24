package com.yubin.formyself;

import android.os.Bundle;
import android.os.Process;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.Map;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Worker-only fresh generation command session, not release activation or a renderer login. */
@RunWith(AndroidJUnit4.class)
public final class KanataP7OrdinaryFreshCommandSessionTest {
    private static final String TEXT = "First generation native command session";
    private static final String BASE = "ordinary-native-turn-message-1";

    @SuppressWarnings("unchecked")
    private static Map<String,Object> data(Object answer) {
        assertTrue(answer instanceof Map);
        var wire=(Map<String,Object>)answer;
        assertEquals("OK",wire.get("state"));
        return (Map<String,Object>)wire.get("data");
    }
    @SuppressWarnings("unchecked")
    private static List<Map<String,Object>> messages(Object answer) {
        return (List<Map<String,Object>>)data(answer).get("messages");
    }

    @Test public void commandSessionAcrossColdProcess() throws Exception {
        var instr=InstrumentationRegistry.getInstrumentation();
        var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();
        var assets=instr.getContext();
        assertEquals("true",args.getString("p7DisposableOrdinaryEmulator"));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7FreshCommandCold"));
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        var fixture=new org.json.JSONObject();
        try(var in=assets.getAssets().open("kanata-p7-send-fixture.json")) {
            fixture=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
        }
        String world=fixture.getString("worldId"), conversation=fixture.getString("conversationId");
        var read=KanataP7NativeChatCommand.parse(Map.of("type","readConversation","worldId",world,"conversationId",conversation));
        var send=KanataP7NativeChatCommand.parse(Map.of("type","sendMessage","worldId",world,"conversationId",conversation,"text",TEXT));
        var other=KanataP7NativeChatCommand.parse(Map.of("type","readConversation","worldId","different-world","conversationId",conversation));
        var foreignSend=KanataP7NativeChatCommand.parse(Map.of("type","sendMessage","worldId","different-world","conversationId",conversation,"text","refused"));
        KanataSqlitePlugin.closeAdmission();
        long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();
        long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();
        KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        var foreground=new AtomicBoolean(true);
        char[] wrong="wrong-fixture-password".toCharArray(), master="Synthetic-P7-ordinary-stage-4681".toCharArray();
        String id;
        try {
            assertNull(KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,wrong,se,we,foreground::get));
            var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,master,se,we,foreground::get);
            assertNotNull(session);
            // An authenticated worker has the derived key, not the password buffer.
            java.util.Arrays.fill(master,'\0');
            try(session) {
                var initial=messages(session.execute(read));
                assertEquals(cold?2:1,initial.size());
                assertTrue(initial.stream().anyMatch(row->BASE.equals(row.get("id"))));
                assertTrue(messages(session.execute(other)).isEmpty());
                if(cold) id=args.getString("p7FreshCommandMessageId");
                else id=(String)data(session.execute(send)).get("messageId");
                assertNotNull(id); assertTrue(id.matches("[0-9a-f-]{36}")); assertNotEquals(BASE,id);
                var after=messages(session.execute(read));
                assertEquals(2,after.size());
                assertEquals(1L,after.stream().filter(row->id.equals(row.get("id")) && TEXT.equals(row.get("text"))).count());
                if(!cold) {
                    assertThrows(Exception.class,()->session.execute(foreignSend));
                    assertThrows(Exception.class,()->session.execute(read));
                } else {
                    foreground.set(false);
                    assertThrows(Exception.class,()->session.execute(read));
                    foreground.set(true);
                    assertThrows(Exception.class,()->session.execute(read));
                }
            }
        } finally {
            java.util.Arrays.fill(wrong,'\0');java.util.Arrays.fill(master,'\0');
        }
        var after=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",after.reasonCode);
        assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        Bundle marker=new Bundle();
        marker.putString("ordinaryFreshCommandSessionPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryFreshCommandMessageId",id);
        marker.putString("ordinaryFreshCommandCold",String.valueOf(cold));
        instr.sendStatus(0,marker);
    }
}
