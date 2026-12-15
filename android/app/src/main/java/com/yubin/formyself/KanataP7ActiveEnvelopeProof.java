package com.yubin.formyself;

import android.util.AtomicFile;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Unregistered read-only P7 credential-proof core. The native caller must freshly authenticate
 * the supplied durable head under control.lock and supply the live owner and verified P7 route
 * under its operation lease for EACH call. Never use a proof to authorize a subsequent write.
 */
final class KanataP7ActiveEnvelopeProof {
    private static final long TTL_MS = 30_000;
    private static final long MAX_SAFE_INTEGER = 9_007_199_254_740_991L;
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_-]{0,127}");
    private static final Pattern NONCE = Pattern.compile("[A-Za-z0-9_-]{16,128}");
    private static final Pattern DIGEST = Pattern.compile("[a-f0-9]{64}");

    record Binding(String purpose, String ownerId, long sessionRevision, long authoritativeEpoch,
                   String generationId, long sequence, String recordDigest) {}
    record LiveOwner(String ownerId, long sessionRevision) {}
    record Offer(String challengeId, String salt) {}

    private record Pending(Binding binding, String nonce, String challengeId, long startedMs, String envelope) {}
    private Pending pending;

    synchronized Offer beginLocked(boolean exactP7Identity, boolean routeAndInventoryVerified,
            File controlRoot, KanataDurableTxControl.AuthoritativeState state,
            LiveOwner owner, Binding binding, String nonce, long elapsedMs) throws Exception {
        pending = null;
        require(matches(NONCE, nonce) && elapsedMs >= 0);
        JSONObject envelope = readActiveEnvelope(exactP7Identity, routeAndInventoryVerified, controlRoot, state, owner, binding);
        String id = UUID.randomUUID().toString();
        pending = new Pending(binding, nonce, id, elapsedMs, envelope.toString());
        return new Offer(id, envelope.getString("salt"));
    }

    /**
     * Consumes one challenge (success OR failure), rejecting expiry, an owner/head change,
     * and an envelope replacement. DEK authentication and parsing are the existing M envelope
     * implementation, not a test-only verifier. No key material leaves this method.
     */
    synchronized void verifyLocked(boolean exactP7Identity, boolean routeAndInventoryVerified,
            File controlRoot, KanataDurableTxControl.AuthoritativeState state,
            LiveOwner owner, Binding binding, String nonce, String challengeId,
            String candidateKekHex, long elapsedMs) throws Exception {
        byte[] kek = new byte[32];
        try {
            JSONObject actual = consumeLocked(exactP7Identity, routeAndInventoryVerified, controlRoot,
                    state, owner, binding, nonce, challengeId, elapsedMs);
            try {
                KanataKeyEnvelope.decodeKek(candidateKekHex, kek);
            } catch (Exception refused) {
                throw new IOException("P7_ACTIVE_ENVELOPE_REFUSED");
            }
            verifyKek(kek, actual);
        } finally {
            Arrays.fill(kek, (byte) 0);
        }
    }

    /** Consumes and erases the caller-owned native KEK, even on stale authority or invalid input. */
    synchronized void verifyNativeLocked(boolean exactP7Identity, boolean routeAndInventoryVerified,
            File controlRoot, KanataDurableTxControl.AuthoritativeState state,
            LiveOwner owner, Binding binding, String nonce, String challengeId,
            byte[] candidateKek, long elapsedMs) throws Exception {
        try {
            JSONObject actual = consumeLocked(exactP7Identity, routeAndInventoryVerified, controlRoot,
                    state, owner, binding, nonce, challengeId, elapsedMs);
            require(candidateKek != null && candidateKek.length == 32);
            verifyKek(candidateKek, actual);
        } finally {
            if (candidateKek != null) Arrays.fill(candidateKek, (byte) 0);
        }
    }

    private JSONObject consumeLocked(boolean exactP7Identity, boolean routeAndInventoryVerified,
            File controlRoot, KanataDurableTxControl.AuthoritativeState state,
            LiveOwner owner, Binding binding, String nonce, String challengeId, long elapsedMs) throws Exception {
        Pending challenge = pending;
        pending = null;
        require(challenge != null && challenge.binding().equals(binding) && challenge.nonce().equals(nonce)
                && challenge.challengeId().equals(challengeId)
                && elapsedMs >= challenge.startedMs() && elapsedMs - challenge.startedMs() < TTL_MS);
        JSONObject actual = readActiveEnvelope(exactP7Identity, routeAndInventoryVerified, controlRoot, state, owner, binding);
        require(challenge.envelope().equals(actual.toString()));
        return actual;
    }

    private static void verifyKek(byte[] kek, JSONObject actual) throws Exception {
        byte[] dek = null;
        try {
            dek = KanataKeyEnvelope.unwrap(kek, actual);
            require(dek.length == 32);
        } catch (Exception refused) {
            throw new IOException("P7_ACTIVE_ENVELOPE_REFUSED");
        } finally {
            if (dek != null) Arrays.fill(dek, (byte) 0);
        }
    }

    synchronized void invalidate() {
        pending = null;
    }

    private static JSONObject readActiveEnvelope(boolean exactP7Identity, boolean routeAndInventoryVerified,
            File controlRoot, KanataDurableTxControl.AuthoritativeState st, LiveOwner owner, Binding binding)
            throws Exception {
        require(controlRoot != null && st != null && st.installation != null && st.headRecord != null);
        require(owner != null && binding != null && matches(ID, binding.ownerId())
                && matches(ID, binding.generationId()) && matches(DIGEST, binding.recordDigest())
                && safe(binding.sessionRevision()) && safe(binding.authoritativeEpoch()) && safe(binding.sequence())
                && ("rotation-prepare".equals(binding.purpose()) || "restore-prepare".equals(binding.purpose())
                    || "backup-export".equals(binding.purpose()))
                && binding.ownerId().equals(owner.ownerId()) && binding.sessionRevision() == owner.sessionRevision());

        KanataDurableTxControl.ControlRecord head = st.headRecord;
        require(binding.sequence() == head.sequence && binding.authoritativeEpoch() == head.epoch
                && binding.recordDigest().equals(head.recordDigest)
                && Objects.equals(st.installation.installationId, head.installationId));
        require(KanataSqliteActivationPolicy.evaluateP7Admission(
                exactP7Identity, KanataSqliteActivationPolicy.P7_PACKAGE_NAME.equals(st.installation.packageName),
                st.initialized, st.blocked, st.recoveryAction, true, head.state, head.cleanupStatus,
                head.cleanupPendingParticipants == null || !head.cleanupPendingParticipants.isEmpty(),
                head.activeGenerationId, binding.generationId(), routeAndInventoryVerified,
                st.legacyInventory != null && st.legacyInventory.clean && !st.legacyInventory.orphanOrConflict).open);

        // Never choose a path from the JS binding. Require no AtomicFile recovery artifacts:
        // openRead is otherwise allowed to replace/clean files.
        File envelope = KanataDurableTxControl.generationEnvelopeFile(controlRoot, head.activeGenerationId);
        require(envelope.isFile() && !new File(envelope.getPath() + ".bak").exists()
                && !new File(envelope.getPath() + ".new").exists());
        return KanataKeyEnvelope.readHeader(new AtomicFile(envelope));
    }

    private static boolean matches(Pattern pattern, String s) {
        return s != null && pattern.matcher(s).matches();
    }

    private static boolean safe(long n) {
        return n >= 0 && n <= MAX_SAFE_INTEGER;
    }

    private static void require(boolean condition) throws IOException {
        if (!condition) throw new IOException("P7_ACTIVE_ENVELOPE_REFUSED");
    }
}
