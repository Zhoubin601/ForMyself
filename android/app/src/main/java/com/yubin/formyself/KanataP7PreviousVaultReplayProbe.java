package com.yubin.formyself;

import android.content.Context;
import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONTokener;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Read-only compatibility reader for already persisted CryptoJS/OpenSSL vault slots.
 * Call only on the isolated P7 replay path with an authenticated digest and blocked writers.
 * Never writes CBC ciphertext or treats its decryption alone as authentication.
 */
final class KanataP7PreviousVaultReplayProbe {
    private static final String RECORDS = "my_password_vault_encrypted";
    private static final String CATEGORIES = "my_password_vault_categories_encrypted";
    private static final byte[] SALTED = "Salted__".getBytes(StandardCharsets.US_ASCII);
    private static final int MAX_SYNTHETIC_SLOT_BASE64 = 16 * 1024 * 1024;

    private KanataP7PreviousVaultReplayProbe() {}

    static boolean decryptsExistingSlots(Context context, char[] password) {
        if (context == null || password == null || password.length == 0 || password.length > 1024
                || context.isDeviceProtectedStorage()
                || !KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(BuildConfig.DEBUG,
                        BuildConfig.KANATA_P7_SYNTHETIC, BuildConfig.KANATA_M2_SYNTHETIC, context.getPackageName())
                || !KanataP7PreviousReplayDatabaseVerifier.writersFenced()) return false;
        byte[] utf8 = null;
        try {
            var buffer = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(password));
            try {
                utf8 = new byte[buffer.remaining()];
                buffer.get(utf8);
            } finally {
                if (buffer.hasArray()) Arrays.fill(buffer.array(), (byte) 0);
            }
            var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
            var snapshot = prefs.getAll();
            return decodesArray(snapshot.get(RECORDS), utf8, false)
                    && decodesArray(snapshot.get(CATEGORIES), utf8, true);
        } catch (Exception refused) {
            return false;
        } finally {
            if (utf8 != null) Arrays.fill(utf8, (byte) 0);
        }
    }

    private static boolean decodesArray(Object value, byte[] password, boolean categories) throws Exception {
        // No authority over missing slots. Scope this closeout route to populated paired state.
        if (!(value instanceof String encoded) || encoded.isEmpty() || encoded.length() > MAX_SYNTHETIC_SLOT_BASE64) return false;
        byte[] bytes = Base64.decode(encoded, Base64.NO_WRAP);
        byte[] material = new byte[48], prior = new byte[0], plaintext = null;
        try {
            if (bytes.length < 32 || (bytes.length - 16) % 16 != 0 || !Base64.encodeToString(bytes, Base64.NO_WRAP).equals(encoded)) return false;
            for (int i = 0; i < SALTED.length; i++) if (bytes[i] != SALTED[i]) return false;
            // CryptoJS passphrase encoding uses EVP_BytesToKey MD5 for existing data only.
            var digest = MessageDigest.getInstance("MD5");
            for (int i = 0; i < material.length; i += 16) {
                digest.update(prior);
                digest.update(password);
                digest.update(bytes, 8, 8);
                Arrays.fill(prior, (byte) 0);
                prior = digest.digest();
                System.arraycopy(prior, 0, material, i, 16);
            }
            var cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(material, 0, 32, "AES"), new IvParameterSpec(material, 32, 16));
            plaintext = cipher.doFinal(bytes, 16, bytes.length - 16);
            var parser = new JSONTokener(StandardCharsets.UTF_8.newDecoder()
                    .decode(java.nio.ByteBuffer.wrap(plaintext)).toString());
            if (!(parser.nextValue() instanceof JSONArray items) || parser.nextClean() != 0) return false;
            for (int i = 0; i < items.length(); i++) {
                Object item = items.get(i);
                if (categories ? !(item instanceof String) : !(item instanceof org.json.JSONObject)) return false;
            }
            return true;
        } finally {
            Arrays.fill(bytes, (byte) 0);
            Arrays.fill(material, (byte) 0);
            Arrays.fill(prior, (byte) 0);
            if (plaintext != null) Arrays.fill(plaintext, (byte) 0);
        }
    }
}
