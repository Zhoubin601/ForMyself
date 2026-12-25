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
}
