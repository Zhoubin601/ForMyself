package com.yubin.formyself;

import android.content.Context;
import android.util.Base64;
import java.util.Objects;
import org.json.JSONObject;

/** Pair the existing versioned configuration record with the opaque digest of
 * its exact existing secure slot. No plaintext, alias creation or generic read. */
final class KanataP7ProviderSettingsBinding {
    static final String CONFIG="my_ai_provider_settings_v1";
    static final String GROUP="NativeBiometricSharedPreferences";
    static final String ALIAS="com.yubin.formyself.ai-api-key.v1";
    private static final long MAX_SAFE=9_007_199_254_740_991L;
    private KanataP7ProviderSettingsBinding(){}
    private static void need(boolean ok){if(!ok)throw new IllegalStateException("P7_PROVIDER_CONFIG_BINDING_REFUSED");}

    static byte[] frame(String value){
        need(value!=null&&!value.isEmpty()&&value.length()<=16*1024);
        try{return Base64.decode(value,Base64.DEFAULT);}catch(IllegalArgumentException malformed){throw new IllegalStateException("P7_PROVIDER_CONFIG_BINDING_REFUSED");}
    }

    static String credentialReference(Context context){
        var secure=context.getSharedPreferences(GROUP,Context.MODE_PRIVATE);
        String username=secure.getString(ALIAS+"-username",null),password=secure.getString(ALIAS+"-password",null);
        if(username==null&&password==null)return null;
        need(username!=null&&password!=null);
        String reference=KanataP7NativeProviderCredentialFrame.reference(frame(username),frame(password));
        need(Objects.equals(username,secure.getString(ALIAS+"-username",null))&&Objects.equals(password,secure.getString(ALIAS+"-password",null)));
        return reference;
    }

    static long revision(JSONObject json)throws Exception{
        if(!json.has("revision"))return 0L;
        Object value=json.get("revision");
        need(value instanceof Integer||value instanceof Long);
        long n=((Number)value).longValue();need(n>0&&n<=MAX_SAFE);return n;
    }

    // Called only inside the existing fenced SharedPreferences commit. The
    // expected digest was obtained after the existing secure readback; never
    // silently bind whatever credential happens to be present at commit time.
    static String checkWrite(Context context,String key,String value)throws Exception{
        if(!CONFIG.equals(key))return value;
        try {
            var preferences=context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,Context.MODE_PRIVATE);
            String prior=preferences.getString(CONFIG,null);
            need(prior==null||prior.length()<=32768);
            long oldRevision=prior==null?0:revision(new JSONObject(prior));
            if(value==null){need(oldRevision==0);return null;}
            need(value.length()<=32768);
            JSONObject next=new JSONObject(value);
            long newRevision=revision(next);
            if(newRevision==0){need(oldRevision==0);return value;}
            need(value.length()<=4096&&next.length()==4&&next.get("url") instanceof String&&next.get("model") instanceof String&&next.has("credentialRef"));
            need(newRevision>oldRevision||newRevision==oldRevision&&value.equals(prior));
            if(!next.isNull("credentialRef")){
                Object ref=next.get("credentialRef");
                need(ref instanceof String&&((String)ref).matches("[a-f0-9]{64}")&&ref.equals(credentialReference(context)));
            }
            return value;
        }catch(Exception failure){throw new IllegalStateException("P7_PROVIDER_CONFIG_BINDING_REFUSED");}
    }
}
