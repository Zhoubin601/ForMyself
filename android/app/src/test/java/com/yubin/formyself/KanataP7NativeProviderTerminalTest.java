package com.yubin.formyself;

import org.junit.Test;
import static org.junit.Assert.*;

public final class KanataP7NativeProviderTerminalTest {
    private static final String ID="attempt-00000000-0000-4000-8000-000000000001";
    private static KanataP7NativeProviderTerminal.Frame frame(Object content,Object reason,KanataP7NativeProviderAttempt.Usage usage){
        return new KanataP7NativeProviderTerminal.Frame(content,reason,usage!=null,usage,false);
    }
    private static KanataP7NativeProviderTerminal.Receipt frames(boolean stream,KanataP7NativeProviderTerminal.Frame... values){
        return KanataP7NativeProviderTerminal.observeFrames(ID,stream,java.util.List.of(values));
    }
    @Test public void jsonProviderReplyAndActualUsageMustMatchTerminalAndCommit(){
        var r=frames(false,frame("  示例  ","stop",new KanataP7NativeProviderAttempt.Usage(12,4,null)));
        assertTrue(r.succeeded());assertEquals("示例",r.content());assertEquals(10,r.outputBytes());
        var terminal=new KanataP7NativeProviderAttempt.Attempt(ID,"model",false,1L,2L,"json","succeeded","","stop",
                new KanataP7NativeProviderAttempt.Usage(12,4,null),3,10);
        assertTrue(r.permits(terminal));assertTrue(r.permitsCommit("示例"));assertFalse(r.permitsCommit("forged"));
        assertFalse(r.permits(new KanataP7NativeProviderAttempt.Attempt(ID,"model",false,1L,2L,"json","succeeded","","stop",null,3,10)));
    }
    @Test public void sseAllowsUsageAfterFinishButRejectsTextAfterFinishOrDone(){
        var start=frame("hello","stop",null);
        var usage=frame(null,null,new KanataP7NativeProviderAttempt.Usage(12,4,2L));
        var done=new KanataP7NativeProviderTerminal.Frame(null,null,false,null,true);
        var r=frames(true,start,usage,done);
        assertTrue(r.succeeded());assertEquals("hello",r.content());assertEquals(Long.valueOf(2),r.usage().cacheHit());
        assertEquals("STREAM_PROTOCOL_VIOLATION",frames(true,start,frame("bad",null,null)).error());
        assertEquals("STREAM_PROTOCOL_VIOLATION",frames(true,start,done,frame(null,null,null)).error());
    }
    @Test public void truncationFilteringAndMissingStreamTerminalNeverCommit(){
        for(String reason:new String[]{"length","content_filter","tool_calls"}){
            var r=frames(false,frame("partial",reason,null));
            assertFalse(r.succeeded());assertFalse(r.permitsCommit("partial"));
            assertEquals(reason.equals("length")?"OUTPUT_TRUNCATED":"OUTPUT_INCOMPLETE",r.error());
        }
        assertEquals("STREAM_INTERRUPTED",frames(true,frame("partial",null,null)).error());
        assertEquals("HTTP_401",KanataP7NativeProviderTerminal.observe(ID,false,401,"application/json",new byte[0]).error());
    }
}
