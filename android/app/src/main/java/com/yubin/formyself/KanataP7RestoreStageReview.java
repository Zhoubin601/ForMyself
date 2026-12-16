package com.yubin.formyself;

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

    static final class StageTicket {
        private StageTicket() {}
    }

    private record Pending(StageTicket ticket, Scope scope) {}
    private record Sealed(Review review, Scope scope, VerifiedArtifact artifact, long sealedAt) {}
    private Pending pending;
    private Sealed sealed;

    synchronized StageTicket begin(Scope current) {
        revoke();
        if (!valid(current)) return null;
        StageTicket ticket = new StageTicket();
        pending = new Pending(ticket, current);
        return ticket;
    }

    /** The artifact must already have been confirmed by the native staging worker. */
    synchronized Review seal(StageTicket ticket, Scope current, VerifiedArtifact artifact, long nowMs) {
        if (pending == null || ticket != pending.ticket()) return null;
        Pending offer = pending;
        pending = null;
        if (!offer.scope().equals(current) || !valid(artifact) || nowMs < 0) return null;
        Review review = new Review(UUID.randomUUID().toString());
        sealed = new Sealed(review, current, artifact, nowMs);
        return review;
    }

    /** Consumes a matching ID once. True only permits showing an already-staged result. */
    synchronized boolean takeForReview(String reviewId, Scope current, VerifiedArtifact observed, long nowMs) {
        if (sealed == null || !sealed.review().reviewId().equals(reviewId)) return false;
        Sealed offer = sealed;
        sealed = null;
        return offer.scope().equals(current) && offer.artifact().equals(observed)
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
