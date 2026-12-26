package com.yubin.formyself;

import android.content.Context;
import android.database.Cursor;
import android.util.AtomicFile;
import org.json.JSONArray;
import org.json.JSONObject;
import net.zetetic.database.sqlcipher.SQLiteDatabase;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.nio.ByteBuffer;
import java.util.UUID;

/** Builds and seals an unpublished first generation. No bridge entry point or authority switch. */
final class KanataP7FirstGenerationStage {
    private static final String PLAN_ASSET = "kanata-p7-bootstrap-v1.json";
    private static final String CATALOG_ASSET = "kanata-sqlite-catalog.json";
    private static final String KEK_DOMAIN = "ForMyself/Kanata/KEK/v1";
    private static final int MAX_ASSET_BYTES = KanataP7BootstrapAssetBinding.MAX_BYTES;
    private static final KanataDurableTxControl.FaultInjector NO_FAULTS = KanataDurableTxControl.FaultInjector.NONE;

    private KanataP7FirstGenerationStage() {}

    static final class Staged {
        final File root;
        final KanataDurableTxControl.GenerationRegistration registration;

        Staged(File root, KanataDurableTxControl.GenerationRegistration registration) {
            this.root = root;
            this.registration = registration;
        }
    }

    static Staged build(Context context, JSONObject freshHeader, byte[] kek) throws Exception {
        return build(context, freshHeader, kek, false);
    }

    // Only the detached no-writer lane needs a genuinely sidecar-free read-only DB.
    static Staged buildDetachedReadOnly(Context context, JSONObject freshHeader, byte[] kek) throws Exception {
        return build(context, freshHeader, kek, true);
    }

    private static Staged build(Context context, JSONObject freshHeader, byte[] kek, boolean detachedReadOnly)
            throws Exception {
        require(context != null && BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC
                && !BuildConfig.KANATA_M2_SYNTHETIC
                && "com.yubin.formyself.p7qa".equals(context.getPackageName()), "P7_BOOTSTRAP_IDENTITY_REJECTED");
        return buildUnpublished(context, context, context.getNoBackupFilesDir(),
                ".kanata-p7-stage-", freshHeader, kek, detachedReadOnly);
    }

    /**
     * Positive staging rehearsal in the disposable ordinary debug instrumentation
     * installation. Only a private cache candidate is built; it cannot be transferred
     * by the QA publisher. No release route, no durable enrollment intent, no HEAD.
     */
    static Staged buildOrdinaryRehearsal(Context context, Context testAssets,
            KanataDurableTxControl.StableControlLock lock, long sqliteEpoch, long writerEpoch,
            JSONObject freshHeader, byte[] kek) throws Exception {
        requireOrdinaryRehearsalIdentity(context, testAssets);
        require(KanataDurableTxControl.observeOrdinaryFreshInputsLocked(context, lock, sqliteEpoch, writerEpoch),
                "P7_ORDINARY_REHEARSAL_PREFLIGHT_REFUSED");
        // The immutable application APK now owns the canonical schema plan.
        // The signed companion still authorizes this rehearsal and independently
        // supplies the exact copy; a mixed/stale build cannot proceed.
        ordinaryPackagePlan(context, testAssets);
        var staged = buildUnpublished(context, context, context.getCacheDir(),
                "p7-ordinary-stage-rehearsal-", freshHeader, kek, true);
        require(KanataDurableTxControl.observeOrdinaryFreshInputsLocked(context, lock, sqliteEpoch, writerEpoch),
                "P7_ORDINARY_REHEARSAL_FENCE_CHANGED");
        return staged;
    }

    static Staged buildProductFresh(Context context,KanataDurableTxControl.StableControlLock lock,
            long sqliteEpoch,long writerEpoch,JSONObject header,byte[] kek)throws Exception{
        require(KanataP7NativeChatPlugin.productBuild(context)
                &&KanataDurableTxControl.observeOrdinaryFreshInputsLocked(context,lock,sqliteEpoch,writerEpoch),
                "P7_PRODUCT_FRESH_PREFLIGHT_REFUSED");
        var staged=buildUnpublished(context,context,context.getCacheDir(),"p7-product-fresh-stage-",header,kek,true);
        require(KanataDurableTxControl.observeOrdinaryFreshInputsLocked(context,lock,sqliteEpoch,writerEpoch),
                "P7_PRODUCT_FRESH_FENCE_CHANGED");
        return staged;
    }

