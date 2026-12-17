package com.yubin.formyself;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import static org.junit.Assert.*;

/** Instrumentation-only persisted fixture for the current legacy vault encoding. */
final class KanataP7TestPreviousVault {
    private static final String RECORDS = "my_password_vault_encrypted";
    private static final String CATEGORIES = "my_password_vault_categories_encrypted";
    private static final String TARGET_RECORDS = "my_password_vault_encrypted_target_v1";
    private static final String TARGET_CATEGORIES = "my_password_vault_categories_encrypted_target_v1";
    private static final String EMPTY_INSTALL_CATEGORIES = "[\"社交\",\"工作\",\"学习\",\"财务\",\"购物\",\"娱乐\",\"未分类\"]";
    static final String SAMPLE_RECORD = "[{\"id\":\"p7-previous-vault\",\"appName\":\"synthetic\","
            + "\"account\":\"test-only\",\"password\":\"synthetic-fixture\",\"category\":\"synthetic\","
            + "\"favorite\":false,\"extraFields\":[]}]";
    static final String SAMPLE_CATEGORIES = "[\"synthetic\",\"未分类\"]";
    private static final byte[] MAGIC = "Salted__".getBytes(StandardCharsets.US_ASCII);
    record Binding(String records, String categories) {}

    private static SharedPreferences prefs(Context context) {
        assertEquals("com.yubin.formyself.p7qa", context.getPackageName());
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        return context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
    }

    /**
     * Establish a genuinely absent pair in an owned fresh .p7qa fixture before
     * taking a GATE offer. The first unlock may write only default categories;
     * it is not already the absent-vault scenario and may not be promoted.
     */
    static String establishAbsentPair(Context context, File root, String password) throws Exception {
        var store = prefs(context);
        var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        var faults = KanataDurableTxControl.FaultInjector.NONE;
        char[] current = password.toCharArray();
        try (var admitted = KanataDurableWriterCoordinator.acquireCredentialLease(context, root, "p7-qa-absent-vault-fixture")) {
            var before = KanataDurableTxControl.probe(context, root, keys, faults);
            assertTrue(before.initialized);
            assertFalse(before.blocked);
            assertEquals("READY", before.recoveryAction);
            assertEquals(KanataDurableTxControl.STATE_FINALIZED, before.headRecord.state);
            assertTrue(KanataP7PersistedAuthProbe.verifyPersisted(context, current));
            assertNoTargets(store);
            assertFalse(store.contains("my_password_vault"));
            requireFreshSlot(store, RECORDS, password, "[]");
            requireFreshSlot(store, CATEGORIES, password, EMPTY_INSTALL_CATEGORIES);
            boolean recordsPresent = store.contains(RECORDS);
            boolean categoriesPresent = store.contains(CATEGORIES);
            assertTrue(store.edit().remove(RECORDS).remove(CATEGORIES).commit());
            assertFalse(store.contains(RECORDS) || store.contains(CATEGORIES));
            assertTrue(KanataP7PersistedAuthProbe.verifyPersisted(context, current));
            var stillReady = KanataDurableTxControl.probe(context, root, keys, faults);
            new KanataDurableTxControl.RotationHeadBinding(before.headRecord).requireMatch(stillReady.headRecord);
            assertEquals("READY", stillReady.recoveryAction);
            return recordsPresent ? (categoriesPresent ? "PAIRED_DEFAULTS" : "RECORD_DEFAULT_ONLY")
                    : (categoriesPresent ? "CATEGORY_DEFAULT_ONLY" : "NEITHER");
        } finally {
            java.util.Arrays.fill(current, '\0');
        }
    }

    static Binding seed(Context context, File root, String password) throws Exception {
        var store = prefs(context);
        try (var admitted = KanataDurableWriterCoordinator.acquireCredentialLease(context, root, "p7-qa-seed-vault")) {
            assertNoTargets(store);
            requireFreshSlot(store, RECORDS, password, "[]");
            // First-launch Vault initialization can persist the built-in category list even with no records.
            requireFreshSlot(store, CATEGORIES, password, EMPTY_INSTALL_CATEGORIES);
            String records = wrap(SAMPLE_RECORD, password);
            String categories = wrap(SAMPLE_CATEGORIES, password);
            assertTrue(store.edit().putString(RECORDS, records).putString(CATEGORIES, categories).commit());
            var expected = new Binding(KanataDurableTxControl.sha256Hex(records.getBytes(StandardCharsets.UTF_8)),
                    KanataDurableTxControl.sha256Hex(categories.getBytes(StandardCharsets.UTF_8)));
            verify(context, password, expected);
            return expected;
        }
    }

