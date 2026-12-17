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
        String lane = UUID.randomUUID().toString().replace("-", "");
        var before = KanataDurableTxControl.probe(context, KanataDurableTxControl.defaultControlRoot(context),
                KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE, KanataDurableTxControl.FaultInjector.NONE);
        var worker = Executors.newSingleThreadExecutor();
        try {
            try (var ui = ActivityScenario.launch(MainActivity.class)) {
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
                assertFalse(KanataDurableTxControl.verifyQaNativeFreshEnrollment(context, lane, wrong));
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
            var auth = new java.io.File(KanataDurableTxControl.generationDir(detached,
                    detachedReady.headRecord.activeGenerationId), "p7-native-fresh-auth.v1");
            assertTrue(auth.delete());
            var detachedRefused = KanataDurableTxControl.probe(context, detached, keys, KanataDurableTxControl.FaultInjector.NONE);
            assertTrue(detachedRefused.blocked);
            assertEquals("P7_FRESH_AUTH_GENESIS_BINDING_INVALID", detachedRefused.reasonCode);
            assertEquals(detachedReady.headRecord.recordDigest, detachedRefused.headRecord.recordDigest);
            marker("P7_NATIVE_FRESH_AUTH_MISSING_REVISION_BLOCKED");
        } finally { worker.shutdownNow(); }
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
