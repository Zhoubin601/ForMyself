package com.yubin.formyself;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.function.BooleanSupplier;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Read-only decoder of the existing NativeBiometric random-IV GCM format.
 * Never creates an alias, retries the legacy fixed-IV format, or stores a key.
 * All plaintext exists only in bounded byte arrays owned and wiped here. */
final class KanataP7NativeProviderCredentialFrame {
    private static final byte[] USER="formyself".getBytes(StandardCharsets.US_ASCII);
    private static final int IV=12,TAG=16,MAX_KEY=8192;
    private KanataP7NativeProviderCredentialFrame() {}

    private static IllegalStateException refused(){return new IllegalStateException("P7_PROVIDER_CREDENTIAL_REFUSED");}
    private static void need(boolean accepted){if(!accepted)throw refused();}

    private static byte[] open(SecretKey key,byte[] frame,int maximum)throws Exception{
        need(key!=null&&"AES".equalsIgnoreCase(key.getAlgorithm())&&frame!=null&&frame.length>IV+TAG
                &&frame.length<=IV+TAG+maximum);
        byte[] iv=Arrays.copyOf(frame,IV);
        boolean nonzero=false;for(byte b:iv)nonzero|=b!=0;
        need(nonzero);
        byte[] plain=null;
        try{
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,iv));
            plain=cipher.doFinal(frame,IV,frame.length-IV);
            need(plain.length>0&&plain.length<=maximum);
            byte[] result=plain;plain=null;return result;
        }catch(Exception failure){throw refused();}
        finally{Arrays.fill(iv,(byte)0);if(plain!=null)Arrays.fill(plain,(byte)0);}
    }

    static String reference(byte[] username,byte[] password){
        need(username!=null&&password!=null&&username.length>IV+TAG&&username.length<=IV+TAG+64
                &&password.length>=IV+TAG&&password.length<=IV+TAG+MAX_KEY);
        try{
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            digest.update("ForMyself/P7/provider-credential-slot/v1".getBytes(StandardCharsets.US_ASCII));
            for(byte[] frame:new byte[][]{username,password}){
                digest.update(ByteBuffer.allocate(4).putInt(frame.length).array());digest.update(frame);
            }
            StringBuilder value=new StringBuilder(64);
            for(byte b:digest.digest()){value.append(Character.forDigit((b>>>4)&15,16));value.append(Character.forDigit(b&15,16));}
            return value.toString();
        }catch(Exception failure){throw refused();}
    }

    @FunctionalInterface interface NativeKeyUse<T>{T use(byte[] key)throws Exception;}

    static final class Borrowed implements AutoCloseable{
        private byte[] key;
        private Borrowed(byte[] key){this.key=key;}
        synchronized <T>T use(BooleanSupplier current,NativeKeyUse<T> task)throws Exception{
            need(key!=null);byte[] bytes=key;key=null;
            try{
                need(current!=null&&task!=null);
                boolean allowed;
                try{allowed=current.getAsBoolean();}catch(RuntimeException denied){throw refused();}
                need(allowed);
                return task.use(bytes);
            }finally{Arrays.fill(bytes,(byte)0);}
        }
        @Override public synchronized void close(){if(key!=null){Arrays.fill(key,(byte)0);key=null;}}
        @Override public String toString(){return "P7ProviderCredential[redacted]";}
    }

    private static boolean outerWhitespace(byte value){return value==' '||value=='\t'||value=='\r'||value=='\n';}

    /** Username and secret must authenticate in the same existing key slot. */
    static Borrowed borrow(SecretKey key,byte[] userFrame,byte[] passwordFrame)throws Exception{
        byte[] user=null,secret=null;
        try{
            user=open(key,userFrame,64);
            need(MessageDigest.isEqual(user,USER));
            secret=open(key,passwordFrame,MAX_KEY);
            int first=0,last=secret.length;
            // Existing AI client trims ASCII surrounding whitespace when sending.
            while(first<last&&outerWhitespace(secret[first]))first++;
            while(last>first&&outerWhitespace(secret[last-1]))last--;
            need(last>first);
            for(int i=first;i<last;i++){int c=secret[i]&255;need(c>=33&&c<=126);}
            return new Borrowed(Arrays.copyOfRange(secret,first,last));
        }catch(Exception denied){throw refused();}
        finally{if(user!=null)Arrays.fill(user,(byte)0);if(secret!=null)Arrays.fill(secret,(byte)0);}
    }
}
