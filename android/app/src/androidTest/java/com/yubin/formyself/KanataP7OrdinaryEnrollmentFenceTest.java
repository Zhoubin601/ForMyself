package com.yubin.formyself;

import android.os.Build;
import android.os.Bundle;
import android.os.Process;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class KanataP7OrdinaryEnrollmentFenceTest {
    private static android.content.Context requireDisposableOrdinaryContext() {
        Assume.assumeTrue("Isolated CI fixture only", "true".equals(
                InstrumentationRegistry.getArguments().getString("p7DisposableOrdinaryEmulator")));
        assertTrue(BuildConfig.DEBUG);
        assertFalse(BuildConfig.KANATA_M2_SYNTHETIC);
        assertFalse(BuildConfig.KANATA_P7_SYNTHETIC);
        assertEquals(34, Build.VERSION.SDK_INT);
        assertTrue(Build.PRODUCT.startsWith("sdk_gphone"));
        assertTrue("ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE));
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.yubin.formyself", context.getPackageName());
        return context;
    }

    private static void reportPhase(String name) {
        Bundle bundle = new Bundle();
        bundle.putString(name, Integer.toString(Process.myPid()));
        InstrumentationRegistry.getInstrumentation().sendStatus(0, bundle);
    }

    @Test public void legacyNativeSourceReadsPinnedEncryptedPrimaryAndArchive() throws Exception {
        var context = requireDisposableOrdinaryContext();
        var root = KanataDurableTxControl.defaultControlRoot(context);
        var directory = context.getFilesDir().toPath().resolve("formyself");
        assertFalse("Disposable fresh ordinary fixture only", java.nio.file.Files.exists(directory));
        assertFalse(root.exists());
        java.nio.file.Files.createDirectory(directory);
        var pages = java.nio.file.Files.createDirectory(directory.resolve("kanata-pages-v1"));
        var primary = directory.resolve("kanata-v1.enc");
        var tmp = directory.resolve("kanata-v1.tmp");
        byte[] wire = "U2FsdGVkX18BAgMEBQYHCObWbCNNrZ8siW+Z/6/FqG6jEPulmHOHEM5dWN6QCBEZRGhJs+An8uuM/G0qFmyjRatPyKjs0hLkuFxrRHLUg0k="
                .getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        byte[] expected = "{\"type\":\"kanata-message-page\",\"text\":\"旧数据🙂\"}"
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        char[] password = "字🙂-test-only".toCharArray();
        var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,
                android.content.Context.MODE_PRIVATE);
        assertTrue(prefs.getAll().isEmpty());
        String verifier = KanataP7PersistedAuthProbe.buildNativeCandidateVerifier(password);
        assertTrue(prefs.edit().putString("my_master_password_verifier_v1", verifier).commit());
        assertTrue(KanataP7PersistedAuthProbe.verifyValue(
                KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll()), password));
        java.nio.file.Files.write(primary, wire, java.nio.file.StandardOpenOption.CREATE_NEW);

        KanataSqlitePlugin.closeAdmission();
        long sqliteEpoch = KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();
        long writerEpoch = KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();
        KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        var active = new java.util.concurrent.atomic.AtomicBoolean(true);
        try (var lock = KanataDurableTxControl.acquireControlLock(root.getCanonicalFile())) {
            Runnable guard = () -> {
                if (!active.get() || !KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(sqliteEpoch)
                        || !KanataDurableWriterCoordinator.isClosedAndDrainedAt(writerEpoch)
                        || !verifier.equals(KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll()))) {
                    throw new IllegalStateException("fixture source fence revoked");
                }
                try {
                    var live = android.system.Os.lstat(lock.lockFile.getPath());
                    if (live.st_dev != lock.dev || live.st_ino != lock.ino) throw new IllegalStateException();
                } catch (Exception e) { throw new IllegalStateException("fixture control lock changed"); }
            };
            var source = new KanataP7LegacyMigrationSource(context, guard, 8192);
            var pin = source.pinPrimary();
            assertEquals(wire.length, pin.encryptedBytes());
            byte[] plain = source.read(pin, password);
            try { assertArrayEquals(expected, plain); }
            finally { java.util.Arrays.fill(plain, (byte) 0); }
            var archive = pages.resolve(pin.fingerprint() + ".enc");
            java.nio.file.Files.write(archive, wire, java.nio.file.StandardOpenOption.CREATE_NEW);
            var archivePin = source.pinArchive(pin.fingerprint(), wire.length);
            byte[] archivePlain = source.read(archivePin, password);
            try { assertArrayEquals(expected, archivePlain); }
            finally { java.util.Arrays.fill(archivePlain, (byte) 0); }
            assertThrows(java.io.IOException.class, () -> source.pinArchive("../kanata-v1", wire.length));
            assertThrows(java.io.IOException.class, () -> source.pinArchive(pin.fingerprint(), wire.length - 4L));
            assertThrows(java.io.IOException.class, () -> source.read(pin, "wrong-only".toCharArray()));
            var otherSource = new KanataP7LegacyMigrationSource(context, guard, 8192);
            assertThrows(java.io.IOException.class, () -> otherSource.read(pin, password));
            java.nio.file.Files.write(tmp, wire, java.nio.file.StandardOpenOption.CREATE_NEW);
            assertThrows(java.io.IOException.class, source::pinPrimary);
            java.nio.file.Files.delete(tmp);
            assertTrue(prefs.edit().putString("my_kanata_recovery_encrypted_v1", "fixture-pending").commit());
            assertThrows(java.io.IOException.class, () -> source.read(pin, password));
            assertTrue(prefs.edit().remove("my_kanata_recovery_encrypted_v1").commit());
            // Same source bytes stay intact across read/refusal. Replace only the fixture archive.
            assertArrayEquals(wire, java.nio.file.Files.readAllBytes(primary));
            assertArrayEquals(wire, java.nio.file.Files.readAllBytes(archive));
            var changed = wire.clone();
            changed[25] = changed[25] == 'A' ? (byte) 'B' : (byte) 'A';
            java.nio.file.Files.write(archive, changed);
            assertThrows(java.io.IOException.class, () -> source.pinArchive(pin.fingerprint(), wire.length));
            assertThrows(java.io.IOException.class, () -> source.read(archivePin, password));
            active.set(false);
            assertThrows(java.io.IOException.class, () -> source.read(pin, password));
            assertArrayEquals(wire, java.nio.file.Files.readAllBytes(primary));
            reportPhase("ordinaryNativeLegacySourceReadPid");
        } finally {
            active.set(false);
            java.util.Arrays.fill(password, '\0');
        }
        // Keep the exact fixture and lock for CI evidence; dedicated emulator is discarded.
    }

    @Test public void legacyNativeSnapshotVerifiesFullDatasetAndEveryArchive() throws Exception {
        var context = requireDisposableOrdinaryContext();
        var root = KanataDurableTxControl.defaultControlRoot(context);
        var directory = context.getFilesDir().toPath().resolve("formyself");
        assertFalse(java.nio.file.Files.exists(directory));
        assertFalse(root.exists());
        java.nio.file.Files.createDirectory(directory);
        var pages = java.nio.file.Files.createDirectory(directory.resolve("kanata-pages-v1"));
        var primary = directory.resolve("kanata-v1.enc");
        org.json.JSONObject fixture;
        try (var input = InstrumentationRegistry.getInstrumentation().getContext().getAssets()
                .open("kanata-p7-legacy-migration-v1.json")) {
            fixture = new org.json.JSONObject(new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        }
        assertEquals("kanata-p7-legacy-migration-v1", fixture.getString("format"));
        byte[] primaryWire = fixture.getString("primary").getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        java.nio.file.Files.write(primary, primaryWire, java.nio.file.StandardOpenOption.CREATE_NEW);
        var archivePages = fixture.getJSONArray("archivePages");
        for (int i = 0; i < archivePages.length(); i++) {
            var page = archivePages.getJSONObject(i);
            java.nio.file.Files.write(pages.resolve(page.getString("key") + ".enc"),
                    page.getString("wire").getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                    java.nio.file.StandardOpenOption.CREATE_NEW);
        }
        char[] password = "字🙂-test-only".toCharArray();
        var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,
                android.content.Context.MODE_PRIVATE);
        assertTrue(prefs.getAll().isEmpty());
        String verifier = KanataP7PersistedAuthProbe.buildNativeCandidateVerifier(password);
        assertTrue(prefs.edit().putString("my_master_password_verifier_v1", verifier).commit());
        assertTrue(KanataP7PersistedAuthProbe.verifyValue(
                KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll()), password));
        KanataSqlitePlugin.closeAdmission();
        long sqliteEpoch = KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();
        long writerEpoch = KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();
        KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        var active = new java.util.concurrent.atomic.AtomicBoolean(true);
        try (var lock = KanataDurableTxControl.acquireControlLock(root.getCanonicalFile())) {
            Runnable guard = () -> {
                if (!active.get() || !KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(sqliteEpoch)
                        || !KanataDurableWriterCoordinator.isClosedAndDrainedAt(writerEpoch)
                        || !verifier.equals(KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll()))) {
                    throw new IllegalStateException("fixture source fence revoked");
                }
                try {
                    var live = android.system.Os.lstat(lock.lockFile.getPath());
                    if (live.st_dev != lock.dev || live.st_ino != lock.ino) throw new IllegalStateException();
                } catch (Exception e) { throw new IllegalStateException("fixture control lock changed"); }
            };
            var source = new KanataP7LegacyMigrationSource(context, guard, 2 * 1024 * 1024);
            var snapshot = KanataP7LegacyMigrationSnapshot.open(source, password, 10, 100);
            assertEquals(fixture.getString("primaryHash"), snapshot.primaryFingerprint());
            assertEquals(fixture.getString("dataset"), snapshot.dataset());
            assertEquals(fixture.getLong("version"), snapshot.version());
            assertEquals(fixture.getInt("active"), snapshot.activeCount());
            assertEquals(fixture.getLong("archived"), snapshot.archivedCount());
            assertEquals(archivePages.length(), snapshot.archiveKeys().size());
            assertEquals(55, snapshot.activeCount() + snapshot.archivedCount());
            byte[] header = snapshot.readHeader(password);
            try { assertEquals(fixture.getString("headerHash"), legacyFixtureSha(header)); }
            finally { java.util.Arrays.fill(header, (byte) 0); }
            for (int i = 0; i < archivePages.length(); i++) {
                var page = archivePages.getJSONObject(i);
                byte[] decoded = snapshot.readArchive(page.getString("key"), password);
                try { assertEquals(page.getString("plaintextHash"), legacyFixtureSha(decoded)); }
                finally { java.util.Arrays.fill(decoded, (byte) 0); }
                assertArrayEquals(page.getString("wire").getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                        java.nio.file.Files.readAllBytes(pages.resolve(page.getString("key") + ".enc")));
            }
            snapshot.verifyAll();
            assertArrayEquals(primaryWire, java.nio.file.Files.readAllBytes(primary));
            assertThrows(java.io.IOException.class, () -> snapshot.readArchive("0".repeat(64), password));
            assertThrows(java.io.IOException.class, () -> KanataP7LegacyMigrationSnapshot.open(source, password, 1, 100));
            assertThrows(java.io.IOException.class, () -> KanataP7LegacyMigrationSnapshot.open(source, password, 10, 54));
            // Negative fixtures are encrypted by the actual legacy JS routine.
            java.nio.file.Files.write(primary, fixture.getString("wrongDescriptor").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            assertThrows(java.io.IOException.class, () -> KanataP7LegacyMigrationSnapshot.open(source, password, 10, 100));
            assertThrows(java.io.IOException.class, snapshot::verifyAll);
            java.nio.file.Files.write(primary, fixture.getString("duplicateDescriptor").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            assertThrows(java.io.IOException.class, () -> KanataP7LegacyMigrationSnapshot.open(source, password, 10, 100));
            java.nio.file.Files.write(primary, primaryWire);
            var again = KanataP7LegacyMigrationSnapshot.open(source, password, 10, 100);
            var page = archivePages.getJSONObject(0);
            var archivePath = pages.resolve(page.getString("key") + ".enc");
            byte[] changed = java.nio.file.Files.readAllBytes(archivePath);
            changed[25] = changed[25] == 'A' ? (byte) 'B' : (byte) 'A';
            java.nio.file.Files.write(archivePath, changed);
            assertThrows(java.io.IOException.class, again::verifyAll);
            assertArrayEquals(primaryWire, java.nio.file.Files.readAllBytes(primary));
            active.set(false);
            assertThrows(java.io.IOException.class, () -> again.readHeader(password));
            reportPhase("ordinaryNativeLegacySnapshotReadPid");
        } finally {
            active.set(false);
            java.util.Arrays.fill(password, '\0');
        }
    }

    @Test public void legacyNativeSnapshotMigratesDynamicallyIntoUnpublishedSqlCipher() throws Exception {
        KanataP7LegacyMigrationRehearsal.run(requireDisposableOrdinaryContext());
        reportPhase("ordinaryNativeLegacySqlCipherMigrationPid");
    }

    @Test public void legacyNativeSnapshotMigrates105IntoUnpublishedSqlCipher() throws Exception {
        KanataP7LegacyMigrationRehearsal.run(requireDisposableOrdinaryContext(), 105);
        reportPhase("ordinaryNativeLegacyDynamicMigrationPid");
    }

    @Test public void appOwnedLegacyMigrationDriverStages105WithoutPublication()throws Exception {
        KanataP7LegacyMigrationRehearsal.runAppDriver(requireDisposableOrdinaryContext(),105);
        reportPhase("ordinaryAppLegacyMigrationDriverPid");
    }

    @Test public void legacySealedCandidateReopensAfterProcessDeath() throws Exception {
        var host = requireDisposableOrdinaryContext();
        var test = InstrumentationRegistry.getInstrumentation().getContext();
        int prior = Integer.parseInt(InstrumentationRegistry.getArguments().getString("p7PriorFixturePid"));
        assertNotEquals(prior, android.os.Process.myPid());
        boolean dynamicOnly = "true".equals(InstrumentationRegistry.getArguments().getString("p7LegacyDynamicOnly"));
        var root = KanataDurableTxControl.defaultControlRoot(host);
        var prefs = host.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,
                android.content.Context.MODE_PRIVATE);
        String verifier = KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll());
        char[] password = "字🙂-test-only".toCharArray();
        char[] wrong = "wrong-fixture".toCharArray();
        assertTrue(KanataP7PersistedAuthProbe.verifyValue(verifier, password));
        assertFalse(KanataP7PersistedAuthProbe.verifyValue(verifier, wrong));
        String salt = KanataP7LegacyMigrationCandidate.readSaltForKdf(host, test);
        byte[] kek = KanataP7NativeCredentialKdf.derive(password, salt);
        byte[] wrongKek = KanataP7NativeCredentialKdf.derive(wrong, salt);
        String auth = KanataP7LegacyMigrationCandidate.authDigest(verifier);
        var active = new java.util.concurrent.atomic.AtomicBoolean(true);
        try {
            KanataSqlitePlugin.closeAdmission();
            long sqliteEpoch = KanataSqlitePlugin.getAdmissionBarrierEpoch();
            KanataDurableWriterCoordinator.closeAdmission();
            long writerEpoch = KanataDurableWriterCoordinator.getBarrierEpoch();
            KanataSqlitePlugin.drainAndRevokeAllInstances();
            KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
            try (var lock = KanataDurableTxControl.acquireControlLock(root.getCanonicalFile())) {
                Runnable guard = () -> {
                    if (!active.get() || !KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(sqliteEpoch)
                            || !KanataDurableWriterCoordinator.isClosedAndDrainedAt(writerEpoch)
                            || !verifier.equals(KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll()))) {
                        throw new IllegalStateException("fixture source fence revoked");
                    }
                    try {
                        var live = android.system.Os.lstat(lock.lockFile.getPath());
                        if (live.st_dev != lock.dev || live.st_ino != lock.ino) throw new IllegalStateException();
                    } catch (Exception e) { throw new IllegalStateException("fixture control lock changed"); }
                };
                var source = new KanataP7LegacyMigrationSource(host, guard, 2 * 1024 * 1024);
                var snapshot = KanataP7LegacyMigrationSnapshot.open(source, password, 10, dynamicOnly ? 200 : 100);
                assertThrows(Exception.class, () -> KanataP7LegacyMigrationCandidate.reopen(host, test, lock,
                        snapshot, auth, salt, wrongKek, guard));
                KanataP7LegacyMigrationCandidate.reopen(host, test, lock, snapshot, auth, salt, kek, guard);

                var candidate = KanataP7LegacyMigrationCandidate.root(host);
                var receipt = new java.io.File(candidate, "candidate-receipt.json").toPath();
                byte[] originalReceipt = java.nio.file.Files.readAllBytes(receipt);
                org.json.JSONObject altered = new org.json.JSONObject(new String(originalReceipt, java.nio.charset.StandardCharsets.UTF_8));
                String mac = altered.getString("macHex");
                altered.put("macHex", (mac.charAt(0) == '0' ? "1" : "0") + mac.substring(1));
                try {
                    java.nio.file.Files.write(receipt, altered.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    assertThrows(Exception.class, () -> KanataP7LegacyMigrationCandidate.reopen(host, test, lock,
                            snapshot, auth, salt, kek, guard));
                } finally { java.nio.file.Files.write(receipt, originalReceipt); }

                var primary = host.getFilesDir().toPath().resolve("formyself").resolve("kanata-v1.enc");
                byte[] original = java.nio.file.Files.readAllBytes(primary);
                byte[] changed = original.clone();
                changed[25] = changed[25] == 'A' ? (byte) 'B' : (byte) 'A';
                try {
                    java.nio.file.Files.write(primary, changed);
                    assertThrows(Exception.class, () -> KanataP7LegacyMigrationCandidate.reopen(host, test, lock,
                            snapshot, auth, salt, kek, guard));
                } finally { java.nio.file.Files.write(primary, original); }

                var freshSnapshot = KanataP7LegacyMigrationSnapshot.open(source, password, 10, dynamicOnly ? 200 : 100);
                var claim = KanataP7LegacyMigrationCandidate.reopen(host, test, lock, freshSnapshot, auth, salt, kek, guard);
                assertEquals(dynamicOnly ? 105 : 55, freshSnapshot.activeCount() + freshSnapshot.archivedCount());
                if (dynamicOnly) {
                    assertArrayEquals(originalReceipt, java.nio.file.Files.readAllBytes(receipt));
                    assertArrayEquals(original, java.nio.file.Files.readAllBytes(primary));
                    assertFalse(new java.io.File(root, "head.json").exists());
                    assertFalse(new java.io.File(root, "installation.json").exists());
                    reportPhase("ordinaryNativeLegacyDynamicColdReadbackPid");
                    return;
                }
                assertArrayEquals(originalReceipt, java.nio.file.Files.readAllBytes(receipt));
                assertArrayEquals(original, java.nio.file.Files.readAllBytes(primary));
                assertFalse(new java.io.File(root, "head.json").exists());
                assertFalse(new java.io.File(root, "installation.json").exists());
                reportPhase("ordinaryNativeLegacyCandidateColdReadbackPid");
                boolean interrupt = "true".equals(InstrumentationRegistry.getArguments().getString("p7LegacyInterrupt"));
                if (interrupt) {
                    assertThrows(KanataDurableTxControl.TxControlException.class,
                            () -> KanataDurableTxControl.publishOrdinaryLegacyMigrationRehearsal(host, test, lock,
                                    sqliteEpoch, writerEpoch, claim, verifier, guard, true));
                    var missing = KanataDurableTxControl.probe(host, root, null, null);
                    assertTrue(missing.blocked);
                    assertEquals("TX_CONTROL_HEAD_MISSING", missing.reasonCode);
                    assertNull(missing.headRecord);
                    assertNotNull(missing.installation);
                    assertTrue(new java.io.File(root, "ordinary-legacy-migration-proof.v1").isFile());
                    assertFalse(new java.io.File(root, "head.json").exists());
                    assertArrayEquals(original, java.nio.file.Files.readAllBytes(primary));
                    assertArrayEquals(originalReceipt, java.nio.file.Files.readAllBytes(receipt));
                    reportPhase("ordinaryNativeLegacyPreHeadInterruptedPid");
                    return;
                }
                var publication = KanataDurableTxControl.publishOrdinaryLegacyMigrationRehearsal(host, test, lock,
                        sqliteEpoch, writerEpoch, claim, verifier, guard, false);
                assertTrue(publication.initialized);
                assertTrue(publication.blocked);
                assertEquals("P7_ORDINARY_LEGACY_MIGRATION_VETO", publication.reasonCode);
                assertEquals(claim.registration.generationId, publication.headRecord.activeGenerationId);
                assertThrows(KanataDurableTxControl.TxControlException.class,
                        () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(host));
                assertArrayEquals(original, java.nio.file.Files.readAllBytes(primary));
                assertArrayEquals(originalReceipt, java.nio.file.Files.readAllBytes(receipt));
                reportPhase("ordinaryNativeLegacyPublicationPid");
            }
        } finally {
            active.set(false);
            java.util.Arrays.fill(password, '\0');
            java.util.Arrays.fill(wrong, '\0');
            java.util.Arrays.fill(kek, (byte) 0);
            java.util.Arrays.fill(wrongKek, (byte) 0);
        }
    }

    @Test public void legacyPublishedMigrationColdReadback() throws Exception {
        var host = requireDisposableOrdinaryContext();
        var test = InstrumentationRegistry.getInstrumentation().getContext();
        int prior = Integer.parseInt(InstrumentationRegistry.getArguments().getString("p7PriorFixturePid"));
        assertNotEquals(prior, android.os.Process.myPid());
        var root = KanataDurableTxControl.defaultControlRoot(host);
        var prefs = host.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,
                android.content.Context.MODE_PRIVATE);
        String verifier = KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll());
        char[] password = "字🙂-test-only".toCharArray();
        assertTrue(KanataP7PersistedAuthProbe.verifyValue(verifier, password));
        String salt = KanataP7LegacyMigrationCandidate.readSaltForKdf(host, test);
        byte[] kek = KanataP7NativeCredentialKdf.derive(password, salt);
        String auth = KanataP7LegacyMigrationCandidate.authDigest(verifier);
        var active = new java.util.concurrent.atomic.AtomicBoolean(true);
        try {
            KanataSqlitePlugin.closeAdmission();
            long sqliteEpoch = KanataSqlitePlugin.getAdmissionBarrierEpoch();
            KanataDurableWriterCoordinator.closeAdmission();
            long writerEpoch = KanataDurableWriterCoordinator.getBarrierEpoch();
            KanataSqlitePlugin.drainAndRevokeAllInstances();
            KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
            try (var lock = KanataDurableTxControl.acquireControlLock(root.getCanonicalFile())) {
                Runnable guard = () -> {
                    if (!active.get() || !KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(sqliteEpoch)
                            || !KanataDurableWriterCoordinator.isClosedAndDrainedAt(writerEpoch)
                            || !verifier.equals(KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll()))) throw new IllegalStateException();
                    try {
                        var live = android.system.Os.lstat(lock.lockFile.getPath());
                        if (live.st_dev != lock.dev || live.st_ino != lock.ino) throw new IllegalStateException();
                    } catch (Exception e) { throw new IllegalStateException(); }
                };
                var source = new KanataP7LegacyMigrationSource(host, guard, 2 * 1024 * 1024);
                var snapshot = KanataP7LegacyMigrationSnapshot.open(source, password, 10, 100);
                var claim = KanataP7LegacyMigrationCandidate.reopenAfterPublication(host, test, lock, snapshot, auth, salt, kek, guard);
                var state = KanataDurableTxControl.probe(host, root, null, null);
                if ("true".equals(InstrumentationRegistry.getArguments().getString("p7LegacyResume"))) {
                    assertTrue(state.blocked);
                    assertEquals("TX_CONTROL_HEAD_MISSING", state.reasonCode);
                    assertNull(state.headRecord);
                    var proofPath = new java.io.File(root, "ordinary-legacy-migration-proof.v1").toPath();
                    var installPath = new java.io.File(root, "installation.json").toPath();
                    var headPath = new java.io.File(root, "head.json").toPath();
                    byte[] proofBytes = java.nio.file.Files.readAllBytes(proofPath);
                    byte[] installBytes = java.nio.file.Files.readAllBytes(installPath);
                    var frame = new org.json.JSONObject(new String(proofBytes, java.nio.charset.StandardCharsets.UTF_8));
                    var proofBody = new org.json.JSONObject(new String(android.util.Base64.decode(frame.getString("canonical"),
                            android.util.Base64.NO_WRAP), java.nio.charset.StandardCharsets.UTF_8));
                    String recordDigest = proofBody.getString("recordDigest");
                    assertThrows(Exception.class, () -> KanataDurableTxControl.resumeInterruptedOrdinaryLegacyMigrationRehearsal(
                            host, test, lock, sqliteEpoch, writerEpoch, claim, verifier, "wrong-fixture".toCharArray(), kek, guard));
                    assertFalse(java.nio.file.Files.exists(headPath));
                    String mac = frame.getString("macHex");
                    frame.put("macHex", (mac.charAt(0) == '0' ? "1" : "0") + mac.substring(1));
                    try {
                        java.nio.file.Files.write(proofPath, frame.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        assertThrows(Exception.class, () -> KanataDurableTxControl.resumeInterruptedOrdinaryLegacyMigrationRehearsal(
                                host, test, lock, sqliteEpoch, writerEpoch, claim, verifier, password, kek, guard));
                        assertFalse(java.nio.file.Files.exists(headPath));
                    } finally { java.nio.file.Files.write(proofPath, proofBytes); }
                    state = KanataDurableTxControl.resumeInterruptedOrdinaryLegacyMigrationRehearsal(
                            host, test, lock, sqliteEpoch, writerEpoch, claim, verifier, password, kek, guard);
                    assertEquals(recordDigest, state.headRecord.recordDigest);
                    assertArrayEquals(installBytes, java.nio.file.Files.readAllBytes(installPath));
                    assertArrayEquals(proofBytes, java.nio.file.Files.readAllBytes(proofPath));
                    assertThrows(Exception.class, () -> KanataDurableTxControl.resumeInterruptedOrdinaryLegacyMigrationRehearsal(
                            host, test, lock, sqliteEpoch, writerEpoch, claim, verifier, password, kek, guard));
                    reportPhase("ordinaryNativeLegacyAuthenticatedResumePid");
                }
                assertTrue(state.initialized);
                assertTrue(state.blocked);
                assertEquals("P7_ORDINARY_LEGACY_MIGRATION_VETO", state.reasonCode);
                assertThrows(KanataDurableTxControl.TxControlException.class,
                        () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(host));
                assertEquals(claim.registration.generationId, state.headRecord.activeGenerationId);
                assertThrows(Exception.class, () -> KanataDurableTxControl.verifyPublishedOrdinaryLegacyMigrationRehearsal(host,
                        test, lock, sqliteEpoch, writerEpoch, claim, verifier, "wrong-fixture".toCharArray(), kek, guard));
                KanataDurableTxControl.verifyPublishedOrdinaryLegacyMigrationRehearsal(host,
                        test, lock, sqliteEpoch, writerEpoch, claim, verifier, password, kek, guard);

                var proofFile = new java.io.File(root, "ordinary-legacy-migration-proof.v1").toPath();
                byte[] originalProof = java.nio.file.Files.readAllBytes(proofFile);
                byte[] originalHead = java.nio.file.Files.readAllBytes(new java.io.File(root, "head.json").toPath());
                var frame = new org.json.JSONObject(new String(originalProof, java.nio.charset.StandardCharsets.UTF_8));
                String mac = frame.getString("macHex");
                frame.put("macHex", (mac.charAt(0) == '0' ? "1" : "0") + mac.substring(1));
                try {
                    java.nio.file.Files.write(proofFile, frame.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    var refused = KanataDurableTxControl.probe(host, root, null, null);
                    assertTrue(refused.blocked);
                    assertEquals("P7_LEGACY_MIGRATION_BINDING_INVALID", refused.reasonCode);
                    assertThrows(Exception.class, () -> KanataDurableTxControl.verifyPublishedOrdinaryLegacyMigrationRehearsal(host,
                            test, lock, sqliteEpoch, writerEpoch, claim, verifier, password, kek, guard));
                } finally { java.nio.file.Files.write(proofFile, originalProof); }
                KanataDurableTxControl.verifyPublishedOrdinaryLegacyMigrationRehearsal(host,
                        test, lock, sqliteEpoch, writerEpoch, claim, verifier, password, kek, guard);
                assertArrayEquals(originalHead, java.nio.file.Files.readAllBytes(new java.io.File(root, "head.json").toPath()));
                snapshot.verifyAll();
                reportPhase("ordinaryNativeLegacyPublishedColdReadbackPid");
            }
        } finally {
            active.set(false);
            java.util.Arrays.fill(password, '\0');
            java.util.Arrays.fill(kek, (byte) 0);
        }
    }

    @Test public void legacyMigratedBusinessConversation() throws Exception {
        var host = requireDisposableOrdinaryContext();
        var test = InstrumentationRegistry.getInstrumentation().getContext();
        int prior = Integer.parseInt(InstrumentationRegistry.getArguments().getString("p7PriorFixturePid"));
        assertNotEquals(prior, android.os.Process.myPid());
        var root = KanataDurableTxControl.defaultControlRoot(host);
        var prefs = host.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,
                android.content.Context.MODE_PRIVATE);
        String verifier = KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll());
        char[] password = "字🙂-test-only".toCharArray();
        assertTrue(KanataP7PersistedAuthProbe.verifyValue(verifier, password));
        String salt = KanataP7LegacyMigrationCandidate.readSaltForKdf(host, test);
        byte[] kek = KanataP7NativeCredentialKdf.derive(password, salt);
        String auth = KanataP7LegacyMigrationCandidate.authDigest(verifier);
        var active = new java.util.concurrent.atomic.AtomicBoolean(true);
        try {
            KanataSqlitePlugin.closeAdmission();
            long sqliteEpoch = KanataSqlitePlugin.getAdmissionBarrierEpoch();
            KanataDurableWriterCoordinator.closeAdmission();
            long writerEpoch = KanataDurableWriterCoordinator.getBarrierEpoch();
            KanataSqlitePlugin.drainAndRevokeAllInstances();
            KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
            try (var lock = KanataDurableTxControl.acquireControlLock(root.getCanonicalFile())) {
                Runnable guard = () -> {
                    if (!active.get() || !KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(sqliteEpoch)
                            || !KanataDurableWriterCoordinator.isClosedAndDrainedAt(writerEpoch)
                            || !verifier.equals(KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll()))) throw new IllegalStateException();
                    try {
                        var live = android.system.Os.lstat(lock.lockFile.getPath());
                        if (live.st_dev != lock.dev || live.st_ino != lock.ino) throw new IllegalStateException();
                    } catch (Exception e) { throw new IllegalStateException(); }
                };
                var source = new KanataP7LegacyMigrationSource(host, guard, 2 * 1024 * 1024);
                var snapshot = KanataP7LegacyMigrationSnapshot.open(source, password, 10, 100);
                var claim = KanataP7LegacyMigrationCandidate.reopenAfterPublication(host, test, lock, snapshot, auth, salt, kek, guard);
                var before = KanataDurableTxControl.probe(host, root, null, null);
                assertTrue(before.blocked);
                assertEquals("P7_ORDINARY_LEGACY_MIGRATION_VETO", before.reasonCode);
                org.json.JSONObject fixture;
                try (var in = test.getAssets().open("kanata-p7-migrated-chat-fixture.json")) {
                    fixture = new org.json.JSONObject(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                }
                var read = fixtureRead(fixture);
                var turn = fixtureTurn(fixture);
                boolean activate = "true".equals(InstrumentationRegistry.getArguments().getString("p7MigratedWrite"));
                assertThrows(Exception.class, () -> KanataDurableTxControl.runMigratedConversationRehearsal(host, test, lock,
                        sqliteEpoch, writerEpoch, claim, verifier, "wrong-fixture".toCharArray(), kek, guard, activate, read, null));
                if (activate) {
                    Object earlier = KanataDurableTxControl.runMigratedConversationRehearsal(host, test, lock,
                            sqliteEpoch, writerEpoch, claim, verifier, password, kek, guard, true, read, null);
                    var originalRows = migratedRows(earlier);
                    assertFalse(originalRows.isEmpty());
                    assertFalse(originalRows.stream().anyMatch(row -> ORDINARY_NATIVE_MESSAGE_ID.equals(row.get("id"))));
                    Object wrote = KanataDurableTxControl.runMigratedConversationRehearsal(host, test, lock,
                            sqliteEpoch, writerEpoch, claim, verifier, password, kek, guard, false, null, turn);
                    assertTrue(wrote instanceof KanataP7NativeTurnWrite.Receipt);
                    assertEquals(ORDINARY_NATIVE_MESSAGE_ID, ((KanataP7NativeTurnWrite.Receipt) wrote).sourceId());
                    assertThrows(Exception.class, () -> KanataDurableTxControl.runMigratedConversationRehearsal(host, test, lock,
                            sqliteEpoch, writerEpoch, claim, verifier, password, kek, guard, false, null, turn));
                    var otherTurn = new KanataP7NativeTurnWrite.Turn("different-world", turn.conversation(),
                            turn.conversationRevision(), turn.sender(), turn.senderName(), "migrated-cross-world-rejected",
                            1, false, "not committed", "migrated-cross-world-turn", System.currentTimeMillis(), null, null, null);
                    assertThrows(Exception.class, () -> KanataDurableTxControl.runMigratedConversationRehearsal(host, test, lock,
                            sqliteEpoch, writerEpoch, claim, verifier, password, kek, guard, false, null, otherTurn));
                }
                Object readback = KanataDurableTxControl.runMigratedConversationRehearsal(host, test, lock,
                        sqliteEpoch, writerEpoch, claim, verifier, password, kek, guard, false, read, null);
                var rows = migratedRows(readback);
                assertTrue(rows.size() > 1);
                assertEquals(1L, rows.stream().filter(row -> ORDINARY_NATIVE_MESSAGE_ID.equals(row.get("id"))
                        && ORDINARY_NATIVE_MESSAGE_TEXT.equals(row.get("text")) && "user".equals(row.get("role"))).count());
                var other = KanataP7NativeChatCommand.parse(java.util.Map.of("type", "readConversation",
                        "worldId", "different-world", "conversationId", read.conversationId()));
                assertTrue(migratedRows(KanataDurableTxControl.runMigratedConversationRehearsal(host, test, lock,
                        sqliteEpoch, writerEpoch, claim, verifier, password, kek, guard, false, other, null)).isEmpty());
                snapshot.verifyAll();
                var after = KanataDurableTxControl.probe(host, root, null, null);
                assertTrue(after.blocked);
                assertEquals("P7_ORDINARY_LEGACY_MIGRATION_VETO", after.reasonCode);
                assertEquals(before.headRecord.recordDigest, after.headRecord.recordDigest);
                assertThrows(KanataDurableTxControl.TxControlException.class,
                        () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(host));
                reportPhase(activate ? "ordinaryMigratedNativeTurnWrittenPid" : "ordinaryMigratedNativeTurnColdReadbackPid");
            }
        } finally {
            active.set(false);
            java.util.Arrays.fill(password, '\0');
            java.util.Arrays.fill(kek, (byte) 0);
        }
    }

    @SuppressWarnings("unchecked")
    private static java.util.List<java.util.Map<String,Object>> migratedRows(Object value) {
        assertTrue(value instanceof java.util.Map);
        var response = (java.util.Map<String,Object>) value;
        assertEquals("OK", response.get("state"));
        var data = (java.util.Map<String,Object>) response.get("data");
        return (java.util.List<java.util.Map<String,Object>>) data.get("messages");
    }

    private static final String MIGRATED_NATIVE_SESSION_MESSAGE = "ordinary-migrated-native-session-message";
    private static final String MIGRATED_NATIVE_SESSION_TEXT = "迁移后原生会话连续写入";

    @Test public void legacyMigratedForegroundSession() throws Exception {
        var context = requireDisposableOrdinaryContext();
        var assets = InstrumentationRegistry.getInstrumentation().getContext();
        int prior = Integer.parseInt(InstrumentationRegistry.getArguments().getString("p7PriorFixturePid"));
        assertNotEquals(prior, Process.myPid());
        var root = KanataDurableTxControl.defaultControlRoot(context);
        var before = KanataDurableTxControl.probe(context, root, null, null);
        assertTrue(before.blocked);
        assertEquals("P7_ORDINARY_LEGACY_MIGRATION_VETO", before.reasonCode);
        org.json.JSONObject fixture;
        try (var in = assets.getAssets().open("kanata-p7-migrated-chat-fixture.json")) {
            fixture = new org.json.JSONObject(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        }
        var read = fixtureRead(fixture);
        var turn = new KanataP7NativeTurnWrite.Turn(fixture.getString("worldId"), fixture.getString("conversationId"),
                fixture.getLong("conversationRevision"), fixture.getString("senderId"), fixture.getString("senderName"),
                MIGRATED_NATIVE_SESSION_MESSAGE, 1, false, MIGRATED_NATIVE_SESSION_TEXT,
                "ordinary-migrated-session-turn", System.currentTimeMillis(), null, null, null);
        boolean writing = "true".equals(InstrumentationRegistry.getArguments().getString("p7MigratedSessionWrite"));
        try (var ui = androidx.test.core.app.ActivityScenario.launch(MainActivity.class)) {
            long[] epochs = closeBothOrdinaryWriters();
            var host = new java.util.concurrent.atomic.AtomicReference<KanataP7OrdinaryNativeReadHost>();
            ui.onActivity(activity -> {
                try { host.set(new KanataP7OrdinaryNativeReadHost(activity, assets, true, epochs[0], epochs[1])); }
                catch (Exception failure) { throw new AssertionError(failure); }
            });
            var old = host.get();
            assertNull(nativeConversation(ui, old, read));
            assertNull(nativeMigratedWrite(ui, old, turn));
            assertFalse(nativeAuth(ui, old, null));
            assertFalse(nativeAuth(ui, old, "wrong-fixture-password"));
            assertTrue(nativeAuth(ui, old, "字🙂-test-only"));
            var first = nativeConversation(ui, old, read);
            assertTrue(migratedRows(first).stream().anyMatch(row -> ORDINARY_NATIVE_MESSAGE_ID.equals(row.get("id"))));
            assertEquals(first, nativeConversation(ui, old, read));
            if (writing) {
                assertFalse(migratedRows(first).stream().anyMatch(row -> MIGRATED_NATIVE_SESSION_MESSAGE.equals(row.get("id"))));
                var saved = nativeMigratedWrite(ui, old, turn);
                assertNotNull(saved);
                assertEquals(MIGRATED_NATIVE_SESSION_MESSAGE, saved.sourceId());
            }
            assertMigratedSessionMessage(nativeConversation(ui, old, read));
            ui.moveToState(androidx.lifecycle.Lifecycle.State.STARTED);
            old.awaitDrained(60, java.util.concurrent.TimeUnit.SECONDS);
            ui.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED);
            assertNull(nativeConversation(ui, old, read));
            assertNull(nativeMigratedWrite(ui, old, turn));
            ui.onActivity(activity -> {
                assertNull(old.prompt());
                try { host.set(new KanataP7OrdinaryNativeReadHost(activity, assets, true, epochs[0], epochs[1])); }
                catch (Exception failure) { throw new AssertionError(failure); }
            });
            assertNull(nativeConversation(ui, host.get(), read));
            assertTrue(nativeAuth(ui, host.get(), "字🙂-test-only"));
            assertMigratedSessionMessage(nativeConversation(ui, host.get(), read));
            ui.onActivity(activity -> host.get().close());
            host.get().awaitDrained(60, java.util.concurrent.TimeUnit.SECONDS);
        }
        var after = KanataDurableTxControl.probe(context, root, null, null);
        assertTrue(after.blocked);
        assertEquals("P7_ORDINARY_LEGACY_MIGRATION_VETO", after.reasonCode);
        assertEquals(before.headRecord.recordDigest, after.headRecord.recordDigest);
        assertThrows(KanataDurableTxControl.TxControlException.class,
                () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        reportPhase(writing ? "ordinaryMigratedForegroundSessionWrittenPid" : "ordinaryMigratedForegroundSessionColdPid");
    }

    private static void assertMigratedSessionMessage(Object reply) {
        var rows = migratedRows(reply);
        assertTrue(rows.size() > 2);
        assertEquals(1L, rows.stream().filter(row -> MIGRATED_NATIVE_SESSION_MESSAGE.equals(row.get("id"))
                && MIGRATED_NATIVE_SESSION_TEXT.equals(row.get("text")) && "user".equals(row.get("role"))).count());
        assertTrue(rows.stream().anyMatch(row -> ORDINARY_NATIVE_MESSAGE_ID.equals(row.get("id"))));
    }

    private static KanataP7NativeTurnWrite.Receipt nativeMigratedWrite(
            androidx.test.core.app.ActivityScenario<MainActivity> ui, KanataP7OrdinaryNativeReadHost host,
            KanataP7NativeTurnWrite.Turn turn) throws Exception {
        var future = new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CompletableFuture<KanataP7NativeTurnWrite.Receipt>>();
        ui.onActivity(activity -> future.set(host.writeMigratedTurn(turn)));
        return future.get().get(60, java.util.concurrent.TimeUnit.SECONDS);
    }

    @Test public void legacyMigratedRotationPreparation() throws Exception {
        var context = requireDisposableOrdinaryContext();
        var assets = InstrumentationRegistry.getInstrumentation().getContext();
        assertNotEquals(Integer.parseInt(InstrumentationRegistry.getArguments().getString("p7PriorFixturePid")), Process.myPid());
        var root = KanataDurableTxControl.defaultControlRoot(context);
        var before = KanataDurableTxControl.probe(context, root, null, null);
        assertEquals("P7_ORDINARY_LEGACY_MIGRATION_VETO", before.reasonCode);
        var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,
                android.content.Context.MODE_PRIVATE);
        var originalPrefs = new java.util.HashMap<>(prefs.getAll());
        var primary = context.getFilesDir().toPath().resolve("formyself/kanata-v1.enc");
        byte[] legacy = java.nio.file.Files.readAllBytes(primary);
        byte[] head = java.nio.file.Files.readAllBytes(new File(root, "head.json").toPath());
        var currentDb = KanataDurableTxControl.generationDbFile(root, before.headRecord.activeGenerationId);
        String originalHash = KanataDurableTxControl.sha256FileHex(currentDb);
        long[] epochs = closeBothOrdinaryWriters();
        char[] old = "字🙂-test-only".toCharArray(), next = "轮换🙂-next-only".toCharArray();
        boolean prepare = "true".equals(InstrumentationRegistry.getArguments().getString("p7MigratedRotationPrepare"));
        try {
            if (prepare) {
                assertThrows(Exception.class, () -> KanataDurableTxControl.prepareMigratedRotationRehearsal(context, assets,
                        "wrong-fixture".toCharArray(), next, epochs[0], epochs[1]));
                assertFalse(new File(root, "ordinary-migrated-rotation.pending").exists());
                KanataDurableTxControl.prepareMigratedRotationRehearsal(context, assets, old, next, epochs[0], epochs[1]);
                assertThrows(Exception.class, () -> KanataDurableTxControl.prepareMigratedRotationRehearsal(context, assets,
                        old, next, epochs[0], epochs[1]));
            }
            assertTrue(new File(root, "ordinary-migrated-rotation.pending").isFile());
            assertNull(KanataDurableTxControl.openMigratedConversationSession(context, assets, old, epochs[0], epochs[1], () -> true));
            assertThrows(Exception.class, () -> KanataDurableTxControl.verifyPreparedMigratedRotationRehearsal(context, assets,
                    old, "wrong-fixture".toCharArray(), epochs[0], epochs[1]));
            var target = KanataDurableTxControl.verifyPreparedMigratedRotationRehearsal(context, assets,
                    old, next, epochs[0], epochs[1]);
            assertEquals(originalHash, target.dbSha256Hex);
            assertNotEquals(before.headRecord.activeGenerationId, target.generationId);
            if (!prepare) {
                var path = new File(root, "ordinary-migrated-rotation-prepared.v1").toPath();
                byte[] original = java.nio.file.Files.readAllBytes(path);
                var changed = new org.json.JSONObject(new String(original, java.nio.charset.StandardCharsets.UTF_8));
                String mac = changed.getString("macHex");
                changed.put("macHex", (mac.charAt(0) == '0' ? "1" : "0") + mac.substring(1));
                try {
                    java.nio.file.Files.write(path, changed.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    assertThrows(Exception.class, () -> KanataDurableTxControl.verifyPreparedMigratedRotationRehearsal(
                            context, assets, old, next, epochs[0], epochs[1]));
                } finally { java.nio.file.Files.write(path, original); }
                assertEquals(target.generationId, KanataDurableTxControl.verifyPreparedMigratedRotationRehearsal(
                        context, assets, old, next, epochs[0], epochs[1]).generationId);
            }
            org.json.JSONObject fixture, catalog;
            try (var in = assets.getAssets().open("kanata-p7-migrated-chat-fixture.json")) {
                fixture = new org.json.JSONObject(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            }
            try (var in = context.getAssets().open("kanata-sqlite-catalog.json")) {
                catalog = new org.json.JSONObject(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            }
            try (var key = KanataP7NativeReadOnlyOpenKey.deriveOutsideLock(next, KanataKeyEnvelope.readHeader(
                    new android.util.AtomicFile(KanataDurableTxControl.generationEnvelopeFile(root, target.generationId))));
                 var db = key.openPinnedReadOnly(KanataDurableTxControl.generationDbFile(root, target.generationId))) {
                assertMigratedSessionMessage(KanataP7NativeConversationQuery.read(db, catalog, fixtureRead(fixture)));
            }
            assertEquals(originalPrefs, prefs.getAll());
            assertTrue(KanataP7PersistedAuthProbe.verifyValue(KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll()), old));
            assertFalse(KanataP7PersistedAuthProbe.verifyValue(KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll()), next));
            assertArrayEquals(legacy, java.nio.file.Files.readAllBytes(primary));
            assertArrayEquals(head, java.nio.file.Files.readAllBytes(new File(root, "head.json").toPath()));
            assertEquals(originalHash, KanataDurableTxControl.sha256FileHex(currentDb));
            assertThrows(KanataDurableTxControl.TxControlException.class,
                    () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
            reportPhase(prepare ? "ordinaryMigratedRotationPreparedPid" : "ordinaryMigratedRotationPreparedColdPid");
        } finally { java.util.Arrays.fill(old, '\0'); java.util.Arrays.fill(next, '\0'); }
    }

    @Test public void legacyMigratedRotationDecisionRecovery() throws Exception {
        var context = requireDisposableOrdinaryContext();
        var assets = InstrumentationRegistry.getInstrumentation().getContext();
        assertNotEquals(Integer.parseInt(InstrumentationRegistry.getArguments().getString("p7PriorFixturePid")), Process.myPid());
        String phase = InstrumentationRegistry.getArguments().getString("p7MigratedRotationPhase");
        boolean rollback = "true".equals(InstrumentationRegistry.getArguments().getString("p7MigratedRotationRollback"));
        var root = KanataDurableTxControl.defaultControlRoot(context);
        var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, android.content.Context.MODE_PRIVATE);
        var original = new java.util.HashMap<>(prefs.getAll());
        var primary = context.getFilesDir().toPath().resolve("formyself/kanata-v1.enc");
        byte[] legacy = java.nio.file.Files.readAllBytes(primary);
        char[] old = "字🙂-test-only".toCharArray(), next = "轮换🙂-next-only".toCharArray();
        var before = KanataDurableTxControl.probe(context, root, null, null);
        assertTrue(before.blocked);
        long[] epochs = closeBothOrdinaryWriters();
        try {
            KanataDurableTxControl.ControlRecord after;
            switch (phase) {
                case "decide":
                    assertEquals("P7_ORDINARY_LEGACY_MIGRATION_VETO", before.reasonCode);
                    assertThrows(Exception.class, () -> KanataDurableTxControl.decidePreparedMigratedRotationRehearsal(
                            context, assets, old, "wrong-fixture".toCharArray(), epochs[0], epochs[1], rollback));
                    after = KanataDurableTxControl.decidePreparedMigratedRotationRehearsal(context, assets,
                            old, next, epochs[0], epochs[1], rollback);
                    assertEquals(rollback ? KanataDurableTxControl.STATE_PREPARED : KanataDurableTxControl.STATE_DECISION, after.state);
                    assertEquals(rollback ? KanataDurableTxControl.DIR_NONE : KanataDurableTxControl.DIR_TARGET, after.decisionDirection);
                    assertEquals(original, prefs.getAll());
                    reportPhase("ordinaryMigratedRotationDurableDecisionPid");
                    break;
                case "replay":
                    if (rollback) {
                        assertEquals(KanataDurableTxControl.STATE_PREPARED, before.headRecord.state);
                        assertThrows(Exception.class, () -> KanataDurableTxControl.recoverUndecidedMigratedRotationPrevious(
                                context, assets, "wrong-fixture".toCharArray(), epochs[0], epochs[1]));
                        assertEquals(before.headRecord.recordDigest, KanataDurableTxControl.probe(context, root, null, null).headRecord.recordDigest);
                        after = KanataDurableTxControl.recoverUndecidedMigratedRotationPrevious(context, assets, old, epochs[0], epochs[1]);
                        assertEquals(KanataDurableTxControl.STATE_FINALIZED, after.state);
                        assertEquals(KanataDurableTxControl.DIR_PREVIOUS, after.decisionDirection);
                        assertEquals(original, prefs.getAll());
                    } else {
                        assertEquals(KanataDurableTxControl.STATE_DECISION, before.headRecord.state);
                        assertEquals(KanataDurableTxControl.DIR_TARGET, before.headRecord.decisionDirection);
                        assertThrows(Exception.class, () -> KanataDurableTxControl.recoverUndecidedMigratedRotationPrevious(
                                context, assets, old, epochs[0], epochs[1]));
                        assertThrows(Exception.class, () -> KanataDurableTxControl.replayDecidedMigratedRotationRehearsal(
                                context, assets, "wrong-fixture".toCharArray(), epochs[0], epochs[1], false));
                        assertThrows(Exception.class, () -> KanataDurableTxControl.replayDecidedMigratedRotationRehearsal(
                                context, assets, next, epochs[0], epochs[1], true));
                        assertEquals(original, prefs.getAll());
                        after = KanataDurableTxControl.replayDecidedMigratedRotationRehearsal(context, assets, next, epochs[0], epochs[1], false);
                        assertEquals(before.headRecord.recordDigest, after.recordDigest);
                        String verifier = KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll());
                        assertTrue(KanataP7PersistedAuthProbe.verifyValue(verifier, next));
                        assertFalse(KanataP7PersistedAuthProbe.verifyValue(verifier, old));
                        assertNotEquals(original.get("my_password_vault_encrypted"), prefs.getString("my_password_vault_encrypted", null));
                        assertTrue(KanataP7PreviousVaultReplayProbe.decryptsOrdinaryRehearsalSlots(context, assets, next));
                        var promoted = new java.util.HashMap<>(prefs.getAll());
                        assertEquals(after.recordDigest, KanataDurableTxControl.replayDecidedMigratedRotationRehearsal(
                                context, assets, next, epochs[0], epochs[1], false).recordDigest);
                        assertEquals(promoted, prefs.getAll());
                    }
                    reportPhase("ordinaryMigratedRotationReplayedPid");
                    break;
                case "finalize":
                    if (!rollback) {
                        assertEquals(KanataDurableTxControl.STATE_DECISION, before.headRecord.state);
                        after = KanataDurableTxControl.replayDecidedMigratedRotationRehearsal(context, assets, next, epochs[0], epochs[1], true);
                        assertEquals(KanataDurableTxControl.STATE_FINALIZED, after.state);
                        assertEquals(KanataDurableTxControl.DIR_TARGET, after.decisionDirection);
                    } else {
                        after = before.headRecord;
                        assertEquals(KanataDurableTxControl.STATE_FINALIZED, after.state);
                        assertEquals(KanataDurableTxControl.DIR_PREVIOUS, after.decisionDirection);
                    }
                    assertEquals(original, prefs.getAll());
                    reportPhase("ordinaryMigratedRotationFinalizedPid");
                    break;
                case "cold":
                    after = before.headRecord;
                    assertEquals(KanataDurableTxControl.STATE_FINALIZED, after.state);
                    assertEquals(rollback ? KanataDurableTxControl.DIR_PREVIOUS : KanataDurableTxControl.DIR_TARGET, after.decisionDirection);
                    String verifier = KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll());
                    assertTrue(KanataP7PersistedAuthProbe.verifyValue(verifier, rollback ? old : next));
                    assertFalse(KanataP7PersistedAuthProbe.verifyValue(verifier, rollback ? next : old));
                    assertTrue(KanataP7PreviousVaultReplayProbe.decryptsOrdinaryRehearsalSlots(context, assets, rollback ? old : next));
                    var chosen = rollback ? after.previousGeneration : after.targetGeneration;
                    assertEquals(chosen.generationId, after.activeGenerationId);
                    org.json.JSONObject fixture, catalog;
                    try (var in = assets.getAssets().open("kanata-p7-migrated-chat-fixture.json")) {
                        fixture = new org.json.JSONObject(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                    }
                    try (var in = context.getAssets().open("kanata-sqlite-catalog.json")) {
                        catalog = new org.json.JSONObject(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                    }
                    try (var key = KanataP7NativeReadOnlyOpenKey.deriveOutsideLock(rollback ? old : next,
                            KanataKeyEnvelope.readHeader(new android.util.AtomicFile(
                                    KanataDurableTxControl.generationEnvelopeFile(root, chosen.generationId))));
                         var db = key.openPinnedReadOnly(KanataDurableTxControl.generationDbFile(root, chosen.generationId))) {
                        assertMigratedSessionMessage(KanataP7NativeConversationQuery.read(db, catalog, fixtureRead(fixture)));
                    }
                    assertThrows(Exception.class, () -> KanataDurableTxControl.replayDecidedMigratedRotationRehearsal(
                            context, assets, next, epochs[0], epochs[1], true));
                    assertEquals(original, prefs.getAll());
                    reportPhase("ordinaryMigratedRotationFinalizedColdPid");
                    break;
                default: throw new AssertionError("unknown rotation fixture phase");
            }
            var observed = KanataDurableTxControl.probe(context, root, null, null);
            assertTrue(observed.blocked);
            assertEquals(after.recordDigest, observed.headRecord.recordDigest);
            assertArrayEquals(legacy, java.nio.file.Files.readAllBytes(primary));
            assertThrows(KanataDurableTxControl.TxControlException.class,
                    () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        } finally { java.util.Arrays.fill(old, '\0'); java.util.Arrays.fill(next, '\0'); }
    }

    private static final String ROTATED_SESSION_MESSAGE = "ordinary-rotation-resumed-session-message";
    private static final String ROTATED_SESSION_TEXT = "改密完成后恢复业务写入";

    @Test public void legacyMigratedRotationResumedSession() throws Exception {
        var context = requireDisposableOrdinaryContext();
        var assets = InstrumentationRegistry.getInstrumentation().getContext();
        assertNotEquals(Integer.parseInt(InstrumentationRegistry.getArguments().getString("p7PriorFixturePid")), Process.myPid());
        boolean rollback = "true".equals(InstrumentationRegistry.getArguments().getString("p7MigratedRotationRollback"));
        boolean writing = "true".equals(InstrumentationRegistry.getArguments().getString("p7RotatedSessionWrite"));
        String password = rollback ? "字🙂-test-only" : "轮换🙂-next-only";
        String wrong = rollback ? "轮换🙂-next-only" : "字🙂-test-only";
        var root = KanataDurableTxControl.defaultControlRoot(context);
        var before = KanataDurableTxControl.probe(context, root, null, null);
        assertEquals("P7_MIGRATED_ROTATION_FINALIZED_VETO", before.reasonCode);
        assertEquals(rollback ? KanataDurableTxControl.DIR_PREVIOUS : KanataDurableTxControl.DIR_TARGET, before.headRecord.decisionDirection);
        var chosen = rollback ? before.headRecord.previousGeneration : before.headRecord.targetGeneration;
        var unchosen = rollback ? before.headRecord.targetGeneration : before.headRecord.previousGeneration;
        var chosenDb = KanataDurableTxControl.generationDbFile(root, chosen.generationId);
        var unchosenDb = KanataDurableTxControl.generationDbFile(root, unchosen.generationId);
        String unchosenHash = KanataDurableTxControl.sha256FileHex(unchosenDb);
        byte[] oldLegacy = java.nio.file.Files.readAllBytes(context.getFilesDir().toPath().resolve("formyself/kanata-v1.enc"));
        org.json.JSONObject fixture;
        try (var in = assets.getAssets().open("kanata-p7-migrated-chat-fixture.json")) {
            fixture = new org.json.JSONObject(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        }
        var scope = fixtureRead(fixture);
        var turn = new KanataP7NativeTurnWrite.Turn(fixture.getString("worldId"), fixture.getString("conversationId"),
                fixture.getLong("conversationRevision"), fixture.getString("senderId"), fixture.getString("senderName"),
                ROTATED_SESSION_MESSAGE, 1, false, ROTATED_SESSION_TEXT,
                "ordinary-rotation-resumed-turn", System.currentTimeMillis(), null, null, null);
        try (var ui = androidx.test.core.app.ActivityScenario.launch(MainActivity.class)) {
            long[] epochs = closeBothOrdinaryWriters();
            var ref = new java.util.concurrent.atomic.AtomicReference<KanataP7OrdinaryNativeReadHost>();
            ui.onActivity(activity -> {
                try { ref.set(new KanataP7OrdinaryNativeReadHost(activity, assets, true, epochs[0], epochs[1])); }
                catch (Exception failure) { throw new AssertionError(failure); }
            });
            var host = ref.get();
            assertNull(nativeConversation(ui, host, scope));
            assertNull(nativeMigratedWrite(ui, host, turn));
            assertFalse(nativeAuth(ui, host, wrong));
            assertTrue(nativeAuth(ui, host, password));
            var initial = nativeConversation(ui, host, scope);
            assertMigratedSessionMessage(initial);
            if (writing) {
                assertFalse(migratedRows(initial).stream().anyMatch(row -> ROTATED_SESSION_MESSAGE.equals(row.get("id"))));
                var receipt = nativeMigratedWrite(ui, host, turn);
                assertNotNull(receipt);
                assertEquals(ROTATED_SESSION_MESSAGE, receipt.sourceId());
            }
            var reply = nativeConversation(ui, host, scope);
            assertMigratedSessionMessage(reply);
            assertEquals(1L, migratedRows(reply).stream().filter(row -> ROTATED_SESSION_MESSAGE.equals(row.get("id"))
                    && ROTATED_SESSION_TEXT.equals(row.get("text"))).count());
            ui.moveToState(androidx.lifecycle.Lifecycle.State.STARTED);
            host.awaitDrained(60, java.util.concurrent.TimeUnit.SECONDS);
            ui.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED);
            assertNull(nativeConversation(ui, host, scope));
            assertNull(nativeMigratedWrite(ui, host, turn));
            ui.onActivity(activity -> {
                try { ref.set(new KanataP7OrdinaryNativeReadHost(activity, assets, true, epochs[0], epochs[1])); }
                catch (Exception failure) { throw new AssertionError(failure); }
            });
            assertTrue(nativeAuth(ui, ref.get(), password));
            assertEquals(reply, nativeConversation(ui, ref.get(), scope));
            ui.onActivity(activity -> ref.get().close());
            ref.get().awaitDrained(60, java.util.concurrent.TimeUnit.SECONDS);
        }
        var after = KanataDurableTxControl.probe(context, root, null, null);
        assertTrue(after.blocked);
        assertEquals("P7_MIGRATED_ROTATION_FINALIZED_VETO", after.reasonCode);
        assertEquals(before.headRecord.recordDigest, after.headRecord.recordDigest);
        assertNotEquals(chosen.dbSha256Hex, KanataDurableTxControl.sha256FileHex(chosenDb));
        assertEquals(unchosenHash, KanataDurableTxControl.sha256FileHex(unchosenDb));
        assertArrayEquals(oldLegacy, java.nio.file.Files.readAllBytes(context.getFilesDir().toPath().resolve("formyself/kanata-v1.enc")));
        assertThrows(KanataDurableTxControl.TxControlException.class,
                () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        reportPhase(writing ? "ordinaryRotatedSessionWrittenPid" : "ordinaryRotatedSessionColdPid");
    }

    private static final String PRIVATE_REPLY_SOURCE = "原生回复专项：新来源";
    private static String privateReplySourceId(Object value, String content) {
        var rows = migratedRows(value).stream()
                .filter(row -> "user".equals(row.get("role")) && content.equals(row.get("text"))).collect(java.util.stream.Collectors.toList());
        assertEquals(1, rows.size());
        return (String) rows.get(0).get("id");
    }

    /** Native-only synthetic response, after the existing actual Settings and UI
     * tests finish. No model, API key or renderer-side assistant insert. */
    @Test public void restoredNativePrivateReplyRehearsal() throws Exception {
        var context = requireDisposableOrdinaryContext();
        var assets = InstrumentationRegistry.getInstrumentation().getContext();
        var args = InstrumentationRegistry.getArguments();
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")), Process.myPid());
        boolean rollback = "true".equals(args.getString("p7MigratedRotationRollback"));
        boolean cold = "true".equals(args.getString("p7PrivateReplyCold"));
        char[] password = (rollback ? "字🙂-test-only" : "轮换🙂-next-only").toCharArray();
        char[] wrong = (rollback ? "轮换🙂-next-only" : "字🙂-test-only").toCharArray();
        var root = KanataDurableTxControl.defaultControlRoot(context);
        var before = KanataDurableTxControl.probe(context, root, null, null);
        assertEquals("P7_MIGRATED_RESTORE_FINALIZED_VETO", before.reasonCode);
        var unchosen = rollback ? before.headRecord.targetGeneration : before.headRecord.previousGeneration;
        var unchosenDb = KanataDurableTxControl.generationDbFile(root, unchosen.generationId);
        String unchosenHash = KanataDurableTxControl.sha256FileHex(unchosenDb);
        var oldLegacy = java.nio.file.Files.readAllBytes(context.getFilesDir().toPath().resolve("formyself/kanata-v1.enc"));
        org.json.JSONObject fixture;
        try (var in = assets.getAssets().open("kanata-p7-migrated-chat-fixture.json")) {
            fixture = new org.json.JSONObject(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        }
        var scope = fixtureRead(fixture);
        String world = scope.worldId(), conversation = scope.conversationId();
        var active = new java.util.concurrent.atomic.AtomicBoolean(true);
        long[] epochs = closeBothOrdinaryWriters();
        try {
            assertNull(KanataDurableTxControl.openRestoredConversationSession(context, assets, wrong,
                    epochs[0], epochs[1], active::get));
            if (!cold) {
                KanataP7NativePrivateReply.Plan stale;
                try (var session = KanataDurableTxControl.openRestoredConversationSession(context, assets, password,
                        epochs[0], epochs[1], active::get)) {
                    assertNotNull(session);
                    var initial = session.execute(scope, null);
                    assertFalse(migratedRows(initial).stream().anyMatch(row -> KanataP7NativePrivateReply.SYNTHETIC_RESPONSE.equals(row.get("text"))));
                    String prior = privateReplySourceId(initial, "实际应用界面保存消息");
                    stale = session.preparePrivateReply(world, conversation, prior);
                    assertEquals(prior, stale.source());
                    assertThrows(Exception.class, () -> session.preparePrivateReply(world, conversation, prior));
                    assertNotNull(session.execute(KanataP7NativeChatCommand.parse(java.util.Map.of(
                            "type","sendMessage","worldId",world,"conversationId",conversation,
                            "text",PRIVATE_REPLY_SOURCE)), null));
                    assertThrows(Exception.class, () -> session.commitPrivateReply(stale));
                }
                try (var session = KanataDurableTxControl.openRestoredConversationSession(context, assets, password,
                        epochs[0], epochs[1], active::get)) {
                    assertNotNull(session);
                    assertThrows(Exception.class, () -> session.commitPrivateReply(stale));
                    var initial = session.execute(scope,null);
                    assertFalse(migratedRows(initial).stream().anyMatch(row -> KanataP7NativePrivateReply.SYNTHETIC_RESPONSE.equals(row.get("text"))));
                    String source = privateReplySourceId(initial, PRIVATE_REPLY_SOURCE);
                    var plan = session.preparePrivateReply(world,conversation,source);
                    assertEquals(PRIVATE_REPLY_SOURCE, plan.sourceText());
                    var forged = new KanataP7NativePrivateReply.Plan(plan.world(),plan.conversation(),
                            plan.conversationRevision(),plan.source(),plan.sourceRevision(),plan.sourceCreatedAt(),
                            plan.sourceText(),plan.turnId(),plan.speaker(),plan.speakerName(),plan.speakerRevision(),plan.deferredClaim());
                    assertEquals(plan,forged);
                    assertThrows(Exception.class, () -> session.commitPrivateReply(forged));
                    var receipt = session.commitPrivateReply(plan);
                    assertEquals(source, receipt.sourceId());
                    assertEquals(plan.speaker(), receipt.speakerId());
                    assertThrows(Exception.class, () -> session.commitPrivateReply(plan));
                    assertEquals(receipt, session.verifyPrivateReplyCold(world,conversation,source));
                }
            } else {
                try (var session = KanataDurableTxControl.openRestoredConversationSession(context, assets, password,
                        epochs[0], epochs[1], active::get)) {
                    assertNotNull(session);
                    var read = session.execute(scope,null);
                    String source = privateReplySourceId(read,PRIVATE_REPLY_SOURCE);
                    var receipt = session.verifyPrivateReplyCold(world,conversation,source);
                    assertEquals(1L,migratedRows(read).stream().filter(row ->
                            receipt.messageId().equals(row.get("id")) && "assistant".equals(row.get("role"))
                                    && KanataP7NativePrivateReply.SYNTHETIC_RESPONSE.equals(row.get("text"))).count());
                    assertThrows(Exception.class, () -> session.preparePrivateReply("different-world",conversation,source));
                }
            }
        } finally {
            active.set(false);
            java.util.Arrays.fill(password,'\0'); java.util.Arrays.fill(wrong,'\0');
        }
        var after = KanataDurableTxControl.probe(context, root, null, null);
        assertEquals("P7_MIGRATED_RESTORE_FINALIZED_VETO", after.reasonCode);
        assertEquals(before.headRecord.recordDigest, after.headRecord.recordDigest);
        assertEquals(unchosenHash, KanataDurableTxControl.sha256FileHex(unchosenDb));
        assertArrayEquals(oldLegacy, java.nio.file.Files.readAllBytes(context.getFilesDir().toPath().resolve("formyself/kanata-v1.enc")));
        assertThrows(KanataDurableTxControl.TxControlException.class, () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        reportPhase(cold ? "ordinaryNativePrivateReplyColdPid" : "ordinaryNativePrivateReplyCommitPid");
    }

    private static final String FULL_CONTEXT_SOURCE = "原生完整上下文专项来源";

    @Test public void restoredNativeFullReplyContextRehearsal() throws Exception {
        var context = requireDisposableOrdinaryContext();
        var assets = InstrumentationRegistry.getInstrumentation().getContext();
        var args = InstrumentationRegistry.getArguments();
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean rollback = "true".equals(args.getString("p7MigratedRotationRollback"));
        boolean cold = "true".equals(args.getString("p7NativeFullContextCold"));
        char[] password = (rollback ? "字🙂-test-only" : "轮换🙂-next-only").toCharArray();
        var root = KanataDurableTxControl.defaultControlRoot(context);
        var before = KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_MIGRATED_RESTORE_FINALIZED_VETO",before.reasonCode);
        var chosen = rollback ? before.headRecord.previousGeneration : before.headRecord.targetGeneration;
        var unchosen = rollback ? before.headRecord.targetGeneration : before.headRecord.previousGeneration;
        var chosenDb = KanataDurableTxControl.generationDbFile(root,chosen.generationId);
        var unchosenDb = KanataDurableTxControl.generationDbFile(root,unchosen.generationId);
        String unchosenHash = KanataDurableTxControl.sha256FileHex(unchosenDb);
        org.json.JSONObject fixture;
        try (var in = assets.getAssets().open("kanata-p7-migrated-chat-fixture.json")) {
            fixture = new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
        }
        var scope = fixtureRead(fixture);
        var active = new java.util.concurrent.atomic.AtomicBoolean(true);
        long[] epochs = closeBothOrdinaryWriters();
        KanataP7NativeReplyContextRehearsal.Proof proof;
        try (var session = KanataDurableTxControl.openRestoredConversationSession(context,assets,password,
                epochs[0],epochs[1],active::get)) {
            assertNotNull(session);
            if (!cold) {
                assertFalse(migratedRows(session.execute(scope,null)).stream()
                        .anyMatch(row -> FULL_CONTEXT_SOURCE.equals(row.get("text"))));
                assertNotNull(session.execute(KanataP7NativeChatCommand.parse(java.util.Map.of(
                        "type","sendMessage","worldId",scope.worldId(),"conversationId",scope.conversationId(),
                        "text",FULL_CONTEXT_SOURCE)),null));
            }
            String source = privateReplySourceId(session.execute(scope,null),FULL_CONTEXT_SOURCE);
            String digestBefore = KanataDurableTxControl.sha256FileHex(chosenDb);
            proof = KanataP7NativeReplyContextRehearsal.read(context,assets,session,scope.worldId(),scope.conversationId(),source);
            assertEquals(digestBefore,KanataDurableTxControl.sha256FileHex(chosenDb));
            assertTrue(proof.history()>0 && proof.prompt()>1 && proof.queries()>0);
        } finally { active.set(false); java.util.Arrays.fill(password,'\0'); }
        var after = KanataDurableTxControl.probe(context,root,null,null);
        assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);
        assertEquals(unchosenHash,KanataDurableTxControl.sha256FileHex(unchosenDb));
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var status = new android.os.Bundle();
        status.putString(cold ? "ordinaryNativeFullReplyContextColdPid" : "ordinaryNativeFullReplyContextPid",String.valueOf(Process.myPid()));
        status.putString("ordinaryNativeFullReplyContextHash",proof.fingerprint());
        status.putString("ordinaryNativeFullReplyContextQueries",String.valueOf(proof.queries()));
        InstrumentationRegistry.getInstrumentation().sendStatus(0,status);
    }

    @Test public void restoredNativeFullReplyCommitRehearsal() throws Exception {
        var context=requireDisposableOrdinaryContext();
        var assets=InstrumentationRegistry.getInstrumentation().getContext();
        var args=InstrumentationRegistry.getArguments();
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean rollback="true".equals(args.getString("p7MigratedRotationRollback"));
        boolean cold="true".equals(args.getString("p7NativeFullReplyCold"));
        char[] password=(rollback?"字🙂-test-only":"轮换🙂-next-only").toCharArray();
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_MIGRATED_RESTORE_FINALIZED_VETO",before.reasonCode);
        var chosen=rollback?before.headRecord.previousGeneration:before.headRecord.targetGeneration;
        var unchosen=rollback?before.headRecord.targetGeneration:before.headRecord.previousGeneration;
        var chosenDb=KanataDurableTxControl.generationDbFile(root,chosen.generationId);
        var unchosenDb=KanataDurableTxControl.generationDbFile(root,unchosen.generationId);
        String unchosenHash=KanataDurableTxControl.sha256FileHex(unchosenDb);
        org.json.JSONObject fixture;
        try(var in=assets.getAssets().open("kanata-p7-migrated-chat-fixture.json")){
            fixture=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
        }
        var scope=fixtureRead(fixture);
        String world=scope.worldId(),conversation=scope.conversationId();
        var active=new java.util.concurrent.atomic.AtomicBoolean(true);
        long[] epochs=closeBothOrdinaryWriters();
        String reply;
        try{
            if(!cold){
                String hash=KanataDurableTxControl.sha256FileHex(chosenDb);
                String expected;
                try(var session=KanataDurableTxControl.openRestoredConversationSession(context,assets,password,
                        epochs[0],epochs[1],active::get)){
                    assertNotNull(session);
                    String source=privateReplySourceId(session.execute(scope,null),FULL_CONTEXT_SOURCE);
                    var plan=session.preparePrivateReply(world,conversation,source);
                    expected=KanataP7NativeReplyContextRehearsal.read(context,assets,session,world,conversation,source).fingerprint();
                    String stale=(expected.charAt(0)=='f'?"e":"f")+expected.substring(1);
                    assertThrows(Exception.class,()->KanataP7NativeReplyContextRehearsal.commit(context,assets,session,plan,stale));
                    assertThrows(Exception.class,()->KanataP7NativeReplyContextRehearsal.commit(context,assets,session,plan,expected));
                }
                assertEquals(hash,KanataDurableTxControl.sha256FileHex(chosenDb));
                try(var session=KanataDurableTxControl.openRestoredConversationSession(context,assets,password,
                        epochs[0],epochs[1],active::get)){
                    assertNotNull(session);
                    var initial=session.execute(scope,null);
                    assertFalse(migratedRows(initial).stream().anyMatch(row->"原生完整上下文合成回复".equals(row.get("text"))));
                    String source=privateReplySourceId(initial,FULL_CONTEXT_SOURCE);
                    var plan=session.preparePrivateReply(world,conversation,source);
                    var proof=KanataP7NativeReplyContextRehearsal.read(context,assets,session,world,conversation,source);
                    assertEquals(expected,proof.fingerprint());
                    reply=KanataP7NativeReplyContextRehearsal.commit(context,assets,session,plan,proof.fingerprint()).replyId();
                    assertNotNull(reply);
                    assertEquals(reply,KanataP7NativeReplyContextRehearsal.coldReply(context,assets,session,world,conversation,source));
                    assertThrows(Exception.class,()->KanataP7NativeReplyContextRehearsal.commit(context,assets,session,plan,proof.fingerprint()));
                }
            }else{
                try(var session=KanataDurableTxControl.openRestoredConversationSession(context,assets,password,
                        epochs[0],epochs[1],active::get)){
                    assertNotNull(session);
                    var read=session.execute(scope,null);
                    String source=privateReplySourceId(read,FULL_CONTEXT_SOURCE);
                    reply=KanataP7NativeReplyContextRehearsal.coldReply(context,assets,session,world,conversation,source);
                    assertEquals(1L,migratedRows(read).stream().filter(row->reply.equals(row.get("id"))
                            &&"assistant".equals(row.get("role"))&&"原生完整上下文合成回复".equals(row.get("text"))).count());
                }
            }
        }finally{active.set(false);java.util.Arrays.fill(password,'\0');}
        var after=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);
        assertEquals(unchosenHash,KanataDurableTxControl.sha256FileHex(unchosenDb));
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var status=new android.os.Bundle();
        status.putString(cold?"ordinaryNativeFullReplyColdPid":"ordinaryNativeFullReplyCommitPid",String.valueOf(Process.myPid()));
        status.putString("ordinaryNativeFullReplyId",reply);
        InstrumentationRegistry.getInstrumentation().sendStatus(0,status);
    }

    private static final String RESTORED_SESSION_MESSAGE = "ordinary-restore-resumed-session-message";
    private static final String RESTORED_SESSION_TEXT = "恢复完成后继续业务写入";

    @Test public void legacyMigratedRestoreResumedSession() throws Exception {
        var context = requireDisposableOrdinaryContext();
        var assets = InstrumentationRegistry.getInstrumentation().getContext();
        assertNotEquals(Integer.parseInt(InstrumentationRegistry.getArguments().getString("p7PriorFixturePid")), Process.myPid());
        boolean rollback = "true".equals(InstrumentationRegistry.getArguments().getString("p7MigratedRotationRollback"));
        boolean writing = "true".equals(InstrumentationRegistry.getArguments().getString("p7RestoredSessionWrite"));
        String password = rollback ? "字🙂-test-only" : "轮换🙂-next-only";
        String wrong = rollback ? "轮换🙂-next-only" : "字🙂-test-only";
        var root = KanataDurableTxControl.defaultControlRoot(context);
        var before = KanataDurableTxControl.probe(context, root, null, null);
        assertEquals("P7_MIGRATED_RESTORE_FINALIZED_VETO", before.reasonCode);
        assertEquals(rollback ? KanataDurableTxControl.DIR_PREVIOUS : KanataDurableTxControl.DIR_TARGET, before.headRecord.decisionDirection);
        var chosen = rollback ? before.headRecord.previousGeneration : before.headRecord.targetGeneration;
        var unchosen = rollback ? before.headRecord.targetGeneration : before.headRecord.previousGeneration;
        var chosenDb = KanataDurableTxControl.generationDbFile(root, chosen.generationId);
        var unchosenDb = KanataDurableTxControl.generationDbFile(root, unchosen.generationId);
        String unchosenHash = KanataDurableTxControl.sha256FileHex(unchosenDb);
        byte[] oldLegacy = java.nio.file.Files.readAllBytes(context.getFilesDir().toPath().resolve("formyself/kanata-v1.enc"));
        org.json.JSONObject fixture;
        try (var in = assets.getAssets().open("kanata-p7-migrated-chat-fixture.json")) {
            fixture = new org.json.JSONObject(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        }
        var scope = fixtureRead(fixture);
        var turn = new KanataP7NativeTurnWrite.Turn(fixture.getString("worldId"), fixture.getString("conversationId"),
                fixture.getLong("conversationRevision"), fixture.getString("senderId"), fixture.getString("senderName"),
                RESTORED_SESSION_MESSAGE, 1, false, RESTORED_SESSION_TEXT,
                "ordinary-restore-resumed-turn", System.currentTimeMillis(), null, null, null);
        try (var ui = androidx.test.core.app.ActivityScenario.launch(MainActivity.class)) {
            long[] epochs = closeBothOrdinaryWriters();
            var ref = new java.util.concurrent.atomic.AtomicReference<KanataP7OrdinaryNativeReadHost>();
            ui.onActivity(activity -> {
                try { ref.set(new KanataP7OrdinaryNativeReadHost(activity, assets, true, epochs[0], epochs[1])); }
                catch (Exception failure) { throw new AssertionError(failure); }
            });
            var host = ref.get();
            assertNull(nativeConversation(ui, host, scope));
            assertNull(nativeMigratedWrite(ui, host, turn));
            assertFalse(nativeAuth(ui, host, wrong));
            assertTrue(nativeAuth(ui, host, password));
            var initial = nativeConversation(ui, host, scope);
            assertMigratedSessionMessage(initial);
            assertEquals(1L, migratedRows(initial).stream().filter(row -> ROTATED_SESSION_MESSAGE.equals(row.get("id"))).count());
            assertEquals(rollback ? 1L : 0L, migratedRows(initial).stream()
                    .filter(row -> "ordinary-post-backup-only-message".equals(row.get("id"))).count());
            var otherRead = KanataP7NativeChatCommand.parse(java.util.Map.of("type", "readConversation",
                    "worldId", "different-world", "conversationId", scope.conversationId()));
            assertTrue(migratedRows(nativeConversation(ui, host, otherRead)).isEmpty());
            if (writing) {
                assertFalse(migratedRows(initial).stream().anyMatch(row -> RESTORED_SESSION_MESSAGE.equals(row.get("id"))));
                var receipt = nativeMigratedWrite(ui, host, turn);
                assertNotNull(receipt);
                assertEquals(RESTORED_SESSION_MESSAGE, receipt.sourceId());
            }
            var reply = nativeConversation(ui, host, scope);
            assertMigratedSessionMessage(reply);
            assertEquals(1L, migratedRows(reply).stream().filter(row -> RESTORED_SESSION_MESSAGE.equals(row.get("id"))
                    && RESTORED_SESSION_TEXT.equals(row.get("text"))).count());
            assertEquals(rollback ? 1L : 0L, migratedRows(reply).stream()
                    .filter(row -> "ordinary-post-backup-only-message".equals(row.get("id"))).count());
            assertNull(nativeMigratedWrite(ui, host, turn));
            assertTrue(nativeAuth(ui, host, password));
            var otherTurn = new KanataP7NativeTurnWrite.Turn("different-world", turn.conversation(),
                    turn.conversationRevision(), turn.sender(), turn.senderName(), "restore-cross-world-rejected",
                    1, false, "not committed", "restore-cross-world-turn", System.currentTimeMillis(), null, null, null);
            assertNull(nativeMigratedWrite(ui, host, otherTurn));
            assertTrue(nativeAuth(ui, host, password));
            assertEquals(reply, nativeConversation(ui, host, scope));
            ui.moveToState(androidx.lifecycle.Lifecycle.State.STARTED);
            host.awaitDrained(60, java.util.concurrent.TimeUnit.SECONDS);
            ui.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED);
            assertNull(nativeConversation(ui, host, scope));
            assertNull(nativeMigratedWrite(ui, host, turn));
            ui.onActivity(activity -> {
                try { ref.set(new KanataP7OrdinaryNativeReadHost(activity, assets, true, epochs[0], epochs[1])); }
                catch (Exception failure) { throw new AssertionError(failure); }
            });
            assertTrue(nativeAuth(ui, ref.get(), password));
            assertEquals(reply, nativeConversation(ui, ref.get(), scope));
            ui.onActivity(activity -> ref.get().close());
            ref.get().awaitDrained(60, java.util.concurrent.TimeUnit.SECONDS);
        }
        var after = KanataDurableTxControl.probe(context, root, null, null);
        assertTrue(after.blocked);
        assertEquals("P7_MIGRATED_RESTORE_FINALIZED_VETO", after.reasonCode);
        assertEquals(before.headRecord.recordDigest, after.headRecord.recordDigest);
        assertNotEquals(chosen.dbSha256Hex, KanataDurableTxControl.sha256FileHex(chosenDb));
        assertEquals(unchosenHash, KanataDurableTxControl.sha256FileHex(unchosenDb));
        assertArrayEquals(oldLegacy, java.nio.file.Files.readAllBytes(context.getFilesDir().toPath().resolve("formyself/kanata-v1.enc")));
        assertThrows(KanataDurableTxControl.TxControlException.class,
                () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        reportPhase(writing ? "ordinaryRestoredSessionWrittenPid" : "ordinaryRestoredSessionColdPid");
    }

    private static final String COMMAND_SOURCE_TEXT = "原生授权后的真实命令消息";

    @Test public void ordinaryRestoredRendererCommandSession() throws Exception {
        var context = requireDisposableOrdinaryContext();
        var assets = InstrumentationRegistry.getInstrumentation().getContext();
        var args = InstrumentationRegistry.getArguments();
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")), Process.myPid());
        boolean rollback = "true".equals(args.getString("p7MigratedRotationRollback"));
        boolean writing = "true".equals(args.getString("p7CommandSessionWrite"));
        String password = rollback ? "字🙂-test-only" : "轮换🙂-next-only";
        String wrong = rollback ? "轮换🙂-next-only" : "字🙂-test-only";
        var root = KanataDurableTxControl.defaultControlRoot(context);
        var before = KanataDurableTxControl.probe(context, root, null, null);
        assertEquals("P7_MIGRATED_RESTORE_FINALIZED_VETO", before.reasonCode);
        var unchosen = rollback ? before.headRecord.targetGeneration : before.headRecord.previousGeneration;
        var unchosenDb = KanataDurableTxControl.generationDbFile(root, unchosen.generationId);
        String unchosenHash = KanataDurableTxControl.sha256FileHex(unchosenDb);
        var fixture = new org.json.JSONObject();
        try (var in = assets.getAssets().open("kanata-p7-migrated-chat-fixture.json")) {
            fixture = new org.json.JSONObject(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        }
        String world = fixture.getString("worldId"), conversation = fixture.getString("conversationId");
        var read = java.util.Map.of("type", "readConversation", "worldId", world, "conversationId", conversation);
        var send = java.util.Map.of("type", "sendMessage", "worldId", world, "conversationId", conversation, "text", COMMAND_SOURCE_TEXT);
        var missing = java.util.Map.of("type", "readConversation", "worldId", "different-world", "conversationId", conversation);
        var crossWorld = java.util.Map.of("type", "sendMessage", "worldId", "different-world", "conversationId", conversation, "text", "forbidden");
        var forged = java.util.Map.of("state", "READY", "lease", "invented", "revision", 1);
        try (var ui = androidx.test.core.app.ActivityScenario.launch(MainActivity.class)) {
            long[] epochs = closeBothOrdinaryWriters();
            var ref = new java.util.concurrent.atomic.AtomicReference<KanataP7OrdinaryNativeReadHost>();
            ui.onActivity(activity -> {
                try { ref.set(new KanataP7OrdinaryNativeReadHost(activity, assets, true, epochs[0], epochs[1])); }
                catch (Exception failure) { throw new AssertionError(failure); }
            });
            var host = ref.get();
            assertNull(nativeCommand(ui, host, forged, send));
            assertNull(nativeCommandAdopt(ui, host, wrong));
            var session = nativeCommandAdopt(ui, host, password);
            assertNotNull(session);
            assertEquals(java.util.Set.of("state", "revision", "lease"), session.keySet());
            assertEquals("READY", session.get("state"));
            assertNull(nativeCommand(ui, host, forged, send));
            var stale = new java.util.HashMap<>(session);
            stale.put("revision", ((Number) session.get("revision")).longValue() + 1);
            assertNull(nativeCommand(ui, host, stale, send));
            var extra = new java.util.HashMap<>(send); extra.put("senderId", "forged");
            assertNull(nativeCommand(ui, host, session, extra));
            assertTrue(migratedRows(nativeCommand(ui, host, session, missing)).isEmpty());
            var initial = nativeCommand(ui, host, session, read);
            assertMigratedSessionMessage(initial);
            var oldRows = migratedRows(initial);
            String id = null;
            if (writing) {
                assertTrue(oldRows.stream().noneMatch(row -> COMMAND_SOURCE_TEXT.equals(row.get("text"))));
                var committed = nativeCommand(ui, host, session, send);
                assertNotNull(committed);
                assertEquals("OK", committed.get("state"));
                var data = (java.util.Map<?, ?>) committed.get("data");
                assertEquals(java.util.Set.of("worldId", "conversationId", "messageId"), data.keySet());
                assertEquals(world, data.get("worldId"));
                assertEquals(conversation, data.get("conversationId"));
                id = (String) data.get("messageId");
                assertNotNull(id);
            }
            var reply = nativeCommand(ui, host, session, read);
            var rows = migratedRows(reply);
            var matched = rows.stream().filter(row -> COMMAND_SOURCE_TEXT.equals(row.get("text"))).collect(java.util.stream.Collectors.toList());
            assertEquals(1, matched.size());
            assertEquals("user", matched.get(0).get("role"));
            if (writing) assertEquals(id, matched.get(0).get("id"));
            assertNull(nativeCommand(ui, host, session, crossWorld));
            host.awaitDrained(60, java.util.concurrent.TimeUnit.SECONDS);
            assertNull(nativeCommand(ui, host, session, read));
            ui.onActivity(activity -> {
                try { ref.set(new KanataP7OrdinaryNativeReadHost(activity, assets, true, epochs[0], epochs[1])); }
                catch (Exception failure) { throw new AssertionError(failure); }
            });
            var fresh = nativeCommandAdopt(ui, ref.get(), password);
            assertNotNull(fresh);
            assertNotEquals(session.get("lease"), fresh.get("lease"));
            assertNull(nativeCommand(ui, ref.get(), session, send));
            assertEquals(reply, nativeCommand(ui, ref.get(), fresh, read));
            ui.moveToState(androidx.lifecycle.Lifecycle.State.STARTED);
            ref.get().awaitDrained(60, java.util.concurrent.TimeUnit.SECONDS);
            ui.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED);
            assertNull(nativeCommand(ui, ref.get(), fresh, send));
        }
        var after = KanataDurableTxControl.probe(context, root, null, null);
        assertEquals(before.headRecord.recordDigest, after.headRecord.recordDigest);
        assertEquals("P7_MIGRATED_RESTORE_FINALIZED_VETO", after.reasonCode);
        assertEquals(unchosenHash, KanataDurableTxControl.sha256FileHex(unchosenDb));
        assertThrows(KanataDurableTxControl.TxControlException.class,
                () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        reportPhase(writing ? "ordinaryRendererCommandWritePid" : "ordinaryRendererCommandColdPid");
    }

    private static java.util.Map<String, Object> nativeCommandAdopt(
            androidx.test.core.app.ActivityScenario<MainActivity> ui, KanataP7OrdinaryNativeReadHost host,
            String password) throws Exception {
        var future = new java.util.concurrent.atomic.AtomicReference<
                java.util.concurrent.CompletableFuture<java.util.Map<String, Object>>>();
        ui.onActivity(activity -> {
            var adoption = host.adoptCommandSession();
            assertNotNull(adoption);
            assertNull(host.adoptCommandSession());
            future.set(adoption.response());
            var field = findNativeField(adoption.dialog().getWindow().getDecorView());
            assertNotNull(field);
            field.setText(password);
            adoption.dialog().getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
        });
        return future.get().get(60, java.util.concurrent.TimeUnit.SECONDS);
    }

    private static java.util.Map<String, Object> nativeCommand(
            androidx.test.core.app.ActivityScenario<MainActivity> ui, KanataP7OrdinaryNativeReadHost host,
            java.util.Map<?, ?> session, java.util.Map<?, ?> command) throws Exception {
        var future = new java.util.concurrent.atomic.AtomicReference<
                java.util.concurrent.CompletableFuture<java.util.Map<String, Object>>>();
        ui.onActivity(activity -> future.set(host.dispatchCommand(java.util.Map.of("session", session, "command", command))));
        return future.get().get(60, java.util.concurrent.TimeUnit.SECONDS);
    }

    private static String legacyFixtureSha(byte[] raw) throws Exception {
        byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(raw);
        StringBuilder text = new StringBuilder(64);
        for (byte b : digest) text.append(Character.forDigit((b >>> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
        return text.toString();
    }

    @Test public void unfinishedEnrollmentBlocksOrdinaryWritesBeforeAnyHeadExists() throws Exception {
        var context = requireDisposableOrdinaryContext();
        File noBackup = context.getNoBackupFilesDir();
        File marker = new File(noBackup, KanataP7SettingsStorageRoute.ORDINARY_ENROLLMENT_INTENT);
        File root = KanataDurableTxControl.defaultControlRoot(context);
        assertFalse("Use a disposable ordinary package with no durable state", root.exists());
        assertFalse(marker.exists());
        assertEquals(KanataP7SettingsStorageRoute.State.LEGACY, KanataP7SettingsStorageRoute.observe(context));
        assertEquals(KanataP7SettingsStorageRoute.State.LEGACY, KanataP7SettingsStorageRoute.observeChat(context));
        // Legacy restore recovery still needs the existing protected participants.
        // A regular pending legacy file alone is not SQLite authority; the strict
        // Settings route remains blocked. A conflicting native marker is unknown.
        var legacyDirectory = context.getFilesDir().toPath().resolve("formyself");
        boolean createdDirectory = !java.nio.file.Files.exists(legacyDirectory);
        if (createdDirectory) java.nio.file.Files.createDirectory(legacyDirectory);
        var legacyPending = legacyDirectory.resolve("restore-v1.enc");
        var legacyConflict = legacyDirectory.resolve("restore-v1.enc.tmp");
        byte[] legacyProof = { 4, 2, 6 };
        java.nio.file.Files.write(legacyPending, legacyProof, java.nio.file.StandardOpenOption.CREATE_NEW);
        try {
            assertEquals(KanataP7SettingsStorageRoute.State.UNKNOWN, KanataP7SettingsStorageRoute.observe(context));
            assertEquals(KanataP7SettingsStorageRoute.State.LEGACY, KanataP7SettingsStorageRoute.observeChat(context));
            java.nio.file.Files.write(legacyConflict, legacyProof, java.nio.file.StandardOpenOption.CREATE_NEW);
            try {
                assertEquals(KanataP7SettingsStorageRoute.State.UNKNOWN, KanataP7SettingsStorageRoute.observeChat(context));
                assertArrayEquals(legacyProof, java.nio.file.Files.readAllBytes(legacyPending));
            } finally { java.nio.file.Files.delete(legacyConflict); }
        } finally {
            java.nio.file.Files.delete(legacyPending);
            if (createdDirectory) java.nio.file.Files.delete(legacyDirectory);
        }
        KanataDurableTxControl.assertOrdinaryWriteAllowed(context);
        // Exercise the binding path with an already OPEN in-process gate, not
        // just the cold-start rejection. No actual credential write is made.
        try (var lease = KanataDurableWriterCoordinator.acquireCredentialLease(context, root, "p7-enrollment-fixture")) {
            assertNotNull(lease);
            assertEquals(1, KanataDurableWriterCoordinator.getActiveLeaseCount());
        }
        assertEquals(KanataDurableWriterCoordinator.AdmissionState.OPEN,
                KanataDurableWriterCoordinator.getAdmissionState());
        assertEquals(0, KanataDurableWriterCoordinator.getActiveLeaseCount());

        KanataDurableTxControl.persistP7EnrollmentIntentSentinel(noBackup);
        try {
            assertEquals(KanataP7SettingsStorageRoute.State.UNKNOWN, KanataP7SettingsStorageRoute.observe(context));
            assertEquals(KanataP7SettingsStorageRoute.State.UNKNOWN, KanataP7SettingsStorageRoute.observeChat(context));
            assertThrows(KanataDurableTxControl.TxControlException.class,
                    () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
            assertThrows(KanataDurableTxControl.TxControlException.class,
                    () -> KanataDurableTxControl.executeOrdinaryWriteUnderFence(context, root, false, () -> {
                        fail("A pending enrollment must not run the ordinary writer");
                        return null;
                    }));
            var refusal = assertThrows(KanataDurableTxControl.TxControlException.class,
                    () -> KanataDurableWriterCoordinator.acquireCredentialLease(context, root, "p7-enrollment-fixture"));
            assertEquals("RESTORE_RECOVERY_REQUIRED", refusal.code);
            assertEquals("P7_ORDINARY_ENROLLMENT_PENDING", refusal.detail);
            assertEquals("A refused preliminary lease must not survive",
                    0, KanataDurableWriterCoordinator.getActiveLeaseCount());
            assertTrue(marker.isFile());
            assertFalse(root.exists());
        } finally {
            assertTrue("Only remove the sentinel created in this isolated fixture", marker.delete());
        }

        // In the disposable package only, exercise the actual prepublication guard.
        // Drain outside the lock; the stable lock persists until the emulator is discarded.
        KanataSqlitePlugin.closeAdmission();
        long sqliteEpoch = KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();
        long writerEpoch = KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();
        KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        try (var outer = KanataDurableTxControl.acquireControlLock(root.getCanonicalFile())) {
            assertTrue(KanataDurableTxControl.observeOrdinaryFreshInputsLocked(
                    context, outer, sqliteEpoch, writerEpoch));
            assertFalse(KanataDurableTxControl.observeOrdinaryFreshInputsLocked(
                    context, outer, sqliteEpoch - 1, writerEpoch));
            assertFalse(KanataDurableTxControl.observeOrdinaryFreshInputsLocked(
                    context, outer, sqliteEpoch, writerEpoch - 1));
            try (var nested = KanataDurableTxControl.acquireControlLock(root.getCanonicalFile())) {
                assertFalse("A recursive handle does not own the cross-process lock",
                        KanataDurableTxControl.observeOrdinaryFreshInputsLocked(
                                context, nested, sqliteEpoch, writerEpoch));
            }
            assertTrue(KanataDurableTxControl.observeOrdinaryFreshInputsLocked(
                    context, outer, sqliteEpoch, writerEpoch));

            // Put a synthetic old-store artifact on the real ordinary app path.
            // With a valid lock and drained writers it must still refuse fresh enrollment.
            java.nio.file.Path files = context.getFilesDir().toPath();
            java.nio.file.Path legacyDir = files.resolve("formyself");
            boolean ownsLegacyDir = !java.nio.file.Files.exists(legacyDir);
            if (ownsLegacyDir) java.nio.file.Files.createDirectory(legacyDir);
            java.nio.file.Path oldStore = legacyDir.resolve("warm-home-v1.bak");
            byte[] fixture = { 4, 2, 7 };
            try {
                java.nio.file.Files.write(oldStore, fixture, java.nio.file.StandardOpenOption.CREATE_NEW);
                try {
                    assertFalse("Old store must be migrated separately, not treated as fresh",
                            KanataDurableTxControl.observeOrdinaryFreshInputsLocked(
                                    context, outer, sqliteEpoch, writerEpoch));
                    assertArrayEquals(fixture, java.nio.file.Files.readAllBytes(oldStore));
                    assertFalse("Refusal must not start enrollment", marker.exists());
                    assertArrayEquals(new String[] { "control.lock" }, root.list());
                } finally {
                    java.nio.file.Files.delete(oldStore);
                }
            } finally {
                if (ownsLegacyDir) java.nio.file.Files.delete(legacyDir);
            }
            assertTrue(KanataDurableTxControl.observeOrdinaryFreshInputsLocked(
                    context, outer, sqliteEpoch, writerEpoch));

            // Real ordinary debug APK, canonical schema and native password. Candidate
            // lives in cache and is not a recognized source for a generation publisher.
            // Wrong epoch must be refused before any staging occurs.
            prepareOrdinarySealedCandidate(context, outer, sqliteEpoch, writerEpoch);
            assertTrue(KanataDurableTxControl.observeOrdinaryFreshInputsLocked(
                    context, outer, sqliteEpoch, writerEpoch));
            assertArrayEquals(new String[] { "control.lock" }, root.list());
            reportPhase("ordinarySealedCandidateStaged");

            // A durable intent without HEAD must not become eligible for a
            // second fresh enrollment, even with the same valid lock and epochs.
            KanataDurableTxControl.persistP7EnrollmentIntentSentinel(noBackup);
            assertFalse("Pending durable intent must prevent another fresh enrollment",
                    KanataDurableTxControl.observeOrdinaryFreshInputsLocked(
                            context, outer, sqliteEpoch, writerEpoch));
            assertTrue("Preflight must preserve the unfinished intent", marker.isFile());
        }
        assertArrayEquals(new String[] { "control.lock" }, root.list());
        reportPhase("ordinaryFenceSetupPid");
    }

    @Test public void coldOrdinaryProcessRefusesPendingEnrollmentWithoutHead() throws Exception {
        var context = requireDisposableOrdinaryContext();
        String prior = InstrumentationRegistry.getArguments().getString("p7PriorFixturePid");
        assertNotNull("The predecessor test must supply its PID", prior);
        int priorPid = Integer.parseInt(prior);
        assertTrue(priorPid > 0);
        assertNotEquals("The cold test must use a different process", priorPid, Process.myPid());
        File marker = new File(context.getNoBackupFilesDir(), KanataP7SettingsStorageRoute.ORDINARY_ENROLLMENT_INTENT);
        File root = KanataDurableTxControl.defaultControlRoot(context);
        assertTrue("The previous process must have left its intent in place", marker.isFile());
        byte[] retainedIntent = java.nio.file.Files.readAllBytes(marker.toPath());
        var originalIntent = android.system.Os.lstat(marker.getPath());
        assertArrayEquals(new String[] { "control.lock" }, root.list());
        assertEquals(KanataP7SettingsStorageRoute.State.UNKNOWN, KanataP7SettingsStorageRoute.observe(context));
        assertThrows(KanataDurableTxControl.TxControlException.class,
                () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        assertThrows(KanataDurableTxControl.TxControlException.class,
                () -> KanataDurableTxControl.executeOrdinaryWriteUnderFence(context, root, false, () -> {
                    fail("A cold process must not resume ordinary writes while enrollment is pending");
                    return null;
                }));
        var refusal = assertThrows(KanataDurableTxControl.TxControlException.class,
                () -> KanataDurableWriterCoordinator.acquireCredentialLease(context, root, "p7-enrollment-cold-fixture"));
        if (!"WRITER_ADMISSION_CLOSED".equals(refusal.code)) {
            assertEquals("RESTORE_RECOVERY_REQUIRED", refusal.code);
            assertEquals("P7_ORDINARY_ENROLLMENT_PENDING", refusal.detail);
        }
        assertEquals("A cold refusal must not leave any writer lease", 0,
                KanataDurableWriterCoordinator.getActiveLeaseCount());
        var finalIntent = android.system.Os.lstat(marker.getPath());
        assertEquals(originalIntent.st_dev, finalIntent.st_dev);
        assertEquals(originalIntent.st_ino, finalIntent.st_ino);
        assertArrayEquals("Cold refusal must not rewrite the intent",
                retainedIntent, java.nio.file.Files.readAllBytes(marker.toPath()));
        assertArrayEquals(new String[] { "control.lock" }, root.list());
        readOrdinarySealedCandidateCold(context);
        assertArrayEquals(new String[] { "control.lock" }, root.list());
        assertEquals(KanataP7SettingsStorageRoute.State.UNKNOWN, KanataP7SettingsStorageRoute.observe(context));
        reportPhase("ordinarySealedCandidateColdReadback");
        reportPhase("ordinaryFenceColdPid");
    }
    private static final String CANDIDATE_CHECKPOINT = "p7-ordinary-sealed-stage-test.json";
    private static final String CANDIDATE_PASSWORD = "Synthetic-P7-ordinary-stage-4681";

    private static void prepareOrdinarySealedCandidate(android.content.Context context,
            KanataDurableTxControl.StableControlLock lock, long sqliteEpoch, long writerEpoch) throws Exception {
        var testAssets = InstrumentationRegistry.getInstrumentation().getContext();
        char[] password = CANDIDATE_PASSWORD.toCharArray();
        byte[] kek = null;
        try {
            var header = KanataKeyEnvelope.newHeader();
            kek = KanataP7NativeCredentialKdf.derive(password, header.getString("salt"));
            final byte[] nativeKey = kek;
            var refusal = assertThrows(Exception.class, () -> KanataP7FirstGenerationStage.buildOrdinaryRehearsal(
                    context, testAssets, lock, sqliteEpoch - 1, writerEpoch, header, nativeKey));
            assertEquals("P7_ORDINARY_REHEARSAL_PREFLIGHT_REFUSED", refusal.getMessage());
            var candidate = KanataP7FirstGenerationStage.buildOrdinaryRehearsal(
                    context, testAssets, lock, sqliteEpoch, writerEpoch, header, nativeKey);
            assertEquals(context.getCacheDir().getCanonicalFile(), candidate.root.getParentFile().getCanonicalFile());
            KanataP7FirstGenerationStage.verifySealedMaterial(candidate.root, candidate.registration);
            var checkpoint = new File(context.getCacheDir(), CANDIDATE_CHECKPOINT);
            assertTrue(checkpoint.createNewFile());
            try (var stream = new java.io.FileOutputStream(checkpoint)) {
                var receipt = new org.json.JSONObject().put("stageName", candidate.root.getName())
                        .put("registration", candidate.registration.toJson());
                stream.write(receipt.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                stream.getFD().sync();
            }
        } finally {
            java.util.Arrays.fill(password, '\0');
            if (kek != null) java.util.Arrays.fill(kek, (byte) 0);
        }
    }

    private static void readOrdinarySealedCandidateCold(android.content.Context context) throws Exception {
        var cache = context.getCacheDir().getCanonicalFile();
        var checkpoint = new File(cache, CANDIDATE_CHECKPOINT);
        assertTrue(java.nio.file.Files.isRegularFile(checkpoint.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS));
        byte[] bytes;
        try (var stream = java.nio.file.Files.newInputStream(checkpoint.toPath())) {
            bytes = stream.readNBytes(4097);
            assertTrue(bytes.length > 0 && bytes.length <= 4096 && stream.read() == -1);
        }
        var receipt = new org.json.JSONObject(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
        String name = receipt.getString("stageName");
        assertTrue(name.matches("p7-ordinary-stage-rehearsal-[0-9]+"));
        var stage = new File(cache, name);
        assertEquals(stage, stage.getCanonicalFile());
        var registration = KanataDurableTxControl.GenerationRegistration.fromJson(receipt.getJSONObject("registration"));
        assertNotNull(registration);
        KanataP7FirstGenerationStage.verifySealedMaterial(stage, registration);
        var envelope = KanataDurableTxControl.generationEnvelopeFile(stage, registration.generationId);
        var dbFile = KanataDurableTxControl.generationDbFile(stage, registration.generationId);
        var header = KanataKeyEnvelope.readHeader(new android.util.AtomicFile(envelope));
        char[] wrong = "Synthetic-P7-ordinary-wrong".toCharArray(), password = CANDIDATE_PASSWORD.toCharArray();
        try {
            assertThrows(Exception.class, () -> {
                try (var ignored = KanataP7NativeReadOnlyOpenKey.deriveOutsideLock(wrong, header)) {
                    fail("Synthetic wrong password must not unwrap the candidate");
                }
            });
            try (var key = KanataP7NativeReadOnlyOpenKey.deriveOutsideLock(password, header);
                 var db = key.openPinnedReadOnly(dbFile);
                 var row = db.rawQuery("SELECT user_id,data_version FROM dataset_metadata WHERE singleton=1", new Object[0]);
                 var integrity = db.rawQuery("PRAGMA cipher_integrity_check", new Object[0]);
                 var structure = db.rawQuery("PRAGMA quick_check(1)", new Object[0])) {
                assertTrue(db.isReadOnly());
                assertTrue(row.moveToFirst());
                assertEquals(registration.datasetIdentity, row.getString(0));
                assertEquals(1L, row.getLong(1));
                assertFalse(row.moveToNext());
                assertFalse(integrity.moveToFirst());
                assertTrue(structure.moveToFirst());
                assertEquals("ok", structure.getString(0));
                assertFalse(structure.moveToNext());
            }
            KanataP7FirstGenerationStage.verifySealedMaterial(stage, registration);
        } finally {
            java.util.Arrays.fill(wrong, '\0');
            java.util.Arrays.fill(password, '\0');
        }
    }
    private static final String PUBLISHED_FIXTURE = "p7-ordinary-publish-test.json";

    @Test public void ordinaryPublicationRehearsalRetainsWriteVeto() throws Exception {
        publishOrdinaryFixture(false);
    }

    @Test public void ordinaryPublicationRehearsalInterruptsBeforeHead() throws Exception {
        publishOrdinaryFixture(true);
    }

    private static void publishOrdinaryFixture(boolean interrupt) throws Exception {
        var context = requireDisposableOrdinaryContext();
        var testAssets = InstrumentationRegistry.getInstrumentation().getContext();
        var root = KanataDurableTxControl.defaultControlRoot(context).getCanonicalFile();
        assertFalse(root.exists());
        char[] password = CANDIDATE_PASSWORD.toCharArray();
        byte[] verifier = null, kek = null;
        try {
            var header = KanataKeyEnvelope.newHeader();
            verifier = KanataP7PersistedAuthProbe.buildNativeCandidateVerifier(password)
                    .getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            kek = KanataP7NativeCredentialKdf.derive(password, header.getString("salt"));
            KanataSqlitePlugin.closeAdmission();
            long sqliteEpoch = KanataSqlitePlugin.getAdmissionBarrierEpoch();
            KanataDurableWriterCoordinator.closeAdmission();
            long writerEpoch = KanataDurableWriterCoordinator.getBarrierEpoch();
            KanataSqlitePlugin.drainAndRevokeAllInstances();
            KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
            try (var lock = KanataDurableTxControl.acquireControlLock(root)) {
                assertTrue(KanataDurableTxControl.observeOrdinaryFreshInputsLocked(context, lock, sqliteEpoch, writerEpoch));
                var staged = KanataP7FirstGenerationStage.buildOrdinaryRehearsal(
                        context, testAssets, lock, sqliteEpoch, writerEpoch, header, kek);
                final byte[] nativeVerifier = verifier;
                if (interrupt) {
                    assertThrows(KanataDurableTxControl.TxControlException.class,
                            () -> KanataDurableTxControl.publishOrdinaryEnrollmentRehearsal(context, testAssets, lock,
                                    sqliteEpoch, writerEpoch, staged, nativeVerifier, true));
                } else {
                    var result = KanataDurableTxControl.publishOrdinaryEnrollmentRehearsal(context, testAssets, lock,
                            sqliteEpoch, writerEpoch, staged, nativeVerifier, false);
                    assertTrue(result.blocked);
                    assertEquals("P7_ORDINARY_REHEARSAL_VETO", result.reasonCode);
                    assertEquals(staged.registration.generationId, result.headRecord.activeGenerationId);
                }
                assertFalse(KanataDurableTxControl.observeOrdinaryFreshInputsLocked(context, lock, sqliteEpoch, writerEpoch));
                var state = KanataDurableTxControl.probe(context, root,
                        KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE, KanataDurableTxControl.FaultInjector.NONE);
                assertTrue(state.blocked);
                assertNotNull(state.installation);
                if (interrupt) {
                    assertNull(state.headRecord);
                    assertEquals("TX_CONTROL_HEAD_MISSING", state.reasonCode);
                } else {
                    assertNotNull(state.headRecord);
                    assertEquals("P7_ORDINARY_REHEARSAL_VETO", state.reasonCode);
                }
                assertTrue(KanataDurableTxControl.generationDbFile(root, staged.registration.generationId).isFile());
                KanataP7FirstGenerationStage.verifySealedMaterial(root, staged.registration);
                var marker = new File(context.getNoBackupFilesDir(), KanataP7SettingsStorageRoute.ORDINARY_ENROLLMENT_INTENT);
                var stat = android.system.Os.lstat(marker.getPath());
                var receipt = new org.json.JSONObject().put("pid", Process.myPid()).put("interrupt", interrupt)
                        .put("installation", state.installation.installationId)
                        .put("generation", staged.registration.generationId)
                        .put("digest", interrupt ? "" : state.headRecord.recordDigest)
                        .put("lockDev", lock.dev).put("lockIno", lock.ino)
                        .put("markerDev", stat.st_dev).put("markerIno", stat.st_ino);
                File file = new File(context.getCacheDir(), PUBLISHED_FIXTURE);
                assertTrue(file.createNewFile());
                try (var output = new java.io.FileOutputStream(file)) {
                    output.write(receipt.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    output.getFD().sync();
                }
            }
            assertEquals(KanataP7SettingsStorageRoute.State.UNKNOWN, KanataP7SettingsStorageRoute.observe(context));
            assertThrows(KanataDurableTxControl.TxControlException.class,
                    () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
            reportPhase(interrupt ? "ordinaryPublicationInterruptedPid" : "ordinaryPublicationReadyVetoedPid");
        } finally {
            java.util.Arrays.fill(password, '\0');
            if (verifier != null) java.util.Arrays.fill(verifier, (byte) 0);
            if (kek != null) java.util.Arrays.fill(kek, (byte) 0);
        }
    }

    @Test public void ordinaryPublicationRehearsalColdReadback() throws Exception {
        var context = requireDisposableOrdinaryContext();
        var testAssets = InstrumentationRegistry.getInstrumentation().getContext();
        var root = KanataDurableTxControl.defaultControlRoot(context).getCanonicalFile();
        byte[] data;
        try (var stream = new java.io.FileInputStream(new File(context.getCacheDir(), PUBLISHED_FIXTURE))) {
            data = stream.readNBytes(4097);
            assertTrue(data.length > 0 && data.length <= 4096 && stream.read() == -1);
        }
        var receipt = new org.json.JSONObject(new String(data, java.nio.charset.StandardCharsets.UTF_8));
        assertNotEquals(receipt.getInt("pid"), Process.myPid());
        boolean interrupted = receipt.getBoolean("interrupt");
        var marker = new File(context.getNoBackupFilesDir(), KanataP7SettingsStorageRoute.ORDINARY_ENROLLMENT_INTENT);
        var markStat = android.system.Os.lstat(marker.getPath());
        assertEquals(receipt.getLong("markerDev"), markStat.st_dev);
        assertEquals(receipt.getLong("markerIno"), markStat.st_ino);
        var lockStat = android.system.Os.lstat(new File(root, "control.lock").getPath());
        assertEquals(receipt.getLong("lockDev"), lockStat.st_dev);
        assertEquals(receipt.getLong("lockIno"), lockStat.st_ino);
        var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        var faults = KanataDurableTxControl.FaultInjector.NONE;
        var before = KanataDurableTxControl.probe(context, root, keys, faults);
        assertTrue(before.blocked);
        assertEquals(receipt.getString("installation"), before.installation.installationId);
        char[] correct = CANDIDATE_PASSWORD.toCharArray(), wrong = "Synthetic-P7-ordinary-wrong".toCharArray();
        try {
            if (interrupted) {
                assertEquals("TX_CONTROL_HEAD_MISSING", before.reasonCode);
                assertNull(before.headRecord);
                assertFalse(KanataDurableTxControl.verifyOrdinaryEnrollmentRehearsal(context, testAssets, correct));
            } else {
                assertEquals("P7_ORDINARY_REHEARSAL_VETO", before.reasonCode);
                assertEquals(receipt.getString("generation"), before.headRecord.activeGenerationId);
                assertEquals(receipt.getString("digest"), before.headRecord.recordDigest);
                assertFalse(KanataDurableTxControl.verifyOrdinaryEnrollmentRehearsal(context, testAssets, wrong));
                assertTrue(KanataDurableTxControl.verifyOrdinaryEnrollmentRehearsal(context, testAssets, correct));
            }
        } finally {
            java.util.Arrays.fill(correct, '\0');
            java.util.Arrays.fill(wrong, '\0');
        }
        assertEquals(KanataP7SettingsStorageRoute.State.UNKNOWN, KanataP7SettingsStorageRoute.observe(context));
        assertThrows(KanataDurableTxControl.TxControlException.class,
                () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var after = KanataDurableTxControl.probe(context, root, keys, faults);
        assertTrue(after.blocked);
        assertEquals(before.reasonCode, after.reasonCode);
        if (interrupted) assertNull(after.headRecord);
        else assertEquals(receipt.getString("digest"), after.headRecord.recordDigest);
        reportPhase(interrupted ? "ordinaryPublicationInterruptedColdVetoPid" : "ordinaryPublicationColdReadbackVetoPid");
        if (interrupted) {
            // The default cold probe and wrong/missing authorization must never
            // recover automatically. A deliberate native resume uses the signed pointer.
            var records = new File(root, "records").list();
            assertNotNull(records);
            assertEquals(1, records.length);
            assertTrue(records[0].matches("[a-f0-9]{64}\\.json"));
            String originalDigest = records[0].substring(0, 64);
            KanataSqlitePlugin.closeAdmission();
            long sqliteEpoch = KanataSqlitePlugin.getAdmissionBarrierEpoch();
            KanataDurableWriterCoordinator.closeAdmission();
            long writerEpoch = KanataDurableWriterCoordinator.getBarrierEpoch();
            KanataSqlitePlugin.drainAndRevokeAllInstances();
            KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
            char[] password = CANDIDATE_PASSWORD.toCharArray(), bad = "Synthetic-P7-ordinary-wrong".toCharArray();
            try {
                assertFalse(KanataDurableTxControl.resumeOrdinaryEnrollmentRehearsal(
                        context, testAssets, password, sqliteEpoch - 1, writerEpoch));
                assertFalse(KanataDurableTxControl.resumeOrdinaryEnrollmentRehearsal(
                        context, testAssets, bad, sqliteEpoch, writerEpoch));
                var noHead = KanataDurableTxControl.probe(context, root, keys, faults);
                assertNull(noHead.headRecord);
                assertEquals("TX_CONTROL_HEAD_MISSING", noHead.reasonCode);
                File pointer = new File(root, "ordinary-enrollment-resume.v1");
                byte[] original = java.nio.file.Files.readAllBytes(pointer.toPath());
                assertTrue(original.length > 0 && original.length <= 4096);
                byte[] corrupt = original.clone();
                corrupt[0] ^= 1;
                try {
                    java.nio.file.Files.write(pointer.toPath(), corrupt);
                    assertThrows(Exception.class, () -> KanataDurableTxControl.resumeOrdinaryEnrollmentRehearsal(
                            context, testAssets, password, sqliteEpoch, writerEpoch));
                    assertNull(KanataDurableTxControl.probe(context, root, keys, faults).headRecord);
                } finally {
                    try (var output = new java.io.FileOutputStream(pointer)) {
                        output.write(original);
                        output.getFD().sync();
                    }
                }
                assertTrue(KanataDurableTxControl.resumeOrdinaryEnrollmentRehearsal(
                        context, testAssets, password, sqliteEpoch, writerEpoch));
                // A second request cannot republish the same or a different generation.
                assertFalse(KanataDurableTxControl.resumeOrdinaryEnrollmentRehearsal(
                        context, testAssets, password, sqliteEpoch, writerEpoch));
                assertTrue(KanataDurableTxControl.verifyOrdinaryEnrollmentRehearsal(context, testAssets, password));
            } finally {
                java.util.Arrays.fill(password, '\0');
                java.util.Arrays.fill(bad, '\0');
            }
            var resumed = KanataDurableTxControl.probe(context, root, keys, faults);
            assertTrue(resumed.blocked);
            assertEquals("P7_ORDINARY_REHEARSAL_VETO", resumed.reasonCode);
            assertEquals(receipt.getString("installation"), resumed.installation.installationId);
            assertEquals(receipt.getString("generation"), resumed.headRecord.activeGenerationId);
            assertEquals(originalDigest, resumed.headRecord.recordDigest);
            assertArrayEquals(records, new File(root, "records").list());
            assertEquals(KanataP7SettingsStorageRoute.State.UNKNOWN, KanataP7SettingsStorageRoute.observe(context));
            assertThrows(KanataDurableTxControl.TxControlException.class,
                    () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
            var markerAfter = android.system.Os.lstat(marker.getPath());
            assertEquals(receipt.getLong("markerDev"), markerAfter.st_dev);
            assertEquals(receipt.getLong("markerIno"), markerAfter.st_ino);
            reportPhase("ordinaryPublicationAuthenticatedResumeVetoPid");
        }
    }
    @Test public void ordinaryPublicationResumedThirdProcessReadback() throws Exception {
        var context = requireDisposableOrdinaryContext();
        var testAssets = InstrumentationRegistry.getInstrumentation().getContext();
        int prior = Integer.parseInt(InstrumentationRegistry.getArguments().getString("p7PriorFixturePid"));
        assertNotEquals(prior, Process.myPid());
        var root = KanataDurableTxControl.defaultControlRoot(context).getCanonicalFile();
        byte[] data;
        try (var stream = new java.io.FileInputStream(new File(context.getCacheDir(), PUBLISHED_FIXTURE))) {
            data = stream.readNBytes(4097);
            assertTrue(data.length > 0 && data.length <= 4096 && stream.read() == -1);
        }
        var receipt = new org.json.JSONObject(new String(data, java.nio.charset.StandardCharsets.UTF_8));
        assertTrue(receipt.getBoolean("interrupt"));
        assertNotEquals(receipt.getInt("pid"), Process.myPid());
        var state = KanataDurableTxControl.probe(context, root,
                KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE, KanataDurableTxControl.FaultInjector.NONE);
        assertTrue(state.blocked);
        assertEquals("P7_ORDINARY_REHEARSAL_VETO", state.reasonCode);
        assertEquals(receipt.getString("installation"), state.installation.installationId);
        assertEquals(receipt.getString("generation"), state.headRecord.activeGenerationId);
        assertArrayEquals(new String[]{state.headRecord.recordDigest + ".json"}, new File(root, "records").list());
        char[] password = CANDIDATE_PASSWORD.toCharArray();
        try {
            assertTrue(KanataDurableTxControl.verifyOrdinaryEnrollmentRehearsal(context, testAssets, password));
            var command = KanataP7NativeChatCommand.parse(java.util.Map.of(
                    "type", "readConversation", "worldId", "fresh-world", "conversationId", "fresh-conversation"));
            var wrong = "wrong-fixture-password".toCharArray();
            try {
                assertNull(KanataDurableTxControl.readOrdinaryEnrollmentConversation(context, testAssets, wrong, command));
            } finally { java.util.Arrays.fill(wrong, '\0'); }
            var send = KanataP7NativeChatCommand.parse(java.util.Map.of("type", "sendMessage",
                    "worldId", "fresh-world", "conversationId", "fresh-conversation", "text", "not-authorized"));
            assertNull(KanataDurableTxControl.readOrdinaryEnrollmentConversation(context, testAssets, password, send));
            var reply = KanataDurableTxControl.readOrdinaryEnrollmentConversation(context, testAssets, password, command);
            assertEquals(java.util.Map.of("state", "OK", "data", java.util.Map.of(
                    "worldId", "fresh-world", "conversationId", "fresh-conversation",
                    "messages", java.util.List.of())), reply);
            reportPhase("ordinaryAuthenticatedEmptyConversationPid");
        } finally { java.util.Arrays.fill(password, '\0'); }
        verifyForegroundNativeConversation(testAssets);
        reportPhase("ordinaryForegroundNativeSessionPid");
        assertEquals(KanataP7SettingsStorageRoute.State.UNKNOWN, KanataP7SettingsStorageRoute.observe(context));
        assertThrows(KanataDurableTxControl.TxControlException.class,
                () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        reportPhase("ordinaryPublicationResumedThirdReadbackPid");
        KanataSqlitePlugin.closeAdmission();
        long sqliteEpoch = KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();
        long writerEpoch = KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();
        KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        var decision = new File(root, "ordinary-writer-preparation.v1");
        char[] correct = CANDIDATE_PASSWORD.toCharArray(), incorrect = "wrong-fixture-password".toCharArray();
        try {
            assertFalse(KanataDurableTxControl.prepareOrdinaryWriterRehearsal(
                    context, testAssets, correct, sqliteEpoch - 1, writerEpoch));
            assertFalse(KanataDurableTxControl.prepareOrdinaryWriterRehearsal(
                    context, testAssets, incorrect, sqliteEpoch, writerEpoch));
            assertFalse(decision.exists());
            assertTrue(KanataDurableTxControl.prepareOrdinaryWriterRehearsal(
                    context, testAssets, correct, sqliteEpoch, writerEpoch));
            assertFalse(KanataDurableTxControl.prepareOrdinaryWriterRehearsal(
                    context, testAssets, correct, sqliteEpoch, writerEpoch));
            assertFalse(KanataDurableTxControl.verifyOrdinaryEnrollmentRehearsal(context, testAssets, correct));
        } finally { java.util.Arrays.fill(correct, '\0'); java.util.Arrays.fill(incorrect, '\0'); }
        var preparation = KanataDurableTxControl.probe(context, root,
                KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE, KanataDurableTxControl.FaultInjector.NONE);
        assertTrue(preparation.blocked);
        assertEquals("P7_ORDINARY_WRITER_PREPARED_VETO", preparation.reasonCode);
        assertEquals(state.headRecord.recordDigest, preparation.headRecord.recordDigest);
        assertThrows(KanataDurableTxControl.TxControlException.class,
                () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        reportPhase("ordinaryWriterPreparedVetoPid");
    }

    private static void verifyForegroundNativeConversation(android.content.Context testAssets) throws Exception {
        var first = KanataP7NativeChatCommand.parse(java.util.Map.of(
                "type", "readConversation", "worldId", "fresh-world", "conversationId", "fresh-conversation"));
        var second = KanataP7NativeChatCommand.parse(java.util.Map.of(
                "type", "readConversation", "worldId", "other-world", "conversationId", "other-conversation"));
        try (var ui = androidx.test.core.app.ActivityScenario.launch(MainActivity.class)) {
            var host = new java.util.concurrent.atomic.AtomicReference<KanataP7OrdinaryNativeReadHost>();
            ui.onActivity(activity -> {
                try { host.set(new KanataP7OrdinaryNativeReadHost(activity, testAssets)); }
                catch (Exception failure) { throw new AssertionError(failure); }
            });
            var old = host.get();
            assertNull(nativeConversation(ui, old, first));
            assertFalse(nativeAuth(ui, old, null));
            assertFalse(nativeAuth(ui, old, "wrong-fixture-password"));
            assertTrue(nativeAuth(ui, old, CANDIDATE_PASSWORD));
            assertEquals(emptyConversation(first), nativeConversation(ui, old, first));
            assertEquals(emptyConversation(second), nativeConversation(ui, old, second));
            ui.moveToState(androidx.lifecycle.Lifecycle.State.STARTED);
            old.awaitDrained(60, java.util.concurrent.TimeUnit.SECONDS);
            ui.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED);
            assertNull(nativeConversation(ui, old, first));
            ui.onActivity(activity -> {
                assertNull(old.prompt());
                try { host.set(new KanataP7OrdinaryNativeReadHost(activity, testAssets)); }
                catch (Exception failure) { throw new AssertionError(failure); }
            });
            assertNull(nativeConversation(ui, host.get(), first));
            assertTrue(nativeAuth(ui, host.get(), CANDIDATE_PASSWORD));
            assertEquals(emptyConversation(first), nativeConversation(ui, host.get(), first));
            ui.onActivity(activity -> host.get().close());
            host.get().awaitDrained(60, java.util.concurrent.TimeUnit.SECONDS);
        }
    }

    private static java.util.Map<String, Object> emptyConversation(KanataP7NativeChatCommand.Request request) {
        return java.util.Map.of("state", "OK", "data", java.util.Map.of("worldId", request.worldId(),
                "conversationId", request.conversationId(), "messages", java.util.List.of()));
    }

    private static boolean nativeAuth(androidx.test.core.app.ActivityScenario<MainActivity> ui,
            KanataP7OrdinaryNativeReadHost host, String password) throws Exception {
        var future = new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CompletableFuture<Boolean>>();
        ui.onActivity(activity -> {
            var prompt = host.prompt();
            assertNotNull(prompt);
            assertNull(host.prompt());
            future.set(prompt.authenticated());
            if (password == null) {
                prompt.dialog().getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick();
            } else {
                var field = findNativeField(prompt.dialog().getWindow().getDecorView());
                assertNotNull(field);
                field.setText(password);
                prompt.dialog().getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
            }
        });
        return future.get().get(60, java.util.concurrent.TimeUnit.SECONDS);
    }

    private static java.util.Map<String, Object> nativeConversation(
            androidx.test.core.app.ActivityScenario<MainActivity> ui, KanataP7OrdinaryNativeReadHost host,
            KanataP7NativeChatCommand.Request request) throws Exception {
        var future = new java.util.concurrent.atomic.AtomicReference<
                java.util.concurrent.CompletableFuture<java.util.Map<String, Object>>>();
        ui.onActivity(activity -> future.set(host.read(request)));
        return future.get().get(60, java.util.concurrent.TimeUnit.SECONDS);
    }

    private static android.widget.EditText findNativeField(android.view.View view) {
        if (view instanceof android.widget.EditText field) return field;
        if (view instanceof android.view.ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                var field = findNativeField(group.getChildAt(i));
                if (field != null) return field;
            }
        }
        return null;
    }

    // Separate disposable lane: activate an empty authenticated database
    // without the usual fake QA world, then initialize only upon a new
    // explicit native confirmation in an independent process.
    @Test public void ordinaryActivateEmptyForPreset() throws Exception {
        var context=requireDisposableOrdinaryContext();
        int prior=Integer.parseInt(InstrumentationRegistry.getArguments().getString("p7PriorFixturePid"));
        assertNotEquals(prior,Process.myPid());
        var root=KanataDurableTxControl.defaultControlRoot(context).getCanonicalFile();
        var keys=KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        var before=KanataDurableTxControl.probe(context,root,keys,KanataDurableTxControl.FaultInjector.NONE);
        assertEquals("P7_ORDINARY_WRITER_PREPARED_VETO",before.reasonCode);
        var reg=before.headRecord.previousGeneration;
        KanataP7FirstGenerationStage.verifySealedMaterial(root,reg);
        var file=KanataDurableTxControl.generationDbFile(root,reg.generationId);
        String original=KanataDurableTxControl.sha256FileHex(file);
        try(var ui=androidx.test.core.app.ActivityScenario.launch(MainActivity.class)){
            long[] epochs=closeBothOrdinaryWriters();
            var action=KanataDurableTxControl.OrdinaryActiveRehearsalAction.ACTIVATE_EMPTY;
            assertNull(nativeActive(ui,epochs,"wrong-fixture-password",action,null,null));
            assertEquals(original,KanataDurableTxControl.sha256FileHex(file));
            assertEquals(Boolean.TRUE,nativeActive(ui,epochs,CANDIDATE_PASSWORD,action,null,null));
            assertNull(nativeActive(ui,epochs,CANDIDATE_PASSWORD,action,null,null));
        }
        var after=KanataDurableTxControl.probe(context,root,keys,KanataDurableTxControl.FaultInjector.NONE);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",after.reasonCode);
        assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        reportPhase("ordinaryPresetEmptyPid");
    }

    @Test public void ordinaryDefaultPresetNativeSeed() throws Exception {
        var context=requireDisposableOrdinaryContext();
        int prior=Integer.parseInt(InstrumentationRegistry.getArguments().getString("p7PriorFixturePid"));
        assertNotEquals(prior,Process.myPid());
        var root=KanataDurableTxControl.defaultControlRoot(context).getCanonicalFile();
        var keys=KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        var before=KanataDurableTxControl.probe(context,root,keys,KanataDurableTxControl.FaultInjector.NONE);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        var asset=InstrumentationRegistry.getInstrumentation().getContext();
        String original=KanataDurableTxControl.sha256FileHex(file);
        KanataP7DefaultPresetRehearsal.Receipt receipt;
        try(var ui=androidx.test.core.app.ActivityScenario.launch(MainActivity.class)){
            long[] epochs=closeBothOrdinaryWriters();
            // Verify the actual pinned cold DB is still empty before asking.
            char[] borrowed=CANDIDATE_PASSWORD.toCharArray();
            try(var worker=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,asset,borrowed,epochs[0],epochs[1],()->true)){
                assertNotNull(worker);
                assertEquals(Boolean.TRUE,worker.backup((db,guard)->{
                    KanataP7DefaultPresetRehearsal.requireEmpty(db,before.headRecord.previousGeneration.datasetIdentity,guard);
                    return Boolean.TRUE;
                }));
            }finally{java.util.Arrays.fill(borrowed,'\0');}
            var action=KanataDurableTxControl.OrdinaryActiveRehearsalAction.SEED_DEFAULT_PRESET;
            assertNull(nativeActive(ui,epochs,null,action,null,null)); // actual native cancel
            assertEquals(original,KanataDurableTxControl.sha256FileHex(file));
            assertNull(nativeActive(ui,epochs,"wrong-fixture-password",action,null,null));
            assertEquals(original,KanataDurableTxControl.sha256FileHex(file));
            var result=nativeActive(ui,epochs,CANDIDATE_PASSWORD,action,null,null);
            assertTrue(result instanceof KanataP7DefaultPresetRehearsal.Receipt);
            receipt=(KanataP7DefaultPresetRehearsal.Receipt)result;
            String seeded=KanataDurableTxControl.sha256FileHex(file);
            assertNotEquals(original,seeded);
            // Reconfirmation must not duplicate or overwrite the preset.
            assertNull(nativeActive(ui,epochs,CANDIDATE_PASSWORD,action,null,null));
            assertEquals(seeded,KanataDurableTxControl.sha256FileHex(file));
        }
        var after=KanataDurableTxControl.probe(context,root,keys,KanataDurableTxControl.FaultInjector.NONE);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",after.reasonCode);
        assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker=new Bundle();
        marker.putString("ordinaryPresetSeedPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryPresetSeedDigest",receipt.digest());
        marker.putString("ordinaryPresetSeedWorld",receipt.worldId());
        marker.putString("ordinaryPresetDb",KanataDurableTxControl.sha256FileHex(file));
        InstrumentationRegistry.getInstrumentation().sendStatus(0,marker);
    }

    @Test public void ordinaryWriterPreparationFourthProcessRefusalAndReadback() throws Exception {
        var context = requireDisposableOrdinaryContext();
        int prior = Integer.parseInt(InstrumentationRegistry.getArguments().getString("p7PriorFixturePid"));
        assertNotEquals(prior, Process.myPid());
        var root = KanataDurableTxControl.defaultControlRoot(context).getCanonicalFile();
        var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        var faults = KanataDurableTxControl.FaultInjector.NONE;
        var before = KanataDurableTxControl.probe(context, root, keys, faults);
        assertTrue(before.blocked);
        assertEquals("P7_ORDINARY_WRITER_PREPARED_VETO", before.reasonCode);
        var originalGeneration = before.headRecord.previousGeneration;
        KanataP7FirstGenerationStage.verifySealedMaterial(root, originalGeneration);
        var decision = new File(root, "ordinary-writer-preparation.v1");
        byte[] original;
        try (var input = new java.io.FileInputStream(decision)) {
            original = input.readNBytes(8193);
            assertTrue(original.length > 0 && original.length <= 8192 && input.read() == -1);
        }
        var changed = original.clone();
        changed[0] = (byte) '!';
        try {
            try (var output = new java.io.FileOutputStream(decision)) {
                output.write(changed); output.getFD().sync();
            }
            var broken = KanataDurableTxControl.probe(context, root, keys, faults);
            assertTrue(broken.blocked);
            assertEquals("P7_ORDINARY_REHEARSAL_BINDING_INVALID", broken.reasonCode);
        } finally {
            try (var output = new java.io.FileOutputStream(decision)) {
                output.write(original); output.getFD().sync();
            }
        }
        var after = KanataDurableTxControl.probe(context, root, keys, faults);
        assertTrue(after.blocked);
        assertEquals("P7_ORDINARY_WRITER_PREPARED_VETO", after.reasonCode);
        assertEquals(before.headRecord.recordDigest, after.headRecord.recordDigest);
        assertEquals(before.installation.installationId, after.installation.installationId);
        assertEquals(originalGeneration.generationId, after.headRecord.activeGenerationId);
        assertEquals(KanataP7SettingsStorageRoute.State.UNKNOWN, KanataP7SettingsStorageRoute.observe(context));
        assertThrows(KanataDurableTxControl.TxControlException.class,
                () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        reportPhase("ordinaryWriterPreparationColdVetoPid");
        var fixture = readOrdinarySendFixture();
        var scope = fixtureRead(fixture);
        var turn = fixtureTurn(fixture);
        try (var ui = androidx.test.core.app.ActivityScenario.launch(MainActivity.class)) {
            long[] epochs = closeBothOrdinaryWriters();
            assertNull(nativeActive(ui, epochs, "wrong-fixture-password",
                    KanataDurableTxControl.OrdinaryActiveRehearsalAction.ACTIVATE_AND_SEED, null, null));
            assertEquals(Boolean.TRUE, nativeActive(ui, epochs, CANDIDATE_PASSWORD,
                    KanataDurableTxControl.OrdinaryActiveRehearsalAction.ACTIVATE_AND_SEED, null, null));
            assertNull(nativeActive(ui, epochs, CANDIDATE_PASSWORD,
                    KanataDurableTxControl.OrdinaryActiveRehearsalAction.ACTIVATE_AND_SEED, null, null));
            assertEquals(emptyConversation(scope), nativeActive(ui, epochs, CANDIDATE_PASSWORD,
                    KanataDurableTxControl.OrdinaryActiveRehearsalAction.READ_CONVERSATION, null, scope));
            assertNull(nativeActive(ui, epochs, "wrong-fixture-password",
                    KanataDurableTxControl.OrdinaryActiveRehearsalAction.WRITE_TURN, turn, null));
            var receipt = nativeActive(ui, epochs, CANDIDATE_PASSWORD,
                    KanataDurableTxControl.OrdinaryActiveRehearsalAction.WRITE_TURN, turn, null);
            assertTrue(receipt instanceof KanataP7NativeTurnWrite.Receipt);
            assertEquals(turn.source(), ((KanataP7NativeTurnWrite.Receipt) receipt).sourceId());
            assertNull(nativeActive(ui, epochs, CANDIDATE_PASSWORD,
                    KanataDurableTxControl.OrdinaryActiveRehearsalAction.WRITE_TURN, turn, null));
            assertEquals(expectedActiveConversation(scope), nativeActive(ui, epochs, CANDIDATE_PASSWORD,
                    KanataDurableTxControl.OrdinaryActiveRehearsalAction.READ_CONVERSATION, null, scope));
        }
        var written = KanataDurableTxControl.probe(context, root, keys, faults);
        assertTrue(written.blocked);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO", written.reasonCode);
        assertEquals(before.headRecord.recordDigest, written.headRecord.recordDigest);
        assertFalse(originalGeneration.dbSha256Hex.equals(KanataDurableTxControl.sha256FileHex(
                KanataDurableTxControl.generationDbFile(root, originalGeneration.generationId))));
        assertThrows(KanataDurableTxControl.TxControlException.class,
                () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        reportPhase("ordinaryActiveNativeTurnWrittenPid");
    }

    private static final String ORDINARY_NATIVE_MESSAGE_ID = "ordinary-native-turn-message-1";
    private static final String ORDINARY_NATIVE_MESSAGE_TEXT = "Ordinary native authenticated turn";

    @Test public void ordinaryActiveNativeTurnColdReadback() throws Exception {
        var context = requireDisposableOrdinaryContext();
        int prior = Integer.parseInt(InstrumentationRegistry.getArguments().getString("p7PriorFixturePid"));
        assertNotEquals(prior, Process.myPid());
        var root = KanataDurableTxControl.defaultControlRoot(context).getCanonicalFile();
        var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        var faults = KanataDurableTxControl.FaultInjector.NONE;
        var before = KanataDurableTxControl.probe(context, root, keys, faults);
        assertTrue(before.blocked);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO", before.reasonCode);
        var scope = fixtureRead(readOrdinarySendFixture());
        try (var ui = androidx.test.core.app.ActivityScenario.launch(MainActivity.class)) {
            long[] epochs = closeBothOrdinaryWriters();
            assertNull(nativeActive(ui, epochs, "wrong-fixture-password",
                    KanataDurableTxControl.OrdinaryActiveRehearsalAction.READ_CONVERSATION, null, scope));
            assertEquals(expectedActiveConversation(scope), nativeActive(ui, epochs, CANDIDATE_PASSWORD,
                    KanataDurableTxControl.OrdinaryActiveRehearsalAction.READ_CONVERSATION, null, scope));
            var other = KanataP7NativeChatCommand.parse(java.util.Map.of("type", "readConversation",
                    "worldId", "different-world", "conversationId", scope.conversationId()));
            assertEquals(emptyConversation(other), nativeActive(ui, epochs, CANDIDATE_PASSWORD,
                    KanataDurableTxControl.OrdinaryActiveRehearsalAction.READ_CONVERSATION, null, other));
        }
        var after = KanataDurableTxControl.probe(context, root, keys, faults);
        assertTrue(after.blocked);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO", after.reasonCode);
        assertEquals(before.headRecord.recordDigest, after.headRecord.recordDigest);
        assertEquals(before.installation.installationId, after.installation.installationId);
        assertThrows(KanataDurableTxControl.TxControlException.class,
                () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        reportPhase("ordinaryActiveNativeTurnColdReadbackPid");
    }

    private static org.json.JSONObject readOrdinarySendFixture() throws Exception {
        try (var in = InstrumentationRegistry.getInstrumentation().getContext().getAssets()
                .open("kanata-p7-send-fixture.json")) {
            return new org.json.JSONObject(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    private static KanataP7NativeChatCommand.Request fixtureRead(org.json.JSONObject fixture) throws Exception {
        return KanataP7NativeChatCommand.parse(java.util.Map.of("type", "readConversation",
                "worldId", fixture.getString("worldId"), "conversationId", fixture.getString("conversationId")));
    }

    private static KanataP7NativeTurnWrite.Turn fixtureTurn(org.json.JSONObject fixture) throws Exception {
        return new KanataP7NativeTurnWrite.Turn(fixture.getString("worldId"), fixture.getString("conversationId"),
                fixture.getLong("conversationRevision"), fixture.getString("senderId"), fixture.getString("senderName"),
                ORDINARY_NATIVE_MESSAGE_ID, 1, false, ORDINARY_NATIVE_MESSAGE_TEXT,
                "ordinary-native-turn-batch-1", System.currentTimeMillis(), null, null, null);
    }

    private static java.util.Map<String, Object> expectedActiveConversation(KanataP7NativeChatCommand.Request scope) {
        return java.util.Map.of("state", "OK", "data", java.util.Map.of("worldId", scope.worldId(),
                "conversationId", scope.conversationId(), "messages", java.util.List.of(java.util.Map.of(
                        "id", ORDINARY_NATIVE_MESSAGE_ID, "role", "user", "text", ORDINARY_NATIVE_MESSAGE_TEXT))));
    }

    private static long[] closeBothOrdinaryWriters() throws Exception {
        KanataSqlitePlugin.closeAdmission();
        long sqliteEpoch = KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();
        long writerEpoch = KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();
        KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        return new long[]{sqliteEpoch, writerEpoch};
    }

    // Actual native input on the ordinary MainActivity, not WebView credentials
    // or an instrumentation-only renderer password injection. Each separate action
    // owns a worker and a foreground lifetime, no password or token is reused.
    private static Object nativeActive(androidx.test.core.app.ActivityScenario<MainActivity> ui, long[] epochs,
            String password, KanataDurableTxControl.OrdinaryActiveRehearsalAction action,
            KanataP7NativeTurnWrite.Turn turn, KanataP7NativeChatCommand.Request read) throws Exception {
        var result = new java.util.concurrent.CompletableFuture<Object>();
        var active = new java.util.concurrent.atomic.AtomicBoolean(true);
        var worker = java.util.concurrent.Executors.newSingleThreadExecutor();
        var testAssets = InstrumentationRegistry.getInstrumentation().getContext();
        var callback = new java.util.concurrent.atomic.AtomicReference<android.app.Application.ActivityLifecycleCallbacks>();
        try {
            ui.onActivity(activity -> {
                assertTrue(activity.getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED));
                var observer = new android.app.Application.ActivityLifecycleCallbacks() {
                    @Override public void onActivityPaused(android.app.Activity a) { if (a == activity) active.set(false); }
                    @Override public void onActivityStopped(android.app.Activity a) { if (a == activity) active.set(false); }
                    @Override public void onActivityDestroyed(android.app.Activity a) { if (a == activity) active.set(false); }
                    @Override public void onActivityCreated(android.app.Activity a, android.os.Bundle b) {}
                    @Override public void onActivityStarted(android.app.Activity a) {}
                    @Override public void onActivityResumed(android.app.Activity a) {}
                    @Override public void onActivitySaveInstanceState(android.app.Activity a, android.os.Bundle b) {}
                };
                callback.set(observer);
                activity.getApplication().registerActivityLifecycleCallbacks(observer);
                String title=action==KanataDurableTxControl.OrdinaryActiveRehearsalAction.SEED_DEFAULT_PRESET
                        ? "确认初始化阿拜多斯五人预设（隔离演练）" : "验证本地写入";
                var dialog = KanataNativePasswordDialog.show(activity, title, borrowed -> {
                    char[] own = borrowed.clone();
                    try {
                        worker.execute(() -> {
                            try {
                                Object answer = KanataDurableTxControl.runOrdinaryActiveRehearsal(
                                        activity.getApplicationContext(), testAssets, own, epochs[0], epochs[1],
                                        active::get, action, turn, read);
                                result.complete(active.get() ? answer : null);
                            } catch (IllegalArgumentException refused) { result.complete(null); }
                            catch (Exception | LinkageError failed) { result.completeExceptionally(failed); }
                            finally { java.util.Arrays.fill(own, '\0'); }
                        });
                    } catch (RuntimeException refused) {
                        java.util.Arrays.fill(own, '\0'); result.completeExceptionally(refused);
                    }
                }, () -> result.complete(null));
                var field = findNativeField(dialog.getWindow().getDecorView());
                assertNotNull(field);
                if(password==null)dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick();
                else {
                    field.setText(password);
                    dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
                }
            });
            return result.get(60, java.util.concurrent.TimeUnit.SECONDS);
        } finally {
            active.set(false);
            worker.shutdown();
            assertTrue(worker.awaitTermination(60, java.util.concurrent.TimeUnit.SECONDS));
            ui.onActivity(activity -> {
                if (callback.get() != null) activity.getApplication().unregisterActivityLifecycleCallbacks(callback.get());
            });
        }
    }
}
