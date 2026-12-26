package com.yubin.formyself;

import android.content.Context;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;
import org.json.JSONObject;

/** Worker-confined one-use configured provider exchange for native organizer
 * plans. The organizer owns durable pending and verified dispatch stages. */
final class KanataP7NativeProductExchange implements AutoCloseable {
    private final KanataP7NativeProviderCredentialSource auth;
    private final KanataP7NativeProviderRequestPlan.Binding binding;
    private final KanataP7NativeProviderRequestPlan.Gate gate;
    private final BooleanSupplier live;
    private boolean closed;
    record Result(JSONObject terminal,String response,boolean succeeded){}
    private static void need(boolean ok){if(!ok)throw new IllegalStateException("P7_PRODUCT_EXCHANGE_REFUSED");}
    KanataP7NativeProductExchange(Context c,Context assets,KanataDurableTxControl.ProductActiveConversationSession session,
            String lease,long revision,String scope,BooleanSupplier live)throws Exception{
        need(session.owns(c,assets)&&live.getAsBoolean());
        this.live=live;
        auth=KanataP7NativeProviderCredentialSource.forProductIntegration(c,assets,session,()->{
            need(!closed&&live.getAsBoolean());return session.providerScope(lease,scope,revision);
        });
        binding=auth.readRuntime();gate=new KanataP7NativeProviderRequestPlan.Gate(binding);
        var endpoint=java.net.URI.create(binding.endpoint());need(endpoint.getHost()!=null&&!endpoint.getHost().endsWith(".invalid")&&!binding.model().startsWith("p7-native-"));
    }
    String model(){return binding.model();}
    boolean official(){var endpoint=java.net.URI.create(binding.endpoint());return "api.deepseek.com".equalsIgnoreCase(endpoint.getHost())&&(endpoint.getPort()==-1||endpoint.getPort()==443);}
    private boolean current(){return !closed&&live.getAsBoolean()&&auth.current(binding);}
    JSONObject pending(JSONArray prompt)throws Exception{
        var messages=messages(prompt);long bytes=inputBytes(messages);
        need(current()&&bytes>0&&bytes<=128000);
        return new JSONObject().put("id","attempt-"+java.util.UUID.randomUUID()).put("model",model()).put("officialProvider",official())
            .put("startedAt",System.currentTimeMillis()).put("finishedAt",JSONObject.NULL).put("transport","json").put("status","pending")
            .put("errorCode","").put("finishReason","").put("usage",JSONObject.NULL).put("estimatedInputTokens",bytes).put("estimatedOutputTokens",0);
    }
    private static List<Map<String,String>> messages(JSONArray prompt)throws Exception{
        need(prompt!=null&&prompt.length()>0&&prompt.length()<=51);
        var result=new ArrayList<Map<String,String>>();
        for(int i=0;i<prompt.length();i++){
            var row=prompt.getJSONObject(i);need(row.length()==2&&row.has("role")&&row.has("content")&&row.get("role") instanceof String&&row.get("content") instanceof String);
            result.add(Map.of("role",row.getString("role"),"content",row.getString("content")));
        }return List.copyOf(result);
    }
    private static long inputBytes(List<Map<String,String>> messages){
        return String.join("\n",messages.stream().map(row->row.get("content")).collect(java.util.stream.Collectors.toList())).getBytes(StandardCharsets.UTF_8).length;
    }
    Result dispatch(JSONObject pending,JSONArray prompt,KanataP7NativeProviderRequestPlan.Purpose purpose,long remaining)throws Exception{
        need(current()&&remaining>0&&remaining<=120000);
        var a=KanataP7NativeProviderAttempt.parse(pending.toString());var messages=messages(prompt);
        need(a.input()==inputBytes(messages)&&"pending".equals(a.status())&&a.model().equals(model())&&a.official()==official());
        var pin=new KanataP7NativeProviderRequestPlan.Pending(a.id(),a.model(),a.official(),a.transport(),a.input());
        var permit=gate.prepare(purpose,binding,pin,null,a.id(),messages,this::current);
        var check=new KanataP7NativeProviderExchange.Current(){
            public KanataP7NativeProviderRequestPlan.Binding binding(){return current()?binding:null;}
            public KanataP7NativeProviderRequestPlan.Pending pending(){return pin;}
            public boolean live(){return current();}
        };
        byte[] buffer=new byte[2*1024*1024];int[] used={0},http={0};String[] type={""};
        var sink=new KanataP7NativeProviderExchange.Sink(){
            public void headers(int status,String contentType){need(http[0]==0);http[0]=status;type[0]=contentType;}
            public void chunk(byte[] bytes){try{need(used[0]+bytes.length<=buffer.length);System.arraycopy(bytes,0,buffer,used[0],bytes.length);used[0]+=bytes.length;}finally{Arrays.fill(bytes,(byte)0);}}
        };
        String error="";
        try{
            try{KanataP7NativeProviderExchange.execute(permit,binding,pin,check,auth::withKey,new KanataP7NativeOkHttpTransport(),new KanataP7NativeProviderExchange.Cancellation(),sink,remaining);}
            catch(Exception failure){String code=failure.getMessage();error=code!=null&&code.matches("[A-Z0-9_]{1,96}")?code:"P7_PROVIDER_NATIVE_TRANSPORT_REFUSED";}
            byte[] body=Arrays.copyOf(buffer,used[0]);
            try{
                var receipt=KanataP7NativeProviderTerminal.observe(a.id(),false,http[0],type[0],body);
                need(current());if(error.isEmpty())error=receipt.error();
                boolean success=error.isEmpty()&&receipt.succeeded();
                var terminal=new JSONObject(pending.toString()).put("status",success?"succeeded":"failed")
                    .put("finishedAt",Math.max(a.started(),System.currentTimeMillis())).put("finishReason",receipt.reason())
                    .put("estimatedOutputTokens",receipt.outputBytes()).put("errorCode",success?"":error);
                if(receipt.usage()!=null){
                    var u=receipt.usage();terminal.put("usage",new JSONObject().put("promptTokens",u.prompt()).put("completionTokens",u.completion())
                            .put("cacheHitTokens",u.cacheHit()==null?JSONObject.NULL:u.cacheHit()));
                }
                return new Result(terminal,success?receipt.content():"",success);
            }finally{Arrays.fill(body,(byte)0);}
        }finally{Arrays.fill(buffer,(byte)0);}
    }
    @Override public void close(){closed=true;gate.retire();}
}
