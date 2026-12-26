package com.yubin.formyself;

import android.content.Context;
import android.os.Process;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import static org.junit.Assert.*;

/** Disposable signed ordinary emulator, real existing-slot GCM/AndroidKeyStore
 * format and authenticated read-only SQLite worker. No external provider or real key. */
@RunWith(AndroidJUnit4.class)
public final class KanataP7OrdinaryProviderCredentialTest {
    private static final String CONFIG="my_ai_provider_settings_v1";
    private static final String GROUP="NativeBiometricSharedPreferences";
    private static final String ALIAS="com.yubin.formyself.ai-api-key.v1";
    private static final byte[] FIXTURE="synthetic-provider-credential".getBytes(StandardCharsets.US_ASCII);

    private static String encrypted(SecretKey key,byte[] value)throws Exception{
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key);
        byte[] iv=cipher.getIV(),body=cipher.doFinal(value),frame=Arrays.copyOf(iv,iv.length+body.length);
        assertEquals(12,iv.length);System.arraycopy(body,0,frame,iv.length,body.length);
        return Base64.encodeToString(frame,Base64.DEFAULT);
    }

    private record RoundTrip(String conversation,String source,String reply,String attempt) {}
    private static final String REPLY="原生单次传输专项合成回复";

    private static RoundTrip exchangeRoundTrip(Context host,Context companion,KanataDurableTxControl.OrdinaryActiveConversationSession session,
            KanataDurableTxControl.AuthoritativeState state,String world,String sessionId,AtomicBoolean live)throws Exception{
        String conversation=(String)session.backup((db,guard)->{
            guard.check();
            try(var row=db.rawQuery("SELECT id FROM conversations WHERE world_id=? AND type='private' AND reply_timing_enabled=0 ORDER BY id LIMIT 1",new Object[]{world})){
                assertTrue(row.moveToFirst());String id=row.getString(0);assertFalse(row.moveToNext());guard.check();return id;
            }
        });
        var sent=new JSONObject((java.util.Map<?,?>)session.execute(KanataP7NativeChatCommand.parse(java.util.Map.of(
                "type","sendMessage","worldId",world,"conversationId",conversation,"text","原生传输专项合成输入"))));
        assertEquals("OK",sent.getString("state"));String sourceId=sent.getJSONObject("data").getString("messageId");
        var prepared=KanataP7NativeReplyContextRehearsal.prepareUi(host,companion,session,world,conversation,sourceId);
        var messages=prepared.proof().promptMessages();StringBuilder prompt=new StringBuilder();
        for(int i=0;i<messages.size();i++){if(i>0)prompt.append('\n');prompt.append(messages.get(i).get("content"));}
        long started=System.currentTimeMillis();
        var pending=new KanataP7NativeProviderAttempt.Attempt("attempt-"+java.util.UUID.randomUUID(),"p7-offline-rehearsal",false,
                started,null,"stream","pending","","",null,prompt.toString().getBytes(StandardCharsets.UTF_8).length,0L);
        KanataP7NativeReplyContextRehearsal.recordUiUsage(host,companion,session,prepared,null,pending);
        String scope=KanataP7NativeProviderRequestSource.privateScope(prepared);
        var credentials=KanataP7NativeProviderCredentialSource.forOrdinaryRehearsal(host,companion,()->{
            if(!live.get())throw new IllegalStateException("P7_TEST_REVOKED");
            return (KanataP7NativeProviderCredentialSource.Scope)session.backup((db,guard)->{
                guard.check();String dataset;
                try(var row=db.rawQuery("SELECT user_id FROM dataset_metadata WHERE singleton=1",new Object[0])){
                    assertTrue(row.moveToFirst());dataset=row.getString(0);assertFalse(row.moveToNext());
                }
                guard.check();return new KanataP7NativeProviderCredentialSource.Scope(state.installation.installationId,state.headRecord.activeGenerationId,
                        dataset,sessionId,scope,1);
            });
        });
        var binding=credentials.readRuntime();var gate=new KanataP7NativeProviderRequestPlan.Gate(binding);
        var calls=new java.util.concurrent.atomic.AtomicInteger();var responseBytes=new java.io.ByteArrayOutputStream();
        // Actual native prepared prompt + secure-slot borrower + transport gate.
        // The injected physical port is a deterministic local fixture, not a model.
        KanataP7NativeProviderWorkerExchange.privateReply(host,companion,session,prepared,pending,null,gate,binding,credentials,live::get,
            (request,key,body,timeout,cancel)->{
                assertEquals(1,calls.incrementAndGet());assertEquals(pending.id(),request.attemptId());assertTrue(Arrays.equals(FIXTURE,key));
                var payload=new JSONObject(new String(body,StandardCharsets.UTF_8));assertEquals(messages.size(),payload.getJSONArray("messages").length());
                for(int i=0;i<messages.size();i++)assertEquals(messages.get(i).get("content"),payload.getJSONArray("messages").getJSONObject(i).getString("content"));
                cancel.attach(()->{});
                byte[] response=new JSONObject().put("choices",new org.json.JSONArray().put(new JSONObject()
                    .put("message",new JSONObject().put("content",REPLY)).put("finish_reason","stop")))
                    .put("usage",new JSONObject().put("prompt_tokens",5).put("completion_tokens",3)).toString().getBytes(StandardCharsets.UTF_8);
                return new KanataP7NativeProviderExchange.Response(){
                    public int status(){return 200;}public String contentType(){return "application/json";}
                    public java.io.InputStream body(){return new java.io.ByteArrayInputStream(response);}public void close(){}
                };
            },new KanataP7NativeProviderExchange.Cancellation(),new KanataP7NativeProviderExchange.Sink(){
                public void headers(int status,String type){assertEquals(200,status);assertEquals("application/json",type);}
                public void chunk(byte[] bytes){responseBytes.write(bytes,0,bytes.length);}
            },10000);
        assertEquals(1,calls.get());var result=new JSONObject(responseBytes.toString(StandardCharsets.UTF_8.name()));
        var choice=result.getJSONArray("choices").getJSONObject(0);assertEquals("stop",choice.getString("finish_reason"));
        String reply=choice.getJSONObject("message").getString("content");assertEquals(REPLY,reply);
        var usage=result.getJSONObject("usage");
        var terminal=new KanataP7NativeProviderAttempt.Attempt(pending.id(),pending.model(),false,started,Math.max(started,System.currentTimeMillis()),
                "stream","succeeded","","stop",new KanataP7NativeProviderAttempt.Usage(usage.getLong("prompt_tokens"),usage.getLong("completion_tokens"),null),
                pending.input(),reply.getBytes(StandardCharsets.UTF_8).length);
        // Independent native finalization and actual reply commit; UI does not supply storage rows.
        assertTrue(live.get()&&credentials.current(binding));
        session.executeScopedWriteRehearsal(companion,new KanataP7NativeTerminalReplyUsage.Write(prepared.plan(),pending,terminal,live::get));
        var committed=KanataP7NativeReplyContextRehearsal.commitUi(host,companion,session,prepared,reply);
        assertNotNull(committed.replyId());
        return new RoundTrip(conversation,sourceId,committed.replyId(),pending.id());
    }

    @Test public void signedExistingProviderCredentialScope()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        Context context=instr.getTargetContext(),companion=instr.getContext();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,companion);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        String world=args.getString("p7PresetSeedWorld");
        var root=KanataDurableTxControl.defaultControlRoot(context);var state=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",state.reasonCode);
        var dbFile=KanataDurableTxControl.generationDbFile(root,state.headRecord.activeGenerationId);
        String digest=KanataDurableTxControl.sha256FileHex(dbFile);assertEquals(args.getString("p7ProviderCredentialBeforeDb"),digest);
        var config=context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,Context.MODE_PRIVATE);
        var secure=context.getSharedPreferences(GROUP,Context.MODE_PRIVATE);
        var keys=KeyStore.getInstance("AndroidKeyStore");keys.load(null);
        // Never replace a pre-existing credential, even on the disposable emulator.
        assertFalse(keys.containsAlias(ALIAS));assertFalse(secure.contains(ALIAS+"-username"));assertFalse(secure.contains(ALIAS+"-password"));
        String originalConfig=config.getString(CONFIG,null);boolean configExisted=config.contains(CONFIG),created=false;
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] password="Synthetic-P7-ordinary-stage-4681".toCharArray();
        RoundTrip roundTrip;
        try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,companion,password,se,we,()->true)){
            assertNotNull(session);
            var generator=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
            SecretKey key=generator.generateKey();created=true;
            byte[] name="formyself".getBytes(StandardCharsets.US_ASCII);
            assertTrue(secure.edit().putString(ALIAS+"-username",encrypted(key,name)).putString(ALIAS+"-password",encrypted(key,FIXTURE)).commit());
            String url="https://p7-provider.invalid/v1/",model="p7-offline-rehearsal";
            long first=(originalConfig==null?0:KanataP7ProviderSettingsBinding.revision(new JSONObject(originalConfig)))+1;
            String firstRef=KanataP7ProviderSettingsBinding.credentialReference(context);
            String firstConfig=new JSONObject().put("url",url).put("model",model).put("revision",first).put("credentialRef",firstRef).toString();
            assertTrue(config.edit().putString(CONFIG,KanataP7ProviderSettingsBinding.checkWrite(context,CONFIG,firstConfig)).commit());
            var live=new AtomicBoolean(true);
            String sessionId=java.util.UUID.randomUUID().toString();
            var source=KanataP7NativeProviderCredentialSource.forOrdinaryRehearsal(context,companion,()->{
                if(!live.get())throw new IllegalStateException("P7_TEST_REVOKED");
                return (KanataP7NativeProviderCredentialSource.Scope)session.backup((db,guard)->{
                    assertTrue(db.isReadOnly());guard.check();
                    String dataset;
                    try(var row=db.rawQuery("SELECT user_id FROM dataset_metadata WHERE singleton=1",new Object[0])){
                        assertTrue(row.moveToFirst());dataset=row.getString(0);assertFalse(row.moveToNext());
                    }
                    try(var row=db.rawQuery("SELECT id FROM worlds WHERE id=?",new Object[]{world})){
                        assertTrue(row.moveToFirst());assertEquals(world,row.getString(0));assertFalse(row.moveToNext());
                    }
                    guard.check();
                    return new KanataP7NativeProviderCredentialSource.Scope(state.installation.installationId,state.headRecord.activeGenerationId,
                            dataset,sessionId,KanataP7NativeProviderRequestPlan.scopeId("provider-fixture",world),1);
                });
            });
            var original=source.readRuntime();
            assertEquals("https://p7-provider.invalid/v1/chat/completions",original.endpoint());assertEquals(model,original.model());
            assertEquals(Integer.valueOf(FIXTURE.length),source.withKey(original,borrowed->{assertTrue(Arrays.equals(FIXTURE,borrowed));return borrowed.length;}));
            String other=new JSONObject().put("url","https://other.invalid").put("model",model).put("revision",first+1).put("credentialRef",firstRef).toString();
            assertTrue(config.edit().putString(CONFIG,KanataP7ProviderSettingsBinding.checkWrite(context,CONFIG,other)).commit());
            String returned=new JSONObject().put("url",url).put("model",model).put("revision",first+2).put("credentialRef",firstRef).toString();
            assertTrue(config.edit().putString(CONFIG,KanataP7ProviderSettingsBinding.checkWrite(context,CONFIG,returned)).commit());
            assertThrows(IllegalStateException.class,()->source.withKey(original,keyBytes->{fail("stale config used");return null;}));
            var changed=source.readRuntime();assertEquals(first+2,changed.configurationRevision());
            assertTrue(secure.edit().putString(ALIAS+"-username",encrypted(key,name)).putString(ALIAS+"-password",encrypted(key,FIXTURE)).commit());
            assertThrows(IllegalStateException.class,()->source.withKey(changed,keyBytes->{fail("stale slot used");return null;}));
            assertThrows(IllegalStateException.class,source::readRuntime); // unpaired new slot must not send to old config
            String forged=new JSONObject().put("url",url).put("model",model).put("revision",first+3).put("credentialRef",firstRef).toString();
            assertThrows(IllegalStateException.class,()->KanataP7ProviderSettingsBinding.checkWrite(context,CONFIG,forged));
            assertEquals(returned,config.getString(CONFIG,null));
            String newRef=KanataP7ProviderSettingsBinding.credentialReference(context);
            String paired=new JSONObject().put("url",url).put("model",model).put("revision",first+3).put("credentialRef",newRef).toString();
            assertTrue(config.edit().putString(CONFIG,KanataP7ProviderSettingsBinding.checkWrite(context,CONFIG,paired)).commit());
            var rotated=source.readRuntime();assertNotEquals(changed.credentialRef(),rotated.credentialRef());
            assertThrows(IllegalStateException.class,()->KanataP7ProviderSettingsBinding.checkWrite(context,CONFIG,firstConfig));
            live.set(false);assertThrows(IllegalStateException.class,source::readRuntime);
            assertThrows(IllegalStateException.class,()->source.withKey(rotated,keyBytes->{fail("revoked scope used");return null;}));
            assertEquals(digest,KanataDurableTxControl.sha256FileHex(dbFile)); // credential-only stage was read-only.
            live.set(true);
            roundTrip=exchangeRoundTrip(context,companion,session,state,world,sessionId,live);
            live.set(false);
        }finally{
            Arrays.fill(password,'\0');
            if(created){
                assertTrue(secure.edit().remove(ALIAS+"-username").remove(ALIAS+"-password").commit());
                keys.deleteEntry(ALIAS);
                var editor=config.edit();if(configExisted)editor.putString(CONFIG,originalConfig);else editor.remove(CONFIG);
                assertTrue(editor.commit());
            }
        }
        String after=KanataDurableTxControl.sha256FileHex(dbFile);assertNotEquals(digest,after);
        assertEquals(state.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        var marker=new android.os.Bundle();marker.putString("ordinaryProviderCredentialPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryProviderCredentialDb",after);marker.putString("ordinaryProviderCredentialVerified","true");
        marker.putString("ordinaryProviderConversation",roundTrip.conversation());marker.putString("ordinaryProviderSource",roundTrip.source());
        marker.putString("ordinaryProviderReply",roundTrip.reply());marker.putString("ordinaryProviderAttempt",roundTrip.attempt());instr.sendStatus(0,marker);
    }

    @Test public void signedNativeProviderExchangeCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context=instr.getTargetContext();var companion=instr.getContext();KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,companion);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        String world=args.getString("p7PresetSeedWorld"),conversation=args.getString("p7ProviderConversation"),source=args.getString("p7ProviderSource"),
                reply=args.getString("p7ProviderReply"),attempt=args.getString("p7ProviderAttempt");
        var root=KanataDurableTxControl.defaultControlRoot(context);var state=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",state.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,state.headRecord.activeGenerationId);
        String digest=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7ProviderCredentialBeforeDb"),digest);
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] password="Synthetic-P7-ordinary-stage-4681".toCharArray();
        try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,companion,password,se,we,()->true)){
            assertNotNull(session);
            assertEquals(Boolean.TRUE,session.backup((db,guard)->{
                assertTrue(db.isReadOnly());guard.check();String turn;
                try(var row=db.rawQuery("SELECT turn_id,content FROM messages WHERE world_id=? AND conversation_id=? AND id=?",new Object[]{world,conversation,source})){
                    assertTrue(row.moveToFirst());turn=row.getString(0);assertEquals("原生传输专项合成输入",row.getString(1));assertFalse(row.moveToNext());
                }
                try(var row=db.rawQuery("SELECT id,content,role FROM messages WHERE world_id=? AND conversation_id=? AND reply_to_message_id=?",new Object[]{world,conversation,source})){
                    assertTrue(row.moveToFirst());assertEquals(reply,row.getString(0));assertEquals(REPLY,row.getString(1));assertEquals("assistant",row.getString(2));assertFalse(row.moveToNext());
                }
                try(var row=db.rawQuery("SELECT id,status,model,prompt_tokens,completion_tokens FROM usage_events WHERE world_id=? AND conversation_id=? AND turn_id=?",new Object[]{world,conversation,turn})){
                    assertTrue(row.moveToFirst());assertEquals(attempt,row.getString(0));assertEquals("succeeded",row.getString(1));assertEquals("p7-offline-rehearsal",row.getString(2));
                    assertEquals(5L,row.getLong(3));assertEquals(3L,row.getLong(4));assertFalse(row.moveToNext());
                }
                guard.check();return Boolean.TRUE;
            }));
        }finally{Arrays.fill(password,'\0');}
        assertEquals(digest,KanataDurableTxControl.sha256FileHex(file));
        assertEquals(state.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        var marker=new android.os.Bundle();marker.putString("ordinaryProviderCredentialPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryProviderCredentialDb",digest);marker.putString("ordinaryNativeProviderColdVerified","true");instr.sendStatus(0,marker);
    }
}
