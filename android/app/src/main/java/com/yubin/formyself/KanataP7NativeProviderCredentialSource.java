package com.yubin.formyself;

import android.content.Context;
import android.util.Base64;
import java.net.URI;
import java.security.KeyStore;
import java.util.Objects;
import javax.crypto.SecretKey;
import org.json.JSONObject;

/**
 * Candidate read-only source for the EXISTING installation API credential.
 * No arbitrary preference/alias/path, no migration, key generation or fallback.
 * Not a bridge endpoint; only the signed ordinary rehearsal identity is admitted.
 */
final class KanataP7NativeProviderCredentialSource {
    private static final String CONFIG="my_ai_provider_settings_v1";
    private static final String GROUP="NativeBiometricSharedPreferences";
    private static final String ALIAS="com.yubin.formyself.ai-api-key.v1";
    private static final long MAX_SAFE=9_007_199_254_740_991L;

    /** All IDs and epoch originate from the authenticated native worker, not UI. */
    record Scope(String installationId,String generationId,String datasetId,String sessionId,String scopeId,long authEpoch){
        Scope {
            need(id(installationId)&&id(generationId)&&id(datasetId)&&id(sessionId)&&id(scopeId)&&authEpoch>0&&authEpoch<=MAX_SAFE);
        }
        @Override public String toString(){return "P7ProviderCredentialScope[redacted]";}
    }
    @FunctionalInterface interface Guard { Scope requireCurrent() throws Exception; }
    private record Snapshot(Scope scope,String rawConfig,String userFrame,String passwordFrame,
                            KanataP7NativeProviderRequestPlan.Binding binding){
        @Override public String toString(){return "P7ProviderCredentialSnapshot[redacted]";}
    }

    private final Context context,companion;
    private final Guard guard;
    private final KanataDurableTxControl.ProductActiveConversationSession product;
    private KanataP7NativeProviderCredentialSource(Context context,Context companion,Guard guard,KanataDurableTxControl.ProductActiveConversationSession product){
        this.context=context;this.companion=companion;this.guard=guard;this.product=product;
    }

