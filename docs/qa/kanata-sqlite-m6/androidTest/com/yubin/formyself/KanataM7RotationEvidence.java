package com.yubin.formyself;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;

/** Transport only: encode the existing synthetic benchmark JSON without changing its contents. */
final class KanataM7RotationEvidence {
    private static final int CHUNK_BYTES = 1024;
    private static final int MAX_BYTES = 1024 * 1024;
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private KanataM7RotationEvidence() {}

    static List<String> frames(String token, String json) throws NoSuchAlgorithmException {
        if (!token.matches("[0-9a-f]{40}:rotation-[1-5]:[0-9a-f]{32}")) {
            throw new IllegalArgumentException("Invalid M7 rotation evidence identity");
        }
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        if (bytes.length == 0 || bytes.length > MAX_BYTES) {
            throw new IllegalArgumentException("Invalid M7 rotation evidence length");
        }
        String digest = hex(MessageDigest.getInstance("SHA-256").digest(bytes), 0, 32);
        int count = (bytes.length + CHUNK_BYTES - 1) / CHUNK_BYTES;
        List<String> frames = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int offset = i * CHUNK_BYTES;
            int length = Math.min(CHUNK_BYTES, bytes.length - offset);
            // ASCII only; each complete log message is < 2.5 KiB including metadata.
            frames.add("M7_ROTATION_V1=" + token + "|" + i + "|" + count + "|"
                    + bytes.length + "|" + digest + "|" + hex(bytes, offset, length));
        }
        return frames;
    }

    private static String hex(byte[] data, int offset, int length) {
        char[] encoded = new char[length * 2];
        for (int i = 0; i < length; i++) {
            int value = data[offset + i] & 0xff;
            encoded[2 * i] = HEX[value >>> 4];
            encoded[2 * i + 1] = HEX[value & 0x0f];
        }
        return new String(encoded);
    }
}
