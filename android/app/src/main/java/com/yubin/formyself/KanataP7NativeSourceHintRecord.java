package com.yubin.formyself;

import java.util.Objects;
import org.json.JSONObject;

/** Native-only recovery metadata, no message text, credential or authority.
 * Existing installation HMAC plus native current generation bind the record. */
final class KanataP7NativeSourceHintRecord {
    record Binding(String installation,String head,String generation,String dataset){
        Binding{
            need(id(installation)&&hex(head)&&id(generation)&&id(dataset));
        }
        @Override public String toString(){return "P7SourceHintBinding[redacted]";}
    }
    record Hint(String world,String conversation,String messageId){
        Hint{need(id(world)&&id(conversation)&&uuid(messageId));}
        @Override public String toString(){return "P7SourceHint[redacted]";}
    }
    record Record(Binding binding,Hint hint){
        Record{Objects.requireNonNull(binding);Objects.requireNonNull(hint);}
        @Override public String toString(){return "P7SourceHintRecord[redacted]";}
    }
    private KanataP7NativeSourceHintRecord(){}
    private static void need(boolean ok){if(!ok)throw new IllegalStateException("P7_SOURCE_HINT_REFUSED");}
    private static boolean id(String s){return s!=null&&s.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}");}
    private static boolean hex(String s){return s!=null&&s.matches("[a-f0-9]{64}");}
    private static boolean uuid(String s){return s!=null&&s.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");}
    static java.util.Map<String,Object> fields(Record record){
        var b=record.binding();var h=record.hint();
        var map=new java.util.LinkedHashMap<String,Object>();
        map.put("format","p7-native-source-hint-v1");map.put("installation",b.installation());
        map.put("head",b.head());map.put("generation",b.generation());map.put("dataset",b.dataset());
        map.put("world",h.world());map.put("conversation",h.conversation());map.put("messageId",h.messageId());
        return java.util.Collections.unmodifiableMap(map);
    }
    static JSONObject canonical(Record record)throws Exception{
        var raw=new JSONObject();
        for(var entry:fields(record).entrySet())raw.put(entry.getKey(),entry.getValue());
        return raw;
    }
    static Record parseFields(java.util.Map<?,?> raw,Binding expected){
        need(raw!=null&&raw.keySet().equals(java.util.Set.of("format","installation","head","generation","dataset","world","conversation","messageId"))
                &&"p7-native-source-hint-v1".equals(raw.get("format")));
        for(String key:new String[]{"installation","head","generation","dataset","world","conversation","messageId"})
            need(raw.get(key) instanceof String);
        var actual=new Binding((String)raw.get("installation"),(String)raw.get("head"),(String)raw.get("generation"),(String)raw.get("dataset"));
        need(actual.equals(expected));
        return new Record(actual,new Hint((String)raw.get("world"),(String)raw.get("conversation"),(String)raw.get("messageId")));
    }
    static Record parse(JSONObject raw,Binding expected)throws Exception{
        need(raw!=null);
        var values=new java.util.LinkedHashMap<String,Object>();
        var keys=raw.keys();while(keys.hasNext()){String name=keys.next();values.put(name,raw.get(name));}
        var record=parseFields(values,expected);
        // HMAC envelope and exact canonical bytes are checked by the native
        // durable file owner, with no unsigned extra hint fields.
        return record;
    }
}
