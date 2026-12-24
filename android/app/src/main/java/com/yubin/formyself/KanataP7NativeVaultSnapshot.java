package com.yubin.formyself;

import android.util.Base64;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

/** Separate native vault snapshot codec. No file I/O or authorization here.
 * The durable caller binds the immutable ciphertext revision to a verified
 * installation, Auth revision and slot, and must wipe borrowed plaintext.
 * The bounded rehearsal frame is not a production vault capacity assertion. */
final class KanataP7NativeVaultSnapshot {
    private static final byte[] MAGIC="P7VAULT1".getBytes(StandardCharsets.US_ASCII);
    private static final int SALT=16,NONCE=12,TAG=16,HEADER=MAGIC.length+SALT+NONCE;
    static final int MAX_PLAINTEXT_BYTES=64*1024;
    static final int MAX_FRAME_BYTES=HEADER+MAX_PLAINTEXT_BYTES+TAG;
    private KanataP7NativeVaultSnapshot(){}

    record Scope(String installation,String authRevision,String slot){
        Scope{
            KanataP7CredentialEpochRef.requireContext(installation,1,slot);
            if(authRevision==null||!authRevision.matches("[a-f0-9]{64}"))
                throw new IllegalArgumentException("P7_VAULT_SCOPE");
        }
        byte[] aad(){
            return ("ForMyself/P7/NativeVaultSnapshot/v1\n"+installation+"\n"+authRevision+"\n"+slot)
                    .getBytes(StandardCharsets.US_ASCII);
        }
    }

    static void validatePlain(byte[] plain)throws Exception{
        if(plain==null||plain.length==0||plain.length>MAX_PLAINTEXT_BYTES)throw invalid();
        var tokener=new JSONTokener(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(plain)).toString());
        if(!(tokener.nextValue() instanceof JSONObject body)||tokener.nextClean()!=0||body.length()!=2
                ||!(body.opt("records") instanceof JSONArray records)||!(body.opt("categories") instanceof JSONArray categories))
            throw invalid();
        for(int i=0;i<records.length();i++)if(!(records.get(i) instanceof JSONObject))throw invalid();
        for(int i=0;i<categories.length();i++)if(!(categories.get(i) instanceof String))throw invalid();
    }

    static byte[] seal(Scope scope,char[] password,byte[] plain)throws Exception{
        validatePlain(plain);
        if(password==null||password.length<4||password.length>1024)throw invalid();
        byte[] salt=new byte[SALT],nonce=new byte[NONCE],key=null,ciphertext=null;
        var random=new SecureRandom();random.nextBytes(salt);random.nextBytes(nonce);
        try{
            key=KanataP7NativeCredentialKdf.deriveVault(password,Base64.encodeToString(salt,Base64.NO_WRAP));
            var cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,nonce));
            cipher.updateAAD(scope.aad());
            ciphertext=cipher.doFinal(plain);
            return ByteBuffer.allocate(HEADER+ciphertext.length).put(MAGIC).put(salt).put(nonce).put(ciphertext).array();
        }finally{wipe(key);wipe(ciphertext);wipe(salt);wipe(nonce);}
    }

    static byte[] open(Scope scope,char[] password,byte[] frame)throws Exception{
        if(password==null||password.length<4||password.length>1024||frame==null
                ||frame.length<=HEADER+TAG||frame.length>MAX_FRAME_BYTES)throw invalid();
        for(int i=0;i<MAGIC.length;i++)if(frame[i]!=MAGIC[i])throw invalid();
        byte[] salt=Arrays.copyOfRange(frame,MAGIC.length,MAGIC.length+SALT),
                nonce=Arrays.copyOfRange(frame,MAGIC.length+SALT,HEADER),key=null,plain=null;
        boolean transferred=false;
        try{
            key=KanataP7NativeCredentialKdf.deriveVault(password,Base64.encodeToString(salt,Base64.NO_WRAP));
            var cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,nonce));
            cipher.updateAAD(scope.aad());
            plain=cipher.doFinal(frame,HEADER,frame.length-HEADER);
            validatePlain(plain);transferred=true;return plain;
        }finally{wipe(key);wipe(salt);wipe(nonce);if(!transferred)wipe(plain);}
    }

    private static IOException invalid(){return new IOException("P7_VAULT_SNAPSHOT_INVALID");}
    static void wipe(byte[] value){if(value!=null)Arrays.fill(value,(byte)0);}
}
