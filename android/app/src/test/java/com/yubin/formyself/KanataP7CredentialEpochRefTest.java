package com.yubin.formyself;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.Test;

public final class KanataP7CredentialEpochRefTest {
    private static final String DIGEST = "ab".repeat(32);
    private static final String FIXED = "kanata-p7-credential-epoch/v1\ninstall-1\n42\ngen-7\n" + DIGEST;

    @Test public void canonicalRoundTrip() {
        byte[] encoded = KanataP7CredentialEpochRef.encode("install-1", 42, "gen-7", DIGEST);
        assertEquals(FIXED, new String(encoded, StandardCharsets.US_ASCII));
        var ref = KanataP7CredentialEpochRef.decodeBound(encoded, "install-1", 42, "gen-7");
        assertEquals(DIGEST, ref.encryptedFrameDigest);
        assertEquals(42L, ref.credentialEpoch);
    }

    @Test public void boundedCanonicalMaximum() {
        String install = "a".repeat(128);
        String generation = "g".repeat(128);
        byte[] bytes = KanataP7CredentialEpochRef.encode(install, Long.MAX_VALUE, generation, DIGEST);
        var value = KanataP7CredentialEpochRef.decodeBound(bytes, install, Long.MAX_VALUE, generation);
        assertEquals(Long.MAX_VALUE, value.credentialEpoch);
        assertEquals(generation, value.generationId);
        assertThrows(IllegalArgumentException.class,
                () -> KanataP7CredentialEpochRef.encode(install + "a", Long.MAX_VALUE, generation, DIGEST));
        byte[] overflow = new String(bytes, StandardCharsets.US_ASCII)
                .replace(Long.toString(Long.MAX_VALUE), "9223372036854775808").getBytes(StandardCharsets.US_ASCII);
        assertThrows(IllegalArgumentException.class,
                () -> KanataP7CredentialEpochRef.decodeBound(overflow, install, Long.MAX_VALUE, generation));
    }

    @Test public void requiresExactBoundedFrameAndAuthenticatedContext() {
        byte[] immutableFixture = new byte[] {97, 98, 99};
        byte[] ref = KanataP7CredentialEpochRef.encode("install-1", 42, "gen-7",
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        assertTrue(KanataP7CredentialEpochRef.matchesBoundEncryptedFrame(
                ref, "install-1", 42, "gen-7", immutableFixture, 3));
        assertFalse(KanataP7CredentialEpochRef.matchesBoundEncryptedFrame(
                ref, "install-1", 43, "gen-7", immutableFixture, 3));
        assertFalse(KanataP7CredentialEpochRef.matchesBoundEncryptedFrame(
                ref, "install-1", 42, "gen-7", immutableFixture, 2));
        assertFalse(KanataP7CredentialEpochRef.matchesBoundEncryptedFrame(
                ref, "install-1", 42, "gen-7", null, 3));
        assertFalse(KanataP7CredentialEpochRef.matchesBoundEncryptedFrame(
                ref, "install-1", 42, "gen-7", new byte[] {97, 98, 100}, 3));
        assertFalse(KanataP7CredentialEpochRef.matchesBoundEncryptedFrame(
                null, "install-1", 42, "gen-7", immutableFixture, 3));
    }

    @Test public void refusesMissingUnknownAndNoncanonical() {
        assertThrows(IllegalArgumentException.class,
                () -> KanataP7CredentialEpochRef.decodeBound(null, "install-1", 42, "gen-7"));
        for (String malformed : Arrays.asList("", FIXED.replace("/v1", "/v0"),
                FIXED.replace("/v1", "/v2"), FIXED.replace("\n42\n", "\n042\n"),
                FIXED.replace(DIGEST, ""), FIXED.replace(DIGEST, DIGEST.toUpperCase(java.util.Locale.ROOT)),
                FIXED + "\n", FIXED + "\u00e9")) {
            assertThrows(IllegalArgumentException.class,
                    () -> KanataP7CredentialEpochRef.decodeBound(
                            malformed.getBytes(StandardCharsets.UTF_8), "install-1", 42, "gen-7"));
        }
    }

    @Test public void refusesWrongAuthenticatedContextAndInvalidEncoding() {
        byte[] frame = FIXED.getBytes(StandardCharsets.US_ASCII);
        assertThrows(IllegalArgumentException.class,
                () -> KanataP7CredentialEpochRef.decodeBound(frame, "install-2", 42, "gen-7"));
        assertThrows(IllegalArgumentException.class,
                () -> KanataP7CredentialEpochRef.decodeBound(frame, "install-1", 43, "gen-7"));
        assertThrows(IllegalArgumentException.class,
                () -> KanataP7CredentialEpochRef.decodeBound(frame, "install-1", 42, "gen-8"));
        assertThrows(IllegalArgumentException.class,
                () -> KanataP7CredentialEpochRef.encode("install-1", 0, "gen-7", DIGEST));
        assertThrows(IllegalArgumentException.class,
                () -> KanataP7CredentialEpochRef.encode("install-1", 42, "../gen-7", DIGEST));
    }
}
