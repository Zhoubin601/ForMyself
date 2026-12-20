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

    @Test public void unfinishedEnrollmentBlocksOrdinaryWritesBeforeAnyHeadExists() throws Exception {
        var context = requireDisposableOrdinaryContext();
        File noBackup = context.getNoBackupFilesDir();
        File marker = new File(noBackup, KanataP7SettingsStorageRoute.ORDINARY_ENROLLMENT_INTENT);
        File root = KanataDurableTxControl.defaultControlRoot(context);
        assertFalse("Use a disposable ordinary package with no durable state", root.exists());
        assertFalse(marker.exists());
        assertEquals(KanataP7SettingsStorageRoute.State.LEGACY, KanataP7SettingsStorageRoute.observe(context));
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
        reportPhase("ordinaryFenceColdPid");
    }
}
