package com.yubin.formyself;

import org.junit.Test;
import java.util.Map;
import static org.junit.Assert.*;

/** Fast host JVM transaction state checks alongside the real SQLCipher CI
 * fixture. Fake rows test the native decisions, never count as DB evidence. */
public class KanataP7NativeDeferredReplyTest {
    private static final KanataP7NativeTurnWrite.Guard LIVE=()->{};
    static final class Tx implements KanataP7NativeTurnWrite.Transaction {
        String taskState="pending";long due=1000,expires=300000,lease=0,attempt=0,revision=1;
        boolean stale=false,hasReply=false,group=false,newestReply=false;
        int writes=0;
        @Override public Map<String,Object> one(KanataP7NativeTurnWrite.Statement statement,Object... args){
            return switch(statement){
                case CONVERSATION -> Map.of("world_id","w","id","c","type",group?"group":"private","revision",1L);
                case WORLD -> Map.of("id","w","identity_id","u","archived",0L);
                case WORLD_IDENTITY -> Map.of("world_id","w","id","u","display_name","fixture");
                case PENDING -> !"pending".equals(taskState)?null:Map.of("id","t","deferred_message_id","s","deferred_revision",revision,
                        "not_before",due,"deferred_expires_at",expires);
                case LATEST -> Map.of("id",stale?"other":"s","revision",revision,"sender_id","u","status","complete","deleted",0L);
                case NEWEST -> Map.of("id",newestReply?"r":stale?"other":"s","revision",revision,"sender_id",newestReply?"speaker":"u","status","complete","deleted",0L);
                case PRIOR -> Map.of("id","t","state",taskState);
                case DEFERRED_HEADER -> Map.ofEntries(Map.entry("world_id","w"),Map.entry("id","t"),Map.entry("conversation_id","c"),
                        Map.entry("kind","reply"),Map.entry("idempotency_key","deferred-reply-v1:s:1"),Map.entry("source_revision",revision),
                        Map.entry("not_before",due),Map.entry("has_reply",1L),Map.entry("source_count",1L),Map.entry("state",taskState),
                        Map.entry("lease_until",lease),Map.entry("attempt",attempt));
                case DEFERRED_LINK -> Map.of("id","s","revision",revision);
                case REPLY_SOURCE -> "s".equals(args[2])?Map.ofEntries(Map.entry("id","s"),Map.entry("world_id","w"),Map.entry("conversation_id","c"),Map.entry("role","user"),
                        Map.entry("sender_type","user"),Map.entry("sender_id","u"),Map.entry("status","complete"),Map.entry("revision",revision),Map.entry("turn_id","turn"),Map.entry("deleted",0L)):
                        hasReply?Map.ofEntries(Map.entry("id","r"),Map.entry("world_id","w"),Map.entry("conversation_id","c"),Map.entry("role","assistant"),Map.entry("sender_type","character"),Map.entry("status","complete"),Map.entry("turn_id","turn"),Map.entry("reply_to_message_id","s"),Map.entry("reply_to_revision",1L),Map.entry("revision",1L),Map.entry("deleted",0L)):null;
                default -> throw new AssertionError(statement);
            };
        }
        @Override public int execute(KanataP7NativeTurnWrite.Statement statement,Object... args){
            return switch(statement){
                case DEFERRED_EXPIRE_LEASE -> {
                    if("running".equals(taskState)&&lease<=((Number)args[2]).longValue()){taskState="failed";lease=0;writes++;yield 1;}
                    yield 0;
                }
                case DEFERRED_CLAIM -> {
                    assertEquals("pending",taskState);taskState="running";attempt++;lease=((Number)args[0]).longValue();writes++;yield 1;
                }
                case DEFERRED_ABANDON -> {assertEquals("pending",taskState);taskState="cancelled";lease=0;writes++;yield 1;}
                case DEFERRED_FINISH -> {assertEquals("running",taskState);taskState=(String)args[0];lease=0;writes++;yield 1;}
                default -> throw new AssertionError(statement);
            };
        }
    }
    @Test public void dueClaimAndActualReplyProofOnly()throws Exception{
        var tx=new Tx();var task=KanataP7NativeDeferredReply.pending(tx,LIVE,"w","c");
        assertNull(KanataP7NativeDeferredReply.claim(tx,LIVE,task,999));assertEquals(0,tx.writes);
        var claim=KanataP7NativeDeferredReply.claim(tx,LIVE,task,1000);assertNotNull(claim);
        assertEquals(1L,claim.attempt());assertEquals(121000L,claim.leaseUntil());assertEquals(1,tx.writes);
        assertNull(KanataP7NativeDeferredReply.claim(tx,LIVE,task,1001));assertEquals(1,tx.writes);
        assertThrows(IllegalStateException.class,()->KanataP7NativeDeferredReply.finish(tx,LIVE,claim,true,"r",1002));assertEquals("running",tx.taskState);
        tx.hasReply=true;KanataP7NativeDeferredReply.finish(tx,LIVE,claim,true,"r",1002);assertEquals("succeeded",tx.taskState);
        assertThrows(IllegalStateException.class,()->KanataP7NativeDeferredReply.finish(tx,LIVE,claim,true,"r",1002));assertEquals(2,tx.writes);
    }
    @Test public void exactRunningClaimCannotAuthorizeForeignOrExpiredDispatch()throws Exception{
        var tx=new Tx();var task=KanataP7NativeDeferredReply.pending(tx,LIVE,"w","c");
        var claim=KanataP7NativeDeferredReply.claim(tx,LIVE,task,1000);
        KanataP7NativeDeferredReply.requireRunning(tx,LIVE,claim,"w","c","s",1,1001);
        assertThrows(IllegalStateException.class,()->KanataP7NativeDeferredReply.requireRunning(tx,LIVE,claim,"w","other","s",1,1001));
        assertThrows(IllegalStateException.class,()->KanataP7NativeDeferredReply.requireRunning(tx,LIVE,claim,"w","c","s",2,1001));
        assertThrows(IllegalStateException.class,()->KanataP7NativeDeferredReply.requireRunning(tx,LIVE,claim,"w","c","s",1,121000));
        tx.attempt++;
        assertThrows(IllegalStateException.class,()->KanataP7NativeDeferredReply.requireRunning(tx,LIVE,claim,"w","c","s",1,1001));
        assertEquals("running",tx.taskState);assertEquals(1,tx.writes);
    }
    @Test public void groupClaimRechecksActualCompletedPrefixAndOnlyExactSource()throws Exception{
        for(boolean immediate:new boolean[]{false,true}){
            var tx=new Tx();tx.group=true;var task=KanataP7NativeDeferredReply.pending(tx,LIVE,"w","c");
            var claim=immediate?KanataP7NativeDeferredReply.claimImmediate(tx,LIVE,task,999):KanataP7NativeDeferredReply.claim(tx,LIVE,task,1000);
            assertNotNull(claim);KanataP7NativeDeferredReply.requireGroupClaim(tx,LIVE,claim,"w","c","s",1,"s",1001);
            tx.hasReply=true;tx.newestReply=true;
            KanataP7NativeDeferredReply.requireGroupClaim(tx,LIVE,claim,"w","c","s",1,"r",1002);
            assertThrows(IllegalStateException.class,()->KanataP7NativeDeferredReply.requireGroupClaim(tx,LIVE,claim,"w","c","s",1,"s",1002));
            assertThrows(IllegalStateException.class,()->KanataP7NativeDeferredReply.requireGroupClaim(tx,LIVE,claim,"w","other","s",1,"r",1002));
            tx.stale=true;assertThrows(IllegalStateException.class,()->KanataP7NativeDeferredReply.requireGroupClaim(tx,LIVE,claim,"w","c","s",1,"r",1002));tx.stale=false;
            KanataP7NativeDeferredReply.finish(tx,LIVE,claim,true,"r",1003);
            assertEquals(immediate?"cancelled":"succeeded",tx.taskState);
        }
    }
    @Test public void partialGroupFailureSettlesTaskButNeverGrantsAColdReplay()throws Exception{
        var tx=new Tx();tx.group=true;var task=KanataP7NativeDeferredReply.pending(tx,LIVE,"w","c");
        var claim=KanataP7NativeDeferredReply.claim(tx,LIVE,task,1000);
        tx.newestReply=true;tx.hasReply=true;
        KanataP7NativeDeferredReply.finish(tx,LIVE,claim,false,null);
        assertEquals("failed",tx.taskState);assertTrue(tx.hasReply);
        assertNull(KanataP7NativeDeferredReply.claim(tx,LIVE,task,1001));
        assertThrows(IllegalStateException.class,()->KanataP7NativeDeferredReply.requireGroupClaim(tx,LIVE,claim,"w","c","s",1,"r",1002));
    }

