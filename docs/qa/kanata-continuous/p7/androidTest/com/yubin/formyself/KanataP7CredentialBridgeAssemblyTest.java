package com.yubin.formyself;

import android.util.AtomicFile;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.*;

public class KanataP7CredentialBridgeAssemblyTest {
    private static final String KEK = "42".repeat(32);
    private static final String DIGEST = "af".repeat(32);
    private static final KanataP7ActiveEnvelopeProof.Binding BINDING = new KanataP7ActiveEnvelopeProof.Binding(
            "rotation-prepare", "owner-current", 7, 4, "correct-gen", 9, DIGEST);
    private static final KanataP7CredentialBridgeAssembly.Request REQUEST = new KanataP7CredentialBridgeAssembly.Request(
            KanataP7CredentialBridgeAssembly.PROTOCOL, "client-challenge-1", BINDING);

    @Rule public TemporaryFolder files = new TemporaryFolder();

    private final class Fixture implements KanataP7CredentialBridgeAssembly.NativeGuard,
            KanataP7CredentialBridgeAssembly.Authority {
        final File root;
        final KanataP7CredentialBridgeAssembly adapter;
        boolean locked;
        boolean routeVerified = true;
        boolean revokeAtRoute;
        boolean refuseAfterWork;
        int acquisitions;
        int guardChecksInLock;
        String installation = "first-install";
        long sequence = 9;
        String activeGeneration = "correct-gen";
        long now = 100;
        KanataP7CredentialBridgeAssembly.Scope scope = scope("owner-current", "lease-1", 3, 4);

        Fixture() throws Exception {
            this(null);
        }

        Fixture(char[] nativeFixture) throws Exception {
            root = files.newFolder();
            File envelope = KanataDurableTxControl.generationEnvelopeFile(root, "correct-gen");
            Files.createDirectories(envelope.getParentFile().toPath());
            var header = KanataKeyEnvelope.newHeader();
            byte[] key = nativeFixture == null ? new byte[32]
                    : KanataP7NativeCredentialKdf.derive(nativeFixture, header.getString("salt"));
            byte[] dek = null;
            try {
                if (nativeFixture == null) KanataKeyEnvelope.decodeKek(KEK, key);
                dek = KanataKeyEnvelope.create(new AtomicFile(envelope), header, key);
            } finally {
                Arrays.fill(key, (byte) 0);
                if (dek != null) Arrays.fill(dek, (byte) 0);
            }
            adapter = new KanataP7CredentialBridgeAssembly(this, this, () -> now);
        }

        @Override public KanataP7CredentialBridgeAssembly.Scope requireCurrent() {
            if (locked) guardChecksInLock++;
            return scope;
        }

        @Override public boolean routeAndInventoryVerified(File root, KanataDurableTxControl.AuthoritativeState state) {
            assertTrue(locked);
            assertSame(this.root, root);
            if (revokeAtRoute) scope = null;
            return routeVerified;
        }

        @Override public <T> T readLocked(KanataP7CredentialBridgeAssembly.LockedWork<T> work) throws Exception {
            assertFalse(locked);
            locked = true;
            acquisitions++;
            try {
                T result = work.run(root, new KanataDurableTxControl.AuthoritativeState(true, false, "READY", "fixture",
                        new KanataDurableTxControl.InstallationRegistry(1, 1, 1, installation,
                                "com.yubin.formyself.p7qa", "hmac", "aead", 0),
                        new KanataDurableTxControl.ControlRecord(1, installation, sequence, "test", "genesis", "scope",
                                Collections.singletonList("vault"), "historical-owner", 4, "FINALIZED", "NONE", false,
                                "", null, null, activeGeneration, "", "", "fixture", 0, DIGEST),
                        new KanataDurableTxControl.LegacyInventory(true, false, false, false, false, false, false,
                                "CLEAN", Collections.emptyList())));
                if (refuseAfterWork) throw new IOException("fixture lock changed");
                return result;
            } finally {
                locked = false;
            }
        }
    }

