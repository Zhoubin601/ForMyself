package com.yubin.formyself;

import org.junit.Test;
import java.io.IOException;
import java.util.List;
import static org.junit.Assert.*;

public class KanataP7ConnectionOwnerPinTest {
    private static final String DIGEST = "a".repeat(64);
    private static final KanataP7ConnectionOwnerPin.Incarnation INITIAL =
            new KanataP7ConnectionOwnerPin.Incarnation(7, 8, "owner-lease", "conn-lease", 4, 5, "gen", 11, 1, 10);
    private static final KanataP7ConnectionOwnerPin.Live LIVE = live(INITIAL, 4, 5, true, true);

    private static KanataP7ConnectionOwnerPin.Live live(KanataP7ConnectionOwnerPin.Incarnation current,
            long epoch, long barrier, boolean operation, boolean connection) {
        return new KanataP7ConnectionOwnerPin.Live(current, epoch, barrier, true, true, operation,
                connection, true, true);
    }

    private static KanataDurableTxControl.AuthoritativeState head(String installation, long epoch,
            long seq, String digest, String action) {
        return new KanataDurableTxControl.AuthoritativeState(true, false, action, "fixture",
                new KanataDurableTxControl.InstallationRegistry(1, 1, 1, installation, "com.yubin.formyself.p7qa", "h", "a", 0),
                new KanataDurableTxControl.ControlRecord(1, installation, seq, "tx", "genesis", "scope",
                        List.of("vault"), "historical-owner", epoch, "FINALIZED", "NONE", false, "", null, null,
                        "gen", "", "", "fixture", 0, digest),
                new KanataDurableTxControl.LegacyInventory(true, false, false, false, false, false, false, "CLEAN", List.of()));
    }

    private static KanataDurableTxControl.AuthoritativeState ready() { return head("install", 9, 11, DIGEST, "READY"); }

    @Test public void describesOpaquePrincipalWithoutLeaseOrRecordOwner() throws Exception {
        var pin = new KanataP7ConnectionOwnerPin();
        var issued = pin.mintAfterVerifiedOpen(true, LIVE, ready());
        assertTrue(issued.ownerId().matches("native-[a-f0-9-]{36}"));
        assertNotEquals("owner-lease", issued.ownerId());
        assertNotEquals("conn-lease", issued.ownerId());
        assertNotEquals("historical-owner", issued.ownerId());
        assertEquals(issued, pin.requireCurrent(true, LIVE, ready()));
        var proof = pin.describe(true, LIVE, ready(), "rotation-prepare");
        assertEquals(issued.ownerId(), proof.ownerId());
        assertEquals(7, proof.sessionRevision());
        assertEquals(9, proof.authoritativeEpoch());
        assertEquals(11, proof.sequence());
        assertEquals(DIGEST, proof.recordDigest());
        assertThrows(IOException.class, () -> pin.describe(true, LIVE, ready(), "rotation-recovery"));
    }

    @Test public void revokedPinCannotBeReused() throws Exception {
        var pin = new KanataP7ConnectionOwnerPin();
        var issued = pin.mintAfterVerifiedOpen(true, LIVE, ready());
        pin.invalidate();
        assertThrows(IOException.class, () -> pin.requireCurrent(true, LIVE, ready()));
        assertThrows(IOException.class, () -> pin.mintAfterVerifiedOpen(true, LIVE, ready()));
        assertNotEquals(issued.ownerId(), new KanataP7ConnectionOwnerPin().mintAfterVerifiedOpen(true, LIVE, ready()).ownerId());
    }

    @Test public void nativeScopeAndHeadChangesRefuseRatherThanRebind() throws Exception {
        var pin = new KanataP7ConnectionOwnerPin();
        assertThrows(IOException.class, () -> pin.mintAfterVerifiedOpen(false, LIVE, ready()));
        pin.mintAfterVerifiedOpen(true, LIVE, ready());
        var replacedOwner = new KanataP7ConnectionOwnerPin.Incarnation(7, 9, "fresh", "conn-lease", 4, 5, "gen", 11, 1, 10);
        var replacedConn = new KanataP7ConnectionOwnerPin.Incarnation(7, 8, "owner-lease", "fresh", 4, 5, "gen", 11, 1, 10);
        for (var changed : List.of(live(INITIAL, 5, 5, true, true), live(INITIAL, 4, 6, true, true),
                live(INITIAL, 4, 5, false, true), live(INITIAL, 4, 5, true, false),
                live(replacedOwner, 4, 5, true, true), live(replacedConn, 4, 5, true, true)))
            assertThrows(IOException.class, () -> pin.requireCurrent(true, changed, ready()));
        for (var changed : List.of(head("other", 9, 11, DIGEST, "READY"), head("install", 10, 11, DIGEST, "READY"),
                head("install", 9, 12, DIGEST, "READY"), head("install", 9, 11, "b".repeat(64), "READY"),
                head("install", 9, 11, DIGEST, "BLOCKED_FINALIZED_CLEANUP_PENDING"))) {
            assertThrows(IOException.class, () -> pin.requireCurrent(true, LIVE, changed));
            assertThrows(IOException.class, () -> pin.mintAfterVerifiedOpen(true, LIVE, changed));
        }
    }
    @Test public void rejectsAReplacedStableLockAcrossCredentialCalls() throws Exception {
        var pin = new KanataP7ConnectionOwnerPin();
        pin.mintAfterVerifiedOpen(true, LIVE, ready());
        for (var replaced : List.of(
                new KanataP7ConnectionOwnerPin.Incarnation(7, 8, "owner-lease", "conn-lease", 4, 5, "gen", 11, 2, 10),
                new KanataP7ConnectionOwnerPin.Incarnation(7, 8, "owner-lease", "conn-lease", 4, 5, "gen", 11, 1, 11))) {
            var changed = live(replaced, 4, 5, true, true);
            assertThrows(IOException.class, () -> pin.requireCurrent(true, changed, ready()));
            assertThrows(IOException.class, () -> pin.mintAfterVerifiedOpen(true, changed, ready()));
        }
    }

}
