package com.yubin.formyself;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.io.File;

/** Exact release profile registry. The reviewed ARM N-01/N-03 tuple is
 * deliberately absent until the evidence is accepted. Never use a synthetic,
 * header-supplied, renderer-supplied or guessed tuple for product data. */
final class KanataP7ProductionPortableProfile {
    private static final int PROFILE=0x0001;
    private static final long MAGIC=0x4b414e4154413100L;
    record Limits(int iterations,int frameBytes,int dataFrames,long dataBytes,long packageBytes,
            int textBytes,int rowBytes,long businessRows,String reviewDigest){
        Limits{
            if(iterations<=0||frameBytes<2152||frameBytes>Integer.MAX_VALUE-16||dataFrames<=0||dataBytes<=0
                    ||dataBytes>(long)frameBytes*dataFrames||packageBytes<=dataBytes
                    ||packageBytes-dataBytes>(long)dataFrames*36+2388||textBytes<=0||rowBytes<textBytes||rowBytes>Integer.MAX_VALUE-16
                    ||businessRows<=0||businessRows>9_007_199_254_740_991L||reviewDigest==null
                    ||!reviewDigest.matches("[a-f0-9]{64}"))throw new IllegalArgumentException("P7_PORTABLE_PROFILE_INVALID");
        }
    }

    // Do not fill in candidate values from M6's synthetic test fixture.
    // This immutable tuple is populated only after representative-device
    // calibration, exact resource coverage and independent profile approval.
    private static final Limits APPROVED=null;
    private KanataP7ProductionPortableProfile(){}
    static boolean available(){return APPROVED!=null;}
    static Limits requireApproved()throws IOException{
        if(APPROVED==null)throw new IOException("P7_PORTABLE_PRODUCTION_PARAMETERS_UNAPPROVED");
        return APPROVED;
    }
    static void verifyFile(File sealed,Limits expected)throws IOException{
        if(expected!=requireApproved()||sealed==null||!Files.isRegularFile(sealed.toPath(),LinkOption.NOFOLLOW_LINKS)
                ||!sealed.getCanonicalFile().equals(sealed.getAbsoluteFile())||sealed.length()<64||sealed.length()>expected.packageBytes())
            throw new IOException("P7_PORTABLE_PRODUCT_FILE_REFUSED");
        try(var input=Files.newInputStream(sealed.toPath(),LinkOption.NOFOLLOW_LINKS)){verifyHeader(input,expected);}
    }
    // Header validation precedes KDF or payload admission. It does not
    // authenticate a package; the approved full streaming codec still must.
    static void verifyHeader(InputStream input,Limits expected)throws IOException{
        if(expected!=requireApproved()||input==null)throw new IOException("P7_PORTABLE_PROFILE_REFUSED");
        byte[] bytes=new byte[64];
        int position=0;
        while(position<bytes.length){
            int count=input.read(bytes,position,bytes.length-position);
            if(count<=0||count>bytes.length-position)throw new IOException("P7_PORTABLE_HEADER_READ_FAILED");
            position+=count;
        }
        var head=ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN);
        if(head.getLong(0)!=MAGIC||(head.getShort(8)&0xffff)!=1||(head.getShort(10)&0xffff)!=1
                ||(head.getShort(12)&0xffff)!=PROFILE||head.getShort(14)!=0
                ||head.getInt(16)!=expected.iterations()||(head.get(52)&0xff)!=1||(head.get(53)&0xff)!=1
                ||head.getInt(54)!=expected.frameBytes())throw new IOException("P7_PORTABLE_PROFILE_REFUSED");
        for(int i=58;i<64;i++)if(head.get(i)!=0)throw new IOException("P7_PORTABLE_PROFILE_REFUSED");
    }
}
