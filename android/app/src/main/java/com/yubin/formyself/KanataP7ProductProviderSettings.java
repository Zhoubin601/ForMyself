package com.yubin.formyself;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Objects;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import org.json.JSONObject;

/** Native product editor of the existing configured-provider credential pair.
 * The durable control owner handles the authenticated intent and recovery. */
final class KanataP7ProductProviderSettings {
    private static final String GROUP="NativeBiometricSharedPreferences", ALIAS="com.yubin.formyself.ai-api-key.v1";
    static final String CONFIG="my_ai_provider_settings_v1";
    private static final String USER=ALIAS+"-username", KEY=ALIAS+"-password";
    private static final long MAX_SAFE=9_007_199_254_740_991L;
    private KanataP7ProductProviderSettings(){}
    static void need(boolean ok){if(!ok)throw new IllegalStateException("P7_PRODUCT_PROVIDER_SETTINGS_REFUSED");}
    record Snapshot(String config,String user,String key){
        JSONObject json()throws Exception{return new JSONObject().put("config",config==null?JSONObject.NULL:config)
                .put("user",user==null?JSONObject.NULL:user).put("key",key==null?JSONObject.NULL:key);}
        boolean sameFrames(Snapshot other){return Objects.equals(user,other.user)&&Objects.equals(key,other.key);}
        @Override public String toString(){return "P7ProductProviderSettings[redacted]";}
    }
    static SharedPreferences ordinary(Context context){return context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,Context.MODE_PRIVATE);}
    private static SharedPreferences secure(Context context){return context.getSharedPreferences(GROUP,Context.MODE_PRIVATE);}
    static Snapshot snapshot(Context context){
        return new Snapshot(ordinary(context).getString(CONFIG,null),secure(context).getString(USER,null),secure(context).getString(KEY,null));
    }
    private static String nullable(JSONObject value,String key,int max)throws Exception{
        Object item=value.get(key);if(item==JSONObject.NULL)return null;
        need(item instanceof String&&((String)item).length()<=max);return(String)item;
    }
    static Snapshot parse(JSONObject value)throws Exception{
        need(value.length()==3);
        var result=new Snapshot(nullable(value,"config",4096),nullable(value,"user",16384),nullable(value,"key",16384));
        need((result.user()==null)==(result.key()==null));return result;
    }
    private static byte[] frame(String value){return Base64.decode(value,Base64.DEFAULT);}
    private static SecretKey key(boolean allowCreate)throws Exception{
        KeyStore store=KeyStore.getInstance("AndroidKeyStore");store.load(null);
        if(!store.containsAlias(ALIAS)){
            need(allowCreate);
            KeyGenerator generator=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true).setKeySize(256).build());
            generator.generateKey();
        }
        var entry=store.getEntry(ALIAS,null);need(entry instanceof KeyStore.SecretKeyEntry);
        return ((KeyStore.SecretKeyEntry)entry).getSecretKey();
    }
    private static byte[] seal(SecretKey key,byte[] plain)throws Exception{
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key);
        byte[] iv=cipher.getIV(),encrypted=cipher.doFinal(plain);
        try{
            need(iv!=null&&iv.length==12&&encrypted.length==plain.length+16);
            byte[] frame=Arrays.copyOf(iv,iv.length+encrypted.length);
            System.arraycopy(encrypted,0,frame,iv.length,encrypted.length);return frame;
        }finally{if(iv!=null)Arrays.fill(iv,(byte)0);Arrays.fill(encrypted,(byte)0);}
    }
    private static long revision(String raw)throws Exception{
        if(raw==null)return 0;
        var value=new JSONObject(raw);Object rev=value.get("revision");
        need(value.length()==4&&value.get("url") instanceof String&&value.get("model") instanceof String
                &&(value.get("credentialRef")==JSONObject.NULL||value.get("credentialRef") instanceof String)
                &&(rev instanceof Integer||rev instanceof Long));
        long r=((Number)rev).longValue();need(r>0&&r<MAX_SAFE);return r;
    }
    static Snapshot next(Snapshot old,String endpoint,String model,char[] chars)throws Exception{
        endpoint=KanataP7NativeProviderCredentialSource.normalizedProductEndpoint(endpoint);
        need(model!=null&&model.matches("[A-Za-z0-9._:/-]{1,100}")&&!"p7-offline-rehearsal".equals(model));
        need(chars!=null&&chars.length>0&&chars.length<=8192&&(old.user()==null)==(old.key()==null));
        byte[] ascii=new byte[chars.length],u=null,k=null;
        try{
            for(int i=0;i<chars.length;i++){need(chars[i]>=33&&chars[i]<=126);ascii[i]=(byte)chars[i];}
            var secret=key(old.user()==null);
            u=seal(secret,"formyself".getBytes(StandardCharsets.US_ASCII));k=seal(secret,ascii);
            String reference=KanataP7NativeProviderCredentialFrame.reference(u,k);
            try(var borrowed=KanataP7NativeProviderCredentialFrame.borrow(secret,u,k)){
                need(borrowed.use(()->true,bytes->MessageDigest.isEqual(ascii,bytes)));
            }
            var config=new JSONObject().put("url",endpoint).put("model",model).put("revision",revision(old.config())+1).put("credentialRef",reference);
            return new Snapshot(config.toString(),Base64.encodeToString(u,Base64.NO_WRAP),Base64.encodeToString(k,Base64.NO_WRAP));
        }finally{Arrays.fill(ascii,(byte)0);if(u!=null)Arrays.fill(u,(byte)0);if(k!=null)Arrays.fill(k,(byte)0);}
    }
    static boolean verifyNext(Snapshot value)throws Exception{
        if(value.config()==null||value.user()==null||value.key()==null)return false;
        var json=new JSONObject(value.config());revision(value.config());
        KanataP7NativeProviderCredentialSource.normalizedProductEndpoint(json.getString("url"));
        if(!json.getString("model").matches("[A-Za-z0-9._:/-]{1,100}"))return false;
        byte[] u=frame(value.user()),k=frame(value.key());
        try{
            if(!json.getString("credentialRef").equals(KanataP7NativeProviderCredentialFrame.reference(u,k)))return false;
            try(var borrowed=KanataP7NativeProviderCredentialFrame.borrow(key(false),u,k)){
                return borrowed.use(()->true,bytes->bytes.length>0);
            }
        }finally{Arrays.fill(u,(byte)0);Arrays.fill(k,(byte)0);}
    }
    static void commitFrames(Context context,Snapshot desired){
        need(desired.user()!=null&&desired.key()!=null);
        need(secure(context).edit().putString(USER,desired.user()).putString(KEY,desired.key()).commit());
        need(snapshot(context).sameFrames(desired));
    }
    static void commitConfig(Context context,Snapshot desired){
        need(desired.config()!=null&&ordinary(context).edit().putString(CONFIG,desired.config()).commit());
        need(snapshot(context).equals(desired));
    }
}
