package com.yubin.formyself;

import android.util.AtomicFile;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class KanataP7ActiveEnvelopeProofTest {
    private static final String KEK = "42".repeat(32);
    private static final String DIGEST = "af".repeat(32);
    private static final String NONCE = "client-challenge-1";
    private static final String GEN = "correct-gen";
    private static final String PACKAGE = "com.yubin.formyself.p7qa";
    private static final KanataP7ActiveEnvelopeProof.LiveOwner OWNER =
            new KanataP7ActiveEnvelopeProof.LiveOwner("owner-current", 7);
    private static final KanataP7ActiveEnvelopeProof.Binding BINDING = binding("rotation-prepare", GEN, 7, 4, 9, DIGEST);

    @Rule public TemporaryFolder files = new TemporaryFolder();

    private final KanataP7ActiveEnvelopeProof proof = new KanataP7ActiveEnvelopeProof();

    private static KanataP7ActiveEnvelopeProof.Binding binding(String purpose, String gen, long revision, long epoch,
            long sequence, String digest) {
        return new KanataP7ActiveEnvelopeProof.Binding(purpose, "owner-current", revision, epoch, gen, sequence, digest);
    }

    private static KanataDurableTxControl.AuthoritativeState state(String pkg, String action, String status, long sequence) {
        return new KanataDurableTxControl.AuthoritativeState(true, false, action, "test",
                new KanataDurableTxControl.InstallationRegistry(1, 1, 1, "install-test", pkg, "hmac", "aead", 0),
                new KanataDurableTxControl.ControlRecord(1, "install-test", sequence, "tx", "genesis", "scope",
                        List.of("vault"), "historical-owner", 4, status, "NONE", false, "", null, null, GEN,
                        "", "", "test", 0, DIGEST),
                new KanataDurableTxControl.LegacyInventory(true, false, false, false, false, false, false, "CLEAN", List.of()));
    }

    private static KanataDurableTxControl.AuthoritativeState ready() {
        return state(PACKAGE, "READY", "FINALIZED", 9);
    }

    private File fixture() throws Exception {
        File root = files.newFolder();
        writeEnvelope(root, GEN, KEK);
        return root;
    }

    private static void writeEnvelope(File root, String generation, String kekHex) throws Exception {
        File envelope = KanataDurableTxControl.generationEnvelopeFile(root, generation);
        Files.createDirectories(envelope.getParentFile().toPath());
        byte[] kek = new byte[32];
        KanataKeyEnvelope.decodeKek(kekHex, kek);
        byte[] fixtureDek = KanataKeyEnvelope.create(new AtomicFile(envelope), KanataKeyEnvelope.newHeader(), kek);
        Arrays.fill(fixtureDek, (byte) 0);
        Arrays.fill(kek, (byte) 0);
    }

    private KanataP7ActiveEnvelopeProof.Offer offer(File root) throws Exception {
        return proof.beginLocked(true, true, root, ready(), OWNER, BINDING, NONCE, 100);
    }

    private void verify(File root, KanataP7ActiveEnvelopeProof.Offer offer, String kek, long time) throws Exception {
        proof.verifyLocked(true, true, root, ready(), OWNER, BINDING, NONCE, offer.challengeId(), kek, time);
    }

    @Test public void existingMEvidenceAuthenticatesNoWriteWithOneUse() throws Exception {
        File root = fixture();
        File envelope = KanataDurableTxControl.generationEnvelopeFile(root, GEN);
        byte[] before = Files.readAllBytes(envelope.toPath());
        var offer = offer(root);
        assertEquals(KanataKeyEnvelope.readHeader(new AtomicFile(envelope)).getString("salt"), offer.salt());
        verify(root, offer, KEK, 101);
        assertArrayEquals(before, Files.readAllBytes(envelope.toPath()));
        assertThrows(IOException.class, () -> verify(root, offer, KEK, 102));
    }

    @Test public void wrongCredentialConsumesTicketAndCannotFallbackToAnotherGeneration() throws Exception {
        File root = fixture();
        String other = "11".repeat(32);
        writeEnvelope(root, "alternate-gen", other);
        var offer = offer(root);
        assertThrows(IOException.class, () -> verify(root, offer, other, 200));
        assertThrows(IOException.class, () -> verify(root, offer, KEK, 201));
        var requestedAlternate = binding("rotation-prepare", "alternate-gen", 7, 4, 9, DIGEST);
        assertThrows(IOException.class, () -> proof.beginLocked(true, true, root, ready(), OWNER,
                requestedAlternate, NONCE, 100));
    }

    @Test public void acceptsOnlyExactIdentityAndCleanFinalizedRoute() throws Exception {
        File root = fixture();
        assertThrows(IOException.class, () -> proof.beginLocked(false, true, root, ready(), OWNER, BINDING, NONCE, 100));
        assertThrows(IOException.class, () -> proof.beginLocked(true, false, root, ready(), OWNER, BINDING, NONCE, 100));
        assertThrows(IOException.class, () -> proof.beginLocked(true, true, root,
                state("com.yubin.formyself.m2qa", "READY", "FINALIZED", 9), OWNER, BINDING, NONCE, 100));
        assertThrows(IOException.class, () -> proof.beginLocked(true, true, root,
                state(PACKAGE, "READY", "DECISION", 9), OWNER, BINDING, NONCE, 100));
        assertThrows(IOException.class, () -> proof.beginLocked(true, true, root,
                state(PACKAGE, "BLOCKED_FINALIZED_CLEANUP_PENDING", "FINALIZED", 9), OWNER, BINDING, NONCE, 100));
    }

    @Test public void refusesRecoveryAndAnyBindingMismatch() throws Exception {
        File root = fixture();
        for (var bad : List.of(binding("restore-recovery", GEN, 7, 4, 9, DIGEST),
                binding("rotation-prepare", GEN, 8, 4, 9, DIGEST),
                binding("rotation-prepare", GEN, 7, 5, 9, DIGEST),
                binding("rotation-prepare", GEN, 7, 4, 10, DIGEST),
                binding("rotation-prepare", GEN, 7, 4, 9, "aa".repeat(32)))) {
            assertThrows(IOException.class, () -> proof.beginLocked(true, true, root, ready(), OWNER, bad, NONCE, 100));
        }
        var offer = offer(root);
        assertThrows(IOException.class, () -> proof.verifyLocked(true, true, root,
                state(PACKAGE, "READY", "FINALIZED", 10), OWNER, BINDING, NONCE, offer.challengeId(), KEK, 101));
        var fresh = offer(root);
        var changedOwner = new KanataP7ActiveEnvelopeProof.LiveOwner("owner-current", 8);
        assertThrows(IOException.class, () -> proof.verifyLocked(true, true, root,
                ready(), changedOwner, BINDING, NONCE, fresh.challengeId(), KEK, 101));
    }

    @Test public void rejectsEnvelopeReplacementAndDoesNotRecoverAtomicFileMarkers() throws Exception {
        File root = fixture();
        var offer = offer(root);
        writeEnvelope(root, GEN, KEK);
        assertThrows(IOException.class, () -> verify(root, offer, KEK, 110));
        File envelope = KanataDurableTxControl.generationEnvelopeFile(root, GEN);
        var marker = new File(envelope.getPath() + ".bak").toPath();
        Files.write(marker, new byte[] {1});
        assertThrows(IOException.class, () -> offer(root));
        assertTrue(Files.exists(marker));
    }

    @Test public void rejectsExpiredCanceledAndUnboundChallenges() throws Exception {
        File root = fixture();
        var expired = offer(root);
        assertThrows(IOException.class, () -> verify(root, expired, KEK, 30_100));
        var canceled = offer(root);
        proof.invalidate();
        assertThrows(IOException.class, () -> verify(root, canceled, KEK, 400));
        var live = offer(root);
        assertThrows(IOException.class, () -> proof.verifyLocked(true, true, root, ready(), OWNER, BINDING,
                "different-challenge", live.challengeId(), KEK, 120));
    }

    @Test public void nativeCredentialMatchesWebCryptoAndUsesExistingAuthorityProof() throws Exception {
        var vector = KanataP7NativeCredentialKdf.derive("é😀\ud800\0A".toCharArray(), "AAAAAAAAAAAAAAAAAAAAAA==");
        byte[] expected = new byte[32];
        KanataKeyEnvelope.decodeKek("a9e48d14630560ae69c18c5f7632be594f7f5ef1dede8f85b2b2a2de51141693", expected);
        assertArrayEquals(expected, vector);
        Arrays.fill(vector, (byte) 0);
        Arrays.fill(expected, (byte) 0);

        File root = files.newFolder();
        File envelope = KanataDurableTxControl.generationEnvelopeFile(root, GEN);
        Files.createDirectories(envelope.getParentFile().toPath());
        var header = KanataKeyEnvelope.newHeader();
        char[] credential = "synthetic rotation".toCharArray();
        try {
            byte[] enrolled = KanataP7NativeCredentialKdf.derive(credential, header.getString("salt"));
            try {
                Arrays.fill(KanataKeyEnvelope.create(new AtomicFile(envelope), header, enrolled), (byte) 0);
            } finally {
                Arrays.fill(enrolled, (byte) 0);
            }
            var offer = offer(root);
            byte[] candidate = KanataP7NativeCredentialKdf.derive(credential, offer.salt());
            proof.verifyNativeLocked(true, true, root, ready(), OWNER, BINDING, NONCE, offer.challengeId(), candidate, 101);
            assertArrayEquals(new byte[32], candidate);

            var refused = offer(root);
            byte[] stale = KanataP7NativeCredentialKdf.derive(credential, refused.salt());
            assertThrows(IOException.class, () -> proof.verifyNativeLocked(true, true, root,
                    state(PACKAGE, "READY", "FINALIZED", 10), OWNER, BINDING, NONCE, refused.challengeId(), stale, 102));
            assertArrayEquals(new byte[32], stale);
            var malformed = offer(root);
            assertEquals("P7_ACTIVE_ENVELOPE_REFUSED",
                assertThrows(IOException.class, () -> verify(root, malformed, "malformed", 103)).getMessage());
            assertThrows(IOException.class, () -> verify(root, malformed, KEK, 104));
        } finally {
            Arrays.fill(credential, '\0');
        }
    }
}