    static void requireOrdinaryRehearsalIdentity(Context context, Context testAssets) throws Exception {
        require(context != null && testAssets != null && BuildConfig.DEBUG
                && !BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC
                && "com.yubin.formyself".equals(BuildConfig.APPLICATION_ID)
                && "com.yubin.formyself".equals(context.getPackageName())
                && "com.yubin.formyself.test".equals(testAssets.getPackageName())
                && android.os.Build.VERSION.SDK_INT == 34 && android.os.Build.PRODUCT.startsWith("sdk_gphone")
                && ("ranchu".equals(android.os.Build.HARDWARE) || "goldfish".equals(android.os.Build.HARDWARE))
                && context.getPackageManager().checkSignatures(context.getPackageName(), testAssets.getPackageName())
                        == android.content.pm.PackageManager.SIGNATURE_MATCH,
                "P7_ORDINARY_REHEARSAL_IDENTITY_REJECTED");
    }

    private static Staged buildUnpublished(Context context, Context planAssets,
            File stageParent, String prefix, JSONObject freshHeader, byte[] kek, boolean detachedReadOnly)
            throws Exception {
        require(freshHeader != null && kek != null && kek.length == 32, "P7_BOOTSTRAP_KEY_REJECTED");
        JSONObject plan = readAsset(planAssets, PLAN_ASSET);
        JSONObject catalog = readAsset(context, CATALOG_ASSET);
        validatePlan(plan, catalog);
        require(stageParent != null && Files.isDirectory(stageParent.toPath(), LinkOption.NOFOLLOW_LINKS),
                "P7_STAGE_PARENT_REJECTED");
        stageParent = stageParent.getCanonicalFile();

        String generation = "gen-" + UUID.randomUUID();
        String dataset = "p7-" + UUID.randomUUID();
        File stage = Files.createTempDirectory(stageParent.toPath(), prefix).toFile();
        require(KanataDurableTxControl.generationDir(stage, generation).mkdirs(), "P7_STAGE_CREATE_FAILED");
        File dbFile = KanataDurableTxControl.generationDbFile(stage, generation);
        File envelope = KanataDurableTxControl.generationEnvelopeFile(stage, generation);
        byte[] dek = null;
        byte[] rawKey = null;
        try {
            System.loadLibrary("sqlcipher");
            dek = KanataKeyEnvelope.create(new AtomicFile(envelope), freshHeader, kek);
            rawKey = KanataKeyEnvelope.rawSqlCipherKey(dek);
            JSONObject sql = plan.getJSONObject("sql");
            JSONArray migrations = plan.getJSONArray("migrations");
            int flags = SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.CREATE_IF_NECESSARY
                    | SQLiteDatabase.NO_LOCALIZED_COLLATORS;
            String cipher;
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(dbFile.getPath(), rawKey, null, flags, (unused, error) -> {}, null)) {
                db.setForeignKeyConstraintsEnabled(true);
                if (detachedReadOnly) {
                    require("delete".equalsIgnoreCase(scalar(db, "PRAGMA journal_mode=DELETE")),
                            "P7_STAGE_DETACHED_JOURNAL_FAILED");
                } else {
                    require(db.enableWriteAheadLogging(), "P7_STAGE_WAL_FAILED");
                }
                db.rawExecSQL("PRAGMA synchronous=FULL");
                require("1".equals(scalar(db, sql.getString("foreignKeys"))), "P7_STAGE_FOREIGN_KEYS_DISABLED");
                require("0".equals(scalar(db, sql.getString("applicationId")))
                        && "0".equals(scalar(db, sql.getString("version"))), "P7_STAGE_NOT_EMPTY");
                noRows(db, sql.getString("objects"));
                db.beginTransactionNonExclusive();
                try {
                    for (int i = 0; i < migrations.length(); i++) {
                        JSONObject step = migrations.getJSONObject(i);
                        JSONArray ddl = step.getJSONArray("statements");
                        for (int j = 0; j < ddl.length(); j++) db.execSQL(ddl.getString(j));
                        db.execSQL(sql.getString("insertJournal"), new Object[] {
                                step.getInt("version"), step.getString("name"), step.getString("checksum") });
                        db.execSQL(step.getString("setVersion"));
                    }
                    db.execSQL(sql.getString("setApplicationId"));
                    long appliedAt = System.currentTimeMillis();
                    require(appliedAt >= 0L, "P7_BOOTSTRAP_CLOCK_INVALID");
                    for (int i = 0; i < migrations.length(); i++) {
                        db.execSQL(sql.getString("insertTime"), new Object[] { i + 1, appliedAt, "js-wall-clock-utc-ms" });
                    }
                    db.execSQL(sql.getString("insertDataset"), new Object[] { dataset });
                    verifyDatabase(db, plan, catalog, dataset);
                    db.setTransactionSuccessful();
                } finally { db.endTransaction(); }
                cipher = scalar(db, "PRAGMA cipher_version");
                require(!cipher.isEmpty(), "P7_STAGE_CIPHER_MISSING");
                noRows(db, "PRAGMA cipher_integrity_check");
                if (detachedReadOnly) {
                    require("delete".equalsIgnoreCase(scalar(db, "PRAGMA journal_mode")),
                            "P7_STAGE_DETACHED_JOURNAL_FAILED");
                } else {
                    try (Cursor row = db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", new Object[0])) {
                        require(row.moveToFirst() && row.getInt(0) == 0 && row.getInt(1) >= 0
                                && row.getInt(1) == row.getInt(2), "P7_STAGE_CHECKPOINT_FAILED");
                    }
                }
            }
            int readFlags = SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS;
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(dbFile.getPath(), rawKey, null, readFlags, (unused, error) -> {}, null)) {
                verifyDatabase(db, plan, catalog, dataset);
                noRows(db, "PRAGMA cipher_integrity_check");
            }
            File wal = new File(dbFile.getPath() + "-wal");
            File shm = new File(dbFile.getPath() + "-shm");
            File journal = new File(dbFile.getPath() + "-journal");
            if (detachedReadOnly) {
                require(!journal.exists() && !wal.exists() && !shm.exists(), "P7_STAGE_SIDECAR_UNEXPECTED");
            } else {
                require(!journal.exists() && (!wal.exists() || (wal.length() == 0L && wal.delete()))
                        && (!shm.exists() || shm.delete()), "P7_STAGE_SIDECAR_UNEXPECTED");
            }
            KanataDurableTxControl.GenerationRegistration registration = new KanataDurableTxControl.GenerationRegistration(
                    generation, false, "generations/" + generation,
                    KanataDurableTxControl.sha256FileHex(dbFile), KanataDurableTxControl.sha256FileHex(envelope),
                    schemaFingerprint(catalog), "sqlcipher-" + cipher, KEK_DOMAIN, dataset, 1,
                    plan.getInt("tableCount"));
            KanataDurableTxControl.sealGenerationDirectory(stage, registration, NO_FAULTS);
            verifySealedMaterial(stage, registration);
            return new Staged(stage, registration);
        } finally {
            if (dek != null) Arrays.fill(dek, (byte) 0);
            if (rawKey != null) Arrays.fill(rawKey, (byte) 0);
        }
    }

    /** Check exactly the sealed generation before publication; live databases may have sidecars. */
    static void verifySealedMaterial(File root, KanataDurableTxControl.GenerationRegistration registration)
            throws Exception {
        require(registration != null && !registration.absent && !registration.dbSha256Hex.isEmpty()
                && !registration.envelopeSha256Hex.isEmpty(), "P7_STAGE_REGISTRATION_MISSING");
        File db = KanataDurableTxControl.generationDbFile(root, registration.generationId);
        File env = KanataDurableTxControl.generationEnvelopeFile(root, registration.generationId);
        File manifest = KanataDurableTxControl.generationManifestFile(root, registration.generationId);
        for (File file : new File[] { db, env, manifest }) {
            require(Files.readAttributes(file.toPath(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)
                    .isRegularFile(), "P7_STAGE_MATERIAL_NOT_REGULAR");
        }
        for (String suffix : new String[] { "-wal", "-shm", "-journal" }) {
            require(Files.notExists(new File(db.getPath() + suffix).toPath(), LinkOption.NOFOLLOW_LINKS),
                    "P7_STAGE_SIDECAR_UNEXPECTED");
        }
        // The native sealer writes this exact canonical encoding. Never read an unbounded manifest.
        byte[] expected = registration.toJson().toString().getBytes(StandardCharsets.UTF_8);
        try (InputStream input = Files.newInputStream(manifest.toPath())) {
            for (byte b : expected) require(input.read() == (b & 0xff), "P7_STAGE_MANIFEST_MISMATCH");
            require(input.read() == -1, "P7_STAGE_MANIFEST_MISMATCH");
        }
        KanataDurableTxControl.verifyGenerationMaterialsOnDisk(root, registration);
    }

    static JSONObject ordinaryPackagePlan(Context context, Context testAssets) throws Exception {
        KanataP7LegacyMigrationCandidate.requireAppOwnedMigration(context,testAssets);
        byte[] own=readAssetBytes(context,PLAN_ASSET);
        if(!KanataP7NativeChatPlugin.productBuild(context))
            KanataP7BootstrapAssetBinding.requireSame(own,readAssetBytes(testAssets,PLAN_ASSET));
        JSONObject plan = new JSONObject(new String(own, StandardCharsets.UTF_8));
        validatePlan(plan, readAsset(context, CATALOG_ASSET));
        return plan;
    }

    private static JSONObject readAsset(Context context, String name) throws Exception {
        return new JSONObject(new String(readAssetBytes(context, name), StandardCharsets.UTF_8));
    }

    private static byte[] readAssetBytes(Context context, String name) throws Exception {
        try (InputStream in = context.getAssets().open(name); ByteArrayOutputStream content = new ByteArrayOutputStream()) {
            byte[] block = new byte[8192];
            for (int size; (size = in.read(block)) != -1;) {
                require(content.size() + size <= MAX_ASSET_BYTES, "P7_BOOTSTRAP_ASSET_TOO_LARGE");
                content.write(block, 0, size);
            }
            return content.toByteArray();
        }
    }

    private static void validatePlan(JSONObject plan, JSONObject catalog) throws Exception {
        int version = plan.getInt("version");
        require("kanata-p7-bootstrap-v1".equals(plan.getString("format")) && version > 0 && version <= 128
                && version == catalog.getInt("version") && plan.getInt("applicationId") == catalog.getInt("applicationId"),
                "P7_BOOTSTRAP_ASSET_IDENTITY");
        JSONObject sql = plan.getJSONObject("sql");
        for (String role : new String[] {"applicationId", "version", "foreignKeys", "objects", "journal", "times", "foreignKeyCheck"}) {
            requireStatement(catalog, sql.getString(role), "query", "schema", 0);
        }
        requireStatement(catalog, sql.getString("setApplicationId"), "ddl", "schema", 0);
        for (String role : new String[] {"insertJournal", "insertTime"}) {
            requireStatement(catalog, sql.getString(role), "write", "schema", 3);
        }
        requireStatement(catalog, sql.getString("insertDataset"), "write", "business", 1);

        JSONArray migrations = plan.getJSONArray("migrations");
        JSONArray journal = catalog.getJSONArray("journal");
        require(migrations.length() == version && journal.length() == version, "P7_BOOTSTRAP_MIGRATION_COUNT");
        for (int i = 0; i < version; i++) {
            JSONObject step = migrations.getJSONObject(i);
            JSONObject known = journal.getJSONObject(i);
            String name = step.getString("name");
            String checksum = step.getString("checksum");
            require(step.getInt("version") == i + 1 && known.getInt("version") == i + 1
                    && name.equals(known.getString("name")) && checksum.equals(known.getString("checksum")),
                    "P7_BOOTSTRAP_JOURNAL_MISMATCH");
            JSONArray ddl = step.getJSONArray("statements");
            require(ddl.length() > 0 && ddl.length() <= 1024, "P7_BOOTSTRAP_STATEMENT_COUNT");
            for (int j = 0; j < ddl.length(); j++) requireStatement(catalog, ddl.getString(j), "ddl", "schema", 0);
            requireStatement(catalog, step.getString("setVersion"), "ddl", "schema", 0);
        }
        JSONObject expected = catalog.getJSONArray("schemas").getJSONObject(version);
        require(expected.length() > 0 && expected.length() <= 1024, "P7_BOOTSTRAP_SCHEMA_COUNT");
        int tables = 0;
        for (java.util.Iterator<String> keys = expected.keys(); keys.hasNext();) {
            if ("table".equals(expected.getJSONArray(keys.next()).getString(0))) tables++;
        }
        require(tables == plan.getInt("tableCount"), "P7_BOOTSTRAP_TABLE_COUNT");
    }

    private static void requireStatement(JSONObject catalog, String sql, String mode, String phase, int arity) throws Exception {
        JSONObject known = catalog.getJSONObject("statements").getJSONObject(digest(sql));
        require(sql.equals(known.getString("sql")) && mode.equals(known.getString("mode"))
                && phase.equals(known.getString("phase")) && arity == known.getInt("arity"),
                "P7_BOOTSTRAP_UNEXPECTED_STATEMENT");
    }

    private static void verifyDatabase(SQLiteDatabase db, JSONObject plan, JSONObject catalog, String dataset) throws Exception {
        JSONObject sql = plan.getJSONObject("sql");
        int version = plan.getInt("version");
        require(Integer.toString(version).equals(scalar(db, sql.getString("version")))
                && Integer.toString(plan.getInt("applicationId")).equals(scalar(db, sql.getString("applicationId"))),
                "P7_STAGE_SCHEMA_IDENTITY");
        JSONObject expected = catalog.getJSONArray("schemas").getJSONObject(version);
        Set<String> names = new HashSet<>();
        try (Cursor rows = db.rawQuery(sql.getString("objects"), new Object[0])) {
            while (rows.moveToNext()) {
                String name = rows.getString(1);
                JSONArray known = expected.getJSONArray(name);
                String canonical = rows.getString(2).trim().replaceFirst(";$", "");
                require(names.add(name) && known.getString(0).equals(rows.getString(0))
                        && known.getString(1).equals(digest(canonical)), "P7_STAGE_SCHEMA_OBJECT");
            }
        }
        require(names.size() == expected.length(), "P7_STAGE_SCHEMA_OBJECT_COUNT");
        JSONArray known = catalog.getJSONArray("journal");
        try (Cursor rows = db.rawQuery(sql.getString("journal"), new Object[0])) {
            for (int i = 0; i < version; i++) {
                JSONObject record = known.getJSONObject(i);
                require(rows.moveToNext() && rows.getInt(0) == i + 1
                        && record.getString("name").equals(rows.getString(1))
                        && record.getString("checksum").equals(rows.getString(2)), "P7_STAGE_JOURNAL");
            }
            require(!rows.moveToNext(), "P7_STAGE_JOURNAL_EXTRA");
        }
        try (Cursor rows = db.rawQuery(sql.getString("times"), new Object[0])) {
            for (int i = 0; i < version; i++) {
                require(rows.moveToNext() && rows.getInt(0) == i + 1 && rows.getType(1) == Cursor.FIELD_TYPE_INTEGER
                        && rows.getLong(1) >= 0L && "js-wall-clock-utc-ms".equals(rows.getString(2)), "P7_STAGE_TIME_JOURNAL");
            }
            require(!rows.moveToNext(), "P7_STAGE_TIME_EXTRA");
        }
        require(dataset.equals(scalar(db, "SELECT user_id FROM dataset_metadata WHERE singleton=1"))
                && "ok".equals(scalar(db, "PRAGMA integrity_check(1)")), "P7_STAGE_INTEGRITY");
        noRows(db, sql.getString("foreignKeyCheck"));
    }

    private static String scalar(SQLiteDatabase db, String sql) throws Exception {
        try (Cursor rows = db.rawQuery(sql, new Object[0])) {
            require(rows.moveToFirst() && !rows.isNull(0), "P7_STAGE_SCALAR_EMPTY");
            String value = rows.getString(0);
            require(!rows.moveToNext(), "P7_STAGE_SCALAR_EXTRA");
            return value;
        }
    }

    private static void noRows(SQLiteDatabase db, String sql) throws Exception {
        try (Cursor rows = db.rawQuery(sql, new Object[0])) {
            require(!rows.moveToFirst(), "P7_STAGE_VALIDATION_FAILED");
        }
    }

    static String schemaFingerprint(JSONObject catalog) throws Exception {
        MessageDigest hash = MessageDigest.getInstance("SHA-256");
        hash.update("ForMyself/Kanata/CatalogSchema/v1\0".getBytes(StandardCharsets.UTF_8));
        int version = catalog.getInt("version");
        field(hash, Integer.toString(catalog.getInt("applicationId")));
        field(hash, Integer.toString(version));
        JSONObject objects = catalog.getJSONArray("schemas").getJSONObject(version);
        field(hash, Integer.toString(objects.length()));
        Set<String> names = new TreeSet<>();
        objects.keys().forEachRemaining(names::add);
        for (String name : names) {
            JSONArray object = objects.getJSONArray(name);
            field(hash, name);
            field(hash, object.getString(0));
            field(hash, object.getString(1));
        }
        JSONArray journal = catalog.getJSONArray("journal");
        field(hash, Integer.toString(journal.length()));
        for (int i = 0; i < journal.length(); i++) {
            JSONObject row = journal.getJSONObject(i);
            field(hash, Integer.toString(row.getInt("version")));
            field(hash, row.getString("name"));
            field(hash, row.getString("checksum"));
        }
        return hex(hash.digest());
    }

    private static void field(MessageDigest hash, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        hash.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
        hash.update(bytes);
    }

    private static String digest(String value) throws Exception {
        return hex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    private static String hex(byte[] bytes) {
        StringBuilder hex = new StringBuilder(64);
        for (byte b : bytes) {
            hex.append(String.format(Locale.ROOT, "%02x", b & 0xff));
        }
        return hex.toString();
    }

    private static void require(boolean ok, String code) {
        if (!ok) throw new IllegalStateException(code);
    }
}
