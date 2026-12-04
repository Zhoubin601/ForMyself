package com.yubin.formyself;

import android.content.Context;
import android.net.Uri;
import android.system.Os;
import android.util.AtomicFile;
import android.util.Base64;

import net.zetetic.database.sqlcipher.SQLiteDatabase;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * M6-03-R / F06 / N-06 Generation-Isolated Database + Key Envelope Store & Recovery Auth.
 *
 * Enforces:
 * - Every generation lives in its own immutable directory:
 *   controlRoot/generations/<generationId>/{kanata.db, envelope.json, generation-manifest.json}.
 * - Each restored generation receives a fresh independent 32-byte random DEK wrapped via
 *   M6-00 KanataKeyEnvelope v1 with local master-password KEK ("ForMyself/Kanata/KEK/v1\0" || salt16).
 * - Never copies WAL/SHM sidecars across generations and never switches DB without its paired envelope.
 * - Cold-start open resolves the authoritative activeGenerationId from KanataDurableTxControl head,
 *   unwraps that generation's envelope with the local master password, and verifies SQLCipher + Schema 005.
 * - Recovery-dedicated local master password verification bypasses damaged Vault, legacy Kanata, and Settings.
 */
public final class KanataM6GenerationStore {
    private static final String KEK_DOMAIN = "ForMyself/Kanata/KEK/v1\0";
    private static final String RECOVERY_VERIFIER_FILE = "recovery-verifier.json";
    private static final String RECOVERY_VERIFIER_TARGET_FILE = "recovery-verifier-target.json";
    private static final int KEK_ITERATIONS = 600000;
    private static final int RECOVERY_VERIFIER_ITERATIONS = 210000;
    private static final SecureRandom RANDOM = new SecureRandom();

    private KanataM6GenerationStore() {}

    public static final class RewrappedGenerationResult {
        public final String previousGenerationId;
        public final String targetGenerationId;
        public final KanataDurableTxControl.GenerationRegistration registration;
        public final String stagingHandle;
        public final String dekFingerprintBeforeHex;
        public final String dekFingerprintAfterHex;
        public final String previousEnvelopeSha256Hex;
        public final String targetEnvelopeSha256Hex;
        public final String dbSha256Hex;
        public final long kdfMs;
        public final long rewrapMs;
        public final long dbCopyMs;
        public final long verifyMs;

        RewrappedGenerationResult(
                String previousGenerationId,
                String targetGenerationId,
                KanataDurableTxControl.GenerationRegistration registration,
                String stagingHandle,
                String dekFingerprintBeforeHex,
                String dekFingerprintAfterHex,
                String previousEnvelopeSha256Hex,
                String targetEnvelopeSha256Hex,
                String dbSha256Hex,
                long kdfMs,
                long rewrapMs,
                long dbCopyMs,
                long verifyMs) {
            this.previousGenerationId = previousGenerationId;
            this.targetGenerationId = targetGenerationId;
            this.registration = registration;
            this.stagingHandle = stagingHandle;
            this.dekFingerprintBeforeHex = dekFingerprintBeforeHex;
            this.dekFingerprintAfterHex = dekFingerprintAfterHex;
            this.previousEnvelopeSha256Hex = previousEnvelopeSha256Hex;
            this.targetEnvelopeSha256Hex = targetEnvelopeSha256Hex;
            this.dbSha256Hex = dbSha256Hex;
            this.kdfMs = kdfMs;
            this.rewrapMs = rewrapMs;
            this.dbCopyMs = dbCopyMs;
            this.verifyMs = verifyMs;
        }
    }

    public static final class StagedGenerationResult {
        public final KanataDurableTxControl.GenerationRegistration registration;
        public final KanataM6StagingRestoreEngine.PreparedStagingArtifact artifact;
        public final String stagingHandle;
        public final String dekFingerprintHex;

        StagedGenerationResult(
                KanataDurableTxControl.GenerationRegistration registration,
                KanataM6StagingRestoreEngine.PreparedStagingArtifact artifact,
                String stagingHandle,
                String dekFingerprintHex) {
            this.registration = registration;
            this.artifact = artifact;
            this.stagingHandle = stagingHandle;
            this.dekFingerprintHex = dekFingerprintHex;
        }
    }

    public static final String LOGICAL_CHECKSUM_SCOPE =
            "schema-005-full:45-business+5-derived+data_migrations(51-tables;excluding-schema-journal-timestamps)";

    private static final List<String> SCHEMA_005_BUSINESS_TABLES = Collections.unmodifiableList(Arrays.asList(
            "archived_message_marks", "autonomy_policies", "background_tasks", "card_versions",
            "character_cards", "character_instances", "conversation_participants", "conversations",
            "dataset_metadata", "domain_command_receipts", "effect_baselines", "event_audits",
            "event_causes", "event_life_sources", "event_participants", "event_sources",
            "life_grants", "lorebook_entries", "lorebook_known_by", "memories",
            "memory_events", "memory_known_by", "memory_life_sources", "memory_links",
            "memory_policies", "memory_sources", "message_audits", "message_life_sources",
            "messages", "preset_applications", "relationship_events", "relationships",
            "role_binding_state", "role_bindings", "task_result_events", "task_result_memories",
            "task_social_participants", "task_sources", "usage_events", "virtual_schedule_days",
            "virtual_schedules", "world_effects", "world_events", "world_identities", "worlds"
    ));

    private static final List<String> SCHEMA_005_DERIVED_TABLES = Collections.unmodifiableList(Arrays.asList(
            "baseline_array_order", "effect_array_order", "entity_ids", "event_array_order", "participants"
    ));

    private static final List<String> SCHEMA_005_RUNTIME_TABLES = Collections.unmodifiableList(Arrays.asList(
            "data_migrations", "schema_migration_applications", "schema_migrations"
    ));

    private static final Set<String> SCHEMA_005_ALL_TABLES;
    private static final List<String> LOGICAL_CHECKSUM_COVERED_TABLES;
    private static final Set<String> BUSINESS_TABLE_SET;
    static {
        Set<String> all = new HashSet<>();
        all.addAll(SCHEMA_005_BUSINESS_TABLES);
        all.addAll(SCHEMA_005_DERIVED_TABLES);
        all.addAll(SCHEMA_005_RUNTIME_TABLES);
        SCHEMA_005_ALL_TABLES = Collections.unmodifiableSet(all);
        BUSINESS_TABLE_SET = Collections.unmodifiableSet(new HashSet<>(SCHEMA_005_BUSINESS_TABLES));
        List<String> covered = new ArrayList<>(51);
        covered.addAll(SCHEMA_005_BUSINESS_TABLES);
        covered.addAll(SCHEMA_005_DERIVED_TABLES);
        covered.add("data_migrations");
        Collections.sort(covered);
        LOGICAL_CHECKSUM_COVERED_TABLES = Collections.unmodifiableList(covered);
    }

    public static final class ActiveGenerationHealth {
        public final String activeGenerationId;
        public final String datasetIdentity;
        public final long worldCount;
        public final long messageCount;
        public final long totalBusinessRows;
        public final String dbSha256Hex;
        public final String envelopeSha256Hex;
        public final String dekFingerprintHex;
        public final boolean integrityOk;
        public final boolean cipherIntegrityOk;
        public final boolean foreignKeysOk;
        public final String logicalChecksumHex;
        public final String schemaDigestHex;
        public final String logicalChecksumScope;
        public final int coveredTableCount;
        public final long totalAllTablesRows;

        ActiveGenerationHealth(
                String activeGenerationId,
                String datasetIdentity,
                long worldCount,
                long messageCount,
                long totalBusinessRows,
                String dbSha256Hex,
                String envelopeSha256Hex,
                String dekFingerprintHex,
                boolean integrityOk,
                boolean cipherIntegrityOk,
                boolean foreignKeysOk,
                String logicalChecksumHex,
                String schemaDigestHex,
                String logicalChecksumScope,
                int coveredTableCount,
                long totalAllTablesRows) {
            this.activeGenerationId = activeGenerationId;
            this.datasetIdentity = datasetIdentity;
            this.worldCount = worldCount;
            this.messageCount = messageCount;
            this.totalBusinessRows = totalBusinessRows;
            this.dbSha256Hex = dbSha256Hex;
            this.envelopeSha256Hex = envelopeSha256Hex;
            this.dekFingerprintHex = dekFingerprintHex;
            this.integrityOk = integrityOk;
            this.cipherIntegrityOk = cipherIntegrityOk;
            this.foreignKeysOk = foreignKeysOk;
            this.logicalChecksumHex = logicalChecksumHex == null ? "" : logicalChecksumHex;
            this.schemaDigestHex = schemaDigestHex == null ? "" : schemaDigestHex;
            this.logicalChecksumScope = logicalChecksumScope == null ? LOGICAL_CHECKSUM_SCOPE : logicalChecksumScope;
            this.coveredTableCount = coveredTableCount;
            this.totalAllTablesRows = totalAllTablesRows;
        }

        public JSONObject toJson() throws Exception {
            return new JSONObject()
                    .put("activeGenerationId", activeGenerationId)
                    .put("datasetIdentity", datasetIdentity)
                    .put("worldCount", worldCount)
                    .put("messageCount", messageCount)
                    .put("totalBusinessRows", totalBusinessRows)
                    .put("dbSha256Hex", dbSha256Hex)
                    .put("envelopeSha256Hex", envelopeSha256Hex)
                    .put("dekFingerprintHex", dekFingerprintHex)
                    .put("integrityOk", integrityOk)
                    .put("cipherIntegrityOk", cipherIntegrityOk)
                    .put("foreignKeysOk", foreignKeysOk)
                    .put("logicalChecksumHex", logicalChecksumHex)
                    .put("schemaDigestHex", schemaDigestHex)
                    .put("logicalChecksumScope", logicalChecksumScope)
                    .put("coveredTableCount", coveredTableCount)
                    .put("totalAllTablesRows", totalAllTablesRows);
        }
    }

    /** WAL checkpoint test & observation hooks (reset in test finally blocks). */
    public interface WalCheckpointTestHook {
        default void beforeWalStageCopy(File prevDb, File prevWal) throws Exception {}
        default void beforeWalCheckpoint(File stageDb, File stageWal) throws Exception {}
        default void onCheckpointRawResult(int busy, int logFrames, int checkpointedFrames) {}
        default int[] filterCheckpointResult(int busy, int logFrames, int checkpointedFrames) {
            return new int[] { busy, logFrames, checkpointedFrames };
        }
        default void afterWalCheckpointBeforePromote(File stageDb, File targetDb) throws Exception {}
    }

