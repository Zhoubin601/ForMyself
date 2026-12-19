package com.yubin.formyself;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class KanataP7OrdinaryPreferenceKeysTest {
    @Test public void existingAccountVaultOrChatStateIsNeverFresh() {
        for (String key : new String[] {
                "my_master_password", "my_master_password_verifier_v1",
                "my_master_password_biometric_binding_v1", "my_password_manager_data",
                "my_password_vault_encrypted", "my_password_vault_categories_encrypted",
                "my_chat_recovery_encrypted_v1", "my_kanata_legacy_cleanup_v1"
        }) assertTrue(key, KanataP7OrdinaryPreferenceKeys.requiresMigration(key));
    }

    @Test public void unrelatedSettingsAreNotMigrationEvidence() {
        assertFalse(KanataP7OrdinaryPreferenceKeys.requiresMigration("my_theme_settings"));
        assertFalse(KanataP7OrdinaryPreferenceKeys.requiresMigration("my_notification_settings"));
        assertFalse(KanataP7OrdinaryPreferenceKeys.requiresMigration("my_password_vault_encrypted_other"));
    }
}
