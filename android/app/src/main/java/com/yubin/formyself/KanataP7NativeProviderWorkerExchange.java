package com.yubin.formyself;

import android.content.Context;
import java.util.function.BooleanSupplier;

/**
 * Actual signed ordinary worker composition: retained native reply proof, verified
 * durable pending row, existing paired credential and native physical exchange.
 * The eventual production owner must supply the live scope and retain the Gate.
 * No bridge registration, provider selection, response commit or real network flag.
 */
final class KanataP7NativeProviderWorkerExchange {
    @FunctionalInterface private interface Proof { boolean verify()throws Exception; }

    private KanataP7NativeProviderWorkerExchange(){}
    private static void need(boolean ok){if(!ok)throw new IllegalStateException("P7_PROVIDER_NATIVE_WORKER_REFUSED");}

    static void privateReply(Context host,Context companion,KanataDurableTxControl.NativeReplySession session,
            KanataP7NativeReplyContextRehearsal.UiPrepared prepared,KanataP7NativeProviderAttempt.Attempt pending,
            KanataP7NativeProviderAttempt.Attempt previous,KanataP7NativeProviderRequestPlan.Gate gate,
            KanataP7NativeProviderRequestPlan.Binding binding,KanataP7NativeProviderCredentialSource credentials,
            BooleanSupplier live,KanataP7NativeProviderExchange.Transport transport,KanataP7NativeProviderExchange.Cancellation cancel,
            KanataP7NativeProviderExchange.Sink sink,long timeoutMs)throws Exception{
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(host,companion);
        need(session!=null&&pending!=null&&credentials!=null&&live!=null&&live.getAsBoolean()&&credentials.current(binding));
        Proof proof=()->KanataP7NativeReplyContextRehearsal.verifyUiDispatch(host,companion,session,prepared,pending);
        need(proof.verify());
        var permit=KanataP7NativeProviderRequestSource.privateReply(gate,binding,prepared,pending,previous,pending.id(),
                ()->live.getAsBoolean()&&credentials.current(binding));
        run(permit,binding,pending,credentials,live,proof,transport,cancel,sink,timeoutMs);
    }

    static void groupReply(Context host,Context companion,KanataDurableTxControl.NativeReplySession session,
            KanataP7NativeReplyContextRehearsal.GroupRolePrepared prepared,KanataP7NativeProviderAttempt.Attempt pending,
            KanataP7NativeProviderAttempt.Attempt previous,KanataP7NativeProviderRequestPlan.Gate gate,
            KanataP7NativeProviderRequestPlan.Binding binding,KanataP7NativeProviderCredentialSource credentials,
            BooleanSupplier live,KanataP7NativeProviderExchange.Transport transport,KanataP7NativeProviderExchange.Cancellation cancel,
            KanataP7NativeProviderExchange.Sink sink,long timeoutMs)throws Exception{
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(host,companion);
        need(session!=null&&pending!=null&&credentials!=null&&live!=null&&live.getAsBoolean()&&credentials.current(binding));
        Proof proof=()->KanataP7NativeReplyContextRehearsal.verifyGroupDispatch(host,companion,session,prepared,pending);
        need(proof.verify());
        var permit=KanataP7NativeProviderRequestSource.groupReply(gate,binding,prepared,pending,previous,pending.id(),
                ()->live.getAsBoolean()&&credentials.current(binding));
        run(permit,binding,pending,credentials,live,proof,transport,cancel,sink,timeoutMs);
    }

    private static void run(KanataP7NativeProviderRequestPlan.Permit permit,KanataP7NativeProviderRequestPlan.Binding binding,
            KanataP7NativeProviderAttempt.Attempt pending,KanataP7NativeProviderCredentialSource credentials,
            BooleanSupplier live,Proof proof,KanataP7NativeProviderExchange.Transport transport,
            KanataP7NativeProviderExchange.Cancellation cancel,KanataP7NativeProviderExchange.Sink sink,long timeoutMs)throws Exception{
        var pin=new KanataP7NativeProviderRequestPlan.Pending(pending.id(),pending.model(),pending.official(),pending.transport(),pending.input());
        var guard=new KanataP7NativeProviderExchange.Current(){
            public KanataP7NativeProviderRequestPlan.Binding binding(){return credentials.current(binding)?binding:null;}
            public KanataP7NativeProviderRequestPlan.Pending pending(){return pin;}
            public boolean live(){return live.getAsBoolean();}
        };
        // Verify native prompt/permission once more immediately before the only
        // physical dispatch. Chunk guards monitor the live binding; terminal
        // native commit must still independently recheck the actual prompt.
        var checked=(KanataP7NativeProviderExchange.Transport)(request,key,payload,timeout,cancellation)->{
            need(live.getAsBoolean()&&credentials.current(binding)&&proof.verify());
            return transport.open(request,key,payload,timeout,cancellation);
        };
        KanataP7NativeProviderExchange.execute(permit,binding,pin,guard,credentials::withKey,checked,cancel,sink,timeoutMs);
    }
}
