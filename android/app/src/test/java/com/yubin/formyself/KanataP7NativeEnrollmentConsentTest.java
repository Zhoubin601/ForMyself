package com.yubin.formyself;
import org.junit.Test;
import static org.junit.Assert.*;

public class KanataP7NativeEnrollmentConsentTest {
    @Test public void exactNativeDoubleEntryReturnsOwnedOneUseValue(){
        try(var consent=new KanataP7NativeEnrollmentConsent()){
            char[] first="synthetic🙂".toCharArray(),second=first.clone(),original=first.clone();
            assertTrue(consent.begin(first));
            java.util.Arrays.fill(first,'\0');
            char[] owned=consent.confirm(second);
            assertArrayEquals(original,owned);
            assertNotSame(second,owned);
            java.util.Arrays.fill(owned,'\0');
            assertNull(consent.confirm(second));assertFalse(consent.begin(second));
        }
    }
    @Test public void mismatchInvalidOrRevokedDoesNotReturnCredential(){
        for(String second:new String[]{"synthetic-b","tiny","abc"}){
            try(var consent=new KanataP7NativeEnrollmentConsent()){
                assertTrue(consent.begin("synthetic-a".toCharArray()));
                assertNull(consent.confirm(second.toCharArray()));
                assertNull(consent.confirm("synthetic-a".toCharArray()));
            }
        }
        try(var consent=new KanataP7NativeEnrollmentConsent()){
            assertTrue(consent.begin("synthetic-a".toCharArray()));consent.close();
            assertNull(consent.confirm("synthetic-a".toCharArray()));
        }
        try(var consent=new KanataP7NativeEnrollmentConsent()){
            assertFalse(consent.begin("abc".toCharArray()));
            assertNull(consent.confirm("abc".toCharArray()));
        }
    }
}