    static void verify(Context context, String password, Binding expected) throws Exception {
        var store = prefs(context);
        var records = store.getString(RECORDS, null);
        var categories = store.getString(CATEGORIES, null);
        assertNotNull(records);
        assertNotNull(categories);
        assertEquals(expected.records(), KanataDurableTxControl.sha256Hex(records.getBytes(StandardCharsets.UTF_8)));
        assertEquals(expected.categories(), KanataDurableTxControl.sha256Hex(categories.getBytes(StandardCharsets.UTF_8)));
        assertEquals(SAMPLE_RECORD, unwrap(records, password));
        assertEquals(SAMPLE_CATEGORIES, unwrap(categories, password));
        assertNoTargets(store);
    }

    private static void assertNoTargets(SharedPreferences store) {
        assertFalse("Refusing preexisting rotation target", store.contains(TARGET_RECORDS) || store.contains(TARGET_CATEGORIES));
    }

    private static void requireFreshSlot(SharedPreferences store, String key, String password, String expected) {
        if (!store.contains(key)) return;
        boolean pristine;
        try {
            String value = store.getString(key, null);
            pristine = value != null && expected.equals(unwrap(value, password));
        } catch (Exception | AssertionError e) {
            pristine = false;
        }
        assertTrue(key.equals(RECORDS) ? "Unexpected initial Vault records" : "Unexpected initial Vault categories", pristine);
    }

    // The fixture binding is only evidence to the test; never used as a durable transaction receipt.
    static void writeBinding(DataOutputStream out, Binding binding) throws Exception {
        out.writeUTF(binding.records());
        out.writeUTF(binding.categories());
    }

    static Binding readBinding(DataInputStream in) throws Exception {
        var result = new Binding(in.readUTF(), in.readUTF());
        assertTrue(result.records().matches("[a-f0-9]{64}") && result.categories().matches("[a-f0-9]{64}"));
        return result;
    }

    static String wrap(String value, String password) throws Exception {
        byte[] salt = new byte[8];
        new SecureRandom().nextBytes(salt);
        byte[] ciphertext = cipher(Cipher.ENCRYPT_MODE, password, salt).doFinal(value.getBytes(StandardCharsets.UTF_8));
        byte[] bytes = Arrays.copyOf(MAGIC, 16 + ciphertext.length);
        System.arraycopy(salt, 0, bytes, 8, 8);
        System.arraycopy(ciphertext, 0, bytes, 16, ciphertext.length);
        return Base64.encodeToString(bytes, Base64.NO_WRAP);
    }

    static String unwrap(String value, String password) throws Exception {
        var bytes = Base64.decode(value, Base64.NO_WRAP);
        assertTrue(bytes.length > 16);
        assertArrayEquals(MAGIC, Arrays.copyOf(bytes, 8));
        return new String(cipher(Cipher.DECRYPT_MODE, password, Arrays.copyOfRange(bytes, 8, 16))
                .doFinal(bytes, 16, bytes.length - 16), StandardCharsets.UTF_8);
    }

    // Test-only compatibility with CryptoJS passphrase AES/OpenSSL EVP_BytesToKey (MD5).
    private static Cipher cipher(int mode, String password, byte[] salt) throws Exception {
        var digest = MessageDigest.getInstance("MD5");
        byte[] input = password.getBytes(StandardCharsets.UTF_8);
        byte[] material = new byte[48], previous = new byte[0];
        try {
            for (int offset = 0; offset < material.length; offset += 16) {
                digest.update(previous);
                digest.update(input);
                digest.update(salt);
                Arrays.fill(previous, (byte) 0);
                previous = digest.digest();
                System.arraycopy(previous, 0, material, offset, 16);
            }
            Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(mode, new SecretKeySpec(material, 0, 32, "AES"), new IvParameterSpec(material, 32, 16));
            return cipher;
        } finally {
            Arrays.fill(input, (byte) 0);
            Arrays.fill(material, (byte) 0);
            Arrays.fill(previous, (byte) 0);
        }
    }
}