    private static volatile WalCheckpointTestHook walCheckpointTestHook = null;

    public static void setWalCheckpointTestHookForTest(WalCheckpointTestHook hook) {
        walCheckpointTestHook = hook;
    }

    /** Exact byte-for-byte match with src/platform/security/kanataSqliteKek.js. */
    public static byte[] deriveLocalKek(String localMasterPassword, String base64Salt16) throws Exception {
        if (localMasterPassword == null || localMasterPassword.isEmpty()) {
            throw new KanataM6PortableCrypto.PortableException("INVALID_PASSWORD_INPUT", "Local master password empty");
        }
        byte[] salt16 = Base64.decode(base64Salt16, Base64.NO_WRAP);
        if (salt16.length != 16) {
            throw new KanataM6PortableCrypto.PortableException("UNLOCK_FAILED", "Invalid KEK salt length");
        }
        byte[] domain = KEK_DOMAIN.getBytes(StandardCharsets.UTF_8);
        byte[] domainSalt = new byte[domain.length + salt16.length];
        System.arraycopy(domain, 0, domainSalt, 0, domain.length);
        System.arraycopy(salt16, 0, domainSalt, domain.length, salt16.length);
        byte[] pwdBytes = localMasterPassword.getBytes(StandardCharsets.UTF_8);
        try {
            return KanataM6PortableCrypto.pbkdf2HmacSha256ZeroAlloc(pwdBytes, domainSalt, KEK_ITERATIONS, 32, null);
        } finally {
            Arrays.fill(pwdBytes, (byte) 0);
        }
    }

    /**
     * Install or update the recovery-dedicated local master-password verifier inside controlRoot.
     * Recovery authentication uses this verifier (independent of Vault, legacy Kanata, and Settings).
     */
    public static void installRecoveryVerifier(
            File controlRoot,
            String localMasterPassword) throws Exception {
        if (localMasterPassword == null || localMasterPassword.length() < 4) {
            throw new KanataDurableTxControl.TxControlException("INVALID_PASSWORD_INPUT", "Master password too short");
        }
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        byte[] pwdBytes = localMasterPassword.getBytes(StandardCharsets.UTF_8);
        byte[] hash = null;
        try {
            byte[] domain = "ForMyself/RecoveryVerifier/v1\0".getBytes(StandardCharsets.UTF_8);
            byte[] domainSalt = new byte[domain.length + salt.length];
            System.arraycopy(domain, 0, domainSalt, 0, domain.length);
            System.arraycopy(salt, 0, domainSalt, domain.length, salt.length);
            hash = KanataM6PortableCrypto.pbkdf2HmacSha256ZeroAlloc(pwdBytes, domainSalt, RECOVERY_VERIFIER_ITERATIONS, 32, null);
            JSONObject obj = new JSONObject()
                    .put("version", 1)
                    .put("iterations", RECOVERY_VERIFIER_ITERATIONS)
                    .put("saltBase64", Base64.encodeToString(salt, Base64.NO_WRAP))
                    .put("hashHex", KanataM6PortableCrypto.bytesToHex(hash));
            KanataDurableTxControl.writeAtomicDurableVerified(
                    new File(controlRoot, RECOVERY_VERIFIER_FILE),
                    obj.toString().getBytes(StandardCharsets.UTF_8),
                    "recovery-verifier",
                    KanataDurableTxControl.FaultInjector.NONE);
        } finally {
            Arrays.fill(pwdBytes, (byte) 0);
            if (hash != null) Arrays.fill(hash, (byte) 0);
        }
    }

