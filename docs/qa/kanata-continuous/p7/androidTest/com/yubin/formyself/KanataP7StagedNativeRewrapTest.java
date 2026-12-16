package com.yubin.formyself;

import android.content.Context;
import android.util.AtomicFile;
import org.json.JSONObject;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

import static org.junit.Assert.*;
import static com.yubin.formyself.KanataDurableTxControl.*;

/** Native participant and durable head on a disposable root; never the live app authority. */
@RunWith(AndroidJUnit4.class)
public final class KanataP7StagedNativeRewrapTest {
    private enum Cut { NONE, BEFORE_HEAD_RENAME, AFTER_HEAD_DURABLE }

    @Test public void independentlyReopensDisposablePreviousAndRewrappedGenerations() throws Exception {
        exercise(Cut.NONE);
    }

    @Test public void failedHeadRenameKeepsPreviousOnDisk() throws Exception {
        exercise(Cut.BEFORE_HEAD_RENAME);
    }

    @Test public void lostResultAfterDurableHeadKeepsTargetOnDisk() throws Exception {
        exercise(Cut.AFTER_HEAD_DURABLE);
    }

    private static void exercise(Cut cut) throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        Context context = instrumentation.getTargetContext();
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        assertEquals("com.yubin.formyself.p7qa", context.getPackageName());
        assertEquals("com.yubin.formyself.p7qa.test", instrumentation.getContext().getPackageName());
        File authority = KanataDurableTxControl.defaultControlRoot(context);
        boolean authorityExisted = Files.exists(authority.toPath(), LinkOption.NOFOLLOW_LINKS);

