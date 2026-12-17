package com.yubin.formyself;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.UUID;

/**
 * Single native restore-stage review per instance. Never starts a picker, accepts
 * a URI, opens a database, or authorizes a commit. The Activity/worker must call
 * revoke on cancellation, backgrounding or lease revocation, and supply only
 * freshly verified native bindings (not bridge arguments) at each stage.
 */
final class KanataP7RestoreStageReview {
    private static final long REVIEW_TTL_MS = 30_000L;

    record Scope(String installationId, String ownerId, long sessionRevision, long lifecycleEpoch,
                 long admissionEpoch, String activeGenerationId, String headDigest) {}
    record VerifiedArtifact(String sha256, long bytes) {}
    record Review(String reviewId) {}

    /** Native-only descriptor of an already-owned, bounded QA source, never a URI or a grant. */
    static final class OwnedSyntheticSource {
        private final String sha256;
        private final int bytes;
        private OwnedSyntheticSource(String sha256, int bytes) {
            this.sha256 = sha256;
            this.bytes = bytes;
        }
        private boolean matches(OwnedSyntheticSource other) {
            return other != null && bytes == other.bytes && sha256.equals(other.sha256);
        }
    }

    /**
     * Parse only a complete in-memory source already read through the native owned-grant path.
     * This check is not authentication, file admission or a product profile decision.
     */
    static OwnedSyntheticSource fingerprintOwnedSyntheticSource(byte[] ownedBytes)
            throws IOException, NoSuchAlgorithmException {
        if (!KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(BuildConfig.DEBUG,
                BuildConfig.KANATA_P7_SYNTHETIC, BuildConfig.KANATA_M2_SYNTHETIC, BuildConfig.APPLICATION_ID)
                || ownedBytes == null || ownedBytes.length <= KanataKpb1PublicHeaderAdmission.HEADER_BYTES
                || ownedBytes.length > 65_536) return null;
        try (var header = new ByteArrayInputStream(ownedBytes, 0, KanataKpb1PublicHeaderAdmission.HEADER_BYTES)) {
            if (KanataKpb1PublicHeaderAdmission.inspectAndClose(header)
                    != KanataKpb1PublicHeaderAdmission.Rejection.SYNTHETIC_PROFILE) return null;
        }
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(ownedBytes);
        var hex = new StringBuilder(64);
        for (byte b : hash) {
            hex.append(Character.forDigit((b >>> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
        }
        return new OwnedSyntheticSource(hex.toString(), ownedBytes.length);
    }

    /** Binds the preselected bytes to the exact stream consumed by native staging. */
    static OwnedSyntheticSource verifyConsumedSource(OwnedSyntheticSource expected,
            KanataP7RestoreSourceSeal.Fingerprint consumed) {
        return expected != null && consumed != null && consumed.matches(expected.sha256, expected.bytes)
                ? expected : null;
    }

    static final class StageTicket {
        private StageTicket() {}
    }

    private record Pending(StageTicket ticket, Scope scope, OwnedSyntheticSource source, long beganAt) {}
    private record Sealed(Review review, Scope scope, OwnedSyntheticSource source, VerifiedArtifact artifact,
                          long sealedAt) {}
    private Pending pending;
    private Sealed sealed;

    synchronized StageTicket begin(Scope current, OwnedSyntheticSource ownedSource, long nowMs) {
        revoke();
        if (!valid(current) || ownedSource == null || nowMs < 0) return null;
        StageTicket ticket = new StageTicket();
        pending = new Pending(ticket, current, ownedSource, nowMs);
        return ticket;
    }

    /** The artifact must already have been confirmed by the native staging worker. */
    synchronized Review seal(StageTicket ticket, Scope current, OwnedSyntheticSource verifiedSource,
                             VerifiedArtifact artifact, long nowMs) {
        if (pending == null || ticket != pending.ticket()) return null;
        Pending offer = pending;
        pending = null;
        if (!offer.scope().equals(current) || !offer.source().matches(verifiedSource) || !valid(artifact)
                || nowMs < offer.beganAt() || nowMs - offer.beganAt() > REVIEW_TTL_MS) return null;
        Review review = new Review(UUID.randomUUID().toString());
        sealed = new Sealed(review, current, verifiedSource, artifact, nowMs);
        return review;
    }

    /** Consumes a matching ID once. True only permits showing an already-staged result. */
    synchronized boolean takeForReview(String reviewId, Scope current, OwnedSyntheticSource observedSource,
                                       VerifiedArtifact observed, long nowMs) {
        if (sealed == null || !sealed.review().reviewId().equals(reviewId)) return false;
        Sealed offer = sealed;
        sealed = null;
        return offer.scope().equals(current) && offer.source().matches(observedSource)
                && offer.artifact().equals(observed)
                && nowMs >= offer.sealedAt() && nowMs - offer.sealedAt() <= REVIEW_TTL_MS;
    }

    synchronized void revoke() {
        pending = null;
        sealed = null;
    }

    private static boolean id(String value) {
        return value != null && value.matches("[a-zA-Z0-9][a-zA-Z0-9_-]{0,127}");
    }

    private static boolean digest(String value) {
        return value != null && value.matches("[a-f0-9]{64}");
    }

    private static boolean valid(Scope value) {
        return value != null && id(value.installationId()) && id(value.ownerId())
                && value.ownerId().startsWith("native-") && value.sessionRevision() >= 0
                && value.lifecycleEpoch() >= 0 && value.admissionEpoch() >= 0
                && id(value.activeGenerationId()) && digest(value.headDigest());
    }

    private static boolean valid(VerifiedArtifact value) {
        return value != null && digest(value.sha256()) && value.bytes() > 0;
    }
}
