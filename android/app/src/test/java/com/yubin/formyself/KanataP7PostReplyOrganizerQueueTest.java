package com.yubin.formyself;
import org.junit.Test;
import static org.junit.Assert.*;
public class KanataP7PostReplyOrganizerQueueTest {
    @Test public void oneUseCommittedScopeDoesNotAcceptAnotherWorldOrActorReplay(){
        var queue=new KanataP7PostReplyOrganizerQueue();
        var first=new KanataP7PostReplyOrganizerQueue.Scope("w","c","source","one","reply1");
        var second=new KanataP7PostReplyOrganizerQueue.Scope("w","c","source","two","reply2");
        queue.offer(first);queue.offer(second);queue.offer(first);
        assertNull(queue.take("other","c","source").scope());
        assertNull(queue.take("w","other","source").scope());
        var a=queue.take("w","c","source");assertEquals(first,a.scope());assertEquals(1,a.remaining());
        queue.offer(first);
        var b=queue.take("w","c","source");assertEquals(second,b.scope());assertEquals(0,b.remaining());
        assertNull(queue.take("w","c","source").scope());
        var revised=new KanataP7PostReplyOrganizerQueue.Scope("w","c","source","one","other-reply");
        queue.offer(revised);assertEquals(revised,queue.take("w","c","source").scope());
        queue.offer(new KanataP7PostReplyOrganizerQueue.Scope("w","c","next","one","reply3"));
        queue.clear();assertNull(queue.take("w","c","next").scope());
    }
    @Test public void boundedQueueDoesNotReplayDroppedScopeAndRetainsLatest(){
        var queue=new KanataP7PostReplyOrganizerQueue();
        for(int i=0;i<20;i++)queue.offer(new KanataP7PostReplyOrganizerQueue.Scope("w","c","source"+i,"actor","reply"+i));
        assertNull(queue.take("w","c","source0").scope());
        queue.offer(new KanataP7PostReplyOrganizerQueue.Scope("w","c","source0","actor","reply0"));
        assertNull(queue.take("w","c","source0").scope());
        assertEquals("reply19",queue.take("w","c","source19").scope().reply());
    }
}
