package com.yubin.formyself;

import android.os.Build;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class KanataP7OrdinaryEnrollmentFenceTest {
    @Test public void unfinishedEnrollmentBlocksOrdinaryWritesBeforeAnyHeadExists() throws Exception {
        Assume.assumeTrue("Isolated CI fixture only", "true".equals(
                InstrumentationRegistry.getArguments().getString("p7DisposableOrdinaryEmulator")));
        assertTrue(BuildConfig.DEBUG);
        assertFalse(BuildConfig.KANATA_M2_SYNTHETIC);
        assertFalse(BuildConfig.KANATA_P7_SYNTHETIC);
        assertEquals(34, Build.VERSION.SDK_INT);
        assertTrue(Build.PRODUCT.startsWith("sdk_gphone"));
        assertTrue("ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE));
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.yubin.formyself", context.getPackageName());
        File noBackup = context.getNoBackupFilesDir();
        File marker = new File(noBackup, KanataP7SettingsStorageRoute.ORDINARY_ENROLLMENT_INTENT);
        File root = KanataDurableTxControl.defaultControlRoot(context);
        assertFalse("Use a disposable ordinary package with no durable state", root.exists());
        assertFalse(marker.exists());
        assertEquals(KanataP7SettingsStorageRoute.State.LEGACY, KanataP7SettingsStorageRoute.observe(context));
        KanataDurableTxControl.assertOrdinaryWriteAllowed(context);

        KanataDurableTxControl.persistP7EnrollmentIntentSentinel(noBackup);
        try {
            assertEquals(KanataP7SettingsStorageRoute.State.UNKNOWN, KanataP7SettingsStorageRoute.observe(context));
            assertThrows(KanataDurableTxControl.TxControlException.class,
                    () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
            assertThrows(KanataDurableTxControl.TxControlException.class,
                    () -> KanataDurableTxControl.executeOrdinaryWriteUnderFence(context, root, false, () -> {
                        fail("A pending enrollment must not run the ordinary writer");
                        return null;
                    }));
            assertTrue(marker.isFile());
            assertFalse(root.exists());
        } finally {
            assertTrue("Only remove the sentinel created in this isolated fixture", marker.delete());
        }
    }
}
