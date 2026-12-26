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
        }finally{
            Arrays.fill(password,'\0');
            if(created){
                assertTrue(secure.edit().remove(ALIAS+"-username").remove(ALIAS+"-password").commit());
                keys.deleteEntry(ALIAS);
                var editor=config.edit();if(configExisted)editor.putString(CONFIG,originalConfig);else editor.remove(CONFIG);
                assertTrue(editor.commit());
            }
        }
        assertEquals(digest,KanataDurableTxControl.sha256FileHex(dbFile));
        assertEquals(state.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        var marker=new android.os.Bundle();marker.putString("ordinaryProviderCredentialPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryProviderCredentialDb",digest);marker.putString("ordinaryProviderCredentialVerified","true");instr.sendStatus(0,marker);
    }
}