        byte[] oldKek = new byte[32], newKek = new byte[32];
        byte[] sourceDek = null, confirmedDek = null;
        KanataP7FirstGenerationStage.Staged original = null;
        try {
            var random = new SecureRandom();
            random.nextBytes(oldKek);
            random.nextBytes(newKek);
            assertFalse(Arrays.equals(oldKek, newKek));
            original = KanataP7FirstGenerationStage.build(context, KanataKeyEnvelope.newHeader(), oldKek);
            var previous = original.registration;
            File root = original.root;
            assertNotEquals(authority.getCanonicalFile(), root.getCanonicalFile());
            File oldDb = KanataDurableTxControl.generationDbFile(root, previous.generationId);
            var oldEnvelope = new AtomicFile(KanataDurableTxControl.generationEnvelopeFile(root, previous.generationId));
            assertDataset(oldDb, oldEnvelope, oldKek, previous.datasetIdentity);

            String targetId = "gen-" + UUID.randomUUID();
            assertTrue(KanataDurableTxControl.generationDir(root, targetId).mkdirs());
            File targetDb = KanataDurableTxControl.generationDbFile(root, targetId);
            File targetEnvelopeFile = KanataDurableTxControl.generationEnvelopeFile(root, targetId);
            var targetEnvelope = new AtomicFile(targetEnvelopeFile);
            // The previous generation is sealed/offline, not a live database; do not copy a WAL database in use.
            Files.copy(oldDb.toPath(), targetDb.toPath());
            sourceDek = KanataKeyEnvelope.unwrap(oldKek, KanataKeyEnvelope.readHeader(oldEnvelope));
            confirmedDek = KanataKeyEnvelope.rewrap(targetEnvelope, KanataKeyEnvelope.newHeader(), sourceDek, newKek);
            assertTrue("Rewrap must preserve the database key", java.security.MessageDigest.isEqual(sourceDek, confirmedDek));

            assertDataset(targetDb, targetEnvelope, newKek, previous.datasetIdentity);
            assertDataset(oldDb, oldEnvelope, oldKek, previous.datasetIdentity);
            assertRejected(targetEnvelope, oldKek);
            assertRejected(oldEnvelope, newKek);
            String targetDbDigest = KanataDurableTxControl.sha256FileHex(targetDb);
            assertEquals(previous.dbSha256Hex, targetDbDigest);
            String targetEnvelopeDigest = KanataDurableTxControl.sha256FileHex(targetEnvelopeFile);
            assertNotEquals(previous.envelopeSha256Hex, targetEnvelopeDigest);

            // Verify both generations before any transition in the disposable root.
            var target = new KanataDurableTxControl.GenerationRegistration(targetId, false, "generations/" + targetId,
                targetDbDigest, targetEnvelopeDigest, previous.schemaFingerprint, previous.cipherProfile,
                previous.kekBindingDomain, previous.datasetIdentity, previous.totalBusinessRows, previous.tableCount);
            KanataDurableTxControl.sealGenerationDirectory(root, target, KanataDurableTxControl.FaultInjector.NONE);
            KanataDurableTxControl.verifyGenerationMaterialsOnDisk(root, previous);
            KanataDurableTxControl.verifyGenerationMaterialsOnDisk(root, target);
            if (cut != Cut.NONE) verifyDecisionAfterFault(context, root, previous, target, oldKek, newKek, cut);
            assertEquals(authorityExisted, Files.exists(authority.toPath(), LinkOption.NOFOLLOW_LINKS));
        } finally {
            Arrays.fill(oldKek, (byte) 0);
            Arrays.fill(newKek, (byte) 0);
            if (sourceDek != null) Arrays.fill(sourceDek, (byte) 0);
            if (confirmedDek != null) Arrays.fill(confirmedDek, (byte) 0);
            if (original != null) deleteOwnedStage(context, original.root);
        }
    }

    private static void verifyDecisionAfterFault(Context context, File root, GenerationRegistration previous,
            GenerationRegistration target, byte[] oldKek, byte[] newKek, Cut cut) throws Exception {
        var keys = AndroidKeyStoreBackend.INSTANCE;
        String alias = "kanata-p7-disposable-" + UUID.randomUUID();
        var prefs = context.getSharedPreferences(alias, Context.MODE_PRIVATE);
        String authKey = "my_master_password_verifier_v1";
        String vaultKey = "my_password_vault_encrypted";
        String catsKey = "my_password_vault_categories_encrypted";
        String stagedAuthKey = "my_master_password_verifier_target_v1";
        String stagedVaultKey = "my_password_vault_encrypted_target_v1";
        String stagedCatsKey = "my_password_vault_categories_target_v1";

        char[] targetPassword = "p7-synthetic-target-pass".toCharArray();
        char[] wrongPassword = "p7-synthetic-wrong-pass".toCharArray();
        try {
            var ready = initializeControlRoot(context, root, alias + "-mac", alias + "-aead",
                    previous.generationId, previous, keys, FaultInjector.NONE);
            assertEquals("READY", ready.recoveryAction);
            // Record the real P7 roster; this test does not impersonate Auth or Vault completion.
            List<String> participants = List.of("auth", "passwords", "kanata-sqlite");
            String owner = "p7-disposable-owner";
            String txn = "txn-" + UUID.randomUUID();
            var gate = compareAndSetTransition(context, root, txn, owner, 1L,
                    ready.headRecord.sequence, ready.headRecord.recordDigest, STATE_GATE, DIR_NONE,
                    false, "", previous, null, previous.generationId, target.envelopeSha256Hex,
                    "", "", ROTATION_TX_KIND, ROTATION_TX_SCOPE, participants, false, 0L, keys, FaultInjector.NONE);
            JSONObject verifier = fixtureVerifier(targetPassword);
            String targetAuth = verifier.toString();
            String vaultJson = "[{\"id\":\"p7-target-record\",\"appName\":\"Synthetic recovery\","
                    + "\"account\":\"fixture\",\"password\":\"synthetic-only\",\"category\":\"tests\","
                    + "\"favorite\":false,\"extraFields\":[]}]";
            String categoriesJson = "[\"tests\",\"未分类\"]";
            String targetVault = KanataP7TestPreviousVault.wrap(vaultJson, new String(targetPassword));
            String targetCats = KanataP7TestPreviousVault.wrap(categoriesJson, new String(targetPassword));
            String authDigest = sha256Hex(targetAuth.getBytes(StandardCharsets.UTF_8));
            String vaultDigest = sha256Hex((targetVault + "\0" + targetCats).getBytes(StandardCharsets.UTF_8));
            assertTrue(prefs.edit().putString(authKey, "fixture-old-auth").putString(vaultKey, "fixture-old-vault")
                    .putString(catsKey, "fixture-old-categories").putString("other", "untouched")
                    .putString(stagedAuthKey, verifier.put("transactionId", txn).toString())
                    .putString(stagedVaultKey, targetVault).putString(stagedCatsKey, targetCats).commit());
            var gateLease = issueRecoveryCapability(context, root, gate.txnId, "kanata-sqlite",
                    OP_EXCLUSIVE_TX_WRITE, previous.generationId, gate.ownerId, gate.epoch, 15000L, keys);
            var prepared = prepareP7RotationWithJsDigests(context, root, gateLease, gate.sequence,
                    gate.recordDigest, target, authDigest, vaultDigest, keys);
            assertEquals(STATE_PREPARED, prepared.state);
            assertEquals(previous.generationId, prepared.activeGenerationId);
            assertFalse(prepared.payloadId.isEmpty());
            assertFalse(prepared.preparedDigest.isEmpty());

            FaultInjector interruption = new FaultInjector() {
                @Override public void beforeRename(String label) throws IOException {
                    if (cut == Cut.BEFORE_HEAD_RENAME && "head".equals(label)) throw new IOException("synthetic cut");
                }
                @Override public void afterRenameBeforeReadback(String label) throws IOException {
                    if (cut == Cut.AFTER_HEAD_DURABLE && "head".equals(label)) throw new IOException("synthetic cut");
                }
            };
            assertEquals("IO_FAILED", assertThrows(TxControlException.class,
                    () -> advance(context, root, prepared, STATE_DECISION, DIR_TARGET, interruption)).code);

            // Simulate loss of the response. Reacquire the stable lock and reconstruct from authenticated disk bytes.
            var observed = probe(context, root, keys, FaultInjector.NONE);
            assertTrue(observed.blocked);
            assertEquals(participants, observed.headRecord.participants);
            boolean targetDecided = cut == Cut.AFTER_HEAD_DURABLE;
            var selected = targetDecided ? target : previous;
            assertEquals(selected.generationId, observed.headRecord.activeGenerationId);
            assertEquals(targetDecided ? "BLOCKED_REPLAY_TARGET" : "BLOCKED_ROLLBACK_PREPARED",
                    observed.recoveryAction);
            assertEquals(prepared.sequence + (targetDecided ? 1 : 0), observed.headRecord.sequence);
            var decision = targetDecided ? observed.headRecord
                    : advance(context, root, observed.headRecord, STATE_DECISION, DIR_PREVIOUS, FaultInjector.NONE);

            var lease = issueRecoveryCapability(context, root, decision.txnId, "kanata-sqlite",
                    OP_EXCLUSIVE_TX_WRITE, selected.generationId, decision.ownerId, decision.epoch, 15000L, keys);
            if (targetDecided) {
                var digests = readP7DecidedJsRotationDigests(
                        context, root, lease, decision.sequence, decision.recordDigest, keys);
                assertEquals(authDigest, digests.getString("authTargetDigest"));
                assertEquals(vaultDigest, digests.getString("vaultTargetDigest"));
                assertEquals(decision.recordDigest, digests.getString("recordDigest"));
                assertEquals(decision.preparedDigest, digests.getString("preparedDigest"));
            } else {
                assertEquals("P7_ROTATION_SUMMARY_HEAD_REFUSED", assertThrows(TxControlException.class,
                        () -> readP7DecidedJsRotationDigests(context, root, lease, decision.sequence,
                                decision.recordDigest, keys)).code);
            }

            if (targetDecided) {
                var beforeWrong = prefs.getAll();
                assertEquals("P7_DECIDED_PREFERENCE_PROMOTION_REFUSED", assertThrows(IllegalStateException.class,
                        () -> KanataP7DecidedPreferencePromotion.replay(context, root, prefs, lease,
                                decision.sequence, decision.recordDigest, keys, wrongPassword)).getMessage());
                assertEquals(beforeWrong, prefs.getAll());
                // Valid ciphertext under the new password is still unauthorized if it
                // does not match the exact Vault pair bound into the decision.
                String substitute = KanataP7TestPreviousVault.wrap("[\"different\",\"未分类\"]", new String(targetPassword));
                assertTrue(prefs.edit().putString(stagedCatsKey, substitute).commit());
                var beforeSubstitution = prefs.getAll();
                assertThrows(IllegalStateException.class, () -> KanataP7DecidedPreferencePromotion.replay(
                        context, root, prefs, lease, decision.sequence, decision.recordDigest, keys, targetPassword));
                assertEquals(beforeSubstitution, prefs.getAll());
                assertEquals("fixture-old-auth", prefs.getString(authKey, null));
                assertEquals("fixture-old-vault", prefs.getString(vaultKey, null));
                assertTrue(prefs.edit().putString(stagedCatsKey, targetCats).commit());
                KanataP7DecidedPreferencePromotion.replay(
                        context, root, prefs, lease, decision.sequence, decision.recordDigest, keys, targetPassword);
                KanataP7DecidedPreferencePromotion.replay(
                        context, root, prefs, lease, decision.sequence, decision.recordDigest, keys, targetPassword);
                assertEquals(targetAuth, prefs.getString(authKey, null));
                assertTrue(KanataP7PersistedAuthProbe.verifyValue(prefs.getString(authKey, null), targetPassword));
                assertFalse(KanataP7PersistedAuthProbe.verifyValue(prefs.getString(authKey, null), wrongPassword));
                assertEquals(targetVault, prefs.getString(vaultKey, null));
                assertEquals(targetCats, prefs.getString(catsKey, null));
                assertEquals(vaultJson, KanataP7TestPreviousVault.unwrap(
                        prefs.getString(vaultKey, null), new String(targetPassword)));
                assertEquals(categoriesJson, KanataP7TestPreviousVault.unwrap(
                        prefs.getString(catsKey, null), new String(targetPassword)));
                assertTrue(prefs.contains(stagedAuthKey));
                assertTrue(prefs.contains(stagedVaultKey));
                assertTrue(prefs.contains(stagedCatsKey));
            } else {
                assertEquals("P7_ROTATION_SUMMARY_HEAD_REFUSED", assertThrows(TxControlException.class,
                        () -> KanataP7DecidedPreferencePromotion.replay(
                                context, root, prefs, lease, decision.sequence, decision.recordDigest, keys, targetPassword)).code);
                assertEquals("fixture-old-auth", prefs.getString(authKey, null));
                assertEquals("fixture-old-vault", prefs.getString(vaultKey, null));
                assertEquals("fixture-old-categories", prefs.getString(catsKey, null));
            }
            assertEquals("untouched", prefs.getString("other", null));
            assertTrue(probe(context, root, keys, FaultInjector.NONE).blocked);

            String opposite = targetDecided ? DIR_PREVIOUS : DIR_TARGET;
            assertEquals("CAS_DIRECTION_IRREVERSIBLE", assertThrows(TxControlException.class,
                    () -> advance(context, root, decision, STATE_DECISION, opposite, FaultInjector.NONE)).code);
            assertEquals("FINALIZE_UNVERIFIED_GENERATION", assertThrows(TxControlException.class,
                    () -> assertDecisionGenerationVerified(context, root, decision, keys)).code);
            var selectedEnvelope = new AtomicFile(generationEnvelopeFile(root, selected.generationId));
            assertDataset(generationDbFile(root, selected.generationId), selectedEnvelope,
                    targetDecided ? newKek : oldKek, selected.datasetIdentity);
            assertRejected(selectedEnvelope, targetDecided ? oldKek : newKek);
            recordDecisionGenerationVerified(context, root, decision, selected, keys);
            assertDecisionGenerationVerified(context, root, decision, keys);
            var finalized = advance(context, root, decision, STATE_FINALIZED, decision.decisionDirection, FaultInjector.NONE);
            var reopened = probe(context, root, keys, FaultInjector.NONE);
            assertEquals(finalized.recordDigest, reopened.headRecord.recordDigest);
            assertEquals(selected.generationId, reopened.headRecord.activeGenerationId);
            assertEquals(participants, reopened.headRecord.cleanupPendingParticipants);
            assertTrue(reopened.blocked);
            assertEquals("BLOCKED_FINALIZED_CLEANUP_PENDING", reopened.recoveryAction);
        } finally {
            Arrays.fill(targetPassword, '\0');
            Arrays.fill(wrongPassword, '\0');
            context.deleteSharedPreferences(alias);
            var keyStore = KeyStore.getInstance("AndroidKeyStore");
            keyStore.load(null);
            keyStore.deleteEntry(alias + "-mac");
            keyStore.deleteEntry(alias + "-aead");
        }
    }

    private static ControlRecord advance(Context context, File root, ControlRecord current,
            String next, String direction, FaultInjector faults) throws TxControlException {
        return compareAndSetTransition(context, root, current.txnId, current.ownerId, current.epoch,
                current.sequence, current.recordDigest, next, direction, current.abortOnly,
                current.preparedDigest, null, null, null, null, null, "", null, null, null,
                false, 0L, AndroidKeyStoreBackend.INSTANCE, faults);
    }

    private static void assertDataset(File file, AtomicFile envelope, byte[] kek, String expected) throws Exception {
        byte[] dek = KanataKeyEnvelope.unwrap(kek, KanataKeyEnvelope.readHeader(envelope));
        byte[] raw = null;
        try {
            raw = KanataKeyEnvelope.rawSqlCipherKey(dek);
            int flags = SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS;
            try (var db = SQLiteDatabase.openDatabase(file.getPath(), raw, null, flags, (unused, error) -> {}, null);
                 var rows = db.rawQuery("SELECT user_id, data_version FROM dataset_metadata WHERE singleton = 1", new Object[0])) {
                assertTrue("Synthetic dataset marker missing", rows.moveToFirst());
                assertTrue("Synthetic dataset marker changed", expected.equals(rows.getString(0)));
                assertEquals(1, rows.getInt(1));
                assertFalse(rows.moveToNext());
            }
        } finally {
            Arrays.fill(dek, (byte) 0);
            if (raw != null) Arrays.fill(raw, (byte) 0);
            // A closed, read-only connection still may leave empty WAL/SHM.
            var wal = new File(file.getPath() + "-wal");
            var shm = new File(file.getPath() + "-shm");
            if (wal.exists()) assertTrue(wal.length() == 0 && wal.delete());
            if (shm.exists()) assertTrue(shm.delete());
            assertFalse(new File(file.getPath() + "-journal").exists());
        }
    }

    private static void assertRejected(AtomicFile envelope, byte[] wrongKek) throws Exception {
        var header = KanataKeyEnvelope.readHeader(envelope);
        byte[] unexpected = null;
        try {
            unexpected = KanataKeyEnvelope.unwrap(wrongKek, header);
            fail("Different synthetic credential unexpectedly opened envelope");
        } catch (javax.crypto.AEADBadTagException expected) {
            // Android authenticated decryption refused the wrong fixture credential.
        } finally {
            if (unexpected != null) Arrays.fill(unexpected, (byte) 0);
        }
    }

    private static void deleteOwnedStage(Context context, File directory) throws Exception {
        Path root = directory.getCanonicalFile().toPath();
        assertEquals(context.getNoBackupFilesDir().getCanonicalFile().toPath(), root.getParent());
        assertTrue(root.getFileName().toString().startsWith(".kanata-p7-stage-"));
        java.util.List<Path> paths;
        try (var walk = Files.walk(root)) {
            paths = walk.sorted(Comparator.reverseOrder()).collect(Collectors.toList());
        }
        for (Path child : paths) Files.delete(child);
    }
    private static JSONObject fixtureVerifier(char[] password) throws Exception {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        var spec = new PBEKeySpec(password, salt, 210_000, 256);
        byte[] encoded = null;
        try {
            encoded = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            return new JSONObject().put("version", 1).put("algorithm", "PBKDF2-HMAC-SHA256")
                    .put("iterations", 210000).put("salt", fixtureHex(salt)).put("verifier", fixtureHex(encoded));
        } finally {
            spec.clearPassword();
            if (encoded != null) Arrays.fill(encoded, (byte) 0);
        }
    }

    private static String fixtureHex(byte[] bytes) {
        var result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            result.append(Character.forDigit((value >>> 4) & 15, 16));
            result.append(Character.forDigit(value & 15, 16));
        }
        return result.toString();
    }

}
