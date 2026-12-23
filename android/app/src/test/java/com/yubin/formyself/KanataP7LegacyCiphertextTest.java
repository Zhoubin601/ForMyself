package com.yubin.formyself;

import static org.junit.Assert.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

public class KanataP7LegacyCiphertextTest {
    // CryptoJS.AES.encrypt(text, password, { salt: Hex.parse("0102030405060708") })
    // verified with existing passphraseAes.js. These are synthetic test data only.
    private static final String PASSWORD = "字🙂-test-only";
    private static final String PAGE = "U2FsdGVkX18BAgMEBQYHCObWbCNNrZ8siW+Z/6/FqG6jEPulmHOHEM5dWN6QCBEZRGhJs+An8uuM/G0qFmyjRatPyKjs0hLkuFxrRHLUg0k=";
    private static byte[] ascii(String text) { return text.getBytes(StandardCharsets.US_ASCII); }
    private static byte[] sha(byte[] bytes) throws Exception { return MessageDigest.getInstance("SHA-256").digest(bytes); }
    private static byte[] decrypt(String cipher, String password) throws Exception {
        byte[] raw = ascii(cipher);
        char[] secret = password.toCharArray();
        try { return KanataP7LegacyCiphertext.decryptPinned(raw, sha(raw), raw.length, secret, () -> {}); }
        finally { Arrays.fill(secret, '\0'); }
    }
    private interface Checked { void run() throws Exception; }
    private static void refused(Checked operation) throws Exception {
        try { operation.run(); fail("accepted invalid ciphertext"); }
        catch (IOException expected) { assertEquals("P7_LEGACY_CIPHERTEXT_REFUSED", expected.getMessage()); }
    }
    @Test public void cryptoJsWireMatchesUnicodeAndBom() throws Exception {
        assertArrayEquals("{\"type\":\"kanata-message-page\",\"text\":\"旧数据🙂\"}".getBytes(StandardCharsets.UTF_8), decrypt(PAGE, PASSWORD));
        assertArrayEquals(new byte[0], decrypt("U2FsdGVkX18BAgMEBQYHCHVSDmOvdHN09MCqZ4zMHFc=", PASSWORD));
        assertArrayEquals("\uFEFF你好𐐷".getBytes(StandardCharsets.UTF_8),
                decrypt("U2FsdGVkX18BAgMEBQYHCGctN/a0jAJB2rASTm/cmTw=", PASSWORD));
    }
    @Test public void pinnedHashAndSizeMustMatchBeforeDecryption() throws Exception {
        byte[] raw = ascii(PAGE), different = raw.clone();
        different[20] ^= 1;
        byte[] hash = sha(raw);
        refused(() -> KanataP7LegacyCiphertext.decryptPinned(different, hash, raw.length, PASSWORD.toCharArray(), () -> {}));
        refused(() -> KanataP7LegacyCiphertext.decryptPinned(raw, hash, raw.length - 1, PASSWORD.toCharArray(), () -> {}));
        refused(() -> KanataP7LegacyCiphertext.decryptPinned(raw, hash, raw.length, PASSWORD.toCharArray(), null));
        assertArrayEquals(ascii(PAGE), raw);
    }
    @Test public void malformedWireAndWrongPasswordRefused() throws Exception {
        refused(() -> decrypt(PAGE, "wrong-only"));
        refused(() -> decrypt(PAGE, "\ud800"));
        refused(() -> decrypt(PAGE.substring(0, 10) + " " + PAGE.substring(11), PASSWORD));
        refused(() -> decrypt(PAGE.substring(0, PAGE.length() - 2) + "l=", PASSWORD)); // nonzero unused bits
        refused(() -> decrypt("A" + PAGE.substring(1), PASSWORD)); // wrong magic
    }
    @Test public void revokedFenceNeverReturnsPlaintext() throws Exception {
        byte[] raw = ascii(PAGE);
        byte[] pinned = sha(raw);
        for (int revokeAt : new int[] {1, 2, 3, 4}) {
            AtomicInteger checks = new AtomicInteger();
            refused(() -> KanataP7LegacyCiphertext.decryptPinned(raw, pinned, raw.length, PASSWORD.toCharArray(),
                    () -> { if (checks.incrementAndGet() == revokeAt) throw new IllegalStateException("revoked"); }));
            assertEquals(revokeAt, checks.get());
        }
        assertArrayEquals(ascii(PAGE), raw);
    }
}
