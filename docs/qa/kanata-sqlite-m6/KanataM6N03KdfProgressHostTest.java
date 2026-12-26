package com.yubin.formyself;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/** Host-only known synthetic KDF observation regression. Never prints key bytes. */
public final class KanataM6N03KdfProgressHostTest {
    private static void need(boolean ok,String reason){if(!ok)throw new AssertionError(reason);}
    public static void main(String[] args)throws Exception{
        byte[] password="N03-synthetic-host-observation".getBytes(StandardCharsets.US_ASCII);
        char[] chars="N03-synthetic-host-observation".toCharArray();
        byte[] salt=new byte[41],plain=new byte[32],observed=new byte[32],cancelledOutput=new byte[32],jce=null;
        for(int i=0;i<salt.length;i++)salt[i]=(byte)(i+1);
        int iterations=KanataM6PortableCrypto.SYNTHETIC_ITERATIONS;
        need(iterations==600000,"unexpected synthetic profile");
        var tuple=KanataM6PortableCrypto.syntheticLimits();
        need(tuple.profileId()==0xff01&&tuple.iterations()==600000&&tuple.frameBytes()==65536
                &&tuple.dataFrames()==65536&&tuple.dataBytes()==4294967296L&&tuple.packageBytes()==4297328980L
                &&tuple.textBytes()==2097152&&tuple.rowBytes()==4194304&&tuple.businessRows()==16777216L,
                "synthetic wire/resource tuple drift");
        boolean invalidTuple=false;
        try{new KanataM6PortableCrypto.Limits(0x0001,600000,65536,1,65537,70000,1024,2048,1);}
        catch(IllegalArgumentException expected){invalidTuple=true;}
        need(invalidTuple,"impossible frame capacity accepted");
        try{
            long started=System.nanoTime();
            KanataM6PortableCrypto.pbkdf2HmacSha256ZeroAllocInto(password,salt,iterations,32,new AtomicBoolean(false),plain);
            long baselineMs=(System.nanoTime()-started)/1_000_000L;
            var checkpoints=new ArrayList<Integer>();int[] callbacks={0};
            started=System.nanoTime();
            KanataM6PortableCrypto.pbkdf2HmacSha256ZeroAllocInto(password,salt,iterations,32,new AtomicBoolean(false),observed,(block,iteration)->{
                need(block==1&&iteration%1024==0,"unexpected progress");
                callbacks[0]++;
                if(iteration%131072==0)checkpoints.add(iteration);
            });
            long observedMs=(System.nanoTime()-started)/1_000_000L;
            need(checkpoints.equals(List.of(131072,262144,393216,524288))&&callbacks[0]==iterations/1024,"checkpoint count");
            need(MessageDigest.isEqual(plain,observed),"observer changed KDF result");
            PBEKeySpec spec=new PBEKeySpec(chars,salt,iterations,256);
            try{jce=SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();}
            finally{spec.clearPassword();}
            need(MessageDigest.isEqual(jce,observed),"independent JCE mismatch");
            Arrays.fill(cancelledOutput,(byte)0x55);
            var cancelled=new AtomicBoolean(false);boolean refused=false;
            try{
                KanataM6PortableCrypto.pbkdf2HmacSha256ZeroAllocInto(password,salt,iterations,32,cancelled,cancelledOutput,(block,iteration)->{
                    if(iteration==131072)cancelled.set(true);
                });
            }catch(KanataM6PortableCrypto.PortableException e){
                need(KanataM6PortableCrypto.ERR_CANCELLED.equals(e.code),"wrong failure");refused=true;
            }
            need(refused&&MessageDigest.isEqual(cancelledOutput,new byte[32]),"cancel output was not zeroed");
            System.out.println("N03_KDF_HOST_OBSERVER_PASS checkpoints=4 callbacks="+callbacks[0]+" baselineMs="+baselineMs+" observedMs="+observedMs+" cancellationZeroized=true (host only)");
        }finally{
            KanataM6PortableCrypto.zeroize(password,salt,plain,observed,cancelledOutput,jce);Arrays.fill(chars,'\0');
        }
    }
}
