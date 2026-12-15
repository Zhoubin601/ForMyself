package com.yubin.formyself;

import android.content.Context;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;

public class KanataP7PersistedAuthOnDeviceTest {
    @Test public void verifiesOnlyExactFreshSyntheticPersistedSlot() {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.yubin.formyself.p7qa", context.getPackageName());
        assertFalse(context.isDeviceProtectedStorage());
        var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
        String active = "my_master_password_verifier_v1";
        String target = "my_master_password_verifier_target_v1";
        assertFalse(prefs.contains(active));
        assertFalse(prefs.contains(target));
        assertFalse(prefs.contains("my_master_password"));
        assertFalse(prefs.contains("my_master_password_rotation_tx_v1"));
        String syntheticRecord = KanataP7PersistedAuthProbeTest.RECORD;
        char[] credential = "test-é😀\ud800".toCharArray();
        try {
            assertFalse(KanataP7PersistedAuthProbe.verifyPersisted(context, credential));
            assertTrue(prefs.edit().putString(active, syntheticRecord).commit());
            assertTrue(KanataP7PersistedAuthProbe.verifyPersisted(context, credential));
            assertEquals(syntheticRecord, prefs.getString(active, null));
            assertTrue(prefs.edit().putString(target, syntheticRecord).commit());
            assertFalse(KanataP7PersistedAuthProbe.verifyPersisted(context, credential));
        } finally {
            Arrays.fill(credential, '\0');
            var editor = prefs.edit();
            if (syntheticRecord.equals(prefs.getString(active, null))) editor.remove(active);
            if (syntheticRecord.equals(prefs.getString(target, null))) editor.remove(target);
            assertTrue(editor.commit());
        }
    }
}
