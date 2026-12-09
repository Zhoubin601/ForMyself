package com.yubin.formyself;

import java.io.File;
import java.io.IOException;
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

    private static final String TOKEN = "[0-9a-f]{40}:rotation-(1000|10000|100000)-[1-5]:[0-9a-f]{32}";

    // No M7 arguments: exactly the historical M6 fixture. Otherwise both must bind the same scale.
    static int scale(String token, String requested) {
        if (token == null && requested == null) return 100_000;
        if (token == null || requested == null || !requested.matches("1000|10000|100000")
                || !token.matches(TOKEN) || !token.split(":")[1].startsWith("rotation-" + requested + "-")) {
            throw new IllegalArgumentException("Invalid M7 rotation scale/identity");
        }
        return Integer.parseInt(requested);
    }

    static int archivePages(int scale) {
        switch (scale) {
            case 1000: return 6; // Keep the existing >=300 history readback assertion executable.
            case 10000: return 20;
            case 100000: return 200;
            default: throw new IllegalArgumentException("Invalid M7 rotation scale");
        }
    }

    // Only the synthetic control root's immediate generation DBs. Do not open SQLite,
    // read data, follow unrelated paths, or count temporary staging/verification copies.
    static long[] generationSizes(File controlRoot) throws IOException {
        File[] generations = new File(controlRoot, "generations").listFiles();
        if (generations == null) throw new IOException("GENERATION_DIRECTORY_UNAVAILABLE");
        long dbBytes = 0, walBytes = 0, dbCount = 0;
        for (File generation : generations) {
            if (!generation.isDirectory()) continue;
            String[] names = generation.list();
            if (names == null) throw new IOException("GENERATION_DIRECTORY_UNAVAILABLE");
            boolean hasDb = false, hasWal = false;
            for (String name : names) {
                if ("kanata.db".equals(name)) hasDb = true;
                if ("kanata.db-wal".equals(name)) hasWal = true;
            }
            if (!hasDb) {
                if (hasWal) throw new IOException("GENERATION_DB_UNAVAILABLE");
                continue; // Reserved directory, not yet a materialized generation.
            }
            File db = new File(generation, "kanata.db");
            long bytes = db.length();
            if (bytes <= 0 || !db.isFile()) throw new IOException("GENERATION_DB_UNAVAILABLE");
            File wal = new File(generation, "kanata.db-wal");
            // Zero only if directory listing observed no WAL or an actual zero-byte WAL.
            long walLength = 0;
            if (hasWal) {
                if (!wal.isFile()) throw new IOException("GENERATION_WAL_UNAVAILABLE");
                walLength = wal.length();
                if (!wal.isFile()) throw new IOException("GENERATION_WAL_CHANGED_DURING_SAMPLE");
            } else if (wal.exists()) {
                throw new IOException("GENERATION_WAL_CHANGED_DURING_SAMPLE");
            }
            if (!db.isFile()) throw new IOException("GENERATION_CHANGED_DURING_SAMPLE");
            dbBytes += bytes;
            walBytes += walLength;
            dbCount++;
        }
        if (dbCount == 0) throw new IOException("NO_GENERATION_DB_OBSERVED");
        return new long[]{dbBytes, walBytes, dbCount};
    }

    static List<String> frames(String token, String json) throws NoSuchAlgorithmException {
        if (!token.matches(TOKEN)) {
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
