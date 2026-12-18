package com.yubin.formyself;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

/** Opaque native credential frame. This does not grant access or publish HEAD. */
final class KanataP7CredentialEnvelope {
    private static final int MAGIC = 0x4b503745; // KP7E
    private static final byte VERSION = 1;
    private static final int IV = 12;
    private static final int TAG = 16;
    private static final int MAX_PLAINTEXT = 256 * 1024;
    private static final int HEADER = 4 + 1 + 4 + IV;
    private static final String DOMAIN = "ForMyself/P7/ActiveCredential/v1";

    private KanataP7CredentialEnvelope() {}

    // Called only inside the same authenticated control lock used to publish HEAD.
    // The caller supplies the trusted alias and independent installation/epoch/generation,
    // never values read from a proposed reference. Plaintext stays native; caller owns it.
    static byte[] sealAndStageLocked(File dir, String installation, long epoch, String generation,
            String aeadAlias, KanataDurableTxControl.KeyBackend keys, byte[] plaintext)
            throws IOException, KanataDurableTxControl.TxControlException {
        if (plaintext == null || plaintext.length < 1 || plaintext.length > MAX_PLAINTEXT) {
            throw new IOException("P7_CREDENTIAL_PLAINTEXT_SIZE");
        }
        byte[] aad = aad(installation, epoch, generation);
        byte[] privateCopy = plaintext.clone();
        try {
            var encrypted = keys.aeadEncrypt(aeadAlias, privateCopy, aad);
            if (encrypted == null || encrypted.iv == null || encrypted.iv.length != IV
                    || encrypted.ciphertext == null || encrypted.ciphertext.length != privateCopy.length + TAG) {
                throw new IOException("P7_CREDENTIAL_ENCRYPTION_FORMAT");
            }
            byte[] frame = ByteBuffer.allocate(HEADER + encrypted.ciphertext.length).putInt(MAGIC)
                    .put(VERSION).putInt(encrypted.ciphertext.length).put(encrypted.iv)
                    .put(encrypted.ciphertext).array();
            byte[] ref = KanataP7CredentialEpochRef.encode(installation, epoch, generation, digest(frame));
            KanataP7CredentialFrameStore.publishLocked(dir, ref, installation, epoch, generation, frame);
            return ref;
        } finally {
            Arrays.fill(privateCopy, (byte) 0);
        }
    }

    // Caller wipes returned plaintext. Missing or mismatched authority is a refusal, not a fallback.
    static byte[] readAndOpenLocked(File dir, byte[] canonicalRef, String installation, long epoch,
            String generation, String aeadAlias, KanataDurableTxControl.KeyBackend keys)
            throws IOException, KanataDurableTxControl.TxControlException {
        byte[] aad = aad(installation, epoch, generation);
        byte[] frame = KanataP7CredentialFrameStore.readLocked(dir, canonicalRef, installation, epoch, generation);
        if (frame.length < HEADER + TAG + 1 || frame.length > HEADER + TAG + MAX_PLAINTEXT) {
            throw new IOException("P7_CREDENTIAL_FRAME_FORMAT");
        }
        ByteBuffer input = ByteBuffer.wrap(frame);
        if (input.getInt() != MAGIC || input.get() != VERSION || input.getInt() != frame.length - HEADER) {
            throw new IOException("P7_CREDENTIAL_FRAME_FORMAT");
        }
        byte[] iv = new byte[IV];
        byte[] ciphertext = new byte[frame.length - HEADER];
        input.get(iv).get(ciphertext);
        byte[] result = keys.aeadDecrypt(aeadAlias, iv, ciphertext, aad);
        if (result == null || result.length != ciphertext.length - TAG) {
            if (result != null) Arrays.fill(result, (byte) 0);
            throw new IOException("P7_CREDENTIAL_DECRYPTION_FORMAT");
        }
        return result;
    }

    private static byte[] aad(String installation, long epoch, String generation) {
        // Reference grammar excludes NUL, so each context component is unambiguous.
        KanataP7CredentialEpochRef.requireContext(installation, epoch, generation);
        return (DOMAIN + '\0' + installation + '\0' + epoch + '\0' + generation)
                .getBytes(StandardCharsets.US_ASCII);
    }

    private static String digest(byte[] value) throws IOException {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value);
            StringBuilder hex = new StringBuilder(64);
            for (byte x : digest) hex.append(Character.forDigit((x & 255) >>> 4, 16))
                    .append(Character.forDigit(x & 15, 16));
            return hex.toString();
        } catch (NoSuchAlgorithmException absent) {
            throw new IOException("P7_CREDENTIAL_SHA256_UNAVAILABLE", absent);
        }
    }
}
