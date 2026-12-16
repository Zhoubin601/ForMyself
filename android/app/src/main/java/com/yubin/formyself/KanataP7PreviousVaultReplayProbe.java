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
        byte[] utf8 = null, records = null, categories = null;
        try {
            utf8 = passwordBytes(password);
            var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
            var snapshot = prefs.getAll();
            records = decodedArrayDigest(snapshot.get(RECORDS), utf8, false);
            categories = decodedArrayDigest(snapshot.get(CATEGORIES), utf8, true);
            return records != null && categories != null;
        } catch (Exception refused) {
            return false;
        } finally {
            clear(utf8, records, categories);
        }
    }

    /**
     * Used only while the native caller has authenticated the old credential binding
     * under the control lock. Content equality does not authenticate CBC ciphertext.
     */
    static boolean sameCandidateContents(Context context, char[] previousPassword, char[] targetPassword,
            String targetRecords, String targetCategories) {
        if (context == null || previousPassword == null || targetPassword == null
                || previousPassword.length == 0 || previousPassword.length > 1024
                || targetPassword.length == 0 || targetPassword.length > 1024
                || context.isDeviceProtectedStorage()
                || !KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(BuildConfig.DEBUG,
                    BuildConfig.KANATA_P7_SYNTHETIC, BuildConfig.KANATA_M2_SYNTHETIC, context.getPackageName())
                || !KanataP7PreviousReplayDatabaseVerifier.writersFenced()) return false;
        byte[] previousKey = null, targetKey = null, r1 = null, r2 = null, c1 = null, c2 = null;
        try {
            previousKey = passwordBytes(previousPassword);
            targetKey = passwordBytes(targetPassword);
            var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
            var snapshot = prefs.getAll();
            Object previousRecords = snapshot.get(RECORDS);
            Object previousCategories = snapshot.get(CATEGORIES);
            if (!(previousRecords instanceof String oldRecords) || !(previousCategories instanceof String oldCategories)
                    || oldRecords.length() > 60 * 1024 || oldCategories.length() > 60 * 1024
                    || targetRecords == null || targetCategories == null || targetRecords.equals(previousRecords)
                    || targetCategories.equals(previousCategories)) return false;
            r1 = decodedArrayDigest(previousRecords, previousKey, false);
            r2 = decodedArrayDigest(targetRecords, targetKey, false);
            c1 = decodedArrayDigest(previousCategories, previousKey, true);
            c2 = decodedArrayDigest(targetCategories, targetKey, true);
            return r1 != null && r2 != null && c1 != null && c2 != null
                    && MessageDigest.isEqual(r1, r2) && MessageDigest.isEqual(c1, c2);
        } catch (Exception refused) {
            return false;
        } finally {
            clear(previousKey, targetKey, r1, r2, c1, c2);
        }
    }

    private static byte[] passwordBytes(char[] password) throws Exception {
        var buffer = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(password));
        try {
            byte[] result = new byte[buffer.remaining()];
            buffer.get(result);
            return result;
        } finally {
            if (buffer.hasArray()) Arrays.fill(buffer.array(), (byte) 0);
        }
    }

    private static void clear(byte[]... buffers) {
        for (byte[] buffer : buffers) if (buffer != null) Arrays.fill(buffer, (byte) 0);
    }

    private static byte[] decodedArrayDigest(Object value, byte[] password, boolean categories) throws Exception {
        // No authority over missing slots. Scope this closeout route to populated paired state.
        if (!(value instanceof String encoded) || encoded.isEmpty() || encoded.length() > MAX_SYNTHETIC_SLOT_BASE64) return null;
        byte[] bytes = Base64.decode(encoded, Base64.NO_WRAP);
        byte[] material = new byte[48], prior = new byte[0], plaintext = null;
        try {
            if (bytes.length < 32 || (bytes.length - 16) % 16 != 0 || !Base64.encodeToString(bytes, Base64.NO_WRAP).equals(encoded)) return null;
            for (int i = 0; i < SALTED.length; i++) if (bytes[i] != SALTED[i]) return null;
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
            if (!(parser.nextValue() instanceof JSONArray items) || parser.nextClean() != 0) return null;
            for (int i = 0; i < items.length(); i++) {
                Object item = items.get(i);
                if (categories ? !(item instanceof String) : !(item instanceof org.json.JSONObject)) return null;
            }
            return MessageDigest.getInstance("SHA-256").digest(plaintext);
        } finally {
            Arrays.fill(bytes, (byte) 0);
            Arrays.fill(material, (byte) 0);
            Arrays.fill(prior, (byte) 0);
            if (plaintext != null) Arrays.fill(plaintext, (byte) 0);
        }
    }
}
