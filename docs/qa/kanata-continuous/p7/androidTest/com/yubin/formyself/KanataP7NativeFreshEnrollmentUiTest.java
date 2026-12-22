package com.yubin.formyself;

import android.app.AlertDialog;
import android.os.Build;
import android.widget.EditText;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Drives the real native password prompt; runs in its own exact QA emulator invocation. */
@RunWith(AndroidJUnit4.class)
public class KanataP7NativeFreshEnrollmentUiTest {
    @Test public void createsAndReopensSameDetachedAuthenticatedEnrollment() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals(34, Build.VERSION.SDK_INT);
        assertEquals("com.yubin.formyself.p7qa", context.getPackageName());
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        var started = new android.os.Bundle();
        started.putInt("p7_exit_probe_pid", android.os.Process.myPid());
        InstrumentationRegistry.getInstrumentation().sendStatus(1, started);
        String requestedLane = InstrumentationRegistry.getArguments().getString("p7FreshColdLane", "");
        assertTrue(requestedLane.isEmpty() || requestedLane.matches("[a-f0-9]{32}"));
        String lane = requestedLane.isEmpty() ? UUID.randomUUID().toString().replace("-", "") : requestedLane;
        var before = KanataDurableTxControl.probe(context, KanataDurableTxControl.defaultControlRoot(context),
                KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE, KanataDurableTxControl.FaultInjector.NONE);
        var worker = Executors.newSingleThreadExecutor();
        try {
            try (var ui = ActivityScenario.launch(KanataP7NativeEnrollmentHost.class)) {
                var cancelled = new CompletableFuture<Boolean>();
                String rejectedLane = UUID.randomUUID().toString().replace("-", "");
                ui.onActivity(activity -> KanataP7NativeFreshEnrollmentRehearsal.show(activity, rejectedLane,
                        worker, cancelled::complete).getButton(AlertDialog.BUTTON_NEGATIVE).performClick());
                assertFalse(cancelled.get(5, TimeUnit.SECONDS));
                assertFalse(KanataDurableTxControl.verifyQaNativeFreshEnrollment(context, rejectedLane, new char[0]));
                var settled = new CompletableFuture<Boolean>();
                ui.onActivity(activity -> {
                    var shown = KanataP7NativeFreshEnrollmentRehearsal.show(activity, lane, worker, settled::complete);
                    var field = findField(shown.getWindow().getDecorView());
                    assertNotNull(field);
                    field.setText("Synthetic-P7-fresh-isolated-4730");
                    shown.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                });
                assertTrue(settled.get(90, TimeUnit.SECONDS));
            }
            // Re-open from durable AndroidKeyStore and SQLCipher material after destroying the prompt host.
            char[] correct = "Synthetic-P7-fresh-isolated-4730".toCharArray();
            char[] wrong = "Synthetic-P7-fresh-wrong-8830".toCharArray();
            try {
                assertFalse(KanataP7NativeFreshEnrollmentRehearsal.verifyReadback(context, lane, wrong));
                assertTrue(KanataP7NativeFreshEnrollmentRehearsal.verifyReadback(context, lane, correct));
            } finally {
                Arrays.fill(correct, '\0');
                Arrays.fill(wrong, '\0');
            }
            var after = KanataDurableTxControl.probe(context, KanataDurableTxControl.defaultControlRoot(context),
                    KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE, KanataDurableTxControl.FaultInjector.NONE);
            assertNull(before.headRecord);
            assertNull(after.headRecord);
            marker("P7_NATIVE_FRESH_AUTH_DETACHED_READY_READBACK");

            // Prove the actual read-only authority probe, not just the UI, refuses a missing Auth revision.
            var detached = KanataDurableTxControl.qaNativeFreshEnrollmentRoot(context, lane);
            var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
            var detachedReady = KanataDurableTxControl.probe(context, detached, keys, KanataDurableTxControl.FaultInjector.NONE);
            assertFalse(detachedReady.blocked);
            assertNotNull(detachedReady.headRecord);
            if (!requestedLane.isEmpty()) {
                // Pin the exact published identity for the second instrumentation process. No credentials.
                var checkpoint = new android.util.AtomicFile(new java.io.File(context.getCacheDir(), "p7-fresh-origin-" + lane));
                var output = checkpoint.startWrite();
                try {
                    String pinned = android.os.Process.myPid() + "\n"
                            + detachedReady.headRecord.activeGenerationId + "\n"
                            + detachedReady.headRecord.recordDigest;
                    output.write(pinned.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    checkpoint.finishWrite(output);
                } catch (Exception failed) {
                    checkpoint.failWrite(output);
                    throw failed;
                }
                marker("P7_NATIVE_FRESH_AUTH_WAITING_COLD_PROCESS");
                return;
            }
            if ("true".equals(InstrumentationRegistry.getArguments().getString("p7CredentialSuccessor"))) {
                var interrupt = new KanataDurableTxControl.FaultInjector() {
                    @Override public void beforeRename(String label) throws java.io.IOException {
                        if ("qa-credential-head".equals(label)) throw new java.io.IOException("SYNTHETIC_INTERRUPT");
                    }
                };
                assertThrows(KanataDurableTxControl.TxControlException.class, () ->
                        KanataDurableTxControl.publishQaCredentialSuccessor(context, lane, interrupt));
                var unchanged = KanataDurableTxControl.probe(context, detached, keys,
                        KanataDurableTxControl.FaultInjector.NONE);
                assertEquals(detachedReady.headRecord.recordDigest, unchanged.headRecord.recordDigest);
                char[] enrolled = "Synthetic-P7-fresh-isolated-4730".toCharArray();
                char[] incorrect = "Synthetic-P7-fresh-wrong-8830".toCharArray();
                try {
                    assertFalse(KanataDurableTxControl.verifyQaCredentialSuccessor(context, lane,
                            detachedReady.headRecord.activeGenerationId, enrolled));
                    // An interruption after the authoritative file is synced must not be
                    // interpreted as a request to create another successor or restore v1.
                    var interruptAfterPublish = new KanataDurableTxControl.FaultInjector() {
                        @Override public void afterRenameBeforeReadback(String label) throws java.io.IOException {
                            if ("qa-credential-head".equals(label)) throw new java.io.IOException("SYNTHETIC_ACK_LOST");
                        }
                    };
                    assertThrows(KanataDurableTxControl.TxControlException.class, () ->
                            KanataDurableTxControl.publishQaCredentialSuccessor(context, lane, interruptAfterPublish));
                    var exactV3 = KanataDurableTxControl.probe(context, detached, keys,
                            KanataDurableTxControl.FaultInjector.NONE);
                    assertTrue(exactV3.blocked);
                    assertEquals("TX_CONTROL_UNSUPPORTED_VERSION", exactV3.reasonCode);
                    var lifecycleChecks = new java.util.concurrent.atomic.AtomicInteger();
                    assertFalse(KanataDurableTxControl.verifyQaCredentialSuccessor(context, lane,
                            detachedReady.headRecord.activeGenerationId, enrolled,
                            () -> lifecycleChecks.incrementAndGet() < 3));
                    assertEquals(3, lifecycleChecks.get());
                    assertTrue(KanataDurableTxControl.verifyQaCredentialSuccessor(context, lane,
                            detachedReady.headRecord.activeGenerationId, enrolled));
                    var envelopeBackup = new java.io.File(KanataDurableTxControl.generationDir(detached,
                            detachedReady.headRecord.activeGenerationId), "envelope.json.bak");
                    assertTrue(envelopeBackup.createNewFile());
                    try {
                        assertFalse(KanataDurableTxControl.verifyQaCredentialSuccessor(context, lane,
                                detachedReady.headRecord.activeGenerationId, enrolled));
                    } finally {
                        assertTrue(envelopeBackup.delete());
                    }
                    assertFalse(KanataDurableTxControl.verifyQaCredentialSuccessor(context, lane,
                            detachedReady.headRecord.activeGenerationId, incorrect));
                    assertThrows(IllegalArgumentException.class, () ->
                            KanataDurableTxControl.verifyQaCredentialSuccessor(context, lane, "other-generation", enrolled));
                    assertThrows(java.io.IOException.class, () ->
                            KanataP7CredentialAuthMaterial.verifyPassword(new byte[]{11, 25, 31}, enrolled));
                } finally {
                    Arrays.fill(enrolled, '\0');
                    Arrays.fill(incorrect, '\0');
                }                marker("P7_QA_CREDENTIAL_SUCCESSOR_READBACK");
                return;
            }
            var auth = new java.io.File(KanataDurableTxControl.generationDir(detached,
                    detachedReady.headRecord.activeGenerationId), "p7-native-fresh-auth.v1");
            assertTrue(auth.delete());
            var detachedRefused = KanataDurableTxControl.probe(context, detached, keys, KanataDurableTxControl.FaultInjector.NONE);
            assertTrue(detachedRefused.blocked);
            assertEquals("P7_FRESH_AUTH_GENESIS_BINDING_INVALID", detachedRefused.reasonCode);
            assertEquals(detachedReady.headRecord.recordDigest, detachedRefused.headRecord.recordDigest);
            char[] missingPassword = "Synthetic-P7-fresh-isolated-4730".toCharArray();
            try {
                assertFalse(KanataP7NativeFreshEnrollmentRehearsal.verifyReadback(context, lane, missingPassword));
            } finally { Arrays.fill(missingPassword, '\0'); }
            marker("P7_NATIVE_FRESH_AUTH_MISSING_REVISION_BLOCKED");
        } finally { worker.shutdownNow(); }
    }
    @Test public void reauthenticatesSameDetachedEnrollmentInNewProcess() throws Exception {
        String lane = InstrumentationRegistry.getArguments().getString("p7FreshColdLane", "");
        org.junit.Assume.assumeTrue(lane.matches("[a-f0-9]{32}"));
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals(34, Build.VERSION.SDK_INT);
        assertEquals("com.yubin.formyself.p7qa", context.getPackageName());
        var checkpoint = new android.util.AtomicFile(new java.io.File(context.getCacheDir(), "p7-fresh-origin-" + lane));
        String[] pinned = new String(checkpoint.readFully(), java.nio.charset.StandardCharsets.UTF_8).split("\n", -1);
        assertEquals("Expected PID, generation and HEAD digest from enrollment", 3, pinned.length);
        assertFalse(pinned[1].isEmpty());
        assertFalse(pinned[2].isEmpty());
        int previous = Integer.parseInt(pinned[0]);
        assertNotEquals("Expected a separately started app process", previous, android.os.Process.myPid());
        char[] correct = "Synthetic-P7-fresh-isolated-4730".toCharArray();
        char[] wrong = "Synthetic-P7-fresh-wrong-8830".toCharArray();
        try {
            assertFalse(KanataP7NativeFreshEnrollmentRehearsal.verifyReadback(context, lane, wrong));
            // Four checks bring verification to the password-verified boundary; revoke the
            // native host before the pinned read-only SQLite handle may be opened.
            var checks = new java.util.concurrent.atomic.AtomicInteger();
            assertFalse(KanataDurableTxControl.verifyAndReadQaNativeFreshEnrollment(context, lane,
                    correct, () -> checks.incrementAndGet() < 5));
            assertEquals(5, checks.get());
            marker("P7_NATIVE_FRESH_COLD_OWNER_REVOKED_REFUSED");
            var worker = Executors.newSingleThreadExecutor();
            try (var ui = ActivityScenario.launch(KanataP7NativeEnrollmentHost.class)) {
                String absentLane = UUID.randomUUID().toString().replace("-", "");
                var absentRoot = KanataDurableTxControl.qaNativeFreshEnrollmentRoot(context, absentLane);
                assertFalse(absentRoot.exists());
                assertFalse(reopenFromNativePrompt(ui, absentLane, correct, worker));
                assertFalse("Read-only intent must never enroll", absentRoot.exists());
                assertFalse(reopenFromNativePrompt(ui, lane, wrong, worker));
                assertTrue(reopenFromNativePrompt(ui, lane, correct, worker));
                marker("P7_NATIVE_FRESH_COLD_DIALOG_READ_ONLY_VERIFIED");
            } finally {
                worker.shutdownNow();
            }
            var detached = KanataDurableTxControl.qaNativeFreshEnrollmentRoot(context, lane);
            var control = KanataDurableTxControl.probe(context, detached,
                    KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE, KanataDurableTxControl.FaultInjector.NONE);
            assertFalse(control.blocked);
            assertNotNull(control.headRecord);
            assertEquals("Cold reopen must use the enrolled generation", pinned[1], control.headRecord.activeGenerationId);
            assertEquals("Cold reopen must preserve the published HEAD", pinned[2], control.headRecord.recordDigest);
            var generation = KanataDurableTxControl.generationDir(detached, control.headRecord.activeGenerationId);
            var backup = new java.io.File(generation, "envelope.json.bak");
            assertTrue("Own a fresh test sidecar before removing it", backup.createNewFile());
            try {
                assertFalse(KanataP7NativeFreshEnrollmentRehearsal.verifyReadback(context, lane, correct));
                assertTrue("Read-only verification must not recover the envelope backup", backup.isFile());
            } finally { assertTrue("Clean up only our owned test sidecar", backup.delete()); }
            assertTrue(KanataP7NativeFreshEnrollmentRehearsal.verifyReadback(context, lane, correct));
            var after = KanataDurableTxControl.probe(context, detached,
                    KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE, KanataDurableTxControl.FaultInjector.NONE);
            assertFalse(after.blocked);
            assertNotNull(after.headRecord);
            assertEquals(pinned[1], after.headRecord.activeGenerationId);
            assertEquals(pinned[2], after.headRecord.recordDigest);
        } finally {
            Arrays.fill(correct, '\0');
            Arrays.fill(wrong, '\0');
        }
        var current = KanataDurableTxControl.probe(context, KanataDurableTxControl.defaultControlRoot(context),
                KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE, KanataDurableTxControl.FaultInjector.NONE);
        assertNull(current.headRecord);
        marker("P7_NATIVE_FRESH_AUTH_COLD_PROCESS_PINNED_READBACK");
    }

    private static boolean reopenFromNativePrompt(ActivityScenario<KanataP7NativeEnrollmentHost> ui,
            String lane, char[] fixturePassword, java.util.concurrent.Executor worker) throws Exception {
        var result = new CompletableFuture<Boolean>();
        ui.onActivity(activity -> {
            var dialog = KanataP7NativeFreshEnrollmentRehearsal.showReadOnlyReopen(activity,
                    lane, worker, result::complete);
            var field = findField(dialog.getWindow().getDecorView());
            assertNotNull(field);
            field.setText(fixturePassword, 0, fixturePassword.length);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
        return result.get(45, TimeUnit.SECONDS);
    }

    private static void marker(String value) {
        var status = new android.os.Bundle();
        status.putString("p7_replay_stage", value);
        InstrumentationRegistry.getInstrumentation().sendStatus(2, status);
    }

    private static EditText findField(android.view.View candidate) {
        if (candidate instanceof EditText) return (EditText) candidate;
        if (candidate instanceof android.view.ViewGroup) {
            var group = (android.view.ViewGroup) candidate;
            for (int i = 0; i < group.getChildCount(); i++) {
                var match = findField(group.getChildAt(i));
                if (match != null) return match;
            }
        }
        return null;
    }
}
