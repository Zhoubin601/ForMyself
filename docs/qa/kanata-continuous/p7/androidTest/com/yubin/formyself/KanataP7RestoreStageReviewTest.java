package com.yubin.formyself;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class KanataP7RestoreStageReviewTest {
    private static KanataP7RestoreStageReview.Scope scope(long life, long admission, String head) {
        return new KanataP7RestoreStageReview.Scope("install-a", "native-owner-a", 3, life, admission, "gen-a", head);
    }
    private static final KanataP7RestoreStageReview.Scope CURRENT = scope(4, 5, "1".repeat(64));
    private static final KanataP7RestoreStageReview.VerifiedArtifact ARTIFACT =
            new KanataP7RestoreStageReview.VerifiedArtifact("a".repeat(64), 4096);

    @Test public void reviewsOnlyExactStageOnce() {
        var session = new KanataP7RestoreStageReview();
        var ticket = session.begin(CURRENT);
        assertNotNull(ticket);
        var receipt = session.seal(ticket, CURRENT, ARTIFACT, 999L);
        assertNotNull(receipt);
        assertNull(session.seal(ticket, CURRENT, ARTIFACT, 999L));
        assertFalse(session.takeForReview("foreign", CURRENT, ARTIFACT, 1000L));
        assertTrue(session.takeForReview(receipt.reviewId(), CURRENT, ARTIFACT, 1000L));
        assertFalse(session.takeForReview(receipt.reviewId(), CURRENT, ARTIFACT, 1000L));
    }

    @Test public void staleStageCannotPublishAfterReplacementOrCancellation() {
        var session = new KanataP7RestoreStageReview();
        var old = session.begin(CURRENT);
        var next = session.begin(CURRENT);
        assertNull(session.seal(old, CURRENT, ARTIFACT, 17L));
        assertNotNull(session.seal(next, CURRENT, ARTIFACT, 17L));
        session.revoke();
        assertNull(session.seal(next, CURRENT, ARTIFACT, 17L));
        var revoked = session.begin(CURRENT);
        session.revoke();
        assertNull(session.seal(revoked, CURRENT, ARTIFACT, 17L));
    }

    @Test public void lifecycleOrHeadOrDataChangeRejectsAndConsumesMatchingReceipt() {
        var session = new KanataP7RestoreStageReview();
        for (var changed : java.util.List.of(scope(9, 5, "1".repeat(64)),
                scope(4, 6, "1".repeat(64)), scope(4, 5, "2".repeat(64)))) {
            assertNull(session.seal(session.begin(CURRENT), changed, ARTIFACT, 0L));
            var receipt = session.seal(session.begin(CURRENT), CURRENT, ARTIFACT, 0L);
            assertFalse(session.takeForReview(receipt.reviewId(), changed, ARTIFACT, 1L));
            assertFalse(session.takeForReview(receipt.reviewId(), CURRENT, ARTIFACT, 2L));
        }
        var receipt = session.seal(session.begin(CURRENT), CURRENT, ARTIFACT, 0L);
        assertFalse(session.takeForReview(receipt.reviewId(), CURRENT,
                new KanataP7RestoreStageReview.VerifiedArtifact(ARTIFACT.sha256(), 4097), 1L));
        assertFalse(session.takeForReview(receipt.reviewId(), CURRENT, ARTIFACT, 2L));
    }

    @Test public void expiryAndNewInstanceFailClosed() {
        var session = new KanataP7RestoreStageReview();
        var receipt = session.seal(session.begin(CURRENT), CURRENT, ARTIFACT, 10L);
        assertFalse(new KanataP7RestoreStageReview().takeForReview(receipt.reviewId(), CURRENT, ARTIFACT, 11L));
        assertFalse(session.takeForReview(receipt.reviewId(), CURRENT, ARTIFACT, 30_011L));
        receipt = session.seal(session.begin(CURRENT), CURRENT, ARTIFACT, 10L);
        assertFalse(session.takeForReview(receipt.reviewId(), CURRENT, ARTIFACT, 9L));
        receipt = session.seal(session.begin(CURRENT), CURRENT, ARTIFACT, 10L);
        session.revoke();
        assertFalse(session.takeForReview(receipt.reviewId(), CURRENT, ARTIFACT, 11L));
    }
}
