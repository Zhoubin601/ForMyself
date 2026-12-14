package com.yubin.formyself;

import org.junit.Test;
import static org.junit.Assert.*;
import static com.yubin.formyself.KanataP7CapacitySnapshot.*;

public class KanataP7CapacitySnapshotTest {
    private final FileMetadata db = new FileMetadata(true, 4, 1, 100);
    private final Volume volume = new Volume(4, 3, 4096);
    private static Result observeStable(Sample sample, Volume volume) {
        return observe(sample, sample, volume);
    }

    @Test public void advisoryCountsBytesWithKnownOptionalSidecars() {
        var result = observeStable(new Sample(db, new FileMetadata(true, 4, 2, 20), null), volume);
        assertEquals(new Result(State.ADVISORY_ONLY, 120L, 12288L), result);
        assertEquals(new Result(State.ADVISORY_ONLY, 100L, 0L),
            observeStable(new Sample(db, null, null), new Volume(4, 0, 4096)));
    }

    @Test public void absentDatabaseOrChangingSidecarOrInodeIsUnavailable() {
        var stable = new Sample(db, null, null);
        assertUnavailable(observeStable(new Sample(null, null, null), volume));
        assertUnavailable(observe(stable, new Sample(db, new FileMetadata(true, 4, 2, 0), null), volume));
        assertUnavailable(observe(stable, new Sample(new FileMetadata(true, 4, 3, 100), null, null), volume));
    }

    @Test public void invalidFileMetadataAndAliasAreUnavailable() {
        for (var file : new FileMetadata[]{new FileMetadata(false, 4, 3, 3),
                new FileMetadata(true, 5, 3, 3), new FileMetadata(true, 4, 1, 3),
                new FileMetadata(true, 4, 3, -1), new FileMetadata(true, 4, 0, 3)}) {
            assertUnavailable(observeStable(new Sample(db, file, null), volume));
        }
    }

    @Test public void invalidOrOverflowingArithmeticReturnsNoCounters() {
        var sample = new Sample(db, null, null);
        assertUnavailable(observeStable(sample, new Volume(4, -1, 4096)));
        assertUnavailable(observeStable(sample, new Volume(4, 1, 0)));
        assertUnavailable(observeStable(sample, new Volume(4, Long.MAX_VALUE, 4096)));
        assertUnavailable(observeStable(new Sample(db, new FileMetadata(true, 4, 2, Long.MAX_VALUE), null), volume));
    }

    private static void assertUnavailable(Result result) {
        assertEquals(new Result(State.UNAVAILABLE, null, null), result);
    }
}
