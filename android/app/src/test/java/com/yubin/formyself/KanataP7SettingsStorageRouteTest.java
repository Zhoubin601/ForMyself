package com.yubin.formyself;

import static com.yubin.formyself.KanataP7SettingsStorageRoute.State.*;
import static org.junit.Assert.*;
import org.junit.Test;

public final class KanataP7SettingsStorageRouteTest {
    @Test public void ordinaryUninitializedRootMayContainOnlyItsNativeLock() {
        assertTrue(KanataP7SettingsStorageRoute.onlyKnownUninitializedEntries(new String[] {}));
        assertTrue(KanataP7SettingsStorageRoute.onlyKnownUninitializedEntries(new String[] {"control.lock"}));
        assertFalse(KanataP7SettingsStorageRoute.onlyKnownUninitializedEntries(null));
        assertFalse(KanataP7SettingsStorageRoute.onlyKnownUninitializedEntries(new String[] {"control.lock", "installation.json"}));
        assertFalse(KanataP7SettingsStorageRoute.onlyKnownUninitializedEntries(new String[] {"head.json"}));
        assertFalse(KanataP7SettingsStorageRoute.onlyKnownUninitializedEntries(new String[] {"generations"}));
    }

    @Test public void configuredAndAmbiguousAreNeverClassifiedLegacy() {
        assertEquals(LEGACY, KanataP7SettingsStorageRoute.classify(false, true));
        assertEquals(UNKNOWN, KanataP7SettingsStorageRoute.classify(false, false));
        assertEquals(SQLITE_CONFIGURED, KanataP7SettingsStorageRoute.classify(true, false));
    }
}
