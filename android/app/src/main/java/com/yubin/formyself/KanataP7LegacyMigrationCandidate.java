package com.yubin.formyself;

import android.content.Context;
import android.system.Os;
import android.system.OsConstants;
import android.util.AtomicFile;
import android.util.Base64;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONObject;

/** Authenticated, durable *unpublished* legacy migration candidate. Only signed
 * disposable ordinary instrumentation may create/reopen it. Its receipt is not
 * an installation/HEAD grant, and no production dispatcher consumes it. */
final class KanataP7LegacyMigrationCandidate {
    static final String NAME = ".p7-ordinary-legacy-migration-candidate-v1";
    private static final String RECEIPT = "candidate-receipt.json";
    private static final byte[] DOMAIN = "ForMyself/Kanata/P7/LegacyMigrationCandidate/v1\0"
            .getBytes(StandardCharsets.US_ASCII);
    private static final int MAX_RECEIPT = 64 * 1024;

    private KanataP7LegacyMigrationCandidate() {}
    static File root(Context context) throws Exception {
        return new File(context.getNoBackupFilesDir().getCanonicalFile(),KanataP7NativeChatPlugin.productBuild(context)?"p7-product-legacy-candidate":NAME);
    }

    static void requireAppOwnedMigration(Context host,Context companion)throws Exception{
        if(!(KanataP7NativeChatPlugin.productBuild(host)&&host.getApplicationContext()==companion))
            KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(host,companion);
    }
    private static String format(Context context){
        return KanataP7NativeChatPlugin.productBuild(context)?"p7-product-legacy-migration-candidate-v1":"p7-legacy-migration-candidate-v1";
    }
    static File createRoot(Context context, Context test) throws Exception {
        requireAppOwnedMigration(context,test);
        File root = root(context);
        Files.createDirectory(root.toPath()); // never reuse an ambiguous/interrupted candidate
        KanataDurableTxControl.fsyncDirectoryStrict(root.getParentFile());
        return root;
    }

    /** This returns only an untrusted salt for KDF outside the stable control lock. */
    static String readSaltForKdf(Context context, Context test) throws Exception {
        requireAppOwnedMigration(context,test);
        JSONObject outer = readReceipt(root(context));
        String salt = outer.getString("salt");
        require(salt.matches("[A-Za-z0-9+/]{22}=="));
        return salt;
    }

    static String authDigest(String rawVerifier) throws Exception {
        require(KanataP7PersistedAuthProbe.isCanonicalNativeVerifier(rawVerifier));
        return hex(MessageDigest.getInstance("SHA-256").digest(rawVerifier.getBytes(StandardCharsets.US_ASCII)));
    }

    static byte[] receiptKey(byte[] kek) throws Exception {
        require(kek != null && kek.length == 32);
        return mac(kek, DOMAIN);
    }

    static void seal(Context host, Context test, File candidate, KanataDurableTxControl.StableControlLock lock,
            KanataP7LegacyMigrationSnapshot source, String authDigest, String salt, byte[] receiptKey,
            KanataDurableTxControl.GenerationRegistration registration, String migrationFingerprint,
            JSONObject counts, Runnable guard) throws Exception {
        requireAppOwnedMigration(host,test);
        guard.run(); source.verifyAll();
        require(candidate.equals(root(host)) && hash(authDigest) && hash(migrationFingerprint)
                && salt.matches("[A-Za-z0-9+/]{22}==") && receiptKey.length == 32);
        requireUnpublished(host, lock, candidate);
        KanataDurableTxControl.sealGenerationDirectory(candidate, registration, KanataDurableTxControl.FaultInjector.NONE);
        KanataP7FirstGenerationStage.verifySealedMaterial(candidate, registration);
        var stat = Os.lstat(candidate.getPath());
        JSONObject body = new JSONObject().put("format",format(host))
                .put("package", host.getPackageName()).put("rootDev", stat.st_dev).put("rootIno", stat.st_ino)
                .put("lockDev", lock.dev).put("lockIno", lock.ino)
                .put("authDigest", authDigest).put("salt", salt)
                .put("primaryFingerprint", source.primaryFingerprint()).put("migrationFingerprint", migrationFingerprint)
                .put("dataset", source.dataset()).put("dataVersion", source.version())
                .put("archiveCount", source.archiveKeys().size()).put("counts", counts)
                .put("generation", registration.toJson());
        byte[] canonical = body.toString().getBytes(StandardCharsets.UTF_8);
        JSONObject outer = new JSONObject().put("salt", salt)
                .put("canonical", Base64.encodeToString(canonical, Base64.NO_WRAP))
                .put("macHex", hex(mac(receiptKey, canonical)));
        File receipt = new File(candidate, RECEIPT);
        require(!receipt.exists());
        guard.run(); source.verifyAll();
        KanataDurableTxControl.writeAtomicDurableVerified(receipt, outer.toString().getBytes(StandardCharsets.UTF_8),
                "p7-legacy-candidate-receipt", KanataDurableTxControl.FaultInjector.NONE);
        authenticate(readReceipt(candidate), receiptKey);
        requireUnpublished(host, lock, candidate);
        guard.run();
    }

