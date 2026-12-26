package com.yubin.formyself;

import static org.junit.Assert.*;
import java.io.IOException;
import java.io.InputStream;
import org.junit.Test;

public class KanataP7ProductionPortableProfileTest {
    @Test public void unreviewedProductionProfileRejectsBeforeReadingOrCreatingData()throws Exception{
        assertFalse(KanataP7ProductionPortableProfile.available());
        try{KanataP7ProductionPortableProfile.requireApproved();fail("unapproved");}catch(IOException expected){
            assertEquals("P7_PORTABLE_PRODUCTION_PARAMETERS_UNAPPROVED",expected.getMessage());
        }
        // An arbitrary synthetic-shaped tuple is not registry authority.
        var fabricated=new KanataP7ProductionPortableProfile.Limits(600000,65536,65536,4294967296L,4297328980L,
                2097152,4194304,16777216L,"a".repeat(64));
        var reads=new int[]{0};
        InputStream input=new InputStream(){@Override public int read(){reads[0]++;return -1;}};
        try{KanataP7ProductionPortableProfile.verifyHeader(input,fabricated);fail("fabricated tuple");}
        catch(IOException expected){assertEquals("P7_PORTABLE_PRODUCTION_PARAMETERS_UNAPPROVED",expected.getMessage());}
        assertEquals(0,reads[0]);
    }
}
