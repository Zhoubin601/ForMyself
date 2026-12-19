package com.yubin.formyself;

import static com.yubin.formyself.KanataP7SettingsStorageRoute.State.*;
import static org.junit.Assert.*;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import java.io.IOException;
import java.nio.file.Files;

public final class KanataP7SettingsStorageRouteTest {
    @Rule public TemporaryFolder privateFiles = new TemporaryFolder();

    @Test public void detachedBootstrapArtifactsBlockLegacyBeforeCanonicalRootExists() throws Exception {
        var parent = privateFiles.newFolder().toPath();
        assertFalse(KanataP7SettingsStorageRoute.hasUnfinishedEnrollment(parent.toFile()));
        var intent = Files.createFile(parent.resolve(KanataP7SettingsStorageRoute.ORDINARY_ENROLLMENT_INTENT));
        assertTrue(KanataP7SettingsStorageRoute.hasUnfinishedEnrollment(parent.toFile()));
        assertTrue(Files.isRegularFile(intent));
        Files.delete(intent);
        Files.createDirectory(parent.resolve("other-cache"));
        assertFalse(KanataP7SettingsStorageRoute.hasUnfinishedEnrollment(parent.toFile()));
        var bootstrap = Files.createFile(parent.resolve(".kanata-p7-bootstrap.lock"));
        assertTrue(KanataP7SettingsStorageRoute.hasUnfinishedEnrollment(parent.toFile()));
        Files.delete(bootstrap);
        var staged = Files.createDirectory(parent.resolve(".kanata-p7-stage-interrupted"));
        assertTrue(KanataP7SettingsStorageRoute.hasUnfinishedEnrollment(parent.toFile()));
        assertTrue(Files.isDirectory(staged)); // observation does not clear evidence
        assertThrows(IOException.class,
                () -> KanataP7SettingsStorageRoute.hasUnfinishedEnrollment(parent.resolve("unreadable").toFile()));
    }

    @Test public void ordinaryUninitializedRootMayContainOnlyItsNativeLock() {
        assertTrue(KanataP7SettingsStorageRoute.onlyKnownUninitializedEntries(new String[] {}));
        assertTrue(KanataP7SettingsStorageRoute.onlyKnownUninitializedEntries(new String[] {"control.lock"}));
        assertFalse(KanataP7SettingsStorageRoute.onlyKnownUninitializedEntries(null));
        assertFalse(KanataP7SettingsStorageRoute.onlyKnownUninitializedEntries(new String[] {"control.lock", "installation.json"}));
        assertFalse(KanataP7SettingsStorageRoute.onlyKnownUninitializedEntries(new String[] {"head.json"}));
        assertFalse(KanataP7SettingsStorageRoute.onlyKnownUninitializedEntries(new String[] {"generations"}));
    }

    @Test public void ambiguousLockCannotQualifyAsAnOrdinaryUninitializedRoot() {
        assertTrue(KanataP7SettingsStorageRoute.isPrivateUninitializedLock(true, 1));
        assertFalse(KanataP7SettingsStorageRoute.isPrivateUninitializedLock(false, 1));
        assertFalse(KanataP7SettingsStorageRoute.isPrivateUninitializedLock(true, 0));
        assertFalse(KanataP7SettingsStorageRoute.isPrivateUninitializedLock(true, 2));
    }

    @Test public void configuredAndAmbiguousAreNeverClassifiedLegacy() {
        assertEquals(LEGACY, KanataP7SettingsStorageRoute.classify(false, true));
        assertEquals(UNKNOWN, KanataP7SettingsStorageRoute.classify(false, false));
        assertEquals(SQLITE_CONFIGURED, KanataP7SettingsStorageRoute.classify(true, false));
    }
}