    private static KanataP7CredentialBridgeAssembly.Scope scope(String owner, String lease, long life, long admission) {
        return new KanataP7CredentialBridgeAssembly.Scope(owner, 7, lease, life, admission);
    }

    @Test public void lockScopedGuardAndExistingEnvelopeVerifyAcrossBothCalls() throws Exception {
        Fixture f = new Fixture();
        var offer = f.adapter.beginCurrentCredentialProof(REQUEST);
        var result = f.adapter.verifyCurrentCredentialProof(REQUEST, offer.challengeId(), KEK);
        assertSame(REQUEST, result.request());
        assertTrue(result.verified());
        assertEquals(2, f.acquisitions);
        assertEquals(6, f.guardChecksInLock);
        assertThrows(IOException.class, () -> f.adapter.verifyCurrentCredentialProof(REQUEST, offer.challengeId(), KEK));
    }

    @Test public void ownerConnectionLifecycleAndAdmissionEachInvalidateTheTicket() throws Exception {
        for (var newer : Arrays.asList(scope("other-owner", "lease-1", 3, 4), scope("owner-current", "lease-2", 3, 4),
                scope("owner-current", "lease-1", 4, 4), scope("owner-current", "lease-1", 3, 5), null)) {
            Fixture f = new Fixture();
            var offer = f.adapter.beginCurrentCredentialProof(REQUEST);
            f.scope = newer;
            assertThrows(IOException.class, () -> f.adapter.verifyCurrentCredentialProof(REQUEST, offer.challengeId(), KEK));
            assertEquals(1, f.acquisitions);
        }
    }

    @Test public void freshlyChecksHeadInstallationAndInventoryInsideBothLocks() throws Exception {
        Fixture f = new Fixture();
        var offer = f.adapter.beginCurrentCredentialProof(REQUEST);
        f.sequence++;
        assertThrows(IOException.class, () -> f.adapter.verifyCurrentCredentialProof(REQUEST, offer.challengeId(), KEK));
        f.sequence--;
        var second = f.adapter.beginCurrentCredentialProof(REQUEST);
        f.installation = "different-install";
        assertThrows(IOException.class, () -> f.adapter.verifyCurrentCredentialProof(REQUEST, second.challengeId(), KEK));
        var third = f.adapter.beginCurrentCredentialProof(REQUEST);
        f.routeVerified = false;
        assertThrows(IOException.class, () -> f.adapter.verifyCurrentCredentialProof(REQUEST, third.challengeId(), KEK));
        assertEquals(6, f.acquisitions);
    }

    @Test public void rejectsRevocationInsideLockAndLockChangeAfterWork() throws Exception {
        Fixture f = new Fixture();
        var offer = f.adapter.beginCurrentCredentialProof(REQUEST);
        f.revokeAtRoute = true;
        assertThrows(IOException.class, () -> f.adapter.verifyCurrentCredentialProof(REQUEST, offer.challengeId(), KEK));
        f.scope = scope("owner-current", "lease-1", 3, 4);
        f.revokeAtRoute = false;
        var second = f.adapter.beginCurrentCredentialProof(REQUEST);
        f.refuseAfterWork = true;
        assertThrows(IOException.class, () -> f.adapter.verifyCurrentCredentialProof(REQUEST, second.challengeId(), KEK));
        f.refuseAfterWork = false;
        assertThrows(IOException.class, () -> f.adapter.verifyCurrentCredentialProof(REQUEST, second.challengeId(), KEK));
    }

