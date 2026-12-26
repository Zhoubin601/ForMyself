package com.yubin.formyself;

import android.content.Context;
import android.os.SystemClock;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * M6-03-R / G-04 / N-05 Native Durable Transaction Control Layer.
 *
 * Authoritative app-private no-backup transaction control root providing:
 * - Cross-process stable exclusive lock (FIX-04 invariant: control.lock is NEVER unlinked on close)
 * - Installation identity registry bound to protocol version bounds & AndroidKeyStore aliases
 * - Independent AndroidKeyStore 256-bit HMAC-SHA256 authentication for head, records, and registrations
 * - Independent AndroidKeyStore 256-bit AES-256-GCM encryption for sensitive recovery payloads
 * - Immutable content-addressed control records (records/<sha256>.json) + authoritative head.json
 * - Strictly serialized in-lock CAS state machine: GATE -> PREPARED -> DECISION(previous|target) -> FINALIZED
 * - Unified H-05 legacy restore artifact inventory across all 5 legacy paths
 * - Cross-process persistent writer fence shared by Todo/Widget, KanataSqlite, ArchiveFileBatch, and workers
 * - Unforgeable short-lived recovery capability tokens bound to (txnId, participant, operation, generation, owner, epoch)
 * - Immutable generation directories (generations/<generationId>/{kanata.db, envelope.json, generation-manifest.json})
 */
public final class KanataDurableTxControl {
    public static final int PROTOCOL_VERSION = 1;
    public static final int MIN_SUPPORTED_VERSION = 1;
    public static final int MAX_SUPPORTED_VERSION = 1;
    // Head-only version. Installation, immutable records, and MAC domains stay at v1.
    private static final int UNFINISHED_SYNTHETIC_ROTATION_HEAD_VERSION = 2;

    public static final String STATE_GATE = "GATE";
    public static final String STATE_PREPARED = "PREPARED";
    public static final String STATE_DECISION = "DECISION";
    public static final String STATE_FINALIZED = "FINALIZED";

    public static final String DIR_NONE = "";
    public static final String DIR_PREVIOUS = "previous";
    public static final String DIR_TARGET = "target";

    public static final String CLEANUP_NONE = "NONE";
    public static final String CLEANUP_PENDING = "PENDING";
    public static final String CLEANUP_COMPLETE = "COMPLETE";

    public static final String ROTATION_TX_KIND = "kanata-master-password-rotation";
    public static final String ROTATION_TX_SCOPE = "master-password-rotation-v1";
    public static final String NATIVE_ROTATION_PARTICIPANT = "kanata-sqlite";

    private static final String LEGACY_TARGET_VERIFIER = "recovery-verifier-target.json";

    public static boolean isValidCleanupStatus(String status) {
        return CLEANUP_NONE.equals(status)
                || CLEANUP_PENDING.equals(status)
                || CLEANUP_COMPLETE.equals(status);
    }

    public static boolean isValidScopeForKind(String kind, String scope) {
        if (ROTATION_TX_KIND.equals(kind)) {
            return ROTATION_TX_SCOPE.equals(scope);
        }
        return true;
    }

    public static void requireValidTransactionScope(String kind, String scope) throws TxControlException {
        if (ROTATION_TX_KIND.equals(kind) && !ROTATION_TX_SCOPE.equals(scope)) {
            throw new TxControlException("TX_CONTROL_SCOPE_INVALID",
                    "Transaction kind " + ROTATION_TX_KIND + " requires scope " + ROTATION_TX_SCOPE
                            + ", got: " + (scope == null || scope.isEmpty() ? "<missing>" : scope));
        }
    }

    public static final String OP_APPLY_GENERATION = "APPLY_GENERATION";
    public static final String OP_COMPENSATE_PARTICIPANT = "COMPENSATE_PARTICIPANT";
    public static final String OP_COMMIT_DECISION = "COMMIT_DECISION";
    public static final String OP_FINALIZE = "FINALIZE";
    public static final String OP_RECOVERY_TODO_CAS = "RECOVERY_TODO_CAS";
    public static final String OP_EXCLUSIVE_TX_WRITE = "EXCLUSIVE_TX_WRITE";

    public static final long DEFAULT_CAPABILITY_TTL_MS = 120_000L;

    public static final String[] LEGACY_RESTORE_FILES = new String[] {
            "restore-v1.enc",
            "restore-v1.commit",
            "restore-v1.tmp",
            "restore-v1.enc.commit",
            "restore-v1.enc.tmp"
    };

    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";
    static final String CONTROL_ROOT_NAME = "kanata-tx-control-v1";
    static final String LOCK_FILE_NAME = "control.lock";
    private static final String INSTALLATION_FILE_NAME = "installation.json";
    private static final String HEAD_FILE_NAME = "head.json";
    private static final String RECORDS_DIR_NAME = "records";
    private static final String PAYLOADS_DIR_NAME = "payloads";
    private static final String GENERATIONS_DIR_NAME = "generations";
    private static final String STAGING_REG_DIR_NAME = "staging-reg";
    private static final String RESERVATIONS_DIR_NAME = "reservations";
    private static final String VERIFIED_DECISIONS_DIR_NAME = "verified-decisions";

    private static final int MAX_CONTROL_FILE_BYTES = 512 * 1024;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final ConcurrentHashMap<String, ReentrantLock> PROCESS_LOCKS = new ConcurrentHashMap<>();
    private static final byte[] PROCESS_CAPABILITY_SECRET = randomBytes(32);
    private static volatile File TEST_CONTROL_ROOT_OVERRIDE = null;

    private KanataDurableTxControl() {}

    public static final class TxControlException extends Exception {
        public final String code;
        public final String detail;

        public TxControlException(String code, String message) {
            super(code + ": " + message);
            this.code = code;
            this.detail = message;
        }

        public TxControlException(String code, String message, Throwable cause) {
            super(code + ": " + message, cause);
            this.code = code;
            this.detail = message;
        }

        private TxControlException(String code, String detail, boolean exactCodeMessage) {
            super(exactCodeMessage ? code : (code + ": " + detail));
            this.code = code;
            this.detail = detail;
        }

        public static TxControlException withExactCodeMessage(String code, String detail) {
            return new TxControlException(code, detail, true);
        }
    }

    /** Optional deterministic fault hooks for N-05 and F03-04/07 verification; NONE in production. */
    public interface FaultInjector {
        FaultInjector NONE = new FaultInjector() {};

        default void beforeFileWrite(String targetLabel) throws IOException {}
        default void beforeFileFsync(String targetLabel) throws IOException {}
        default void beforeRename(String targetLabel) throws IOException {}
        default void beforeParentDirFsync(String targetLabel) throws IOException {}
        default void afterRenameBeforeReadback(String targetLabel) throws IOException {}
        default void beforeKeystoreAccess(String purpose) throws TxControlException {}
    }

    /** Keystore abstraction; default uses real AndroidKeyStore. */
    public interface KeyBackend {
        void ensureKeysExist(String hmacAlias, String aeadAlias) throws TxControlException;
        boolean keysExist(String hmacAlias, String aeadAlias) throws TxControlException;
        byte[] hmacSha256(String hmacAlias, byte[] input) throws TxControlException;
        EncryptedPayload aeadEncrypt(String aeadAlias, byte[] plaintext, byte[] aad) throws TxControlException;
        byte[] aeadDecrypt(String aeadAlias, byte[] iv, byte[] ciphertext, byte[] aad) throws TxControlException;
    }

    public static final class EncryptedPayload {
        public final byte[] iv;
        public final byte[] ciphertext;

        public EncryptedPayload(byte[] iv, byte[] ciphertext) {
            this.iv = iv;
            this.ciphertext = ciphertext;
        }
    }

    /** Real AndroidKeyStore implementation compatible with API 24, 25, 33, 34+. */
    public static final class AndroidKeyStoreBackend implements KeyBackend {
        public static final AndroidKeyStoreBackend INSTANCE = new AndroidKeyStoreBackend();

        private AndroidKeyStoreBackend() {}

        private static KeyStore loadStore() throws TxControlException {
            try {
                KeyStore ks = KeyStore.getInstance(ANDROID_KEYSTORE);
                ks.load(null);
                return ks;
            } catch (Exception e) {
                throw new TxControlException("TX_CONTROL_KEY_UNAVAILABLE", "AndroidKeyStore load failed", e);
            }
        }

        @Override
        public void ensureKeysExist(String hmacAlias, String aeadAlias) throws TxControlException {
            KeyStore ks = loadStore();
            try {
                if (!ks.containsAlias(hmacAlias)) {
                    KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, ANDROID_KEYSTORE);
                    KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                            hmacAlias,
                            KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY)
                            .setKeySize(256)
                            .setDigests(KeyProperties.DIGEST_SHA256)
                            .build();
                    kg.init(spec);
                    kg.generateKey();
                }
                if (!ks.containsAlias(aeadAlias)) {
                    KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE);
                    KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                            aeadAlias,
                            KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                            .setKeySize(256)
                            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                            .setRandomizedEncryptionRequired(true)
                            .build();
                    kg.init(spec);
                    kg.generateKey();
                }
                // Verify both keys are actually usable right away.
                hmacSha256(hmacAlias, "ForMyself/TxControl/KeySelfTest".getBytes(StandardCharsets.UTF_8));
                EncryptedPayload probe = aeadEncrypt(
                        aeadAlias,
                        "probe".getBytes(StandardCharsets.UTF_8),
                        "ForMyself/TxControl/AeadSelfTest".getBytes(StandardCharsets.UTF_8));
                byte[] dec = aeadDecrypt(
                        aeadAlias,
                        probe.iv,
                        probe.ciphertext,
                        "ForMyself/TxControl/AeadSelfTest".getBytes(StandardCharsets.UTF_8));
                if (!Arrays.equals("probe".getBytes(StandardCharsets.UTF_8), dec)) {
                    throw new TxControlException("TX_CONTROL_KEY_UNAVAILABLE", "AEAD key self-test mismatch");
                }
            } catch (TxControlException e) {
                throw e;
            } catch (Exception e) {
                throw new TxControlException("TX_CONTROL_KEY_UNAVAILABLE", "AndroidKeyStore key generation failed", e);
            }
        }

        @Override
        public boolean keysExist(String hmacAlias, String aeadAlias) throws TxControlException {
            KeyStore ks = loadStore();
            try {
                return ks.containsAlias(hmacAlias) && ks.containsAlias(aeadAlias);
            } catch (Exception e) {
                throw new TxControlException("TX_CONTROL_KEY_UNAVAILABLE", "AndroidKeyStore containsAlias failed", e);
            }
        }

        @Override
        public byte[] hmacSha256(String hmacAlias, byte[] input) throws TxControlException {
            KeyStore ks = loadStore();
            try {
                KeyStore.Entry entry = ks.getEntry(hmacAlias, null);
                if (!(entry instanceof KeyStore.SecretKeyEntry)) {
                    throw new TxControlException("TX_CONTROL_KEY_UNAVAILABLE", "HMAC key missing: " + hmacAlias);
                }
                SecretKey key = ((KeyStore.SecretKeyEntry) entry).getSecretKey();
                Mac mac = Mac.getInstance("HmacSHA256");
                mac.init(key);
                return mac.doFinal(input);
            } catch (TxControlException e) {
                throw e;
            } catch (Exception e) {
                throw new TxControlException("TX_CONTROL_KEY_UNAVAILABLE", "HMAC-SHA256 compute failed", e);
            }
        }

        @Override
        public EncryptedPayload aeadEncrypt(String aeadAlias, byte[] plaintext, byte[] aad) throws TxControlException {
            KeyStore ks = loadStore();
            try {
                KeyStore.Entry entry = ks.getEntry(aeadAlias, null);
                if (!(entry instanceof KeyStore.SecretKeyEntry)) {
                    throw new TxControlException("TX_CONTROL_KEY_UNAVAILABLE", "AEAD key missing: " + aeadAlias);
                }
                SecretKey key = ((KeyStore.SecretKeyEntry) entry).getSecretKey();
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, key);
                if (aad != null && aad.length > 0) {
                    cipher.updateAAD(aad);
                }
                byte[] ct = cipher.doFinal(plaintext);
                byte[] iv = cipher.getIV();
                if (iv == null || iv.length != 12) {
                    throw new TxControlException("TX_CONTROL_KEY_UNAVAILABLE", "Unexpected GCM IV length");
                }
                return new EncryptedPayload(iv, ct);
            } catch (TxControlException e) {
                throw e;
            } catch (Exception e) {
                throw new TxControlException("TX_CONTROL_KEY_UNAVAILABLE", "AEAD encrypt failed", e);
            }
        }

        @Override
        public byte[] aeadDecrypt(String aeadAlias, byte[] iv, byte[] ciphertext, byte[] aad) throws TxControlException {
            KeyStore ks = loadStore();
            try {
                KeyStore.Entry entry = ks.getEntry(aeadAlias, null);
                if (!(entry instanceof KeyStore.SecretKeyEntry)) {
                    throw new TxControlException("TX_CONTROL_KEY_UNAVAILABLE", "AEAD key missing: " + aeadAlias);
                }
                SecretKey key = ((KeyStore.SecretKeyEntry) entry).getSecretKey();
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
                if (aad != null && aad.length > 0) {
                    cipher.updateAAD(aad);
                }
                return cipher.doFinal(ciphertext);
            } catch (TxControlException e) {
                throw e;
            } catch (Exception e) {
                throw new TxControlException("TX_CONTROL_AUTH_FAILED", "AEAD decrypt/auth failed", e);
            }
        }
    }

    /** Stable cross-process + in-process exclusive lock handle. NEVER unlinks control.lock on close. */
    public static final class StableControlLock implements AutoCloseable {
        public final File lockFile;
        public final long dev;
        public final long ino;
        private final ReentrantLock processLock;
        private final RandomAccessFile raf;
        private final FileChannel channel;
        private final FileLock fileLock;
        private boolean closed = false;

        private StableControlLock(
                File lockFile,
                long dev,
                long ino,
                ReentrantLock processLock,
                RandomAccessFile raf,
                FileChannel channel,
                FileLock fileLock) {
            this.lockFile = lockFile;
            this.dev = dev;
            this.ino = ino;
            this.processLock = processLock;
            this.raf = raf;
            this.channel = channel;
            this.fileLock = fileLock;
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            try {
                if (fileLock != null && fileLock.isValid()) {
                    fileLock.release();
                }
            } catch (Exception ignored) {
            }
            try {
                if (channel != null) {
                    channel.close();
                }
            } catch (Exception ignored) {
            }
            try {
                if (raf != null) {
                    raf.close();
                }
            } catch (Exception ignored) {
            }
            // FIX-04 invariant: NEVER unlink lockFile on close.
            processLock.unlock();
        }
    }

    public static final class LegacyInventory {
        public final boolean clean;
        public final boolean hasMainEnc;
        public final boolean hasCommitMarker;
        public final boolean hasTmp;
        public final boolean hasNativeEncCommit;
        public final boolean hasNativeEncTmp;
        public final boolean orphanOrConflict;
        public final String status;
        public final List<String> presentFiles;

        LegacyInventory(
                boolean clean,
                boolean hasMainEnc,
                boolean hasCommitMarker,
                boolean hasTmp,
                boolean hasNativeEncCommit,
                boolean hasNativeEncTmp,
                boolean orphanOrConflict,
                String status,
                List<String> presentFiles) {
            this.clean = clean;
            this.hasMainEnc = hasMainEnc;
            this.hasCommitMarker = hasCommitMarker;
            this.hasTmp = hasTmp;
            this.hasNativeEncCommit = hasNativeEncCommit;
            this.hasNativeEncTmp = hasNativeEncTmp;
            this.orphanOrConflict = orphanOrConflict;
            this.status = status;
            this.presentFiles = Collections.unmodifiableList(presentFiles);
        }

        public JSONObject toJson() throws Exception {
            JSONArray arr = new JSONArray();
            for (String f : presentFiles) arr.put(f);
            return new JSONObject()
                    .put("clean", clean)
                    .put("hasMainEnc", hasMainEnc)
                    .put("hasCommitMarker", hasCommitMarker)
                    .put("hasTmp", hasTmp)
                    .put("hasNativeEncCommit", hasNativeEncCommit)
                    .put("hasNativeEncTmp", hasNativeEncTmp)
                    .put("orphanOrConflict", orphanOrConflict)
                    .put("status", status)
                    .put("presentFiles", arr);
        }
    }

    public static final class GenerationRegistration {
        public final String generationId;
        public final boolean absent;
        public final String relativeDir;
        public final String dbSha256Hex;
        public final String envelopeSha256Hex;
        public final String schemaFingerprint;
        public final String cipherProfile;
        public final String kekBindingDomain;
        public final String datasetIdentity;
        public final long totalBusinessRows;
        public final int tableCount;

        public GenerationRegistration(
                String generationId,
                boolean absent,
                String relativeDir,
                String dbSha256Hex,
                String envelopeSha256Hex,
                String schemaFingerprint,
                String cipherProfile,
                String kekBindingDomain,
                String datasetIdentity,
                long totalBusinessRows,
                int tableCount) {
            this.generationId = generationId;
            this.absent = absent;
            this.relativeDir = relativeDir == null ? "" : relativeDir;
            this.dbSha256Hex = dbSha256Hex == null ? "" : dbSha256Hex;
            this.envelopeSha256Hex = envelopeSha256Hex == null ? "" : envelopeSha256Hex;
            this.schemaFingerprint = schemaFingerprint == null ? "" : schemaFingerprint;
            this.cipherProfile = cipherProfile == null ? "" : cipherProfile;
            this.kekBindingDomain = kekBindingDomain == null ? "" : kekBindingDomain;
            this.datasetIdentity = datasetIdentity == null ? "" : datasetIdentity;
            this.totalBusinessRows = totalBusinessRows;
            this.tableCount = tableCount;
        }

        public JSONObject toJson() throws Exception {
            return new JSONObject()
                    .put("generationId", generationId)
                    .put("absent", absent)
                    .put("relativeDir", relativeDir)
                    .put("dbSha256Hex", dbSha256Hex)
                    .put("envelopeSha256Hex", envelopeSha256Hex)
                    .put("schemaFingerprint", schemaFingerprint)
                    .put("cipherProfile", cipherProfile)
                    .put("kekBindingDomain", kekBindingDomain)
                    .put("datasetIdentity", datasetIdentity)
                    .put("totalBusinessRows", totalBusinessRows)
                    .put("tableCount", tableCount);
        }

        public static GenerationRegistration fromJson(JSONObject j) throws Exception {
            if (j == null) return null;
            return new GenerationRegistration(
                    j.getString("generationId"),
                    j.getBoolean("absent"),
                    j.optString("relativeDir", ""),
                    j.optString("dbSha256Hex", ""),
                    j.optString("envelopeSha256Hex", ""),
                    j.optString("schemaFingerprint", ""),
                    j.optString("cipherProfile", ""),
                    j.optString("kekBindingDomain", ""),
                    j.optString("datasetIdentity", ""),
                    j.optLong("totalBusinessRows", 0L),
                    j.optInt("tableCount", 0));
        }

        public static GenerationRegistration absentGeneration(String id) {
            return new GenerationRegistration(id, true, "", "", "", "", "", "", "absent", 0L, 0);
        }
    }

    public static final class ControlRecord {
        public final int protocolVersion;
        public final String installationId;
        public final long sequence;
        public final String txnId;
        public final String kind;
        public final String scope;
        public final List<String> participants;
        public final String ownerId;
        public final long epoch;
        public final String state;
        public final String decisionDirection;
        public final boolean abortOnly;
        public final String preparedDigest;
        public final GenerationRegistration previousGeneration;
        public final GenerationRegistration targetGeneration;
        public final String activeGenerationId;
        public final String inputDigest;
        public final String payloadId;
        public final String payloadOwnerId;
        public final long payloadEpoch;
        public final String cleanupStatus;
        public final List<String> cleanupPendingParticipants;
        public final List<String> cleanupCompletedParticipants;
        public final String progress;
        public final long updatedAtMs;
        public final String recordDigest;

        public ControlRecord(
                int protocolVersion,
                String installationId,
                long sequence,
                String txnId,
                String kind,
                String scope,
                List<String> participants,
                String ownerId,
                long epoch,
                String state,
                String decisionDirection,
                boolean abortOnly,
                String preparedDigest,
                GenerationRegistration previousGeneration,
                GenerationRegistration targetGeneration,
                String activeGenerationId,
                String inputDigest,
                String payloadId,
                String progress,
                long updatedAtMs,
                String recordDigest) {
            this(
                    protocolVersion,
                    installationId,
                    sequence,
                    txnId,
                    kind,
                    scope,
                    participants,
                    ownerId,
                    epoch,
                    state,
                    decisionDirection,
                    abortOnly,
                    preparedDigest,
                    previousGeneration,
                    targetGeneration,
                    activeGenerationId,
                    inputDigest,
                    payloadId,
                    "",
                    0L,
                    CLEANUP_NONE,
                    Collections.emptyList(),
                    Collections.emptyList(),
                    progress,
                    updatedAtMs,
                    recordDigest);
        }

        public ControlRecord(
                int protocolVersion,
                String installationId,
                long sequence,
                String txnId,
                String kind,
                String scope,
                List<String> participants,
                String ownerId,
                long epoch,
                String state,
                String decisionDirection,
                boolean abortOnly,
                String preparedDigest,
                GenerationRegistration previousGeneration,
                GenerationRegistration targetGeneration,
                String activeGenerationId,
                String inputDigest,
                String payloadId,
                String payloadOwnerId,
                long payloadEpoch,
                String cleanupStatus,
                List<String> cleanupPendingParticipants,
                List<String> cleanupCompletedParticipants,
                String progress,
                long updatedAtMs,
                String recordDigest) {
            this.protocolVersion = protocolVersion;
            this.installationId = installationId;
            this.sequence = sequence;
            this.txnId = txnId;
            this.kind = kind;
            this.scope = scope;
            this.participants = Collections.unmodifiableList(new ArrayList<>(participants));
            this.ownerId = ownerId;
            this.epoch = epoch;
            this.state = state;
            this.decisionDirection = decisionDirection == null ? "" : decisionDirection;
            this.abortOnly = abortOnly;
            this.preparedDigest = preparedDigest == null ? "" : preparedDigest;
            this.previousGeneration = previousGeneration;
            this.targetGeneration = targetGeneration;
            this.activeGenerationId = activeGenerationId == null ? "" : activeGenerationId;
            this.inputDigest = inputDigest == null ? "" : inputDigest;
            this.payloadId = payloadId == null ? "" : payloadId;
            this.payloadOwnerId = payloadOwnerId == null ? "" : payloadOwnerId;
            this.payloadEpoch = payloadEpoch;
            this.cleanupStatus = cleanupStatus == null ? CLEANUP_NONE : cleanupStatus;
            this.cleanupPendingParticipants = cleanupPendingParticipants == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(cleanupPendingParticipants));
            this.cleanupCompletedParticipants = cleanupCompletedParticipants == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(cleanupCompletedParticipants));
            this.progress = progress == null ? "" : progress;
            this.updatedAtMs = updatedAtMs;
            this.recordDigest = recordDigest == null ? "" : recordDigest;
        }

        public JSONObject toCanonicalJson() throws Exception {
            JSONArray pArr = new JSONArray();
            for (String p : participants) pArr.put(p);
            JSONArray cpPendingArr = new JSONArray();
            for (String p : cleanupPendingParticipants) cpPendingArr.put(p);
            JSONArray cpDoneArr = new JSONArray();
            for (String p : cleanupCompletedParticipants) cpDoneArr.put(p);
            JSONObject obj = new JSONObject();
            obj.put("abortOnly", abortOnly);
            obj.put("activeGenerationId", activeGenerationId);
            obj.put("cleanupCompletedParticipants", cpDoneArr);
            obj.put("cleanupPendingParticipants", cpPendingArr);
            obj.put("cleanupStatus", cleanupStatus);
            obj.put("decisionDirection", decisionDirection);
            obj.put("epoch", epoch);
            obj.put("inputDigest", inputDigest);
            obj.put("installationId", installationId);
            obj.put("kind", kind);
            obj.put("ownerId", ownerId);
            obj.put("participants", pArr);
            obj.put("payloadEpoch", payloadEpoch);
            obj.put("payloadId", payloadId);
            obj.put("payloadOwnerId", payloadOwnerId);
            obj.put("preparedDigest", preparedDigest);
            obj.put("previousGeneration", previousGeneration != null ? previousGeneration.toJson() : JSONObject.NULL);
            obj.put("progress", progress);
            obj.put("protocolVersion", protocolVersion);
            obj.put("scope", scope);
            obj.put("sequence", sequence);
            obj.put("state", state);
            obj.put("targetGeneration", targetGeneration != null ? targetGeneration.toJson() : JSONObject.NULL);
            obj.put("txnId", txnId);
            obj.put("updatedAtMs", updatedAtMs);
            return obj;
        }

        public JSONObject toSummaryJson() throws Exception {
            return toCanonicalJson().put("recordDigest", recordDigest);
        }

        static ControlRecord fromCanonicalJson(JSONObject obj, String recordDigest) throws Exception {
            JSONArray pArr = obj.getJSONArray("participants");
            List<String> parts = new ArrayList<>();
            for (int i = 0; i < pArr.length(); i++) {
                parts.add(pArr.getString(i));
            }
            List<String> cpPending = new ArrayList<>();
            if (obj.has("cleanupPendingParticipants") && !obj.isNull("cleanupPendingParticipants")) {
                JSONArray cpPendingArr = obj.getJSONArray("cleanupPendingParticipants");
                for (int i = 0; i < cpPendingArr.length(); i++) {
                    cpPending.add(cpPendingArr.getString(i));
                }
            }
            List<String> cpDone = new ArrayList<>();
            if (obj.has("cleanupCompletedParticipants") && !obj.isNull("cleanupCompletedParticipants")) {
                JSONArray cpDoneArr = obj.getJSONArray("cleanupCompletedParticipants");
                for (int i = 0; i < cpDoneArr.length(); i++) {
                    cpDone.add(cpDoneArr.getString(i));
                }
            }
            String parsedCleanupStatus = CLEANUP_NONE;
            if (obj.has("cleanupStatus") && !obj.isNull("cleanupStatus")) {
                Object rawStatus = obj.get("cleanupStatus");
                if (!(rawStatus instanceof String)) {
                    throw new TxControlException("TX_CONTROL_CLEANUP_STATE_INVALID",
                            "cleanupStatus must be a string");
                }
                parsedCleanupStatus = (String) rawStatus;
            }
            JSONObject prevObj = obj.isNull("previousGeneration") ? null : obj.getJSONObject("previousGeneration");
            JSONObject targObj = obj.isNull("targetGeneration") ? null : obj.getJSONObject("targetGeneration");
            return new ControlRecord(
                    obj.getInt("protocolVersion"),
                    obj.getString("installationId"),
                    obj.getLong("sequence"),
                    obj.getString("txnId"),
                    obj.getString("kind"),
                    obj.isNull("scope") ? "" : obj.optString("scope", ""),
                    parts,
                    obj.getString("ownerId"),
                    obj.getLong("epoch"),
                    obj.getString("state"),
                    obj.optString("decisionDirection", ""),
                    obj.optBoolean("abortOnly", false),
                    obj.optString("preparedDigest", ""),
                    GenerationRegistration.fromJson(prevObj),
                    GenerationRegistration.fromJson(targObj),
                    obj.optString("activeGenerationId", ""),
                    obj.optString("inputDigest", ""),
                    obj.optString("payloadId", ""),
                    obj.isNull("payloadOwnerId") ? "" : obj.optString("payloadOwnerId", ""),
                    obj.optLong("payloadEpoch", 0L),
                    parsedCleanupStatus,
                    cpPending,
                    cpDone,
                    obj.optString("progress", ""),
                    obj.optLong("updatedAtMs", 0L),
                    recordDigest);
        }
    }

    public static final class InstallationRegistry {
        public final int protocolVersion;
        public final int minSupportedVersion;
        public final int maxSupportedVersion;
        public final String installationId;
        public final String packageName;
        public final String hmacKeyAlias;
        public final String aeadKeyAlias;
        public final long createdAtMs;

        InstallationRegistry(
                int protocolVersion,
                int minSupportedVersion,
                int maxSupportedVersion,
                String installationId,
                String packageName,
                String hmacKeyAlias,
                String aeadKeyAlias,
                long createdAtMs) {
            this.protocolVersion = protocolVersion;
            this.minSupportedVersion = minSupportedVersion;
            this.maxSupportedVersion = maxSupportedVersion;
            this.installationId = installationId;
            this.packageName = packageName;
            this.hmacKeyAlias = hmacKeyAlias;
            this.aeadKeyAlias = aeadKeyAlias;
            this.createdAtMs = createdAtMs;
        }
    }

    public static final class AuthoritativeState {
        public final boolean initialized;
        public final boolean blocked;
        public final String recoveryAction;
        public final String reasonCode;
        public final InstallationRegistry installation;
        public final ControlRecord headRecord;
        public final LegacyInventory legacyInventory;

        AuthoritativeState(
                boolean initialized,
                boolean blocked,
                String recoveryAction,
                String reasonCode,
                InstallationRegistry installation,
                ControlRecord headRecord,
                LegacyInventory legacyInventory) {
            this.initialized = initialized;
            this.blocked = blocked;
            this.recoveryAction = recoveryAction;
            this.reasonCode = reasonCode;
            this.installation = installation;
            this.headRecord = headRecord;
            this.legacyInventory = legacyInventory;
        }

        public JSONObject toJson() throws Exception {
            JSONObject out = new JSONObject();
            out.put("initialized", initialized);
            out.put("blocked", blocked);
            out.put("recoveryAction", recoveryAction);
            out.put("reasonCode", reasonCode);
            out.put("legacyInventory", legacyInventory.toJson());
            if (installation != null) {
                out.put("installationId", installation.installationId);
                out.put("protocolVersion", installation.protocolVersion);
            }
            if (headRecord != null) {
                out.put("headRecord", headRecord.toSummaryJson());
                out.put("activeGenerationId", headRecord.activeGenerationId);
                out.put("sequence", headRecord.sequence);
                out.put("state", headRecord.state);
                out.put("kind", headRecord.kind);
                out.put("scope", headRecord.scope);
                out.put("abortOnly", headRecord.abortOnly);
                out.put("txnId", headRecord.txnId);
                out.put("decisionDirection", headRecord.decisionDirection);
                out.put("recordDigest", headRecord.recordDigest);
                out.put("preparedDigest", headRecord.preparedDigest);
                out.put("ownerId", headRecord.ownerId);
                out.put("epoch", headRecord.epoch);
                out.put("payloadOwnerId", headRecord.payloadOwnerId);
                out.put("payloadEpoch", headRecord.payloadEpoch);
                out.put("cleanupStatus", headRecord.cleanupStatus);
                JSONArray cpPending = new JSONArray();
                for (String p : headRecord.cleanupPendingParticipants) cpPending.put(p);
                out.put("cleanupPendingParticipants", cpPending);
                JSONArray cpDone = new JSONArray();
                for (String p : headRecord.cleanupCompletedParticipants) cpDone.put(p);
                out.put("cleanupCompletedParticipants", cpDone);
            }
            return out;
        }
    }

    /** Short-lived unforgeable Native recovery capability token. */
    public static final class RecoveryCapability {
        public final String tokenId;
        public final String txnId;
        public final String participantId;
        public final String operation;
        public final String generationId;
        public final String ownerId;
        public final long epoch;
        public final long issuedAtElapsedMs;
        public final long expiresAtElapsedMs;
        public final String macHex;

        RecoveryCapability(
                String tokenId,
                String txnId,
                String participantId,
                String operation,
                String generationId,
                String ownerId,
                long epoch,
                long issuedAtElapsedMs,
                long expiresAtElapsedMs,
                String macHex) {
            this.tokenId = tokenId;
            this.txnId = txnId;
            this.participantId = participantId;
            this.operation = operation;
            this.generationId = generationId;
            this.ownerId = ownerId;
            this.epoch = epoch;
            this.issuedAtElapsedMs = issuedAtElapsedMs;
            this.expiresAtElapsedMs = expiresAtElapsedMs;
            this.macHex = macHex;
        }

        public JSONObject toJson() throws Exception {
            return new JSONObject()
                    .put("tokenId", tokenId)
                    .put("txnId", txnId)
                    .put("participantId", participantId)
                    .put("operation", operation)
                    .put("generationId", generationId)
                    .put("ownerId", ownerId)
                    .put("epoch", epoch)
                    .put("issuedAtElapsedMs", issuedAtElapsedMs)
                    .put("expiresAtElapsedMs", expiresAtElapsedMs)
                    .put("macHex", macHex);
        }

        public static RecoveryCapability fromJson(JSONObject obj) throws TxControlException {
            if (obj == null) {
                throw new TxControlException("RECOVERY_CAPABILITY_INVALID", "Capability JSON is null");
            }
            try {
                return new RecoveryCapability(
                        obj.getString("tokenId"),
                        obj.getString("txnId"),
                        obj.getString("participantId"),
                        obj.getString("operation"),
                        obj.optString("generationId", ""),
                        obj.getString("ownerId"),
                        obj.getLong("epoch"),
                        obj.getLong("issuedAtElapsedMs"),
                        obj.getLong("expiresAtElapsedMs"),
                        obj.getString("macHex"));
            } catch (Exception e) {
                throw new TxControlException("RECOVERY_CAPABILITY_INVALID", "Malformed capability JSON", e);
            }
        }
    }

    public static final class GenerationReservation {
        public final String generationId;
        public final String ownerTaskId;
        public final String ownerId;
        public final String reservationToken;
        public final File generationDir;
        public final boolean createdDirectory;

        GenerationReservation(
                String generationId,
                String ownerTaskId,
                String ownerId,
                String reservationToken,
                File generationDir,
                boolean createdDirectory) {
            this.generationId = generationId;
            this.ownerTaskId = ownerTaskId;
            this.ownerId = ownerId;
            this.reservationToken = reservationToken;
            this.generationDir = generationDir;
            this.createdDirectory = createdDirectory;
        }
    }

    public static void setTestControlRootOverride(File controlRoot) {
        if (BuildConfig.KANATA_M2_SYNTHETIC) {
            TEST_CONTROL_ROOT_OVERRIDE = controlRoot;
        }
    }

    public static File effectiveControlRoot(Context context) {
        if (BuildConfig.KANATA_M2_SYNTHETIC) {
            File ov = TEST_CONTROL_ROOT_OVERRIDE;
            if (ov != null) return ov;
        }
        return defaultControlRoot(context);
    }

    public static File defaultControlRoot(Context context) {
        return new File(context.getNoBackupFilesDir(), CONTROL_ROOT_NAME);
    }

    public static String defaultHmacAlias(Context context) {
        return "com.yubin.formyself.txcontrol.hmac.v1." + context.getPackageName();
    }

    public static String defaultAeadAlias(Context context) {
        return "com.yubin.formyself.txcontrol.aead.v1." + context.getPackageName();
    }

    public static File generationDir(File controlRoot, String generationId) throws TxControlException {
        validateSafeId(generationId, "INVALID_GENERATION_ID");
        File genRoot = new File(controlRoot, GENERATIONS_DIR_NAME);
        File target = new File(genRoot, generationId);
        try {
            String rootCanonical = genRoot.getCanonicalPath();
            String targetCanonical = target.getCanonicalPath();
            if (!targetCanonical.equals(rootCanonical + File.separator + generationId)) {
                throw new TxControlException("INVALID_GENERATION_PATH", "Generation path escapes root");
            }
        } catch (IOException e) {
            throw new TxControlException("IO_FAILED", "Canonical path check failed", e);
        }
        return target;
    }

    public static File generationDbFile(File controlRoot, String generationId) throws TxControlException {
        return new File(generationDir(controlRoot, generationId), "kanata.db");
    }

    public static File generationEnvelopeFile(File controlRoot, String generationId) throws TxControlException {
        return new File(generationDir(controlRoot, generationId), "envelope.json");
    }

    public static File generationManifestFile(File controlRoot, String generationId) throws TxControlException {
        return new File(generationDir(controlRoot, generationId), "generation-manifest.json");
    }

    /**
     * Unified H-05 inventory across all 5 legacy restore files.
     * Never deletes any file on inspection and never upgrades an unauthenticated legacy commit marker.
     */
    public static LegacyInventory inspectLegacyRestoreArtifacts(Context context) {
        File formyselfDir = new File(context.getFilesDir(), "formyself");
        List<String> present = new ArrayList<>();
        boolean hasMainEnc = false;
        boolean hasCommit = false;
        boolean hasTmp = false;
        boolean hasEncCommit = false;
        boolean hasEncTmp = false;
        boolean ioError = false;

        try {
            int dirMode = lstatMode(formyselfDir);
            if (dirMode != 0 && !OsConstants.S_ISDIR(dirMode)) {
                return new LegacyInventory(false, false, false, false, false, false, true,
                        "LEGACY_DIR_CORRUPT", Collections.singletonList("formyself"));
            }
            if (dirMode != 0) {
                for (String name : LEGACY_RESTORE_FILES) {
                    File f = new File(formyselfDir, name);
                    int mode = lstatMode(f);
                    if (mode != 0) {
                        present.add(name);
                        if (!OsConstants.S_ISREG(mode)) {
                            ioError = true;
                        }
                        if ("restore-v1.enc".equals(name)) hasMainEnc = true;
                        else if ("restore-v1.commit".equals(name)) hasCommit = true;
                        else if ("restore-v1.tmp".equals(name)) hasTmp = true;
                        else if ("restore-v1.enc.commit".equals(name)) hasEncCommit = true;
                        else if ("restore-v1.enc.tmp".equals(name)) hasEncTmp = true;
                    }
                }
            }
        } catch (ErrnoException e) {
            ioError = true;
        }

        if (ioError) {
            return new LegacyInventory(false, hasMainEnc, hasCommit, hasTmp, hasEncCommit, hasEncTmp, true,
                    "LEGACY_IO_OR_TYPE_ERROR", present);
        }
        if (present.isEmpty()) {
            return new LegacyInventory(true, false, false, false, false, false, false, "CLEAN", present);
        }
        // Orphan markers or native-suffix conflicts must always block!
        boolean orphanOrConflict = hasEncCommit || hasEncTmp || (!hasMainEnc && (hasCommit || hasTmp));
        String status = orphanOrConflict ? "LEGACY_ORPHAN_OR_CONFLICT" : "LEGACY_PENDING";
        return new LegacyInventory(false, hasMainEnc, hasCommit, hasTmp, hasEncCommit, hasEncTmp,
                orphanOrConflict, status, present);
    }

    /**
     * Acquire the cross-process + in-process stable exclusive lock for the control root.
     * Note: Creates controlRoot directory ONLY when createDir=true; read-only callers on
     * uninitialized production APKs can check existence without creating directories.
     */
    public static StableControlLock acquireControlLock(File controlRoot) throws TxControlException {
        return acquireControlLock(controlRoot, true);
    }

    // Existing authority only: never create a missing root or lock for native writes.
    static StableControlLock acquireExistingControlLock(File controlRoot) throws TxControlException {
        return acquireControlLock(controlRoot, false);
    }

    private static StableControlLock acquireControlLock(File controlRoot, boolean create)
            throws TxControlException {
        try {
            if (create) ensureDirectoryWithParentSync(controlRoot, FaultInjector.NONE);
            File lockFile = new File(controlRoot, LOCK_FILE_NAME);
            String key = lockFile.getCanonicalPath();
            ReentrantLock procLock = PROCESS_LOCKS.computeIfAbsent(key, k -> new ReentrantLock(true));
            if (procLock.isHeldByCurrentThread()) {
                procLock.lock();
                try {
                    StructStat st = Os.lstat(lockFile.getPath());
                    return new StableControlLock(lockFile, st.st_dev, st.st_ino, procLock, null, null, null);
                } catch (Exception e) {
                    procLock.unlock();
                    throw new TxControlException("TX_LOCK_FAILED", "Failed to stat reentrant control.lock", e);
                }
            }
            procLock.lock();
            RandomAccessFile raf = null;
            FileChannel ch = null;
            FileLock fl = null;
            try {
                if (create) {
                    raf = new RandomAccessFile(lockFile, "rw");
                    ch = raf.getChannel();
                } else {
                    ch = FileChannel.open(lockFile.toPath(), java.nio.file.StandardOpenOption.READ,
                            java.nio.file.StandardOpenOption.WRITE, java.nio.file.LinkOption.NOFOLLOW_LINKS);
                }
                fl = ch.lock();
                StructStat st = Os.lstat(lockFile.getPath());
                return new StableControlLock(lockFile, st.st_dev, st.st_ino, procLock, raf, ch, fl);
            } catch (Exception e) {
                try { if (fl != null && fl.isValid()) fl.release(); } catch (Exception ignored) {}
                try { if (ch != null) ch.close(); } catch (Exception ignored) {}
                try { if (raf != null) raf.close(); } catch (Exception ignored) {}
                procLock.unlock();
                throw new TxControlException("TX_LOCK_FAILED", "Failed to acquire control.lock", e);
            }
        } catch (TxControlException e) {
            throw e;
        } catch (Exception e) {
            throw new TxControlException("TX_LOCK_FAILED", "Failed to prepare control lock dir", e);
        }
    }

    /** Functional interface for work executed inside the shared cross-process control lock. */
    @FunctionalInterface
    public interface LockedWork<T> {
        T run() throws Exception;
    }

    /**
     * Execute an ordinary write operation atomically under the shared cross-process control.lock
     * after proving the durable transaction fence is clear (state == FINALIZED and legacy clean).
     * When the durable control root has NOT been initialized (standard unactivated legacy APK),
     * runs legacyCheckOnly without creating directories or Keystore keys.
     */
    static void requireNoOrdinaryEnrollmentIntent(Context context) throws TxControlException {
        if (KanataP7SettingsStorageRoute.blocksOrdinaryWritesForEnrollment(context)) {
            throw TxControlException.withExactCodeMessage("RESTORE_RECOVERY_REQUIRED",
                    "P7_ORDINARY_ENROLLMENT_PENDING");
        }
    }

    public static <T> T executeOrdinaryWriteUnderFence(
            Context context,
            File controlRoot,
            boolean blockOnLegacyPending,
            LockedWork<T> work) throws Exception {
        requireNoOrdinaryEnrollmentIntent(context);
        LegacyInventory legacy = inspectLegacyRestoreArtifacts(context);
        if (legacy.orphanOrConflict) {
            throw TxControlException.withExactCodeMessage("RESTORE_RECOVERY_REQUIRED",
                    "Legacy restore artifact conflict/orphan: " + legacy.status);
        }
        int rootMode;
        try {
            rootMode = lstatMode(controlRoot);
        } catch (ErrnoException e) {
            throw new TxControlException("TX_CONTROL_BLOCKED", "Unable to inspect control root", e);
        }
        if (rootMode == 0) {
            requireNoOrdinaryEnrollmentIntent(context);
            if (blockOnLegacyPending && !legacy.clean) {
                throw TxControlException.withExactCodeMessage("RESTORE_RECOVERY_REQUIRED",
                        "Legacy restore pending: " + legacy.status);
            }
            return work.run();
        }
        if (!OsConstants.S_ISDIR(rootMode)) {
            throw new TxControlException("TX_CONTROL_CORRUPT", "Control root is not a directory");
        }
        try (StableControlLock ignored = acquireControlLock(controlRoot)) {
            requireNoOrdinaryEnrollmentIntent(context);
            AuthoritativeState state = probeLocked(context, controlRoot, AndroidKeyStoreBackend.INSTANCE, FaultInjector.NONE);
            if (state.blocked) {
                throw TxControlException.withExactCodeMessage("RESTORE_RECOVERY_REQUIRED",
                        "Durable tx control fence active: " + state.reasonCode + " (" + state.recoveryAction + ")");
            }
            return work.run();
        }
    }

    /**
     * Execute a recovery-scoped write operation atomically under control.lock after verifying an
     * unforgeable Native RecoveryCapability bound to (txnId, participant, operation, generation, owner, epoch).
     */
    public static <T> T executeRecoveryWriteWithCapability(
            Context context,
            File controlRoot,
            RecoveryCapability capability,
            String requiredParticipant,
            String requiredOperation,
            KeyBackend keyBackend,
            LockedWork<T> work) throws Exception {
        try (StableControlLock ignored = acquireControlLock(controlRoot)) {
            verifyRecoveryCapabilityLocked(
                    context, controlRoot, capability, requiredParticipant, requiredOperation, keyBackend);
            return work.run();
        }
    }

    /**
     * Production-safe cross-process ordinary write fence check.
     *
     * Rules:
     * 1. Always runs unified H-05 5-path legacy restore artifact inventory.
     *    Any legacy pending journal or orphan/conflict marker immediately blocks ordinary writes.
     * 2. If the new durable control root does NOT exist (standard unactivated legacy APK),
     *    returns without creating directories or Keystore keys.
     * 3. If the new durable control root EXISTS, acquires control.lock, authenticates installation,
     *    head, and current control record via AndroidKeyStore HMAC-SHA256, and requires
     *    state == FINALIZED with zero conflicts. Any active GATE/PREPARED/DECISION or corruption
     *    immediately rejects ordinary writes.
     */
    public static void assertOrdinaryWriteAllowed(Context context) throws TxControlException {
        assertOrdinaryWriteAllowed(context, defaultControlRoot(context), AndroidKeyStoreBackend.INSTANCE, FaultInjector.NONE);
    }

    public static void assertOrdinaryWriteAllowed(
            Context context,
            File controlRoot,
            KeyBackend keyBackend,
            FaultInjector faults) throws TxControlException {
        requireNoOrdinaryEnrollmentIntent(context);
        LegacyInventory legacy = inspectLegacyRestoreArtifacts(context);
        if (!legacy.clean) {
            throw TxControlException.withExactCodeMessage("RESTORE_RECOVERY_REQUIRED",
                    "Legacy restore artifact gate active: " + legacy.status);
        }
        int rootMode;
        try {
            rootMode = lstatMode(controlRoot);
        } catch (ErrnoException e) {
            throw new TxControlException("TX_CONTROL_BLOCKED", "Unable to inspect control root", e);
        }
        if (rootMode == 0) {
            return; // Uninitialized standard legacy APK: zero side effects.
        }
        if (!OsConstants.S_ISDIR(rootMode)) {
            throw new TxControlException("TX_CONTROL_CORRUPT", "Control root is not a directory");
        }
        try (StableControlLock ignored = acquireControlLock(controlRoot)) {
            AuthoritativeState state = probeLocked(context, controlRoot, keyBackend, faults);
            if (state.blocked) {
                throw TxControlException.withExactCodeMessage("RESTORE_RECOVERY_REQUIRED",
                        "Durable tx control fence active: " + state.reasonCode + " (" + state.recoveryAction + ")");
            }
        }
    }

    /**
     * Explicitly initialize a brand-new durable transaction control root.
     *
     * G-04 strict rule: NEVER silently re-initialize an already registered or partially damaged root!
     * Only allowed when neither installation.json nor head.json nor records/ entries exist.
     */
    @FunctionalInterface
    private interface BeforeGenesis {
        // Empty for existing QA generation-only initialization; native fresh Auth returns its exact frame digest.
        String materialize() throws Exception;
    }

    @FunctionalInterface
    private interface BeforeGenesisHead {
        void pin(ControlRecord genesis, String digest) throws Exception;
    }

    /** Existing callers keep their original semantics and cannot register an enrollment callback. */
    public static AuthoritativeState initializeControlRoot(
            Context context,
            File controlRoot,
            String hmacAlias,
            String aeadAlias,
            String initialActiveGenerationId,
            GenerationRegistration initialActiveGen,
            KeyBackend keyBackend,
            FaultInjector faults) throws TxControlException {
        return initializeControlRootWithMaterial(context, controlRoot, hmacAlias, aeadAlias,
                initialActiveGenerationId, initialActiveGen, keyBackend, faults, null);
    }

    /**
     * Isolated QA first enrollment only. The stage is not a control authority and carries
     * no installation key alias. Retain the actual target control.lock inode. Once an
     * authenticated install record exists, any failure before HEAD is durably blocked.
     * The ordinary package has no caller or permission to perform this transfer.
     */
    static AuthoritativeState publishP7QaFirstGeneration(Context context, File stage,
            GenerationRegistration generation, Runnable assertCurrent) throws Exception {
        if (context == null || stage == null || generation == null || generation.absent || assertCurrent == null
                || context.isDeviceProtectedStorage()
                || !KanataSqliteActivationPolicy.P7_PACKAGE_NAME.equals(BuildConfig.APPLICATION_ID)
                || !KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(BuildConfig.DEBUG,
                    BuildConfig.KANATA_P7_SYNTHETIC, BuildConfig.KANATA_M2_SYNTHETIC, context.getPackageName())) {
            throw new IOException("P7_BOOTSTRAP_IDENTITY_REJECTED");
        }
        File base = context.getNoBackupFilesDir().getCanonicalFile();
        File target = defaultControlRoot(context);
        if (!base.equals(stage.getParentFile().getCanonicalFile())
                || !base.equals(target.getParentFile().getCanonicalFile())
                || !stage.getName().matches("\\.kanata-p7-stage-[0-9]+")
                || !stage.getCanonicalFile().equals(new File(base, stage.getName()))
                || !OsConstants.S_ISDIR(lstatMode(stage))) throw new IOException("P7_BOOTSTRAP_STAGE_REJECTED");
        File from = generationDir(stage, generation.generationId);
        if (!OsConstants.S_ISDIR(lstatMode(from.getParentFile()))
                || !OsConstants.S_ISDIR(lstatMode(from))) throw new IOException("P7_BOOTSTRAP_STAGE_REJECTED");
        for (File material : new File[] { generationDbFile(stage, generation.generationId),
                generationEnvelopeFile(stage, generation.generationId),
                generationManifestFile(stage, generation.generationId) }) {
            if (!OsConstants.S_ISREG(lstatMode(material))) throw new IOException("P7_BOOTSTRAP_STAGE_REJECTED");
        }
        verifyGenerationMaterialsOnDisk(stage, generation);
        assertCurrent.run();

        if (!onlyVerifiedP7QaUninitializedRootEntries(target)) throw new IOException("P7_BOOTSTRAP_ROOT_EXISTS");
        try (StableControlLock rootLock = acquireControlLock(target)) {
            if (!onlyVerifiedP7QaUninitializedRootEntries(target)) throw new IOException("P7_BOOTSTRAP_ROOT_EXISTS");
            File targetLock = new File(target, LOCK_FILE_NAME);
            Runnable requireCurrent = () -> {
                assertCurrent.run();
                try {
                    var now = Os.lstat(targetLock.getPath());
                    if (!OsConstants.S_ISREG(now.st_mode) || now.st_dev != rootLock.dev || now.st_ino != rootLock.ino) {
                        throw new IllegalStateException("P7_BOOTSTRAP_LOCK_CHANGED");
                    }
                } catch (ErrnoException rejected) {
                    throw new IllegalStateException("P7_BOOTSTRAP_LOCK_CHANGED", rejected);
                }
            };
            requireCurrent.run();
            if (!KanataSqlitePlugin.isP7LegacyAndRecoveryInventoryClean(context)) {
                throw new IOException("P7_BOOTSTRAP_INVENTORY_UNVERIFIED");
            }
            FaultInjector publishGuard = new FaultInjector() {
                @Override public void beforeRename(String label) throws IOException {
                    if ("installation".equals(label) || "head".equals(label)) {
                        requireCurrent.run();
                        if (!KanataSqlitePlugin.isP7LegacyAndRecoveryInventoryClean(context)) {
                            throw new IOException("P7_BOOTSTRAP_INVENTORY_UNVERIFIED");
                        }
                    }
                }
            };

            var opened = initializeControlRootWithMaterial(context, target, defaultHmacAlias(context),
                    defaultAeadAlias(context), generation.generationId, generation,
                    AndroidKeyStoreBackend.INSTANCE, publishGuard, () -> {
                        requireCurrent.run();
                        var preHead = probeLocked(context, target, AndroidKeyStoreBackend.INSTANCE, FaultInjector.NONE);
                        if (!preHead.blocked || !"TX_CONTROL_HEAD_MISSING".equals(preHead.reasonCode)) {
                            throw new IOException("P7_BOOTSTRAP_PREHEAD_NOT_FENCED");
                        }
                        if (!preHead.legacyInventory.clean) throw new IOException("P7_BOOTSTRAP_OLD_STORAGE_PRESENT");
                        File destination = generationDir(target, generation.generationId);
                        if (lstatMode(destination) != 0 || !OsConstants.S_ISDIR(lstatMode(destination.getParentFile()))) {
                            throw new IOException("P7_BOOTSTRAP_STAGE_REJECTED");
                        }
                        // Both directories are app-private children of the same checked no-backup root.
                        // The stable writer lock excludes other eligible target publishers.
                        Os.rename(from.getPath(), destination.getPath());
                        fsyncDirectoryStrict(from.getParentFile());
                        fsyncDirectoryStrict(destination.getParentFile());
                        if (!OsConstants.S_ISDIR(lstatMode(destination))) throw new IOException("P7_BOOTSTRAP_STAGE_REJECTED");
                        for (File material : new File[] { generationDbFile(target, generation.generationId),
                                generationEnvelopeFile(target, generation.generationId),
                                generationManifestFile(target, generation.generationId) }) {
                            if (!OsConstants.S_ISREG(lstatMode(material))) throw new IOException("P7_BOOTSTRAP_STAGE_REJECTED");
                        }
                        verifyGenerationMaterialsOnDisk(target, generation);
                        requireCurrent.run();
                        return "";
                    });
            requireCurrent.run();
            if (!opened.initialized || opened.blocked || !"READY".equals(opened.recoveryAction)
                    || opened.headRecord == null || !generation.generationId.equals(opened.headRecord.activeGenerationId)) {
                throw new IOException("P7_BOOTSTRAP_NOT_FINALIZED");
            }
            android.util.Log.w("KanataP7Install", "P7_FIRST_INSTALL_STABLE_LOCK_HEAD_LAST");
            return opened;
        }
    }

    private static final String QA_FRESH_AUTH_FILE = "p7-native-fresh-auth.v1";
    private static final byte[] QA_FRESH_AUTH_DOMAIN =
            "ForMyself/P7QaNativeFreshAuth/v1\0".getBytes(StandardCharsets.UTF_8);

    private static void requireQaNativeFreshEnrollment(Context context) throws IOException {
        if (context == null || context.isDeviceProtectedStorage()
                || !KanataSqliteActivationPolicy.P7_PACKAGE_NAME.equals(BuildConfig.APPLICATION_ID)
                || !KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(BuildConfig.DEBUG,
                    BuildConfig.KANATA_P7_SYNTHETIC, BuildConfig.KANATA_M2_SYNTHETIC, context.getPackageName())) {
            throw new IOException("P7_FRESH_AUTH_IDENTITY_REJECTED");
        }
    }

    static File qaNativeFreshEnrollmentRoot(Context context, String laneId) throws IOException {
        requireQaNativeFreshEnrollment(context);
        if (laneId == null || !laneId.matches("[a-f0-9]{32}")) throw new IOException("P7_FRESH_AUTH_LANE_INVALID");
        return new File(context.getNoBackupFilesDir().getCanonicalFile(), "p7-native-fresh-auth-" + laneId);
    }

    private static byte[] freshQaAuthAad(String install, String gen, String lane) {
        byte[] tail = (install + "\0" + gen + "\0" + lane).getBytes(StandardCharsets.UTF_8);
        byte[] result = Arrays.copyOf(QA_FRESH_AUTH_DOMAIN, QA_FRESH_AUTH_DOMAIN.length + tail.length);
        System.arraycopy(tail, 0, result, QA_FRESH_AUTH_DOMAIN.length, tail.length);
        return result;
    }

    /** QA-only detached first-install: Auth verifier and genesis are published under the same stable lock. */
    static void installQaNativeFreshEnrollment(Context context, String laneId, File stage,
            GenerationRegistration generation, byte[] verifier, Runnable requireForeground) throws Exception {
        File root = qaNativeFreshEnrollmentRoot(context, laneId);
        File parent = root.getParentFile();
        if (stage == null || verifier == null || verifier.length > 256 || verifier.length == 0
                || requireForeground == null || generation == null || generation.absent
                || !stage.getName().matches("\\.kanata-p7-stage-[0-9]+")
                || !stage.getCanonicalFile().equals(new File(parent, stage.getName()))
                || !OsConstants.S_ISDIR(lstatMode(stage))
                || !onlyVerifiedP7QaUninitializedRootEntries(root)) throw new IOException("P7_FRESH_AUTH_STAGE_INVALID");
        File source = generationDir(stage, generation.generationId);
        if (!OsConstants.S_ISDIR(lstatMode(source.getParentFile())) || !OsConstants.S_ISDIR(lstatMode(source))) {
            throw new IOException("P7_FRESH_AUTH_STAGE_INVALID");
        }
        requireQaFreshGenerationFiles(stage, generation);
        verifyGenerationMaterialsOnDisk(stage, generation);
        var keys = AndroidKeyStoreBackend.INSTANCE;
        String hmac = defaultHmacAlias(context) + "-native-fresh-" + laneId;
        String aead = defaultAeadAlias(context) + "-native-fresh-" + laneId;
        try (StableControlLock lock = acquireControlLock(root)) {
            if (!onlyVerifiedP7QaUninitializedRootEntries(root)) throw new IOException("P7_FRESH_AUTH_LANE_OCCUPIED");
            Runnable current = () -> {
                requireForeground.run();
                try {
                    var identity = Os.lstat(new File(root, LOCK_FILE_NAME).getPath());
                    if (!OsConstants.S_ISREG(identity.st_mode) || identity.st_ino != lock.ino || identity.st_dev != lock.dev) {
                        throw new IllegalStateException("P7_FRESH_AUTH_LOCK_CHANGED");
                    }
                } catch (ErrnoException refused) { throw new IllegalStateException("P7_FRESH_AUTH_LOCK_CHANGED", refused); }
            };
            FaultInjector fences = new FaultInjector() {
                @Override public void beforeRename(String label) {
                    if ("installation".equals(label) || "head".equals(label)) current.run();
                }
            };
            current.run();
            var finalState = initializeControlRootWithMaterial(context, root, hmac, aead,
                    generation.generationId, generation, keys, fences, () -> {
                        current.run();
                        var fenced = probeLocked(context, root, keys, FaultInjector.NONE);
                        if (!fenced.blocked || !"TX_CONTROL_HEAD_MISSING".equals(fenced.reasonCode)
                                || fenced.installation == null || !hmac.equals(fenced.installation.hmacKeyAlias)
                                || !aead.equals(fenced.installation.aeadKeyAlias)) throw new IOException("P7_FRESH_AUTH_NOT_FENCED");
                        File dest = generationDir(root, generation.generationId);
                        if (lstatMode(dest) != 0 || !OsConstants.S_ISDIR(lstatMode(dest.getParentFile()))) {
                            throw new IOException("P7_FRESH_AUTH_STAGE_INVALID");
                        }
                        Os.rename(source.getPath(), dest.getPath());
                        fsyncDirectoryStrict(source.getParentFile());
                        fsyncDirectoryStrict(dest.getParentFile());
                        requireQaFreshGenerationFiles(root, generation);
                        verifyGenerationMaterialsOnDisk(root, generation);
                        byte[] aad = freshQaAuthAad(fenced.installation.installationId, generation.generationId, laneId);
                        File auth = new File(dest, QA_FRESH_AUTH_FILE);
                        if (lstatMode(auth) != 0) throw new IOException("P7_FRESH_AUTH_ARTIFACT_PRESENT");
                        var scope = KanataP7EnrollmentAuthRecord.Scope.genesis(context.getPackageName(),
                                fenced.installation.installationId, generation.generationId, generation.datasetIdentity,
                                generation.envelopeSha256Hex);
                        byte[] material = KanataP7EnrollmentAuthRecord.encode(scope, verifier);
                        KanataDurableTxControl.EncryptedPayload encrypted;
                        try { encrypted = keys.aeadEncrypt(aead, material, aad); }
                        finally { Arrays.fill(material, (byte) 0); }
                        var frame = new JSONObject()
                                .put("iv", Base64.encodeToString(encrypted.iv, Base64.NO_WRAP))
                                .put("ciphertext", Base64.encodeToString(encrypted.ciphertext, Base64.NO_WRAP));
                        writeAtomicDurableVerified(auth, frame.toString().getBytes(StandardCharsets.US_ASCII),
                                "p7-fresh-auth", fences);
                        byte[] readback = readQaFreshVerifier(auth, aead, aad, keys, scope);
                        try {
                            if (!MessageDigest.isEqual(readback, verifier)) throw new IOException("P7_FRESH_AUTH_READBACK_MISMATCH");
                        } finally { Arrays.fill(readback, (byte) 0); }
                        current.run();
                        return sha256Hex(readBoundedFile(auth, 2048));
                    });
            if (!finalState.initialized || finalState.blocked || finalState.headRecord == null
                    || !generation.generationId.equals(finalState.headRecord.activeGenerationId)) {
                throw new IOException("P7_FRESH_AUTH_NOT_READY");
            }
        }
    }

    // Isolated successor proof: never admitted by the ordinary authoritative reader.
    static void publishQaCredentialSuccessor(Context context, String lane, FaultInjector fault) throws Exception {
        if (android.os.Build.VERSION.SDK_INT != 34) throw new IOException("P7_QA_SUCCESSOR_API");
        File root = qaNativeFreshEnrollmentRoot(context, lane);
        if (!root.equals(root.getCanonicalFile()) || !OsConstants.S_ISDIR(lstatMode(root))) {
            throw new IOException("P7_QA_SUCCESSOR_ROOT");
        }
        var keys = AndroidKeyStoreBackend.INSTANCE;
        try (StableControlLock lock = acquireControlLock(root)) {
            var state = probeLocked(context, root, keys, FaultInjector.NONE);
            if (!state.initialized || state.blocked || state.headRecord == null
                    || state.installation == null || state.headRecord.sequence != 0
                    || !root.equals(root.getCanonicalFile())) throw new IOException("P7_QA_SUCCESSOR_BASE");
            var original = state.headRecord;
            var install = state.installation;
            File frames = new File(root, "qa-credential-frames");
            if (lstatMode(frames) == 0) { Os.mkdir(frames.getPath(), 0700); fsyncDirectoryStrict(root); }
            fsyncDirectoryStrict(root);
            var registration = authenticatedCredentialGenesisRegistration(state, context.getPackageName());
            if (registration == null) throw new IOException("P7_QA_SUCCESSOR_BASE");
            var scope = KanataP7EnrollmentAuthRecord.Scope.genesis(context.getPackageName(),
                    install.installationId, registration.generationId, registration.datasetIdentity,
                    registration.envelopeSha256Hex);
            byte[] verifier = readQaFreshVerifier(new File(generationDir(root, original.activeGenerationId),
                    QA_FRESH_AUTH_FILE), install.aeadKeyAlias,
                    freshQaAuthAad(install.installationId, original.activeGenerationId, lane), keys, scope);
            byte[] material = null;
            byte[] ref;
            try {
                material = KanataP7CredentialAuthMaterial.encodeVerifier(verifier);
                ref = KanataP7CredentialEnvelope.sealAndStageLocked(frames, install.installationId,
                        1L, original.activeGenerationId, install.aeadKeyAlias, keys, material);
            } finally {
                Arrays.fill(verifier, (byte) 0);
                if (material != null) Arrays.fill(material, (byte) 0);
            }
            var record = original.toCanonicalJson().put("sequence", 1L)
                    .put("kind", "qa-native-credential-successor");
            KanataP7CredentialHeadBinding.bindBody(record, ref, install.installationId,
                    1L, original.activeGenerationId, 1L);
            byte[] encoded = buildAuthenticatedEnvelope(keys, fault, install.hmacKeyAlias,
                    install.installationId, "record", record);
            String digest = sha256Hex(encoded);
            writeAtomicDurableVerified(new File(new File(root, RECORDS_DIR_NAME), digest + ".json"),
                    encoded, "qa-credential-record", fault);
            var head = new JSONObject().put("activeGenerationId", original.activeGenerationId)
                    .put("installationId", install.installationId).put("protocolVersion", PROTOCOL_VERSION)
                    .put("recordDigest", digest).put("sequence", 1L).put("updatedAtMs", original.updatedAtMs);
            KanataP7CredentialHeadBinding.bindBody(head, ref, install.installationId,
                    1L, original.activeGenerationId, 1L);
            var lockStat = Os.lstat(new File(root, LOCK_FILE_NAME).getPath());
            if (!OsConstants.S_ISREG(lockStat.st_mode) || lockStat.st_dev != lock.dev
                    || lockStat.st_ino != lock.ino) throw new IOException("P7_QA_SUCCESSOR_LOCK");
            writeAtomicDurableVerified(new File(root, HEAD_FILE_NAME), buildAuthenticatedEnvelope(keys,
                    fault, install.hmacKeyAlias, install.installationId, "head", head), "qa-credential-head", fault);
        }
    }

    // A credential check may span an unlocked password derivation. Pin the pair of private
    // files in addition to the authenticated HEAD; equal bytes alone do not prove continuity.
    private record P7CredentialFilePin(long device, long inode, long size) {
        static P7CredentialFilePin capture(File file) throws Exception {
            StructStat stat = Os.lstat(file.getPath());
            if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_nlink != 1 || stat.st_size <= 0) {
                throw new IOException("P7_CREDENTIAL_FILE_UNAVAILABLE");
            }
            return new P7CredentialFilePin(stat.st_dev, stat.st_ino, stat.st_size);
        }
    }

    private static final class QaSuccessorAuthSnapshot {
        final long dev, ino;
        final P7CredentialFilePin database, envelope;
        final String digest, installationId;
        final JSONObject header;
        final byte[] plaintext;

        QaSuccessorAuthSnapshot(StableControlLock lock, String digest, String installationId,
                JSONObject header, byte[] plaintext, P7CredentialFilePin database,
                P7CredentialFilePin envelope) {
            this.database = database;
            this.envelope = envelope;
            this.installationId = installationId;
            this.header = header;
            this.dev = lock.dev;
            this.ino = lock.ino;
            this.digest = digest;
            this.plaintext = plaintext;
        }

        void wipe() { Arrays.fill(plaintext, (byte) 0); }
    }

    // The expected database generation comes from the independently authenticated v1 checkpoint.
    // This diagnostic returns only a boolean; it does not make ordinary readers or writers eligible.
    static boolean verifyQaCredentialSuccessor(Context context, String lane, String expectedGeneration,
            char[] password) throws Exception {
        return verifyQaCredentialSuccessor(context, lane, expectedGeneration, password, () -> true);
    }

    // Only a cheap in-memory lifecycle check is permitted under the lock.
    // This remains a detached proof; it does not grant ordinary authority.
    static boolean verifyQaCredentialSuccessor(Context context, String lane, String expectedGeneration,
            char[] password, java.util.function.BooleanSupplier ownerCurrent) throws Exception {
        if (android.os.Build.VERSION.SDK_INT != 34) throw new IOException("P7_QA_SUCCESSOR_API");
        File root = qaNativeFreshEnrollmentRoot(context, lane);
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
                || password == null || password.length < 4 || password.length > 1024
                || ownerCurrent == null || !ownerCurrent.getAsBoolean()) return false;
        if (!root.equals(root.getCanonicalFile()) || !OsConstants.S_ISDIR(lstatMode(root))) {
            throw new IOException("P7_QA_SUCCESSOR_ROOT");
        }
        var keys = AndroidKeyStoreBackend.INSTANCE;
        QaSuccessorAuthSnapshot earlier;
        try (StableControlLock lock = acquireControlLock(root)) {
            earlier = readQaSuccessorAuthLocked(context, root, lock, lane, expectedGeneration, keys);
        }
        if (earlier == null) return false;
        try {
            // Password KDF never holds up control readers/writers.
            if (!ownerCurrent.getAsBoolean() || !KanataP7CredentialAuthMaterial.verifyPassword(earlier.plaintext, password)
                    || !ownerCurrent.getAsBoolean()) return false;
            try (var nativeKey = KanataP7NativeReadOnlyOpenKey.deriveOutsideLock(password, earlier.header);
                 StableControlLock lock = acquireControlLock(root)) {
                if (!ownerCurrent.getAsBoolean() || earlier.dev != lock.dev || earlier.ino != lock.ino) return false;
                if (!matchesQaSuccessorSnapshot(earlier,
                        readQaSuccessorAuthLocked(context, root, lock, lane, expectedGeneration, keys))) return false;
                if (!ownerCurrent.getAsBoolean()) return false;
                try (var db = nativeKey.openPinnedReadOnly(generationDbFile(root, expectedGeneration));
                     var schema = db.rawQuery("SELECT count(*) FROM sqlite_master WHERE type='table'", new Object[0]);
                     var integrity = db.rawQuery("PRAGMA cipher_integrity_check", new Object[0]);
                     var structure = db.rawQuery("PRAGMA quick_check(1)", new Object[0])) {
                    // Check both encrypted pages and SQLite's logical structure before accepting readback.
                    if (!schema.moveToFirst() || schema.getInt(0) < 50 || integrity.moveToFirst()
                            || !structure.moveToFirst() || !"ok".equals(structure.getString(0))
                            || structure.moveToNext()) return false;
                }
                return ownerCurrent.getAsBoolean() && matchesQaSuccessorSnapshot(earlier,
                        readQaSuccessorAuthLocked(context, root, lock, lane, expectedGeneration, keys))
                        && ownerCurrent.getAsBoolean();
            }
        } finally { earlier.wipe(); }
    }

    private static boolean matchesQaSuccessorSnapshot(QaSuccessorAuthSnapshot earlier,
            QaSuccessorAuthSnapshot current) {
        if (current == null) return false;
        try {
            return earlier.dev == current.dev && earlier.ino == current.ino
                    && earlier.installationId.equals(current.installationId)
                    && earlier.digest.equals(current.digest)
                    && earlier.database.equals(current.database)
                    && earlier.envelope.equals(current.envelope)
                    && MessageDigest.isEqual(earlier.plaintext, current.plaintext);
        } finally { current.wipe(); }
    }

    private static QaSuccessorAuthSnapshot readQaSuccessorAuthLocked(Context context, File root,
            StableControlLock lock, String lane, String expectedGeneration, KeyBackend keys) throws Exception {
        StructStat liveLock = Os.lstat(new File(root, LOCK_FILE_NAME).getPath());
        if (!root.equals(root.getCanonicalFile()) || !OsConstants.S_ISREG(liveLock.st_mode)
                || liveLock.st_dev != lock.dev || liveLock.st_ino != lock.ino) return null;
        var blocked = probeLocked(context, root, keys, FaultInjector.NONE);
        var install = blocked.installation;
        if (!blocked.blocked || !"TX_CONTROL_UNSUPPORTED_VERSION".equals(blocked.reasonCode)
                || install == null || !install.hmacKeyAlias.equals(defaultHmacAlias(context) + "-native-fresh-" + lane)
                || !install.aeadKeyAlias.equals(defaultAeadAlias(context) + "-native-fresh-" + lane)) return null;
        var pair = readP7AuthenticatedCredentialBodiesLocked(root, lock, install, keys);
        if (pair == null) return null;
        var head = pair.head();
        var record = pair.record();
        String digest = pair.digest();
        if (!"qa-native-credential-successor".equals(record.opt("kind"))) return null;
        byte[] ref = KanataP7CredentialHeadBinding.requirePair(head, record, install.installationId,
                1L, expectedGeneration, 1L, digest);
        // In this detached successor format the retained v1 registration is the active database.
        var selected = ControlRecord.fromCanonicalJson(record, digest);
        var registration = selected.previousGeneration;
        if (!STATE_FINALIZED.equals(selected.state) || registration == null || registration.absent
                || !expectedGeneration.equals(registration.generationId)
                || registration.dbSha256Hex.isEmpty() || registration.envelopeSha256Hex.isEmpty()) return null;
        requireQaFreshGenerationFiles(root, registration);
        File generationDirectory = generationDir(root, expectedGeneration);
        for (String sidecar : new String[]{"envelope.json.bak", "envelope.json.new",
                "kanata.db-wal", "kanata.db-shm", "kanata.db-journal"}) {
            if (lstatMode(new File(generationDirectory, sidecar)) != 0) return null;
        }
        File dbFile = generationDbFile(root, expectedGeneration);
        File envelopeFile = generationEnvelopeFile(root, expectedGeneration);
        var dbPin = P7CredentialFilePin.capture(dbFile);
        var envelopePin = P7CredentialFilePin.capture(envelopeFile);
        verifyGenerationMaterialsOnDisk(root, registration);
        JSONObject header = KanataKeyEnvelope.readHeader(new android.util.AtomicFile(envelopeFile));
        if (!dbPin.equals(P7CredentialFilePin.capture(dbFile))
                || !envelopePin.equals(P7CredentialFilePin.capture(envelopeFile))) return null;
        byte[] plaintext = KanataP7CredentialEnvelope.readAndOpenLocked(new File(root, "qa-credential-frames"),
                ref, install.installationId, 1L, expectedGeneration, install.aeadKeyAlias, keys);
        return new QaSuccessorAuthSnapshot(lock, digest, install.installationId, header, plaintext,
                dbPin, envelopePin);
    }

    private record P7AuthenticatedCredentialBodies(JSONObject head, JSONObject record, String digest) {}

    // Authenticates envelopes and their immutable reference only. The caller holds the
    // verified stable lock and must independently admit the install, protocol, and generation.
    private static P7AuthenticatedCredentialBodies readP7AuthenticatedCredentialBodiesLocked(
            File root, StableControlLock lock, InstallationRegistry install, KeyBackend keys) throws Exception {
        if (!isP7CredentialControlLockCurrent(root, lock)) return null;
        var head = readAndVerifyAuthenticatedEnvelope(new File(root, HEAD_FILE_NAME), keys, FaultInjector.NONE,
                install.hmacKeyAlias, install.installationId, "head");
        Object rawDigest = head.opt("recordDigest");
        if (!(rawDigest instanceof String) || !((String) rawDigest).matches("[a-f0-9]{64}")) return null;
        String digest = (String) rawDigest;
        File recordFile = new File(new File(root, RECORDS_DIR_NAME), digest + ".json");
        if (!OsConstants.S_ISREG(lstatMode(recordFile))) return null;
        byte[] bytes = readBoundedFile(recordFile, MAX_CONTROL_FILE_BYTES);
        if (!digest.equals(sha256Hex(bytes))) return null;
        var record = verifyAuthenticatedEnvelopeBytes(bytes, keys, FaultInjector.NONE,
                install.hmacKeyAlias, install.installationId, "record");
        return isP7CredentialControlLockCurrent(root, lock)
                ? new P7AuthenticatedCredentialBodies(head, record, digest) : null;
    }

    /**
     * Read-only, ordinary fresh-install evidence before staging or publication begins.
     * Caller must separately check release approval and a live native user action. This
     * method neither takes a lock nor drains/reopens writers, and a true result does not
     * authorize publication or replace a later fenced transaction-bound check.
     */
    static boolean observeOrdinaryFreshInputsLocked(Context context, StableControlLock lock,
            long sqliteEpoch, long writerEpoch) {
        if (context == null || lock == null || context.isDeviceProtectedStorage()
                || !"com.yubin.formyself".equals(context.getPackageName())
                || !"com.yubin.formyself".equals(BuildConfig.APPLICATION_ID)
                || BuildConfig.KANATA_M2_SYNTHETIC || BuildConfig.KANATA_P7_SYNTHETIC) return false;
        try {
            var data = context.getDataDir();
            if (data == null || !data.isAbsolute()) return false;
            data = data.getCanonicalFile();
            File noBackup = new File(data, "no_backup");
            if (!OsConstants.S_ISDIR(lstatMode(noBackup))) return false;
            File root = new File(noBackup, CONTROL_ROOT_NAME);
            if (!ordinaryFreshDiskAndWriterFence(root, noBackup, lock, sqliteEpoch, writerEpoch)) return false;

            KanataSqlitePlugin.requireOrdinaryFreshChatFiles(new File(data, "files"));
            File preferencesDir = new File(data, "shared_prefs");
            int preferencesMode = lstatMode(preferencesDir);
            if (preferencesMode != 0 && !OsConstants.S_ISDIR(preferencesMode)) return false;
            KanataSqlitePlugin.requireOrdinaryFreshPreferences(new File(preferencesDir, "CapacitorStorage.xml"));

            return ordinaryFreshDiskAndWriterFence(root, noBackup, lock, sqliteEpoch, writerEpoch);
        } catch (Exception | LinkageError unverified) {
            return false;
        }
    }

    /**
     * Reserved for ordinary enrollment orchestration, after separately checking release
     * approval and native user intent. A marker is a write veto, not an Auth record.
     * No failure here authorizes deleting it or restoring regular writes.
     */
    private static void createOrdinaryEnrollmentIntentLocked(Context context, StableControlLock lock,
            long sqliteEpoch, long writerEpoch) throws Exception {
        if (!observeOrdinaryFreshInputsLocked(context, lock, sqliteEpoch, writerEpoch)) {
            throw new IOException("P7_ORDINARY_ENROLLMENT_PREFLIGHT_REFUSED");
        }
        File noBackup = new File(context.getDataDir().getCanonicalFile(), "no_backup");
        File root = new File(noBackup, CONTROL_ROOT_NAME);
        persistP7EnrollmentIntentSentinel(noBackup);
        if (lock.fileLock == null || !lock.fileLock.isValid()
                || !isP7CredentialControlLockCurrent(root, lock)
                || !KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(sqliteEpoch)
                || !KanataDurableWriterCoordinator.isClosedAndDrainedAt(writerEpoch)) {
            throw new IOException("P7_ORDINARY_ENROLLMENT_FENCE_CHANGED");
        }
    }

    private static final String ORDINARY_REHEARSAL_SUFFIX = "-ordinary-enrollment-rehearsal";
    private static final String ORDINARY_REHEARSAL_AUTH_FILE = "p7-ordinary-native-auth.v1";
    private static final String ORDINARY_REHEARSAL_REASON = "P7_ORDINARY_REHEARSAL_VETO";
    private static final String ORDINARY_RESUME_INTENT_FILE = "ordinary-enrollment-resume.v1";
    private static final String ORDINARY_RESUME_PURPOSE = "ordinary-enrollment-rehearsal-resume";

    private static final String ORDINARY_WRITER_PREPARATION = "ordinary-writer-preparation.v1";
    private static final String ORDINARY_WRITER_PURPOSE = "ordinary-writer-rehearsal-preparation";
    private static final String ORDINARY_WRITER_REASON = "P7_ORDINARY_WRITER_PREPARED_VETO";
    private static final String ORDINARY_ACTIVE_REHEARSAL = "ordinary-writer-active.v1";
    private static final String ORDINARY_ACTIVE_PURPOSE = "ordinary-active-writer-rehearsal";
    private static final String ORDINARY_ACTIVE_REASON = "P7_ORDINARY_ACTIVE_REHEARSAL_VETO";

    private static byte[] ordinaryRehearsalAad(String installation, String generation) {
        return ("ForMyself/P7/OrdinaryEnrollmentRehearsal/v1\0" + installation + "\0" + generation)
                .getBytes(StandardCharsets.US_ASCII);
    }

    /**
     * Exact disposable ordinary instrumentation only. The ordinary route stays vetoed
     * even after an authenticated genesis readback. No production entry may invoke this
     * method, and the rehearsal cannot clear the ordinary enrollment intent.
     */
    static AuthoritativeState publishOrdinaryEnrollmentRehearsal(Context context, Context testAssets,
            StableControlLock rootLock, long sqliteEpoch, long writerEpoch,
            KanataP7FirstGenerationStage.Staged candidate, byte[] verifier, boolean interruptBeforeHead)
            throws Exception {
        return publishOrdinaryEnrollmentRehearsal(context,testAssets,rootLock,sqliteEpoch,writerEpoch,candidate,verifier,interruptBeforeHead,()->true);
    }

    static AuthoritativeState publishOrdinaryEnrollmentRehearsal(Context context, Context testAssets,
            StableControlLock rootLock,long sqliteEpoch,long writerEpoch,
            KanataP7FirstGenerationStage.Staged candidate,byte[] verifier,boolean interruptBeforeHead,
            java.util.function.BooleanSupplier nativeConsent)throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, testAssets);
        if(nativeConsent==null||!nativeConsent.getAsBoolean())throw new IOException("P7_ORDINARY_ENROLLMENT_CONSENT_REVOKED");
        if (candidate == null || candidate.registration == null || verifier == null
                || !KanataP7PersistedAuthProbe.isCanonicalNativeVerifier(new String(verifier, StandardCharsets.US_ASCII)))
            throw new IOException("P7_ORDINARY_REHEARSAL_INPUT");
        var registration = candidate.registration;
        File root = defaultControlRoot(context).getCanonicalFile();
        File stage = candidate.root.getCanonicalFile();
        if (!stage.getParentFile().equals(context.getCacheDir().getCanonicalFile())
                || !stage.getName().matches("p7-ordinary-stage-rehearsal-[0-9]+"))
            throw new IOException("P7_ORDINARY_REHEARSAL_STAGE");
        KanataP7FirstGenerationStage.verifySealedMaterial(stage, registration);
        if(!nativeConsent.getAsBoolean())throw new IOException("P7_ORDINARY_ENROLLMENT_CONSENT_REVOKED");
        createOrdinaryEnrollmentIntentLocked(context, rootLock, sqliteEpoch, writerEpoch);
        File sentinel = new File(context.getNoBackupFilesDir(), KanataP7SettingsStorageRoute.ORDINARY_ENROLLMENT_INTENT);
        StructStat marker = Os.lstat(sentinel.getPath());
        String hmac = defaultHmacAlias(context) + ORDINARY_REHEARSAL_SUFFIX;
        String aead = defaultAeadAlias(context) + ORDINARY_REHEARSAL_SUFFIX;
        var keys = AndroidKeyStoreBackend.INSTANCE;
        LockedWork<Void> requireCurrent = () -> {
            if(!nativeConsent.getAsBoolean())throw new IOException("P7_ORDINARY_ENROLLMENT_CONSENT_REVOKED");
            var now = Os.lstat(sentinel.getPath());
            if (!OsConstants.S_ISREG(now.st_mode) || now.st_nlink != 1
                    || now.st_dev != marker.st_dev || now.st_ino != marker.st_ino
                    || rootLock.fileLock == null || !rootLock.fileLock.isValid()
                    || !isP7CredentialControlLockCurrent(root, rootLock)
                    || !KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(sqliteEpoch)
                    || !KanataDurableWriterCoordinator.isClosedAndDrainedAt(writerEpoch)
                    || !inspectLegacyRestoreArtifacts(context).clean) throw new IOException("P7_ORDINARY_REHEARSAL_FENCE_CHANGED");
            File data = context.getDataDir().getCanonicalFile();
            KanataSqlitePlugin.requireOrdinaryFreshChatFiles(new File(data, "files"));
            KanataSqlitePlugin.requireOrdinaryFreshPreferences(new File(new File(data, "shared_prefs"), "CapacitorStorage.xml"));
            return null;
        };
        FaultInjector fence = new FaultInjector() {
            @Override public void beforeRename(String label) throws IOException {
                if ("installation".equals(label) || "record".equals(label) || "head".equals(label)
                        || "p7-ordinary-rehearsal-auth".equals(label)||"ordinary-rehearsal-resume".equals(label)) {
                    try { requireCurrent.run(); }
                    catch (Exception refused) { throw new IOException("P7_ORDINARY_REHEARSAL_FENCE_CHANGED", refused); }
                    if ("head".equals(label) && interruptBeforeHead)
                        throw new IOException("P7_ORDINARY_REHEARSAL_SYNTHETIC_PRE_HEAD");
                }
            }
        };
        requireCurrent.run();
        var state = initializeControlRootWithMaterial(context, root, hmac, aead,
                registration.generationId, registration, keys, fence, () -> {
                    requireCurrent.run();
                    var pending = probeLocked(context, root, keys, FaultInjector.NONE);
                    if (!pending.blocked || !"TX_CONTROL_HEAD_MISSING".equals(pending.reasonCode)
                            || pending.installation == null || !hmac.equals(pending.installation.hmacKeyAlias)
                            || !aead.equals(pending.installation.aeadKeyAlias))
                        throw new IOException("P7_ORDINARY_REHEARSAL_PRE_HEAD");
                    var source = generationDir(stage, registration.generationId);
                    var destination = generationDir(root, registration.generationId);
                    if (lstatMode(destination) != 0 || !OsConstants.S_ISDIR(lstatMode(destination.getParentFile())))
                        throw new IOException("P7_ORDINARY_REHEARSAL_STAGE");
                    Os.rename(source.getPath(), destination.getPath());
                    fsyncDirectoryStrict(source.getParentFile());
                    fsyncDirectoryStrict(destination.getParentFile());
                    KanataP7FirstGenerationStage.verifySealedMaterial(root, registration);
                    var scope = KanataP7EnrollmentAuthRecord.Scope.genesis(context.getPackageName(),
                            pending.installation.installationId, registration.generationId, registration.datasetIdentity,
                            registration.envelopeSha256Hex);
                    byte[] aad = ordinaryRehearsalAad(pending.installation.installationId, registration.generationId);
                    byte[] material = KanataP7EnrollmentAuthRecord.encode(scope, verifier);
                    EncryptedPayload encrypted;
                    try { encrypted = keys.aeadEncrypt(aead, material, aad); }
                    finally { Arrays.fill(material, (byte) 0); }
                    File authFile = new File(destination, ORDINARY_REHEARSAL_AUTH_FILE);
                    if (lstatMode(authFile) != 0) throw new IOException("P7_ORDINARY_REHEARSAL_AUTH_EXISTS");
                    var frame = new JSONObject().put("iv", Base64.encodeToString(encrypted.iv, Base64.NO_WRAP))
                            .put("ciphertext", Base64.encodeToString(encrypted.ciphertext, Base64.NO_WRAP));
                    writeAtomicDurableVerified(authFile, frame.toString().getBytes(StandardCharsets.US_ASCII),
                            "p7-ordinary-rehearsal-auth", fence);
                    byte[] readback = readQaFreshVerifier(authFile, aead, aad, keys, scope);
                    try {
                        if (!MessageDigest.isEqual(readback, verifier)) throw new IOException("P7_ORDINARY_REHEARSAL_AUTH_MISMATCH");
                    } finally { Arrays.fill(readback, (byte) 0); }
                    requireCurrent.run();
                    return sha256Hex(readBoundedFile(authFile, 2048));
                }, (genesis, digest) -> {
                    requireCurrent.run();
                    File intent = new File(root, ORDINARY_RESUME_INTENT_FILE);
                    if (lstatMode(intent) != 0) throw new IOException("P7_ORDINARY_REHEARSAL_RESUME_EXISTS");
                    JSONObject body = new JSONObject().put("format", 1)
                            .put("installation", genesis.installationId)
                            .put("generation", genesis.activeGenerationId).put("recordDigest", digest)
                            .put("authDigest", genesis.inputDigest)
                            .put("lockDevice", rootLock.dev).put("lockInode", rootLock.ino)
                            .put("markerDevice", marker.st_dev).put("markerInode", marker.st_ino);
                    writeAtomicDurableVerified(intent, buildAuthenticatedEnvelope(keys, fence, hmac,
                            genesis.installationId, ORDINARY_RESUME_PURPOSE, body), "ordinary-rehearsal-resume", fence);
                    requireCurrent.run();
                });
        requireCurrent.run();
        if (!state.initialized || !state.blocked || !ORDINARY_REHEARSAL_REASON.equals(state.reasonCode)
                || state.headRecord == null || !registration.generationId.equals(state.headRecord.activeGenerationId))
            throw new IOException("P7_ORDINARY_REHEARSAL_OUTCOME");
        return state;
    }

    // Distinct signed disposable migration lane. Never treated as fresh enrollment,
    // native QA authority or a release-granted production route.
    private static final String LEGACY_MIGRATION_SUFFIX = "-ordinary-legacy-migration-rehearsal";
    private static final String LEGACY_MIGRATION_PROOF = "ordinary-legacy-migration-proof.v1";
    private static final String LEGACY_MIGRATION_AUTH = "p7-ordinary-legacy-native-auth.v1";
    private static final String LEGACY_MIGRATION_PURPOSE = "ordinary-legacy-migration-rehearsal";
    private static final String LEGACY_MIGRATION_REASON = "P7_ORDINARY_LEGACY_MIGRATION_VETO";

    private static byte[] legacyMigrationAad(String installation, String generation) {
        return ("ForMyself/P7/OrdinaryLegacyMigrationRehearsal/v1\0" + installation + "\0" + generation)
                .getBytes(StandardCharsets.US_ASCII);
    }
    private static boolean legacyMigrationAlias(Context context, InstallationRegistry installation) {
        return (defaultHmacAlias(context) + LEGACY_MIGRATION_SUFFIX).equals(installation.hmacKeyAlias)
                || (defaultAeadAlias(context) + LEGACY_MIGRATION_SUFFIX).equals(installation.aeadKeyAlias);
    }
    private static void requireMigrationFence(Context context, File root, StableControlLock lock,
            long sqliteEpoch, long writerEpoch, String verifier, Runnable current) throws Exception {
        current.run();
        var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
        if (lock.fileLock == null || !lock.fileLock.isValid() || !isP7CredentialControlLockCurrent(root, lock)
                || !KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(sqliteEpoch)
                || !KanataDurableWriterCoordinator.isClosedAndDrainedAt(writerEpoch)
                || !verifier.equals(KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll()))
                || !inspectLegacyRestoreArtifacts(context).clean) throw new IOException("P7_LEGACY_MIGRATION_FENCE");
    }

    /** First authenticated migration HEAD on the *actual* ordinary root, in a
     * signed disposable test only. Retain the old source and the sealed candidate.
     * The permanent pre-release marker and dedicated key aliases veto all ordinary writes. */
    static AuthoritativeState publishOrdinaryLegacyMigrationRehearsal(Context context, Context testAssets,
            StableControlLock lock, long sqliteEpoch, long writerEpoch,
            KanataP7LegacyMigrationCandidate.Claim candidate, String verifier, Runnable current,
            boolean interruptBeforeHead) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, testAssets);
        File root = defaultControlRoot(context).getCanonicalFile();
        File noBackup = context.getNoBackupFilesDir().getCanonicalFile();
        requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, current);
        if (candidate == null || !candidate.authDigest.equals(KanataP7LegacyMigrationCandidate.authDigest(verifier))
                || !onlyVerifiedP7QaUninitializedRootEntries(root)
                || lstatMode(new File(noBackup, KanataSqlitePlugin.FALLBACK_ROOT_NAME)) != 0
                || KanataP7SettingsStorageRoute.hasUnfinishedEnrollment(noBackup))
            throw new IOException("P7_LEGACY_MIGRATION_PREFLIGHT");
        candidate.recheck(context, lock, current);
        // The source stays intact, but no legacy write can be admitted during/after this rehearsal.
        persistP7EnrollmentIntentSentinel(noBackup);
        File sentinel = new File(noBackup, KanataP7SettingsStorageRoute.ORDINARY_ENROLLMENT_INTENT);
        StructStat marker = Os.lstat(sentinel.getPath());
        String hmac = defaultHmacAlias(context) + LEGACY_MIGRATION_SUFFIX;
        String aead = defaultAeadAlias(context) + LEGACY_MIGRATION_SUFFIX;
        var keys = AndroidKeyStoreBackend.INSTANCE;
        var registration = candidate.registration;
        LockedWork<Void> requires = () -> {
            requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, current);
            var now = Os.lstat(sentinel.getPath());
            if (!OsConstants.S_ISREG(now.st_mode) || now.st_nlink != 1
                    || now.st_dev != marker.st_dev || now.st_ino != marker.st_ino)
                throw new IOException("P7_LEGACY_MIGRATION_MARKER");
            candidate.recheck(context, lock, current);
            return null;
        };
        FaultInjector fence = new FaultInjector() {
            @Override public void beforeRename(String label) throws IOException {
                if ("installation".equals(label) || "record".equals(label) || "head".equals(label)
                        || "p7-legacy-migration-auth".equals(label) || "p7-legacy-migration-proof".equals(label)) {
                    try { requires.run(); }
                    catch (Exception refused) { throw new IOException("P7_LEGACY_MIGRATION_FENCE", refused); }
                    if ("head".equals(label) && interruptBeforeHead) throw new IOException("P7_LEGACY_MIGRATION_PRE_HEAD");
                }
            }
        };
        requires.run();
        var outcome = initializeControlRootWithMaterial(context, root, hmac, aead,
                registration.generationId, registration, keys, fence, () -> {
            requires.run();
            var pending = probeLocked(context, root, keys, FaultInjector.NONE);
            if (!pending.blocked || !"TX_CONTROL_HEAD_MISSING".equals(pending.reasonCode)
                    || pending.installation == null || !hmac.equals(pending.installation.hmacKeyAlias)
                    || !aead.equals(pending.installation.aeadKeyAlias))
                throw new IOException("P7_LEGACY_MIGRATION_PRE_HEAD");
            File destination = generationDir(root, registration.generationId);
            if (lstatMode(destination) != 0 || !OsConstants.S_ISDIR(lstatMode(destination.getParentFile())))
                throw new IOException("P7_LEGACY_MIGRATION_TARGET_EXISTS");
            java.nio.file.Files.createDirectory(destination.toPath());
            java.nio.file.Files.copy(generationDbFile(candidate.candidate, registration.generationId).toPath(),
                    generationDbFile(root, registration.generationId).toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS);
            java.nio.file.Files.copy(generationEnvelopeFile(candidate.candidate, registration.generationId).toPath(),
                    generationEnvelopeFile(root, registration.generationId).toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS);
            sealGenerationDirectory(root, registration, fence);
            KanataP7FirstGenerationStage.verifySealedMaterial(root, registration);
            var scope = KanataP7EnrollmentAuthRecord.Scope.genesis(context.getPackageName(),
                    pending.installation.installationId, registration.generationId, registration.datasetIdentity,
                    registration.envelopeSha256Hex);
            byte[] original = verifier.getBytes(StandardCharsets.US_ASCII);
            byte[] material = KanataP7EnrollmentAuthRecord.encode(scope, original);
            byte[] aad = legacyMigrationAad(pending.installation.installationId, registration.generationId);
            EncryptedPayload encrypted;
            try { encrypted = keys.aeadEncrypt(aead, material, aad); }
            finally { Arrays.fill(material, (byte) 0); Arrays.fill(original, (byte) 0); }
            File auth = new File(destination, LEGACY_MIGRATION_AUTH);
            if (lstatMode(auth) != 0) throw new IOException("P7_LEGACY_MIGRATION_AUTH_EXISTS");
            JSONObject frame = new JSONObject().put("iv", Base64.encodeToString(encrypted.iv, Base64.NO_WRAP))
                    .put("ciphertext", Base64.encodeToString(encrypted.ciphertext, Base64.NO_WRAP));
            writeAtomicDurableVerified(auth, frame.toString().getBytes(StandardCharsets.US_ASCII), "p7-legacy-migration-auth", fence);
            byte[] reread = readQaFreshVerifier(auth, aead, aad, keys, scope);
            try {
                if (!candidate.authDigest.equals(KanataP7LegacyMigrationCandidate.authDigest(new String(reread, StandardCharsets.US_ASCII))))
                    throw new IOException("P7_LEGACY_MIGRATION_AUTH_CHANGED");
            } finally { Arrays.fill(reread, (byte) 0); }
            requires.run();
            return sha256Hex(readBoundedFile(auth, 2048));
        }, (genesis, digest) -> {
            requires.run();
            File proof = new File(root, LEGACY_MIGRATION_PROOF);
            if (lstatMode(proof) != 0) throw new IOException("P7_LEGACY_MIGRATION_PROOF_EXISTS");
            var body = new JSONObject().put("format", 1).put("installation", genesis.installationId)
                    .put("generation", genesis.activeGenerationId).put("recordDigest", digest)
                    .put("authFrameDigest", genesis.inputDigest).put("authDigest", candidate.authDigest)
                    .put("receiptDigest", candidate.receiptDigest).put("primaryFingerprint", candidate.primaryFingerprint)
                    .put("migrationFingerprint", candidate.migrationFingerprint)
                    .put("lockDevice", lock.dev).put("lockInode", lock.ino)
                    .put("markerDevice", marker.st_dev).put("markerInode", marker.st_ino);
            writeAtomicDurableVerified(proof, buildAuthenticatedEnvelope(keys, fence, hmac,
                    genesis.installationId, LEGACY_MIGRATION_PURPOSE, body), "p7-legacy-migration-proof", fence);
            requires.run();
        });
        requires.run();
        if (!outcome.initialized || !outcome.blocked || !LEGACY_MIGRATION_REASON.equals(outcome.reasonCode)
                || outcome.headRecord == null || !registration.generationId.equals(outcome.headRecord.activeGenerationId))
            throw new IOException("P7_LEGACY_MIGRATION_OUTCOME");
        return outcome;
    }

    private static JSONObject verifyLegacyMigrationProofLocked(Context context, File root,
            InstallationRegistry install, ControlRecord head, KeyBackend keys) throws Exception {
        if (install == null || head == null || !BuildConfig.DEBUG || BuildConfig.KANATA_P7_SYNTHETIC
                || BuildConfig.KANATA_M2_SYNTHETIC || !"com.yubin.formyself".equals(context.getPackageName())
                || !root.getCanonicalFile().equals(defaultControlRoot(context).getCanonicalFile())
                || !(defaultHmacAlias(context) + LEGACY_MIGRATION_SUFFIX).equals(install.hmacKeyAlias)
                || !(defaultAeadAlias(context) + LEGACY_MIGRATION_SUFFIX).equals(install.aeadKeyAlias)
                || head.sequence != 0 || head.epoch != 0 || !"genesis".equals(head.kind)
                || !STATE_FINALIZED.equals(head.state) || !DIR_NONE.equals(head.decisionDirection))
            throw new IOException("P7_LEGACY_MIGRATION_IDENTITY");
        var reg = head.previousGeneration;
        if (reg == null || reg.absent || !reg.generationId.equals(head.activeGenerationId))
            throw new IOException("P7_LEGACY_MIGRATION_REGISTRATION");
        File marker = new File(context.getNoBackupFilesDir(), KanataP7SettingsStorageRoute.ORDINARY_ENROLLMENT_INTENT);
        var mark = Os.lstat(marker.getPath());
        var lock = Os.lstat(new File(root, LOCK_FILE_NAME).getPath());
        if (!OsConstants.S_ISREG(mark.st_mode) || mark.st_nlink != 1 || !OsConstants.S_ISREG(lock.st_mode) || lock.st_nlink != 1)
            throw new IOException("P7_LEGACY_MIGRATION_MARKER");
        File proof = new File(root, LEGACY_MIGRATION_PROOF);
        if (!OsConstants.S_ISREG(lstatMode(proof))) throw new IOException("P7_LEGACY_MIGRATION_PROOF_MISSING");
        JSONObject body = verifyAuthenticatedEnvelopeBytes(readBoundedFile(proof, 4096), keys, FaultInjector.NONE,
                install.hmacKeyAlias, install.installationId, LEGACY_MIGRATION_PURPOSE);
        if (body.length() != 13 || body.getInt("format") != 1 || !install.installationId.equals(body.getString("installation"))
                || !head.activeGenerationId.equals(body.getString("generation")) || !head.recordDigest.equals(body.getString("recordDigest"))
                || !head.inputDigest.equals(body.getString("authFrameDigest")) || lock.st_dev != body.getLong("lockDevice")
                || lock.st_ino != body.getLong("lockInode") || mark.st_dev != body.getLong("markerDevice")
                || mark.st_ino != body.getLong("markerInode"))
            throw new IOException("P7_LEGACY_MIGRATION_PROOF_CHANGED");
        for (String field : new String[] {"authFrameDigest", "authDigest", "receiptDigest", "primaryFingerprint", "migrationFingerprint"})
            if (!body.getString(field).matches("[a-f0-9]{64}")) throw new IOException("P7_LEGACY_MIGRATION_PROOF_CHANGED");
        if (lstatMode(new File(root, LEGACY_MIGRATION_ACTIVE)) == 0)
            KanataP7FirstGenerationStage.verifySealedMaterial(root, reg);
        else verifyLegacyMigrationActiveLocked(context, root, install, head, keys);
        File auth = new File(generationDir(root, reg.generationId), LEGACY_MIGRATION_AUTH);
        if (!OsConstants.S_ISREG(lstatMode(auth))
                || !KanataP7CredentialEpochRef.matchesEncryptedFrameDigest(head.inputDigest, readBoundedFile(auth, 2048), 2048))
            throw new IOException("P7_LEGACY_MIGRATION_AUTH_CHANGED");
        File receipt = new File(KanataP7LegacyMigrationCandidate.root(context), "candidate-receipt.json");
        if (!OsConstants.S_ISREG(lstatMode(receipt)) || !body.getString("receiptDigest").equals(sha256Hex(readBoundedFile(receipt, 64 * 1024))))
            throw new IOException("P7_LEGACY_MIGRATION_RECEIPT_CHANGED");
        return body;
    }

    /** Independent native Auth and actual DB readback of the migration HEAD, with
     * exact retained source proof. This returns no writer or production authority. */
    static void verifyPublishedOrdinaryLegacyMigrationRehearsal(Context context, Context testAssets,
            StableControlLock lock, long sqliteEpoch, long writerEpoch,
            KanataP7LegacyMigrationCandidate.Claim candidate, String verifier, char[] password, byte[] kek,
            Runnable current) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, testAssets);
        File root = defaultControlRoot(context).getCanonicalFile();
        requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, current);
        if (candidate == null || !KanataP7PersistedAuthProbe.verifyValue(verifier, password))
            throw new IOException("P7_LEGACY_MIGRATION_AUTH_REFUSED");
        var keys = AndroidKeyStoreBackend.INSTANCE;
        var state = probeLocked(context, root, keys, FaultInjector.NONE);
        if (!state.blocked || !LEGACY_MIGRATION_REASON.equals(state.reasonCode)) throw new IOException("P7_LEGACY_MIGRATION_OUTCOME");
        verifyLegacyMigrationReadbackLocked(context, root, lock, sqliteEpoch, writerEpoch, candidate,
                verifier, kek, current, state.installation, state.headRecord, keys);
    }

    private static void verifyLegacyMigrationReadbackLocked(Context context, File root, StableControlLock lock,
            long sqliteEpoch, long writerEpoch, KanataP7LegacyMigrationCandidate.Claim candidate,
            String verifier, byte[] kek, Runnable current, InstallationRegistry install,
            ControlRecord head, KeyBackend keys) throws Exception {
        var proof = verifyLegacyMigrationProofLocked(context, root, install, head, keys);
        if (!candidate.registration.toJson().toString().equals(head.previousGeneration.toJson().toString())
                || !candidate.authDigest.equals(proof.getString("authDigest"))
                || !candidate.receiptDigest.equals(proof.getString("receiptDigest"))
                || !candidate.primaryFingerprint.equals(proof.getString("primaryFingerprint"))
                || !candidate.migrationFingerprint.equals(proof.getString("migrationFingerprint")))
            throw new IOException("P7_LEGACY_MIGRATION_BINDING_CHANGED");
        var scope = KanataP7EnrollmentAuthRecord.Scope.genesis(context.getPackageName(),
                install.installationId, candidate.registration.generationId, candidate.registration.datasetIdentity,
                candidate.registration.envelopeSha256Hex);
        byte[] read = readQaFreshVerifier(new File(generationDir(root, candidate.registration.generationId), LEGACY_MIGRATION_AUTH),
                install.aeadKeyAlias, legacyMigrationAad(install.installationId, candidate.registration.generationId),
                keys, scope);
        try {
            String actual = new String(read, StandardCharsets.US_ASCII);
            if (!actual.equals(verifier) || !candidate.authDigest.equals(KanataP7LegacyMigrationCandidate.authDigest(actual)))
                throw new IOException("P7_LEGACY_MIGRATION_AUTH_CHANGED");
        } finally { Arrays.fill(read, (byte) 0); }
        candidate.verifyPublishedDatabase(context, root, lock, kek, current);
        requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, current);
        verifyLegacyMigrationProofLocked(context, root, install, head, keys);
    }

    // A durable authenticated pointer is the only permitted way to locate the interrupted
    // migration genesis. Never scan records, create another installation, or clear the veto.
    private static ControlRecord readInterruptedLegacyMigrationLocked(Context context, File root,
            InstallationRegistry install, KeyBackend keys) throws Exception {
        if (install == null || !(defaultHmacAlias(context) + LEGACY_MIGRATION_SUFFIX).equals(install.hmacKeyAlias)
                || !(defaultAeadAlias(context) + LEGACY_MIGRATION_SUFFIX).equals(install.aeadKeyAlias)
                || lstatMode(new File(root, HEAD_FILE_NAME)) != 0)
            throw new IOException("P7_LEGACY_MIGRATION_RESUME_IDENTITY");
        File proofFile = new File(root, LEGACY_MIGRATION_PROOF);
        P7CredentialFilePin.capture(proofFile);
        var proof = verifyAuthenticatedEnvelopeBytes(readBoundedFile(proofFile, 4096), keys, FaultInjector.NONE,
                install.hmacKeyAlias, install.installationId, LEGACY_MIGRATION_PURPOSE);
        String digest = proof.getString("recordDigest");
        if (!digest.matches("[a-f0-9]{64}")) throw new IOException("P7_LEGACY_MIGRATION_RESUME_POINTER");
        File recordFile = new File(new File(root, RECORDS_DIR_NAME), digest + ".json");
        P7CredentialFilePin.capture(recordFile);
        byte[] raw = readBoundedFile(recordFile, MAX_CONTROL_FILE_BYTES);
        if (!digest.equals(sha256Hex(raw))) throw new IOException("P7_LEGACY_MIGRATION_RESUME_RECORD");
        var record = ControlRecord.fromCanonicalJson(verifyAuthenticatedEnvelopeBytes(raw, keys, FaultInjector.NONE,
                install.hmacKeyAlias, install.installationId, "record"), digest);
        if (!install.installationId.equals(record.installationId) || record.protocolVersion != PROTOCOL_VERSION
                || record.abortOnly || !record.cleanupPendingParticipants.isEmpty())
            throw new IOException("P7_LEGACY_MIGRATION_RESUME_RECORD");
        verifyLegacyMigrationProofLocked(context, root, install, record, keys);
        return record;
    }

    static AuthoritativeState resumeInterruptedOrdinaryLegacyMigrationRehearsal(Context context, Context testAssets,
            StableControlLock lock, long sqliteEpoch, long writerEpoch, KanataP7LegacyMigrationCandidate.Claim candidate,
            String verifier, char[] password, byte[] kek, Runnable current) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, testAssets);
        File root = defaultControlRoot(context).getCanonicalFile();
        requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, current);
        if (candidate == null || !KanataP7PersistedAuthProbe.verifyValue(verifier, password))
            throw new IOException("P7_LEGACY_MIGRATION_AUTH_REFUSED");
        var keys = AndroidKeyStoreBackend.INSTANCE;
        var pending = probeLocked(context, root, keys, FaultInjector.NONE);
        if (!pending.blocked || !"TX_CONTROL_HEAD_MISSING".equals(pending.reasonCode)
                || pending.installation == null || pending.headRecord != null)
            throw new IOException("P7_LEGACY_MIGRATION_RESUME_STATE");
        var install = pending.installation;
        var record = readInterruptedLegacyMigrationLocked(context, root, install, keys);
        var proofPin = P7CredentialFilePin.capture(new File(root, LEGACY_MIGRATION_PROOF));
        var installPin = P7CredentialFilePin.capture(new File(root, INSTALLATION_FILE_NAME));
        verifyLegacyMigrationReadbackLocked(context, root, lock, sqliteEpoch, writerEpoch, candidate, verifier,
                kek, current, install, record, keys);
        FaultInjector finalFence = new FaultInjector() {
            @Override public void beforeRename(String label) throws IOException {
                if (!"head".equals(label)) return;
                try {
                    requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, current);
                    candidate.recheck(context, lock, current);
                    var observed = probeLocked(context, root, keys, FaultInjector.NONE);
                    if (!observed.blocked || !"TX_CONTROL_HEAD_MISSING".equals(observed.reasonCode)
                            || observed.installation == null || observed.headRecord != null
                            || !install.installationId.equals(observed.installation.installationId)
                            || !installPin.equals(P7CredentialFilePin.capture(new File(root, INSTALLATION_FILE_NAME)))
                            || !proofPin.equals(P7CredentialFilePin.capture(new File(root, LEGACY_MIGRATION_PROOF)))
                            || !record.recordDigest.equals(readInterruptedLegacyMigrationLocked(context, root,
                                    observed.installation, keys).recordDigest))
                        throw new IOException("P7_LEGACY_MIGRATION_RESUME_FENCE_CHANGED");
                } catch (Exception refused) {
                    throw new IOException("P7_LEGACY_MIGRATION_RESUME_FENCE_CHANGED", refused);
                }
            }
        };
        persistAuthoritativeHeadLocked(root, keys, finalFence, install.hmacKeyAlias, record, record.recordDigest);
        var after = probeLocked(context, root, keys, FaultInjector.NONE);
        if (!after.initialized || !after.blocked || !LEGACY_MIGRATION_REASON.equals(after.reasonCode)
                || after.headRecord == null || !record.recordDigest.equals(after.headRecord.recordDigest))
            throw new IOException("P7_LEGACY_MIGRATION_RESUME_OUTCOME");
        requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, current);
        return after;
    }

    private static final String LEGACY_MIGRATION_ACTIVE = "ordinary-legacy-migration-active.v1";
    private static final String LEGACY_MIGRATION_ACTIVE_PURPOSE = "ordinary-legacy-migration-active-rehearsal";

    private static JSONObject legacyMigrationActiveBody(File root, ControlRecord head, long version) throws Exception {
        var reg = head.previousGeneration;
        var db = P7CredentialFilePin.capture(generationDbFile(root, reg.generationId));
        var env = P7CredentialFilePin.capture(generationEnvelopeFile(root, reg.generationId));
        var auth = P7CredentialFilePin.capture(new File(generationDir(root, reg.generationId), LEGACY_MIGRATION_AUTH));
        return new JSONObject().put("format", 1).put("recordDigest", head.recordDigest)
                .put("installation", head.installationId).put("generation", reg.generationId)
                .put("version", version).put("proofDigest", sha256Hex(readBoundedFile(new File(root, LEGACY_MIGRATION_PROOF), 4096)))
                .put("dbDevice", db.device).put("dbInode", db.inode)
                .put("envDevice", env.device).put("envInode", env.inode)
                .put("authDevice", auth.device).put("authInode", auth.inode);
    }

    private static long verifyLegacyMigrationActiveLocked(Context context, File root, InstallationRegistry install,
            ControlRecord head, KeyBackend keys) throws Exception {
        var reg = head.previousGeneration;
        verifyOrdinaryActiveImmutableMaterial(root, reg);
        File file = new File(root, LEGACY_MIGRATION_ACTIVE);
        P7CredentialFilePin.capture(file);
        var body = verifyAuthenticatedEnvelopeBytes(readBoundedFile(file, 4096), keys, FaultInjector.NONE,
                install.hmacKeyAlias, install.installationId, LEGACY_MIGRATION_ACTIVE_PURPOSE);
        long version = body.getLong("version");
        if (version < 1 || version > 9007199254740991L
                || !legacyMigrationActiveBody(root, head, version).toString().equals(body.toString()))
            throw new IOException("P7_LEGACY_MIGRATION_ACTIVE_CHANGED");
        return version;
    }

    private static void verifyMigratedLiveDataset(net.zetetic.database.sqlcipher.SQLiteDatabase db,
            String dataset, long version) throws Exception {
        try (var row = db.rawQuery("SELECT user_id,data_version FROM dataset_metadata WHERE singleton=1", new Object[0]);
             var integrity = db.rawQuery("PRAGMA cipher_integrity_check", new Object[0]);
             var check = db.rawQuery("PRAGMA quick_check(1)", new Object[0]);
             var fk = db.rawQuery("PRAGMA foreign_key_check", new Object[0])) {
            if (!row.moveToFirst() || !dataset.equals(row.getString(0)) || row.getLong(1) != version || row.moveToNext()
                    || integrity.moveToFirst() || !check.moveToFirst() || !"ok".equals(check.getString(0))
                    || check.moveToNext() || fk.moveToFirst()) throw new IOException("P7_LEGACY_MIGRATION_LIVE_DATASET");
        }
    }

    // The migrated dataset, not a fresh seeded database, is the native business
    // transaction target. Never admit normal writers; the retained candidate and
    // old source stay sealed. The active receipt changes only interpretation of
    // the copied DB hash from current image to its historical verified seal.
    static Object runMigratedConversationRehearsal(Context context, Context testAssets, StableControlLock lock,
            long sqliteEpoch, long writerEpoch, KanataP7LegacyMigrationCandidate.Claim candidate,
            String verifier, char[] password, byte[] kek, Runnable current, boolean activate,
            KanataP7NativeChatCommand.Request read, KanataP7NativeTurnWrite.Turn turn) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, testAssets);
        if (candidate == null || !KanataP7PersistedAuthProbe.verifyValue(verifier, password))
            throw new IOException("P7_LEGACY_MIGRATION_AUTH_REFUSED");
        return runMigratedConversationAuthorized(context, lock, sqliteEpoch, writerEpoch, candidate, verifier,
                kek, current, activate, read, turn, null, null, null, null, null, null);
    }

    /** Signed native activation with a fixed read-only dataset observation.
     * No renderer world/conversation selection, seed rows or production grant. */
    static boolean activateMigratedGenerationRehearsal(Context context,Context testAssets,StableControlLock lock,
            long sqliteEpoch,long writerEpoch,KanataP7LegacyMigrationCandidate.Claim candidate,
            String verifier,char[] password,byte[] kek,Runnable current)throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,testAssets);
        if(candidate==null||!KanataP7PersistedAuthProbe.verifyValue(verifier,password))return false;
        verifyPublishedOrdinaryLegacyMigrationRehearsal(context,testAssets,lock,sqliteEpoch,writerEpoch,candidate,verifier,password,kek,current);
        Object verified=runMigratedConversationAuthorized(context,lock,sqliteEpoch,writerEpoch,candidate,verifier,kek,current,
                true,null,null,(db,guard)->{
                    guard.check();
                    if(!db.isReadOnly())throw new IOException("P7_MIGRATION_ACTIVATION_READ_REFUSED");
                    try(var row=db.rawQuery("SELECT user_id,data_version FROM dataset_metadata WHERE singleton=1",new Object[0])){
                        if(!row.moveToFirst()||!candidate.registration.datasetIdentity.equals(row.getString(0))
                                ||row.getLong(1)!=candidate.sourceVersion()||row.moveToNext())throw new IOException("P7_MIGRATION_ACTIVATION_READ_REFUSED");
                    }
                    guard.check();return Boolean.TRUE;
                },null,null,null,null,null);
        return Boolean.TRUE.equals(verified);
    }

    // Only native credential-verified callers above or a worker-owned admitted session
    // below may reach this operation; the renderer cannot pass a verifier or key.
    private static Object runMigratedConversationAuthorized(Context context, StableControlLock lock,
            long sqliteEpoch, long writerEpoch, KanataP7LegacyMigrationCandidate.Claim candidate,
            String verifier, byte[] kek, Runnable current, boolean activate,
            KanataP7NativeChatCommand.Request read, KanataP7NativeTurnWrite.Turn turn,
            RotatedConversationSession.BackupRead exporter, KanataP7NativePrivateReply.Plan replyPlan,
            RotatedConversationSession.FullReplyWrite fullWriter, Context assets,
            KanataP7NativeReplyContextRehearsal.GroupRoleWrite role, KanataP7NativeScopedWrite life) throws Exception {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
                || (fullWriter != null && replyPlan == null)
                || (read == null ? 0 : 1) + (turn == null ? 0 : 1) + (exporter == null ? 0 : 1) + (replyPlan == null ? 0 : 1) + (role == null ? 0 : 1) + (life == null ? 0 : 1) != 1
                || (activate && exporter==null && (read==null||read.kind()!=KanataP7NativeChatCommand.Kind.READ_CONVERSATION))
                || candidate == null)
            throw new IOException("P7_LEGACY_MIGRATION_AUTH_REFUSED");
        if (role != null || life != null) KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, assets);
        if (life != null && !life.current().getAsBoolean()) throw new IOException("P7_SCOPED_WRITE_REVOKED");
        if (turn != null) KanataP7NativeTurnWrite.validate(turn);
        File root = defaultControlRoot(context).getCanonicalFile();
        if (lstatMode(new File(root, MIGRATED_ROTATION_INTENT)) != 0)
            throw new IOException("P7_MIGRATED_ROTATION_PENDING");
        requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, current);
        var keys = AndroidKeyStoreBackend.INSTANCE;
        var state = probeLocked(context, root, keys, FaultInjector.NONE);
        if (!state.blocked || !LEGACY_MIGRATION_REASON.equals(state.reasonCode) || state.headRecord == null)
            throw new IOException("P7_LEGACY_MIGRATION_STATE");
        var head = state.headRecord;
        var install = state.installation;
        var reg = head.previousGeneration;
        var proof = verifyLegacyMigrationProofLocked(context, root, install, head, keys);
        if (!candidate.registration.toJson().toString().equals(reg.toJson().toString())
                || !candidate.authDigest.equals(proof.getString("authDigest"))
                || !candidate.receiptDigest.equals(proof.getString("receiptDigest"))
                || !candidate.primaryFingerprint.equals(proof.getString("primaryFingerprint"))
                || !candidate.migrationFingerprint.equals(proof.getString("migrationFingerprint")))
            throw new IOException("P7_LEGACY_MIGRATION_BINDING_CHANGED");
        candidate.recheck(context, lock, current);
        var scope = KanataP7EnrollmentAuthRecord.Scope.genesis(context.getPackageName(), install.installationId,
                reg.generationId, reg.datasetIdentity, reg.envelopeSha256Hex);
        File auth = new File(generationDir(root, reg.generationId), LEGACY_MIGRATION_AUTH);
        byte[] nativeAuth = readQaFreshVerifier(auth, install.aeadKeyAlias,
                legacyMigrationAad(install.installationId, reg.generationId), keys, scope);
        try {
            if (!verifier.equals(new String(nativeAuth, StandardCharsets.US_ASCII)))
                throw new IOException("P7_LEGACY_MIGRATION_AUTH_CHANGED");
        } finally { Arrays.fill(nativeAuth, (byte) 0); }
        File marker = new File(root, LEGACY_MIGRATION_ACTIVE);
        long version = candidate.sourceVersion();
        if (activate) {
            if (lstatMode(marker) != 0) throw new IOException("P7_LEGACY_MIGRATION_ACTIVE_EXISTS");
            verifyLegacyMigrationReadbackLocked(context, root, lock, sqliteEpoch, writerEpoch, candidate, verifier,
                    kek, current, install, head, keys);
            var body = legacyMigrationActiveBody(root, head, version);
            FaultInjector fence = new FaultInjector() {
                @Override public void beforeRename(String label) throws IOException {
                    if (!"p7-migration-active".equals(label)) return;
                    try {
                        requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, current);
                        candidate.recheck(context, lock, current);
                        verifyLegacyMigrationProofLocked(context, root, install, head, keys);
                        if (lstatMode(marker) != 0 || !body.toString().equals(legacyMigrationActiveBody(root, head, version).toString()))
                            throw new IOException("P7_LEGACY_MIGRATION_ACTIVE_CHANGED");
                    } catch (Exception e) { throw new IOException("P7_LEGACY_MIGRATION_ACTIVE_CHANGED", e); }
                }
            };
            writeAtomicDurableVerified(marker, buildAuthenticatedEnvelope(keys, fence, install.hmacKeyAlias,
                    install.installationId, LEGACY_MIGRATION_ACTIVE_PURPOSE, body), "p7-migration-active", fence);
        }
        if (verifyLegacyMigrationActiveLocked(context, root, install, head, keys) != version)
            throw new IOException("P7_LEGACY_MIGRATION_VERSION");
        var activeDigest = sha256Hex(readBoundedFile(marker, 4096));
        var headDigest = sha256Hex(readBoundedFile(new File(root, HEAD_FILE_NAME), MAX_CONTROL_FILE_BYTES));
        var installDigest = sha256Hex(readBoundedFile(new File(root, INSTALLATION_FILE_NAME), MAX_CONTROL_FILE_BYTES));
        var proofDigest = sha256Hex(readBoundedFile(new File(root, LEGACY_MIGRATION_PROOF), 4096));
        File dbFile = generationDbFile(root, reg.generationId), envFile = generationEnvelopeFile(root, reg.generationId);
        verifyScopedCardPin(life,head.recordDigest,dbFile);
        var dbPin = P7CredentialFilePin.capture(dbFile);
        var envPin = P7CredentialFilePin.capture(envFile);
        var authPin = P7CredentialFilePin.capture(auth);
        JSONObject catalog;
        try (var in = context.getAssets().open("kanata-sqlite-catalog.json")) {
            catalog = new JSONObject(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
        byte[] dek = null, raw = null;
        Object result;
        try {
            dek = KanataKeyEnvelope.unwrap(kek, KanataKeyEnvelope.readHeader(new android.util.AtomicFile(envFile)));
            raw = KanataKeyEnvelope.rawSqlCipherKey(dek);
            boolean writing = life != null || role != null || replyPlan != null || turn != null || KanataP7NativeChatCommand.isWriting(read);
            int flags = (writing ? net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READWRITE
                    : net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY)
                    | net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS;
            try (var db = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(dbFile.getPath(), raw, null,
                    flags, (unused, error) -> {}, null)) {
                if (db.isReadOnly() == writing) throw new IOException("P7_LEGACY_MIGRATION_CONNECTION");
                if (writing) db.setForeignKeyConstraintsEnabled(true);
                verifyMigratedLiveDataset(db, reg.datasetIdentity, version);
                final Thread worker = Thread.currentThread();
                KanataP7NativeTurnWrite.Guard guard = () -> {
                    requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, current);
                    if (Thread.currentThread() != worker || !db.isOpen()
                            || (life != null && !life.current().getAsBoolean())
                            || !activeDigest.equals(sha256Hex(readBoundedFile(marker, 4096)))
                            || !headDigest.equals(sha256Hex(readBoundedFile(new File(root, HEAD_FILE_NAME), MAX_CONTROL_FILE_BYTES)))
                            || !installDigest.equals(sha256Hex(readBoundedFile(new File(root, INSTALLATION_FILE_NAME), MAX_CONTROL_FILE_BYTES)))
                            || !proofDigest.equals(sha256Hex(readBoundedFile(new File(root, LEGACY_MIGRATION_PROOF), 4096)))
                            || !sameOrdinaryFileIdentity(dbPin, P7CredentialFilePin.capture(dbFile))
                            || !envPin.equals(P7CredentialFilePin.capture(envFile)) || !authPin.equals(P7CredentialFilePin.capture(auth))
                            || !reg.envelopeSha256Hex.equals(sha256FileHex(envFile))
                            || !head.inputDigest.equals(sha256Hex(readBoundedFile(auth, 2048))))
                        throw new IOException("P7_LEGACY_MIGRATION_OPERATION_REVOKED");
                    candidate.recheck(context, lock, current);
                };
                guard.check();
                if (exporter != null) {
                    String sourceDigest = sha256FileHex(dbFile);
                    result = exporter.export(db, guard);
                    guard.check();
                    if (db.inTransaction() || !dbPin.equals(P7CredentialFilePin.capture(dbFile))
                            || !sourceDigest.equals(sha256FileHex(dbFile)))
                        throw new IOException("P7_MIGRATED_READ_SOURCE_CHANGED");
                } else if (!writing) { result = KanataP7NativeChatCommand.isDirectoryInspect(read)?
                            KanataP7NativeDirectorySqlTransaction.execute(db,catalog,guard,read):KanataP7NativeConversationQuery.readAuthenticated(db,catalog,read,context,guard); guard.check(); }
                else {
                    try (var mode = db.rawQuery("PRAGMA journal_mode", new Object[0])) {
                        if (!mode.moveToFirst() || !"delete".equalsIgnoreCase(mode.getString(0)) || mode.moveToNext())
                            throw new IOException("P7_LEGACY_MIGRATION_JOURNAL_MODE");
                    }
                    db.beginTransactionNonExclusive();
                    try {
                        var tx = KanataP7NativeTurnSqlTransaction.bind(db, catalog);
                        if (life != null) result = recordScopedWritePinned(context,db,catalog,guard,life);
                        else if (role != null) result = role.attempt() != null ?
                                KanataP7NativeReplyContextRehearsal.recordGroupRoleUsagePinned(context,assets,db,catalog,guard,role) :
                                KanataP7NativeReplyContextRehearsal.commitGroupRolePinned(context,assets,db,catalog,guard,role);
                        else if (fullWriter != null) {
                            var actual = KanataP7NativePrivateReply.prepare(tx, guard, replyPlan.world(),
                                    replyPlan.conversation(), replyPlan.source(),replyPlan.deferredClaim());
                            if (!replyPlan.equals(actual)) throw new IOException("P7_PRIVATE_REPLY_CONTEXT_STALE");
                            result = fullWriter.commit(db, guard, replyPlan);
                        } else result = replyPlan != null ? KanataP7NativePrivateReply.commit(tx, guard, replyPlan)
                                : turn != null ? KanataP7NativeTurnWrite.save(tx, guard, turn)
                                : KanataP7NativeChatCommand.isDirectoryMutation(read)?KanataP7NativeDirectorySqlTransaction.execute(db,catalog,guard,read):KanataP7NativeTurnWrite.saveFresh(tx, guard, read);
                        guard.check();
                        db.setTransactionSuccessful();
                    } finally { db.endTransaction(); }
                }
            }
        } finally { if (dek != null) Arrays.fill(dek, (byte) 0); if (raw != null) Arrays.fill(raw, (byte) 0); }
        var after = probeLocked(context, root, keys, FaultInjector.NONE);
        if (!after.blocked || !LEGACY_MIGRATION_REASON.equals(after.reasonCode) || after.headRecord == null
                || !head.recordDigest.equals(after.headRecord.recordDigest)
                || verifyLegacyMigrationActiveLocked(context, root, install, head, keys) != version)
            throw new IOException("P7_LEGACY_MIGRATION_POST_OPERATION");
        candidate.recheck(context, lock, current);
        if (life != null && !life.current().getAsBoolean()) throw new IOException("P7_SCOPED_WRITE_REVOKED");
        return result;
    }

    // Signed-only durable metadata for an unresolved source save. This is
    // intentionally not ordinary storage authority, a journal of user text,
    // nor a new key. The existing authenticated control lock serializes it
    // with signed mutations. A changed generation never reuses this hint.
    private static final String NATIVE_SOURCE_HINT_FILE=".kanata-p7-native-source-hint.v1";
    private static final String NATIVE_SOURCE_HINT_PURPOSE="p7-native-source-hint";
    private static final int NATIVE_SOURCE_HINT_LIMIT=8192;
    private record NativeSourceHintContext(File file,InstallationRegistry installation,
            KanataP7NativeSourceHintRecord.Binding binding){}
    private static NativeSourceHintContext nativeSourceHintContext(Context context,Context assets,
            StableControlLock lock,String dataset)throws Exception{
        boolean product=KanataP7NativeChatPlugin.productBuild(context)&&assets==context;
        if(!product)KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        File root=defaultControlRoot(context).getCanonicalFile();
        if((!product&&!BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL)||context.isDeviceProtectedStorage()
                ||!isP7CredentialControlLockCurrent(root,lock))throw new IOException("P7_SOURCE_HINT_REFUSED");
        var state=probeLocked(context,root,AndroidKeyStoreBackend.INSTANCE,FaultInjector.NONE);
        if(product?productReadyRegistration(context,state)==null:
                !state.initialized||!state.blocked||state.headRecord==null||state.installation==null
                ||!Set.of(ORDINARY_ACTIVE_REASON,LEGACY_MIGRATION_REASON,MIGRATED_ROTATION_FINALIZED_REASON,
                    MIGRATED_RESTORE_FINALIZED,REPEAT_RESTORE_FINALIZED,FRESH_RESTORE_FINALIZED,FRESH_ROTATION_FINALIZED).contains(state.reasonCode))
            throw new IOException("P7_SOURCE_HINT_REFUSED");
        var head=state.headRecord;
        GenerationRegistration previous=head.previousGeneration,target=head.targetGeneration;
        var active=previous!=null&&head.activeGenerationId.equals(previous.generationId)?previous:
                target!=null&&head.activeGenerationId.equals(target.generationId)?target:null;
        if(active==null||active.absent||!dataset.equals(active.datasetIdentity))
            throw new IOException("P7_SOURCE_HINT_DATASET_REFUSED");
        File rawDir=context.getNoBackupFilesDir();
        if(rawDir==null||context.getDataDir()==null)throw new IOException("P7_SOURCE_HINT_DIRECTORY_REFUSED");
        File dir=rawDir.getCanonicalFile();
        if(!"no_backup".equals(dir.getName())||!dir.getParentFile().equals(context.getDataDir().getCanonicalFile())
                ||!OsConstants.S_ISDIR(lstatMode(dir)))throw new IOException("P7_SOURCE_HINT_DIRECTORY_REFUSED");
        String[] names=dir.list();
        if(names==null)throw new IOException("P7_SOURCE_HINT_DIRECTORY_REFUSED");
        for(String name:names)if(name.startsWith(NATIVE_SOURCE_HINT_FILE+".")&&name.endsWith(".tmp"))
            throw new IOException("P7_SOURCE_HINT_UNCONFIRMED");
        var binding=new KanataP7NativeSourceHintRecord.Binding(state.installation.installationId,
                head.recordDigest,active.generationId,dataset);
        return new NativeSourceHintContext(new File(dir,NATIVE_SOURCE_HINT_FILE),state.installation,binding);
    }
    private static boolean sameSourceHintStat(StructStat a,StructStat b){
        return OsConstants.S_ISREG(b.st_mode)&&a.st_dev==b.st_dev&&a.st_ino==b.st_ino
                &&a.st_uid==b.st_uid&&b.st_uid==android.os.Process.myUid()&&b.st_nlink==1
                &&a.st_size==b.st_size&&a.st_mtime==b.st_mtime&&a.st_ctime==b.st_ctime;
    }
    private static byte[] readPinnedNativeSourceHint(File file)throws Exception{
        var stat=Os.lstat(file.getPath());
        if(!sameSourceHintStat(stat,stat)||stat.st_size<=0||stat.st_size>NATIVE_SOURCE_HINT_LIMIT)
            throw new IOException("P7_SOURCE_HINT_FILE_REFUSED");
        java.io.FileDescriptor fd=null;
        byte[] raw=new byte[(int)stat.st_size];boolean returned=false;
        try{
            fd=Os.open(file.getPath(),OsConstants.O_RDONLY|OsConstants.O_NOFOLLOW|OsConstants.O_NONBLOCK,0);
            if(!sameSourceHintStat(stat,Os.fstat(fd)))throw new IOException("P7_SOURCE_HINT_FILE_CHANGED");
            int offset=0;
            while(offset<raw.length){int n=Os.read(fd,raw,offset,raw.length-offset);if(n<=0)throw new IOException("P7_SOURCE_HINT_FILE_CHANGED");offset+=n;}
            if(Os.read(fd,new byte[1],0,1)!=0||!sameSourceHintStat(stat,Os.fstat(fd))||!sameSourceHintStat(stat,Os.lstat(file.getPath())))
                throw new IOException("P7_SOURCE_HINT_FILE_CHANGED");
            returned=true;return raw;
        }finally{if(fd!=null)try{Os.close(fd);}catch(Exception ignored){}if(!returned)Arrays.fill(raw,(byte)0);}
    }
    static KanataP7NativeSourceHintRecord.Hint readNativeSourceHintLocked(Context context,Context assets,
            StableControlLock lock,String dataset)throws Exception{
        var c=nativeSourceHintContext(context,assets,lock,dataset);
        if(lstatMode(c.file())==0)return null;
        byte[] raw=readPinnedNativeSourceHint(c.file());
        try{
            JSONObject canonical=verifyAuthenticatedEnvelopeBytes(raw,AndroidKeyStoreBackend.INSTANCE,FaultInjector.NONE,
                    c.installation().hmacKeyAlias,c.installation().installationId,NATIVE_SOURCE_HINT_PURPOSE);
            var record=KanataP7NativeSourceHintRecord.parse(canonical,c.binding());
            byte[] expected=buildAuthenticatedEnvelope(AndroidKeyStoreBackend.INSTANCE,FaultInjector.NONE,
                    c.installation().hmacKeyAlias,c.installation().installationId,NATIVE_SOURCE_HINT_PURPOSE,
                    KanataP7NativeSourceHintRecord.canonical(record));
            try{if(!MessageDigest.isEqual(raw,expected))throw new IOException("P7_SOURCE_HINT_NONCANONICAL");}
            finally{Arrays.fill(expected,(byte)0);}
            if(!isP7CredentialControlLockCurrent(defaultControlRoot(context).getCanonicalFile(),lock))
                throw new IOException("P7_SOURCE_HINT_LOCK_CHANGED");
            return record.hint();
        }finally{Arrays.fill(raw,(byte)0);}
    }
    static void persistNativeSourceHintLocked(Context context,Context assets,StableControlLock lock,
            String dataset,KanataP7NativeSourceHintRecord.Hint hint)throws Exception{
        var c=nativeSourceHintContext(context,assets,lock,dataset);
        if(hint==null||lstatMode(c.file())!=0)throw new IOException("P7_SOURCE_HINT_ALREADY_PENDING");
        var record=new KanataP7NativeSourceHintRecord.Record(c.binding(),hint);
        byte[] raw=buildAuthenticatedEnvelope(AndroidKeyStoreBackend.INSTANCE,FaultInjector.NONE,
                c.installation().hmacKeyAlias,c.installation().installationId,NATIVE_SOURCE_HINT_PURPOSE,
                KanataP7NativeSourceHintRecord.canonical(record));
        try{
            if(raw.length>NATIVE_SOURCE_HINT_LIMIT)throw new IOException("P7_SOURCE_HINT_FILE_REFUSED");
            writeAtomicDurableVerified(c.file(),raw,"p7-native-source-hint",FaultInjector.NONE);
            if(!hint.equals(readNativeSourceHintLocked(context,assets,lock,dataset)))throw new IOException("P7_SOURCE_HINT_UNCONFIRMED");
        }finally{Arrays.fill(raw,(byte)0);}
    }
    // Only the signed native owner may call after positive exact SQL readback.
    static void clearNativeSourceHintLocked(Context context,Context assets,StableControlLock lock,
            String dataset,KanataP7NativeSourceHintRecord.Hint expected)throws Exception{
        var c=nativeSourceHintContext(context,assets,lock,dataset);
        if(expected==null||!expected.equals(readNativeSourceHintLocked(context,assets,lock,dataset)))
            throw new IOException("P7_SOURCE_HINT_CHANGED");
        if(!c.file().delete())throw new IOException("P7_SOURCE_HINT_UNCONFIRMED");fsyncDirectoryStrict(c.file().getParentFile());
        if(readNativeSourceHintLocked(context,assets,lock,dataset)!=null)throw new IOException("P7_SOURCE_HINT_UNCONFIRMED");
    }

    // Durable migrated session admission is separate from one-shot fixture calls.
    // One native foreground authorization owns a worker-bound derived key; no
    // password survives open(), no lock is held across UI callbacks.
    // Actual app-owned M6 FINALIZED authority, never a signed rehearsal
    // state. The internal product build can exercise this native session
    // without installing a test companion; release remains unregistered.
    private record ProductReadyPin(InstallationRegistry install,ControlRecord head,GenerationRegistration registration,
            P7CredentialFilePin database,P7CredentialFilePin envelope,long lockDev,long lockIno,
            String installationDigest,String headDigest){
        boolean same(ProductReadyPin other){
            return other!=null&&lockDev==other.lockDev&&lockIno==other.lockIno
                    &&install.installationId.equals(other.install.installationId)
                    &&head.recordDigest.equals(other.head.recordDigest)
                    &&registration.generationId.equals(other.registration.generationId)
                    &&registration.datasetIdentity.equals(other.registration.datasetIdentity)
                    &&sameOrdinaryFileIdentity(database,other.database)&&envelope.equals(other.envelope)
                    &&installationDigest.equals(other.installationDigest)&&headDigest.equals(other.headDigest);
        }
    }
    // Native app-owned first installation: the ordinary Auth verifier and
    // canonical SQLite generation are linked by the real authenticated genesis.
    // An interrupted pre-HEAD operation remains vetoed; no existing source or
    // account may be reset automatically.
    private static final String PRODUCT_AUTH_VERIFIER="my_master_password_verifier_v1";
    private static String productGenesisAuthDigest(InstallationRegistry install,GenerationRegistration reg,String verifier)throws Exception{
        return sha256Hex(("ForMyself/P7/ProductGenesis/v1\0"+install.installationId+"\0"+reg.generationId+"\0"
                +reg.datasetIdentity+"\0"+reg.envelopeSha256Hex+"\0"+verifier).getBytes(StandardCharsets.UTF_8));
    }

    private static boolean productFreshFence(Context context,File root,StableControlLock lock,long se,long we,
            File sentinel,StructStat marker,java.util.function.BooleanSupplier live)throws Exception{
        if(!KanataP7NativeChatPlugin.productBuild(context)||!live.getAsBoolean()
                ||lock.fileLock==null||!lock.fileLock.isValid()||!isP7CredentialControlLockCurrent(root,lock)
                ||!KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(se)||!KanataDurableWriterCoordinator.isClosedAndDrainedAt(we)
                ||!inspectLegacyRestoreArtifacts(context).clean)return false;
        var now=Os.lstat(sentinel.getPath());
        return OsConstants.S_ISREG(now.st_mode)&&now.st_nlink==1&&now.st_size==0
                &&marker.st_dev==now.st_dev&&marker.st_ino==now.st_ino;
    }
    static boolean isProductEnrollmentFinalizable(Context context,AuthoritativeState observed){
        try{
            var reg=productReadyRegistration(context,observed,true);
            if(reg==null||observed.headRecord.sequence!=0||!"genesis".equals(observed.headRecord.kind)
                    ||!defaultHmacAlias(context).equals(observed.installation.hmacKeyAlias)
                    ||!defaultAeadAlias(context).equals(observed.installation.aeadKeyAlias))return false;
            var marker=new File(context.getNoBackupFilesDir(),KanataP7SettingsStorageRoute.ORDINARY_ENROLLMENT_INTENT);
            var stat=Os.lstat(marker.getPath());
            if(!OsConstants.S_ISREG(stat.st_mode)||stat.st_nlink!=1||stat.st_size!=0)return false;
            var prefs=context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,Context.MODE_PRIVATE);
            String verifier=KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll());
            return KanataP7PersistedAuthProbe.isCanonicalNativeVerifier(verifier)
                    &&observed.headRecord.inputDigest.equals(productGenesisAuthDigest(observed.installation,reg,verifier));
        }catch(Exception|LinkageError denied){return false;}
    }
    static boolean finalizeProductFreshEnrollment(Context context,char[] password,long se,long we,
            java.util.function.BooleanSupplier live)throws Exception{
        File root=defaultControlRoot(context).getCanonicalFile();
        if(!KanataP7NativeChatPlugin.productBuild(context)||!live.getAsBoolean())return false;
        try(var lock=acquireExistingControlLock(root)){
            return finalizeProductFreshLocked(context,root,lock,password,se,we,live);
        }
    }
    private static boolean finalizeProductFreshLocked(Context context,File root,StableControlLock lock,char[] password,
            long se,long we,java.util.function.BooleanSupplier live)throws Exception{
        var observed=probeLocked(context,root,AndroidKeyStoreBackend.INSTANCE,FaultInjector.NONE);
        if(!isProductEnrollmentFinalizable(context,observed))return false;
        var reg=productReadyRegistration(context,observed,true);
        File sentinel=new File(context.getNoBackupFilesDir(),KanataP7SettingsStorageRoute.ORDINARY_ENROLLMENT_INTENT);
        StructStat marker=Os.lstat(sentinel.getPath());
        if(!productFreshFence(context,root,lock,se,we,sentinel,marker,live))return false;
        var auth=KanataP7PersistedAuthProbe.observeProductIntegration(context,password);
        if(auth==null||!auth.stillCurrentFor(context))return false;
        File db=generationDbFile(root,reg.generationId),env=generationEnvelopeFile(root,reg.generationId);
        requireProductSidecarFree(db,env);
        KanataP7FirstGenerationStage.verifySealedMaterial(root,reg);
        var pinDb=P7CredentialFilePin.capture(db);var pinEnv=P7CredentialFilePin.capture(env);
        try(var key=KanataP7NativeReadOnlyOpenKey.deriveOutsideLock(password,KanataKeyEnvelope.readHeader(new android.util.AtomicFile(env)));
                var opened=key.openPinnedReadOnly(db)){
            if(!opened.isReadOnly()||!ordinaryActiveDatasetVerified(opened,reg.datasetIdentity))return false;
        }
        var after=probeLocked(context,root,AndroidKeyStoreBackend.INSTANCE,FaultInjector.NONE);
        if(!productFreshFence(context,root,lock,se,we,sentinel,marker,live)||!auth.stillCurrentFor(context)
                ||!isProductEnrollmentFinalizable(context,after)
                ||!observed.headRecord.recordDigest.equals(after.headRecord.recordDigest)
                ||!pinDb.equals(P7CredentialFilePin.capture(db))||!pinEnv.equals(P7CredentialFilePin.capture(env)))return false;
        requireProductSidecarFree(db,env);KanataP7FirstGenerationStage.verifySealedMaterial(root,reg);
        if(!sentinel.delete())throw new IOException("P7_PRODUCT_ENROLLMENT_INTENT_REMOVE_FAILED");
        fsyncDirectoryStrict(sentinel.getParentFile());
        return isAppOwnedProductReady(context,probeLocked(context,root,AndroidKeyStoreBackend.INSTANCE,FaultInjector.NONE))
                &&auth.stillCurrentFor(context);
    }

    static boolean publishAppOwnedProductFresh(Context context,StableControlLock lock,long se,long we,
            KanataP7FirstGenerationStage.Staged candidate,byte[] verifier,char[] password,
            java.util.function.BooleanSupplier live)throws Exception{
        if(!KanataP7NativeChatPlugin.productBuild(context)||candidate==null||candidate.registration==null||verifier==null
                ||!live.getAsBoolean()||!observeOrdinaryFreshInputsLocked(context,lock,se,we))return false;
        String verifierText=new String(verifier,StandardCharsets.US_ASCII);
        if(!KanataP7PersistedAuthProbe.isCanonicalNativeVerifier(verifierText)
                ||!KanataP7PersistedAuthProbe.verifyValue(verifierText,password))return false;
        var reg=candidate.registration;File staged=candidate.root.getCanonicalFile(),root=defaultControlRoot(context).getCanonicalFile();
        if(!staged.getParentFile().equals(context.getCacheDir().getCanonicalFile())
                ||!staged.getName().matches("p7-product-fresh-stage-[0-9]+"))return false;
        KanataP7FirstGenerationStage.verifySealedMaterial(staged,reg);
        var prefs=context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,Context.MODE_PRIVATE);
        var baseline=new java.util.HashMap<String,Object>(prefs.getAll());
        if(baseline.containsKey(PRODUCT_AUTH_VERIFIER)||KanataP7PersistedAuthProbe.stableSlotFromSnapshot(baseline)!=null)return false;
        createOrdinaryEnrollmentIntentLocked(context,lock,se,we);
        File sentinel=new File(context.getNoBackupFilesDir(),KanataP7SettingsStorageRoute.ORDINARY_ENROLLMENT_INTENT);
        StructStat marker=Os.lstat(sentinel.getPath());
        var expected=new java.util.HashMap<String,Object>(baseline);expected.put(PRODUCT_AUTH_VERIFIER,verifierText);
        boolean[] authCommitted={false};
        LockedWork<Void> requires=()->{
            if(!productFreshFence(context,root,lock,se,we,sentinel,marker,live)
                    ||!(authCommitted[0]?expected:baseline).equals(prefs.getAll()))throw new IOException("P7_PRODUCT_FRESH_FENCE_CHANGED");
            return null;
        };
        FaultInjector fence=new FaultInjector(){
            @Override public void beforeRename(String label)throws IOException{
                try{requires.run();}catch(Exception refused){throw new IOException("P7_PRODUCT_FRESH_FENCE_CHANGED",refused);}
            }
        };
        var keys=AndroidKeyStoreBackend.INSTANCE;
        var state=initializeControlRootWithMaterial(context,root,defaultHmacAlias(context),defaultAeadAlias(context),
                reg.generationId,reg,keys,fence,()->{
            requires.run();
            var pending=probeLocked(context,root,keys,FaultInjector.NONE);
            if(!pending.blocked||!"TX_CONTROL_HEAD_MISSING".equals(pending.reasonCode)||pending.installation==null)
                throw new IOException("P7_PRODUCT_FRESH_PRE_HEAD_REFUSED");
            File destination=generationDir(root,reg.generationId);
            if(lstatMode(destination)!=0)throw new IOException("P7_PRODUCT_FRESH_TARGET_EXISTS");
            java.nio.file.Files.createDirectory(destination.toPath());
            java.nio.file.Files.copy(generationDbFile(staged,reg.generationId).toPath(),generationDbFile(root,reg.generationId).toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS);
            java.nio.file.Files.copy(generationEnvelopeFile(staged,reg.generationId).toPath(),generationEnvelopeFile(root,reg.generationId).toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS);
            sealGenerationDirectory(root,reg,fence);
            KanataP7FirstGenerationStage.verifySealedMaterial(root,reg);
            requires.run();
            if(!prefs.edit().putString(PRODUCT_AUTH_VERIFIER,verifierText).commit())throw new IOException("P7_PRODUCT_AUTH_COMMIT_FAILED");
            authCommitted[0]=true;requires.run();
            return productGenesisAuthDigest(pending.installation,reg,verifierText);
        });
        if(!isProductEnrollmentFinalizable(context,state))return false;
        return finalizeProductFreshLocked(context,root,lock,password,se,we,live);
    }

    // Old application data is preserved as a sealed legacy source. Product
    // publication uses ordinary authenticated generation records, never the
    // signed migration-veto alias. A distinct HMAC candidate format and an
    // enrollment marker keep the writer closed until independent original
    // source/dataset/SQL readback and native Auth succeed.
    private static String productMigrationDigest(InstallationRegistry install,KanataP7LegacyMigrationCandidate.Claim candidate)throws Exception{
        var reg=candidate.registration;
        return sha256Hex(("ForMyself/P7/ProductLegacyMigration/v1\0"+install.installationId+"\0"+reg.generationId
                +"\0"+reg.datasetIdentity+"\0"+reg.envelopeSha256Hex+"\0"+candidate.authDigest+"\0"
                +candidate.primaryFingerprint+"\0"+candidate.migrationFingerprint+"\0"+candidate.sourceVersion()).getBytes(StandardCharsets.UTF_8));
    }
    static boolean productMigrationFinalizable(Context context,AuthoritativeState state){
        try{
            var reg=productReadyRegistration(context,state,true);
            if(reg==null||state.headRecord.sequence!=0||!"genesis".equals(state.headRecord.kind)
                    ||!defaultHmacAlias(context).equals(state.installation.hmacKeyAlias)
                    ||!defaultAeadAlias(context).equals(state.installation.aeadKeyAlias)
                    ||isProductEnrollmentFinalizable(context,state))return false;
            File marker=new File(context.getNoBackupFilesDir(),KanataP7SettingsStorageRoute.ORDINARY_ENROLLMENT_INTENT);
            var st=Os.lstat(marker.getPath());
            return OsConstants.S_ISREG(st.st_mode)&&st.st_nlink==1&&st.st_size==0
                    &&OsConstants.S_ISDIR(lstatMode(KanataP7LegacyMigrationCandidate.root(context)));
        }catch(Exception|LinkageError denied){return false;}
    }
    static boolean publishAppOwnedProductMigration(Context context,StableControlLock lock,long se,long we,
            KanataP7LegacyMigrationCandidate.Claim candidate,String verifier,Runnable guard)throws Exception{
        if(!KanataP7NativeChatPlugin.productBuild(context)||candidate==null||!candidate.authDigest.equals(KanataP7LegacyMigrationCandidate.authDigest(verifier)))return false;
        File root=defaultControlRoot(context).getCanonicalFile(),noBackup=context.getNoBackupFilesDir().getCanonicalFile();
        requireMigrationFence(context,root,lock,se,we,verifier,guard);
        if(!onlyVerifiedP7QaUninitializedRootEntries(root)||lstatMode(new File(noBackup,KanataSqlitePlugin.FALLBACK_ROOT_NAME))!=0
                ||KanataP7SettingsStorageRoute.hasUnfinishedEnrollment(noBackup))return false;
        candidate.recheck(context,lock,guard);
        persistP7EnrollmentIntentSentinel(noBackup);
        File sentinel=new File(noBackup,KanataP7SettingsStorageRoute.ORDINARY_ENROLLMENT_INTENT);StructStat marker=Os.lstat(sentinel.getPath());
        var reg=candidate.registration;var keys=AndroidKeyStoreBackend.INSTANCE;
        LockedWork<Void> requires=()->{
            requireMigrationFence(context,root,lock,se,we,verifier,guard);
            if(!productFreshFence(context,root,lock,se,we,sentinel,marker,()->true))throw new IOException("P7_PRODUCT_MIGRATION_FENCE");
            candidate.recheck(context,lock,guard);return null;
        };
        FaultInjector fence=new FaultInjector(){
            @Override public void beforeRename(String label)throws IOException{
                try{requires.run();}catch(Exception denied){throw new IOException("P7_PRODUCT_MIGRATION_FENCE",denied);}
            }
        };
        var state=initializeControlRootWithMaterial(context,root,defaultHmacAlias(context),defaultAeadAlias(context),
                reg.generationId,reg,keys,fence,()->{
            requires.run();var pending=probeLocked(context,root,keys,FaultInjector.NONE);
            if(!pending.blocked||!"TX_CONTROL_HEAD_MISSING".equals(pending.reasonCode)||pending.installation==null)
                throw new IOException("P7_PRODUCT_MIGRATION_PRE_HEAD");
            File destination=generationDir(root,reg.generationId);
            if(lstatMode(destination)!=0)throw new IOException("P7_PRODUCT_MIGRATION_TARGET_EXISTS");
            java.nio.file.Files.createDirectory(destination.toPath());
            java.nio.file.Files.copy(generationDbFile(candidate.candidate,reg.generationId).toPath(),generationDbFile(root,reg.generationId).toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS);
            java.nio.file.Files.copy(generationEnvelopeFile(candidate.candidate,reg.generationId).toPath(),generationEnvelopeFile(root,reg.generationId).toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS);
            sealGenerationDirectory(root,reg,fence);KanataP7FirstGenerationStage.verifySealedMaterial(root,reg);
            requires.run();return productMigrationDigest(pending.installation,candidate);
        });
        requires.run();return productMigrationFinalizable(context,state)
                &&state.headRecord.inputDigest.equals(productMigrationDigest(state.installation,candidate));
    }
    static boolean finalizeAppOwnedProductMigration(Context context,StableControlLock lock,long se,long we,
            KanataP7LegacyMigrationCandidate.Claim candidate,String verifier,char[] password,byte[] kek,Runnable guard)throws Exception{
        if(!KanataP7NativeChatPlugin.productBuild(context)||candidate==null||!KanataP7PersistedAuthProbe.verifyValue(verifier,password)
                ||!candidate.authDigest.equals(KanataP7LegacyMigrationCandidate.authDigest(verifier)))return false;
        File root=defaultControlRoot(context).getCanonicalFile(),markerFile=new File(context.getNoBackupFilesDir(),KanataP7SettingsStorageRoute.ORDINARY_ENROLLMENT_INTENT);
        requireMigrationFence(context,root,lock,se,we,verifier,guard);
        var state=probeLocked(context,root,AndroidKeyStoreBackend.INSTANCE,FaultInjector.NONE);
        if(!productMigrationFinalizable(context,state)||!state.headRecord.inputDigest.equals(productMigrationDigest(state.installation,candidate))
                ||!state.headRecord.activeGenerationId.equals(candidate.registration.generationId))return false;
        StructStat marker=Os.lstat(markerFile.getPath());
        var auth=KanataP7PersistedAuthProbe.observeProductIntegration(context,password);
        if(auth==null||!auth.stillCurrentFor(context)||!productFreshFence(context,root,lock,se,we,markerFile,marker,()->true))return false;
        candidate.verifyPublishedDatabase(context,root,lock,kek,guard);
        guard.run();requireMigrationFence(context,root,lock,se,we,verifier,guard);
        var after=probeLocked(context,root,AndroidKeyStoreBackend.INSTANCE,FaultInjector.NONE);
        if(!productMigrationFinalizable(context,after)||!state.headRecord.recordDigest.equals(after.headRecord.recordDigest)
                ||!auth.stillCurrentFor(context)||!productFreshFence(context,root,lock,se,we,markerFile,marker,()->true))return false;
        if(!markerFile.delete())throw new IOException("P7_PRODUCT_MIGRATION_INTENT_REMOVE_FAILED");
        fsyncDirectoryStrict(markerFile.getParentFile());
        return isAppOwnedProductReady(context,probeLocked(context,root,AndroidKeyStoreBackend.INSTANCE,FaultInjector.NONE))&&auth.stillCurrentFor(context);
    }

    static boolean productRotationPayloadPending(Context context,AuthoritativeState state){
        try{
            if(!KanataP7ProductRotationRunner.productRotation(context,state)||state.headRecord.payloadId.isEmpty())return false;
            if(!"READY".equals(state.recoveryAction))return true;
            File dir=new File(defaultControlRoot(context),PAYLOADS_DIR_NAME);var head=state.headRecord;
            File payload=new File(dir,head.payloadId+".aead.json");
            File receipt=new File(dir,"p7-prepared-payload-retirement-"+head.recordDigest+".json");
            if(lstatMode(payload)!=0||lstatMode(receipt)==0)return true;
            var verified=readAndVerifyAuthenticatedEnvelope(receipt,AndroidKeyStoreBackend.INSTANCE,FaultInjector.NONE,
                    state.installation.hmacKeyAlias,state.installation.installationId,"p7-prepared-payload-retirement");
            return !head.recordDigest.equals(verified.optString("headDigest"))||!head.payloadId.equals(verified.optString("payloadId"));
        }catch(Exception denied){return true;}
    }
    private static GenerationRegistration productReadyRegistration(Context context,AuthoritativeState state){
        return productReadyRegistration(context,state,false);
    }
    private static GenerationRegistration productReadyRegistration(Context context,AuthoritativeState state,boolean allowEnrollmentIntent){
        if(!KanataP7NativeChatPlugin.productBuild(context)||state==null||state.installation==null
                ||!context.getPackageName().equals(state.installation.packageName)||state.headRecord==null
                ||!KanataP7ProductActivePolicy.ready(state.initialized,state.blocked,state.recoveryAction,state.reasonCode,state.headRecord.state))return null;
        try{
            if(!allowEnrollmentIntent&&KanataP7SettingsStorageRoute.hasUnfinishedEnrollment(context.getNoBackupFilesDir()))return null;
            if(productRotationPayloadPending(context,state)||productRestoreMarkerPresent(context))return null;
        }catch(Exception refused){return null;}
        var head=state.headRecord;
        if(head.activeGenerationId==null||head.activeGenerationId.isEmpty())return null;
        var prev=head.previousGeneration;var target=head.targetGeneration;
        boolean previous=prev!=null&&!prev.absent&&head.activeGenerationId.equals(prev.generationId);
        boolean next=target!=null&&!target.absent&&head.activeGenerationId.equals(target.generationId);
        if(previous==next)return null;
        var reg=previous?prev:target;
        return reg.datasetIdentity!=null&&!reg.datasetIdentity.isBlank()&&reg.datasetIdentity.length()<=128
                &&reg.envelopeSha256Hex.matches("[a-f0-9]{64}")?reg:null;
    }
    static boolean isAppOwnedProductReady(Context context,AuthoritativeState state){
        return productReadyRegistration(context,state)!=null;
    }
    private static void requireProductSidecarFree(File db,File env)throws Exception{
        for(String suffix:new String[]{"-wal","-shm","-journal"})if(lstatMode(new File(db.getPath()+suffix))!=0)
            throw new IOException("P7_PRODUCT_SQLITE_SIDECAR_PRESENT");
        for(String suffix:new String[]{".bak",".new"})if(lstatMode(new File(env.getPath()+suffix))!=0)
            throw new IOException("P7_PRODUCT_ENVELOPE_SIDEFILE_PRESENT");
    }
    private static ProductReadyPin observeProductReadyLocked(Context context,File root,StableControlLock lock,
            long sqliteEpoch,long writerEpoch,java.util.function.BooleanSupplier current)throws Exception{
        if(!KanataP7NativeChatPlugin.productBuild(context)||context.isDeviceProtectedStorage()
                ||!current.getAsBoolean()||!isP7CredentialControlLockCurrent(root,lock)
                ||!KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(sqliteEpoch)
                ||!KanataDurableWriterCoordinator.isClosedAndDrainedAt(writerEpoch))return null;
        var state=probeLocked(context,root,AndroidKeyStoreBackend.INSTANCE,FaultInjector.NONE);
        var reg=productReadyRegistration(context,state);if(reg==null)return null;
        File db=generationDbFile(root,reg.generationId),env=generationEnvelopeFile(root,reg.generationId);
        requireProductSidecarFree(db,env);
        if(!reg.envelopeSha256Hex.equals(sha256FileHex(env)))return null;
        return new ProductReadyPin(state.installation,state.headRecord,reg,P7CredentialFilePin.capture(db),
                P7CredentialFilePin.capture(env),lock.dev,lock.ino,
                sha256Hex(readBoundedFile(new File(root,INSTALLATION_FILE_NAME),MAX_CONTROL_FILE_BYTES)),
                sha256Hex(readBoundedFile(new File(root,HEAD_FILE_NAME),MAX_CONTROL_FILE_BYTES)));
    }

    static ProductActiveConversationSession openAppOwnedProductSession(Context context,char[] password,long sqliteEpoch,long writerEpoch,
            java.util.function.BooleanSupplier current)throws Exception{
        if(!KanataP7NativeChatPlugin.productBuild(context)||context.isDeviceProtectedStorage()
                ||android.os.Looper.myLooper()==android.os.Looper.getMainLooper()||current==null||!current.getAsBoolean()
                ||password==null||password.length<4||password.length>1024)return null;
        File root=defaultControlRoot(context).getCanonicalFile();
        ProductReadyPin before;JSONObject header;
        try(var lock=acquireExistingControlLock(root)){
            before=observeProductReadyLocked(context,root,lock,sqliteEpoch,writerEpoch,current);
            if(before==null)return null;
            header=KanataKeyEnvelope.readHeader(new android.util.AtomicFile(generationEnvelopeFile(root,before.registration.generationId)));
        }
        var auth=KanataP7PersistedAuthProbe.observeProductIntegration(context,password);
        if(auth==null||!current.getAsBoolean())return null;
        byte[] kek=null;boolean transferred=false;
        try{
            kek=KanataP7NativeCredentialKdf.derive(password,header.getString("salt"));
            try(var lock=acquireExistingControlLock(root)){
                if(!before.same(observeProductReadyLocked(context,root,lock,sqliteEpoch,writerEpoch,current))
                        ||!auth.stillCurrentFor(context))return null;
            }
            var session=new ProductActiveConversationSession(context,root,before,auth,sqliteEpoch,writerEpoch,kek,current);
            try{
                if(!Boolean.TRUE.equals(session.backup((db,guard)->{guard.check();return Boolean.TRUE;})))return null;
                transferred=true;return session;
            }finally{if(!transferred)session.close();}
        }finally{if(!transferred&&kek!=null)Arrays.fill(kek,(byte)0);}
    }

    private static File productProviderIntent(Context context)throws Exception{
        return new File(context.getNoBackupFilesDir().getCanonicalFile(),".p7-product-provider-intent.v1");
    }
    static boolean productProviderIntentPresent(Context context){
        try{
            File file=productProviderIntent(context);
            return lstatMode(file)!=0||lstatMode(new File(file.getPath()+".tmp"))!=0;
        }catch(Exception denied){return true;}
    }

    // Actual installation restore lane. The approved profile is independent
    // of this state machine; it is deliberately unavailable until ARM review.
    private static final String PRODUCT_RESTORE_MARKER=".p7-product-portable-restore.v1";
    private static final String PRODUCT_RESTORE_PURPOSE="p7-product-portable-restore";
    private static File productRestoreMarker(Context context)throws Exception{
        return new File(defaultControlRoot(context).getCanonicalFile(),PRODUCT_RESTORE_MARKER);
    }
    static boolean productRestoreMarkerPresent(Context context){
        try{File marker=productRestoreMarker(context);return lstatMode(marker)!=0||lstatMode(new File(marker.getPath()+".tmp"))!=0;}
        catch(Exception denied){return true;}
    }
    record ProductRestoreDecodeProof(String transcript,int verifierCount){}
    interface ProductPortableDecoder {
        ProductRestoreDecodeProof decode(java.io.InputStream input,File target,byte[] rawKey,
                KanataP7ProductionPortableProfile.Limits approved)throws Exception;
    }
    private static String productRestorePreferencesDigest(Context context)throws Exception{
        File prefs=new File(new File(context.getDataDir().getCanonicalFile(),"shared_prefs"),"CapacitorStorage.xml");
        var pin=P7CredentialFilePin.capture(prefs);String digest=sha256FileHex(prefs);
        if(!pin.equals(P7CredentialFilePin.capture(prefs))||lstatMode(new File(prefs.getPath()+".bak"))!=0||lstatMode(new File(prefs.getPath()+".new"))!=0)
            throw new IOException("P7_PRODUCT_RESTORE_PREFERENCES_CHANGED");
        return digest;
    }
    private record ProductRestoreStage(String predecessor,String txn,String owner,long epoch,String credential,String preferencesDigest,
            long previousVersion,long targetVersion,GenerationRegistration previous,GenerationRegistration target,
            String markerDigest,P7CredentialFilePin markerPin){}
    private static ProductRestoreStage readProductRestoreStage(Context context,InstallationRegistry install)throws Exception{
        var profile=KanataP7ProductionPortableProfile.requireApproved();File marker=productRestoreMarker(context);
        if(lstatMode(marker)==0||lstatMode(new File(marker.getPath()+".tmp"))!=0)throw new IOException("P7_PRODUCT_RESTORE_MARKER");
        var pin=P7CredentialFilePin.capture(marker);String digest=sha256FileHex(marker);
        var body=readAndVerifyAuthenticatedEnvelope(marker,AndroidKeyStoreBackend.INSTANCE,FaultInjector.NONE,
                install.hmacKeyAlias,install.installationId,PRODUCT_RESTORE_PURPOSE);
        if(body.length()!=16||!"p7-product-portable-restore-v1".equals(body.getString("format"))
                ||!install.installationId.equals(body.getString("installation"))||!profile.reviewDigest().equals(body.getString("profile"))
                ||!body.getString("predecessor").matches("[a-f0-9]{64}")||!body.getString("credential").matches("[a-f0-9]{64}")
                ||!body.getString("preferencesDigest").matches("[a-f0-9]{64}")
                ||!body.getString("sourceHash").matches("[a-f0-9]{64}")||!body.getString("transcript").matches("[a-f0-9]{64}")
                ||body.getLong("sourceBytes")<64||body.getLong("sourceBytes")>profile.packageBytes()
                ||!body.getString("txn").matches("txn-[a-f0-9-]{36}")||!body.getString("owner").matches("native-product-restore-[a-f0-9-]{36}")
                ||body.getLong("epoch")<1||!pin.equals(P7CredentialFilePin.capture(marker))||!digest.equals(sha256FileHex(marker)))
            throw new IOException("P7_PRODUCT_RESTORE_MARKER");
        long pv=body.getLong("previousVersion"),tv=body.getLong("targetVersion");
        var previous=GenerationRegistration.fromJson(body.getJSONObject("previous"));
        var target=GenerationRegistration.fromJson(body.getJSONObject("target"));
        if((pv!=1&&pv!=2)||(tv!=1&&tv!=2)||previous==null||target==null||previous.absent||target.absent
                ||previous.generationId.equals(target.generationId)||!previous.datasetIdentity.equals(target.datasetIdentity)
                ||!previous.schemaFingerprint.equals(target.schemaFingerprint)||!previous.cipherProfile.equals(target.cipherProfile)
                ||!previous.kekBindingDomain.equals(target.kekBindingDomain)||previous.tableCount!=target.tableCount)
            throw new IOException("P7_PRODUCT_RESTORE_MARKER");
        return new ProductRestoreStage(body.getString("predecessor"),body.getString("txn"),body.getString("owner"),body.getLong("epoch"),
                body.getString("credential"),body.getString("preferencesDigest"),pv,tv,previous,target,digest,pin);
    }
    private static boolean productRestoreHead(ControlRecord h,ProductRestoreStage stage){
        if(h==null)return false;
        if(h.recordDigest.equals(stage.predecessor))return STATE_FINALIZED.equals(h.state)&&stage.previous.generationId.equals(h.activeGenerationId);
        if(!stage.txn.equals(h.txnId)||!stage.owner.equals(h.ownerId)||stage.epoch!=h.epoch
                ||!KanataP7RestoreRecoveryPlan.KIND.equals(h.kind)||!KanataP7RestoreRecoveryPlan.SCOPE.equals(h.scope)
                ||!h.participants.equals(java.util.List.of("kanata-sqlite"))||!stage.target.dbSha256Hex.equals(h.inputDigest)
                ||!sameGenerationRegistration(stage.previous,h.previousGeneration))return false;
        if(STATE_GATE.equals(h.state))return DIR_NONE.equals(h.decisionDirection)&&stage.previous.generationId.equals(h.activeGenerationId);
        return h.abortOnly?(h.targetGeneration==null||h.targetGeneration.absent)&&!DIR_TARGET.equals(h.decisionDirection):sameGenerationRegistration(stage.target,h.targetGeneration);
    }
    private static void verifyProductRestoredGeneration(File root,GenerationRegistration gen,char[] password,long version)throws Exception{
        verifyGenerationMaterialsOnDisk(root,gen);
        File file=generationDbFile(root,gen.generationId),env=generationEnvelopeFile(root,gen.generationId);
        requireProductSidecarFree(file,env);
        var header=KanataKeyEnvelope.readHeader(new android.util.AtomicFile(env));byte[] kek=null,dek=null,raw=null;
        try{
            kek=KanataP7NativeCredentialKdf.derive(password,header.getString("salt"));dek=KanataKeyEnvelope.unwrap(kek,header);
            raw=KanataKeyEnvelope.rawSqlCipherKey(dek);
            System.loadLibrary("sqlcipher");
            try(var db=net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(file.getPath(),raw,null,
                    net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY|net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS,(d,e)->{},null)){
                if(!db.isReadOnly())throw new IOException("P7_PRODUCT_RESTORE_READBACK");
                verifyMigratedLiveDataset(db,gen.datasetIdentity,version);
            }
        }finally{for(byte[] value:new byte[][]{kek,dek,raw})if(value!=null)Arrays.fill(value,(byte)0);}
        requireProductSidecarFree(file,env);verifyGenerationMaterialsOnDisk(root,gen);
    }

    // Advisory only: no capability is issued by probing a staged restore.
    static String productPortableRestorePhase(Context context,AuthoritativeState state){
        if(!KanataP7NativeChatPlugin.productBuild(context)||!productRestoreMarkerPresent(context)
                ||state==null||state.installation==null||state.headRecord==null)return "";
        try{
            File root=defaultControlRoot(context).getCanonicalFile();
            try(var lock=acquireExistingControlLock(root)){
                var now=probeLocked(context,root,AndroidKeyStoreBackend.INSTANCE,FaultInjector.NONE);
                if(now.headRecord==null||!state.headRecord.recordDigest.equals(now.headRecord.recordDigest))return "";
                var stage=readProductRestoreStage(context,now.installation);
                if(!productRestoreHead(now.headRecord,stage))return "";
                if(STATE_PREPARED.equals(now.headRecord.state)&&!now.headRecord.abortOnly)return "PRODUCT_RESTORE_PREPARED";
                if(STATE_DECISION.equals(now.headRecord.state))return "PRODUCT_RESTORE_DECIDED";
                return "PRODUCT_RESTORE_RECOVER_PREVIOUS";
            }
        }catch(Exception denied){return "";}
    }
    // Native confirmation only: a target decision may be selected only from
    // exact PREPARED. Interrupted GATE or pre-GATE state is rollback-only;
    // an existing decision is irreversible. Both existing Auth/Vault slots
    // must remain exactly unchanged, and old database files are retained.
    static String confirmProductPortableRestore(Context context,char[] master,String expectedHead,boolean targetConsent,
            long se,long we,java.util.function.BooleanSupplier live)throws Exception{
        KanataP7ProductionPortableProfile.requireApproved();
        if(!KanataP7NativeChatPlugin.productBuild(context)||android.os.Looper.myLooper()==android.os.Looper.getMainLooper()
                ||live==null||!live.getAsBoolean()||expectedHead==null||!expectedHead.matches("[a-f0-9]{64}"))
            throw new IOException("P7_PRODUCT_RESTORE_OWNER");
        var auth=KanataP7PersistedAuthProbe.observeProductIntegration(context,master);
        if(auth==null||!KanataP7PreviousVaultReplayProbe.decryptsExistingSlots(context,master))throw new IOException("P7_PRODUCT_RESTORE_AUTH");
        File root=defaultControlRoot(context).getCanonicalFile(),marker=productRestoreMarker(context);
        var keys=AndroidKeyStoreBackend.INSTANCE;
        try(var lock=acquireExistingControlLock(root)){
            var initial=probeLocked(context,root,keys,FaultInjector.NONE);
            if(initial.headRecord==null||initial.installation==null||!expectedHead.equals(initial.headRecord.recordDigest))throw new IOException("P7_PRODUCT_RESTORE_CHANGED");
            var stage=readProductRestoreStage(context,initial.installation);var head=initial.headRecord;
            if(!productRestoreHead(head,stage)||targetConsent&&(!STATE_PREPARED.equals(head.state)||head.abortOnly))
                throw new IOException("P7_PRODUCT_RESTORE_DECISION_REFUSED");
            var guard=new FaultInjector(){
                @Override public void beforeRename(String label)throws IOException{check();}
                void check()throws IOException{
                    try{
                        if(!live.getAsBoolean()||!auth.stillCurrentFor(context)||!isP7CredentialControlLockCurrent(root,lock)
                                ||!KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(se)||!KanataDurableWriterCoordinator.isClosedAndDrainedAt(we)
                                ||!stage.markerPin.equals(P7CredentialFilePin.capture(marker))||!stage.markerDigest.equals(sha256FileHex(marker))
                                ||!stage.credential.equals(KanataP7PreviousCredentialBinding.capture(context,initial.installation.installationId,stage.txn))
                                ||!stage.preferencesDigest.equals(productRestorePreferencesDigest(context)))
                            throw new IOException("P7_PRODUCT_RESTORE_REVOKED");
                        var slots=KanataP7PreviousVaultReplayProbe.productSlots(context.getSharedPreferences(
                                KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,Context.MODE_PRIVATE).getAll());
                        if(!KanataP7PersistedAuthProbe.productVaultMatchesDisk(context,slots))throw new IOException("P7_PRODUCT_RESTORE_CREDENTIAL_CHANGED");
                    }catch(Exception refused){throw new IOException("P7_PRODUCT_RESTORE_REVOKED",refused);}
                }
            };
            guard.check();
            if(head.recordDigest.equals(stage.predecessor)){
                verifyProductRestoredGeneration(root,stage.previous,master,stage.previousVersion);
                guard.check();if(!marker.delete())throw new IOException("P7_PRODUCT_RESTORE_MARKER");fsyncDirectoryStrict(root);
                if(productRestoreMarkerPresent(context)||!isAppOwnedProductReady(context,probeLocked(context,root,keys,FaultInjector.NONE)))
                    throw new IOException("P7_PRODUCT_RESTORE_CHANGED");
                return "RESTORE_ROLLED_BACK";
            }
            if(STATE_GATE.equals(head.state)){
                verifyProductRestoredGeneration(root,stage.previous,master,stage.previousVersion);
                guard.check();
                head=compareAndSetTransition(context,root,stage.txn,stage.owner,stage.epoch,head.sequence,head.recordDigest,STATE_PREPARED,
                        DIR_NONE,true,head.preparedDigest,stage.previous,null,stage.previous.generationId,stage.target.dbSha256Hex,"","",
                        null,null,null,false,0L,keys,guard);
            }
            if(STATE_PREPARED.equals(head.state)){
                boolean takeTarget=targetConsent&&!head.abortOnly;
                var chosen=takeTarget?stage.target:stage.previous;
                verifyProductRestoredGeneration(root,chosen,master,takeTarget?stage.targetVersion:stage.previousVersion);
                guard.check();
                head=compareAndSetTransition(context,root,stage.txn,stage.owner,stage.epoch,head.sequence,head.recordDigest,STATE_DECISION,
                        takeTarget?DIR_TARGET:DIR_PREVIOUS,head.abortOnly,head.preparedDigest,null,null,chosen.generationId,null,null,"",
                        null,null,null,false,0L,keys,guard);
            }
            boolean chosenTarget=DIR_TARGET.equals(head.decisionDirection);
            if(!chosenTarget&&!DIR_PREVIOUS.equals(head.decisionDirection)||chosenTarget&&head.abortOnly)
                throw new IOException("P7_PRODUCT_RESTORE_DECISION_REFUSED");
            var chosen=chosenTarget?stage.target:stage.previous;long version=chosenTarget?stage.targetVersion:stage.previousVersion;
            if(STATE_DECISION.equals(head.state)){
                verifyProductRestoredGeneration(root,chosen,master,version);guard.check();
                recordDecisionGenerationVerified(context,root,head,chosen,keys);guard.check();
                assertDecisionGenerationVerified(context,root,head,keys);
                head=compareAndSetTransition(context,root,stage.txn,stage.owner,stage.epoch,head.sequence,head.recordDigest,STATE_FINALIZED,
                        head.decisionDirection,head.abortOnly,head.preparedDigest,null,null,chosen.generationId,null,null,"",null,null,null,false,0L,keys,guard);
            }
            var now=probeLocked(context,root,keys,FaultInjector.NONE);
            if(now.headRecord==null||!head.recordDigest.equals(now.headRecord.recordDigest)||!STATE_FINALIZED.equals(head.state)
                    ||!productRestoreHead(head,stage)||!chosen.generationId.equals(head.activeGenerationId)
                    ||now.blocked||!"READY".equals(now.recoveryAction))throw new IOException("P7_PRODUCT_RESTORE_FINALIZE");
            verifyProductRestoredGeneration(root,chosen,master,version);guard.check();
            if(!marker.delete())throw new IOException("P7_PRODUCT_RESTORE_MARKER");fsyncDirectoryStrict(root);
            if(productRestoreMarkerPresent(context)||!isAppOwnedProductReady(context,probeLocked(context,root,keys,FaultInjector.NONE)))
                throw new IOException("P7_PRODUCT_RESTORE_FINALIZE");
            return chosenTarget?"RESTORE_COMPLETED":"RESTORE_ROLLED_BACK";
        }
    }

    static final class ProductActiveConversationSession implements NativeReplySession {
        private final Context context;private final File root;private final ProductReadyPin pin;
        private final KanataP7PersistedAuthProbe.VerifiedSlotObservation auth;
        private final long sqliteEpoch,writerEpoch;private final byte[] kek;
        private final java.util.function.BooleanSupplier foreground;
        private final Thread worker=Thread.currentThread();
        private boolean closed,inOperation;private long datasetVersion;
        private KanataP7NativePrivateReply.Plan privatePlan;
        @FunctionalInterface private interface ProductWrite {
            Object run(net.zetetic.database.sqlcipher.SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception;
        }
        boolean owns(Context host,Context assets){
            return current()&&host!=null&&host.getApplicationContext()==context&&assets==context&&KanataP7NativeChatPlugin.productBuild(context);
        }
        private ProductActiveConversationSession(Context c,File r,ProductReadyPin p,
                KanataP7PersistedAuthProbe.VerifiedSlotObservation a,long se,long we,byte[] k,
                java.util.function.BooleanSupplier fg){context=c;root=r;pin=p;auth=a;sqliteEpoch=se;writerEpoch=we;kek=k;foreground=fg;}
        private IOException refused(){return new IOException("P7_PRODUCT_ACTIVE_SESSION_REFUSED");}
        private boolean current(){return !closed&&Thread.currentThread()==worker&&foreground.getAsBoolean()&&auth.stillCurrentFor(context);}
        KanataP7NativeProviderCredentialSource.Scope providerScope(String lease,String scope,long revision)throws Exception{
            // The same immutable native Auth/active dataset pin was verified
            // on session open and is rechecked in each SQL operation. During
            // network streaming, recheck its durable authority without opening
            // a fresh SQLCipher connection for every network chunk.
            if(!current()||inOperation)throw refused();
            try(var lock=acquireExistingControlLock(root)){
                if(!pin.same(observeProductReadyLocked(context,root,lock,sqliteEpoch,writerEpoch,this::current)))throw refused();
                return new KanataP7NativeProviderCredentialSource.Scope(pin.install.installationId,pin.registration.generationId,
                        pin.registration.datasetIdentity,lease,scope,revision);
            }
        }
        static boolean supported(KanataP7NativeChatCommand.Request request){
            return request!=null&&(KanataP7NativeChatCommand.isPreparedSourceSend(request)
                    ||KanataP7NativeChatCommand.isDirectoryInspect(request)||KanataP7NativeChatCommand.isDirectoryMutation(request)
                    ||KanataP7NativeChatCommand.isMessageRevision(request)||KanataP7NativeChatCommand.isGroupLimits(request)
                    ||KanataP7NativeChatCommand.isRoleControl(request)||KanataP7NativeChatCommand.isActivityControl(request)
                    ||KanataP7NativeChatCommand.isWorldPolicyControl(request)||KanataP7NativeChatCommand.isScheduleControl(request)
                    ||KanataP7NativeChatCommand.isWorldActivityView(request)||Set.of(
                    KanataP7NativeChatCommand.Kind.INSPECT_LIFE_BINDING,KanataP7NativeChatCommand.Kind.INSPECT_USAGE_TOTALS,
                    KanataP7NativeChatCommand.Kind.RUN_PRODUCT_RULE_WORLD,
                    KanataP7NativeChatCommand.Kind.LIST_WORLDS,KanataP7NativeChatCommand.Kind.LIST_CONVERSATIONS,
                    KanataP7NativeChatCommand.Kind.LIST_CARDS,KanataP7NativeChatCommand.Kind.LIST_ACTORS,
                    KanataP7NativeChatCommand.Kind.READ_CONVERSATION,KanataP7NativeChatCommand.Kind.INSPECT_CONVERSATION_KIND,
                    KanataP7NativeChatCommand.Kind.INSPECT_DEFAULT_PRESET,KanataP7NativeChatCommand.Kind.INITIALIZE_DEFAULT_PRESET).contains(request.kind()));
        }
        private boolean productFreshPresetEligible()throws Exception{
            var prefs=context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,Context.MODE_PRIVATE);
            String verifier=KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll());
            return pin.head.sequence==0&&"genesis".equals(pin.head.kind)&&KanataP7PersistedAuthProbe.isCanonicalNativeVerifier(verifier)
                    &&pin.registration.datasetIdentity.matches("p7-[0-9a-f-]{36}")
                    &&pin.head.inputDigest.equals(productGenesisAuthDigest(pin.install,pin.registration,verifier));
        }
        Object readCommand(KanataP7NativeChatCommand.Request request)throws Exception{
            if(!supported(request)||KanataP7NativeChatCommand.isPreparedSourceSend(request))throw refused();
            if(request.kind()==KanataP7NativeChatCommand.Kind.RUN_PRODUCT_RULE_WORLD){
                if(privatePlan!=null)throw refused();
                return operate(null,(db,catalog,guard)->{
                    var policy=KanataP7NativeWorldPolicy.read(KanataP7NativeWorldPolicySql.bind(db,catalog,guard),guard::check,request.worldId());
                    var world=policy.world();
                    if(!world.autonomy()||policy.fields().daily()!=0)return Map.of("state","OK","data",Map.of("worldId",world.id(),"status","not-needed","windows",0,"ruleEvents",0));
                    var exact=KanataP7NativeChatCommand.parse(Map.of("type","advanceManualWindow","worldId",world.id(),
                            "worldRevision",world.revision(),"watermark",world.watermark()));
                    var write=new KanataP7NativeManualWindow.Write(exact,this::current);
                    write.record(context,db,catalog,guard);var receipt=write.receipt();
                    return Map.of("state","OK","data",Map.of("worldId",world.id(),"status",receipt.windows()>0?"completed":"not-needed",
                            "windows",receipt.windows(),"ruleEvents",receipt.events()));
                },this::current);
            }
            if(KanataP7NativeChatCommand.isRoleControl(request)){
                if(privatePlan!=null)throw refused();var write=new KanataP7NativeRoleControls.Write(request,this::current);
                return operate(null,(db,catalog,guard)->{write.record(context,db,catalog,guard);return Map.of("state","OK","data",write.receipt());},this::current);
            }
            if(KanataP7NativeChatCommand.isActivityControl(request)){
                if(privatePlan!=null)throw refused();
                if(request.kind()==KanataP7NativeChatCommand.Kind.INSPECT_WORLD_ACTIVITY||request.kind()==KanataP7NativeChatCommand.Kind.INSPECT_ACTOR_ACTIVITY)
                    return backup((db,guard)->Map.of("state","OK","data",KanataP7NativeActivitySql.inspect(db,productCatalog(),guard,request).wire()));
                var write=new KanataP7NativeActivitySql.Write(request,this::current);
                return operate(null,(db,catalog,guard)->{write.record(context,db,catalog,guard);return Map.of("state","OK","data",write.receipt().wire());},this::current);
            }
            if(KanataP7NativeChatCommand.isWorldPolicyControl(request)){
                if(privatePlan!=null)throw refused();
                if(request.kind()==KanataP7NativeChatCommand.Kind.INSPECT_WORLD_POLICY)
                    return backup((db,guard)->Map.of("state","OK","data",KanataP7NativeWorldPolicySql.inspect(db,productCatalog(),guard,request).wire()));
                var write=new KanataP7NativeWorldPolicySql.Write(request,this::current);
                return operate(null,(db,catalog,guard)->{write.record(context,db,catalog,guard);return Map.of("state","OK","data",write.receipt().wire());},this::current);
            }
            if(KanataP7NativeChatCommand.isScheduleControl(request)){
                if(privatePlan!=null)throw refused();
                if(request.kind()==KanataP7NativeChatCommand.Kind.LIST_ACTOR_SCHEDULES)return backup((db,guard)->
                        Map.of("state","OK","data",KanataP7NativeVirtualScheduleSql.list(db,productCatalog(),guard,request).wire()));
                if(request.kind()==KanataP7NativeChatCommand.Kind.INSPECT_ACTOR_SCHEDULE)return backup((db,guard)->
                        Map.of("state","OK","data",KanataP7NativeVirtualScheduleSql.inspect(db,productCatalog(),guard,request)));
                var write=new KanataP7NativeVirtualScheduleSql.Write(request,this::current);
                return operate(null,(db,catalog,guard)->{write.record(context,db,catalog,guard);return Map.of("state","OK","data",write.receipt().wire());},this::current);
            }
            if(KanataP7NativeChatCommand.isWorldActivityView(request)){
                if(privatePlan!=null)throw refused();
                return backup((db,guard)->Map.of("state","OK","data",KanataP7NativeWorldActivityViewSql.execute(db,productCatalog(),guard,request)));
            }
            if(KanataP7NativeChatCommand.isMessageRevision(request)){
                if(privatePlan!=null)throw refused();
                if(request.kind()==KanataP7NativeChatCommand.Kind.INSPECT_MESSAGE_REVISION)return backup((db,guard)->
                        Map.of("state","OK","data",KanataP7NativeMessageRevisionRehearsal.inspectPinned(db,guard,request.worldId(),request.conversationId(),request.text())));
                boolean deleted=request.kind()==KanataP7NativeChatCommand.Kind.DELETE_MESSAGE;
                var write=new KanataP7NativeMessageRevisionRehearsal.Write(context,new KanataP7NativeMessageRevisionRehearsal.Request(
                        request.worldId(),request.conversationId(),request.text(),request.expectedRevision(),request.payload(),deleted),this::current);
                return operate(null,(db,catalog,guard)->{write.record(context,db,catalog,guard);var receipt=write.receipt();
                        return Map.of("state","OK","data",Map.of("worldId",request.worldId(),"conversationId",request.conversationId(),
                                "messageId",receipt.id(),"revision",receipt.revision(),"deleted",receipt.deleted()));},this::current);
            }
            if(KanataP7NativeChatCommand.isGroupLimits(request)){
                if(privatePlan!=null)throw refused();
                if(request.kind()==KanataP7NativeChatCommand.Kind.INSPECT_GROUP_LIMITS)return backup((db,guard)->
                        Map.of("state","OK","data",KanataP7NativeGroupLimits.read(db,productCatalog(),guard,request.worldId(),request.conversationId()).wire()));
                return operate(null,(db,catalog,guard)->Map.of("state","OK","data",KanataP7NativeGroupLimits.update(db,catalog,guard,request).wire()),this::current);
            }
            if(KanataP7NativeChatCommand.isDirectoryMutation(request)){
                if(privatePlan!=null)throw refused();
                return operate(null,(db,catalog,guard)->KanataP7NativeDirectorySqlTransaction.execute(db,catalog,guard,request),()->true);
            }
            if(KanataP7NativeChatCommand.isDirectoryInspect(request))return backup((db,guard)->
                    KanataP7NativeDirectorySqlTransaction.execute(db,productCatalog(),guard,request));
            if(request.kind()==KanataP7NativeChatCommand.Kind.INSPECT_DEFAULT_PRESET)return backup((db,guard)->{
                boolean eligible=productFreshPresetEligible()&&KanataP7DefaultPresetRehearsal.available(context,context,db,pin.registration.datasetIdentity,guard);
                return java.util.Map.of("state","OK","data",java.util.Map.of("available",eligible));
            });
            if(request.kind()==KanataP7NativeChatCommand.Kind.INITIALIZE_DEFAULT_PRESET){
                if(privatePlan!=null||!productFreshPresetEligible())throw refused();
                return operate(null,(db,catalog,guard)->{
                    if(!productFreshPresetEligible())throw refused();
                    var receipt=KanataP7DefaultPresetRehearsal.seed(context,context,db,pin.registration.datasetIdentity,guard);
                    return java.util.Map.of("state","OK","data",java.util.Map.of("worldId",receipt.worldId(),"digest",receipt.digest()));
                },()->true);
            }
            return backup((db,guard)->{
                var catalog=productCatalog();guard.check();
                return KanataP7NativeConversationQuery.readAuthenticated(db,catalog,request,context,guard);
            });
        }
        private JSONObject productCatalog()throws Exception{
            try(var input=context.getAssets().open("kanata-sqlite-catalog.json")){
                return new JSONObject(new String(input.readAllBytes(),StandardCharsets.UTF_8));
            }
        }
        @Override public Object backup(RotatedConversationSession.BackupRead exporter)throws Exception{
            if(exporter==null)throw refused();return operate(exporter,null,()->true);
        }
        @Override public Object backupPinned(String expectedHead,String expectedDb,RotatedConversationSession.BackupRead exporter)throws Exception{
            return backup(pinBackup(pin.head.recordDigest,generationDbFile(root,pin.registration.generationId),expectedHead,expectedDb,exporter));
        }
        @Override public void executeScopedWriteRehearsal(Context assets,KanataP7NativeScopedWrite write)throws Exception{
            if(!owns(context,assets)||write==null||!scopedWriteAllowed(write,privatePlan)
                    ||(!(write instanceof KanataP7NativePreparedSourceSave.Write)&&!(write instanceof KanataP7NativeTerminalReplyUsage.Write)
                       &&!(write instanceof KanataP7NativeCardImportRehearsal.Write)
                       &&!(write instanceof KanataP7NativeWeightInsight.Write)&&!(write instanceof KanataP7NativeAdditionalLifeInsight.Write)
                       &&!(write instanceof KanataP7NativeRecurringLifeInsight.Write)&&!(write instanceof KanataP7NativeAggregateLifeInsight.Write)
                       &&!(write instanceof KanataP7NativeActualSummaryStage.Write)&&!(write instanceof KanataP7NativeActualMemoryStage.Write)
                       &&!(write instanceof KanataP7NativeMemoryReviewStage.Write)&&!(write instanceof KanataP7NativeCandidateEvent.Write)
                       &&!(write instanceof KanataP7NativeEventManagement.Write)&&!(write instanceof KanataP7NativeManualWindow.Write)
                       &&!(write instanceof KanataP7NativeSocialStage.Write)&&!(write instanceof KanataP7NativeActualContactStage.Write)
                       &&!(write instanceof KanataP7NativeReplyTiming.Write)&&!(write instanceof KanataP7NativeDeferredReply.ActionWrite)
                       &&!(write instanceof KanataP7NativeDeferredReply.ExpireWrite)&&!(write instanceof KanataP7NativeDeferredReply.FailureWrite)
                       &&!(write instanceof KanataP7NativeDeferredReply.GroupFailureWrite)))throw refused();
            operate(null,(db,catalog,guard)->{write.record(context,db,catalog,guard);return Boolean.TRUE;},write.current(),write);
            if(write instanceof KanataP7NativeDeferredReply.FailureWrite)privatePlan=null;
        }
        private Object operate(RotatedConversationSession.BackupRead read,ProductWrite write,java.util.function.BooleanSupplier valid)throws Exception{
            return operate(read,write,valid,null);
        }
        private Object operate(RotatedConversationSession.BackupRead read,ProductWrite write,java.util.function.BooleanSupplier valid,KanataP7NativeScopedWrite scoped)throws Exception{
            if(!current()||inOperation||(read==null)==(write==null))throw refused();
            inOperation=true;byte[] dek=null,raw=null;boolean writing=write!=null;
            java.util.function.BooleanSupplier alive=()->current()&&valid.getAsBoolean();
            try(var lock=acquireExistingControlLock(root)){
                if(!pin.same(observeProductReadyLocked(context,root,lock,sqliteEpoch,writerEpoch,alive)))throw refused();
                File file=generationDbFile(root,pin.registration.generationId),env=generationEnvelopeFile(root,pin.registration.generationId);
                verifyScopedCardPin(scoped,pin.head.recordDigest,file);
                dek=KanataKeyEnvelope.unwrap(kek,KanataKeyEnvelope.readHeader(new android.util.AtomicFile(env)));
                raw=KanataKeyEnvelope.rawSqlCipherKey(dek);System.loadLibrary("sqlcipher");
                Object result;
                int flags=(writing?net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READWRITE:net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY)
                        |net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS;
                try(var db=net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(file.getPath(),raw,null,flags,(unused,error)->{},null)){
                    if(db.isReadOnly()==writing)throw refused();
                    try(var row=db.rawQuery("SELECT user_id,data_version FROM dataset_metadata WHERE singleton=1",new Object[0])){
                        if(!row.moveToFirst()||!pin.registration.datasetIdentity.equals(row.getString(0)))throw refused();
                        long observedVersion=row.getLong(1);
                        if((observedVersion!=1&&observedVersion!=2)||row.moveToNext()||(datasetVersion!=0&&datasetVersion!=observedVersion))throw refused();
                        verifyMigratedLiveDataset(db,pin.registration.datasetIdentity,observedVersion);datasetVersion=observedVersion;
                    }
                    if(writing)db.setForeignKeyConstraintsEnabled(true);
                    KanataP7NativeTurnWrite.Guard guard=()->{
                        if(!alive.getAsBoolean()||!db.isOpen()||!isP7CredentialControlLockCurrent(root,lock)
                                ||!KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(sqliteEpoch)
                                ||!KanataDurableWriterCoordinator.isClosedAndDrainedAt(writerEpoch)
                                ||!pin.installationDigest.equals(sha256Hex(readBoundedFile(new File(root,INSTALLATION_FILE_NAME),MAX_CONTROL_FILE_BYTES)))
                                ||!pin.headDigest.equals(sha256Hex(readBoundedFile(new File(root,HEAD_FILE_NAME),MAX_CONTROL_FILE_BYTES)))
                                ||!sameOrdinaryFileIdentity(pin.database,P7CredentialFilePin.capture(file))
                                ||!pin.envelope.equals(P7CredentialFilePin.capture(env))
                                ||!pin.registration.envelopeSha256Hex.equals(sha256FileHex(env)))throw refused();
                    };
                    guard.check();
                    if(!writing){result=read.export(db,guard);guard.check();}
                    else{
                        db.beginTransaction();
                        try{guard.check();result=write.run(db,productCatalog(),guard);guard.check();db.setTransactionSuccessful();}
                        finally{db.endTransaction();}
                    }
                }
                if(!pin.same(observeProductReadyLocked(context,root,lock,sqliteEpoch,writerEpoch,alive)))throw refused();
                return result;
            }catch(Exception|LinkageError failure){close();throw failure;}
            finally{inOperation=false;if(dek!=null)Arrays.fill(dek,(byte)0);if(raw!=null)Arrays.fill(raw,(byte)0);}
        }
        @Override public KanataP7NativePrivateReply.Plan preparePrivateReply(String w,String c,String source,KanataP7NativeDeferredReply.Claim claim)throws Exception{
            if(!current()||privatePlan!=null)throw refused();
            privatePlan=(KanataP7NativePrivateReply.Plan)backup((db,guard)->KanataP7NativePrivateReply.prepare(
                    KanataP7NativeTurnSqlTransaction.observe(db,productCatalog()),guard,w,c,source,claim));
            return privatePlan;
        }
        @Override public KanataP7NativePrivateReply.Receipt commitPrivateReply(KanataP7NativePrivateReply.Plan plan)throws Exception{throw refused();}
        private Object applyReply(KanataP7NativePrivateReply.Plan plan,RotatedConversationSession.FullReplyWrite write,boolean commit)throws Exception{
            if(!current()||plan==null||privatePlan!=plan||write==null)throw refused();
            if(commit)privatePlan=null;
            return operate(null,(db,catalog,guard)->{
                var actual=KanataP7NativePrivateReply.prepare(KanataP7NativeTurnSqlTransaction.bind(db,catalog),guard,
                        plan.world(),plan.conversation(),plan.source(),plan.deferredClaim());
                if(!plan.equals(actual))throw refused();
                return write.commit(db,guard,plan);
            },()->true);
        }
        @Override public Object commitFullReplyRehearsal(KanataP7NativePrivateReply.Plan plan,RotatedConversationSession.FullReplyWrite write)throws Exception{return applyReply(plan,write,true);}
        @Override public Object writeFullReplyUsageRehearsal(KanataP7NativePrivateReply.Plan plan,RotatedConversationSession.FullReplyWrite write)throws Exception{return applyReply(plan,write,false);}
        @Override public Object executeGroupRoleRehearsal(Context assets,KanataP7NativeReplyContextRehearsal.GroupRoleWrite write)throws Exception{
            if(!owns(context,assets)||privatePlan!=null||write==null)throw refused();
            return operate(null,(db,catalog,guard)->write.attempt()!=null?
                    KanataP7NativeReplyContextRehearsal.recordGroupRoleUsagePinned(context,assets,db,catalog,guard,write):
                    KanataP7NativeReplyContextRehearsal.commitGroupRolePinned(context,assets,db,catalog,guard,write),()->true);
        }
        // Only trusted native SAF + an approved complete decoder can enter.
        // Prepare creates and verifies an unpublished encrypted generation,
        // then publishes GATE/PREPARED, never the target decision.
        ControlRecord prepareProductPortableRestore(char[] master,java.io.InputStream source,long bytes,String expectedHash,
                KanataP7ProductionPortableProfile.Limits profile,ProductPortableDecoder decoder)throws Exception{
            if(profile!=KanataP7ProductionPortableProfile.requireApproved()||!current()||inOperation||privatePlan!=null
                    ||source==null||decoder==null||bytes<64||bytes>profile.packageBytes()||expectedHash==null||!expectedHash.matches("[a-f0-9]{64}")
                    ||productProviderIntentPresent(context)||productRestoreMarkerPresent(context))throw refused();
            if(!KanataP7PersistedAuthProbe.verifyValue(KanataP7PersistedAuthProbe.stableSlotFromSnapshot(context.getSharedPreferences(
                    KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,Context.MODE_PRIVATE).getAll()),master))throw refused();
            var tables=KanataP7LegacyMigrationCatalogAsset.ordinary(context,context).getJSONObject("expectedCounts");
            long previousRows=(Long)backup((db,guard)->{guard.check();return restoreBusinessCount(db,tables);});
            long previousVersion=datasetVersion;
            inOperation=true;
            try(var lock=acquireExistingControlLock(root)){
                if(!pin.same(observeProductReadyLocked(context,root,lock,sqliteEpoch,writerEpoch,this::current))
                        ||readNativeSourceHintLocked(context,context,lock,pin.registration.datasetIdentity)!=null)throw refused();
                var predecessor=pin.head;var prior=pin.registration;
                File oldDb=generationDbFile(root,prior.generationId),oldEnv=generationEnvelopeFile(root,prior.generationId);
                requireProductSidecarFree(oldDb,oldEnv);
                var oldPin=P7CredentialFilePin.capture(oldDb);String oldDigest=sha256FileHex(oldDb);
                fsyncExistingFile(oldDb,"p7-product-restore-previous",FaultInjector.NONE);fsyncDirectoryStrict(oldDb.getParentFile());
                if(!oldPin.equals(P7CredentialFilePin.capture(oldDb)))throw refused();
                var previous=new GenerationRegistration(prior.generationId,false,prior.relativeDir,oldDigest,prior.envelopeSha256Hex,
                        prior.schemaFingerprint,prior.cipherProfile,prior.kekBindingDomain,prior.datasetIdentity,previousRows,prior.tableCount);
                String txn="txn-"+java.util.UUID.randomUUID(),owner="native-product-restore-"+java.util.UUID.randomUUID();
                String credentials=KanataP7PreviousCredentialBinding.capture(context,pin.install.installationId,txn);
                String preferencesDigest=productRestorePreferencesDigest(context);
                if(credentials==null||predecessor.epoch==Long.MAX_VALUE)throw refused();
                var expectedHeadFile=new java.util.concurrent.atomic.AtomicReference<>(pin.headDigest);
                var stageMarkerPin=new java.util.concurrent.atomic.AtomicReference<P7CredentialFilePin>();
                var stageMarkerDigest=new java.util.concurrent.atomic.AtomicReference<String>();
                var sourceGuard=(KanataP7BoundedDocumentInput.OwnerGuard)()->{
                    try{
                        if(!current()||!isP7CredentialControlLockCurrent(root,lock)
                                ||!expectedHeadFile.get().equals(sha256Hex(readBoundedFile(new File(root,HEAD_FILE_NAME),MAX_CONTROL_FILE_BYTES)))
                                ||!pin.installationDigest.equals(sha256Hex(readBoundedFile(new File(root,INSTALLATION_FILE_NAME),MAX_CONTROL_FILE_BYTES)))
                                ||!KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(sqliteEpoch)
                                ||!KanataDurableWriterCoordinator.isClosedAndDrainedAt(writerEpoch)
                                ||!oldPin.equals(P7CredentialFilePin.capture(oldDb))||!pin.envelope.equals(P7CredentialFilePin.capture(oldEnv))
                                ||!credentials.equals(KanataP7PreviousCredentialBinding.capture(context,pin.install.installationId,txn))
                                ||stageMarkerPin.get()!=null&&(!stageMarkerPin.get().equals(P7CredentialFilePin.capture(productRestoreMarker(context)))
                                    ||!stageMarkerDigest.get().equals(sha256FileHex(productRestoreMarker(context)))))
                            throw refused();
                    }catch(Exception denied){throw new IOException("P7_PRODUCT_RESTORE_REVOKED",denied);}
                };
                sourceGuard.assertCurrent();
                String targetId="gen-"+java.util.UUID.randomUUID();File targetDir=generationDir(root,targetId);
                java.nio.file.Files.createDirectory(targetDir.toPath());
                byte[] newKek=null,newDek=null,raw=null,borrowed=null;long targetRows,targetVersion;ProductRestoreDecodeProof decoded;
                try{
                    var header=KanataKeyEnvelope.newHeader();newKek=KanataP7NativeCredentialKdf.derive(master,header.getString("salt"));
                    newDek=KanataKeyEnvelope.create(new android.util.AtomicFile(generationEnvelopeFile(root,targetId)),header,newKek);
                    raw=KanataKeyEnvelope.rawSqlCipherKey(newDek);borrowed=raw.clone();
                    try(var sealed=new KanataP7RestoreSourceSeal(source,bytes,sourceGuard)){
                        decoded=decoder.decode(sealed,generationDbFile(root,targetId),borrowed,profile);
                        if(decoded==null||decoded.verifierCount()!=50||decoded.transcript()==null||!decoded.transcript().matches("[a-f0-9]{64}")
                                ||!sealed.finish().matches(expectedHash,bytes))throw refused();
                    }
                    sourceGuard.assertCurrent();
                    try(var db=net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(generationDbFile(root,targetId).getPath(),raw,null,
                            net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY|net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS,(d,e)->{},null)){
                        try(var row=db.rawQuery("SELECT user_id,data_version FROM dataset_metadata WHERE singleton=1",new Object[0])){
                            if(!row.moveToFirst()||!prior.datasetIdentity.equals(row.getString(0)))throw refused();
                            targetVersion=row.getLong(1);if((targetVersion!=1&&targetVersion!=2)||row.moveToNext())throw refused();
                        }
                        verifyMigratedLiveDataset(db,prior.datasetIdentity,targetVersion);targetRows=restoreBusinessCount(db,tables);
                    }
                }finally{for(byte[] secret:new byte[][]{newKek,newDek,raw,borrowed})if(secret!=null)Arrays.fill(secret,(byte)0);}
                var target=new GenerationRegistration(targetId,false,"generations/"+targetId,
                        sha256FileHex(generationDbFile(root,targetId)),sha256FileHex(generationEnvelopeFile(root,targetId)),
                        prior.schemaFingerprint,prior.cipherProfile,prior.kekBindingDomain,prior.datasetIdentity,targetRows,prior.tableCount);
                var guard=new FaultInjector(){@Override public void beforeRename(String label)throws IOException{
                    sourceGuard.assertCurrent();try{if(!preferencesDigest.equals(productRestorePreferencesDigest(context)))throw refused();}
                    catch(Exception failure){throw new IOException("P7_PRODUCT_RESTORE_PREFERENCES_CHANGED",failure);}}};
                sealGenerationDirectory(root,target,guard);
                verifyProductRestoredGeneration(root,target,master,targetVersion);
                sourceGuard.assertCurrent();
                var before=probeLocked(context,root,AndroidKeyStoreBackend.INSTANCE,FaultInjector.NONE);
                if(before.headRecord==null||!predecessor.recordDigest.equals(before.headRecord.recordDigest)||productRestoreMarkerPresent(context))throw refused();
                verifyGenerationMaterialsOnDisk(root,previous);
                var marker=new JSONObject().put("format","p7-product-portable-restore-v1").put("installation",pin.install.installationId)
                        .put("profile",profile.reviewDigest()).put("predecessor",predecessor.recordDigest).put("txn",txn).put("owner",owner)
                        .put("epoch",predecessor.epoch+1).put("credential",credentials).put("preferencesDigest",preferencesDigest).put("previousVersion",previousVersion).put("targetVersion",targetVersion)
                        .put("previous",previous.toJson()).put("target",target.toJson()).put("sourceHash",expectedHash).put("sourceBytes",bytes)
                        .put("transcript",decoded.transcript());
                byte[] encoded=buildAuthenticatedEnvelope(AndroidKeyStoreBackend.INSTANCE,guard,pin.install.hmacKeyAlias,pin.install.installationId,PRODUCT_RESTORE_PURPOSE,marker);
                try{writeAtomicDurableVerified(productRestoreMarker(context),encoded,"p7-product-restore-marker",guard);}
                finally{Arrays.fill(encoded,(byte)0);}
                stageMarkerDigest.set(sha256FileHex(productRestoreMarker(context)));stageMarkerPin.set(P7CredentialFilePin.capture(productRestoreMarker(context)));
                sourceGuard.assertCurrent();
                var gate=compareAndSetTransition(context,root,txn,owner,predecessor.epoch+1,predecessor.sequence,predecessor.recordDigest,
                        STATE_GATE,DIR_NONE,false,"",previous,null,previous.generationId,target.dbSha256Hex,"","",
                        KanataP7RestoreRecoveryPlan.KIND,KanataP7RestoreRecoveryPlan.SCOPE,java.util.List.of("kanata-sqlite"),false,0L,AndroidKeyStoreBackend.INSTANCE,guard);
                expectedHeadFile.set(sha256Hex(readBoundedFile(new File(root,HEAD_FILE_NAME),MAX_CONTROL_FILE_BYTES)));sourceGuard.assertCurrent();
                var prepared=compareAndSetTransition(context,root,txn,owner,gate.epoch,gate.sequence,gate.recordDigest,STATE_PREPARED,
                        DIR_NONE,false,gate.preparedDigest,previous,target,previous.generationId,target.dbSha256Hex,"","",null,null,null,
                        false,0L,AndroidKeyStoreBackend.INSTANCE,guard);
                var after=probeLocked(context,root,AndroidKeyStoreBackend.INSTANCE,FaultInjector.NONE);
                if(after.headRecord==null||!prepared.recordDigest.equals(after.headRecord.recordDigest)||!after.blocked
                        ||!"BLOCKED_ROLLBACK_PREPARED".equals(after.recoveryAction))throw refused();
                return prepared;
            }finally{inOperation=false;close();}
        }

        RotationHeadBinding beginProductRotationGate()throws Exception{
            if(!current()||inOperation||privatePlan!=null||productProviderIntentPresent(context))throw refused();
            try(var lock=acquireExistingControlLock(root)){
                if(!pin.same(observeProductReadyLocked(context,root,lock,sqliteEpoch,writerEpoch,this::current))
                        ||readNativeSourceHintLocked(context,context,lock,pin.registration.datasetIdentity)!=null)throw refused();
                var head=pin.head;var prior=pin.registration;
                if(head.epoch==Long.MAX_VALUE)throw refused();
                File db=generationDbFile(root,prior.generationId),env=generationEnvelopeFile(root,prior.generationId);
                requireProductSidecarFree(db,env);var stat=Os.lstat(db.getPath());
                String dbDigest=sha256FileHex(db);var after=Os.lstat(db.getPath());
                if(!sameProductRotationImage(stat,after))throw refused();
                var descriptor=Os.open(db.getPath(),OsConstants.O_RDONLY|OsConstants.O_NOFOLLOW|OsConstants.O_CLOEXEC,0);
                try{if(!sameProductRotationImage(stat,Os.fstat(descriptor)))throw refused();Os.fsync(descriptor);}
                finally{Os.close(descriptor);}
                fsyncDirectoryStrict(db.getParentFile());
                var frozen=new GenerationRegistration(prior.generationId,false,prior.relativeDir,dbDigest,prior.envelopeSha256Hex,
                        prior.schemaFingerprint,prior.cipherProfile,prior.kekBindingDomain,prior.datasetIdentity,prior.totalBusinessRows,prior.tableCount);
                verifyGenerationMaterialsOnDisk(root,frozen);
                String txn="txn-"+java.util.UUID.randomUUID(),owner="native-product-"+java.util.UUID.randomUUID();
                String credential=KanataP7PreviousCredentialBinding.capture(context,pin.install.installationId,txn);
                if(credential==null)throw refused();
                var guard=new FaultInjector(){
                    @Override public void beforeRename(String label)throws IOException{
                        if(!"head".equals(label))return;
                        try{
                            requireProductSidecarFree(db,env);
                            if(current()&&isP7CredentialControlLockCurrent(root,lock)
                                    &&KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(sqliteEpoch)
                                    &&KanataDurableWriterCoordinator.isClosedAndDrainedAt(writerEpoch)
                                    &&sameProductRotationImage(stat,Os.lstat(db.getPath()))
                                    &&credential.equals(KanataP7PreviousCredentialBinding.capture(context,pin.install.installationId,txn)))return;
                        }catch(Exception denied){throw new IOException("P7_PRODUCT_ROTATION_GATE_REFUSED",denied);}
                        throw new IOException("P7_PRODUCT_ROTATION_GATE_REFUSED");
                    }
                };
                var gate=compareAndSetTransition(context,root,txn,owner,head.epoch+1,head.sequence,head.recordDigest,
                        STATE_GATE,DIR_NONE,false,"",frozen,null,head.activeGenerationId,credential,"","",
                        ROTATION_TX_KIND,ROTATION_TX_SCOPE,java.util.List.of("auth","passwords","kanata-sqlite"),
                        false,0L,AndroidKeyStoreBackend.INSTANCE,guard);
                var observed=probeLocked(context,root,AndroidKeyStoreBackend.INSTANCE,FaultInjector.NONE);
                var binding=new RotationHeadBinding(gate);binding.requireMatch(observed.headRecord);
                if(!observed.blocked||!"BLOCKED_ABORT_GATE".equals(observed.recoveryAction))throw refused();
                return binding;
            }finally{close();}
        }
        private static boolean sameProductRotationImage(StructStat first,StructStat second){
            return OsConstants.S_ISREG(first.st_mode)&&OsConstants.S_ISREG(second.st_mode)&&first.st_nlink==1&&second.st_nlink==1
                    &&first.st_dev==second.st_dev&&first.st_ino==second.st_ino&&first.st_size==second.st_size
                    &&first.st_mtime==second.st_mtime&&first.st_ctime==second.st_ctime;
        }

        private KanataP7PreviousVaultReplayProbe.ProductSlots productVaultSlots()throws Exception{
            var slots=KanataP7PreviousVaultReplayProbe.productSlots(context.getSharedPreferences(
                    KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,Context.MODE_PRIVATE).getAll());
            if(!KanataP7PersistedAuthProbe.productVaultMatchesDisk(context,slots))throw refused();return slots;
        }
        private String vaultRevision(KanataP7PreviousVaultReplayProbe.ProductSlots slots)throws Exception{
            return sha256Hex(new JSONObject().put("records",slots.records()==null?JSONObject.NULL:slots.records())
                    .put("categories",slots.categories()==null?JSONObject.NULL:slots.categories()).toString().getBytes(StandardCharsets.UTF_8));
        }
        void readProductVault(char[] password,String expectedHead,String expectedRevision,FreshVaultRead reader)throws Exception{
            if(!current()||inOperation||privatePlan!=null||productProviderIntentPresent(context))throw refused();
            inOperation=true;
            try(var lock=acquireExistingControlLock(root)){
                if(!pin.head.recordDigest.equals(expectedHead)||!pin.same(observeProductReadyLocked(context,root,lock,sqliteEpoch,writerEpoch,this::current)))throw refused();
                var slots=productVaultSlots();
                if(!vaultRevision(slots).equals(expectedRevision))throw refused();
                byte[] plain=KanataP7PreviousVaultReplayProbe.productPlain(slots,password);
                try{reader.read(plain);if(!current()||!slots.equals(productVaultSlots()))throw refused();}
                finally{KanataP7NativeVaultSnapshot.wipe(plain);}
            }finally{inOperation=false;}
        }
        void editProductVault(char[] password,String expectedHead,String expectedRevision,java.util.List<KanataP7NativeVaultSnapshot.Edit> edits)throws Exception{
            if(!current()||inOperation||privatePlan!=null||productProviderIntentPresent(context))throw refused();
            inOperation=true;
            try(var lock=acquireExistingControlLock(root)){
                if(!pin.head.recordDigest.equals(expectedHead)||!pin.same(observeProductReadyLocked(context,root,lock,sqliteEpoch,writerEpoch,this::current)))throw refused();
                var old=productVaultSlots();if(!vaultRevision(old).equals(expectedRevision))throw refused();
                byte[] prior=null,edited=null,check=null;
                try{
                    prior=KanataP7PreviousVaultReplayProbe.productPlain(old,password);
                    // A typed category in the add form is explicit; preserve all
                    // existing categories and insert it in the same edit if new.
                    var exact=new java.util.ArrayList<KanataP7NativeVaultSnapshot.Edit>();
                    var categories=new JSONObject(new String(prior,StandardCharsets.UTF_8)).getJSONArray("categories");
                    for(var edit:edits){
                        if(edit.kind()==KanataP7NativeVaultSnapshot.EditKind.ADD_RECORD){
                            String name=edit.record().getString("category");boolean found=false;
                            for(int i=0;i<categories.length();i++)if(name.equals(categories.getString(i)))found=true;
                            if(!found)exact.add(new KanataP7NativeVaultSnapshot.Edit(KanataP7NativeVaultSnapshot.EditKind.ADD_CATEGORY,name,null));
                        }
                        exact.add(edit);
                    }
                    edited=KanataP7NativeVaultSnapshot.applyEdits(prior,exact);
                    var next=KanataP7PreviousVaultReplayProbe.productSeal(edited,password);
                    if(!current()||!pin.same(observeProductReadyLocked(context,root,lock,sqliteEpoch,writerEpoch,this::current))
                            ||!old.equals(productVaultSlots()))throw refused();
                    if(!KanataP7PreviousVaultReplayProbe.commitProductSlots(context,old,next))throw refused();
                    java.util.function.BooleanSupplier authority=()->!closed&&Thread.currentThread()==worker&&foreground.getAsBoolean()
                            &&KanataP7PersistedAuthProbe.unchangedProductAuthAfterSettings(context,auth);
                    if(!authority.getAsBoolean()||!pin.same(observeProductReadyLocked(context,root,lock,sqliteEpoch,writerEpoch,authority))
                            ||!next.equals(productVaultSlots()))throw refused();
                    check=KanataP7PreviousVaultReplayProbe.productPlain(next,password);
                    if(!java.security.MessageDigest.isEqual(edited,check)||!authority.getAsBoolean())throw refused();
                }finally{KanataP7NativeVaultSnapshot.wipe(prior);KanataP7NativeVaultSnapshot.wipe(edited);KanataP7NativeVaultSnapshot.wipe(check);}
            }finally{inOperation=false;close();}
        }

        String configureProvider(String endpoint,String model,char[] secret)throws Exception{
            if(!current()||inOperation||privatePlan!=null)throw refused();
            inOperation=true;
            try(var lock=acquireExistingControlLock(root)){
                if(!pin.same(observeProductReadyLocked(context,root,lock,sqliteEpoch,writerEpoch,this::current)))throw refused();
                File intent=productProviderIntent(context);
                var keys=AndroidKeyStoreBackend.INSTANCE;
                final String purpose="p7-product-provider-settings";
                boolean pending=productProviderIntentPresent(context);
                JSONObject body;
                if(pending){
                    if(lstatMode(intent)==0||lstatMode(new File(intent.getPath()+".tmp"))!=0)throw refused();
                    body=readAndVerifyAuthenticatedEnvelope(intent,keys,FaultInjector.NONE,pin.install.hmacKeyAlias,pin.install.installationId,purpose);
                }else{
                    var old=KanataP7ProductProviderSettings.snapshot(context);
                    var next=KanataP7ProductProviderSettings.next(old,endpoint,model,secret);
                    body=new JSONObject().put("format","p7-product-provider-settings-v1").put("head",pin.head.recordDigest)
                            .put("generation",pin.registration.generationId).put("dataset",pin.registration.datasetIdentity)
                            .put("old",old.json()).put("next",next.json());
                    byte[] raw=buildAuthenticatedEnvelope(keys,FaultInjector.NONE,pin.install.hmacKeyAlias,pin.install.installationId,purpose,body);
                    try{
                        if(raw.length>128*1024||productProviderIntentPresent(context)||!current())throw refused();
                        writeAtomicDurableVerified(intent,raw,"p7-product-provider-settings-intent",FaultInjector.NONE);
                    }finally{Arrays.fill(raw,(byte)0);}
                }
                if(body.length()!=6||!"p7-product-provider-settings-v1".equals(body.getString("format"))
                        ||!pin.head.recordDigest.equals(body.getString("head"))||!pin.registration.generationId.equals(body.getString("generation"))
                        ||!pin.registration.datasetIdentity.equals(body.getString("dataset")))throw refused();
                var old=KanataP7ProductProviderSettings.parse(body.getJSONObject("old"));
                var next=KanataP7ProductProviderSettings.parse(body.getJSONObject("next"));
                if(!KanataP7ProductProviderSettings.verifyNext(next))throw refused();
                var receiptPin=P7CredentialFilePin.capture(intent);String receiptDigest=sha256FileHex(intent);
                java.util.function.BooleanSupplier authority=()->!closed&&Thread.currentThread()==worker&&foreground.getAsBoolean()
                        &&KanataP7PersistedAuthProbe.unchangedProductAuthAfterSettings(context,auth);
                // Controlled setting edit changes the prefs file inode only.
                // Continue only with exact same durable product store and
                // verified Auth verifier; original session is always retired.
                if(!authority.getAsBoolean()||!pin.same(observeProductReadyLocked(context,root,lock,sqliteEpoch,writerEpoch,authority)))throw refused();
                var actual=KanataP7ProductProviderSettings.snapshot(context);
                if(!(actual.sameFrames(old)||actual.sameFrames(next))
                        ||!(java.util.Objects.equals(actual.config(),old.config())||java.util.Objects.equals(actual.config(),next.config())))throw refused();
                if(!actual.sameFrames(next))KanataP7ProductProviderSettings.commitFrames(context,next);
                if(!authority.getAsBoolean()||!pin.same(observeProductReadyLocked(context,root,lock,sqliteEpoch,writerEpoch,authority)))throw refused();
                if(!java.util.Objects.equals(KanataP7ProductProviderSettings.snapshot(context).config(),next.config()))
                    KanataP7ProductProviderSettings.commitConfig(context,next);
                if(!authority.getAsBoolean()||!pin.same(observeProductReadyLocked(context,root,lock,sqliteEpoch,writerEpoch,authority))
                        ||!KanataP7ProductProviderSettings.snapshot(context).equals(next)
                        ||!KanataP7ProductProviderSettings.verifyNext(next)
                        ||!receiptPin.equals(P7CredentialFilePin.capture(intent))||!receiptDigest.equals(sha256FileHex(intent)))throw refused();
                if(!intent.delete())throw refused();fsyncDirectoryStrict(intent.getParentFile());
                if(productProviderIntentPresent(context))throw refused();
                return pending?"RECOVERED":"SAVED";
            }finally{inOperation=false;close();}
        }

        @Override public void close(){
            if(Thread.currentThread()!=worker)throw new IllegalStateException("P7_PRODUCT_SESSION_WRONG_WORKER");
            if(!closed){closed=true;privatePlan=null;Arrays.fill(kek,(byte)0);}
        }
    }

    interface NativeReplySession extends AutoCloseable {
        Object backup(RotatedConversationSession.BackupRead exporter) throws Exception;
        Object backupPinned(String expectedHead, String expectedDb, RotatedConversationSession.BackupRead exporter) throws Exception;
        default KanataP7NativePrivateReply.Plan preparePrivateReply(String world,String conversation,String source)throws Exception{
            return preparePrivateReply(world,conversation,source,null);
        }
        KanataP7NativePrivateReply.Plan preparePrivateReply(String world,String conversation,String source,KanataP7NativeDeferredReply.Claim deferredClaim)throws Exception;
        KanataP7NativePrivateReply.Receipt commitPrivateReply(KanataP7NativePrivateReply.Plan plan) throws Exception;
        Object commitFullReplyRehearsal(KanataP7NativePrivateReply.Plan plan, RotatedConversationSession.FullReplyWrite writer) throws Exception;
        Object writeFullReplyUsageRehearsal(KanataP7NativePrivateReply.Plan plan, RotatedConversationSession.FullReplyWrite writer) throws Exception;
        Object executeGroupRoleRehearsal(Context assets, KanataP7NativeReplyContextRehearsal.GroupRoleWrite role) throws Exception;
        void executeScopedWriteRehearsal(Context assets, KanataP7NativeScopedWrite life) throws Exception;
    }

    // The system picker pauses the app and requires fresh Auth. A prior
    // read confirmation cannot authorize a later write if the DB changed.
    // Call only under the route's existing stable control lock, before open.
    private static void verifyScopedCardPin(KanataP7NativeScopedWrite write,String recordDigest,File file)throws Exception{
        if(write instanceof KanataP7NativeCardImportRehearsal.Write card
                &&(!card.expectedHead().equals(recordDigest)||!card.expectedDb().equals(sha256FileHex(file))))
            throw new IOException("P7_CARD_PICKED_STORE_CHANGED");
    }

    // Only exact terminal settlement for the currently pinned private plan
    // may run a scoped write while that plan is held. It may finalize only an
    // already persisted pending row; no message or context is thereby admitted.
    private static boolean scopedWriteAllowed(KanataP7NativeScopedWrite write,KanataP7NativePrivateReply.Plan current){
        if(write instanceof KanataP7NativeTerminalReplyUsage.Write terminal) return current!=null&&terminal.plan()==current;
        if(write instanceof KanataP7NativeDeferredReply.FailureWrite failure) return current!=null&&failure.plan()==current&&current.deferredClaim()!=null;
        return current==null;
    }

    private static Object recordScopedWritePinned(Context context,
            net.zetetic.database.sqlcipher.SQLiteDatabase db, JSONObject catalog, KanataP7NativeTurnWrite.Guard guard,
            KanataP7NativeScopedWrite write) throws Exception {
        if (!BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL || context == null
                || !"com.yubin.formyself".equals(context.getPackageName()) || write == null
                || db.isReadOnly() || !db.inTransaction()) throw new IOException("P7_SCOPED_WRITE_REFUSED");
        KanataP7NativeTurnWrite.Guard writeGuard = () -> {
            guard.check();
            if (!write.current().getAsBoolean()) throw new IOException("P7_SCOPED_WRITE_REVOKED");
        };
        writeGuard.check();
        write.record(context, db, catalog, writeGuard);
        writeGuard.check();
        return Boolean.TRUE;
    }

    private static RotatedConversationSession.BackupRead pinBackup(String actualHead, File file,
            String expectedHead, String expectedDb, RotatedConversationSession.BackupRead exporter) throws IOException {
        if (exporter == null || expectedHead == null || expectedDb == null
                || !expectedHead.matches("[0-9a-f]{64}") || !expectedDb.matches("[0-9a-f]{64}"))
            throw new IOException("P7_BACKUP_SOURCE_PIN_REQUIRED");
        return (db, guard) -> {
            guard.check();
            if (!db.isReadOnly() || !actualHead.equals(expectedHead) || !expectedDb.equals(sha256FileHex(file)))
                throw new IOException("P7_BACKUP_SOURCE_PIN_CHANGED");
            var result = exporter.export(db, guard);
            guard.check();
            if (!expectedDb.equals(sha256FileHex(file))) throw new IOException("P7_BACKUP_SOURCE_PIN_CHANGED");
            return result;
        };
    }

    static final class MigratedConversationSession implements NativeReplySession {
        private final Context context;
        private final File root;
        private final long sqliteEpoch, writerEpoch, lockDev, lockIno;
        private final String verifier, installation, headDigest, activeDigest;
        private final KanataP7LegacyMigrationCandidate.Claim candidate;
        private final byte[] kek;
        private final Runnable current;
        private final java.util.concurrent.atomic.AtomicReference<StableControlLock> activeLock;
        private final Thread worker = Thread.currentThread();
        private boolean closed;
        private KanataP7NativePrivateReply.Plan privateReplyPlan;

        private MigratedConversationSession(Context context, File root, long sqliteEpoch, long writerEpoch,
                StableControlLock lock, String verifier, AuthoritativeState state, String activeDigest,
                KanataP7LegacyMigrationCandidate.Claim candidate, byte[] kek, Runnable current,
                java.util.concurrent.atomic.AtomicReference<StableControlLock> activeLock) {
            this.context = context; this.root = root; this.sqliteEpoch = sqliteEpoch; this.writerEpoch = writerEpoch;
            lockDev = lock.dev; lockIno = lock.ino; this.verifier = verifier;
            installation = state.installation.installationId; headDigest = state.headRecord.recordDigest;
            this.activeDigest = activeDigest; this.candidate = candidate; this.kek = kek;
            this.current = current; this.activeLock = activeLock;
        }

        Object execute(KanataP7NativeChatCommand.Request read, KanataP7NativeTurnWrite.Turn turn) throws Exception {
            return executePinned(read, turn, null, null, null);
        }

        @Override public Object backup(RotatedConversationSession.BackupRead exporter) throws Exception {
            if (exporter == null) throw new IOException("P7_MIGRATED_READ_REQUIRED");
            return executePinned(null, null, exporter, null, null);
        }

        @Override public Object backupPinned(String expectedHead, String expectedDb, RotatedConversationSession.BackupRead exporter) throws Exception {
            return backup(pinBackup(headDigest, generationDbFile(root, candidate.registration.generationId),
                    expectedHead, expectedDb, exporter));
        }

        @Override public KanataP7NativePrivateReply.Plan preparePrivateReply(String world, String conversation, String source,KanataP7NativeDeferredReply.Claim deferredClaim)throws Exception{
            if (closed || Thread.currentThread() != worker || privateReplyPlan != null)
                throw new IOException("P7_PRIVATE_REPLY_SESSION_REFUSED");
            privateReplyPlan = (KanataP7NativePrivateReply.Plan) backup((db, guard) -> {
                JSONObject catalog;
                try (var in = context.getAssets().open("kanata-sqlite-catalog.json")) {
                    catalog = new JSONObject(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                }
                return KanataP7NativePrivateReply.prepare(KanataP7NativeTurnSqlTransaction.observe(db, catalog),
                        guard, world, conversation, source,deferredClaim);
            });
            return privateReplyPlan;
        }

        private void requirePlan(KanataP7NativePrivateReply.Plan plan) throws IOException {
            if (closed || Thread.currentThread() != worker || plan == null || privateReplyPlan != plan)
                throw new IOException("P7_PRIVATE_REPLY_SESSION_REFUSED");
        }

        @Override public KanataP7NativePrivateReply.Receipt commitPrivateReply(KanataP7NativePrivateReply.Plan plan) throws Exception {
            requirePlan(plan);
            privateReplyPlan = null;
            return (KanataP7NativePrivateReply.Receipt) executePinned(null, null, null, plan, null);
        }

        @Override public Object commitFullReplyRehearsal(KanataP7NativePrivateReply.Plan plan, RotatedConversationSession.FullReplyWrite writer) throws Exception {
            requirePlan(plan);
            if (writer == null) throw new IOException("P7_PRIVATE_REPLY_SESSION_REFUSED");
            privateReplyPlan = null;
            return executePinned(null, null, null, plan, writer);
        }

        @Override public Object writeFullReplyUsageRehearsal(KanataP7NativePrivateReply.Plan plan, RotatedConversationSession.FullReplyWrite writer) throws Exception {
            requirePlan(plan);
            if (writer == null) throw new IOException("P7_PRIVATE_REPLY_SESSION_REFUSED");
            return executePinned(null, null, null, plan, writer);
        }

        private Object executePinned(KanataP7NativeChatCommand.Request read, KanataP7NativeTurnWrite.Turn turn,
                                     RotatedConversationSession.BackupRead exporter, KanataP7NativePrivateReply.Plan replyPlan,
                                     RotatedConversationSession.FullReplyWrite fullWriter) throws Exception {
            return executePinned(read,turn,exporter,replyPlan,fullWriter,null,null);
        }

        @Override public Object executeGroupRoleRehearsal(Context assets,KanataP7NativeReplyContextRehearsal.GroupRoleWrite role)throws Exception{
            KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
            if(role==null||privateReplyPlan!=null)throw new IOException("P7_GROUP_ROLE_REFUSED");
            return executePinned(null,null,null,null,null,assets,role);
        }

        private Object executePinned(KanataP7NativeChatCommand.Request read, KanataP7NativeTurnWrite.Turn turn,
                                     RotatedConversationSession.BackupRead exporter, KanataP7NativePrivateReply.Plan replyPlan,
                                     RotatedConversationSession.FullReplyWrite fullWriter, Context assets,
                                     KanataP7NativeReplyContextRehearsal.GroupRoleWrite role) throws Exception {
            return executePinned(read,turn,exporter,replyPlan,fullWriter,assets,role,null);
        }

        @Override public void executeScopedWriteRehearsal(Context assets,KanataP7NativeScopedWrite life)throws Exception{
            KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
            if(life==null||!life.current().getAsBoolean()||!scopedWriteAllowed(life,privateReplyPlan))throw new IOException("P7_SCOPED_WRITE_REFUSED");
            if(!Boolean.TRUE.equals(executePinned(null,null,null,null,null,assets,null,life)))
                throw new IOException("P7_SCOPED_WRITE_REFUSED");
            if(life instanceof KanataP7NativeDeferredReply.FailureWrite)privateReplyPlan=null;
        }

        private Object executePinned(KanataP7NativeChatCommand.Request read, KanataP7NativeTurnWrite.Turn turn,
                                     RotatedConversationSession.BackupRead exporter, KanataP7NativePrivateReply.Plan replyPlan,
                                     RotatedConversationSession.FullReplyWrite fullWriter, Context assets,
                                     KanataP7NativeReplyContextRehearsal.GroupRoleWrite role, KanataP7NativeScopedWrite life) throws Exception {
            if (closed || Thread.currentThread() != worker) throw new IOException("P7_MIGRATED_SESSION_REVOKED");
            try (var lock = acquireExistingControlLock(root)) {
                if (!activeLock.compareAndSet(null, lock)) throw new IOException("P7_MIGRATED_SESSION_REENTRANT");
                try {
                    current.run();
                    var state = probeLocked(context, root, AndroidKeyStoreBackend.INSTANCE, FaultInjector.NONE);
                    if (lock.dev != lockDev || lock.ino != lockIno || !state.blocked
                            || !LEGACY_MIGRATION_REASON.equals(state.reasonCode) || state.headRecord == null
                            || state.installation == null || !installation.equals(state.installation.installationId)
                            || !headDigest.equals(state.headRecord.recordDigest)
                            || !activeDigest.equals(sha256Hex(readBoundedFile(new File(root, LEGACY_MIGRATION_ACTIVE), 4096))))
                        throw new IOException("P7_MIGRATED_SESSION_REVOKED");
                    return runMigratedConversationAuthorized(context, lock, sqliteEpoch, writerEpoch, candidate,
                            verifier, kek, current, false, read, turn, exporter, replyPlan, fullWriter, assets, role,life);
                } finally { activeLock.set(null); }
            } catch (Exception | LinkageError refused) {
                close(); throw refused;
            }
        }

        @Override public void close() {
            if (Thread.currentThread() != worker) throw new IllegalStateException("P7_MIGRATED_SESSION_WRONG_WORKER");
            if (closed) return;
            closed = true; privateReplyPlan = null;
            Arrays.fill(kek, (byte) 0);
        }
    }

    static MigratedConversationSession openMigratedConversationSession(Context context, Context testAssets,
            char[] password, long sqliteEpoch, long writerEpoch, java.util.function.BooleanSupplier foreground) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, testAssets);
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper() || foreground == null
                || !foreground.getAsBoolean() || password == null || password.length < 4 || password.length > 1024) return null;
        File root = defaultControlRoot(context).getCanonicalFile();
        var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
        String verifier = KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll());
        if (verifier == null || !KanataP7PersistedAuthProbe.verifyValue(verifier, password)) return null;
        String salt = KanataP7LegacyMigrationCandidate.readSaltForKdf(context, testAssets);
        byte[] kek = KanataP7NativeCredentialKdf.derive(password, salt);
        boolean transferred = false;
        var activeLock = new java.util.concurrent.atomic.AtomicReference<StableControlLock>();
        final Thread worker = Thread.currentThread();
        Runnable current = () -> {
            var lock = activeLock.get();
            try {
                if (Thread.currentThread() != worker || lock == null || !foreground.getAsBoolean()
                        || !isP7CredentialControlLockCurrent(root, lock)
                        || !KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(sqliteEpoch)
                        || !KanataDurableWriterCoordinator.isClosedAndDrainedAt(writerEpoch)
                        || !verifier.equals(KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll())))
                    throw new IllegalStateException("P7_MIGRATED_SESSION_REVOKED");
            } catch (Exception refused) { throw new IllegalStateException("P7_MIGRATED_SESSION_REVOKED", refused); }
        };
        try (var lock = acquireExistingControlLock(root)) {
            activeLock.set(lock);
            requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, current);
            var keys = AndroidKeyStoreBackend.INSTANCE;
            var state = probeLocked(context, root, keys, FaultInjector.NONE);
            if (!state.blocked || !LEGACY_MIGRATION_REASON.equals(state.reasonCode) || state.headRecord == null
                    || state.installation == null || lstatMode(new File(root, LEGACY_MIGRATION_ACTIVE)) == 0
                    || lstatMode(new File(root, MIGRATED_ROTATION_INTENT)) != 0) return null;
            var head = state.headRecord;
            var install = state.installation;
            var reg = head.previousGeneration;
            var proof = verifyLegacyMigrationProofLocked(context, root, install, head, keys);
            // Authenticate the retained original and sealed candidate once under
            // the native password; only the encrypted key and pinned claim survive.
            var source = new KanataP7LegacyMigrationSource(context,current,KanataP7LegacyMigrationSnapshot.SIGNED_MAX_ENCRYPTED_BYTES);
            var snapshot = KanataP7LegacyMigrationSnapshot.open(source,password,KanataP7LegacyMigrationSnapshot.SIGNED_MAX_ARCHIVES,KanataP7LegacyMigrationSnapshot.SIGNED_MAX_MESSAGES);
            var candidate = KanataP7LegacyMigrationCandidate.reopenAfterPublication(context, testAssets, lock,
                    snapshot, KanataP7LegacyMigrationCandidate.authDigest(verifier), salt, kek, current);
            if (!candidate.registration.toJson().toString().equals(reg.toJson().toString())
                    || !candidate.authDigest.equals(proof.getString("authDigest"))
                    || !candidate.receiptDigest.equals(proof.getString("receiptDigest"))
                    || !candidate.primaryFingerprint.equals(proof.getString("primaryFingerprint"))
                    || !candidate.migrationFingerprint.equals(proof.getString("migrationFingerprint"))
                    || verifyLegacyMigrationActiveLocked(context, root, install, head, keys) != candidate.sourceVersion())
                return null;
            var scope = KanataP7EnrollmentAuthRecord.Scope.genesis(context.getPackageName(), install.installationId,
                    reg.generationId, reg.datasetIdentity, reg.envelopeSha256Hex);
            byte[] auth = readQaFreshVerifier(new File(generationDir(root, reg.generationId), LEGACY_MIGRATION_AUTH),
                    install.aeadKeyAlias, legacyMigrationAad(install.installationId, reg.generationId), keys, scope);
            try {
                if (!verifier.equals(new String(auth, StandardCharsets.US_ASCII))) return null;
            } finally { Arrays.fill(auth, (byte) 0); }
            byte[] dek = null, raw = null;
            try {
                dek = KanataKeyEnvelope.unwrap(kek, KanataKeyEnvelope.readHeader(new android.util.AtomicFile(
                        generationEnvelopeFile(root, reg.generationId))));
                raw = KanataKeyEnvelope.rawSqlCipherKey(dek);
                try (var db = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(
                        generationDbFile(root, reg.generationId).getPath(), raw, null,
                        net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY
                        | net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                        (unused, error) -> {}, null)) {
                    if (!db.isReadOnly()) return null;
                    verifyMigratedLiveDataset(db, reg.datasetIdentity, candidate.sourceVersion());
                }
            } finally {
                if (dek != null) Arrays.fill(dek, (byte) 0);
                if (raw != null) Arrays.fill(raw, (byte) 0);
            }
            current.run();
            var digest = sha256Hex(readBoundedFile(new File(root, LEGACY_MIGRATION_ACTIVE), 4096));
            var session = new MigratedConversationSession(context, root, sqliteEpoch, writerEpoch, lock, verifier,
                    state, digest, candidate, kek, current, activeLock);
            transferred = true;
            return session;
        } finally {
            activeLock.set(null);
            if (!transferred) Arrays.fill(kek, (byte) 0);
        }
    }

    // Active migration rotation checkpoint: same ordinary root, same authenticated
    // installation, actual current business data, detached replacement credentials.
    // A durable pending intent vetoes even the rehearsal writer; no credential or
    // HEAD switch is made by preparation.
    private static final String MIGRATED_ROTATION_INTENT = "ordinary-migrated-rotation.pending";
    private static final String MIGRATED_ROTATION_PREPARED = "ordinary-migrated-rotation-prepared.v1";
    private static final String MIGRATED_ROTATION_FRAME = "ordinary-migrated-rotation-credentials.v1";
    private static final String MIGRATED_ROTATION_PURPOSE = "ordinary-migrated-rotation-prepared";

    private static String migratedVaultDigest(java.util.Map<String, ?> slots) throws Exception {
        var canonical = new JSONObject();
        for (String key : new String[]{"my_password_vault_encrypted", "my_password_vault_categories_encrypted"}) {
            Object value = slots.get(key);
            if (slots.containsKey(key) && !(value instanceof String)) throw new IOException("P7_MIGRATED_ROTATION_VAULT");
            canonical.put(key, value == null ? JSONObject.NULL : value);
        }
        return sha256Hex(canonical.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] migratedRotationAad(String install, String head, String target) {
        return ("ForMyself/P7/OrdinaryMigratedRotation/v1\0" + install + "\0" + head + "\0" + target)
                .getBytes(StandardCharsets.US_ASCII);
    }

    private static void verifyMigratedRotationDb(File root, GenerationRegistration registration, char[] password,
            long version) throws Exception {
        KanataP7FirstGenerationStage.verifySealedMaterial(root, registration);
        var header = KanataKeyEnvelope.readHeader(new android.util.AtomicFile(generationEnvelopeFile(root, registration.generationId)));
        byte[] kek = null, dek = null, raw = null;
        try {
            kek = KanataP7NativeCredentialKdf.derive(password, header.getString("salt"));
            dek = KanataKeyEnvelope.unwrap(kek, header);
            raw = KanataKeyEnvelope.rawSqlCipherKey(dek);
            try (var db = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(
                    generationDbFile(root, registration.generationId).getPath(), raw, null,
                    net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY
                            | net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS, (unused, error) -> {}, null)) {
                if (!db.isReadOnly()) throw new IOException("P7_MIGRATED_ROTATION_DB");
                verifyMigratedLiveDataset(db, registration.datasetIdentity, version);
            }
        } finally {
            for (byte[] secret : new byte[][]{kek, dek, raw}) if (secret != null) Arrays.fill(secret, (byte) 0);
        }
    }

    static void prepareMigratedRotationRehearsal(Context context, Context testAssets,
            char[] oldPassword, char[] newPassword, long sqliteEpoch, long writerEpoch) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, testAssets);
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
                || oldPassword == null || newPassword == null || Arrays.equals(oldPassword, newPassword)
                || newPassword.length < 4 || newPassword.length > 1024) throw new IOException("P7_MIGRATED_ROTATION_AUTH");
        JSONObject tables=KanataP7LegacyMigrationCatalogAsset.ordinary(context,testAssets).getJSONObject("expectedCounts");
        File root = defaultControlRoot(context).getCanonicalFile();
        var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
        String verifier = KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll());
        var oldAuth = KanataP7PersistedAuthProbe.observeOrdinaryRehearsal(context, testAssets, oldPassword);
        if (oldAuth == null) throw new IOException("P7_MIGRATED_ROTATION_AUTH");
        var vaultDigest = migratedVaultDigest(prefs.getAll());
        var keys = AndroidKeyStoreBackend.INSTANCE;
        try (var lock = acquireExistingControlLock(root)) {
            var state = probeLocked(context, root, keys, FaultInjector.NONE);
            if (!state.blocked || !LEGACY_MIGRATION_REASON.equals(state.reasonCode)
                    || state.installation == null || state.headRecord == null
                    || lstatMode(new File(root, MIGRATED_ROTATION_INTENT)) != 0
                    || lstatMode(new File(root, MIGRATED_ROTATION_PREPARED)) != 0
                    || lstatMode(new File(root, MIGRATED_ROTATION_FRAME)) != 0)
                throw new IOException("P7_MIGRATED_ROTATION_STATE");
            var head = state.headRecord;
            var install = state.installation;
            var reg = head.previousGeneration;
            long version = verifyLegacyMigrationActiveLocked(context, root, install, head, keys);
            var activeHash = sha256Hex(readBoundedFile(new File(root, LEGACY_MIGRATION_ACTIVE), 4096));
            var sourceDb = generationDbFile(root, reg.generationId);
            var sourceEnvelope = generationEnvelopeFile(root, reg.generationId);
            var sourceHash = sha256FileHex(sourceDb);
            Runnable current = () -> {
                if (!oldAuth.stillCurrentFor(context)) throw new IllegalStateException("P7_MIGRATED_ROTATION_AUTH_CHANGED");
            };
            LockedWork<Void> fenceCheck = () -> {
                requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, current);
                if (!vaultDigest.equals(migratedVaultDigest(prefs.getAll()))
                        || !activeHash.equals(sha256Hex(readBoundedFile(new File(root, LEGACY_MIGRATION_ACTIVE), 4096)))
                        || !sourceHash.equals(sha256FileHex(sourceDb)))
                    throw new IOException("P7_MIGRATED_ROTATION_SOURCE_CHANGED");
                var check = probeLocked(context, root, keys, FaultInjector.NONE);
                if (check.headRecord == null || !head.recordDigest.equals(check.headRecord.recordDigest)
                        || !LEGACY_MIGRATION_REASON.equals(check.reasonCode))
                    throw new IOException("P7_MIGRATED_ROTATION_HEAD_CHANGED");
                return null;
            };
            fenceCheck.run();
            // Authenticate against the *actual active* generation, not a legacy
            // password alone, and require exact native Auth frame agreement.
            var scope = KanataP7EnrollmentAuthRecord.Scope.genesis(context.getPackageName(), install.installationId,
                    reg.generationId, reg.datasetIdentity, reg.envelopeSha256Hex);
            byte[] stored = readQaFreshVerifier(new File(generationDir(root, reg.generationId), LEGACY_MIGRATION_AUTH),
                    install.aeadKeyAlias, legacyMigrationAad(install.installationId, reg.generationId), keys, scope);
            try {
                if (!verifier.equals(new String(stored, StandardCharsets.US_ASCII))) throw new IOException("P7_MIGRATED_ROTATION_AUTH");
            } finally { Arrays.fill(stored, (byte) 0); }
            var previousId = "gen-" + java.util.UUID.randomUUID();
            var targetId = "gen-" + java.util.UUID.randomUUID();
            var intent = new JSONObject().put("format", 1).put("installation", install.installationId)
                    .put("head", head.recordDigest).put("activeDigest", activeHash).put("sourceHash", sourceHash)
                    .put("previous", previousId).put("target", targetId)
                    .put("authDigest", KanataP7LegacyMigrationCandidate.authDigest(verifier)).put("vaultDigest", vaultDigest)
                    .put("version", version);
            File intentFile = new File(root, MIGRATED_ROTATION_INTENT);
            FaultInjector fence = new FaultInjector() {
                @Override public void beforeRename(String label) throws IOException {
                    try { fenceCheck.run(); }
                    catch (Exception refused) { throw new IOException("P7_MIGRATED_ROTATION_FENCE", refused); }
                }
            };
            writeAtomicDurableVerified(intentFile, buildAuthenticatedEnvelope(keys, fence, install.hmacKeyAlias,
                    install.installationId, MIGRATED_ROTATION_PURPOSE + "-intent", intent), "p7-migrated-rotation-intent", fence);
            // Recompute actual business row totals from the application-owned matched fixed catalog
            // and the live encrypted database; the historical migration count is stale.
            var oldHeader = KanataKeyEnvelope.readHeader(new android.util.AtomicFile(sourceEnvelope));
            byte[] oldKek = null, dek = null, raw = null;
            long total = 0;
            try {
                oldKek = KanataP7NativeCredentialKdf.derive(oldPassword, oldHeader.getString("salt"));
                dek = KanataKeyEnvelope.unwrap(oldKek, oldHeader);
                raw = KanataKeyEnvelope.rawSqlCipherKey(dek);
                System.loadLibrary("sqlcipher");
                try (var db = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(sourceDb.getPath(), raw, null,
                        net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY
                                | net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS, (unused, error) -> {}, null)) {
                    if (!db.isReadOnly()) throw new IOException("P7_MIGRATED_ROTATION_DB");
                    verifyMigratedLiveDataset(db, reg.datasetIdentity, version);
                    for (var names = tables.keys(); names.hasNext();) {
                        String table = names.next();
                        if (!table.matches("[a-z_]+")) throw new IOException("P7_MIGRATED_ROTATION_TABLE");
                        try (var row = db.rawQuery("SELECT count(*) FROM " + table, new Object[0])) {
                            if (!row.moveToFirst() || row.getLong(0) < 0) throw new IOException("P7_MIGRATED_ROTATION_TABLE");
                            total = Math.addExact(total, row.getLong(0));
                            if (row.moveToNext()) throw new IOException("P7_MIGRATED_ROTATION_TABLE");
                        }
                    }
                }
            } finally {
                for (byte[] secret : new byte[][]{oldKek, dek, raw}) if (secret != null) Arrays.fill(secret, (byte) 0);
            }
            fenceCheck.run();
            File previousDir = generationDir(root, previousId), targetDir = generationDir(root, targetId);
            java.nio.file.Files.createDirectory(previousDir.toPath());
            java.nio.file.Files.copy(sourceDb.toPath(), generationDbFile(root, previousId).toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS);
            java.nio.file.Files.copy(sourceEnvelope.toPath(), generationEnvelopeFile(root, previousId).toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS);
            var previous = new GenerationRegistration(previousId, false, "generations/" + previousId, sourceHash,
                    reg.envelopeSha256Hex, reg.schemaFingerprint, reg.cipherProfile, reg.kekBindingDomain,
                    reg.datasetIdentity, total, reg.tableCount);
            sealGenerationDirectory(root, previous, fence);
            verifyMigratedRotationDb(root, previous, oldPassword, version);
            java.nio.file.Files.createDirectory(targetDir.toPath());
            var target = KanataP7SettingsRotationPrepare.rewrapPrivateGeneration(root, previous, targetId, oldPassword, newPassword);
            sealGenerationDirectory(root, target, fence);
            verifyMigratedRotationDb(root, target, newPassword, version);
            var vault = KanataP7PreviousVaultReplayProbe.rewrapOrdinaryRehearsalSlots(context, testAssets,
                    oldPassword, newPassword, oldAuth);
            if (!KanataP7PreviousVaultReplayProbe.sameOrdinaryRehearsalContents(context, testAssets,
                    oldPassword, newPassword, vault.records(), vault.categories()))
                throw new IOException("P7_MIGRATED_ROTATION_VAULT");
            String nextVerifier = KanataP7PersistedAuthProbe.buildNativeCandidateVerifier(newPassword);
            byte[] plaintext = new JSONObject().put("verifier", nextVerifier)
                    .put("records", vault.records() == null ? JSONObject.NULL : vault.records())
                    .put("categories", vault.categories() == null ? JSONObject.NULL : vault.categories())
                    .toString().getBytes(StandardCharsets.UTF_8);
            EncryptedPayload encrypted;
            try { encrypted = keys.aeadEncrypt(install.aeadKeyAlias, plaintext,
                    migratedRotationAad(install.installationId, head.recordDigest, targetId)); }
            finally { Arrays.fill(plaintext, (byte) 0); }
            File frameFile = new File(root, MIGRATED_ROTATION_FRAME);
            var frame = new JSONObject().put("iv", Base64.encodeToString(encrypted.iv, Base64.NO_WRAP))
                    .put("ciphertext", Base64.encodeToString(encrypted.ciphertext, Base64.NO_WRAP));
            writeAtomicDurableVerified(frameFile, frame.toString().getBytes(StandardCharsets.US_ASCII), "p7-migrated-rotation-frame", fence);
            var prepared = new JSONObject().put("format", 1).put("intentDigest", sha256Hex(readBoundedFile(intentFile, 4096)))
                    .put("previous", previous.toJson()).put("target", target.toJson())
                    .put("frameDigest", sha256Hex(readBoundedFile(frameFile, MAX_CONTROL_FILE_BYTES)));
            writeAtomicDurableVerified(new File(root, MIGRATED_ROTATION_PREPARED), buildAuthenticatedEnvelope(keys, fence,
                    install.hmacKeyAlias, install.installationId, MIGRATED_ROTATION_PURPOSE, prepared), "p7-migrated-rotation-prepared", fence);
            fenceCheck.run();
        }
    }

    // Reopens the exact signed staged pair after process death, verifies native
    // old/new credentials and live vault unchanged. No replay or commit here.
    static GenerationRegistration verifyPreparedMigratedRotationRehearsal(Context context, Context testAssets,
            char[] oldPassword, char[] newPassword, long sqliteEpoch, long writerEpoch) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, testAssets);
        var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
        String verifier = KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll());
        var oldAuth = KanataP7PersistedAuthProbe.observeOrdinaryRehearsal(context, testAssets, oldPassword);
        if (oldAuth == null) throw new IOException("P7_MIGRATED_ROTATION_AUTH");
        File root = defaultControlRoot(context).getCanonicalFile();
        var keys = AndroidKeyStoreBackend.INSTANCE;
        try (var lock = acquireExistingControlLock(root)) {
            Runnable current = () -> { if (!oldAuth.stillCurrentFor(context)) throw new IllegalStateException(); };
            requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, current);
            var state = probeLocked(context, root, keys, FaultInjector.NONE);
            if (!state.blocked || !LEGACY_MIGRATION_REASON.equals(state.reasonCode) || state.installation == null
                    || state.headRecord == null) throw new IOException("P7_MIGRATED_ROTATION_STATE");
            var head = state.headRecord;
            var install = state.installation;
            File intentFile = new File(root, MIGRATED_ROTATION_INTENT);
            File preparedFile = new File(root, MIGRATED_ROTATION_PREPARED);
            File frameFile = new File(root, MIGRATED_ROTATION_FRAME);
            P7CredentialFilePin.capture(intentFile); P7CredentialFilePin.capture(preparedFile); P7CredentialFilePin.capture(frameFile);
            byte[] intentBytes = readBoundedFile(intentFile, 4096);
            var intent = verifyAuthenticatedEnvelopeBytes(intentBytes, keys, FaultInjector.NONE,
                    install.hmacKeyAlias, install.installationId, MIGRATED_ROTATION_PURPOSE + "-intent");
            var prepared = verifyAuthenticatedEnvelopeBytes(readBoundedFile(preparedFile, MAX_CONTROL_FILE_BYTES), keys, FaultInjector.NONE,
                    install.hmacKeyAlias, install.installationId, MIGRATED_ROTATION_PURPOSE);
            byte[] frameBytes = readBoundedFile(frameFile, MAX_CONTROL_FILE_BYTES);
            long version = verifyLegacyMigrationActiveLocked(context, root, install, head, keys);
            if (intent.length() != 10 || prepared.length() != 5 || intent.getInt("format") != 1 || prepared.getInt("format") != 1
                    || !install.installationId.equals(intent.getString("installation")) || !head.recordDigest.equals(intent.getString("head"))
                    || intent.getLong("version") != version
                    || !intent.getString("activeDigest").equals(sha256Hex(readBoundedFile(new File(root, LEGACY_MIGRATION_ACTIVE), 4096)))
                    || !intent.getString("sourceHash").equals(sha256FileHex(generationDbFile(root, head.activeGenerationId)))
                    || !intent.getString("authDigest").equals(KanataP7LegacyMigrationCandidate.authDigest(verifier))
                    || !intent.getString("vaultDigest").equals(migratedVaultDigest(prefs.getAll()))
                    || !prepared.getString("intentDigest").equals(sha256Hex(intentBytes))
                    || !prepared.getString("frameDigest").equals(sha256Hex(frameBytes))) throw new IOException("P7_MIGRATED_ROTATION_BINDING");
            var previous = GenerationRegistration.fromJson(prepared.getJSONObject("previous"));
            var target = GenerationRegistration.fromJson(prepared.getJSONObject("target"));
            if (previous.absent || target.absent || !previous.generationId.equals(intent.getString("previous"))
                    || !target.generationId.equals(intent.getString("target"))
                    || !previous.dbSha256Hex.equals(intent.getString("sourceHash"))
                    || !target.dbSha256Hex.equals(previous.dbSha256Hex)
                    || !head.previousGeneration.datasetIdentity.equals(previous.datasetIdentity)
                    || !previous.datasetIdentity.equals(target.datasetIdentity) || previous.totalBusinessRows != target.totalBusinessRows
                    || previous.envelopeSha256Hex.equals(target.envelopeSha256Hex)) throw new IOException("P7_MIGRATED_ROTATION_REGISTRATION");
            var frame = new JSONObject(new String(frameBytes, StandardCharsets.US_ASCII));
            byte[] plaintext = keys.aeadDecrypt(install.aeadKeyAlias, Base64.decode(frame.getString("iv"), Base64.NO_WRAP),
                    Base64.decode(frame.getString("ciphertext"), Base64.NO_WRAP),
                    migratedRotationAad(install.installationId, head.recordDigest, target.generationId));
            try {
                var candidate = new JSONObject(new String(plaintext, StandardCharsets.UTF_8));
                if (candidate.length() != 3 || !KanataP7PersistedAuthProbe.verifyValue(candidate.getString("verifier"), newPassword)
                        || KanataP7PersistedAuthProbe.verifyValue(candidate.getString("verifier"), oldPassword)
                        || !KanataP7PreviousVaultReplayProbe.sameOrdinaryRehearsalContents(context, testAssets,
                                oldPassword, newPassword, candidate.isNull("records") ? null : candidate.getString("records"),
                                candidate.isNull("categories") ? null : candidate.getString("categories")))
                    throw new IOException("P7_MIGRATED_ROTATION_CREDENTIALS");
            } finally { Arrays.fill(plaintext, (byte) 0); }
            System.loadLibrary("sqlcipher");
            verifyMigratedRotationDb(root, previous, oldPassword, version);
            verifyMigratedRotationDb(root, target, newPassword, version);
            try {
                verifyMigratedRotationDb(root, target, oldPassword, version);
                throw new IOException("P7_MIGRATED_ROTATION_OLD_PASSWORD_ACCEPTED");
            } catch (javax.crypto.AEADBadTagException expected) { /* old credential must not unwrap */ }
            requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, current);
            if (!intent.getString("vaultDigest").equals(migratedVaultDigest(prefs.getAll()))
                    || !intent.getString("sourceHash").equals(sha256FileHex(generationDbFile(root, head.activeGenerationId))))
                throw new IOException("P7_MIGRATED_ROTATION_SOURCE_CHANGED");
            return target;
        }
    }

    private static final String MIGRATED_ROTATION_KIND = "ordinary-migrated-rotation-rehearsal";
    private static final String MIGRATED_ROTATION_OWNER = "native-ordinary-migrated-rotation";
    private static final String MIGRATED_ROTATION_DECISION_REASON = "P7_MIGRATED_ROTATION_DECIDED_VETO";
    private static final String MIGRATED_ROTATION_PREPARED_REASON = "P7_MIGRATED_ROTATION_PREPARED_VETO";
    private static final String MIGRATED_ROTATION_FINALIZED_REASON = "P7_MIGRATED_ROTATION_FINALIZED_VETO";
    private static final List<String> MIGRATED_ROTATION_PARTICIPANTS = List.of("auth", "passwords", "kanata-sqlite");

    private record MigratedRotationStage(ControlRecord genesis, GenerationRegistration previous,
            GenerationRegistration target, JSONObject intent, String preparedDigest, String frameDigest,
            String txn, long version) {}

    // Re-read the original authenticated migration genesis by its signed digest,
    // never by scanning records or trusting the mutable current HEAD.
    private static MigratedRotationStage readMigratedRotationStageLocked(Context context, File root,
            InstallationRegistry install, KeyBackend keys) throws Exception {
        return readMigratedRotationStageLocked(context, root, install, keys, null);
    }

    private static MigratedRotationStage readMigratedRotationStageLocked(Context context, File root,
            InstallationRegistry install, KeyBackend keys, ControlRecord observed) throws Exception {
        if (install == null || !(defaultHmacAlias(context) + LEGACY_MIGRATION_SUFFIX).equals(install.hmacKeyAlias)
                || !(defaultAeadAlias(context) + LEGACY_MIGRATION_SUFFIX).equals(install.aeadKeyAlias))
            throw new IOException("P7_MIGRATED_ROTATION_IDENTITY");
        File intentFile = new File(root, MIGRATED_ROTATION_INTENT), preparedFile = new File(root, MIGRATED_ROTATION_PREPARED);
        File frameFile = new File(root, MIGRATED_ROTATION_FRAME);
        P7CredentialFilePin.capture(intentFile); P7CredentialFilePin.capture(preparedFile); P7CredentialFilePin.capture(frameFile);
        byte[] intentBytes = readBoundedFile(intentFile, 4096), preparedBytes = readBoundedFile(preparedFile, MAX_CONTROL_FILE_BYTES);
        var intent = verifyAuthenticatedEnvelopeBytes(intentBytes, keys, FaultInjector.NONE,
                install.hmacKeyAlias, install.installationId, MIGRATED_ROTATION_PURPOSE + "-intent");
        var prepared = verifyAuthenticatedEnvelopeBytes(preparedBytes, keys, FaultInjector.NONE,
                install.hmacKeyAlias, install.installationId, MIGRATED_ROTATION_PURPOSE);
        String genesisDigest = intent.getString("head");
        if (!genesisDigest.matches("[a-f0-9]{64}")) throw new IOException("P7_MIGRATED_ROTATION_GENESIS");
        File genesisFile = new File(new File(root, RECORDS_DIR_NAME), genesisDigest + ".json");
        P7CredentialFilePin.capture(genesisFile);
        byte[] original = readBoundedFile(genesisFile, MAX_CONTROL_FILE_BYTES);
        if (!genesisDigest.equals(sha256Hex(original))) throw new IOException("P7_MIGRATED_ROTATION_GENESIS");
        var genesis = ControlRecord.fromCanonicalJson(verifyAuthenticatedEnvelopeBytes(original, keys, FaultInjector.NONE,
                install.hmacKeyAlias, install.installationId, "record"), genesisDigest);
        verifyLegacyMigrationProofLocked(context, root, install, genesis, keys);
        long version = verifyLegacyMigrationActiveLocked(context, root, install, genesis, keys);
        String frameDigest = sha256Hex(readBoundedFile(frameFile, MAX_CONTROL_FILE_BYTES));
        if (intent.length() != 10 || prepared.length() != 5 || intent.getInt("format") != 1 || prepared.getInt("format") != 1
                || !install.installationId.equals(intent.getString("installation")) || intent.getLong("version") != version
                || !intent.getString("activeDigest").equals(sha256Hex(readBoundedFile(new File(root, LEGACY_MIGRATION_ACTIVE), 4096)))
                || !intent.getString("sourceHash").equals(sha256FileHex(generationDbFile(root, genesis.activeGenerationId)))
                || !prepared.getString("intentDigest").equals(sha256Hex(intentBytes))
                || !prepared.getString("frameDigest").equals(frameDigest)) throw new IOException("P7_MIGRATED_ROTATION_STAGE_CHANGED");
        var previous = GenerationRegistration.fromJson(prepared.getJSONObject("previous"));
        var target = GenerationRegistration.fromJson(prepared.getJSONObject("target"));
        if (previous.absent || target.absent || !previous.generationId.equals(intent.getString("previous"))
                || !target.generationId.equals(intent.getString("target")) || previous.generationId.equals(target.generationId)
                || !previous.generationId.matches("gen-[0-9a-f-]{36}") || !target.generationId.matches("gen-[0-9a-f-]{36}")
                || !previous.relativeDir.equals("generations/" + previous.generationId)
                || !target.relativeDir.equals("generations/" + target.generationId)
                || !previous.dbSha256Hex.equals(intent.getString("sourceHash")) || !target.dbSha256Hex.equals(previous.dbSha256Hex)
                || !genesis.previousGeneration.datasetIdentity.equals(previous.datasetIdentity)
                || !previous.datasetIdentity.equals(target.datasetIdentity) || previous.totalBusinessRows != target.totalBusinessRows
                || previous.tableCount != target.tableCount || previous.envelopeSha256Hex.equals(target.envelopeSha256Hex)
                || !previous.schemaFingerprint.equals(target.schemaFingerprint) || !previous.cipherProfile.equals(target.cipherProfile)
                || !previous.kekBindingDomain.equals(target.kekBindingDomain))
            throw new IOException("P7_MIGRATED_ROTATION_STAGE_REGISTRATION");
        String digest = sha256Hex(preparedBytes);
        var stage = new MigratedRotationStage(genesis, previous, target, intent, digest, frameDigest,
                "txn-native-migrated-" + digest.substring(0, 32), version);
        if (lstatMode(new File(root, MIGRATED_ROTATION_RESUMED)) == 0) {
            KanataP7FirstGenerationStage.verifySealedMaterial(root, previous);
            KanataP7FirstGenerationStage.verifySealedMaterial(root, target);
        } else {
            if (observed == null || !MIGRATED_ROTATION_FINALIZED_REASON.equals(migratedRotationRecordReason(stage, observed, install)))
                throw new IOException("P7_MIGRATED_ROTATION_RESUME_STATE");
            verifyMigratedRotationResumedLocked(context, root, install, stage, observed, keys);
            KanataP7FirstGenerationStage.verifySealedMaterial(root,
                    DIR_TARGET.equals(observed.decisionDirection) ? previous : target);
        }
        return stage;
    }

    private static String migratedRotationRecordReason(MigratedRotationStage stage, ControlRecord head,
            InstallationRegistry install) throws Exception {
        if (!MIGRATED_ROTATION_KIND.equals(head.kind) || !ROTATION_TX_SCOPE.equals(head.scope)
                || !MIGRATED_ROTATION_OWNER.equals(head.ownerId) || !stage.txn.equals(head.txnId)
                || head.epoch != 1L || head.protocolVersion != PROTOCOL_VERSION
                || !install.installationId.equals(head.installationId) || head.abortOnly
                || !head.participants.equals(MIGRATED_ROTATION_PARTICIPANTS)
                || !head.inputDigest.equals(stage.preparedDigest) || !head.payloadId.isEmpty()
                || !sameGenerationRegistration(head.previousGeneration, stage.previous)
                || !head.cleanupPendingParticipants.isEmpty() || !head.cleanupCompletedParticipants.isEmpty())
            throw new IOException("P7_MIGRATED_ROTATION_HEAD_BINDING");
        if (head.sequence == 1 && STATE_GATE.equals(head.state) && DIR_NONE.equals(head.decisionDirection)
                && head.preparedDigest.isEmpty() && head.targetGeneration == null
                && stage.genesis.activeGenerationId.equals(head.activeGenerationId)) return MIGRATED_ROTATION_PREPARED_REASON;
        String digest = computePreparedDigest(install.installationId, stage.txn, false, stage.preparedDigest,
                ROTATION_TX_SCOPE, MIGRATED_ROTATION_PARTICIPANTS, stage.previous, stage.target);
        if (!digest.equals(head.preparedDigest) || !sameGenerationRegistration(head.targetGeneration, stage.target))
            throw new IOException("P7_MIGRATED_ROTATION_HEAD_BINDING");
        if (head.sequence == 2 && STATE_PREPARED.equals(head.state) && DIR_NONE.equals(head.decisionDirection)
                && stage.genesis.activeGenerationId.equals(head.activeGenerationId)) return MIGRATED_ROTATION_PREPARED_REASON;
        if ((DIR_TARGET.equals(head.decisionDirection) && stage.target.generationId.equals(head.activeGenerationId))
                || (DIR_PREVIOUS.equals(head.decisionDirection) && stage.previous.generationId.equals(head.activeGenerationId))) {
            if (head.sequence == 3 && STATE_DECISION.equals(head.state)) return MIGRATED_ROTATION_DECISION_REASON;
            if (head.sequence == 4 && STATE_FINALIZED.equals(head.state)) return MIGRATED_ROTATION_FINALIZED_REASON;
        }
        throw new IOException("P7_MIGRATED_ROTATION_HEAD_BINDING");
    }

    private static ControlRecord publishMigratedRotationStateLocked(Context context, File root, StableControlLock lock,
            MigratedRotationStage stage, InstallationRegistry install, ControlRecord before, String nextState,
            String direction, LockedWork<Void> credentialFence) throws Exception {
        var keys = AndroidKeyStoreBackend.INSTANCE;
        credentialFence.run();
        validateLegalEdge(before, nextState, direction, false, before.preparedDigest, stage.previous,
                STATE_GATE.equals(nextState) ? null : stage.target);
        var prepared = STATE_GATE.equals(nextState) ? "" : computePreparedDigest(install.installationId,
                stage.txn, false, stage.preparedDigest, ROTATION_TX_SCOPE, MIGRATED_ROTATION_PARTICIPANTS, stage.previous, stage.target);
        var next = new ControlRecord(PROTOCOL_VERSION, install.installationId, before.sequence + 1, stage.txn,
                MIGRATED_ROTATION_KIND, ROTATION_TX_SCOPE, MIGRATED_ROTATION_PARTICIPANTS, MIGRATED_ROTATION_OWNER,
                1, nextState, direction, false, prepared, stage.previous,
                STATE_GATE.equals(nextState) ? null : stage.target,
                DIR_TARGET.equals(direction) ? stage.target.generationId :
                        DIR_PREVIOUS.equals(direction) ? stage.previous.generationId : stage.genesis.activeGenerationId,
                stage.preparedDigest, "", "ordinary-rehearsal-rotation", System.currentTimeMillis(), "");
        migratedRotationRecordReason(stage, next, install);
        var fence = new FaultInjector() {
            @Override public void beforeRename(String label) throws IOException {
                if (!"record".equals(label) && !"head".equals(label)) return;
                try {
                    credentialFence.run();
                    var current = probeLocked(context, root, keys, FaultInjector.NONE);
                    var reread = readMigratedRotationStageLocked(context, root, install, keys);
                    if (!isP7CredentialControlLockCurrent(root, lock) || current.headRecord == null
                            || !before.recordDigest.equals(current.headRecord.recordDigest)
                            || !stage.preparedDigest.equals(reread.preparedDigest))
                        throw new IOException("P7_MIGRATED_ROTATION_CAS_CHANGED");
                } catch (Exception refused) { throw new IOException("P7_MIGRATED_ROTATION_CAS_CHANGED", refused); }
            }
        };
        String digest = persistImmutableRecordLocked(root, keys, fence, install.hmacKeyAlias, install.installationId, next);
        persistAuthoritativeHeadLocked(root, keys, fence, install.hmacKeyAlias, next, digest);
        var after = probeLocked(context, root, keys, FaultInjector.NONE);
        if (!after.blocked || after.headRecord == null || !digest.equals(after.headRecord.recordDigest)
                || !migratedRotationRecordReason(stage, after.headRecord, install).equals(after.reasonCode))
            throw new IOException("P7_MIGRATED_ROTATION_CAS_OUTCOME");
        return after.headRecord;
    }

    static ControlRecord decidePreparedMigratedRotationRehearsal(Context context, Context testAssets,
            char[] oldPassword, char[] newPassword, long sqliteEpoch, long writerEpoch, boolean stopBeforeDecision) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, testAssets);
        // Verify the actual sealed previous/new database, new Auth/Vault and exact old credentials.
        verifyPreparedMigratedRotationRehearsal(context, testAssets, oldPassword, newPassword, sqliteEpoch, writerEpoch);
        File root = defaultControlRoot(context).getCanonicalFile();
        var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
        String verifier = KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll());
        var oldAuth = KanataP7PersistedAuthProbe.observeOrdinaryRehearsal(context, testAssets, oldPassword);
        if (oldAuth == null) throw new IOException("P7_MIGRATED_ROTATION_AUTH");
        var keys = AndroidKeyStoreBackend.INSTANCE;
        try (var lock = acquireExistingControlLock(root)) {
            var current = probeLocked(context, root, keys, FaultInjector.NONE);
            if (!LEGACY_MIGRATION_REASON.equals(current.reasonCode) || current.headRecord == null || current.installation == null)
                throw new IOException("P7_MIGRATED_ROTATION_DECISION_STATE");
            var stage = readMigratedRotationStageLocked(context, root, current.installation, keys);
            LockedWork<Void> fence = () -> {
                requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier,
                        () -> { if (!oldAuth.stillCurrentFor(context)) throw new IllegalStateException(); });
                if (!stage.intent.getString("authDigest").equals(KanataP7LegacyMigrationCandidate.authDigest(verifier))
                        || !stage.intent.getString("vaultDigest").equals(migratedVaultDigest(prefs.getAll())))
                    throw new IOException("P7_MIGRATED_ROTATION_CREDENTIAL_CHANGED");
                return null;
            };
            var gate = publishMigratedRotationStateLocked(context, root, lock, stage, current.installation,
                    current.headRecord, STATE_GATE, DIR_NONE, fence);
            var prepared = publishMigratedRotationStateLocked(context, root, lock, stage, current.installation,
                    gate, STATE_PREPARED, DIR_NONE, fence);
            if (stopBeforeDecision) return prepared;
            return publishMigratedRotationStateLocked(context, root, lock, stage, current.installation,
                    prepared, STATE_DECISION, DIR_TARGET, fence);
        }
    }

    // Process death before a decision loses consent. Explicit recovery with
    // only the original password may select PREVIOUS, never TARGET.
    static ControlRecord recoverUndecidedMigratedRotationPrevious(Context context, Context testAssets,
            char[] oldPassword, long sqliteEpoch, long writerEpoch) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, testAssets);
        var oldAuth = KanataP7PersistedAuthProbe.observeOrdinaryRehearsal(context, testAssets, oldPassword);
        if (oldAuth == null) throw new IOException("P7_MIGRATED_ROTATION_AUTH");
        File root = defaultControlRoot(context).getCanonicalFile();
        var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
        String verifier = KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll());
        var keys = AndroidKeyStoreBackend.INSTANCE;
        try (var lock = acquireExistingControlLock(root)) {
            var state = probeLocked(context, root, keys, FaultInjector.NONE);
            boolean previousDecided = state.headRecord != null
                    && MIGRATED_ROTATION_DECISION_REASON.equals(state.reasonCode)
                    && DIR_PREVIOUS.equals(state.headRecord.decisionDirection);
            if (state.installation == null || state.headRecord == null
                    || (!MIGRATED_ROTATION_PREPARED_REASON.equals(state.reasonCode) && !previousDecided))
                throw new IOException("P7_MIGRATED_ROTATION_ROLLBACK_STATE");
            var stage = readMigratedRotationStageLocked(context, root, state.installation, keys);
            LockedWork<Void> fence = () -> {
                requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier,
                        () -> { if (!oldAuth.stillCurrentFor(context)) throw new IllegalStateException(); });
                var credentialSlots = prefs.getAll();
                if (!stage.intent.getString("authDigest").equals(KanataP7LegacyMigrationCandidate.authDigest(verifier))
                        || !verifier.equals(KanataP7PersistedAuthProbe.stableSlotFromSnapshot(credentialSlots))
                        || !stage.intent.getString("vaultDigest").equals(migratedVaultDigest(credentialSlots))
                        || !KanataP7PreviousVaultReplayProbe.verifiesOrdinaryCredentialSnapshot(context, testAssets, oldPassword, credentialSlots))
                    throw new IOException("P7_MIGRATED_ROTATION_ROLLBACK_CREDENTIAL_CHANGED");
                return null;
            };
            fence.run();
            System.loadLibrary("sqlcipher");
            verifyMigratedRotationDb(root, stage.previous, oldPassword, stage.version);
            var prepared = STATE_GATE.equals(state.headRecord.state) ?
                    publishMigratedRotationStateLocked(context, root, lock, stage, state.installation,
                            state.headRecord, STATE_PREPARED, DIR_NONE, fence) : state.headRecord;
            var decided = previousDecided ? state.headRecord : publishMigratedRotationStateLocked(context, root, lock,
                    stage, state.installation, prepared, STATE_DECISION, DIR_PREVIOUS, fence);
            verifyMigratedRotationDb(root, stage.previous, oldPassword, stage.version);
            return publishMigratedRotationStateLocked(context, root, lock, stage, state.installation,
                    decided, STATE_FINALIZED, DIR_PREVIOUS, fence);
        }
    }

    // No preference mutation before an authenticated TARGET decision. Replay is
    // idempotent; it refuses any state other than exactly previous or exactly target.
    // An independent authenticated verification is required before FINALIZED.
    static ControlRecord replayDecidedMigratedRotationRehearsal(Context context, Context testAssets,
            char[] newPassword, long sqliteEpoch, long writerEpoch, boolean finalize) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, testAssets);
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) throw new IOException("P7_MIGRATED_ROTATION_THREAD");
        File root = defaultControlRoot(context).getCanonicalFile();
        var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
        var keys = AndroidKeyStoreBackend.INSTANCE;
        try (var lock = acquireExistingControlLock(root)) {
            var state = probeLocked(context, root, keys, FaultInjector.NONE);
            if (!state.blocked || state.installation == null || state.headRecord == null
                    || !MIGRATED_ROTATION_DECISION_REASON.equals(state.reasonCode)
                    || !DIR_TARGET.equals(state.headRecord.decisionDirection))
                throw new IOException("P7_MIGRATED_ROTATION_REPLAY_STATE");
            var head = state.headRecord;
            var install = state.installation;
            var stage = readMigratedRotationStageLocked(context, root, install, keys);
            byte[] frameBytes = readBoundedFile(new File(root, MIGRATED_ROTATION_FRAME), MAX_CONTROL_FILE_BYTES);
            if (!stage.frameDigest.equals(sha256Hex(frameBytes))) throw new IOException("P7_MIGRATED_ROTATION_FRAME_CHANGED");
            var frame = new JSONObject(new String(frameBytes, StandardCharsets.US_ASCII));
            byte[] plaintext = keys.aeadDecrypt(install.aeadKeyAlias, Base64.decode(frame.getString("iv"), Base64.NO_WRAP),
                    Base64.decode(frame.getString("ciphertext"), Base64.NO_WRAP),
                    migratedRotationAad(install.installationId, stage.genesis.recordDigest, stage.target.generationId));
            try {
                var candidate = new JSONObject(new String(plaintext, StandardCharsets.UTF_8));
                String auth = candidate.getString("verifier");
                String records = candidate.isNull("records") ? null : candidate.getString("records");
                String categories = candidate.isNull("categories") ? null : candidate.getString("categories");
                if (candidate.length() != 3 || !KanataP7PersistedAuthProbe.verifyValue(auth, newPassword))
                    throw new IOException("P7_MIGRATED_ROTATION_AUTH");
                java.util.function.Predicate<java.util.Map<String, ?>> exactTarget = slots -> {
                    return auth.equals(KanataP7PersistedAuthProbe.stableSlotFromSnapshot(slots))
                            && (records == null ? !slots.containsKey("my_password_vault_encrypted") : records.equals(slots.get("my_password_vault_encrypted")))
                            && (categories == null ? !slots.containsKey("my_password_vault_categories_encrypted") : categories.equals(slots.get("my_password_vault_categories_encrypted")));
                };
                var slots = prefs.getAll();
                String verifier = KanataP7PersistedAuthProbe.stableSlotFromSnapshot(slots);
                if (verifier == null) throw new IOException("P7_MIGRATED_ROTATION_AUTH");
                boolean alreadyApplied = exactTarget.test(slots);
                if (!alreadyApplied && (!stage.intent.getString("authDigest").equals(KanataP7LegacyMigrationCandidate.authDigest(verifier))
                        || !stage.intent.getString("vaultDigest").equals(migratedVaultDigest(slots))))
                    throw new IOException("P7_MIGRATED_ROTATION_MIXED_CREDENTIALS");
                if (finalize && !alreadyApplied) throw new IOException("P7_MIGRATED_ROTATION_NOT_REPLAYED");
                var beforeDigest = migratedVaultDigest(slots);
                requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, () -> {});
                System.loadLibrary("sqlcipher");
                verifyMigratedRotationDb(root, stage.target, newPassword, stage.version);
                var reread = probeLocked(context, root, keys, FaultInjector.NONE);
                requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, () -> {});
                if (reread.headRecord == null || !head.recordDigest.equals(reread.headRecord.recordDigest)
                        || !beforeDigest.equals(migratedVaultDigest(prefs.getAll())))
                    throw new IOException("P7_MIGRATED_ROTATION_REPLAY_CHANGED");
                if (!alreadyApplied) {
                    // One preference file, one atomic edit; authenticated absent slots stay absent.
                    var editor = prefs.edit().putString("my_master_password_verifier_v1", auth);
                    if (records != null) editor.putString("my_password_vault_encrypted", records);
                    else if (prefs.contains("my_password_vault_encrypted")) throw new IOException("P7_MIGRATED_ROTATION_LAYOUT");
                    if (categories != null) editor.putString("my_password_vault_categories_encrypted", categories);
                    else if (prefs.contains("my_password_vault_categories_encrypted")) throw new IOException("P7_MIGRATED_ROTATION_LAYOUT");
                    if (!editor.commit()) throw new IOException("P7_MIGRATED_ROTATION_REPLAY_UNCONFIRMED");
                }
                LockedWork<Void> targetFence = () -> {
                    requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, auth, () -> {});
                    var credentialSlots = prefs.getAll();
                    if (!exactTarget.test(credentialSlots)
                            || !auth.equals(KanataP7PersistedAuthProbe.stableSlotFromSnapshot(credentialSlots))
                            || !KanataP7PreviousVaultReplayProbe.verifiesOrdinaryCredentialSnapshot(context, testAssets, newPassword, credentialSlots))
                        throw new IOException("P7_MIGRATED_ROTATION_REPLAY_UNCONFIRMED");
                    return null;
                };
                targetFence.run();
                if (finalize) return publishMigratedRotationStateLocked(context, root, lock, stage, install,
                        head, STATE_FINALIZED, DIR_TARGET, targetFence);
                return head;
            } finally { Arrays.fill(plaintext, (byte) 0); }
        }
    }

    private static final String MIGRATED_ROTATION_RESUMED = "ordinary-migrated-rotation-resumed.v1";
    private static final String MIGRATED_ROTATION_RESUME_PURPOSE = "ordinary-migrated-rotation-resumed";

    private static GenerationRegistration migratedRotationChosen(MigratedRotationStage stage, ControlRecord head) {
        return DIR_TARGET.equals(head.decisionDirection) ? stage.target : stage.previous;
    }

    private static JSONObject migratedRotationResumeBody(Context context, File root, MigratedRotationStage stage,
            ControlRecord head) throws Exception {
        var reg = migratedRotationChosen(stage, head);
        var db = P7CredentialFilePin.capture(generationDbFile(root, reg.generationId));
        var env = P7CredentialFilePin.capture(generationEnvelopeFile(root, reg.generationId));
        var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
        var slots = prefs.getAll();
        String auth = KanataP7PersistedAuthProbe.stableSlotFromSnapshot(slots);
        if (!KanataP7PersistedAuthProbe.isCanonicalNativeVerifier(auth)) throw new IOException("P7_ROTATED_SESSION_AUTH");
        return new JSONObject().put("format", 1).put("head", head.recordDigest).put("installation", head.installationId)
                .put("prepared", stage.preparedDigest).put("generation", reg.generationId).put("direction", head.decisionDirection)
                .put("version", stage.version).put("auth", KanataP7LegacyMigrationCandidate.authDigest(auth))
                .put("vault", migratedVaultDigest(slots)).put("dbDevice", db.device).put("dbInode", db.inode)
                .put("envDevice", env.device).put("envInode", env.inode);
    }

    private static void verifyMigratedRotationResumedLocked(Context context, File root, InstallationRegistry install,
            MigratedRotationStage stage, ControlRecord head, KeyBackend keys) throws Exception {
        if (!STATE_FINALIZED.equals(head.state)) throw new IOException("P7_ROTATED_SESSION_STATE");
        verifyOrdinaryActiveImmutableMaterial(root, migratedRotationChosen(stage, head));
        File file = new File(root, MIGRATED_ROTATION_RESUMED);
        P7CredentialFilePin.capture(file);
        var body = verifyAuthenticatedEnvelopeBytes(readBoundedFile(file, 4096), keys, FaultInjector.NONE,
                install.hmacKeyAlias, install.installationId, MIGRATED_ROTATION_RESUME_PURPOSE);
        if (!migratedRotationResumeBody(context, root, stage, head).toString().equals(body.toString()))
            throw new IOException("P7_ROTATED_SESSION_BINDING");
    }

    private static String requireChosenCredentials(Context context, Context testAssets, File root,
            MigratedRotationStage stage, ControlRecord head, InstallationRegistry install, KeyBackend keys,
            char[] password) throws Exception {
        var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
        var slots = prefs.getAll();
        String verifier = KanataP7PersistedAuthProbe.stableSlotFromSnapshot(slots);
        if (!KanataP7PreviousVaultReplayProbe.verifiesOrdinaryCredentialSnapshot(context, testAssets, password, slots))
            throw new IOException("P7_ROTATED_SESSION_AUTH");
        if (DIR_PREVIOUS.equals(head.decisionDirection)) {
            if (!stage.intent.getString("authDigest").equals(KanataP7LegacyMigrationCandidate.authDigest(verifier))
                    || !stage.intent.getString("vaultDigest").equals(migratedVaultDigest(slots)))
                throw new IOException("P7_ROTATED_SESSION_CREDENTIAL_CHANGED");
            if (!KanataP7PreviousVaultReplayProbe.sameCredentialSlots(slots, prefs.getAll()))
                throw new IOException("P7_ROTATED_SESSION_CREDENTIAL_CHANGED");
            return migratedVaultDigest(slots);
        }
        byte[] frameBytes = readBoundedFile(new File(root, MIGRATED_ROTATION_FRAME), MAX_CONTROL_FILE_BYTES);
        if (!stage.frameDigest.equals(sha256Hex(frameBytes))) throw new IOException("P7_ROTATED_SESSION_FRAME");
        var frame = new JSONObject(new String(frameBytes, StandardCharsets.US_ASCII));
        byte[] plaintext = keys.aeadDecrypt(install.aeadKeyAlias, Base64.decode(frame.getString("iv"), Base64.NO_WRAP),
                Base64.decode(frame.getString("ciphertext"), Base64.NO_WRAP),
                migratedRotationAad(install.installationId, stage.genesis.recordDigest, stage.target.generationId));
        try {
            var candidate = new JSONObject(new String(plaintext, StandardCharsets.UTF_8));
            if (candidate.length() != 3 || !verifier.equals(candidate.getString("verifier"))
                    || (candidate.isNull("records") ? slots.containsKey("my_password_vault_encrypted")
                        : !candidate.getString("records").equals(slots.get("my_password_vault_encrypted")))
                    || (candidate.isNull("categories") ? slots.containsKey("my_password_vault_categories_encrypted")
                        : !candidate.getString("categories").equals(slots.get("my_password_vault_categories_encrypted"))))
                throw new IOException("P7_ROTATED_SESSION_CREDENTIAL_CHANGED");
        } finally { Arrays.fill(plaintext, (byte) 0); }
        if (!KanataP7PreviousVaultReplayProbe.sameCredentialSlots(slots, prefs.getAll()))
            throw new IOException("P7_ROTATED_SESSION_CREDENTIAL_CHANGED");
        return migratedVaultDigest(slots);
    }

    // Advisory admission: an authenticated active marker, not merely a
    // published migration HEAD. The native session rechecks all credentials
    // and source/target fences before opening any SQL connection.
    static boolean isActiveMigratedConversationRehearsal(Context context, Context testAssets) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, testAssets);
        File root = defaultControlRoot(context).getCanonicalFile();
        try (var lock = acquireExistingControlLock(root)) {
            var keys = AndroidKeyStoreBackend.INSTANCE;
            var state = probeLocked(context, root, keys, FaultInjector.NONE);
            if (!state.blocked || !LEGACY_MIGRATION_REASON.equals(state.reasonCode)
                    || state.installation == null || state.headRecord == null
                    || lstatMode(new File(root, LEGACY_MIGRATION_ACTIVE)) == 0
                    || lstatMode(new File(root, MIGRATED_ROTATION_INTENT)) != 0) return false;
            verifyLegacyMigrationProofLocked(context, root, state.installation, state.headRecord, keys);
            return verifyLegacyMigrationActiveLocked(context, root, state.installation, state.headRecord, keys) > 0;
        }
    }

    // Fresh-generation backup has its own authenticated encrypted Auth frame.
    // An ordinary HEAD alone is not sufficient; the signed active marker must
    // still match the current control record.
    static boolean isOrdinaryActiveBackupRehearsal(Context context, Context assets, AuthoritativeState state) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, assets);
        if (state == null || !state.blocked || state.headRecord == null
                || !ORDINARY_ACTIVE_REASON.equals(state.reasonCode)) return false;
        var current = probe(context, defaultControlRoot(context), null, null);
        return current.blocked && ORDINARY_ACTIVE_REASON.equals(current.reasonCode)
                && current.headRecord != null && current.installation != null
                && state.headRecord.recordDigest.equals(current.headRecord.recordDigest);
    }

    static boolean isFreshRotatedBackupRehearsal(Context context,Context assets,AuthoritativeState state)throws Exception{
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        if(state==null||!state.blocked||state.headRecord==null||!FRESH_ROTATION_FINALIZED.equals(state.reasonCode))return false;
        var now=probe(context,defaultControlRoot(context),null,null);
        return now.blocked&&FRESH_ROTATION_FINALIZED.equals(now.reasonCode)&&now.headRecord!=null
                &&state.headRecord.recordDigest.equals(now.headRecord.recordDigest);
    }

    static boolean isFinalizedFreshRotationRehearsal(Context context,Context assets)throws Exception{
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        var state=probe(context,defaultControlRoot(context),null,null);
        return state.blocked&&state.headRecord!=null&&FRESH_ROTATION_FINALIZED.equals(state.reasonCode);
    }

    private record RepeatNativeAdmission(String head,String stage) {}

    // Native-only discovery; renderer supplies neither HEAD/stage nor password.
    // The exact pins are rechecked by session admission after closing writers.
    private static RepeatNativeAdmission repeatNativeAdmission(Context context,Context assets,String expectedHead)throws Exception{
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        var root=defaultControlRoot(context).getCanonicalFile();var keys=AndroidKeyStoreBackend.INSTANCE;
        var first=probe(context,root,keys,FaultInjector.NONE);
        if(!first.blocked||first.headRecord==null||!REPEAT_RESTORE_FINALIZED.equals(first.reasonCode))return null;
        try(var lock=acquireExistingControlLock(root)){
            var state=probeLocked(context,root,keys,FaultInjector.NONE);
            if(!state.blocked||state.headRecord==null||state.installation==null||!REPEAT_RESTORE_FINALIZED.equals(state.reasonCode)
                    ||!first.headRecord.recordDigest.equals(state.headRecord.recordDigest)
                    ||(expectedHead!=null&&!expectedHead.equals(state.headRecord.recordDigest))
                    ||lstatMode(new File(root,REPEAT_RESTORE_RESUMED))==0)return null;
            var base=repeatRestoreBaseLocked(root,state.installation,keys);
            var stage=readRepeatRestoreStageLocked(context,root,state.installation,base,keys,state.headRecord);
            var lane=repeatVaultLaneLocked(context,root,state,keys,null,false);
            if(readFreshVaultLane(lane,keys,null).frame==null)return null;
            return new RepeatNativeAdmission(state.headRecord.recordDigest,stage.digest);
        }
    }

    static boolean isFinalizedRepeatRestoreRehearsal(Context context,Context assets)throws Exception{
        return repeatNativeAdmission(context,assets,null)!=null;
    }

    static FreshRestoredConversationSession openRepeatRestoredNativeHost(Context context,Context assets,
            char[] password,long se,long we,java.util.function.BooleanSupplier current,String expectedHead)throws Exception{
        var admitted=repeatNativeAdmission(context,assets,expectedHead);
        if(admitted==null)throw new IOException("P7_REPEAT_RESTORE_HOST_STATE");
        return openRepeatRestoredConversationSession(context,assets,password,se,we,current,admitted.head,admitted.stage);
    }

    static boolean isRepeatRestoredBackupRehearsal(Context context,Context assets,AuthoritativeState state)throws Exception{
        return state!=null&&state.blocked&&state.headRecord!=null&&REPEAT_RESTORE_FINALIZED.equals(state.reasonCode)
                &&repeatNativeAdmission(context,assets,state.headRecord.recordDigest)!=null;
    }

    static boolean isFreshRestoredBackupRehearsal(Context context,Context assets,AuthoritativeState state)throws Exception{
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        if(state==null||!state.blocked||state.headRecord==null||!FRESH_RESTORE_FINALIZED.equals(state.reasonCode))return false;
        var now=probe(context,defaultControlRoot(context),null,null);
        return now.blocked&&FRESH_RESTORE_FINALIZED.equals(now.reasonCode)&&now.headRecord!=null
                &&state.headRecord.recordDigest.equals(now.headRecord.recordDigest);
    }

    static boolean isPortableBackupRehearsal(Context context, Context assets, AuthoritativeState state) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, assets);
        if (state == null || !state.blocked || state.headRecord == null) return false;
        return isOrdinaryActiveBackupRehearsal(context, assets, state)
                || isFreshRestoredBackupRehearsal(context,assets,state)
                || isFreshRotatedBackupRehearsal(context,assets,state)
                || isRepeatRestoredBackupRehearsal(context,assets,state)
                || MIGRATED_ROTATION_FINALIZED_REASON.equals(state.reasonCode)
                || MIGRATED_RESTORE_FINALIZED.equals(state.reasonCode)
                || (LEGACY_MIGRATION_REASON.equals(state.reasonCode)
                    && isActiveMigratedConversationRehearsal(context, assets));
    }

    // This is native-only selection. The subsequent backupPinned callback
    // matches the individual session's authenticated HEAD and DB under lock.
    static NativeReplySession openPortableBackupRehearsal(Context context, Context assets, AuthoritativeState state,
            char[] password, long sqliteEpoch, long writerEpoch, java.util.function.BooleanSupplier current) throws Exception {
        if (!isPortableBackupRehearsal(context, assets, state)) return null;
        return switch (state.reasonCode) {
            case ORDINARY_ACTIVE_REASON -> openOrdinaryActiveConversationSession(context, assets, password, sqliteEpoch, writerEpoch, current);
            case REPEAT_RESTORE_FINALIZED -> openRepeatRestoredNativeHost(context,assets,password,sqliteEpoch,writerEpoch,current,state.headRecord.recordDigest);
            case FRESH_ROTATION_FINALIZED -> openFreshRotatedConversationSession(context,assets,password,sqliteEpoch,writerEpoch,current,state.headRecord.recordDigest,null);
            case FRESH_RESTORE_FINALIZED -> openFreshRestoredConversationSession(context,assets,password,sqliteEpoch,writerEpoch,current,state.headRecord.recordDigest,null);
            case LEGACY_MIGRATION_REASON -> openMigratedConversationSession(context, assets, password, sqliteEpoch, writerEpoch, current);
            case MIGRATED_ROTATION_FINALIZED_REASON -> openRotatedConversationSession(context, assets, password, sqliteEpoch, writerEpoch, current);
            case MIGRATED_RESTORE_FINALIZED -> openRestoredConversationSession(context, assets, password, sqliteEpoch, writerEpoch, current);
            default -> null;
        };
    }

    static boolean isFinalizedMigratedRotationRehearsal(Context context, Context testAssets) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, testAssets);
        var state = probe(context, defaultControlRoot(context), AndroidKeyStoreBackend.INSTANCE, FaultInjector.NONE);
        return state.blocked && MIGRATED_ROTATION_FINALIZED_REASON.equals(state.reasonCode);
    }

    static final class RotatedConversationSession implements NativeReplySession {
        private final Context context;
        private final File root;
        private final String verifier, vault, installation, headDigest, stageDigest, markerDigest;
        private final boolean restored;
        private final long sqliteEpoch, writerEpoch, lockDev, lockIno, version;
        private final GenerationRegistration reg;
        private final byte[] rawKey;
        private final JSONObject catalog;
        private final java.util.function.BooleanSupplier foreground;
        private final Thread worker = Thread.currentThread();
        private boolean closed;
        private KanataP7NativePrivateReply.Plan privateReplyPlan;

        private RotatedConversationSession(Context context, File root, String verifier, String vault,
                AuthoritativeState state, GenerationRegistration reg, String stageDigest, long version,
                boolean restored, StableControlLock lock, long sqliteEpoch, long writerEpoch,
                byte[] rawKey, JSONObject catalog, String markerDigest, java.util.function.BooleanSupplier foreground) {
            this.context = context; this.root = root; this.verifier = verifier; this.vault = vault;
            installation = state.installation.installationId; headDigest = state.headRecord.recordDigest;
            this.stageDigest = stageDigest; this.markerDigest = markerDigest; this.sqliteEpoch = sqliteEpoch;
            this.writerEpoch = writerEpoch; lockDev = lock.dev; lockIno = lock.ino; this.version = version;
            this.reg = reg; this.restored = restored; this.rawKey = rawKey; this.catalog = catalog;
            this.foreground = foreground;
        }

        private String markerName() { return restored ? MIGRATED_RESTORE_RESUMED : MIGRATED_ROTATION_RESUMED; }
        private String stageName() { return restored ? MIGRATED_RESTORE_STAGE : MIGRATED_ROTATION_PREPARED; }
        private String activeReason() { return restored ? MIGRATED_RESTORE_FINALIZED : MIGRATED_ROTATION_FINALIZED_REASON; }

        private void current(StableControlLock lock) throws Exception {
            requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier,
                    () -> { if (closed || Thread.currentThread() != worker || !foreground.getAsBoolean()) throw new IllegalStateException(); });
            var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
            if (lock.dev != lockDev || lock.ino != lockIno || !vault.equals(migratedVaultDigest(prefs.getAll()))
                    || !markerDigest.equals(sha256Hex(readBoundedFile(new File(root, markerName()), 4096))))
                throw new IOException("P7_ROTATED_SESSION_REVOKED");
        }

        // Only a signed disposable native session can borrow this read-only connection.
        // The raw key stays on the owning worker; no path/key is handed to the codec.
        interface BackupRead {
            Object export(net.zetetic.database.sqlcipher.SQLiteDatabase db,
                          KanataP7NativeTurnWrite.Guard guard) throws Exception;
        }

        @Override public Object backup(BackupRead exporter) throws Exception {
            if (exporter == null) throw new IOException("P7_ROTATED_BACKUP_REQUIRED");
            return executePinned(null, null, exporter, null, null);
        }

        Object execute(KanataP7NativeChatCommand.Request read, KanataP7NativeTurnWrite.Turn turn) throws Exception {
            return executePinned(read, turn, null, null, null);
        }

        // Native-only rehearsal: the plan never crosses the WebView, is bound to
        // this worker/session and is consumed before any attempt at commit.
        @Override public Object backupPinned(String expectedHead, String expectedDb, BackupRead exporter) throws Exception {
            return backup(pinBackup(headDigest, generationDbFile(root, reg.generationId),
                    expectedHead, expectedDb, exporter));
        }

        @Override public KanataP7NativePrivateReply.Plan preparePrivateReply(String world, String conversation, String source,KanataP7NativeDeferredReply.Claim deferredClaim)throws Exception{
            if (closed || Thread.currentThread() != worker || privateReplyPlan != null)
                throw new IOException("P7_PRIVATE_REPLY_SESSION_REFUSED");
            privateReplyPlan = (KanataP7NativePrivateReply.Plan) backup((db, guard) ->
                    KanataP7NativePrivateReply.prepare(KanataP7NativeTurnSqlTransaction.observe(db, catalog),
                            guard, world, conversation, source,deferredClaim));
            return privateReplyPlan;
        }

        @Override public KanataP7NativePrivateReply.Receipt commitPrivateReply(KanataP7NativePrivateReply.Plan plan) throws Exception {
            if (closed || Thread.currentThread() != worker || plan == null || privateReplyPlan != plan)
                throw new IOException("P7_PRIVATE_REPLY_SESSION_REFUSED");
            privateReplyPlan = null;
            return (KanataP7NativePrivateReply.Receipt) executePinned(null, null, null, plan, null);
        }

        KanataP7NativePrivateReply.Receipt verifyPrivateReplyCold(String world, String conversation, String source) throws Exception {
            return (KanataP7NativePrivateReply.Receipt) backup((db, guard) ->
                    KanataP7NativePrivateReply.verifyCold(KanataP7NativeTurnSqlTransaction.observe(db, catalog),
                            guard, world, conversation, source));
        }

        // Signed disposable instrumentation only: no WebView plugin exposes a
        // callback or raw connection. The same native transaction owns the
        // complete context recheck and provenance-aware write.
        interface FullReplyWrite {
            Object commit(net.zetetic.database.sqlcipher.SQLiteDatabase db, KanataP7NativeTurnWrite.Guard guard,
                          KanataP7NativePrivateReply.Plan plan) throws Exception;
        }

        @Override public Object commitFullReplyRehearsal(KanataP7NativePrivateReply.Plan plan, FullReplyWrite writer) throws Exception {
            if (closed || Thread.currentThread() != worker || plan == null || privateReplyPlan != plan || writer == null)
                throw new IOException("P7_PRIVATE_REPLY_SESSION_REFUSED");
            privateReplyPlan = null;
            return executePinned(null,null,null,plan,writer);
        }

        // Persist a scoped provider attempt while the one-use reply plan
        // remains worker-owned. The native lease and stable store fence still
        // guard this independent, short transaction; no network under lock.
        @Override public Object writeFullReplyUsageRehearsal(KanataP7NativePrivateReply.Plan plan, FullReplyWrite writer) throws Exception {
            if (closed || Thread.currentThread() != worker || plan == null || privateReplyPlan != plan || writer == null)
                throw new IOException("P7_PRIVATE_REPLY_SESSION_REFUSED");
            return executePinned(null,null,null,plan,writer);
        }

        private Object executePinned(KanataP7NativeChatCommand.Request read, KanataP7NativeTurnWrite.Turn turn,
                                     BackupRead exporter, KanataP7NativePrivateReply.Plan replyPlan,
                                     FullReplyWrite fullWriter) throws Exception {
            return executePinned(read,turn,exporter,replyPlan,fullWriter,null,null);
        }

        @Override public Object executeGroupRoleRehearsal(Context assets,KanataP7NativeReplyContextRehearsal.GroupRoleWrite role)throws Exception{
            KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
            if(role==null||privateReplyPlan!=null)throw new IOException("P7_GROUP_ROLE_REFUSED");
            return executePinned(null,null,null,null,null,assets,role);
        }

        private Object executePinned(KanataP7NativeChatCommand.Request read, KanataP7NativeTurnWrite.Turn turn,
                                     BackupRead exporter, KanataP7NativePrivateReply.Plan replyPlan,
                                     FullReplyWrite fullWriter, Context assets,
                                     KanataP7NativeReplyContextRehearsal.GroupRoleWrite role) throws Exception {
            return executePinned(read,turn,exporter,replyPlan,fullWriter,assets,role,null);
        }

        @Override public void executeScopedWriteRehearsal(Context assets,KanataP7NativeScopedWrite life)throws Exception{
            KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
            if(life==null||!life.current().getAsBoolean()||!scopedWriteAllowed(life,privateReplyPlan))throw new IOException("P7_SCOPED_WRITE_REFUSED");
            if(!Boolean.TRUE.equals(executePinned(null,null,null,null,null,assets,null,life)))
                throw new IOException("P7_SCOPED_WRITE_REFUSED");
            if(life instanceof KanataP7NativeDeferredReply.FailureWrite)privateReplyPlan=null;
        }

        private Object executePinned(KanataP7NativeChatCommand.Request read, KanataP7NativeTurnWrite.Turn turn,
                                     BackupRead exporter, KanataP7NativePrivateReply.Plan replyPlan,
                                     FullReplyWrite fullWriter, Context assets,
                                     KanataP7NativeReplyContextRehearsal.GroupRoleWrite role, KanataP7NativeScopedWrite life) throws Exception {
            if (closed || Thread.currentThread() != worker || (fullWriter != null && replyPlan == null)
                    || (read == null ? 0 : 1) + (turn == null ? 0 : 1) + (exporter == null ? 0 : 1) + (replyPlan == null ? 0 : 1) + (role == null ? 0 : 1) + (life == null ? 0 : 1) != 1)
                throw new IOException("P7_ROTATED_SESSION_REVOKED");
            try (var lock = acquireExistingControlLock(root)) {
                current(lock);
                var keys = AndroidKeyStoreBackend.INSTANCE;
                var state = probeLocked(context, root, keys, FaultInjector.NONE);
                if (!state.blocked || !activeReason().equals(state.reasonCode)
                        || state.installation == null || state.headRecord == null
                        || !installation.equals(state.installation.installationId) || !headDigest.equals(state.headRecord.recordDigest)
                        || !reg.generationId.equals(state.headRecord.activeGenerationId)
                        || !stageDigest.equals(restored
                                ? readMigratedRestoreStageLocked(context, root, state.installation, keys, state.headRecord).digest
                                : readMigratedRotationStageLocked(context, root, state.installation, keys, state.headRecord).preparedDigest))
                    throw new IOException("P7_ROTATED_SESSION_REVOKED");
                var headBytes = sha256Hex(readBoundedFile(new File(root, HEAD_FILE_NAME), MAX_CONTROL_FILE_BYTES));
                var installBytes = sha256Hex(readBoundedFile(new File(root, INSTALLATION_FILE_NAME), MAX_CONTROL_FILE_BYTES));
                var restoreStage = restored ? readMigratedRestoreStageLocked(context, root, state.installation, keys, state.headRecord) : null;
                final boolean originalRestore = restoreStage != null && "genesis".equals(restoreStage.predecessor.kind);
                var originalProofFiles = new java.util.LinkedHashMap<File, String>();
                if (originalRestore) {
                    requireNoMigrationRotationArtifacts(root);
                    var originalReg = restoreStage.predecessor.previousGeneration;
                    for (File material : new File[]{new File(root, LEGACY_MIGRATION_PROOF), new File(root, LEGACY_MIGRATION_ACTIVE),
                            new File(generationDir(root, originalReg.generationId), LEGACY_MIGRATION_AUTH),
                            new File(KanataP7LegacyMigrationCandidate.root(context), "candidate-receipt.json")})
                        originalProofFiles.put(material, sha256FileHex(material));
                }
                var intentBytes = originalRestore ? "" : sha256Hex(readBoundedFile(new File(root, MIGRATED_ROTATION_INTENT), 4096));
                var frameBytes = originalRestore ? "" : sha256Hex(readBoundedFile(new File(root, MIGRATED_ROTATION_FRAME), MAX_CONTROL_FILE_BYTES));
                var rotationPreparedBytes = originalRestore ? "" : sha256Hex(readBoundedFile(new File(root, MIGRATED_ROTATION_PREPARED), MAX_CONTROL_FILE_BYTES));
                var receiptBytes = restored ? sha256Hex(readBoundedFile(new File(root, MIGRATED_RESTORE_VERIFIED), 4096)) : "";
                File file = generationDbFile(root, reg.generationId), env = generationEnvelopeFile(root, reg.generationId);
                verifyScopedCardPin(life,state.headRecord.recordDigest,file);
                var dbPin = P7CredentialFilePin.capture(file);
                var envPin = P7CredentialFilePin.capture(env);
                boolean writing = life != null || role != null || replyPlan != null || turn != null || KanataP7NativeChatCommand.isWriting(read);
                if (turn != null) KanataP7NativeTurnWrite.validate(turn);
                int flags = (writing ? net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READWRITE
                        : net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY)
                        | net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS;
                Object result;
                try (var db = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(file.getPath(), rawKey, null,
                        flags, (unused, error) -> {}, null)) {
                    if (db.isReadOnly() == writing) throw new IOException("P7_ROTATED_SESSION_DB");
                    if (writing) db.setForeignKeyConstraintsEnabled(true);
                    verifyMigratedLiveDataset(db, reg.datasetIdentity, version);
                    KanataP7NativeTurnWrite.Guard guard = () -> {
                        current(lock);
                        if (!db.isOpen() || (life != null && !life.current().getAsBoolean()) || !sameOrdinaryFileIdentity(dbPin, P7CredentialFilePin.capture(file))
                                || !envPin.equals(P7CredentialFilePin.capture(env))
                                || !reg.envelopeSha256Hex.equals(sha256FileHex(env))
                                || !headBytes.equals(sha256Hex(readBoundedFile(new File(root, HEAD_FILE_NAME), MAX_CONTROL_FILE_BYTES)))
                                || !installBytes.equals(sha256Hex(readBoundedFile(new File(root, INSTALLATION_FILE_NAME), MAX_CONTROL_FILE_BYTES)))
                                || !stageDigest.equals(sha256Hex(readBoundedFile(new File(root, stageName()), MAX_CONTROL_FILE_BYTES)))
                                || (restored && !receiptBytes.equals(sha256Hex(readBoundedFile(new File(root, MIGRATED_RESTORE_VERIFIED), 4096))))
                                || (!originalRestore && (!rotationPreparedBytes.equals(sha256Hex(readBoundedFile(new File(root, MIGRATED_ROTATION_PREPARED), MAX_CONTROL_FILE_BYTES)))
                                || !intentBytes.equals(sha256Hex(readBoundedFile(new File(root, MIGRATED_ROTATION_INTENT), 4096)))
                                || !frameBytes.equals(sha256Hex(readBoundedFile(new File(root, MIGRATED_ROTATION_FRAME), MAX_CONTROL_FILE_BYTES))))))
                            throw new IOException("P7_ROTATED_SESSION_REVOKED");
                        if (originalRestore) {
                            requireNoMigrationRotationArtifacts(root);
                            for (var material : originalProofFiles.entrySet())
                                if (!material.getValue().equals(sha256FileHex(material.getKey())))
                                    throw new IOException("P7_RESTORE_PREDECESSOR_CHANGED");
                        }
                    };
                    guard.check();
                    if (exporter != null) {
                        String sourceDigest = sha256FileHex(file);
                        result = exporter.export(db, guard);
                        guard.check();
                        if (db.inTransaction() || !dbPin.equals(P7CredentialFilePin.capture(file))
                                || !sourceDigest.equals(sha256FileHex(file)))
                            throw new IOException("P7_ROTATED_BACKUP_SOURCE_CHANGED");
                    } else if (!writing) {
                        result = KanataP7NativeChatCommand.isDirectoryInspect(read)?
                            KanataP7NativeDirectorySqlTransaction.execute(db,catalog,guard,read):KanataP7NativeConversationQuery.readAuthenticated(db,catalog,read,context,guard);
                        guard.check();
                    } else {
                        try (var mode = db.rawQuery("PRAGMA journal_mode", new Object[0])) {
                            if (!mode.moveToFirst() || !"delete".equalsIgnoreCase(mode.getString(0)) || mode.moveToNext())
                                throw new IOException("P7_ROTATED_SESSION_JOURNAL");
                        }
                        db.beginTransactionNonExclusive();
                        try {
                            var tx = KanataP7NativeTurnSqlTransaction.bind(db, catalog);
                            if (life != null) result = recordScopedWritePinned(context,db,catalog,guard,life);
                            else if (role != null) result = role.attempt() != null ?
                                    KanataP7NativeReplyContextRehearsal.recordGroupRoleUsagePinned(context,assets,db,catalog,guard,role) :
                                    KanataP7NativeReplyContextRehearsal.commitGroupRolePinned(context,assets,db,catalog,guard,role);
                            else if (fullWriter != null) {
                                var actual = KanataP7NativePrivateReply.prepare(tx,guard,replyPlan.world(),replyPlan.conversation(),replyPlan.source(),replyPlan.deferredClaim());
                                if (!replyPlan.equals(actual)) throw new IOException("P7_PRIVATE_REPLY_CONTEXT_STALE");
                                result = fullWriter.commit(db,guard,replyPlan);
                            } else {
                                result = replyPlan != null ? KanataP7NativePrivateReply.commit(tx, guard, replyPlan)
                                        : turn != null ? KanataP7NativeTurnWrite.save(tx, guard, turn)
                                        : KanataP7NativeChatCommand.isDirectoryMutation(read)?KanataP7NativeDirectorySqlTransaction.execute(db,catalog,guard,read):KanataP7NativeTurnWrite.saveFresh(tx, guard, read);
                            }
                            guard.check();
                            db.setTransactionSuccessful();
                        } finally { db.endTransaction(); }
                    }
                }
                current(lock);
                if (life != null && !life.current().getAsBoolean()) throw new IOException("P7_SCOPED_WRITE_REVOKED");
                var after = probeLocked(context, root, keys, FaultInjector.NONE);
                if (!activeReason().equals(after.reasonCode) || after.headRecord == null
                        || !headDigest.equals(after.headRecord.recordDigest)) throw new IOException("P7_ROTATED_SESSION_POST_OPERATION");
                return result;
            } catch (Exception | LinkageError refused) { close(); throw refused; }
        }

        @Override public void close() {
            if (Thread.currentThread() != worker) throw new IllegalStateException("P7_ROTATED_SESSION_WORKER");
            if (closed) return;
            closed = true; privateReplyPlan = null; Arrays.fill(rawKey, (byte) 0);
        }
    }

    // Activate only the already finalized chosen generation, after actual native
    // authentication and SQLCipher readback. Old source and unchosen generation
    // remain immutable. No ordinary production dispatch is granted.
    static RotatedConversationSession openRotatedConversationSession(Context context, Context testAssets,
            char[] password, long sqliteEpoch, long writerEpoch, java.util.function.BooleanSupplier foreground) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, testAssets);
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper() || foreground == null
                || !foreground.getAsBoolean()) return null;
        File root = defaultControlRoot(context).getCanonicalFile();
        var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
        String verifier = KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll());
        if (!KanataP7PersistedAuthProbe.verifyValue(verifier, password)) return null;
        var keys = AndroidKeyStoreBackend.INSTANCE;
        byte[] kek = null, dek = null, raw = null;
        boolean transferred = false;
        try (var lock = acquireExistingControlLock(root)) {
            Runnable current = () -> { if (!foreground.getAsBoolean()) throw new IllegalStateException("P7_ROTATED_SESSION_REVOKED"); };
            requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, current);
            var state = probeLocked(context, root, keys, FaultInjector.NONE);
            if (!state.blocked || !MIGRATED_ROTATION_FINALIZED_REASON.equals(state.reasonCode)
                    || state.installation == null || state.headRecord == null) return null;
            var stage = readMigratedRotationStageLocked(context, root, state.installation, keys, state.headRecord);
            var head = state.headRecord;
            var install = state.installation;
            var reg = migratedRotationChosen(stage, head);
            var vault = requireChosenCredentials(context, testAssets, root, stage, head, install, keys, password);
            var header = KanataKeyEnvelope.readHeader(new android.util.AtomicFile(generationEnvelopeFile(root, reg.generationId)));
            kek = KanataP7NativeCredentialKdf.derive(password, header.getString("salt"));
            dek = KanataKeyEnvelope.unwrap(kek, header);
            raw = KanataKeyEnvelope.rawSqlCipherKey(dek);
            System.loadLibrary("sqlcipher");
            try (var db = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(generationDbFile(root, reg.generationId).getPath(),
                    raw, null, net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY
                            | net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS, (unused, error) -> {}, null)) {
                if (!db.isReadOnly()) return null;
                verifyMigratedLiveDataset(db, reg.datasetIdentity, stage.version);
            }
            File marker = new File(root, MIGRATED_ROTATION_RESUMED);
            if (lstatMode(marker) == 0) {
                var body = migratedRotationResumeBody(context, root, stage, head);
                if (!vault.equals(body.getString("vault"))) throw new IOException("P7_RESUME_CREDENTIAL_CHANGED");
                var fence = new FaultInjector() {
                    @Override public void beforeRename(String label) throws IOException {
                        if (!"p7-migrated-rotation-resumed".equals(label)) return;
                        try {
                            requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, current);
                            var again = probeLocked(context, root, keys, FaultInjector.NONE);
                            if (again.headRecord == null || !head.recordDigest.equals(again.headRecord.recordDigest)
                                    || !body.toString().equals(migratedRotationResumeBody(context, root, stage, head).toString())
                                    || lstatMode(marker) != 0) throw new IOException("P7_ROTATED_SESSION_CHANGED");
                            KanataP7FirstGenerationStage.verifySealedMaterial(root, reg);
                        } catch (Exception refused) { throw new IOException("P7_ROTATED_SESSION_CHANGED", refused); }
                    }
                };
                writeAtomicDurableVerified(marker, buildAuthenticatedEnvelope(keys, fence, install.hmacKeyAlias,
                        install.installationId, MIGRATED_ROTATION_RESUME_PURPOSE, body), "p7-migrated-rotation-resumed", fence);
            }
            verifyMigratedRotationResumedLocked(context, root, install, stage, head, keys);
            requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, current);
            if (!vault.equals(migratedVaultDigest(prefs.getAll()))) throw new IOException("P7_RESUME_CREDENTIAL_CHANGED");
            JSONObject catalog;
            try (var input = context.getAssets().open("kanata-sqlite-catalog.json")) {
                catalog = new JSONObject(new String(input.readAllBytes(), StandardCharsets.UTF_8));
            }
            var session = new RotatedConversationSession(context, root, verifier, vault, state, reg,
                    stage.preparedDigest, stage.version, false, lock, sqliteEpoch,
                    writerEpoch, raw, catalog, sha256Hex(readBoundedFile(marker, 4096)), foreground);
            transferred = true;
            return session;
        } finally {
            if (kek != null) Arrays.fill(kek, (byte) 0);
            if (dek != null) Arrays.fill(dek, (byte) 0);
            if (!transferred && raw != null) Arrays.fill(raw, (byte) 0);
        }
    }

    static RotatedConversationSession openRestoredConversationSession(Context context, Context testAssets,
            char[] password, long sqliteEpoch, long writerEpoch, java.util.function.BooleanSupplier foreground) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, testAssets);
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper() || foreground == null
                || !foreground.getAsBoolean()) return null;
        File root = defaultControlRoot(context).getCanonicalFile();
        var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
        String verifier = KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll());
        if (!KanataP7PersistedAuthProbe.verifyValue(verifier, password)) return null;
        var keys = AndroidKeyStoreBackend.INSTANCE;
        byte[] kek = null, dek = null, raw = null;
        boolean transferred = false;
        try (var lock = acquireExistingControlLock(root)) {
            Runnable current = () -> { if (!foreground.getAsBoolean()) throw new IllegalStateException("P7_RESTORE_SESSION_REVOKED"); };
            requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, current);
            var state = probeLocked(context, root, keys, FaultInjector.NONE);
            if (!state.blocked || !MIGRATED_RESTORE_FINALIZED.equals(state.reasonCode)
                    || state.installation == null || state.headRecord == null) return null;
            var stage = readMigratedRestoreStageLocked(context, root, state.installation, keys, state.headRecord);
            var head = state.headRecord;
            var install = state.installation;
            var reg = migratedRestoreChosen(stage, head);
            var vault = requireRestorePredecessorCredentials(context, testAssets, root, stage.predecessor, install, keys, password);
            if (!stage.body.getString("vault").equals(vault)) throw new IOException("P7_RESTORE_AUTH_CHANGED");
            verifyMigratedRestoreDecisionReceiptLocked(context, root, stage, install, keys, head);
            var header = KanataKeyEnvelope.readHeader(new android.util.AtomicFile(generationEnvelopeFile(root, reg.generationId)));
            kek = KanataP7NativeCredentialKdf.derive(password, header.getString("salt"));
            dek = KanataKeyEnvelope.unwrap(kek, header);
            raw = KanataKeyEnvelope.rawSqlCipherKey(dek);
            System.loadLibrary("sqlcipher");
            try (var db = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(generationDbFile(root, reg.generationId).getPath(),
                    raw, null, net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY
                            | net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS, (unused, error) -> {}, null)) {
                if (!db.isReadOnly()) return null;
                verifyMigratedLiveDataset(db, reg.datasetIdentity, stage.version);
            }
            File marker = new File(root, MIGRATED_RESTORE_RESUMED);
            if (lstatMode(marker) == 0) {
                var body = migratedRestoreResumeBody(context, root, stage, head);
                if (!vault.equals(body.getString("vault"))) throw new IOException("P7_RESUME_CREDENTIAL_CHANGED");
                var fence = new FaultInjector() {
                    @Override public void beforeRename(String label) throws IOException {
                        if (!"p7-migrated-restore-resumed".equals(label)) return;
                        try {
                            requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, current);
                            var again = probeLocked(context, root, keys, FaultInjector.NONE);
                            if (again.headRecord == null || !head.recordDigest.equals(again.headRecord.recordDigest)
                                    || !body.toString().equals(migratedRestoreResumeBody(context, root, stage, head).toString())
                                    || lstatMode(marker) != 0) throw new IOException("P7_RESTORE_SESSION_CHANGED");
                            KanataP7FirstGenerationStage.verifySealedMaterial(root, reg);
                        } catch (Exception refused) { throw new IOException("P7_RESTORE_SESSION_CHANGED", refused); }
                    }
                };
                writeAtomicDurableVerified(marker, buildAuthenticatedEnvelope(keys, fence, install.hmacKeyAlias,
                        install.installationId, MIGRATED_RESTORE_RESUMED, body), "p7-migrated-restore-resumed", fence);
            }
            verifyMigratedRestoreResumedLocked(context, root, install, stage, head, keys);
            requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, current);
            if (!vault.equals(migratedVaultDigest(prefs.getAll()))) throw new IOException("P7_RESUME_CREDENTIAL_CHANGED");
            JSONObject catalog;
            try (var input = context.getAssets().open("kanata-sqlite-catalog.json")) {
                catalog = new JSONObject(new String(input.readAllBytes(), StandardCharsets.UTF_8));
            }
            var session = new RotatedConversationSession(context, root, verifier, vault, state, reg,
                    stage.digest, stage.version, true, lock, sqliteEpoch,
                    writerEpoch, raw, catalog, sha256Hex(readBoundedFile(marker, 4096)), foreground);
            transferred = true;
            return session;
        } finally {
            if (kek != null) Arrays.fill(kek, (byte) 0);
            if (dek != null) Arrays.fill(dek, (byte) 0);
            if (!transferred && raw != null) Arrays.fill(raw, (byte) 0);
        }
    }

    private static final String FRESH_RESTORE_RESUMED = "ordinary-firstgen-restore-resumed.v1";
    // Native Settings owner must authenticate before claiming the SAF stream.
    static void authenticateFreshRestoreSource(Context context, Context assets, char[] password,
            long se,long we,java.util.function.BooleanSupplier current,String expectedHead) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper() || expectedHead==null)
            throw new IOException("P7_FRESH_RESTORE_STATE");
        var root=defaultControlRoot(context).getCanonicalFile();
        try(var lock=acquireExistingControlLock(root)){
            requireFreshRestoreFence(root,lock,se,we,current);
            var claim=observeOrdinaryActiveLocked(context,root,lock,se,we,false,current);
            if(claim==null||!expectedHead.equals(claim.record.recordDigest))throw new IOException("P7_FRESH_RESTORE_STATE");
            requireFreshRestoreAuth(context,root,claim,AndroidKeyStoreBackend.INSTANCE,password);
        }
    }

    // Advisory native stage identity for the foreground recovery ceremony.
    // Every operation independently reauthenticates and checks HEAD and stage.
    static String freshRestoreStageDigest(Context context,Context assets,String expectedHead) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        var root=defaultControlRoot(context).getCanonicalFile();
        var keys=AndroidKeyStoreBackend.INSTANCE;
        try(var lock=acquireExistingControlLock(root)){
            var state=probeLocked(context,root,keys,FaultInjector.NONE);
            if(!state.blocked||state.headRecord==null||state.installation==null||!state.headRecord.recordDigest.equals(expectedHead)
                    ||!List.of(FRESH_RESTORE_STAGED,FRESH_RESTORE_PREPARED,FRESH_RESTORE_DECIDED).contains(state.reasonCode))
                throw new IOException("P7_FRESH_RESTORE_STATE");
            var claim=readOrdinaryResumeClaimLocked(context,root,state.installation,keys,false);
            return readFreshRestoreStageLocked(context,root,state.installation,claim.record,claim,keys).digest;
        }
    }
    private static final String FRESH_RESTORE_STAGE = "ordinary-firstgen-restore-stage.v1";
    private static final String FRESH_RESTORE_STAGED = "P7_ORDINARY_FIRSTGEN_RESTORE_STAGED_VETO";
    private record FreshRestoreStage(GenerationRegistration previous, GenerationRegistration target,
            String digest, String backupHash,String vaultDigest) {}

    // A fresh installation has no legacy credential slot. Authenticate the
    // original immutable genesis frame, bound to its exact envelope and owner.
    private static void requireFreshRestoreAuth(Context context, File root, OrdinaryResumeClaim claim,
            KeyBackend keys, char[] password) throws Exception {
        if (password == null || password.length < 4 || password.length > 1024)
            throw new IOException("P7_FRESH_RESTORE_AUTH");
        var reg = claim.record.previousGeneration;
        var scope = KanataP7EnrollmentAuthRecord.Scope.genesis(context.getPackageName(),
                claim.install.installationId, reg.generationId, reg.datasetIdentity, reg.envelopeSha256Hex);
        byte[] verifier = readQaFreshVerifier(new File(generationDir(root, reg.generationId), ORDINARY_REHEARSAL_AUTH_FILE),
                claim.install.aeadKeyAlias, ordinaryRehearsalAad(claim.install.installationId, reg.generationId), keys, scope);
        try {
            if (!KanataP7PersistedAuthProbe.verifyValue(new String(verifier, StandardCharsets.US_ASCII), password))
                throw new IOException("P7_FRESH_RESTORE_AUTH");
        } finally { Arrays.fill(verifier, (byte) 0); }
    }

    private static void requireFreshRestoreFence(File root, StableControlLock lock,
            long sqliteEpoch, long writerEpoch, java.util.function.BooleanSupplier current) throws Exception {
        if (current == null || !current.getAsBoolean() || !isP7CredentialControlLockCurrent(root, lock)
                || !KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(sqliteEpoch)
                || !KanataDurableWriterCoordinator.isClosedAndDrainedAt(writerEpoch))
            throw new IOException("P7_FRESH_RESTORE_FENCE");
    }

    private static FreshRestoreStage readFreshRestoreStageLocked(Context context, File root,
            InstallationRegistry install, ControlRecord head, OrdinaryResumeClaim claim, KeyBackend keys) throws Exception {
        return readFreshRestoreStageLocked(context,root,install,head,claim,keys,null);
    }

    private static FreshRestoreStage readFreshRestoreStageLocked(Context context, File root,
            InstallationRegistry install, ControlRecord head, OrdinaryResumeClaim claim, KeyBackend keys,
            ControlRecord observed) throws Exception {
        File marker = new File(root, FRESH_RESTORE_STAGE);
        P7CredentialFilePin.capture(marker);
        var bytes = readBoundedFile(marker, MAX_CONTROL_FILE_BYTES);
        var body = verifyAuthenticatedEnvelopeBytes(bytes, keys, FaultInjector.NONE, install.hmacKeyAlias,
                install.installationId, FRESH_RESTORE_STAGE);
        var source = head.previousGeneration;
        var previous = GenerationRegistration.fromJson(body.getJSONObject("previous"));
        var target = GenerationRegistration.fromJson(body.getJSONObject("target"));
        if (body.length() != 13 || body.getInt("format") != 1
                || !install.installationId.equals(body.getString("installation"))
                || !head.recordDigest.equals(body.getString("head")) || !head.inputDigest.equals(body.getString("auth"))
                || !claim.intentDigest.equals(body.getString("resume"))
                || !currentFreshVaultDigest(root,install,keys).equals(body.getString("vault"))
                || !sha256Hex(readBoundedFile(new File(root, ORDINARY_ACTIVE_REHEARSAL), 8192)).equals(body.getString("active"))
                || !sha256FileHex(generationDbFile(root, source.generationId)).equals(body.getString("sourceHash"))
                || !body.getString("backupHash").matches("[a-f0-9]{64}") || body.getLong("backupBytes") <= 0
                || body.getLong("backupBytes") > 16L * 1024 * 1024 || !body.getString("transcript").matches("[a-f0-9]{64}")
                || previous.absent || target.absent || previous.generationId.equals(target.generationId)
                || source.generationId.equals(previous.generationId) || source.generationId.equals(target.generationId)
                || !previous.generationId.matches("gen-[0-9a-f-]{36}") || !target.generationId.matches("gen-[0-9a-f-]{36}")
                || !previous.relativeDir.equals("generations/" + previous.generationId)
                || !target.relativeDir.equals("generations/" + target.generationId)
                || !previous.dbSha256Hex.equals(body.getString("sourceHash"))
                || !previous.envelopeSha256Hex.equals(source.envelopeSha256Hex)
                || previous.envelopeSha256Hex.equals(target.envelopeSha256Hex))
            throw new IOException("P7_FRESH_RESTORE_STAGE_BINDING");
        for (var reg : new GenerationRegistration[]{previous, target}) {
            if (!source.datasetIdentity.equals(reg.datasetIdentity) || !source.schemaFingerprint.equals(reg.schemaFingerprint)
                    || !source.cipherProfile.equals(reg.cipherProfile) || !source.kekBindingDomain.equals(reg.kekBindingDomain)
                    || source.tableCount != reg.tableCount || reg.totalBusinessRows < 0)
                throw new IOException("P7_FRESH_RESTORE_STAGE_BINDING");
        }
        var stage=new FreshRestoreStage(previous,target,sha256Hex(bytes),body.getString("backupHash"),body.getString("vault"));
        if(lstatMode(new File(root,FRESH_RESTORE_RESUMED))!=0){
            if(observed==null || !FRESH_RESTORE_FINALIZED.equals(freshRestoreReason(stage,head,observed,install)))
                throw new IOException("P7_FRESH_RESTORE_RESUME_STATE");
            verifyFreshRestoreResumeLocked(root,install,stage,observed,keys);
            KanataP7FirstGenerationStage.verifySealedMaterial(root,
                    DIR_TARGET.equals(observed.decisionDirection)?previous:target);
        }else{
            KanataP7FirstGenerationStage.verifySealedMaterial(root,previous);
            KanataP7FirstGenerationStage.verifySealedMaterial(root,target);
        }
        return stage;
    }

    // Signed rehearsal only: build independent encrypted rollback and decoded
    // target images, authenticate a durable pre-HEAD stage. No active switch or
    // decision authority; the stage marker vetoes all fresh conversation writes.
    static String stageFreshRestoreRehearsal(Context context, Context assets, char[] password,
            long sqliteEpoch, long writerEpoch, java.util.function.BooleanSupplier current,
            java.io.InputStream ownedBackup, long bytes, String expectedHash, MigratedRestoreDecoder decoder) throws Exception {
        return stageFreshRestoreRehearsal(context,assets,password,sqliteEpoch,writerEpoch,current,
                ownedBackup,bytes,expectedHash,decoder,null);
    }

    static String stageFreshRestoreRehearsal(Context context, Context assets, char[] password,
            long sqliteEpoch, long writerEpoch, java.util.function.BooleanSupplier current,
            java.io.InputStream ownedBackup,long bytes,String expectedHash,MigratedRestoreDecoder decoder,
            String expectedHead) throws Exception {
        if (ownedBackup == null) throw new IOException("P7_FRESH_RESTORE_SOURCE");
        try (var input = new java.io.FilterInputStream(ownedBackup) {
            private boolean closed;
            @Override public void close() throws IOException { if (!closed) { closed = true; super.close(); } }
        }) {
            KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, assets);
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper() || decoder == null
                    || bytes <= 0 || bytes > 16L * 1024 * 1024 || expectedHash == null || !expectedHash.matches("[a-f0-9]{64}"))
                throw new IOException("P7_FRESH_RESTORE_SOURCE");
            File root = defaultControlRoot(context).getCanonicalFile();
            var keys = AndroidKeyStoreBackend.INSTANCE;
            try (var lock = acquireExistingControlLock(root)) {
                requireFreshRestoreFence(root, lock, sqliteEpoch, writerEpoch, current);
                var claim = observeOrdinaryActiveLocked(context, root, lock, sqliteEpoch, writerEpoch, false, current);
                if (claim == null || (expectedHead!=null && !expectedHead.equals(claim.record.recordDigest))) throw new IOException("P7_FRESH_RESTORE_STATE");
                requireFreshRestoreAuth(context, root, claim, keys, password);
                var source = claim.record.previousGeneration;
                File sourceDb = generationDbFile(root, source.generationId), sourceEnv = generationEnvelopeFile(root, source.generationId);
                String sourceHash = sha256FileHex(sourceDb);
                String vaultDigest=currentFreshVaultDigest(root,claim.install,keys);
                verifyFreshSourceVault(root,claim,password);
                String active = sha256Hex(readBoundedFile(new File(root, ORDINARY_ACTIVE_REHEARSAL), 8192));
                File marker = new File(root, FRESH_RESTORE_STAGE);
                if (lstatMode(marker) != 0) throw new IOException("P7_FRESH_RESTORE_STAGE_EXISTS");
                var guard = (KanataP7BoundedDocumentInput.OwnerGuard) () -> {
                    try {
                        requireFreshRestoreFence(root, lock, sqliteEpoch, writerEpoch, current);
                        if (!claim.same(observeOrdinaryActiveLocked(context, root, lock, sqliteEpoch, writerEpoch, false, current))
                                || !sourceHash.equals(sha256FileHex(sourceDb))
                                || !vaultDigest.equals(currentFreshVaultDigest(root,claim.install,keys))
                                || !active.equals(sha256Hex(readBoundedFile(new File(root, ORDINARY_ACTIVE_REHEARSAL), 8192))))
                            throw new IOException("P7_FRESH_RESTORE_SOURCE_CHANGED");
                    } catch (Exception refused) { throw new IOException("P7_FRESH_RESTORE_REVOKED", refused); }
                };
                guard.assertCurrent();
                var fault = new FaultInjector() {
                    @Override public void beforeRename(String label) throws IOException { guard.assertCurrent(); }
                };
                var material=createFreshRestoreMaterial(context,root,assets,source,sourceHash,password,input,bytes,expectedHash,decoder,guard,fault);
                var previous=material.previous;var target=material.target;String transcript=material.transcript;
                var body = new JSONObject().put("format",1).put("installation",claim.install.installationId)
                        .put("head",claim.record.recordDigest).put("auth",claim.record.inputDigest).put("resume",claim.intentDigest)
                        .put("active",active).put("sourceHash",sourceHash).put("backupHash",expectedHash).put("backupBytes",bytes)
                        .put("transcript",transcript).put("previous",previous.toJson()).put("target",target.toJson()).put("vault",vaultDigest);
                writeAtomicDurableVerified(marker, buildAuthenticatedEnvelope(keys, fault, claim.install.hmacKeyAlias,
                        claim.install.installationId, FRESH_RESTORE_STAGE, body), "p7-firstgen-restore-stage", fault);
                var staged = probeLocked(context, root, keys, FaultInjector.NONE);
                if (!FRESH_RESTORE_STAGED.equals(staged.reasonCode) || !claim.record.recordDigest.equals(staged.headRecord.recordDigest))
                    throw new IOException("P7_FRESH_RESTORE_STAGE_OUTCOME");
                return sha256Hex(readBoundedFile(marker, MAX_CONTROL_FILE_BYTES));
            }
        }
    }

    private record FreshRestoreMaterial(GenerationRegistration previous,GenerationRegistration target,String transcript) {}

    private static FreshRestoreMaterial createFreshRestoreMaterial(Context context,File root,Context assets,GenerationRegistration source,
            String sourceHash,char[] password,java.io.InputStream input,long bytes,String expectedHash,MigratedRestoreDecoder decoder,
            KanataP7BoundedDocumentInput.OwnerGuard guard,FaultInjector fault)throws Exception{
        JSONObject tables=KanataP7LegacyMigrationCatalogAsset.ordinary(context,assets).getJSONObject("expectedCounts");
        File sourceDb=generationDbFile(root,source.generationId),sourceEnv=generationEnvelopeFile(root,source.generationId);
        String previousId = "gen-" + UUID.randomUUID(), targetId = "gen-" + UUID.randomUUID();
        java.nio.file.Files.createDirectory(generationDir(root, previousId).toPath());
        java.nio.file.Files.createDirectory(generationDir(root, targetId).toPath());
        java.nio.file.Files.copy(sourceDb.toPath(), generationDbFile(root, previousId).toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS);
        java.nio.file.Files.copy(sourceEnv.toPath(), generationEnvelopeFile(root, previousId).toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS);
        byte[] kek=null, dek=null, raw=null, nextKek=null, nextDek=null, nextRaw=null, borrowed=null;
        long previousRows, targetRows; String transcript;
        try {
            System.loadLibrary("sqlcipher");
            var header = KanataKeyEnvelope.readHeader(new android.util.AtomicFile(sourceEnv));
            kek = KanataP7NativeCredentialKdf.derive(password, header.getString("salt"));
            dek = KanataKeyEnvelope.unwrap(kek, header);
            raw = KanataKeyEnvelope.rawSqlCipherKey(dek);
            try (var db = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(generationDbFile(root, previousId).getPath(),
                    raw, null, net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY
                    | net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS, (unused,error)->{}, null)) {
                verifyMigratedLiveDataset(db, source.datasetIdentity, 1);
                previousRows = restoreBusinessCount(db, tables);
            }
            var nextHeader = KanataKeyEnvelope.newHeader();
            nextKek = KanataP7NativeCredentialKdf.derive(password, nextHeader.getString("salt"));
            nextDek = KanataKeyEnvelope.create(new android.util.AtomicFile(generationEnvelopeFile(root, targetId)), nextHeader, nextKek);
            nextRaw = KanataKeyEnvelope.rawSqlCipherKey(nextDek); borrowed = nextRaw.clone();
            try (var sealed = new KanataP7RestoreSourceSeal(input, bytes, guard)) {
                transcript = decoder.decode(sealed, generationDbFile(root, targetId), borrowed);
                if (transcript == null || !transcript.matches("[a-f0-9]{64}") || !sealed.finish().matches(expectedHash, bytes))
                    throw new IOException("P7_FRESH_RESTORE_SOURCE_SEAL");
            }
            guard.assertCurrent();
            try (var db = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(generationDbFile(root, targetId).getPath(),
                    nextRaw, null, net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READWRITE
                    | net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS, (unused,error)->{}, null)) {
                try (var mode = db.rawQuery("PRAGMA journal_mode=DELETE", new Object[0])) {
                    if (!mode.moveToFirst() || !"delete".equalsIgnoreCase(mode.getString(0)) || mode.moveToNext())
                        throw new IOException("P7_FRESH_RESTORE_TARGET_JOURNAL");
                }
                verifyMigratedLiveDataset(db, source.datasetIdentity, 1);
                targetRows = restoreBusinessCount(db, tables);
            }
        } finally {
            for (byte[] secret : new byte[][]{kek,dek,raw,nextKek,nextDek,nextRaw,borrowed})
                if (secret != null) Arrays.fill(secret, (byte)0);
        }
        var previous = new GenerationRegistration(previousId, false, "generations/" + previousId, sourceHash,
                source.envelopeSha256Hex, source.schemaFingerprint, source.cipherProfile, source.kekBindingDomain,
                source.datasetIdentity, previousRows, source.tableCount);
        var target = new GenerationRegistration(targetId, false, "generations/" + targetId,
                sha256FileHex(generationDbFile(root, targetId)), sha256FileHex(generationEnvelopeFile(root, targetId)),
                source.schemaFingerprint, source.cipherProfile, source.kekBindingDomain, source.datasetIdentity, targetRows, source.tableCount);
        sealGenerationDirectory(root, previous, fault); sealGenerationDirectory(root, target, fault);
        verifyMigratedRotationDb(root, previous, password, 1); verifyMigratedRotationDb(root, target, password, 1);
        guard.assertCurrent();
        return new FreshRestoreMaterial(previous,target,transcript);
    }

    interface FreshRestoreRead {
        void read(boolean target, net.zetetic.database.sqlcipher.SQLiteDatabase db) throws Exception;
    }

    static String verifyFreshRestoreStageRehearsal(Context context, Context assets, char[] password,
            long se, long we, java.util.function.BooleanSupplier current, String expectedStage,
            FreshRestoreRead reader) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, assets);
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper() || reader == null)
            throw new IOException("P7_FRESH_RESTORE_COLD");
        File root = defaultControlRoot(context).getCanonicalFile();
        var keys = AndroidKeyStoreBackend.INSTANCE;
        try (var lock = acquireExistingControlLock(root)) {
            requireFreshRestoreFence(root, lock, se, we, current);
            var state = probeLocked(context, root, keys, FaultInjector.NONE);
            if (!FRESH_RESTORE_STAGED.equals(state.reasonCode) || state.installation == null || state.headRecord == null)
                throw new IOException("P7_FRESH_RESTORE_STATE");
            var claim = readOrdinaryResumeClaimLocked(context, root, state.installation, keys, false);
            requireFreshRestoreAuth(context, root, claim, keys, password);
            var stage = readFreshRestoreStageLocked(context, root, state.installation, state.headRecord, claim, keys);
            if (!stage.digest.equals(expectedStage)) throw new IOException("P7_FRESH_RESTORE_STAGE_PIN");
            System.loadLibrary("sqlcipher");
            for (var reg : new GenerationRegistration[]{stage.previous, stage.target}) {
                requireFreshRestoreFence(root, lock, se, we, current);
                var header = KanataKeyEnvelope.readHeader(new android.util.AtomicFile(generationEnvelopeFile(root, reg.generationId)));
                byte[] kek=null,dek=null,raw=null;
                try {
                    kek=KanataP7NativeCredentialKdf.derive(password,header.getString("salt"));
                    dek=KanataKeyEnvelope.unwrap(kek,header);raw=KanataKeyEnvelope.rawSqlCipherKey(dek);
                    try (var db = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(generationDbFile(root, reg.generationId).getPath(),
                            raw, null, net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY
                            | net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS, (unused,error)->{}, null)) {
                        verifyMigratedLiveDataset(db, reg.datasetIdentity, 1);
                        reader.read(reg == stage.target, db);
                    }
                } finally { for(byte[] secret:new byte[][]{kek,dek,raw}) if(secret!=null) Arrays.fill(secret,(byte)0); }
            }
            requireFreshRestoreFence(root, lock, se, we, current);
            if (!stage.digest.equals(readFreshRestoreStageLocked(context, root, state.installation, state.headRecord, claim, keys).digest))
                throw new IOException("P7_FRESH_RESTORE_STAGE_CHANGED");
            return stage.digest;
        }
    }

    private static final String FRESH_REPEAT_RESTORE_STAGE="ordinary-after-rotation-restore-stage.v1";
    private static final String FRESH_REPEAT_RESTORE_STAGED="P7_ORDINARY_REPEAT_RESTORE_STAGED_VETO";
    private record RepeatRestoreOrigin(OrdinaryResumeClaim claim,ControlRecord rotationBase,FreshRotationStage rotation,
            GenerationRegistration source,FreshVaultLane lane,FreshVaultRevision vault,JSONObject binding) {}
    private record RepeatRestoreStage(GenerationRegistration previous,GenerationRegistration target,String digest,JSONObject body) {}

    // Resolve the current, already finalized native rotation from signed historical
    // control material. Its chosen credential is retained; the repeat restore is
    // chat-only. In particular, never use genesis Auth or the original Vault revision.
    private static RepeatRestoreOrigin readRepeatRestoreOriginLocked(Context context,File root,
            InstallationRegistry install,ControlRecord head,KeyBackend keys)throws Exception{
        var claim=readOrdinaryResumeClaimLocked(context,root,install,keys,false);
        var base=freshRotationBaseLocked(root,install,keys);
        var original=readFreshRotationSourceLocked(context,root,install,base,claim,keys);
        var rotation=readFreshRotationStageLocked(context,root,install,base,original,keys,head);
        if(!FRESH_ROTATION_FINALIZED.equals(freshRotationReason(rotation,base,head,install)))
            throw new IOException("P7_REPEAT_RESTORE_ROTATION_STATE");
        verifyFreshRotationReceiptLocked(root,rotation,base,head,install,keys);
        verifyFreshRotationResumeLocked(root,install,rotation,head,keys);
        boolean target=DIR_TARGET.equals(head.decisionDirection);
        var reg=freshRotationChosen(rotation,head);
        var vaultFile=freshVaultCopy(root,reg);
        if(!freshVaultDigest(vaultFile).equals(target?rotation.vault.target:rotation.vault.previous))
            throw new IOException("P7_REPEAT_RESTORE_VAULT_BASE");
        var lane=new FreshVaultLane(claim,new File(root,FRESH_VAULT_SELECTED_PREFIX+head.recordDigest),vaultFile,
                freshCopyVaultScope(claim,reg,rotation.body.getJSONObject("auth"),target),FRESH_ROTATION_FINALIZED,head.recordDigest,"/"+head.recordDigest);
        String[] names=root.list();
        if(names==null)throw new IOException("P7_REPEAT_RESTORE_ROOT");
        for(String name:names)if(name.startsWith(FRESH_VAULT_SELECTED_PREFIX)&&!name.equals(lane.journal.getName()))
            throw new IOException("P7_REPEAT_RESTORE_VAULT_EPOCH");
        var vault=readFreshVaultLane(lane,keys,null);
        var binding=new JSONObject().put("format",1).put("installation",install.installationId)
                .put("head",head.recordDigest).put("rotation",rotation.digest)
                .put("rotationReceipt",sha256FileHex(new File(root,FRESH_ROTATION_VERIFIED)))
                .put("rotationResume",sha256FileHex(new File(root,FRESH_ROTATION_RESUMED)))
                .put("source",reg.generationId).put("sourceHash",sha256FileHex(generationDbFile(root,reg.generationId)))
                .put("auth",lane.scope.authRevision()).put("vault",freshVaultFrameDigest(vault.frame)).put("vaultJournal",vault.headDigest);
        return new RepeatRestoreOrigin(claim,base,rotation,reg,lane,vault,binding);
    }

    private static void requireRepeatRestoreAuth(Context context,File root,InstallationRegistry install,ControlRecord head,
            KeyBackend keys,RepeatRestoreOrigin origin,char[] password)throws Exception{
        if(DIR_TARGET.equals(head.decisionDirection))
            requireFreshRotationTargetAuth(origin.rotation,origin.rotationBase,install,keys,password);
        else requireFreshRestoreAuth(context,root,origin.claim,keys,password);
        if(origin.vault.frame!=null)
            KanataP7NativeVaultSnapshot.wipe(KanataP7NativeVaultSnapshot.open(origin.lane.scope,password,origin.vault.frame));
    }

    private static RepeatRestoreStage readRepeatRestoreStageLocked(Context context,File root,InstallationRegistry install,
            ControlRecord head,KeyBackend keys)throws Exception{
        return readRepeatRestoreStageLocked(context,root,install,head,keys,null);
    }

    private static RepeatRestoreStage readRepeatRestoreStageLocked(Context context,File root,InstallationRegistry install,
            ControlRecord head,KeyBackend keys,ControlRecord observed)throws Exception{
        var origin=readRepeatRestoreOriginLocked(context,root,install,head,keys);
        var marker=new File(root,FRESH_REPEAT_RESTORE_STAGE);
        var pin=P7CredentialFilePin.capture(marker);
        byte[] bytes=readBoundedFile(marker,MAX_CONTROL_FILE_BYTES);
        if(!pin.equals(P7CredentialFilePin.capture(marker)))throw new IOException("P7_REPEAT_RESTORE_MARKER_CHANGED");
        var body=verifyAuthenticatedEnvelopeBytes(bytes,keys,FaultInjector.NONE,install.hmacKeyAlias,install.installationId,FRESH_REPEAT_RESTORE_STAGE);
        if(body.length()!=6||!origin.binding.toString().equals(body.getJSONObject("origin").toString())
                ||!body.getString("backupHash").matches("[a-f0-9]{64}")||body.getLong("backupBytes")<=0
                ||body.getLong("backupBytes")>16L*1024*1024||!body.getString("transcript").matches("[a-f0-9]{64}"))
            throw new IOException("P7_REPEAT_RESTORE_BINDING");
        var previous=GenerationRegistration.fromJson(body.getJSONObject("previous"));
        var target=GenerationRegistration.fromJson(body.getJSONObject("target"));
        var source=origin.source;
        if(previous.absent||target.absent||previous.generationId.equals(target.generationId)
                ||source.generationId.equals(previous.generationId)||source.generationId.equals(target.generationId)
                ||!previous.dbSha256Hex.equals(origin.binding.getString("sourceHash"))
                ||!previous.envelopeSha256Hex.equals(source.envelopeSha256Hex)||previous.envelopeSha256Hex.equals(target.envelopeSha256Hex))
            throw new IOException("P7_REPEAT_RESTORE_MATERIAL");
        for(var reg:new GenerationRegistration[]{previous,target}){
            if(!reg.generationId.matches("gen-[0-9a-f-]{36}")||!reg.relativeDir.equals("generations/"+reg.generationId)
                    ||!source.datasetIdentity.equals(reg.datasetIdentity)||!source.schemaFingerprint.equals(reg.schemaFingerprint)
                    ||!source.cipherProfile.equals(reg.cipherProfile)||!source.kekBindingDomain.equals(reg.kekBindingDomain)
                    ||source.tableCount!=reg.tableCount||reg.totalBusinessRows<0)
                throw new IOException("P7_REPEAT_RESTORE_MATERIAL");
        }
        var stage=new RepeatRestoreStage(previous,target,sha256Hex(bytes),body);
        if(lstatMode(new File(root,REPEAT_RESTORE_RESUMED))!=0){
            if(observed==null||!REPEAT_RESTORE_FINALIZED.equals(repeatRestoreReason(stage,head,observed,install)))
                throw new IOException("P7_REPEAT_RESTORE_RESUME_STATE");
            verifyRepeatRestoreResumeLocked(root,install,stage,observed,keys);
            KanataP7FirstGenerationStage.verifySealedMaterial(root,DIR_TARGET.equals(observed.decisionDirection)?previous:target);
        }else{
            KanataP7FirstGenerationStage.verifySealedMaterial(root,previous);
            KanataP7FirstGenerationStage.verifySealedMaterial(root,target);
        }
        return stage;
    }

    // Signed rehearsal only: materialize a second real restore after completed
    // password rotation, freeze the chosen native credential and current vault,
    // and durably veto writers. Decisions use a separate signed native protocol.
    static String stageRepeatRestoreAfterRotation(Context context,Context assets,char[] password,long se,long we,
            java.util.function.BooleanSupplier current,java.io.InputStream ownedBackup,long bytes,String expectedHash,
            MigratedRestoreDecoder decoder,String expectedHead,String expectedVault)throws Exception{
        if(ownedBackup==null)throw new IOException("P7_REPEAT_RESTORE_SOURCE");
        try(var input=new java.io.FilterInputStream(ownedBackup){
            private boolean closed;
            @Override public void close()throws IOException{if(!closed){closed=true;super.close();}}
        }){
            KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
            if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper()||decoder==null||bytes<=0
                    ||bytes>16L*1024*1024||expectedHash==null||!expectedHash.matches("[a-f0-9]{64}"))
                throw new IOException("P7_REPEAT_RESTORE_SOURCE");
            var root=defaultControlRoot(context).getCanonicalFile();var keys=AndroidKeyStoreBackend.INSTANCE;
            try(var lock=acquireExistingControlLock(root)){
                requireFreshRestoreFence(root,lock,se,we,current);
                var state=probeLocked(context,root,keys,FaultInjector.NONE);
                if(!state.blocked||!FRESH_ROTATION_FINALIZED.equals(state.reasonCode)||state.headRecord==null||state.installation==null
                        ||!expectedHead.equals(state.headRecord.recordDigest))throw new IOException("P7_REPEAT_RESTORE_STATE");
                var origin=readRepeatRestoreOriginLocked(context,root,state.installation,state.headRecord,keys);
                if(!expectedVault.equals(origin.binding.getString("vault")))throw new IOException("P7_REPEAT_RESTORE_VAULT_PIN");
                requireRepeatRestoreAuth(context,root,state.installation,state.headRecord,keys,origin,password);
                var marker=new File(root,FRESH_REPEAT_RESTORE_STAGE);
                if(lstatMode(marker)!=0)throw new IOException("P7_REPEAT_RESTORE_EXISTS");
                var guard=(KanataP7BoundedDocumentInput.OwnerGuard)()->{
                    try{
                        requireFreshRestoreFence(root,lock,se,we,current);
                        var now=probeLocked(context,root,keys,FaultInjector.NONE);
                        if(!FRESH_ROTATION_FINALIZED.equals(now.reasonCode)||now.headRecord==null
                                ||!expectedHead.equals(now.headRecord.recordDigest)||lstatMode(marker)!=0
                                ||!origin.binding.toString().equals(readRepeatRestoreOriginLocked(context,root,state.installation,now.headRecord,keys).binding.toString()))
                            throw new IOException("P7_REPEAT_RESTORE_SOURCE_CHANGED");
                    }catch(Exception refused){throw new IOException("P7_REPEAT_RESTORE_REVOKED",refused);}
                };
                var fault=new FaultInjector(){@Override public void beforeRename(String label)throws IOException{guard.assertCurrent();}};
                guard.assertCurrent();
                var material=createFreshRestoreMaterial(context,root,assets,origin.source,origin.binding.getString("sourceHash"),
                        password,input,bytes,expectedHash,decoder,guard,fault);
                guard.assertCurrent();
                var body=new JSONObject().put("origin",origin.binding).put("backupHash",expectedHash).put("backupBytes",bytes)
                        .put("transcript",material.transcript).put("previous",material.previous.toJson()).put("target",material.target.toJson());
                writeAtomicDurableVerified(marker,buildAuthenticatedEnvelope(keys,fault,state.installation.hmacKeyAlias,
                        state.installation.installationId,FRESH_REPEAT_RESTORE_STAGE,body),"p7-repeat-restore-stage",fault);
                var after=probeLocked(context,root,keys,FaultInjector.NONE);
                if(!FRESH_REPEAT_RESTORE_STAGED.equals(after.reasonCode)||after.headRecord==null
                        ||!expectedHead.equals(after.headRecord.recordDigest))throw new IOException("P7_REPEAT_RESTORE_OUTCOME");
                return sha256Hex(readBoundedFile(marker,MAX_CONTROL_FILE_BYTES));
            }
        }
    }

    static String verifyRepeatRestoreStageAfterRotation(Context context,Context assets,char[] password,long se,long we,
            java.util.function.BooleanSupplier current,String expectedHead,String expectedStage,FreshRestoreRead reader,
            FreshVaultRead vaultReader)throws Exception{
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper()||reader==null||vaultReader==null)
            throw new IOException("P7_REPEAT_RESTORE_COLD");
        var root=defaultControlRoot(context).getCanonicalFile();var keys=AndroidKeyStoreBackend.INSTANCE;
        try(var lock=acquireExistingControlLock(root)){
            requireFreshRestoreFence(root,lock,se,we,current);
            var state=probeLocked(context,root,keys,FaultInjector.NONE);
            if(!FRESH_REPEAT_RESTORE_STAGED.equals(state.reasonCode)||state.headRecord==null||state.installation==null
                    ||!expectedHead.equals(state.headRecord.recordDigest))throw new IOException("P7_REPEAT_RESTORE_STATE");
            var origin=readRepeatRestoreOriginLocked(context,root,state.installation,state.headRecord,keys);
            requireRepeatRestoreAuth(context,root,state.installation,state.headRecord,keys,origin,password);
            var stage=readRepeatRestoreStageLocked(context,root,state.installation,state.headRecord,keys);
            if(!expectedStage.equals(stage.digest))throw new IOException("P7_REPEAT_RESTORE_STAGE_PIN");
            System.loadLibrary("sqlcipher");
            for(var reg:new GenerationRegistration[]{stage.previous,stage.target}){
                requireFreshRestoreFence(root,lock,se,we,current);
                var header=KanataKeyEnvelope.readHeader(new android.util.AtomicFile(generationEnvelopeFile(root,reg.generationId)));
                byte[] kek=null,dek=null,raw=null;
                try{
                    kek=KanataP7NativeCredentialKdf.derive(password,header.getString("salt"));
                    dek=KanataKeyEnvelope.unwrap(kek,header);raw=KanataKeyEnvelope.rawSqlCipherKey(dek);
                    try(var db=net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(generationDbFile(root,reg.generationId).getPath(),
                            raw,null,net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY
                            |net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS,(unused,error)->{},null)){
                        verifyMigratedLiveDataset(db,reg.datasetIdentity,1);reader.read(reg==stage.target,db);
                    }
                }finally{for(byte[] secret:new byte[][]{kek,dek,raw})if(secret!=null)Arrays.fill(secret,(byte)0);}
            }
            byte[] plain=openFreshVaultLane(origin.lane,keys,password);
            try{if(plain==null)throw new IOException("P7_REPEAT_RESTORE_VAULT_MISSING");vaultReader.read(plain);}
            finally{KanataP7NativeVaultSnapshot.wipe(plain);}
            requireFreshRestoreFence(root,lock,se,we,current);
            if(!stage.digest.equals(readRepeatRestoreStageLocked(context,root,state.installation,state.headRecord,keys).digest))
                throw new IOException("P7_REPEAT_RESTORE_STAGE_CHANGED");
            return stage.digest;
        }
    }

    private static ControlRecord repeatRestoreBaseLocked(File root,InstallationRegistry install,KeyBackend keys)throws Exception{
        var marker=new File(root,FRESH_REPEAT_RESTORE_STAGE);
        var pin=P7CredentialFilePin.capture(marker);
        var body=verifyAuthenticatedEnvelopeBytes(readBoundedFile(marker,MAX_CONTROL_FILE_BYTES),keys,FaultInjector.NONE,
                install.hmacKeyAlias,install.installationId,FRESH_REPEAT_RESTORE_STAGE);
        if(!pin.equals(P7CredentialFilePin.capture(marker))||body.length()!=6)
            throw new IOException("P7_REPEAT_RESTORE_MARKER_CHANGED");
        return readImmutableRestorePredecessor(root,install,keys,body.getJSONObject("origin").getString("head"));
    }

    private static final String REPEAT_RESTORE_KIND = "ordinary-repeat-portable-restore-rehearsal";
    private static final String REPEAT_RESTORE_SCOPE = "p7-repeat-portable-restore-v1";
    private static final String REPEAT_RESTORE_OWNER = "native-ordinary-repeat-restore";
    private static final String REPEAT_RESTORE_PREPARED = "P7_ORDINARY_REPEAT_RESTORE_PREPARED_VETO";
    private static final String REPEAT_RESTORE_DECIDED = "P7_ORDINARY_REPEAT_RESTORE_DECIDED_VETO";
    private static final String REPEAT_RESTORE_FINALIZED = "P7_ORDINARY_REPEAT_RESTORE_FINALIZED_VETO";
    private static final String REPEAT_RESTORE_VERIFIED = "ordinary-after-rotation-restore-verified.v1";
    private static final List<String> REPEAT_RESTORE_PARTICIPANTS = List.of("kanata-sqlite");

    private static String repeatRestoreTxn(RepeatRestoreStage stage) { return "txn-repeat-restore-" + stage.digest.substring(0,32); }

    private static String repeatRestoreReason(RepeatRestoreStage stage, ControlRecord original,
            ControlRecord head, InstallationRegistry install) throws Exception {
        if (original.recordDigest.equals(head.recordDigest)) return FRESH_REPEAT_RESTORE_STAGED;
        String txn = repeatRestoreTxn(stage);
        if (!REPEAT_RESTORE_KIND.equals(head.kind) || !REPEAT_RESTORE_SCOPE.equals(head.scope)
                || !REPEAT_RESTORE_OWNER.equals(head.ownerId) || !txn.equals(head.txnId)
                || head.epoch != original.epoch + 1 || head.protocolVersion != PROTOCOL_VERSION
                || !install.installationId.equals(head.installationId) || head.abortOnly
                || !head.participants.equals(REPEAT_RESTORE_PARTICIPANTS) || !head.inputDigest.equals(stage.digest)
                || !head.payloadId.isEmpty() || !sameGenerationRegistration(head.previousGeneration, stage.previous)
                || !head.cleanupPendingParticipants.isEmpty() || !head.cleanupCompletedParticipants.isEmpty())
            throw new IOException("P7_REPEAT_RESTORE_HEAD_BINDING");
        if (head.sequence == original.sequence + 1 && STATE_GATE.equals(head.state)
                && DIR_NONE.equals(head.decisionDirection) && head.preparedDigest.isEmpty()
                && head.targetGeneration == null && original.activeGenerationId.equals(head.activeGenerationId))
            return FRESH_REPEAT_RESTORE_STAGED;
        String prepared = computePreparedDigest(install.installationId, txn, false, stage.digest,
                REPEAT_RESTORE_SCOPE, REPEAT_RESTORE_PARTICIPANTS, stage.previous, stage.target);
        if (!prepared.equals(head.preparedDigest) || !sameGenerationRegistration(head.targetGeneration, stage.target))
            throw new IOException("P7_REPEAT_RESTORE_HEAD_BINDING");
        if (head.sequence == original.sequence + 2 && STATE_PREPARED.equals(head.state)
                && DIR_NONE.equals(head.decisionDirection) && original.activeGenerationId.equals(head.activeGenerationId))
            return REPEAT_RESTORE_PREPARED;
        if ((DIR_TARGET.equals(head.decisionDirection) && stage.target.generationId.equals(head.activeGenerationId))
                || (DIR_PREVIOUS.equals(head.decisionDirection) && stage.previous.generationId.equals(head.activeGenerationId))) {
            if (head.sequence == original.sequence + 3 && STATE_DECISION.equals(head.state)) return REPEAT_RESTORE_DECIDED;
            if (head.sequence == original.sequence + 4 && STATE_FINALIZED.equals(head.state)) return REPEAT_RESTORE_FINALIZED;
        }
        throw new IOException("P7_REPEAT_RESTORE_HEAD_BINDING");
    }

    private static GenerationRegistration repeatRestoreChosen(RepeatRestoreStage stage, ControlRecord head) throws Exception {
        if (DIR_TARGET.equals(head.decisionDirection)) return stage.target;
        if (DIR_PREVIOUS.equals(head.decisionDirection)) return stage.previous;
        throw new IOException("P7_REPEAT_RESTORE_DIRECTION");
    }

    private static JSONObject repeatRestoreReceipt(RepeatRestoreStage stage, ControlRecord decision) throws Exception {
        if (!STATE_DECISION.equals(decision.state)) throw new IOException("P7_REPEAT_RESTORE_DECISION_REQUIRED");
        var selected = repeatRestoreChosen(stage, decision);
        return new JSONObject().put("format",1).put("installation",decision.installationId)
                .put("decision",decision.recordDigest).put("stage",stage.digest).put("prepared",decision.preparedDigest)
                .put("direction",decision.decisionDirection).put("generation",selected.generationId)
                .put("db",selected.dbSha256Hex).put("envelope",selected.envelopeSha256Hex).put("vault",stage.body.getJSONObject("origin").getString("vault"))
                .put("origin",stage.body.getJSONObject("origin"));
    }

    private static void verifyRepeatRestoreReceiptLocked(File root, RepeatRestoreStage stage, ControlRecord original,
            ControlRecord head, InstallationRegistry install, KeyBackend keys) throws Exception {
        var file = new File(root,REPEAT_RESTORE_VERIFIED);
        P7CredentialFilePin.capture(file);
        var verified = verifyAuthenticatedEnvelopeBytes(readBoundedFile(file,4096),keys,FaultInjector.NONE,
                install.hmacKeyAlias,install.installationId,REPEAT_RESTORE_VERIFIED);
        var decided = readImmutableRestorePredecessor(root,install,keys,verified.getString("decision"));
        if (!REPEAT_RESTORE_DECIDED.equals(repeatRestoreReason(stage,original,decided,install))
                || (!STATE_DECISION.equals(head.state) && !STATE_FINALIZED.equals(head.state))
                || (STATE_DECISION.equals(head.state) && !decided.recordDigest.equals(head.recordDigest))
                || (STATE_FINALIZED.equals(head.state) && decided.sequence + 1 != head.sequence)
                || !decided.txnId.equals(head.txnId) || !decided.preparedDigest.equals(head.preparedDigest)
                || !decided.decisionDirection.equals(head.decisionDirection) || !decided.activeGenerationId.equals(head.activeGenerationId)
                || !repeatRestoreReceipt(stage,decided).toString().equals(verified.toString()))
            throw new IOException("P7_REPEAT_RESTORE_RECEIPT_BINDING");
    }

    private static ControlRecord publishRepeatRestoreStateLocked(Context context, File root, StableControlLock lock,
            InstallationRegistry install, ControlRecord base, RepeatRestoreStage stage, ControlRecord before, String nextState,
            String direction, LockedWork<Void> fence) throws Exception {
        var keys = AndroidKeyStoreBackend.INSTANCE;
        fence.run();
        boolean gate=STATE_GATE.equals(nextState);
        if (STATE_FINALIZED.equals(nextState)) {
            if (!STATE_DECISION.equals(before.state) || !before.decisionDirection.equals(direction))
                throw new IOException("P7_REPEAT_RESTORE_DIRECTION");
            verifyRepeatRestoreReceiptLocked(root,stage,base,before,install,keys);
        }
        validateLegalEdge(before,nextState,direction,false,before.preparedDigest,stage.previous,gate?null:stage.target);
        String txn=repeatRestoreTxn(stage);
        String digest=gate?"":computePreparedDigest(install.installationId,txn,false,stage.digest,REPEAT_RESTORE_SCOPE,
                REPEAT_RESTORE_PARTICIPANTS,stage.previous,stage.target);
        var next=new ControlRecord(PROTOCOL_VERSION,install.installationId,before.sequence+1,txn,REPEAT_RESTORE_KIND,
                REPEAT_RESTORE_SCOPE,REPEAT_RESTORE_PARTICIPANTS,REPEAT_RESTORE_OWNER,base.epoch+1,
                nextState,direction,false,digest,stage.previous,gate?null:stage.target,
                DIR_TARGET.equals(direction)?stage.target.generationId:DIR_PREVIOUS.equals(direction)?stage.previous.generationId:base.activeGenerationId,
                stage.digest,"","ordinary-repeat-rehearsal-restore",System.currentTimeMillis(),"");
        String expectedReason=repeatRestoreReason(stage,base,next,install);
        var fault=new FaultInjector(){
            @Override public void beforeRename(String label)throws IOException{
                if(!"record".equals(label)&&!"head".equals(label))return;
                try{
                    fence.run();
                    var state=probeLocked(context,root,keys,FaultInjector.NONE);
                    if(state.headRecord==null || !before.recordDigest.equals(state.headRecord.recordDigest)
                            || !stage.digest.equals(readRepeatRestoreStageLocked(context,root,install,base,keys).digest))
                        throw new IOException("P7_REPEAT_RESTORE_CAS_CHANGED");
                }catch(Exception refused){throw new IOException("P7_REPEAT_RESTORE_CAS_CHANGED",refused);}
            }
        };
        String stored=persistImmutableRecordLocked(root,keys,fault,install.hmacKeyAlias,install.installationId,next);
        persistAuthoritativeHeadLocked(root,keys,fault,install.hmacKeyAlias,next,stored);
        var after=probeLocked(context,root,keys,FaultInjector.NONE);
        if(!after.blocked||after.headRecord==null||!stored.equals(after.headRecord.recordDigest)||!expectedReason.equals(after.reasonCode))
            throw new IOException("P7_REPEAT_RESTORE_CAS_OUTCOME");
        return after.headRecord;
    }

    static ControlRecord advanceRepeatRestoreRehearsal(Context context, Context assets, char[] password, long se, long we,
            java.util.function.BooleanSupplier current, String expectedHead, String expectedStage,
            FreshRestorePhase phase, FreshRestoreRead reader,FreshVaultRead vaultReader) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper() || phase==null || expectedHead==null
                || expectedStage==null || (phase==FreshRestorePhase.READ_FINALIZED)!=(reader!=null)
                || (phase==FreshRestorePhase.READ_FINALIZED)!=(vaultReader!=null))
            throw new IOException("P7_REPEAT_RESTORE_PHASE");
        File root=defaultControlRoot(context).getCanonicalFile();
        var keys=AndroidKeyStoreBackend.INSTANCE;
        try(var lock=acquireExistingControlLock(root)){
            requireFreshRestoreFence(root,lock,se,we,current);
            var state=probeLocked(context,root,keys,FaultInjector.NONE);
            if(!state.blocked||state.installation==null||state.headRecord==null||!expectedHead.equals(state.headRecord.recordDigest)
                    || !List.of(FRESH_REPEAT_RESTORE_STAGED,REPEAT_RESTORE_PREPARED,REPEAT_RESTORE_DECIDED,REPEAT_RESTORE_FINALIZED).contains(state.reasonCode))
                throw new IOException("P7_REPEAT_RESTORE_STATE");
            var install=state.installation;
            var base=repeatRestoreBaseLocked(root,install,keys);
            var origin=readRepeatRestoreOriginLocked(context,root,install,base,keys);
            requireRepeatRestoreAuth(context,root,install,base,keys,origin,password);
            var stage=readRepeatRestoreStageLocked(context,root,install,base,keys);
            if(!stage.digest.equals(expectedStage))throw new IOException("P7_REPEAT_RESTORE_STAGE_PIN");
            LockedWork<Void> fence=()->{
                requireFreshRestoreFence(root,lock,se,we,current);
                if(!base.recordDigest.equals(repeatRestoreBaseLocked(root,install,keys).recordDigest)
                        ||!stage.digest.equals(readRepeatRestoreStageLocked(context,root,install,base,keys).digest))
                    throw new IOException("P7_REPEAT_RESTORE_FENCE");
                return null;
            };
            var head=state.headRecord;
            System.loadLibrary("sqlcipher");
            if(phase==FreshRestorePhase.PREPARE){
                if(!FRESH_REPEAT_RESTORE_STAGED.equals(state.reasonCode))throw new IOException("P7_REPEAT_RESTORE_PREPARE_STATE");
                verifyMigratedRotationDb(root,stage.previous,password,1);verifyMigratedRotationDb(root,stage.target,password,1);
                if(base.recordDigest.equals(head.recordDigest))
                    head=publishRepeatRestoreStateLocked(context,root,lock,install,base,stage,head,STATE_GATE,DIR_NONE,fence);
                if(!STATE_GATE.equals(head.state))throw new IOException("P7_REPEAT_RESTORE_PREPARE_STATE");
                return publishRepeatRestoreStateLocked(context,root,lock,install,base,stage,head,STATE_PREPARED,DIR_NONE,fence);
            }
            if(phase==FreshRestorePhase.DECIDE_TARGET || phase==FreshRestorePhase.DECIDE_PREVIOUS){
                if(!REPEAT_RESTORE_PREPARED.equals(state.reasonCode))throw new IOException("P7_REPEAT_RESTORE_PREPARED_REQUIRED");
                boolean target=phase==FreshRestorePhase.DECIDE_TARGET;
                verifyMigratedRotationDb(root,target?stage.target:stage.previous,password,1);
                return publishRepeatRestoreStateLocked(context,root,lock,install,base,stage,head,STATE_DECISION,target?DIR_TARGET:DIR_PREVIOUS,fence);
            }
            if(phase==FreshRestorePhase.READ_FINALIZED){
                if(!REPEAT_RESTORE_FINALIZED.equals(state.reasonCode))throw new IOException("P7_REPEAT_RESTORE_FINALIZED_REQUIRED");
                verifyRepeatRestoreReceiptLocked(root,stage,base,head,install,keys);
                var reg=repeatRestoreChosen(stage,head);
                var header=KanataKeyEnvelope.readHeader(new android.util.AtomicFile(generationEnvelopeFile(root,reg.generationId)));
                byte[] kek=null,dek=null,raw=null;
                try{
                    kek=KanataP7NativeCredentialKdf.derive(password,header.getString("salt"));
                    dek=KanataKeyEnvelope.unwrap(kek,header);raw=KanataKeyEnvelope.rawSqlCipherKey(dek);
                    try(var db=net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(generationDbFile(root,reg.generationId).getPath(),
                            raw,null,net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY
                            |net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS,(unused,error)->{},null)){
                        verifyMigratedLiveDataset(db,reg.datasetIdentity,1);
                        reader.read(DIR_TARGET.equals(head.decisionDirection),db);
                    }
                }finally{for(byte[] secret:new byte[][]{kek,dek,raw})if(secret!=null)Arrays.fill(secret,(byte)0);}
                byte[] plain=openFreshVaultLane(origin.lane,keys,password);
                try{if(plain==null)throw new IOException("P7_REPEAT_RESTORE_VAULT_MISSING");vaultReader.read(plain);}
                finally{KanataP7NativeVaultSnapshot.wipe(plain);}
                fence.run();
                return head;
            }
            if(!REPEAT_RESTORE_DECIDED.equals(state.reasonCode))throw new IOException("P7_REPEAT_RESTORE_DECIDED_REQUIRED");
            var chosen=repeatRestoreChosen(stage,head);
            verifyMigratedRotationDb(root,chosen,password,1);
            var receipt=new File(root,REPEAT_RESTORE_VERIFIED);
            if(phase==FreshRestorePhase.FINALIZE){
                verifyRepeatRestoreReceiptLocked(root,stage,base,head,install,keys);
                return publishRepeatRestoreStateLocked(context,root,lock,install,base,stage,head,STATE_FINALIZED,head.decisionDirection,fence);
            }
            if(phase!=FreshRestorePhase.VERIFY)throw new IOException("P7_REPEAT_RESTORE_PHASE");
            fence.run();
            if(lstatMode(receipt)==0){
                final var decisionHead=head;
                var fault=new FaultInjector(){
                    @Override public void beforeRename(String label)throws IOException{
                        try{
                            fence.run();var now=probeLocked(context,root,keys,FaultInjector.NONE);
                            if(now.headRecord==null||!decisionHead.recordDigest.equals(now.headRecord.recordDigest)||lstatMode(receipt)!=0)
                                throw new IOException("P7_REPEAT_RESTORE_RECEIPT_CHANGED");
                        }catch(Exception e){throw new IOException("P7_REPEAT_RESTORE_RECEIPT_CHANGED",e);}
                    }
                };
                writeAtomicDurableVerified(receipt,buildAuthenticatedEnvelope(keys,fault,install.hmacKeyAlias,
                        install.installationId,REPEAT_RESTORE_VERIFIED,repeatRestoreReceipt(stage,head)),
                        "p7-repeat-restore-verified",fault);
            }
            verifyRepeatRestoreReceiptLocked(root,stage,base,head,install,keys);
            return head;
        }
    }

    private static final String REPEAT_RESTORE_RESUMED="ordinary-after-rotation-restore-resumed.v1";

    private static JSONObject repeatRestoreResumeBody(File root,RepeatRestoreStage stage,ControlRecord head)throws Exception{
        var selected=repeatRestoreChosen(stage,head);
        var db=P7CredentialFilePin.capture(generationDbFile(root,selected.generationId));
        var env=P7CredentialFilePin.capture(generationEnvelopeFile(root,selected.generationId));
        return new JSONObject().put("format",1).put("installation",head.installationId).put("head",head.recordDigest)
                .put("stage",stage.digest).put("direction",head.decisionDirection).put("generation",selected.generationId)
                .put("envelope",selected.envelopeSha256Hex).put("dbDevice",db.device).put("dbInode",db.inode)
                .put("envDevice",env.device).put("envInode",env.inode)
                .put("receipt",sha256Hex(readBoundedFile(new File(root,REPEAT_RESTORE_VERIFIED),4096)))
                .put("origin",stage.body.getJSONObject("origin"));
    }

    private static void verifyRepeatRestoreResumeLocked(File root,InstallationRegistry install,RepeatRestoreStage stage,
            ControlRecord head,KeyBackend keys)throws Exception{
        verifyOrdinaryActiveImmutableMaterial(root,repeatRestoreChosen(stage,head));
        var marker=new File(root,REPEAT_RESTORE_RESUMED);P7CredentialFilePin.capture(marker);
        var body=verifyAuthenticatedEnvelopeBytes(readBoundedFile(marker,4096),keys,FaultInjector.NONE,install.hmacKeyAlias,
                install.installationId,REPEAT_RESTORE_RESUMED);
        if(!repeatRestoreResumeBody(root,stage,head).toString().equals(body.toString()))
            throw new IOException("P7_REPEAT_RESTORE_RESUME_BINDING");
    }

    static FreshRestoredConversationSession openRepeatRestoredConversationSession(Context context,Context assets,
            char[] password,long se,long we,java.util.function.BooleanSupplier foreground,String expectedHead,String expectedStage)throws Exception{
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper()||foreground==null||expectedHead==null)
            throw new IOException("P7_REPEAT_RESTORE_COMMAND");
        File root=defaultControlRoot(context).getCanonicalFile();var keys=AndroidKeyStoreBackend.INSTANCE;
        byte[] kek=null,dek=null,raw=null;boolean transferred=false;
        try(var lock=acquireExistingControlLock(root)){
            requireFreshRestoreFence(root,lock,se,we,foreground);
            var state=probeLocked(context,root,keys,FaultInjector.NONE);
            if(!state.blocked||!REPEAT_RESTORE_FINALIZED.equals(state.reasonCode)||state.headRecord==null||state.installation==null
                    ||(expectedHead!=null&&!expectedHead.equals(state.headRecord.recordDigest)))throw new IOException("P7_REPEAT_RESTORE_COMMAND_STATE");
            var head=state.headRecord;var install=state.installation;
            var base=repeatRestoreBaseLocked(root,install,keys);
            var origin=readRepeatRestoreOriginLocked(context,root,install,base,keys);
            var stage=readRepeatRestoreStageLocked(context,root,install,base,keys,head);
            if(expectedStage==null||!stage.digest.equals(expectedStage))throw new IOException("P7_REPEAT_RESTORE_STAGE_PIN");
            verifyRepeatRestoreReceiptLocked(root,stage,base,head,install,keys);
            requireRepeatRestoreAuth(context,root,install,base,keys,origin,password);
            var claim=origin.claim;
            var reg=repeatRestoreChosen(stage,head);
            var file=generationDbFile(root,reg.generationId);var env=generationEnvelopeFile(root,reg.generationId);
            var header=KanataKeyEnvelope.readHeader(new android.util.AtomicFile(env));
            kek=KanataP7NativeCredentialKdf.derive(password,header.getString("salt"));dek=KanataKeyEnvelope.unwrap(kek,header);
            raw=KanataKeyEnvelope.rawSqlCipherKey(dek);System.loadLibrary("sqlcipher");
            try(var db=net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(file.getPath(),raw,null,
                    net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY|net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS,(unused,error)->{},null)){
                if(!db.isReadOnly())throw new IOException("P7_REPEAT_RESTORE_DB");
                verifyMigratedLiveDataset(db,reg.datasetIdentity,1);
            }
            var marker=new File(root,REPEAT_RESTORE_RESUMED);
            if(lstatMode(marker)==0){
                var body=repeatRestoreResumeBody(root,stage,head);
                var fault=new FaultInjector(){
                    @Override public void beforeRename(String label)throws IOException{
                        try{requireFreshRestoreFence(root,lock,se,we,foreground);var again=probeLocked(context,root,keys,FaultInjector.NONE);
                            if(!REPEAT_RESTORE_FINALIZED.equals(again.reasonCode)||again.headRecord==null
                                    ||!head.recordDigest.equals(again.headRecord.recordDigest)||lstatMode(marker)!=0
                                    ||!body.toString().equals(repeatRestoreResumeBody(root,stage,head).toString()))
                                throw new IOException("P7_REPEAT_RESTORE_RESUME_CHANGED");
                            KanataP7FirstGenerationStage.verifySealedMaterial(root,reg);
                        }catch(Exception refused){throw new IOException("P7_REPEAT_RESTORE_RESUME_CHANGED",refused);}
                    }
                };
                writeAtomicDurableVerified(marker,buildAuthenticatedEnvelope(keys,fault,install.hmacKeyAlias,
                        install.installationId,REPEAT_RESTORE_RESUMED,body),"p7-repeat-restore-resumed",fault);
            }
            verifyRepeatRestoreResumeLocked(root,install,stage,head,keys);
            var resumed=probeLocked(context,root,keys,FaultInjector.NONE);
            var vaultLane=repeatVaultLaneLocked(context,root,resumed,keys,password,false);
            var vaultRevision=readFreshVaultLane(vaultLane,keys,null);
            KanataP7NativeVaultSnapshot.wipe(KanataP7NativeVaultSnapshot.open(vaultLane.scope,password,vaultRevision.frame));
            String vaultDigest=freshVaultFrameDigest(vaultRevision.frame);
            var pinned=new java.util.LinkedHashMap<File,String>();
            for(String name:new String[]{HEAD_FILE_NAME,INSTALLATION_FILE_NAME,FRESH_REPEAT_RESTORE_STAGE,
                    REPEAT_RESTORE_VERIFIED,REPEAT_RESTORE_RESUMED,FRESH_ROTATION_STAGE,FRESH_ROTATION_VERIFIED,
                    FRESH_ROTATION_RESUMED,ORDINARY_ACTIVE_REHEARSAL,ORDINARY_WRITER_PREPARATION,ORDINARY_RESUME_INTENT_FILE}){
                var f=new File(root,name);pinned.put(f,sha256FileHex(f));
            }
            var other=DIR_TARGET.equals(head.decisionDirection)?stage.previous:stage.target;
            var materials=new java.util.ArrayList<>(List.of(claim.record.previousGeneration,origin.rotation.previous,
                    origin.rotation.target,other,reg));
            var prior=readFreshRotationSourceLocked(context,root,install,origin.rotationBase,claim,keys);
            if(prior.restored!=null){
                for(String name:new String[]{FRESH_RESTORE_STAGE,FRESH_RESTORE_VERIFIED,FRESH_RESTORE_RESUMED}){
                    var f=new File(root,name);pinned.put(f,sha256FileHex(f));
                }
                materials.add(prior.restored.previous);materials.add(prior.restored.target);
            }
            for(var material:materials){
                for(var f:new File[]{generationEnvelopeFile(root,material.generationId),generationManifestFile(root,material.generationId)})
                    pinned.put(f,sha256FileHex(f));
                if(!reg.generationId.equals(material.generationId)){var f=generationDbFile(root,material.generationId);pinned.put(f,sha256FileHex(f));}
            }
            var auth=new File(generationDir(root,claim.record.activeGenerationId),ORDINARY_REHEARSAL_AUTH_FILE);pinned.put(auth,sha256FileHex(auth));
            var vaultBase=origin.lane.baseFile;pinned.put(vaultBase,sha256FileHex(vaultBase));
            if(lstatMode(origin.lane.journal)!=0){
                File[] entries=origin.lane.journal.listFiles();
                if(entries==null)throw new IOException("P7_REPEAT_RESTORE_VAULT_DIRECTORY");
                for(File entry:entries){P7CredentialFilePin.capture(entry);pinned.put(entry,sha256FileHex(entry));}
            }
            var dbPin=P7CredentialFilePin.capture(file);JSONObject catalog;
            try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
            }
            requireFreshRestoreFence(root,lock,se,we,foreground);
            var admitted=probeLocked(context,root,keys,FaultInjector.NONE);
            if(!REPEAT_RESTORE_FINALIZED.equals(admitted.reasonCode)||admitted.headRecord==null||!head.recordDigest.equals(admitted.headRecord.recordDigest))
                throw new IOException("P7_REPEAT_RESTORE_COMMAND_OUTCOME");
            var session=new FreshRestoredConversationSession(context,root,head,reg,lock,se,we,foreground,raw,catalog,pinned,dbPin,REPEAT_RESTORE_FINALIZED);
            session.repeatVaultRevision=vaultDigest;
            transferred=true;return session;
        }finally{for(byte[] secret:new byte[][]{kek,dek})if(secret!=null)Arrays.fill(secret,(byte)0);if(!transferred&&raw!=null)Arrays.fill(raw,(byte)0);}
    }

    static void readRepeatRestoredVaultRehearsal(Context context,Context assets,char[] password,long se,long we,
            java.util.function.BooleanSupplier current,String expectedHead,String expectedStage,FreshVaultRead reader)throws Exception{
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper()||reader==null||expectedHead==null||expectedStage==null)
            throw new IOException("P7_REPEAT_RESTORE_VAULT_STATE");
        var root=defaultControlRoot(context).getCanonicalFile();var keys=AndroidKeyStoreBackend.INSTANCE;
        try(var lock=acquireExistingControlLock(root)){
            requireFreshRestoreFence(root,lock,se,we,current);
            var state=probeLocked(context,root,keys,FaultInjector.NONE);
            if(!REPEAT_RESTORE_FINALIZED.equals(state.reasonCode)||state.headRecord==null||state.installation==null
                    ||!expectedHead.equals(state.headRecord.recordDigest)||lstatMode(new File(root,REPEAT_RESTORE_RESUMED))==0)
                throw new IOException("P7_REPEAT_RESTORE_VAULT_STATE");
            var base=repeatRestoreBaseLocked(root,state.installation,keys);
            var origin=readRepeatRestoreOriginLocked(context,root,state.installation,base,keys);
            var stage=readRepeatRestoreStageLocked(context,root,state.installation,base,keys,state.headRecord);
            if(!expectedStage.equals(stage.digest))throw new IOException("P7_REPEAT_RESTORE_STAGE_PIN");
            requireRepeatRestoreAuth(context,root,state.installation,base,keys,origin,password);
            byte[] plain=openFreshVaultLane(repeatVaultLaneLocked(context,root,state,keys,password,false),keys,password);
            try{if(plain==null)throw new IOException("P7_REPEAT_RESTORE_VAULT_MISSING");reader.read(plain);}
            finally{KanataP7NativeVaultSnapshot.wipe(plain);}
            requireFreshRestoreFence(root,lock,se,we,current);
            var after=probeLocked(context,root,keys,FaultInjector.NONE);
            if(!REPEAT_RESTORE_FINALIZED.equals(after.reasonCode)||after.headRecord==null||!expectedHead.equals(after.headRecord.recordDigest))
                throw new IOException("P7_REPEAT_RESTORE_VAULT_CHANGED");
        }
    }

    private static final String FRESH_RESTORE_KIND = "ordinary-firstgen-portable-restore-rehearsal";
    private static final String FRESH_RESTORE_SCOPE = "p7-firstgen-portable-restore-v1";
    private static final String FRESH_RESTORE_OWNER = "native-ordinary-firstgen-restore";
    private static final String FRESH_RESTORE_PREPARED = "P7_ORDINARY_FIRSTGEN_RESTORE_PREPARED_VETO";
    private static final String FRESH_RESTORE_DECIDED = "P7_ORDINARY_FIRSTGEN_RESTORE_DECIDED_VETO";
    private static final String FRESH_RESTORE_FINALIZED = "P7_ORDINARY_FIRSTGEN_RESTORE_FINALIZED_VETO";
    private static final String FRESH_RESTORE_VERIFIED = "ordinary-firstgen-restore-verified.v1";
    private static final List<String> FRESH_RESTORE_PARTICIPANTS = List.of("kanata-sqlite");

    private static String freshRestoreTxn(FreshRestoreStage stage) { return "txn-firstgen-restore-" + stage.digest.substring(0,32); }

    private static String freshRestoreReason(FreshRestoreStage stage, ControlRecord original,
            ControlRecord head, InstallationRegistry install) throws Exception {
        if (original.recordDigest.equals(head.recordDigest)) return FRESH_RESTORE_STAGED;
        String txn = freshRestoreTxn(stage);
        if (!FRESH_RESTORE_KIND.equals(head.kind) || !FRESH_RESTORE_SCOPE.equals(head.scope)
                || !FRESH_RESTORE_OWNER.equals(head.ownerId) || !txn.equals(head.txnId)
                || head.epoch != original.epoch + 1 || head.protocolVersion != PROTOCOL_VERSION
                || !install.installationId.equals(head.installationId) || head.abortOnly
                || !head.participants.equals(FRESH_RESTORE_PARTICIPANTS) || !head.inputDigest.equals(stage.digest)
                || !head.payloadId.isEmpty() || !sameGenerationRegistration(head.previousGeneration, stage.previous)
                || !head.cleanupPendingParticipants.isEmpty() || !head.cleanupCompletedParticipants.isEmpty())
            throw new IOException("P7_FRESH_RESTORE_HEAD_BINDING");
        if (head.sequence == original.sequence + 1 && STATE_GATE.equals(head.state)
                && DIR_NONE.equals(head.decisionDirection) && head.preparedDigest.isEmpty()
                && head.targetGeneration == null && original.activeGenerationId.equals(head.activeGenerationId))
            return FRESH_RESTORE_STAGED;
        String prepared = computePreparedDigest(install.installationId, txn, false, stage.digest,
                FRESH_RESTORE_SCOPE, FRESH_RESTORE_PARTICIPANTS, stage.previous, stage.target);
        if (!prepared.equals(head.preparedDigest) || !sameGenerationRegistration(head.targetGeneration, stage.target))
            throw new IOException("P7_FRESH_RESTORE_HEAD_BINDING");
        if (head.sequence == original.sequence + 2 && STATE_PREPARED.equals(head.state)
                && DIR_NONE.equals(head.decisionDirection) && original.activeGenerationId.equals(head.activeGenerationId))
            return FRESH_RESTORE_PREPARED;
        if ((DIR_TARGET.equals(head.decisionDirection) && stage.target.generationId.equals(head.activeGenerationId))
                || (DIR_PREVIOUS.equals(head.decisionDirection) && stage.previous.generationId.equals(head.activeGenerationId))) {
            if (head.sequence == original.sequence + 3 && STATE_DECISION.equals(head.state)) return FRESH_RESTORE_DECIDED;
            if (head.sequence == original.sequence + 4 && STATE_FINALIZED.equals(head.state)) return FRESH_RESTORE_FINALIZED;
        }
        throw new IOException("P7_FRESH_RESTORE_HEAD_BINDING");
    }

    private static GenerationRegistration freshRestoreChosen(FreshRestoreStage stage, ControlRecord head) throws Exception {
        if (DIR_TARGET.equals(head.decisionDirection)) return stage.target;
        if (DIR_PREVIOUS.equals(head.decisionDirection)) return stage.previous;
        throw new IOException("P7_FRESH_RESTORE_DIRECTION");
    }

    private static JSONObject freshRestoreReceipt(FreshRestoreStage stage, ControlRecord decision) throws Exception {
        if (!STATE_DECISION.equals(decision.state)) throw new IOException("P7_FRESH_RESTORE_DECISION_REQUIRED");
        var selected = freshRestoreChosen(stage, decision);
        return new JSONObject().put("format",1).put("installation",decision.installationId)
                .put("decision",decision.recordDigest).put("stage",stage.digest).put("prepared",decision.preparedDigest)
                .put("direction",decision.decisionDirection).put("generation",selected.generationId)
                .put("db",selected.dbSha256Hex).put("envelope",selected.envelopeSha256Hex).put("vault",stage.vaultDigest);
    }

    private static void verifyFreshRestoreReceiptLocked(File root, FreshRestoreStage stage, ControlRecord original,
            ControlRecord head, InstallationRegistry install, KeyBackend keys) throws Exception {
        var file = new File(root,FRESH_RESTORE_VERIFIED);
        P7CredentialFilePin.capture(file);
        var verified = verifyAuthenticatedEnvelopeBytes(readBoundedFile(file,4096),keys,FaultInjector.NONE,
                install.hmacKeyAlias,install.installationId,FRESH_RESTORE_VERIFIED);
        var decided = readImmutableRestorePredecessor(root,install,keys,verified.getString("decision"));
        if (!FRESH_RESTORE_DECIDED.equals(freshRestoreReason(stage,original,decided,install))
                || (!STATE_DECISION.equals(head.state) && !STATE_FINALIZED.equals(head.state))
                || (STATE_DECISION.equals(head.state) && !decided.recordDigest.equals(head.recordDigest))
                || (STATE_FINALIZED.equals(head.state) && decided.sequence + 1 != head.sequence)
                || !decided.txnId.equals(head.txnId) || !decided.preparedDigest.equals(head.preparedDigest)
                || !decided.decisionDirection.equals(head.decisionDirection) || !decided.activeGenerationId.equals(head.activeGenerationId)
                || !freshRestoreReceipt(stage,decided).toString().equals(verified.toString()))
            throw new IOException("P7_FRESH_RESTORE_RECEIPT_BINDING");
    }

    private static JSONObject freshRestoreResumeBody(File root, FreshRestoreStage stage, ControlRecord head) throws Exception {
        var reg=freshRestoreChosen(stage,head);
        var db=P7CredentialFilePin.capture(generationDbFile(root,reg.generationId));
        var env=P7CredentialFilePin.capture(generationEnvelopeFile(root,reg.generationId));
        return new JSONObject().put("format",1).put("installation",head.installationId)
                .put("head",head.recordDigest).put("stage",stage.digest).put("direction",head.decisionDirection)
                .put("generation",reg.generationId).put("envelope",reg.envelopeSha256Hex)
                .put("dbDevice",db.device).put("dbInode",db.inode).put("envDevice",env.device).put("envInode",env.inode)
                .put("receipt",sha256Hex(readBoundedFile(new File(root,FRESH_RESTORE_VERIFIED),4096)));
    }

    private static void verifyFreshRestoreResumeLocked(File root, InstallationRegistry install,
            FreshRestoreStage stage, ControlRecord head, KeyBackend keys) throws Exception {
        verifyOrdinaryActiveImmutableMaterial(root,freshRestoreChosen(stage,head));
        var marker=new File(root,FRESH_RESTORE_RESUMED);
        P7CredentialFilePin.capture(marker);
        var body=verifyAuthenticatedEnvelopeBytes(readBoundedFile(marker,4096),keys,FaultInjector.NONE,
                install.hmacKeyAlias,install.installationId,FRESH_RESTORE_RESUMED);
        if(!freshRestoreResumeBody(root,stage,head).toString().equals(body.toString()))
            throw new IOException("P7_FRESH_RESTORE_RESUME_BINDING");
    }

    // The credential vault is independent of the chat generation and of the
    // immutable Auth frame. A chat restore keeps the same original vault revision;
    // a password rotation stages its own immutable previous/target snapshots.
    // This is the signed disposable bounded-revision rehearsal, not mutable vault
    // production admission or a migration of existing password-vault preferences.
    private static final String FRESH_NATIVE_VAULT_SOURCE="ordinary-native-vault-source.v1";
    private static final String FRESH_NATIVE_VAULT_COPY="ordinary-native-vault.v1";
    private static final String VAULT_ABSENT="absent";
    private record FreshVaultStage(String source,String previous,String target) {
        JSONObject json()throws Exception{return new JSONObject().put("source",source).put("previous",previous).put("target",target);}
    }

    private static File freshVaultCopy(File root,GenerationRegistration reg)throws TxControlException{
        return new File(generationDir(root,reg.generationId),FRESH_NATIVE_VAULT_COPY);
    }

    // Do not turn a partial atomic frame, symlink or extra link into logical absence.
    private static byte[] readOptionalFreshVault(File file)throws Exception{
        var parent=file.getParentFile();
        if(parent==null||!OsConstants.S_ISDIR(lstatMode(parent)))throw new IOException("P7_FRESH_VAULT_DIRECTORY");
        String[] entries=parent.list();
        if(entries==null)throw new IOException("P7_FRESH_VAULT_DIRECTORY");
        for(String name:entries)if(name.startsWith(file.getName()+"."))
            throw new IOException("P7_FRESH_VAULT_PARTIAL");
        if(lstatMode(file)==0)return null;
        var pin=P7CredentialFilePin.capture(file);
        var result=readBoundedFile(file,KanataP7NativeVaultSnapshot.MAX_FRAME_BYTES);
        if(!pin.equals(P7CredentialFilePin.capture(file)))throw new IOException("P7_FRESH_VAULT_CHANGED");
        return result;
    }

    private static String freshVaultDigest(File file)throws Exception{
        byte[] bytes=readOptionalFreshVault(file);return bytes==null?VAULT_ABSENT:sha256Hex(bytes);
    }

    private static final String FRESH_VAULT_REVISION_HEAD="ordinary-native-vault-revision-head.v1";
    private static final String FRESH_VAULT_REVISION_PREFIX="ordinary-native-vault-revision-";
    private static final int FRESH_VAULT_MAX_REVISIONS=4;
    private static final String FRESH_VAULT_APPEND_INTENT="ordinary-native-vault-append-intent.v1";

    private record FreshVaultRevision(byte[] frame,JSONArray history,String headDigest) {}

    // Only under the existing stable control lock. An orphan, missing revision,
    // rolled-back head with a newer surviving revision, or partial file refuses.
    // This is not a hardware anti-rollback guarantee against a full root rollback.
    private static FreshVaultRevision readFreshVaultRevision(File root,InstallationRegistry install,
            KeyBackend keys)throws Exception{
        return readFreshVaultRevision(root,install,keys,null);
    }

    private static FreshVaultRevision readFreshVaultRevision(File root,InstallationRegistry install,
            KeyBackend keys,String authorizedPendingDigest)throws Exception{
        return readFreshVaultRevision(root,new File(root,FRESH_NATIVE_VAULT_SOURCE),install,keys,authorizedPendingDigest,"");
    }

    private static FreshVaultRevision readFreshVaultRevision(File root,File baseFile,InstallationRegistry install,
            KeyBackend keys,String authorizedPendingDigest,String purposeSuffix)throws Exception{
        byte[] base=readOptionalFreshVault(baseFile);
        if(!purposeSuffix.isEmpty()&&lstatMode(root)==0){
            if(authorizedPendingDigest!=null)throw new IOException("P7_VAULT_INTENT_MISSING");
            return new FreshVaultRevision(base,new JSONArray(),VAULT_ABSENT);
        }
        if(!OsConstants.S_ISDIR(lstatMode(root)))throw new IOException("P7_FRESH_VAULT_DIRECTORY");
        var head=new File(root,FRESH_VAULT_REVISION_HEAD);
        String[] names=root.list();
        if(names==null)throw new IOException("P7_FRESH_VAULT_DIRECTORY");
        var expected=new java.util.HashSet<String>();
        JSONArray history=new JSONArray();
        String headDigest=VAULT_ABSENT;
        byte[] selected=base;
        if(lstatMode(head)!=0){
            if(base==null)throw new IOException("P7_VAULT_REVISION_BASE");
            var pin=P7CredentialFilePin.capture(head);
            byte[] bytes=readBoundedFile(head,8192);
            if(!pin.equals(P7CredentialFilePin.capture(head)))throw new IOException("P7_VAULT_REVISION_CHANGED");
            var body=verifyAuthenticatedEnvelopeBytes(bytes,keys,FaultInjector.NONE,install.hmacKeyAlias,
                    install.installationId,FRESH_VAULT_REVISION_HEAD+purposeSuffix);
            history=body.getJSONArray("revisions");
            if(body.length()!=3||body.getInt("format")!=1||!sha256Hex(base).equals(body.getString("base"))
                    ||history.length()<1||history.length()>FRESH_VAULT_MAX_REVISIONS)
                throw new IOException("P7_VAULT_REVISION_HEAD");
            expected.add(FRESH_VAULT_REVISION_HEAD);
            for(int i=0;i<history.length();i++){
                String digest=history.getString(i);
                if(!digest.matches("[a-f0-9]{64}"))throw new IOException("P7_VAULT_REVISION_DIGEST");
                String name=FRESH_VAULT_REVISION_PREFIX+digest+".v1";
                if(!expected.add(name))throw new IOException("P7_VAULT_REVISION_DUPLICATE");
                selected=readOptionalFreshVault(new File(root,name));
                if(selected==null||!sha256Hex(selected).equals(digest))throw new IOException("P7_VAULT_REVISION_MISSING");
            }
            headDigest=sha256Hex(bytes);
        }
        // Recovery may inspect only the exact authenticated pending frame and
        // exact intent. Partial temp files still fail closed, including intent temp.
        if(authorizedPendingDigest!=null){
            if(!authorizedPendingDigest.matches("[a-f0-9]{64}")||lstatMode(new File(root,FRESH_VAULT_APPEND_INTENT))==0)
                throw new IOException("P7_VAULT_INTENT_MISSING");
            expected.add(FRESH_VAULT_REVISION_PREFIX+authorizedPendingDigest+".v1");
            expected.add(FRESH_VAULT_APPEND_INTENT);
        }
        for(String name:names)if((!purposeSuffix.isEmpty()||name.startsWith(FRESH_VAULT_REVISION_PREFIX)||name.startsWith(FRESH_VAULT_APPEND_INTENT))&&!expected.contains(name))
            throw new IOException("P7_VAULT_REVISION_ORPHAN");
        return new FreshVaultRevision(selected,history,headDigest);
    }

    private static String freshVaultFrameDigest(byte[] frame)throws Exception{
        return frame==null?VAULT_ABSENT:sha256Hex(frame);
    }

    private static String currentFreshVaultDigest(File root,InstallationRegistry install,KeyBackend keys)throws Exception{
        return freshVaultFrameDigest(readFreshVaultRevision(root,install,keys).frame);
    }

    private static final String REPEAT_VAULT_PREFIX="ordinary-native-vault-repeat-";

    private static void requireRepeatVaultNamespace(File root,ControlRecord head,boolean admitted)throws Exception{
        String[] names=root.list();
        if(names==null)throw new IOException("P7_REPEAT_VAULT_DIRECTORY");
        for(String name:names)if(name.startsWith(REPEAT_VAULT_PREFIX)
                &&(!admitted||head==null||!name.equals(REPEAT_VAULT_PREFIX+head.recordDigest)
                    ||!OsConstants.S_ISDIR(lstatMode(new File(root,name)))))
            throw new IOException("P7_REPEAT_VAULT_EPOCH_CONFLICT");
    }

    // Reuse the exact frozen ciphertext and Auth scope, not the historical
    // mutable journal. The new HMAC domain and append history are independent.
    private static FreshVaultLane repeatVaultLaneLocked(Context context,File root,AuthoritativeState state,
            KeyBackend keys,char[] password,boolean authenticate)throws Exception{
        if(!state.blocked||!REPEAT_RESTORE_FINALIZED.equals(state.reasonCode)||state.headRecord==null
                ||state.installation==null||lstatMode(new File(root,REPEAT_RESTORE_RESUMED))==0)
            throw new IOException("P7_REPEAT_VAULT_NOT_RESUMED");
        var head=state.headRecord;var install=state.installation;
        var base=repeatRestoreBaseLocked(root,install,keys);
        var origin=readRepeatRestoreOriginLocked(context,root,install,base,keys);
        var stage=readRepeatRestoreStageLocked(context,root,install,base,keys,head);
        verifyRepeatRestoreReceiptLocked(root,stage,base,head,install,keys);
        verifyRepeatRestoreResumeLocked(root,install,stage,head,keys);
        if(authenticate)requireRepeatRestoreAuth(context,root,install,base,keys,origin,password);
        requireRepeatVaultNamespace(root,head,true);
        if(origin.vault.frame==null)throw new IOException("P7_REPEAT_VAULT_MISSING");
        String digest=freshVaultFrameDigest(origin.vault.frame);
        var history=origin.vault.history;
        var frozen=history.length()==0?origin.lane.baseFile:
                new File(origin.lane.journal,FRESH_VAULT_REVISION_PREFIX+history.getString(history.length()-1)+".v1");
        if(!digest.equals(freshVaultDigest(frozen)))throw new IOException("P7_REPEAT_VAULT_BASE_CHANGED");
        return new FreshVaultLane(origin.claim,new File(root,REPEAT_VAULT_PREFIX+head.recordDigest),frozen,
                origin.lane.scope,REPEAT_RESTORE_FINALIZED,head.recordDigest,"/repeat/"+head.recordDigest);
    }

    private static final String FRESH_VAULT_SELECTED_PREFIX="ordinary-native-vault-selected-";
    private record FreshVaultLane(OrdinaryResumeClaim claim,File journal,File baseFile,
            KanataP7NativeVaultSnapshot.Scope scope,String reason,String head,String suffix) {}

    // The finalized chosen copy is immutable evidence, never edited in place.
    // A new mutable lane uses the actual selected Auth scope and HEAD; its
    // journal HMAC purposes include that HEAD and exact base ciphertext digest.
    private static FreshVaultLane resolveFreshVaultLaneLocked(Context context,File root,AuthoritativeState state,
            KeyBackend keys,char[] password,boolean authenticate)throws Exception{
        if(!state.blocked||state.headRecord==null||state.installation==null)
            throw new IOException("P7_FRESH_VAULT_STATE");
        if(REPEAT_RESTORE_FINALIZED.equals(state.reasonCode))
            return repeatVaultLaneLocked(context,root,state,keys,password,authenticate);
        requireRepeatVaultNamespace(root,state.headRecord,false);
        var claim=readOrdinaryResumeClaimLocked(context,root,state.installation,keys,false);
        String head=state.headRecord.recordDigest;
        FreshVaultLane lane;
        if(ORDINARY_ACTIVE_REASON.equals(state.reasonCode)){
            if(authenticate)requireFreshRestoreAuth(context,root,claim,keys,password);
            lane=new FreshVaultLane(claim,root,new File(root,FRESH_NATIVE_VAULT_SOURCE),freshSourceVaultScope(claim),state.reasonCode,head,"");
        }else if(FRESH_ROTATION_FINALIZED.equals(state.reasonCode)){
            var base=freshRotationBaseLocked(root,state.installation,keys);
            var origin=readFreshRotationSourceLocked(context,root,state.installation,base,claim,keys);
            var stage=readFreshRotationStageLocked(context,root,state.installation,base,origin,keys,state.headRecord);
            verifyFreshRotationReceiptLocked(root,stage,base,state.headRecord,state.installation,keys);
            boolean target=DIR_TARGET.equals(state.headRecord.decisionDirection);
            if(authenticate){
                if(target)requireFreshRotationTargetAuth(stage,base,state.installation,keys,password);
                else requireFreshRestoreAuth(context,root,claim,keys,password);
            }
            var reg=freshRotationChosen(stage,state.headRecord);
            var file=freshVaultCopy(root,reg);
            if(!freshVaultDigest(file).equals(target?stage.vault.target:stage.vault.previous))
                throw new IOException("P7_VAULT_SELECTED_BASE_CHANGED");
            lane=new FreshVaultLane(claim,new File(root,FRESH_VAULT_SELECTED_PREFIX+head),file,
                    freshCopyVaultScope(claim,reg,stage.body.getJSONObject("auth"),target),state.reasonCode,head,"/"+head);
        }else throw new IOException("P7_FRESH_VAULT_STATE");
        String[] names=root.list();
        if(names==null)throw new IOException("P7_FRESH_VAULT_DIRECTORY");
        // Exactly one selected epoch is supported by this rehearsal. An
        // unexpected old/foreign journal refuses instead of falling back.
        for(String name:names)if(name.startsWith(FRESH_VAULT_SELECTED_PREFIX)&&
                (lane.suffix.isEmpty()||!name.equals(lane.journal.getName())))
            throw new IOException("P7_VAULT_SELECTED_EPOCH_CONFLICT");
        return lane;
    }

    private static FreshVaultRevision readFreshVaultLane(FreshVaultLane lane,KeyBackend keys,String pending)throws Exception{
        return readFreshVaultRevision(lane.journal,lane.baseFile,lane.claim.install,keys,pending,lane.suffix);
    }

    private static byte[] openFreshVaultLane(FreshVaultLane lane,KeyBackend keys,char[] password)throws Exception{
        var selected=readFreshVaultLane(lane,keys,null);
        return selected.frame==null?null:KanataP7NativeVaultSnapshot.open(lane.scope,password,selected.frame);
    }

    // Advisory native-only binding; no password, plaintext, record metadata
    // or authority is returned to the renderer. Commit rechecks the full CAS.
    record FreshVaultEditBinding(String head,String revision,boolean canEdit) {}
    static FreshVaultEditBinding freshNativeVaultEditBinding(Context context,Context assets,long se,long we,
            java.util.function.BooleanSupplier current)throws Exception{
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper())throw new IOException("P7_FRESH_VAULT_WORKER");
        var root=defaultControlRoot(context).getCanonicalFile();var keys=AndroidKeyStoreBackend.INSTANCE;
        try(var lock=acquireExistingControlLock(root)){
            requireFreshRestoreFence(root,lock,se,we,current);
            var state=probeLocked(context,root,keys,FaultInjector.NONE);
            var lane=resolveFreshVaultLaneLocked(context,root,state,keys,null,false);
            var selected=readFreshVaultLane(lane,keys,null);
            requireFreshRestoreFence(root,lock,se,we,current);
            return new FreshVaultEditBinding(lane.head,freshVaultFrameDigest(selected.frame),
                    selected.frame!=null&&selected.history.length()<FRESH_VAULT_MAX_REVISIONS);
        }
    }

    static FreshVaultEditBinding productVaultEditBinding(Context context,long se,long we,
            java.util.function.BooleanSupplier current)throws Exception{
        if(!KanataP7NativeChatPlugin.productBuild(context)||android.os.Looper.myLooper()==android.os.Looper.getMainLooper()
                ||productProviderIntentPresent(context))throw new IOException("P7_PRODUCT_VAULT_UNAVAILABLE");
        File root=defaultControlRoot(context).getCanonicalFile();
        try(var lock=acquireExistingControlLock(root)){
            var pin=observeProductReadyLocked(context,root,lock,se,we,current);
            if(pin==null)throw new IOException("P7_PRODUCT_VAULT_UNAVAILABLE");
            var slots=KanataP7PreviousVaultReplayProbe.productSlots(context.getSharedPreferences(
                    KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,Context.MODE_PRIVATE).getAll());
            if(!KanataP7PersistedAuthProbe.productVaultMatchesDisk(context,slots))throw new IOException("P7_PRODUCT_VAULT_DISK_REFUSED");
            String rev=sha256Hex(new JSONObject().put("records",slots.records()==null?JSONObject.NULL:slots.records())
                    .put("categories",slots.categories()==null?JSONObject.NULL:slots.categories()).toString().getBytes(StandardCharsets.UTF_8));
            return new FreshVaultEditBinding(pin.head.recordDigest,rev,true);
        }
    }

    // Native editor selection is tied to the exact authenticated revision.
    // The borrowed plaintext cannot become a renderer credential or authority.
    static void readFreshVaultEditSnapshot(Context context,Context assets,char[] password,long se,long we,
            java.util.function.BooleanSupplier current,String expectedHead,String expectedRevision,FreshVaultRead reader)throws Exception{
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper()||reader==null||expectedRevision==null)
            throw new IOException("P7_VAULT_EDITOR_STATE");
        var root=defaultControlRoot(context).getCanonicalFile();var keys=AndroidKeyStoreBackend.INSTANCE;
        try(var lock=acquireExistingControlLock(root)){
            var lane=requireFreshVaultAppendLane(context,root,lock,keys,password,se,we,current,expectedHead);
            var selected=readFreshVaultLane(lane,keys,null);
            if(selected.frame==null||!expectedRevision.equals(freshVaultFrameDigest(selected.frame))
                    ||selected.history.length()>=FRESH_VAULT_MAX_REVISIONS)
                throw new IOException("P7_VAULT_REVISION_CAS");
            byte[] plain=KanataP7NativeVaultSnapshot.open(lane.scope,password,selected.frame);
            try{reader.read(plain);requireFreshRestoreFence(root,lock,se,we,current);}
            finally{KanataP7NativeVaultSnapshot.wipe(plain);}
        }
    }

    // Signed disposable fixture only. Explicit durable cut points are exercised
    // by separate Android instrumentation processes and are not renderer actions.
    enum FreshVaultAppendCut { COMPLETE, AFTER_INTENT, AFTER_FRAME, AFTER_HEAD }
    record FreshVaultAppendProgress(String frameDigest,String intentDigest,boolean completed) {}

    static String replaceFreshNativeVaultRehearsal(Context context,Context assets,char[] password,byte[] plaintext,
            long se,long we,java.util.function.BooleanSupplier current,String expectedHead,String expectedRevision)throws Exception{
        return startFreshNativeVaultAppend(context,assets,password,plaintext,se,we,current,expectedHead,expectedRevision,
                FreshVaultAppendCut.COMPLETE).frameDigest;
    }

    private static FreshVaultLane requireFreshVaultAppendLane(Context context,File root,StableControlLock lock,
            KeyBackend keys,char[] password,long se,long we,java.util.function.BooleanSupplier current,String expectedHead)throws Exception{
        requireFreshRestoreFence(root,lock,se,we,current);
        var state=probeLocked(context,root,keys,FaultInjector.NONE);
        if(state.headRecord==null||!state.headRecord.recordDigest.equals(expectedHead))throw new IOException("P7_FRESH_VAULT_STATE");
        return resolveFreshVaultLaneLocked(context,root,state,keys,password,true);
    }

    private static FaultInjector freshVaultAppendFence(Context context,File root,StableControlLock lock,KeyBackend keys,
            FreshVaultLane lane,long se,long we,java.util.function.BooleanSupplier current,String expectedHead,String baseDigest,
            String priorHead,String intentDigest)throws Exception{
        return new FaultInjector(){
            @Override public void beforeRename(String label)throws IOException{
                try{
                    requireFreshRestoreFence(root,lock,se,we,current);
                    var now=probeLocked(context,root,keys,FaultInjector.NONE);
                    var head=new File(lane.journal,FRESH_VAULT_REVISION_HEAD);
                    var intent=new File(lane.journal,FRESH_VAULT_APPEND_INTENT);
                    String observed=lstatMode(head)==0?VAULT_ABSENT:sha256FileHex(head);
                    String observedIntent=lstatMode(intent)==0?VAULT_ABSENT:sha256FileHex(intent);
                    if(now.headRecord==null||!expectedHead.equals(now.headRecord.recordDigest)
                            ||!lane.reason.equals(now.reasonCode)||!priorHead.equals(observed)
                            ||!intentDigest.equals(observedIntent)||!baseDigest.equals(sha256FileHex(lane.baseFile))
                            ||!OsConstants.S_ISDIR(lstatMode(lane.journal)))
                        throw new IOException("P7_VAULT_REVISION_CHANGED");
                }catch(Exception refused){throw new IOException("P7_VAULT_REVISION_CHANGED",refused);}
            }
        };
    }

    static FreshVaultAppendProgress startFreshNativeVaultAppend(Context context,Context assets,char[] password,byte[] plaintext,
            long se,long we,java.util.function.BooleanSupplier current,String expectedHead,String expectedRevision,
            FreshVaultAppendCut cut)throws Exception{
        return startFreshNativeVaultAppend(context,assets,password,plaintext,null,se,we,current,expectedHead,expectedRevision,cut);
    }

    static FreshVaultAppendProgress editFreshNativeVaultRehearsal(Context context,Context assets,char[] password,
            java.util.List<KanataP7NativeVaultSnapshot.Edit> edits,long se,long we,java.util.function.BooleanSupplier current,
            String expectedHead,String expectedRevision,FreshVaultAppendCut cut)throws Exception{
        return startFreshNativeVaultAppend(context,assets,password,null,edits,se,we,current,expectedHead,expectedRevision,cut);
    }

    private static FreshVaultAppendProgress startFreshNativeVaultAppend(Context context,Context assets,char[] password,
            byte[] plaintext,java.util.List<KanataP7NativeVaultSnapshot.Edit> edits,
            long se,long we,java.util.function.BooleanSupplier current,String expectedHead,String expectedRevision,
            FreshVaultAppendCut cut)throws Exception{
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        if((plaintext==null)==(edits==null))throw new IOException("P7_VAULT_EDIT_INPUT");
        if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper()||cut==null)throw new IOException("P7_FRESH_VAULT_WORKER");
        var root=defaultControlRoot(context).getCanonicalFile();var keys=AndroidKeyStoreBackend.INSTANCE;
        try(var lock=acquireExistingControlLock(root)){
            var lane=requireFreshVaultAppendLane(context,root,lock,keys,password,se,we,current,expectedHead);
            var claim=lane.claim;
            var prior=readFreshVaultLane(lane,keys,null);
            String baseDigest=sha256FileHex(lane.baseFile);
            if(prior.frame==null||!freshVaultFrameDigest(prior.frame).equals(expectedRevision)
                    ||prior.history.length()>=FRESH_VAULT_MAX_REVISIONS)throw new IOException("P7_VAULT_REVISION_CAS");
            byte[] previousPlain=KanataP7NativeVaultSnapshot.open(lane.scope,password,prior.frame);
            byte[] edited=null,encrypted;
            try{
                if(edits!=null)edited=KanataP7NativeVaultSnapshot.applyEdits(previousPlain,edits);
                encrypted=KanataP7NativeVaultSnapshot.seal(lane.scope,password,edits==null?plaintext:edited);
            }finally{
                KanataP7NativeVaultSnapshot.wipe(previousPlain);
                KanataP7NativeVaultSnapshot.wipe(edited);
            }
            String digest=sha256Hex(encrypted);
            requireFreshRestoreFence(root,lock,se,we,current);
            if(lstatMode(lane.journal)==0){
                if(lane.suffix.isEmpty())throw new IOException("P7_VAULT_SELECTED_DIRECTORY");
                java.nio.file.Files.createDirectory(lane.journal.toPath());
                fsyncDirectoryStrict(root);
            }
            var file=new File(lane.journal,FRESH_VAULT_REVISION_PREFIX+digest+".v1");
            if(lstatMode(file)!=0)throw new IOException("P7_VAULT_REVISION_EXISTS");
            var body=new JSONObject().put("format",1).put("head",expectedHead).put("base",baseDigest)
                    .put("priorHead",prior.headDigest).put("priorFrame",expectedRevision).put("priorHistory",prior.history)
                    .put("target",digest).put("ciphertext",Base64.encodeToString(encrypted,Base64.NO_WRAP));
            var fence=freshVaultAppendFence(context,root,lock,keys,lane,se,we,current,expectedHead,baseDigest,prior.headDigest,VAULT_ABSENT);
            byte[] encoded=buildAuthenticatedEnvelope(keys,fence,claim.install.hmacKeyAlias,
                    claim.install.installationId,FRESH_VAULT_APPEND_INTENT+lane.suffix,body);
            var intent=new File(lane.journal,FRESH_VAULT_APPEND_INTENT);
            writeAtomicDurableVerified(intent,encoded,"p7-vault-intent",fence);
            String intentDigest=sha256Hex(encoded);
            if(cut==FreshVaultAppendCut.AFTER_INTENT)return new FreshVaultAppendProgress(digest,intentDigest,false);
            return advanceFreshVaultAppendLocked(context,root,lock,keys,lane,password,se,we,current,expectedHead,intentDigest,digest,cut);
        }
    }

    // Explicitly reauthenticate, bind the exact pending intent and target hash,
    // never adopt arbitrary orphan ciphertext. No old frame is cleaned up.
    static FreshVaultAppendProgress resumeFreshNativeVaultAppend(Context context,Context assets,char[] password,
            long se,long we,java.util.function.BooleanSupplier current,String expectedHead,String expectedIntent,String expectedTarget,
            FreshVaultAppendCut cut)throws Exception{
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper()||cut==null||cut==FreshVaultAppendCut.AFTER_INTENT)
            throw new IOException("P7_FRESH_VAULT_WORKER");
        var root=defaultControlRoot(context).getCanonicalFile();var keys=AndroidKeyStoreBackend.INSTANCE;
        try(var lock=acquireExistingControlLock(root)){
            var lane=requireFreshVaultAppendLane(context,root,lock,keys,password,se,we,current,expectedHead);
            return advanceFreshVaultAppendLocked(context,root,lock,keys,lane,password,se,we,current,expectedHead,expectedIntent,expectedTarget,cut);
        }
    }

    private static FreshVaultAppendProgress advanceFreshVaultAppendLocked(Context context,File root,StableControlLock lock,
            KeyBackend keys,FreshVaultLane lane,char[] password,long se,long we,java.util.function.BooleanSupplier current,
            String expectedHead,String expectedIntent,String expectedTarget,FreshVaultAppendCut cut)throws Exception{
        requireFreshRestoreFence(root,lock,se,we,current);
        var claim=lane.claim;
        var intent=new File(lane.journal,FRESH_VAULT_APPEND_INTENT);
        var intentPin=P7CredentialFilePin.capture(intent);
        byte[] raw=readBoundedFile(intent,MAX_CONTROL_FILE_BYTES);
        if(!intentPin.equals(P7CredentialFilePin.capture(intent))||!sha256Hex(raw).equals(expectedIntent))
            throw new IOException("P7_VAULT_INTENT_BINDING");
        var body=verifyAuthenticatedEnvelopeBytes(raw,keys,FaultInjector.NONE,claim.install.hmacKeyAlias,
                claim.install.installationId,FRESH_VAULT_APPEND_INTENT+lane.suffix);
        String digest=body.getString("target"),baseDigest=body.getString("base"),priorHead=body.getString("priorHead");
        var history=body.getJSONArray("priorHistory");
        String priorFrame=body.getString("priorFrame");
        byte[] encrypted=Base64.decode(body.getString("ciphertext"),Base64.NO_WRAP);
        if(body.length()!=8||body.getInt("format")!=1||!expectedHead.equals(body.getString("head"))
                ||!expectedTarget.equals(digest)||!digest.matches("[a-f0-9]{64}")||!sha256Hex(encrypted).equals(digest)
                ||!baseDigest.equals(sha256FileHex(lane.baseFile))
                ||history.length()>=FRESH_VAULT_MAX_REVISIONS
                ||!priorFrame.equals(history.length()==0?baseDigest:history.getString(history.length()-1)))
            throw new IOException("P7_VAULT_INTENT_BINDING");
        var nextHistory=new JSONArray(history.toString()).put(digest);
        var observed=readFreshVaultLane(lane,keys,digest);
        boolean before=priorHead.equals(observed.headDigest)&&history.toString().equals(observed.history.toString())
                &&priorFrame.equals(freshVaultFrameDigest(observed.frame));
        boolean after=nextHistory.toString().equals(observed.history.toString())&&digest.equals(freshVaultFrameDigest(observed.frame));
        if(!before&&!after)throw new IOException("P7_VAULT_INTENT_REVISION_CHANGED");
        // Verify both the old selected frame and the exact new ciphertext under
        // the same currently authenticated native lineage before publication.
        var priorFile=history.length()==0?lane.baseFile:
                new File(lane.journal,FRESH_VAULT_REVISION_PREFIX+priorFrame+".v1");
        byte[] old=readOptionalFreshVault(priorFile);
        if(old==null||!priorFrame.equals(sha256Hex(old)))throw new IOException("P7_VAULT_INTENT_PRIOR");
        KanataP7NativeVaultSnapshot.wipe(KanataP7NativeVaultSnapshot.open(lane.scope,password,old));
        KanataP7NativeVaultSnapshot.wipe(KanataP7NativeVaultSnapshot.open(lane.scope,password,encrypted));
        var file=new File(lane.journal,FRESH_VAULT_REVISION_PREFIX+digest+".v1");
        var fence=freshVaultAppendFence(context,root,lock,keys,lane,se,we,current,expectedHead,baseDigest,observed.headDigest,expectedIntent);
        byte[] existing=readOptionalFreshVault(file);
        if(existing==null){
            if(!before)throw new IOException("P7_VAULT_INTENT_LOST_FRAME");
            writeAtomicDurableVerified(file,encrypted,"p7-vault-revision-frame",fence);
            existing=readOptionalFreshVault(file);
        }
        if(existing==null||!MessageDigest.isEqual(encrypted,existing))throw new IOException("P7_VAULT_INTENT_FRAME_CONFLICT");
        fsyncExistingFile(file,"p7-vault-revision-frame",fence);
        fsyncDirectoryStrict(lane.journal);
        if(cut==FreshVaultAppendCut.AFTER_FRAME){
            if(!before)throw new IOException("P7_VAULT_INTENT_CUT_ORDER");
            return new FreshVaultAppendProgress(digest,expectedIntent,false);
        }
        if(before){
            var headBody=new JSONObject().put("format",1).put("base",baseDigest).put("revisions",nextHistory);
            writeAtomicDurableVerified(new File(lane.journal,FRESH_VAULT_REVISION_HEAD),buildAuthenticatedEnvelope(keys,fence,
                    claim.install.hmacKeyAlias,claim.install.installationId,FRESH_VAULT_REVISION_HEAD+lane.suffix,headBody),
                    "p7-vault-revision-head",fence);
        }
        var selected=readFreshVaultLane(lane,keys,digest);
        if(!nextHistory.toString().equals(selected.history.toString())||!digest.equals(freshVaultFrameDigest(selected.frame)))
            throw new IOException("P7_VAULT_REVISION_READBACK");
        fsyncExistingFile(new File(lane.journal,FRESH_VAULT_REVISION_HEAD),"p7-vault-revision-head",fence);
        fsyncDirectoryStrict(lane.journal);
        if(cut==FreshVaultAppendCut.AFTER_HEAD)return new FreshVaultAppendProgress(digest,expectedIntent,false);
        requireFreshRestoreFence(root,lock,se,we,current);
        if(!intentPin.equals(P7CredentialFilePin.capture(intent))||!expectedIntent.equals(sha256FileHex(intent)))
            throw new IOException("P7_VAULT_INTENT_CHANGED");
        // Only the authenticated, completed temporary intent is removed; all
        // immutable ciphertext revisions remain. A crash before this is resumable.
        java.nio.file.Files.delete(intent.toPath());
        fsyncDirectoryStrict(lane.journal);
        if(!digest.equals(freshVaultFrameDigest(readFreshVaultLane(lane,keys,null).frame)))throw new IOException("P7_VAULT_REVISION_READBACK");
        requireFreshRestoreFence(root,lock,se,we,current);
        return new FreshVaultAppendProgress(digest,expectedIntent,true);
    }

    private static KanataP7NativeVaultSnapshot.Scope freshSourceVaultScope(OrdinaryResumeClaim claim){
        return new KanataP7NativeVaultSnapshot.Scope(claim.install.installationId,claim.record.inputDigest,claim.record.activeGenerationId);
    }

    private static void verifyFreshSourceVault(File root,OrdinaryResumeClaim claim,char[] password)throws Exception{
        byte[] frame=readFreshVaultRevision(root,claim.install,AndroidKeyStoreBackend.INSTANCE).frame;
        if(frame!=null)KanataP7NativeVaultSnapshot.wipe(KanataP7NativeVaultSnapshot.open(freshSourceVaultScope(claim),password,frame));
    }

    private static KanataP7NativeVaultSnapshot.Scope freshCopyVaultScope(OrdinaryResumeClaim claim,
            GenerationRegistration reg,JSONObject targetAuth,boolean target)throws Exception{
        String revision=target?sha256Hex(targetAuth.toString().getBytes(StandardCharsets.UTF_8)):claim.record.inputDigest;
        return new KanataP7NativeVaultSnapshot.Scope(claim.install.installationId,revision,reg.generationId);
    }

    // Seed exactly one separately encrypted synthetic revision while both
    // admissions are closed. No user data enters a signed disposable fixture.
    static void seedFreshNativeVaultRehearsal(Context context,Context assets,char[] password,byte[] plaintext,
            long se,long we,java.util.function.BooleanSupplier current,String expectedHead)throws Exception{
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper())throw new IOException("P7_FRESH_VAULT_WORKER");
        var root=defaultControlRoot(context).getCanonicalFile();var keys=AndroidKeyStoreBackend.INSTANCE;
        try(var lock=acquireExistingControlLock(root)){
            requireFreshRestoreFence(root,lock,se,we,current);
            var state=probeLocked(context,root,keys,FaultInjector.NONE);
            if(!state.blocked||!ORDINARY_ACTIVE_REASON.equals(state.reasonCode)||state.headRecord==null||state.installation==null
                    ||!state.headRecord.recordDigest.equals(expectedHead))throw new IOException("P7_FRESH_VAULT_STATE");
            var claim=readOrdinaryResumeClaimLocked(context,root,state.installation,keys,false);
            requireFreshRestoreAuth(context,root,claim,keys,password);
            var file=new File(root,FRESH_NATIVE_VAULT_SOURCE);
            if(readFreshVaultRevision(root,claim.install,keys).frame!=null)throw new IOException("P7_FRESH_VAULT_EXISTS");
            byte[] encrypted=KanataP7NativeVaultSnapshot.seal(freshSourceVaultScope(claim),password,plaintext);
            var fault=new FaultInjector(){
                @Override public void beforeRename(String label)throws IOException{
                    try{
                        requireFreshRestoreFence(root,lock,se,we,current);
                        var now=probeLocked(context,root,keys,FaultInjector.NONE);
                        if(now.headRecord==null||!expectedHead.equals(now.headRecord.recordDigest)
                                ||!ORDINARY_ACTIVE_REASON.equals(now.reasonCode)||lstatMode(file)!=0)
                            throw new IOException("P7_FRESH_VAULT_CHANGED");
                    }catch(Exception refused){throw new IOException("P7_FRESH_VAULT_CHANGED",refused);}
                }
            };
            writeAtomicDurableVerified(file,encrypted,"ordinary-native-vault-source",fault);
            byte[] verified=null;
            try{
                verified=KanataP7NativeVaultSnapshot.open(freshSourceVaultScope(claim),password,readOptionalFreshVault(file));
                if(!MessageDigest.isEqual(plaintext,verified))throw new IOException("P7_FRESH_VAULT_CONTENT");
            }finally{KanataP7NativeVaultSnapshot.wipe(verified);}
            requireFreshRestoreFence(root,lock,se,we,current);
        }
    }

    // Test callback runs only after exact native Auth and selected vault AEAD;
    // no renderer API or production Vault writer is introduced.
    interface FreshVaultRead { void read(byte[] borrowed)throws Exception; }
    static boolean readFreshNativeVaultRehearsal(Context context,Context assets,char[] password,
            long se,long we,java.util.function.BooleanSupplier current,String expectedHead,FreshVaultRead read)throws Exception{
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper()||read==null)
            throw new IOException("P7_FRESH_VAULT_WORKER");
        var root=defaultControlRoot(context).getCanonicalFile();var keys=AndroidKeyStoreBackend.INSTANCE;
        byte[] plain=null;
        try(var lock=acquireExistingControlLock(root)){
            requireFreshRestoreFence(root,lock,se,we,current);
            var state=probeLocked(context,root,keys,FaultInjector.NONE);
            if(!state.blocked||state.headRecord==null||state.installation==null||!expectedHead.equals(state.headRecord.recordDigest))
                throw new IOException("P7_FRESH_VAULT_STATE");
            var claim=readOrdinaryResumeClaimLocked(context,root,state.installation,keys,false);
            if(FRESH_ROTATION_FINALIZED.equals(state.reasonCode)||REPEAT_RESTORE_FINALIZED.equals(state.reasonCode)){
                var lane=resolveFreshVaultLaneLocked(context,root,state,keys,password,true);
                plain=openFreshVaultLane(lane,keys,password);
            }else if(ORDINARY_ACTIVE_REASON.equals(state.reasonCode)||FRESH_RESTORE_FINALIZED.equals(state.reasonCode)){
                readFreshRotationSourceLocked(context,root,state.installation,state.headRecord,claim,keys);
                requireFreshRestoreAuth(context,root,claim,keys,password);
                byte[] frame=readFreshVaultRevision(root,claim.install,AndroidKeyStoreBackend.INSTANCE).frame;
                if(frame!=null)plain=KanataP7NativeVaultSnapshot.open(freshSourceVaultScope(claim),password,frame);
            }else throw new IOException("P7_FRESH_VAULT_STATE");
            requireFreshRestoreFence(root,lock,se,we,current);
            if(plain==null)return false;
            read.read(plain);
            requireFreshRestoreFence(root,lock,se,we,current);
            return true;
        }finally{KanataP7NativeVaultSnapshot.wipe(plain);}
    }

    private static FreshVaultStage stageFreshVault(File root,OrdinaryResumeClaim claim,GenerationRegistration previous,
            GenerationRegistration target,JSONObject targetAuth,char[] oldPassword,char[] newPassword,FaultInjector fence)throws Exception{
        byte[] frame=readFreshVaultRevision(root,claim.install,AndroidKeyStoreBackend.INSTANCE).frame;
        var previousFile=freshVaultCopy(root,previous);var targetFile=freshVaultCopy(root,target);
        if(readOptionalFreshVault(previousFile)!=null||readOptionalFreshVault(targetFile)!=null)
            throw new IOException("P7_FRESH_VAULT_COPY_EXISTS");
        if(frame==null)return new FreshVaultStage(VAULT_ABSENT,VAULT_ABSENT,VAULT_ABSENT);
        byte[] old=null,a=null,b=null;
        try{
            old=KanataP7NativeVaultSnapshot.open(freshSourceVaultScope(claim),oldPassword,frame);
            byte[] prior=KanataP7NativeVaultSnapshot.seal(freshCopyVaultScope(claim,previous,targetAuth,false),oldPassword,old);
            byte[] next=KanataP7NativeVaultSnapshot.seal(freshCopyVaultScope(claim,target,targetAuth,true),newPassword,old);
            writeAtomicDurableVerified(previousFile,prior,"ordinary-native-vault-previous",fence);
            writeAtomicDurableVerified(targetFile,next,"ordinary-native-vault-target",fence);
            a=KanataP7NativeVaultSnapshot.open(freshCopyVaultScope(claim,previous,targetAuth,false),oldPassword,readOptionalFreshVault(previousFile));
            b=KanataP7NativeVaultSnapshot.open(freshCopyVaultScope(claim,target,targetAuth,true),newPassword,readOptionalFreshVault(targetFile));
            if(!MessageDigest.isEqual(old,a)||!MessageDigest.isEqual(old,b)||MessageDigest.isEqual(prior,next))
                throw new IOException("P7_FRESH_VAULT_CONTENT");
            return new FreshVaultStage(sha256Hex(frame),sha256Hex(prior),sha256Hex(next));
        }finally{KanataP7NativeVaultSnapshot.wipe(old);KanataP7NativeVaultSnapshot.wipe(a);KanataP7NativeVaultSnapshot.wipe(b);}
    }

    private static FreshVaultStage readFreshVaultStage(File root,InstallationRegistry install,KeyBackend keys,GenerationRegistration previous,GenerationRegistration target,
            JSONObject expected)throws Exception{
        var observed=new FreshVaultStage(currentFreshVaultDigest(root,install,keys),
                freshVaultDigest(freshVaultCopy(root,previous)),freshVaultDigest(freshVaultCopy(root,target)));
        boolean absent=VAULT_ABSENT.equals(observed.source);
        if(expected.length()!=3||!observed.json().toString().equals(expected.toString())
                ||absent!=VAULT_ABSENT.equals(observed.previous)||absent!=VAULT_ABSENT.equals(observed.target))
            throw new IOException("P7_FRESH_VAULT_STAGE_BINDING");
        return observed;
    }

    private static byte[] openFreshChosenVault(File root,OrdinaryResumeClaim claim,FreshRotationStage stage,
            boolean target,char[] password)throws Exception{
        var reg=target?stage.target:stage.previous;
        byte[] frame=readOptionalFreshVault(freshVaultCopy(root,reg));
        String digest=target?stage.vault.target:stage.vault.previous;
        if(frame==null){
            if(!VAULT_ABSENT.equals(digest))throw new IOException("P7_FRESH_VAULT_MISSING");
            return null;
        }
        if(!sha256Hex(frame).equals(digest))throw new IOException("P7_FRESH_VAULT_CHANGED");
        return KanataP7NativeVaultSnapshot.open(freshCopyVaultScope(claim,reg,stage.body.getJSONObject("auth"),target),password,frame);
    }

    private static void verifyFreshVaultCandidates(File root,OrdinaryResumeClaim claim,FreshRotationStage stage,
            char[] oldPassword,char[] newPassword,boolean checkTarget)throws Exception{
        if(VAULT_ABSENT.equals(stage.vault.source))return;
        byte[] old=null,previous=null,target=null;
        try{
            old=KanataP7NativeVaultSnapshot.open(freshSourceVaultScope(claim),oldPassword,
                    readFreshVaultRevision(root,claim.install,AndroidKeyStoreBackend.INSTANCE).frame);
            previous=openFreshChosenVault(root,claim,stage,false,oldPassword);
            if(checkTarget)target=openFreshChosenVault(root,claim,stage,true,newPassword);
            if(!MessageDigest.isEqual(old,previous)||(checkTarget&&!MessageDigest.isEqual(old,target)))
                throw new IOException("P7_FRESH_VAULT_CONTENT");
        }finally{KanataP7NativeVaultSnapshot.wipe(old);KanataP7NativeVaultSnapshot.wipe(previous);KanataP7NativeVaultSnapshot.wipe(target);}
    }

    private static void verifyFreshVaultWrongPasswords(File root,OrdinaryResumeClaim claim,FreshRotationStage stage,
            char[] oldPassword,char[] newPassword)throws Exception{
        if(VAULT_ABSENT.equals(stage.vault.source))return;
        for(boolean target:new boolean[]{false,true}){
            byte[] unexpected=null;
            try{
                unexpected=openFreshChosenVault(root,claim,stage,target,target?oldPassword:newPassword);
                throw new IOException("P7_FRESH_VAULT_WRONG_PASSWORD_ACCEPTED");
            }catch(javax.crypto.AEADBadTagException refused){
                // Both actual encrypted candidate snapshots must independently reject
                // the unselected credential, not merely rely on the Auth verifier.
            }finally{KanataP7NativeVaultSnapshot.wipe(unexpected);}
        }
    }

    private static final String FRESH_ROTATION_STAGE = "ordinary-firstgen-rotation-stage.v1";
    private static final String FRESH_ROTATION_STAGED = "P7_ORDINARY_FIRSTGEN_ROTATION_STAGED_VETO";

    private record FreshRotationStage(GenerationRegistration previous, GenerationRegistration target,
            String digest, JSONObject body,FreshVaultStage vault) {}

    // The initial genesis and a finalized restored generation are distinct
    // sources. Authenticate the exact ordinary native lineage before allowing
    // either to be copied. A missing or partial restore cannot be treated as the
    // initial source. Existing restored stage markers retain their exact format.
    private record FreshRotationSource(GenerationRegistration generation, String restoreDigest,
            String resumeDigest, FreshRestoreStage restored) {}

    private static FreshRotationSource readFreshRotationSourceLocked(Context context,File root,
            InstallationRegistry install,ControlRecord base,OrdinaryResumeClaim claim,KeyBackend keys)throws Exception{
        if(!ordinaryWriterPreparationMatches(context,root,install,claim.record,claim,keys)
                || !ordinaryActiveRehearsalMatches(context,root,install,claim.record,claim,keys))
            throw new IOException("P7_FRESH_ROTATION_ORIGINAL_BINDING");
        if(base.recordDigest.equals(claim.record.recordDigest)){
            for(String name:new String[]{FRESH_RESTORE_STAGE,FRESH_RESTORE_VERIFIED,FRESH_RESTORE_RESUMED})
                if(lstatMode(new File(root,name))!=0)throw new IOException("P7_FRESH_ROTATION_SOURCE_CONFLICT");
            return new FreshRotationSource(claim.record.previousGeneration,"initial",
                    sha256FileHex(new File(root,ORDINARY_ACTIVE_REHEARSAL)),null);
        }
        var restored=readFreshRestoreStageLocked(context,root,install,claim.record,claim,keys,base);
        if(!FRESH_RESTORE_FINALIZED.equals(freshRestoreReason(restored,claim.record,base,install)))
            throw new IOException("P7_FRESH_ROTATION_SOURCE_STATE");
        verifyFreshRestoreReceiptLocked(root,restored,claim.record,base,install,keys);
        verifyFreshRestoreResumeLocked(root,install,restored,base,keys);
        return new FreshRotationSource(freshRestoreChosen(restored,base),restored.digest,
                sha256FileHex(new File(root,FRESH_RESTORE_RESUMED)),restored);
    }

    // This is an unpublished pair, not a password change. The source HEAD and
    // original encrypted data remain untouched. A durable marker blocks even
    // the signed conversation worker until an authenticated decision.
    private static FreshRotationStage readFreshRotationStageLocked(Context context, File root,
            InstallationRegistry install, ControlRecord head, FreshRotationSource origin, KeyBackend keys) throws Exception {
        return readFreshRotationStageLocked(context,root,install,head,origin,keys,null);
    }

    private static FreshRotationStage readFreshRotationStageLocked(Context context, File root,
            InstallationRegistry install, ControlRecord head, FreshRotationSource origin, KeyBackend keys,ControlRecord observed) throws Exception {
        var source = origin.generation;
        var marker = new File(root, FRESH_ROTATION_STAGE);
        P7CredentialFilePin.capture(marker);
        var bytes = readBoundedFile(marker, MAX_CONTROL_FILE_BYTES);
        var body = verifyAuthenticatedEnvelopeBytes(bytes, keys, FaultInjector.NONE, install.hmacKeyAlias,
                install.installationId, FRESH_ROTATION_STAGE);
        var prev = GenerationRegistration.fromJson(body.getJSONObject("previous"));
        var target = GenerationRegistration.fromJson(body.getJSONObject("target"));
        if (body.length()!=12 || body.getInt("format")!=1 || body.getLong("version")!=1 || !install.installationId.equals(body.getString("installation"))
                || !head.recordDigest.equals(body.getString("head")) || !origin.restoreDigest.equals(body.getString("restore"))
                || !source.generationId.equals(body.getString("source")) || !sha256FileHex(generationDbFile(root,source.generationId)).equals(body.getString("sourceHash"))
                || !origin.resumeDigest.equals(body.getString("resume"))
                || prev.absent || target.absent || prev.generationId.equals(target.generationId)
                || source.generationId.equals(prev.generationId) || source.generationId.equals(target.generationId)
                || !prev.dbSha256Hex.equals(body.getString("sourceHash")) || !target.dbSha256Hex.equals(prev.dbSha256Hex)
                || !prev.envelopeSha256Hex.equals(source.envelopeSha256Hex) || prev.envelopeSha256Hex.equals(target.envelopeSha256Hex)
                || prev.totalBusinessRows!=target.totalBusinessRows || body.getJSONObject("auth").length()!=2)
            throw new IOException("P7_FRESH_ROTATION_STAGE_BINDING");
        for (var reg : new GenerationRegistration[]{prev,target}) {
            if (!reg.generationId.matches("gen-[0-9a-f-]{36}") || !reg.relativeDir.equals("generations/"+reg.generationId)
                    || !source.datasetIdentity.equals(reg.datasetIdentity) || !source.schemaFingerprint.equals(reg.schemaFingerprint)
                    || !source.cipherProfile.equals(reg.cipherProfile) || !source.kekBindingDomain.equals(reg.kekBindingDomain)
                    || source.tableCount!=reg.tableCount || reg.totalBusinessRows<0)
                throw new IOException("P7_FRESH_ROTATION_STAGE_BINDING");
        }
        var vault=readFreshVaultStage(root,install,keys,prev,target,body.getJSONObject("vault"));
        var stage=new FreshRotationStage(prev,target,sha256Hex(bytes),body,vault);
        if(lstatMode(new File(root,FRESH_ROTATION_RESUMED))!=0){
            if(observed==null||!FRESH_ROTATION_FINALIZED.equals(freshRotationReason(stage,head,observed,install)))
                throw new IOException("P7_FRESH_ROTATION_RESUME_STATE");
            verifyFreshRotationResumeLocked(root,install,stage,observed,keys);
            KanataP7FirstGenerationStage.verifySealedMaterial(root,DIR_TARGET.equals(observed.decisionDirection)?prev:target);
        }else{
            KanataP7FirstGenerationStage.verifySealedMaterial(root,prev);
            KanataP7FirstGenerationStage.verifySealedMaterial(root,target);
        }
        return stage;
    }

    private static byte[] freshRotationAuthAad(String installation, String head, String generation) {
        return ("p7-firstgen-rotation-auth-v1\n"+installation+"\n"+head+"\n"+generation).getBytes(StandardCharsets.US_ASCII);
    }

    static String stageFreshRestoredRotationRehearsal(Context context,Context assets,char[] oldPassword,char[] newPassword,
            long se,long we,java.util.function.BooleanSupplier current) throws Exception {
        return stageFreshRotationRehearsal(context,assets,oldPassword,newPassword,se,we,current,false,null);
    }

    static String stageFreshInitialRotationRehearsal(Context context,Context assets,char[] oldPassword,char[] newPassword,
            long se,long we,java.util.function.BooleanSupplier current) throws Exception {
        return stageFreshRotationRehearsal(context,assets,oldPassword,newPassword,se,we,current,true,null);
    }

    static String stageFreshRotationFromNativePrompt(Context context,Context assets,char[] oldPassword,char[] newPassword,
            long se,long we,java.util.function.BooleanSupplier current,boolean initial,String expectedHead)throws Exception{
        if(expectedHead==null||!expectedHead.matches("[a-f0-9]{64}"))throw new IOException("P7_FRESH_ROTATION_SOURCE_PIN");
        return stageFreshRotationRehearsal(context,assets,oldPassword,newPassword,se,we,current,initial,expectedHead);
    }

    private static String stageFreshRotationRehearsal(Context context,Context assets,char[] oldPassword,char[] newPassword,
            long se,long we,java.util.function.BooleanSupplier current,boolean initial,String expectedHead) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper() || oldPassword==null || newPassword==null
                || newPassword.length<4 || newPassword.length>1024 || Arrays.equals(oldPassword,newPassword))
            throw new IOException("P7_FRESH_ROTATION_AUTH");
        JSONObject tables=KanataP7LegacyMigrationCatalogAsset.ordinary(context,assets).getJSONObject("expectedCounts");
        File root=defaultControlRoot(context).getCanonicalFile();
        var keys=AndroidKeyStoreBackend.INSTANCE;
        try(var lock=acquireExistingControlLock(root)){
            requireFreshRestoreFence(root,lock,se,we,current);
            var state=probeLocked(context,root,keys,FaultInjector.NONE);
            String sourceReason=initial?ORDINARY_ACTIVE_REASON:FRESH_RESTORE_FINALIZED;
            if(!sourceReason.equals(state.reasonCode) || state.headRecord==null || state.installation==null
                    ||(expectedHead!=null&&!expectedHead.equals(state.headRecord.recordDigest)))
                throw new IOException("P7_FRESH_ROTATION_STATE");
            var head=state.headRecord;var install=state.installation;
            var claim=readOrdinaryResumeClaimLocked(context,root,install,keys,false);
            requireFreshRestoreAuth(context,root,claim,keys,oldPassword);
            var origin=readFreshRotationSourceLocked(context,root,install,head,claim,keys);
            if(initial!=(origin.restored==null))throw new IOException("P7_FRESH_ROTATION_SOURCE_STATE");
            var source=origin.generation;
            File sourceDb=generationDbFile(root,source.generationId),sourceEnv=generationEnvelopeFile(root,source.generationId);
            var sourcePin=P7CredentialFilePin.capture(sourceDb);
            String sourceHash=sha256FileHex(sourceDb),resume=origin.resumeDigest;
            String vaultSource=currentFreshVaultDigest(root,install,keys);
            var marker=new File(root,FRESH_ROTATION_STAGE);
            if(lstatMode(marker)!=0)throw new IOException("P7_FRESH_ROTATION_EXISTS");
            LockedWork<Void> fence=()->{
                requireFreshRestoreFence(root,lock,se,we,current);
                var observed=probeLocked(context,root,keys,FaultInjector.NONE);
                var freshClaim=readOrdinaryResumeClaimLocked(context,root,install,keys,false);
                var freshOrigin=readFreshRotationSourceLocked(context,root,install,head,freshClaim,keys);
                if(!sourceReason.equals(observed.reasonCode)||observed.headRecord==null
                        || !head.recordDigest.equals(observed.headRecord.recordDigest)||!claim.same(freshClaim)
                        || !sourcePin.equals(P7CredentialFilePin.capture(sourceDb))||!sourceHash.equals(sha256FileHex(sourceDb))
                        || !origin.restoreDigest.equals(freshOrigin.restoreDigest)||!resume.equals(freshOrigin.resumeDigest)
                        || !vaultSource.equals(currentFreshVaultDigest(root,install,keys)))
                    throw new IOException("P7_FRESH_ROTATION_SOURCE_CHANGED");
                return null;
            };
            var fault=new FaultInjector(){
                @Override public void beforeRename(String label)throws IOException{
                    try{fence.run();}catch(Exception refused){throw new IOException("P7_FRESH_ROTATION_FENCE",refused);}
                }
            };
            byte[] kek=null,dek=null,raw=null;
            long rows;
            try{
                System.loadLibrary("sqlcipher");
                var header=KanataKeyEnvelope.readHeader(new android.util.AtomicFile(sourceEnv));
                kek=KanataP7NativeCredentialKdf.derive(oldPassword,header.getString("salt"));
                dek=KanataKeyEnvelope.unwrap(kek,header);raw=KanataKeyEnvelope.rawSqlCipherKey(dek);
                try(var db=net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(sourceDb.getPath(),raw,null,
                        net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY|net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS,(unused,error)->{},null)){
                    verifyMigratedLiveDataset(db,source.datasetIdentity,1);
                    rows=restoreBusinessCount(db,tables);
                }
            }finally{for(byte[] secret:new byte[][]{kek,dek,raw})if(secret!=null)Arrays.fill(secret,(byte)0);}
            fence.run();
            String previousId="gen-"+UUID.randomUUID(),targetId="gen-"+UUID.randomUUID();
            java.nio.file.Files.createDirectory(generationDir(root,previousId).toPath());
            java.nio.file.Files.copy(sourceDb.toPath(),generationDbFile(root,previousId).toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS);
            java.nio.file.Files.copy(sourceEnv.toPath(),generationEnvelopeFile(root,previousId).toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS);
            var previous=new GenerationRegistration(previousId,false,"generations/"+previousId,sourceHash,
                    source.envelopeSha256Hex,source.schemaFingerprint,source.cipherProfile,source.kekBindingDomain,source.datasetIdentity,rows,source.tableCount);
            sealGenerationDirectory(root,previous,fault);
            java.nio.file.Files.createDirectory(generationDir(root,targetId).toPath());
            var target=KanataP7SettingsRotationPrepare.rewrapPrivateGeneration(root,previous,targetId,oldPassword,newPassword);
            sealGenerationDirectory(root,target,fault);
            verifyMigratedRotationDb(root,previous,oldPassword,1);verifyMigratedRotationDb(root,target,newPassword,1);
            byte[] verifier=KanataP7PersistedAuthProbe.buildNativeCandidateVerifier(newPassword).getBytes(StandardCharsets.US_ASCII);
            byte[] material=null;
            EncryptedPayload encrypted;
            try {
                material=KanataP7CredentialAuthMaterial.encodeVerifier(verifier);
                encrypted=keys.aeadEncrypt(install.aeadKeyAlias,material,freshRotationAuthAad(install.installationId,head.recordDigest,target.generationId));
            }finally{Arrays.fill(verifier,(byte)0);if(material!=null)Arrays.fill(material,(byte)0);}
            var frame=new JSONObject().put("iv",Base64.encodeToString(encrypted.iv,Base64.NO_WRAP))
                    .put("ciphertext",Base64.encodeToString(encrypted.ciphertext,Base64.NO_WRAP));
            var vault=stageFreshVault(root,claim,previous,target,frame,oldPassword,newPassword,fault);
            if(!vaultSource.equals(vault.source))throw new IOException("P7_FRESH_VAULT_CHANGED");
            var body=new JSONObject().put("format",1).put("installation",install.installationId).put("head",head.recordDigest)
                    .put("restore",origin.restoreDigest).put("source",source.generationId).put("sourceHash",sourceHash).put("resume",resume)
                    .put("previous",previous.toJson()).put("target",target.toJson()).put("auth",frame)
                    .put("vault",vault.json()).put("version",1);
            writeAtomicDurableVerified(marker,buildAuthenticatedEnvelope(keys,fault,install.hmacKeyAlias,install.installationId,FRESH_ROTATION_STAGE,body),
                    "p7-firstgen-rotation-stage",fault);
            var after=probeLocked(context,root,keys,FaultInjector.NONE);
            if(!FRESH_ROTATION_STAGED.equals(after.reasonCode)||after.headRecord==null||!head.recordDigest.equals(after.headRecord.recordDigest))
                throw new IOException("P7_FRESH_ROTATION_STAGE_OUTCOME");
            return sha256FileHex(marker);
        }
    }

    static String verifyFreshRestoredRotationStageRehearsal(Context context,Context assets,char[] oldPassword,char[] newPassword,
            long se,long we,java.util.function.BooleanSupplier current,String expected,FreshRestoreRead reader)throws Exception{
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper()||reader==null)throw new IOException("P7_FRESH_ROTATION_COLD");
        File root=defaultControlRoot(context).getCanonicalFile();
        var keys=AndroidKeyStoreBackend.INSTANCE;
        try(var lock=acquireExistingControlLock(root)){
            requireFreshRestoreFence(root,lock,se,we,current);
            var state=probeLocked(context,root,keys,FaultInjector.NONE);
            if(!FRESH_ROTATION_STAGED.equals(state.reasonCode)||state.headRecord==null||state.installation==null)
                throw new IOException("P7_FRESH_ROTATION_STATE");
            var install=state.installation;
            var claim=readOrdinaryResumeClaimLocked(context,root,install,keys,false);
            requireFreshRestoreAuth(context,root,claim,keys,oldPassword);
            var base=freshRotationBaseLocked(root,install,keys);
            var origin=readFreshRotationSourceLocked(context,root,install,base,claim,keys);
            var stage=readFreshRotationStageLocked(context,root,install,base,origin,keys);
            if(!FRESH_ROTATION_STAGED.equals(freshRotationReason(stage,base,state.headRecord,install)))
                throw new IOException("P7_FRESH_ROTATION_STATE");
            if(!stage.digest.equals(expected))throw new IOException("P7_FRESH_ROTATION_STAGE_PIN");
            var target=stage.target;
            var frame=stage.body.getJSONObject("auth");
            byte[] material=keys.aeadDecrypt(install.aeadKeyAlias,Base64.decode(frame.getString("iv"),Base64.NO_WRAP),
                    Base64.decode(frame.getString("ciphertext"),Base64.NO_WRAP),freshRotationAuthAad(install.installationId,base.recordDigest,target.generationId));
            try{
                if(!KanataP7CredentialAuthMaterial.verifyPassword(material,newPassword)
                        || KanataP7CredentialAuthMaterial.verifyPassword(material,oldPassword))
                    throw new IOException("P7_FRESH_ROTATION_AUTH");
            }finally{Arrays.fill(material,(byte)0);}
            verifyFreshVaultCandidates(root,claim,stage,oldPassword,newPassword,true);
            verifyFreshVaultWrongPasswords(root,claim,stage,oldPassword,newPassword);
            System.loadLibrary("sqlcipher");
            try{verifyMigratedRotationDb(root,target,oldPassword,1);throw new IOException("P7_FRESH_ROTATION_OLD_ACCEPTED");}
            catch(javax.crypto.AEADBadTagException expectedWrongKey){}
            for(var reg:new GenerationRegistration[]{stage.previous,stage.target}){
                requireFreshRestoreFence(root,lock,se,we,current);
                char[] password=reg==target?newPassword:oldPassword;
                byte[] kek=null,dek=null,raw=null;
                try{
                    var header=KanataKeyEnvelope.readHeader(new android.util.AtomicFile(generationEnvelopeFile(root,reg.generationId)));
                    kek=KanataP7NativeCredentialKdf.derive(password,header.getString("salt"));dek=KanataKeyEnvelope.unwrap(kek,header);
                    raw=KanataKeyEnvelope.rawSqlCipherKey(dek);
                    try(var db=net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(generationDbFile(root,reg.generationId).getPath(),
                            raw,null,net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY|net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS,(unused,error)->{},null)){
                        verifyMigratedLiveDataset(db,reg.datasetIdentity,1);reader.read(reg==target,db);
                    }
                }finally{for(byte[] secret:new byte[][]{kek,dek,raw})if(secret!=null)Arrays.fill(secret,(byte)0);}
            }
            requireFreshRestoreFence(root,lock,se,we,current);
            if(!stage.digest.equals(readFreshRotationStageLocked(context,root,install,base,origin,keys).digest))
                throw new IOException("P7_FRESH_ROTATION_STAGE_CHANGED");
            return stage.digest;
        }
    }

    private static final String FRESH_ROTATION_KIND="ordinary-firstgen-native-rotation-rehearsal";
    private static final String FRESH_ROTATION_SCOPE="p7-firstgen-native-rotation-v1";
    private static final String FRESH_ROTATION_OWNER="native-ordinary-firstgen-rotation";
    private static final List<String> FRESH_ROTATION_PARTICIPANTS=List.of("auth","passwords","kanata-sqlite");
    private static final String FRESH_ROTATION_PREPARED="P7_ORDINARY_FIRSTGEN_ROTATION_PREPARED_VETO";
    private static final String FRESH_ROTATION_DECIDED="P7_ORDINARY_FIRSTGEN_ROTATION_DECIDED_VETO";
    private static final String FRESH_ROTATION_FINALIZED="P7_ORDINARY_FIRSTGEN_ROTATION_FINALIZED_VETO";
    private static final String FRESH_ROTATION_VERIFIED="ordinary-firstgen-rotation-verified.v1";

    private static ControlRecord freshRotationBaseLocked(File root,InstallationRegistry install,KeyBackend keys)throws Exception{
        var marker=new File(root,FRESH_ROTATION_STAGE);
        P7CredentialFilePin.capture(marker);
        var body=verifyAuthenticatedEnvelopeBytes(readBoundedFile(marker,MAX_CONTROL_FILE_BYTES),keys,FaultInjector.NONE,
                install.hmacKeyAlias,install.installationId,FRESH_ROTATION_STAGE);
        return readImmutableRestorePredecessor(root,install,keys,body.getString("head"));
    }

    static String freshRotationStageDigest(Context context,Context assets,String expectedHead)throws Exception{
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        var root=defaultControlRoot(context).getCanonicalFile();var keys=AndroidKeyStoreBackend.INSTANCE;
        try(var lock=acquireExistingControlLock(root)){
            var state=probeLocked(context,root,keys,FaultInjector.NONE);
            if(!state.blocked||state.headRecord==null||state.installation==null||!state.headRecord.recordDigest.equals(expectedHead)
                    ||!List.of(FRESH_ROTATION_STAGED,FRESH_ROTATION_PREPARED,FRESH_ROTATION_DECIDED).contains(state.reasonCode))
                throw new IOException("P7_FRESH_ROTATION_STATE");
            var claim=readOrdinaryResumeClaimLocked(context,root,state.installation,keys,false);
            var base=freshRotationBaseLocked(root,state.installation,keys);
            var origin=readFreshRotationSourceLocked(context,root,state.installation,base,claim,keys);
            return readFreshRotationStageLocked(context,root,state.installation,base,origin,keys,state.headRecord).digest;
        }
    }

    private static String freshRotationTxn(FreshRotationStage stage){return "txn-firstgen-rotation-"+stage.digest.substring(0,32);}

    private static String freshRotationReason(FreshRotationStage stage,ControlRecord base,ControlRecord head,InstallationRegistry install)throws Exception{
        if(base.recordDigest.equals(head.recordDigest))return FRESH_ROTATION_STAGED;
        String txn=freshRotationTxn(stage);
        if(!FRESH_ROTATION_KIND.equals(head.kind)||!FRESH_ROTATION_SCOPE.equals(head.scope)||!FRESH_ROTATION_OWNER.equals(head.ownerId)
                || !txn.equals(head.txnId)||head.epoch!=base.epoch+1||head.protocolVersion!=PROTOCOL_VERSION
                || !install.installationId.equals(head.installationId)||head.abortOnly||!head.participants.equals(FRESH_ROTATION_PARTICIPANTS)
                || !head.inputDigest.equals(stage.digest)||!head.payloadId.isEmpty()||!sameGenerationRegistration(head.previousGeneration,stage.previous)
                || !head.cleanupPendingParticipants.isEmpty()||!head.cleanupCompletedParticipants.isEmpty())throw new IOException("P7_FRESH_ROTATION_HEAD_BINDING");
        if(head.sequence==base.sequence+1&&STATE_GATE.equals(head.state)&&DIR_NONE.equals(head.decisionDirection)
                &&head.preparedDigest.isEmpty()&&head.targetGeneration==null&&base.activeGenerationId.equals(head.activeGenerationId))
            return FRESH_ROTATION_STAGED;
        String prepared=computePreparedDigest(install.installationId,txn,false,stage.digest,FRESH_ROTATION_SCOPE,
                FRESH_ROTATION_PARTICIPANTS,stage.previous,stage.target);
        if(!prepared.equals(head.preparedDigest)||!sameGenerationRegistration(head.targetGeneration,stage.target))
            throw new IOException("P7_FRESH_ROTATION_HEAD_BINDING");
        if(head.sequence==base.sequence+2&&STATE_PREPARED.equals(head.state)&&DIR_NONE.equals(head.decisionDirection)
                &&base.activeGenerationId.equals(head.activeGenerationId))return FRESH_ROTATION_PREPARED;
        if((DIR_TARGET.equals(head.decisionDirection)&&stage.target.generationId.equals(head.activeGenerationId))
                ||(DIR_PREVIOUS.equals(head.decisionDirection)&&stage.previous.generationId.equals(head.activeGenerationId))){
            if(head.sequence==base.sequence+3&&STATE_DECISION.equals(head.state))return FRESH_ROTATION_DECIDED;
            if(head.sequence==base.sequence+4&&STATE_FINALIZED.equals(head.state))return FRESH_ROTATION_FINALIZED;
        }
        throw new IOException("P7_FRESH_ROTATION_HEAD_BINDING");
    }

    private static GenerationRegistration freshRotationChosen(FreshRotationStage stage,ControlRecord head)throws Exception{
        if(DIR_TARGET.equals(head.decisionDirection))return stage.target;
        if(DIR_PREVIOUS.equals(head.decisionDirection))return stage.previous;
        throw new IOException("P7_FRESH_ROTATION_DIRECTION");
    }

    private static JSONObject freshRotationReceipt(FreshRotationStage stage,ControlRecord head)throws Exception{
        if(!STATE_DECISION.equals(head.state))throw new IOException("P7_FRESH_ROTATION_DECISION");
        var selected=freshRotationChosen(stage,head);
        return new JSONObject().put("format",1).put("installation",head.installationId).put("decision",head.recordDigest)
                .put("stage",stage.digest).put("prepared",head.preparedDigest).put("direction",head.decisionDirection)
                .put("generation",selected.generationId).put("db",selected.dbSha256Hex).put("envelope",selected.envelopeSha256Hex)
                .put("vault",DIR_TARGET.equals(head.decisionDirection)?stage.vault.target:stage.vault.previous);
    }

    private static void verifyFreshRotationReceiptLocked(File root,FreshRotationStage stage,ControlRecord base,ControlRecord head,
            InstallationRegistry install,KeyBackend keys)throws Exception{
        var marker=new File(root,FRESH_ROTATION_VERIFIED);P7CredentialFilePin.capture(marker);
        var body=verifyAuthenticatedEnvelopeBytes(readBoundedFile(marker,4096),keys,FaultInjector.NONE,install.hmacKeyAlias,
                install.installationId,FRESH_ROTATION_VERIFIED);
        var decided=readImmutableRestorePredecessor(root,install,keys,body.getString("decision"));
        if(!FRESH_ROTATION_DECIDED.equals(freshRotationReason(stage,base,decided,install))
                ||(!STATE_DECISION.equals(head.state)&&!STATE_FINALIZED.equals(head.state))
                ||(STATE_DECISION.equals(head.state)&&!decided.recordDigest.equals(head.recordDigest))
                ||(STATE_FINALIZED.equals(head.state)&&head.sequence!=decided.sequence+1)
                ||!head.txnId.equals(decided.txnId)||!head.preparedDigest.equals(decided.preparedDigest)
                ||!head.decisionDirection.equals(decided.decisionDirection)||!head.activeGenerationId.equals(decided.activeGenerationId)
                ||!freshRotationReceipt(stage,decided).toString().equals(body.toString()))
            throw new IOException("P7_FRESH_ROTATION_RECEIPT");
    }

    private static void requireFreshRotationTargetAuth(FreshRotationStage stage,ControlRecord base,InstallationRegistry install,
            KeyBackend keys,char[] password)throws Exception{
        if(password==null)throw new IOException("P7_FRESH_ROTATION_AUTH");
        var frame=stage.body.getJSONObject("auth");
        byte[] material=keys.aeadDecrypt(install.aeadKeyAlias,Base64.decode(frame.getString("iv"),Base64.NO_WRAP),
                Base64.decode(frame.getString("ciphertext"),Base64.NO_WRAP),
                freshRotationAuthAad(install.installationId,base.recordDigest,stage.target.generationId));
        try{if(!KanataP7CredentialAuthMaterial.verifyPassword(material,password))throw new IOException("P7_FRESH_ROTATION_AUTH");}
        finally{Arrays.fill(material,(byte)0);}
    }

    private static ControlRecord publishFreshRotationStateLocked(Context context,File root,StableControlLock lock,
            InstallationRegistry install,ControlRecord base,FreshRotationStage stage,ControlRecord before,String nextState,String direction,
            LockedWork<Void> fence)throws Exception{
        var keys=AndroidKeyStoreBackend.INSTANCE;
        fence.run();
        boolean gate=STATE_GATE.equals(nextState);
        if(STATE_FINALIZED.equals(nextState)){
            if(!STATE_DECISION.equals(before.state)||!before.decisionDirection.equals(direction))throw new IOException("P7_FRESH_ROTATION_DIRECTION");
            verifyFreshRotationReceiptLocked(root,stage,base,before,install,keys);
        }
        validateLegalEdge(before,nextState,direction,false,before.preparedDigest,stage.previous,gate?null:stage.target);
        String txn=freshRotationTxn(stage);
        String digest=gate?"":computePreparedDigest(install.installationId,txn,false,stage.digest,FRESH_ROTATION_SCOPE,
                FRESH_ROTATION_PARTICIPANTS,stage.previous,stage.target);
        var next=new ControlRecord(PROTOCOL_VERSION,install.installationId,before.sequence+1,txn,FRESH_ROTATION_KIND,
                FRESH_ROTATION_SCOPE,FRESH_ROTATION_PARTICIPANTS,FRESH_ROTATION_OWNER,base.epoch+1,nextState,direction,false,digest,
                stage.previous,gate?null:stage.target,DIR_TARGET.equals(direction)?stage.target.generationId:
                DIR_PREVIOUS.equals(direction)?stage.previous.generationId:base.activeGenerationId,stage.digest,"",
                "ordinary-firstgen-rehearsal-rotation",System.currentTimeMillis(),"");
        String expected=freshRotationReason(stage,base,next,install);
        var fault=new FaultInjector(){
            @Override public void beforeRename(String label)throws IOException{
                if(!"record".equals(label)&&!"head".equals(label))return;
                try{
                    fence.run();var now=probeLocked(context,root,keys,FaultInjector.NONE);
                    if(now.headRecord==null||!before.recordDigest.equals(now.headRecord.recordDigest))throw new IOException("P7_FRESH_ROTATION_CAS");
                }catch(Exception refused){throw new IOException("P7_FRESH_ROTATION_CAS",refused);}
            }
        };
        String saved=persistImmutableRecordLocked(root,keys,fault,install.hmacKeyAlias,install.installationId,next);
        persistAuthoritativeHeadLocked(root,keys,fault,install.hmacKeyAlias,next,saved);
        var after=probeLocked(context,root,keys,FaultInjector.NONE);
        if(!after.blocked||after.headRecord==null||!saved.equals(after.headRecord.recordDigest)||!expected.equals(after.reasonCode))
            throw new IOException("P7_FRESH_ROTATION_CAS_OUTCOME");
        return after.headRecord;
    }

    enum FreshRotationPhase { PREPARE,DECIDE_TARGET,DECIDE_PREVIOUS,VERIFY,FINALIZE,READ_FINALIZED }

    // The old verifier is used only for PREPARE / explicit previous recovery.
    // After decisions, the selected credential is the only admitted one.
    static ControlRecord advanceFreshRestoredRotationRehearsal(Context context,Context assets,char[] password,char[] candidate,
            long se,long we,java.util.function.BooleanSupplier current,String expectedHead,String expectedStage,
            FreshRotationPhase phase,FreshRestoreRead reader)throws Exception{
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper()||phase==null||expectedHead==null||expectedStage==null
                ||(phase==FreshRotationPhase.READ_FINALIZED)!=(reader!=null))throw new IOException("P7_FRESH_ROTATION_PHASE");
        File root=defaultControlRoot(context).getCanonicalFile();var keys=AndroidKeyStoreBackend.INSTANCE;
        try(var lock=acquireExistingControlLock(root)){
            requireFreshRestoreFence(root,lock,se,we,current);
            var state=probeLocked(context,root,keys,FaultInjector.NONE);
            if(!state.blocked||state.installation==null||state.headRecord==null||!expectedHead.equals(state.headRecord.recordDigest)
                    ||!List.of(FRESH_ROTATION_STAGED,FRESH_ROTATION_PREPARED,FRESH_ROTATION_DECIDED,FRESH_ROTATION_FINALIZED).contains(state.reasonCode))
                throw new IOException("P7_FRESH_ROTATION_STATE");
            var head=state.headRecord;var install=state.installation;
            var claim=readOrdinaryResumeClaimLocked(context,root,install,keys,false);
            var base=freshRotationBaseLocked(root,install,keys);
            var origin=readFreshRotationSourceLocked(context,root,install,base,claim,keys);
            var stage=readFreshRotationStageLocked(context,root,install,base,origin,keys);
            if(!stage.digest.equals(expectedStage))throw new IOException("P7_FRESH_ROTATION_STAGE_PIN");
            LockedWork<Void> fence=()->{
                requireFreshRestoreFence(root,lock,se,we,current);
                var observed=readOrdinaryResumeClaimLocked(context,root,install,keys,false);
                if(!claim.same(observed)||!ordinaryWriterPreparationMatches(context,root,install,claim.record,observed,keys)
                        ||!ordinaryActiveRehearsalMatches(context,root,install,claim.record,observed,keys))
                    throw new IOException("P7_FRESH_ROTATION_FENCE");
                var again=readFreshRotationSourceLocked(context,root,install,base,observed,keys);
                if(!stage.digest.equals(readFreshRotationStageLocked(context,root,install,base,again,keys).digest))
                    throw new IOException("P7_FRESH_ROTATION_FENCE");
                return null;
            };
            System.loadLibrary("sqlcipher");
            if(phase==FreshRotationPhase.PREPARE){
                if(!FRESH_ROTATION_STAGED.equals(state.reasonCode))throw new IOException("P7_FRESH_ROTATION_STATE");
                requireFreshRestoreAuth(context,root,claim,keys,password);
                requireFreshRotationTargetAuth(stage,base,install,keys,candidate);
                verifyFreshVaultCandidates(root,claim,stage,password,candidate,true);
                verifyMigratedRotationDb(root,stage.previous,password,1);verifyMigratedRotationDb(root,stage.target,candidate,1);
                if(base.recordDigest.equals(head.recordDigest))head=publishFreshRotationStateLocked(context,root,lock,install,base,stage,head,STATE_GATE,DIR_NONE,fence);
                return publishFreshRotationStateLocked(context,root,lock,install,base,stage,head,STATE_PREPARED,DIR_NONE,fence);
            }
            if(phase==FreshRotationPhase.DECIDE_TARGET||phase==FreshRotationPhase.DECIDE_PREVIOUS){
                if(!FRESH_ROTATION_PREPARED.equals(state.reasonCode))throw new IOException("P7_FRESH_ROTATION_STATE");
                requireFreshRestoreAuth(context,root,claim,keys,password);
                boolean target=phase==FreshRotationPhase.DECIDE_TARGET;
                if(target)requireFreshRotationTargetAuth(stage,base,install,keys,candidate);
                verifyFreshVaultCandidates(root,claim,stage,password,candidate,target);
                verifyMigratedRotationDb(root,target?stage.target:stage.previous,target?candidate:password,1);
                return publishFreshRotationStateLocked(context,root,lock,install,base,stage,head,STATE_DECISION,target?DIR_TARGET:DIR_PREVIOUS,fence);
            }
            boolean target=DIR_TARGET.equals(head.decisionDirection);
            if(target)requireFreshRotationTargetAuth(stage,base,install,keys,password);
            else requireFreshRestoreAuth(context,root,claim,keys,password);
            KanataP7NativeVaultSnapshot.wipe(openFreshChosenVault(root,claim,stage,target,password));
            var reg=freshRotationChosen(stage,head);
            verifyMigratedRotationDb(root,reg,password,1);
            var marker=new File(root,FRESH_ROTATION_VERIFIED);
            if(phase==FreshRotationPhase.READ_FINALIZED){
                if(!FRESH_ROTATION_FINALIZED.equals(state.reasonCode))throw new IOException("P7_FRESH_ROTATION_STATE");
                verifyFreshRotationReceiptLocked(root,stage,base,head,install,keys);
                byte[] kek=null,dek=null,raw=null;
                try{
                    var header=KanataKeyEnvelope.readHeader(new android.util.AtomicFile(generationEnvelopeFile(root,reg.generationId)));
                    kek=KanataP7NativeCredentialKdf.derive(password,header.getString("salt"));dek=KanataKeyEnvelope.unwrap(kek,header);
                    raw=KanataKeyEnvelope.rawSqlCipherKey(dek);
                    try(var db=net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(generationDbFile(root,reg.generationId).getPath(),raw,null,
                            net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY|net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS,(unused,error)->{},null)){
                        verifyMigratedLiveDataset(db,reg.datasetIdentity,1);reader.read(target,db);
                    }
                }finally{for(byte[] secret:new byte[][]{kek,dek,raw})if(secret!=null)Arrays.fill(secret,(byte)0);}
                fence.run();return head;
            }
            if(!FRESH_ROTATION_DECIDED.equals(state.reasonCode))throw new IOException("P7_FRESH_ROTATION_STATE");
            if(phase==FreshRotationPhase.FINALIZE){
                verifyFreshRotationReceiptLocked(root,stage,base,head,install,keys);
                return publishFreshRotationStateLocked(context,root,lock,install,base,stage,head,STATE_FINALIZED,head.decisionDirection,fence);
            }
            if(phase!=FreshRotationPhase.VERIFY)throw new IOException("P7_FRESH_ROTATION_PHASE");
            fence.run();
            if(lstatMode(marker)==0){
                final var decision=head;
                var fault=new FaultInjector(){
                    @Override public void beforeRename(String label)throws IOException{
                        try{fence.run();var now=probeLocked(context,root,keys,FaultInjector.NONE);
                            if(now.headRecord==null||!decision.recordDigest.equals(now.headRecord.recordDigest)||lstatMode(marker)!=0)
                                throw new IOException("P7_FRESH_ROTATION_RECEIPT_CHANGED");
                        }catch(Exception refused){throw new IOException("P7_FRESH_ROTATION_RECEIPT_CHANGED",refused);}
                    }
                };
                writeAtomicDurableVerified(marker,buildAuthenticatedEnvelope(keys,fault,install.hmacKeyAlias,install.installationId,
                        FRESH_ROTATION_VERIFIED,freshRotationReceipt(stage,head)),"p7-firstgen-rotation-verified",fault);
            }
            verifyFreshRotationReceiptLocked(root,stage,base,head,install,keys);return head;
        }
    }

    private static final String FRESH_ROTATION_RESUMED="ordinary-firstgen-rotation-resumed.v1";

    private static JSONObject freshRotationResumeBody(File root,FreshRotationStage stage,ControlRecord head)throws Exception{
        var selected=freshRotationChosen(stage,head);
        var db=P7CredentialFilePin.capture(generationDbFile(root,selected.generationId));
        var env=P7CredentialFilePin.capture(generationEnvelopeFile(root,selected.generationId));
        return new JSONObject().put("format",1).put("installation",head.installationId).put("head",head.recordDigest)
                .put("stage",stage.digest).put("direction",head.decisionDirection).put("generation",selected.generationId)
                .put("envelope",selected.envelopeSha256Hex).put("dbDevice",db.device).put("dbInode",db.inode)
                .put("envDevice",env.device).put("envInode",env.inode)
                .put("receipt",sha256Hex(readBoundedFile(new File(root,FRESH_ROTATION_VERIFIED),4096)));
    }

    private static void verifyFreshRotationResumeLocked(File root,InstallationRegistry install,FreshRotationStage stage,
            ControlRecord head,KeyBackend keys)throws Exception{
        verifyOrdinaryActiveImmutableMaterial(root,freshRotationChosen(stage,head));
        var marker=new File(root,FRESH_ROTATION_RESUMED);P7CredentialFilePin.capture(marker);
        var body=verifyAuthenticatedEnvelopeBytes(readBoundedFile(marker,4096),keys,FaultInjector.NONE,install.hmacKeyAlias,
                install.installationId,FRESH_ROTATION_RESUMED);
        if(!freshRotationResumeBody(root,stage,head).toString().equals(body.toString()))
            throw new IOException("P7_FRESH_ROTATION_RESUME_BINDING");
    }

    // Only the selected finalized native credential can unlock this signed
    // rehearsal worker. The old restored source and unchosen copy stay pinned.
    static FreshRestoredConversationSession openFreshRotatedConversationSession(Context context,Context assets,
            char[] password,long se,long we,java.util.function.BooleanSupplier foreground,String expectedHead,String expectedStage)throws Exception{
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper()||foreground==null)
            throw new IOException("P7_FRESH_ROTATION_COMMAND");
        File root=defaultControlRoot(context).getCanonicalFile();var keys=AndroidKeyStoreBackend.INSTANCE;
        byte[] kek=null,dek=null,raw=null;boolean transferred=false;
        try(var lock=acquireExistingControlLock(root)){
            requireFreshRestoreFence(root,lock,se,we,foreground);
            var state=probeLocked(context,root,keys,FaultInjector.NONE);
            if(!state.blocked||!FRESH_ROTATION_FINALIZED.equals(state.reasonCode)||state.headRecord==null||state.installation==null
                    ||(expectedHead!=null&&!expectedHead.equals(state.headRecord.recordDigest)))throw new IOException("P7_FRESH_ROTATION_COMMAND_STATE");
            var head=state.headRecord;var install=state.installation;
            var claim=readOrdinaryResumeClaimLocked(context,root,install,keys,false);
            var base=freshRotationBaseLocked(root,install,keys);
            var origin=readFreshRotationSourceLocked(context,root,install,base,claim,keys);
            var stage=readFreshRotationStageLocked(context,root,install,base,origin,keys,head);
            if(expectedStage!=null&&!stage.digest.equals(expectedStage))throw new IOException("P7_FRESH_ROTATION_STAGE_PIN");
            verifyFreshRotationReceiptLocked(root,stage,base,head,install,keys);
            if(DIR_TARGET.equals(head.decisionDirection))requireFreshRotationTargetAuth(stage,base,install,keys,password);
            else requireFreshRestoreAuth(context,root,claim,keys,password);
            KanataP7NativeVaultSnapshot.wipe(openFreshVaultLane(resolveFreshVaultLaneLocked(context,root,state,keys,password,false),keys,password));
            var reg=freshRotationChosen(stage,head);
            var file=generationDbFile(root,reg.generationId);var env=generationEnvelopeFile(root,reg.generationId);
            var header=KanataKeyEnvelope.readHeader(new android.util.AtomicFile(env));
            kek=KanataP7NativeCredentialKdf.derive(password,header.getString("salt"));dek=KanataKeyEnvelope.unwrap(kek,header);
            raw=KanataKeyEnvelope.rawSqlCipherKey(dek);System.loadLibrary("sqlcipher");
            try(var db=net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(file.getPath(),raw,null,
                    net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY|net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS,(unused,error)->{},null)){
                if(!db.isReadOnly())throw new IOException("P7_FRESH_ROTATION_DB");
                verifyMigratedLiveDataset(db,reg.datasetIdentity,1);
            }
            var marker=new File(root,FRESH_ROTATION_RESUMED);
            if(lstatMode(marker)==0){
                var body=freshRotationResumeBody(root,stage,head);
                var fault=new FaultInjector(){
                    @Override public void beforeRename(String label)throws IOException{
                        try{requireFreshRestoreFence(root,lock,se,we,foreground);var again=probeLocked(context,root,keys,FaultInjector.NONE);
                            if(!FRESH_ROTATION_FINALIZED.equals(again.reasonCode)||again.headRecord==null
                                    ||!head.recordDigest.equals(again.headRecord.recordDigest)||lstatMode(marker)!=0
                                    ||!body.toString().equals(freshRotationResumeBody(root,stage,head).toString()))
                                throw new IOException("P7_FRESH_ROTATION_RESUME_CHANGED");
                            KanataP7FirstGenerationStage.verifySealedMaterial(root,reg);
                        }catch(Exception refused){throw new IOException("P7_FRESH_ROTATION_RESUME_CHANGED",refused);}
                    }
                };
                writeAtomicDurableVerified(marker,buildAuthenticatedEnvelope(keys,fault,install.hmacKeyAlias,
                        install.installationId,FRESH_ROTATION_RESUMED,body),"p7-firstgen-rotation-resumed",fault);
            }
            verifyFreshRotationResumeLocked(root,install,stage,head,keys);
            var pinned=new java.util.LinkedHashMap<File,String>();
            for(String name:new String[]{HEAD_FILE_NAME,INSTALLATION_FILE_NAME,
                    FRESH_ROTATION_STAGE,FRESH_ROTATION_VERIFIED,FRESH_ROTATION_RESUMED,ORDINARY_ACTIVE_REHEARSAL,
                    ORDINARY_WRITER_PREPARATION,ORDINARY_RESUME_INTENT_FILE}){var f=new File(root,name);pinned.put(f,sha256FileHex(f));}
            var other=DIR_TARGET.equals(head.decisionDirection)?stage.previous:stage.target;
            var materials=new java.util.ArrayList<>(List.of(claim.record.previousGeneration,other,reg));
            if(origin.restored!=null){
                for(String name:new String[]{FRESH_RESTORE_STAGE,FRESH_RESTORE_VERIFIED,FRESH_RESTORE_RESUMED}){
                    var f=new File(root,name);pinned.put(f,sha256FileHex(f));
                }
                materials.add(origin.restored.previous);materials.add(origin.restored.target);
            }
            for(var material:materials){
                for(var f:new File[]{generationEnvelopeFile(root,material.generationId),generationManifestFile(root,material.generationId)})
                    pinned.put(f,sha256FileHex(f));
                if(!reg.generationId.equals(material.generationId)){var f=generationDbFile(root,material.generationId);pinned.put(f,sha256FileHex(f));}
            }
            var auth=new File(generationDir(root,claim.record.activeGenerationId),ORDINARY_REHEARSAL_AUTH_FILE);pinned.put(auth,sha256FileHex(auth));
            var dbPin=P7CredentialFilePin.capture(file);JSONObject catalog;
            try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
            }
            requireFreshRestoreFence(root,lock,se,we,foreground);
            var admitted=probeLocked(context,root,keys,FaultInjector.NONE);
            if(!FRESH_ROTATION_FINALIZED.equals(admitted.reasonCode)||admitted.headRecord==null||!head.recordDigest.equals(admitted.headRecord.recordDigest))
                throw new IOException("P7_FRESH_ROTATION_COMMAND_OUTCOME");
            var session=new FreshRestoredConversationSession(context,root,head,reg,lock,se,we,foreground,raw,catalog,pinned,dbPin,FRESH_ROTATION_FINALIZED);
            transferred=true;return session;
        }finally{for(byte[] secret:new byte[][]{kek,dek})if(secret!=null)Arrays.fill(secret,(byte)0);if(!transferred&&raw!=null)Arrays.fill(raw,(byte)0);}
    }

    static boolean isFinalizedFreshRestoreRehearsal(Context context,Context assets) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        var state=probe(context,defaultControlRoot(context),null,null);
        return state.blocked&&state.headRecord!=null&&FRESH_RESTORE_FINALIZED.equals(state.reasonCode);
    }

    // Signed disposable native host only. Password is borrowed only during
    // admission; subsequent operations own the derived raw key on one worker.
    static FreshRestoredConversationSession openFreshRestoredConversationSession(Context context,Context assets,
            char[] password,long se,long we,java.util.function.BooleanSupplier foreground) throws Exception {
        return openFreshRestoredConversationSession(context,assets,password,se,we,foreground,null,null);
    }

    private static FreshRestoredConversationSession openFreshRestoredConversationSession(Context context,Context assets,
            char[] password,long se,long we,java.util.function.BooleanSupplier foreground,
            String expectedHead,String expectedStage) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper()||foreground==null)
            throw new IOException("P7_FRESH_RESTORE_COMMAND");
        File root=defaultControlRoot(context).getCanonicalFile();
        var keys=AndroidKeyStoreBackend.INSTANCE;
        byte[] kek=null,dek=null,raw=null;
        boolean transferred=false;
        try(var lock=acquireExistingControlLock(root)){
            requireFreshRestoreFence(root,lock,se,we,foreground);
            var state=probeLocked(context,root,keys,FaultInjector.NONE);
            if(!state.blocked||!FRESH_RESTORE_FINALIZED.equals(state.reasonCode)||state.headRecord==null
                    ||(expectedHead!=null&&!state.headRecord.recordDigest.equals(expectedHead)))throw new IOException("P7_FRESH_RESTORE_FINALIZED_REQUIRED");
            var head=state.headRecord;var install=state.installation;
            var claim=readOrdinaryResumeClaimLocked(context,root,install,keys,false);
            requireFreshRestoreAuth(context,root,claim,keys,password);
            verifyFreshSourceVault(root,claim,password);
            var stage=readFreshRestoreStageLocked(context,root,install,claim.record,claim,keys,head);
            if(expectedStage!=null&&!stage.digest.equals(expectedStage))throw new IOException("P7_FRESH_RESTORE_STAGE_PIN");
            verifyFreshRestoreReceiptLocked(root,stage,claim.record,head,install,keys);
            var reg=freshRestoreChosen(stage,head);
            var file=generationDbFile(root,reg.generationId);
            var env=generationEnvelopeFile(root,reg.generationId);
            var header=KanataKeyEnvelope.readHeader(new android.util.AtomicFile(env));
            kek=KanataP7NativeCredentialKdf.derive(password,header.getString("salt"));
            dek=KanataKeyEnvelope.unwrap(kek,header);raw=KanataKeyEnvelope.rawSqlCipherKey(dek);
            System.loadLibrary("sqlcipher");
            int flags=net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS;
            try(var db=net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(file.getPath(),raw,null,
                    flags|net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY,(unused,error)->{},null)){
                if(!db.isReadOnly())throw new IOException("P7_FRESH_RESTORE_DB");
                verifyMigratedLiveDataset(db,reg.datasetIdentity,1);
            }
            var marker=new File(root,FRESH_RESTORE_RESUMED);
            if(lstatMode(marker)==0){
                var body=freshRestoreResumeBody(root,stage,head);
                var fault=new FaultInjector(){
                    @Override public void beforeRename(String label)throws IOException{
                        if(!"p7-firstgen-restore-resumed".equals(label))return;
                        try{
                            requireFreshRestoreFence(root,lock,se,we,foreground);
                            var again=probeLocked(context,root,keys,FaultInjector.NONE);
                            if(again.headRecord==null||!head.recordDigest.equals(again.headRecord.recordDigest)
                                    ||lstatMode(marker)!=0||!body.toString().equals(freshRestoreResumeBody(root,stage,head).toString()))
                                throw new IOException("P7_FRESH_RESTORE_RESUME_CHANGED");
                            KanataP7FirstGenerationStage.verifySealedMaterial(root,reg);
                        }catch(Exception refused){throw new IOException("P7_FRESH_RESTORE_RESUME_CHANGED",refused);}
                    }
                };
                writeAtomicDurableVerified(marker,buildAuthenticatedEnvelope(keys,fault,install.hmacKeyAlias,
                        install.installationId,FRESH_RESTORE_RESUMED,body),"p7-firstgen-restore-resumed",fault);
            }
            verifyFreshRestoreResumeLocked(root,install,stage,head,keys);
            var pinned=new java.util.LinkedHashMap<File,String>();
            var other=DIR_TARGET.equals(head.decisionDirection)?stage.previous:stage.target;
            for(File material:new File[]{new File(root,HEAD_FILE_NAME),new File(root,INSTALLATION_FILE_NAME),
                    new File(root,FRESH_RESTORE_STAGE),new File(root,FRESH_RESTORE_VERIFIED),marker,
                    new File(root,ORDINARY_ACTIVE_REHEARSAL),new File(root,ORDINARY_WRITER_PREPARATION),new File(root,ORDINARY_RESUME_INTENT_FILE),
                    generationEnvelopeFile(root,claim.record.activeGenerationId),generationManifestFile(root,claim.record.activeGenerationId),
                    new File(generationDir(root,claim.record.activeGenerationId),ORDINARY_REHEARSAL_AUTH_FILE),
                    generationDbFile(root,claim.record.activeGenerationId),generationDbFile(root,other.generationId),
                    generationEnvelopeFile(root,other.generationId),generationManifestFile(root,other.generationId),
                    env,generationManifestFile(root,reg.generationId)})
                pinned.put(material,sha256FileHex(material));
            var dbPin=P7CredentialFilePin.capture(file);
            JSONObject catalog;
            try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
            }
            requireFreshRestoreFence(root,lock,se,we,foreground);
            var admitted=probeLocked(context,root,keys,FaultInjector.NONE);
            if(!FRESH_RESTORE_FINALIZED.equals(admitted.reasonCode)||admitted.headRecord==null
                    ||!head.recordDigest.equals(admitted.headRecord.recordDigest))
                throw new IOException("P7_FRESH_RESTORE_COMMAND_OUTCOME");
            var session=new FreshRestoredConversationSession(context,root,head,reg,lock,se,we,foreground,
                    raw,catalog,pinned,dbPin,FRESH_RESTORE_FINALIZED);
            transferred=true;
            return session;
        }finally{
            for(byte[] secret:new byte[][]{kek,dek})if(secret!=null)Arrays.fill(secret,(byte)0);
            if(!transferred&&raw!=null)Arrays.fill(raw,(byte)0);
        }
    }

    // Existing test-only one-shot entry delegates to the exact same worker path.
    static Object executeFreshRestoredRehearsal(Context context,Context assets,char[] password,long se,long we,
            java.util.function.BooleanSupplier foreground,String expectedHead,String expectedStage,
            KanataP7NativeChatCommand.Request command) throws Exception {
        if(expectedHead==null||expectedStage==null)throw new IOException("P7_FRESH_RESTORE_COMMAND");
        try(var session=openFreshRestoredConversationSession(context,assets,password,se,we,foreground,expectedHead,expectedStage)){
            return session.execute(command);
        }
    }

    static final class FreshRestoredConversationSession implements NativeReplySession {
        private final Context context;
        private final File root;
        private final ControlRecord head;
        private final GenerationRegistration reg;
        private final long se,we,lockDev,lockIno;
        private final java.util.function.BooleanSupplier foreground;
        private final byte[] raw;
        private final JSONObject catalog;
        private final java.util.Map<File,String> pinned;
        private final P7CredentialFilePin dbPin;
        private final String finalizedReason;
        private final Thread worker=Thread.currentThread();
        private boolean closed,inOperation;
        private String repeatVaultRevision;
        private KanataP7NativePrivateReply.Plan privateReplyPlan;

        private FreshRestoredConversationSession(Context context,File root,ControlRecord head,GenerationRegistration reg,
                StableControlLock lock,long se,long we,java.util.function.BooleanSupplier foreground,byte[] raw,
                JSONObject catalog,java.util.Map<File,String> pinned,P7CredentialFilePin dbPin,String finalizedReason){
            this.context=context;this.root=root;this.head=head;this.reg=reg;this.finalizedReason=finalizedReason;
            this.se=se;this.we=we;this.lockDev=lock.dev;this.lockIno=lock.ino;
            this.foreground=foreground;this.raw=raw;this.catalog=catalog;this.pinned=java.util.Map.copyOf(pinned);this.dbPin=dbPin;
        }
        private boolean live(){return !closed&&foreground.getAsBoolean();}
        private void fence(StableControlLock lock,File file)throws Exception{
            requireFreshRestoreFence(root,lock,se,we,this::live);
            if(lock.dev!=lockDev||lock.ino!=lockIno||!sameOrdinaryFileIdentity(dbPin,P7CredentialFilePin.capture(file)))
                throw new IOException("P7_FRESH_RESTORE_COMMAND_REVOKED");
            for(var material:pinned.entrySet())
                if(!material.getValue().equals(sha256FileHex(material.getKey())))
                    throw new IOException("P7_FRESH_RESTORE_COMMAND_REVOKED");
        }
        private void requireFinalized()throws Exception{
            var state=probeLocked(context,root,AndroidKeyStoreBackend.INSTANCE,FaultInjector.NONE);
            if(!finalizedReason.equals(state.reasonCode)||state.headRecord==null
                    ||!head.recordDigest.equals(state.headRecord.recordDigest)||!reg.generationId.equals(state.headRecord.activeGenerationId))
                throw new IOException("P7_FRESH_RESTORE_COMMAND_OUTCOME");
            if(REPEAT_RESTORE_FINALIZED.equals(finalizedReason)){
                var lane=repeatVaultLaneLocked(context,root,state,AndroidKeyStoreBackend.INSTANCE,null,false);
                if(repeatVaultRevision==null||!repeatVaultRevision.equals(freshVaultFrameDigest(
                        readFreshVaultLane(lane,AndroidKeyStoreBackend.INSTANCE,null).frame)))
                    throw new IOException("P7_REPEAT_VAULT_SESSION_REVOKED");
            }
        }
        Object execute(KanataP7NativeChatCommand.Request command)throws Exception{
            if(Thread.currentThread()!=worker||closed||inOperation)throw new IOException("P7_FRESH_RESTORE_SESSION_REVOKED");
            if(command==null||!java.util.List.of(KanataP7NativeChatCommand.Kind.READ_CONVERSATION,
                    KanataP7NativeChatCommand.Kind.SEND_MESSAGE,KanataP7NativeChatCommand.Kind.LIST_WORLDS,
                    KanataP7NativeChatCommand.Kind.LIST_CONVERSATIONS,KanataP7NativeChatCommand.Kind.LIST_CARDS,KanataP7NativeChatCommand.Kind.LIST_ACTORS,KanataP7NativeChatCommand.Kind.INSPECT_CONVERSATION_KIND,KanataP7NativeChatCommand.Kind.INSPECT_LIFE_BINDING,KanataP7NativeChatCommand.Kind.INSPECT_USAGE_TOTALS).contains(command.kind())
                    && !KanataP7NativeChatCommand.isDirectoryMutation(command)&&!KanataP7NativeChatCommand.isDirectoryInspect(command))
                throw new IOException("P7_FRESH_RESTORE_COMMAND");
            return executePinned(command,null,null,null);
        }
        @Override public Object backup(RotatedConversationSession.BackupRead exporter)throws Exception{
            if(exporter==null)throw new IOException("P7_FRESH_RESTORE_READ_REQUIRED");
            return executePinned(null,exporter,null,null);
        }
        @Override public Object backupPinned(String expectedHead,String expectedDb,RotatedConversationSession.BackupRead exporter)throws Exception{
            return backup(pinBackup(head.recordDigest,generationDbFile(root,reg.generationId),expectedHead,expectedDb,exporter));
        }
        @Override public KanataP7NativePrivateReply.Plan preparePrivateReply(String world,String conversation,String source,KanataP7NativeDeferredReply.Claim deferredClaim)throws Exception{
            if(closed||Thread.currentThread()!=worker||privateReplyPlan!=null)
                throw new IOException("P7_PRIVATE_REPLY_SESSION_REFUSED");
            privateReplyPlan=(KanataP7NativePrivateReply.Plan)backup((db,guard)->KanataP7NativePrivateReply.prepare(
                    KanataP7NativeTurnSqlTransaction.observe(db,catalog),guard,world,conversation,source,deferredClaim));
            return privateReplyPlan;
        }
        private void requirePlan(KanataP7NativePrivateReply.Plan plan)throws IOException{
            if(closed||Thread.currentThread()!=worker||plan==null||privateReplyPlan!=plan||inOperation)
                throw new IOException("P7_PRIVATE_REPLY_SESSION_REFUSED");
        }
        @Override public KanataP7NativePrivateReply.Receipt commitPrivateReply(KanataP7NativePrivateReply.Plan plan)throws Exception{
            requirePlan(plan);privateReplyPlan=null;
            return (KanataP7NativePrivateReply.Receipt)executePinned(null,null,plan,null);
        }
        @Override public Object commitFullReplyRehearsal(KanataP7NativePrivateReply.Plan plan,RotatedConversationSession.FullReplyWrite writer)throws Exception{
            requirePlan(plan);if(writer==null)throw new IOException("P7_PRIVATE_REPLY_SESSION_REFUSED");
            privateReplyPlan=null;
            return executePinned(null,null,plan,writer);
        }
        @Override public Object writeFullReplyUsageRehearsal(KanataP7NativePrivateReply.Plan plan,RotatedConversationSession.FullReplyWrite writer)throws Exception{
            requirePlan(plan);if(writer==null)throw new IOException("P7_PRIVATE_REPLY_SESSION_REFUSED");
            return executePinned(null,null,plan,writer);
        }
        private Object executePinned(KanataP7NativeChatCommand.Request command,RotatedConversationSession.BackupRead exporter,
                KanataP7NativePrivateReply.Plan plan,RotatedConversationSession.FullReplyWrite writer)throws Exception{
            return executePinned(command,exporter,plan,writer,null,null);
        }
        @Override public Object executeGroupRoleRehearsal(Context assets,KanataP7NativeReplyContextRehearsal.GroupRoleWrite role)throws Exception{
            KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
            if(role==null||privateReplyPlan!=null)throw new IOException("P7_GROUP_ROLE_REFUSED");
            return executePinned(null,null,null,null,assets,role);
        }
        private Object executePinned(KanataP7NativeChatCommand.Request command,RotatedConversationSession.BackupRead exporter,
                KanataP7NativePrivateReply.Plan plan,RotatedConversationSession.FullReplyWrite writer,Context assets,
                KanataP7NativeReplyContextRehearsal.GroupRoleWrite role)throws Exception{
            return executePinned(command,exporter,plan,writer,assets,role,null);
        }

        @Override public void executeScopedWriteRehearsal(Context assets,KanataP7NativeScopedWrite life)throws Exception{
            KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
            if(life==null||!life.current().getAsBoolean()||!scopedWriteAllowed(life,privateReplyPlan))throw new IOException("P7_SCOPED_WRITE_REFUSED");
            if(!Boolean.TRUE.equals(executePinned(null,null,null,null,assets,null,life)))
                throw new IOException("P7_SCOPED_WRITE_REFUSED");            if(life instanceof KanataP7NativeDeferredReply.FailureWrite)privateReplyPlan=null;
        }
        private Object executePinned(KanataP7NativeChatCommand.Request command,RotatedConversationSession.BackupRead exporter,
                KanataP7NativePrivateReply.Plan plan,RotatedConversationSession.FullReplyWrite writer,Context assets,
                KanataP7NativeReplyContextRehearsal.GroupRoleWrite role,KanataP7NativeScopedWrite life)throws Exception{
            if(Thread.currentThread()!=worker||closed||inOperation||
                    (command==null?0:1)+(exporter==null?0:1)+(plan==null?0:1)+(role==null?0:1)+(life==null?0:1)!=1||(writer!=null&&plan==null))
                throw new IOException("P7_FRESH_RESTORE_SESSION_REVOKED");
            inOperation=true;
            File file=generationDbFile(root,reg.generationId);
            try(var lock=acquireExistingControlLock(root)){
                fence(lock,file);requireFinalized();
                verifyScopedCardPin(life,head.recordDigest,file);
                int flags=net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS;
                boolean writing=life!=null||plan!=null||role!=null||KanataP7NativeChatCommand.isWriting(command);
                Object result;
                try(var db=net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(file.getPath(),raw,null,flags|
                        (writing?net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READWRITE:net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY),
                        (unused,error)->{},null)){
                    if(db.isReadOnly()==writing)throw new IOException("P7_FRESH_RESTORE_DB");
                    if(writing)db.setForeignKeyConstraintsEnabled(true);
                    verifyMigratedLiveDataset(db,reg.datasetIdentity,1);
                    KanataP7NativeTurnWrite.Guard guard=()->{
                        fence(lock,file);
                        if(!db.isOpen()||(life!=null&&!life.current().getAsBoolean()))throw new IOException("P7_FRESH_RESTORE_COMMAND_REVOKED");
                    };
                    guard.check();
                    if(exporter!=null){
                        var sourcePin=P7CredentialFilePin.capture(file);
                        String digest=sha256FileHex(file);
                        result=exporter.export(db,guard);
                        guard.check();
                        if(!db.isReadOnly()||db.inTransaction()||!sourcePin.equals(P7CredentialFilePin.capture(file))
                                ||!digest.equals(sha256FileHex(file)))throw new IOException("P7_FRESH_RESTORE_BACKUP_CHANGED");
                    }else if(!writing){result=KanataP7NativeChatCommand.isDirectoryInspect(command)?KanataP7NativeDirectorySqlTransaction.execute(db,catalog,guard,command):KanataP7NativeConversationQuery.readAuthenticated(db,catalog,command,context,guard);guard.check();}
                    else{
                        try(var mode=db.rawQuery("PRAGMA journal_mode",new Object[0])){
                            if(!mode.moveToFirst()||!"delete".equalsIgnoreCase(mode.getString(0))||mode.moveToNext())
                                throw new IOException("P7_FRESH_RESTORE_JOURNAL");
                        }
                        db.beginTransactionNonExclusive();
                        try{
                            var tx=KanataP7NativeTurnSqlTransaction.bind(db,catalog);
                            if(life!=null)result=recordScopedWritePinned(context,db,catalog,guard,life);
                            else if(role!=null)result=role.attempt()!=null?
                                    KanataP7NativeReplyContextRehearsal.recordGroupRoleUsagePinned(context,assets,db,catalog,guard,role):
                                    KanataP7NativeReplyContextRehearsal.commitGroupRolePinned(context,assets,db,catalog,guard,role);
                            else if(writer!=null){
                                var actual=KanataP7NativePrivateReply.prepare(tx,guard,plan.world(),plan.conversation(),plan.source(),plan.deferredClaim());
                                if(!plan.equals(actual))throw new IOException("P7_PRIVATE_REPLY_CONTEXT_STALE");
                                result=writer.commit(db,guard,plan);
                            }else if(plan!=null)result=KanataP7NativePrivateReply.commit(tx,guard,plan);
                            else result=KanataP7NativeChatCommand.isDirectoryMutation(command)?KanataP7NativeDirectorySqlTransaction.execute(db,catalog,guard,command):KanataP7NativeTurnWrite.saveFresh(tx,guard,command);
                            guard.check();db.setTransactionSuccessful();
                        }finally{db.endTransaction();}
                    }
                }
                fence(lock,file);requireFinalized();
                if(life!=null&&!life.current().getAsBoolean())throw new IOException("P7_SCOPED_WRITE_REVOKED");
                return result;
            }catch(Exception|LinkageError refused){close();throw refused;}
            finally{inOperation=false;}
        }
        @Override public void close(){
            if(Thread.currentThread()!=worker)throw new IllegalStateException("P7_FRESH_RESTORE_WRONG_WORKER");
            if(!closed){closed=true;privateReplyPlan=null;Arrays.fill(raw,(byte)0);}
        }
    }

    private static ControlRecord publishFreshRestoreStateLocked(Context context, File root, StableControlLock lock,
            OrdinaryResumeClaim claim, FreshRestoreStage stage, ControlRecord before, String nextState,
            String direction, LockedWork<Void> fence) throws Exception {
        var keys = AndroidKeyStoreBackend.INSTANCE;
        var install=claim.install;
        fence.run();
        boolean gate=STATE_GATE.equals(nextState);
        if (STATE_FINALIZED.equals(nextState)) {
            if (!STATE_DECISION.equals(before.state) || !before.decisionDirection.equals(direction))
                throw new IOException("P7_FRESH_RESTORE_DIRECTION");
            verifyFreshRestoreReceiptLocked(root,stage,claim.record,before,install,keys);
        }
        validateLegalEdge(before,nextState,direction,false,before.preparedDigest,stage.previous,gate?null:stage.target);
        String txn=freshRestoreTxn(stage);
        String digest=gate?"":computePreparedDigest(install.installationId,txn,false,stage.digest,FRESH_RESTORE_SCOPE,
                FRESH_RESTORE_PARTICIPANTS,stage.previous,stage.target);
        var next=new ControlRecord(PROTOCOL_VERSION,install.installationId,before.sequence+1,txn,FRESH_RESTORE_KIND,
                FRESH_RESTORE_SCOPE,FRESH_RESTORE_PARTICIPANTS,FRESH_RESTORE_OWNER,claim.record.epoch+1,
                nextState,direction,false,digest,stage.previous,gate?null:stage.target,
                DIR_TARGET.equals(direction)?stage.target.generationId:DIR_PREVIOUS.equals(direction)?stage.previous.generationId:claim.record.activeGenerationId,
                stage.digest,"","ordinary-firstgen-rehearsal-restore",System.currentTimeMillis(),"");
        String expectedReason=freshRestoreReason(stage,claim.record,next,install);
        var fault=new FaultInjector(){
            @Override public void beforeRename(String label)throws IOException{
                if(!"record".equals(label)&&!"head".equals(label))return;
                try{
                    fence.run();
                    var state=probeLocked(context,root,keys,FaultInjector.NONE);
                    if(state.headRecord==null || !before.recordDigest.equals(state.headRecord.recordDigest)
                            || !stage.digest.equals(readFreshRestoreStageLocked(context,root,install,claim.record,claim,keys).digest))
                        throw new IOException("P7_FRESH_RESTORE_CAS_CHANGED");
                }catch(Exception refused){throw new IOException("P7_FRESH_RESTORE_CAS_CHANGED",refused);}
            }
        };
        String stored=persistImmutableRecordLocked(root,keys,fault,install.hmacKeyAlias,install.installationId,next);
        persistAuthoritativeHeadLocked(root,keys,fault,install.hmacKeyAlias,next,stored);
        var after=probeLocked(context,root,keys,FaultInjector.NONE);
        if(!after.blocked||after.headRecord==null||!stored.equals(after.headRecord.recordDigest)||!expectedReason.equals(after.reasonCode))
            throw new IOException("P7_FRESH_RESTORE_CAS_OUTCOME");
        return after.headRecord;
    }

    enum FreshRestorePhase { PREPARE, DECIDE_TARGET, DECIDE_PREVIOUS, VERIFY, FINALIZE, READ_FINALIZED }

    // Direct signed native rehearsal only; no renderer route. Authorization is
    // pinned to the exact current HEAD/stage. A separate process verifies a
    // decided image before FINALIZED can be published.
    static ControlRecord advanceFreshRestoreRehearsal(Context context, Context assets, char[] password, long se, long we,
            java.util.function.BooleanSupplier current, String expectedHead, String expectedStage,
            FreshRestorePhase phase, FreshRestoreRead reader) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper() || phase==null || expectedHead==null
                || expectedStage==null || (phase==FreshRestorePhase.READ_FINALIZED)!=(reader!=null))
            throw new IOException("P7_FRESH_RESTORE_PHASE");
        File root=defaultControlRoot(context).getCanonicalFile();
        var keys=AndroidKeyStoreBackend.INSTANCE;
        try(var lock=acquireExistingControlLock(root)){
            requireFreshRestoreFence(root,lock,se,we,current);
            var state=probeLocked(context,root,keys,FaultInjector.NONE);
            if(!state.blocked||state.installation==null||state.headRecord==null||!expectedHead.equals(state.headRecord.recordDigest)
                    || !List.of(FRESH_RESTORE_STAGED,FRESH_RESTORE_PREPARED,FRESH_RESTORE_DECIDED,FRESH_RESTORE_FINALIZED).contains(state.reasonCode))
                throw new IOException("P7_FRESH_RESTORE_STATE");
            var claim=readOrdinaryResumeClaimLocked(context,root,state.installation,keys,false);
            requireFreshRestoreAuth(context,root,claim,keys,password);
            var stage=readFreshRestoreStageLocked(context,root,state.installation,claim.record,claim,keys);
            if(!stage.digest.equals(expectedStage))throw new IOException("P7_FRESH_RESTORE_STAGE_PIN");
            LockedWork<Void> fence=()->{
                requireFreshRestoreFence(root,lock,se,we,current);
                var observed=readOrdinaryResumeClaimLocked(context,root,claim.install,keys,false);
                if(!claim.same(observed) || !ordinaryWriterPreparationMatches(context,root,claim.install,claim.record,observed,keys)
                        || !ordinaryActiveRehearsalMatches(context,root,claim.install,claim.record,observed,keys)
                        || !stage.digest.equals(readFreshRestoreStageLocked(context,root,claim.install,claim.record,observed,keys).digest))
                    throw new IOException("P7_FRESH_RESTORE_FENCE");
                return null;
            };
            var head=state.headRecord;
            System.loadLibrary("sqlcipher");
            if(phase==FreshRestorePhase.PREPARE){
                if(!FRESH_RESTORE_STAGED.equals(state.reasonCode))throw new IOException("P7_FRESH_RESTORE_PREPARE_STATE");
                verifyMigratedRotationDb(root,stage.previous,password,1);verifyMigratedRotationDb(root,stage.target,password,1);
                if(claim.record.recordDigest.equals(head.recordDigest))
                    head=publishFreshRestoreStateLocked(context,root,lock,claim,stage,head,STATE_GATE,DIR_NONE,fence);
                if(!STATE_GATE.equals(head.state))throw new IOException("P7_FRESH_RESTORE_PREPARE_STATE");
                return publishFreshRestoreStateLocked(context,root,lock,claim,stage,head,STATE_PREPARED,DIR_NONE,fence);
            }
            if(phase==FreshRestorePhase.DECIDE_TARGET || phase==FreshRestorePhase.DECIDE_PREVIOUS){
                if(!FRESH_RESTORE_PREPARED.equals(state.reasonCode))throw new IOException("P7_FRESH_RESTORE_PREPARED_REQUIRED");
                boolean target=phase==FreshRestorePhase.DECIDE_TARGET;
                verifyMigratedRotationDb(root,target?stage.target:stage.previous,password,1);
                return publishFreshRestoreStateLocked(context,root,lock,claim,stage,head,STATE_DECISION,target?DIR_TARGET:DIR_PREVIOUS,fence);
            }
            if(phase==FreshRestorePhase.READ_FINALIZED){
                if(!FRESH_RESTORE_FINALIZED.equals(state.reasonCode))throw new IOException("P7_FRESH_RESTORE_FINALIZED_REQUIRED");
                verifyFreshRestoreReceiptLocked(root,stage,claim.record,head,claim.install,keys);
                var reg=freshRestoreChosen(stage,head);
                var header=KanataKeyEnvelope.readHeader(new android.util.AtomicFile(generationEnvelopeFile(root,reg.generationId)));
                byte[] kek=null,dek=null,raw=null;
                try{
                    kek=KanataP7NativeCredentialKdf.derive(password,header.getString("salt"));
                    dek=KanataKeyEnvelope.unwrap(kek,header);raw=KanataKeyEnvelope.rawSqlCipherKey(dek);
                    try(var db=net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(generationDbFile(root,reg.generationId).getPath(),
                            raw,null,net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY
                            |net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS,(unused,error)->{},null)){
                        verifyMigratedLiveDataset(db,reg.datasetIdentity,1);
                        reader.read(DIR_TARGET.equals(head.decisionDirection),db);
                    }
                }finally{for(byte[] secret:new byte[][]{kek,dek,raw})if(secret!=null)Arrays.fill(secret,(byte)0);}
                fence.run();
                return head;
            }
            if(!FRESH_RESTORE_DECIDED.equals(state.reasonCode))throw new IOException("P7_FRESH_RESTORE_DECIDED_REQUIRED");
            var chosen=freshRestoreChosen(stage,head);
            verifyMigratedRotationDb(root,chosen,password,1);
            var receipt=new File(root,FRESH_RESTORE_VERIFIED);
            if(phase==FreshRestorePhase.FINALIZE){
                verifyFreshRestoreReceiptLocked(root,stage,claim.record,head,claim.install,keys);
                return publishFreshRestoreStateLocked(context,root,lock,claim,stage,head,STATE_FINALIZED,head.decisionDirection,fence);
            }
            if(phase!=FreshRestorePhase.VERIFY)throw new IOException("P7_FRESH_RESTORE_PHASE");
            fence.run();
            if(lstatMode(receipt)==0){
                final var decisionHead=head;
                var fault=new FaultInjector(){
                    @Override public void beforeRename(String label)throws IOException{
                        try{
                            fence.run();var now=probeLocked(context,root,keys,FaultInjector.NONE);
                            if(now.headRecord==null||!decisionHead.recordDigest.equals(now.headRecord.recordDigest)||lstatMode(receipt)!=0)
                                throw new IOException("P7_FRESH_RESTORE_RECEIPT_CHANGED");
                        }catch(Exception e){throw new IOException("P7_FRESH_RESTORE_RECEIPT_CHANGED",e);}
                    }
                };
                writeAtomicDurableVerified(receipt,buildAuthenticatedEnvelope(keys,fault,claim.install.hmacKeyAlias,
                        claim.install.installationId,FRESH_RESTORE_VERIFIED,freshRestoreReceipt(stage,head)),
                        "p7-firstgen-restore-verified",fault);
            }
            verifyFreshRestoreReceiptLocked(root,stage,claim.record,head,claim.install,keys);
            return head;
        }
    }

    private static final String MIGRATED_RESTORE_STAGE = "ordinary-migrated-restore-stage.v1";
    private static final String MIGRATED_RESTORE_KIND = "ordinary-migrated-portable-restore-rehearsal";
    private static final String MIGRATED_RESTORE_SCOPE = "p7-portable-restore-v1";
    private static final String MIGRATED_RESTORE_OWNER = "native-ordinary-migrated-restore";
    private static final String MIGRATED_RESTORE_PENDING = "P7_MIGRATED_RESTORE_PREPARED_VETO";
    private static final String MIGRATED_RESTORE_DECIDED = "P7_MIGRATED_RESTORE_DECIDED_VETO";
    private static final String MIGRATED_RESTORE_FINALIZED = "P7_MIGRATED_RESTORE_FINALIZED_VETO";
    private static final String MIGRATED_RESTORE_VERIFIED = "ordinary-migrated-restore-verified.v1";
    private static final String MIGRATED_RESTORE_RESUMED = "ordinary-migrated-restore-resumed.v1";
    private static final List<String> MIGRATED_RESTORE_PARTICIPANTS = List.of("kanata-sqlite");

    // The existing authenticated portable decoder owns only the new target key.
    // No live database key, renderer, URI grant, or production profile is exposed.
    interface MigratedRestoreDecoder {
        String decode(java.io.InputStream source, File unpublishedTarget, byte[] newTargetRawKey) throws Exception;
    }

    private record MigratedRestoreStage(ControlRecord predecessor, GenerationRegistration previous,
            GenerationRegistration target, JSONObject body, String digest, String txn, long version) {}

    private static ControlRecord readImmutableRestorePredecessor(File root, InstallationRegistry install,
            KeyBackend keys, String digest) throws Exception {
        if (!digest.matches("[a-f0-9]{64}")) throw new IOException("P7_RESTORE_PREDECESSOR");
        File file = new File(new File(root, RECORDS_DIR_NAME), digest + ".json");
        P7CredentialFilePin.capture(file);
        var bytes = readBoundedFile(file, MAX_CONTROL_FILE_BYTES);
        if (!digest.equals(sha256Hex(bytes))) throw new IOException("P7_RESTORE_PREDECESSOR");
        return ControlRecord.fromCanonicalJson(verifyAuthenticatedEnvelopeBytes(bytes, keys, FaultInjector.NONE,
                install.hmacKeyAlias, install.installationId, "record"), digest);
    }

    private record RestorePredecessor(GenerationRegistration generation, long version,
            MigratedRotationStage rotation) {}

    private static void requireNoMigrationRotationArtifacts(File root) throws Exception {
        for (String name : new String[]{MIGRATED_ROTATION_INTENT, MIGRATED_ROTATION_PREPARED, MIGRATED_ROTATION_FRAME, MIGRATED_ROTATION_RESUMED})
            if (lstatMode(new File(root, name)) != 0) throw new IOException("P7_RESTORE_ROTATION_CONFLICT");
    }

    private static RestorePredecessor restorePredecessorLocked(Context context, File root,
            InstallationRegistry install, KeyBackend keys, ControlRecord predecessor) throws Exception {
        if ("genesis".equals(predecessor.kind)) {
            requireNoMigrationRotationArtifacts(root);
            verifyLegacyMigrationProofLocked(context, root, install, predecessor, keys);
            long version = verifyLegacyMigrationActiveLocked(context, root, install, predecessor, keys);
            return new RestorePredecessor(predecessor.previousGeneration, version, null);
        }
        var rotation = readMigratedRotationStageLocked(context, root, install, keys, predecessor);
        if (!MIGRATED_ROTATION_FINALIZED_REASON.equals(migratedRotationRecordReason(rotation, predecessor, install)))
            throw new IOException("P7_RESTORE_PREDECESSOR");
        return new RestorePredecessor(migratedRotationChosen(rotation, predecessor), rotation.version, rotation);
    }

    private static String requireRestorePredecessorCredentials(Context context, Context assets, File root,
            ControlRecord predecessor, InstallationRegistry install, KeyBackend keys, char[] password) throws Exception {
        var source = restorePredecessorLocked(context, root, install, keys, predecessor);
        if (source.rotation != null)
            return requireChosenCredentials(context, assets, root, source.rotation, predecessor, install, keys, password);
        var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
        var slots = prefs.getAll();
        String verifier = KanataP7PersistedAuthProbe.stableSlotFromSnapshot(slots);
        if (!KanataP7PreviousVaultReplayProbe.verifiesOrdinaryCredentialSnapshot(context, assets, password, slots))
            throw new IOException("P7_RESTORE_AUTH");
        var proof = verifyLegacyMigrationProofLocked(context, root, install, predecessor, keys);
        var reg = source.generation;
        if (!proof.getString("authDigest").equals(KanataP7LegacyMigrationCandidate.authDigest(verifier)))
            throw new IOException("P7_RESTORE_AUTH_CHANGED");
        var scope = KanataP7EnrollmentAuthRecord.Scope.genesis(context.getPackageName(), install.installationId,
                reg.generationId, reg.datasetIdentity, reg.envelopeSha256Hex);
        byte[] auth = readQaFreshVerifier(new File(generationDir(root, reg.generationId), LEGACY_MIGRATION_AUTH),
                install.aeadKeyAlias, legacyMigrationAad(install.installationId, reg.generationId), keys, scope);
        try {
            if (!verifier.equals(new String(auth, StandardCharsets.US_ASCII))
                    || !KanataP7PreviousVaultReplayProbe.sameCredentialSlots(slots, prefs.getAll()))
                throw new IOException("P7_RESTORE_AUTH_CHANGED");
            return migratedVaultDigest(slots);
        } finally { Arrays.fill(auth, (byte) 0); }
    }

    // Native-only advisory preflight for restore, excluding already-restored
    // or pending states. Authentication and exact predecessor are rechecked
    // under the stable lock during actual staging.
    static boolean isPortableRestoreRehearsal(Context context, Context assets, AuthoritativeState state) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, assets);
        if (state == null || !state.blocked || state.headRecord == null) return false;
        if (MIGRATED_ROTATION_FINALIZED_REASON.equals(state.reasonCode)) return true;
        if (ORDINARY_ACTIVE_REASON.equals(state.reasonCode)) return isOrdinaryActiveBackupRehearsal(context,assets,state);
        if (!LEGACY_MIGRATION_REASON.equals(state.reasonCode)) return false;
        File root = defaultControlRoot(context).getCanonicalFile();
        try (var lock = acquireExistingControlLock(root)) {
            var keys = AndroidKeyStoreBackend.INSTANCE;
            var actual = probeLocked(context, root, keys, FaultInjector.NONE);
            if (!LEGACY_MIGRATION_REASON.equals(actual.reasonCode) || actual.headRecord == null || actual.installation == null
                    || !state.headRecord.recordDigest.equals(actual.headRecord.recordDigest)) return false;
            restorePredecessorLocked(context, root, actual.installation, keys, actual.headRecord);
            return true;
        }
    }

    private static MigratedRestoreStage readMigratedRestoreStageLocked(Context context, File root,
            InstallationRegistry install, KeyBackend keys) throws Exception {
        return readMigratedRestoreStageLocked(context, root, install, keys, null);
    }

    private static MigratedRestoreStage readMigratedRestoreStageLocked(Context context, File root,
            InstallationRegistry install, KeyBackend keys, ControlRecord observed) throws Exception {
        File marker = new File(root, MIGRATED_RESTORE_STAGE);
        P7CredentialFilePin.capture(marker);
        var bytes = readBoundedFile(marker, MAX_CONTROL_FILE_BYTES);
        var body = verifyAuthenticatedEnvelopeBytes(bytes, keys, FaultInjector.NONE, install.hmacKeyAlias,
                install.installationId, MIGRATED_RESTORE_STAGE);
        var predecessor = readImmutableRestorePredecessor(root, install, keys, body.getString("predecessor"));
        var source = restorePredecessorLocked(context, root, install, keys, predecessor);
        var chosen = source.generation;
        var previous = GenerationRegistration.fromJson(body.getJSONObject("previous"));
        var target = GenerationRegistration.fromJson(body.getJSONObject("target"));
        var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
        var slots = prefs.getAll();
        String verifier = KanataP7PersistedAuthProbe.stableSlotFromSnapshot(slots);
        long version = body.getLong("version");
        if (body.length() != 12 || body.getInt("format") != 1 || !install.installationId.equals(body.getString("installation"))
                || version != source.version || !body.getString("auth").equals(KanataP7LegacyMigrationCandidate.authDigest(verifier))
                || !body.getString("vault").equals(migratedVaultDigest(slots))
                || !body.getString("backupHash").matches("[a-f0-9]{64}") || body.getLong("backupBytes") <= 0
                || !body.getString("transcript").matches("[a-f0-9]{64}") || previous.absent || target.absent
                || !previous.generationId.matches("gen-[0-9a-f-]{36}") || !target.generationId.matches("gen-[0-9a-f-]{36}")
                || previous.generationId.equals(target.generationId) || chosen.generationId.equals(previous.generationId)
                || chosen.generationId.equals(target.generationId)
                || !previous.relativeDir.equals("generations/" + previous.generationId)
                || !target.relativeDir.equals("generations/" + target.generationId)
                || !body.getString("sourceHash").equals(sha256FileHex(generationDbFile(root, chosen.generationId)))
                || !previous.dbSha256Hex.equals(body.getString("sourceHash"))
                || !previous.envelopeSha256Hex.equals(chosen.envelopeSha256Hex)
                || previous.envelopeSha256Hex.equals(target.envelopeSha256Hex)
                || !previous.datasetIdentity.equals(chosen.datasetIdentity) || !target.datasetIdentity.equals(chosen.datasetIdentity)
                || !previous.schemaFingerprint.equals(chosen.schemaFingerprint) || !target.schemaFingerprint.equals(chosen.schemaFingerprint)
                || !previous.cipherProfile.equals(chosen.cipherProfile) || !target.cipherProfile.equals(chosen.cipherProfile)
                || !previous.kekBindingDomain.equals(chosen.kekBindingDomain) || !target.kekBindingDomain.equals(chosen.kekBindingDomain)
                || previous.tableCount != chosen.tableCount || target.tableCount != chosen.tableCount
                || previous.totalBusinessRows < 0 || target.totalBusinessRows < 0)
            throw new IOException("P7_RESTORE_STAGE_BINDING");
        String digest = sha256Hex(bytes);
        var stage = new MigratedRestoreStage(predecessor, previous, target, body, digest,
                "txn-native-restore-" + digest.substring(0, 32), version);
        if (lstatMode(new File(root, MIGRATED_RESTORE_RESUMED)) != 0) {
            if (observed == null || !MIGRATED_RESTORE_FINALIZED.equals(migratedRestoreRecordReason(stage, observed, install)))
                throw new IOException("P7_RESTORE_RESUME_STATE");
            verifyMigratedRestoreResumedLocked(context, root, install, stage, observed, keys);
            KanataP7FirstGenerationStage.verifySealedMaterial(root,
                    DIR_TARGET.equals(observed.decisionDirection) ? previous : target);
        } else {
            KanataP7FirstGenerationStage.verifySealedMaterial(root, previous);
            KanataP7FirstGenerationStage.verifySealedMaterial(root, target);
        }
        return stage;
    }

    private static String migratedRestoreRecordReason(MigratedRestoreStage stage, ControlRecord head,
            InstallationRegistry install) throws Exception {
        if (stage.predecessor.recordDigest.equals(head.recordDigest)) return MIGRATED_RESTORE_PENDING;
        if (!MIGRATED_RESTORE_KIND.equals(head.kind) || !MIGRATED_RESTORE_SCOPE.equals(head.scope)
                || !MIGRATED_RESTORE_OWNER.equals(head.ownerId) || !stage.txn.equals(head.txnId)
                || head.epoch != stage.predecessor.epoch + 1 || head.protocolVersion != PROTOCOL_VERSION
                || !install.installationId.equals(head.installationId) || head.abortOnly
                || !head.participants.equals(MIGRATED_RESTORE_PARTICIPANTS)
                || !head.inputDigest.equals(stage.digest) || !head.payloadId.isEmpty()
                || !sameGenerationRegistration(head.previousGeneration, stage.previous)
                || !head.cleanupPendingParticipants.isEmpty() || !head.cleanupCompletedParticipants.isEmpty())
            throw new IOException("P7_RESTORE_HEAD_BINDING");
        if (head.sequence == stage.predecessor.sequence + 1 && STATE_GATE.equals(head.state)
                && DIR_NONE.equals(head.decisionDirection) && head.preparedDigest.isEmpty()
                && head.targetGeneration == null && stage.predecessor.activeGenerationId.equals(head.activeGenerationId))
            return MIGRATED_RESTORE_PENDING;
        String digest = computePreparedDigest(install.installationId, stage.txn, false, stage.digest,
                MIGRATED_RESTORE_SCOPE, MIGRATED_RESTORE_PARTICIPANTS, stage.previous, stage.target);
        if (!digest.equals(head.preparedDigest) || !sameGenerationRegistration(head.targetGeneration, stage.target))
            throw new IOException("P7_RESTORE_HEAD_BINDING");
        if (head.sequence == stage.predecessor.sequence + 2 && STATE_PREPARED.equals(head.state)
                && DIR_NONE.equals(head.decisionDirection) && stage.predecessor.activeGenerationId.equals(head.activeGenerationId))
            return MIGRATED_RESTORE_PENDING;
        if ((DIR_TARGET.equals(head.decisionDirection) && stage.target.generationId.equals(head.activeGenerationId))
                || (DIR_PREVIOUS.equals(head.decisionDirection) && stage.previous.generationId.equals(head.activeGenerationId))) {
            if (head.sequence == stage.predecessor.sequence + 3 && STATE_DECISION.equals(head.state))
                return MIGRATED_RESTORE_DECIDED;
            if (head.sequence == stage.predecessor.sequence + 4 && STATE_FINALIZED.equals(head.state))
                return MIGRATED_RESTORE_FINALIZED;
        }
        throw new IOException("P7_RESTORE_HEAD_BINDING");
    }

    private static ControlRecord publishMigratedRestorePreparationLocked(Context context, File root,
            StableControlLock lock, MigratedRestoreStage stage, InstallationRegistry install,
            ControlRecord before, String nextState, LockedWork<Void> credentialFence) throws Exception {
        if (!STATE_GATE.equals(nextState) && !STATE_PREPARED.equals(nextState))
            throw new IOException("P7_RESTORE_PREPARE_STATE");
        return publishMigratedRestoreStateLocked(context, root, lock, stage, install, before, nextState, DIR_NONE, credentialFence);
    }

    private static ControlRecord publishMigratedRestoreStateLocked(Context context, File root,
            StableControlLock lock, MigratedRestoreStage stage, InstallationRegistry install,
            ControlRecord before, String nextState, String direction, LockedWork<Void> credentialFence) throws Exception {
        var keys = AndroidKeyStoreBackend.INSTANCE;
        credentialFence.run();
        boolean gate = STATE_GATE.equals(nextState);
        if (STATE_FINALIZED.equals(nextState)) {
            if (!STATE_DECISION.equals(before.state) || !before.decisionDirection.equals(direction))
                throw new IOException("P7_RESTORE_DIRECTION");
            verifyMigratedRestoreDecisionReceiptLocked(context, root, stage, install, keys, before);
        }
        validateLegalEdge(before, nextState, direction, false, before.preparedDigest, stage.previous, gate ? null : stage.target);
        String digest = gate ? "" : computePreparedDigest(install.installationId, stage.txn, false, stage.digest,
                MIGRATED_RESTORE_SCOPE, MIGRATED_RESTORE_PARTICIPANTS, stage.previous, stage.target);
        var next = new ControlRecord(PROTOCOL_VERSION, install.installationId, before.sequence + 1, stage.txn,
                MIGRATED_RESTORE_KIND, MIGRATED_RESTORE_SCOPE, MIGRATED_RESTORE_PARTICIPANTS, MIGRATED_RESTORE_OWNER,
                stage.predecessor.epoch + 1, nextState, direction, false, digest, stage.previous, gate ? null : stage.target,
                DIR_TARGET.equals(direction) ? stage.target.generationId :
                        DIR_PREVIOUS.equals(direction) ? stage.previous.generationId : stage.predecessor.activeGenerationId,
                stage.digest, "", "ordinary-rehearsal-restore", System.currentTimeMillis(), "");
        String expectedReason = migratedRestoreRecordReason(stage, next, install);
        var fence = new FaultInjector() {
            @Override public void beforeRename(String label) throws IOException {
                if (!"record".equals(label) && !"head".equals(label)) return;
                try {
                    credentialFence.run();
                    var now = probeLocked(context, root, keys, FaultInjector.NONE);
                    if (!isP7CredentialControlLockCurrent(root, lock) || now.headRecord == null
                            || !before.recordDigest.equals(now.headRecord.recordDigest)
                            || !stage.digest.equals(readMigratedRestoreStageLocked(context, root, install, keys).digest))
                        throw new IOException("P7_RESTORE_CAS_CHANGED");
                } catch (Exception failure) { throw new IOException("P7_RESTORE_CAS_CHANGED", failure); }
            }
        };
        String stored = persistImmutableRecordLocked(root, keys, fence, install.hmacKeyAlias, install.installationId, next);
        persistAuthoritativeHeadLocked(root, keys, fence, install.hmacKeyAlias, next, stored);
        var after = probeLocked(context, root, keys, FaultInjector.NONE);
        if (!after.blocked || after.headRecord == null || !stored.equals(after.headRecord.recordDigest)
                || !expectedReason.equals(after.reasonCode)) throw new IOException("P7_RESTORE_CAS_OUTCOME");
        return after.headRecord;
    }

    private static long restoreBusinessCount(net.zetetic.database.sqlcipher.SQLiteDatabase db, JSONObject tables) throws Exception {
        long total = 0;
        for (var names = tables.keys(); names.hasNext();) {
            String table = names.next();
            if (!table.matches("[a-z_]+")) throw new IOException("P7_RESTORE_CATALOG");
            try (var row = db.rawQuery("SELECT count(*) FROM " + table, new Object[0])) {
                if (!row.moveToFirst() || row.getLong(0) < 0) throw new IOException("P7_RESTORE_CATALOG");
                total = Math.addExact(total, row.getLong(0));
                if (row.moveToNext()) throw new IOException("P7_RESTORE_CATALOG");
            }
        }
        return total;
    }

    static ControlRecord prepareMigratedRestoreRehearsal(Context context, Context testAssets,
            char[] password, long sqliteEpoch, long writerEpoch, java.util.function.BooleanSupplier foreground,
            java.io.InputStream alreadyOwnedBackup, long bytes, String expectedHash, MigratedRestoreDecoder decoder,
            boolean interruptBeforeHead) throws Exception {
        return prepareMigratedRestoreRehearsal(context, testAssets, password, sqliteEpoch, writerEpoch,
                foreground, alreadyOwnedBackup, bytes, expectedHash, decoder, interruptBeforeHead, null);
    }

    // SAF selection pins the exact predecessor across the external Activity.
    static ControlRecord prepareMigratedRestoreRehearsal(Context context, Context testAssets,
            char[] password, long sqliteEpoch, long writerEpoch, java.util.function.BooleanSupplier foreground,
            java.io.InputStream alreadyOwnedBackup, long bytes, String expectedHash, MigratedRestoreDecoder decoder,
            boolean interruptBeforeHead, String expectedPredecessor) throws Exception {
        if (alreadyOwnedBackup == null) throw new IOException("P7_RESTORE_SOURCE");
        try (var input = new java.io.FilterInputStream(alreadyOwnedBackup) {
            private boolean closed;
            @Override public void close() throws IOException {
                if (closed) return;
                closed = true;
                super.close();
            }
        }) {
            KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, testAssets);
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper() || foreground == null
                    || !foreground.getAsBoolean() || input == null || decoder == null || bytes <= 0
                    || bytes > 16L * 1024 * 1024 || expectedHash == null || !expectedHash.matches("[a-f0-9]{64}"))
                throw new IOException("P7_RESTORE_SOURCE");
            var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
            String verifier = KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll());
            if (!KanataP7PersistedAuthProbe.verifyValue(verifier, password)) throw new IOException("P7_RESTORE_AUTH");
            JSONObject tables=KanataP7LegacyMigrationCatalogAsset.ordinary(context,testAssets).getJSONObject("expectedCounts");
            File root = defaultControlRoot(context).getCanonicalFile();
            var keys = AndroidKeyStoreBackend.INSTANCE;
            try (var lock = acquireExistingControlLock(root)) {
                Runnable life = () -> { if (!foreground.getAsBoolean()) throw new IllegalStateException("P7_RESTORE_REVOKED"); };
                requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, life);
                var state = probeLocked(context, root, keys, FaultInjector.NONE);
                if (!state.blocked || state.installation == null || state.headRecord == null
                        || (!MIGRATED_ROTATION_FINALIZED_REASON.equals(state.reasonCode)
                            && !LEGACY_MIGRATION_REASON.equals(state.reasonCode))
                        || (expectedPredecessor != null && !expectedPredecessor.equals(state.headRecord.recordDigest)))
                    throw new IOException("P7_RESTORE_STATE");
                var install = state.installation;
                var head = state.headRecord;
                var predecessor = restorePredecessorLocked(context, root, install, keys, head);
                String vault = requireRestorePredecessorCredentials(context, testAssets, root, head, install, keys, password);
                var chosen = predecessor.generation;
                var sourceDb = generationDbFile(root, chosen.generationId);
                var sourceEnv = generationEnvelopeFile(root, chosen.generationId);
                var sourcePin = P7CredentialFilePin.capture(sourceDb);
                var envPin = P7CredentialFilePin.capture(sourceEnv);
                String sourceHash = sha256FileHex(sourceDb);
                File marker = new File(root, MIGRATED_RESTORE_STAGE);
                if (lstatMode(marker) != 0) throw new IOException("P7_RESTORE_STAGE_EXISTS");
                String headHash = sha256Hex(readBoundedFile(new File(root, HEAD_FILE_NAME), MAX_CONTROL_FILE_BYTES));
                String installationHash = sha256Hex(readBoundedFile(new File(root, INSTALLATION_FILE_NAME), MAX_CONTROL_FILE_BYTES));
                LockedWork<Void> fenceCheck = () -> {
                    requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, life);
                    if (predecessor.rotation == null) restorePredecessorLocked(context, root, install, keys, head);
                    if (!headHash.equals(sha256Hex(readBoundedFile(new File(root, HEAD_FILE_NAME), MAX_CONTROL_FILE_BYTES)))
                            || !installationHash.equals(sha256Hex(readBoundedFile(new File(root, INSTALLATION_FILE_NAME), MAX_CONTROL_FILE_BYTES)))
                            || !sourcePin.equals(P7CredentialFilePin.capture(sourceDb))
                            || !envPin.equals(P7CredentialFilePin.capture(sourceEnv))
                            || !vault.equals(migratedVaultDigest(prefs.getAll())))
                        throw new IOException("P7_RESTORE_SOURCE_CHANGED");
                    return null;
                };
                var guard = (KanataP7BoundedDocumentInput.OwnerGuard) () -> {
                    try { fenceCheck.run(); } catch (Exception failure) { throw new IOException("P7_RESTORE_REVOKED", failure); }
                };
                guard.assertCurrent();
                var fault = new FaultInjector() {
                    @Override public void beforeRename(String label) throws IOException { guard.assertCurrent(); }
                };
                String previousId = "gen-" + UUID.randomUUID(), targetId = "gen-" + UUID.randomUUID();
                File previousDir = generationDir(root, previousId), targetDir = generationDir(root, targetId);
                java.nio.file.Files.createDirectory(previousDir.toPath());
                java.nio.file.Files.createDirectory(targetDir.toPath());
                java.nio.file.Files.copy(sourceDb.toPath(), generationDbFile(root, previousId).toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS);
                java.nio.file.Files.copy(sourceEnv.toPath(), generationEnvelopeFile(root, previousId).toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS);
                long previousRows, targetRows;
                byte[] kek = null, dek = null, raw = null, newKek = null, newDek = null, newRaw = null, borrowed = null;
                String transcript;
                try {
                    System.loadLibrary("sqlcipher");
                    var oldHeader = KanataKeyEnvelope.readHeader(new android.util.AtomicFile(sourceEnv));
                    kek = KanataP7NativeCredentialKdf.derive(password, oldHeader.getString("salt"));
                    dek = KanataKeyEnvelope.unwrap(kek, oldHeader);
                    raw = KanataKeyEnvelope.rawSqlCipherKey(dek);
                    try (var db = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(
                            generationDbFile(root, previousId).getPath(), raw, null,
                            net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY
                                    | net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS, (unused, error) -> {}, null)) {
                        verifyMigratedLiveDataset(db, chosen.datasetIdentity, predecessor.version);
                        previousRows = restoreBusinessCount(db, tables);
                    }
                    var newHeader = KanataKeyEnvelope.newHeader();
                    newKek = KanataP7NativeCredentialKdf.derive(password, newHeader.getString("salt"));
                    newDek = KanataKeyEnvelope.create(new android.util.AtomicFile(generationEnvelopeFile(root, targetId)), newHeader, newKek);
                    newRaw = KanataKeyEnvelope.rawSqlCipherKey(newDek);
                    borrowed = newRaw.clone();
                    try (var source = new KanataP7RestoreSourceSeal(input, bytes, guard)) {
                        transcript = decoder.decode(source, generationDbFile(root, targetId), borrowed);
                        if (transcript == null || !transcript.matches("[a-f0-9]{64}")
                                || !source.finish().matches(expectedHash, bytes)) throw new IOException("P7_RESTORE_SOURCE_SEAL");
                    }
                    guard.assertCurrent();
                    try (var db = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(
                            generationDbFile(root, targetId).getPath(), newRaw, null,
                            net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READWRITE
                                    | net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS, (unused, error) -> {}, null)) {
                        try (var mode = db.rawQuery("PRAGMA journal_mode=DELETE", new Object[0])) {
                            if (!mode.moveToFirst() || !"delete".equalsIgnoreCase(mode.getString(0)) || mode.moveToNext())
                                throw new IOException("P7_RESTORE_TARGET_JOURNAL");
                        }
                        verifyMigratedLiveDataset(db, chosen.datasetIdentity, predecessor.version);
                        targetRows = restoreBusinessCount(db, tables);
                    }
                } finally {
                    for (byte[] secret : new byte[][]{kek, dek, raw, newKek, newDek, newRaw, borrowed})
                        if (secret != null) Arrays.fill(secret, (byte) 0);
                }
                var previous = new GenerationRegistration(previousId, false, "generations/" + previousId, sourceHash,
                        chosen.envelopeSha256Hex, chosen.schemaFingerprint, chosen.cipherProfile, chosen.kekBindingDomain,
                        chosen.datasetIdentity, previousRows, chosen.tableCount);
                var target = new GenerationRegistration(targetId, false, "generations/" + targetId,
                        sha256FileHex(generationDbFile(root, targetId)), sha256FileHex(generationEnvelopeFile(root, targetId)),
                        chosen.schemaFingerprint, chosen.cipherProfile, chosen.kekBindingDomain, chosen.datasetIdentity,
                        targetRows, chosen.tableCount);
                sealGenerationDirectory(root, previous, fault);
                sealGenerationDirectory(root, target, fault);
                verifyMigratedRotationDb(root, previous, password, predecessor.version);
                verifyMigratedRotationDb(root, target, password, predecessor.version);
                guard.assertCurrent();
                var prior = probeLocked(context, root, keys, FaultInjector.NONE);
                if (!state.reasonCode.equals(prior.reasonCode) || prior.headRecord == null
                        || !head.recordDigest.equals(prior.headRecord.recordDigest)
                        || !sourceHash.equals(sha256FileHex(sourceDb)) || lstatMode(marker) != 0)
                    throw new IOException("P7_RESTORE_SOURCE_CHANGED");
                var body = new JSONObject().put("format", 1).put("installation", install.installationId)
                        .put("predecessor", head.recordDigest).put("sourceHash", sourceHash)
                        .put("auth", KanataP7LegacyMigrationCandidate.authDigest(verifier)).put("vault", vault)
                        .put("version", predecessor.version).put("backupHash", expectedHash).put("backupBytes", bytes)
                        .put("transcript", transcript).put("previous", previous.toJson()).put("target", target.toJson());
                writeAtomicDurableVerified(marker, buildAuthenticatedEnvelope(keys, fault, install.hmacKeyAlias,
                        install.installationId, MIGRATED_RESTORE_STAGE, body), "p7-migrated-restore-stage", fault);
                if (interruptBeforeHead) return head; // durable stage, no target decision or active switch
                var staged = readMigratedRestoreStageLocked(context, root, install, keys);
                LockedWork<Void> credentialFence = () -> {
                    requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, life);
                    if (!vault.equals(migratedVaultDigest(prefs.getAll()))) throw new IOException("P7_RESTORE_AUTH_CHANGED");
                    return null;
                };
                var gate = publishMigratedRestorePreparationLocked(context, root, lock, staged, install, head, STATE_GATE, credentialFence);
                return publishMigratedRestorePreparationLocked(context, root, lock, staged, install, gate, STATE_PREPARED, credentialFence);
            }
        }
    }

    // A cold process can finish preparation, not decide the target. Nothing
    // admits general writes and both original generations remain unchanged.
    static ControlRecord verifyPreparedMigratedRestoreRehearsal(Context context, Context testAssets,
            char[] password, long sqliteEpoch, long writerEpoch, java.util.function.BooleanSupplier foreground) throws Exception {
        return verifyPreparedMigratedRestoreRehearsal(context, testAssets, password, sqliteEpoch, writerEpoch, foreground, null);
    }

    static ControlRecord verifyPreparedMigratedRestoreRehearsal(Context context, Context testAssets,
            char[] password, long sqliteEpoch, long writerEpoch, java.util.function.BooleanSupplier foreground,
            String expectedHead) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, testAssets);
        if (foreground == null || !foreground.getAsBoolean()) throw new IOException("P7_RESTORE_REVOKED");
        var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
        String verifier = KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll());
        if (!KanataP7PersistedAuthProbe.verifyValue(verifier, password)) throw new IOException("P7_RESTORE_AUTH");
        File root = defaultControlRoot(context).getCanonicalFile();
        var keys = AndroidKeyStoreBackend.INSTANCE;
        try (var lock = acquireExistingControlLock(root)) {
            Runnable life = () -> { if (!foreground.getAsBoolean()) throw new IllegalStateException("P7_RESTORE_REVOKED"); };
            requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, life);
            var observed = probeLocked(context, root, keys, FaultInjector.NONE);
            if (!observed.blocked || !MIGRATED_RESTORE_PENDING.equals(observed.reasonCode)
                    || observed.headRecord == null || observed.installation == null
                    || (expectedHead != null && !expectedHead.equals(observed.headRecord.recordDigest)))
                throw new IOException("P7_RESTORE_STATE");
            var install = observed.installation;
            var stage = readMigratedRestoreStageLocked(context, root, install, keys);
            if (!stage.body.getString("vault").equals(requireRestorePredecessorCredentials(
                    context, testAssets, root, stage.predecessor, install, keys, password)))
                throw new IOException("P7_RESTORE_AUTH_CHANGED");
            System.loadLibrary("sqlcipher");
            verifyMigratedRotationDb(root, stage.previous, password, stage.version);
            verifyMigratedRotationDb(root, stage.target, password, stage.version);
            LockedWork<Void> fence = () -> {
                requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, life);
                if (!stage.body.getString("vault").equals(migratedVaultDigest(prefs.getAll())))
                    throw new IOException("P7_RESTORE_AUTH_CHANGED");
                return null;
            };
            var head = observed.headRecord;
            if (stage.predecessor.recordDigest.equals(head.recordDigest))
                head = publishMigratedRestorePreparationLocked(context, root, lock, stage, install, head, STATE_GATE, fence);
            if (STATE_GATE.equals(head.state))
                head = publishMigratedRestorePreparationLocked(context, root, lock, stage, install, head, STATE_PREPARED, fence);
            fence.run();
            if (!STATE_PREPARED.equals(head.state)) throw new IOException("P7_RESTORE_PREPARED_REQUIRED");
            return head;
        }
    }

    private static GenerationRegistration migratedRestoreChosen(MigratedRestoreStage stage, ControlRecord head) throws IOException {
        if (DIR_TARGET.equals(head.decisionDirection)) return stage.target;
        if (DIR_PREVIOUS.equals(head.decisionDirection)) return stage.previous;
        throw new IOException("P7_RESTORE_DIRECTION");
    }

    private static JSONObject restoreDecisionReceiptBody(MigratedRestoreStage stage, ControlRecord decision) throws Exception {
        if (!STATE_DECISION.equals(decision.state)) throw new IOException("P7_RESTORE_DECISION_REQUIRED");
        var selected = migratedRestoreChosen(stage, decision);
        return new JSONObject().put("format", 1).put("installation", decision.installationId)
                .put("decision", decision.recordDigest).put("stage", stage.digest)
                .put("prepared", decision.preparedDigest).put("direction", decision.decisionDirection)
                .put("generation", selected.generationId).put("db", selected.dbSha256Hex)
                .put("envelope", selected.envelopeSha256Hex).put("auth", stage.body.getString("auth"))
                .put("vault", stage.body.getString("vault")).put("version", stage.version);
    }

    private static void verifyMigratedRestoreDecisionReceiptLocked(Context context, File root,
            MigratedRestoreStage stage, InstallationRegistry install, KeyBackend keys, ControlRecord observed) throws Exception {
        File file = new File(root, MIGRATED_RESTORE_VERIFIED);
        P7CredentialFilePin.capture(file);
        var verified = verifyAuthenticatedEnvelopeBytes(readBoundedFile(file, 4096), keys, FaultInjector.NONE,
                install.hmacKeyAlias, install.installationId, MIGRATED_RESTORE_VERIFIED);
        var decided = readImmutableRestorePredecessor(root, install, keys, verified.getString("decision"));
        if (!MIGRATED_RESTORE_DECIDED.equals(migratedRestoreRecordReason(stage, decided, install))
                || (!STATE_DECISION.equals(observed.state) && !STATE_FINALIZED.equals(observed.state))
                || (STATE_DECISION.equals(observed.state) && !decided.recordDigest.equals(observed.recordDigest))
                || (STATE_FINALIZED.equals(observed.state) && decided.sequence + 1 != observed.sequence)
                || !decided.txnId.equals(observed.txnId) || decided.epoch != observed.epoch
                || !decided.preparedDigest.equals(observed.preparedDigest)
                || !decided.decisionDirection.equals(observed.decisionDirection)
                || !decided.activeGenerationId.equals(observed.activeGenerationId)
                || !restoreDecisionReceiptBody(stage, decided).toString().equals(verified.toString()))
            throw new IOException("P7_RESTORE_VERIFICATION_BINDING");
        if (lstatMode(new File(root, MIGRATED_RESTORE_RESUMED)) != 0)
            verifyMigratedRestoreResumedLocked(context, root, install, stage, observed, keys);
        else KanataP7FirstGenerationStage.verifySealedMaterial(root, migratedRestoreChosen(stage, observed));
    }

    private static JSONObject migratedRestoreResumeBody(Context context, File root, MigratedRestoreStage stage,
            ControlRecord head) throws Exception {
        var reg = migratedRestoreChosen(stage, head);
        var db = P7CredentialFilePin.capture(generationDbFile(root, reg.generationId));
        var env = P7CredentialFilePin.capture(generationEnvelopeFile(root, reg.generationId));
        var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
        var slots = prefs.getAll();
        String auth = KanataP7PersistedAuthProbe.stableSlotFromSnapshot(slots);
        if (!KanataP7PersistedAuthProbe.isCanonicalNativeVerifier(auth)) throw new IOException("P7_RESTORE_SESSION_AUTH");
        return new JSONObject().put("format", 1).put("head", head.recordDigest).put("installation", head.installationId)
                .put("stage", stage.digest).put("generation", reg.generationId).put("direction", head.decisionDirection)
                .put("version", stage.version).put("auth", KanataP7LegacyMigrationCandidate.authDigest(auth))
                .put("vault", migratedVaultDigest(slots)).put("dbDevice", db.device).put("dbInode", db.inode)
                .put("envDevice", env.device).put("envInode", env.inode)
                .put("receipt", sha256Hex(readBoundedFile(new File(root, MIGRATED_RESTORE_VERIFIED), 4096)));
    }

    private static void verifyMigratedRestoreResumedLocked(Context context, File root, InstallationRegistry install,
            MigratedRestoreStage stage, ControlRecord head, KeyBackend keys) throws Exception {
        if (!MIGRATED_RESTORE_FINALIZED.equals(migratedRestoreRecordReason(stage, head, install)))
            throw new IOException("P7_RESTORE_RESUME_STATE");
        verifyOrdinaryActiveImmutableMaterial(root, migratedRestoreChosen(stage, head));
        File file = new File(root, MIGRATED_RESTORE_RESUMED);
        P7CredentialFilePin.capture(file);
        var body = verifyAuthenticatedEnvelopeBytes(readBoundedFile(file, 4096), keys, FaultInjector.NONE,
                install.hmacKeyAlias, install.installationId, MIGRATED_RESTORE_RESUMED);
        if (!migratedRestoreResumeBody(context, root, stage, head).toString().equals(body.toString()))
            throw new IOException("P7_RESTORE_RESUME_BINDING");
    }

    static boolean isFinalizedMigratedRestoreRehearsal(Context context, Context testAssets) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, testAssets);
        var state = probe(context, defaultControlRoot(context), AndroidKeyStoreBackend.INSTANCE, FaultInjector.NONE);
        return state.blocked && MIGRATED_RESTORE_FINALIZED.equals(state.reasonCode);
    }

    // Native-only, same-process/worker, short-lived, single-use prepared HEAD
    // capability. A cold process without it can only recover PREVIOUS.
    static final class MigratedRestoreConfirmation {
        private final String installation, preparedHead, stageDigest;
        private final long sqliteEpoch, writerEpoch, offeredAt;
        private final java.util.function.BooleanSupplier foreground;
        private final Thread worker = Thread.currentThread();
        private final java.util.concurrent.atomic.AtomicBoolean consumed = new java.util.concurrent.atomic.AtomicBoolean();
        private MigratedRestoreConfirmation(String installation, String preparedHead, String stageDigest,
                long sqliteEpoch, long writerEpoch, java.util.function.BooleanSupplier foreground) {
            this.installation = installation; this.preparedHead = preparedHead; this.stageDigest = stageDigest;
            this.sqliteEpoch = sqliteEpoch; this.writerEpoch = writerEpoch; this.foreground = foreground;
            offeredAt = android.os.SystemClock.elapsedRealtime();
        }
        private void requireCurrent() throws IOException {
            long elapsed = android.os.SystemClock.elapsedRealtime() - offeredAt;
            if (Thread.currentThread() != worker || !foreground.getAsBoolean() || elapsed < 0L || elapsed > 30_000L)
                throw new IOException("P7_RESTORE_CONFIRMATION_EXPIRED");
        }
    }

    static MigratedRestoreConfirmation offerMigratedRestoreTargetRehearsal(Context context, Context testAssets,
            char[] password, long sqliteEpoch, long writerEpoch, java.util.function.BooleanSupplier foreground) throws Exception {
        return offerMigratedRestoreTargetRehearsal(context, testAssets, password, sqliteEpoch, writerEpoch, foreground, null);
    }

    static MigratedRestoreConfirmation offerMigratedRestoreTargetRehearsal(Context context, Context testAssets,
            char[] password, long sqliteEpoch, long writerEpoch, java.util.function.BooleanSupplier foreground,
            String expectedPreparedHead) throws Exception {
        var prepared = verifyPreparedMigratedRestoreRehearsal(context, testAssets, password, sqliteEpoch, writerEpoch,
                foreground, expectedPreparedHead);
        if (expectedPreparedHead != null && !expectedPreparedHead.equals(prepared.recordDigest))
            throw new IOException("P7_RESTORE_CONFIRMATION_CHANGED");
        File root = defaultControlRoot(context).getCanonicalFile();
        var keys = AndroidKeyStoreBackend.INSTANCE;
        try (var lock = acquireExistingControlLock(root)) {
            var observed = probeLocked(context, root, keys, FaultInjector.NONE);
            if (observed.headRecord == null || observed.installation == null
                    || !prepared.recordDigest.equals(observed.headRecord.recordDigest)
                    || !MIGRATED_RESTORE_PENDING.equals(observed.reasonCode) || !STATE_PREPARED.equals(prepared.state)
                    || !foreground.getAsBoolean()) throw new IOException("P7_RESTORE_PREPARED_REQUIRED");
            var stage = readMigratedRestoreStageLocked(context, root, observed.installation, keys);
            return new MigratedRestoreConfirmation(observed.installation.installationId, prepared.recordDigest,
                    stage.digest, sqliteEpoch, writerEpoch, foreground);
        }
    }

    static ControlRecord confirmMigratedRestoreTargetRehearsal(Context context, Context testAssets,
            char[] password, MigratedRestoreConfirmation confirmation) throws Exception {
        if (confirmation == null || !confirmation.consumed.compareAndSet(false, true))
            throw new IOException("P7_RESTORE_CONFIRMATION_REQUIRED");
        confirmation.requireCurrent();
        return decideMigratedRestoreRehearsal(context, testAssets, password, confirmation.sqliteEpoch,
                confirmation.writerEpoch, confirmation.foreground, confirmation, confirmation.preparedHead);
    }

    static ControlRecord recoverMigratedRestorePreviousRehearsal(Context context, Context testAssets,
            char[] password, long sqliteEpoch, long writerEpoch, java.util.function.BooleanSupplier foreground) throws Exception {
        return recoverMigratedRestorePreviousRehearsal(context, testAssets, password, sqliteEpoch, writerEpoch, foreground, null);
    }

    static ControlRecord recoverMigratedRestorePreviousRehearsal(Context context, Context testAssets,
            char[] password, long sqliteEpoch, long writerEpoch, java.util.function.BooleanSupplier foreground,
            String expectedPreparedHead) throws Exception {
        return decideMigratedRestoreRehearsal(context, testAssets, password, sqliteEpoch, writerEpoch, foreground,
                null, expectedPreparedHead);
    }

    private static ControlRecord decideMigratedRestoreRehearsal(Context context, Context testAssets,
            char[] password, long sqliteEpoch, long writerEpoch, java.util.function.BooleanSupplier foreground,
            MigratedRestoreConfirmation confirmation, String expectedPreparedHead) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, testAssets);
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper() || foreground == null
                || !foreground.getAsBoolean()) throw new IOException("P7_RESTORE_REVOKED");
        var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
        String verifier = KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll());
        if (!KanataP7PersistedAuthProbe.verifyValue(verifier, password)) throw new IOException("P7_RESTORE_AUTH");
        File root = defaultControlRoot(context).getCanonicalFile();
        var keys = AndroidKeyStoreBackend.INSTANCE;
        try (var lock = acquireExistingControlLock(root)) {
            Runnable life = () -> { if (!foreground.getAsBoolean()) throw new IllegalStateException("P7_RESTORE_REVOKED"); };
            requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, life);
            var observed = probeLocked(context, root, keys, FaultInjector.NONE);
            if (!observed.blocked || !MIGRATED_RESTORE_PENDING.equals(observed.reasonCode)
                    || observed.headRecord == null || observed.installation == null || !STATE_PREPARED.equals(observed.headRecord.state)
                    || (expectedPreparedHead != null && !expectedPreparedHead.equals(observed.headRecord.recordDigest)))
                throw new IOException("P7_RESTORE_PREPARED_REQUIRED");
            var install = observed.installation;
            var stage = readMigratedRestoreStageLocked(context, root, install, keys);
            var head = observed.headRecord;
            if (confirmation != null && (!install.installationId.equals(confirmation.installation)
                    || !head.recordDigest.equals(confirmation.preparedHead) || !stage.digest.equals(confirmation.stageDigest)))
                throw new IOException("P7_RESTORE_CONFIRMATION_CHANGED");
            if (!stage.body.getString("vault").equals(requireRestorePredecessorCredentials(
                    context, testAssets, root, stage.predecessor, install, keys, password)))
                throw new IOException("P7_RESTORE_AUTH_CHANGED");
            System.loadLibrary("sqlcipher");
            var selected = confirmation == null ? stage.previous : stage.target;
            verifyMigratedRotationDb(root, selected, password, stage.version);
            LockedWork<Void> fence = () -> {
                requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, life);
                if (confirmation != null) confirmation.requireCurrent();
                if (!stage.body.getString("vault").equals(migratedVaultDigest(prefs.getAll())))
                    throw new IOException("P7_RESTORE_AUTH_CHANGED");
                return null;
            };
            return publishMigratedRestoreStateLocked(context, root, lock, stage, install, head,
                    STATE_DECISION, confirmation == null ? DIR_PREVIOUS : DIR_TARGET, fence);
        }
    }

    // The DECISION is already irreversible. Independent native reopen is
    // required before writing a receipt; FINALIZED requires that exact receipt.
    static ControlRecord verifyDecidedMigratedRestoreRehearsal(Context context, Context testAssets,
            char[] password, long sqliteEpoch, long writerEpoch, java.util.function.BooleanSupplier foreground,
            boolean finalize) throws Exception {
        return verifyDecidedMigratedRestoreRehearsal(context, testAssets, password, sqliteEpoch, writerEpoch, foreground,
                finalize, null);
    }

    static ControlRecord verifyDecidedMigratedRestoreRehearsal(Context context, Context testAssets,
            char[] password, long sqliteEpoch, long writerEpoch, java.util.function.BooleanSupplier foreground,
            boolean finalize, String expectedHead) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, testAssets);
        if (foreground == null || !foreground.getAsBoolean()
                || android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) throw new IOException("P7_RESTORE_REVOKED");
        var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
        String verifier = KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll());
        if (!KanataP7PersistedAuthProbe.verifyValue(verifier, password)) throw new IOException("P7_RESTORE_AUTH");
        File root = defaultControlRoot(context).getCanonicalFile();
        var keys = AndroidKeyStoreBackend.INSTANCE;
        try (var lock = acquireExistingControlLock(root)) {
            Runnable life = () -> { if (!foreground.getAsBoolean()) throw new IllegalStateException("P7_RESTORE_REVOKED"); };
            requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, life);
            var observed = probeLocked(context, root, keys, FaultInjector.NONE);
            if (!observed.blocked || observed.headRecord == null || observed.installation == null
                    || (!MIGRATED_RESTORE_DECIDED.equals(observed.reasonCode)
                            && !MIGRATED_RESTORE_FINALIZED.equals(observed.reasonCode))
                    || (expectedHead != null && !expectedHead.equals(observed.headRecord.recordDigest)))
                throw new IOException("P7_RESTORE_DECISION_REQUIRED");
            var install = observed.installation;
            var stage = readMigratedRestoreStageLocked(context, root, install, keys);
            if (!stage.body.getString("vault").equals(requireRestorePredecessorCredentials(
                    context, testAssets, root, stage.predecessor, install, keys, password)))
                throw new IOException("P7_RESTORE_AUTH_CHANGED");
            var head = observed.headRecord;
            var chosen = migratedRestoreChosen(stage, head);
            System.loadLibrary("sqlcipher");
            verifyMigratedRotationDb(root, chosen, password, stage.version);
            LockedWork<Void> fence = () -> {
                requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, life);
                if (!stage.body.getString("vault").equals(migratedVaultDigest(prefs.getAll())))
                    throw new IOException("P7_RESTORE_AUTH_CHANGED");
                return null;
            };
            fence.run();
            File receipt = new File(root, MIGRATED_RESTORE_VERIFIED);
            if (STATE_FINALIZED.equals(head.state)) {
                verifyMigratedRestoreDecisionReceiptLocked(context, root, stage, install, keys, head);
                return head;
            }
            if (lstatMode(receipt) == 0) {
                if (finalize) throw new IOException("P7_RESTORE_NOT_VERIFIED");
                var body = restoreDecisionReceiptBody(stage, head);
                var guard = new FaultInjector() {
                    @Override public void beforeRename(String label) throws IOException {
                        try {
                            fence.run();
                            var current = probeLocked(context, root, keys, FaultInjector.NONE);
                            if (current.headRecord == null || !head.recordDigest.equals(current.headRecord.recordDigest)
                                    || lstatMode(receipt) != 0
                                    || !stage.digest.equals(readMigratedRestoreStageLocked(context, root, install, keys).digest))
                                throw new IOException("P7_RESTORE_VERIFICATION_CHANGED");
                        } catch (Exception failure) { throw new IOException("P7_RESTORE_VERIFICATION_CHANGED", failure); }
                    }
                };
                writeAtomicDurableVerified(receipt, buildAuthenticatedEnvelope(keys, guard, install.hmacKeyAlias,
                        install.installationId, MIGRATED_RESTORE_VERIFIED, body), "p7-migrated-restore-verified", guard);
            }
            verifyMigratedRestoreDecisionReceiptLocked(context, root, stage, install, keys, head);
            if (!finalize) return head;
            return publishMigratedRestoreStateLocked(context, root, lock, stage, install, head,
                    STATE_FINALIZED, head.decisionDirection, fence);
        }
    }

    static Object readFinalizedMigratedRestoreRehearsal(Context context, Context testAssets,
            char[] password, long sqliteEpoch, long writerEpoch, java.util.function.BooleanSupplier foreground,
            KanataP7NativeChatCommand.Request request) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, testAssets);
        if (foreground == null || !foreground.getAsBoolean() || android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
            throw new IOException("P7_RESTORE_REVOKED");
        File root = defaultControlRoot(context).getCanonicalFile();
        var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
        String verifier = KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll());
        var keys = AndroidKeyStoreBackend.INSTANCE;
        try (var lock = acquireExistingControlLock(root)) {
            Runnable current = () -> { if (!foreground.getAsBoolean()) throw new IllegalStateException("P7_RESTORE_REVOKED"); };
            requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, current);
            var state = probeLocked(context, root, keys, FaultInjector.NONE);
            if (!MIGRATED_RESTORE_FINALIZED.equals(state.reasonCode) || state.headRecord == null || state.installation == null
                    || !STATE_FINALIZED.equals(state.headRecord.state)
                    || !KanataP7PersistedAuthProbe.verifyValue(verifier, password)) throw new IOException("P7_RESTORE_REVOKED");
            var finalized = state.headRecord;
            var stage = readMigratedRestoreStageLocked(context, root, state.installation, keys, finalized);
            if (!stage.body.getString("vault").equals(requireRestorePredecessorCredentials(
                    context, testAssets, root, stage.predecessor, state.installation, keys, password)))
                throw new IOException("P7_RESTORE_AUTH_CHANGED");
            var chosen = migratedRestoreChosen(stage, state.headRecord);
            // This read may be the first SQLCipher call in a fresh process.
            System.loadLibrary("sqlcipher");
            var header = KanataKeyEnvelope.readHeader(new android.util.AtomicFile(generationEnvelopeFile(root, chosen.generationId)));
            byte[] kek = null, dek = null, raw = null;
            try {
                kek = KanataP7NativeCredentialKdf.derive(password, header.getString("salt"));
                dek = KanataKeyEnvelope.unwrap(kek, header);
                raw = KanataKeyEnvelope.rawSqlCipherKey(dek);
                JSONObject catalog;
                try (var input = context.getAssets().open("kanata-sqlite-catalog.json")) {
                    catalog = new JSONObject(new String(input.readAllBytes(), StandardCharsets.UTF_8));
                }
                Object result;
                try (var db = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(generationDbFile(root, chosen.generationId).getPath(),
                        raw, null, net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY
                                | net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS, (unused, error) -> {}, null)) {
                    verifyMigratedLiveDataset(db, chosen.datasetIdentity, stage.version);
                    result = KanataP7NativeConversationQuery.read(db, catalog, request);
                }
                requireMigrationFence(context, root, lock, sqliteEpoch, writerEpoch, verifier, current);
                var after = probeLocked(context, root, keys, FaultInjector.NONE);
                if (after.headRecord == null || !finalized.recordDigest.equals(after.headRecord.recordDigest)
                        || !MIGRATED_RESTORE_FINALIZED.equals(after.reasonCode)) throw new IOException("P7_RESTORE_REVOKED");
                return result;
            } finally {
                for (byte[] secret : new byte[][]{kek, dek, raw}) if (secret != null) Arrays.fill(secret, (byte) 0);
            }
        }
    }

    private record OrdinaryResumeClaim(InstallationRegistry install, ControlRecord record, String intentDigest,
            P7CredentialFilePin database, P7CredentialFilePin envelope, P7CredentialFilePin auth) {
        boolean same(OrdinaryResumeClaim other) {
            return other != null && install.installationId.equals(other.install.installationId)
                    && record.recordDigest.equals(other.record.recordDigest) && intentDigest.equals(other.intentDigest)
                    && database.equals(other.database) && envelope.equals(other.envelope) && auth.equals(other.auth);
        }
    }

    // A signed pointer to one exact immutable genesis, never a record-directory scan.
    // The existing normal probe still refuses every missing HEAD.
    private static OrdinaryResumeClaim readOrdinaryResumeClaimLocked(Context context, File root,
            InstallationRegistry install, KeyBackend keys) throws Exception {
        return readOrdinaryResumeClaimLocked(context, root, install, keys, true);
    }

    private static OrdinaryResumeClaim readOrdinaryResumeClaimLocked(Context context, File root,
            InstallationRegistry install, KeyBackend keys, boolean sealed) throws Exception {
        if (install == null || !"com.yubin.formyself".equals(install.packageName)
                || !(defaultHmacAlias(context) + ORDINARY_REHEARSAL_SUFFIX).equals(install.hmacKeyAlias)
                || !(defaultAeadAlias(context) + ORDINARY_REHEARSAL_SUFFIX).equals(install.aeadKeyAlias))
            throw new IOException("P7_ORDINARY_RESUME_IDENTITY");
        File intent = new File(root, ORDINARY_RESUME_INTENT_FILE);
        File marker = new File(context.getNoBackupFilesDir(), KanataP7SettingsStorageRoute.ORDINARY_ENROLLMENT_INTENT);
        var lock = Os.lstat(new File(root, LOCK_FILE_NAME).getPath());
        var mark = Os.lstat(marker.getPath());
        if (!OsConstants.S_ISREG(lstatMode(intent)) || !OsConstants.S_ISREG(mark.st_mode) || mark.st_nlink != 1
                || !OsConstants.S_ISREG(lock.st_mode) || lock.st_nlink != 1)
            throw new IOException("P7_ORDINARY_RESUME_FENCE");
        byte[] bytes = readBoundedFile(intent, 4096);
        var claim = verifyAuthenticatedEnvelopeBytes(bytes, keys, FaultInjector.NONE,
                install.hmacKeyAlias, install.installationId, ORDINARY_RESUME_PURPOSE);
        String digest = claim.getString("recordDigest"), generation = claim.getString("generation");
        if (claim.length() != 9 || claim.getInt("format") != 1 || !install.installationId.equals(claim.getString("installation"))
                || claim.getLong("lockDevice") != lock.st_dev || claim.getLong("lockInode") != lock.st_ino
                || claim.getLong("markerDevice") != mark.st_dev || claim.getLong("markerInode") != mark.st_ino
                || !digest.matches("[a-f0-9]{64}") || !claim.getString("authDigest").matches("[a-f0-9]{64}"))
            throw new IOException("P7_ORDINARY_RESUME_POINTER");
        File recordFile = new File(new File(root, RECORDS_DIR_NAME), digest + ".json");
        if (!OsConstants.S_ISREG(lstatMode(recordFile))) throw new IOException("P7_ORDINARY_RESUME_RECORD");
        byte[] rawRecord = readBoundedFile(recordFile, MAX_CONTROL_FILE_BYTES);
        if (!digest.equals(sha256Hex(rawRecord))) throw new IOException("P7_ORDINARY_RESUME_RECORD");
        var body = verifyAuthenticatedEnvelopeBytes(rawRecord, keys, FaultInjector.NONE, install.hmacKeyAlias,
                install.installationId, "record");
        var record = ControlRecord.fromCanonicalJson(body, digest);
        var reg = record.previousGeneration;
        if (!install.installationId.equals(record.installationId) || record.protocolVersion != PROTOCOL_VERSION
                || record.sequence != 0L || record.epoch != 0L || !"genesis".equals(record.kind)
                || !STATE_FINALIZED.equals(record.state) || !DIR_NONE.equals(record.decisionDirection)
                || record.abortOnly || !record.cleanupPendingParticipants.isEmpty()
                || reg == null || reg.absent || !generation.equals(reg.generationId)
                || !generation.equals(record.activeGenerationId) || !claim.getString("authDigest").equals(record.inputDigest))
            throw new IOException("P7_ORDINARY_RESUME_RECORD");
        if (sealed) KanataP7FirstGenerationStage.verifySealedMaterial(root, reg);
        else verifyOrdinaryActiveImmutableMaterial(root, reg);
        File auth = new File(generationDir(root, generation), ORDINARY_REHEARSAL_AUTH_FILE);
        if (!OsConstants.S_ISREG(lstatMode(auth))
                || !KanataP7CredentialEpochRef.matchesEncryptedFrameDigest(record.inputDigest, readBoundedFile(auth, 2048), 2048))
            throw new IOException("P7_ORDINARY_RESUME_AUTH");
        return new OrdinaryResumeClaim(install, record, sha256Hex(bytes),
                P7CredentialFilePin.capture(generationDbFile(root, generation)),
                P7CredentialFilePin.capture(generationEnvelopeFile(root, generation)), P7CredentialFilePin.capture(auth));
    }

    private static OrdinaryResumeClaim observeOrdinaryMissingHeadLocked(Context context, File root,
            StableControlLock lock, long sqliteEpoch, long writerEpoch, KeyBackend keys) throws Exception {
        if (lock.fileLock == null || !lock.fileLock.isValid() || !isP7CredentialControlLockCurrent(root, lock)
                || !KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(sqliteEpoch)
                || !KanataDurableWriterCoordinator.isClosedAndDrainedAt(writerEpoch)
                || lstatMode(new File(root, HEAD_FILE_NAME)) != 0 || !inspectLegacyRestoreArtifacts(context).clean)
            return null;
        File data = context.getDataDir().getCanonicalFile();
        KanataSqlitePlugin.requireOrdinaryFreshChatFiles(new File(data, "files"));
        KanataSqlitePlugin.requireOrdinaryFreshPreferences(new File(new File(data, "shared_prefs"), "CapacitorStorage.xml"));
        var state = probeLocked(context, root, keys, FaultInjector.NONE);
        if (!state.blocked || !"TX_CONTROL_HEAD_MISSING".equals(state.reasonCode)
                || state.installation == null || state.headRecord != null) return null;
        return readOrdinaryResumeClaimLocked(context, root, state.installation, keys);
    }

    /** Explicit native authenticated resume only in the disposable ordinary rehearsal.
     * Never guesses a record, installs a second generation, or clears the ordinary write veto.
     */
    static boolean resumeOrdinaryEnrollmentRehearsal(Context context, Context testAssets,
            char[] password, long sqliteEpoch, long writerEpoch) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, testAssets);
        File root = defaultControlRoot(context).getCanonicalFile();
        var keys = AndroidKeyStoreBackend.INSTANCE;
        OrdinaryResumeClaim claim;
        JSONObject header;
        byte[] verifier;
        try (StableControlLock lock = acquireExistingControlLock(root)) {
            claim = observeOrdinaryMissingHeadLocked(context, root, lock, sqliteEpoch, writerEpoch, keys);
            if (claim == null) return false;
            var reg = claim.record.previousGeneration;
            header = KanataKeyEnvelope.readHeader(new android.util.AtomicFile(generationEnvelopeFile(root, reg.generationId)));
            var scope = KanataP7EnrollmentAuthRecord.Scope.genesis(context.getPackageName(),
                    claim.install.installationId, reg.generationId, reg.datasetIdentity, reg.envelopeSha256Hex);
            verifier = readQaFreshVerifier(new File(generationDir(root, reg.generationId), ORDINARY_REHEARSAL_AUTH_FILE),
                    claim.install.aeadKeyAlias, ordinaryRehearsalAad(claim.install.installationId, reg.generationId), keys, scope);
        }
        try {
            if (!KanataP7PersistedAuthProbe.verifyValue(new String(verifier, StandardCharsets.US_ASCII), password))
                return false;
        } finally { Arrays.fill(verifier, (byte) 0); }
        try (var key = KanataP7NativeReadOnlyOpenKey.deriveOutsideLock(password, header);
             StableControlLock lock = acquireExistingControlLock(root)) {
            if (!claim.same(observeOrdinaryMissingHeadLocked(context, root, lock, sqliteEpoch, writerEpoch, keys)))
                return false;
            var reg = claim.record.previousGeneration;
            try (var db = key.openPinnedReadOnly(generationDbFile(root, reg.generationId));
                 var row = db.rawQuery("SELECT user_id,data_version FROM dataset_metadata WHERE singleton=1", new Object[0]);
                 var integrity = db.rawQuery("PRAGMA cipher_integrity_check", new Object[0]);
                 var check = db.rawQuery("PRAGMA quick_check(1)", new Object[0])) {
                if (!db.isReadOnly() || !row.moveToFirst() || !reg.datasetIdentity.equals(row.getString(0))
                        || row.getLong(1) != 1L || row.moveToNext() || integrity.moveToFirst()
                        || !check.moveToFirst() || !"ok".equals(check.getString(0)) || check.moveToNext()) return false;
            }
            if (!claim.same(observeOrdinaryMissingHeadLocked(context, root, lock, sqliteEpoch, writerEpoch, keys)))
                return false;
            FaultInjector finalFence = new FaultInjector() {
                @Override public void beforeRename(String label) throws IOException {
                    if ("head".equals(label)) {
                        try {
                            if (!claim.same(observeOrdinaryMissingHeadLocked(context, root, lock, sqliteEpoch, writerEpoch, keys)))
                                throw new IOException("P7_ORDINARY_RESUME_FENCE_CHANGED");
                        } catch (Exception refused) {
                            throw new IOException("P7_ORDINARY_RESUME_FENCE_CHANGED", refused);
                        }
                    }
                }
            };
            persistAuthoritativeHeadLocked(root, keys, finalFence, claim.install.hmacKeyAlias,
                    claim.record, claim.record.recordDigest);
            var after = probeLocked(context, root, keys, FaultInjector.NONE);
            return after.blocked && ORDINARY_REHEARSAL_REASON.equals(after.reasonCode)
                    && KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(sqliteEpoch)
                    && KanataDurableWriterCoordinator.isClosedAndDrainedAt(writerEpoch)
                    && isP7CredentialControlLockCurrent(root, lock)
                    && after.headRecord != null && claim.record.recordDigest.equals(after.headRecord.recordDigest);
        }
    }

    // Distinct durable handoff from sealed enrollment to a future native writer.
    // This receipt is deliberately not write permission. It cannot be synthesized from
    // renderer owner IDs, the read-only session, or a successful UI response.
    private static JSONObject ordinaryWriterPreparationBody(Context context, File root, ControlRecord head,
            OrdinaryResumeClaim resume) throws Exception {
        File marker = new File(context.getNoBackupFilesDir(), KanataP7SettingsStorageRoute.ORDINARY_ENROLLMENT_INTENT);
        var lock = Os.lstat(new File(root, LOCK_FILE_NAME).getPath());
        var mark = Os.lstat(marker.getPath());
        var reg = head.previousGeneration;
        return new JSONObject().put("format", 1).put("package", context.getPackageName())
                .put("installation", head.installationId).put("generation", head.activeGenerationId)
                .put("headDigest", head.recordDigest).put("authDigest", head.inputDigest)
                .put("resumeDigest", resume.intentDigest).put("dataset", reg.datasetIdentity)
                .put("envelopeDigest", reg.envelopeSha256Hex).put("sealedDigest", reg.dbSha256Hex)
                .put("dbDevice", resume.database.device).put("dbInode", resume.database.inode)
                .put("envDevice", resume.envelope.device).put("envInode", resume.envelope.inode)
                .put("authDevice", resume.auth.device).put("authInode", resume.auth.inode)
                .put("lockDevice", lock.st_dev).put("lockInode", lock.st_ino)
                .put("markerDevice", mark.st_dev).put("markerInode", mark.st_ino);
    }

    private static boolean ordinaryWriterPreparationMatches(Context context, File root,
            InstallationRegistry install, ControlRecord head, OrdinaryResumeClaim resume, KeyBackend keys)
            throws Exception {
        var file = new File(root, ORDINARY_WRITER_PREPARATION);
        if (!OsConstants.S_ISREG(lstatMode(file))) return false;
        P7CredentialFilePin.capture(file);
        var body = verifyAuthenticatedEnvelopeBytes(readBoundedFile(file, 8192), keys, FaultInjector.NONE,
                install.hmacKeyAlias, install.installationId, ORDINARY_WRITER_PURPOSE);
        var expected = ordinaryWriterPreparationBody(context, root, head, resume);
        if (body.length() != expected.length()) return false;
        for (var fields = expected.keys(); fields.hasNext();) {
            String field = fields.next();
            Object want = expected.get(field), got = body.get(field);
            if (want instanceof Number) {
                if (!(got instanceof Integer || got instanceof Long)
                        || ((Number) want).longValue() != ((Number) got).longValue()) return false;
            } else if (!want.equals(got)) return false;
        }
        return true;
    }

    private static OrdinaryResumeClaim observeOrdinaryWriterPreparationLocked(Context context, File root,
            StableControlLock lock, long sqliteEpoch, long writerEpoch, KeyBackend keys) throws Exception {
        if (!isP7CredentialControlLockCurrent(root, lock)
                || !KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(sqliteEpoch)
                || !KanataDurableWriterCoordinator.isClosedAndDrainedAt(writerEpoch)
                || lstatMode(new File(root, ORDINARY_WRITER_PREPARATION)) != 0) return null;
        var state = probeLocked(context, root, keys, FaultInjector.NONE);
        if (!state.blocked || !ORDINARY_REHEARSAL_REASON.equals(state.reasonCode)
                || state.installation == null || state.headRecord == null) return null;
        var resume = readOrdinaryResumeClaimLocked(context, root, state.installation, keys);
        return state.headRecord.recordDigest.equals(resume.record.recordDigest) ? resume : null;
    }

    static boolean prepareOrdinaryWriterRehearsal(Context context, Context testAssets, char[] password,
            long sqliteEpoch, long writerEpoch) throws Exception {
        return prepareOrdinaryWriterRehearsal(context,testAssets,password,sqliteEpoch,writerEpoch,()->true);
    }

    static boolean prepareOrdinaryWriterRehearsal(Context context,Context testAssets,char[] password,
            long sqliteEpoch,long writerEpoch,java.util.function.BooleanSupplier foreground)throws Exception{
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,testAssets);
        if(foreground==null||!foreground.getAsBoolean())return false;
        var root = defaultControlRoot(context).getCanonicalFile();
        var keys = AndroidKeyStoreBackend.INSTANCE;
        OrdinaryResumeClaim claim;
        try (var lock = acquireExistingControlLock(root)) {
            claim = observeOrdinaryWriterPreparationLocked(context, root, lock, sqliteEpoch, writerEpoch, keys);
            if (claim == null || !foreground.getAsBoolean()) return false;
        }
        // Fresh native credential and actual sealed SQLCipher integrity, not a prior receipt.
        if (!foreground.getAsBoolean()||!verifyOrdinaryEnrollmentRehearsal(context, testAssets, password)||!foreground.getAsBoolean()) return false;
        try (var lock = acquireExistingControlLock(root)) {
            if (!foreground.getAsBoolean()||!claim.same(observeOrdinaryWriterPreparationLocked(context, root, lock, sqliteEpoch, writerEpoch, keys)))
                return false;
            var body = ordinaryWriterPreparationBody(context, root, claim.record, claim);
            var fence = new FaultInjector() {
                @Override public void beforeRename(String label) throws IOException {
                    if ("ordinary-writer-preparation".equals(label)) {
                        try {
                            if (!foreground.getAsBoolean()||!claim.same(observeOrdinaryWriterPreparationLocked(context, root, lock,
                                    sqliteEpoch, writerEpoch, keys))) throw new IOException("P7_WRITER_PREP_CHANGED");
                        } catch (Exception refused) { throw new IOException("P7_WRITER_PREP_CHANGED", refused); }
                    }
                }
            };
            writeAtomicDurableVerified(new File(root, ORDINARY_WRITER_PREPARATION),
                    buildAuthenticatedEnvelope(keys, fence, claim.install.hmacKeyAlias,
                            claim.install.installationId, ORDINARY_WRITER_PURPOSE, body),
                    "ordinary-writer-preparation", fence);
            var state = probeLocked(context, root, keys, FaultInjector.NONE);
            return foreground.getAsBoolean() && state.blocked && ORDINARY_WRITER_REASON.equals(state.reasonCode)
                    && state.headRecord != null && claim.record.recordDigest.equals(state.headRecord.recordDigest)
                    && isP7CredentialControlLockCurrent(root, lock)
                    && KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(sqliteEpoch)
                    && KanataDurableWriterCoordinator.isClosedAndDrainedAt(writerEpoch);
        }
    }

    private static void verifyOrdinaryActiveImmutableMaterial(File root, GenerationRegistration reg) throws Exception {
        File db = generationDbFile(root, reg.generationId), env = generationEnvelopeFile(root, reg.generationId);
        File manifest = generationManifestFile(root, reg.generationId);
        P7CredentialFilePin.capture(db); P7CredentialFilePin.capture(env); P7CredentialFilePin.capture(manifest);
        if (!reg.envelopeSha256Hex.equals(sha256FileHex(env))
                || !Arrays.equals(reg.toJson().toString().getBytes(StandardCharsets.UTF_8),
                        readBoundedFile(manifest, MAX_CONTROL_FILE_BYTES)))
            throw new IOException("P7_ORDINARY_ACTIVE_IMMUTABLE_CHANGED");
        // An interrupted SQLite write with an outstanding journal is a separate
        // recovery state, not permission to open it as an unverified writer.
        for (String suffix : new String[]{"-wal", "-shm", "-journal"}) {
            if (lstatMode(new File(db.getPath() + suffix)) != 0)
                throw new IOException("P7_ORDINARY_ACTIVE_SIDECAR_PRESENT");
        }
    }

    private static JSONObject ordinaryActiveRehearsalBody(Context context, File root,
            ControlRecord head, OrdinaryResumeClaim claim) throws Exception {
        return ordinaryWriterPreparationBody(context, root, head, claim)
                .put("preparationDigest", sha256Hex(readBoundedFile(new File(root, ORDINARY_WRITER_PREPARATION), 8192)));
    }

    private static boolean ordinaryActiveRehearsalMatches(Context context, File root,
            InstallationRegistry install, ControlRecord head, OrdinaryResumeClaim claim, KeyBackend keys)
            throws Exception {
        var file = new File(root, ORDINARY_ACTIVE_REHEARSAL);
        P7CredentialFilePin.capture(file);
        var body = verifyAuthenticatedEnvelopeBytes(readBoundedFile(file, 8192), keys, FaultInjector.NONE,
                install.hmacKeyAlias, install.installationId, ORDINARY_ACTIVE_PURPOSE);
        var expected = ordinaryActiveRehearsalBody(context, root, head, claim);
        if (expected.length() != body.length()) return false;
        for (var fields = expected.keys(); fields.hasNext();) {
            String field = fields.next();
            Object want = expected.get(field), got = body.get(field);
            if (want instanceof Number) {
                if (!(got instanceof Integer || got instanceof Long)
                        || ((Number) want).longValue() != ((Number) got).longValue()) return false;
            } else if (!want.equals(got)) return false;
        }
        return true;
    }

    enum OrdinaryActiveRehearsalAction { ACTIVATE_AND_SEED, ACTIVATE_EMPTY, SEED_DEFAULT_PRESET, WRITE_TURN, READ_CONVERSATION, NATIVE_COMMAND }

    private static OrdinaryResumeClaim observeOrdinaryActiveLocked(Context context, File root,
            StableControlLock lock, long sqliteEpoch, long writerEpoch, boolean activate,
            java.util.function.BooleanSupplier foreground) throws Exception {
        if (!foreground.getAsBoolean() || !isP7CredentialControlLockCurrent(root, lock)
                || !KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(sqliteEpoch)
                || !KanataDurableWriterCoordinator.isClosedAndDrainedAt(writerEpoch)) return null;
        var keys = AndroidKeyStoreBackend.INSTANCE;
        var state = probeLocked(context, root, keys, FaultInjector.NONE);
        if (!state.blocked || state.installation == null || state.headRecord == null
                || !(activate ? ORDINARY_WRITER_REASON : ORDINARY_ACTIVE_REASON).equals(state.reasonCode)) return null;
        var claim = readOrdinaryResumeClaimLocked(context, root, state.installation, keys, activate);
        return state.headRecord.recordDigest.equals(claim.record.recordDigest) ? claim : null;
    }

    // Actual SQLCipher writer rehearsal in the ordinary disposable application only.
    // The authenticated active marker allows this fenced test operation, NOT normal
    // SQLite admission, JS dispatch, restore, rotation, or a release authorization.
    static Object runOrdinaryActiveRehearsal(Context context, Context testAssets, char[] password,
            long sqliteEpoch, long writerEpoch, java.util.function.BooleanSupplier foreground,
            OrdinaryActiveRehearsalAction action, KanataP7NativeTurnWrite.Turn turn,
            KanataP7NativeChatCommand.Request read) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, testAssets);
        if ((action == OrdinaryActiveRehearsalAction.ACTIVATE_EMPTY || action == OrdinaryActiveRehearsalAction.SEED_DEFAULT_PRESET)
                && !BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL) return null;
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
                || foreground == null || !foreground.getAsBoolean() || action == null
                || action == OrdinaryActiveRehearsalAction.NATIVE_COMMAND
                || password == null || password.length < 4 || password.length > 1024) return null;
        boolean activate = action == OrdinaryActiveRehearsalAction.ACTIVATE_AND_SEED
                || action == OrdinaryActiveRehearsalAction.ACTIVATE_EMPTY;
        if (action == OrdinaryActiveRehearsalAction.WRITE_TURN) KanataP7NativeTurnWrite.validate(turn);
        else if (turn != null) return null;
        if (action == OrdinaryActiveRehearsalAction.READ_CONVERSATION) {
            if (read == null || read.kind() != KanataP7NativeChatCommand.Kind.READ_CONVERSATION) return null;
        } else if (read != null) return null;
        File root = defaultControlRoot(context).getCanonicalFile();
        var keys = AndroidKeyStoreBackend.INSTANCE;
        OrdinaryResumeClaim claim;
        JSONObject header;
        byte[] verifier;
        try (var lock = acquireExistingControlLock(root)) {
            claim = observeOrdinaryActiveLocked(context, root, lock, sqliteEpoch, writerEpoch, activate, foreground);
            if (claim == null) return null;
            var reg = claim.record.previousGeneration;
            header = KanataKeyEnvelope.readHeader(new android.util.AtomicFile(generationEnvelopeFile(root, reg.generationId)));
            var scope = KanataP7EnrollmentAuthRecord.Scope.genesis(context.getPackageName(),
                    claim.install.installationId, reg.generationId, reg.datasetIdentity, reg.envelopeSha256Hex);
            verifier = readQaFreshVerifier(new File(generationDir(root, reg.generationId), ORDINARY_REHEARSAL_AUTH_FILE),
                    claim.install.aeadKeyAlias, ordinaryRehearsalAad(claim.install.installationId, reg.generationId), keys, scope);
        }
        try {
            if (!KanataP7PersistedAuthProbe.verifyValue(new String(verifier, StandardCharsets.US_ASCII), password))
                return null;
        } finally { Arrays.fill(verifier, (byte) 0); }
        byte[] kek = null, dek = null, raw = null;
        try {
            kek = KanataP7NativeCredentialKdf.derive(password, header.getString("salt"));
            dek = KanataKeyEnvelope.unwrap(kek, header);
            raw = KanataKeyEnvelope.rawSqlCipherKey(dek);
            System.loadLibrary("sqlcipher");
            try (var lock = acquireExistingControlLock(root)) {
                if (!claim.same(observeOrdinaryActiveLocked(context, root, lock, sqliteEpoch, writerEpoch,
                        activate, foreground))) return null;
                return runOrdinaryActiveAuthorized(context, testAssets, root, lock, claim, sqliteEpoch,
                        writerEpoch, foreground, action, turn, read, raw, null, null, null, null,null,null,null,null,null,null,null,null,null,null);
            }
        } finally {
            if (kek != null) Arrays.fill(kek, (byte) 0);
            if (dek != null) Arrays.fill(dek, (byte) 0);
            if (raw != null) Arrays.fill(raw, (byte) 0);
        }
    }

    // The original sealed-activation and one-shot fixture APIs retain the same
    // guard. Native command sessions call this only after their own authentication
    // and exact owner/HEAD/file pin checks; no renderer supplies a key or a turn ID.
    private static Object runOrdinaryActiveAuthorized(Context context, Context testAssets, File root,
            StableControlLock lock, OrdinaryResumeClaim claim, long sqliteEpoch, long writerEpoch,
            java.util.function.BooleanSupplier foreground, OrdinaryActiveRehearsalAction action,
            KanataP7NativeTurnWrite.Turn turn, KanataP7NativeChatCommand.Request read, byte[] raw,
            RotatedConversationSession.BackupRead exporter, KanataP7NativePrivateReply.Plan replyPlan,
            RotatedConversationSession.FullReplyWrite fullWriter, KanataP7NativeReplyContextRehearsal.GroupFixtureWrite groupWrite, KanataP7NativeReplyContextRehearsal.GroupRoleWrite groupRole, KanataP7NativeCardImportRehearsal.Request card,
            KanataP7NativeMessageRevisionRehearsal.Request revision, KanataP7NativeSummaryRehearsal.Request summary, KanataP7NativeAutonomyRehearsal.Request autonomy, KanataP7NativeLifeGrantRehearsal.Request lifeGrant, KanataP7NativeActivityRehearsal.Request activity, KanataP7NativeWorldIsolationRehearsal.Request isolation, KanataP7NativeContactRehearsal.Request contact, KanataP7NativeScopedWrite reminder) throws Exception {
        var keys = AndroidKeyStoreBackend.INSTANCE;
        boolean activate = action == OrdinaryActiveRehearsalAction.ACTIVATE_AND_SEED
                || action == OrdinaryActiveRehearsalAction.ACTIVATE_EMPTY;
        if ((exporter != null || replyPlan != null || groupWrite != null || groupRole!=null || card!=null || revision!=null || summary!=null || autonomy!=null || lifeGrant!=null || activity!=null || isolation!=null || contact!=null || reminder!=null)
                && (action != OrdinaryActiveRehearsalAction.NATIVE_COMMAND || turn != null || read != null
                    || ((exporter==null?0:1)+(replyPlan==null?0:1)+(groupWrite==null?0:1)+(groupRole==null?0:1)+(card==null?0:1)+(revision==null?0:1)+(summary==null?0:1)+(autonomy==null?0:1)+(lifeGrant==null?0:1)+(activity==null?0:1)+(isolation==null?0:1)+(contact==null?0:1)+(reminder==null?0:1)!=1)))
            throw new IOException("P7_ORDINARY_OPERATION_REFUSED");
        if (fullWriter != null && replyPlan == null) throw new IOException("P7_ORDINARY_OPERATION_REFUSED");
        var reg = claim.record.previousGeneration;
        File dbFile = generationDbFile(root, reg.generationId);
        if (activate) {
            // Verify original sealed bytes under actual SQLCipher before changing the
            // authenticated authority of its DB hash from current image to historical seal.
            try (var db = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(dbFile.getPath(), raw, null,
                    net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY
                            | net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                    (unused, error) -> {}, null)) {
                if (!ordinaryActiveDatasetVerified(db, reg.datasetIdentity)) return null;
                if (action == OrdinaryActiveRehearsalAction.ACTIVATE_EMPTY) {
                    KanataP7DefaultPresetRehearsal.requireEmpty(db, reg.datasetIdentity, () -> {
                        if (!claim.same(observeOrdinaryActiveLocked(context, root, lock, sqliteEpoch,
                                writerEpoch, true, foreground))) throw new IOException("P7_ACTIVE_FENCE_CHANGED");
                    });
                }
            }
            if (!claim.same(observeOrdinaryActiveLocked(context, root, lock, sqliteEpoch, writerEpoch,
                    true, foreground))) return null;
            var body = ordinaryActiveRehearsalBody(context, root, claim.record, claim);
            var fence = new FaultInjector() {
                @Override public void beforeRename(String label) throws IOException {
                    if ("ordinary-active-rehearsal".equals(label)) {
                        try {
                            if (!claim.same(observeOrdinaryActiveLocked(context, root, lock, sqliteEpoch,
                                    writerEpoch, true, foreground))) throw new IOException("P7_ACTIVE_FENCE_CHANGED");
                        } catch (Exception refused) { throw new IOException("P7_ACTIVE_FENCE_CHANGED", refused); }
                    }
                }
            };
            writeAtomicDurableVerified(new File(root, ORDINARY_ACTIVE_REHEARSAL),
                    buildAuthenticatedEnvelope(keys, fence, claim.install.hmacKeyAlias,
                            claim.install.installationId, ORDINARY_ACTIVE_PURPOSE, body),
                    "ordinary-active-rehearsal", fence);
        }
        var liveClaim = observeOrdinaryActiveLocked(context, root, lock, sqliteEpoch, writerEpoch, false, foreground);
        if (!claim.same(liveClaim)) return null;
        // A picked document belongs to the exact authenticated pre-picker
        // database. Check the full byte pin under the stable control lock,
        // before opening a writable SQLite connection.
        if(card!=null&&card.expectedHead()!=null&&(!claim.record.recordDigest.equals(card.expectedHead())
                ||!sha256FileHex(dbFile).equals(card.expectedDb())))throw new IOException("P7_CARD_PICKED_STORE_CHANGED");
        verifyScopedCardPin(reminder,claim.record.recordDigest,dbFile);
        var activeFile = new File(root, ORDINARY_ACTIVE_REHEARSAL);
        var activeDigest = sha256Hex(readBoundedFile(activeFile, 8192));
        var headDigest = sha256Hex(readBoundedFile(new File(root, HEAD_FILE_NAME), MAX_CONTROL_FILE_BYTES));
        var installDigest = sha256Hex(readBoundedFile(new File(root, INSTALLATION_FILE_NAME), MAX_CONTROL_FILE_BYTES));
        JSONObject catalog;
        try (var input = context.getAssets().open("kanata-sqlite-catalog.json")) {
            catalog = new JSONObject(new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
        boolean writing = replyPlan != null || groupWrite != null || groupRole!=null || card!=null || revision!=null || summary!=null || autonomy!=null || lifeGrant!=null || activity!=null || isolation!=null || contact!=null || reminder!=null || (exporter == null
                && action != OrdinaryActiveRehearsalAction.READ_CONVERSATION
                && (action != OrdinaryActiveRehearsalAction.NATIVE_COMMAND
                    || KanataP7NativeChatCommand.isWriting(read)
                    || (read!=null&&read.kind()==KanataP7NativeChatCommand.Kind.INITIALIZE_DEFAULT_PRESET)));
        int flags = (writing ? net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READWRITE
                : net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY)
                | net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS;
        Object result;
        try (var db = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(dbFile.getPath(), raw, null,
                flags, (unused, error) -> {}, null)) {
            if (db.isReadOnly() == writing || !ordinaryActiveDatasetVerified(db, reg.datasetIdentity)) return null;
            if (writing) db.setForeignKeyConstraintsEnabled(true);
            final Thread worker = Thread.currentThread();
            // A single native connection and worker under the original stable lock,
            // while both general writers remain drained. No renderer-supplied proof.
            KanataP7NativeTurnWrite.Guard guard = () -> {
                if (Thread.currentThread() != worker || !foreground.getAsBoolean() || !db.isOpen()
                        || !isP7CredentialControlLockCurrent(root, lock)
                        || !KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(sqliteEpoch)
                        || !KanataDurableWriterCoordinator.isClosedAndDrainedAt(writerEpoch)
                        || !activeDigest.equals(sha256Hex(readBoundedFile(activeFile, 8192)))
                        || !headDigest.equals(sha256Hex(readBoundedFile(new File(root, HEAD_FILE_NAME), MAX_CONTROL_FILE_BYTES)))
                        || !installDigest.equals(sha256Hex(readBoundedFile(new File(root, INSTALLATION_FILE_NAME), MAX_CONTROL_FILE_BYTES)))
                        || !ordinaryActiveRehearsalMatches(context, root, claim.install, claim.record, claim, keys)
                        || !ordinaryWriterPreparationMatches(context, root, claim.install, claim.record, claim, keys)
                        || !sameOrdinaryFileIdentity(claim.database, P7CredentialFilePin.capture(dbFile))
                        || !claim.envelope.equals(P7CredentialFilePin.capture(generationEnvelopeFile(root, reg.generationId)))
                        || !claim.auth.equals(P7CredentialFilePin.capture(new File(generationDir(root, reg.generationId),
                                ORDINARY_REHEARSAL_AUTH_FILE)))
                        || !reg.envelopeSha256Hex.equals(sha256FileHex(generationEnvelopeFile(root, reg.generationId)))
                        || !claim.record.inputDigest.equals(sha256Hex(readBoundedFile(new File(generationDir(root,
                                reg.generationId), ORDINARY_REHEARSAL_AUTH_FILE), 2048))))
                    throw new IOException("P7_ACTIVE_OPERATION_REVOKED");
            };
            guard.check();
            if (exporter != null) {
                var sourcePin = P7CredentialFilePin.capture(dbFile);
                String sourceDigest = sha256FileHex(dbFile);
                result = exporter.export(db, guard);
                guard.check();
                if (!db.isReadOnly() || db.inTransaction() || !sourcePin.equals(P7CredentialFilePin.capture(dbFile))
                        || !sourceDigest.equals(sha256FileHex(dbFile)))
                    throw new IOException("P7_ORDINARY_READ_SOURCE_CHANGED");
            } else if (!writing) {
                if(read!=null&&read.kind()==KanataP7NativeChatCommand.Kind.INSPECT_DEFAULT_PRESET) {
                    boolean available=KanataP7DefaultPresetRehearsal.available(context,testAssets,db,reg.datasetIdentity,guard);
                    result=java.util.Map.of("state","OK","data",java.util.Map.of("available",available));
                }else result = KanataP7NativeChatCommand.isDirectoryInspect(read)?
                            KanataP7NativeDirectorySqlTransaction.execute(db,catalog,guard,read):KanataP7NativeConversationQuery.readAuthenticated(db,catalog,read,context,guard);
                guard.check();
            } else {
                // Only DELETE-journal databases enter this test-only writer.
                try (var mode = db.rawQuery("PRAGMA journal_mode", new Object[0])) {
                    if (!mode.moveToFirst() || !"delete".equalsIgnoreCase(mode.getString(0)) || mode.moveToNext()) return null;
                }
                db.beginTransactionNonExclusive();
                try {
                    if (action == OrdinaryActiveRehearsalAction.ACTIVATE_AND_SEED) {
                        seedOrdinaryActiveFixture(db, testAssets, reg.datasetIdentity); result = Boolean.TRUE;
                    } else if (action == OrdinaryActiveRehearsalAction.ACTIVATE_EMPTY) {
                        // An active empty store is still under the signed-only
                        // veto; explicit preset confirmation is a separate Auth.
                        KanataP7DefaultPresetRehearsal.requireEmpty(db, reg.datasetIdentity, guard);
                        result = Boolean.TRUE;
                    } else if (action == OrdinaryActiveRehearsalAction.SEED_DEFAULT_PRESET) {
                        result = KanataP7DefaultPresetRehearsal.seed(context,testAssets,db,reg.datasetIdentity,guard);
                    } else if (action == OrdinaryActiveRehearsalAction.NATIVE_COMMAND && read!=null
                            && read.kind()==KanataP7NativeChatCommand.Kind.INITIALIZE_DEFAULT_PRESET) {
                        var receipt=KanataP7DefaultPresetRehearsal.seed(context,testAssets,db,reg.datasetIdentity,guard);
                        result=java.util.Map.of("state","OK","data",java.util.Map.of("worldId",receipt.worldId(),"digest",receipt.digest()));
                    } else {
                        var tx = KanataP7NativeTurnSqlTransaction.bind(db, catalog);
                        if(card!=null) result=KanataP7NativeCardImportRehearsal.commitPinned(context,testAssets,db,catalog,guard,card);
                        else if(revision!=null) result=KanataP7NativeMessageRevisionRehearsal.commitPinned(context,testAssets,db,catalog,guard,revision);
                        else if(summary!=null) result=KanataP7NativeSummaryRehearsal.commitPinned(context,testAssets,db,catalog,guard,summary);
                        else if(autonomy!=null) result=KanataP7NativeAutonomyRehearsal.commitPinned(context,testAssets,db,catalog,guard,autonomy);
                        else if(activity!=null) result=KanataP7NativeActivityRehearsal.commitPinned(context,testAssets,db,catalog,guard,activity);
                        else if(isolation!=null) result=KanataP7NativeWorldIsolationRehearsal.commitPinned(context,testAssets,db,catalog,guard,isolation);
                        else if(contact!=null) result=KanataP7NativeContactRehearsal.commitPinned(context,testAssets,db,catalog,guard,contact);
                        else if(reminder!=null){
                            KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,testAssets);
                            reminder.record(context,db,catalog,guard);
                            result=Boolean.TRUE;
                        }
                        else if(lifeGrant!=null) result=KanataP7NativeLifeGrantRehearsal.commitPinned(context,testAssets,db,catalog,guard,lifeGrant);
                        else if(groupRole!=null) result=groupRole.attempt()!=null?
                                KanataP7NativeReplyContextRehearsal.recordGroupRoleUsagePinned(context,testAssets,db,catalog,guard,groupRole):
                                KanataP7NativeReplyContextRehearsal.commitGroupRolePinned(context,testAssets,db,catalog,guard,groupRole);
                        else if(groupWrite!=null) result=KanataP7NativeReplyContextRehearsal.commitGroupPinned(context,testAssets,db,catalog,guard,groupWrite);
                        else if (fullWriter != null) {
                            var actual = KanataP7NativePrivateReply.prepare(tx, guard, replyPlan.world(),
                                    replyPlan.conversation(), replyPlan.source(),replyPlan.deferredClaim());
                            if (!replyPlan.equals(actual)) throw new IOException("P7_PRIVATE_REPLY_CONTEXT_STALE");
                            result = fullWriter.commit(db, guard, replyPlan);
                        } else if (replyPlan != null) result = KanataP7NativePrivateReply.commit(tx, guard, replyPlan);
                        else if (action == OrdinaryActiveRehearsalAction.NATIVE_COMMAND)
                            result = KanataP7NativeChatCommand.isDirectoryMutation(read)?KanataP7NativeDirectorySqlTransaction.execute(db,catalog,guard,read):KanataP7NativeTurnWrite.saveFresh(tx, guard, read);
                        else result = KanataP7NativeTurnWrite.save(tx, guard, turn);
                    }
                    guard.check();
                    db.setTransactionSuccessful();
                } finally { db.endTransaction(); }
            }
        }
        var after = observeOrdinaryActiveLocked(context, root, lock, sqliteEpoch, writerEpoch, false, foreground);
        if (after == null || !claim.record.recordDigest.equals(after.record.recordDigest)
                || !sameOrdinaryFileIdentity(claim.database, after.database)
                || !claim.envelope.equals(after.envelope) || !claim.auth.equals(after.auth)) return null;
        return result;
    }

    private static boolean sameActiveSessionClaim(OrdinaryResumeClaim pinned, OrdinaryResumeClaim observed) {
        return observed != null && pinned.install.installationId.equals(observed.install.installationId)
                && pinned.record.recordDigest.equals(observed.record.recordDigest)
                && pinned.intentDigest.equals(observed.intentDigest)
                && sameOrdinaryFileIdentity(pinned.database, observed.database)
                && pinned.envelope.equals(observed.envelope) && pinned.auth.equals(observed.auth);
    }

    // First-generation command session, still restricted to signed disposable
    // ordinary packages. A native worker owns the KEK; the password does not
    // survive open(), and the general writer veto is never cleared.
    static final class OrdinaryActiveConversationSession implements NativeReplySession {
        private final Context context, assets;
        private final File root;
        private final OrdinaryResumeClaim claim;
        private final long sqliteEpoch, writerEpoch, lockDev, lockIno;
        private final String activeDigest, preparationDigest;
        private final byte[] kek;
        private final java.util.function.BooleanSupplier foreground;
        private final Thread worker = Thread.currentThread();
        private boolean closed, inOperation;
        private KanataP7NativePrivateReply.Plan privateReplyPlan;

        private OrdinaryActiveConversationSession(Context context, Context assets, File root, OrdinaryResumeClaim claim,
                StableControlLock lock, long sqliteEpoch, long writerEpoch, String activeDigest,
                String preparationDigest, byte[] kek, java.util.function.BooleanSupplier foreground) {
            this.context=context; this.assets=assets; this.root=root; this.claim=claim;
            this.sqliteEpoch=sqliteEpoch; this.writerEpoch=writerEpoch; lockDev=lock.dev; lockIno=lock.ino;
            this.activeDigest=activeDigest; this.preparationDigest=preparationDigest;
            this.kek=kek; this.foreground=foreground;
        }

        Object execute(KanataP7NativeChatCommand.Request command) throws Exception {
            if (Thread.currentThread()!=worker) throw new IOException("P7_ORDINARY_SESSION_WRONG_WORKER");
            if (closed) throw new IOException("P7_ORDINARY_SESSION_REVOKED");
            if (command==null || (command.kind()!=KanataP7NativeChatCommand.Kind.READ_CONVERSATION
                    && command.kind()!=KanataP7NativeChatCommand.Kind.SEND_MESSAGE
                    && command.kind()!=KanataP7NativeChatCommand.Kind.LIST_WORLDS
                    && command.kind()!=KanataP7NativeChatCommand.Kind.LIST_CONVERSATIONS
                    && command.kind()!=KanataP7NativeChatCommand.Kind.LIST_CARDS
                    && command.kind()!=KanataP7NativeChatCommand.Kind.LIST_ACTORS
                    && command.kind()!=KanataP7NativeChatCommand.Kind.INSPECT_CONVERSATION_KIND
                    && command.kind()!=KanataP7NativeChatCommand.Kind.INSPECT_LIFE_BINDING
                    && command.kind()!=KanataP7NativeChatCommand.Kind.INSPECT_USAGE_TOTALS
                    && command.kind()!=KanataP7NativeChatCommand.Kind.INSPECT_DEFAULT_PRESET
                    && command.kind()!=KanataP7NativeChatCommand.Kind.INITIALIZE_DEFAULT_PRESET
                    && !KanataP7NativeChatCommand.isDirectoryMutation(command)&&!KanataP7NativeChatCommand.isDirectoryInspect(command)))
                throw new IOException("P7_ORDINARY_COMMAND_REFUSED");
            return executePinned(command, null, null, null);
        }

        @Override public Object backup(RotatedConversationSession.BackupRead exporter) throws Exception {
            if (exporter == null) throw new IOException("P7_ORDINARY_READ_REQUIRED");
            return executePinned(null, exporter, null, null);
        }

        @Override public Object backupPinned(String expectedHead, String expectedDb,
                RotatedConversationSession.BackupRead exporter) throws Exception {
            return backup(pinBackup(claim.record.recordDigest, generationDbFile(root, claim.record.activeGenerationId),
                    expectedHead, expectedDb, exporter));
        }

        @Override public KanataP7NativePrivateReply.Plan preparePrivateReply(String world, String conversation, String source,KanataP7NativeDeferredReply.Claim deferredClaim)throws Exception{
            if (closed || Thread.currentThread()!=worker || privateReplyPlan!=null)
                throw new IOException("P7_PRIVATE_REPLY_SESSION_REFUSED");
            privateReplyPlan = (KanataP7NativePrivateReply.Plan) backup((db,guard) -> {
                JSONObject catalog;
                try (var in=context.getAssets().open("kanata-sqlite-catalog.json")) {
                    catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
                }
                return KanataP7NativePrivateReply.prepare(KanataP7NativeTurnSqlTransaction.observe(db,catalog),
                        guard,world,conversation,source,deferredClaim);
            });
            return privateReplyPlan;
        }

        private void requirePlan(KanataP7NativePrivateReply.Plan plan) throws IOException {
            if (closed || Thread.currentThread()!=worker || plan==null || privateReplyPlan!=plan || inOperation)
                throw new IOException("P7_PRIVATE_REPLY_SESSION_REFUSED");
        }

        @Override public KanataP7NativePrivateReply.Receipt commitPrivateReply(KanataP7NativePrivateReply.Plan plan) throws Exception {
            requirePlan(plan);
            privateReplyPlan=null;
            return (KanataP7NativePrivateReply.Receipt)executePinned(null,null,plan,null);
        }

        @Override public Object commitFullReplyRehearsal(KanataP7NativePrivateReply.Plan plan,
                RotatedConversationSession.FullReplyWrite writer) throws Exception {
            requirePlan(plan);
            if(writer==null)throw new IOException("P7_PRIVATE_REPLY_SESSION_REFUSED");
            privateReplyPlan=null;
            return executePinned(null,null,plan,writer);
        }

        @Override public Object writeFullReplyUsageRehearsal(KanataP7NativePrivateReply.Plan plan,
                RotatedConversationSession.FullReplyWrite writer) throws Exception {
            requirePlan(plan);
            if(writer==null)throw new IOException("P7_PRIVATE_REPLY_SESSION_REFUSED");
            return executePinned(null,null,plan,writer);
        }

        private Object executePinned(KanataP7NativeChatCommand.Request command,
                RotatedConversationSession.BackupRead exporter, KanataP7NativePrivateReply.Plan plan,
                RotatedConversationSession.FullReplyWrite writer) throws Exception {
            return executePinned(command,exporter,plan,writer,null,null);
        }

        // Signed disposable fixture only, no bridge command/production grant.
        KanataP7NativeReplyContextRehearsal.GroupBatch commitGroupFixture(KanataP7NativeReplyContextRehearsal.GroupFixtureWrite group)throws Exception{
            if(group==null||privateReplyPlan!=null)throw new IOException("P7_GROUP_FIXTURE_REFUSED");
            return (KanataP7NativeReplyContextRehearsal.GroupBatch)executePinned(null,null,null,null,group,null);
        }

        KanataP7NativeReplyContextRehearsal.GroupRoleReceipt commitGroupRole(KanataP7NativeReplyContextRehearsal.GroupRoleWrite role)throws Exception{
            if(role==null||role.attempt()!=null||privateReplyPlan!=null)throw new IOException("P7_GROUP_ROLE_REFUSED");
            return (KanataP7NativeReplyContextRehearsal.GroupRoleReceipt)executePinned(null,null,null,null,null,role);
        }

        @Override public Object executeGroupRoleRehearsal(Context testAssets,KanataP7NativeReplyContextRehearsal.GroupRoleWrite role)throws Exception{
            KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,testAssets);
            if(role==null)throw new IOException("P7_GROUP_ROLE_REFUSED");
            if(role.attempt()!=null){recordGroupRoleUsage(role);return Boolean.TRUE;}
            return commitGroupRole(role);
        }

        void recordGroupRoleUsage(KanataP7NativeReplyContextRehearsal.GroupRoleWrite role)throws Exception{
            if(role==null||role.attempt()==null||role.response()!=null||privateReplyPlan!=null)throw new IOException("P7_GROUP_ROLE_USAGE_REFUSED");
            if(!Boolean.TRUE.equals(executePinned(null,null,null,null,null,role)))throw new IOException("P7_GROUP_ROLE_USAGE_REFUSED");
        }

        private Object executePinned(KanataP7NativeChatCommand.Request command,
                RotatedConversationSession.BackupRead exporter, KanataP7NativePrivateReply.Plan plan,
                RotatedConversationSession.FullReplyWrite writer, KanataP7NativeReplyContextRehearsal.GroupFixtureWrite group,
                KanataP7NativeReplyContextRehearsal.GroupRoleWrite role) throws Exception {
            return executePinned(command,exporter,plan,writer,group,role,null,null,null,null,null,null,null,null);
        }
        KanataP7NativeCardImportRehearsal.Receipt importCardRehearsal(KanataP7NativeCardImportRehearsal.Request card)throws Exception{
            if(card==null||privateReplyPlan!=null)throw new IOException("P7_CARD_IMPORT_REFUSED");
            return (KanataP7NativeCardImportRehearsal.Receipt)executePinned(null,null,null,null,null,null,card,null,null,null,null,null,null,null);
        }
        // Signed disposable direct worker exercise; other native session routes
        // use the closed scoped-write protocol, never a generic M2 writer.
        KanataP7NativeMessageRevisionRehearsal.Receipt reviseMessageRehearsal(KanataP7NativeMessageRevisionRehearsal.Request revision)throws Exception{
            if(revision==null||privateReplyPlan!=null)throw new IOException("P7_MESSAGE_REVISION_REFUSED");
            return (KanataP7NativeMessageRevisionRehearsal.Receipt)executePinned(null,null,null,null,null,null,null,revision,null,null,null,null,null,null);
        }
        // Only the signed one-source fixture can exercise these summary task
        // operations. No production planner or general web writer authority.
        KanataP7NativeSummaryRehearsal.Receipt summaryRehearsal(KanataP7NativeSummaryRehearsal.Request summary)throws Exception{
            if(summary==null||privateReplyPlan!=null)throw new IOException("P7_SUMMARY_REFUSED");
            return (KanataP7NativeSummaryRehearsal.Receipt)executePinned(null,null,null,null,null,null,null,null,summary,null,null,null,null,null);
        }
        // Signed disposable rule-window fixture; not a generic scheduler or bridge.
        KanataP7NativeAutonomyRehearsal.Receipt autonomyRehearsal(KanataP7NativeAutonomyRehearsal.Request autonomy)throws Exception{
            if(autonomy==null||privateReplyPlan!=null)throw new IOException("P7_AUTONOMY_REFUSED");
            return (KanataP7NativeAutonomyRehearsal.Receipt)executePinned(null,null,null,null,null,null,null,null,null,autonomy,null,null,null,null);
        }
        // Signed disposable role/grant/derived-memory exercise, no production API.
        KanataP7NativeLifeGrantRehearsal.Receipt lifeGrantRehearsal(KanataP7NativeLifeGrantRehearsal.Request lifeGrant)throws Exception{
            if(lifeGrant==null||privateReplyPlan!=null)throw new IOException("P7_LIFE_GRANT_REFUSED");
            return (KanataP7NativeLifeGrantRehearsal.Receipt)executePinned(null,null,null,null,null,null,null,null,null,null,lifeGrant,null,null,null);
        }
        // Signed disposable owner-activity proof only. No general renderer command.
        KanataP7NativeActivityRehearsal.Receipt activityRehearsal(KanataP7NativeActivityRehearsal.Request activity)throws Exception{
            if(activity==null||privateReplyPlan!=null)throw new IOException("P7_ACTIVITY_REFUSED");
            return (KanataP7NativeActivityRehearsal.Receipt)executePinned(null,null,null,null,null,null,null,null,null,null,null,activity,null,null);
        }
        // Signed same-card independent-world proof only. No production or renderer route.
        KanataP7NativeWorldIsolationRehearsal.Receipt worldIsolationRehearsal(KanataP7NativeWorldIsolationRehearsal.Request isolation)throws Exception{
            if(isolation==null||privateReplyPlan!=null)throw new IOException("P7_WORLD_ISOLATION_REFUSED");
            return (KanataP7NativeWorldIsolationRehearsal.Receipt)executePinned(null,null,null,null,null,null,null,null,null,null,null,null,isolation,null);
        }
        // Signed synthetic lifecycle, never a renderer/platform scheduling authority.
        KanataP7NativeContactRehearsal.Receipt contactRehearsal(KanataP7NativeContactRehearsal.Request contact)throws Exception{
            if(contact==null||contact.stage()==KanataP7NativeContactRehearsal.Stage.READ||privateReplyPlan!=null)
                throw new IOException("P7_CONTACT_REFUSED");
            return (KanataP7NativeContactRehearsal.Receipt)executePinned(null,null,null,null,null,null,null,null,null,null,null,null,null,contact);
        }
        private Object executePinned(KanataP7NativeChatCommand.Request command,
                RotatedConversationSession.BackupRead exporter, KanataP7NativePrivateReply.Plan plan,
                RotatedConversationSession.FullReplyWrite writer, KanataP7NativeReplyContextRehearsal.GroupFixtureWrite group,
                KanataP7NativeReplyContextRehearsal.GroupRoleWrite role, KanataP7NativeCardImportRehearsal.Request card,
            KanataP7NativeMessageRevisionRehearsal.Request revision, KanataP7NativeSummaryRehearsal.Request summary, KanataP7NativeAutonomyRehearsal.Request autonomy, KanataP7NativeLifeGrantRehearsal.Request lifeGrant, KanataP7NativeActivityRehearsal.Request activity, KanataP7NativeWorldIsolationRehearsal.Request isolation, KanataP7NativeContactRehearsal.Request contact) throws Exception {
            return executePinned(command,exporter,plan,writer,group,role,card,revision,summary,autonomy,lifeGrant,activity,isolation,contact,null);
        }
        void recordRoleReminderRehearsal(KanataP7NativeRoleReminder.Write reminder)throws Exception{
            recordLifeCallRehearsal(reminder);
        }
        @Override public void executeScopedWriteRehearsal(Context testAssets,KanataP7NativeScopedWrite life)throws Exception{
            KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,testAssets);
            recordLifeCallRehearsal(life);
        }
        void recordLifeCallRehearsal(KanataP7NativeScopedWrite reminder)throws Exception{
            if(reminder==null||!reminder.current().getAsBoolean()||!scopedWriteAllowed(reminder,privateReplyPlan)||!Boolean.TRUE.equals(executePinned(null,null,null,null,null,null,null,null,null,null,null,null,null,null,reminder)))
                throw new IOException("P7_ROLE_REMINDER_REFUSED");
            if(reminder instanceof KanataP7NativeDeferredReply.FailureWrite)privateReplyPlan=null;
        }
        private Object executePinned(KanataP7NativeChatCommand.Request command,
                RotatedConversationSession.BackupRead exporter, KanataP7NativePrivateReply.Plan plan,
                RotatedConversationSession.FullReplyWrite writer, KanataP7NativeReplyContextRehearsal.GroupFixtureWrite group,
                KanataP7NativeReplyContextRehearsal.GroupRoleWrite role, KanataP7NativeCardImportRehearsal.Request card,
            KanataP7NativeMessageRevisionRehearsal.Request revision, KanataP7NativeSummaryRehearsal.Request summary, KanataP7NativeAutonomyRehearsal.Request autonomy, KanataP7NativeLifeGrantRehearsal.Request lifeGrant, KanataP7NativeActivityRehearsal.Request activity, KanataP7NativeWorldIsolationRehearsal.Request isolation, KanataP7NativeContactRehearsal.Request contact,KanataP7NativeScopedWrite reminder) throws Exception {
            if(Thread.currentThread()!=worker) throw new IOException("P7_ORDINARY_SESSION_WRONG_WORKER");
            if(closed || inOperation)throw new IOException("P7_ORDINARY_SESSION_REVOKED");
            if ((command==null?0:1)+(exporter==null?0:1)+(plan==null?0:1)+(group==null?0:1)+(role==null?0:1)+(card==null?0:1)+(revision==null?0:1)+(summary==null?0:1)+(autonomy==null?0:1)+(lifeGrant==null?0:1)+(activity==null?0:1)+(isolation==null?0:1)+(contact==null?0:1)+(reminder==null?0:1)!=1 || (writer!=null && plan==null))
                throw new IOException("P7_ORDINARY_OPERATION_REFUSED");
            inOperation=true;
            byte[] dek=null, raw=null;
            java.util.function.BooleanSupplier currentLife=()->!closed && foreground.getAsBoolean() && (reminder==null||reminder.current().getAsBoolean());
            try (var lock=acquireExistingControlLock(root)) {
                if (lock.dev!=lockDev || lock.ino!=lockIno || !currentLife.getAsBoolean()
                        || !activeDigest.equals(sha256Hex(readBoundedFile(new File(root, ORDINARY_ACTIVE_REHEARSAL),8192)))
                        || !preparationDigest.equals(sha256Hex(readBoundedFile(new File(root, ORDINARY_WRITER_PREPARATION),8192))))
                    throw new IOException("P7_ORDINARY_SESSION_REVOKED");
                var current=observeOrdinaryActiveLocked(context,root,lock,sqliteEpoch,writerEpoch,false,currentLife);
                if (!sameActiveSessionClaim(claim,current)) throw new IOException("P7_ORDINARY_SESSION_REVOKED");
                var env=generationEnvelopeFile(root,current.record.activeGenerationId);
                dek=KanataKeyEnvelope.unwrap(kek, KanataKeyEnvelope.readHeader(new android.util.AtomicFile(env)));
                raw=KanataKeyEnvelope.rawSqlCipherKey(dek);
                var answer=runOrdinaryActiveAuthorized(context,assets,root,lock,current,sqliteEpoch,writerEpoch,
                        currentLife,OrdinaryActiveRehearsalAction.NATIVE_COMMAND,null,command,raw,exporter,plan,writer,group,role,card,revision,summary,autonomy,lifeGrant,activity,isolation,contact,reminder);
                if (answer==null) throw new IOException("P7_ORDINARY_COMMAND_REFUSED");
                return answer;
            } catch (Exception | LinkageError refused) { close(); throw refused; }
            finally { inOperation=false; if (dek!=null) Arrays.fill(dek,(byte)0); if (raw!=null) Arrays.fill(raw,(byte)0); }
        }

        @Override public void close() {
            if (Thread.currentThread()!=worker) throw new IllegalStateException("P7_ORDINARY_SESSION_WRONG_WORKER");
            if (closed) return;
            closed=true; privateReplyPlan=null; Arrays.fill(kek,(byte)0);
        }
    }

    // Advisory only. Actual command admission repeats authenticated marker,
    // identity, writer fences and native credential verification.
    static boolean isActiveOrdinaryConversationRehearsal(Context context, Context testAssets) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, testAssets);
        var observed = probe(context, defaultControlRoot(context), null, null);
        return observed.blocked && ORDINARY_ACTIVE_REASON.equals(observed.reasonCode)
                && observed.headRecord != null && observed.installation != null;
    }

    static OrdinaryActiveConversationSession openOrdinaryActiveConversationSession(Context context, Context testAssets,
            char[] password, long sqliteEpoch, long writerEpoch, java.util.function.BooleanSupplier foreground) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,testAssets);
        if (android.os.Looper.myLooper()==android.os.Looper.getMainLooper() || foreground==null
                || !foreground.getAsBoolean() || password==null || password.length<4 || password.length>1024) return null;
        File root=defaultControlRoot(context).getCanonicalFile();
        var keys=AndroidKeyStoreBackend.INSTANCE;
        OrdinaryResumeClaim claim;
        JSONObject header;
        byte[] verifier;
        String active, preparation;
        try (var lock=acquireExistingControlLock(root)) {
            claim=observeOrdinaryActiveLocked(context,root,lock,sqliteEpoch,writerEpoch,false,foreground);
            if (claim==null) return null;
            var reg=claim.record.previousGeneration;
            header=KanataKeyEnvelope.readHeader(new android.util.AtomicFile(generationEnvelopeFile(root,reg.generationId)));
            var scope=KanataP7EnrollmentAuthRecord.Scope.genesis(context.getPackageName(),claim.install.installationId,
                    reg.generationId,reg.datasetIdentity,reg.envelopeSha256Hex);
            verifier=readQaFreshVerifier(new File(generationDir(root,reg.generationId),ORDINARY_REHEARSAL_AUTH_FILE),
                    claim.install.aeadKeyAlias,ordinaryRehearsalAad(claim.install.installationId,reg.generationId),keys,scope);
            active=sha256Hex(readBoundedFile(new File(root,ORDINARY_ACTIVE_REHEARSAL),8192));
            preparation=sha256Hex(readBoundedFile(new File(root,ORDINARY_WRITER_PREPARATION),8192));
        }
        try {
            if (!KanataP7PersistedAuthProbe.verifyValue(new String(verifier,StandardCharsets.US_ASCII),password)) return null;
        } finally { Arrays.fill(verifier,(byte)0); }
        byte[] kek=null,dek=null,raw=null;
        boolean transferred=false;
        try {
            kek=KanataP7NativeCredentialKdf.derive(password,header.getString("salt"));
            dek=KanataKeyEnvelope.unwrap(kek,header); raw=KanataKeyEnvelope.rawSqlCipherKey(dek);
            System.loadLibrary("sqlcipher");
            try (var lock=acquireExistingControlLock(root)) {
                if (!claim.same(observeOrdinaryActiveLocked(context,root,lock,sqliteEpoch,writerEpoch,false,foreground))
                        || !active.equals(sha256Hex(readBoundedFile(new File(root,ORDINARY_ACTIVE_REHEARSAL),8192)))
                        || !preparation.equals(sha256Hex(readBoundedFile(new File(root,ORDINARY_WRITER_PREPARATION),8192)))) return null;
                var reg=claim.record.previousGeneration;
                try (var db=net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(generationDbFile(root,reg.generationId).getPath(),
                        raw,null,net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY
                        |net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS,(unused,error)->{},null)) {
                    if (!db.isReadOnly() || !ordinaryActiveDatasetVerified(db,reg.datasetIdentity)) return null;
                }
                if (!claim.same(observeOrdinaryActiveLocked(context,root,lock,sqliteEpoch,writerEpoch,false,foreground))) return null;
                var result=new OrdinaryActiveConversationSession(context,testAssets,root,claim,lock,sqliteEpoch,writerEpoch,
                        active,preparation,kek,foreground);
                transferred=true; return result;
            }
        } finally {
            if (!transferred && kek!=null) Arrays.fill(kek,(byte)0);
            if (dek!=null) Arrays.fill(dek,(byte)0); if (raw!=null) Arrays.fill(raw,(byte)0);
        }
    }

    private static boolean sameOrdinaryFileIdentity(P7CredentialFilePin first, P7CredentialFilePin second) {
        return first.device == second.device && first.inode == second.inode;
    }

    private static boolean ordinaryActiveDatasetVerified(net.zetetic.database.sqlcipher.SQLiteDatabase db,
            String dataset) throws Exception {
        try (var row = db.rawQuery("SELECT user_id,data_version FROM dataset_metadata WHERE singleton=1", new Object[0]);
             var integrity = db.rawQuery("PRAGMA cipher_integrity_check", new Object[0]);
             var check = db.rawQuery("PRAGMA quick_check(1)", new Object[0])) {
            return row.moveToFirst() && dataset.equals(row.getString(0)) && row.getLong(1) == 1L
                    && !row.moveToNext() && !integrity.moveToFirst() && check.moveToFirst()
                    && "ok".equals(check.getString(0)) && !check.moveToNext();
        }
    }

    // Synthetic scope provisioning only, never counted as the business send.
    // Reads the build-generated test APK asset, not a caller-selected file or SQL.
    private static void seedOrdinaryActiveFixture(net.zetetic.database.sqlcipher.SQLiteDatabase db,
            Context testAssets, String owner) throws Exception {
        try (var row = db.rawQuery("SELECT (SELECT count(*) FROM worlds)+(SELECT count(*) FROM messages)", new Object[0])) {
            if (!row.moveToFirst() || row.getLong(0) != 0 || row.moveToNext()) throw new IOException("P7_SEED_NOT_EMPTY");
        }
        JSONObject fixture;
        try (var in = testAssets.getAssets().open("kanata-p7-send-fixture.json")) {
            byte[] bytes = in.readNBytes(262145);
            if (bytes.length > 262144) throw new IOException("P7_SEED_OVERSIZE");
            fixture = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
        }
        var commands = fixture.getJSONArray("commands");
        if (commands.length() <= 0 || commands.length() >= 200) throw new IOException("P7_SEED_SCOPE");
        for (int i = 0; i < commands.length(); i++) {
            var command = commands.getJSONObject(i);
            String sql = command.getString("sql");
            if (!sql.matches("^INSERT INTO (worlds|character_cards|card_versions|world_identities|character_instances|conversations|conversation_participants)\\([a-z_,]+\\) VALUES\\([?,]+\\)$"))
                throw new IOException("P7_SEED_SCOPE");
            var args = command.getJSONArray("params");
            Object[] binds = new Object[args.length()];
            for (int j = 0; j < binds.length; j++) {
                Object value = args.get(j);
                binds[j] = value == JSONObject.NULL ? null : "__P7_ACTIVE_DATASET_OWNER__".equals(value) ? owner : value;
            }
            db.execSQL(sql, binds);
        }
        try (var row = db.rawQuery("PRAGMA foreign_key_check", new Object[0])) {
            if (row.moveToFirst()) throw new IOException("P7_SEED_FOREIGN_KEYS");
        }
        try (var row = db.rawQuery("SELECT count(*) FROM messages", new Object[0])) {
            if (!row.moveToFirst() || row.getLong(0) != 0 || row.moveToNext()) throw new IOException("P7_SEED_MESSAGE_PRESENT");
        }
    }

    // Deliberate read-only verification of the ordinary rehearsal. The normal authoritative
    // probe remains blocked, so this is never a live worker/session or a formal release gate.
    static boolean verifyOrdinaryEnrollmentRehearsal(Context context, Context testAssets, char[] password) throws Exception {
        try (var session = openOrdinaryEnrollmentReadSession(context, testAssets, password)) {
            return session != null;
        }
    }

    static java.util.Map<String, Object> readOrdinaryEnrollmentConversation(Context context,
            Context testAssets, char[] password, KanataP7NativeChatCommand.Request request) throws Exception {
        if (request == null || request.kind() != KanataP7NativeChatCommand.Kind.READ_CONVERSATION) return null;
        try (var session = openOrdinaryEnrollmentReadSession(context, testAssets, password)) {
            return session == null ? null : session.read(request);
        }
    }

    // One pinned, read-only native connection, confined to its originating worker.
    // No renderer registration, write admission, or ordinary activation.
    static final class OrdinaryEnrollmentReadSession implements AutoCloseable {
        private final Context context;
        private final File root, db, env;
        private final String installation, digest, generation;
        private final long lockDevice, lockInode;
        private final P7CredentialFilePin dbPin, envelopePin;
        private final Thread worker = Thread.currentThread();
        private final KanataP7NativeReadOnlyOpenKey key;
        private final net.zetetic.database.sqlcipher.SQLiteDatabase handle;
        private final JSONObject catalog;
        private boolean closed;

        private OrdinaryEnrollmentReadSession(Context context, File root, File db, File env,
                String installation, String digest, String generation, long lockDevice, long lockInode,
                P7CredentialFilePin dbPin, P7CredentialFilePin envelopePin,
                KanataP7NativeReadOnlyOpenKey key, net.zetetic.database.sqlcipher.SQLiteDatabase handle,
                JSONObject catalog) {
            this.context = context.getApplicationContext(); this.root = root; this.db = db; this.env = env;
            this.installation = installation; this.digest = digest; this.generation = generation;
            this.lockDevice = lockDevice; this.lockInode = lockInode; this.dbPin = dbPin;
            this.envelopePin = envelopePin; this.key = key; this.handle = handle; this.catalog = catalog;
        }

        private boolean current(StableControlLock lock) throws Exception {
            var state = probeLocked(context, root, AndroidKeyStoreBackend.INSTANCE, FaultInjector.NONE);
            return !closed && handle.isOpen() && handle.isReadOnly()
                    && state.blocked && ORDINARY_REHEARSAL_REASON.equals(state.reasonCode)
                    && state.headRecord != null && state.installation != null
                    && installation.equals(state.installation.installationId)
                    && digest.equals(state.headRecord.recordDigest)
                    && generation.equals(state.headRecord.activeGenerationId)
                    && lockDevice == lock.dev && lockInode == lock.ino
                    && dbPin.equals(P7CredentialFilePin.capture(db))
                    && envelopePin.equals(P7CredentialFilePin.capture(env));
        }

        java.util.Map<String, Object> read(KanataP7NativeChatCommand.Request request) throws Exception {
            if (Thread.currentThread() != worker || closed || request == null
                    || request.kind() != KanataP7NativeChatCommand.Kind.READ_CONVERSATION) return null;
            try (var lock = acquireExistingControlLock(root)) {
                if (!current(lock)) { close(); return null; }
                var result = KanataP7NativeConversationQuery.read(handle, catalog, request);
                if (!current(lock)) { close(); return null; }
                return result;
            } catch (Exception | LinkageError refused) {
                close();
                return null;
            }
        }

        @Override public void close() {
            if (Thread.currentThread() != worker) throw new IllegalStateException("P7_READ_SESSION_WRONG_WORKER");
            if (closed) return;
            closed = true;
            try { handle.close(); } finally { key.close(); }
        }
    }

    static OrdinaryEnrollmentReadSession openOrdinaryEnrollmentReadSession(Context context,
            Context testAssets, char[] password) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, testAssets);
        File root = defaultControlRoot(context).getCanonicalFile();
        var keys = AndroidKeyStoreBackend.INSTANCE;
        P7CredentialFilePin dbPin, envelopePin;
        String installation, digest, generation, dataset;
        long lockDevice, lockInode;
        JSONObject header;
        byte[] verifier;
        try (StableControlLock lock = acquireExistingControlLock(root)) {
            var state = probeLocked(context, root, keys, FaultInjector.NONE);
            if (!state.blocked || !ORDINARY_REHEARSAL_REASON.equals(state.reasonCode)
                    || state.headRecord == null || state.installation == null) return null;
            var reg = state.headRecord.previousGeneration;
            installation = state.installation.installationId;
            generation = reg.generationId;
            dataset = reg.datasetIdentity;
            digest = state.headRecord.recordDigest;
            lockDevice = lock.dev;
            lockInode = lock.ino;
            File db = generationDbFile(root, generation), env = generationEnvelopeFile(root, generation);
            dbPin = P7CredentialFilePin.capture(db);
            envelopePin = P7CredentialFilePin.capture(env);
            header = KanataKeyEnvelope.readHeader(new android.util.AtomicFile(env));
            var scope = KanataP7EnrollmentAuthRecord.Scope.genesis(context.getPackageName(),
                    installation, generation, dataset, reg.envelopeSha256Hex);
            verifier = readQaFreshVerifier(new File(generationDir(root, generation), ORDINARY_REHEARSAL_AUTH_FILE),
                    state.installation.aeadKeyAlias, ordinaryRehearsalAad(installation, generation), keys, scope);
        }
        try {
            if (!KanataP7PersistedAuthProbe.verifyValue(new String(verifier, StandardCharsets.US_ASCII), password))
                return null;
        } finally { Arrays.fill(verifier, (byte) 0); }
        var key = KanataP7NativeReadOnlyOpenKey.deriveOutsideLock(password, header);
        net.zetetic.database.sqlcipher.SQLiteDatabase handle = null;
        boolean transferred = false;
        try (StableControlLock lock = acquireExistingControlLock(root)) {
            var state = probeLocked(context, root, keys, FaultInjector.NONE);
            File db = generationDbFile(root, generation), env = generationEnvelopeFile(root, generation);
            if (!state.blocked || !ORDINARY_REHEARSAL_REASON.equals(state.reasonCode)
                    || state.headRecord == null || state.installation == null
                    || !installation.equals(state.installation.installationId) || !digest.equals(state.headRecord.recordDigest)
                    || lockDevice != lock.dev || lockInode != lock.ino
                    || !dbPin.equals(P7CredentialFilePin.capture(db))
                    || !envelopePin.equals(P7CredentialFilePin.capture(env))) return null;
            handle = key.openPinnedReadOnly(db);
            try (var row = handle.rawQuery("SELECT user_id,data_version FROM dataset_metadata WHERE singleton=1", new Object[0]);
                 var integrity = handle.rawQuery("PRAGMA cipher_integrity_check", new Object[0]);
                 var check = handle.rawQuery("PRAGMA quick_check(1)", new Object[0])) {
                if (!(handle.isReadOnly() && row.moveToFirst() && dataset.equals(row.getString(0))
                        && row.getLong(1) == 1L && !row.moveToNext() && !integrity.moveToFirst()
                        && check.moveToFirst() && "ok".equals(check.getString(0)) && !check.moveToNext())) return null;
            }
            JSONObject catalog;
            try (var in = context.getAssets().open("kanata-sqlite-catalog.json")) {
                catalog = new JSONObject(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
            var result = new OrdinaryEnrollmentReadSession(context, root, db, env, installation, digest,
                    generation, lockDevice, lockInode, dbPin, envelopePin, key, handle, catalog);
            if (!result.current(lock)) return null;
            transferred = true;
            return result;
        } finally {
            if (!transferred) {
                try { if (handle != null) handle.close(); } finally { key.close(); }
            }
        }
    }

    /** Native transaction primitive; takes no credential data and never overwrites evidence. */
    static void persistP7EnrollmentIntentSentinel(File directory) throws Exception {
        if (directory == null || !OsConstants.S_ISDIR(lstatMode(directory))) {
            throw new IOException("P7_ORDINARY_ENROLLMENT_DIRECTORY_UNVERIFIED");
        }
        File marker = new File(directory, KanataP7SettingsStorageRoute.ORDINARY_ENROLLMENT_INTENT);
        FileDescriptor descriptor = Os.open(marker.getPath(), OsConstants.O_WRONLY | OsConstants.O_CREAT
                | OsConstants.O_EXCL | OsConstants.O_NOFOLLOW | OsConstants.O_CLOEXEC, 0600);
        try {
            Os.fsync(descriptor);
        } finally {
            Os.close(descriptor);
        }
        fsyncDirectoryStrict(directory);
    }

    private static boolean ordinaryFreshDiskAndWriterFence(File root, File noBackup, StableControlLock lock,
            long sqliteEpoch, long writerEpoch) throws Exception {
        // A recursive handle has no FileLock of its own. Enrollment must be
        // rooted in the exact still-held outer cross-process lock, not recursion.
        return lock.fileLock != null && lock.fileLock.isValid()
                && isP7CredentialControlLockCurrent(root, lock)
                && KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(sqliteEpoch)
                && KanataDurableWriterCoordinator.isClosedAndDrainedAt(writerEpoch)
                && lstatMode(new File(noBackup, KanataSqlitePlugin.FALLBACK_ROOT_NAME)) == 0
                && !KanataP7SettingsStorageRoute.hasUnfinishedEnrollment(noBackup)
                && KanataP7SettingsStorageRoute.onlyKnownUninitializedEntries(root.list());
    }

    private static boolean isP7CredentialControlLockCurrent(File root, StableControlLock lock) throws Exception {
        if (lock == null || lock.closed || !lock.processLock.isHeldByCurrentThread()
                || !root.equals(root.getCanonicalFile())) return false;
        File path = new File(root, LOCK_FILE_NAME);
        if (!path.getCanonicalFile().equals(lock.lockFile.getCanonicalFile())) return false;
        StructStat actual = Os.lstat(path.getPath());
        return OsConstants.S_ISREG(actual.st_mode) && actual.st_dev == lock.dev
                && actual.st_ino == lock.ino && actual.st_nlink == 1;
    }

    /** Independent native readback of the detached enrolled slot; never authorizes live writers. */
    static boolean verifyQaNativeFreshEnrollment(Context context, String laneId, char[] password) throws Exception {
        File root = qaNativeFreshEnrollmentRoot(context, laneId);
        if (!OsConstants.S_ISDIR(lstatMode(root))) return false;
        var keys = AndroidKeyStoreBackend.INSTANCE;
        try (StableControlLock ignored = acquireControlLock(root)) {
            var state = probeLocked(context, root, keys, FaultInjector.NONE);
            if (!state.initialized || state.blocked || !"READY".equals(state.recoveryAction)
                    || state.installation == null || state.headRecord == null
                    || !STATE_FINALIZED.equals(state.headRecord.state) || state.headRecord.sequence != 0L) return false;
            String gen = state.headRecord.activeGenerationId;
            String aead = defaultAeadAlias(context) + "-native-fresh-" + laneId;
            if (!aead.equals(state.installation.aeadKeyAlias)
                    || !(defaultHmacAlias(context) + "-native-fresh-" + laneId).equals(state.installation.hmacKeyAlias)) return false;
            var registration = authenticatedCredentialGenesisRegistration(state, context.getPackageName());
            if (registration == null) return false;
            requireQaFreshGenerationFiles(root, registration);
            verifyGenerationMaterialsOnDisk(root, registration);
            var scope = KanataP7EnrollmentAuthRecord.Scope.genesis(context.getPackageName(),
                    state.installation.installationId, gen, registration.datasetIdentity, registration.envelopeSha256Hex);
            byte[] plain = readQaFreshVerifier(new File(generationDir(root, gen), QA_FRESH_AUTH_FILE), aead,
                    freshQaAuthAad(state.installation.installationId, gen, laneId), keys, scope);
            try { return KanataP7PersistedAuthProbe.verifyValue(new String(plain, StandardCharsets.US_ASCII), password); }
            finally { Arrays.fill(plain, (byte) 0); }
        }
    }

    private static final class DetachedFreshClaim {
        final String installation, headDigest, authDigest, generation, datasetIdentity, envelopeDigest;
        final long lockDevice, lockInode;

        DetachedFreshClaim(String installation, String headDigest, String authDigest,
                String generation, String datasetIdentity, String envelopeDigest, long lockDevice, long lockInode) {
            this.installation = installation;
            this.headDigest = headDigest;
            this.authDigest = authDigest;
            this.generation = generation;
            this.datasetIdentity = datasetIdentity;
            this.envelopeDigest = envelopeDigest;
            this.lockDevice = lockDevice;
            this.lockInode = lockInode;
        }

        boolean same(DetachedFreshClaim other) {
            return other != null && lockDevice == other.lockDevice && lockInode == other.lockInode
                    && installation.equals(other.installation) && headDigest.equals(other.headDigest)
                    && authDigest.equals(other.authDigest) && generation.equals(other.generation)
                    && datasetIdentity.equals(other.datasetIdentity) && envelopeDigest.equals(other.envelopeDigest);
        }
    }

    private static DetachedFreshClaim observeDetachedFreshClaim(Context context, File root,
            String laneId, KeyBackend keys, StableControlLock lock) throws Exception {
        StructStat liveLock = Os.lstat(new File(root, LOCK_FILE_NAME).getPath());
        if (!OsConstants.S_ISREG(liveLock.st_mode) || liveLock.st_dev != lock.dev || liveLock.st_ino != lock.ino
                || !root.equals(root.getCanonicalFile()) || !root.equals(qaNativeFreshEnrollmentRoot(context, laneId))) return null;
        var state = probeLocked(context, root, keys, FaultInjector.NONE);
        var registration = authenticatedCredentialGenesisRegistration(state, context.getPackageName());
        if (registration == null || registration.datasetIdentity.isBlank()
                || registration.datasetIdentity.length() > 128) return null;
        String generation = registration.generationId;
        requireQaFreshGenerationFiles(root, registration);
        // Detached material is sealed. Do not let AtomicFile recover a backup or
        // SQLite read an unbound journal/WAL during even a read-only proof.
        File generationDirectory = generationDir(root, generation);
        for (String name : new String[] { "envelope.json.bak", "envelope.json.new",
                "kanata.db-wal", "kanata.db-shm", "kanata.db-journal" }) {
            if (lstatMode(new File(generationDirectory, name)) != 0) return null;
        }
        verifyGenerationMaterialsOnDisk(root, registration);
        return new DetachedFreshClaim(state.installation.installationId, state.headRecord.recordDigest,
                state.headRecord.inputDigest, generation, registration.datasetIdentity, registration.envelopeSha256Hex, lock.dev, lock.ino);
    }

    // Input must come from probeLocked with filesystem identity independently pinned.
    // V1 genesis is deliberately separate from the positive-sequence v3 successor.
    // This predicate does not validate the credential frame or grant a session.
    private static GenerationRegistration authenticatedCredentialGenesisRegistration(
            AuthoritativeState state, String expectedPackage) {
        if (!state.initialized || state.blocked || !"READY".equals(state.recoveryAction)
                || state.installation == null || !expectedPackage.equals(state.installation.packageName)
                || state.headRecord == null) return null;
        var head = state.headRecord;
        if (!STATE_FINALIZED.equals(head.state) || head.sequence != 0L || head.epoch != 0L
                || !"genesis".equals(head.kind) || !DIR_NONE.equals(head.decisionDirection)
                || !head.inputDigest.matches("[a-f0-9]{64}")
                || !head.recordDigest.matches("[a-f0-9]{64}")) return null;
        var registration = head.previousGeneration;
        return registration != null && !registration.absent
                && registration.generationId.equals(head.activeGenerationId)
                && !registration.dbSha256Hex.isEmpty() && !registration.envelopeSha256Hex.isEmpty()
                ? registration : null;
    }

    /**
     * One native read-only open, tied to the exact detached Auth/HEAD and stable lock.
     * No credential or transferable capability leaves this method. Not a live worker or a grant.
     */
    static boolean verifyAndReadQaNativeFreshEnrollment(Context context, String laneId, char[] password) throws Exception {
        return verifyAndReadQaNativeFreshEnrollment(context, laneId, password, () -> true);
    }

    // The detached host supplies only a cheap, monotonic lifetime check, never a storage callback.
    static boolean verifyAndReadQaNativeFreshEnrollment(Context context, String laneId, char[] password,
            java.util.function.BooleanSupplier ownerCurrent) throws Exception {
        File root = qaNativeFreshEnrollmentRoot(context, laneId);
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper() || password == null
                || password.length < 4 || password.length > 1024 || !OsConstants.S_ISDIR(lstatMode(root))) return false;
        var keys = AndroidKeyStoreBackend.INSTANCE;
        DetachedFreshClaim claim;
        byte[] rawVerifier = null;
        JSONObject capturedHeader;
        try {
            try (StableControlLock lock = acquireControlLock(root)) {
                if (!ownerCurrent.getAsBoolean()) return false;
                claim = observeDetachedFreshClaim(context, root, laneId, keys, lock);
                if (claim == null) return false;
                android.util.Log.i("KanataP7FreshProof", "DETACHED_AUTH_HEAD_CAPTURED");
                capturedHeader = KanataKeyEnvelope.readHeader(new android.util.AtomicFile(
                        generationEnvelopeFile(root, claim.generation)));
                String aead = defaultAeadAlias(context) + "-native-fresh-" + laneId;
                var scope = KanataP7EnrollmentAuthRecord.Scope.genesis(context.getPackageName(),
                        claim.installation, claim.generation, claim.datasetIdentity, claim.envelopeDigest);
                rawVerifier = readQaFreshVerifier(new File(generationDir(root, claim.generation), QA_FRESH_AUTH_FILE),
                        aead, freshQaAuthAad(claim.installation, claim.generation, laneId), keys, scope);
                if (!claim.same(observeDetachedFreshClaim(context, root, laneId, keys, lock))) return false;
            }
            // Password work is intentionally outside the file lock. The pre-KDF observation authorizes nothing.
            if (!ownerCurrent.getAsBoolean()
                    || !KanataP7PersistedAuthProbe.verifyValue(new String(rawVerifier, StandardCharsets.US_ASCII), password)
                    || !ownerCurrent.getAsBoolean()) {
                return false;
            }
            Arrays.fill(rawVerifier, (byte) 0);
            rawVerifier = null;
            android.util.Log.i("KanataP7FreshProof", "DETACHED_AUTH_VERIFIED");
            try (var nativeKey = KanataP7NativeReadOnlyOpenKey.deriveOutsideLock(password, capturedHeader);
                 StableControlLock lock = acquireControlLock(root)) {
                if (!ownerCurrent.getAsBoolean()
                        || !claim.same(observeDetachedFreshClaim(context, root, laneId, keys, lock))
                        || !ownerCurrent.getAsBoolean()) return false;
                android.util.Log.i("KanataP7FreshProof", "DETACHED_REOPEN_ADMITTED");
                boolean read;
                try (var db = nativeKey.openPinnedReadOnly(generationDbFile(root, claim.generation));
                     var rows = db.rawQuery("SELECT count(*) FROM sqlite_master WHERE type='table'", new Object[0]);
                     var integrity = db.rawQuery("PRAGMA cipher_integrity_check", new Object[0]);
                     var structure = db.rawQuery("PRAGMA quick_check(1)", new Object[0]);
                     var dataset = db.rawQuery("SELECT user_id,data_version FROM dataset_metadata WHERE singleton=1",
                             new Object[0])) {
                    read = rows.moveToFirst() && rows.getInt(0) >= 50 && !integrity.moveToFirst()
                            && structure.moveToFirst() && "ok".equals(structure.getString(0))
                            && !structure.moveToNext()
                            // A valid encrypted schema is not sufficient: match the actual
                            // application row to the dataset in this authenticated HEAD.
                            && dataset.moveToFirst() && claim.datasetIdentity.equals(dataset.getString(0))
                            && dataset.getType(1) == android.database.Cursor.FIELD_TYPE_INTEGER
                            && dataset.getLong(1) == 1L && !dataset.moveToNext();
                }
                if (read) {
                    android.util.Log.i("KanataP7FreshProof", "DETACHED_SQLITE_READ_OK");
                }
                boolean current = read && ownerCurrent.getAsBoolean()
                        && claim.same(observeDetachedFreshClaim(context, root, laneId, keys, lock))
                        && ownerCurrent.getAsBoolean();
                if (current) {
                    android.util.Log.i("KanataP7FreshProof", "DETACHED_PIN_RECHECK_OK");
                    android.util.Log.i("KanataP7FreshProof", "DETACHED_DATASET_ROW_BOUND_TO_HEAD");
                }
                return current;
            }
        } finally {
            if (rawVerifier != null) Arrays.fill(rawVerifier, (byte) 0);
        }
    }

    private static void requireQaFreshGenerationFiles(File root, GenerationRegistration generation) throws Exception {
        if (generation == null || generation.absent) throw new IOException("P7_FRESH_AUTH_GENERATION_MISSING");
        File dir = generationDir(root, generation.generationId);
        if (!OsConstants.S_ISDIR(lstatMode(dir.getParentFile())) || !OsConstants.S_ISDIR(lstatMode(dir))) {
            throw new IOException("P7_FRESH_AUTH_GENERATION_MISSING");
        }
        for (File entry : new File[]{generationDbFile(root, generation.generationId),
                generationEnvelopeFile(root, generation.generationId), generationManifestFile(root, generation.generationId)}) {
            if (!OsConstants.S_ISREG(lstatMode(entry))) throw new IOException("P7_FRESH_AUTH_GENERATION_MISSING");
        }
    }

    private static byte[] readQaFreshVerifier(File auth, String alias, byte[] aad, KeyBackend keys,
            KanataP7EnrollmentAuthRecord.Scope scope) throws Exception {
        if (!OsConstants.S_ISREG(lstatMode(auth))) throw new IOException("P7_FRESH_AUTH_ARTIFACT_MISSING");
        var frame = new JSONObject(new String(readBoundedFile(auth, 2048), StandardCharsets.US_ASCII));
        if (frame.length() != 2) throw new IOException("P7_FRESH_AUTH_ARTIFACT_INVALID");
        byte[] plain = keys.aeadDecrypt(alias, Base64.decode(frame.getString("iv"), Base64.NO_WRAP),
                Base64.decode(frame.getString("ciphertext"), Base64.NO_WRAP), aad);
        try { return KanataP7EnrollmentAuthRecord.decodeVerifier(scope, plain); }
        finally { if (plain != null) Arrays.fill(plain, (byte) 0); }
    }

    static boolean onlyVerifiedP7QaUninitializedRootEntries(File root) throws ErrnoException {
        int rootMode = lstatMode(root);
        if (rootMode == 0) return true;
        if (!OsConstants.S_ISDIR(rootMode)) return false;
        String[] entries = root.list();
        if (entries == null) return false;
        for (String entry : entries) {
            if (!LOCK_FILE_NAME.equals(entry)
                    || !OsConstants.S_ISREG(lstatMode(new File(root, entry)))) return false;
        }
        return true;
    }

    private static AuthoritativeState initializeControlRootWithMaterial(
            Context context,
            File controlRoot,
            String hmacAlias,
            String aeadAlias,
            String initialActiveGenerationId,
            GenerationRegistration initialActiveGen,
            KeyBackend keyBackend,
            FaultInjector faults, BeforeGenesis beforeGenesis) throws TxControlException {
        return initializeControlRootWithMaterial(context, controlRoot, hmacAlias, aeadAlias,
                initialActiveGenerationId, initialActiveGen, keyBackend, faults, beforeGenesis, null);
    }

    private static AuthoritativeState initializeControlRootWithMaterial(
            Context context, File controlRoot, String hmacAlias, String aeadAlias,
            String initialActiveGenerationId, GenerationRegistration initialActiveGen, KeyBackend keyBackend,
            FaultInjector faults, BeforeGenesis beforeGenesis, BeforeGenesisHead beforeHead) throws TxControlException {
        FaultInjector fi = faults != null ? faults : FaultInjector.NONE;
        KeyBackend kb = keyBackend != null ? keyBackend : AndroidKeyStoreBackend.INSTANCE;
        try (StableControlLock ignored = acquireControlLock(controlRoot)) {
            File installFile = new File(controlRoot, INSTALLATION_FILE_NAME);
            File headFile = new File(controlRoot, HEAD_FILE_NAME);
            File recordsDir = new File(controlRoot, RECORDS_DIR_NAME);
            File payloadsDir = new File(controlRoot, PAYLOADS_DIR_NAME);
            File gensDir = new File(controlRoot, GENERATIONS_DIR_NAME);
            File stagingRegDir = new File(controlRoot, STAGING_REG_DIR_NAME);

            boolean anyExisting = fileExists(installFile)
                    || fileExists(headFile)
                    || dirHasEntries(recordsDir)
                    || dirHasEntries(payloadsDir);
            if (anyExisting) {
                throw new TxControlException("TX_CONTROL_ALREADY_INITIALIZED_OR_CORRUPT",
                        "Refusing to overwrite or blank existing control root materials");
            }

            fi.beforeKeystoreAccess("ensureKeysExist");
            kb.ensureKeysExist(hmacAlias, aeadAlias);

            ensureDirectoryWithParentSync(recordsDir, fi);
            ensureDirectoryWithParentSync(payloadsDir, fi);
            ensureDirectoryWithParentSync(gensDir, fi);
            ensureDirectoryWithParentSync(stagingRegDir, fi);

            String installationId = "inst-" + randomHex16();
            long nowMs = System.currentTimeMillis();

            JSONObject installCanonical = new JSONObject();
            installCanonical.put("aeadKeyAlias", aeadAlias);
            installCanonical.put("createdAtMs", nowMs);
            installCanonical.put("hmacKeyAlias", hmacAlias);
            installCanonical.put("installationId", installationId);
            installCanonical.put("maxSupportedVersion", MAX_SUPPORTED_VERSION);
            installCanonical.put("minSupportedVersion", MIN_SUPPORTED_VERSION);
            installCanonical.put("packageName", context.getPackageName());
            installCanonical.put("protocolVersion", PROTOCOL_VERSION);

            byte[] installEnvelope = buildAuthenticatedEnvelope(
                    kb, fi, hmacAlias, installationId, "installation", installCanonical);
            writeAtomicDurableVerified(installFile, installEnvelope, "installation", fi);
            String genesisInputDigest = beforeGenesis == null ? "" : beforeGenesis.materialize();

            String activeGenId = initialActiveGenerationId == null ? "" : initialActiveGenerationId;
            ControlRecord genesis = new ControlRecord(
                    PROTOCOL_VERSION,
                    installationId,
                    0L,
                    "genesis-" + randomHex16(),
                    "genesis",
                    "kanata-portable-v1",
                    Arrays.asList("kanata", "todo", "settings", "vault"),
                    "system-init",
                    0L,
                    STATE_FINALIZED,
                    DIR_NONE,
                    false,
                    "",
                    initialActiveGen,
                    null,
                    activeGenId,
                    genesisInputDigest,
                    "",
                    "initialized",
                    nowMs,
                    "");

            String genesisDigest = persistImmutableRecordLocked(controlRoot, kb, fi, hmacAlias, installationId, genesis);
            if (beforeHead != null) beforeHead.pin(genesis, genesisDigest);
            persistAuthoritativeHeadLocked(controlRoot, kb, fi, hmacAlias, genesis, genesisDigest);

            return probeLocked(context, controlRoot, kb, fi);
        } catch (TxControlException e) {
            throw e;
        } catch (Exception e) {
            throw new TxControlException("TX_CONTROL_INIT_FAILED", "Control root initialization failed", e);
        }
    }

    /**
     * Probe authoritative durable state under cross-process control.lock.
     * Never scans records/ to guess state if head.json is absent or corrupted.
     */
    public static AuthoritativeState probe(
            Context context,
            File controlRoot,
            KeyBackend keyBackend,
            FaultInjector faults) throws TxControlException {
        FaultInjector fi = faults != null ? faults : FaultInjector.NONE;
        KeyBackend kb = keyBackend != null ? keyBackend : AndroidKeyStoreBackend.INSTANCE;
        LegacyInventory legacy = inspectLegacyRestoreArtifacts(context);

        int rootMode;
        try {
            rootMode = lstatMode(controlRoot);
        } catch (ErrnoException e) {
            return new AuthoritativeState(false, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                    "TX_CONTROL_IO_ERROR", null, null, legacy);
        }
        if (rootMode == 0) {
            boolean blocked = !legacy.clean;
            String action = blocked ? (legacy.orphanOrConflict ? "BLOCKED_LEGACY_CONFLICT" : "BLOCKED_LEGACY_PENDING") : "UNINITIALIZED";
            String reason = blocked ? legacy.status : "NOT_INITIALIZED";
            return new AuthoritativeState(false, blocked, action, reason, null, null, legacy);
        }
        if (!OsConstants.S_ISDIR(rootMode)) {
            return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                    "TX_CONTROL_CORRUPT", null, null, legacy);
        }
        try (StableControlLock ignored = acquireControlLock(controlRoot)) {
            return probeLocked(context, controlRoot, kb, fi);
        }
    }

    @FunctionalInterface
    interface ExistingControlObservation<T> {
        T observe(AuthoritativeState state) throws Exception;
    }

    /**
     * Inspect a verified existing control root and associated inventory in one read-only
     * operation. The callback must not acquire writer admission or mutate preferences.
     * No control root or lock file is created for an uninitialized installation.
     */
    static <T> T observeExistingUnderControlLock(Context context, File root, KeyBackend keys,
            ExistingControlObservation<T> observation, T absent) throws Exception {
        if (!OsConstants.S_ISDIR(lstatMode(root))) return absent;
        File expected = new File(root, LOCK_FILE_NAME);
        if (!OsConstants.S_ISREG(lstatMode(expected))) return absent;
        StructStat before = Os.lstat(expected.getPath());
        try (StableControlLock lock = acquireControlLock(root, false)) {
            if (lock.dev != before.st_dev || lock.ino != before.st_ino) return absent;
            AuthoritativeState state = probeLocked(context, root, keys, FaultInjector.NONE);
            T result = observation.observe(state);
            StructStat after = Os.lstat(expected.getPath());
            return OsConstants.S_ISREG(after.st_mode)
                    && after.st_dev == lock.dev && after.st_ino == lock.ino ? result : absent;
        }
    }

    /**
     * Strictly serialized in-lock CAS state transition.
     * Re-reads and authenticates head + current record under control.lock before validating:
     * - installation identity & protocol version
     * - expectedSeq == head.sequence
     * - expectedDigest == head.recordDigest == SHA256(current authenticated record bytes)
     * - legal state edge & irreversible decision direction
     * - preparedDigest binding on DECISION / progress updates
     * - owner / epoch match (unless explicit takeoverEpoch > current.epoch)
     */
    public static ControlRecord compareAndSetTransition(
            Context context,
            File controlRoot,
            String expectedTxnId,
            String ownerId,
            long expectedEpoch,
            long expectedSeq,
            String expectedDigest,
            String nextState,
            String nextDirection,
            boolean abortOnly,
            String expectedPreparedDigest,
            GenerationRegistration previousGen,
            GenerationRegistration targetGen,
            String activeGenerationId,
            String inputDigest,
            String payloadId,
            String progress,
            String kind,
            String scope,
            List<String> participants,
            boolean allowOwnerTakeover,
            long takeoverNewEpoch,
            KeyBackend keyBackend,
            FaultInjector faults) throws TxControlException {
        FaultInjector fi = faults != null ? faults : FaultInjector.NONE;
        KeyBackend kb = keyBackend != null ? keyBackend : AndroidKeyStoreBackend.INSTANCE;

        requireNoOrdinaryEnrollmentIntent(context);
        try (StableControlLock ignored = acquireControlLock(controlRoot)) {
            requireNoOrdinaryEnrollmentIntent(context);
            AuthoritativeState current = probeLocked(context, controlRoot, kb, fi);
            if (!current.initialized || current.installation == null || current.headRecord == null) {
                throw new TxControlException("TX_CONTROL_CORRUPT",
                        "Cannot CAS on uninitialized or corrupt control root: " + current.reasonCode);
            }
            if (!current.legacyInventory.clean) {
                throw new TxControlException("LEGACY_NEW_CONFLICT",
                        "Cannot advance new durable tx while legacy restore artifacts exist: " + current.legacyInventory.status);
            }

            ControlRecord cur = current.headRecord;
            if (!isValidScopeForKind(cur.kind, cur.scope)) {
                throw new TxControlException("TX_CONTROL_SCOPE_INVALID",
                        "Current authoritative rotation record has invalid scope");
            }
            if (cur.sequence != expectedSeq) {
                throw new TxControlException("CAS_SEQUENCE_MISMATCH",
                        "Expected seq " + expectedSeq + " but head is " + cur.sequence);
            }
            if (expectedDigest == null || !MessageDigest.isEqual(
                    expectedDigest.getBytes(StandardCharsets.UTF_8),
                    cur.recordDigest.getBytes(StandardCharsets.UTF_8))) {
                throw new TxControlException("CAS_DIGEST_MISMATCH", "Expected head recordDigest mismatch");
            }

            validateLegalEdge(cur, nextState, nextDirection, abortOnly, expectedPreparedDigest, previousGen, targetGen);

            boolean startingNewTxn = STATE_FINALIZED.equals(cur.state) && STATE_GATE.equals(nextState);
            if (!startingNewTxn) {
                if (!cur.txnId.equals(expectedTxnId)) {
                    throw new TxControlException("CAS_TXN_MISMATCH", "Transaction ID mismatch");
                }
                if (allowOwnerTakeover) {
                    if (ROTATION_TX_KIND.equals(cur.kind) && cur.epoch != expectedEpoch) {
                        throw new TxControlException("CAS_OWNER_OR_EPOCH_MISMATCH", "Rotation takeover epoch changed");
                    }
                    if (takeoverNewEpoch <= cur.epoch) {
                        throw new TxControlException("CAS_EPOCH_STALE",
                                "Takeover epoch must strictly exceed current epoch " + cur.epoch);
                    }
                } else {
                    if (!cur.ownerId.equals(ownerId) || cur.epoch != expectedEpoch) {
                        throw new TxControlException("CAS_OWNER_OR_EPOCH_MISMATCH",
                                "Owner/epoch mismatch: expected " + ownerId + "@" + expectedEpoch
                                        + " vs current " + cur.ownerId + "@" + cur.epoch);
                    }
                }
            }

            String nextTxnId = startingNewTxn
                    ? (expectedTxnId != null && !expectedTxnId.isEmpty() ? expectedTxnId : "txn-" + randomHex16())
                    : cur.txnId;
            long nextEpoch = startingNewTxn
                    ? Math.max(cur.epoch + 1L, expectedEpoch)
                    : (allowOwnerTakeover ? takeoverNewEpoch : cur.epoch);
            String nextOwner = ownerId != null && !ownerId.isEmpty() ? ownerId : cur.ownerId;
            long nextSeq = cur.sequence + 1L;
            long nowMs = System.currentTimeMillis();

            GenerationRegistration resolvedPrev;
            GenerationRegistration resolvedTarget;
            String resolvedActiveGen = activeGenerationId != null ? activeGenerationId : cur.activeGenerationId;
            String resolvedKind;
            String resolvedScope;
            List<String> resolvedParticipants;
            String resolvedInputDigest;
            String resolvedPayloadId;
            String resolvedPreparedDigest = cur.preparedDigest;

            if (STATE_DECISION.equals(nextState) || STATE_FINALIZED.equals(nextState)) {
                // R03.5: After PREPARED, previous, target, abortOnly, kind, scope, participants, inputDigest,
                // and payloadId are strictly IMMUTABLE. Reject any caller attempting to substitute fields
                // while carrying the old preparedDigest!
                if (expectedPreparedDigest == null || !expectedPreparedDigest.equals(cur.preparedDigest)) {
                    throw new TxControlException("CAS_PREPARED_DIGEST_MISMATCH",
                            "DECISION/FINALIZED requires exact preparedDigest binding");
                }
                if (previousGen != null && !sameGenerationRegistration(previousGen, cur.previousGeneration)) {
                    throw new TxControlException("CAS_PREPARED_BINDING_IMMUTABLE",
                            "Cannot replace previousGeneration after PREPARED");
                }
                if (targetGen != null && !sameGenerationRegistration(targetGen, cur.targetGeneration)) {
                    throw new TxControlException("CAS_PREPARED_BINDING_IMMUTABLE",
                            "Cannot replace targetGeneration after PREPARED");
                }
                if (abortOnly != cur.abortOnly) {
                    throw new TxControlException("CAS_PREPARED_BINDING_IMMUTABLE",
                            "Cannot change abortOnly flag after PREPARED");
                }
                if (kind != null && !kind.isEmpty() && !kind.equals(cur.kind)) {
                    throw new TxControlException("CAS_PREPARED_BINDING_IMMUTABLE",
                            "Cannot replace kind after PREPARED");
                }
                if (scope != null && !scope.isEmpty() && !scope.equals(cur.scope)) {
                    throw new TxControlException("CAS_PREPARED_BINDING_IMMUTABLE",
                            "Cannot replace scope after PREPARED");
                }
                if (participants != null && !participants.isEmpty() && !participants.equals(cur.participants)) {
                    throw new TxControlException("CAS_PREPARED_BINDING_IMMUTABLE",
                            "Cannot replace participants after PREPARED");
                }
                if (inputDigest != null && !inputDigest.isEmpty() && !inputDigest.equals(cur.inputDigest)) {
                    throw new TxControlException("CAS_PREPARED_BINDING_IMMUTABLE",
                            "Cannot replace inputDigest after PREPARED");
                }
                if (payloadId != null && !payloadId.isEmpty() && !payloadId.equals(cur.payloadId)) {
                    throw new TxControlException("CAS_PREPARED_BINDING_IMMUTABLE",
                            "Cannot replace payloadId after PREPARED");
                }
                String recomputed = computePreparedDigest(
                        current.installation.installationId,
                        cur.txnId,
                        cur.abortOnly,
                        cur.inputDigest,
                        cur.scope,
                        cur.participants,
                        cur.previousGeneration,
                        cur.targetGeneration);
                if (!recomputed.equals(cur.preparedDigest)) {
                    throw new TxControlException("CAS_PREPARED_DIGEST_MISMATCH",
                            "Stored preparedDigest does not match frozen PREPARED bindings");
                }
                resolvedPrev = cur.previousGeneration;
                resolvedTarget = cur.targetGeneration;
                resolvedKind = cur.kind;
                resolvedScope = cur.scope;
                resolvedParticipants = cur.participants;
                resolvedInputDigest = cur.inputDigest;
                resolvedPayloadId = cur.payloadId;
                resolvedPreparedDigest = cur.preparedDigest;
            } else {
                boolean gateTransition = STATE_GATE.equals(nextState);
                resolvedPrev = previousGen != null ? previousGen : cur.previousGeneration;
                resolvedTarget = (abortOnly || gateTransition)
                        ? targetGen
                        : (targetGen != null ? targetGen : cur.targetGeneration);
                resolvedKind = (kind != null && !kind.isEmpty()) ? kind : cur.kind;
                resolvedScope = (scope != null && !scope.isEmpty()) ? scope : cur.scope;
                resolvedParticipants = (participants != null && !participants.isEmpty())
                        ? participants : cur.participants;
                if (ROTATION_TX_KIND.equals(resolvedKind)) {
                    resolvedParticipants = deduplicateParticipants(resolvedParticipants);
                    if (resolvedParticipants.isEmpty()) {
                        throw new TxControlException("CAS_ROTATION_PARTICIPANTS_REQUIRED",
                                "Rotation transaction requires non-empty participants");
                    }
                    if ((gateTransition || cur.participants.contains(NATIVE_ROTATION_PARTICIPANT))
                            && !resolvedParticipants.contains(NATIVE_ROTATION_PARTICIPANT)) {
                        throw new TxControlException("CAS_ROTATION_NATIVE_PARTICIPANT_REQUIRED",
                                "Native cleanup must be bound to the rotation transaction");
                    }
                }
                resolvedInputDigest = gateTransition
                        ? (inputDigest != null ? inputDigest : "")
                        : ((inputDigest != null && !inputDigest.isEmpty()) ? inputDigest : cur.inputDigest);
                resolvedPayloadId = gateTransition
                        ? (payloadId != null ? payloadId : "")
                        : ((payloadId != null && !payloadId.isEmpty()) ? payloadId : cur.payloadId);
                requireValidTransactionScope(resolvedKind, resolvedScope);
                if (STATE_GATE.equals(nextState)) {
                    resolvedPreparedDigest = "";
                } else if (STATE_PREPARED.equals(nextState)) {
                    resolvedPreparedDigest = computePreparedDigest(
                            current.installation.installationId,
                            nextTxnId,
                            abortOnly,
                            resolvedInputDigest,
                            resolvedScope,
                            resolvedParticipants,
                            resolvedPrev,
                            resolvedTarget);
                }
            }

            // On DECISION(dir), verify selected generation directory materials exist on disk before head switch.
            if (STATE_DECISION.equals(nextState)) {
                GenerationRegistration chosen = DIR_TARGET.equals(nextDirection) ? resolvedTarget : resolvedPrev;
                if (chosen == null) {
                    throw new TxControlException("GENERATION_MATERIAL_MISSING",
                            "Chosen generation registration missing for direction=" + nextDirection);
                }
                if (!chosen.absent) {
                    verifyGenerationMaterialsOnDisk(controlRoot, chosen);
                    resolvedActiveGen = chosen.generationId;
                } else {
                    resolvedActiveGen = "";
                }
            } else if (STATE_FINALIZED.equals(nextState)) {
                GenerationRegistration chosen = DIR_TARGET.equals(cur.decisionDirection)
                        ? resolvedTarget : resolvedPrev;
                if (chosen != null && !chosen.absent) {
                    verifyGenerationMaterialsOnDisk(controlRoot, chosen);
                    resolvedActiveGen = chosen.generationId;
                }
            }

            ControlRecord nextRecord = new ControlRecord(
                    PROTOCOL_VERSION,
                    current.installation.installationId,
                    nextSeq,
                    nextTxnId,
                    resolvedKind,
                    resolvedScope,
                    resolvedParticipants,
                    nextOwner,
                    nextEpoch,
                    nextState,
                    STATE_DECISION.equals(nextState) ? nextDirection : (STATE_FINALIZED.equals(nextState) ? cur.decisionDirection : DIR_NONE),
                    STATE_PREPARED.equals(nextState) ? abortOnly : cur.abortOnly,
                    resolvedPreparedDigest,
                    resolvedPrev,
                    resolvedTarget,
                    resolvedActiveGen,
                    resolvedInputDigest,
                    resolvedPayloadId,
                    resolvePayloadOwnerId(cur, nextState, resolvedPayloadId, nextOwner),
                    resolvePayloadEpoch(cur, nextState, resolvedPayloadId, nextEpoch),
                    resolveCleanupStatusForTransition(cur, nextState, resolvedKind, resolvedParticipants),
                    resolveCleanupPendingForTransition(nextState, resolvedKind, resolvedParticipants),
                    Collections.emptyList(),
                    progress == null ? "" : progress,
                    nowMs,
                    "");

            // Order strictly per G-04:
            // 1) Generation materials already synced on disk.
            // 2) Publish immutable authenticated control record + fsync + rename + dir fsync + readback.
            String nextDigest = persistImmutableRecordLocked(
                    controlRoot, kb, fi, current.installation.hmacKeyAlias, current.installation.installationId, nextRecord);

            // 3) Atomically install authoritative head (sole linearization point) + fsync + rename + dir fsync + readback.
            persistAuthoritativeHeadLocked(
                    controlRoot, kb, fi, current.installation.hmacKeyAlias, nextRecord, nextDigest);

            return new ControlRecord(
                    nextRecord.protocolVersion,
                    nextRecord.installationId,
                    nextRecord.sequence,
                    nextRecord.txnId,
                    nextRecord.kind,
                    nextRecord.scope,
                    nextRecord.participants,
                    nextRecord.ownerId,
                    nextRecord.epoch,
                    nextRecord.state,
                    nextRecord.decisionDirection,
                    nextRecord.abortOnly,
                    nextRecord.preparedDigest,
                    nextRecord.previousGeneration,
                    nextRecord.targetGeneration,
                    nextRecord.activeGenerationId,
                    nextRecord.inputDigest,
                    nextRecord.payloadId,
                    nextRecord.payloadOwnerId,
                    nextRecord.payloadEpoch,
                    nextRecord.cleanupStatus,
                    nextRecord.cleanupPendingParticipants,
                    nextRecord.cleanupCompletedParticipants,
                    nextRecord.progress,
                    nextRecord.updatedAtMs,
                    nextDigest);
        } catch (TxControlException e) {
            throw e;
        } catch (Exception e) {
            throw new TxControlException("TX_CAS_FAILED", "Durable CAS transition failed", e);
        }
    }

    /** The exact authenticated head a rotation caller observed before doing any work. */
    public static final class RotationHeadBinding {
        public final String txnId;
        public final String ownerId;
        public final long epoch;
        public final long sequence;
        public final String recordDigest;

        public RotationHeadBinding(String txnId, String ownerId, long epoch, long sequence, String recordDigest) {
            this.txnId = txnId;
            this.ownerId = ownerId;
            this.epoch = epoch;
            this.sequence = sequence;
            this.recordDigest = recordDigest;
        }

        public RotationHeadBinding(ControlRecord record) {
            this(record.txnId, record.ownerId, record.epoch, record.sequence, record.recordDigest);
        }

        public void requireMatch(ControlRecord current) throws TxControlException {
            if (!current.txnId.equals(txnId)) {
                throw new TxControlException("CAS_TXN_MISMATCH", "Rotation transaction identity changed");
            }
            if (!current.ownerId.equals(ownerId) || current.epoch != epoch) {
                throw new TxControlException("CAS_OWNER_OR_EPOCH_MISMATCH", "Rotation owner or epoch changed");
            }
            if (current.sequence != sequence) {
                throw new TxControlException("CAS_SEQUENCE_MISMATCH", "Rotation head sequence changed");
            }
            if (!current.recordDigest.equals(recordDigest)) {
                throw new TxControlException("CAS_DIGEST_MISMATCH", "Rotation head digest changed");
            }
        }
    }

    private static ControlRecord requireRotationCleanupHead(
            AuthoritativeState current, RotationHeadBinding expected) throws TxControlException {
        if (!current.initialized || current.headRecord == null) {
            throw new TxControlException("TX_CONTROL_CORRUPT", "Cannot clean an unreadable control root");
        }
        ControlRecord cur = current.headRecord;
        requireValidTransactionScope(cur.kind, cur.scope);
        if (!current.legacyInventory.clean) {
            throw new TxControlException("LEGACY_NEW_CONFLICT", "Cannot clean while legacy restore artifacts exist");
        }
        if (!ROTATION_TX_KIND.equals(cur.kind) || !STATE_FINALIZED.equals(cur.state)) {
            throw new TxControlException("ROTATION_CLEANUP_BEFORE_FINALIZED",
                    "Cleanup requires a FINALIZED rotation");
        }
        if (!"BLOCKED_FINALIZED_CLEANUP_PENDING".equals(current.recoveryAction)
                && !"READY".equals(current.recoveryAction)) {
            throw new TxControlException(current.reasonCode, "Cannot clean an invalid rotation head");
        }
        expected.requireMatch(cur);
        if (!DIR_PREVIOUS.equals(cur.decisionDirection) && !DIR_TARGET.equals(cur.decisionDirection)) {
            throw new TxControlException("TX_CONTROL_CLEANUP_STATE_INVALID", "Rotation cleanup requires a persisted direction");
        }
        return cur;
    }

    /** JS may acknowledge only the cross-layer participants it owns, at the exact current head. */
    public static ControlRecord confirmCleanupParticipants(
            Context context, File controlRoot, RotationHeadBinding expected,
            List<String> newlyCompletedParticipants, KeyBackend keyBackend, FaultInjector faults) throws TxControlException {
        KeyBackend kb = keyBackend != null ? keyBackend : AndroidKeyStoreBackend.INSTANCE;
        FaultInjector fi = faults != null ? faults : FaultInjector.NONE;
        try (StableControlLock ignored = acquireControlLock(controlRoot)) {
            AuthoritativeState current = probeLocked(context, controlRoot, kb, FaultInjector.NONE);
            ControlRecord cur = requireRotationCleanupHead(current, expected);
            List<String> completed = deduplicateParticipants(newlyCompletedParticipants);
            if (completed.isEmpty() || !cur.participants.containsAll(completed)) {
                throw new TxControlException("CAS_CLEANUP_PARTICIPANT_INVALID",
                        "Cleanup confirmation requires registered participants");
            }
            if (completed.contains(NATIVE_ROTATION_PARTICIPANT)) {
                throw new TxControlException("CAS_CLEANUP_NATIVE_PARTICIPANT",
                        "Native rotation cleanup must be performed by Native");
            }
            return persistRotationCleanupLocked(controlRoot, current, completed, cur.ownerId, kb, fi);
        } catch (TxControlException e) {
            throw e;
        } catch (Exception e) {
            throw new TxControlException("TX_CLEANUP_CONFIRM_FAILED", "Durable cleanup confirmation failed", e);
        }
    }

    public static final class NativeRotationCleanupResult {
        public final ControlRecord record;
        public final boolean retiredGenerationRemoved;
        public final boolean targetVerifierRemoved;

        private NativeRotationCleanupResult(
                ControlRecord record, boolean retiredGenerationRemoved, boolean targetVerifierRemoved) {
            this.record = record;
            this.retiredGenerationRemoved = retiredGenerationRemoved;
            this.targetVerifierRemoved = targetVerifierRemoved;
        }
    }

    /** Native recovery may pass a new owner only after authenticating against the bound head. */
    public static NativeRotationCleanupResult cleanupNativeRotation(
            Context context, File controlRoot, RotationHeadBinding expected,
            String authenticatedRecoveryOwner, KeyBackend keyBackend, FaultInjector faults) throws TxControlException {
        KeyBackend kb = keyBackend != null ? keyBackend : AndroidKeyStoreBackend.INSTANCE;
        FaultInjector fi = faults != null ? faults : FaultInjector.NONE;
        try (StableControlLock ignored = acquireControlLock(controlRoot)) {
            AuthoritativeState current = probeLocked(context, controlRoot, kb, FaultInjector.NONE);
            ControlRecord cur = requireRotationCleanupHead(current, expected);
            if (CLEANUP_COMPLETE.equals(cur.cleanupStatus)) {
                return new NativeRotationCleanupResult(cur, false, false);
            }
            GenerationRegistration retired = retiredRotationGeneration(cur);
            boolean genRemoved = false;
            if (retired != null && !retired.absent && !retired.generationId.equals(cur.activeGenerationId)) {
                genRemoved = destroyUnreferencedGeneration(context, controlRoot, retired.generationId, null, kb);
            }
            boolean verifierRemoved = deleteRotationVerifier(targetRotationVerifierFile(controlRoot, cur.txnId));
            verifierRemoved |= deleteRotationVerifier(targetRotationVerifierFile(controlRoot, ""));
            // Also sync on idempotent retry after an earlier unlink or directory sync failure.
            fi.beforeParentDirFsync("rotation-retired-verifier");
            fsyncDirectoryStrict(controlRoot);
            requireNativeRotationMaterialsRetired(controlRoot, cur);

            List<String> completed = cur.participants.contains(NATIVE_ROTATION_PARTICIPANT)
                    ? Collections.singletonList(NATIVE_ROTATION_PARTICIPANT) : Collections.emptyList();
            String nextOwner = authenticatedRecoveryOwner == null || authenticatedRecoveryOwner.isEmpty()
                    ? cur.ownerId : authenticatedRecoveryOwner;
            ControlRecord updated = persistRotationCleanupLocked(controlRoot, current, completed, nextOwner, kb, fi);
            return new NativeRotationCleanupResult(updated, genRemoved, verifierRemoved);
        } catch (TxControlException e) {
            throw e;
        } catch (Exception e) {
            throw new TxControlException("TX_NATIVE_CLEANUP_FAILED", "Native rotation cleanup did not complete", e);
        }
    }

    public static File targetRotationVerifierFile(File controlRoot, String txnId) {
        if (txnId == null || txnId.isEmpty()) {
            return new File(controlRoot, LEGACY_TARGET_VERIFIER);
        }
        try {
            String suffix = sha256Hex(txnId.getBytes(StandardCharsets.UTF_8)).substring(0, 24);
            return new File(controlRoot, "recovery-verifier-target-" + suffix + ".json");
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static boolean deleteRotationVerifier(File file) throws ErrnoException, IOException {
        int mode = lstatMode(file);
        if (mode == 0) return false;
        if (!OsConstants.S_ISREG(mode) || !file.delete()) {
            throw new IOException("Failed to remove retired rotation verifier: " + file.getName());
        }
        return true;
    }

    private static GenerationRegistration retiredRotationGeneration(ControlRecord cur) {
        return DIR_TARGET.equals(cur.decisionDirection) ? cur.previousGeneration : cur.targetGeneration;
    }

    private static void requireNativeRotationMaterialsRetired(File controlRoot, ControlRecord cur) throws Exception {
        GenerationRegistration retired = retiredRotationGeneration(cur);
        if ((retired != null && !retired.absent && !retired.generationId.equals(cur.activeGenerationId)
                    && fileExists(generationDir(controlRoot, retired.generationId)))
                || fileExists(targetRotationVerifierFile(controlRoot, cur.txnId))
                || fileExists(targetRotationVerifierFile(controlRoot, ""))) {
            throw new TxControlException("TX_NATIVE_CLEANUP_PENDING", "Retired Native rotation material remains");
        }
    }

    private static ControlRecord persistRotationCleanupLocked(
            File controlRoot, AuthoritativeState current, List<String> completed, String nextOwner,
            KeyBackend kb, FaultInjector fi) throws Exception {
        ControlRecord cur = current.headRecord;
        Set<String> merged = new LinkedHashSet<>(cur.cleanupCompletedParticipants);
        merged.addAll(completed);
        List<String> nextCompleted = new ArrayList<>();
        List<String> nextPending = new ArrayList<>();
        for (String participant : cur.participants) {
            (merged.contains(participant) ? nextCompleted : nextPending).add(participant);
        }
        boolean takeover = !cur.ownerId.equals(nextOwner);
        if (nextCompleted.equals(cur.cleanupCompletedParticipants) && !takeover) {
            return cur;
        }

        GenerationRegistration chosen = DIR_TARGET.equals(cur.decisionDirection)
                ? cur.targetGeneration : cur.previousGeneration;
        if (!cur.activeGenerationId.isEmpty() && chosen != null && !chosen.absent) {
            verifyGenerationMaterialsOnDisk(controlRoot, chosen);
        }
        // Check prior Native acknowledgements as well when the barrier would open.
        if (nextPending.isEmpty()) {
            requireNativeRotationMaterialsRetired(controlRoot, cur);
        }
        String status = nextPending.isEmpty() ? CLEANUP_COMPLETE : CLEANUP_PENDING;
        long nowMs = System.currentTimeMillis();
        ControlRecord next = new ControlRecord(
                cur.protocolVersion, cur.installationId, cur.sequence + 1L, cur.txnId, cur.kind, cur.scope,
                cur.participants, nextOwner, takeover ? Math.addExact(cur.epoch, 1L) : cur.epoch,
                cur.state, cur.decisionDirection, cur.abortOnly, cur.preparedDigest, cur.previousGeneration,
                cur.targetGeneration, cur.activeGenerationId, cur.inputDigest, cur.payloadId,
                cur.payloadOwnerId, cur.payloadEpoch, status, nextPending, nextCompleted,
                nextPending.isEmpty() ? "rotation-cleanup-complete" : "rotation-cleanup-partial", nowMs, "");
        String keyAlias = current.installation.hmacKeyAlias;
        String digest = persistImmutableRecordLocked(controlRoot, kb, fi, keyAlias, cur.installationId, next);
        try {
            persistAuthoritativeHeadLocked(controlRoot, kb, fi, keyAlias, next, digest);
        } catch (Exception commitError) {
            // A failure after rename can expose the new head before its durability is confirmed.
            // Restore the authenticated pending head before releasing the writer lock.
            try {
                JSONObject head = readAndVerifyAuthenticatedEnvelope(new File(controlRoot, HEAD_FILE_NAME),
                        kb, FaultInjector.NONE, keyAlias, cur.installationId, "head");
                if (digest.equals(head.getString("recordDigest"))) {
                    persistAuthoritativeHeadLocked(
                            controlRoot, kb, FaultInjector.NONE, keyAlias, cur, cur.recordDigest);
                }
            } catch (Exception restoreError) {
                commitError.addSuppressed(restoreError);
            }
            throw commitError;
        }
        return ControlRecord.fromCanonicalJson(next.toCanonicalJson(), digest);
    }

    private static List<String> deduplicateParticipants(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Collections.emptyList();
        }
        Set<String> seen = new LinkedHashSet<>();
        for (String item : raw) {
            if (item != null) {
                String trimmed = item.trim();
                if (!trimmed.isEmpty()) {
                    seen.add(trimmed);
                }
            }
        }
        return seen.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(seen));
    }

    private static String resolvePayloadOwnerId(
            ControlRecord cur, String nextState, String resolvedPayloadId, String nextOwner) {
        if (STATE_GATE.equals(nextState)) {
            return (resolvedPayloadId != null && !resolvedPayloadId.isEmpty()) ? nextOwner : "";
        }
        if (STATE_PREPARED.equals(nextState)) {
            boolean changedPayload = resolvedPayloadId != null && !resolvedPayloadId.isEmpty()
                    && !resolvedPayloadId.equals(cur.payloadId);
            if (changedPayload) {
                return nextOwner;
            }
            if (cur.payloadOwnerId != null && !cur.payloadOwnerId.isEmpty()) {
                return cur.payloadOwnerId;
            }
            return (resolvedPayloadId != null && !resolvedPayloadId.isEmpty()) ? cur.ownerId : "";
        }
        return cur.payloadOwnerId != null ? cur.payloadOwnerId : "";
    }

    private static long resolvePayloadEpoch(
            ControlRecord cur, String nextState, String resolvedPayloadId, long nextEpoch) {
        if (STATE_GATE.equals(nextState)) {
            return (resolvedPayloadId != null && !resolvedPayloadId.isEmpty()) ? nextEpoch : 0L;
        }
        if (STATE_PREPARED.equals(nextState)) {
            boolean changedPayload = resolvedPayloadId != null && !resolvedPayloadId.isEmpty()
                    && !resolvedPayloadId.equals(cur.payloadId);
            if (changedPayload) {
                return nextEpoch;
            }
            if (cur.payloadEpoch > 0L) {
                return cur.payloadEpoch;
            }
            return (resolvedPayloadId != null && !resolvedPayloadId.isEmpty()) ? cur.epoch : 0L;
        }
        return cur.payloadEpoch;
    }

    private static String resolveCleanupStatusForTransition(
            ControlRecord cur, String nextState, String resolvedKind, List<String> resolvedParticipants) {
        if (STATE_FINALIZED.equals(nextState) && ROTATION_TX_KIND.equals(resolvedKind)) {
            return CLEANUP_PENDING;
        }
        return CLEANUP_NONE;
    }

    private static List<String> resolveCleanupPendingForTransition(
            String nextState, String resolvedKind, List<String> resolvedParticipants) {
        if (STATE_FINALIZED.equals(nextState) && ROTATION_TX_KIND.equals(resolvedKind)) {
            return deduplicateParticipants(resolvedParticipants);
        }
        return Collections.emptyList();
    }

    private static boolean validateRotationCleanupInvariants(ControlRecord rec) {
        if (rec == null || !isValidCleanupStatus(rec.cleanupStatus)) {
            return false;
        }
        List<String> declared = deduplicateParticipants(rec.participants);
        if (declared.isEmpty()) {
            return false;
        }
        if (!STATE_FINALIZED.equals(rec.state)) {
            return CLEANUP_NONE.equals(rec.cleanupStatus)
                    && rec.cleanupPendingParticipants.isEmpty()
                    && rec.cleanupCompletedParticipants.isEmpty();
        }
        if (!CLEANUP_PENDING.equals(rec.cleanupStatus) && !CLEANUP_COMPLETE.equals(rec.cleanupStatus)) {
            return false;
        }
        Set<String> declaredSet = new LinkedHashSet<>(declared);
        Set<String> pendingSet = new LinkedHashSet<>();
        for (String p : rec.cleanupPendingParticipants) {
            if (p == null || !declaredSet.contains(p) || !pendingSet.add(p)) {
                return false;
            }
        }
        Set<String> doneSet = new LinkedHashSet<>();
        for (String p : rec.cleanupCompletedParticipants) {
            if (p == null || !declaredSet.contains(p) || pendingSet.contains(p) || !doneSet.add(p)) {
                return false;
            }
        }
        if (pendingSet.size() + doneSet.size() != declaredSet.size()) {
            return false;
        }
        if (CLEANUP_PENDING.equals(rec.cleanupStatus)) {
            return !pendingSet.isEmpty();
        }
        return pendingSet.isEmpty();
    }

    /**
     * Persist an AEAD-encrypted sensitive recovery payload under controlRoot/payloads/
     * using the independent AndroidKeyStore AES-256-GCM key with domain-separated AAD.
     */
    public static String writeEncryptedPayload(
            Context context,
            File controlRoot,
            String txnId,
            String role,
            String generationId,
            byte[] plaintext,
            KeyBackend keyBackend,
            FaultInjector faults) throws TxControlException {
        FaultInjector fi = faults != null ? faults : FaultInjector.NONE;
        KeyBackend kb = keyBackend != null ? keyBackend : AndroidKeyStoreBackend.INSTANCE;
        try (StableControlLock ignored = acquireControlLock(controlRoot)) {
            AuthoritativeState st = probeLocked(context, controlRoot, kb, fi);
            if (!st.initialized || st.installation == null) {
                throw new TxControlException("TX_CONTROL_CORRUPT", "Control root not initialized for payload write");
            }
            validateSafeId(txnId, "INVALID_TXN_ID");
            validateSafeId(role, "INVALID_PAYLOAD_ROLE");
            String safeGen = generationId == null ? "" : generationId;
            byte[] aad = ("ForMyself/TxPayload/v1\0" + st.installation.installationId
                    + "\0" + txnId + "\0" + role + "\0" + safeGen).getBytes(StandardCharsets.UTF_8);
            fi.beforeKeystoreAccess("aeadEncrypt");
            EncryptedPayload enc = kb.aeadEncrypt(st.installation.aeadKeyAlias, plaintext, aad);
            String payloadId = "pl-" + randomHex16();
            JSONObject obj = new JSONObject();
            obj.put("ciphertextBase64", Base64.encodeToString(enc.ciphertext, Base64.NO_WRAP));
            obj.put("generationId", safeGen);
            obj.put("ivBase64", Base64.encodeToString(enc.iv, Base64.NO_WRAP));
            obj.put("payloadId", payloadId);
            obj.put("role", role);
            obj.put("txnId", txnId);
            obj.put("version", 1);
            byte[] raw = obj.toString().getBytes(StandardCharsets.UTF_8);
            File payloadsDir = new File(controlRoot, PAYLOADS_DIR_NAME);
            ensureDirectoryWithParentSync(payloadsDir, fi);
            File target = new File(payloadsDir, payloadId + ".aead.json");
            writeAtomicDurableVerified(target, raw, "payload", fi);
            return payloadId;
        } catch (TxControlException e) {
            throw e;
        } catch (Exception e) {
            throw new TxControlException("TX_PAYLOAD_WRITE_FAILED", "Failed to write encrypted payload", e);
        }
    }

    /** Read and authenticate an AEAD-encrypted sensitive recovery payload. */
    public static byte[] readEncryptedPayload(
            Context context,
            File controlRoot,
            String payloadId,
            String expectedTxnId,
            String expectedRole,
            String expectedGenerationId,
            KeyBackend keyBackend,
            FaultInjector faults) throws TxControlException {
        FaultInjector fi = faults != null ? faults : FaultInjector.NONE;
        KeyBackend kb = keyBackend != null ? keyBackend : AndroidKeyStoreBackend.INSTANCE;
        try (StableControlLock ignored = acquireControlLock(controlRoot)) {
            AuthoritativeState st = probeLocked(context, controlRoot, kb, fi);
            if (!st.initialized || st.installation == null) {
                throw new TxControlException("TX_CONTROL_CORRUPT", "Control root not initialized for payload read");
            }
            return readEncryptedPayloadLocked(controlRoot, st.installation, payloadId,
                    expectedTxnId, expectedRole, expectedGenerationId, kb, fi);
        } catch (TxControlException e) {
            throw e;
        } catch (Exception e) {
            throw new TxControlException("TX_PAYLOAD_READ_FAILED", "Failed to open encrypted payload", e);
        }
    }

    private static byte[] readEncryptedPayloadLocked(File controlRoot, InstallationRegistry installation,
            String payloadId, String expectedTxnId, String expectedRole, String expectedGenerationId,
            KeyBackend kb, FaultInjector fi) throws Exception {
        validateSafeId(payloadId, "INVALID_PAYLOAD_ID");
        File target = new File(new File(controlRoot, PAYLOADS_DIR_NAME), payloadId + ".aead.json");
        byte[] raw = readBoundedFile(target, MAX_CONTROL_FILE_BYTES);
        JSONObject obj = new JSONObject(new String(raw, StandardCharsets.UTF_8));
        if (KanataDurableProtocolVersion.readExact(obj.opt("version")) != 1
                || !payloadId.equals(obj.opt("payloadId"))
                || !expectedTxnId.equals(obj.opt("txnId"))
                || !expectedRole.equals(obj.opt("role"))
                || !(expectedGenerationId == null ? "" : expectedGenerationId).equals(obj.opt("generationId"))) {
            throw new TxControlException("TX_PAYLOAD_BINDING_MISMATCH", "Payload metadata binding mismatch");
        }
        byte[] iv = Base64.decode(obj.getString("ivBase64"), Base64.NO_WRAP);
        byte[] ct = Base64.decode(obj.getString("ciphertextBase64"), Base64.NO_WRAP);
        byte[] aad = ("ForMyself/TxPayload/v1\0" + installation.installationId
                + "\0" + expectedTxnId + "\0" + expectedRole + "\0"
                + (expectedGenerationId == null ? "" : expectedGenerationId)).getBytes(StandardCharsets.UTF_8);
        fi.beforeKeystoreAccess("aeadDecrypt");
        return kb.aeadDecrypt(installation.aeadKeyAlias, iv, ct, aad);
    }

    /**
     * Isolated P7 only: remove the one authenticated prepared payload bound to the exact terminal
     * head. The durable intent allows retry after unlink but before directory sync; it is not
     * another cleanup acknowledgement and never changes the head or opens writers.
     */
    static boolean retireP7PreparedCredentialPayload(Context context, RotationHeadBinding expected,
            FaultInjector faults) throws TxControlException {
        if (context == null || expected == null || !KanataP7NativeChatPlugin.nativeRotationIdentity(context) || !KanataP7PreviousReplayDatabaseVerifier.writersFenced()) return false;
        var keys = AndroidKeyStoreBackend.INSTANCE;
        var fi = faults != null ? faults : FaultInjector.NONE;
        final String role = KanataP7UnpublishedRotationSummary.PREPARED_ROLE;
        final String receiptKind = "p7-prepared-payload-retirement";
        try {
            File root = effectiveControlRoot(context);
            try (StableControlLock ignored = acquireControlLock(root)) {
                var state = probeLocked(context, root, keys, FaultInjector.NONE);
                var head = requireRotationCleanupHead(state, expected);
                if (state.blocked || !"READY".equals(state.recoveryAction) || state.installation == null
                        || !CLEANUP_COMPLETE.equals(head.cleanupStatus) || head.abortOnly
                        || !head.ownerId.startsWith("native-") || !head.ownerId.equals(head.payloadOwnerId)
                        || head.epoch != head.payloadEpoch || !ROTATION_TX_SCOPE.equals(head.scope)
                        || !head.participants.equals(List.of("auth", "passwords", NATIVE_ROTATION_PARTICIPANT))
                        || !head.cleanupCompletedParticipants.equals(head.participants)
                        || !head.cleanupPendingParticipants.isEmpty()
                        || head.previousGeneration == null || head.previousGeneration.absent
                        || head.targetGeneration == null || head.targetGeneration.absent
                        || head.previousGeneration.generationId.equals(head.targetGeneration.generationId)
                        || head.payloadId == null || !head.payloadId.matches("pl-[a-f0-9]{32}")
                        || head.recordDigest == null || !head.recordDigest.matches("[a-f0-9]{64}")) return false;
                var chosen = DIR_TARGET.equals(head.decisionDirection) ? head.targetGeneration : head.previousGeneration;
                var retired = DIR_TARGET.equals(head.decisionDirection) ? head.previousGeneration : head.targetGeneration;
                if (!head.activeGenerationId.equals(chosen.generationId)
                        || fileExists(generationDir(root, retired.generationId))) return false;
                assertSelectedGenerationReceipt(context, root, head, keys);

                File dir = new File(root, PAYLOADS_DIR_NAME);
                if (!OsConstants.S_ISDIR(lstatMode(dir))) return false;
                File file = new File(dir, head.payloadId + ".aead.json");
                File receipt = new File(dir, receiptKind + "-" + head.recordDigest + ".json");
                String install = state.installation.installationId;
                String alias = state.installation.hmacKeyAlias;
                int receiptMode = lstatMode(receipt);
                boolean intent = receiptMode != 0;
                if (intent) {
                    if (!OsConstants.S_ISREG(receiptMode)) return false;
                    var bound = readAndVerifyAuthenticatedEnvelope(receipt, keys, FaultInjector.NONE,
                            alias, install, receiptKind);
                    if (!head.recordDigest.equals(bound.optString("headDigest"))
                            || !head.payloadId.equals(bound.optString("payloadId"))) return false;
                    // A bound intent implies we can safely retry. A missing file without one
                    // is a lost artifact, not an authenticated retirement.
                    if (lstatMode(file) == 0) {
                        fi.beforeParentDirFsync(receiptKind);
                        fsyncDirectoryStrict(dir);
                        return KanataP7PreviousReplayDatabaseVerifier.writersFenced();
                    }
                }
                StructStat before = Os.lstat(file.getPath());
                if (!OsConstants.S_ISREG(before.st_mode) || before.st_nlink != 1) return false;
                var envelope = new JSONObject(new String(readBoundedFile(file, MAX_CONTROL_FILE_BYTES),
                        StandardCharsets.UTF_8));
                if (!head.payloadId.equals(envelope.optString("payloadId"))) return false;
                byte[] raw = readEncryptedPayloadLocked(root, state.installation, head.payloadId, head.txnId,
                        role, head.targetGeneration.generationId, keys, FaultInjector.NONE);
                try {
                    if (!head.inputDigest.equals(sha256Hex(raw))) return false;
                    var body = new JSONObject(new String(raw, StandardCharsets.UTF_8));
                    if (body.length() != 6 || !Integer.valueOf(2).equals(body.opt("version"))) return false;
                } finally {
                    Arrays.fill(raw, (byte) 0);
                }
                if (!intent) {
                    var frame = new JSONObject();
                    frame.put("headDigest", head.recordDigest);
                    frame.put("payloadId", head.payloadId);
                    byte[] binding = buildAuthenticatedEnvelope(keys, FaultInjector.NONE, alias, install,
                            receiptKind, frame);
                    writeAtomicDurableVerified(receipt, binding, receiptKind + "-intent", FaultInjector.NONE);
                }
                StructStat after = Os.lstat(file.getPath());
                if (!OsConstants.S_ISREG(after.st_mode) || after.st_nlink != 1
                        || before.st_dev != after.st_dev || before.st_ino != after.st_ino
                        || !KanataP7PreviousReplayDatabaseVerifier.writersFenced()) return false;
                if (!file.delete()) {
                    throw new IOException("Could not remove the verified P7 prepared payload");
                }
                fi.beforeParentDirFsync(receiptKind);
                fsyncDirectoryStrict(dir);
                return !fileExists(file) && KanataP7PreviousReplayDatabaseVerifier.writersFenced();
            }
        } catch (TxControlException e) {
            throw e;
        } catch (Exception e) {
            throw new TxControlException("P7_PREPARED_PAYLOAD_RETIRE_FAILED",
                    "Unable to retire the exact terminal P7 payload", e);
        }
    }

    static final String P7_JS_ROTATION_SUMMARY_ROLE = "p7-js-rotation-summary-v1";

    /**
     * Freeze the exact two digests in the durable PREPARED record. Internal callers must
     * obtain them from independently verified Auth/Vault staging receipts on the transaction
     * lease; this method is not a bridge or permission to trust client-supplied digests.
     */
    static ControlRecord prepareP7RotationWithJsDigests(Context context, File controlRoot,
            RecoveryCapability capability, long expectedSequence, String expectedRecordDigest,
            GenerationRegistration target, String authTargetDigest, String vaultTargetDigest,
            KeyBackend keyBackend) throws TxControlException {
        if (context == null || !KanataP7NativeChatPlugin.nativeRotationIdentity(context)) {
            throw new TxControlException("P7_ROTATION_SUMMARY_IDENTITY_REFUSED", "Not an isolated P7 package");
        }
        if (authTargetDigest == null || !authTargetDigest.matches("[a-f0-9]{64}")
                || vaultTargetDigest == null || !vaultTargetDigest.matches("[a-f0-9]{64}")) {
            throw new TxControlException("P7_ROTATION_SUMMARY_INVALID", "Expected Auth and Vault staging digests");
        }
        KeyBackend kb = keyBackend != null ? keyBackend : AndroidKeyStoreBackend.INSTANCE;
        byte[] plaintext = null;
        try (StableControlLock ignored = acquireControlLock(controlRoot)) {
            ControlRecord head = verifyRecoveryCapabilityLocked(context, controlRoot, capability,
                    "kanata-sqlite", OP_EXCLUSIVE_TX_WRITE, kb);
            AuthoritativeState state = probeLocked(context, controlRoot, kb, FaultInjector.NONE);
            GenerationRegistration previous = head.previousGeneration;
            if (!state.blocked || !"BLOCKED_ABORT_GATE".equals(state.recoveryAction)
                    || state.headRecord == null || !head.recordDigest.equals(state.headRecord.recordDigest)
                    || !STATE_GATE.equals(head.state) || !DIR_NONE.equals(head.decisionDirection) || head.abortOnly
                    || !ROTATION_TX_KIND.equals(head.kind) || !ROTATION_TX_SCOPE.equals(head.scope)
                    || !head.participants.equals(Arrays.asList("auth", "passwords", "kanata-sqlite"))
                    || head.sequence != expectedSequence || !head.recordDigest.equals(expectedRecordDigest)
                    || !head.activeGenerationId.equals(capability.generationId)
                    || !head.payloadId.isEmpty() || previous == null || previous.absent
                    || !previous.generationId.equals(head.activeGenerationId)
                    || target == null || target.absent || target.generationId.equals(previous.generationId)
                    || !target.relativeDir.equals("generations/" + target.generationId)
                    || !previous.dbSha256Hex.matches("[a-f0-9]{64}") || !target.dbSha256Hex.equals(previous.dbSha256Hex)
                    || !previous.envelopeSha256Hex.matches("[a-f0-9]{64}") || !target.envelopeSha256Hex.matches("[a-f0-9]{64}")
                    || target.envelopeSha256Hex.equals(previous.envelopeSha256Hex)
                    || !target.datasetIdentity.equals(previous.datasetIdentity)
                    || !target.schemaFingerprint.equals(previous.schemaFingerprint)
                    || !target.cipherProfile.equals(previous.cipherProfile)
                    || !target.kekBindingDomain.equals(previous.kekBindingDomain)
                    || target.totalBusinessRows != previous.totalBusinessRows || target.tableCount != previous.tableCount) {
                throw new TxControlException("P7_ROTATION_PREPARE_HEAD_REFUSED", "Not the pinned sealed rotation gate");
            }
            verifyGenerationMaterialsOnDisk(controlRoot, target);
            plaintext = new JSONObject().put("authTargetDigest", authTargetDigest)
                    .put("vaultTargetDigest", vaultTargetDigest).toString().getBytes(StandardCharsets.UTF_8);
            String inputDigest = sha256Hex(plaintext);
            // These helpers re-enter the same stable lock on this thread. A failed CAS can leave
            // unpublished ciphertext, never an independently selectable prepared transaction.
            String payloadId = writeEncryptedPayload(context, controlRoot, head.txnId, P7_JS_ROTATION_SUMMARY_ROLE,
                    target.generationId, plaintext, kb, FaultInjector.NONE);
            return compareAndSetTransition(context, controlRoot, head.txnId, head.ownerId, head.epoch,
                    head.sequence, head.recordDigest, STATE_PREPARED, DIR_NONE, false, "", previous, target,
                    previous.generationId, inputDigest, payloadId, "", null, null, null, false, 0L, kb, FaultInjector.NONE);
        } catch (TxControlException e) {
            throw e;
        } catch (Exception e) {
            throw new TxControlException("P7_ROTATION_SUMMARY_PREPARE_FAILED", "Unable to freeze recovery digests", e);
        } finally {
            if (plaintext != null) Arrays.fill(plaintext, (byte) 0);
        }
    }

    /**
     * Recover only the two prepared digests for target replay, under the same lock as the
     * capability and HEAD check. This does not issue capabilities, admit writes, or expose raw payloads.
     */
    static JSONObject readP7DecidedJsRotationDigests(Context context, File controlRoot,
            RecoveryCapability capability, long expectedSequence, String expectedRecordDigest,
            KeyBackend keyBackend) throws TxControlException {
        if (context == null || !KanataP7NativeChatPlugin.nativeRotationIdentity(context)) {
            throw new TxControlException("P7_ROTATION_SUMMARY_IDENTITY_REFUSED", "Not an isolated P7 package");
        }
        KeyBackend kb = keyBackend != null ? keyBackend : AndroidKeyStoreBackend.INSTANCE;
        byte[] plaintext = null;
        try (StableControlLock ignored = acquireControlLock(controlRoot)) {
            ControlRecord head = verifyRecoveryCapabilityLocked(context, controlRoot, capability,
                    "kanata-sqlite", OP_EXCLUSIVE_TX_WRITE, kb);
            AuthoritativeState state = probeLocked(context, controlRoot, kb, FaultInjector.NONE);
            if (!state.blocked || !"BLOCKED_REPLAY_TARGET".equals(state.recoveryAction)
                    || state.installation == null || state.headRecord == null
                    || !head.recordDigest.equals(state.headRecord.recordDigest)
                    || !STATE_DECISION.equals(head.state) || !DIR_TARGET.equals(head.decisionDirection)
                    || !ROTATION_TX_KIND.equals(head.kind) || !ROTATION_TX_SCOPE.equals(head.scope)
                    || head.abortOnly || head.sequence != expectedSequence || !head.recordDigest.equals(expectedRecordDigest)
                    || !head.participants.equals(Arrays.asList("auth", "passwords", "kanata-sqlite"))
                    || head.targetGeneration == null || head.targetGeneration.absent
                    || !head.targetGeneration.generationId.equals(head.activeGenerationId)
                    || !head.activeGenerationId.equals(capability.generationId)
                    || head.activeGenerationId.isEmpty() || head.payloadId.isEmpty()
                    || head.epoch != head.payloadEpoch || !head.ownerId.equals(head.payloadOwnerId)) {
                throw new TxControlException("P7_ROTATION_SUMMARY_HEAD_REFUSED", "Not the pinned target decision");
            }
            plaintext = readEncryptedPayloadLocked(controlRoot, state.installation, head.payloadId, head.txnId,
                    P7_JS_ROTATION_SUMMARY_ROLE, head.activeGenerationId, kb, FaultInjector.NONE);
            if (plaintext.length > 512 || !sha256Hex(plaintext).equals(head.inputDigest)) {
                throw new TxControlException("P7_ROTATION_SUMMARY_DIGEST_REFUSED", "Payload does not match prepared input");
            }
            JSONObject summary = new JSONObject(new String(plaintext, StandardCharsets.UTF_8));
            Object auth = summary.opt("authTargetDigest");
            Object vault = summary.opt("vaultTargetDigest");
            if (summary.length() != 2 || !(auth instanceof String) || !(vault instanceof String)
                    || !((String) auth).matches("[a-f0-9]{64}") || !((String) vault).matches("[a-f0-9]{64}")) {
                throw new TxControlException("P7_ROTATION_SUMMARY_INVALID", "Expected only Auth and Vault digests");
            }
            return new JSONObject().put("txnId", head.txnId).put("ownerId", head.ownerId)
                    .put("epoch", head.epoch).put("installationId", head.installationId)
                    .put("sequence", head.sequence).put("recordDigest", head.recordDigest)
                    .put("preparedDigest", head.preparedDigest).put("activeGenerationId", head.activeGenerationId)
                    .put("authTargetDigest", auth).put("vaultTargetDigest", vault);
        } catch (TxControlException e) {
            throw e;
        } catch (Exception e) {
            throw new TxControlException("P7_ROTATION_SUMMARY_READ_FAILED", "Unable to verify recovery digests", e);
        } finally {
            if (plaintext != null) Arrays.fill(plaintext, (byte) 0);
        }
    }

    /**
     * Issue a short-lived unforgeable Native recovery capability token bound to
     * (txnId, participantId, operation, generationId, ownerId, epoch).
     * Plain JS callers passing recovering=true can NEVER mint this token.
     */
    public static RecoveryCapability issueRecoveryCapability(
            Context context,
            File controlRoot,
            String txnId,
            String participantId,
            String operation,
            String generationId,
            String ownerId,
            long epoch,
            long ttlMs,
            KeyBackend keyBackend) throws TxControlException {
        KeyBackend kb = keyBackend != null ? keyBackend : AndroidKeyStoreBackend.INSTANCE;
        try (StableControlLock ignored = acquireControlLock(controlRoot)) {
            AuthoritativeState st = probeLocked(context, controlRoot, kb, FaultInjector.NONE);
            if (!st.initialized || st.installation == null || st.headRecord == null) {
                throw new TxControlException("TX_CONTROL_CORRUPT", "Cannot issue capability on corrupt control root");
            }
            ControlRecord cur = st.headRecord;
            if (!cur.txnId.equals(txnId) || !cur.ownerId.equals(ownerId) || cur.epoch != epoch) {
                throw new TxControlException("RECOVERY_CAPABILITY_BINDING_FAILED",
                        "Requested capability does not match current authoritative txn/owner/epoch");
            }
            boolean cleanupExclusiveWrite = STATE_FINALIZED.equals(cur.state)
                    && CLEANUP_PENDING.equals(cur.cleanupStatus)
                    && OP_EXCLUSIVE_TX_WRITE.equals(operation);
            if (STATE_FINALIZED.equals(cur.state) && !cleanupExclusiveWrite) {
                throw new TxControlException("RECOVERY_CAPABILITY_NO_ACTIVE_TX",
                        "Cannot issue recovery capability when transaction is already FINALIZED");
            }
            validateCapabilityStateForOperation(cur.state, operation);
            String tokenId = "cap-" + randomHex16();
            long nowElapsed = SystemClock.elapsedRealtime();
            long boundedTtl = Math.max(1000L, Math.min(ttlMs > 0 ? ttlMs : DEFAULT_CAPABILITY_TTL_MS, 300_000L));
            long expElapsed = nowElapsed + boundedTtl;
            String safeGen = generationId == null ? "" : generationId;
            String macHex = computeCapabilityMac(
                    kb, st.installation.hmacKeyAlias, st.installation.installationId,
                    tokenId, txnId, participantId, operation, safeGen, ownerId, epoch, nowElapsed, expElapsed);
            return new RecoveryCapability(
                    tokenId, txnId, participantId, operation, safeGen, ownerId, epoch, nowElapsed, expElapsed, macHex);
        }
    }

    /**
     * Verify a Native recovery capability token under control.lock against the authoritative head.
     */
    public static ControlRecord verifyRecoveryCapabilityLocked(
            Context context,
            File controlRoot,
            RecoveryCapability cap,
            String requiredParticipant,
            String requiredOperation,
            KeyBackend keyBackend) throws TxControlException {
        if (cap == null) {
            throw new TxControlException("RECOVERY_CAPABILITY_REQUIRED", "Missing recovery capability token");
        }
        KeyBackend kb = keyBackend != null ? keyBackend : AndroidKeyStoreBackend.INSTANCE;
        AuthoritativeState st = probeLocked(context, controlRoot, kb, FaultInjector.NONE);
        if (!st.initialized || st.installation == null || st.headRecord == null) {
            throw new TxControlException("TX_CONTROL_CORRUPT", "Control root unreadable during capability check");
        }
        ControlRecord cur = st.headRecord;
        long nowElapsed = SystemClock.elapsedRealtime();
        if (nowElapsed > cap.expiresAtElapsedMs || cap.expiresAtElapsedMs < cap.issuedAtElapsedMs) {
            throw new TxControlException("RECOVERY_CAPABILITY_EXPIRED", "Recovery capability expired");
        }
        if (!requiredParticipant.equals(cap.participantId) || !requiredOperation.equals(cap.operation)) {
            throw new TxControlException("RECOVERY_CAPABILITY_SCOPE_MISMATCH",
                    "Capability scope mismatch: expected " + requiredParticipant + "/" + requiredOperation);
        }
        if (!cur.txnId.equals(cap.txnId) || !cur.ownerId.equals(cap.ownerId) || cur.epoch != cap.epoch) {
            throw new TxControlException("RECOVERY_CAPABILITY_TXN_MISMATCH",
                    "Capability does not match current authoritative txn/owner/epoch");
        }
        boolean cleanupExclusiveWrite = STATE_FINALIZED.equals(cur.state)
                && CLEANUP_PENDING.equals(cur.cleanupStatus)
                && OP_EXCLUSIVE_TX_WRITE.equals(requiredOperation);
        if (STATE_FINALIZED.equals(cur.state) && !cleanupExclusiveWrite) {
            throw new TxControlException("RECOVERY_CAPABILITY_TX_FINALIZED",
                    "Transaction already finalized");
        }
        validateCapabilityStateForOperation(cur.state, requiredOperation);
        if (STATE_DECISION.equals(cur.state) && !cap.generationId.isEmpty()) {
            GenerationRegistration expected = DIR_TARGET.equals(cur.decisionDirection)
                    ? cur.targetGeneration : cur.previousGeneration;
            if (expected != null && !expected.absent && !expected.generationId.equals(cap.generationId)) {
                throw new TxControlException("RECOVERY_CAPABILITY_GENERATION_MISMATCH",
                        "Capability generation does not match decided direction");
            }
        }
        String expectedMac = computeCapabilityMac(
                kb, st.installation.hmacKeyAlias, st.installation.installationId,
                cap.tokenId, cap.txnId, cap.participantId, cap.operation,
                cap.generationId, cap.ownerId, cap.epoch, cap.issuedAtElapsedMs, cap.expiresAtElapsedMs);
        if (!MessageDigest.isEqual(
                expectedMac.getBytes(StandardCharsets.UTF_8),
                cap.macHex.getBytes(StandardCharsets.UTF_8))) {
            throw new TxControlException("RECOVERY_CAPABILITY_FORGED", "Capability MAC verification failed");
        }
        return cur;
    }

    /**
     * Register a verified staging generation in controlRoot/staging-reg/ with Keystore HMAC authentication,
     * binding it to (ownerId, sessionRevision, epoch, generationId, dbSha256Hex, envelopeSha256Hex).
     * Rejects external forged descriptors that were never registered by Native staging.
     */
    public static String registerVerifiedStaging(
            Context context,
            File controlRoot,
            GenerationRegistration gen,
            String ownerId,
            long sessionRevision,
            long epoch,
            String inputDigest,
            KeyBackend keyBackend) throws TxControlException {
        KeyBackend kb = keyBackend != null ? keyBackend : AndroidKeyStoreBackend.INSTANCE;
        try (StableControlLock ignored = acquireControlLock(controlRoot)) {
            AuthoritativeState st = probeLocked(context, controlRoot, kb, FaultInjector.NONE);
            if (!st.initialized || st.installation == null) {
                throw new TxControlException("TX_CONTROL_CORRUPT", "Control root not initialized");
            }
            verifyGenerationMaterialsOnDisk(controlRoot, gen);
            String handle = "stg-" + randomHex16();
            JSONObject canonical = new JSONObject();
            canonical.put("createdAtMs", System.currentTimeMillis());
            canonical.put("epoch", epoch);
            canonical.put("generation", gen.toJson());
            canonical.put("handle", handle);
            canonical.put("inputDigest", inputDigest == null ? "" : inputDigest);
            canonical.put("installationId", st.installation.installationId);
            canonical.put("ownerId", ownerId);
            canonical.put("sessionRevision", sessionRevision);
            byte[] env = buildAuthenticatedEnvelope(
                    kb, FaultInjector.NONE, st.installation.hmacKeyAlias, st.installation.installationId,
                    "staging-reg", canonical);
            File dir = new File(controlRoot, STAGING_REG_DIR_NAME);
            ensureDirectoryWithParentSync(dir, FaultInjector.NONE);
            writeAtomicDurableVerified(new File(dir, handle + ".json"), env, "staging-reg", FaultInjector.NONE);
            return handle;
        } catch (TxControlException e) {
            throw e;
        } catch (Exception e) {
            throw new TxControlException("STAGING_REGISTER_FAILED", "Failed to register verified staging", e);
        }
    }

    /** Verify and load an authenticated staging registration handle. */
    public static JSONObject verifyStagingRegistration(
            Context context,
            File controlRoot,
            String handle,
            String expectedOwnerId,
            long expectedSessionRevision,
            long expectedEpoch,
            KeyBackend keyBackend) throws TxControlException {
        validateSafeId(handle, "INVALID_STAGING_HANDLE");
        KeyBackend kb = keyBackend != null ? keyBackend : AndroidKeyStoreBackend.INSTANCE;
        try (StableControlLock ignored = acquireControlLock(controlRoot)) {
            AuthoritativeState st = probeLocked(context, controlRoot, kb, FaultInjector.NONE);
            if (!st.initialized || st.installation == null) {
                throw new TxControlException("TX_CONTROL_CORRUPT", "Control root not initialized");
            }
            File regFile = new File(new File(controlRoot, STAGING_REG_DIR_NAME), handle + ".json");
            if (!fileExists(regFile)) {
                throw new TxControlException("STAGING_REGISTRATION_MISSING", "Unregistered staging handle: " + handle);
            }
            JSONObject canonical = readAndVerifyAuthenticatedEnvelope(
                    regFile, kb, FaultInjector.NONE, st.installation.hmacKeyAlias,
                    st.installation.installationId, "staging-reg");
            if (!handle.equals(canonical.optString("handle", ""))
                    || !expectedOwnerId.equals(canonical.optString("ownerId", ""))
                    || canonical.optLong("sessionRevision", -1L) != expectedSessionRevision
                    || canonical.optLong("epoch", -1L) != expectedEpoch) {
                throw new TxControlException("STAGING_BINDING_MISMATCH",
                        "Staging handle owner/session/epoch mismatch");
            }
            GenerationRegistration gen = GenerationRegistration.fromJson(canonical.getJSONObject("generation"));
            verifyGenerationMaterialsOnDisk(controlRoot, gen);
            return canonical;
        } catch (TxControlException e) {
            throw e;
        } catch (Exception e) {
            throw new TxControlException("STAGING_REGISTRATION_INVALID", "Staging registration check failed", e);
        }
    }

    private static void validateCapabilityStateForOperation(String state, String operation) throws TxControlException {
        if (OP_COMMIT_DECISION.equals(operation)) {
            if (!STATE_PREPARED.equals(state)) {
                throw new TxControlException("RECOVERY_CAPABILITY_STATE_INVALID",
                        "COMMIT_DECISION is only permitted in PREPARED state, current=" + state);
            }
            return;
        }
        if (OP_APPLY_GENERATION.equals(operation) || OP_FINALIZE.equals(operation)) {
            if (!STATE_DECISION.equals(state)) {
                throw new TxControlException("RECOVERY_CAPABILITY_STATE_INVALID",
                        operation + " is only permitted in DECISION state, current=" + state);
            }
        }
    }

    private static String computePreparedDigest(
            String installationId,
            String txnId,
            boolean abortOnly,
            String inputDigest,
            String scope,
            List<String> participants,
            GenerationRegistration prev,
            GenerationRegistration target) throws Exception {
        JSONObject binding = new JSONObject();
        binding.put("abortOnly", abortOnly);
        binding.put("inputDigest", inputDigest == null ? "" : inputDigest);
        binding.put("installationId", installationId == null ? "" : installationId);
        JSONArray pArr = new JSONArray();
        if (participants != null) {
            for (String p : participants) pArr.put(p);
        }
        binding.put("participants", pArr);
        binding.put("previousGeneration", prev != null ? prev.toJson() : JSONObject.NULL);
        binding.put("scope", scope == null ? "" : scope);
        binding.put("targetGeneration", target != null ? target.toJson() : JSONObject.NULL);
        binding.put("txnId", txnId == null ? "" : txnId);
        return sha256Hex(binding.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static boolean sameGenerationRegistration(GenerationRegistration a, GenerationRegistration b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        try {
            return a.toJson().toString().equals(b.toJson().toString());
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean isGenerationReferencedByHeadLocked(ControlRecord cur, String generationId) {
        if (cur == null || generationId == null || generationId.isEmpty()) return false;
        if (generationId.equals(cur.activeGenerationId)) return true;
        boolean inFlight = !STATE_FINALIZED.equals(cur.state);
        if (inFlight) {
            if (cur.previousGeneration != null && generationId.equals(cur.previousGeneration.generationId)) return true;
            if (cur.targetGeneration != null && generationId.equals(cur.targetGeneration.generationId)) return true;
        }
        return false;
    }

    /**
     * R01.4 & R01.5: Persist an HMAC-authenticated verification receipt proving the decided generation
     * passed SQLCipher open/unwrap/integrity checks in DECISION state before FINALIZED is permitted.
     */
    public static void recordDecisionGenerationVerified(
            Context context,
            File controlRoot,
            ControlRecord decisionRecord,
            GenerationRegistration verifiedGen,
            KeyBackend keyBackend) throws TxControlException {
        if (decisionRecord == null || !STATE_DECISION.equals(decisionRecord.state)) {
            throw new TxControlException("RECOVERY_CAPABILITY_STATE_INVALID",
                    "Decision verification receipt requires STATE_DECISION");
        }
        KeyBackend kb = keyBackend != null ? keyBackend : AndroidKeyStoreBackend.INSTANCE;
        try (StableControlLock ignored = acquireControlLock(controlRoot)) {
            AuthoritativeState st = probeLocked(context, controlRoot, kb, FaultInjector.NONE);
            if (!st.initialized || st.installation == null || st.headRecord == null) {
                throw new TxControlException("TX_CONTROL_CORRUPT", "Control root unreadable during verification receipt");
            }
            ControlRecord cur = st.headRecord;
            if (!STATE_DECISION.equals(cur.state)
                    || !cur.txnId.equals(decisionRecord.txnId)
                    || !cur.preparedDigest.equals(decisionRecord.preparedDigest)
                    || !cur.decisionDirection.equals(decisionRecord.decisionDirection)) {
                throw new TxControlException("CAS_STATE_DRIFT",
                        "Head changed before verification receipt could be persisted");
            }
            GenerationRegistration chosen = DIR_TARGET.equals(cur.decisionDirection)
                    ? cur.targetGeneration : cur.previousGeneration;
            if (chosen != null && !chosen.absent) {
                if (verifiedGen == null || !chosen.generationId.equals(verifiedGen.generationId)) {
                    throw new TxControlException("GENERATION_VERIFY_MISMATCH",
                            "Verified generation does not match authoritative decided generation");
                }
                verifyGenerationMaterialsOnDisk(controlRoot, chosen);
            }
            JSONObject canonical = new JSONObject();
            canonical.put("decisionDirection", cur.decisionDirection);
            canonical.put("dbSha256Hex", chosen != null ? chosen.dbSha256Hex : "");
            canonical.put("envelopeSha256Hex", chosen != null ? chosen.envelopeSha256Hex : "");
            canonical.put("generationId", chosen != null ? chosen.generationId : "");
            canonical.put("installationId", st.installation.installationId);
            canonical.put("preparedDigest", cur.preparedDigest);
            canonical.put("txnId", cur.txnId);
            canonical.put("verifiedAtMs", System.currentTimeMillis());
            byte[] env = buildAuthenticatedEnvelope(
                    kb, FaultInjector.NONE, st.installation.hmacKeyAlias, st.installation.installationId,
                    "verified-decision", canonical);
            File dir = new File(controlRoot, VERIFIED_DECISIONS_DIR_NAME);
            ensureDirectoryWithParentSync(dir, FaultInjector.NONE);
            writeAtomicDurableVerified(
                    new File(dir, cur.preparedDigest + ".json"),
                    env, "verified-decision", FaultInjector.NONE);
        } catch (TxControlException e) {
            throw e;
        } catch (Exception e) {
            throw new TxControlException("DECISION_VERIFY_RECEIPT_FAILED", "Failed to persist verification receipt", e);
        }
    }

    /**
     * R01.5: Assert an HMAC-authenticated verification receipt exists for the current DECISION record
     * matching (installationId, txnId, preparedDigest, decisionDirection, generationId, dbSha256, envelopeSha256)
     * BEFORE allowing transition to FINALIZED.
     */
    public static void assertDecisionGenerationVerified(
            Context context,
            File controlRoot,
            ControlRecord decisionRecord,
            KeyBackend keyBackend) throws TxControlException {
        if (decisionRecord == null || !STATE_DECISION.equals(decisionRecord.state)) {
            throw new TxControlException("RECOVERY_CAPABILITY_STATE_INVALID",
                    "FINALIZED requires STATE_DECISION");
        }
        assertSelectedGenerationReceipt(context, controlRoot, decisionRecord, keyBackend);
    }

    /** Re-use the persisted DECISION receipt only for the current, finalized previous rotation. */
    static void assertP7FinalizedPreviousGenerationVerified(Context context, File controlRoot,
            RotationHeadBinding expected, KeyBackend keyBackend) throws TxControlException {
        try (StableControlLock ignored = acquireControlLock(controlRoot)) {
            var state = probeLocked(context, controlRoot, keyBackend, FaultInjector.NONE);
            var head = requireRotationCleanupHead(state, expected);
            if (!DIR_PREVIOUS.equals(head.decisionDirection) || !head.abortOnly || head.targetGeneration != null
                    || head.previousGeneration == null || head.previousGeneration.absent) {
                throw new TxControlException("P7_PREVIOUS_RECEIPT_HEAD_INVALID", "Not a finalized previous abort");
            }
            assertSelectedGenerationReceipt(context, controlRoot, head, keyBackend);
        }
    }

    /** Same authenticated receipt, but deliberately not the abort-only protocol. */
    static void assertP7FinalizedPreparedPreviousGenerationVerified(Context context, File controlRoot,
            RotationHeadBinding expected, KeyBackend keys) throws TxControlException {
        try (StableControlLock ignored = acquireControlLock(controlRoot)) {
            var state = probeLocked(context, controlRoot, keys, FaultInjector.NONE);
            var head = requireRotationCleanupHead(state, expected);
            if (!DIR_PREVIOUS.equals(head.decisionDirection) || head.abortOnly || head.targetGeneration == null
                    || head.targetGeneration.absent || head.previousGeneration == null || head.previousGeneration.absent
                    || !head.previousGeneration.generationId.equals(head.activeGenerationId)) {
                throw new TxControlException("P7_PREPARED_PREVIOUS_RECEIPT_HEAD_INVALID", "Not a finalized prepared rollback");
            }
            assertSelectedGenerationReceipt(context, controlRoot, head, keys);
        }
    }

    /** Bind retirement to the verified new generation of the exact finalized target head. */
    static void assertP7FinalizedPreparedTargetGenerationVerified(Context context, File controlRoot,
            RotationHeadBinding expected, KeyBackend keys) throws TxControlException {
        try (StableControlLock ignored = acquireControlLock(controlRoot)) {
            var state = probeLocked(context, controlRoot, keys, FaultInjector.NONE);
            var head = requireRotationCleanupHead(state, expected);
            if (!DIR_TARGET.equals(head.decisionDirection) || head.abortOnly || head.targetGeneration == null
                    || head.targetGeneration.absent || head.previousGeneration == null || head.previousGeneration.absent
                    || !head.targetGeneration.generationId.equals(head.activeGenerationId)
                    || head.previousGeneration.generationId.equals(head.activeGenerationId)) {
                throw new TxControlException("P7_PREPARED_TARGET_RECEIPT_HEAD_INVALID", "Not a finalized prepared target");
            }
            assertSelectedGenerationReceipt(context, controlRoot, head, keys);
        }
    }

    private static void assertSelectedGenerationReceipt(Context context, File controlRoot,
            ControlRecord decisionRecord, KeyBackend keyBackend) throws TxControlException {
        GenerationRegistration chosen = DIR_TARGET.equals(decisionRecord.decisionDirection)
                ? decisionRecord.targetGeneration : decisionRecord.previousGeneration;
        if (chosen == null || chosen.absent) {
            return; // Absent previous generation has no DB/envelope to verify.
        }
        KeyBackend kb = keyBackend != null ? keyBackend : AndroidKeyStoreBackend.INSTANCE;
        try (StableControlLock ignored = acquireControlLock(controlRoot)) {
            AuthoritativeState st = probeLocked(context, controlRoot, kb, FaultInjector.NONE);
            if (!st.initialized || st.installation == null || st.headRecord == null) {
                throw new TxControlException("TX_CONTROL_CORRUPT", "Control root unreadable during finalize check");
            }
            File receiptFile = new File(new File(controlRoot, VERIFIED_DECISIONS_DIR_NAME),
                    decisionRecord.preparedDigest + ".json");
            if (!fileExists(receiptFile)) {
                throw new TxControlException("FINALIZE_UNVERIFIED_GENERATION",
                        "Selected generation " + chosen.generationId + " has not been verified under DECISION");
            }
            JSONObject canonical = readAndVerifyAuthenticatedEnvelope(
                    receiptFile, kb, FaultInjector.NONE,
                    st.installation.hmacKeyAlias, st.installation.installationId, "verified-decision");
            if (!st.installation.installationId.equals(canonical.optString("installationId", ""))
                    || !decisionRecord.txnId.equals(canonical.optString("txnId", ""))
                    || !decisionRecord.preparedDigest.equals(canonical.optString("preparedDigest", ""))
                    || !decisionRecord.decisionDirection.equals(canonical.optString("decisionDirection", ""))
                    || !chosen.generationId.equals(canonical.optString("generationId", ""))
                    || !chosen.dbSha256Hex.equals(canonical.optString("dbSha256Hex", ""))
                    || !chosen.envelopeSha256Hex.equals(canonical.optString("envelopeSha256Hex", ""))) {
                throw new TxControlException("FINALIZE_UNVERIFIED_GENERATION",
                        "Verification receipt binding mismatch for generation " + chosen.generationId);
            }
        } catch (TxControlException e) {
            throw e;
        } catch (Exception e) {
            throw new TxControlException("FINALIZE_UNVERIFIED_GENERATION",
                    "Unable to authenticate decision verification receipt", e);
        }
    }

    /**
     * R02.1 & R02.2: Atomically reserve a unique generationId BEFORE creating envelope.json,
     * kanata.db, or staging work directories.
     * Rejects active/referenced IDs, existing directories, and IDs currently held by another task.
     */
    public static GenerationReservation reserveGenerationExclusive(
            Context context,
            File controlRoot,
            String generationId,
            String ownerTaskId,
            String ownerId,
            KeyBackend keyBackend) throws TxControlException {
        validateSafeId(generationId, "INVALID_GENERATION_ID");
        validateSafeId(ownerTaskId, "INVALID_TASK_ID");
        KeyBackend kb = keyBackend != null ? keyBackend : AndroidKeyStoreBackend.INSTANCE;
        try (StableControlLock ignored = acquireControlLock(controlRoot)) {
            AuthoritativeState st = probeLocked(context, controlRoot, kb, FaultInjector.NONE);
            if (st.initialized && st.headRecord != null) {
                ControlRecord cur = st.headRecord;
                if (generationId.equals(cur.activeGenerationId)
                        || (cur.previousGeneration != null && generationId.equals(cur.previousGeneration.generationId))
                        || (cur.targetGeneration != null && generationId.equals(cur.targetGeneration.generationId))) {
                    throw new TxControlException("GENERATION_ID_CONFLICT",
                            "Generation ID already referenced by authoritative head: " + generationId);
                }
            }
            File gensRoot = new File(controlRoot, GENERATIONS_DIR_NAME);
            ensureDirectoryWithParentSync(gensRoot, FaultInjector.NONE);
            File resRoot = new File(controlRoot, RESERVATIONS_DIR_NAME);
            ensureDirectoryWithParentSync(resRoot, FaultInjector.NONE);

            File genDir = generationDir(controlRoot, generationId);
            if (lstatMode(genDir) != 0) {
                throw new TxControlException("GENERATION_ALREADY_EXISTS",
                        "Generation directory already exists: " + generationId);
            }
            File resFile = new File(resRoot, generationId + ".res.json");
            if (lstatMode(resFile) != 0) {
                throw new TxControlException("GENERATION_ID_IN_USE",
                        "Generation ID is already reserved by another task: " + generationId);
            }
            String token = "res-" + randomHex16();
            JSONObject meta = new JSONObject();
            meta.put("createdAtMs", System.currentTimeMillis());
            meta.put("generationId", generationId);
            meta.put("ownerId", ownerId == null ? "" : ownerId);
            meta.put("ownerTaskId", ownerTaskId);
            meta.put("reservationToken", token);
            byte[] metaBytes = meta.toString().getBytes(StandardCharsets.UTF_8);

            // Atomic exclusive file creation (O_CREAT | O_EXCL) + fsync + parent dir fsync
            FileDescriptor fd = null;
            try {
                fd = Os.open(resFile.getPath(),
                        OsConstants.O_CREAT | OsConstants.O_EXCL | OsConstants.O_WRONLY, 0600);
                try (FileOutputStream fos = new FileOutputStream(fd)) {
                    fos.write(metaBytes);
                    fos.flush();
                    fos.getFD().sync();
                }
                fd = null;
            } catch (ErrnoException e) {
                if (e.errno == OsConstants.EEXIST) {
                    throw new TxControlException("GENERATION_ID_IN_USE",
                            "Generation reservation race lost for " + generationId, e);
                }
                throw e;
            } finally {
                if (fd != null) {
                    try { Os.close(fd); } catch (Exception ignoredClose) {}
                }
            }
            fsyncDirectoryStrict(resRoot);

            try {
                Os.mkdir(genDir.getPath(), 0700);
                fsyncDirectoryStrict(gensRoot);
            } catch (ErrnoException e) {
                resFile.delete();
                fsyncDirectoryStrict(resRoot);
                if (e.errno == OsConstants.EEXIST) {
                    throw new TxControlException("GENERATION_ALREADY_EXISTS",
                            "Generation directory created concurrently: " + generationId, e);
                }
                throw e;
            }
            return new GenerationReservation(generationId, ownerTaskId, ownerId == null ? "" : ownerId,
                    token, genDir, true);
        } catch (TxControlException e) {
            throw e;
        } catch (Exception e) {
            throw new TxControlException("GENERATION_RESERVE_FAILED",
                    "Failed to reserve generation " + generationId, e);
        }
    }

    /**
     * R02.3 & R02.4: Release an owned generation reservation under control.lock.
     * When `cleanupOwnedDirectory == true`, deletes ONLY the directory created by THIS reservation
     * AFTER proving ownership token match AND proving the generation is NOT referenced by authoritative head.
     */
    public static boolean releaseGenerationReservation(
            Context context,
            File controlRoot,
            GenerationReservation reservation,
            boolean cleanupOwnedDirectory,
            String stagingHandleToRemove,
            KeyBackend keyBackend) throws TxControlException {
        if (reservation == null || !reservation.createdDirectory) return false;
        validateSafeId(reservation.generationId, "INVALID_GENERATION_ID");
        KeyBackend kb = keyBackend != null ? keyBackend : AndroidKeyStoreBackend.INSTANCE;
        try (StableControlLock ignored = acquireControlLock(controlRoot)) {
            File resRoot = new File(controlRoot, RESERVATIONS_DIR_NAME);
            File resFile = new File(resRoot, reservation.generationId + ".res.json");
            if (!fileExists(resFile)) {
                return false;
            }
            byte[] raw = readBoundedFile(resFile, MAX_CONTROL_FILE_BYTES);
            JSONObject meta = new JSONObject(new String(raw, StandardCharsets.UTF_8));
            if (!reservation.reservationToken.equals(meta.optString("reservationToken", ""))
                    || !reservation.ownerTaskId.equals(meta.optString("ownerTaskId", ""))) {
                throw new TxControlException("GENERATION_OWNERSHIP_MISMATCH",
                        "Reservation token mismatch for " + reservation.generationId);
            }

            boolean removed = false;
            if (cleanupOwnedDirectory) {
                AuthoritativeState st = probeLocked(context, controlRoot, kb, FaultInjector.NONE);
                if (st.initialized && st.headRecord != null
                        && isGenerationReferencedByHeadLocked(st.headRecord, reservation.generationId)) {
                    throw new TxControlException("MATERIAL_REFERENCED_BY_TX",
                            "Refusing to delete generation referenced by authoritative head: " + reservation.generationId);
                }
                File dir = generationDir(controlRoot, reservation.generationId);
                removed = deleteDirectoryContentsStrict(dir);
                if (stagingHandleToRemove != null && !stagingHandleToRemove.isEmpty()) {
                    validateSafeId(stagingHandleToRemove, "INVALID_STAGING_HANDLE");
                    File regFile = new File(new File(controlRoot, STAGING_REG_DIR_NAME), stagingHandleToRemove + ".json");
                    if (regFile.exists()) regFile.delete();
                }
                fsyncDirectoryStrict(new File(controlRoot, GENERATIONS_DIR_NAME));
            }
            resFile.delete();
            fsyncDirectoryStrict(resRoot);
            return removed;
        } catch (TxControlException e) {
            throw e;
        } catch (Exception e) {
            throw new TxControlException("GENERATION_RELEASE_FAILED",
                    "Failed to release reservation for " + reservation.generationId, e);
        }
    }

    /**
     * Garbage-collect an unregistered staging generation or unreferenced retired generation.
     * STRICT F04 / R02.4 RULE: Refuses to delete any generation referenced by the active headRecord
     * OR currently held by an active exclusive reservation.
     */
    public static boolean destroyUnreferencedGeneration(
            Context context,
            File controlRoot,
            String generationId,
            String stagingHandleToRemove,
            KeyBackend keyBackend) throws TxControlException {
        validateSafeId(generationId, "INVALID_GENERATION_ID");
        KeyBackend kb = keyBackend != null ? keyBackend : AndroidKeyStoreBackend.INSTANCE;
        try (StableControlLock ignored = acquireControlLock(controlRoot)) {
            AuthoritativeState st = probeLocked(context, controlRoot, kb, FaultInjector.NONE);
            if (!st.initialized || st.headRecord == null) {
                throw new TxControlException("TX_CONTROL_CORRUPT", "Cannot GC while control root is corrupt");
            }
            ControlRecord cur = st.headRecord;
            if (isGenerationReferencedByHeadLocked(cur, generationId)) {
                throw new TxControlException("MATERIAL_REFERENCED_BY_TX",
                        "Refusing to delete generation referenced by head: " + generationId);
            }
            File resFile = new File(new File(controlRoot, RESERVATIONS_DIR_NAME), generationId + ".res.json");
            if (lstatMode(resFile) != 0) {
                throw new TxControlException("GENERATION_ID_IN_USE",
                        "Refusing to delete generation currently reserved by an active staging task: " + generationId);
            }
            File dir = generationDir(controlRoot, generationId);
            boolean removed = deleteDirectoryContentsStrict(dir);
            if (stagingHandleToRemove != null && !stagingHandleToRemove.isEmpty()) {
                validateSafeId(stagingHandleToRemove, "INVALID_STAGING_HANDLE");
                File regFile = new File(new File(controlRoot, STAGING_REG_DIR_NAME), stagingHandleToRemove + ".json");
                if (regFile.exists()) {
                    regFile.delete();
                }
            }
            fsyncDirectoryStrict(new File(controlRoot, GENERATIONS_DIR_NAME));
            return removed;
        } catch (TxControlException e) {
            throw e;
        } catch (Exception e) {
            throw new TxControlException("TX_GC_FAILED", "Generation GC failed", e);
        }
    }

    /**
     * Persist generation-manifest.json and verify both kanata.db and envelope.json exist with exact SHA-256.
     */
    public static void sealGenerationDirectory(
            File controlRoot,
            GenerationRegistration gen,
            FaultInjector faults) throws TxControlException {
        FaultInjector fi = faults != null ? faults : FaultInjector.NONE;
        if (gen == null || gen.absent) return;
        File dir = generationDir(controlRoot, gen.generationId);
        File db = new File(dir, "kanata.db");
        File env = new File(dir, "envelope.json");
        try {
            if (!fileExists(db) || !fileExists(env)) {
                throw new TxControlException("GENERATION_MATERIAL_MISSING",
                        "Both kanata.db and envelope.json are required in generation " + gen.generationId);
            }
            String actualDbSha = sha256FileHex(db);
            String actualEnvSha = sha256FileHex(env);
            if (!actualDbSha.equals(gen.dbSha256Hex) || !actualEnvSha.equals(gen.envelopeSha256Hex)) {
                throw new TxControlException("GENERATION_DIGEST_MISMATCH",
                        "Generation file digests do not match registration");
            }
            // Fsync db and envelope files before sealing manifest.
            fsyncExistingFile(db, "generation-db", fi);
            fsyncExistingFile(env, "generation-envelope", fi);
            byte[] manifestBytes = gen.toJson().toString().getBytes(StandardCharsets.UTF_8);
            writeAtomicDurableVerified(new File(dir, "generation-manifest.json"), manifestBytes, "generation-manifest", fi);
            fi.beforeParentDirFsync("generations-root");
            fsyncDirectoryStrict(new File(controlRoot, GENERATIONS_DIR_NAME));
        } catch (TxControlException e) {
            throw e;
        } catch (Exception e) {
            throw new TxControlException("GENERATION_SEAL_FAILED", "Failed to seal generation directory", e);
        }
    }

    /** Verify a registered generation's kanata.db + envelope.json + manifest exist and match digests. */
    public static void verifyGenerationMaterialsOnDisk(File controlRoot, GenerationRegistration gen) throws TxControlException {
        if (gen == null || gen.absent) return;
        File dir = generationDir(controlRoot, gen.generationId);
        File db = new File(dir, "kanata.db");
        File env = new File(dir, "envelope.json");
        File manifest = new File(dir, "generation-manifest.json");
        try {
            if (!fileExists(db) || !fileExists(env) || !fileExists(manifest)) {
                throw new TxControlException("GENERATION_MATERIAL_MISSING",
                        "Missing db/envelope/manifest for generation " + gen.generationId);
            }
            // Note: For an already FINALIZED generation that may subsequently receive normal business writes,
            // only check immutable dbSha256Hex during an in-flight restore/decision, whereas envelope must always parse.
            String actualEnvSha = sha256FileHex(env);
            if (!gen.envelopeSha256Hex.isEmpty() && !actualEnvSha.equals(gen.envelopeSha256Hex)) {
                throw new TxControlException("GENERATION_ENVELOPE_MISMATCH",
                        "Envelope SHA-256 mismatch for generation " + gen.generationId);
            }
            if (!gen.dbSha256Hex.isEmpty()) {
                String actualDbSha = sha256FileHex(db);
                if (!actualDbSha.equals(gen.dbSha256Hex)) {
                    throw new TxControlException("GENERATION_DB_MISMATCH",
                            "Database SHA-256 mismatch for generation " + gen.generationId);
                }
            }
        } catch (TxControlException e) {
            throw e;
        } catch (Exception e) {
            throw new TxControlException("GENERATION_VERIFY_FAILED", "Generation verification failed", e);
        }
    }

    // ---- Internal locked implementation ----

    private static AuthoritativeState probeLocked(
            Context context,
            File controlRoot,
            KeyBackend kb,
            FaultInjector fi) {
        LegacyInventory legacy = inspectLegacyRestoreArtifacts(context);
        File installFile = new File(controlRoot, INSTALLATION_FILE_NAME);
        File headFile = new File(controlRoot, HEAD_FILE_NAME);
        File recordsDir = new File(controlRoot, RECORDS_DIR_NAME);

        if (!fileExistsQuiet(installFile)) {
            boolean hasAnyArtifacts = fileExistsQuiet(headFile) || dirHasEntriesQuiet(recordsDir);
            if (hasAnyArtifacts) {
                return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                        "TX_CONTROL_INSTALLATION_MISSING", null, null, legacy);
            }
            boolean blocked = !legacy.clean;
            return new AuthoritativeState(false, blocked,
                    blocked ? "BLOCKED_LEGACY_PENDING" : "UNINITIALIZED",
                    blocked ? legacy.status : "NOT_INITIALIZED",
                    null, null, legacy);
        }

        InstallationRegistry installation;
        try {
            // Read outer installation envelope to extract key aliases and installationId, then authenticate with HMAC!
            byte[] rawInstall = readBoundedFile(installFile, MAX_CONTROL_FILE_BYTES);
            JSONObject env = new JSONObject(new String(rawInstall, StandardCharsets.UTF_8));
            byte[] canonicalBytes = Base64.decode(env.getString("canonical"), Base64.NO_WRAP);
            String macHex = env.getString("macHex");
            JSONObject instJson = new JSONObject(new String(canonicalBytes, StandardCharsets.UTF_8));

            int ver = instJson.getInt("protocolVersion");
            int minV = instJson.getInt("minSupportedVersion");
            int maxV = instJson.getInt("maxSupportedVersion");
            if (ver < MIN_SUPPORTED_VERSION || ver > MAX_SUPPORTED_VERSION || minV > PROTOCOL_VERSION || maxV < PROTOCOL_VERSION) {
                return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                        "TX_CONTROL_UNSUPPORTED_VERSION", null, null, legacy);
            }
            String instId = instJson.getString("installationId");
            String pkg = instJson.getString("packageName");
            String hmacAlias = instJson.getString("hmacKeyAlias");
            String aeadAlias = instJson.getString("aeadKeyAlias");
            if (!context.getPackageName().equals(pkg)) {
                return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                        "TX_CONTROL_PACKAGE_MISMATCH", null, null, legacy);
            }
            fi.beforeKeystoreAccess("probeKeys");
            if (!kb.keysExist(hmacAlias, aeadAlias)) {
                return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                        "TX_CONTROL_KEY_UNAVAILABLE", null, null, legacy);
            }
            verifyMac(kb, hmacAlias, instId, "installation", canonicalBytes, macHex);
            installation = new InstallationRegistry(
                    ver, minV, maxV, instId, pkg, hmacAlias, aeadAlias, instJson.optLong("createdAtMs", 0L));
        } catch (TxControlException e) {
            return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN", e.code, null, null, legacy);
        } catch (Exception e) {
            return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                    "TX_CONTROL_INSTALLATION_CORRUPT", null, null, legacy);
        }

        // G-04: Never scan records/ when head.json is missing or corrupt!
        if (!fileExistsQuiet(headFile)) {
            return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                    "TX_CONTROL_HEAD_MISSING", installation, null, legacy);
        }

        ControlRecord headRecord;
        int headVersion;
        try {
            JSONObject headJson = readAndVerifyAuthenticatedEnvelope(
                    headFile, kb, fi, installation.hmacKeyAlias, installation.installationId, "head");
            int version = KanataDurableProtocolVersion.readExact(headJson.opt("protocolVersion"));
            if (version != PROTOCOL_VERSION && !(BuildConfig.KANATA_M2_SYNTHETIC
                    && version == UNFINISHED_SYNTHETIC_ROTATION_HEAD_VERSION)) {
                return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                        "TX_CONTROL_UNSUPPORTED_VERSION", installation, null, legacy);
            }
            headVersion = version;
            if (!installation.installationId.equals(headJson.getString("installationId"))) {
                return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                        "TX_CONTROL_INSTALLATION_MISMATCH", installation, null, legacy);
            }
            long headSeq = headJson.getLong("sequence");
            String recordDigest = headJson.getString("recordDigest");
            String headActiveGen = headJson.optString("activeGenerationId", "");
            if (!recordDigest.matches("[a-f0-9]{64}")) {
                return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                        "TX_CONTROL_HEAD_CORRUPT", installation, null, legacy);
            }

            File recordFile = new File(recordsDir, recordDigest + ".json");
            if (!fileExistsQuiet(recordFile)) {
                return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                        "TX_CONTROL_RECORD_MISSING", installation, null, legacy);
            }
            byte[] fullRecordBytes = readBoundedFile(recordFile, MAX_CONTROL_FILE_BYTES);
            String actualDigest = sha256Hex(fullRecordBytes);
            if (!MessageDigest.isEqual(
                    recordDigest.getBytes(StandardCharsets.UTF_8),
                    actualDigest.getBytes(StandardCharsets.UTF_8))) {
                return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                        "TX_CONTROL_RECORD_DIGEST_MISMATCH", installation, null, legacy);
            }
            JSONObject recJson = verifyAuthenticatedEnvelopeBytes(
                    fullRecordBytes, kb, fi, installation.hmacKeyAlias, installation.installationId, "record");
            int recVer = KanataDurableProtocolVersion.readExact(recJson.opt("protocolVersion"));
            if (recVer < MIN_SUPPORTED_VERSION || recVer > MAX_SUPPORTED_VERSION) {
                return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                        "TX_CONTROL_UNSUPPORTED_VERSION", installation, null, legacy);
            }
            headRecord = ControlRecord.fromCanonicalJson(recJson, actualDigest);
            if (!installation.installationId.equals(headRecord.installationId)
                    || headRecord.sequence != headSeq
                    || !headActiveGen.equals(headRecord.activeGenerationId)
                    || (headVersion == UNFINISHED_SYNTHETIC_ROTATION_HEAD_VERSION
                            && headVersion != authoritativeHeadVersion(headRecord))) {
                return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                        "TX_CONTROL_HEAD_RECORD_MISMATCH", installation, null, legacy);
            }
        } catch (TxControlException e) {
            return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN", e.code, installation, null, legacy);
        } catch (Exception e) {
            return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                    "TX_CONTROL_RECORD_CORRUPT", installation, null, legacy);
        }

        if (legacyMigrationAlias(context, installation)) {
            try {
                if (!legacy.clean) throw new IOException("P7_LEGACY_MIGRATION_INVENTORY");
                if (lstatMode(new File(controlRoot, MIGRATED_RESTORE_STAGE)) != 0
                        || MIGRATED_RESTORE_KIND.equals(headRecord.kind)) {
                    var stage = readMigratedRestoreStageLocked(context, controlRoot, installation, kb, headRecord);
                    String reason = migratedRestoreRecordReason(stage, headRecord, installation);
                    if (MIGRATED_RESTORE_FINALIZED.equals(reason))
                        verifyMigratedRestoreDecisionReceiptLocked(context, controlRoot, stage, installation, kb, headRecord);
                    return new AuthoritativeState(true, true, "BLOCKED_ORDINARY_MIGRATED_RESTORE",
                            reason, installation, headRecord, legacy);
                }
                if (MIGRATED_ROTATION_KIND.equals(headRecord.kind)) {
                    var stage = readMigratedRotationStageLocked(context, controlRoot, installation, kb, headRecord);
                    String reason = migratedRotationRecordReason(stage, headRecord, installation);
                    return new AuthoritativeState(true, true, "BLOCKED_ORDINARY_MIGRATED_ROTATION",
                            reason, installation, headRecord, legacy);
                }
                verifyLegacyMigrationProofLocked(context, controlRoot, installation, headRecord, kb);
                return new AuthoritativeState(true, true, "BLOCKED_ORDINARY_LEGACY_MIGRATION",
                        LEGACY_MIGRATION_REASON, installation, headRecord, legacy);
            } catch (Exception refused) {
                return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                        "P7_LEGACY_MIGRATION_BINDING_INVALID", installation, headRecord, legacy);
            }
        }

        // A disposable ordinary rehearsal can publish a real authenticated genesis,
        // but never returns READY or grants regular writes, even with valid material.
        if ((defaultHmacAlias(context) + ORDINARY_REHEARSAL_SUFFIX).equals(installation.hmacKeyAlias)
                || (defaultAeadAlias(context) + ORDINARY_REHEARSAL_SUFFIX).equals(installation.aeadKeyAlias)) {
            try {
                var reg = headRecord.previousGeneration;
                File sentinel = new File(context.getNoBackupFilesDir(), KanataP7SettingsStorageRoute.ORDINARY_ENROLLMENT_INTENT);
                if (!BuildConfig.DEBUG || BuildConfig.KANATA_P7_SYNTHETIC || BuildConfig.KANATA_M2_SYNTHETIC
                        || !"com.yubin.formyself".equals(context.getPackageName())
                        || !controlRoot.getCanonicalFile().equals(defaultControlRoot(context).getCanonicalFile())
                        || !(defaultHmacAlias(context) + ORDINARY_REHEARSAL_SUFFIX).equals(installation.hmacKeyAlias)
                        || !(defaultAeadAlias(context) + ORDINARY_REHEARSAL_SUFFIX).equals(installation.aeadKeyAlias)
                        || !OsConstants.S_ISREG(lstatMode(sentinel)) || !legacy.clean)
                    throw new IOException("P7_ORDINARY_REHEARSAL_BINDING_INVALID");
                if(lstatMode(new File(controlRoot,FRESH_REPEAT_RESTORE_STAGE))!=0||REPEAT_RESTORE_KIND.equals(headRecord.kind)){
                    var base=repeatRestoreBaseLocked(controlRoot,installation,kb);
                    var repeat=readRepeatRestoreStageLocked(context,controlRoot,installation,base,kb,headRecord);
                    String reason=repeatRestoreReason(repeat,base,headRecord,installation);
                    if(REPEAT_RESTORE_FINALIZED.equals(reason))
                        verifyRepeatRestoreReceiptLocked(controlRoot,repeat,base,headRecord,installation,kb);
                    requireRepeatVaultNamespace(controlRoot,headRecord,REPEAT_RESTORE_FINALIZED.equals(reason)
                            &&lstatMode(new File(controlRoot,REPEAT_RESTORE_RESUMED))!=0);
                    return new AuthoritativeState(true,true,"BLOCKED_ORDINARY_REPEAT_RESTORE",reason,
                            installation,headRecord,legacy);
                }
                requireRepeatVaultNamespace(controlRoot,headRecord,false);
                if(lstatMode(new File(controlRoot,FRESH_ROTATION_STAGE))!=0||FRESH_ROTATION_KIND.equals(headRecord.kind)){
                    var original=readOrdinaryResumeClaimLocked(context,controlRoot,installation,kb,false);
                    var base=freshRotationBaseLocked(controlRoot,installation,kb);
                    var origin=readFreshRotationSourceLocked(context,controlRoot,installation,base,original,kb);
                    var staged=readFreshRotationStageLocked(context,controlRoot,installation,base,origin,kb,headRecord);
                    String rotationReason=freshRotationReason(staged,base,headRecord,installation);
                    if(FRESH_ROTATION_FINALIZED.equals(rotationReason))
                        verifyFreshRotationReceiptLocked(controlRoot,staged,base,headRecord,installation,kb);
                    return new AuthoritativeState(true,true,"BLOCKED_ORDINARY_FIRSTGEN_ROTATION",rotationReason,
                            installation,headRecord,legacy);
                }
                if (lstatMode(new File(controlRoot, FRESH_RESTORE_STAGE)) != 0 || FRESH_RESTORE_KIND.equals(headRecord.kind)) {
                    var original = readOrdinaryResumeClaimLocked(context, controlRoot, installation, kb, false);
                    if (!ordinaryWriterPreparationMatches(context, controlRoot, installation, original.record, original, kb)
                            || !ordinaryActiveRehearsalMatches(context, controlRoot, installation, original.record, original, kb))
                        throw new IOException("P7_FRESH_RESTORE_ORIGINAL_BINDING");
                    var stage = readFreshRestoreStageLocked(context, controlRoot, installation, original.record, original, kb, headRecord);
                    String reason = freshRestoreReason(stage, original.record, headRecord, installation);
                    if (FRESH_RESTORE_FINALIZED.equals(reason))
                        verifyFreshRestoreReceiptLocked(controlRoot, stage, original.record, headRecord, installation, kb);
                    return new AuthoritativeState(true, true, "BLOCKED_ORDINARY_FIRSTGEN_RESTORE", reason,
                            installation, headRecord, legacy);
                }
                if (headRecord.sequence != 0 || headRecord.epoch != 0 || !"genesis".equals(headRecord.kind)
                        || !STATE_FINALIZED.equals(headRecord.state) || !DIR_NONE.equals(headRecord.decisionDirection)
                        || reg == null || reg.absent || !reg.generationId.equals(headRecord.activeGenerationId))
                    throw new IOException("P7_ORDINARY_REHEARSAL_BINDING_INVALID");
                var frame = new File(generationDir(controlRoot, reg.generationId), ORDINARY_REHEARSAL_AUTH_FILE);
                if (!OsConstants.S_ISREG(lstatMode(frame))
                        || !KanataP7CredentialEpochRef.matchesEncryptedFrameDigest(
                                headRecord.inputDigest, readBoundedFile(frame, 2048), 2048))
                    throw new IOException("P7_ORDINARY_REHEARSAL_BINDING_INVALID");
                boolean activeRehearsal = lstatMode(new File(controlRoot, ORDINARY_ACTIVE_REHEARSAL)) != 0;
                var resume = readOrdinaryResumeClaimLocked(context, controlRoot, installation, kb, !activeRehearsal);
                if (!headRecord.recordDigest.equals(resume.record.recordDigest))
                    throw new IOException("P7_ORDINARY_REHEARSAL_RESUME_MISMATCH");
                if (activeRehearsal) {
                    if (!ordinaryWriterPreparationMatches(context, controlRoot, installation, headRecord, resume, kb)
                            || !ordinaryActiveRehearsalMatches(context, controlRoot, installation, headRecord, resume, kb))
                        throw new IOException("P7_ORDINARY_ACTIVE_REHEARSAL_INVALID");
                    return new AuthoritativeState(true, true, "BLOCKED_ORDINARY_ACTIVE_REHEARSAL",
                            ORDINARY_ACTIVE_REASON, installation, headRecord, legacy);
                }
                if (lstatMode(new File(controlRoot, ORDINARY_WRITER_PREPARATION)) != 0) {
                    if (!ordinaryWriterPreparationMatches(context, controlRoot, installation, headRecord, resume, kb))
                        throw new IOException("P7_ORDINARY_WRITER_PREPARATION_INVALID");
                    // Never ordinary READY: a distinct native writer capability and release decision
                    // are still required; the sealed image has not been made writable.
                    return new AuthoritativeState(true, true, "BLOCKED_ORDINARY_WRITER_PREPARATION",
                            ORDINARY_WRITER_REASON, installation, headRecord, legacy);
                }
                return new AuthoritativeState(true, true, "BLOCKED_ORDINARY_ENROLLMENT_REHEARSAL",
                        ORDINARY_REHEARSAL_REASON, installation, headRecord, legacy);
            } catch (Exception refused) {
                return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                        "P7_ORDINARY_REHEARSAL_BINDING_INVALID", installation, headRecord, legacy);
            }
        }

        // A detached native-fresh QA genesis authenticates the exact sealed Auth frame.
        // Existing control roots omit that digest and never enter this isolated branch.
        if (controlRoot.getName().startsWith("p7-native-fresh-auth-")
                || (headRecord.sequence == 0 && "genesis".equals(headRecord.kind)
                    && !headRecord.inputDigest.isEmpty())) {
            try {
                String lane = controlRoot.getName().replaceFirst("^p7-native-fresh-auth-", "");
                File expectedRoot = qaNativeFreshEnrollmentRoot(context, lane);
                File frame = new File(generationDir(controlRoot, headRecord.activeGenerationId), QA_FRESH_AUTH_FILE);
                if (!controlRoot.getAbsoluteFile().equals(expectedRoot)
                        || !installation.aeadKeyAlias.equals(defaultAeadAlias(context) + "-native-fresh-" + lane)
                        || !installation.hmacKeyAlias.equals(defaultHmacAlias(context) + "-native-fresh-" + lane)
                        || headRecord.sequence != 0L || !"genesis".equals(headRecord.kind)
                        || !headRecord.inputDigest.matches("[a-f0-9]{64}")
                        || !OsConstants.S_ISREG(lstatMode(frame))
                        || !KanataP7CredentialEpochRef.matchesEncryptedFrameDigest(
                                headRecord.inputDigest, readBoundedFile(frame, 2048), 2048)) {
                    throw new IOException("P7_FRESH_AUTH_GENESIS_BINDING_INVALID");
                }
            } catch (Exception refused) {
                return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                        "P7_FRESH_AUTH_GENESIS_BINDING_INVALID", installation, headRecord, legacy);
            }
        }

        // Check legacy conflict vs new control state (H-05 / G-04).
        if (!legacy.clean) {
            String code = STATE_FINALIZED.equals(headRecord.state)
                    ? legacy.status : "LEGACY_NEW_CONFLICT";
            return new AuthoritativeState(true, true, "BLOCKED_LEGACY_CONFLICT", code, installation, headRecord, legacy);
        }

        // Fail-Closed if a rotation head carries missing, empty, unknown, or mismatched transaction scope.
        if (!isValidScopeForKind(headRecord.kind, headRecord.scope)) {
            return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                    "TX_CONTROL_SCOPE_INVALID", installation, headRecord, legacy);
        }

        if (!isValidCleanupStatus(headRecord.cleanupStatus)) {
            return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                    "TX_CONTROL_CLEANUP_STATE_INVALID", installation, headRecord, legacy);
        }
        if (ROTATION_TX_KIND.equals(headRecord.kind)
                && !validateRotationCleanupInvariants(headRecord)) {
            return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                    "TX_CONTROL_CLEANUP_STATE_INVALID", installation, headRecord, legacy);
        }
        if (!ROTATION_TX_KIND.equals(headRecord.kind)
                && CLEANUP_PENDING.equals(headRecord.cleanupStatus)) {
            return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                    "TX_CONTROL_CLEANUP_STATE_INVALID", installation, headRecord, legacy);
        }

        // Evaluate G-04 cold-start decision table.
        if (STATE_FINALIZED.equals(headRecord.state)) {
            // Verify active generation directory (db + envelope) exists when an active generation is registered.
            if (!headRecord.activeGenerationId.isEmpty()) {
                try {
                    File db = generationDbFile(controlRoot, headRecord.activeGenerationId);
                    File env = generationEnvelopeFile(controlRoot, headRecord.activeGenerationId);
                    if (!fileExistsQuiet(db) || !fileExistsQuiet(env)) {
                        return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                                "ACTIVE_GENERATION_MATERIAL_MISSING", installation, headRecord, legacy);
                    }
                } catch (TxControlException e) {
                    return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                            e.code, installation, headRecord, legacy);
                }
            }
            if (CLEANUP_PENDING.equals(headRecord.cleanupStatus)) {
                return protectUnfinishedRotationHeadLocked(controlRoot, kb, fi, headVersion,
                        new AuthoritativeState(true, true, "BLOCKED_FINALIZED_CLEANUP_PENDING",
                                "ROTATION_CLEANUP_PENDING", installation, headRecord, legacy));
            }
            if (ROTATION_TX_KIND.equals(headRecord.kind)) {
                try {
                    // A completed head observed after a crash or failed rollback may still need directory durability.
                    fsyncDirectoryStrict(controlRoot);
                } catch (IOException e) {
                    return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                            "DURABILITY_UNCONFIRMED", installation, headRecord, legacy);
                }
            }
            return new AuthoritativeState(true, false, "READY", "FINALIZED", installation, headRecord, legacy);
        }
        if (STATE_GATE.equals(headRecord.state)) {
            return protectUnfinishedRotationHeadLocked(controlRoot, kb, fi, headVersion,
                    new AuthoritativeState(true, true, "BLOCKED_ABORT_GATE", "TX_IN_GATE",
                            installation, headRecord, legacy));
        }
        if (STATE_PREPARED.equals(headRecord.state)) {
            if (headRecord.preparedDigest.isEmpty()) {
                return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                        "TX_CONTROL_PREPARED_DIGEST_MISSING", installation, null, legacy);
            }
            try {
                String recomputed = computePreparedDigest(
                        installation.installationId,
                        headRecord.txnId,
                        headRecord.abortOnly,
                        headRecord.inputDigest,
                        headRecord.scope,
                        headRecord.participants,
                        headRecord.previousGeneration,
                        headRecord.targetGeneration);
                if (!recomputed.equals(headRecord.preparedDigest)) {
                    return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                            "TX_CONTROL_PREPARED_DIGEST_MISMATCH", installation, null, legacy);
                }
            } catch (Exception e) {
                return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                        "TX_CONTROL_RECORD_CORRUPT", installation, null, legacy);
            }
            return protectUnfinishedRotationHeadLocked(controlRoot, kb, fi, headVersion,
                    new AuthoritativeState(true, true, "BLOCKED_ROLLBACK_PREPARED",
                            "TX_PREPARED_UNDECIDED", installation, headRecord, legacy));
        }
        if (STATE_DECISION.equals(headRecord.state)) {
            if (!headRecord.abortOnly && headRecord.preparedDigest.isEmpty()) {
                return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                        "TX_CONTROL_PREPARED_DIGEST_MISSING", installation, null, legacy);
            }
            if (!headRecord.preparedDigest.isEmpty()) {
                try {
                    String recomputed = computePreparedDigest(
                            installation.installationId,
                            headRecord.txnId,
                            headRecord.abortOnly,
                            headRecord.inputDigest,
                            headRecord.scope,
                            headRecord.participants,
                            headRecord.previousGeneration,
                            headRecord.targetGeneration);
                    if (!recomputed.equals(headRecord.preparedDigest)) {
                        return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                                "TX_CONTROL_PREPARED_DIGEST_MISMATCH", installation, null, legacy);
                    }
                } catch (Exception e) {
                    return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                            "TX_CONTROL_RECORD_CORRUPT", installation, null, legacy);
                }
            }
            GenerationRegistration chosen = DIR_TARGET.equals(headRecord.decisionDirection)
                    ? headRecord.targetGeneration : headRecord.previousGeneration;
            boolean chosenGenMatches = chosen != null && (chosen.absent
                    ? headRecord.activeGenerationId.isEmpty()
                    : chosen.generationId.equals(headRecord.activeGenerationId));
            if (!chosenGenMatches) {
                return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                        "TX_CONTROL_DECISION_GENERATION_MISMATCH", installation, null, legacy);
            }
            if (DIR_PREVIOUS.equals(headRecord.decisionDirection)) {
                return protectUnfinishedRotationHeadLocked(controlRoot, kb, fi, headVersion,
                        new AuthoritativeState(true, true, "BLOCKED_REPLAY_PREVIOUS",
                                "TX_DECIDED_PREVIOUS", installation, headRecord, legacy));
            }
            if (DIR_TARGET.equals(headRecord.decisionDirection)) {
                return protectUnfinishedRotationHeadLocked(controlRoot, kb, fi, headVersion,
                        new AuthoritativeState(true, true, "BLOCKED_REPLAY_TARGET",
                                "TX_DECIDED_TARGET", installation, headRecord, legacy));
            }
        }
        return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                "TX_CONTROL_UNKNOWN_STATE", installation, headRecord, legacy);
    }

    private static AuthoritativeState protectUnfinishedRotationHeadLocked(
            File controlRoot, KeyBackend kb, FaultInjector fi, int observedVersion, AuthoritativeState state) {
        ControlRecord record = state.headRecord;
        if (authoritativeHeadVersion(record) != UNFINISHED_SYNTHETIC_ROTATION_HEAD_VERSION) {
            return state;
        }
        try {
            if (observedVersion == PROTOCOL_VERSION) {
                // Adopt a previous candidate's authenticated v1 head without changing the record or CAS identity.
                persistAuthoritativeHeadLocked(
                        controlRoot, kb, fi, state.installation.hmacKeyAlias, record, record.recordDigest);
            } else {
                // A prior adoption may have renamed the head before its directory sync was confirmed.
                fsyncDirectoryStrict(controlRoot);
            }
            return state;
        } catch (Exception e) {
            return new AuthoritativeState(true, true, "BLOCKED_CORRUPT_OR_UNKNOWN",
                    "DURABILITY_UNCONFIRMED", state.installation, null, state.legacyInventory);
        }
    }

    private static void validateLegalEdge(
            ControlRecord cur,
            String nextState,
            String nextDirection,
            boolean abortOnly,
            String expectedPreparedDigest,
            GenerationRegistration previousGen,
            GenerationRegistration targetGen) throws TxControlException {
        if (STATE_FINALIZED.equals(cur.state)) {
            if (!STATE_GATE.equals(nextState)) {
                throw new TxControlException("CAS_ILLEGAL_EDGE", "FINALIZED may only transition to GATE");
            }
            if (CLEANUP_PENDING.equals(cur.cleanupStatus)) {
                throw new TxControlException("CAS_CLEANUP_PENDING",
                        "Cannot enter GATE while cross-layer rotation cleanup is still pending");
            }
            return;
        }
        if (STATE_GATE.equals(cur.state)) {
            if (!STATE_PREPARED.equals(nextState)) {
                throw new TxControlException("CAS_ILLEGAL_EDGE", "GATE may only transition to PREPARED");
            }
            if (previousGen == null) {
                throw new TxControlException("CAS_PREVIOUS_REQUIRED", "PREPARED requires previousGeneration");
            }
            if (!abortOnly && targetGen == null) {
                throw new TxControlException("CAS_TARGET_REQUIRED", "Non-abort PREPARED requires targetGeneration");
            }
            return;
        }
        if (STATE_PREPARED.equals(cur.state)) {
            if (!STATE_DECISION.equals(nextState)) {
                throw new TxControlException("CAS_ILLEGAL_EDGE", "PREPARED may only transition to DECISION");
            }
            if (!DIR_PREVIOUS.equals(nextDirection) && !DIR_TARGET.equals(nextDirection)) {
                throw new TxControlException("CAS_INVALID_DIRECTION", "DECISION requires previous or target");
            }
            if (cur.abortOnly && DIR_TARGET.equals(nextDirection)) {
                throw new TxControlException("CAS_ABORT_ONLY_VIOLATION",
                        "abort-only PREPARED record forbids DECISION(target)");
            }
            if (expectedPreparedDigest == null || expectedPreparedDigest.isEmpty()) {
                throw new TxControlException("CAS_PREPARED_DIGEST_REQUIRED", "DECISION requires preparedDigest");
            }
            return;
        }
        if (STATE_DECISION.equals(cur.state)) {
            if (STATE_DECISION.equals(nextState)) {
                // Progress update along the SAME irreversible direction only!
                if (!cur.decisionDirection.equals(nextDirection)) {
                    throw new TxControlException("CAS_DIRECTION_IRREVERSIBLE",
                            "Cannot change decided direction from " + cur.decisionDirection + " to " + nextDirection);
                }
                return;
            }
            if (STATE_FINALIZED.equals(nextState)) {
                return;
            }
            throw new TxControlException("CAS_ILLEGAL_EDGE",
                    "DECISION may only update progress in same direction or transition to FINALIZED");
        }
        throw new TxControlException("CAS_ILLEGAL_EDGE", "Unknown state: " + cur.state);
    }

    private static String persistImmutableRecordLocked(
            File controlRoot,
            KeyBackend kb,
            FaultInjector fi,
            String hmacAlias,
            String installationId,
            ControlRecord record) throws Exception {
        byte[] fullBytes = buildAuthenticatedEnvelope(
                kb, fi, hmacAlias, installationId, "record", record.toCanonicalJson());
        String digest = sha256Hex(fullBytes);
        File recordsDir = new File(controlRoot, RECORDS_DIR_NAME);
        ensureDirectoryWithParentSync(recordsDir, fi);
        File dest = new File(recordsDir, digest + ".json");
        writeAtomicDurableVerified(dest, fullBytes, "record", fi);
        return digest;
    }

    private static int authoritativeHeadVersion(ControlRecord record) {
        boolean unfinishedRotation = BuildConfig.KANATA_M2_SYNTHETIC
                && ROTATION_TX_KIND.equals(record.kind)
                && (STATE_GATE.equals(record.state) || STATE_PREPARED.equals(record.state)
                        || STATE_DECISION.equals(record.state)
                        || (STATE_FINALIZED.equals(record.state) && CLEANUP_PENDING.equals(record.cleanupStatus)));
        return unfinishedRotation ? UNFINISHED_SYNTHETIC_ROTATION_HEAD_VERSION : PROTOCOL_VERSION;
    }

    private static void persistAuthoritativeHeadLocked(
            File controlRoot,
            KeyBackend kb,
            FaultInjector fi,
            String hmacAlias,
            ControlRecord record,
            String recordDigest) throws Exception {
        JSONObject headCanonical = new JSONObject();
        headCanonical.put("activeGenerationId", record.activeGenerationId);
        headCanonical.put("installationId", record.installationId);
        headCanonical.put("protocolVersion", authoritativeHeadVersion(record));
        headCanonical.put("recordDigest", recordDigest);
        headCanonical.put("sequence", record.sequence);
        headCanonical.put("updatedAtMs", record.updatedAtMs);
        byte[] headBytes = buildAuthenticatedEnvelope(
                kb, fi, hmacAlias, record.installationId, "head", headCanonical);
        File headFile = new File(controlRoot, HEAD_FILE_NAME);
        writeAtomicDurableVerified(headFile, headBytes, "head", fi);
    }

    private static byte[] buildAuthenticatedEnvelope(
            KeyBackend kb,
            FaultInjector fi,
            String hmacAlias,
            String installationId,
            String purpose,
            JSONObject canonicalJson) throws Exception {
        byte[] canonicalBytes = canonicalJson.toString().getBytes(StandardCharsets.UTF_8);
        byte[] macInput = buildMacDomainInput(installationId, purpose, canonicalBytes);
        fi.beforeKeystoreAccess("hmac:" + purpose);
        byte[] mac = kb.hmacSha256(hmacAlias, macInput);
        JSONObject env = new JSONObject();
        env.put("canonical", Base64.encodeToString(canonicalBytes, Base64.NO_WRAP));
        env.put("macHex", toHex(mac));
        return env.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static JSONObject readAndVerifyAuthenticatedEnvelope(
            File file,
            KeyBackend kb,
            FaultInjector fi,
            String hmacAlias,
            String installationId,
            String purpose) throws Exception {
        byte[] raw = readBoundedFile(file, MAX_CONTROL_FILE_BYTES);
        return verifyAuthenticatedEnvelopeBytes(raw, kb, fi, hmacAlias, installationId, purpose);
    }

    private static JSONObject verifyAuthenticatedEnvelopeBytes(
            byte[] raw,
            KeyBackend kb,
            FaultInjector fi,
            String hmacAlias,
            String installationId,
            String purpose) throws Exception {
        JSONObject env = new JSONObject(new String(raw, StandardCharsets.UTF_8));
        byte[] canonicalBytes = Base64.decode(env.getString("canonical"), Base64.NO_WRAP);
        String macHex = env.getString("macHex");
        fi.beforeKeystoreAccess("verify:" + purpose);
        verifyMac(kb, hmacAlias, installationId, purpose, canonicalBytes, macHex);
        return new JSONObject(new String(canonicalBytes, StandardCharsets.UTF_8));
    }

    private static void verifyMac(
            KeyBackend kb,
            String hmacAlias,
            String installationId,
            String purpose,
            byte[] canonicalBytes,
            String macHex) throws TxControlException {
        if (macHex == null || !macHex.matches("[a-f0-9]{64}")) {
            throw new TxControlException("TX_CONTROL_AUTH_FAILED", "Malformed MAC hex for " + purpose);
        }
        byte[] expected = kb.hmacSha256(hmacAlias, buildMacDomainInput(installationId, purpose, canonicalBytes));
        String expectedHex = toHex(expected);
        if (!MessageDigest.isEqual(
                expectedHex.getBytes(StandardCharsets.UTF_8),
                macHex.getBytes(StandardCharsets.UTF_8))) {
            throw new TxControlException("TX_CONTROL_AUTH_FAILED", "HMAC verification failed for " + purpose);
        }
    }

    private static byte[] buildMacDomainInput(String installationId, String purpose, byte[] payload) {
        byte[] prefix = ("ForMyself/TxControl/v1\0" + installationId + "\0" + purpose + "\0")
                .getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[prefix.length + payload.length];
        System.arraycopy(prefix, 0, out, 0, prefix.length);
        System.arraycopy(payload, 0, out, prefix.length, payload.length);
        return out;
    }

    private static String computeCapabilityMac(
            KeyBackend kb,
            String hmacAlias,
            String installationId,
            String tokenId,
            String txnId,
            String participantId,
            String operation,
            String generationId,
            String ownerId,
            long epoch,
            long issuedAtElapsedMs,
            long expiresAtElapsedMs) throws TxControlException {
        try {
            String canonical = "ForMyself/RecoveryCap/v1|" + installationId + "|" + tokenId + "|"
                    + txnId + "|" + participantId + "|" + operation + "|" + generationId + "|"
                    + ownerId + "|" + epoch + "|" + issuedAtElapsedMs + "|" + expiresAtElapsedMs;
            byte[] ksMac = kb.hmacSha256(hmacAlias, canonical.getBytes(StandardCharsets.UTF_8));
            Mac localMac = Mac.getInstance("HmacSHA256");
            localMac.init(new SecretKeySpec(PROCESS_CAPABILITY_SECRET, "HmacSHA256"));
            localMac.update(ksMac);
            localMac.update(canonical.getBytes(StandardCharsets.UTF_8));
            return toHex(localMac.doFinal());
        } catch (TxControlException e) {
            throw e;
        } catch (Exception e) {
            throw new TxControlException("RECOVERY_CAPABILITY_SIGN_FAILED", "Capability MAC compute failed", e);
        }
    }

    // ---- Strict durability file primitives ----

    public static void writeAtomicDurableVerified(
            File target,
            byte[] content,
            String label,
            FaultInjector faults) throws TxControlException {
        FaultInjector fi = faults != null ? faults : FaultInjector.NONE;
        File parent = target.getParentFile();
        if (parent == null) {
            throw new TxControlException("IO_FAILED", "Missing parent directory for " + label);
        }
        File tmp = new File(parent, target.getName() + "." + UUID.randomUUID() + ".tmp");
        try {
            fi.beforeFileWrite(label);
            try (FileOutputStream fos = new FileOutputStream(tmp, false)) {
                fos.write(content);
                fos.flush();
                fi.beforeFileFsync(label);
                fos.getFD().sync();
            }
            fi.beforeRename(label);
            Os.rename(tmp.getPath(), target.getPath());
            try {
                fi.beforeParentDirFsync(label);
                fsyncDirectoryStrict(parent);
            } catch (IOException dirSyncErr) {
                throw new TxControlException("DURABILITY_UNCONFIRMED",
                        "Parent directory fsync failed after rename for " + label, dirSyncErr);
            }
            fi.afterRenameBeforeReadback(label);
            byte[] readBack = readBoundedFile(target, Math.max(MAX_CONTROL_FILE_BYTES, content.length + 1024));
            if (!MessageDigest.isEqual(content, readBack)) {
                throw new TxControlException("TX_READBACK_VERIFY_FAILED",
                        "Readback mismatch after atomic rename for " + label);
            }
        } catch (TxControlException e) {
            throw e;
        } catch (ErrnoException e) {
            tmp.delete();
            throw new TxControlException("IO_FAILED", "Atomic rename failed for " + label + " errno=" + e.errno, e);
        } catch (IOException e) {
            tmp.delete();
            String msg = e.getMessage() == null ? "" : e.getMessage();
            if (msg.contains("ENOSPC") || msg.toLowerCase(Locale.US).contains("no space")) {
                throw new TxControlException("ENOSPC", "Disk full writing " + label, e);
            }
            throw new TxControlException("IO_FAILED", "Durable write failed for " + label, e);
        }
    }

    private static void fsyncExistingFile(File file, String label, FaultInjector fi) throws IOException {
        fi.beforeFileFsync(label);
        try (FileOutputStream fos = new FileOutputStream(file, true)) {
            fos.getFD().sync();
        }
    }

    public static void fsyncDirectoryStrict(File dir) throws IOException {
        FileDescriptor fd = null;
        try {
            fd = Os.open(dir.getPath(), OsConstants.O_RDONLY, 0);
            Os.fsync(fd);
        } catch (ErrnoException e) {
            throw new IOException("fsyncDirectoryStrict failed on " + dir.getPath() + " errno=" + e.errno, e);
        } finally {
            if (fd != null) {
                try { Os.close(fd); } catch (ErrnoException ignored) {}
            }
        }
    }

    private static void ensureDirectoryWithParentSync(File dir, FaultInjector fi) throws IOException {
        if (dir.isDirectory()) return;
        File parent = dir.getParentFile();
        if (parent != null && !parent.exists()) {
            ensureDirectoryWithParentSync(parent, fi);
        }
        if (!dir.mkdir() && !dir.isDirectory()) {
            throw new IOException("Unable to create directory: " + dir.getPath());
        }
        if (parent != null && parent.isDirectory()) {
            fi.beforeParentDirFsync("mkdir:" + dir.getName());
            fsyncDirectoryStrict(parent);
        }
    }

    private static boolean deleteDirectoryContentsStrict(File dir) throws IOException {
        if (!dir.exists()) return false;
        File[] children = dir.listFiles();
        if (children != null) {
            for (File child : children) {
                if (child.isDirectory()) {
                    deleteDirectoryContentsStrict(child);
                } else if (!child.delete()) {
                    throw new IOException("Failed to delete " + child.getName());
                }
            }
        }
        return dir.delete();
    }

    private static byte[] readBoundedFile(File file, int maxBytes) throws IOException {
        try (FileInputStream fis = new FileInputStream(file);
             ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) != -1) {
                if (baos.size() + n > maxBytes) {
                    throw new IOException("File exceeds control ceiling: " + file.getName());
                }
                baos.write(buf, 0, n);
            }
            return baos.toByteArray();
        }
    }

    public static String sha256FileHex(File file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = fis.read(buf)) != -1) {
                md.update(buf, 0, n);
            }
        }
        return toHex(md.digest());
    }

    public static String sha256Hex(byte[] bytes) throws Exception {
        return toHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static int lstatMode(File file) throws ErrnoException {
        try {
            return Os.lstat(file.getPath()).st_mode;
        } catch (ErrnoException e) {
            if (e.errno == OsConstants.ENOENT) return 0;
            throw e;
        }
    }

    private static boolean fileExists(File file) throws ErrnoException {
        return lstatMode(file) != 0;
    }

    private static boolean fileExistsQuiet(File file) {
        try {
            return lstatMode(file) != 0;
        } catch (ErrnoException e) {
            return false;
        }
    }

    private static boolean dirHasEntries(File dir) {
        File[] list = dir.listFiles();
        return list != null && list.length > 0;
    }

    private static boolean dirHasEntriesQuiet(File dir) {
        try {
            return dirHasEntries(dir);
        } catch (Exception e) {
            return true;
        }
    }

    private static void validateSafeId(String id, String code) throws TxControlException {
        if (id == null || !id.matches("[A-Za-z0-9._-]{1,128}")) {
            throw new TxControlException(code, "Unsafe identifier: " + id);
        }
    }

    private static byte[] randomBytes(int len) {
        byte[] out = new byte[len];
        RANDOM.nextBytes(out);
        return out;
    }

    private static String randomHex16() {
        return toHex(randomBytes(16));
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            int v = b & 0xff;
            sb.append(Character.forDigit(v >>> 4, 16));
            sb.append(Character.forDigit(v & 15, 16));
        }
        return sb.toString();
    }
}
