package com.yubin.formyself;

import android.content.Context;
import android.util.AtomicFile;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.UUID;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Isolated P7 (.p7qa) instrumentation fixture bootstrap proof.
 *
 * <p>Important classification boundary:
 * This test exercises real SQLCipher + {@link KanataKeyEnvelope} + normal
 * {@code kanata-sqlite-catalog.json} + {@link KanataDurableTxControl#sealGenerationDirectory}
 * + {@link KanataDurableTxControl#initializeControlRoot} + {@link KanataDurableTxControl#probe}
 * inside a test-owned randomized private directory under {@link Context#getNoBackupFilesDir()}.
 * It is strictly an isolated {@code androidTest} fixture bootstrap proof — NOT a production
 * initialization path, NOT a live {@link KanataSqlitePlugin} product route, and NOT a P7 PASS.
 */
@RunWith(AndroidJUnit4.class)
public final class KanataP7AuthoritativeBootstrapTest {
    private static final String P7_EXACT_PACKAGE = "com.yubin.formyself.p7qa";
    private static final byte[] SQLITE_PLAINTEXT_MAGIC =
            "SQLite format 3\0".getBytes(StandardCharsets.US_ASCII);

    private final SecureRandom rng = new SecureRandom();
    private Context ctx;
    private File defaultRoot;
    private boolean defaultRootExistedBefore;
    private File testRoot;
    private File controlRoot;
    private String suffix;
    private String hmacAlias;
    private String aeadAlias;

    @Before
    public void setUp() throws Exception {
        ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();

        // Exact P7 debug synthetic package & policy invariants (no M2 flags, no overrides).
        assertTrue("P7 isolated proof requires DEBUG build", BuildConfig.DEBUG);
        assertTrue("P7 isolated proof requires KANATA_P7_SYNTHETIC=true", BuildConfig.KANATA_P7_SYNTHETIC);
        assertFalse("P7 isolated proof forbids KANATA_M2_SYNTHETIC", BuildConfig.KANATA_M2_SYNTHETIC);
        assertEquals("BuildConfig.APPLICATION_ID must match exact P7 package",
                P7_EXACT_PACKAGE, BuildConfig.APPLICATION_ID);
        assertEquals("Target context package must match exact P7 package",
                P7_EXACT_PACKAGE, ctx.getPackageName());
        assertTrue(KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(
                BuildConfig.DEBUG,
                BuildConfig.KANATA_P7_SYNTHETIC,
                BuildConfig.KANATA_M2_SYNTHETIC,
                ctx.getPackageName()));
        assertFalse(KanataSqliteActivationPolicy.isM2Activated(
                BuildConfig.KANATA_M2_SYNTHETIC, ctx.getPackageName()));
        assertFalse("Fresh P7 package must not admit access without authoritative storage",
                KanataSqlitePlugin.isP7AuthoritativeBridgeReady(ctx));

        defaultRoot = KanataDurableTxControl.defaultControlRoot(ctx);
        assertEquals("effectiveControlRoot must equal defaultControlRoot without overrides",
                defaultRoot.getCanonicalPath(),
                KanataDurableTxControl.effectiveControlRoot(ctx).getCanonicalPath());
        defaultRootExistedBefore = defaultRoot.exists();

        suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        File noBackupDir = ctx.getNoBackupFilesDir();
        assertNotNull(noBackupDir);
        testRoot = new File(noBackupDir, "p7qa-fixture-" + suffix);
        controlRoot = new File(testRoot, "tx-control");

        // Require initially clean test-owned private root distinct from defaultControlRoot and external storage.
        assertFalse("Randomized testRoot must not pre-exist", testRoot.exists());
        assertFalse("Randomized controlRoot must not pre-exist", controlRoot.exists());
        String noBackupCanon = noBackupDir.getCanonicalPath();
        String controlCanon = controlRoot.getCanonicalPath();
        String defaultCanon = defaultRoot.getCanonicalPath();
        assertTrue("Test controlRoot must reside in target app no_backup sandbox",
                controlCanon.startsWith(noBackupCanon + File.separator));
        assertNotEquals("Test controlRoot must never equal defaultControlRoot",
                defaultCanon, controlCanon);
        assertFalse("Test controlRoot must never nest under defaultControlRoot",
                controlCanon.startsWith(defaultCanon + File.separator));

        File extFiles = ctx.getExternalFilesDir(null);
        if (extFiles != null) {
            assertFalse("Test controlRoot must never reside in external storage",
                    controlCanon.startsWith(extFiles.getCanonicalPath() + File.separator));
        }

        hmacAlias = ctx.getPackageName() + ".p7qa.fixture.hmac." + suffix;
        aeadAlias = ctx.getPackageName() + ".p7qa.fixture.aead." + suffix;
    }

    @After
    public void tearDown() {
        deleteKeystoreAliasQuiet(hmacAlias);
        deleteKeystoreAliasQuiet(aeadAlias);
        deleteRecursiveQuiet(testRoot);
    }

    @Test
    public void p7BootRefusesUnresolvedPreferenceSlotsWithoutModifyingThem() throws Exception {
        assertTrue(testRoot.mkdirs());
        File preferences = new File(testRoot, "CapacitorStorage.xml");
        KanataSqlitePlugin.verifyRecoveryPreferenceInventory(preferences, true);
        var path = preferences.toPath();
        byte[] primaryOnly = ("<map><string name='my_master_password_verifier_v1'>fixture</string>"
                + "<string name='my_password_vault_encrypted'>fixture</string></map>")
                .getBytes(StandardCharsets.UTF_8);
        java.nio.file.Files.write(path, primaryOnly);
        KanataSqlitePlugin.verifyRecoveryPreferenceInventory(preferences, true);
        File backup = new File(testRoot, "CapacitorStorage.xml.bak");
        var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        assertFalse(KanataDurableTxControl.observeExistingUnderControlLock(
                ctx, controlRoot, keys, state -> true, false));
        assertFalse("Read-only observation cannot create a root", controlRoot.exists());

        var worker = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            java.util.concurrent.Future<Boolean> observation;
            try (var lock = KanataDurableTxControl.acquireControlLock(controlRoot)) {
                java.nio.file.Files.write(backup.toPath(), primaryOnly);
                var started = new java.util.concurrent.CountDownLatch(1);
                observation = worker.submit(() -> {
                    started.countDown();
                    return KanataDurableTxControl.observeExistingUnderControlLock(ctx, controlRoot, keys, state -> {
                        KanataSqlitePlugin.verifyRecoveryPreferenceInventory(preferences, true);
                        return true;
                    }, false);
                });
                assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS));
                org.junit.Assert.assertThrows(java.util.concurrent.TimeoutException.class,
                        () -> observation.get(150, java.util.concurrent.TimeUnit.MILLISECONDS));
                assertTrue(backup.delete());
            }
            assertTrue(observation.get(5, java.util.concurrent.TimeUnit.SECONDS));
            java.nio.file.Files.write(backup.toPath(), primaryOnly);
            org.junit.Assert.assertThrows(Exception.class, () ->
                    KanataDurableTxControl.observeExistingUnderControlLock(ctx, controlRoot, keys, state -> {
                        KanataSqlitePlugin.verifyRecoveryPreferenceInventory(preferences, true);
                        return true;
                    }, false));
            assertArrayEquals(primaryOnly, java.nio.file.Files.readAllBytes(backup.toPath()));
            assertTrue(backup.delete());
        } finally {
            worker.shutdownNow();
        }
        for (String key : new String[] { "my_kanata_recovery_encrypted_v1", "my_master_password_rotation_tx_v1",
                "my_master_password_verifier_target_v1", "my_password_vault_encrypted_target_v1",
                "my_password_vault_categories_encrypted_target_v1" }) {
            // Empty still means present; a partial write cannot reopen P7 or fall through to legacy.
            byte[] pending = ("<map><string name='" + key + "'></string></map>").getBytes(StandardCharsets.UTF_8);
            java.nio.file.Files.write(path, pending);
            org.junit.Assert.assertThrows(Exception.class,
                    () -> KanataSqlitePlugin.verifyRecoveryPreferenceInventory(preferences, true));
            if (!"my_kanata_recovery_encrypted_v1".equals(key)) {
                KanataSqlitePlugin.verifyRecoveryPreferenceInventory(preferences, false);
            }
            assertArrayEquals(pending, java.nio.file.Files.readAllBytes(path));
        }
    }

    @Test
    public void p7_01_isolatedFixtureBootstrapInitializeAndProbe() throws Exception {
        // Verify fast zero-alloc PBKDF2-HMAC-SHA256 matches JCA Mac reference on a small iteration vector.
        byte[] vecSecret = new byte[32];
        byte[] vecSalt = new byte[16];
        rng.nextBytes(vecSecret);
        rng.nextBytes(vecSalt);
        try {
            assertArrayEquals(
                    KanataP7IsolatedBootstrap.pbkdf2ReferenceViaMac(vecSecret, vecSalt, 3, 32),
                    KanataP7IsolatedBootstrap.pbkdf2HmacSha256(vecSecret, vecSalt, 3, 32));
        } finally {
            Arrays.fill(vecSecret, (byte) 0);
            Arrays.fill(vecSalt, (byte) 0);
        }

        // Initial probe on clean test-owned controlRoot must report UNINITIALIZED & non-blocked.
        KanataDurableTxControl.AuthoritativeState initialProbe = KanataDurableTxControl.probe(
                ctx,
                controlRoot,
                KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                KanataDurableTxControl.FaultInjector.NONE);
        assertFalse("Clean test controlRoot must start uninitialized", initialProbe.initialized);
        assertFalse("Clean test controlRoot must not be blocked", initialProbe.blocked);
        assertEquals("UNINITIALIZED", initialProbe.recoveryAction);
        assertTrue("Legacy inventory must be clean in isolated sandbox",
                initialProbe.legacyInventory != null && initialProbe.legacyInventory.clean);
        assertFalse("Control root directory must not be created by read-only initial probe",
                controlRoot.exists());

        KanataP7IsolatedBootstrap.NormalCatalog catalog =
                KanataP7IsolatedBootstrap.NormalCatalog.loadFromAssets(ctx);
        assertTrue(catalog.version >= 5);
        assertTrue(catalog.tableCount > 0);

        byte[] perRunSecret = new byte[32];
        byte[] wrongPerRunSecret = new byte[32];
        rng.nextBytes(perRunSecret);
        rng.nextBytes(wrongPerRunSecret);
        if (Arrays.equals(perRunSecret, wrongPerRunSecret)) {
            wrongPerRunSecret[0] ^= 0x01;
        }

        String generationId = "gen-p7-boot-" + suffix;
        KanataP7IsolatedBootstrap.FixtureSeed seed = new KanataP7IsolatedBootstrap.FixtureSeed(
                "p7-user-" + suffix,
                "p7-world-" + suffix,
                "P7 Synthetic World",
                "p7-ident-" + suffix,
                "P7 Synthetic Identity",
                1734192000000L);

        try {
            KanataP7IsolatedBootstrap.BootstrapResult boot =
                    KanataP7IsolatedBootstrap.bootstrapSealedGeneration(
                            ctx, controlRoot, generationId, perRunSecret, catalog, seed);

            // Verify kanata.db on disk is encrypted SQLCipher, never plaintext SQLite.
            File dbFile = KanataDurableTxControl.generationDbFile(controlRoot, generationId);
            byte[] headerBytes = readPrefix(dbFile, SQLITE_PLAINTEXT_MAGIC.length);
            assertFalse("SQLCipher database must not start with plaintext SQLite header",
                    Arrays.equals(SQLITE_PLAINTEXT_MAGIC, headerBytes));

            // Initialize test-owned control root via public KanataDurableTxControl API.
            KanataDurableTxControl.AuthoritativeState initState =
                    KanataDurableTxControl.initializeControlRoot(
                            ctx,
                            controlRoot,
                            hmacAlias,
                            aeadAlias,
                            boot.registration.generationId,
                            boot.registration,
                            KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                            KanataDurableTxControl.FaultInjector.NONE);
            assertTrue(initState.initialized);
            assertFalse(initState.blocked);
            assertEquals("READY", initState.recoveryAction);

            // Subsequent public probe must authenticate installation, head, record, and active generation.
            KanataDurableTxControl.AuthoritativeState probed = KanataDurableTxControl.probe(
                    ctx,
                    controlRoot,
                    KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                    KanataDurableTxControl.FaultInjector.NONE);
            assertTrue(probed.initialized);
            assertFalse(probed.blocked);
            assertEquals("READY", probed.recoveryAction);
            assertEquals("FINALIZED", probed.reasonCode);
            assertNotNull(probed.installation);
            assertEquals(P7_EXACT_PACKAGE, probed.installation.packageName);
            assertEquals(hmacAlias, probed.installation.hmacKeyAlias);
            assertEquals(aeadAlias, probed.installation.aeadKeyAlias);
            assertNotNull(probed.headRecord);
            assertEquals(KanataDurableTxControl.STATE_FINALIZED, probed.headRecord.state);
            assertEquals(0L, probed.headRecord.sequence);
            assertEquals(generationId, probed.headRecord.activeGenerationId);
            assertNotNull(probed.headRecord.previousGeneration);

            KanataDurableTxControl.GenerationRegistration authGen = probed.headRecord.previousGeneration;
            assertEquals(boot.registration.generationId, authGen.generationId);
            assertEquals(boot.registration.dbSha256Hex, authGen.dbSha256Hex);
            assertEquals(boot.registration.envelopeSha256Hex, authGen.envelopeSha256Hex);
            assertEquals(boot.registration.schemaFingerprint, authGen.schemaFingerprint);
            assertEquals(boot.registration.cipherProfile, authGen.cipherProfile);
            assertEquals(boot.registration.kekBindingDomain, authGen.kekBindingDomain);
            assertEquals(seed.userId, authGen.datasetIdentity);
            assertEquals(3L, authGen.totalBusinessRows);
            assertEquals(boot.tableCount, authGen.tableCount);

            JSONObject probedJson = probed.toJson();
            assertEquals(generationId, probedJson.getString("activeGenerationId"));
            assertEquals("READY", probedJson.getString("recoveryAction"));

            KanataDurableTxControl.verifyGenerationMaterialsOnDisk(controlRoot, authGen);
            KanataDurableTxControl.assertOrdinaryWriteAllowed(
                    ctx,
                    controlRoot,
                    KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                    KanataDurableTxControl.FaultInjector.NONE);

            // Contract check only: verify policy evaluates AUTHORITATIVE on probed metadata while
            // bridge dispatch remains closed (does NOT claim KanataSqlitePlugin product routing).
            File authGenDir = KanataDurableTxControl.generationDir(
                    controlRoot, probed.headRecord.activeGenerationId);
            boolean routeFilesPresent =
                    new File(authGenDir, "kanata.db").isFile()
                            && new File(authGenDir, "envelope.json").isFile()
                            && !new File(authGenDir, "envelope.json.bak").exists()
                            && !new File(authGenDir, "envelope.json.new").exists();
            assertTrue(routeFilesPresent);
            KanataSqliteActivationPolicy.StorageTargetDecision policyDecision =
                    KanataSqliteActivationPolicy.evaluateStorageTarget(
                            true,
                            false,
                            probed.initialized,
                            probed.blocked,
                            probed.recoveryAction,
                            true,
                            probed.headRecord.state,
                            probed.headRecord.activeGenerationId,
                            routeFilesPresent);
            assertEquals(KanataSqliteActivationPolicy.StorageTargetKind.AUTHORITATIVE,
                    policyDecision.kind);

            // Verify manifest on disk matches authority head metadata.
            File manifestFile = KanataDurableTxControl.generationManifestFile(
                    controlRoot, probed.headRecord.activeGenerationId);
            JSONObject manifestJson = new JSONObject(
                    new String(readAllBounded(manifestFile, 64 * 1024), StandardCharsets.UTF_8));
            KanataDurableTxControl.GenerationRegistration manifestReg =
                    KanataDurableTxControl.GenerationRegistration.fromJson(manifestJson);
            assertNotNull(manifestReg);
            assertEquals(authGen.generationId, manifestReg.generationId);
            assertEquals(authGen.dbSha256Hex, manifestReg.dbSha256Hex);
            assertEquals(authGen.envelopeSha256Hex, manifestReg.envelopeSha256Hex);
            assertEquals(authGen.schemaFingerprint, manifestReg.schemaFingerprint);
            assertEquals(authGen.datasetIdentity, manifestReg.datasetIdentity);

            // Negative check: wrong per-run secret must be rejected by envelope unwrap.
            File envFile = KanataDurableTxControl.generationEnvelopeFile(
                    controlRoot, probed.headRecord.activeGenerationId);
            JSONObject envHeader = KanataKeyEnvelope.readHeader(new AtomicFile(envFile));
            byte[] wrongKek = KanataP7IsolatedBootstrap.deriveLocalKek(
                    wrongPerRunSecret, envHeader.getString("salt"));
            byte[] leakedDek = null;
            try {
                leakedDek = KanataKeyEnvelope.unwrap(wrongKek, envHeader);
                fail("Wrong per-run secret must fail envelope unwrap");
            } catch (Exception expected) {
                // Expected AEADBadTagException
            } finally {
                Arrays.fill(wrongKek, (byte) 0);
                if (leakedDek != null) Arrays.fill(leakedDek, (byte) 0);
            }

            // Positive independent readback using activeGenerationId resolved from authority probe.
            KanataP7IsolatedBootstrap.ReadbackSummary readback =
                    KanataP7IsolatedBootstrap.verifyGenerationReadback(
                            controlRoot,
                            probed.headRecord.activeGenerationId,
                            perRunSecret,
                            catalog,
                            seed);
            assertEquals(boot.schemaVersion, readback.userVersion);
            assertEquals(boot.applicationId, readback.applicationId);
            assertEquals(boot.cipherVersion, readback.cipherVersion);
            assertEquals(boot.schemaObjectCount, readback.schemaObjectCount);
            assertEquals(boot.schemaVersion, readback.journalRowCount);
            assertEquals(boot.schemaVersion, readback.applicationTimeRowCount);
            assertEquals(seed.userId, readback.readUserId);
            assertEquals(seed.worldId, readback.readWorldId);
            assertEquals(seed.worldName, readback.readWorldName);
            assertEquals(seed.identityId, readback.readIdentityId);
            assertEquals(seed.identityDisplayName, readback.readIdentityDisplayName);
            assertEquals("user", readback.readParticipantKind);

            // Confirm defaultControlRoot was never modified or initialized by this isolated proof.
            assertEquals("defaultControlRoot existence must not change",
                    defaultRootExistedBefore, defaultRoot.exists());
            assertEquals(defaultRoot.getCanonicalPath(),
                    KanataDurableTxControl.effectiveControlRoot(ctx).getCanonicalPath());
        } finally {
            Arrays.fill(perRunSecret, (byte) 0);
            Arrays.fill(wrongPerRunSecret, (byte) 0);
        }
    }

    private static byte[] readPrefix(File file, int count) throws Exception {
        byte[] buf = new byte[count];
        try (FileInputStream fis = new FileInputStream(file)) {
            int offset = 0;
            while (offset < count) {
                int n = fis.read(buf, offset, count - offset);
                if (n == -1) break;
                offset += n;
            }
            return offset == count ? buf : Arrays.copyOf(buf, offset);
        }
    }

    private static byte[] readAllBounded(File file, int maxBytes) throws Exception {
        try (FileInputStream fis = new FileInputStream(file);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) != -1) {
                if (out.size() + n > maxBytes) {
                    throw new IllegalStateException("File exceeds read ceiling: " + file.getName());
                }
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static void deleteKeystoreAliasQuiet(String alias) {
        if (alias == null) return;
        try {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            if (ks.containsAlias(alias)) {
                ks.deleteEntry(alias);
            }
        } catch (Exception ignored) {
        }
    }

    private static void deleteRecursiveQuiet(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) {
                deleteRecursiveQuiet(c);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
