package com.yubin.formyself;

import java.security.GeneralSecurityException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import android.util.Base64;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/** Native-only credential derivation. Run outside the durable control lock; never send its result over IPC. */
final class KanataP7NativeCredentialKdf {
    private static final byte[] DOMAIN = "ForMyself/Kanata/KEK/v1\0".getBytes(StandardCharsets.US_ASCII);

    private static final byte[] VAULT_DOMAIN = "ForMyself/Vault/KEK/v1\0".getBytes(StandardCharsets.US_ASCII);

    private KanataP7NativeCredentialKdf() {}

    /** Caller owns both arrays and must erase them. The domain and encoding match the existing WebCrypto KDF. */
    static byte[] derive(char[] password, String salt) throws GeneralSecurityException {
        return deriveBound(password,salt,DOMAIN);
    }

    static byte[] deriveVault(char[] password,String salt)throws GeneralSecurityException{
        return deriveBound(password,salt,VAULT_DOMAIN);
    }

    private static byte[] deriveBound(char[] password,String salt,byte[] domain)throws GeneralSecurityException{
        if (password == null || password.length == 0 || salt == null || !salt.matches("[A-Za-z0-9+/]{22}==")) {
            throw new GeneralSecurityException("P7_CREDENTIAL_DERIVATION_REFUSED");
        }
        byte[] decoded = Base64.decode(salt, Base64.NO_WRAP);
        if (decoded.length != 16 || !Base64.encodeToString(decoded, Base64.NO_WRAP).equals(salt)) {
            throw new GeneralSecurityException("P7_CREDENTIAL_DERIVATION_REFUSED");
        }
        byte[] domainSalt = Arrays.copyOf(domain, domain.length + decoded.length);
        System.arraycopy(decoded, 0, domainSalt, domain.length, decoded.length);
        char[] normalized = password.clone();
        // TextEncoder uses the USVString replacement for each unpaired UTF-16 surrogate.
        for (int i = 0; i < normalized.length; i++) {
            if (Character.isHighSurrogate(normalized[i]) && i + 1 < normalized.length
                    && Character.isLowSurrogate(normalized[i + 1])) { i++; continue; }
            if (Character.isSurrogate(normalized[i])) normalized[i] = '\uFFFD';
        }
        PBEKeySpec spec = new PBEKeySpec(normalized, domainSalt, 600_000, 256);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } finally {
            spec.clearPassword();
            Arrays.fill(normalized, '\0');
        }
    }
}
