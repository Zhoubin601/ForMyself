package com.yubin.formyself;

import android.content.Context;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;
import org.json.JSONArray;

/** Signed, disposable native UI provider exchange. No external network and no
 * renderer-supplied payload, URL, key, lease identity, or provider selection. */
final class KanataP7SignedProviderUiFixture implements AutoCloseable {
    private static final String ENDPOINT="https://p7-provider.invalid/v1/chat/completions";
    private static final String MODEL="p7-offline-rehearsal";
    static final String REPLY="原生传输离线回复";
    private final KanataP7NativeConfiguredReplyOwner owner;
    private final String ticket;
    private final BooleanSupplier live;
    private boolean closed;

    private static void need(boolean ok){if(!ok)throw new IllegalStateException("P7_SIGNED_PROVIDER_UI_REFUSED");}

    KanataP7SignedProviderUiFixture(Context context,Context companion,
            KanataDurableTxControl.NativeReplySession session,String ticket,String lease,long revision,
            String scope,BooleanSupplier live)throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,companion);
        need(session!=null&&ticket!=null&&lease!=null&&live!=null&&live.getAsBoolean());
        this.ticket=ticket;this.live=live;
        var configured=new KanataP7NativeConfiguredReplyOwner(context,companion,session,ticket,lease,revision,scope,live);
        try{
            var runtime=configured.runtime(ticket);
            need(ENDPOINT.equals(runtime.get("endpoint"))&&MODEL.equals(runtime.get("model")));
            owner=configured;
        }catch(Exception failure){configured.close();throw failure;}
    }

    Map<String,Object> runtime(String expectedTicket)throws Exception {
        need(!closed&&live.getAsBoolean()&&ticket.equals(expectedTicket));return owner.runtime(expectedTicket);
    }

    Map<String,Object> dispatch(Context host,Context companion,KanataDurableTxControl.NativeReplySession session,
            String expectedTicket,String suppliedBinding,String attemptId,KanataP7NativeReplyContextRehearsal.UiPrepared privatePrepared,
            KanataP7NativeReplyContextRehearsal.GroupRolePrepared groupPrepared,KanataP7NativeProviderAttempt.Attempt pending,
            KanataP7NativeProviderAttempt.Attempt previous)throws Exception {
        need(!closed&&live.getAsBoolean()&&ticket.equals(expectedTicket)&&pending!=null&&attemptId.equals(pending.id()));
        final String type="stream".equals(pending.transport())?"text/event-stream":"application/json";
        byte[] response=fixtureBody(type);
        var transport=(KanataP7NativeProviderExchange.Transport)(request,key,payload,timeout,cancel)->{
            need(ENDPOINT.equals(request.binding().endpoint())&&MODEL.equals(request.binding().model())
                    &&attemptId.equals(request.attemptId())&&java.security.MessageDigest.isEqual(key,"synthetic-provider-ui-only".getBytes(StandardCharsets.US_ASCII))&&payload.length>0);
            var json=new JSONObject(new String(payload,StandardCharsets.UTF_8));
            need(MODEL.equals(json.getString("model"))&&json.getJSONArray("messages").length()>0);
            cancel.attach(()->{});
            return new KanataP7NativeProviderExchange.Response(){
                public int status(){return 200;} public String contentType(){return type;}
                public java.io.InputStream body(){return new ByteArrayInputStream(response);} public void close(){}
            };
        };
        try{
            var actual=owner.dispatch(host,companion,session,expectedTicket,suppliedBinding,attemptId,
                    privatePrepared,groupPrepared,pending,previous,transport,10_000);
            need(actual.status()==200&&type.equals(actual.contentType())&&actual.receipt().succeeded()&&REPLY.equals(actual.receipt().content())
                    &&digest(response).equals(actual.bodySha256()));
            return Map.of("attemptId",attemptId,"contentType",type,"body",new String(response,StandardCharsets.UTF_8));
        }finally{java.util.Arrays.fill(response,(byte)0);}
    }
    private static String digest(byte[] body)throws Exception{
        byte[] bytes=java.security.MessageDigest.getInstance("SHA-256").digest(body);
        var out=new StringBuilder(bytes.length*2);String alphabet="0123456789abcdef";
        for(byte b:bytes){out.append(alphabet.charAt((b&255)>>>4));out.append(alphabet.charAt(b&15));}
        return out.toString();
    }

    private static byte[] fixtureBody(String type)throws Exception {
        var usage=new JSONObject().put("prompt_tokens",12).put("completion_tokens",4);
        if("text/event-stream".equals(type)){
            var frame=new JSONObject().put("choices",new JSONArray().put(new JSONObject().put("delta",new JSONObject().put("content",REPLY)).put("finish_reason","stop"))).put("usage",usage);
            return ("data: "+frame+"\n\ndata: [DONE]\n\n").getBytes(StandardCharsets.UTF_8);
        }
        return new JSONObject().put("choices",new JSONArray().put(new JSONObject().put("message",new JSONObject().put("content",REPLY)).put("finish_reason","stop"))).put("usage",usage).toString().getBytes(StandardCharsets.UTF_8);
    }

    boolean permitsTerminal(KanataP7NativeProviderAttempt.Attempt attempt){return !closed&&owner.permitsTerminal(attempt);}
    boolean permitsCommit(String reply){return !closed&&owner.permitsCommit(reply);}
    @Override public void close(){closed=true;owner.close();}
}
