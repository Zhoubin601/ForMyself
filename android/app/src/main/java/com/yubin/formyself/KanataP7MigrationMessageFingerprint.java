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
        if (fields == null || fields.length != 17) throw new IllegalArgumentException("P7_MIGRATION_MESSAGE_FIELDS");
        var digest = MessageDigest.getInstance("SHA-256");
        digest.update("kanata-native-migration-message-v1".getBytes(StandardCharsets.US_ASCII));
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
}