    public static File targetRecoveryVerifierFile(File controlRoot, String txnId) {
        if (txnId == null || txnId.isEmpty()) {
            return new File(controlRoot, RECOVERY_VERIFIER_TARGET_FILE);
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            String suffix = KanataM6PortableCrypto.bytesToHex(md.digest(txnId.getBytes(StandardCharsets.UTF_8))).substring(0, 24);
            return new File(controlRoot, "recovery-verifier-target-" + suffix + ".json");
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /**
     * Verify local master password directly against controlRoot/recovery-verifier.json
     * WITHOUT loading Vault, legacy Kanata, or Settings (B-01 / G-04).
     */
    public static boolean verifyRecoveryPassword(File controlRoot, String localMasterPassword) {
        return verifyRecoveryVerifierFile(new File(controlRoot, RECOVERY_VERIFIER_FILE), localMasterPassword);
    }

    public static boolean verifyTargetRecoveryPassword(File controlRoot, String localMasterPassword) {
        return verifyRecoveryVerifierFile(new File(controlRoot, RECOVERY_VERIFIER_TARGET_FILE), localMasterPassword);
    }

    public static boolean verifyTargetRecoveryPassword(File controlRoot, String txnId, String localMasterPassword) {
        File scoped = targetRecoveryVerifierFile(controlRoot, txnId);
        if (scoped.isFile()) {
            return verifyRecoveryVerifierFile(scoped, localMasterPassword);
        }
        return verifyRecoveryVerifierFile(new File(controlRoot, RECOVERY_VERIFIER_TARGET_FILE), localMasterPassword);
    }

    /**
     * Compute SHA-256 hex digest of the staged target recovery verifier for a specific txnId.
     * Throws RECOVERY_VERIFIER_TARGET_MISSING if absent.
     */
    public static String targetRecoveryVerifierDigestHex(File controlRoot, String txnId) throws Exception {
        File targetFile = targetRecoveryVerifierFile(controlRoot, txnId);
        if (!targetFile.isFile()) {
            throw new KanataDurableTxControl.TxControlException("RECOVERY_VERIFIER_TARGET_MISSING",
                    "Target recovery verifier missing for txnId=" + txnId);
        }
        return KanataDurableTxControl.sha256FileHex(targetFile);
    }

    /**
     * Verify recovery password honoring irreversible DECISION(target) direction for rotation transactions:
     * - Under rotation DECISION(target), ONLY the txn-scoped staged target verifier is accepted
     *   (never fall back to the active primary verifier, which may still hold OLD_PW).
     * - Under GATE/PREPARED/DECISION(previous)/FINALIZED, the active primary verifier is used.
     */
    public static boolean verifyRecoveryPasswordForHead(
            File controlRoot,
            KanataDurableTxControl.ControlRecord headRecord,
            String password) {
        if (headRecord != null
                && KanataDurableTxControl.ROTATION_TX_KIND.equals(headRecord.kind)
                && !KanataDurableTxControl.ROTATION_TX_SCOPE.equals(headRecord.scope)) {
            return false;
        }
        if (headRecord != null
                && KanataDurableTxControl.ROTATION_TX_KIND.equals(headRecord.kind)
                && KanataDurableTxControl.STATE_DECISION.equals(headRecord.state)
                && KanataDurableTxControl.DIR_TARGET.equals(headRecord.decisionDirection)) {
            File targetFile = targetRecoveryVerifierFile(controlRoot, headRecord.txnId);
            if (!targetFile.isFile()) {
                return false;
            }
            return verifyRecoveryVerifierFile(targetFile, password);
        }
        return verifyRecoveryPassword(controlRoot, password);
    }

    private static boolean verifyRecoveryVerifierFile(File vf, String localMasterPassword) {
        if (localMasterPassword == null || localMasterPassword.isEmpty()) return false;
        if (vf == null || !vf.isFile()) return false;
        byte[] pwdBytes = localMasterPassword.getBytes(StandardCharsets.UTF_8);
        byte[] computed = null;
        try {
            byte[] raw = KanataM6SchemeCExporter.readSmallFileBounded(vf, 4096);
            JSONObject obj = new JSONObject(new String(raw, StandardCharsets.UTF_8));
            if (obj.optInt("version", -1) != 1) return false;
            int iter = obj.optInt("iterations", 0);
            if (iter < 100000) return false;
            byte[] salt = Base64.decode(obj.getString("saltBase64"), Base64.NO_WRAP);
            String expectedHex = obj.getString("hashHex");
            byte[] domain = "ForMyself/RecoveryVerifier/v1\0".getBytes(StandardCharsets.UTF_8);
            byte[] domainSalt = new byte[domain.length + salt.length];
            System.arraycopy(domain, 0, domainSalt, 0, domain.length);
            System.arraycopy(salt, 0, domainSalt, domain.length, salt.length);
            computed = KanataM6PortableCrypto.pbkdf2HmacSha256ZeroAlloc(pwdBytes, domainSalt, iter, 32, null);
            String actualHex = KanataM6PortableCrypto.bytesToHex(computed);
            return MessageDigest.isEqual(
                    expectedHex.getBytes(StandardCharsets.UTF_8),
                    actualHex.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return false;
        } finally {
            Arrays.fill(pwdBytes, (byte) 0);
            if (computed != null) Arrays.fill(computed, (byte) 0);
        }
    }

    /**
     * M6-04 dual-slot Native recovery verifier staging:
     * Writes target verifier into recovery-verifier-target.json WITHOUT altering recovery-verifier.json,
     * reads back and verifies with newMasterPassword, and returns SHA-256 digest of the target file.
     */
    public static String stageTargetRecoveryVerifier(
            File controlRoot,
            String txnId,
            String newMasterPassword,
            KanataDurableTxControl.FaultInjector faults) throws Exception {
        if (newMasterPassword == null || newMasterPassword.length() < 4) {
            throw new KanataDurableTxControl.TxControlException("INVALID_PASSWORD_INPUT", "Master password too short");
        }
        KanataDurableTxControl.FaultInjector fi = faults != null ? faults : KanataDurableTxControl.FaultInjector.NONE;
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        byte[] pwdBytes = newMasterPassword.getBytes(StandardCharsets.UTF_8);
        byte[] hash = null;
        try {
            byte[] domain = "ForMyself/RecoveryVerifier/v1\0".getBytes(StandardCharsets.UTF_8);
            byte[] domainSalt = new byte[domain.length + salt.length];
            System.arraycopy(domain, 0, domainSalt, 0, domain.length);
            System.arraycopy(salt, 0, domainSalt, domain.length, salt.length);
            hash = KanataM6PortableCrypto.pbkdf2HmacSha256ZeroAlloc(pwdBytes, domainSalt, RECOVERY_VERIFIER_ITERATIONS, 32, null);
            JSONObject obj = new JSONObject()
                    .put("version", 1)
                    .put("txnId", txnId == null ? "" : txnId)
                    .put("iterations", RECOVERY_VERIFIER_ITERATIONS)
                    .put("saltBase64", Base64.encodeToString(salt, Base64.NO_WRAP))
                    .put("hashHex", KanataM6PortableCrypto.bytesToHex(hash));
            byte[] bytes = obj.toString().getBytes(StandardCharsets.UTF_8);
            File targetFile = targetRecoveryVerifierFile(controlRoot, txnId);
            KanataDurableTxControl.writeAtomicDurableVerified(targetFile, bytes, "recovery-verifier-target", fi);
            if (!verifyRecoveryVerifierFile(targetFile, newMasterPassword)) {
                throw new KanataDurableTxControl.TxControlException("RECOVERY_VERIFIER_VERIFY_FAILED",
                        "Target recovery verifier failed independent readback check");
            }
            return KanataDurableTxControl.sha256FileHex(targetFile);
        } finally {
            Arrays.fill(pwdBytes, (byte) 0);
            if (hash != null) Arrays.fill(hash, (byte) 0);
        }
    }

    /**
     * Post-DECISION(target) idempotent promotion of txn-scoped target verifier -> recovery-verifier.json.
     * Verifies primary recovery verifier accepts newMasterPassword after atomic durable replacement.
     */
    public static void commitTargetRecoveryVerifier(
            File controlRoot,
            String expectedTxnId,
            String newMasterPassword,
            KanataDurableTxControl.FaultInjector faults) throws Exception {
        commitTargetRecoveryVerifier(controlRoot, expectedTxnId, null, newMasterPassword, faults);
    }

    public static void commitTargetRecoveryVerifier(
            File controlRoot,
            String expectedTxnId,
            String expectedInputDigest,
            String newMasterPassword,
            KanataDurableTxControl.FaultInjector faults) throws Exception {
        KanataDurableTxControl.FaultInjector fi = faults != null ? faults : KanataDurableTxControl.FaultInjector.NONE;
        File targetFile = targetRecoveryVerifierFile(controlRoot, expectedTxnId);
        File primaryFile = new File(controlRoot, RECOVERY_VERIFIER_FILE);
        if (!targetFile.isFile()) {
            // Idempotent convergence: primary may already have been switched before crash.
            if (verifyRecoveryPassword(controlRoot, newMasterPassword)) {
                return;
            }
            throw new KanataDurableTxControl.TxControlException("RECOVERY_VERIFIER_TARGET_MISSING",
                    "Target recovery verifier missing and primary does not match new password");
        }
        if (expectedInputDigest != null && !expectedInputDigest.isEmpty()) {
            String actualDigest = KanataDurableTxControl.sha256FileHex(targetFile);
            if (!expectedInputDigest.equals(actualDigest)) {
                throw new KanataDurableTxControl.TxControlException("RECOVERY_VERIFIER_DIGEST_MISMATCH",
                        "Target recovery verifier digest drifted from PREPARED binding");
            }
        }
        byte[] raw = KanataM6SchemeCExporter.readSmallFileBounded(targetFile, 4096);
        JSONObject obj = new JSONObject(new String(raw, StandardCharsets.UTF_8));
        if (expectedTxnId != null && !expectedTxnId.isEmpty()) {
            String storedTxn = obj.optString("txnId", "");
            if (!expectedTxnId.equals(storedTxn)) {
                throw new KanataDurableTxControl.TxControlException("RECOVERY_VERIFIER_TXN_MISMATCH",
                        "Target recovery verifier belongs to another transaction");
            }
        }
        if (!verifyRecoveryVerifierFile(targetFile, newMasterPassword)) {
            throw new KanataDurableTxControl.TxControlException("AUTH_FAILED",
                    "New password does not match staged recovery verifier");
        }
        JSONObject canonicalPrimary = new JSONObject()
                .put("version", obj.getInt("version"))
                .put("iterations", obj.getInt("iterations"))
                .put("saltBase64", obj.getString("saltBase64"))
                .put("hashHex", obj.getString("hashHex"));
        KanataDurableTxControl.writeAtomicDurableVerified(
                primaryFile,
                canonicalPrimary.toString().getBytes(StandardCharsets.UTF_8),
                "recovery-verifier",
                fi);
        if (!verifyRecoveryPassword(controlRoot, newMasterPassword)) {
            throw new KanataDurableTxControl.TxControlException("RECOVERY_VERIFIER_VERIFY_FAILED",
                    "Primary recovery verifier failed verification after switch");
        }
    }

    /** Idempotent cleanup of staged target recovery verifier for a specific txnId. */
    public static boolean retireTargetRecoveryVerifier(File controlRoot) {
        File legacy = new File(controlRoot, RECOVERY_VERIFIER_TARGET_FILE);
        return legacy.exists() && legacy.delete();
    }

    public static boolean retireTargetRecoveryVerifier(File controlRoot, String txnId) {
        boolean removed = false;
        File scoped = targetRecoveryVerifierFile(controlRoot, txnId);
        if (scoped.exists() && scoped.delete()) {
            removed = true;
        }
        File legacy = new File(controlRoot, RECOVERY_VERIFIER_TARGET_FILE);
        if (!legacy.equals(scoped) && legacy.exists() && legacy.delete()) {
            removed = true;
        }
        return removed;
    }

    /**
     * M6-04 Same-DEK KEK Rewrap into an isolated target generation directory:
     * 1. Unwraps the original 32-byte DEK from previousGeneration's envelope.json using oldMasterPassword.
     * 2. Generates a fresh v1 envelope header (new random salt + new random GCM nonce) and derives new KEK
     *    from newMasterPassword.
     * 3. Rewraps THE EXACT SAME DEK via KanataKeyEnvelope.rewrap() (NO SQLCipher rekey, NO new DEK, NO schema change).
     * 4. Copies previousGeneration/kanata.db verbatim into targetGeneration/kanata.db with fsync & SHA-256 verification.
     * 5. Independently reads back targetGeneration via openAndVerifyGeneration(newMasterPassword), asserting
     *    DEK_before == DEK_after, identical dbSha256Hex, Schema 005 integrity, and that oldMasterPassword cannot
     *    unwrap targetEnvelope (when passwords differ) while previousGeneration stays readable with oldMasterPassword.
     */
    public static RewrappedGenerationResult stageSameDekRewrapGeneration(
            Context context,
            File controlRoot,
            String previousGenerationId,
            String oldMasterPassword,
            String newMasterPassword,
            String taskId,
            String ownerId,
            long sessionRevision,
            long epoch,
            KanataDurableTxControl.KeyBackend keyBackend,
            KanataDurableTxControl.FaultInjector faults) throws Exception {
        System.loadLibrary("sqlcipher");
        KanataDurableTxControl.FaultInjector fi = faults != null ? faults : KanataDurableTxControl.FaultInjector.NONE;
        if (previousGenerationId == null || previousGenerationId.isEmpty()) {
            throw new KanataDurableTxControl.TxControlException("ACTIVE_GENERATION_ABSENT",
                    "Previous generation ID required for same-DEK rewrap");
        }
        File prevDb = KanataDurableTxControl.generationDbFile(controlRoot, previousGenerationId);
        File prevEnv = KanataDurableTxControl.generationEnvelopeFile(controlRoot, previousGenerationId);
        if (!prevDb.isFile() || !prevEnv.isFile()) {
            throw new KanataDurableTxControl.TxControlException("GENERATION_MATERIAL_MISSING",
                    "Previous generation materials missing: " + previousGenerationId);
        }

        String targetGenId = "gen-rot-" + taskId;
        KanataDurableTxControl.GenerationReservation reservation = KanataDurableTxControl.reserveGenerationExclusive(
                context, controlRoot, targetGenId, taskId, ownerId, keyBackend);
        File targetDir = reservation.generationDir;
        File targetDb = new File(targetDir, "kanata.db");
        File targetEnv = new File(targetDir, "envelope.json");

        byte[] oldKek = null;
        byte[] newKek = null;
        byte[] dek = null;
        byte[] rewrappedDek = null;
        String createdHandle = null;
        boolean succeeded = false;
        try {
            String prevEnvSha = KanataDurableTxControl.sha256FileHex(prevEnv);
            JSONObject prevHeader = KanataKeyEnvelope.readHeader(new AtomicFile(prevEnv));
            String oldSalt = prevHeader.getString("salt");
            String oldNonce = prevHeader.getString("nonce");

            long tKdfStart = android.os.SystemClock.elapsedRealtime();
            oldKek = deriveLocalKek(oldMasterPassword, oldSalt);
            try {
                dek = KanataKeyEnvelope.unwrap(oldKek, prevHeader);
            } catch (Exception unwrapErr) {
                throw new KanataDurableTxControl.TxControlException("AUTH_FAILED",
                        "Old master password failed to unwrap previous SQLite DEK envelope", unwrapErr);
            }
            // Never mutate Previous Generation in place! If a non-empty -wal exists on Previous,
            // copy (prevDb, prevWal) into an isolated staging dir under targetDir, checkpoint + truncate
            // inside staging, verify zero mutation of prevDb/prevWal, and promote cleanly to targetDb.
            StageTargetDbOutcome dbOutcome = stageTargetDatabaseFromPrevious(prevDb, targetDb, targetDir, dek, fi);
            String prevDbSha = dbOutcome.prevDbSha;
            String dekFpBefore = computeDekFingerprintHex(dek);

            // Generate guaranteed fresh salt & GCM nonce (never reuse salt or nonce).
            JSONObject newHeader = KanataKeyEnvelope.newHeader();
            while (oldSalt.equals(newHeader.getString("salt")) || oldNonce.equals(newHeader.getString("nonce"))) {
                newHeader = KanataKeyEnvelope.newHeader();
            }
            newKek = deriveLocalKek(newMasterPassword, newHeader.getString("salt"));
            long kdfMs = android.os.SystemClock.elapsedRealtime() - tKdfStart;

            long tRewrapStart = android.os.SystemClock.elapsedRealtime();
            fi.beforeFileWrite("rotation-envelope");
            rewrappedDek = KanataKeyEnvelope.rewrap(new AtomicFile(targetEnv), newHeader, dek, newKek);
            if (!MessageDigest.isEqual(dek, rewrappedDek)) {
                throw new KanataDurableTxControl.TxControlException("DEK_MISMATCH",
                        "Rewrapped DEK does not match original DEK");
            }
            long rewrapMs = android.os.SystemClock.elapsedRealtime() - tRewrapStart;

            String targetDbSha = dbOutcome.targetDbSha;
            long dbCopyMs = dbOutcome.copyAndCheckpointMs;

            long tVerifyStart = android.os.SystemClock.elapsedRealtime();
            // Independent readback & SQLCipher verification with newMasterPassword.
            ActiveGenerationHealth targetHealth = openAndVerifyGeneration(controlRoot, targetGenId, newMasterPassword);
            if (!dekFpBefore.equals(targetHealth.dekFingerprintHex)) {
                throw new KanataDurableTxControl.TxControlException("DEK_INVARIANT_VIOLATION",
                        "DEK fingerprint changed across KEK rotation");
            }
            if (!targetDbSha.equals(targetHealth.dbSha256Hex)) {
                throw new KanataDurableTxControl.TxControlException("ROTATION_TARGET_DIGEST_MISMATCH",
                        "Target SQLCipher DB digest drifted before sealing");
            }
            if (!dbOutcome.hadNonEmptyWal) {
                if (!prevDbSha.equals(targetHealth.dbSha256Hex)) {
                    throw new KanataDurableTxControl.TxControlException("ROTATION_DB_DIGEST_CHANGED",
                            "SQLCipher DB digest changed across KEK rotation");
                }
            } else {
                // Verify Previous Generation stayed byte-identical on disk AND all committed WAL transactions survived!
                ActiveGenerationHealth prevHealth = openAndVerifyGeneration(
                        controlRoot, previousGenerationId, oldMasterPassword);
                if (!prevDbSha.equals(prevHealth.dbSha256Hex)
                        || !prevDbSha.equals(KanataDurableTxControl.sha256FileHex(prevDb))) {
                    throw new KanataDurableTxControl.TxControlException("PREVIOUS_GENERATION_MUTATED",
                            "Previous generation DB bytes changed during WAL staging");
                }
                if (!prevHealth.datasetIdentity.equals(targetHealth.datasetIdentity)
                        || prevHealth.worldCount != targetHealth.worldCount
                        || prevHealth.messageCount != targetHealth.messageCount
                        || prevHealth.totalBusinessRows != targetHealth.totalBusinessRows
                        || prevHealth.totalAllTablesRows != targetHealth.totalAllTablesRows
                        || !prevHealth.schemaDigestHex.equals(targetHealth.schemaDigestHex)
                        || !prevHealth.logicalChecksumHex.equals(targetHealth.logicalChecksumHex)) {
                    throw new KanataDurableTxControl.TxControlException("WAL_CHECKPOINT_PARITY_MISMATCH",
                            "Checkpointed target database diverged logically or structurally from previous + WAL");
                }
            }
            // Negative check: old password must NOT unwrap target envelope when password changed.
            if (!oldMasterPassword.equals(newMasterPassword)) {
                JSONObject readTargetHeader = KanataKeyEnvelope.readHeader(new AtomicFile(targetEnv));
                byte[] wrongKek = deriveLocalKek(oldMasterPassword, readTargetHeader.getString("salt"));
                try {
                    boolean unexpectedlyUnwrapped = false;
                    byte[] leak = null;
                    try {
                        leak = KanataKeyEnvelope.unwrap(wrongKek, readTargetHeader);
                        unexpectedlyUnwrapped = true;
                    } catch (Exception expected) {
                        // Expected AEADBadTagException
                    } finally {
                        if (leak != null) Arrays.fill(leak, (byte) 0);
                    }
                    if (unexpectedlyUnwrapped) {
                        throw new KanataDurableTxControl.TxControlException("OLD_PASSWORD_NOT_REJECTED",
                                "Old master password unexpectedly unwrapped target envelope");
                    }
                } finally {
                    Arrays.fill(wrongKek, (byte) 0);
                }
            }
            long verifyMs = android.os.SystemClock.elapsedRealtime() - tVerifyStart;

            String targetEnvSha = KanataDurableTxControl.sha256FileHex(targetEnv);
            KanataDurableTxControl.GenerationRegistration targetReg = new KanataDurableTxControl.GenerationRegistration(
                    targetGenId,
                    false,
                    "generations/" + targetGenId,
                    targetDbSha,
                    targetEnvSha,
                    "8d4ede29039ca2958146250e618ee78e76163490e47eeaaab74b02dde852f39a",
                    "sqlcipher-4.17.0",
                    "ForMyself/Kanata/KEK/v1",
                    targetHealth.datasetIdentity,
                    targetHealth.totalBusinessRows,
                    50);

            KanataDurableTxControl.sealGenerationDirectory(controlRoot, targetReg, fi);
            String inputDigest = KanataDurableTxControl.sha256Hex(
                    ("ForMyself/KekeRewrap/v1\0" + previousGenerationId + "\0" + prevDbSha + "\0" + targetEnvSha)
                            .getBytes(StandardCharsets.UTF_8));
            createdHandle = KanataDurableTxControl.registerVerifiedStaging(
                    context, controlRoot, targetReg, ownerId, sessionRevision, epoch, inputDigest, keyBackend);

            KanataDurableTxControl.releaseGenerationReservation(
                    context, controlRoot, reservation, false, null, keyBackend);
            succeeded = true;

            return new RewrappedGenerationResult(
                    previousGenerationId,
                    targetGenId,
                    targetReg,
                    createdHandle,
                    dekFpBefore,
                    targetHealth.dekFingerprintHex,
                    prevEnvSha,
                    targetEnvSha,
                    targetDbSha,
                    kdfMs,
                    rewrapMs,
                    dbCopyMs,
                    verifyMs);
        } catch (Exception e) {
            if (!succeeded) {
                try {
                    KanataDurableTxControl.releaseGenerationReservation(
                            context, controlRoot, reservation, true, createdHandle, keyBackend);
                } catch (Exception ignoredCleanup) {
                }
            }
            throw e;
        } finally {
            if (oldKek != null) Arrays.fill(oldKek, (byte) 0);
            if (newKek != null) Arrays.fill(newKek, (byte) 0);
            if (dek != null) Arrays.fill(dek, (byte) 0);
            if (rewrappedDek != null) Arrays.fill(rewrappedDek, (byte) 0);
        }
    }

    private static String computeDekFingerprintHex(byte[] dek) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        md.update("ForMyself/DekFp/v1\0".getBytes(StandardCharsets.UTF_8));
        md.update(dek);
        return KanataM6PortableCrypto.bytesToHex(md.digest());
    }

    private static final class StageTargetDbOutcome {
        final boolean hadNonEmptyWal;
        final String prevDbSha;
        final String targetDbSha;
        final long copyAndCheckpointMs;

        StageTargetDbOutcome(boolean hadNonEmptyWal, String prevDbSha, String targetDbSha, long copyAndCheckpointMs) {
            this.hadNonEmptyWal = hadNonEmptyWal;
            this.prevDbSha = prevDbSha;
            this.targetDbSha = targetDbSha;
            this.copyAndCheckpointMs = copyAndCheckpointMs;
        }
    }

    private static StageTargetDbOutcome stageTargetDatabaseFromPrevious(
            File prevDb,
            File targetDb,
            File targetDir,
            byte[] dek,
            KanataDurableTxControl.FaultInjector fi) throws Exception {
        long tStart = android.os.SystemClock.elapsedRealtime();
        String prevDbSha = KanataDurableTxControl.sha256FileHex(prevDb);
        File prevWal = new File(prevDb.getPath() + "-wal");
        if (!prevWal.isFile() || prevWal.length() == 0L) {
            copyFileDurable(prevDb, targetDb, "rotation-target-db", fi);
            String targetDbSha = KanataDurableTxControl.sha256FileHex(targetDb);
            if (!prevDbSha.equals(targetDbSha)) {
                throw new KanataDurableTxControl.TxControlException("ROTATION_DB_COPY_MISMATCH",
                        "Same-DEK target DB digest mismatch after copy");
            }
            return new StageTargetDbOutcome(false, prevDbSha, targetDbSha,
                    android.os.SystemClock.elapsedRealtime() - tStart);
        }

        String prevWalSha = KanataDurableTxControl.sha256FileHex(prevWal);
        WalCheckpointTestHook hook = walCheckpointTestHook;
        if (hook != null) {
            hook.beforeWalStageCopy(prevDb, prevWal);
        }

        File walStageDir = new File(targetDir, ".wal-stage");
        if (walStageDir.exists()) {
            deleteRecursiveQuiet(walStageDir);
        }
        if (!walStageDir.mkdirs() && !walStageDir.isDirectory()) {
            throw new IOException("Unable to create isolated WAL staging dir: " + walStageDir);
        }
        try {
            File stageDb = new File(walStageDir, "kanata.db");
            File stageWal = new File(walStageDir, "kanata.db-wal");
            copyFileDurable(prevDb, stageDb, "wal-stage-copy-db", fi);
            copyFileDurable(prevWal, stageWal, "wal-stage-copy-wal", fi);
            if (!prevDbSha.equals(KanataDurableTxControl.sha256FileHex(stageDb))
                    || !prevWalSha.equals(KanataDurableTxControl.sha256FileHex(stageWal))) {
                throw new KanataDurableTxControl.TxControlException("WAL_STAGE_COPY_MISMATCH",
                        "Copied DB or WAL digest mismatch in isolated WAL staging");
            }
            if (hook != null) {
                hook.beforeWalCheckpoint(stageDb, stageWal);
            }
            checkpointWalTruncateStrict(stageDb, dek, fi, hook);

            // Clean any empty leftover sidecars inside stage dir & verify previous files remained untouched.
            File stageShm = new File(stageDb.getPath() + "-shm");
            if (stageWal.exists() && stageWal.length() == 0L) {
                stageWal.delete();
            }
            if (stageShm.exists()) {
                stageShm.delete();
            }
            fsyncFileStrict(stageDb, "wal-checkpoint-truncate", fi);
            String stageCleanSha = KanataDurableTxControl.sha256FileHex(stageDb);

            if (hook != null) {
                hook.afterWalCheckpointBeforePromote(stageDb, targetDb);
            }
            fi.beforeRename("rotation-target-db");
            Os.rename(stageDb.getPath(), targetDb.getPath());
            fi.beforeParentDirFsync("rotation-target-db");
            KanataDurableTxControl.fsyncDirectoryStrict(targetDir);
            fi.afterRenameBeforeReadback("rotation-target-db");

            String targetDbSha = KanataDurableTxControl.sha256FileHex(targetDb);
            if (!stageCleanSha.equals(targetDbSha)) {
                throw new KanataDurableTxControl.TxControlException("ROTATION_DB_COPY_MISMATCH",
                        "Promoted checkpointed target DB digest mismatch");
            }
            if (!prevDbSha.equals(KanataDurableTxControl.sha256FileHex(prevDb))
                    || !prevWalSha.equals(KanataDurableTxControl.sha256FileHex(prevWal))) {
                throw new KanataDurableTxControl.TxControlException("PREVIOUS_GENERATION_MUTATED",
                        "Previous generation DB or WAL modified during isolated staging");
            }
            return new StageTargetDbOutcome(true, prevDbSha, targetDbSha,
                    android.os.SystemClock.elapsedRealtime() - tStart);
        } finally {
            deleteRecursiveQuiet(walStageDir);
        }
    }

    private static void checkpointWalTruncateStrict(
            File stageDb,
            byte[] dek,
            KanataDurableTxControl.FaultInjector fi,
            WalCheckpointTestHook hook) throws Exception {
        File stageWal = new File(stageDb.getPath() + "-wal");
        byte[] rawKey = KanataKeyEnvelope.rawSqlCipherKey(dek);
        SQLiteDatabase db = null;
        try {
            fi.beforeFileWrite("wal-checkpoint-truncate");
            db = SQLiteDatabase.openDatabase(
                    stageDb.getPath(), rawKey, null,
                    SQLiteDatabase.OPEN_READWRITE
                            | SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING
                            | SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                    null, null);
            if (!db.isWriteAheadLoggingEnabled()) {
                if (!db.enableWriteAheadLogging()) {
                    throw new KanataDurableTxControl.TxControlException("WAL_CHECKPOINT_INCOMPLETE",
                            "Failed to enable WAL mode before PRAGMA wal_checkpoint(TRUNCATE)");
                }
            }
            try (android.database.Cursor c = db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null)) {
                if (!c.moveToFirst()) {
                    throw new KanataDurableTxControl.TxControlException("WAL_CHECKPOINT_INCOMPLETE",
                            "PRAGMA wal_checkpoint(TRUNCATE) returned no status row");
                }
                int busy = c.getInt(0);
                int logFrames = c.getInt(1);
                int checkpointedFrames = c.getInt(2);
                if (hook != null) {
                    hook.onCheckpointRawResult(busy, logFrames, checkpointedFrames);
                    int[] filtered = hook.filterCheckpointResult(busy, logFrames, checkpointedFrames);
                    if (filtered != null && filtered.length >= 3) {
                        busy = filtered[0];
                        logFrames = filtered[1];
                        checkpointedFrames = filtered[2];
                    }
                }
                if (busy != 0 && logFrames > 0 && checkpointedFrames > 0 && checkpointedFrames < logFrames) {
                    throw new KanataDurableTxControl.TxControlException("WAL_CHECKPOINT_INCOMPLETE",
                            "PRAGMA wal_checkpoint(TRUNCATE) partial/incomplete: busy=" + busy
                                    + " log=" + logFrames + " checkpointed=" + checkpointedFrames);
                }
                if (busy != 0) {
                    throw new KanataDurableTxControl.TxControlException("WAL_CHECKPOINT_BUSY",
                            "PRAGMA wal_checkpoint(TRUNCATE) reported busy=" + busy
                                    + " log=" + logFrames + " checkpointed=" + checkpointedFrames);
                }
                if (logFrames < 0 || checkpointedFrames < 0 || checkpointedFrames != logFrames) {
                    throw new KanataDurableTxControl.TxControlException("WAL_CHECKPOINT_INCOMPLETE",
                            "PRAGMA wal_checkpoint(TRUNCATE) incomplete: log=" + logFrames
                                    + " checkpointed=" + checkpointedFrames);
                }
            }
        } finally {
            if (db != null) {
                try { db.close(); } catch (Exception ignored) {}
            }
            Arrays.fill(rawKey, (byte) 0);
        }
        if (stageWal.isFile() && stageWal.length() > 0L) {
            throw new KanataDurableTxControl.TxControlException("WAL_CHECKPOINT_INCOMPLETE",
                    "Non-empty staged WAL sidecar remained after PRAGMA wal_checkpoint(TRUNCATE)");
        }
        if (stageWal.isFile() && stageWal.length() == 0L) {
            stageWal.delete();
        }
        new File(stageDb.getPath() + "-shm").delete();
    }

    private static void fsyncFileStrict(
            File f, String label, KanataDurableTxControl.FaultInjector fi) throws IOException {
        if (fi != null) fi.beforeFileFsync(label);
        try (RandomAccessFile raf = new RandomAccessFile(f, "rw")) {
            raf.getFD().sync();
        }
    }

    private static void copyFileDurable(File src, File dst) throws IOException {
        copyFileDurable(src, dst, "generation-copy", KanataDurableTxControl.FaultInjector.NONE);
    }

    private static void copyFileDurable(
            File src,
            File dst,
            String faultLabel,
            KanataDurableTxControl.FaultInjector fi) throws IOException {
        if (fi != null) fi.beforeFileWrite(faultLabel);
        byte[] buf = new byte[65536];
        try (java.io.FileInputStream fis = new java.io.FileInputStream(src);
             FileOutputStream fos = new FileOutputStream(dst, false)) {
            int n;
            while ((n = fis.read(buf)) != -1) {
                fos.write(buf, 0, n);
            }
            fos.flush();
            if (fi != null) fi.beforeFileFsync(faultLabel);
            fos.getFD().sync();
        }
    }

    @FunctionalInterface
    public interface DatabasePopulator {
        void populate(File dbFile, byte[] rawSqlCipherKey) throws Exception;
    }

    /**
     * Seed an initial generation inside controlRoot/generations/<genId>/ with a real
     * SQLCipher 4.17.0 Schema 005 DB + real M6-00 KanataKeyEnvelope v1 wrapped by localMasterPassword.
     */
    public static KanataDurableTxControl.GenerationRegistration createInitialGenerationWithPopulator(
            File controlRoot,
            String generationId,
            String localMasterPassword,
            DatabasePopulator populator) throws Exception {
        System.loadLibrary("sqlcipher");
        File genDir = KanataDurableTxControl.generationDir(controlRoot, generationId);
        if (genDir.exists()) {
            throw new KanataDurableTxControl.TxControlException("GENERATION_ALREADY_EXISTS",
                    "Initial generation directory already exists: " + generationId);
        }
        if (!genDir.mkdirs()) {
            throw new IOException("Unable to create generation dir: " + genDir);
        }
        File dbFile = new File(genDir, "kanata.db");
        File envFile = new File(genDir, "envelope.json");

        JSONObject header = KanataKeyEnvelope.newHeader();
        byte[] kek = deriveLocalKek(localMasterPassword, header.getString("salt"));
        byte[] dek = null;
        byte[] rawKey = null;
        try {
            dek = KanataKeyEnvelope.create(new AtomicFile(envFile), header, kek);
            rawKey = KanataKeyEnvelope.rawSqlCipherKey(dek);
            populator.populate(dbFile, rawKey);
            // Checkpoint TRUNCATE so kanata.db is completely self-contained and immutable before sealing.
            SQLiteDatabase db = SQLiteDatabase.openDatabase(
                    dbFile.getPath(), rawKey, null, SQLiteDatabase.OPEN_READWRITE, null, null);
            String datasetId;
            long totalRows;
            try {
                try (android.database.Cursor c = db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null)) {
                    c.moveToFirst();
                }
                try (android.database.Cursor c = db.rawQuery("SELECT user_id FROM dataset_metadata WHERE singleton = 1", null)) {
                    datasetId = c.moveToFirst() ? c.getString(0) : "unknown";
                }
                try (android.database.Cursor c = db.rawQuery("SELECT COUNT(*) FROM messages", null)) {
                    totalRows = c.moveToFirst() ? c.getLong(0) : 0L;
                }
            } finally {
                db.close();
            }
            // Remove empty WAL/SHM after clean TRUNCATE checkpoint inside this newly seeded generation
            new File(dbFile.getPath() + "-wal").delete();
            new File(dbFile.getPath() + "-shm").delete();

            KanataDurableTxControl.GenerationRegistration reg = new KanataDurableTxControl.GenerationRegistration(
                    generationId,
                    false,
                    "generations/" + generationId,
                    KanataDurableTxControl.sha256FileHex(dbFile),
                    KanataDurableTxControl.sha256FileHex(envFile),
                    "8d4ede29039ca2958146250e618ee78e76163490e47eeaaab74b02dde852f39a",
                    "sqlcipher-4.17.0",
                    "ForMyself/Kanata/KEK/v1",
                    datasetId,
                    totalRows,
                    50);
            KanataDurableTxControl.sealGenerationDirectory(controlRoot, reg, KanataDurableTxControl.FaultInjector.NONE);
            return reg;
        } finally {
            Arrays.fill(kek, (byte) 0);
            if (dek != null) Arrays.fill(dek, (byte) 0);
            if (rawKey != null) Arrays.fill(rawKey, (byte) 0);
        }
    }

