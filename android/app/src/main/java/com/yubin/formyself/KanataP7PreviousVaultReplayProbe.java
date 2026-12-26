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

/** Compatibility reader and unpublished candidate builder for existing CryptoJS/OpenSSL vault slots.
 * Call only on the isolated P7 replay path with an authenticated digest and blocked writers.
 * Never writes live preferences or treats CBC decryption alone as authentication.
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
                || !KanataP7NativeChatPlugin.nativeRotationIdentity(context)
                || !KanataP7PreviousReplayDatabaseVerifier.writersFenced()) return false;
        return decryptsExistingSlotsFenced(context, password);
    }

    static boolean decryptsOrdinaryRehearsalSlots(Context context, Context testAssets, char[] password) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, testAssets);
        return context != null && !context.isDeviceProtectedStorage() && password != null && password.length > 0
                && password.length <= 1024 && KanataP7PreviousReplayDatabaseVerifier.writersFenced()
                && decryptsExistingSlotsFenced(context, password);
    }

    /**
     * Same captured Auth + Vault bytes are checked under the caller's durable
     * lock. Never authenticate a different getAll() sample from the one selected
     * by the decision record. A fence is still required; this is not authority.
     */
    static boolean verifiesOrdinaryCredentialSnapshot(Context context, Context testAssets,
            char[] password, java.util.Map<String, ?> snapshot) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, testAssets);
        if (context.isDeviceProtectedStorage() || android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
                || !KanataP7PreviousReplayDatabaseVerifier.writersFenced()
                || snapshot == null) return false;
        var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
        if (!sameCredentialSlots(snapshot, prefs.getAll())
                || !KanataP7PersistedAuthProbe.verifyValue(KanataP7PersistedAuthProbe.stableSlotFromSnapshot(snapshot), password)
                || !decryptsSnapshot(snapshot, password)) return false;
        return KanataP7PreviousReplayDatabaseVerifier.writersFenced()
                && sameCredentialSlots(snapshot, prefs.getAll());
    }

    static boolean sameCredentialSlots(java.util.Map<String, ?> captured, java.util.Map<String, ?> current) {
        String auth = KanataP7PersistedAuthProbe.stableSlotFromSnapshot(captured);
        return KanataP7PersistedAuthProbe.isCanonicalNativeVerifier(auth)
                && auth.equals(KanataP7PersistedAuthProbe.stableSlotFromSnapshot(current))
                && sameVaultSlots(captured, current);
    }

    private static boolean decryptsExistingSlotsFenced(Context context, char[] password) {
        try {
            var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
            return decryptsSnapshot(prefs.getAll(), password);
        } catch (Exception refused) { return false; }
    }

    private static boolean decryptsSnapshot(java.util.Map<String, ?> snapshot, char[] password) {
        byte[] utf8 = null, records = null, categories = null;
        try {
            utf8 = passwordBytes(password);
            var layout = persistedLayout(snapshot);
            if (layout == KanataP7RotationVaultLayout.Layout.ABSENT) return true;
            if (layout != KanataP7RotationVaultLayout.Layout.POPULATED
                    && layout != KanataP7RotationVaultLayout.Layout.CATEGORY_ONLY) return false;
            categories = decodedArrayDigest(snapshot.get(CATEGORIES), utf8, true);
            if (layout == KanataP7RotationVaultLayout.Layout.CATEGORY_ONLY) return categories != null;
            records = decodedArrayDigest(snapshot.get(RECORDS), utf8, false);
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
                || !KanataP7NativeChatPlugin.nativeRotationIdentity(context)
                || !KanataP7PreviousReplayDatabaseVerifier.writersFenced()) return false;
        return sameCandidateContentsFenced(context, previousPassword, targetPassword, targetRecords, targetCategories);
    }

    static boolean sameOrdinaryRehearsalContents(Context context, Context testAssets, char[] previousPassword,
            char[] targetPassword, String targetRecords, String targetCategories) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, testAssets);
        return KanataP7PreviousReplayDatabaseVerifier.writersFenced()
                && sameCandidateContentsFenced(context, previousPassword, targetPassword, targetRecords, targetCategories);
    }

    private static boolean sameCandidateContentsFenced(Context context, char[] previousPassword, char[] targetPassword,
            String targetRecords, String targetCategories) {
        byte[] previousKey = null, targetKey = null, r1 = null, r2 = null, c1 = null, c2 = null;
        try {
            previousKey = passwordBytes(previousPassword);
            targetKey = passwordBytes(targetPassword);
            var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
            var snapshot = prefs.getAll();
            var layout = persistedLayout(snapshot);
            int candidateVersion = KanataP7RotationVaultLayout.candidateVersion(targetRecords, targetCategories);
            if (!KanataP7RotationVaultLayout.isSameLayout(layout, candidateVersion)) return false;
            if (layout == KanataP7RotationVaultLayout.Layout.ABSENT) return true;
            Object previousRecords = snapshot.get(RECORDS);
            Object previousCategories = snapshot.get(CATEGORIES);
            if (!(previousCategories instanceof String oldCategories)
                    || oldCategories.length() > 60 * 1024 || targetCategories == null
                    || targetCategories.equals(previousCategories)) return false;
            c1 = decodedArrayDigest(previousCategories, previousKey, true);
            c2 = decodedArrayDigest(targetCategories, targetKey, true);
            if (c1 == null || c2 == null || !MessageDigest.isEqual(c1, c2)) return false;
            // The absent records slot is authenticated by the old credential digest
            // and may not be materialized even as an encrypted empty list.
            if (layout == KanataP7RotationVaultLayout.Layout.CATEGORY_ONLY) return true;
            if (!(previousRecords instanceof String oldRecords) || oldRecords.length() > 60 * 1024
                    || targetRecords == null || targetRecords.equals(previousRecords)) return false;
            r1 = decodedArrayDigest(previousRecords, previousKey, false);
            r2 = decodedArrayDigest(targetRecords, targetKey, false);
            return r1 != null && r2 != null && MessageDigest.isEqual(r1, r2);
        } catch (Exception refused) {
            return false;
        } finally {
            clear(previousKey, targetKey, r1, r2, c1, c2);
        }
    }

    private static KanataP7RotationVaultLayout.Layout persistedLayout(java.util.Map<String, ?> values) {
        return KanataP7RotationVaultLayout.persisted(values.containsKey(RECORDS), values.get(RECORDS),
                values.containsKey(CATEGORIES), values.get(CATEGORIES));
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

    /** The two encrypted compatibility slots. Never plaintext and never preference writes. */
    record EncryptedCandidate(String records, String categories) {}

    /**
     * Re-encode the existing authenticated previous slots with fresh salts for
     * the unpublished AEAD candidate. The durable caller checks the old
     * credential digest under its control lock before and after this method.
     */
    static EncryptedCandidate rewrapVerifiedSlots(Context context, char[] oldPassword, char[] nextPassword,
            KanataP7PersistedAuthProbe.VerifiedSlotObservation oldAuth) throws Exception {
        if (context == null || context.isDeviceProtectedStorage() || oldAuth == null || !oldAuth.stillCurrentFor(context)
                || !KanataP7NativeChatPlugin.nativeRotationIdentity(context)
                || !KanataP7PreviousReplayDatabaseVerifier.writersFenced()) {
            throw new java.io.IOException("P7_CANDIDATE_VAULT_UNAVAILABLE");
        }
        return rewrapVerifiedSlotsFenced(context, oldPassword, nextPassword, oldAuth);
    }

    static EncryptedCandidate rewrapOrdinaryRehearsalSlots(Context context, Context testAssets,
            char[] oldPassword, char[] nextPassword, KanataP7PersistedAuthProbe.VerifiedSlotObservation oldAuth) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, testAssets);
        if (context.isDeviceProtectedStorage() || oldAuth == null || !oldAuth.stillCurrentFor(context)
                || !KanataP7PreviousReplayDatabaseVerifier.writersFenced()) throw new java.io.IOException("P7_CANDIDATE_VAULT_UNAVAILABLE");
        return rewrapVerifiedSlotsFenced(context, oldPassword, nextPassword, oldAuth);
    }

    private static EncryptedCandidate rewrapVerifiedSlotsFenced(Context context, char[] oldPassword, char[] nextPassword,
            KanataP7PersistedAuthProbe.VerifiedSlotObservation oldAuth) throws Exception {
        byte[] previous = null, target = null;
        try {
            previous = passwordBytes(oldPassword);
            target = passwordBytes(nextPassword);
            var preferences = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,
                    Context.MODE_PRIVATE);
            var slots = preferences.getAll();
            if (!oldAuth.matchesSnapshotFor(context, slots)) {
                throw new java.io.IOException("P7_CANDIDATE_VAULT_UNAVAILABLE");
            }
            var layout = persistedLayout(slots);
            String records;
            String categories;
            if (layout == KanataP7RotationVaultLayout.Layout.ABSENT) {
                records = null;
                categories = null;
            } else if (layout == KanataP7RotationVaultLayout.Layout.POPULATED
                    || layout == KanataP7RotationVaultLayout.Layout.CATEGORY_ONLY) {
                records = layout == KanataP7RotationVaultLayout.Layout.CATEGORY_ONLY ? null
                        : rewrapSlot(slots.get(RECORDS), previous, target);
                categories = rewrapSlot(slots.get(CATEGORIES), previous, target);
            } else {
                throw new java.io.IOException("P7_CANDIDATE_VAULT_SLOT_INVALID");
            }
            // The credential proof covers Auth, not mutable vault values. Re-read both
            // slots together after rewrapping; neither a layout match nor a current
            // Auth observation alone proves that these are still the selected bytes.
            var currentSlots = preferences.getAll();
            if (!KanataP7PreviousReplayDatabaseVerifier.writersFenced()
                    || !oldAuth.matchesSnapshotFor(context, currentSlots)
                    || !sameVaultSlots(slots, currentSlots)) {
                throw new java.io.IOException("P7_CANDIDATE_VAULT_UNAVAILABLE");
            }
            return new EncryptedCandidate(records, categories);
        } finally {
            clear(previous, target);
        }
    }

    static boolean sameVaultSlots(java.util.Map<String, ?> captured, java.util.Map<String, ?> current) {
        if (captured == null || current == null) return false;
        var layout = persistedLayout(captured);
        return layout != KanataP7RotationVaultLayout.Layout.INVALID && layout == persistedLayout(current)
                && java.util.Objects.equals(captured.get(RECORDS), current.get(RECORDS))
                && java.util.Objects.equals(captured.get(CATEGORIES), current.get(CATEGORIES));
    }

    // Product Vault keeps the existing two-slot format so password rotation
    // sees exactly the same data. Only the authenticated, fenced product
    // session may call these helpers; no renderer receives plaintext.
    record ProductSlots(String records,String categories) {
        boolean matches(java.util.Map<String,?> slots){
            return java.util.Objects.equals(records,slots.get(RECORDS))
                    && java.util.Objects.equals(categories,slots.get(CATEGORIES))
                    && persistedLayout(slots)!=KanataP7RotationVaultLayout.Layout.INVALID;
        }
    }
    static ProductSlots productSlots(java.util.Map<String,?> slots)throws Exception{
        if(persistedLayout(slots)==KanataP7RotationVaultLayout.Layout.INVALID)
            throw new java.io.IOException("P7_PRODUCT_VAULT_LAYOUT");
        return new ProductSlots((String)slots.get(RECORDS),(String)slots.get(CATEGORIES));
    }
    static byte[] productPlain(ProductSlots slots,char[] password)throws Exception{
        byte[] key=null,records=null,categories=null,plain=null;
        boolean transferred=false;
        try{
            key=passwordBytes(password);
            if(slots.records()!=null){records=decryptSlot(slots.records(),key);if(records==null)throw new java.io.IOException("P7_PRODUCT_VAULT_FRAME");}
            if(slots.categories()!=null){categories=decryptSlot(slots.categories(),key);if(categories==null)throw new java.io.IOException("P7_PRODUCT_VAULT_FRAME");}
            var r=records==null?new JSONArray():parseArray(records);
            var c=categories==null?new JSONArray(java.util.List.of("社交","工作","学习","财务","购物","娱乐","未分类")):parseArray(categories);
            plain=new org.json.JSONObject().put("records",r).put("categories",c).toString().getBytes(StandardCharsets.UTF_8);
            KanataP7NativeVaultSnapshot.validatePlain(plain);
            transferred=true;return plain;
        }finally{clear(key,records,categories);if(!transferred)clear(plain);}
    }
    private static JSONArray parseArray(byte[] plain)throws Exception{
        var parser=new JSONTokener(StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(plain)).toString());
        if(!(parser.nextValue() instanceof JSONArray array)||parser.nextClean()!=0)throw new java.io.IOException("P7_PRODUCT_VAULT_FRAME");
        return array;
    }
    static ProductSlots productSeal(byte[] plain,char[] password)throws Exception{
        KanataP7NativeVaultSnapshot.validatePlain(plain);
        var body=new org.json.JSONObject(StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(plain)).toString());
        byte[] key=null,records=null,categories=null;
        try{
            key=passwordBytes(password);
            records=body.getJSONArray("records").toString().getBytes(StandardCharsets.UTF_8);
            categories=body.getJSONArray("categories").toString().getBytes(StandardCharsets.UTF_8);
            return new ProductSlots(sealSlot(records,key),sealSlot(categories,key));
        }finally{clear(key,records,categories);}
    }
    static boolean commitProductSlots(Context context,ProductSlots prior,ProductSlots target){
        var prefs=context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,Context.MODE_PRIVATE);
        // Both ciphertexts are committed in one Android SharedPreferences
        // atomic image: never publish one slot or materialize a partial pair.
        return prior.matches(prefs.getAll())&&prefs.edit().putString(RECORDS,target.records())
                .putString(CATEGORIES,target.categories()).commit()&&target.matches(prefs.getAll());
    }
    private static String sealSlot(byte[] plain,byte[] key)throws Exception{
        byte[] material=null,ciphertext=null,framed=null,salt=new byte[8];
        try{
            new java.security.SecureRandom().nextBytes(salt);
            material=opensslMaterial(key,salt,0);
            var cipher=Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(material,0,32,"AES"),new IvParameterSpec(material,32,16));
            ciphertext=cipher.doFinal(plain);framed=new byte[16+ciphertext.length];
            System.arraycopy(SALTED,0,framed,0,8);System.arraycopy(salt,0,framed,8,8);
            System.arraycopy(ciphertext,0,framed,16,ciphertext.length);
            String result=Base64.encodeToString(framed,Base64.NO_WRAP);
            if(result.length()>60*1024)throw new java.io.IOException("P7_PRODUCT_VAULT_CAPACITY");
            return result;
        }finally{clear(material,ciphertext,framed,salt);}
    }

    private static String rewrapSlot(Object value, byte[] previous, byte[] target) throws Exception {
        if (!(value instanceof String encoded) || encoded.length() > 60 * 1024) {
            throw new java.io.IOException("P7_CANDIDATE_VAULT_SLOT_INVALID");
        }
        byte[] plain = null, material = null, ciphertext = null, framed = null, salt = new byte[8];
        try {
            plain = decryptSlot(encoded, previous);
            if (plain == null) throw new java.io.IOException("P7_CANDIDATE_VAULT_SLOT_INVALID");
            new java.security.SecureRandom().nextBytes(salt);
            material = opensslMaterial(target, salt, 0);
            var cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(material, 0, 32, "AES"),
                    new IvParameterSpec(material, 32, 16));
            ciphertext = cipher.doFinal(plain);
            framed = new byte[16 + ciphertext.length];
            System.arraycopy(SALTED, 0, framed, 0, 8);
            System.arraycopy(salt, 0, framed, 8, 8);
            System.arraycopy(ciphertext, 0, framed, 16, ciphertext.length);
            String result = Base64.encodeToString(framed, Base64.NO_WRAP);
            if (result.length() > 60 * 1024) throw new java.io.IOException("P7_CANDIDATE_VAULT_SLOT_INVALID");
            return result;
        } finally {
            clear(plain, material, ciphertext, framed, salt);
        }
    }

    private static byte[] decodedArrayDigest(Object value, byte[] password, boolean categories) throws Exception {
        byte[] plaintext = null;
        try {
            plaintext = decryptSlot(value, password);
            if (plaintext == null) return null;
            var parser = new JSONTokener(StandardCharsets.UTF_8.newDecoder()
                    .decode(java.nio.ByteBuffer.wrap(plaintext)).toString());
            if (!(parser.nextValue() instanceof JSONArray items) || parser.nextClean() != 0) return null;
            for (int i = 0; i < items.length(); i++) {
                Object item = items.get(i);
                if (categories ? !(item instanceof String) : !(item instanceof org.json.JSONObject)) return null;
            }
            return MessageDigest.getInstance("SHA-256").digest(plaintext);
        } finally {
            clear(plaintext);
        }
    }

    private static byte[] decryptSlot(Object value, byte[] password) throws Exception {
        if (!(value instanceof String encoded) || encoded.isEmpty() || encoded.length() > MAX_SYNTHETIC_SLOT_BASE64) return null;
        byte[] bytes = Base64.decode(encoded, Base64.NO_WRAP);
        byte[] material = null;
        try {
            if (bytes.length < 32 || (bytes.length - 16) % 16 != 0 || !Base64.encodeToString(bytes, Base64.NO_WRAP).equals(encoded)) return null;
            for (int i = 0; i < SALTED.length; i++) if (bytes[i] != SALTED[i]) return null;
            material = opensslMaterial(password, bytes, 8);
            var cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(material, 0, 32, "AES"),
                    new IvParameterSpec(material, 32, 16));
            return cipher.doFinal(bytes, 16, bytes.length - 16);
        } finally {
            clear(bytes, material);
        }
    }

    private static byte[] opensslMaterial(byte[] password, byte[] salt, int offset) throws Exception {
        byte[] material = new byte[48], prior = new byte[0];
        try {
            // Compatibility with the existing CryptoJS passphrase slot format only.
            var digest = MessageDigest.getInstance("MD5");
            for (int i = 0; i < material.length; i += 16) {
                digest.update(prior);
                digest.update(password);
                digest.update(salt, offset, 8);
                Arrays.fill(prior, (byte) 0);
                prior = digest.digest();
                System.arraycopy(prior, 0, material, i, 16);
            }
            return material;
        } catch (Exception failure) {
            clear(material);
            throw failure;
        } finally {
            clear(prior);
        }
    }
}