    /** Independent native cold read: Auth/KEK already verified/derived before acquiring lock;
     * candidate HMAC, exact source bytes, sealed target bytes, then actual SQLCipher readback. */
    static Claim reopen(Context host, Context test, KanataDurableTxControl.StableControlLock lock,
            KanataP7LegacyMigrationSnapshot source, String authDigest, String expectedSalt,
            byte[] kek, Runnable guard) throws Exception {
        return reopenInternal(host, test, lock, source, authDigest, expectedSalt, kek, guard, true);
    }

    // Read-only proof of retained candidate after the migration-specific control
    // authority has been authenticated; cannot publish or authorize ordinary writes.
    static Claim reopenAfterPublication(Context host, Context test, KanataDurableTxControl.StableControlLock lock,
            KanataP7LegacyMigrationSnapshot source, String authDigest, String expectedSalt,
            byte[] kek, Runnable guard) throws Exception {
        return reopenInternal(host, test, lock, source, authDigest, expectedSalt, kek, guard, false);
    }

    static final class Claim {
        final File candidate;
        final KanataDurableTxControl.GenerationRegistration registration;
        final String primaryFingerprint, migrationFingerprint, authDigest, receiptDigest;
        private final JSONObject counts;
        private final KanataP7LegacyMigrationSnapshot source;
        private final long lockDev, lockIno, rootDev, rootIno;
        private Claim(File candidate, KanataDurableTxControl.GenerationRegistration registration,
                JSONObject body, KanataP7LegacyMigrationSnapshot source, String receiptDigest) throws Exception {
            this.candidate = candidate; this.registration = registration; this.source = source;
            this.receiptDigest = receiptDigest;
            primaryFingerprint = body.getString("primaryFingerprint");
            migrationFingerprint = body.getString("migrationFingerprint");
            authDigest = body.getString("authDigest");
            counts = new JSONObject(body.getJSONObject("counts").toString());
            lockDev = body.getLong("lockDev"); lockIno = body.getLong("lockIno");
            rootDev = body.getLong("rootDev"); rootIno = body.getLong("rootIno");
        }
        long sourceVersion() { return source.version(); }
        void recheck(Context host, KanataDurableTxControl.StableControlLock lock, Runnable guard) throws Exception {
            guard.run();
            require(candidate.equals(root(host)) && lock.dev == lockDev && lock.ino == lockIno);
            requireCandidateFence(host, lock, candidate, false);
            var stat = Os.lstat(candidate.getPath());
            require(stat.st_dev == rootDev && stat.st_ino == rootIno);
            require(receiptDigest.equals(hex(MessageDigest.getInstance("SHA-256").digest(readReceiptBytes(candidate)))));
            require(primaryFingerprint.equals(source.primaryFingerprint()));
            source.verifyAll();
            KanataP7FirstGenerationStage.verifySealedMaterial(candidate, registration);
            guard.run();
        }
        void verifyPublishedDatabase(Context host, File controlRoot, KanataDurableTxControl.StableControlLock lock,
                byte[] kek, Runnable guard) throws Exception {
            recheck(host, lock, guard);
            KanataP7FirstGenerationStage.verifySealedMaterial(controlRoot, registration);
            byte[] dek = null, rawKey = null;
            try {
                var envelope = KanataDurableTxControl.generationEnvelopeFile(controlRoot, registration.generationId);
                dek = KanataKeyEnvelope.unwrap(kek, KanataKeyEnvelope.readHeader(new AtomicFile(envelope)));
                rawKey = KanataKeyEnvelope.rawSqlCipherKey(dek);
                File file = KanataDurableTxControl.generationDbFile(controlRoot, registration.generationId);
                try (var db = SQLiteDatabase.openDatabase(file.getPath(), rawKey, null,
                        SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS, (ignored, error) -> {}, null)) {
                    KanataP7LegacyMigrationStage.verifyReadback(db, source, migrationFingerprint, counts, counts, guard);
                }
                KanataP7FirstGenerationStage.verifySealedMaterial(controlRoot, registration);
                recheck(host, lock, guard);
            } finally { wipe(dek); wipe(rawKey); }
        }
    }

