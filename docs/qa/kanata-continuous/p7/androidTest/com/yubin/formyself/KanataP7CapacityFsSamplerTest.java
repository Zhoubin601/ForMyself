package com.yubin.formyself;

import android.system.Os;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import java.io.File;
import java.nio.file.Files;
import static org.junit.Assert.*;

public class KanataP7CapacityFsSamplerTest {
    @Test public void samplesOnlyRegularFilesBeneathIsolatedAnchor() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.yubin.formyself.p7qa", context.getPackageName());
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        var root = Files.createTempDirectory(context.getCacheDir().toPath(), "p7-meta").toFile();
        var generation = new File(root, "synthetic");
        var db = new File(generation, "kanata.db");
        var wal = new File(generation, "kanata.db-wal");
        var alias = new File(root, "alias");
        assertTrue(generation.mkdir());
        try {
            Files.write(db.toPath(), new byte[]{3, 4, 9});
            var result = KanataP7CapacityFsSampler.observe(root, db);
            assertEquals(KanataP7CapacitySnapshot.State.ADVISORY_ONLY, result.state());
            assertEquals(Long.valueOf(3), result.observedSourceBytes());
            assertArrayEquals(new byte[]{3, 4, 9}, Files.readAllBytes(db.toPath()));
            assertFalse(wal.exists());
            assertTrue(wal.mkdir());
            assertUnavailable(root, db);
            assertTrue(wal.delete());
            Os.symlink(db.getPath(), wal.getPath());
            assertUnavailable(root, db);
            Os.symlink(generation.getPath(), alias.getPath());
            assertUnavailable(root, new File(alias, "kanata.db"));
            assertUnavailable(generation, new File(root, "kanata.db"));
        } finally {
            Files.deleteIfExists(alias.toPath());
            Files.deleteIfExists(wal.toPath());
            Files.deleteIfExists(db.toPath());
            Files.deleteIfExists(generation.toPath());
            Files.deleteIfExists(root.toPath());
        }
    }

    private static void assertUnavailable(File root, File db) {
        var result = KanataP7CapacityFsSampler.observe(root, db);
        assertEquals(KanataP7CapacitySnapshot.State.UNAVAILABLE, result.state());
        assertNull(result.observedSourceBytes());
    }
}
