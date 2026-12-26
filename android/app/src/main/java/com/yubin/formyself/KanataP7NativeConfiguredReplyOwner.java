package com.yubin.formyself;

import android.content.Context;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;

/**
 * Reusable configured-provider composition behind existing signed authority.
 * Native selects the persisted credential, builds the fixed request from the
 * retained native proof, verifies pending usage and independently checks the
 * physical response. Transport is injected by the authorized native owner;
 * this class does not register a bridge or select/enable a network transport.
 */
final class KanataP7NativeConfiguredReplyOwner implements AutoCloseable {
    private final KanataP7NativeProviderCredentialSource credentials;
    private final KanataP7NativeProviderRequestPlan.Binding binding;
    private final KanataP7NativeProviderRequestPlan.Gate gate;
    private final String ticket;
    private final BooleanSupplier live;
    private KanataP7NativeProviderTerminal.Receipt terminal;
    private boolean closed;
    record Result(int status,String contentType,String bodySha256,KanataP7NativeProviderTerminal.Receipt receipt,String body,String physicalError){
        @Override public String toString(){return "P7NativeConfiguredResult[redacted]";}
    }
    private static void need(boolean ok){if(!ok)throw new IllegalStateException("P7_CONFIGURED_PROVIDER_OWNER_REFUSED");}
    private static boolean active(KanataDurableTxControl.AuthoritativeState s){
        return s!=null&&s.blocked&&s.installation!=null&&s.headRecord!=null&&Set.of(
            "P7_ORDINARY_ACTIVE_REHEARSAL_VETO","P7_ORDINARY_LEGACY_MIGRATION_VETO",
            "P7_MIGRATED_RESTORE_FINALIZED_VETO","P7_MIGRATED_ROTATION_FINALIZED_VETO",
            "P7_ORDINARY_FIRSTGEN_RESTORE_FINALIZED_VETO","P7_ORDINARY_FIRSTGEN_ROTATION_FINALIZED_VETO",
            "P7_ORDINARY_REPEAT_RESTORE_FINALIZED_VETO").contains(s.reasonCode);
    }
    KanataP7NativeConfiguredReplyOwner(Context context,Context companion,
            KanataDurableTxControl.NativeReplySession session,String ticket,String lease,long revision,
            String scope,BooleanSupplier live)throws Exception{
        KanataP7NativeReplyContextRehearsal.requireBusiness(context,companion,session);
        need(session!=null&&ticket!=null&&lease!=null&&live!=null&&live.getAsBoolean());
        this.ticket=ticket;this.live=live;
        boolean product=session instanceof KanataDurableTxControl.ProductActiveConversationSession;
        KanataP7NativeProviderCredentialSource.Guard credentialGuard=()->{
            need(!closed&&live.getAsBoolean());
            if(session instanceof KanataDurableTxControl.ProductActiveConversationSession elected)
                return elected.providerScope(lease,scope,revision);
            var root=KanataDurableTxControl.defaultControlRoot(context);
            var before=KanataDurableTxControl.probe(context,root,null,null);
            need(product?KanataDurableTxControl.isAppOwnedProductReady(context,before):active(before));
            String dataset=(String)session.backup((db,guard)->{
                guard.check();need(db.isReadOnly());
                try(var row=db.rawQuery("SELECT user_id FROM dataset_metadata WHERE singleton=1",new Object[0])){
                    need(row.moveToFirst());String value=row.getString(0);need(value!=null&&!row.moveToNext());guard.check();return value;
                }
            });
            var after=KanataDurableTxControl.probe(context,root,null,null);
            need(!closed&&live.getAsBoolean()&&(product?KanataDurableTxControl.isAppOwnedProductReady(context,after):active(after))
                    &&before.installation.installationId.equals(after.installation.installationId)
                    &&before.headRecord.recordDigest.equals(after.headRecord.recordDigest)
                    &&before.headRecord.activeGenerationId.equals(after.headRecord.activeGenerationId));
            return new KanataP7NativeProviderCredentialSource.Scope(before.installation.installationId,
                    before.headRecord.activeGenerationId,dataset,lease,scope,revision);
        };
        credentials=product?KanataP7NativeProviderCredentialSource.forProductIntegration(context,companion,
                (KanataDurableTxControl.ProductActiveConversationSession)session,credentialGuard):
                KanataP7NativeProviderCredentialSource.forOrdinaryRehearsal(context,companion,credentialGuard);
        binding=credentials.readRuntime();gate=new KanataP7NativeProviderRequestPlan.Gate(binding);
    }
    Map<String,Object> runtime(String expectedTicket)throws Exception{
        need(!closed&&live.getAsBoolean()&&ticket.equals(expectedTicket)&&binding.equals(credentials.readRuntime()));
        return Map.of("sessionId",binding.sessionId(),"scopeId",binding.scopeId(),"authEpoch",binding.authEpoch(),
                "configurationRevision",binding.configurationRevision(),"credentialRef",binding.credentialRef(),
                "credentialStatus","saved","endpoint",binding.endpoint(),"model",binding.model());
    }
    private boolean exactBinding(String supplied)throws Exception{
        var json=new JSONObject(supplied);
        return json.length()==5&&binding.sessionId().equals(json.get("sessionId"))&&binding.scopeId().equals(json.get("scopeId"))
                &&exactLong(json.get("authEpoch"),binding.authEpoch())&&exactLong(json.get("configurationRevision"),binding.configurationRevision())
                &&binding.credentialRef().equals(json.get("credentialRef"));
    }
    private static boolean exactLong(Object value,long expected){return (value instanceof Integer||value instanceof Long)&&((Number)value).longValue()==expected;}
    Result dispatch(Context host,Context companion,KanataDurableTxControl.NativeReplySession session,
            String expectedTicket,String suppliedBinding,String attemptId,KanataP7NativeReplyContextRehearsal.UiPrepared privatePrepared,
            KanataP7NativeReplyContextRehearsal.GroupRolePrepared groupPrepared,KanataP7NativeProviderAttempt.Attempt pending,
            KanataP7NativeProviderAttempt.Attempt previous,KanataP7NativeProviderExchange.Transport transport,long timeoutMs)throws Exception{
        need(!closed&&live.getAsBoolean()&&ticket.equals(expectedTicket)&&exactBinding(suppliedBinding)
                &&pending!=null&&attemptId.equals(pending.id())&&(privatePrepared==null)!=(groupPrepared==null)&&transport!=null
                &&(terminal==null?previous==null:!terminal.succeeded()&&terminal.permits(previous)&&!attemptId.equals(terminal.attemptId())));
        byte[] collected=new byte[2*1024*1024];
        int[] size={0},status={0};String[] type={""};
        var sink=new KanataP7NativeProviderExchange.Sink(){
            public void headers(int value,String canonicalType){need(status[0]==0);status[0]=value;type[0]=canonicalType;}
            public void chunk(byte[] bytes){
                try{need(size[0]+bytes.length<=collected.length);System.arraycopy(bytes,0,collected,size[0],bytes.length);size[0]+=bytes.length;}
                finally{Arrays.fill(bytes,(byte)0);}
            }
        };
        String physicalError="";
        try{
            var cancel=new KanataP7NativeProviderExchange.Cancellation();
            try{
                if(privatePrepared!=null)KanataP7NativeProviderWorkerExchange.privateReply(host,companion,session,privatePrepared,pending,previous,gate,binding,credentials,live,transport,cancel,sink,timeoutMs);
                else KanataP7NativeProviderWorkerExchange.groupReply(host,companion,session,groupPrepared,pending,previous,gate,binding,credentials,live,transport,cancel,sink,timeoutMs);
            }catch(Exception failure){
                String code=failure.getMessage();
                physicalError=code!=null&&Set.of("ABORTED","TIMEOUT","NETWORK_ERROR","OUTPUT_TOO_LARGE",
                        "P7_PROVIDER_CREDENTIAL_REFUSED","P7_PROVIDER_NATIVE_REQUEST_REFUSED","P7_PROVIDER_NATIVE_TRANSPORT_REFUSED",
                        "P7_PROVIDER_NATIVE_WORKER_REFUSED").contains(code)?code:"P7_PROVIDER_NATIVE_TRANSPORT_REFUSED";
            }
            byte[] body=Arrays.copyOf(collected,size[0]);
            try{
                var observed=KanataP7NativeProviderTerminal.observe(attemptId,"stream".equals(pending.transport()),status[0],type[0],body);
                if(!physicalError.isEmpty())observed=new KanataP7NativeProviderTerminal.Receipt(attemptId,"",
                        observed.reason(),physicalError,observed.usage(),observed.outputBytes());
                need(live.getAsBoolean()&&credentials.current(binding));
                terminal=observed;
                return new Result(status[0],type[0],hex(java.security.MessageDigest.getInstance("SHA-256").digest(body)),terminal,
                        session instanceof KanataDurableTxControl.ProductActiveConversationSession?new String(body,java.nio.charset.StandardCharsets.UTF_8):"",physicalError);
            }finally{Arrays.fill(body,(byte)0);}
        }finally{Arrays.fill(collected,(byte)0);}
    }
    private static String hex(byte[] bytes){
        var out=new StringBuilder(bytes.length*2);String alphabet="0123456789abcdef";
        for(byte b:bytes){out.append(alphabet.charAt((b&255)>>>4));out.append(alphabet.charAt(b&15));}
        return out.toString();
    }
    boolean permitsTerminal(KanataP7NativeProviderAttempt.Attempt attempt){
        if(closed||!live.getAsBoolean()||attempt==null)return false;
        if(terminal==null)return "failed".equals(attempt.status())&&attempt.usage()==null&&attempt.output()==0;
        return terminal.permits(attempt);
    }
    boolean permitsCommit(String reply){return !closed&&live.getAsBoolean()&&terminal!=null&&terminal.permitsCommit(reply)&&credentials.current(binding);}
    @Override public void close(){closed=true;terminal=null;gate.retire();}
}