    /**
     * Stage a KPB1 backup (from SAF Uri or File) into a brand-new isolated generation directory
     * with a freshly generated independent 32-byte DEK + M6-00 KanataKeyEnvelope v1, run full
     * 12-point + 50-table verification, seal generation-manifest.json, and register the handle
     * with Keystore HMAC authentication inside KanataDurableTxControl.
     */
    public static StagedGenerationResult stageKpb1IntoGeneration(
            Context context,
            File controlRoot,
            Uri safUri,
            File kpb1File,
            String backupPassword,
            String localMasterPassword,
            String taskId,
            String ownerId,
            long sessionRevision,
            long epoch,
            KanataM6PortableCatalog catalog,
            int batchSize,
            AtomicBoolean cancelled,
            KanataM6StagingRestoreEngine.StagingHooks hooks,
            KanataDurableTxControl.KeyBackend keyBackend) throws Exception {
        System.loadLibrary("sqlcipher");
        String genId = "gen-" + taskId;
        // R02.1 & R02.2: Atomically reserve unique generationId BEFORE touching envelope, DB, or work dir.
        // If generationId already exists, is referenced by head, or is reserved by another task,
        // reserveGenerationExclusive throws immediately with ZERO mutation/deletion of existing materials!
        KanataDurableTxControl.GenerationReservation reservation = KanataDurableTxControl.reserveGenerationExclusive(
                context, controlRoot, genId, taskId, ownerId, keyBackend);
        File genDir = reservation.generationDir;
        File stagingWorkDir = new File(genDir, "_stage_work");

        // Derive fresh local KEK for a brand-new random DEK (KanataKeyEnvelope.create inside engine).
        JSONObject envHeader = KanataKeyEnvelope.newHeader();
        byte[] kek = null;
        byte[] dek = null;
        byte[] rawKey = null;
        String createdHandle = null;
        boolean succeeded = false;
        try {
            if (!stagingWorkDir.mkdirs() && !stagingWorkDir.isDirectory()) {
                throw new IOException("Unable to create staging work directory");
            }
            kek = deriveLocalKek(localMasterPassword, envHeader.getString("salt"));
            File envFile = new File(genDir, "envelope.json");
            dek = KanataKeyEnvelope.create(new AtomicFile(envFile), envHeader, kek);
            String dekFingerprintHex = computeDekFingerprintHex(dek);
            rawKey = KanataKeyEnvelope.rawSqlCipherKey(dek);

            KanataM6StagingRestoreEngine.PreparedStagingArtifact artifact;
            if (safUri != null) {
                artifact = KanataM6StagingRestoreEngine.prepareStagingFromSafUri(
                        context, safUri, backupPassword, catalog, stagingWorkDir, stagingWorkDir,
                        rawKey, null, batchSize, cancelled, hooks, taskId);
            } else if (kpb1File != null) {
                artifact = KanataM6StagingRestoreEngine.prepareStagingFromFile(
                        kpb1File, backupPassword, catalog, stagingWorkDir, stagingWorkDir,
                        rawKey, null, batchSize, cancelled, hooks, taskId);
            } else {
                throw new KanataM6PortableCrypto.PortableException("IO_FAILED", "Missing KPB1 source");
            }

            // Move verified staging DB atomically into generations/<genId>/kanata.db and remove temporary work dir.
            File finalDb = new File(genDir, "kanata.db");
            android.system.Os.rename(artifact.stagingDbFile.getPath(), finalDb.getPath());
            new File(artifact.stagingDbFile.getPath() + "-wal").delete();
            new File(artifact.stagingDbFile.getPath() + "-shm").delete();
            stagingWorkDir.delete();

            String preStampDbSha = KanataDurableTxControl.sha256FileHex(finalDb);
            if (!preStampDbSha.equals(artifact.stagingSha256Hex)) {
                throw new KanataDurableTxControl.TxControlException("STAGING_DIGEST_MISMATCH",
                        "Post-move staging DB digest mismatch");
            }
            // R03.1: KPB1 excludes the 3 local runtime tables (schema_migrations, schema_migration_applications,
            // data_migrations). Stamp the APK's authoritative kanata-sqlite-catalog.json schema journal rows
            // BEFORE sealing generation-manifest.json so the real KanataSqlitePlugin business runtime passes
            // verifyReadOnlySchema() when opening this restored generation!
            stampOfficialSchemaJournal(context, finalDb, rawKey);

            String dbSha = KanataDurableTxControl.sha256FileHex(finalDb);
            String envSha = KanataDurableTxControl.sha256FileHex(envFile);

            KanataDurableTxControl.GenerationRegistration reg = new KanataDurableTxControl.GenerationRegistration(
                    genId,
                    false,
                    "generations/" + genId,
                    dbSha,
                    envSha,
                    artifact.schemaFingerprintHex,
                    "sqlcipher-4.17.0",
                    "ForMyself/Kanata/KEK/v1",
                    artifact.datasetIdentity,
                    artifact.metrics.totalBusinessRows,
                    artifact.footerVerifiers.size());

            KanataDurableTxControl.sealGenerationDirectory(
                    controlRoot, reg, KanataDurableTxControl.FaultInjector.NONE);

            createdHandle = KanataDurableTxControl.registerVerifiedStaging(
                    context, controlRoot, reg, ownerId, sessionRevision, epoch,
                    artifact.transcriptHex, keyBackend);

            // Release exclusive creation reservation while retaining the sealed & registered generation!
            KanataDurableTxControl.releaseGenerationReservation(
                    context, controlRoot, reservation, false, null, keyBackend);
            succeeded = true;

            return new StagedGenerationResult(reg, artifact, createdHandle, dekFingerprintHex);
        } catch (Exception e) {
            // R02.3 & R02.4: Delete ONLY the directory created by THIS reservation under Native control.lock
            // after verifying ownership token and verifying it is NOT referenced by authoritative head!
            if (!succeeded) {
                try {
                    KanataDurableTxControl.releaseGenerationReservation(
                            context, controlRoot, reservation, true, createdHandle, keyBackend);
                } catch (Exception ignoredCleanup) {
                    // Never mask original staging error; lock-protected reference checks preserve live data.
                }
            }
            throw e;
        } finally {
            if (kek != null) Arrays.fill(kek, (byte) 0);
            if (dek != null) Arrays.fill(dek, (byte) 0);
            if (rawKey != null) Arrays.fill(rawKey, (byte) 0);
        }
    }

