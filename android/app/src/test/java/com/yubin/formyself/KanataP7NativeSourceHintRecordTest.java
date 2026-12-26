package com.yubin.formyself;

import org.junit.Test;
import static org.junit.Assert.*;

public final class KanataP7NativeSourceHintRecordTest{
    private static KanataP7NativeSourceHintRecord.Binding binding(String head){
        return new KanataP7NativeSourceHintRecord.Binding("installation",head,"generation","dataset");
    }
    @Test public void exactBoundHintRoundTripAndRejectChangedHead()throws Exception{
        var b=binding("a".repeat(64));
        var h=new KanataP7NativeSourceHintRecord.Hint("world","conversation","00000000-0000-4000-8000-000000000001");
        var record=new KanataP7NativeSourceHintRecord.Record(b,h);
        var raw=KanataP7NativeSourceHintRecord.fields(record);
        assertEquals(record,KanataP7NativeSourceHintRecord.parseFields(raw,b));
        assertThrows(IllegalStateException.class,()->KanataP7NativeSourceHintRecord.parseFields(raw,binding("b".repeat(64))));
    }
    @Test public void refuseUnknownFieldsAndForgedId(){
        assertThrows(IllegalStateException.class,()->new KanataP7NativeSourceHintRecord.Hint("world","conversation","not-a-native-uuid"));
        assertThrows(IllegalStateException.class,()->{
            var b=binding("a".repeat(64));
            var h=new KanataP7NativeSourceHintRecord.Hint("world","conversation","00000000-0000-4000-8000-000000000001");
            var raw=new java.util.LinkedHashMap<>(KanataP7NativeSourceHintRecord.fields(new KanataP7NativeSourceHintRecord.Record(b,h)));
            raw.put("text","synthetic not allowed");
            KanataP7NativeSourceHintRecord.parseFields(raw,b);
        });
    }
}