    private static Claim reopenInternal(Context host, Context test, KanataDurableTxControl.StableControlLock lock,
            KanataP7LegacyMigrationSnapshot source, String authDigest, String expectedSalt,
            byte[] kek, Runnable guard, boolean unpublished) throws Exception {
        requireAppOwnedMigration(host,test);
        File candidate = root(host);
        guard.run(); source.verifyAll();
        requireCandidateFence(host, lock, candidate, unpublished);
        byte[] receiptKey = null, dek = null, sqlKey = null;
        try {
            receiptKey = receiptKey(kek);
            byte[] rawReceipt = readReceiptBytes(candidate);
            String receiptDigest = hex(MessageDigest.getInstance("SHA-256").digest(rawReceipt));
            JSONObject body = authenticate(new JSONObject(new String(rawReceipt, StandardCharsets.UTF_8)), receiptKey);
            var stat = Os.lstat(candidate.getPath());
            require(format(host).equals(body.getString("format"))
                    && host.getPackageName().equals(body.getString("package"))
                    && stat.st_dev == body.getLong("rootDev") && stat.st_ino == body.getLong("rootIno")
                    && lock.dev == body.getLong("lockDev") && lock.ino == body.getLong("lockIno")
                    && authDigest.equals(body.getString("authDigest"))
                    && expectedSalt.equals(body.getString("salt"))
                    && source.primaryFingerprint().equals(body.getString("primaryFingerprint"))
                    && source.dataset().equals(body.getString("dataset")) && source.version() == body.getLong("dataVersion")
                    && source.archiveKeys().size() == body.getInt("archiveCount")
                    && hash(body.getString("migrationFingerprint")));
            JSONObject registrationJson = body.getJSONObject("generation");
            var registration = KanataDurableTxControl.GenerationRegistration.fromJson(registrationJson);
            require(!registration.absent && registration.generationId.matches("gen-[0-9a-f-]{36}")
                    && ("generations/" + registration.generationId).equals(registration.relativeDir)
                    && source.dataset().equals(registration.datasetIdentity)
                    && registration.toJson().toString().equals(registrationJson.toString()));
            JSONObject catalog;
            try (var in = host.getAssets().open("kanata-sqlite-catalog.json")) {
                catalog = new JSONObject(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
            require(KanataP7FirstGenerationStage.schemaFingerprint(catalog).equals(registration.schemaFingerprint));
            JSONObject oracle = source.expectedCounts();
            var tables=KanataP7LegacyMigrationCatalogAsset.ordinary(host,test).getJSONObject("expectedCounts");
            KanataP7LegacyMigrationCounts.requireSameTables(oracle,tables);
            JSONObject counts = body.getJSONObject("counts");
            require(counts.length() == oracle.length());
            long totalRows = 0;
            for (var names = oracle.keys(); names.hasNext();) totalRows = Math.addExact(totalRows, oracle.getLong(names.next()));
            require(totalRows == registration.totalBusinessRows);
            KanataP7FirstGenerationStage.verifySealedMaterial(candidate, registration);
            File envelope = KanataDurableTxControl.generationEnvelopeFile(candidate, registration.generationId);
            JSONObject header = KanataKeyEnvelope.readHeader(new AtomicFile(envelope));
            require(expectedSalt.equals(header.getString("salt")));
            dek = KanataKeyEnvelope.unwrap(kek, header);
            sqlKey = KanataKeyEnvelope.rawSqlCipherKey(dek);
            System.loadLibrary("sqlcipher");
            File file = KanataDurableTxControl.generationDbFile(candidate, registration.generationId);
            try (var db = SQLiteDatabase.openDatabase(file.getPath(), sqlKey, null,
                    SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS, (ignored, error) -> {}, null)) {
                KanataP7LegacyMigrationStage.verifyReadback(db, source, body.getString("migrationFingerprint"),
                        counts, oracle, guard);
            }
            KanataP7FirstGenerationStage.verifySealedMaterial(candidate, registration);
            source.verifyAll(); requireCandidateFence(host, lock, candidate, unpublished); guard.run();
            Claim claim = new Claim(candidate, registration, body, source, receiptDigest);
            claim.recheck(host, lock, guard);
            return claim;
        } finally {
            wipe(receiptKey); wipe(dek); wipe(sqlKey);
        }
    }

    private static void requireUnpublished(Context host, KanataDurableTxControl.StableControlLock lock, File candidate)
            throws Exception { requireCandidateFence(host, lock, candidate, true); }
    private static void requireCandidateFence(Context host, KanataDurableTxControl.StableControlLock lock, File candidate,
            boolean unpublished) throws Exception {
        File control = KanataDurableTxControl.defaultControlRoot(host).getCanonicalFile();
        var lockStat = Os.lstat(lock.lockFile.getPath());
        var stat = Os.lstat(candidate.getPath());
        require(OsConstants.S_ISDIR(stat.st_mode) && stat.st_uid == android.os.Process.myUid()
                && lockStat.st_dev == lock.dev && lockStat.st_ino == lock.ino
                && (!unpublished || (absent(new File(control, "head.json")) && absent(new File(control, "installation.json"))
                && absent(new File(control, "generations"))))
                && absent(new File(candidate, "head.json")) && absent(new File(candidate, "installation.json")));
    }
    private static boolean absent(File file) {
        return Files.notExists(file.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS);
    }
    private static JSONObject readReceipt(File candidate) throws Exception {
        return new JSONObject(new String(readReceiptBytes(candidate), StandardCharsets.UTF_8));
    }
    private static byte[] readReceiptBytes(File candidate) throws Exception {
        File receipt = new File(candidate, RECEIPT);
        var stat = Os.lstat(receipt.getPath());
        require(OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink == 1 && stat.st_uid == android.os.Process.myUid()
                && stat.st_size > 0 && stat.st_size <= MAX_RECEIPT && receipt.equals(receipt.getCanonicalFile()));
        var fd = Os.open(receipt.getPath(), OsConstants.O_RDONLY | OsConstants.O_NOFOLLOW | OsConstants.O_NONBLOCK, 0);
        try {
            var opened = Os.fstat(fd);
            require(opened.st_dev == stat.st_dev && opened.st_ino == stat.st_ino && opened.st_size == stat.st_size);
            byte[] bytes = new byte[(int) stat.st_size];
            for (int offset = 0; offset < bytes.length;) {
                int count = Os.read(fd, bytes, offset, bytes.length - offset);
                require(count > 0);
                offset += count;
            }
            require(Os.read(fd, new byte[1], 0, 1) == 0);
            var after = Os.lstat(receipt.getPath());
            require(after.st_dev == stat.st_dev && after.st_ino == stat.st_ino && after.st_size == stat.st_size);
            return bytes;
        } finally { Os.close(fd); }
    }
    private static JSONObject authenticate(JSONObject outer, byte[] key) throws Exception {
        String encoded = outer.getString("canonical");
        require(encoded.length() <= MAX_RECEIPT && outer.length() == 3);
        byte[] canonical = Base64.decode(encoded, Base64.NO_WRAP);
        require(Base64.encodeToString(canonical, Base64.NO_WRAP).equals(encoded));
        String actual = hex(mac(key, canonical)), expected = outer.getString("macHex");
        require(hash(expected) && MessageDigest.isEqual(actual.getBytes(StandardCharsets.US_ASCII), expected.getBytes(StandardCharsets.US_ASCII)));
        JSONObject body = new JSONObject(new String(canonical, StandardCharsets.UTF_8));
        require(outer.getString("salt").equals(body.getString("salt")));
        return body;
    }
    private static byte[] mac(byte[] key, byte[] data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data);
    }
    private static boolean hash(String value) { return value != null && value.matches("[a-f0-9]{64}"); }
    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) out.append(Character.forDigit((b >>> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
        return out.toString();
    }
    private static void wipe(byte[] bytes) { if (bytes != null) Arrays.fill(bytes, (byte) 0); }
    private static void require(boolean condition) throws IOException { if (!condition) throw new IOException("P7_LEGACY_CANDIDATE_REFUSED"); }
}
