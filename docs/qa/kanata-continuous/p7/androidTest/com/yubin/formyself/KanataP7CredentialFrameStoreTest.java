package com.yubin.formyself;

import android.system.Os;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class KanataP7CredentialFrameStoreTest {
    @Test public void verifiedFrameReopensAndConflictingFileIsNeverReplaced() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.yubin.formyself.p7qa", context.getPackageName());
        assertEquals(34, android.os.Build.VERSION.SDK_INT);
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        File directory = new File(context.getCacheDir(), "credential-frame-" + java.util.UUID.randomUUID());
        Os.mkdir(directory.getPath(), 0700);
        byte[] frame = {5, 6, 7};
        StringBuilder digest = new StringBuilder();
        for (byte value : MessageDigest.getInstance("SHA-256").digest(frame)) {
            digest.append(Character.forDigit((value & 255) >>> 4, 16));
            digest.append(Character.forDigit(value & 15, 16));
        }
        byte[] binding = KanataP7CredentialEpochRef.encode("inst", 2, "gen", digest.toString());
        File named = new File(directory, digest + ".frame");
        try {
            assertThrows(IOException.class, () ->
                    KanataP7CredentialFrameStore.readLocked(directory, binding, "inst", 2, "gen"));
            KanataP7CredentialFrameStore.publishLocked(directory, binding, "inst", 2, "gen", frame);
            KanataP7CredentialFrameStore.publishLocked(directory, binding, "inst", 2, "gen", frame);
            assertArrayEquals(frame, KanataP7CredentialFrameStore.readLocked(directory, binding, "inst", 2, "gen"));
            assertThrows(IllegalArgumentException.class, () ->
                    KanataP7CredentialFrameStore.readLocked(directory, binding, "inst", 3, "gen"));
            // Model interruption after linking the final name and before unlinking the stage.
            File pending = new File(directory, "." + digest + ".pending");
            Os.link(named.getPath(), pending.getPath());
            assertThrows(IOException.class, () ->
                    KanataP7CredentialFrameStore.readLocked(directory, binding, "inst", 2, "gen"));
            KanataP7CredentialFrameStore.publishLocked(directory, binding, "inst", 2, "gen", frame);
            assertFalse(pending.exists());
            assertArrayEquals(frame, KanataP7CredentialFrameStore.readLocked(directory, binding, "inst", 2, "gen"));
            try (var out = new FileOutputStream(named)) { out.write(42); }
            assertThrows(IOException.class, () ->
                    KanataP7CredentialFrameStore.publishLocked(directory, binding, "inst", 2, "gen", frame));
            assertEquals(1, named.length());
        } finally {
            assertTrue(!named.exists() || named.delete());
            assertTrue(directory.delete());
        }
    }
}
