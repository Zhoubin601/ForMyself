package com.yubin.formyself;

import org.junit.Test;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import static org.junit.Assert.*;

public class KanataP7EnrollmentAuthRecordTest {
    private static final String ORDINARY = "com.yubin.formyself";
    private static final String ISOLATED = "com.yubin.formyself.p7qa";
    private static final String ENV = "a".repeat(64);
    private static final byte[] VERIFIER = ("{\"version\":1,\"algorithm\":\"PBKDF2-HMAC-SHA256\","
            + "\"iterations\":210000,\"salt\":\"" + "1".repeat(32)
            + "\",\"verifier\":\"" + "2".repeat(64) + "\"}").getBytes(StandardCharsets.US_ASCII);

    private static KanataP7EnrollmentAuthRecord.Scope scope(String pkg, String install, String generation,
            String dataset, String digest) {
        return KanataP7EnrollmentAuthRecord.Scope.genesis(pkg, install, generation, dataset, digest);
    }

    @Test public void genesisRoundTripUsesExactNativeSlot() throws Exception {
        var ordinary = scope(ORDINARY, "inst-a", "gen-a", "dataset-a", ENV);
        byte[] record = KanataP7EnrollmentAuthRecord.encode(ordinary, VERIFIER);
        byte[] recovered = KanataP7EnrollmentAuthRecord.decodeVerifier(ordinary, record);
        assertArrayEquals(VERIFIER, recovered);
        recovered[0] = 0;
        assertArrayEquals(VERIFIER, KanataP7EnrollmentAuthRecord.decodeVerifier(ordinary, record));
    }

    @Test public void mismatchedAuthenticatedScopeNeverReturnsVerifier() throws Exception {
        var ordinary = scope(ORDINARY, "inst-a", "gen-a", "dataset-a", ENV);
        var record = KanataP7EnrollmentAuthRecord.encode(ordinary, VERIFIER);
        for (var mismatch : new KanataP7EnrollmentAuthRecord.Scope[] {
                scope(ISOLATED, "inst-a", "gen-a", "dataset-a", ENV),
                scope(ORDINARY, "inst-b", "gen-a", "dataset-a", ENV),
                scope(ORDINARY, "inst-a", "gen-b", "dataset-a", ENV),
                scope(ORDINARY, "inst-a", "gen-a", "dataset-b", ENV),
                scope(ORDINARY, "inst-a", "gen-a", "dataset-a", "b".repeat(64)) }) {
            assertThrows(IOException.class, () -> KanataP7EnrollmentAuthRecord.decodeVerifier(mismatch, record));
        }
    }

    @Test public void rejectsNonGenesisAndMalformedContext() {
        assertThrows(IllegalArgumentException.class, () -> new KanataP7EnrollmentAuthRecord.Scope(
                ORDINARY, "inst-a", "gen-a", "dataset-a", ENV, 2, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new KanataP7EnrollmentAuthRecord.Scope(
                ORDINARY, "inst-a", "gen-a", "dataset-a", ENV, 1, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new KanataP7EnrollmentAuthRecord.Scope(
                ORDINARY, "inst-a", "gen-a", "dataset-a", ENV, 1, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> scope("other.package", "inst-a", "gen-a", "dataset-a", ENV));
        assertThrows(IllegalArgumentException.class, () -> scope(ORDINARY, "inst-a\ngen-a", "gen-a", "dataset-a", ENV));
        assertThrows(IllegalArgumentException.class, () -> scope(ORDINARY, "inst-a", "gen-a", "dataset/a", ENV));
        assertThrows(IllegalArgumentException.class, () -> scope(ORDINARY, "inst-a", "gen-a", "dataset-a", "A".repeat(64)));
    }

    @Test public void rejectsUnboundLegacyVerifierAndMalformedMaterial() throws Exception {
        var ordinary = scope(ORDINARY, "inst-a", "gen-a", "dataset-a", ENV);
        assertThrows(IOException.class, () -> KanataP7EnrollmentAuthRecord.decodeVerifier(ordinary, VERIFIER));
        assertThrows(IOException.class, () -> KanataP7EnrollmentAuthRecord.encode(ordinary, new byte[]{1, 2, 3}));
        byte[] record = KanataP7EnrollmentAuthRecord.encode(ordinary, VERIFIER);
        byte[] extra = Arrays.copyOf(record, record.length + 1);
        assertThrows(IOException.class, () -> KanataP7EnrollmentAuthRecord.decodeVerifier(ordinary, extra));
        record[0] ^= 1;
        assertThrows(IOException.class, () -> KanataP7EnrollmentAuthRecord.decodeVerifier(ordinary, record));
    }
}
