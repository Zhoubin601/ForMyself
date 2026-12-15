package com.yubin.formyself;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Looper;
import java.io.File;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/** Internal P7 synthetic-only promotion of fixed persisted credential slots. Not a bridge. */
final class KanataP7DecidedPreferencePromotion {
    private static final String AUTH = "my_master_password_verifier_v1";
    private static final String AUTH_TARGET = "my_master_password_verifier_target_v1";
    private static final String VAULT = "my_password_vault_encrypted";
    private static final String VAULT_TARGET = "my_password_vault_encrypted_target_v1";
    private static final String CATEGORIES = "my_password_vault_categories_encrypted";
    private static final String CATEGORIES_TARGET = "my_password_vault_categories_target_v1";

    private KanataP7DecidedPreferencePromotion() {}

    /**
     * Only a native worker with the pinned recovery capability and target password may replay.
     * This is not a credential prompt or owner-session issuer. It records neither participant
     * completion nor biometric cleanup. The existing
     * blocked HEAD must remain active throughout; a successful write is not app admission.
     */
    static void replay(Context context, File root, SharedPreferences prefs,
            KanataDurableTxControl.RecoveryCapability capability, long sequence, String recordDigest,
            KanataDurableTxControl.KeyBackend keys, char[] targetPassword) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper() || context == null || context.isDeviceProtectedStorage() || !KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(
                BuildConfig.DEBUG, BuildConfig.KANATA_P7_SYNTHETIC, BuildConfig.KANATA_M2_SYNTHETIC,
                context.getPackageName())) throw refused();
        try (var lock = KanataDurableTxControl.acquireControlLock(root)) {
            // The nested authenticated reader re-enters the same stable lock; no unlocked read/commit window.
            var receipt = KanataDurableTxControl.readP7DecidedJsRotationDigests(
                    context, root, capability, sequence, recordDigest, keys);
            String currentAuth = prefs.getString(AUTH, null);
            String currentVault = prefs.getString(VAULT, null);
            String currentCats = prefs.getString(CATEGORIES, null);
            String stagedAuth = prefs.getString(AUTH_TARGET, null);
            String stagedVault = prefs.getString(VAULT_TARGET, null);
            String stagedCats = prefs.getString(CATEGORIES_TARGET, null);

            String auth = stagedAuth == null
                    ? canonicalAuth(currentAuth, null) : canonicalAuth(stagedAuth, receipt.getString("txnId"));
            boolean hasVaultStage = stagedVault != null || stagedCats != null;
            String vault = hasVaultStage ? stagedVault : currentVault;
            String cats = hasVaultStage ? stagedCats : currentCats;
            if (!hash(auth).equals(receipt.getString("authTargetDigest"))
                    || vault == null || vault.isEmpty() || cats == null || cats.isEmpty()
                    || !hash(vault + "\0" + cats).equals(receipt.getString("vaultTargetDigest"))) throw refused();

            // Verify only the canonical Auth bytes already bound to the durable decision.
            if (!KanataP7PersistedAuthProbe.verifyValue(auth, targetPassword)) throw refused();

            // A retry after promotion keeps the exact value, without rewriting or deleting staging.
            if (auth.equals(currentAuth) && vault.equals(currentVault) && cats.equals(currentCats)) return;
            if (!prefs.edit().putString(AUTH, auth).putString(VAULT, vault).putString(CATEGORIES, cats).commit()
                    || !auth.equals(prefs.getString(AUTH, null)) || !vault.equals(prefs.getString(VAULT, null))
                    || !cats.equals(prefs.getString(CATEGORIES, null))) throw refused();
        }
    }

    private static String canonicalAuth(String raw, String txnId) throws Exception {
        if (raw == null || raw.length() > 512) throw refused();
        JSONObject value = new JSONObject(raw);
        Object salt = value.opt("salt");
        Object verifier = value.opt("verifier");
        if (value.length() != (txnId == null ? 5 : 6)
                || !Integer.valueOf(1).equals(value.opt("version"))
                || !Integer.valueOf(210000).equals(value.opt("iterations"))
                || !"PBKDF2-HMAC-SHA256".equals(value.opt("algorithm"))
                || (txnId != null && !txnId.equals(value.opt("transactionId")))
                || !(salt instanceof String) || !((String) salt).matches("[a-f0-9]{32}")
                || !(verifier instanceof String) || !((String) verifier).matches("[a-f0-9]{64}")) throw refused();
        return new JSONObject().put("version", 1).put("algorithm", "PBKDF2-HMAC-SHA256")
                .put("iterations", 210000).put("salt", salt).put("verifier", verifier).toString();
    }

    private static String hash(String value) throws Exception {
        return KanataDurableTxControl.sha256Hex(value.getBytes(StandardCharsets.UTF_8));
    }

    private static IllegalStateException refused() {
        return new IllegalStateException("P7_DECIDED_PREFERENCE_PROMOTION_REFUSED");
    }
}