    @Test public void staleCancelDoesNotInvalidateAReplacementChallenge() throws Exception {
        Fixture f = new Fixture();
        var old = f.adapter.beginCurrentCredentialProof(REQUEST);
        var fresh = f.adapter.beginCurrentCredentialProof(REQUEST);
        f.adapter.cancelCurrentCredentialProof(REQUEST, old.challengeId());
        assertTrue(f.adapter.verifyCurrentCredentialProof(REQUEST, fresh.challengeId(), KEK).verified());
        var next = f.adapter.beginCurrentCredentialProof(REQUEST);
        f.adapter.cancelCurrentCredentialProof(REQUEST, next.challengeId());
        assertThrows(IOException.class, () -> f.adapter.verifyCurrentCredentialProof(REQUEST, next.challengeId(), KEK));
    }

    @Test public void rejectsWrongProtocolBeforeLockAcquisition() throws Exception {
        Fixture f = new Fixture();
        assertThrows(IOException.class, () -> f.adapter.beginCurrentCredentialProof(
                new KanataP7CredentialBridgeAssembly.Request("wrong", REQUEST.nonce(), BINDING)));
        assertEquals(0, f.acquisitions);
    }
    @Test public void wrongKekConsumesChallengeAndAnewAttemptStillWorks() throws Exception {
        Fixture f = new Fixture();
        var old = f.adapter.beginCurrentCredentialProof(REQUEST);
        assertThrows(IOException.class, () -> f.adapter.verifyCurrentCredentialProof(
                REQUEST, old.challengeId(), "99".repeat(32)));
        assertThrows(IOException.class, () -> f.adapter.verifyCurrentCredentialProof(REQUEST, old.challengeId(), KEK));
        var retry = f.adapter.beginCurrentCredentialProof(REQUEST);
        assertTrue(f.adapter.verifyCurrentCredentialProof(REQUEST, retry.challengeId(), KEK).verified());
    }

    @Test public void refusesSelfReportedOwnerAndGenerationChangeOnVerify() throws Exception {
        Fixture f = new Fixture();
        var forgedBinding = new KanataP7ActiveEnvelopeProof.Binding(
                "rotation-prepare", "forged-owner", 7, 4, "correct-gen", 9, DIGEST);
        var forged = new KanataP7CredentialBridgeAssembly.Request(
                KanataP7CredentialBridgeAssembly.PROTOCOL, REQUEST.nonce(), forgedBinding);
        assertThrows(IOException.class, () -> f.adapter.beginCurrentCredentialProof(forged));
        assertEquals(0, f.acquisitions);
        var offer = f.adapter.beginCurrentCredentialProof(REQUEST);
        f.activeGeneration = "other-gen";
        assertThrows(IOException.class, () -> f.adapter.verifyCurrentCredentialProof(REQUEST, offer.challengeId(), KEK));
    }

    @Test public void realWorkerExchangeHasNoPluginMethodRoute() throws Exception {
        var plugin = KanataSqlitePlugin.class;
        var begin = plugin.getDeclaredMethod("beginP7HostReauthentication", MainActivity.class);
        var finish = plugin.getDeclaredMethod("finishP7HostReauthentication",
                MainActivity.class, KanataP7CredentialBridgeAssembly.Offer.class, byte[].class,
                KanataP7PersistedAuthProbe.VerifiedSlotObservation.class);
        var drain = plugin.getDeclaredMethod("rehearseP7MaintenanceDrain",
                MainActivity.class, KanataP7CredentialBridgeAssembly.Offer.class, byte[].class,
                KanataP7PersistedAuthProbe.VerifiedSlotObservation.class);
        for (var method : new java.lang.reflect.Method[] {begin, finish, drain}) {
            int visibility = Modifier.PUBLIC | Modifier.PROTECTED | Modifier.PRIVATE;
            assertEquals("Native host methods must be package-local", 0, method.getModifiers() & visibility);
            assertEquals(java.util.concurrent.CompletableFuture.class, method.getReturnType());
            assertNull(method.getAnnotation(com.getcapacitor.PluginMethod.class));
        }
        for (var method : plugin.getDeclaredMethods()) {
            String name = method.getName().toLowerCase(java.util.Locale.ROOT);
            if (name.contains("credential") || name.contains("reauthentication") || name.contains("hostproof")) {
                assertNull("Credential helper exposed to Capacitor: " + method.getName(),
                        method.getAnnotation(com.getcapacitor.PluginMethod.class));
            }
        }
    }

