package com.yubin.formyself;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

@RunWith(AndroidJUnit4.class)
public final class KanataP7OrdinaryPreferenceInventoryTest {
    @Test public void ordinaryFreshScanUsesAndroidParserWithoutPromotingLegacyInstall() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.yubin.formyself.p7qa", context.getPackageName());
        Path dir = Files.createTempDirectory(context.getCacheDir().toPath(), "p7-ordinary-inventory-");
        Path preferences = dir.resolve("CapacitorStorage.xml");
        Path pending = dir.resolve("CapacitorStorage.xml.new");
        try {
            KanataSqlitePlugin.requireOrdinaryFreshPreferences(preferences.toFile());
            String harmless = "<map><string name=\"my_theme_settings\">synthetic</string></map>";
            Files.write(preferences, harmless.getBytes(StandardCharsets.UTF_8));
            KanataSqlitePlugin.requireOrdinaryFreshPreferences(preferences.toFile());

            String occupied = harmless.replace("my_theme_settings", "my_password_vault_categories_encrypted");
            Files.write(preferences, occupied.getBytes(StandardCharsets.UTF_8));
            assertThrows(RuntimeException.class,
                    () -> KanataSqlitePlugin.requireOrdinaryFreshPreferences(preferences.toFile()));
            KanataSqlitePlugin.verifyRecoveryPreferenceInventory(preferences.toFile(), true);
            assertEquals(occupied, new String(Files.readAllBytes(preferences), StandardCharsets.UTF_8));

            Files.write(preferences, harmless.getBytes(StandardCharsets.UTF_8));
            Files.write(pending, "<map/>".getBytes(StandardCharsets.UTF_8));
            assertThrows(RuntimeException.class,
                    () -> KanataSqlitePlugin.requireOrdinaryFreshPreferences(preferences.toFile()));
            assertTrue(Files.isRegularFile(pending));
            Files.delete(pending);

            Files.write(preferences, "<map><string".getBytes(StandardCharsets.UTF_8));
            assertThrows(Exception.class,
                    () -> KanataSqlitePlugin.requireOrdinaryFreshPreferences(preferences.toFile()));
        } finally {
            Files.deleteIfExists(pending);
            Files.deleteIfExists(preferences);
            Files.deleteIfExists(dir);
        }
    }
}
