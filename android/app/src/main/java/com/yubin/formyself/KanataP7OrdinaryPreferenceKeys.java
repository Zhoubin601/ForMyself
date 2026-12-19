package com.yubin.formyself;

/** Presence-only inventory for the ordinary fresh-only policy. No preference values are needed. */
final class KanataP7OrdinaryPreferenceKeys {
    private KanataP7OrdinaryPreferenceKeys() {}

    // Keep aligned with src/platform/storage/keys.js. Rotation target slots and the
    // recovery journal are handled by the enclosing strict recovery scan.
    static boolean requiresMigration(String name) {
        return switch (name) {
            case "my_master_password", "my_master_password_verifier_v1",
                 "my_master_password_biometric_binding_v1",
                 "my_password_manager_data", "my_password_vault_encrypted",
                 "my_password_vault_categories_encrypted", "my_chat_recovery_encrypted_v1",
                 "my_kanata_legacy_cleanup_v1" -> true;
            default -> false;
        };
    }
}