    @Test public void explicitImmediateClaimsOnlyOnceBeforeDueAndRetainsCancelledTask()throws Exception{
        var tx=new Tx();var task=KanataP7NativeDeferredReply.pending(tx,LIVE,"w","c");
        var claim=KanataP7NativeDeferredReply.claimImmediate(tx,LIVE,task,999);assertNotNull(claim);assertTrue(claim.immediate());
        assertEquals(1L,claim.attempt());assertEquals("cancelled",tx.taskState);assertEquals(2,tx.writes);
        assertNull(KanataP7NativeDeferredReply.claimImmediate(tx,LIVE,task,1000));
        assertNull(KanataP7NativeDeferredReply.claim(tx,LIVE,task,1000));
        KanataP7NativeDeferredReply.requireRunning(tx,LIVE,claim,"w","c","s",1,999);
        assertThrows(IllegalStateException.class,()->KanataP7NativeDeferredReply.finish(tx,LIVE,claim,true,"r",999));
        tx.hasReply=true;KanataP7NativeDeferredReply.finish(tx,LIVE,claim,true,"r",999);
        assertEquals("cancelled",tx.taskState);assertEquals(2,tx.writes);
        tx.taskState="pending";
        assertThrows(IllegalStateException.class,()->KanataP7NativeDeferredReply.requireRunning(tx,LIVE,claim,"w","c","s",1,1000));
        // Even if a later retry reconstructs the same not_before and source,
        // its new immediate claim increments persisted attempt. It must
        // never validate the prior native receipt.
        tx.hasReply=false;
        var again=KanataP7NativeDeferredReply.claimImmediate(tx,LIVE,task,1000);
        assertNotNull(again);assertEquals(2L,again.attempt());assertEquals("cancelled",tx.taskState);
        assertThrows(IllegalStateException.class,()->KanataP7NativeDeferredReply.requireRunning(tx,LIVE,claim,"w","c","s",1,1001));
    }
    @Test public void boundedObservationNeverReturnsClaimOrLeaseAuthority()throws Exception{
        var tx=new Tx();var task=KanataP7NativeDeferredReply.pending(tx,LIVE,"w","c");
        var view=KanataP7NativeDeferredReply.inspect(tx,LIVE,"w","c");
        assertEquals(Map.of("worldId","w","conversationId","c","sourceId","s","status","pending","checkAt",1000L),view.wire());
        var claim=KanataP7NativeDeferredReply.claim(tx,LIVE,task,1000);
        assertEquals("running",KanataP7NativeDeferredReply.inspect(tx,LIVE,"w","c").status());
        KanataP7NativeDeferredReply.finish(tx,LIVE,claim,false,null);
        var end=KanataP7NativeDeferredReply.inspect(tx,LIVE,"w","c");
        assertEquals("failed",end.status());assertEquals(0L,end.checkAt());
    }
    @Test public void staleAndExpiredOrCancelledNeverClaim()throws Exception{
        for(String mode:new String[]{"stale","expired","cancel"}){
            var tx=new Tx();
            if("expired".equals(mode))tx.expires=1000;
            var task=KanataP7NativeDeferredReply.pending(tx,LIVE,"w","c");
            if("stale".equals(mode))tx.stale=true;
            if("cancel".equals(mode))KanataP7NativeDeferredReply.cancel(tx,LIVE,task);
            assertNull(KanataP7NativeDeferredReply.claim(tx,LIVE,task,1001));assertEquals("cancelled",tx.taskState);assertEquals(1,tx.writes);
        }
    }
    @Test public void expiredLeaseAndReclaimCannotUseOldClaimReceipt()throws Exception{
        var tx=new Tx();var task=KanataP7NativeDeferredReply.pending(tx,LIVE,"w","c");
        var one=KanataP7NativeDeferredReply.claim(tx,LIVE,task,1000);
        assertNull(KanataP7NativeDeferredReply.claim(tx,LIVE,task,121000));assertEquals("failed",tx.taskState);
        tx.taskState="pending";tx.due=121001; // simulate explicit retry-created same task ID
        var rescheduled=KanataP7NativeDeferredReply.pending(tx,LIVE,"w","c");
        var two=KanataP7NativeDeferredReply.claim(tx,LIVE,rescheduled,121001);
        assertEquals(2L,two.attempt());assertNotEquals(one.leaseUntil(),two.leaseUntil());
        assertThrows(IllegalStateException.class,()->KanataP7NativeDeferredReply.finish(tx,LIVE,one,false,null));
        assertEquals("running",tx.taskState);KanataP7NativeDeferredReply.finish(tx,LIVE,two,false,null);assertEquals("failed",tx.taskState);
    }
}
