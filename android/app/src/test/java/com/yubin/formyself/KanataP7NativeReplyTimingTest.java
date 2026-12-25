package com.yubin.formyself;

import org.junit.Test;
import java.time.Instant;
import static org.junit.Assert.*;

public final class KanataP7NativeReplyTimingTest {
    @Test public void localSlotMatchesMondayOneMidnightAndDstBoundary(){
        long midnight=Instant.parse("2026-12-20T16:00:00Z").toEpochMilli();
        assertEquals(new KanataP7NativeReplyTiming.Slot(1,0),KanataP7NativeReplyTiming.localSlot(midnight,"Asia/Shanghai"));
        assertEquals(new KanataP7NativeReplyTiming.Slot(7,960),KanataP7NativeReplyTiming.localSlot(midnight,"UTC"));
        assertEquals(new KanataP7NativeReplyTiming.Slot(7,119),KanataP7NativeReplyTiming.localSlot(Instant.parse("2026-03-08T06:59:00Z").toEpochMilli(),"America/New_York"));
        assertEquals(new KanataP7NativeReplyTiming.Slot(7,180),KanataP7NativeReplyTiming.localSlot(Instant.parse("2026-03-08T07:00:00Z").toEpochMilli(),"America/New_York"));
        assertThrows(IllegalStateException.class,()->KanataP7NativeReplyTiming.localSlot(midnight,"invalid-zone"));
        assertThrows(IllegalStateException.class,()->KanataP7NativeReplyTiming.localSlot(-1,"UTC"));
        assertTrue(KanataP7NativeReplyTiming.valid(1000));assertTrue(KanataP7NativeReplyTiming.valid(30000));
        assertFalse(KanataP7NativeReplyTiming.valid(999));assertFalse(KanataP7NativeReplyTiming.valid(30001));
    }

    private static final class FreshGroup implements KanataP7NativeTurnWrite.Transaction{
        String task=null;
        String newest="source";
        boolean group=true;
        int writes=0;
        @Override public java.util.Map<String,Object> one(KanataP7NativeTurnWrite.Statement statement,Object...args){
            return switch(statement){
                case CONVERSATION -> java.util.Map.of("world_id","w","id","c","type",group?"group":"private","revision",1L);
                case WORLD -> java.util.Map.of("id","w","identity_id","owner","archived",0L);
                case WORLD_IDENTITY -> java.util.Map.of("world_id","w","id","owner","display_name","fixture");
                case NEWEST,LATEST -> java.util.Map.of("id",newest,"revision",1L,"sender_id","owner","status","complete","deleted",0L);
                case PRIOR -> task==null?null:java.util.Map.of("id",task,"state","pending");
                case PENDING -> task==null?null:java.util.Map.of("id",task,"deferred_message_id","source","deferred_revision",1L);
                default -> throw new AssertionError(statement);
            };
        }
        @Override public int execute(KanataP7NativeTurnWrite.Statement statement,Object...args){
            writes++;
            return switch(statement){
                case SUPERSEDED -> 0;
                case CREATE -> {
                    assertNull(task);task=(String)args[0];assertEquals("deferred-reply-v1:source:1",args[3]);
                    assertEquals(12000L,args[5]);assertEquals("source",args[6]);assertEquals("{\"deferredReply\":{\"activityDelay\":true}}",args[9]);yield 1;
                }
                case SOURCE -> {assertEquals(task,args[1]);assertEquals("source",args[2]);yield 1;}
                default -> throw new AssertionError(statement);
            };
        }
    }
    @Test public void freshGroupDelayCannotReinsertSourceOrReuseExistingTask()throws Exception{
        var tx=new FreshGroup();var source=new KanataP7NativeTurnWrite.Receipt("source",1,null);
        var receipt=KanataP7NativeTurnWrite.scheduleFreshExisting(tx,()->{},"w","c",source,2000,10000);
        assertEquals("source",receipt.sourceId());assertEquals(tx.task,receipt.pendingId());assertEquals(3,tx.writes);
        assertThrows(IllegalArgumentException.class,()->KanataP7NativeTurnWrite.scheduleFreshExisting(tx,()->{},"w","c",source,2000,10000));
        assertEquals(3,tx.writes);
        var stale=new FreshGroup();stale.newest="other";
        assertThrows(IllegalArgumentException.class,()->KanataP7NativeTurnWrite.scheduleFreshExisting(stale,()->{},"w","c",source,2000,10000));
        var privateChat=new FreshGroup();privateChat.group=false;
        assertThrows(IllegalArgumentException.class,()->KanataP7NativeTurnWrite.scheduleFreshExisting(privateChat,()->{},"w","c",source,2000,10000));
        assertEquals(0,stale.writes);assertEquals(0,privateChat.writes);
    }
}
