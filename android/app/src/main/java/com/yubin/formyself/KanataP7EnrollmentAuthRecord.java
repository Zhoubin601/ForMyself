package com.yubin.formyself;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;

/**
 * First-enrollment native Auth record, sealed and referenced by the authenticated
 * genesis. Binds the exact installation, generation, dataset, wrapped database key,
 * storage domain and initial slot revision. It never grants a live session.
 *
 * The expected scope must come from the independently authenticated installation
 * and genesis registration, not from the encrypted payload or the renderer.
 */
final class KanataP7EnrollmentAuthRecord {
    private static final String DOMAIN = "ForMyself/P7/NativeEnrollmentAuth/v1";
    private static final String SLOT = "native-generation-credential-v1";
    private KanataP7EnrollmentAuthRecord() {}

    record Scope(String packageId, String installation, String generation,
                 String dataset, String envelopeDigest, long slotRevision,
                 long headSequence, long authorityEpoch) {
        Scope {
            if (!("com.yubin.formyself".equals(packageId) || "com.yubin.formyself.p7qa".equals(packageId))
                    || !id(installation) || !id(generation) || !id(dataset)
                    || envelopeDigest == null || !envelopeDigest.matches("[a-f0-9]{64}")
                    || slotRevision != 1L || headSequence != 0L || authorityEpoch != 0L) {
                throw new IllegalArgumentException("P7_ENROLLMENT_AUTH_SCOPE_INVALID");
            }
        }
        private static boolean id(String value) {
            return value != null && value.matches("[A-Za-z0-9_-]{1,128}");
        }

        static Scope genesis(String packageId, String installation, String generation,
                String dataset, String envelopeDigest) {
            return new Scope(packageId, installation, generation, dataset, envelopeDigest, 1L, 0L, 0L);
        }

        private byte[] prefix() {
            return (DOMAIN + '\n' + packageId + '\n' + installation + '\n' + generation + '\n'
                    + dataset + '\n' + envelopeDigest + '\n' + SLOT + '\n' + slotRevision + '\n'
                    + headSequence + '\n' + authorityEpoch + '\n').getBytes(StandardCharsets.US_ASCII);
        }
    }

    static byte[] encode(Scope scope, byte[] nativeVerifier) throws IOException {
        if (scope == null) throw invalid();
        requireVerifier(nativeVerifier);
        byte[] prefix = scope.prefix();
        byte[] record = Arrays.copyOf(prefix, prefix.length + nativeVerifier.length);
        System.arraycopy(nativeVerifier, 0, record, prefix.length, nativeVerifier.length);
        return record;
    }

    /** Caller wipes both the decrypted frame and returned verifier after use. */
    static byte[] decodeVerifier(Scope expected, byte[] record) throws IOException {
        if (expected == null || record == null) throw invalid();
        byte[] prefix = expected.prefix();
        if (record.length <= prefix.length || record.length > prefix.length + 256
                || !MessageDigest.isEqual(prefix, Arrays.copyOfRange(record, 0, prefix.length))) throw invalid();
        byte[] verifier = Arrays.copyOfRange(record, prefix.length, record.length);
        try {
            requireVerifier(verifier);
            return verifier;
        } catch (IOException refused) {
            Arrays.fill(verifier, (byte) 0);
            throw refused;
        }
    }

    private static void requireVerifier(byte[] value) throws IOException {
        if (value == null || value.length == 0 || value.length > 256) throw invalid();
        for (byte c : value) if (c < 0) throw invalid();
        if (!KanataP7PersistedAuthProbe.isCanonicalNativeVerifier(new String(value, StandardCharsets.US_ASCII))) {
            throw invalid();
        }
    }

    private static IOException invalid() { return new IOException("P7_ENROLLMENT_AUTH_RECORD_INVALID"); }
}
