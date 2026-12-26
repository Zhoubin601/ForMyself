package com.yubin.formyself;

import android.content.Context;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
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
    private final KanataP7NativeProviderCredentialSource credentials;
    private final KanataP7NativeProviderRequestPlan.Binding binding;
    private final KanataP7NativeProviderRequestPlan.Gate gate;
    private final String ticket;
    private final BooleanSupplier live;
    private String completedAttempt;
    private boolean closed;

    private static void need(boolean ok){if(!ok)throw new IllegalStateException("P7_SIGNED_PROVIDER_UI_REFUSED");}

    KanataP7SignedProviderUiFixture(Context context,Context companion,
            KanataDurableTxControl.NativeReplySession session,String ticket,String lease,long revision,
            String scope,BooleanSupplier live)throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,companion);
        need(session!=null&&ticket!=null&&lease!=null&&live!=null&&live.getAsBoolean());
        this.ticket=ticket;this.live=live;
        credentials=KanataP7NativeProviderCredentialSource.forOrdinaryRehearsal(context,companion,()->{
            need(!closed&&live.getAsBoolean());
            var root=KanataDurableTxControl.defaultControlRoot(context);
            var before=KanataDurableTxControl.probe(context,root,null,null);
            need("P7_ORDINARY_ACTIVE_REHEARSAL_VETO".equals(before.reasonCode)&&before.installation!=null&&before.headRecord!=null);
            String dataset=(String)session.backup((db,guard)->{
                guard.check();need(db.isReadOnly());
                try(var row=db.rawQuery("SELECT user_id FROM dataset_metadata WHERE singleton=1",new Object[0])){
                    need(row.moveToFirst());String value=row.getString(0);need(value!=null&&!row.moveToNext());guard.check();return value;
                }
            });
            var after=KanataDurableTxControl.probe(context,root,null,null);
            need(!closed&&live.getAsBoolean()&&"P7_ORDINARY_ACTIVE_REHEARSAL_VETO".equals(after.reasonCode)
                    && after.installation!=null&&after.headRecord!=null
                    && before.installation.installationId.equals(after.installation.installationId)
                    && before.headRecord.recordDigest.equals(after.headRecord.recordDigest)
                    && before.headRecord.activeGenerationId.equals(after.headRecord.activeGenerationId));
            return new KanataP7NativeProviderCredentialSource.Scope(before.installation.installationId,
                    before.headRecord.activeGenerationId,dataset,lease,scope,revision);
        });
        binding=credentials.readRuntime();
        need(ENDPOINT.equals(binding.endpoint())&&MODEL.equals(binding.model()));
        gate=new KanataP7NativeProviderRequestPlan.Gate(binding);
    }

    Map<String,Object> runtime(String expectedTicket)throws Exception {
        need(!closed&&live.getAsBoolean()&&ticket.equals(expectedTicket)&&binding.equals(credentials.readRuntime()));
        return Map.of("sessionId",binding.sessionId(),"scopeId",binding.scopeId(),"authEpoch",binding.authEpoch(),
                "configurationRevision",binding.configurationRevision(),"credentialRef",binding.credentialRef(),
                "credentialStatus","saved","endpoint",binding.endpoint(),"model",binding.model());
    }

    private boolean exactBinding(String supplied)throws Exception {
        var json=new JSONObject(supplied);
        return json.length()==5&&binding.sessionId().equals(json.get("sessionId"))&&binding.scopeId().equals(json.get("scopeId"))
                && exactLong(json.get("authEpoch"),binding.authEpoch())
                &&exactLong(json.get("configurationRevision"),binding.configurationRevision())
                &&binding.credentialRef().equals(json.get("credentialRef"));
    }
    private static boolean exactLong(Object input,long expected){
        return (input instanceof Integer||input instanceof Long)&&((Number)input).longValue()==expected;
    }

    Map<String,Object> dispatch(Context host,Context companion,KanataDurableTxControl.NativeReplySession session,
            String expectedTicket,String suppliedBinding,String attemptId,KanataP7NativeReplyContextRehearsal.UiPrepared privatePrepared,
            KanataP7NativeReplyContextRehearsal.GroupRolePrepared groupPrepared,KanataP7NativeProviderAttempt.Attempt pending,
            KanataP7NativeProviderAttempt.Attempt previous)throws Exception {
        need(!closed&&live.getAsBoolean()&&ticket.equals(expectedTicket)&&exactBinding(suppliedBinding)
                &&pending!=null&&attemptId.equals(pending.id())&&completedAttempt==null
                &&(privatePrepared==null)!=(groupPrepared==null));
        // This fixture only returns a bounded deterministic response through
        // the actual native worker/credential/permit path. No network fallback.
        final String type="stream".equals(pending.transport())?"text/event-stream":"application/json";
        byte[] response=fixtureBody(type);
        var collected=new ByteArrayOutputStream();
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
        var sink=new KanataP7NativeProviderExchange.Sink(){
            public void headers(int status,String contentType){need(status==200&&type.equals(contentType));}
            public void chunk(byte[] bytes){need(collected.size()+bytes.length<=4096);collected.write(bytes,0,bytes.length);}
        };
        try {
            var cancel=new KanataP7NativeProviderExchange.Cancellation();
            if(privatePrepared!=null)KanataP7NativeProviderWorkerExchange.privateReply(host,companion,session,privatePrepared,pending,previous,gate,binding,credentials,live,transport,cancel,sink,10_000);
            else KanataP7NativeProviderWorkerExchange.groupReply(host,companion,session,groupPrepared,pending,previous,gate,binding,credentials,live,transport,cancel,sink,10_000);
            need(live.getAsBoolean()&&credentials.current(binding)&&java.util.Arrays.equals(response,collected.toByteArray()));
            completedAttempt=attemptId;
            return Map.of("attemptId",attemptId,"contentType",type,"body",collected.toString(StandardCharsets.UTF_8.name()));
        } finally {java.util.Arrays.fill(response,(byte)0);}
    }

    private static byte[] fixtureBody(String type)throws Exception {
        var usage=new JSONObject().put("prompt_tokens",12).put("completion_tokens",4);
        if("text/event-stream".equals(type)){
            var frame=new JSONObject().put("choices",new JSONArray().put(new JSONObject().put("delta",new JSONObject().put("content",REPLY)).put("finish_reason","stop"))).put("usage",usage);
            return ("data: "+frame+"\n\ndata: [DONE]\n\n").getBytes(StandardCharsets.UTF_8);
        }
        return new JSONObject().put("choices",new JSONArray().put(new JSONObject().put("message",new JSONObject().put("content",REPLY)).put("finish_reason","stop"))).put("usage",usage).toString().getBytes(StandardCharsets.UTF_8);
    }

    boolean permitsTerminal(KanataP7NativeProviderAttempt.Attempt attempt){
        if(closed||!live.getAsBoolean()||attempt==null)return false;
        if("failed".equals(attempt.status()))return completedAttempt==null&&attempt.usage()==null&&attempt.output()==0;
        return attempt.id().equals(completedAttempt)&&"succeeded".equals(attempt.status())
                &&"stop".equals(attempt.reason())&&attempt.usage()!=null&&attempt.usage().prompt()==12
                &&attempt.usage().completion()==4&&attempt.usage().cacheHit()==null
                &&attempt.output()==REPLY.getBytes(StandardCharsets.UTF_8).length;
    }
    boolean permitsCommit(String reply){return !closed&&live.getAsBoolean()&&completedAttempt!=null&&REPLY.equals(reply)&&credentials.current(binding);}
    @Override public void close(){closed=true;gate.retire();}
}
