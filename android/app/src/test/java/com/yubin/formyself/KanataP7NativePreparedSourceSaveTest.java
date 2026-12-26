package com.yubin.formyself;

import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public final class KanataP7NativePreparedSourceSaveTest {
    private static final class FakeTx implements KanataP7NativeTurnWrite.Transaction {
        int writes;
        long conversationRevision=1;
        Map<String,Object> row;
        @Override public Map<String,Object> one(KanataP7NativeTurnWrite.Statement s,Object... args){
            return switch(s){
                case CONVERSATION -> "world".equals(args[0])&&"conversation".equals(args[1])
                        ?Map.of("world_id","world","id","conversation","type","private","revision",conversationRevision):null;
                case WORLD -> "world".equals(args[0])?Map.of("id","world","identity_id","owner"):null;
                case WORLD_IDENTITY -> "world".equals(args[0])&&"owner".equals(args[1])?Map.of("world_id","world","id","owner","display_name","Synthetic"):null;
                case LATEST -> "user".equals(args[2])?row:null;
                case IDENTITY -> row!=null&&row.get("id").equals(args[0])?row:null;
                case STATE -> row!=null&&"world".equals(args[0])&&"conversation".equals(args[1])&&row.get("id").equals(args[2])?row:null;
                default -> throw new AssertionError("unexpected query "+s);
            };
        }
        @Override public int execute(KanataP7NativeTurnWrite.Statement s,Object... args){
            writes++;
            if(s==KanataP7NativeTurnWrite.Statement.CANCEL)return 0;
            assertEquals(KanataP7NativeTurnWrite.Statement.INSERT,s);
            assertNull(row);
            row=Map.of("id",args[0],"sender_id",args[5],"created_at",args[8],"revision",1L,"status","complete","content",args[7]);
            return 1;
        }
    }
    @Test public void readOnlyReservationReturnsNativeIdAndSaveUsesExactlyItOnce()throws Exception{
        FakeTx tx=new FakeTx();
        var guard=(KanataP7NativeTurnWrite.Guard)()->{};
        var plan=KanataP7NativePreparedSourceSave.prepare(tx,guard,"world","conversation","synthetic source",1000);
        assertEquals(0,tx.writes);
        assertNotEquals(plan.ticket(),plan.turn().source());
        assertEquals(plan.turn().source(),KanataP7NativePreparedSourceSave.receipt(plan,true).get("messageId"));
        assertFalse(KanataP7NativeTurnWrite.inspectPreparedSource(tx,guard,"world","conversation",plan.turn().source()));
        var received=KanataP7NativeTurnWrite.save(tx,guard,plan.turn());
        assertEquals(plan.turn().source(),received.sourceId());
        assertEquals("synthetic source",tx.row.get("content"));
        assertTrue(KanataP7NativeTurnWrite.inspectPreparedSource(tx,guard,"world","conversation",plan.turn().source()));
        int count=tx.writes;
        assertThrows(IllegalArgumentException.class,()->KanataP7NativeTurnWrite.save(tx,guard,plan.turn()));
        assertEquals(count,tx.writes);
        assertThrows(IllegalArgumentException.class,()->KanataP7NativeTurnWrite.inspectPreparedSource(tx,guard,"other","conversation",plan.turn().source()));
    }
    @Test public void changedConversationRevisionRefusesBeforeMutation()throws Exception{
        FakeTx tx=new FakeTx();
        var guard=(KanataP7NativeTurnWrite.Guard)()->{};
        var plan=KanataP7NativePreparedSourceSave.prepare(tx,guard,"world","conversation","synthetic source",1000);
        tx.conversationRevision=2;
        assertThrows(IllegalArgumentException.class,()->KanataP7NativeTurnWrite.save(tx,guard,plan.turn()));
        assertEquals(0,tx.writes);
    }
    @Test public void rendererCommandCannotNominateSourceIdOrClock(){
        var cmd=KanataP7NativeChatCommand.parse(Map.of("type","prepareSourceSend","worldId","world","conversationId","conversation","text","synthetic"));
        assertEquals(KanataP7NativeChatCommand.Kind.PREPARE_SOURCE_SEND,cmd.kind());
        assertThrows(IllegalArgumentException.class,()->KanataP7NativeChatCommand.parse(Map.of("type","prepareSourceSend","worldId","world","conversationId","conversation","text","synthetic","messageId","forged")));
        assertThrows(IllegalArgumentException.class,()->KanataP7NativeChatCommand.parse(Map.of("type","commitSourceSend","worldId","world","conversationId","conversation","ticket","forged")));
    }
}
