package com.yubin.formyself;

import android.content.Context;
import android.database.Cursor;
import android.util.AtomicFile;
import android.util.Base64;

import net.zetetic.database.sqlcipher.SQLiteDatabase;
import net.zetetic.database.sqlcipher.SQLiteStatement;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Isolated androidTest-only fixture bootstrap utility for P7 (.p7qa) instrumentation verification.
 *
 * <p>Scope and honesty boundary:
 * <ul>
 *   <li>Runs strictly inside {@code androidTest} against a test-owned randomized private directory
 *       under {@link Context#getNoBackupFilesDir()}.</li>
 *   <li>Never sets {@code TEST_CONTROL_ROOT_OVERRIDE}, never touches {@code defaultControlRoot},
 *       never enables M2 flags or synthetic registrars, and never claims to exercise
 *       {@link KanataSqlitePlugin} bridge dispatch or production startup.</li>
 *   <li>Uses only the normal APK asset {@code kanata-sqlite-catalog.json}, {@link KanataKeyEnvelope},
 *       SQLCipher, and {@link KanataDurableTxControl} public APIs.</li>
 * </ul>
 */
final class KanataP7IsolatedBootstrap {
    static final long MAX_SAFE_INTEGER = 9007199254740991L;
    static final String KEK_DOMAIN_LABEL = "ForMyself/Kanata/KEK/v1";
    private static final String KEK_DOMAIN_WITH_NUL = KEK_DOMAIN_LABEL + "\0";
    private static final int KEK_ITERATIONS = 600_000;

    private static final int[] SHA256_IV = {
            0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a,
            0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19
    };

    private static final int[] SHA256_K = {
            0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
            0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
            0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
            0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
            0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
            0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
            0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
            0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2
    };

    private KanataP7IsolatedBootstrap() {}

    static final class FixtureSeed {
        final String userId;
        final String worldId;
        final String worldName;
        final String identityId;
        final String identityDisplayName;
        final long timestampMs;

        FixtureSeed(
                String userId,
                String worldId,
                String worldName,
                String identityId,
                String identityDisplayName,
                long timestampMs) {
            this.userId = userId;
            this.worldId = worldId;
            this.worldName = worldName;
            this.identityId = identityId;
            this.identityDisplayName = identityDisplayName;
            this.timestampMs = timestampMs;
        }
    }

    static final class BootstrapResult {
        final KanataDurableTxControl.GenerationRegistration registration;
        final String cipherVersion;
        final int schemaVersion;
        final int applicationId;
        final int schemaObjectCount;
        final int tableCount;

        BootstrapResult(
                KanataDurableTxControl.GenerationRegistration registration,
                String cipherVersion,
                int schemaVersion,
                int applicationId,
                int schemaObjectCount,
                int tableCount) {
            this.registration = registration;
            this.cipherVersion = cipherVersion;
            this.schemaVersion = schemaVersion;
            this.applicationId = applicationId;
            this.schemaObjectCount = schemaObjectCount;
            this.tableCount = tableCount;
        }
    }

    static final class ReadbackSummary {
        final int userVersion;
        final int applicationId;
        final String cipherVersion;
        final String readUserId;
        final String readWorldId;
        final String readWorldName;
        final String readIdentityId;
        final String readIdentityDisplayName;
        final String readParticipantKind;
        final int schemaObjectCount;
        final int journalRowCount;
        final int applicationTimeRowCount;

        ReadbackSummary(
                int userVersion,
                int applicationId,
                String cipherVersion,
                String readUserId,
                String readWorldId,
                String readWorldName,
                String readIdentityId,
                String readIdentityDisplayName,
                String readParticipantKind,
                int schemaObjectCount,
                int journalRowCount,
                int applicationTimeRowCount) {
            this.userVersion = userVersion;
            this.applicationId = applicationId;
            this.cipherVersion = cipherVersion;
            this.readUserId = readUserId;
            this.readWorldId = readWorldId;
            this.readWorldName = readWorldName;
            this.readIdentityId = readIdentityId;
            this.readIdentityDisplayName = readIdentityDisplayName;
            this.readParticipantKind = readParticipantKind;
            this.schemaObjectCount = schemaObjectCount;
            this.journalRowCount = journalRowCount;
            this.applicationTimeRowCount = applicationTimeRowCount;
        }
    }

    static final class MigrationStep {
        final int version;
        final String name;
        final String checksum;
        final List<String> tableDdl;
        final List<String> indexDdl;
        final List<String> triggerDdl;
        final String setVersionSql;

        MigrationStep(
                int version,
                String name,
                String checksum,
                List<String> tableDdl,
                List<String> indexDdl,
                List<String> triggerDdl,
                String setVersionSql) {
            this.version = version;
            this.name = name;
            this.checksum = checksum;
            this.tableDdl = Collections.unmodifiableList(tableDdl);
            this.indexDdl = Collections.unmodifiableList(indexDdl);
            this.triggerDdl = Collections.unmodifiableList(triggerDdl);
            this.setVersionSql = setVersionSql;
        }
    }

    static final class StatementSpec {
        final String digest;
        final String mode;
        final String phase;
        final String sql;
        final int arity;

        StatementSpec(String digest, String mode, String phase, String sql, int arity) {
            this.digest = digest;
            this.mode = mode;
            this.phase = phase;
            this.sql = sql;
            this.arity = arity;
        }
    }

    static final class NormalCatalog {
        final JSONObject rawJson;
        final int applicationId;
        final int version;
        final Map<String, StatementSpec> statements;
        final List<MigrationStep> migrationSteps;
        final Map<String, String[]> targetSchemaObjects;
        final int tableCount;
        final String setApplicationIdSql;
        final StatementSpec insertJournalStmt;
        final StatementSpec insertTimeStmt;
        final StatementSpec queryVersionStmt;
        final StatementSpec queryAppIdStmt;
        final StatementSpec queryObjectsStmt;
        final StatementSpec queryJournalStmt;
        final StatementSpec queryTimesStmt;
        final StatementSpec queryForeignKeyCheckStmt;
        final List<String> legacyAuditChecks;
        final List<String> legacyRegistryChecks;
        final StatementSpec insertDatasetStmt;
        final StatementSpec selectDatasetStmt;
        final StatementSpec insertWorldStmt;
        final StatementSpec selectWorldStmt;
        final StatementSpec insertIdentityStmt;
        final StatementSpec selectIdentityStmt;
        final StatementSpec selectParticipantStmt;

        private NormalCatalog(
                JSONObject rawJson,
                int applicationId,
                int version,
                Map<String, StatementSpec> statements,
                List<MigrationStep> migrationSteps,
                Map<String, String[]> targetSchemaObjects,
                int tableCount,
                String setApplicationIdSql,
                StatementSpec insertJournalStmt,
                StatementSpec insertTimeStmt,
                StatementSpec queryVersionStmt,
                StatementSpec queryAppIdStmt,
                StatementSpec queryObjectsStmt,
                StatementSpec queryJournalStmt,
                StatementSpec queryTimesStmt,
                StatementSpec queryForeignKeyCheckStmt,
                List<String> legacyAuditChecks,
                List<String> legacyRegistryChecks,
                StatementSpec insertDatasetStmt,
                StatementSpec selectDatasetStmt,
                StatementSpec insertWorldStmt,
                StatementSpec selectWorldStmt,
                StatementSpec insertIdentityStmt,
                StatementSpec selectIdentityStmt,
                StatementSpec selectParticipantStmt) {
            this.rawJson = rawJson;
            this.applicationId = applicationId;
            this.version = version;
            this.statements = statements;
            this.migrationSteps = migrationSteps;
            this.targetSchemaObjects = targetSchemaObjects;
            this.tableCount = tableCount;
            this.setApplicationIdSql = setApplicationIdSql;
            this.insertJournalStmt = insertJournalStmt;
            this.insertTimeStmt = insertTimeStmt;
            this.queryVersionStmt = queryVersionStmt;
            this.queryAppIdStmt = queryAppIdStmt;
            this.queryObjectsStmt = queryObjectsStmt;
            this.queryJournalStmt = queryJournalStmt;
            this.queryTimesStmt = queryTimesStmt;
            this.queryForeignKeyCheckStmt = queryForeignKeyCheckStmt;
            this.legacyAuditChecks = legacyAuditChecks;
            this.legacyRegistryChecks = legacyRegistryChecks;
            this.insertDatasetStmt = insertDatasetStmt;
            this.selectDatasetStmt = selectDatasetStmt;
            this.insertWorldStmt = insertWorldStmt;
            this.selectWorldStmt = selectWorldStmt;
            this.insertIdentityStmt = insertIdentityStmt;
            this.selectIdentityStmt = selectIdentityStmt;
            this.selectParticipantStmt = selectParticipantStmt;
        }

        static NormalCatalog loadFromAssets(Context context) throws Exception {
            byte[] bytes;
            try (InputStream stream = context.getAssets().open("kanata-sqlite-catalog.json");
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = stream.read(buf)) != -1) {
                    out.write(buf, 0, n);
                }
                bytes = out.toByteArray();
            }
            JSONObject json = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
            int applicationId = json.getInt("applicationId");
            int version = json.getInt("version");
            if (version < 3) {
                throw new IllegalStateException("Expected normal schema version >= 3, got " + version);
            }

            JSONObject rawStatements = json.getJSONObject("statements");
            Map<String, StatementSpec> statements = new LinkedHashMap<>();
            Iterator<String> stKeys = rawStatements.keys();
            while (stKeys.hasNext()) {
                String id = stKeys.next();
                JSONObject obj = rawStatements.getJSONObject(id);
                String mode = obj.getString("mode");
                String phase = obj.getString("phase");
                String sql = obj.getString("sql");
                int arity = obj.getInt("arity");
                String computed = sha256Hex(sql.getBytes(StandardCharsets.UTF_8));
                if (!id.equals(computed)) {
                    throw new IllegalStateException("Catalog statement digest mismatch for key=" + id);
                }
                statements.put(id, new StatementSpec(id, mode, phase, sql, arity));
            }

            JSONArray schemas = json.getJSONArray("schemas");
            JSONArray journal = json.getJSONArray("journal");
            if (schemas.length() != version + 1) {
                throw new IllegalStateException("Catalog schemas length mismatch: " + schemas.length());
            }
            if (journal.length() != version) {
                throw new IllegalStateException("Catalog journal length mismatch: " + journal.length());
            }
            if (schemas.getJSONObject(0).length() != 0) {
                throw new IllegalStateException("Expected empty schema at version 0");
            }

            String setAppIdSql = requireSchemaDdlByText(statements, "PRAGMA application_id = " + applicationId).sql;

            List<MigrationStep> steps = new ArrayList<>(version);
            for (int v = 1; v <= version; v++) {
                JSONObject prevSchema = schemas.getJSONObject(v - 1);
                JSONObject currSchema = schemas.getJSONObject(v);

                Iterator<String> prevIt = prevSchema.keys();
                while (prevIt.hasNext()) {
                    String objName = prevIt.next();
                    JSONArray prevPair = prevSchema.getJSONArray(objName);
                    JSONArray currPair = currSchema.optJSONArray(objName);
                    if (currPair == null
                            || !prevPair.getString(0).equals(currPair.getString(0))
                            || !prevPair.getString(1).equals(currPair.getString(1))) {
                        throw new IllegalStateException(
                                "Non-monotonic schema object across version " + (v - 1) + "->" + v + ": " + objName);
                    }
                }

                TreeMap<String, String> newTables = new TreeMap<>();
                TreeMap<String, String> newIndexes = new TreeMap<>();
                TreeMap<String, String> newTriggers = new TreeMap<>();
                Iterator<String> currIt = currSchema.keys();
                while (currIt.hasNext()) {
                    String objName = currIt.next();
                    if (prevSchema.has(objName)) continue;
                    JSONArray pair = currSchema.getJSONArray(objName);
                    String objType = pair.getString(0);
                    String digest = pair.getString(1);
                    StatementSpec ddl = statements.get(digest);
                    if (ddl == null || !"ddl".equals(ddl.mode) || !"schema".equals(ddl.phase) || ddl.arity != 0) {
                        throw new IllegalStateException("Missing or invalid schema DDL for " + objName + " (" + digest + ")");
                    }
                    if ("table".equals(objType)) {
                        newTables.put(objName, ddl.sql);
                    } else if ("index".equals(objType)) {
                        newIndexes.put(objName, ddl.sql);
                    } else if ("trigger".equals(objType)) {
                        newTriggers.put(objName, ddl.sql);
                    } else {
                        throw new IllegalStateException("Unsupported schema object type: " + objType);
                    }
                }

                JSONObject jEntry = journal.getJSONObject(v - 1);
                if (jEntry.getInt("version") != v) {
                    throw new IllegalStateException("Journal version mismatch at index " + (v - 1));
                }
                String jName = jEntry.getString("name");
                String jChecksum = jEntry.getString("checksum");
                if (jName.isEmpty() || !jChecksum.matches("[a-f0-9]{64}")) {
                    throw new IllegalStateException("Invalid journal metadata at version " + v);
                }
                String setVerSql = requireSchemaDdlByText(statements, "PRAGMA user_version = " + v).sql;

                steps.add(new MigrationStep(
                        v,
                        jName,
                        jChecksum,
                        new ArrayList<>(newTables.values()),
                        new ArrayList<>(newIndexes.values()),
                        new ArrayList<>(newTriggers.values()),
                        setVerSql));
            }

            TreeMap<String, String[]> targetObjects = new TreeMap<>();
            JSONObject targetRaw = schemas.getJSONObject(version);
            int tableCount = 0;
            Iterator<String> targetIt = targetRaw.keys();
            while (targetIt.hasNext()) {
                String objName = targetIt.next();
                JSONArray pair = targetRaw.getJSONArray(objName);
                String objType = pair.getString(0);
                String objDigest = pair.getString(1);
                if ("table".equals(objType)) tableCount++;
                targetObjects.put(objName, new String[] { objType, objDigest });
            }

            StatementSpec insertJournal = findUniqueStatement(statements, "write", "schema", 3,
                    sql -> sql.startsWith("INSERT INTO schema_migrations("));
            StatementSpec insertTime = findUniqueStatement(statements, "write", "schema", 3,
                    sql -> sql.startsWith("INSERT INTO schema_migration_applications("));

            StatementSpec queryVersion = requireSchemaQueryByText(statements, "PRAGMA user_version");
            StatementSpec queryAppId = requireSchemaQueryByText(statements, "PRAGMA application_id");
            StatementSpec queryObjects = findUniqueStatement(statements, "query", "schema", 0,
                    sql -> sql.contains("FROM sqlite_schema"));
            StatementSpec queryJournal = findUniqueStatement(statements, "query", "schema", 0,
                    sql -> sql.contains("FROM schema_migrations"));
            StatementSpec queryTimes = findUniqueStatement(statements, "query", "schema", 0,
                    sql -> sql.contains("FROM schema_migration_applications"));
            StatementSpec queryFkCheck = requireSchemaQueryByText(statements, "SELECT * FROM pragma_foreign_key_check LIMIT 1");

            List<String> auditChecks = toStringList(json.getJSONArray("legacyAuditChecks"));
            List<String> registryChecks = toStringList(json.getJSONArray("legacyRegistryChecks"));
            for (String checkSql : auditChecks) {
                requireSchemaQueryByText(statements, checkSql);
            }
            for (String checkSql : registryChecks) {
                requireSchemaQueryByText(statements, checkSql);
            }

            StatementSpec insertDataset = findUniqueStatement(statements, "write", "business", 1,
                    sql -> sql.startsWith("INSERT INTO dataset_metadata("));
            StatementSpec selectDataset = findUniqueStatement(statements, "query", "business", 0,
                    sql -> sql.contains("FROM dataset_metadata") && sql.contains("singleton=1"));
            StatementSpec insertWorld = findUniqueStatement(statements, "write", "business", 14,
                    sql -> sql.startsWith("INSERT INTO worlds("));
            StatementSpec selectWorld = findUniqueStatement(statements, "query", "business", 1,
                    sql -> sql.contains(",identity_id,extensions_json FROM worlds WHERE id=?"));
            StatementSpec insertIdentity = findUniqueStatement(statements, "write", "business", 7,
                    sql -> sql.startsWith("INSERT INTO world_identities("));
            StatementSpec selectIdentity = findUniqueStatement(statements, "query", "business", 2,
                    sql -> sql.contains("FROM world_identities WHERE world_id=? AND id=?"));
            StatementSpec selectParticipant = findUniqueStatement(statements, "query", "business", 2,
                    sql -> sql.contains("FROM participants WHERE world_id=? AND id=?"));

            return new NormalCatalog(
                    json,
                    applicationId,
                    version,
                    Collections.unmodifiableMap(statements),
                    Collections.unmodifiableList(steps),
                    Collections.unmodifiableMap(targetObjects),
                    tableCount,
                    setAppIdSql,
                    insertJournal,
                    insertTime,
                    queryVersion,
                    queryAppId,
                    queryObjects,
                    queryJournal,
                    queryTimes,
                    queryFkCheck,
                    auditChecks,
                    registryChecks,
                    insertDataset,
                    selectDataset,
                    insertWorld,
                    selectWorld,
                    insertIdentity,
                    selectIdentity,
                    selectParticipant);
        }

        String computeSchemaFingerprintHex() throws Exception {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update("ForMyself/Kanata/CatalogSchema/v1\0".getBytes(StandardCharsets.UTF_8));
            updateLengthPrefixed(md, Integer.toString(applicationId));
            updateLengthPrefixed(md, Integer.toString(version));
            updateLengthPrefixed(md, Integer.toString(targetSchemaObjects.size()));
            for (Map.Entry<String, String[]> entry : targetSchemaObjects.entrySet()) {
                updateLengthPrefixed(md, entry.getKey());
                updateLengthPrefixed(md, entry.getValue()[0]);
                updateLengthPrefixed(md, entry.getValue()[1]);
            }
            updateLengthPrefixed(md, Integer.toString(migrationSteps.size()));
            for (MigrationStep step : migrationSteps) {
                updateLengthPrefixed(md, Integer.toString(step.version));
                updateLengthPrefixed(md, step.name);
                updateLengthPrefixed(md, step.checksum);
            }
            return toHex(md.digest());
        }
    }

    static BootstrapResult bootstrapSealedGeneration(
            Context context,
            File controlRoot,
            String generationId,
            byte[] perRunSecret,
            NormalCatalog catalog,
            FixtureSeed seed) throws Exception {
        if (perRunSecret == null || perRunSecret.length < 16) {
            throw new IllegalArgumentException("Per-run synthetic secret must be >= 16 bytes");
        }
        System.loadLibrary("sqlcipher");

        File genDir = KanataDurableTxControl.generationDir(controlRoot, generationId);
        if (genDir.exists()) {
            throw new IllegalStateException("Generation directory must be initially clean: " + genDir);
        }
        if (!genDir.mkdirs()) {
            throw new IOException("Failed to create generation directory: " + genDir);
        }

        File dbFile = KanataDurableTxControl.generationDbFile(controlRoot, generationId);
        File envFile = KanataDurableTxControl.generationEnvelopeFile(controlRoot, generationId);
        JSONObject header = KanataKeyEnvelope.newHeader();
        byte[] kek = deriveLocalKek(perRunSecret, header.getString("salt"));
        byte[] dek = null;
        byte[] rawKey = null;
        try {
            dek = KanataKeyEnvelope.create(new AtomicFile(envFile), header, kek);
            rawKey = KanataKeyEnvelope.rawSqlCipherKey(dek);

            String cipherVersion;
            String readDatasetUserId;

            int flags = SQLiteDatabase.OPEN_READWRITE
                    | SQLiteDatabase.CREATE_IF_NECESSARY
                    | SQLiteDatabase.NO_LOCALIZED_COLLATORS;
            SQLiteDatabase db = SQLiteDatabase.openDatabase(
                    dbFile.getPath(), rawKey, null, flags, (d, error) -> {}, null);
            try {
                db.setForeignKeyConstraintsEnabled(true);
                if (!db.enableWriteAheadLogging()) {
                    throw new IllegalStateException("Failed to enable WAL on SQLCipher DB");
                }
                db.rawExecSQL("PRAGMA temp_store=MEMORY");
                db.rawExecSQL("PRAGMA synchronous=FULL");
                db.rawExecSQL("PRAGMA cache_size=-2048");
                db.rawExecSQL("PRAGMA wal_autocheckpoint=1000");
                db.rawExecSQL("PRAGMA busy_timeout=5000");

                if (scalarLong(db, catalog.queryVersionStmt.sql) != 0L) {
                    throw new IllegalStateException("Fresh DB user_version must start at 0");
                }
                if (scalarLong(db, catalog.queryAppIdStmt.sql) != 0L) {
                    throw new IllegalStateException("Fresh DB application_id must start at 0");
                }
                try (Cursor c = db.rawQuery(catalog.queryObjectsStmt.sql, new Object[0])) {
                    if (c.moveToFirst()) {
                        throw new IllegalStateException("Fresh DB sqlite_schema must be empty");
                    }
                }

                db.beginTransactionNonExclusive();
                try {
                    db.execSQL(catalog.setApplicationIdSql);
                    for (MigrationStep step : catalog.migrationSteps) {
                        for (String sql : step.tableDdl) {
                            db.execSQL(sql);
                        }
                        for (String sql : step.indexDdl) {
                            db.execSQL(sql);
                        }
                        for (String sql : step.triggerDdl) {
                            db.execSQL(sql);
                        }
                        executeUpdateCount(db, catalog.insertJournalStmt.sql,
                                new Object[] { step.version, step.name, step.checksum }, 1);
                        db.execSQL(step.setVersionSql);
                    }
                    for (MigrationStep step : catalog.migrationSteps) {
                        executeUpdateCount(db, catalog.insertTimeStmt.sql,
                                new Object[] { step.version, seed.timestampMs, "js-wall-clock-utc-ms" }, 1);
                    }

                    // Minimal fixture data exclusively via official catalog business statements.
                    executeUpdateCount(db, catalog.insertDatasetStmt.sql,
                            new Object[] { seed.userId }, 1);
                    executeUpdateCount(db, catalog.insertWorldStmt.sql,
                            buildWorldInsertParams(catalog.insertWorldStmt.sql, seed), 1);
                    executeUpdateCount(db, catalog.insertIdentityStmt.sql,
                            buildIdentityInsertParams(catalog.insertIdentityStmt.sql, seed), 1);

                    verifySchemaAndIntegrity(db, catalog);
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }

                readDatasetUserId = scalarString(db, catalog.selectDatasetStmt.sql);
                if (!seed.userId.equals(readDatasetUserId)) {
                    throw new IllegalStateException("Dataset user_id mismatch before seal");
                }

                cipherVersion = scalarString(db, "PRAGMA cipher_version");
                if (cipherVersion.isEmpty()) {
                    throw new IllegalStateException("Missing SQLCipher PRAGMA cipher_version");
                }

                try (Cursor wc = db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", new Object[0])) {
                    if (!wc.moveToFirst()
                            || wc.getInt(0) != 0
                            || wc.getInt(1) < 0
                            || wc.getInt(2) != wc.getInt(1)) {
                        throw new IllegalStateException("PRAGMA wal_checkpoint(TRUNCATE) did not complete");
                    }
                }
            } finally {
                db.close();
            }

            cleanupTruncatedSidecars(dbFile);

            String dbSha = KanataDurableTxControl.sha256FileHex(dbFile);
            String envSha = KanataDurableTxControl.sha256FileHex(envFile);
            String schemaFp = catalog.computeSchemaFingerprintHex();

            KanataDurableTxControl.GenerationRegistration reg = new KanataDurableTxControl.GenerationRegistration(
                    generationId,
                    false,
                    "generations/" + generationId,
                    dbSha,
                    envSha,
                    schemaFp,
                    "sqlcipher-" + cipherVersion,
                    KEK_DOMAIN_LABEL,
                    readDatasetUserId,
                    3L,
                    catalog.tableCount);

            KanataDurableTxControl.sealGenerationDirectory(
                    controlRoot, reg, KanataDurableTxControl.FaultInjector.NONE);

            return new BootstrapResult(
                    reg,
                    cipherVersion,
                    catalog.version,
                    catalog.applicationId,
                    catalog.targetSchemaObjects.size(),
                    catalog.tableCount);
        } finally {
            Arrays.fill(kek, (byte) 0);
            if (dek != null) Arrays.fill(dek, (byte) 0);
            if (rawKey != null) Arrays.fill(rawKey, (byte) 0);
        }
    }

    static ReadbackSummary verifyGenerationReadback(
            File controlRoot,
            String generationId,
            byte[] perRunSecret,
            NormalCatalog catalog,
            FixtureSeed expectedSeed) throws Exception {
        System.loadLibrary("sqlcipher");
        File dbFile = KanataDurableTxControl.generationDbFile(controlRoot, generationId);
        File envFile = KanataDurableTxControl.generationEnvelopeFile(controlRoot, generationId);
        File manifestFile = KanataDurableTxControl.generationManifestFile(controlRoot, generationId);
        if (!dbFile.isFile() || !envFile.isFile() || !manifestFile.isFile()) {
            throw new IllegalStateException("Missing sealed generation artifacts for " + generationId);
        }
        if (new File(envFile.getPath() + ".bak").exists()
                || new File(envFile.getPath() + ".new").exists()) {
            throw new IllegalStateException("Unexpected AtomicFile sidecar beside envelope.json");
        }

        JSONObject envHeader = KanataKeyEnvelope.readHeader(new AtomicFile(envFile));
        byte[] kek = deriveLocalKek(perRunSecret, envHeader.getString("salt"));
        byte[] dek = null;
        byte[] rawKey = null;
        try {
            dek = KanataKeyEnvelope.unwrap(kek, envHeader);
            rawKey = KanataKeyEnvelope.rawSqlCipherKey(dek);

            SQLiteDatabase db = SQLiteDatabase.openDatabase(
                    dbFile.getPath(),
                    rawKey,
                    null,
                    SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                    (d, error) -> {},
                    null);
            try {
                db.setForeignKeyConstraintsEnabled(true);
                int userVersion = (int) scalarLong(db, catalog.queryVersionStmt.sql);
                int appId = (int) scalarLong(db, catalog.queryAppIdStmt.sql);
                String cipherVersion = scalarString(db, "PRAGMA cipher_version");

                int[] counts = verifySchemaAndIntegrity(db, catalog);

                String readUserId = scalarString(db, catalog.selectDatasetStmt.sql);
                String readWorldId;
                String readWorldName;
                try (Cursor wc = db.rawQuery(catalog.selectWorldStmt.sql, new String[] { expectedSeed.worldId })) {
                    if (!wc.moveToFirst()) {
                        throw new IllegalStateException("Seeded world row missing on readback");
                    }
                    readWorldId = wc.getString(wc.getColumnIndexOrThrow("id"));
                    readWorldName = wc.getString(wc.getColumnIndexOrThrow("name"));
                    if (wc.moveToNext()) {
                        throw new IllegalStateException("Duplicate world row found on readback");
                    }
                }
                String readIdentityId;
                String readIdentityDisplayName;
                try (Cursor ic = db.rawQuery(
                        catalog.selectIdentityStmt.sql,
                        new String[] { expectedSeed.worldId, expectedSeed.identityId })) {
                    if (!ic.moveToFirst()) {
                        throw new IllegalStateException("Seeded world_identity row missing on readback");
                    }
                    readIdentityId = ic.getString(ic.getColumnIndexOrThrow("id"));
                    readIdentityDisplayName = ic.getString(ic.getColumnIndexOrThrow("display_name"));
                    if (ic.moveToNext()) {
                        throw new IllegalStateException("Duplicate world_identity row found on readback");
                    }
                }
                String readParticipantKind;
                try (Cursor pc = db.rawQuery(
                        catalog.selectParticipantStmt.sql,
                        new String[] { expectedSeed.worldId, expectedSeed.identityId })) {
                    if (!pc.moveToFirst()) {
                        throw new IllegalStateException("Trigger-created participant row missing on readback");
                    }
                    readParticipantKind = pc.getString(0);
                    if (pc.moveToNext()) {
                        throw new IllegalStateException("Duplicate participant row found on readback");
                    }
                }

                return new ReadbackSummary(
                        userVersion,
                        appId,
                        cipherVersion,
                        readUserId,
                        readWorldId,
                        readWorldName,
                        readIdentityId,
                        readIdentityDisplayName,
                        readParticipantKind,
                        counts[0],
                        counts[1],
                        counts[2]);
            } finally {
                db.close();
            }
        } finally {
            Arrays.fill(kek, (byte) 0);
            if (dek != null) Arrays.fill(dek, (byte) 0);
            if (rawKey != null) Arrays.fill(rawKey, (byte) 0);
        }
    }

    private static int[] verifySchemaAndIntegrity(SQLiteDatabase db, NormalCatalog catalog) throws Exception {
        int actualVersion = (int) scalarLong(db, catalog.queryVersionStmt.sql);
        if (actualVersion != catalog.version) {
            throw new IllegalStateException("Unexpected user_version=" + actualVersion);
        }
        int actualAppId = (int) scalarLong(db, catalog.queryAppIdStmt.sql);
        if (actualAppId != catalog.applicationId) {
            throw new IllegalStateException("Unexpected application_id=" + actualAppId);
        }

        int objectCount = 0;
        try (Cursor rows = db.rawQuery(catalog.queryObjectsStmt.sql, new Object[0])) {
            while (rows.moveToNext()) {
                objectCount++;
                String type = rows.getString(0);
                String name = rows.getString(1);
                String sql = rows.getString(2);
                String[] expected = catalog.targetSchemaObjects.get(name);
                if (expected == null || sql == null || !expected[0].equals(type)) {
                    throw new IllegalStateException("Schema object mismatch: " + name);
                }
                String canonical = sql.trim().replaceFirst(";$", "");
                String digest = sha256Hex(canonical.getBytes(StandardCharsets.UTF_8));
                if (!expected[1].equals(digest)) {
                    throw new IllegalStateException("Schema object SQL digest mismatch: " + name);
                }
            }
        }
        if (objectCount != catalog.targetSchemaObjects.size()) {
            throw new IllegalStateException("Schema object count mismatch: " + objectCount);
        }

        int journalCount = 0;
        try (Cursor rows = db.rawQuery(catalog.queryJournalStmt.sql, new Object[0])) {
            for (MigrationStep step : catalog.migrationSteps) {
                if (!rows.moveToNext()
                        || rows.getInt(0) != step.version
                        || !step.name.equals(rows.getString(1))
                        || !step.checksum.equals(rows.getString(2))) {
                    throw new IllegalStateException("schema_migrations mismatch at v=" + step.version);
                }
                journalCount++;
            }
            if (rows.moveToNext()) {
                throw new IllegalStateException("Extra rows in schema_migrations");
            }
        }

        int timeCount = 0;
        try (Cursor rows = db.rawQuery(catalog.queryTimesStmt.sql, new Object[0])) {
            for (MigrationStep step : catalog.migrationSteps) {
                if (!rows.moveToNext() || rows.getInt(0) != step.version) {
                    throw new IllegalStateException("schema_migration_applications mismatch at v=" + step.version);
                }
                String source = rows.getString(2);
                if (!"js-wall-clock-utc-ms".equals(source)
                        || rows.getType(1) != Cursor.FIELD_TYPE_INTEGER
                        || rows.getLong(1) < 0L
                        || rows.getLong(1) > MAX_SAFE_INTEGER) {
                    throw new IllegalStateException("Invalid schema_migration_applications row at v=" + step.version);
                }
                timeCount++;
            }
            if (rows.moveToNext()) {
                throw new IllegalStateException("Extra rows in schema_migration_applications");
            }
        }

        assertNoRows(db, "PRAGMA cipher_integrity_check", "cipher_integrity_check failed");
        assertNoRows(db, catalog.queryForeignKeyCheckStmt.sql, "pragma_foreign_key_check failed");
        String ic = scalarString(db, "PRAGMA integrity_check(1)");
        if (!"ok".equals(ic)) {
            throw new IllegalStateException("PRAGMA integrity_check(1) returned: " + ic);
        }
        for (String auditSql : catalog.legacyAuditChecks) {
            assertNoRows(db, auditSql, "legacyAuditCheck returned rows");
        }
        for (String regSql : catalog.legacyRegistryChecks) {
            assertNoRows(db, regSql, "legacyRegistryCheck returned rows");
        }

        return new int[] { objectCount, journalCount, timeCount };
    }

    private static Object[] buildWorldInsertParams(String sql, FixtureSeed seed) {
        List<String> cols = parseInsertColumns(sql, "worlds");
        Object[] params = new Object[cols.size()];
        for (int i = 0; i < cols.size(); i++) {
            switch (cols.get(i)) {
                case "id": params[i] = seed.worldId; break;
                case "name": params[i] = seed.worldName; break;
                case "rules": params[i] = ""; break;
                case "revision": params[i] = 1L; break;
                case "time_zone": params[i] = "UTC"; break;
                case "created_at": params[i] = seed.timestampMs; break;
                case "last_simulated_at": params[i] = seed.timestampMs; break;
                case "autonomy_enabled": params[i] = 0L; break;
                case "proactive_enabled": params[i] = 0L; break;
                case "notifications_enabled": params[i] = 0L; break;
                case "default_chat_mode": params[i] = "daily"; break;
                case "archived": params[i] = 0L; break;
                case "identity_id": params[i] = seed.identityId; break;
                case "extensions_json": params[i] = "{}"; break;
                default: throw new IllegalStateException("Unexpected column in worlds INSERT: " + cols.get(i));
            }
        }
        return params;
    }

    private static Object[] buildIdentityInsertParams(String sql, FixtureSeed seed) {
        List<String> cols = parseInsertColumns(sql, "world_identities");
        Object[] params = new Object[cols.size()];
        for (int i = 0; i < cols.size(); i++) {
            switch (cols.get(i)) {
                case "world_id": params[i] = seed.worldId; break;
                case "id": params[i] = seed.identityId; break;
                case "user_id": params[i] = seed.userId; break;
                case "display_name": params[i] = seed.identityDisplayName; break;
                case "background": params[i] = ""; break;
                case "revision": params[i] = 1L; break;
                case "extensions_json": params[i] = "{}"; break;
                default: throw new IllegalStateException("Unexpected column in world_identities INSERT: " + cols.get(i));
            }
        }
        return params;
    }

    private static List<String> parseInsertColumns(String sql, String expectedTable) {
        String prefix = "INSERT INTO " + expectedTable + "(";
        if (!sql.startsWith(prefix)) {
            throw new IllegalStateException("Expected SQL starting with " + prefix);
        }
        int close = sql.indexOf(')', prefix.length());
        if (close <= prefix.length()) {
            throw new IllegalStateException("Malformed INSERT column list: " + sql);
        }
        String[] parts = sql.substring(prefix.length(), close).split(",");
        List<String> cols = new ArrayList<>(parts.length);
        for (String part : parts) {
            cols.add(part.trim());
        }
        return cols;
    }

    private static void executeUpdateCount(SQLiteDatabase db, String sql, Object[] args, int expectedCount) {
        try (SQLiteStatement stmt = db.compileStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                Object value = args[i];
                if (value == null) {
                    stmt.bindNull(i + 1);
                } else if (value instanceof String) {
                    stmt.bindString(i + 1, (String) value);
                } else if (value instanceof Integer || value instanceof Long) {
                    stmt.bindLong(i + 1, ((Number) value).longValue());
                } else {
                    stmt.bindDouble(i + 1, ((Number) value).doubleValue());
                }
            }
            int affected = stmt.executeUpdateDelete();
            if (affected != expectedCount) {
                throw new IllegalStateException("Expected affectedRows=" + expectedCount + ", got " + affected);
            }
        }
    }

    private static void cleanupTruncatedSidecars(File dbFile) throws IOException {
        File wal = new File(dbFile.getPath() + "-wal");
        if (wal.exists()) {
            if (wal.length() != 0L) {
                throw new IOException("Non-empty WAL sidecar left after TRUNCATE checkpoint");
            }
            if (!wal.delete()) {
                throw new IOException("Failed to delete empty WAL sidecar");
            }
        }
        File shm = new File(dbFile.getPath() + "-shm");
        if (shm.exists() && !shm.delete()) {
            throw new IOException("Failed to delete SHM sidecar");
        }
    }

    private static long scalarLong(SQLiteDatabase db, String sql) {
        try (Cursor c = db.rawQuery(sql, new Object[0])) {
            if (!c.moveToFirst()) {
                throw new IllegalStateException("Expected scalar row for: " + sql);
            }
            return c.getLong(0);
        }
    }

    private static String scalarString(SQLiteDatabase db, String sql) {
        try (Cursor c = db.rawQuery(sql, new Object[0])) {
            if (!c.moveToFirst()) {
                throw new IllegalStateException("Expected scalar row for: " + sql);
            }
            String value = c.getString(0);
            return value == null ? "" : value;
        }
    }

    private static void assertNoRows(SQLiteDatabase db, String sql, String message) {
        try (Cursor c = db.rawQuery(sql, new Object[0])) {
            if (c.moveToFirst()) {
                throw new IllegalStateException(message);
            }
        }
    }

    static byte[] deriveLocalKek(byte[] secretBytes, String base64Salt16) throws Exception {
        if (secretBytes == null || secretBytes.length == 0) {
            throw new IllegalArgumentException("Empty secret");
        }
        byte[] salt16 = Base64.decode(base64Salt16, Base64.NO_WRAP);
        if (salt16.length != 16 || !Base64.encodeToString(salt16, Base64.NO_WRAP).equals(base64Salt16)) {
            throw new IllegalArgumentException("Invalid envelope salt16");
        }
        byte[] domain = KEK_DOMAIN_WITH_NUL.getBytes(StandardCharsets.UTF_8);
        byte[] domainSalt = new byte[domain.length + salt16.length];
        try {
            System.arraycopy(domain, 0, domainSalt, 0, domain.length);
            System.arraycopy(salt16, 0, domainSalt, domain.length, salt16.length);
            return pbkdf2HmacSha256(secretBytes, domainSalt, KEK_ITERATIONS, 32);
        } finally {
            Arrays.fill(domainSalt, (byte) 0);
        }
    }

    /** Zero-allocation-in-loop PBKDF2-HMAC-SHA256 avoiding Scudo heap churn at 600k iterations. */
    static byte[] pbkdf2HmacSha256(byte[] passwordBytes, byte[] salt, int iterations, int keyLen) throws Exception {
        if (passwordBytes == null || passwordBytes.length == 0 || salt == null || iterations <= 0 || keyLen <= 0) {
            throw new IllegalArgumentException("Invalid PBKDF2 arguments");
        }
        byte[] keyBlock = new byte[64];
        byte[] padBlock = new byte[64];
        int[] ipadMid = new int[8];
        int[] opadMid = new int[8];
        int[] state = new int[8];
        int[] w = new int[64];
        int[] u = new int[8];
        int[] t = new int[8];
        byte[] out = new byte[keyLen];
        try {
            if (passwordBytes.length > 64) {
                byte[] hashed = MessageDigest.getInstance("SHA-256").digest(passwordBytes);
                System.arraycopy(hashed, 0, keyBlock, 0, hashed.length);
                Arrays.fill(hashed, (byte) 0);
            } else {
                System.arraycopy(passwordBytes, 0, keyBlock, 0, passwordBytes.length);
            }
            for (int i = 0; i < 64; i++) padBlock[i] = (byte) (keyBlock[i] ^ 0x36);
            System.arraycopy(SHA256_IV, 0, ipadMid, 0, 8);
            sha256BlockFromBytes(ipadMid, padBlock, w);

            for (int i = 0; i < 64; i++) padBlock[i] = (byte) (keyBlock[i] ^ 0x5c);
            System.arraycopy(SHA256_IV, 0, opadMid, 0, 8);
            sha256BlockFromBytes(opadMid, padBlock, w);

            Mac mac = Mac.getInstance("HmacSHA256");
            SecretKeySpec keySpec = new SecretKeySpec(passwordBytes, "HmacSHA256");
            mac.init(keySpec);

            int blocks = (keyLen + 31) / 32;
            byte[] blockCounter = new byte[4];
            for (int block = 1; block <= blocks; block++) {
                blockCounter[0] = (byte) (block >>> 24);
                blockCounter[1] = (byte) (block >>> 16);
                blockCounter[2] = (byte) (block >>> 8);
                blockCounter[3] = (byte) block;
                mac.update(salt);
                byte[] u1 = mac.doFinal(blockCounter);
                try {
                    for (int i = 0; i < 8; i++) {
                        int p = i << 2;
                        int word = ((u1[p] & 0xff) << 24)
                                | ((u1[p + 1] & 0xff) << 16)
                                | ((u1[p + 2] & 0xff) << 8)
                                | (u1[p + 3] & 0xff);
                        u[i] = word;
                        t[i] = word;
                    }
                } finally {
                    Arrays.fill(u1, (byte) 0);
                }

                for (int iter = 2; iter <= iterations; iter++) {
                    System.arraycopy(ipadMid, 0, state, 0, 8);
                    System.arraycopy(u, 0, w, 0, 8);
                    w[8] = 0x80000000;
                    Arrays.fill(w, 9, 15, 0);
                    w[15] = 768;
                    sha256Compress(state, w);

                    System.arraycopy(opadMid, 0, u, 0, 8);
                    System.arraycopy(state, 0, w, 0, 8);
                    w[8] = 0x80000000;
                    Arrays.fill(w, 9, 15, 0);
                    w[15] = 768;
                    sha256Compress(u, w);

                    for (int k = 0; k < 8; k++) {
                        t[k] ^= u[k];
                    }
                }

                int outOff = (block - 1) * 32;
                int copyLen = Math.min(32, keyLen - outOff);
                for (int i = 0; i < copyLen; i++) {
                    int word = t[i >>> 2];
                    out[outOff + i] = (byte) (word >>> (24 - ((i & 3) << 3)));
                }
            }
            return out;
        } finally {
            Arrays.fill(keyBlock, (byte) 0);
            Arrays.fill(padBlock, (byte) 0);
            Arrays.fill(ipadMid, 0);
            Arrays.fill(opadMid, 0);
            Arrays.fill(state, 0);
            Arrays.fill(w, 0);
            Arrays.fill(u, 0);
            Arrays.fill(t, 0);
        }
    }

    static byte[] pbkdf2ReferenceViaMac(byte[] passwordBytes, byte[] salt, int iterations, int keyLen) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(passwordBytes, "HmacSHA256"));
        int blocks = (keyLen + 31) / 32;
        byte[] out = new byte[keyLen];
        byte[] counter = new byte[4];
        for (int block = 1; block <= blocks; block++) {
            counter[0] = (byte) (block >>> 24);
            counter[1] = (byte) (block >>> 16);
            counter[2] = (byte) (block >>> 8);
            counter[3] = (byte) block;
            mac.update(salt);
            byte[] u = mac.doFinal(counter);
            byte[] t = Arrays.copyOf(u, u.length);
            for (int iter = 2; iter <= iterations; iter++) {
                u = mac.doFinal(u);
                for (int i = 0; i < t.length; i++) {
                    t[i] ^= u[i];
                }
            }
            int outOff = (block - 1) * 32;
            System.arraycopy(t, 0, out, outOff, Math.min(32, keyLen - outOff));
        }
        return out;
    }

    private static void sha256BlockFromBytes(int[] state, byte[] block, int[] w) {
        for (int i = 0; i < 16; i++) {
            int p = i << 2;
            w[i] = ((block[p] & 0xff) << 24)
                    | ((block[p + 1] & 0xff) << 16)
                    | ((block[p + 2] & 0xff) << 8)
                    | (block[p + 3] & 0xff);
        }
        sha256Compress(state, w);
    }

    private static void sha256Compress(int[] state, int[] w) {
        for (int t = 16; t < 64; t++) {
            int s0 = Integer.rotateRight(w[t - 15], 7)
                    ^ Integer.rotateRight(w[t - 15], 18)
                    ^ (w[t - 15] >>> 3);
            int s1 = Integer.rotateRight(w[t - 2], 17)
                    ^ Integer.rotateRight(w[t - 2], 19)
                    ^ (w[t - 2] >>> 10);
            w[t] = w[t - 16] + s0 + w[t - 7] + s1;
        }
        int a = state[0], b = state[1], c = state[2], d = state[3];
        int e = state[4], f = state[5], g = state[6], h = state[7];
        for (int t = 0; t < 64; t++) {
            int s1 = Integer.rotateRight(e, 6) ^ Integer.rotateRight(e, 11) ^ Integer.rotateRight(e, 25);
            int ch = (e & f) ^ ((~e) & g);
            int temp1 = h + s1 + ch + SHA256_K[t] + w[t];
            int s0 = Integer.rotateRight(a, 2) ^ Integer.rotateRight(a, 13) ^ Integer.rotateRight(a, 22);
            int maj = (a & b) ^ (a & c) ^ (b & c);
            int temp2 = s0 + maj;
            h = g;
            g = f;
            f = e;
            e = d + temp1;
            d = c;
            c = b;
            b = a;
            a = temp1 + temp2;
        }
        state[0] += a;
        state[1] += b;
        state[2] += c;
        state[3] += d;
        state[4] += e;
        state[5] += f;
        state[6] += g;
        state[7] += h;
    }

    private interface SqlPredicate {
        boolean test(String sql);
    }

    private static StatementSpec requireSchemaDdlByText(
            Map<String, StatementSpec> statements, String sql) throws Exception {
        String digest = sha256Hex(sql.getBytes(StandardCharsets.UTF_8));
        StatementSpec spec = statements.get(digest);
        if (spec == null || !"ddl".equals(spec.mode) || !"schema".equals(spec.phase) || !sql.equals(spec.sql)) {
            throw new IllegalStateException("Missing official schema DDL in catalog: " + sql);
        }
        return spec;
    }

    private static StatementSpec requireSchemaQueryByText(
            Map<String, StatementSpec> statements, String sql) throws Exception {
        String digest = sha256Hex(sql.getBytes(StandardCharsets.UTF_8));
        StatementSpec spec = statements.get(digest);
        if (spec == null || !"query".equals(spec.mode) || !"schema".equals(spec.phase) || !sql.equals(spec.sql)) {
            throw new IllegalStateException("Missing official schema query in catalog: " + sql);
        }
        return spec;
    }

    private static StatementSpec findUniqueStatement(
            Map<String, StatementSpec> statements,
            String mode,
            String phase,
            int arity,
            SqlPredicate predicate) {
        StatementSpec match = null;
        for (StatementSpec spec : statements.values()) {
            if (mode.equals(spec.mode)
                    && phase.equals(spec.phase)
                    && spec.arity == arity
                    && predicate.test(spec.sql)) {
                if (match != null) {
                    throw new IllegalStateException("Ambiguous catalog statement match for " + spec.sql);
                }
                match = spec;
            }
        }
        if (match == null) {
            throw new IllegalStateException("Required official statement missing (" + mode + "/" + phase + "/arity=" + arity + ")");
        }
        return match;
    }

    private static List<String> toStringList(JSONArray arr) throws Exception {
        List<String> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            out.add(arr.getString(i));
        }
        return Collections.unmodifiableList(out);
    }

    private static void updateLengthPrefixed(MessageDigest md, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        md.update(new byte[] {
                (byte) (bytes.length >>> 24),
                (byte) (bytes.length >>> 16),
                (byte) (bytes.length >>> 8),
                (byte) bytes.length
        });
        md.update(bytes);
    }

    static String sha256Hex(byte[] bytes) throws Exception {
        return toHex(MessageDigest.getInstance("SHA-256").digest(bytes));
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
