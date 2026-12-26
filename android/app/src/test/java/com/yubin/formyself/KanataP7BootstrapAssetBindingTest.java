package com.yubin.formyself;

import static org.junit.Assert.*;
import org.junit.Test;

public final class KanataP7BootstrapAssetBindingTest {
    @Test public void exactBoundedBytesOnly() {
        byte[] own = {1, 2, 3};
        KanataP7BootstrapAssetBinding.requireSame(own, own.clone());
        for (byte[] changed : new byte[][] {{1, 2, 4}, {1, 2}, {1, 2, 3, 0}, {}, null}) {
            var failure = assertThrows(IllegalStateException.class,
                    () -> KanataP7BootstrapAssetBinding.requireSame(own, changed));
            assertEquals("P7_ORDINARY_BOOTSTRAP_ASSET_MISMATCH", failure.getMessage());
        }
    }

    @Test public void missingAndOversizedCopiesCannotAuthorizeEvenWhenEqual() {
        for (byte[] invalid : new byte[][] {null, {}, new byte[KanataP7BootstrapAssetBinding.MAX_BYTES + 1]}) {
            assertThrows(IllegalStateException.class, () -> KanataP7BootstrapAssetBinding.requireSame(invalid, invalid));
        }
    }
}
