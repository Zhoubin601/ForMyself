package com.yubin.formyself;

import java.nio.CharBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;

/** Independent native logical row digest. The authenticated legacy source and
 * SQLCipher readback use the same unambiguous typed field framing. No plaintext
 * message body is retained by the fingerprint inventory. */
final class KanataP7MigrationMessageFingerprint {
    private KanataP7MigrationMessageFingerprint() {}

    static byte[] digest(Object... fields) throws Exception {
        return digestFields("kanata-native-migration-message-v2", 18, fields);
    }

    static String lifeSourceDigest(Object... fields) throws Exception {
        byte[] bytes = digestFields("kanata-native-migration-message-life-v1", 7, fields);
        try { return hex(bytes); }
        finally { Arrays.fill(bytes, (byte) 0); }
    }

    private static byte[] digestFields(String domain, int count, Object... fields) throws Exception {
        if (fields == null || fields.length != count) throw new IllegalArgumentException("P7_MIGRATION_MESSAGE_FIELDS");
        var digest = MessageDigest.getInstance("SHA-256");
        digest.update(domain.getBytes(StandardCharsets.US_ASCII));
        for (Object field : fields) {
            if (field == null) digest.update((byte) 0);
            else if (field instanceof String text) {
                digest.update((byte) 1);
                var bytes = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(text));
                try {
                    int n = bytes.remaining();
                    for (int shift = 24; shift >= 0; shift -= 8) digest.update((byte) (n >>> shift));
                    digest.update(bytes);
                } finally { if (bytes.hasArray()) Arrays.fill(bytes.array(), (byte) 0); }
            } else if (field instanceof Long || field instanceof Integer) {
                digest.update((byte) 2);
                long n = ((Number) field).longValue();
                for (int shift = 56; shift >= 0; shift -= 8) digest.update((byte) (n >>> shift));
            } else throw new IllegalArgumentException("P7_MIGRATION_MESSAGE_FIELDS");
        }
        return digest.digest();
    }
    static String hex(byte[] value) {
        final String digits = "0123456789abcdef";
        char[] out = new char[value.length * 2];
        for (int i = 0; i < value.length; i++) {
            out[i * 2] = digits.charAt((value[i] >>> 4) & 15);
            out[i * 2 + 1] = digits.charAt(value[i] & 15);
        }
        return new String(out);
    }

}