    /**
     * Cold-start open & verify a generation using the local master password to unwrap its paired envelope.json.
     * Rejects wrong password, wrong generation, missing envelope, tampered DB, or failed SQLCipher checks.
     */
    public static ActiveGenerationHealth openAndVerifyGeneration(
            File controlRoot,
            String generationId,
            String localMasterPassword) throws Exception {
        System.loadLibrary("sqlcipher");
        File dbFile = KanataDurableTxControl.generationDbFile(controlRoot, generationId);
        File envFile = KanataDurableTxControl.generationEnvelopeFile(controlRoot, generationId);
        if (!dbFile.isFile() || !envFile.isFile()) {
            throw new KanataDurableTxControl.TxControlException("GENERATION_MATERIAL_MISSING",
                    "Missing db or envelope for " + generationId);
        }
        JSONObject header = KanataKeyEnvelope.readHeader(new AtomicFile(envFile));
        byte[] kek = deriveLocalKek(localMasterPassword, header.getString("salt"));
        byte[] dek = null;
        byte[] rawKey = null;
        File walFile = new File(dbFile.getPath() + "-wal");
        String diskDbSha = KanataDurableTxControl.sha256FileHex(dbFile);
        String diskEnvSha = KanataDurableTxControl.sha256FileHex(envFile);
        File verifySandboxDir = null;
        try {
            try {
                dek = KanataKeyEnvelope.unwrap(kek, header);
            } catch (Exception unwrapErr) {
                throw new KanataDurableTxControl.TxControlException("UNLOCK_FAILED",
                        "Envelope unwrap failed (wrong local password or corrupt envelope)", unwrapErr);
            }
            String dekFp = computeDekFingerprintHex(dek);
            rawKey = KanataKeyEnvelope.rawSqlCipherKey(dek);

            File openDbTarget = dbFile;
            if (walFile.isFile() && walFile.length() > 0L) {
                // When a generation holds an un-checkpointed non-empty -wal sidecar (e.g. preserved Previous),
                // open & checkpoint in an isolated temporary sandbox so source generation bytes never mutate!
                verifySandboxDir = new File(controlRoot, "tmp-wal-verify-" + UUID.randomUUID().toString().substring(0, 12));
                if (!verifySandboxDir.mkdirs() && !verifySandboxDir.isDirectory()) {
                    throw new IOException("Unable to create isolated WAL verify dir: " + verifySandboxDir);
                }
                File sandboxDb = new File(verifySandboxDir, "kanata.db");
                File sandboxWal = new File(verifySandboxDir, "kanata.db-wal");
                copyFileDurable(dbFile, sandboxDb);
                copyFileDurable(walFile, sandboxWal);
                checkpointWalTruncateStrict(sandboxDb, dek, KanataDurableTxControl.FaultInjector.NONE, null);
                openDbTarget = sandboxDb;
            }

            SQLiteDatabase db = SQLiteDatabase.openDatabase(
                    openDbTarget.getPath(), rawKey, null, SQLiteDatabase.OPEN_READONLY, null, null);
            try {
                int userVer = (int) scalarLong(db, "PRAGMA user_version");
                int appId = (int) scalarLong(db, "PRAGMA application_id");
                if (userVer != 5 || appId != 0x4b4e5441) {
                    throw new KanataDurableTxControl.TxControlException("SCHEMA_INVALID",
                            "Unexpected user_version=" + userVer + " appId=" + appId);
                }
                boolean cipherOk;
                try (android.database.Cursor c = db.rawQuery("PRAGMA cipher_integrity_check", null)) {
                    cipherOk = !c.moveToFirst();
                }
                String integrity = scalarString(db, "PRAGMA integrity_check(1)");
                boolean integrityOk = "ok".equalsIgnoreCase(integrity);
                boolean fkOk;
                try (android.database.Cursor c = db.rawQuery("SELECT * FROM pragma_foreign_key_check LIMIT 1", null)) {
                    fkOk = !c.moveToFirst();
                }
                if (!cipherOk || !integrityOk || !fkOk) {
                    throw new KanataDurableTxControl.TxControlException("INTEGRITY_FAILED",
                            "cipherOk=" + cipherOk + " integrityOk=" + integrityOk + " fkOk=" + fkOk);
                }
                String schemaDigestHex = verifySchema005StructureAndJournal(db);
                String datasetId = scalarString(db, "SELECT user_id FROM dataset_metadata WHERE singleton = 1");
                long worlds = scalarLong(db, "SELECT COUNT(*) FROM worlds");
                long messages = scalarLong(db, "SELECT COUNT(*) FROM messages");
                LogicalChecksumSummary logical = computeFullTableLogicalChecksum(db);
                return new ActiveGenerationHealth(
                        generationId,
                        datasetId,
                        worlds,
                        messages,
                        messages,
                        diskDbSha,
                        diskEnvSha,
                        dekFp,
                        integrityOk,
                        cipherOk,
                        fkOk,
                        logical.digestHex,
                        schemaDigestHex,
                        LOGICAL_CHECKSUM_SCOPE,
                        logical.coveredTablesCount,
                        logical.totalRowsCount);
            } finally {
                db.close();
            }
        } finally {
            if (verifySandboxDir != null) {
                deleteRecursiveQuiet(verifySandboxDir);
            }
            Arrays.fill(kek, (byte) 0);
            if (dek != null) Arrays.fill(dek, (byte) 0);
            if (rawKey != null) Arrays.fill(rawKey, (byte) 0);
        }
    }

