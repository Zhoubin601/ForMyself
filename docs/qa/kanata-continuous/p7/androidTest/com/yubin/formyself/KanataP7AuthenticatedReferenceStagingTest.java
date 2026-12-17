package com.yubin.formyself;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Comparator;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.*;

/** Reference engine validation, present only in the isolated P7 test APK. No app install API or plugin. */
@RunWith(AndroidJUnit4.class)
public final class KanataP7AuthenticatedReferenceStagingTest {
    private Context fixtureContext;
    private Path temp;
    private Path authority;
    private byte[] dek;
    private byte[] rawKey;

    @Before public void preparePrivateFixture() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var app = instrumentation.getTargetContext();
        fixtureContext = instrumentation.getContext();
        assertEquals("com.yubin.formyself.p7qa.test", fixtureContext.getPackageName());
        assertTrue(KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(
                BuildConfig.DEBUG, BuildConfig.KANATA_P7_SYNTHETIC, BuildConfig.KANATA_M2_SYNTHETIC, app.getPackageName()));
        authority = KanataDurableTxControl.defaultControlRoot(app).toPath();
        assertFalse(Files.exists(authority, LinkOption.NOFOLLOW_LINKS));
        temp = Files.createTempDirectory(app.getCacheDir().toPath(), "p7-reference-stage-");
        System.loadLibrary("sqlcipher");
        dek = new byte[32];
        new SecureRandom().nextBytes(dek);
        rawKey = KanataKeyEnvelope.rawSqlCipherKey(dek);
    }

    @After public void settleFixture() throws Exception {
        if (rawKey != null) Arrays.fill(rawKey, (byte) 0);
        if (dek != null) Arrays.fill(dek, (byte) 0);
        if (temp != null) {
            try (var walk = Files.walk(temp)) {
                for (Path child : walk.sorted(Comparator.reverseOrder()).toArray(Path[]::new)) Files.delete(child);
            }
        }
        if (authority != null) assertFalse(Files.exists(authority, LinkOption.NOFOLLOW_LINKS));
    }

    @Test public void authenticatedPackageReopensDisposableSqlCipherDatabase() throws Exception {
        verifyAuthenticatedInstallWithoutHeadRemainsFenced();
        var meta = metadata();
        byte[] input = fixture(meta);
        var staged = stage(input, meta);
        var file = staged.stagingDbFile;
        assertEquals(temp.resolve("stage").toFile().getCanonicalFile(), file.getCanonicalFile().getParentFile());
        assertEquals(50, staged.footerVerifiers.size());
        assertEquals(meta.getString("transcriptHex"), staged.transcriptHex);
        assertTrue(staged.datasetIdentity.matches("kds-[0-9a-f]{16}"));
        assertEquals(1L, staged.worldCount);
        assertEquals(2L, staged.messageCount);
        assertRestoredRows(file, rawKey);
        staged.destroyStaging();
        assertFalse(file.exists());
    }

    private void verifyAuthenticatedInstallWithoutHeadRemainsFenced() throws Exception {
        Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File root = Files.createDirectory(temp.resolve("enrollment-before-head")).toFile();
        String suffix = java.util.UUID.randomUUID().toString().replace("-", "");
        String hmac = "p7-qa-enroll-fault-hmac-" + suffix;
        String aead = "p7-qa-enroll-fault-aead-" + suffix;
        var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        var faults = new KanataDurableTxControl.FaultInjector() {
            @Override public void beforeRename(String label) throws IOException {
                if ("head".equals(label)) throw new IOException("P7_QA_INTERRUPT_BEFORE_HEAD");
            }
        };
        try {
            assertThrows(KanataDurableTxControl.TxControlException.class, () ->
                    KanataDurableTxControl.initializeControlRoot(app, root, hmac, aead, "", null, keys, faults));
            var blocked = KanataDurableTxControl.probe(app, root, keys, KanataDurableTxControl.FaultInjector.NONE);
            assertTrue(blocked.blocked);
            assertNotNull(blocked.installation);
            assertNull(blocked.headRecord);
            assertEquals("TX_CONTROL_HEAD_MISSING", blocked.reasonCode);
            assertThrows(KanataDurableTxControl.TxControlException.class, () ->
                    KanataDurableTxControl.assertOrdinaryWriteAllowed(app, root, keys,
                            KanataDurableTxControl.FaultInjector.NONE));
        } finally {
            deleteFixtureAliases(hmac, aead);
        }
    }

    @Test public void referenceRestoreReconcilesLostInstallReceiptAndReopens() throws Exception {
        var meta = metadata();
        var staged = stage(fixture(meta), meta);
        File installDir = Files.createDirectory(temp.resolve("disposable-installed")).toFile();
        File target = new File(installDir, "isolated.db");
        assertFalse(target.exists());
        assertFalse(Files.exists(authority, LinkOption.NOFOLLOW_LINKS));
        String task = "p7-reference-install";
        var lostReceipt = new KanataM6StagingRestoreEngine.ApplyHooks() {
            @Override public void afterApplyRenameBeforeJournalUpdate(File activeDb, File pending)
                    throws Exception {
                assertEquals(target.getCanonicalFile(), activeDb.getCanonicalFile());
                assertTrue(pending.isFile());
                throw new IOException("p7-synthetic-lost-install-receipt");
            }
        };
        var unconfirmed = assertThrows(KanataM6PortableCrypto.PortableException.class,
                () -> KanataM6StagingRestoreEngine.applyVerifiedGeneration(staged.stagingDbFile,
                        staged.stagingSha256Hex, false, target, rawKey, task, new AtomicBoolean(), lostReceipt));
        assertEquals("DURABILITY_UNCONFIRMED", unconfirmed.code);

        var pending = KanataM6StagingRestoreEngine.inspectUnconfirmedTasks(installDir);
        assertEquals(1, pending.size());
        var rechecked = KanataM6StagingRestoreEngine.reverifyUnconfirmedTask(task, installDir);
        assertTrue(rechecked.resolved);
        assertEquals("CONFIRMED_COMMIT", rechecked.outcome);
        assertTrue(KanataM6StagingRestoreEngine.inspectUnconfirmedTasks(installDir).isEmpty());

        assertTrue(staged.stagingDbFile.isFile());
        KanataM6StagingRestoreEngine.applyVerifiedGeneration(staged.stagingDbFile,
                staged.stagingSha256Hex, false, target, rawKey, task, new AtomicBoolean(), null);
        assertEquals(staged.stagingSha256Hex, KanataM6SchemeCExporter.computeFileSha256Hex(target));
        staged.destroyStaging();
        assertFalse(staged.stagingDbFile.exists());
        assertRestoredRows(target, rawKey);
        assertFalse(Files.exists(authority, LinkOption.NOFOLLOW_LINKS));
    }

    @Test public void isolatedAuthoritySelectsVerifiedBackupOrRetainsPrevious() throws Exception {
        var app = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var meta = metadata();
        var prepared = stage(fixture(meta), meta);
        try {
            proveIsolatedRestoreDirection(app, prepared, true, null, false);
            proveIsolatedRestoreDirection(app, prepared, false, null, false);
        } finally {
            prepared.destroyStaging();
        }
        assertFalse(Files.exists(authority, LinkOption.NOFOLLOW_LINKS));
    }

    // Only the test makes decisions on independently keyed, private cache control roots.
    // No live installation, process-wide writer admission, product API or bridge is involved.
    private void proveIsolatedRestoreDirection(Context app,
            KanataM6StagingRestoreEngine.PreparedStagingArtifact prepared, boolean chooseTarget, Path cold,
            boolean stopBeforeDecision) throws Exception {
        var verified = new KanataP7RestoreStageReview.VerifiedArtifact(
                prepared.stagingSha256Hex, Files.size(prepared.stagingDbFile.toPath()));
        runDetachedRestoreDirection(app, temp, authority, dek, rawKey, prepared, verified,
                () -> {
                    if (Files.exists(authority, LinkOption.NOFOLLOW_LINKS)) {
                        throw new IOException("P7_ISOLATED_RESTORE_OWNER_LOST");
                    }
                }, chooseTarget, cold, stopBeforeDecision);
    }

    private static void runDetachedRestoreDirection(Context app, Path isolatedBase, Path authority,
            byte[] dek, byte[] rawKey, KanataM6StagingRestoreEngine.PreparedStagingArtifact prepared,
            KanataP7RestoreStageReview.VerifiedArtifact verified,
            KanataP7BoundedDocumentInput.OwnerGuard actualOwner,
            boolean chooseTarget, Path cold, boolean stopBeforeDecision) throws Exception {
        assertFalse(stopBeforeDecision && (cold == null || chooseTarget));
        actualOwner.assertCurrent();
        var source = prepared.stagingDbFile.toPath();
        assertTrue(Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS));
        assertTrue(source.toRealPath().startsWith(isolatedBase.toRealPath()));
        assertEquals(verified.sha256(), prepared.stagingSha256Hex);
        assertEquals(verified.bytes(), Files.size(source));
        String suffix = java.util.UUID.randomUUID().toString().replace("-", "");
        var root = Files.createDirectory((cold == null ? isolatedBase : cold).resolve("p7-isolated-switch-" + suffix)).toFile();
        assertFalse(root.getCanonicalFile().toPath().startsWith(authority.toFile().getCanonicalFile().toPath()));
        var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        var faults = KanataDurableTxControl.FaultInjector.NONE;
        String hmac = "p7-qa-restore-hmac-" + suffix;
        String aead = "p7-qa-restore-aead-" + suffix;
        byte[] priorSecret = fixtureSecret("previous", suffix, cold != null);
        byte[] targetKek = fixtureSecret("target", suffix, cold != null);
        boolean retainedForCold = false;
        try {
            var catalog = KanataP7IsolatedBootstrap.NormalCatalog.loadFromAssets(app);
            var seed = new KanataP7IsolatedBootstrap.FixtureSeed("p7-prior-" + suffix, "world-" + suffix,
                    "Previous fixture world", "identity-" + suffix, "Previous fixture identity", 1734192000000L);
            var prior = KanataP7IsolatedBootstrap.bootstrapSealedGeneration(app, root,
                    "gen-old-" + suffix, priorSecret, catalog, seed).registration;
            var initial = KanataDurableTxControl.initializeControlRoot(app, root, hmac, aead,
                    prior.generationId, prior, keys, faults).headRecord;
            assertEquals(prior.generationId, initial.activeGenerationId);
            String id = "gen-backup-" + suffix;
            var restoredDir = KanataDurableTxControl.generationDir(root, id);
            Files.createDirectory(restoredDir.toPath());
            var db = KanataDurableTxControl.generationDbFile(root, id);
            var envelope = KanataDurableTxControl.generationEnvelopeFile(root, id);
            actualOwner.assertCurrent();
            Files.copy(source, db.toPath());
            assertEquals(verified.bytes(), Files.size(db.toPath()));
            byte[] wrapped = KanataKeyEnvelope.rewrap(new android.util.AtomicFile(envelope),
                    KanataKeyEnvelope.newHeader(), dek, targetKek);
            try {
                assertArrayEquals(dek, wrapped);
            } finally {
                Arrays.fill(wrapped, (byte) 0);
            }
            assertEquals(verified.sha256(), KanataDurableTxControl.sha256FileHex(db));
            var target = new KanataDurableTxControl.GenerationRegistration(id, false, "generations/" + id,
                    prepared.stagingSha256Hex, KanataDurableTxControl.sha256FileHex(envelope),
                    catalog.computeSchemaFingerprintHex(), prior.cipherProfile, prior.kekBindingDomain,
                    prepared.datasetIdentity, countOwnedFixtureRows(db, rawKey), prepared.footerVerifiers.size());
            KanataDurableTxControl.sealGenerationDirectory(root, target, faults);

            // Verify authoritative scope/materials before the native writer may prepare the detached root.
            var initialHead = new KanataDurableTxControl.RotationHeadBinding(initial);
            KanataP7BoundedDocumentInput.OwnerGuard ownedDetachedFixture = () -> {
                actualOwner.assertCurrent();
                if (!Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("P7_ISOLATED_RESTORE_OWNER_LOST");
                }
            };
            assertThrows(IOException.class, () -> KanataP7RestorePrepareCoordinator.prepareIsolatedQa(
                    app, KanataDurableTxControl.defaultControlRoot(app), initialHead, target, verified,
                    ownedDetachedFixture));
            assertThrows(IOException.class, () -> KanataP7RestorePrepareCoordinator.prepareIsolatedQa(
                    app, root, initialHead, target, new KanataP7RestoreStageReview.VerifiedArtifact(
                            verified.sha256(), verified.bytes() + 1), ownedDetachedFixture));
            assertThrows(IOException.class, () -> KanataP7RestorePrepareCoordinator.prepareIsolatedQa(
                    app, root, initialHead, target, verified, () -> { throw new IOException("revoked"); }));
            // Even a symlink whose destination is the owned detached root cannot name it.
            var alias = root.toPath().resolveSibling("p7-isolated-switch-"
                    + java.util.UUID.randomUUID().toString().replace("-", ""));
            Files.createSymbolicLink(alias, root.toPath());
            try {
                assertThrows(IOException.class, () -> KanataP7RestorePrepareCoordinator.prepareIsolatedQa(
                        app, alias.toFile(), initialHead, target, verified, ownedDetachedFixture));
            } finally {
                Files.delete(alias);
            }
            initialHead.requireMatch(KanataDurableTxControl.probe(app, root, keys, faults).headRecord);

            // Native durable preparation returns only after re-reading a fenced PREPARED HEAD.
            var receipt = KanataP7RestorePrepareCoordinator.prepareIsolatedQa(
                    app, root, initialHead, target, verified, ownedDetachedFixture);
            assertThrows(KanataDurableTxControl.TxControlException.class,
                    () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(app, root, keys, faults));
            var reopenedPrepared = KanataDurableTxControl.probe(app, root, keys, faults);
            assertTrue(reopenedPrepared.blocked);
            assertEquals(receipt.headDigest(), reopenedPrepared.headRecord.recordDigest);
            assertEquals(receipt.installationId(), reopenedPrepared.installation.installationId);
            assertEquals(receipt.txnId(), reopenedPrepared.headRecord.txnId);
            var stageMarker = new android.os.Bundle();
            stageMarker.putString("p7_replay_stage", "P7_NATIVE_RESTORE_PREPARED_READBACK_NO_DECISION");
            InstrumentationRegistry.getInstrumentation().sendStatus(2, stageMarker);
            assertEquals(prior.generationId, reopenedPrepared.headRecord.activeGenerationId);
            assertRestorePlan(reopenedPrepared, KanataP7RestoreRecoveryPlan.Phase.PREPARED_NO_TARGET_DECISION);
            ownedDetachedFixture.assertCurrent();

            var boundary = reopenedPrepared.headRecord;
            if (!stopBeforeDecision) {
                var direction = chooseTarget ? KanataP7RestoreDecisionCoordinator.Direction.TARGET
                        : KanataP7RestoreDecisionCoordinator.Direction.PREVIOUS;
                var revoked = new AtomicBoolean();
                var rejected = KanataP7RestoreDecisionCoordinator.offerIsolatedQa(app, root, receipt,
                        direction, () -> {
                            ownedDetachedFixture.assertCurrent();
                            if (revoked.get()) throw new IOException("owner expired");
                        });
                revoked.set(true);
                assertThrows(IOException.class,
                        () -> KanataP7RestoreDecisionCoordinator.confirmIsolatedQa(app, rejected));
                revoked.set(false);
                assertThrows(IOException.class,
                        () -> KanataP7RestoreDecisionCoordinator.confirmIsolatedQa(app, rejected));
                assertEquals(receipt.headDigest(),
                        KanataDurableTxControl.probe(app, root, keys, faults).headRecord.recordDigest);
                var consent = KanataP7RestoreDecisionCoordinator.offerIsolatedQa(app, root, receipt,
                        direction, ownedDetachedFixture);
                boundary = KanataP7RestoreDecisionCoordinator.confirmIsolatedQa(app, consent);
                assertThrows(IOException.class,
                        () -> KanataP7RestoreDecisionCoordinator.confirmIsolatedQa(app, consent));
                var marker = new android.os.Bundle();
                marker.putString("p7_replay_stage", "P7_NATIVE_RESTORE_DECISION_FENCED_AFTER_CONFIRMATION");
                InstrumentationRegistry.getInstrumentation().sendStatus(2, marker);
            }
            if (cold != null) {
                // Process boundary checkpoint contains only synthetic fixture identifiers, digest, and PID.
                try (var stream = new java.io.FileOutputStream(cold.resolve(checkpointName(chooseTarget, stopBeforeDecision)).toFile());
                     var record = new java.io.DataOutputStream(stream)) {
                    record.writeInt(android.os.Process.myPid());
                    record.writeUTF(suffix);
                    record.writeUTF(boundary.recordDigest);
                    record.flush();
                    stream.getFD().sync();
                }
                KanataDurableTxControl.fsyncDirectoryStrict(cold.toFile());
                retainedForCold = true;
                return;
            }

            finishIsolatedRestore(app, root, boundary.recordDigest, priorSecret, targetKek, catalog, seed,
                    chooseTarget, false, ownedDetachedFixture);
            ownedDetachedFixture.assertCurrent();
        } finally {
            Arrays.fill(priorSecret, (byte) 0);
            Arrays.fill(targetKek, (byte) 0);
            if (!retainedForCold) deleteFixtureAliases(hmac, aead);
        }
    }

    private static void finishIsolatedRestore(Context app, File root, String decisionDigest, byte[] priorSecret,
            byte[] targetKek, KanataP7IsolatedBootstrap.NormalCatalog catalog, KanataP7IsolatedBootstrap.FixtureSeed seed,
            boolean chooseTarget, boolean cold) throws Exception {
        finishIsolatedRestore(app, root, decisionDigest, priorSecret, targetKek, catalog, seed, chooseTarget, cold,
                () -> {
                    if (Files.exists(KanataDurableTxControl.defaultControlRoot(app).toPath(), LinkOption.NOFOLLOW_LINKS)) {
                        throw new IOException("P7_ISOLATED_RESTORE_OWNER_LOST");
                    }
                });
    }

    private static void finishIsolatedRestore(Context app, File root, String decisionDigest, byte[] priorSecret,
            byte[] targetKek, KanataP7IsolatedBootstrap.NormalCatalog catalog, KanataP7IsolatedBootstrap.FixtureSeed seed,
            boolean chooseTarget, boolean cold, KanataP7BoundedDocumentInput.OwnerGuard actualOwner) throws Exception {
        actualOwner.assertCurrent();
        var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        var faults = KanataDurableTxControl.FaultInjector.NONE;
        String direction = chooseTarget ? KanataDurableTxControl.DIR_TARGET : KanataDurableTxControl.DIR_PREVIOUS;
        var recovered = KanataDurableTxControl.probe(app, root, keys, faults);
        assertTrue(recovered.blocked);
        assertNotNull(recovered.headRecord);
        assertEquals(decisionDigest, recovered.headRecord.recordDigest);
        assertEquals(direction, recovered.headRecord.decisionDirection);
        assertRestorePlan(recovered, chooseTarget ? KanataP7RestoreRecoveryPlan.Phase.VERIFY_DECIDED_TARGET
                : KanataP7RestoreRecoveryPlan.Phase.VERIFY_DECIDED_PREVIOUS);
        var prior = recovered.headRecord.previousGeneration;
        var chosen = chooseTarget ? recovered.headRecord.targetGeneration : prior;
        assertNotNull(chosen);
        assertEquals(chosen.generationId, recovered.headRecord.activeGenerationId);
        String otherDirection = chooseTarget ? KanataDurableTxControl.DIR_PREVIOUS : KanataDurableTxControl.DIR_TARGET;
        assertEquals("CAS_DIRECTION_IRREVERSIBLE",
                assertThrows(KanataDurableTxControl.TxControlException.class,
                        () -> moveRestoreHead(app, root, recovered.headRecord, KanataDurableTxControl.STATE_DECISION,
                                otherDirection, null, null, null)).code);
        assertEquals(recovered.headRecord.recordDigest,
                KanataDurableTxControl.probe(app, root, keys, faults).headRecord.recordDigest);
        assertThrows(KanataDurableTxControl.TxControlException.class,
                () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(app, root, keys, faults));
        assertThrows(KanataDurableTxControl.TxControlException.class,
                () -> KanataDurableTxControl.assertDecisionGenerationVerified(app, root, recovered.headRecord, keys));
        var decisionHead = new KanataDurableTxControl.RotationHeadBinding(recovered.headRecord);
        KanataP7BoundedDocumentInput.OwnerGuard currentDetached = () -> {
            actualOwner.assertCurrent();
            if (!Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("P7_ISOLATED_RESTORE_OWNER_LOST");
            }
        };
        assertThrows(KanataDurableTxControl.TxControlException.class,
                () -> KanataP7RestoreDecisionCoordinator.finalizeVerifiedIsolatedQa(app, root, decisionHead, currentDetached));
        decisionHead.requireMatch(KanataDurableTxControl.probe(app, root, keys, faults).headRecord);
        verifyChosenRestoreRows(root, chosen.generationId, targetKek, priorSecret, catalog, seed, chooseTarget);
        currentDetached.assertCurrent();
        KanataDurableTxControl.recordDecisionGenerationVerified(app, root, recovered.headRecord, chosen, keys);
        KanataDurableTxControl.assertDecisionGenerationVerified(app, root, recovered.headRecord, keys);
        var finalRecord = KanataP7RestoreDecisionCoordinator.finalizeVerifiedIsolatedQa(
                app, root, decisionHead, currentDetached);
        var finalProbe = KanataDurableTxControl.probe(app, root, keys, faults);
        assertEquals("READY", finalProbe.recoveryAction);
        assertRestorePlan(finalProbe, chooseTarget ? KanataP7RestoreRecoveryPlan.Phase.RECHECK_FINALIZED_TARGET
                : KanataP7RestoreRecoveryPlan.Phase.RECHECK_FINALIZED_PREVIOUS);
        assertEquals(finalRecord.recordDigest, finalProbe.headRecord.recordDigest);
        assertEquals(chosen.generationId, finalProbe.headRecord.activeGenerationId);
        KanataDurableTxControl.assertOrdinaryWriteAllowed(app, root, keys, faults);
        verifyChosenRestoreRows(root, finalProbe.headRecord.activeGenerationId, targetKek, priorSecret,
                catalog, seed, chooseTarget);
        KanataDurableTxControl.verifyGenerationMaterialsOnDisk(root, prior);
        actualOwner.assertCurrent();
        var marker = new android.os.Bundle();
        marker.putString("p7_replay_stage", (cold ? "COLD_" : "") + (chooseTarget
                ? "ISOLATED_RESTORE_TARGET_READY_READBACK" : "ISOLATED_RESTORE_PREVIOUS_READY_READBACK"));
        InstrumentationRegistry.getInstrumentation().sendStatus(2, marker);
    }


    private static String checkpointName(boolean target, boolean prepared) {
        return prepared ? "prepared.checkpoint" : target ? "target.checkpoint" : "previous.checkpoint";
    }

    private static byte[] fixtureSecret(String role, String suffix, boolean cold) throws Exception {
        if (cold) {
            // Test-only keys are derived from public fixture identifiers, never from an account or device credential.
            return MessageDigest.getInstance("SHA-256").digest(
                    ("kanata-p7-isolated-process-fixture/" + role + "/" + suffix).getBytes(StandardCharsets.US_ASCII));
        }
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        return key;
    }

    private static void deleteFixtureAliases(String hmac, String aead) throws Exception {
        var store = java.security.KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        store.deleteEntry(hmac);
        store.deleteEntry(aead);
    }

    static Path coldWorkDirectory(Context app) throws Exception {
        assertTrue(KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(
                BuildConfig.DEBUG, BuildConfig.KANATA_P7_SYNTHETIC, BuildConfig.KANATA_M2_SYNTHETIC, app.getPackageName()));
        assertFalse(Files.exists(KanataDurableTxControl.defaultControlRoot(app).toPath(), LinkOption.NOFOLLOW_LINKS));
        return app.getCacheDir().getCanonicalFile().toPath().resolve("p7-reference-cold-restore");
    }

    void prepareAcrossProcessRestart(Context app) throws Exception {
        Path cold = Files.createDirectory(coldWorkDirectory(app));
        var meta = metadata();
        var staged = stage(fixture(meta), meta);
        try {

            proveIsolatedRestoreDirection(app, staged, true, cold, false);
            proveIsolatedRestoreDirection(app, staged, false, cold, false);
            proveIsolatedRestoreDirection(app, staged, false, cold, true);
        } finally {
            staged.destroyStaging();
        }
    }


    static void resumeAcrossProcessRestart(Context app, boolean target, boolean wasPrepared) throws Exception {
        assertFalse(wasPrepared && target);
        Path cold = coldWorkDirectory(app);
        assertTrue(Files.isDirectory(cold, LinkOption.NOFOLLOW_LINKS));
        Path checkpoint = cold.resolve(checkpointName(target, wasPrepared));
        assertTrue(Files.isRegularFile(checkpoint, LinkOption.NOFOLLOW_LINKS));
        String suffix;
        String digest;
        try (var stream = new java.io.DataInputStream(Files.newInputStream(checkpoint, LinkOption.NOFOLLOW_LINKS))) {
            assertNotEquals("Expected a different OS process", stream.readInt(), android.os.Process.myPid());
            suffix = stream.readUTF();
            digest = stream.readUTF();
            assertEquals(-1, stream.read());
        }
        assertTrue(suffix.matches("[a-f0-9]{32}"));
        assertTrue(digest.matches("[a-f0-9]{64}"));
        Path root = cold.resolve("p7-isolated-switch-" + suffix);
        assertTrue(Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS));
        var catalog = KanataP7IsolatedBootstrap.NormalCatalog.loadFromAssets(app);
        var seed = new KanataP7IsolatedBootstrap.FixtureSeed("p7-prior-" + suffix, "world-" + suffix,
                "Previous fixture world", "identity-" + suffix, "Previous fixture identity", 1734192000000L);
        byte[] priorSecret = fixtureSecret("previous", suffix, true);
        byte[] targetKek = fixtureSecret("target", suffix, true);
        try {

            String decisionDigest = digest;
            if (wasPrepared) {
                var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
                var faults = KanataDurableTxControl.FaultInjector.NONE;
                var observed = KanataDurableTxControl.probe(app, root.toFile(), keys, faults);
                assertTrue(observed.blocked);
                assertNotNull(observed.headRecord);
                assertEquals(KanataDurableTxControl.STATE_PREPARED, observed.headRecord.state);
                assertEquals(digest, observed.headRecord.recordDigest);
                assertEquals(KanataDurableTxControl.DIR_NONE, observed.headRecord.decisionDirection);
                assertEquals(observed.headRecord.previousGeneration.generationId, observed.headRecord.activeGenerationId);
                assertNotEquals(observed.headRecord.targetGeneration.generationId, observed.headRecord.activeGenerationId);
                assertRestorePlan(observed, KanataP7RestoreRecoveryPlan.Phase.PREPARED_NO_TARGET_DECISION);
                assertThrows(KanataDurableTxControl.TxControlException.class,
                        () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(app, root.toFile(), keys, faults));
                KanataP7IsolatedBootstrap.verifyGenerationReadback(root.toFile(), observed.headRecord.activeGenerationId,
                        priorSecret, catalog, seed);
                // A retained PREPARED record does not imply user consent to apply the target.
                var checkpointReceipt = new KanataP7RestorePrepareCoordinator.PreparedReceipt(
                        observed.headRecord.installationId, observed.headRecord.txnId, observed.headRecord.ownerId,
                        observed.headRecord.epoch, digest);
                var decision = KanataP7RestoreDecisionCoordinator.recoverUnconfirmedIsolatedQa(
                        app, root.toFile(), checkpointReceipt, () -> {
                            if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
                                    || Files.exists(KanataDurableTxControl.defaultControlRoot(app).toPath(),
                                            LinkOption.NOFOLLOW_LINKS)) {
                                throw new IOException("P7_ISOLATED_RESTORE_OWNER_LOST");
                            }
                        });
                assertEquals(KanataDurableTxControl.DIR_PREVIOUS, decision.decisionDirection);
                decisionDigest = decision.recordDigest;
            }
            finishIsolatedRestore(app, root.toFile(), decisionDigest, priorSecret, targetKek, catalog, seed, target, true);
            if (wasPrepared) {
                var marker = new android.os.Bundle();
                marker.putString("p7_replay_stage", "COLD_ISOLATED_PREPARED_DID_NOT_PUBLISH_TARGET");
                InstrumentationRegistry.getInstrumentation().sendStatus(2, marker);
            }
            assertFalse(Files.exists(KanataDurableTxControl.defaultControlRoot(app).toPath(), LinkOption.NOFOLLOW_LINKS));
        } finally {
            Arrays.fill(priorSecret, (byte) 0);
            Arrays.fill(targetKek, (byte) 0);
            deleteFixtureAliases("p7-qa-restore-hmac-" + suffix, "p7-qa-restore-aead-" + suffix);
            try (var walk = Files.walk(root)) {
                for (Path entry : walk.sorted(Comparator.reverseOrder()).toArray(Path[]::new)) Files.delete(entry);
            }
            Files.delete(checkpoint);
            try (var entries = Files.list(cold)) {
                if (entries.findAny().isEmpty()) Files.delete(cold);
            }
        }
    }

    private static void assertRestorePlan(KanataDurableTxControl.AuthoritativeState observed,
            KanataP7RestoreRecoveryPlan.Phase expected) {
        var h = observed.headRecord;
        assertEquals(expected, KanataP7RestoreRecoveryPlan.classify(observed, h.installationId, h.txnId,
                h.ownerId, h.epoch, h.recordDigest));
        assertEquals(KanataP7RestoreRecoveryPlan.Phase.REFUSE,
                KanataP7RestoreRecoveryPlan.classify(observed, "unrelated-installation", h.txnId,
                        h.ownerId, h.epoch, h.recordDigest));
        assertEquals(KanataP7RestoreRecoveryPlan.Phase.REFUSE,
                KanataP7RestoreRecoveryPlan.classify(observed, h.installationId, h.txnId,
                        h.ownerId + "-other", h.epoch, h.recordDigest));
        assertEquals(KanataP7RestoreRecoveryPlan.Phase.REFUSE,
                KanataP7RestoreRecoveryPlan.classify(observed, h.installationId, h.txnId,
                        h.ownerId, h.epoch + 1, h.recordDigest));
        assertEquals(KanataP7RestoreRecoveryPlan.Phase.REFUSE,
                KanataP7RestoreRecoveryPlan.classify(observed, h.installationId, h.txnId,
                        h.ownerId, h.epoch, "0".repeat(64)));
    }

    private static long countOwnedFixtureRows(File dbFile, byte[] rawKey) {
        int flags = SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS;
        try (var db = SQLiteDatabase.openDatabase(dbFile.getPath(), rawKey, null, flags, (unused, error) -> {}, null);
             var integrity = db.rawQuery("PRAGMA integrity_check", new Object[0]);
             var tables = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'", new Object[0])) {
            assertTrue(integrity.moveToFirst());
            assertEquals("ok", integrity.getString(0));
            assertFalse(integrity.moveToNext());
            long rows = 0;
            while (tables.moveToNext()) {
                String table = tables.getString(0);
                assertTrue(table.matches("[a-zA-Z0-9_]+"));
                try (var count = db.rawQuery("SELECT COUNT(*) FROM \"" + table + "\"", new Object[0])) {
                    assertTrue(count.moveToFirst());
                    rows += count.getLong(0);
                }
            }
            return rows;
        }
    }

    private static void verifyChosenRestoreRows(File root, String generation, byte[] targetKek, byte[] priorSecret,
            KanataP7IsolatedBootstrap.NormalCatalog catalog, KanataP7IsolatedBootstrap.FixtureSeed seed,
            boolean chooseTarget) throws Exception {
        if (!chooseTarget) {
            KanataP7IsolatedBootstrap.verifyGenerationReadback(root, generation, priorSecret, catalog, seed);
            return;
        }
        System.loadLibrary("sqlcipher");
        var envelope = new android.util.AtomicFile(KanataDurableTxControl.generationEnvelopeFile(root, generation));
        byte[] reopenedDek = KanataKeyEnvelope.unwrap(targetKek, KanataKeyEnvelope.readHeader(envelope));
        byte[] raw = null;
        try {
            raw = KanataKeyEnvelope.rawSqlCipherKey(reopenedDek);
            var db = KanataDurableTxControl.generationDbFile(root, generation);
            assertTrue(countOwnedFixtureRows(db, raw) >= 2L);
            assertRestoredRows(db, raw);
        } finally {
            Arrays.fill(reopenedDek, (byte) 0);
            if (raw != null) Arrays.fill(raw, (byte) 0);
        }
    }

    private static KanataDurableTxControl.ControlRecord moveRestoreHead(Context app, File root,
            KanataDurableTxControl.ControlRecord current, String next, String direction,
            KanataDurableTxControl.GenerationRegistration prior, KanataDurableTxControl.GenerationRegistration target,
            String inputDigest) throws Exception {
        boolean gate = KanataDurableTxControl.STATE_GATE.equals(next);
        return KanataDurableTxControl.compareAndSetTransition(app, root,
                gate ? "p7-isolated-restore-" + java.util.UUID.randomUUID() : current.txnId,
                gate ? "p7-restore-instrumentation" : current.ownerId, current.epoch,
                current.sequence, current.recordDigest, next, direction, false, current.preparedDigest,
                prior, target, current.activeGenerationId, inputDigest, null, null,
                gate ? KanataP7RestoreRecoveryPlan.KIND : null,
                gate ? KanataP7RestoreRecoveryPlan.SCOPE : null, gate ? java.util.List.of("kanata-sqlite") : null, false, 0L,
                KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE, KanataDurableTxControl.FaultInjector.NONE);
    }

    /** Test APK only: run isolated restore with an OS-issued read grant. */
    static void verifyGrantedReferenceRestore(Context app, Context fixture, android.net.Uri uri,
            KanataP7BoundedDocumentInput.OwnerGuard owner) throws Exception {
        verifyGrantedReferenceRestore(app, fixture, uri, owner, false);
    }

    static void verifyGrantedReferenceRestore(Context app, Context fixture, android.net.Uri uri,
            KanataP7BoundedDocumentInput.OwnerGuard owner, boolean reconcileLostReceipt) throws Exception {
        verifyGrantedReferenceRestore(app, fixture, uri, owner, reconcileLostReceipt, null);
    }

    interface VerifiedStageObserver {
        void observe(KanataP7RestoreStageReview.VerifiedArtifact artifact) throws Exception;
    }

    static void verifyGrantedReferenceRestore(Context app, Context fixture, android.net.Uri uri,
            KanataP7BoundedDocumentInput.OwnerGuard owner, boolean reconcileLostReceipt,
            VerifiedStageObserver observer) throws Exception {
        assertEquals("com.yubin.formyself.p7qa", app.getPackageName());
        assertEquals("com.yubin.formyself.p7qa.test", fixture.getPackageName());
        Path authority = KanataDurableTxControl.defaultControlRoot(app).toPath();
        assertFalse(Files.exists(authority, LinkOption.NOFOLLOW_LINKS));
        JSONObject meta;
        try (var stream = fixture.getAssets().open("node_interop_populated.json")) {
            meta = new JSONObject(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        }
        var catalog = KanataM6PortableCatalog.load(fixture);
        System.loadLibrary("sqlcipher");
        Path root = Files.createTempDirectory(app.getCacheDir().toPath(), "p7-owned-uri-restore-");
        byte[] dek = new byte[32];
        byte[] key = null;
        try {
            new SecureRandom().nextBytes(dek);
            key = KanataKeyEnvelope.rawSqlCipherKey(dek);
            long size = meta.getLong("packageByteLength");
            assertTrue(size > 0);
            owner.assertCurrent();
            var source = app.getContentResolver().openInputStream(uri);
            assertNotNull("Granted fixture is unreadable", source);
            try (var bounded = new KanataP7BoundedDocumentInput(source, size, owner)) {
                var staged = KanataM6StagingRestoreEngine.prepareStagingFromKpb1(bounded,
                        meta.getString("password"), catalog, root.resolve("work").toFile(),
                        root.resolve("stage").toFile(), key, null, 0, new AtomicBoolean(), null, null);
                owner.assertCurrent();
                assertEquals(50, staged.footerVerifiers.size());
                assertEquals(meta.getString("transcriptHex"), staged.transcriptHex);
                File target = root.resolve("isolated-restored.db").toFile();
                String task = reconcileLostReceipt ? "p7-owned-stock-open-receipt" : "p7-owned-create-fixture";
                if (reconcileLostReceipt) {
                    byte[] ownedKey = key;
                    var unconfirmed = assertThrows(KanataM6PortableCrypto.PortableException.class,
                            () -> KanataM6StagingRestoreEngine.applyVerifiedGeneration(staged.stagingDbFile,
                                    staged.stagingSha256Hex, false, target, ownedKey, task, new AtomicBoolean(),
                                    new KanataM6StagingRestoreEngine.ApplyHooks() {
                                        @Override public void afterApplyRenameBeforeJournalUpdate(File db, File pending)
                                                throws Exception {
                                            owner.assertCurrent();
                                            assertEquals(target.getCanonicalFile(), db.getCanonicalFile());
                                            assertTrue(pending.isFile());
                                            throw new IOException("p7-synthetic-lost-open-install-receipt");
                                        }
                                    }));
                    assertEquals("DURABILITY_UNCONFIRMED", unconfirmed.code);
                    owner.assertCurrent();
                    assertEquals(1, KanataM6StagingRestoreEngine.inspectUnconfirmedTasks(root.toFile()).size());
                    var reconciled = KanataM6StagingRestoreEngine.reverifyUnconfirmedTask(task, root.toFile());
                    assertTrue(reconciled.resolved);
                    assertEquals("CONFIRMED_COMMIT", reconciled.outcome);
                    assertTrue(KanataM6StagingRestoreEngine.inspectUnconfirmedTasks(root.toFile()).isEmpty());
                    assertEquals(staged.stagingSha256Hex, KanataM6SchemeCExporter.computeFileSha256Hex(target));
                    var evidence = new android.os.Bundle();
                    evidence.putString("p7_stock_open_restore_stage", "LOST_RECEIPT_RECONCILED");
                    InstrumentationRegistry.getInstrumentation().sendStatus(2, evidence);
                } else {
                    KanataM6StagingRestoreEngine.applyVerifiedGeneration(staged.stagingDbFile,
                            staged.stagingSha256Hex, false, target, key, task, new AtomicBoolean(), null);
                }
                staged.destroyStaging();
                owner.assertCurrent();
                assertRestoredRows(target, key);
                if (observer != null) {
                    var hash = KanataM6SchemeCExporter.computeFileSha256Hex(target);
                    assertEquals(staged.stagingSha256Hex, hash);
                    owner.assertCurrent();
                    observer.observe(new KanataP7RestoreStageReview.VerifiedArtifact(hash, target.length()));
                    owner.assertCurrent();
                }
            }
        } finally {
            Arrays.fill(dek, (byte) 0);
            if (key != null) Arrays.fill(key, (byte) 0);
            try (var walk = Files.walk(root)) {
                for (Path child : walk.sorted(Comparator.reverseOrder()).toArray(Path[]::new)) Files.delete(child);
            }
            assertFalse(Files.exists(authority, LinkOption.NOFOLLOW_LINKS));
        }
    }

    @FunctionalInterface
    interface LiveStageObserver {
        boolean confirmDetachedTargetAfterReview(KanataP7RestoreSourceSeal.Fingerprint source,
                KanataP7RestoreStageReview.VerifiedArtifact verified,
                KanataP7RestoreStageReview.VerifiedArtifact independentlyObserved) throws Exception;
    }

    /** Settings-owned test only: completes the explicitly confirmed staged generation in a detached root. */
    static void verifyLiveOwnerIsolatedFixture(Context app, Context fixture, byte[] encrypted,
            KanataP7BoundedDocumentInput.OwnerGuard liveOwner, LiveStageObserver observer) throws Exception {
        assertEquals("com.yubin.formyself.p7qa", app.getPackageName());
        assertEquals("com.yubin.formyself.p7qa.test", fixture.getPackageName());
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        var authority = KanataDurableTxControl.effectiveControlRoot(app);
        var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        var faults = KanataDurableTxControl.FaultInjector.NONE;
        liveOwner.assertCurrent();
        var active = KanataDurableTxControl.probe(app, authority, keys, faults);
        assertEquals("READY", active.recoveryAction);
        assertNotNull(active.headRecord);
        var exactHead = new KanataDurableTxControl.RotationHeadBinding(active.headRecord);
        JSONObject meta;
        try (var input = fixture.getAssets().open("node_interop_populated.json")) {
            meta = new JSONObject(new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
        assertEquals(meta.getLong("packageByteLength"), (long) encrypted.length);
        var cache = app.getCacheDir().getCanonicalFile().toPath();
        var controlPath = authority.getCanonicalFile().toPath();
        assertFalse(cache.startsWith(controlPath) || controlPath.startsWith(cache));
        Path root = Files.createTempDirectory(cache, "p7-reference-stage-");
        byte[] dek = new byte[32];
        byte[] raw = null;
        try {
            liveOwner.assertCurrent();
            new SecureRandom().nextBytes(dek);
            raw = KanataKeyEnvelope.rawSqlCipherKey(dek);
            var catalog = KanataM6PortableCatalog.load(fixture);
            try (var bounded = new KanataP7RestoreSourceSeal(new ByteArrayInputStream(encrypted), encrypted.length, liveOwner)) {
                var prepared = KanataM6StagingRestoreEngine.prepareStagingFromKpb1(bounded,
                        meta.getString("password"), catalog, root.resolve("work").toFile(),
                        root.resolve("stage").toFile(), raw, null, 0, new AtomicBoolean(), null, null);
                try {
                    liveOwner.assertCurrent();
                    assertEquals(50, prepared.footerVerifiers.size());
                    assertEquals(meta.getString("transcriptHex"), prepared.transcriptHex);
                    assertTrue(prepared.stagingDbFile.getCanonicalFile().toPath().startsWith(root));
                    assertRestoredRows(prepared.stagingDbFile, raw);
                    assertEquals(prepared.stagingSha256Hex,
                            KanataM6SchemeCExporter.computeFileSha256Hex(prepared.stagingDbFile));
                    liveOwner.assertCurrent();
                    exactHead.requireMatch(KanataDurableTxControl.probe(app, authority, keys, faults).headRecord);
                    var verified = new KanataP7RestoreStageReview.VerifiedArtifact(
                            prepared.stagingSha256Hex, prepared.stagingDbFile.length());
                    var reread = new KanataP7RestoreStageReview.VerifiedArtifact(
                            KanataM6SchemeCExporter.computeFileSha256Hex(prepared.stagingDbFile),
                            Files.size(prepared.stagingDbFile.toPath()));
                    assertEquals(verified, reread);
                    assertTrue("Detached target requires explicit test confirmation after exact stage review",
                            observer.confirmDetachedTargetAfterReview(bounded.finish(), verified, reread));
                    var activeOwner = (KanataP7BoundedDocumentInput.OwnerGuard) () -> {
                        liveOwner.assertCurrent();
                        try {
                            exactHead.requireMatch(KanataDurableTxControl.probe(app, authority, keys, faults).headRecord);
                        } catch (Exception failure) {
                            throw new IOException("P7_SETTINGS_ACTIVE_HEAD_CHANGED", failure);
                        }
                        liveOwner.assertCurrent();
                    };
                    runDetachedRestoreDirection(app, root, controlPath, dek, raw, prepared, verified,
                            activeOwner, true, null, false);
                    activeOwner.assertCurrent();
                    var integrated = new android.os.Bundle();
                    integrated.putString("p7_replay_stage", "SETTINGS_RESTORE_OWNED_STAGE_DETACHED_TARGET_READY_READBACK");
                    InstrumentationRegistry.getInstrumentation().sendStatus(2, integrated);
                } finally {
                    prepared.destroyStaging();
                }
            }
        } finally {
            Arrays.fill(dek, (byte) 0);
            if (raw != null) Arrays.fill(raw, (byte) 0);
            try (var walk = Files.walk(root)) {
                for (Path child : walk.sorted(Comparator.reverseOrder()).toArray(Path[]::new)) Files.delete(child);
            }
        }
        liveOwner.assertCurrent();
        exactHead.requireMatch(KanataDurableTxControl.probe(app, authority, keys, faults).headRecord);
    }

    private static void assertRestoredRows(File file, byte[] rawKey) {
        int flags = SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS;
        try (var db = SQLiteDatabase.openDatabase(file.getPath(), rawKey, null, flags, (unused, error) -> {}, null);
             var row = db.rawQuery("SELECT COUNT(*) FROM messages WHERE world_id = 'w1'", new Object[0]);
             var metadata = db.rawQuery("SELECT user_id FROM dataset_metadata WHERE singleton = 1", new Object[0])) {
            assertTrue(metadata.moveToFirst());
            assertEquals("user-interop", metadata.getString(0));
            assertFalse(metadata.moveToNext());
            assertTrue(row.moveToFirst());
            assertEquals(2, row.getInt(0));
            assertFalse(row.moveToNext());
        }
    }

    @Test public void authenticFooterTagAndEofRejectWithoutAnyStagingHandoff() throws Exception {
        var meta = metadata();
        byte[] valid = fixture(meta);
        byte[] altered = valid.clone();
        altered[altered.length - 1] ^= 1;
        var badTag = assertThrows(KanataM6PortableCrypto.PortableException.class, () -> stage(altered, meta));
        assertEquals("AUTH_FAILED", badTag.code);
        assertEquals("footer-decrypt", badTag.stage);
        var extra = assertThrows(KanataM6PortableCrypto.PortableException.class,
                () -> stage(Arrays.copyOf(valid, valid.length + 1), meta));
        assertEquals("INVALID_CONTAINER", extra.code);
        assertEquals("trailing-data", extra.stage);
        try (var files = Files.walk(temp)) {
            assertFalse(files.anyMatch(Files::isRegularFile));
        }
    }

    private KanataM6StagingRestoreEngine.PreparedStagingArtifact stage(byte[] bytes, JSONObject meta) throws Exception {
        var catalog = KanataM6PortableCatalog.load(fixtureContext);
        return KanataM6StagingRestoreEngine.prepareStagingFromKpb1(new ByteArrayInputStream(bytes),
                meta.getString("password"), catalog, new File(temp.toFile(), "work"),
                new File(temp.toFile(), "stage"), rawKey, null, 0, new AtomicBoolean(false), null, null);
    }

    private JSONObject metadata() throws Exception {
        try (var input = fixtureContext.getAssets().open("node_interop_populated.json")) {
            return new JSONObject(new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private byte[] fixture(JSONObject meta) throws Exception {
        try (var input = fixtureContext.getAssets().open("node_interop_populated.kpb1")) {
            byte[] fixture = input.readAllBytes();
            assertEquals(meta.getLong("packageByteLength"), fixture.length);
            assertEquals(meta.getString("packageSha256"),
                    KanataM6PortableCrypto.bytesToHex(MessageDigest.getInstance("SHA-256").digest(fixture)));
            return fixture;
        }
    }
}
