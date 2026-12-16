package com.yubin.formyself;

import android.content.Context;
import android.os.Looper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

/** P7 QA: binds the old persisted credential snapshot to one authenticated rotation head.
 * Must be read under the durable control lock after both writers drain. This is not a vault
 * decryption proof or permission to finalize or reopen.
 */
final class KanataP7PreviousCredentialBinding {
    private static final String AUTH = "my_master_password_verifier_v1";
    private static final String RECORDS = "my_password_vault_encrypted";
    private static final String CATEGORIES = "my_password_vault_categories_encrypted";
    private static final String[] TARGET_OR_LEGACY_KEYS = {
        "my_master_password", "my_master_password_verifier_target_v1", "my_master_password_rotation_tx_v1",
        "my_password_vault_encrypted_target_v1", "my_password_vault_categories_encrypted_target_v1",
        "my_password_vault"
    };

    private KanataP7PreviousCredentialBinding() {}

    static String capture(Context context, String installationId, String txnId) {
        if (context == null || context.isDeviceProtectedStorage()
                || Looper.myLooper() == Looper.getMainLooper()
                || !KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(BuildConfig.DEBUG,
                        BuildConfig.KANATA_P7_SYNTHETIC, BuildConfig.KANATA_M2_SYNTHETIC, context.getPackageName())) return null;
        try {
            var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
            return digest(installationId, txnId, prefs.getAll());
        } catch (Exception refused) {
            return null;
        }
    }

    private static String digest(String installationId, String txnId, Map<String, ?> values) throws Exception {
        for (String key : TARGET_OR_LEGACY_KEYS) if (values.containsKey(key)) return null;
        Object auth = values.get(AUTH);
        if (!(auth instanceof String verifier) || verifier.isEmpty() || verifier.length() > 256) return null;
        MessageDigest result = MessageDigest.getInstance("SHA-256");
        field(result, "kanata-p7-old-credential-at-gate-v1");
        field(result, installationId);
        field(result, txnId);
        field(result, verifier);
        for (String key : new String[] { RECORDS, CATEGORIES }) {
            if (!values.containsKey(key)) {
                result.update((byte) 0);
                continue;
            }
            Object value = values.get(key);
            if (!(value instanceof String ciphertext) || ciphertext.isEmpty()) return null;
            result.update((byte) 1);
            field(result, ciphertext);
        }
        return KanataDurableTxControl.sha256Hex(result.digest());
    }

    private static void field(MessageDigest digest, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        try {
            int len = bytes.length;
            digest.update((byte) (len >>> 24));
            digest.update((byte) (len >>> 16));
            digest.update((byte) (len >>> 8));
            digest.update((byte) len);
            digest.update(bytes);
        } finally {
            java.util.Arrays.fill(bytes, (byte) 0);
        }
    }
}