    /**
     * Authoritative cold-start open following head.activeGenerationId.
     */
    public static ActiveGenerationHealth openAuthoritativeActiveGeneration(
            Context context,
            File controlRoot,
            String localMasterPassword,
            KanataDurableTxControl.KeyBackend keyBackend) throws Exception {
        KanataDurableTxControl.AuthoritativeState st = KanataDurableTxControl.probe(
                context, controlRoot, keyBackend, KanataDurableTxControl.FaultInjector.NONE);
        if (!st.initialized || st.headRecord == null || st.blocked) {
            throw new KanataDurableTxControl.TxControlException("RESTORE_RECOVERY_REQUIRED",
                    "Control root is blocked or uninitialized: " + st.reasonCode);
        }
        if (st.headRecord.activeGenerationId.isEmpty()) {
            throw new KanataDurableTxControl.TxControlException("ACTIVE_GENERATION_ABSENT",
                    "No active generation registered in head");
        }
        return openAndVerifyGeneration(controlRoot, st.headRecord.activeGenerationId, localMasterPassword);
    }

    /**
     * R03.1: Populate local runtime schema_migrations & schema_migration_applications rows
     * from the APK's authoritative kanata-sqlite-catalog.json so KanataSqlitePlugin.verifyReadOnlySchema()
     * accepts the KPB1-restored generation DB without weakening any schema journal check.
     */
    private static void stampOfficialSchemaJournal(Context context, File dbFile, byte[] rawKey) throws Exception {
        byte[] catalogBytes;
        try (InputStream is = context.getAssets().open("kanata-sqlite-catalog.json");
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            catalogBytes = out.toByteArray();
        }
        JSONObject catalogJson = new JSONObject(new String(catalogBytes, StandardCharsets.UTF_8));
        JSONArray journal = catalogJson.getJSONArray("journal");

        SQLiteDatabase db = SQLiteDatabase.openDatabase(
                dbFile.getPath(), rawKey, null, SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.NO_LOCALIZED_COLLATORS, null, null);
        try {
            db.setForeignKeyConstraintsEnabled(true);
            db.rawExecSQL("PRAGMA temp_store=MEMORY");
            db.rawExecSQL("PRAGMA synchronous=FULL");
            long existingCount = scalarLong(db, "SELECT COUNT(*) FROM schema_migrations");
            if (existingCount == 0L) {
                long nowMs = System.currentTimeMillis();
                db.beginTransactionNonExclusive();
                try {
                    for (int i = 0; i < journal.length(); i++) {
                        JSONObject entry = journal.getJSONObject(i);
                        int ver = entry.getInt("version");
                        String name = entry.getString("name");
                        String checksum = entry.getString("checksum");
                        db.execSQL("INSERT INTO schema_migrations(version, name, checksum) VALUES(?, ?, ?)",
                                new Object[] { ver, name, checksum });
                        db.execSQL("INSERT INTO schema_migration_applications(version, applied_at, time_source) VALUES(?, ?, 'js-wall-clock-utc-ms')",
                                new Object[] { ver, nowMs });
                    }
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
            }
            try (android.database.Cursor c = db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null)) {
                c.moveToFirst();
            }
            try (android.database.Cursor c = db.rawQuery("PRAGMA cipher_integrity_check", null)) {
                if (c.moveToFirst()) {
                    throw new KanataDurableTxControl.TxControlException("INTEGRITY_FAILED",
                            "cipher_integrity_check failed after schema journal stamp");
                }
            }
            if (!"ok".equalsIgnoreCase(scalarString(db, "PRAGMA integrity_check(1)"))) {
                throw new KanataDurableTxControl.TxControlException("INTEGRITY_FAILED",
                        "integrity_check failed after schema journal stamp");
            }
            try (android.database.Cursor c = db.rawQuery("SELECT * FROM pragma_foreign_key_check LIMIT 1", null)) {
                if (c.moveToFirst()) {
                    throw new KanataDurableTxControl.TxControlException("INTEGRITY_FAILED",
                            "foreign_key_check failed after schema journal stamp");
                }
            }
        } finally {
            db.close();
        }
        new File(dbFile.getPath() + "-wal").delete();
        new File(dbFile.getPath() + "-shm").delete();
    }

