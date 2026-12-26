package com.yubin.formyself;

import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public final class KanataP7NativeManualWindowTest {
    private static final long W=1800000L;
    @Test public void nativeUtcWindowBoundsMatchCatchUpCapAndNoBackwardReplay(){
        var first=KanataP7NativeManualWindow.Expected.calculate(0,24*W,3);
        assertTrue(first.due());assertEquals(18*W,first.start());assertEquals(19*W,first.end());assertEquals(18*W,first.skipped());
        assertTrue(first.more());assertEquals("world-window-v1:18:"+19*W,first.key());
        var cap=KanataP7NativeManualWindow.Expected.calculate(0,24*W,1);
        assertEquals(22*W,cap.start());assertEquals(23*W,cap.end());assertEquals(22*W,cap.skipped());
        var partial=KanataP7NativeManualWindow.Expected.calculate(23*W+17,24*W+123,3);
        assertTrue(partial.due());assertEquals(23*W+17,partial.start());assertEquals(24*W,partial.end());assertEquals(0L,partial.skipped());assertFalse(partial.more());
        for(long now:new long[]{24*W-1,24*W,24*W+1}){
            var noDue=KanataP7NativeManualWindow.Expected.calculate(24*W,now,3);
            assertFalse(noDue.due());assertFalse(noDue.more());assertEquals(24*W,noDue.end());assertEquals(0L,noDue.skipped());
        }
        assertThrows(IllegalStateException.class,()->KanataP7NativeManualWindow.Expected.calculate(0,100,0));
        assertThrows(IllegalStateException.class,()->KanataP7NativeManualWindow.Expected.calculate(-1,100,3));
    }
    @Test public void parserOnlyAcceptsExactWorldRevisionAndPriorWatermark(){
        var ok=KanataP7NativeChatCommand.parse(Map.of("type","advanceManualWindow","worldId","world-one","worldRevision",2,"watermark",0));
        assertEquals(KanataP7NativeChatCommand.Kind.ADVANCE_MANUAL_WINDOW,ok.kind());assertEquals(2L,ok.expectedRevision());assertEquals("0",ok.text());
        assertNull(ok.conversationId());assertNull(ok.payload());
        for(var bad:java.util.List.of(
            Map.of("type","advanceManualWindow","worldId","world-one","worldRevision",2,"watermark",0,"now",3),
            Map.of("type","advanceManualWindow","worldId","world-one","worldRevision",0,"watermark",0),
            Map.of("type","advanceManualWindow","worldId","world-one","worldRevision",2,"watermark",-1),
            Map.of("type","advanceManualWindow","worldId","world-one","worldRevision",2,"watermark",0.5),
            Map.of("type","advanceManualWindow","worldId","world-one","worldRevision",2,"watermark",0,"windows",6)))
            assertThrows(IllegalArgumentException.class,()->KanataP7NativeChatCommand.parse(bad));
    }
}
