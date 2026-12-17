package com.yubin.formyself;

import static org.junit.Assert.*;
import org.junit.Test;

public final class KanataP7AuthSlotIdentityTest {
    private static final KanataP7AuthSlotIdentity.Domain P7 = domain("com.yubin.formyself.p7qa", "/data/example/p7", "auth", "active");
    private static KanataP7AuthSlotIdentity.Domain domain(String pkg, String path, String group, String key) {
        return new KanataP7AuthSlotIdentity.Domain(pkg, path, group, key);
    }

    @Test public void independentObservationsMatchOnlyInsideSameCredentialSlot() {
        var current = new KanataP7AuthSlotIdentity(P7, new byte[32]);
        assertTrue(current.sameVerifiedSlot(P7, new KanataP7AuthSlotIdentity(P7, new byte[32])));
        var different = new byte[32];
        different[31] = 7;
        assertFalse(current.sameVerifiedSlot(P7, new KanataP7AuthSlotIdentity(P7, different)));
        assertFalse(current.sameVerifiedSlot(P7, null));
    }

    @Test public void rejectsPackageStorageOrPreferenceSlotSubstitution() {
        var current = new KanataP7AuthSlotIdentity(P7, new byte[32]);
        for (var other : java.util.List.of(
                domain("com.yubin.formyself", P7.credentialRoot(), P7.group(), P7.key()),
                domain(P7.packageId(), "/data/other/user", P7.group(), P7.key()),
                domain(P7.packageId(), P7.credentialRoot(), "other", P7.key()),
                domain(P7.packageId(), P7.credentialRoot(), P7.group(), "target"))) {
            assertFalse(current.matches(other, new byte[32]));
            assertFalse(current.sameVerifiedSlot(P7, new KanataP7AuthSlotIdentity(other, new byte[32])));
        }
    }

    @Test public void noCallerOwnedMutableFingerprintOrMalformedDomain() {
        var digest = new byte[32];
        var slot = new KanataP7AuthSlotIdentity(P7, digest);
        digest[0] = 1;
        assertTrue(slot.matches(P7, new byte[32]));
        assertFalse(slot.matches(P7, digest));
        assertThrows(IllegalArgumentException.class, () -> new KanataP7AuthSlotIdentity(P7, new byte[31]));
        assertThrows(IllegalArgumentException.class, () -> domain(P7.packageId(), "relative", "auth", "active"));
    }
}
