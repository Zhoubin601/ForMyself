package com.yubin.formyself;

import static org.junit.Assert.*;
import javax.crypto.spec.SecretKeySpec;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.Cipher;
import java.util.Arrays;
import java.nio.charset.StandardCharsets;
import org.junit.Test;

public final class KanataP7NativeProviderCredentialFrameTest {
    private static final SecretKeySpec KEY=new SecretKeySpec(new byte[32],"AES");
    private static byte[] frame(String text,int marker)throws Exception{
        byte[] iv=new byte[12];iv[0]=(byte)marker;
        var cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,KEY,new GCMParameterSpec(128,iv));
        byte[] out=cipher.doFinal(text.getBytes(StandardCharsets.US_ASCII));
        byte[] result=Arrays.copyOf(iv,iv.length+out.length);System.arraycopy(out,0,result,iv.length,out.length);
        return result;
    }

    @Test public void currentFrameOpensOnceAndWipesTheBorrowedSecret()throws Exception{
        byte[] user=frame("formyself",1),password=frame(" synthetic-credential ",2);
        byte[][] borrowed={null};
        try(var slot=KanataP7NativeProviderCredentialFrame.borrow(KEY,user,password)){
            assertEquals(Integer.valueOf(20),slot.use(()->true,key->{borrowed[0]=key;assertEquals("synthetic-credential",new String(key,StandardCharsets.US_ASCII));return key.length;}));
            for(byte b:borrowed[0])assertEquals((byte)0,b);
            assertThrows(IllegalStateException.class,()->slot.use(()->true,key->null));
            assertFalse(slot.toString().contains("synthetic-credential"));
        }
        assertNotEquals(KanataP7NativeProviderCredentialFrame.reference(user,password),
                KanataP7NativeProviderCredentialFrame.reference(user,frame(" synthetic-credential ",3)));
    }

    @Test public void wrongUserTamperLegacyOrMissingAliasRefuseWithoutFallback()throws Exception{
        byte[] user=frame("formyself",1),password=frame("synthetic-credential",2),tampered=password.clone();
        tampered[tampered.length-1]^=1;
        for(byte[] bad:new byte[][]{null,{},tampered,frame("synthetic-credential",0),new byte[IVPlusTag()]})
            assertThrows(IllegalStateException.class,()->KanataP7NativeProviderCredentialFrame.borrow(KEY,user,bad));
        assertThrows(IllegalStateException.class,()->KanataP7NativeProviderCredentialFrame.borrow(KEY,frame("other-user",4),password));
        assertThrows(IllegalStateException.class,()->KanataP7NativeProviderCredentialFrame.borrow(null,user,password));
        byte[] different=new byte[32];different[0]=1;
        assertThrows(IllegalStateException.class,()->KanataP7NativeProviderCredentialFrame.borrow(new SecretKeySpec(different,"AES"),user,password));
    }

    @Test public void revokedAndFailedCallbacksWipeAndNeverRepeat()throws Exception{
        byte[] user=frame("formyself",1),password=frame("synthetic-credential",2);
        try(var revoked=KanataP7NativeProviderCredentialFrame.borrow(KEY,user,password)){
            assertThrows(IllegalStateException.class,()->revoked.use(()->false,key->{throw new AssertionError("should not run");}));
            assertThrows(IllegalStateException.class,()->revoked.use(()->true,key->null));
        }
        byte[][] borrowed={null};
        try(var slot=KanataP7NativeProviderCredentialFrame.borrow(KEY,user,password)){
            assertThrows(IllegalArgumentException.class,()->slot.use(()->true,key->{borrowed[0]=key;throw new IllegalArgumentException("fixture failure");}));
            for(byte b:borrowed[0])assertEquals((byte)0,b);
            assertThrows(IllegalStateException.class,()->slot.use(()->true,key->null));
        }
    }

    private static int IVPlusTag(){return 28;}
}