    private static final class LogicalChecksumSummary {
        final String digestHex;
        final int coveredTablesCount;
        final long totalRowsCount;

        LogicalChecksumSummary(String digestHex, int coveredTablesCount, long totalRowsCount) {
            this.digestHex = digestHex;
            this.coveredTablesCount = coveredTablesCount;
            this.totalRowsCount = totalRowsCount;
        }
    }

    private static final class DirectBaos extends ByteArrayOutputStream {
        DirectBaos(int initialCapacity) {
            super(initialCapacity);
        }

        byte[] backingBuffer() {
            return this.buf;
        }
    }

    private static String verifySchema005StructureAndJournal(SQLiteDatabase db) throws Exception {
        MessageDigest schemaMd = MessageDigest.getInstance("SHA-256");
        schemaMd.update("ForMyself/Kanata/Schema005/v1\0".getBytes(StandardCharsets.US_ASCII));

        Set<String> presentTables = new HashSet<>();
        byte[] u32 = new byte[4];
        byte[] u64 = new byte[8];
        try (android.database.Cursor c = db.rawQuery(
                "SELECT type, name, COALESCE(sql, '') FROM sqlite_schema WHERE name NOT GLOB 'sqlite_*' ORDER BY type ASC, name ASC",
                null)) {
            while (c.moveToNext()) {
                String objType = c.getString(0);
                String objName = c.getString(1);
                String objSql = c.getString(2).trim().replaceFirst(";$", "");
                writeLengthPrefixedUtf8(schemaMd, u32, objType);
                writeLengthPrefixedUtf8(schemaMd, u32, objName);
                writeLengthPrefixedUtf8(schemaMd, u32, objSql);
                if ("table".equals(objType)) {
                    presentTables.add(objName);
                }
            }
        }
        if (!SCHEMA_005_ALL_TABLES.equals(presentTables)) {
            Set<String> missing = new TreeSet<>(SCHEMA_005_ALL_TABLES);
            missing.removeAll(presentTables);
            Set<String> extra = new TreeSet<>(presentTables);
            extra.removeAll(SCHEMA_005_ALL_TABLES);
            throw new KanataDurableTxControl.TxControlException("SCHEMA_INVALID",
                    "Schema 005 tables mismatch: missing=" + missing + " extra=" + extra);
        }

        int expectedVersion = 1;
        try (android.database.Cursor c = db.rawQuery(
                "SELECT version, name, checksum FROM schema_migrations ORDER BY version ASC", null)) {
            while (c.moveToNext()) {
                int ver = c.getInt(0);
                String migName = c.getString(1);
                String migChecksum = c.getString(2);
                if (ver != expectedVersion || migName == null || migName.isEmpty()
                        || migChecksum == null || migChecksum.isEmpty()) {
                    throw new KanataDurableTxControl.TxControlException("SCHEMA_INVALID",
                            "schema_migrations row invalid at version=" + ver);
                }
                writeBE32(u32, ver);
                schemaMd.update(u32);
                writeLengthPrefixedUtf8(schemaMd, u32, migName);
                writeLengthPrefixedUtf8(schemaMd, u32, migChecksum);
                expectedVersion++;
            }
        }
        if (expectedVersion != 6) {
            throw new KanataDurableTxControl.TxControlException("SCHEMA_INVALID",
                    "Expected 5 sequential schema_migrations entries, got " + (expectedVersion - 1));
        }

        int expectedAppVer = 1;
        try (android.database.Cursor c = db.rawQuery(
                "SELECT version, applied_at, time_source FROM schema_migration_applications ORDER BY version ASC",
                null)) {
            while (c.moveToNext()) {
                int ver = c.getInt(0);
                String source = c.getString(2);
                boolean validAppRow = ver == expectedAppVer
                        && (("legacy-unrecorded".equals(source) && ver <= 2 && c.isNull(1))
                        || ("js-wall-clock-utc-ms".equals(source)
                            && c.getType(1) == android.database.Cursor.FIELD_TYPE_INTEGER
                            && c.getLong(1) >= 0L));
                if (!validAppRow) {
                    throw new KanataDurableTxControl.TxControlException("SCHEMA_INVALID",
                            "schema_migration_applications row invalid at version=" + ver);
                }
                expectedAppVer++;
            }
        }
        if (expectedAppVer != 6) {
            throw new KanataDurableTxControl.TxControlException("SCHEMA_INVALID",
                    "Expected 5 sequential schema_migration_applications entries, got " + (expectedAppVer - 1));
        }
        writeBE64(u64, 5L);
        schemaMd.update(u64);
        return KanataM6PortableCrypto.bytesToHex(schemaMd.digest());
    }

    private static LogicalChecksumSummary computeFullTableLogicalChecksum(SQLiteDatabase db) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        md.update("ForMyself/Kanata/LogicalChecksum/v2\0".getBytes(StandardCharsets.US_ASCII));
        byte[] tableTag = "TBL\0".getBytes(StandardCharsets.US_ASCII);
        byte[] rowTag = "ROW\0".getBytes(StandardCharsets.US_ASCII);
        byte[] tableEndTag = "TEND\0".getBytes(StandardCharsets.US_ASCII);
        byte[] u32 = new byte[4];
        byte[] u64 = new byte[8];
        DirectBaos rowBuf = new DirectBaos(1024);

