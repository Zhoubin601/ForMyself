package com.yubin.formyself;

import org.junit.Test;
import java.util.Arrays;
import static org.junit.Assert.*;

public class KanataP7PersistedAuthProbeTest {
    static final String RECORD = "{\"version\":1,\"algorithm\":\"PBKDF2-HMAC-SHA256\",\"iterations\":210000,"
            + "\"salt\":\"00000000000000000000000000000000\",\"verifier\":\"621ce6c37a7aed2c797885a7bb313481ed05609ae5fbe4ee7b8511b3b17a2365\"}";

    @Test public void authenticatesCanonicalAuthVerifierOnly() {
        char[] synthetic = "test-é😀\ud800".toCharArray();
        char[] wrong = "wrong".toCharArray();
        try {
            assertTrue(KanataP7PersistedAuthProbe.verifyValue(RECORD, synthetic));
            assertFalse(KanataP7PersistedAuthProbe.verifyValue(RECORD.replace("210000", "1"), synthetic));
            assertFalse(KanataP7PersistedAuthProbe.verifyValue(RECORD.replace("\"version\":1", "\"version\":1,\"version\":1"), synthetic));
            assertFalse(KanataP7PersistedAuthProbe.verifyValue(RECORD, wrong));
        } finally {
            Arrays.fill(synthetic, '\0');
            Arrays.fill(wrong, '\0');
        }
    }
}
