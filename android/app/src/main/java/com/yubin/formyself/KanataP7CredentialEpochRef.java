package com.yubin.formyself;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.regex.Pattern;

/**
 * Private canonical value carried inside an authenticated control record, not a signature or grant.
 * The reference addresses an immutable encrypted native credential frame, never mutable Vault data.
 * Only compare against independently authenticated installation, epoch and generation context.
 */
final class KanataP7CredentialEpochRef {
    private static final String DOMAIN = "kanata-p7-credential-epoch/v1";
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,128}");
    private static final Pattern EPOCH = Pattern.compile("[1-9][0-9]{0,18}");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final int MAX_BYTES = DOMAIN.length() + 4 + 2 * 128 + 19 + 64;

    final String installationId;
    final long credentialEpoch;
    final String generationId;
    final String encryptedFrameDigest;

    private KanataP7CredentialEpochRef(String installationId, long credentialEpoch,
            String generationId, String encryptedFrameDigest) {
        this.installationId = installationId;
        this.credentialEpoch = credentialEpoch;
        this.generationId = generationId;
        this.encryptedFrameDigest = encryptedFrameDigest;
    }

    static byte[] encode(String installationId, long credentialEpoch, String generationId,
            String encryptedFrameDigest) {
        requireContext(installationId, credentialEpoch, generationId);
        if (!matches(SHA256, encryptedFrameDigest)) throw invalid();
        return (DOMAIN + '\n' + installationId + '\n' + credentialEpoch + '\n'
                + generationId + '\n' + encryptedFrameDigest).getBytes(StandardCharsets.US_ASCII);
    }

    static KanataP7CredentialEpochRef decodeBound(byte[] canonical, String expectedInstallation,
            long expectedEpoch, String expectedGeneration) {
        requireContext(expectedInstallation, expectedEpoch, expectedGeneration);
        if (canonical == null || canonical.length == 0 || canonical.length > MAX_BYTES) throw invalid();
        for (byte symbol : canonical) {
            if (symbol < 0) throw invalid();
        }
        String[] parts = new String(canonical, StandardCharsets.US_ASCII).split("\n", -1);
        if (parts.length != 5 || !DOMAIN.equals(parts[0])
                || !expectedInstallation.equals(parts[1]) || !matches(EPOCH, parts[2])
                || !Long.toString(expectedEpoch).equals(parts[2])
                || !expectedGeneration.equals(parts[3]) || !matches(SHA256, parts[4])) {
            throw invalid();
        }
        return new KanataP7CredentialEpochRef(expectedInstallation, expectedEpoch,
                expectedGeneration, parts[4]);
    }

    /**
     * Checks already bounded bytes from the immutable encrypted frame while the caller
     * holds the stable control lock. This does not authenticate a frame or open credentials.
     * The reference and expected context first have to come from authenticated control.
     */
    static boolean matchesBoundEncryptedFrame(byte[] canonical, String expectedInstallation,
            long expectedEpoch, String expectedGeneration, byte[] frame, int maxFrameBytes) {
        if (frame == null || frame.length == 0 || maxFrameBytes <= 0 || frame.length > maxFrameBytes) {
            return false;
        }
        try {
            var ref = decodeBound(canonical, expectedInstallation, expectedEpoch, expectedGeneration);
            return matchesEncryptedFrameDigest(ref.encryptedFrameDigest, frame, maxFrameBytes);
        } catch (IllegalArgumentException refused) {
            return false;
        }
    }

    // Shared with detached genesis: the existing HEAD authenticates its frame digest,
    // but that lane has no successor credential epoch and cannot mint one.
    static boolean matchesEncryptedFrameDigest(String digest, byte[] frame, int maxFrameBytes) {
        if (frame == null || frame.length == 0 || maxFrameBytes <= 0 || frame.length > maxFrameBytes
                || !matches(SHA256, digest)) return false;
        byte[] expected = new byte[32];
        for (int i = 0; i < expected.length; i++) {
            int pos = i * 2;
            expected[i] = (byte) ((Character.digit(digest.charAt(pos), 16) << 4)
                    | Character.digit(digest.charAt(pos + 1), 16));
        }
        try {
            return MessageDigest.isEqual(expected, MessageDigest.getInstance("SHA-256").digest(frame));
        } catch (NoSuchAlgorithmException refused) {
            return false;
        }
    }

    private static void requireContext(String installation, long epoch, String generation) {
        if (!matches(ID, installation) || epoch <= 0 || !matches(ID, generation)) throw invalid();
    }

    private static boolean matches(Pattern grammar, String value) {
        return value != null && grammar.matcher(value).matches();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("P7_CREDENTIAL_EPOCH_REF_INVALID");
    }
}
