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

    private static byte[] sourceFixture(int profile, int marker) {
        byte[] bytes = new byte[65];
        java.nio.ByteBuffer.wrap(bytes).putLong(0, 0x4b414e4154413100L)
                .putShort(8, (short) 1).putShort(10, (short) 1).putShort(12, (short) profile);
        bytes[52] = 1;
        bytes[53] = 1;
        bytes[64] = (byte) marker;
        return bytes;
    }

    private static final KanataP7RestoreStageReview.OwnedSyntheticSource SOURCE = source(1);

    private static KanataP7RestoreStageReview.OwnedSyntheticSource source(int marker) {
        try {
            return KanataP7RestoreStageReview.fingerprintOwnedSyntheticSource(sourceFixture(0xff01, marker));
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
    }

    @Test public void reviewsOnlyExactStageOnce() {
        var session = new KanataP7RestoreStageReview();
        var ticket = session.begin(CURRENT, SOURCE, 0L);
        assertNotNull(ticket);
        var receipt = session.seal(ticket, CURRENT, SOURCE, ARTIFACT, 999L);
        assertNotNull(receipt);
        assertNull(session.seal(ticket, CURRENT, SOURCE, ARTIFACT, 999L));
        assertFalse(session.takeForReview("foreign", CURRENT, SOURCE, ARTIFACT, 1000L));
        assertTrue(session.takeForReview(receipt.reviewId(), CURRENT, SOURCE, ARTIFACT, 1000L));
        assertFalse(session.takeForReview(receipt.reviewId(), CURRENT, SOURCE, ARTIFACT, 1000L));
    }

    @Test public void staleStageCannotPublishAfterReplacementOrCancellation() {
        var session = new KanataP7RestoreStageReview();
        var old = session.begin(CURRENT, SOURCE, 0L);
        var next = session.begin(CURRENT, SOURCE, 0L);
        assertNull(session.seal(old, CURRENT, SOURCE, ARTIFACT, 17L));
        assertNotNull(session.seal(next, CURRENT, SOURCE, ARTIFACT, 17L));
        session.revoke();
        assertNull(session.seal(next, CURRENT, SOURCE, ARTIFACT, 17L));
        var revoked = session.begin(CURRENT, SOURCE, 0L);
        session.revoke();
        assertNull(session.seal(revoked, CURRENT, SOURCE, ARTIFACT, 17L));
    }

    @Test public void lifecycleOrHeadOrDataChangeRejectsAndConsumesMatchingReceipt() {
        var session = new KanataP7RestoreStageReview();
        for (var changed : java.util.List.of(scope(9, 5, "1".repeat(64)),
                scope(4, 6, "1".repeat(64)), scope(4, 5, "2".repeat(64)))) {
            assertNull(session.seal(session.begin(CURRENT, SOURCE, 0L), changed, SOURCE, ARTIFACT, 0L));
            var receipt = session.seal(session.begin(CURRENT, SOURCE, 0L), CURRENT, SOURCE, ARTIFACT, 0L);
            assertFalse(session.takeForReview(receipt.reviewId(), changed, SOURCE, ARTIFACT, 1L));
            assertFalse(session.takeForReview(receipt.reviewId(), CURRENT, SOURCE, ARTIFACT, 2L));
        }
        var receipt = session.seal(session.begin(CURRENT, SOURCE, 0L), CURRENT, SOURCE, ARTIFACT, 0L);
        assertFalse(session.takeForReview(receipt.reviewId(), CURRENT, SOURCE,
                new KanataP7RestoreStageReview.VerifiedArtifact(ARTIFACT.sha256(), 4097), 1L));
        assertFalse(session.takeForReview(receipt.reviewId(), CURRENT, SOURCE, ARTIFACT, 2L));
    }

    @Test public void sourceAndPendingLifetimeStayBound() throws Exception {
        var session = new KanataP7RestoreStageReview();
        assertNotNull(SOURCE);
        assertNull(KanataP7RestoreStageReview.fingerprintOwnedSyntheticSource(sourceFixture(0x0001, 1)));
        assertNull(KanataP7RestoreStageReview.fingerprintOwnedSyntheticSource(sourceFixture(0xff02, 1)));
        assertNull(KanataP7RestoreStageReview.fingerprintOwnedSyntheticSource(new byte[65_537]));
        assertNull(session.begin(CURRENT, null, 10L));
        assertNull(session.seal(session.begin(CURRENT, SOURCE, 10L), CURRENT, source(2), ARTIFACT, 11L));
        assertNull(session.seal(session.begin(CURRENT, SOURCE, 10L), CURRENT, SOURCE, ARTIFACT, 30_011L));
        var receipt = session.seal(session.begin(CURRENT, SOURCE, 10L), CURRENT, source(1), ARTIFACT, 11L);
        assertNotNull(receipt);
        assertFalse(session.takeForReview(receipt.reviewId(), CURRENT, source(2), ARTIFACT, 12L));
        assertFalse(session.takeForReview(receipt.reviewId(), CURRENT, SOURCE, ARTIFACT, 13L));
    }

    @Test public void expiryAndNewInstanceFailClosed() {
        var session = new KanataP7RestoreStageReview();
        var receipt = session.seal(session.begin(CURRENT, SOURCE, 0L), CURRENT, SOURCE, ARTIFACT, 10L);
        assertFalse(new KanataP7RestoreStageReview().takeForReview(receipt.reviewId(), CURRENT, SOURCE, ARTIFACT, 11L));
        assertFalse(session.takeForReview(receipt.reviewId(), CURRENT, SOURCE, ARTIFACT, 30_011L));
        receipt = session.seal(session.begin(CURRENT, SOURCE, 0L), CURRENT, SOURCE, ARTIFACT, 10L);
        assertFalse(session.takeForReview(receipt.reviewId(), CURRENT, SOURCE, ARTIFACT, 9L));
        receipt = session.seal(session.begin(CURRENT, SOURCE, 0L), CURRENT, SOURCE, ARTIFACT, 10L);
        session.revoke();
        assertFalse(session.takeForReview(receipt.reviewId(), CURRENT, SOURCE, ARTIFACT, 11L));
    }
}
