package com.yubin.formyself;

import android.system.Os;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.UUID;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class KanataP7CredentialEnvelopeTest {
    @Test public void realKeystoreBindsNativeFrameToExactIndependentEpoch() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.yubin.formyself.p7qa", context.getPackageName());
        assertEquals(34, android.os.Build.VERSION.SDK_INT);
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        String nonce = UUID.randomUUID().toString();
        String hmac = "p7qa-envelope-hmac-" + nonce, aead = "p7qa-envelope-aead-" + nonce;
        File dir = new File(context.getCacheDir(), "p7-envelope-" + nonce);
        Os.mkdir(dir.getPath(), 0700);
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        byte[] synthetic = {21, 12, 5, 7};
        var keys = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        try {
            keys.ensureKeysExist(hmac, aead);
            var ref = KanataP7CredentialEnvelope.sealAndStageLocked(
                    dir, "install", 7, "generation", aead, keys, synthetic);
            byte[] plaintext = KanataP7CredentialEnvelope.readAndOpenLocked(
                    dir, ref, "install", 7, "generation", aead, keys);
            try { assertArrayEquals(synthetic, plaintext); }
            finally { Arrays.fill(plaintext, (byte) 0); }

            var bound = KanataP7CredentialEpochRef.decodeBound(ref, "install", 7, "generation");
            for (String[] fields : new String[][]{
                    {"wrong_install", "7", "generation"}, {"install", "8", "generation"},
                    {"install", "7", "wrong_generation"}}) {
                long epoch = Long.parseLong(fields[1]);
                // Same authentic ciphertext digest, but an independently different context:
                // reference/file checks pass; real AndroidKeyStore AEAD must refuse.
                byte[] rebound = KanataP7CredentialEpochRef.encode(
                        fields[0], epoch, fields[2], bound.encryptedFrameDigest);
                assertThrows(KanataDurableTxControl.TxControlException.class, () ->
                        KanataP7CredentialEnvelope.readAndOpenLocked(
                                dir, rebound, fields[0], epoch, fields[2], aead, keys));
            }
            assertThrows(java.io.IOException.class, () -> KanataP7CredentialEnvelope.sealAndStageLocked(
                    dir, "install", 7, "generation", aead, keys, new byte[0]));
            assertThrows(java.io.IOException.class, () -> KanataP7CredentialEnvelope.sealAndStageLocked(
                    dir, "install", 7, "generation", aead, keys, new byte[256 * 1024 + 1]));
        } finally {
            Arrays.fill(synthetic, (byte) 0);
            store.deleteEntry(hmac);
            store.deleteEntry(aead);
            File[] files = dir.listFiles();
            assertNotNull(files);
            for (File file : files) assertTrue(file.delete());
            assertTrue(dir.delete());
        }
    }
}
