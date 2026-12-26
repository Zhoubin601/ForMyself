package com.yubin.formyself;

import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

/** Native verification of actual provider response bytes before a renderer
 * terminal usage claim or assistant reply can be accepted. No network access. */
final class KanataP7NativeProviderTerminal {
    private static final Set<String> REASONS=Set.of("stop","length","max_tokens","max_output_tokens",
            "tool_calls","content_filter","insufficient_system_resource");
    private static final long MAX_SAFE=9_007_199_254_740_991L;
    record Receipt(String attemptId,String content,String reason,String error,
                   KanataP7NativeProviderAttempt.Usage usage,long outputBytes) {
        boolean succeeded(){return error.isEmpty();}
        boolean permits(KanataP7NativeProviderAttempt.Attempt terminal){
            return terminal!=null&&attemptId.equals(terminal.id())
                    &&(succeeded()?"succeeded":"failed").equals(terminal.status())
                    &&error.equals(terminal.error())&&reason.equals(terminal.reason())
                    &&Objects.equals(usage,terminal.usage())&&outputBytes==terminal.output();
        }
        boolean permitsCommit(String candidate){return succeeded()&&content.equals(candidate);}
        @Override public String toString(){return "P7NativeProviderTerminal[redacted]";}
    }
    private static final class Refused extends RuntimeException{
        Refused(String code){super(code);}
    }
    private static void need(boolean ok,String code){if(!ok)throw new Refused(code);}
    private KanataP7NativeProviderTerminal(){}
    private static boolean jsSpace(char c){
        return c==' '||c=='\t'||c=='\n'||c=='\r'||c=='\f'||c==0x0b||c=='\u00a0'||c=='\u1680'
                ||(c>='\u2000'&&c<='\u200a')||c=='\u2028'||c=='\u2029'||c=='\u202f'||c=='\u205f'||c=='\u3000'||c=='\ufeff';
    }
    private static String trim(String s){int l=0,r=s.length();while(l<r&&jsSpace(s.charAt(l)))l++;while(r>l&&jsSpace(s.charAt(r-1)))r--;return s.substring(l,r);}
    private static boolean truthy(Object v){
        return v!=null&&v!=JSONObject.NULL&&(!(v instanceof Boolean)||Boolean.TRUE.equals(v))
                &&(!(v instanceof Number)||((Number)v).doubleValue()!=0)&&(!(v instanceof String)||!((String)v).isEmpty());
    }
    private static Long integer(Object v){
        if(!(v instanceof Number n))return null;
        double d=n.doubleValue();long l=n.longValue();
        return Double.isFinite(d)&&d==l&&l>=0&&l<=MAX_SAFE?l:null;
    }
    private static KanataP7NativeProviderAttempt.Usage usage(Object raw){
        if(!(raw instanceof JSONObject json))return null;
        Long prompt=integer(json.opt("prompt_tokens")),completion=integer(json.opt("completion_tokens"));
        if(prompt==null||completion==null)return null;
        Long hit=integer(json.opt("prompt_cache_hit_tokens"));
        return new KanataP7NativeProviderAttempt.Usage(prompt,completion,hit!=null&&hit<=prompt?hit:null);
    }
    private static JSONObject json(String value){
        try{
            JSONTokener tokener=new JSONTokener(value);Object parsed=tokener.nextValue();
            need(parsed instanceof JSONObject&&tokener.nextClean()==0,"INVALID_RESPONSE");return (JSONObject)parsed;
        }catch(Refused denied){throw denied;}catch(Exception denied){throw new Refused("INVALID_RESPONSE");}
    }
    private static void validUnicode(String content){
        for(int i=0;i<content.length();i++){
            char c=content.charAt(i);
            if(Character.isHighSurrogate(c)){need(i+1<content.length()&&Character.isLowSurrogate(content.charAt(i+1)),"INVALID_RESPONSE");i++;}
            else need(!Character.isLowSurrogate(c),"INVALID_RESPONSE");
        }
    }
    /** Internal decoded event. Tests exercise the same state machine with no
     * dependency on unimplemented Android host JSONObject stubs. */
    record Frame(Object content,Object reason,boolean usagePresent,KanataP7NativeProviderAttempt.Usage usage,boolean done){}
    private static final class Accumulator{
        final boolean stream;
        final StringBuilder text=new StringBuilder();
        String reason="";KanataP7NativeProviderAttempt.Usage tokens;boolean done;
        Accumulator(boolean stream){this.stream=stream;}
        void accept(Frame frame){
            need(!done,"STREAM_PROTOCOL_VIOLATION");
            if(frame.done()){done=true;return;}
            Object content=frame.content(),terminal=frame.reason();
            if(stream&&!reason.isEmpty()&&truthy(content))throw new Refused("STREAM_PROTOCOL_VIOLATION");
            if(frame.usagePresent())tokens=frame.usage();
            need(content==null||content==JSONObject.NULL||content instanceof String,stream?"STREAM_PROTOCOL_VIOLATION":"INVALID_RESPONSE");
            if(truthy(terminal)){
                need(terminal instanceof String&&REASONS.contains(terminal)&&(reason.isEmpty()||reason.equals(terminal)),"INVALID_RESPONSE");
                reason=(String)terminal;
            }
            if(content instanceof String delta)text.append(delta);
            need(text.length()<=64000,"OUTPUT_TOO_LARGE");
        }
        void finish(){
            if(stream&&!done&&reason.isEmpty())throw new Refused("STREAM_INTERRUPTED");
            if(Set.of("length","max_tokens","max_output_tokens").contains(reason))throw new Refused("OUTPUT_TRUNCATED");
            if(Set.of("tool_calls","content_filter","insufficient_system_resource").contains(reason))throw new Refused("OUTPUT_INCOMPLETE");
            validUnicode(text.toString());
            need(!trim(text.toString()).isEmpty(),"EMPTY_RESPONSE");
        }
        Receipt receipt(String id,String error){
            String raw=text.toString();long output=Math.min(256000L,raw.getBytes(StandardCharsets.UTF_8).length);
            return new Receipt(id,error.isEmpty()?trim(raw):"",reason,error,tokens,output);
        }
    }
    static Receipt observeFrames(String id,boolean stream,java.util.List<Frame> frames){
        var a=new Accumulator(stream);String error="";
        try{for(var frame:frames)a.accept(frame);a.finish();}catch(Refused refused){error=refused.getMessage();}
        return a.receipt(id,error);
    }
    static Receipt observe(String id,boolean requestedStream,int http,String contentType,byte[] body){
        var a=new Accumulator(requestedStream&&"text/event-stream".equals(contentType));String error="";
        try{
            need(http>=100&&http<=599,"INVALID_RESPONSE");
            if(http<200||http>=300)throw new Refused(http==413?"CONTEXT_LENGTH_EXCEEDED":"HTTP_"+http);
            need(body!=null&&body.length<=2*1024*1024,"OUTPUT_TOO_LARGE");
            String decoded;
            try{decoded=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(body)).toString();}
            catch(Exception invalid){throw new Refused("INVALID_RESPONSE");}
            String[] lines=a.stream?decoded.split("\r?\n",-1):new String[]{decoded};
            for(String raw:lines){
                String line=raw;
                if(a.stream){
                    if(!line.startsWith("data:"))continue;
                    line=trim(line.substring(5));if(line.isEmpty())continue;
                    if("[DONE]".equals(line)){a.accept(new Frame(null,null,false,null,true));continue;}
                }
                JSONObject object=json(line);
                JSONArray choices=object.optJSONArray("choices");
                JSONObject choice=choices==null?null:choices.optJSONObject(0);
                JSONObject message=choice==null?null:choice.optJSONObject(a.stream?"delta":"message");
                Object content=message==null?null:message.opt("content");
                Object terminal=choice==null?null:choice.opt("finish_reason");
                Object usageValue=object.opt("usage");
                a.accept(new Frame(content,terminal,truthy(usageValue),usage(usageValue),false));
            }
            a.finish();
        }catch(Refused refused){error=refused.getMessage();}
        return a.receipt(id,error);
    }
}
