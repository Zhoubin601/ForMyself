package com.yubin.formyself;

import java.security.MessageDigest;

/** Exact immutable app/companion plan identity, never a package or writer grant. */
final class KanataP7BootstrapAssetBinding {
    static final int MAX_BYTES = 4 * 1024 * 1024;

    private KanataP7BootstrapAssetBinding() {}

    static void requireSame(byte[] own, byte[] companion) {
        if (own == null || companion == null || own.length == 0
                || own.length > MAX_BYTES || companion.length > MAX_BYTES
                || !MessageDigest.isEqual(own, companion)) {
            throw new IllegalStateException("P7_ORDINARY_BOOTSTRAP_ASSET_MISMATCH");
        }
    }
}