    @Test public void nativeBytesUseSameOneShotScopeAndAreErasedAfterUse() throws Exception {
        Fixture f = new Fixture();
        var offer = f.adapter.beginCurrentCredentialProof(REQUEST);
        byte[] candidate = new byte[32];
        KanataKeyEnvelope.decodeKek(KEK, candidate);
        assertTrue(f.adapter.verifyNativeCurrentCredentialProof(REQUEST, offer.challengeId(), candidate).verified());
        assertArrayEquals(new byte[32], candidate);
        KanataKeyEnvelope.decodeKek(KEK, candidate);
        assertThrows(IOException.class, () ->
                f.adapter.verifyNativeCurrentCredentialProof(REQUEST, offer.challengeId(), candidate));
        assertArrayEquals(new byte[32], candidate);
        assertEquals(2, f.acquisitions);
    }

    @Test public void revokedNativeOwnerIsDeniedAndCandidateErasedBeforeLock() throws Exception {
        Fixture f = new Fixture();
        var offer = f.adapter.beginCurrentCredentialProof(REQUEST);
        byte[] candidate = new byte[32];
        KanataKeyEnvelope.decodeKek(KEK, candidate);
        f.scope = scope("owner-current", "old-lease", 4, 5);
        assertThrows(IOException.class, () ->
                f.adapter.verifyNativeCurrentCredentialProof(REQUEST, offer.challengeId(), candidate));
        assertArrayEquals(new byte[32], candidate);
        assertEquals(1, f.acquisitions);
    }

    @Test public void nativePromptHandsOffToOffMainKdfThenVerifiedAssembly() throws Exception {
        String phrase = "p7-only-native-handoff";
        char[] seed = phrase.toCharArray();
        Fixture f;
        try { f = new Fixture(seed); }
        finally { Arrays.fill(seed, '\0'); }
        var offer = f.adapter.beginCurrentCredentialProof(REQUEST);
        var kdfWorker = java.util.concurrent.Executors.newSingleThreadExecutor();
        var proofWorker = java.util.concurrent.Executors.newSingleThreadExecutor();
        var observed = new java.util.concurrent.atomic.AtomicReference<byte[]>();
        var context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().getTargetContext();
        var intent = new android.content.Intent(context, KanataP7SafDocumentsUiHost.class);
        try (var attempt = new KanataP7NativeCredentialAttempt(offer, kdfWorker, proofWorker, (current, key) -> {
                observed.set(key);
                return f.adapter.verifyNativeCurrentCredentialProof(current.request(), current.challengeId(), key).verified();
            });
            var scenario = androidx.test.core.app.ActivityScenario.<KanataP7SafDocumentsUiHost>launch(intent)) {
            scenario.onActivity(host -> {
                var dialog = KanataP7NativeCredentialPrompt.show(host, attempt::submit);
                var entry = KanataP7NativeCredentialPromptTest.inputOf(dialog);
                entry.setText(phrase);
                dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
                assertEquals(0, entry.length());
            });
            assertEquals(KanataP7NativeCredentialAttempt.Outcome.VERIFIED,
                attempt.result().get(10, java.util.concurrent.TimeUnit.SECONDS));
            assertArrayEquals(new byte[32], observed.get());
        } finally {
            kdfWorker.shutdownNow();
            proofWorker.shutdownNow();
        }
    }

    @Test public void observedAuthAndScopedEnvelopeMustBothVerify() throws Exception {
        verifyWithPersistedSlot(false);
    }

    @Test public void authSlotChangedBeforeHandoffRefusesWithoutEnteringEnvelopeScope() throws Exception {
        verifyWithPersistedSlot(true);
    }

