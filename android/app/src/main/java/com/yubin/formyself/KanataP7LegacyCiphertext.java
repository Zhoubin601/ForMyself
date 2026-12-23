package com.yubin.formyself;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.CoderResult;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Read-only compatibility for the legacy CryptoJS OpenSSL Salted__ wire format.
 * This is not a new encryption format or authentication mechanism. The caller
 * must authenticate the native password and pin the source under its writer
 * fence first. A caller-supplied hash alone is not proof of authority or MAC.
 * No file paths, bridge registration, key export or publication authority.
 */
final class KanataP7LegacyCiphertext {
    private static final byte[] HEADER = {0x53, 0x61, 0x6c, 0x74, 0x65, 0x64, 0x5f, 0x5f};

    private KanataP7LegacyCiphertext() {}

    /** The returned UTF-8 bytes belong to the caller, who must wipe them after parsing. */
    static byte[] decryptPinned(byte[] ascii, byte[] pinnedSha256, int maxWireBytes,
            char[] password, Runnable assertCurrent) throws IOException {
        if (assertCurrent == null || ascii == null || pinnedSha256 == null || pinnedSha256.length != 32
                || maxWireBytes < 44 || ascii.length < 44 || ascii.length > maxWireBytes
                || password == null || password.length == 0) throw invalid();
        byte[] wire = null, pass = null, material = null, previous = null, plain = null;
        ByteBuffer encoded = null;

        byte[] key = null, iv = null;
        boolean transferred = false;
        try {
            assertCurrent.run();
            if (!MessageDigest.isEqual(pinnedSha256, MessageDigest.getInstance("SHA-256").digest(ascii))) {
                throw invalid();
            }
            wire = decodeCanonicalBase64(ascii);
            if (wire.length < 32 || (wire.length - 16) % 16 != 0) throw invalid();
            for (int i = 0; i < HEADER.length; i++) if (wire[i] != HEADER[i]) throw invalid();
            assertCurrent.run();
            // CryptoJS Utf8.parse is strict for malformed UTF-16. Do not normalize or
            // substitute unpaired surrogates, and do not create a password String.
            encoded = StandardCharsets.UTF_8.newEncoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .encode(CharBuffer.wrap(password));
            pass = new byte[encoded.remaining()];
            encoded.get(pass);
            // Legacy EVP_BytesToKey: MD5(D_previous || password_utf8 || salt), one round.
            // For AES-256-CBC it yields 32 key bytes followed by 16 IV bytes.
            material = new byte[48];
            MessageDigest md5 = MessageDigest.getInstance("MD5");
            for (int offset = 0; offset < material.length; offset += 16) {
                if (previous != null) md5.update(previous);
                md5.update(pass);
                md5.update(wire, 8, 8);
                wipe(previous);
                previous = md5.digest();
                System.arraycopy(previous, 0, material, offset, 16);
            }
            key = Arrays.copyOfRange(material, 0, 32);
            iv = Arrays.copyOfRange(material, 32, 48);
            Cipher aes = Cipher.getInstance("AES/CBC/PKCS5Padding");
            aes.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            plain = aes.doFinal(wire, 16, wire.length - 16);
            // Strict UTF-8, including byte-order mark preservation. Caller validates
            // domain JSON and archive scope. CBC itself is not authenticated.
            validateUtf8(plain, assertCurrent);
            assertCurrent.run();
            transferred = true;
            return plain;
        } catch (Exception refused) {
            // Provider and format exceptions must not expose password/plaintext.
            throw invalid();
        } finally {
            if (encoded != null && encoded.hasArray()) wipe(encoded.array());
            wipe(wire); wipe(pass); wipe(material); wipe(previous); wipe(key); wipe(iv);
            if (!transferred) wipe(plain);
        }
    }

    private static void validateUtf8(byte[] plain, Runnable assertCurrent) throws IOException {
        var decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        ByteBuffer source = ByteBuffer.wrap(plain);
        CharBuffer scratch = CharBuffer.allocate(4096);
        try {
            CoderResult result;
            do {
                assertCurrent.run();
                result = decoder.decode(source, scratch, true);
                if (result.isError()) result.throwException();
                Arrays.fill(scratch.array(), '\0');
                scratch.clear();
            } while (result.isOverflow());
            result = decoder.flush(scratch);
            if (!result.isUnderflow()) throw invalid();
        } finally {
            Arrays.fill(scratch.array(), '\0');
        }
    }

    // Android API 24 support without permissive Android Base64 or API 26 java.util.Base64.
    // Reject unused bits, whitespace, interior padding, missing padding and URL alphabet.
    private static byte[] decodeCanonicalBase64(byte[] ascii) throws IOException {
        if (ascii.length % 4 != 0) throw invalid();
        int padding = ascii[ascii.length - 1] == '=' ? (ascii[ascii.length - 2] == '=' ? 2 : 1) : 0;
        byte[] out = new byte[(ascii.length / 4) * 3 - padding];
        boolean success = false;
        try {
            int pos = 0;
            for (int i = 0; i < ascii.length; i += 4) {
                int a = digit(ascii[i]), b = digit(ascii[i + 1]);
                boolean last = i + 4 == ascii.length;
                int c = last && padding == 2 ? 0 : digit(ascii[i + 2]);
                int d = last && padding != 0 ? 0 : digit(ascii[i + 3]);
                if (a < 0 || b < 0 || c < 0 || d < 0
                        || (last && padding == 2 && (b & 15) != 0)
                        || (last && padding == 1 && (c & 3) != 0)) throw invalid();
                out[pos++] = (byte) ((a << 2) | (b >>> 4));
                if (!(last && padding == 2)) out[pos++] = (byte) ((b << 4) | (c >>> 2));
                if (!(last && padding != 0)) out[pos++] = (byte) ((c << 6) | d);
            }
            success = true;
            return out;
        } finally {
            if (!success) wipe(out);
        }
    }

    private static int digit(byte b) {
        if (b >= 'A' && b <= 'Z') return b - 'A';
        if (b >= 'a' && b <= 'z') return b - 'a' + 26;
        if (b >= '0' && b <= '9') return b - '0' + 52;
        if (b == '+') return 62;
        if (b == '/') return 63;
        return -1;
    }

    private static IOException invalid() { return new IOException("P7_LEGACY_CIPHERTEXT_REFUSED"); }
    private static void wipe(byte[] bytes) { if (bytes != null) Arrays.fill(bytes, (byte) 0); }
}
