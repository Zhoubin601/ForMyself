package com.yubin.formyself;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Immutable epoch plaintext for an already authenticated AEAD envelope. Not an authorization.
 * No Vault contents, Vault revision, SQLite key, or clear password belongs in this frame.
 * A later caller must establish the mutable Vault route and exact database epoch independently.
 */
final class KanataP7CredentialAuthMaterial {
    private static final byte[] PREFIX = "P7-AUTH-VERIFIER/1\n".getBytes(StandardCharsets.US_ASCII);
    private KanataP7CredentialAuthMaterial() {}

    static byte[] encodeVerifier(byte[] verifier) throws IOException {
        canonicalVerifier(verifier);
        byte[] result = Arrays.copyOf(PREFIX, PREFIX.length + verifier.length);
        System.arraycopy(verifier, 0, result, PREFIX.length, verifier.length);
        return result;
    }

    static boolean verifyPassword(byte[] frame, char[] password) throws IOException {
        if (frame == null || frame.length <= PREFIX.length || frame.length > PREFIX.length + 256) throw invalid();
        for (int i = 0; i < PREFIX.length; i++) if (frame[i] != PREFIX[i]) throw invalid();
        byte[] verifier = Arrays.copyOfRange(frame, PREFIX.length, frame.length);
        try {
            return KanataP7PersistedAuthProbe.verifyValue(canonicalVerifier(verifier), password);
        } finally {
            Arrays.fill(verifier, (byte) 0);
        }
    }

    private static String canonicalVerifier(byte[] verifier) throws IOException {
        if (verifier == null || verifier.length == 0 || verifier.length > 256) throw invalid();
        for (byte c : verifier) if (c < 0) throw invalid();
        String canonical = new String(verifier, StandardCharsets.US_ASCII);
        if (!KanataP7PersistedAuthProbe.isCanonicalNativeVerifier(canonical)) throw invalid();
        return canonical;
    }

    private static IOException invalid() { return new IOException("P7_CREDENTIAL_AUTH_MATERIAL_INVALID"); }
}