    private void verifyWithPersistedSlot(boolean changeBeforeWorker) throws Exception {
        var context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertTrue(KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(BuildConfig.DEBUG,
                BuildConfig.KANATA_P7_SYNTHETIC, BuildConfig.KANATA_M2_SYNTHETIC, context.getPackageName()));
        var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,
                android.content.Context.MODE_PRIVATE);
        String active = "my_master_password_verifier_v1";
        String target = "my_master_password_verifier_target_v1";
        String record = KanataP7PersistedAuthProbeTest.RECORD;
        assertFalse(prefs.contains(active));
        assertFalse(prefs.contains(target));
        char[] password = "test-é😀\ud800".toCharArray();
        var credentialWorker = java.util.concurrent.Executors.newSingleThreadExecutor();
        var proofWorker = java.util.concurrent.Executors.newSingleThreadExecutor();
        var queued = new java.util.concurrent.ArrayBlockingQueue<Runnable>(1);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        try {
            Fixture fixture = new Fixture(password);
            var offer = fixture.adapter.beginCurrentCredentialProof(REQUEST);
            assertTrue(prefs.edit().putString(active, record).commit());
            try (var attempt = KanataP7NativeCredentialAttempt.forPersistedAuth(context, offer,
                    credentialWorker, queued::add, (current, key, auth) -> {
                        assertNotNull(auth);
                        assertTrue(auth.stillCurrent());
                        calls.incrementAndGet();
                        return fixture.adapter.verifyNativeCurrentCredentialProof(
                                current.request(), current.challengeId(), key).verified();
                    })) {
                attempt.submit(password);
                Runnable task = queued.poll(10, java.util.concurrent.TimeUnit.SECONDS);
                assertNotNull("Auth and credential workers did not queue read-only proof", task);
                if (changeBeforeWorker) assertTrue(prefs.edit().putString(target, record).commit());
                proofWorker.execute(task);
                assertEquals(changeBeforeWorker ? KanataP7NativeCredentialAttempt.Outcome.REFUSED
                        : KanataP7NativeCredentialAttempt.Outcome.VERIFIED,
                        attempt.result().get(10, java.util.concurrent.TimeUnit.SECONDS));
                assertEquals(changeBeforeWorker ? 0 : 1, calls.get());
                assertEquals(changeBeforeWorker ? 1 : 2, fixture.acquisitions);
                assertEquals(record, prefs.getString(active, null));
            } finally {
                fixture.adapter.cancelCurrentCredentialProof(REQUEST, offer.challengeId());
            }
        } finally {
            Arrays.fill(password, '\0');
            credentialWorker.shutdownNow();
            proofWorker.shutdownNow();
            var cleanup = prefs.edit();
            if (record.equals(prefs.getString(active, null))) cleanup.remove(active);
            if (changeBeforeWorker && record.equals(prefs.getString(target, null))) cleanup.remove(target);
            assertTrue(cleanup.commit());
        }
    }

    @Test public void cancellingQueuedNativeInputDoesNotCallWorkerProof() throws Exception {
        Fixture f = new Fixture();
        var offer = f.adapter.beginCurrentCredentialProof(REQUEST);
        var queued = new java.util.concurrent.atomic.AtomicReference<Runnable>();
        var claims = new java.util.concurrent.atomic.AtomicInteger();
        try (var attempt = new KanataP7NativeCredentialAttempt(offer, queued::set, Runnable::run, (unused, key) -> {
                claims.incrementAndGet();
                return true;
            })) {
            char[] borrowed = "p7-only-cancel".toCharArray();
            try { attempt.submit(borrowed); }
            finally { Arrays.fill(borrowed, '\0'); }
            assertNotNull(queued.get());
            attempt.close();
            queued.get().run();
            assertEquals(KanataP7NativeCredentialAttempt.Outcome.REFUSED, attempt.result().get());
            assertEquals(0, claims.get());
            assertEquals(1, f.acquisitions);
        }
    }
}
