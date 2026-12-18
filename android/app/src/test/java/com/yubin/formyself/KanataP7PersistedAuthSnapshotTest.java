package com.yubin.formyself;

import static org.junit.Assert.*;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public final class KanataP7PersistedAuthSnapshotTest {
    private static final String ACTIVE = "my_master_password_verifier_v1";

    @Test public void activeAndTransitionFlagsMustComeFromOneSnapshot() {
        for (String flag : List.of("my_master_password", "my_master_password_verifier_target_v1",
                "my_master_password_rotation_tx_v1")) {
            var snapshot = new HashMap<String, Object>();
            snapshot.put(ACTIVE, "fixture");
            snapshot.put(flag, null);
            assertNull(KanataP7PersistedAuthProbe.stableSlotFromSnapshot(snapshot));
            snapshot.remove(flag);
            assertEquals("fixture", KanataP7PersistedAuthProbe.stableSlotFromSnapshot(snapshot));
        }
    }

    @Test public void ignoresUnrelatedDataButRejectsMissingOrWrongTypedActiveSlot() {
        assertNull(KanataP7PersistedAuthProbe.stableSlotFromSnapshot(null));
        assertNull(KanataP7PersistedAuthProbe.stableSlotFromSnapshot(Map.of("irrelevant", "fixture")));
        assertNull(KanataP7PersistedAuthProbe.stableSlotFromSnapshot(Map.of(ACTIVE, true)));
        assertEquals("fixture", KanataP7PersistedAuthProbe.stableSlotFromSnapshot(
                Map.of(ACTIVE, "fixture", "irrelevant", true)));
    }
}
