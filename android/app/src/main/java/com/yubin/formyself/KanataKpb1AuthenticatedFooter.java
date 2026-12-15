package com.yubin.formyself;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntUnaryOperator;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Terminal KPB1 v1 reader. Does not admit profiles, verify staged rows, or authorize installation. */
final class KanataKpb1AuthenticatedFooter {
    private static final int TYPE_FOOTER = 3;
    private static final int TAG_BYTES = 16;
    private static final int ZERO_PROGRESS_LIMIT = 8;

    static final class Rejected extends RuntimeException {
        private static final long serialVersionUID = 1L;
        final String code;
        final String stage;

        private Rejected(String code, String stage, Throwable cause) {
            super(stage, cause);
            this.code = code;
            this.stage = stage;
        }
    }

    private KanataKpb1AuthenticatedFooter() {}

    static List<KanataKpb1FooterRoster.Entry> read(InputStream source, byte[] footerKey,
            byte[] envelopeDigest, long bytesRemaining, int maxFramePlainBytes, long dataFrameCount,
            long totalPlaintextBytes, long totalCiphertextBytes, byte[] dataTranscript,
            IntUnaryOperator catalogId, AtomicBoolean cancelled) {
        if (footerKey == null || footerKey.length != 32 || envelopeDigest == null || envelopeDigest.length != 32
                || dataTranscript == null || dataTranscript.length != 32) {
            throw reject("INVALID_CONTAINER", "footer-binding");
        }
        byte[] header = new byte[KanataKpb1FrameHeader.SIZE];
        byte[] ciphertext = new byte[KanataKpb1FooterRoster.FOOTER_BYTES + TAG_BYTES];
        byte[] plaintext = null;
        byte[] footerTranscript = null;
        try {
            readExact(source, header, cancelled);
            KanataKpb1FrameHeader frame;
            try {
                frame = KanataKpb1FrameHeader.parse(header, maxFramePlainBytes);
            } catch (KanataKpb1FrameHeader.Rejected bad) {
                throw switch (bad.error) {
                    case FRAME_LIMIT -> reject("RESOURCE_LIMIT", "frame-limit");
                    case CIPHER_LENGTH -> reject("INVALID_CONTAINER", "frame-cipher-len");
                    default -> reject("INVALID_CONTAINER", "frame-header-size");
                };
            }
            if (frame.streamId != 0 || frame.type != TYPE_FOOTER || frame.flags != 0
                    || frame.index != 0 || frame.plainLen != KanataKpb1FooterRoster.FOOTER_BYTES) {
                throw reject("INVALID_CONTAINER", "footer-frame-header");
            }
            if (bytesRemaining < header.length + ciphertext.length) {
                throw reject("RESOURCE_LIMIT", "package-size");
            }
            readExact(source, ciphertext, cancelled);
            try {
                byte[] nonce = new byte[12];
                nonce[2] = TYPE_FOOTER; // stream=control, reserved=0, footer index=0
                Cipher decrypt = Cipher.getInstance("AES/GCM/NoPadding");
                decrypt.init(Cipher.DECRYPT_MODE, new SecretKeySpec(footerKey, "AES"), new GCMParameterSpec(128, nonce));
                decrypt.updateAAD(envelopeDigest);
                decrypt.updateAAD(header);
                plaintext = decrypt.doFinal(ciphertext);
            } catch (GeneralSecurityException | IllegalArgumentException bad) {
                throw new Rejected("AUTH_FAILED", "footer-decrypt", bad);
            }
            if (plaintext.length != KanataKpb1FooterRoster.FOOTER_BYTES) {
                throw reject("INVALID_CONTAINER", "footer-plain-len");
            }

            byte[] probe = new byte[1];
            try {
                if (readProgress(source, probe, 0, 1, cancelled, "reader-eof-io") != -1) {
                    throw reject("INVALID_CONTAINER", "trailing-data");
                }
            } finally {
                Arrays.fill(probe, (byte) 0);
            }
            checkCancelled(cancelled);
            ByteBuffer decoded = ByteBuffer.wrap(plaintext);
            footerTranscript = new byte[32];
            long frameCount = decoded.getInt() & 0xffff_ffffL;
            long plainBytes = decoded.getLong();
            long cipherBytes = decoded.getLong();
            decoded.get(footerTranscript);
            if (frameCount != dataFrameCount || plainBytes != totalPlaintextBytes
                    || cipherBytes != totalCiphertextBytes || !MessageDigest.isEqual(footerTranscript, dataTranscript)) {
                throw reject("INVALID_CONTAINER", "footer-transcript-mismatch");
            }
            try {
                return Collections.unmodifiableList(KanataKpb1FooterRoster.parse(plaintext, catalogId));
            } catch (IllegalArgumentException bad) {
                throw reject("INVALID_LOGICAL", "footer-table-order");
            }
        } finally {
            Arrays.fill(ciphertext, (byte) 0);
            if (plaintext != null) Arrays.fill(plaintext, (byte) 0);
            if (footerTranscript != null) Arrays.fill(footerTranscript, (byte) 0);
        }
    }

    private static void readExact(InputStream source, byte[] bytes, AtomicBoolean cancelled) {
        for (int at = 0; at < bytes.length;) {
            int count = readProgress(source, bytes, at, bytes.length - at, cancelled, "reader-io");
            if (count == -1) throw reject("INVALID_CONTAINER", "unexpected-eof");
            at += count;
        }
    }

    private static int readProgress(InputStream source, byte[] bytes, int off, int size,
            AtomicBoolean cancelled, String stage) {
        for (int attempt = 0; attempt < ZERO_PROGRESS_LIMIT; attempt++) {
            checkCancelled(cancelled);
            try {
                int count = source.read(bytes, off, size);
                if (count != 0) return count;
            } catch (IOException failure) {
                throw new Rejected("IO_FAILED", stage, failure);
            }
        }
        throw reject("IO_FAILED", "reader-zero-progress");
    }

    private static void checkCancelled(AtomicBoolean cancelled) {
        if (cancelled != null && cancelled.get()) throw reject("CANCELLED", "cancelled");
    }

    private static Rejected reject(String code, String stage) {
        return new Rejected(code, stage, null);
    }
}