        long totalRowsAllTables = 0L;
        for (String tableName : LOGICAL_CHECKSUM_COVERED_TABLES) {
            List<String> colNames = new ArrayList<>();
            List<String> colTypes = new ArrayList<>();
            Map<String, String> colTypeByName = new HashMap<>();
            java.util.TreeMap<Integer, String> pkCols = new java.util.TreeMap<>();

            try (android.database.Cursor ti = db.rawQuery("PRAGMA table_info(\"" + tableName + "\")", null)) {
                while (ti.moveToNext()) {
                    String colName = ti.getString(1);
                    String colType = ti.isNull(2) ? "" : ti.getString(2);
                    int pkPos = ti.getInt(5);
                    colNames.add(colName);
                    colTypes.add(colType);
                    colTypeByName.put(colName, colType);
                    if (pkPos > 0) {
                        pkCols.put(pkPos, colName);
                    }
                }
            }
            if (colNames.isEmpty()) {
                throw new KanataDurableTxControl.TxControlException("SCHEMA_INVALID",
                        "Missing columns for table " + tableName);
            }

            md.update(tableTag);
            writeLengthPrefixedUtf8(md, u32, tableName);
            int colCount = colNames.size();
            writeBE32(u32, colCount);
            for (int i = 0; i < colCount; i++) {
                writeLengthPrefixedUtf8(md, u32, colNames.get(i));
                writeLengthPrefixedUtf8(md, u32, colTypes.get(i));
            }

            StringBuilder orderBy = new StringBuilder();
            if (!pkCols.isEmpty()) {
                boolean first = true;
                for (String pkCol : pkCols.values()) {
                    if (!first) orderBy.append(", ");
                    first = false;
                    String declared = colTypeByName.get(pkCol);
                    boolean isText = declared != null && declared.toUpperCase(java.util.Locale.ROOT).contains("TEXT");
                    orderBy.append('"').append(pkCol).append('"');
                    if (isText) orderBy.append(" COLLATE BINARY");
                    orderBy.append(" ASC");
                }
            } else {
                orderBy.append("_rowid_ ASC");
            }

            String querySql = "SELECT * FROM \"" + tableName + "\" ORDER BY " + orderBy;
            long tableRowCount = 0L;
            try (android.database.Cursor c = db.rawQuery(querySql, null)) {
                while (c.moveToNext()) {
                    rowBuf.reset();
                    try {
                        for (int colIdx = 0; colIdx < colCount; colIdx++) {
                            appendEncodedCell(rowBuf, c, colIdx, u64);
                        }
                    } catch (RuntimeException windowEx) {
                        // CursorWindow >2 MiB overflow fallback: deterministic chunked column read.
                        rowBuf.reset();
                        readRowChunkedFallback(db, tableName, colNames, orderBy.toString(), tableRowCount, rowBuf, u64);
                    }
                    md.update(rowTag);
                    md.update(rowBuf.backingBuffer(), 0, rowBuf.size());
                    tableRowCount++;
                }
            }
            md.update(tableEndTag);
            writeBE64(u64, tableRowCount);
            md.update(u64);
            totalRowsAllTables += tableRowCount;
        }

        return new LogicalChecksumSummary(
                KanataM6PortableCrypto.bytesToHex(md.digest()),
                LOGICAL_CHECKSUM_COVERED_TABLES.size(),
                totalRowsAllTables);
    }

    private static void appendEncodedCell(
            DirectBaos out,
            android.database.Cursor c,
            int colIdx,
            byte[] u64) throws KanataDurableTxControl.TxControlException {
        int type = c.getType(colIdx);
        switch (type) {
            case android.database.Cursor.FIELD_TYPE_NULL:
                out.write(0x00);
                break;
            case android.database.Cursor.FIELD_TYPE_INTEGER: {
                out.write(0x01);
                writeBE64(u64, c.getLong(colIdx));
                out.write(u64, 0, 8);
                break;
            }
            case android.database.Cursor.FIELD_TYPE_FLOAT: {
                out.write(0x02);
                double d = c.getDouble(colIdx);
                long bits = Double.isNaN(d)
                        ? 0x7ff8000000000000L
                        : Double.doubleToLongBits(d == 0.0d ? 0.0d : d);
                writeBE64(u64, bits);
                out.write(u64, 0, 8);
                break;
            }
            case android.database.Cursor.FIELD_TYPE_STRING: {
                out.write(0x03);
                String val = c.getString(colIdx);
                byte[] utf8 = val == null ? new byte[0] : val.getBytes(StandardCharsets.UTF_8);
                writeBE32(u64, utf8.length);
                out.write(u64, 0, 4);
                out.write(utf8, 0, utf8.length);
                break;
            }
            case android.database.Cursor.FIELD_TYPE_BLOB: {
                out.write(0x04);
                byte[] blob = c.getBlob(colIdx);
                int len = blob == null ? 0 : blob.length;
                writeBE32(u64, len);
                out.write(u64, 0, 4);
                if (len > 0) {
                    out.write(blob, 0, len);
                }
                break;
            }
            default:
                throw new KanataDurableTxControl.TxControlException("INTEGRITY_FAILED",
                        "Unsupported SQLite field type: " + type);
        }
    }

    private static void readRowChunkedFallback(
            SQLiteDatabase db,
            String tableName,
            List<String> colNames,
            String orderBySql,
            long rowOffset,
            DirectBaos out,
            byte[] u64) throws KanataDurableTxControl.TxControlException {
        for (String colName : colNames) {
            String metaSql = "SELECT typeof(\"" + colName + "\"), length(CAST(\"" + colName
                    + "\" AS BLOB)) FROM \"" + tableName + "\" ORDER BY " + orderBySql
                    + " LIMIT 1 OFFSET " + rowOffset;
            String sqlType;
            long byteLen;
            try (android.database.Cursor mc = db.rawQuery(metaSql, null)) {
                if (!mc.moveToFirst()) {
                    throw new KanataDurableTxControl.TxControlException("INTEGRITY_FAILED",
                            "Chunked fallback row missing in " + tableName + " at offset " + rowOffset);
                }
                sqlType = mc.getString(0);
                byteLen = mc.isNull(1) ? 0L : mc.getLong(1);
            }
            if ("null".equals(sqlType)) {
                out.write(0x00);
            } else if ("integer".equals(sqlType)) {
                String valSql = "SELECT \"" + colName + "\" FROM \"" + tableName + "\" ORDER BY "
                        + orderBySql + " LIMIT 1 OFFSET " + rowOffset;
                try (android.database.Cursor vc = db.rawQuery(valSql, null)) {
                    if (!vc.moveToFirst()) {
                        throw new KanataDurableTxControl.TxControlException("INTEGRITY_FAILED", "Chunked int missing");
                    }
                    out.write(0x01);
                    writeBE64(u64, vc.getLong(0));
                    out.write(u64, 0, 8);
                }
            } else if ("real".equals(sqlType)) {
                String valSql = "SELECT \"" + colName + "\" FROM \"" + tableName + "\" ORDER BY "
                        + orderBySql + " LIMIT 1 OFFSET " + rowOffset;
                try (android.database.Cursor vc = db.rawQuery(valSql, null)) {
                    if (!vc.moveToFirst()) {
                        throw new KanataDurableTxControl.TxControlException("INTEGRITY_FAILED", "Chunked float missing");
                    }
                    out.write(0x02);
                    double d = vc.getDouble(0);
                    long bits = Double.isNaN(d)
                            ? 0x7ff8000000000000L
                            : Double.doubleToLongBits(d == 0.0d ? 0.0d : d);
                    writeBE64(u64, bits);
                    out.write(u64, 0, 8);
                }
            } else if ("text".equals(sqlType) || "blob".equals(sqlType)) {
                out.write("text".equals(sqlType) ? 0x03 : 0x04);
                writeBE32(u64, (int) byteLen);
                out.write(u64, 0, 4);
                long copied = 0L;
                final int chunkMax = 131072;
                while (copied < byteLen) {
                    int take = (int) Math.min(chunkMax, byteLen - copied);
                    String chunkSql = "SELECT substr(CAST(\"" + colName + "\" AS BLOB), " + (copied + 1L)
                            + ", " + take + ") FROM \"" + tableName + "\" ORDER BY " + orderBySql
                            + " LIMIT 1 OFFSET " + rowOffset;
                    try (android.database.Cursor cc = db.rawQuery(chunkSql, null)) {
                        if (!cc.moveToFirst()) {
                            throw new KanataDurableTxControl.TxControlException("INTEGRITY_FAILED", "Chunk slice missing");
                        }
                        byte[] slice = cc.getBlob(0);
                        if (slice == null || slice.length != take) {
                            throw new KanataDurableTxControl.TxControlException("INTEGRITY_FAILED", "Chunk slice len mismatch");
                        }
                        out.write(slice, 0, take);
                    }
                    copied += take;
                }
            } else {
                throw new KanataDurableTxControl.TxControlException("INTEGRITY_FAILED",
                        "Unexpected SQLite typeof: " + sqlType);
            }
        }
    }

    private static void writeLengthPrefixedUtf8(MessageDigest md, byte[] u32, String text) {
        byte[] bytes = text == null ? new byte[0] : text.getBytes(StandardCharsets.UTF_8);
        writeBE32(u32, bytes.length);
        md.update(u32);
        md.update(bytes);
    }

    private static void writeBE32(byte[] buf, int val) {
        buf[0] = (byte) (val >>> 24);
        buf[1] = (byte) (val >>> 16);
        buf[2] = (byte) (val >>> 8);
        buf[3] = (byte) val;
    }

    private static void writeBE64(byte[] buf, long val) {
        buf[0] = (byte) (val >>> 56);
        buf[1] = (byte) (val >>> 48);
        buf[2] = (byte) (val >>> 40);
        buf[3] = (byte) (val >>> 32);
        buf[4] = (byte) (val >>> 24);
        buf[5] = (byte) (val >>> 16);
        buf[6] = (byte) (val >>> 8);
        buf[7] = (byte) val;
    }

    private static long scalarLong(SQLiteDatabase db, String sql) {
        try (android.database.Cursor c = db.rawQuery(sql, null)) {
            return c.moveToFirst() ? c.getLong(0) : -1L;
        }
    }

    private static String scalarString(SQLiteDatabase db, String sql) {
        try (android.database.Cursor c = db.rawQuery(sql, null)) {
            return c.moveToFirst() ? c.getString(0) : "";
        }
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    private static void deleteRecursiveQuiet(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) deleteRecursiveQuiet(c);
        }
        f.delete();
    }
}