    static KanataP7NativeProviderCredentialSource forOrdinaryRehearsal(Context context,Context companion,Guard guard)throws Exception{
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,companion);
        need(guard!=null);
        return new KanataP7NativeProviderCredentialSource(context,companion,guard,null);
    }

    static KanataP7NativeProviderCredentialSource forProductIntegration(Context context,Context assets,
            KanataDurableTxControl.ProductActiveConversationSession session,Guard guard)throws Exception{
        need(session!=null&&session.owns(context,assets)&&guard!=null);
        return new KanataP7NativeProviderCredentialSource(context,assets,guard,session);
    }
    private void requireIdentity()throws Exception{
        if(product!=null)need(product.owns(context,companion));
        else KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,companion);
    }

    private static IllegalStateException refused(){return new IllegalStateException("P7_PROVIDER_CREDENTIAL_REFUSED");}
    private static void need(boolean ok){if(!ok)throw refused();}
    private static boolean id(String value){return value!=null&&value.matches("[A-Za-z0-9_-]{1,128}");}
    private static byte[] frame(String value){
        need(value!=null&&!value.isEmpty()&&value.length()<=16*1024);
        try{return Base64.decode(value,Base64.DEFAULT);}catch(IllegalArgumentException invalid){throw refused();}
    }

    private static String endpoint(String configured){
        try{
            need(configured!=null&&configured.length()<=2048);
            String text=configured.trim();
            need(text.matches("(?i)^https://[^\\s]+$"));
            URI uri=URI.create(text);
            need("https".equalsIgnoreCase(uri.getScheme())&&uri.getHost()!=null&&uri.getRawUserInfo()==null
                    &&uri.getRawQuery()==null&&uri.getRawFragment()==null
                    &&(uri.getPort()==-1||uri.getPort()>0&&uri.getPort()<=65535));
            String path=uri.normalize().getRawPath().replaceFirst("/+$","");
            if(!path.endsWith("/chat/completions"))path+=path.endsWith("/v1")?"/chat/completions":"/v1/chat/completions";
            String host=uri.getHost().toLowerCase(java.util.Locale.ROOT);
            int port=uri.getPort();
            return "https://"+host+(port==-1||port==443?"":":"+port)+path;
        }catch(IllegalArgumentException invalid){throw refused();}
    }

    static String normalizedProductEndpoint(String configured){
        String normalized=endpoint(configured);
        String host=URI.create(normalized).getHost();
        need(host!=null&&!host.endsWith(".invalid"));
        return normalized;
    }

    private static long revision(JSONObject config)throws Exception{
        Object value=config.get("revision");
        need(value instanceof Integer||value instanceof Long);
        long n=((Number)value).longValue();need(n>0&&n<=MAX_SAFE);return n;
    }

    private Snapshot observe()throws Exception{
        requireIdentity();
        if(product!=null)need(!KanataDurableTxControl.productProviderIntentPresent(context));
        Scope scope=guard.requireCurrent();need(scope!=null);
        var preferences=context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,Context.MODE_PRIVATE);
        var secure=context.getSharedPreferences(GROUP,Context.MODE_PRIVATE);
        String config=preferences.getString(CONFIG,null);
        String user=secure.getString(ALIAS+"-username",null),password=secure.getString(ALIAS+"-password",null);
        need(config!=null&&!config.isEmpty()&&config.length()<=4096);
        var json=new JSONObject(config);
        need(json.length()==4&&json.get("url") instanceof String&&json.get("model") instanceof String&&json.get("credentialRef") instanceof String);
        String reference=KanataP7NativeProviderCredentialFrame.reference(frame(user),frame(password));
        need(reference.equals(json.getString("credentialRef")));
        var binding=new KanataP7NativeProviderRequestPlan.Binding(scope.sessionId(),scope.scopeId(),scope.authEpoch(),revision(json),
                reference,endpoint(json.getString("url")),json.getString("model").trim());
        need(scope.equals(guard.requireCurrent())&&Objects.equals(config,preferences.getString(CONFIG,null))
                &&Objects.equals(user,secure.getString(ALIAS+"-username",null))&&Objects.equals(password,secure.getString(ALIAS+"-password",null)));
        return new Snapshot(scope,config,user,password,binding);
    }

    private static SecretKey existingKey()throws Exception{
        KeyStore store=KeyStore.getInstance("AndroidKeyStore");store.load(null);
        var entry=store.getEntry(ALIAS,null);
        need(entry instanceof KeyStore.SecretKeyEntry);
        return ((KeyStore.SecretKeyEntry)entry).getSecretKey();
    }

    private KanataP7NativeProviderCredentialFrame.Borrowed borrow(Snapshot expected)throws Exception{
        var result=KanataP7NativeProviderCredentialFrame.borrow(existingKey(),frame(expected.userFrame()),frame(expected.passwordFrame()));
        try{
            need(expected.equals(observe()));
            return result;
        }catch(Exception failure){result.close();throw refused();}
    }

    /** Only opaque binding leaves this method; the key is validated and wiped. */
    KanataP7NativeProviderRequestPlan.Binding readRuntime()throws Exception{
        try{
            Snapshot snapshot=observe();
            try(var ignored=borrow(snapshot)){return snapshot.binding();}
        }catch(Exception failure){throw refused();}
    }

    /** Fast metadata recheck after the exact same verified credential was pinned.
     * No decryption, generation, or renderer-facing result. */
    boolean current(KanataP7NativeProviderRequestPlan.Binding expected){
        try{return expected!=null&&expected.equals(observe().binding());}catch(Exception denied){return false;}
    }

    /** Native transport's one-use accessor. No JavaScript credential result. */
    <T>T withKey(KanataP7NativeProviderRequestPlan.Binding expected,KanataP7NativeProviderCredentialFrame.NativeKeyUse<T> task)throws Exception{
        final Snapshot snapshot;
        final KanataP7NativeProviderCredentialFrame.Borrowed key;
        try{
            snapshot=observe();need(expected!=null&&expected.equals(snapshot.binding()));
            key=borrow(snapshot);
        }catch(Exception failure){throw refused();}
        try(key){
            return key.use(()->{
                try{return snapshot.equals(observe());}catch(Exception denied){return false;}
            },task);
        }
    }
}
