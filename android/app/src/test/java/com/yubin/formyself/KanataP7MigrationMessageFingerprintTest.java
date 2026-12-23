package com.yubin.formyself;

import org.junit.Test;
import java.util.Arrays;
import static org.junit.Assert.*;

public final class KanataP7MigrationMessageFingerprintTest {
    private static Object[] message() {
        return new Object[]{"m","w","c","user","user","sender","名字","消息🙂",100L,1L,
                "complete","turn","batch",null,null,null,0L};
    }

    @Test public void everyExactLogicalFieldIsBoundIncludingArchiveFlagAndNull() throws Exception {
        byte[] expected = KanataP7MigrationMessageFingerprint.digest(message());
        assertArrayEquals(expected, KanataP7MigrationMessageFingerprint.digest(message()));
        for (int i = 0; i < 17; i++) {
            var fields = message();
            fields[i] = fields[i] instanceof Long n ? n + 1 : fields[i] == null ? 0L : fields[i] + "!";
            assertFalse("field " + i, Arrays.equals(expected, KanataP7MigrationMessageFingerprint.digest(fields)));
        }
        var left = message(); left[0] = "ab"; left[1] = "c";
        var right = message(); right[0] = "a"; right[1] = "bc";
        assertFalse(Arrays.equals(KanataP7MigrationMessageFingerprint.digest(left),
                KanataP7MigrationMessageFingerprint.digest(right)));
    }

    @Test public void malformedUnicodeAndUnexpectedTypesRefuseInsteadOfCanonicalizing() {
        var rows = message(); rows[7] = "\ud800";
        assertThrows(java.nio.charset.CharacterCodingException.class, () -> KanataP7MigrationMessageFingerprint.digest(rows));
        var invalid = message(); invalid[8] = 1.0;
        assertThrows(IllegalArgumentException.class, () -> KanataP7MigrationMessageFingerprint.digest(invalid));
        assertThrows(IllegalArgumentException.class, () -> KanataP7MigrationMessageFingerprint.digest("short"));
    }
}
