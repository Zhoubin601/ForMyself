package com.yubin.formyself;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class KanataP7CredentialHeadBindingTest {
    @Test public void requiresPairAndIndependentlySelectedContext() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.yubin.formyself.p7qa", context.getPackageName());
        assertEquals(34, android.os.Build.VERSION.SDK_INT);
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        String digest = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        byte[] ref = KanataP7CredentialEpochRef.encode("install", 7, "generation", digest);
        var head = new JSONObject().put("installationId", "install").put("activeGenerationId", "generation")
                .put("sequence", 15).put("recordDigest", digest).put("protocolVersion", 1);
        var record = new JSONObject().put("installationId", "install").put("activeGenerationId", "generation")
                .put("sequence", 15L).put("protocolVersion", 1);
        var reserved = new JSONObject(record.toString()).put("protocolVersion", 2);
        assertThrows(IllegalArgumentException.class,
                () -> KanataP7CredentialHeadBinding.bindBody(reserved, ref, "install", 7, "generation", 15));
        var genesis = new JSONObject(record.toString()).put("sequence", 0);
        assertThrows(IllegalArgumentException.class,
                () -> KanataP7CredentialHeadBinding.bindBody(genesis, ref, "install", 7, "generation", 0));
        KanataP7CredentialHeadBinding.bindBody(record, ref, "install", 7, "generation", 15);
        KanataP7CredentialHeadBinding.bindBody(head, ref, "install", 7, "generation", 15);
        assertArrayEquals(ref, check(head, record, 7, digest));
        assertThrows(IllegalArgumentException.class, () -> check(head, record, 8, digest));
        assertThrows(IllegalArgumentException.class, () -> check(head, record, 7, "bad"));
        assertThrows(IllegalArgumentException.class,
                () -> KanataP7CredentialHeadBinding.bindBody(record, ref, "install", 7, "generation", 15));
        head.put("protocolVersion", 2);
        assertThrows(IllegalArgumentException.class, () -> check(head, record, 7, digest));
        head.put("protocolVersion", 3);
        record.put("sequence", "15");
        assertThrows(IllegalArgumentException.class, () -> check(head, record, 7, digest));
        record.put("sequence", 15);
        record.remove("nativeCredentialEpochRef");
        assertThrows(IllegalArgumentException.class, () -> check(head, record, 7, digest));
    }

    private static byte[] check(JSONObject head, JSONObject record, long epoch, String digest) {
        return KanataP7CredentialHeadBinding.requirePair(head, record, "install", epoch, "generation", 15, digest);
    }
}
