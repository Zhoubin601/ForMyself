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
    @Test public void intentSentinelIsExclusiveAndExistingEvidenceSurvivesRefusal() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.yubin.formyself.p7qa", context.getPackageName());
        Path sandbox = Files.createTempDirectory(context.getCacheDir().toPath(), "p7-intent-sentinel-");
        Path marker = sandbox.resolve(KanataP7SettingsStorageRoute.ORDINARY_ENROLLMENT_INTENT);
        try {
            KanataDurableTxControl.persistP7EnrollmentIntentSentinel(sandbox.toFile());
            assertTrue(KanataP7SettingsStorageRoute.hasUnfinishedEnrollment(sandbox.toFile()));
            assertEquals(0L, Files.size(marker));
            byte[] oldEvidence = "synthetic evidence".getBytes(StandardCharsets.UTF_8);
            Files.write(marker, oldEvidence);
            assertThrows(android.system.ErrnoException.class,
                    () -> KanataDurableTxControl.persistP7EnrollmentIntentSentinel(sandbox.toFile()));
            org.junit.Assert.assertArrayEquals(oldEvidence, Files.readAllBytes(marker));
        } finally {
            Files.deleteIfExists(marker);
            Files.deleteIfExists(sandbox);
        }
    }

    @Test public void ordinaryFileScanRefusesOldChatAndUnknownArtifactsWithoutChangingThem() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.yubin.formyself.p7qa", context.getPackageName());
        Path sandbox = Files.createTempDirectory(context.getCacheDir().toPath(), "p7-fresh-chat-files-");
        Path files = sandbox.resolve("files");
        Path chat = files.resolve("formyself");
        try {
            KanataSqlitePlugin.requireOrdinaryFreshChatFiles(files.toFile());
            Files.createDirectories(chat);
            KanataSqlitePlugin.requireOrdinaryFreshChatFiles(files.toFile());
            for (String name : new String[] {"warm-home-v1.bak", "kanata-v1.rotation-target.enc", "unrecognized"}) {
                Path marker = Files.createFile(chat.resolve(name));
                try {
                    assertThrows(RuntimeException.class,
                            () -> KanataSqlitePlugin.requireOrdinaryFreshChatFiles(files.toFile()));
                    assertTrue(Files.isRegularFile(marker));
                } finally {
                    Files.deleteIfExists(marker);
                }
            }
        } finally {
            Files.deleteIfExists(chat);
            Files.deleteIfExists(files);
            Files.deleteIfExists(sandbox);
        }
    }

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
