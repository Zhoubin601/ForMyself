package com.yubin.formyself;

import org.junit.Test;
import static org.junit.Assert.*;
import static com.yubin.formyself.KanataP7RotationVaultLayout.*;

public final class KanataP7RotationVaultLayoutTest {
    @Test public void absentIsAnExplicitVersionAndNeverInferredFromOneMissingSlot() {
        assertEquals(Layout.ABSENT, persisted(false, null, false, null));
        assertEquals(Layout.INVALID, persisted(true, "records", false, null));
        assertEquals(Layout.CATEGORY_ONLY, persisted(false, null, true, "categories"));
        assertEquals(Layout.INVALID, persisted(true, null, true, "categories"));
        assertEquals(Layout.INVALID, persisted(true, null, true, null));
        assertEquals(Layout.INVALID, persisted(true, "", true, ""));
        assertEquals(Layout.POPULATED, persisted(true, "records", true, "categories"));
        assertEquals(ABSENT_VERSION, candidateVersion(null, null));
        assertEquals(POPULATED_VERSION, candidateVersion("records", "categories"));
        assertEquals(0, candidateVersion("records", null));
        assertEquals(CATEGORY_ONLY_VERSION, candidateVersion(null, "categories"));
        assertEquals(0, candidateVersion(null, ""));
        assertEquals(0, candidateVersion("", ""));
    }
    @Test public void independentVaultObservationRequiresTheSameEncryptedSlots() {
        var r = "my_password_vault_encrypted";
        var c = "my_password_vault_categories_encrypted";
        assertTrue(KanataP7PreviousVaultReplayProbe.sameVaultSlots(java.util.Map.of(), java.util.Map.of()));
        assertFalse(KanataP7PreviousVaultReplayProbe.sameVaultSlots(java.util.Map.of(), java.util.Map.of(c, "fixture")));
        assertTrue(KanataP7PreviousVaultReplayProbe.sameVaultSlots(
                java.util.Map.of(c, "fixture"), java.util.Map.of(c, "fixture", "unrelated", "setting")));
        assertFalse(KanataP7PreviousVaultReplayProbe.sameVaultSlots(
                java.util.Map.of(c, "fixture"), java.util.Map.of(c, "changed")));
        assertFalse(KanataP7PreviousVaultReplayProbe.sameVaultSlots(
                java.util.Map.of(r, "old", c, "fixture"), java.util.Map.of(r, "new", c, "fixture")));
        assertFalse(KanataP7PreviousVaultReplayProbe.sameVaultSlots(
                java.util.Map.of(r, "records-only"), java.util.Map.of(r, "records-only")));
    }

    @Test public void targetCannotMaterializeOrDropPreviouslyAuthenticatedSlots() {
        assertTrue(isSameLayout(Layout.ABSENT, ABSENT_VERSION));
        assertTrue(isSameLayout(Layout.POPULATED, POPULATED_VERSION));
        assertFalse(isSameLayout(Layout.ABSENT, POPULATED_VERSION));
        assertFalse(isSameLayout(Layout.POPULATED, ABSENT_VERSION));
        assertFalse(isSameLayout(Layout.INVALID, ABSENT_VERSION));
        assertFalse(isSameLayout(Layout.INVALID, POPULATED_VERSION));
        assertFalse(isSameLayout(Layout.INVALID, CATEGORY_ONLY_VERSION));
        assertTrue(isSameLayout(Layout.CATEGORY_ONLY, CATEGORY_ONLY_VERSION));
        assertFalse(isSameLayout(Layout.CATEGORY_ONLY, POPULATED_VERSION));
        assertFalse(isSameLayout(Layout.CATEGORY_ONLY, ABSENT_VERSION));
        assertFalse(isSameLayout(Layout.ABSENT, CATEGORY_ONLY_VERSION));
        assertFalse(isSameLayout(Layout.POPULATED, CATEGORY_ONLY_VERSION));
    }

    @Test public void credentialObservationBindsAuthAndVaultTogether() {
        var a = "my_master_password_verifier_v1";
        var r = "my_password_vault_encrypted";
        var c = "my_password_vault_categories_encrypted";
        String old = "{\"version\":1,\"algorithm\":\"PBKDF2-HMAC-SHA256\",\"iterations\":210000,\"salt\":\"" + "a".repeat(32)
                + "\",\"verifier\":\"" + "b".repeat(64) + "\"}";
        String next = old.replace("b".repeat(64), "c".repeat(64));
        var selected = java.util.Map.of(a, old, r, "records", c, "categories");
        assertTrue(KanataP7PreviousVaultReplayProbe.sameCredentialSlots(selected, selected));
        assertTrue(KanataP7PreviousVaultReplayProbe.sameCredentialSlots(selected,
                java.util.Map.of(a, old, r, "records", c, "categories", "unrelated", true)));
        assertFalse(KanataP7PreviousVaultReplayProbe.sameCredentialSlots(selected,
                java.util.Map.of(a, next, r, "records", c, "categories")));
        assertFalse(KanataP7PreviousVaultReplayProbe.sameCredentialSlots(selected,
                java.util.Map.of(a, old, r, "changed", c, "categories")));
        assertFalse(KanataP7PreviousVaultReplayProbe.sameCredentialSlots(selected,
                java.util.Map.of(a, old, r, "records", c, "categories", "my_master_password_rotation_tx_v1", "pending")));
        assertFalse(KanataP7PreviousVaultReplayProbe.sameCredentialSlots(
                java.util.Map.of(a, "invalid"), java.util.Map.of(a, "invalid")));
        assertTrue(KanataP7PreviousVaultReplayProbe.sameCredentialSlots(java.util.Map.of(a, old), java.util.Map.of(a, old)));
        assertFalse(KanataP7PreviousVaultReplayProbe.sameCredentialSlots(java.util.Map.of(a, old), java.util.Map.of(a, old, c, "categories")));
        assertFalse(KanataP7PreviousVaultReplayProbe.sameCredentialSlots(
                java.util.Map.of(a, old, c, "categories"), java.util.Map.of(a, old, r, "records", c, "categories")));
    }
}
