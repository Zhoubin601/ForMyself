package com.yubin.formyself;

import java.security.MessageDigest;
import java.util.Objects;

/** Internal equality evidence only; does not grant an account, worker lease or write authority. */
final class KanataP7AuthSlotIdentity {
    record Domain(String packageId, String credentialRoot, String group, String key) {
        Domain {
            if (packageId == null || !packageId.matches("[a-zA-Z0-9_]+(\\.[a-zA-Z0-9_]+)+$")
                    || credentialRoot == null || !credentialRoot.startsWith("/")
                    || group == null || group.isBlank() || key == null || key.isBlank()) {
                throw new IllegalArgumentException("P7_AUTH_SLOT_DOMAIN_INVALID");
            }
        }
    }

    private final Domain domain;
    private final byte[] fingerprint;

    KanataP7AuthSlotIdentity(Domain domain, byte[] fingerprint) {
        this.domain = Objects.requireNonNull(domain);
        if (fingerprint == null || fingerprint.length != 32) throw new IllegalArgumentException("P7_AUTH_SLOT_DIGEST_INVALID");
        this.fingerprint = fingerprint.clone();
    }

    boolean matches(Domain actual, byte[] freshFingerprint) {
        return domain.equals(actual) && freshFingerprint != null
                && MessageDigest.isEqual(fingerprint, freshFingerprint);
    }

    boolean sameVerifiedSlot(Domain actual, KanataP7AuthSlotIdentity other) {
        return other != null && matches(actual, other.fingerprint) && domain.equals(other.domain);
    }
}
