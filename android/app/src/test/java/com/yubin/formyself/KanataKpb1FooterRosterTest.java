package com.yubin.formyself;

import java.nio.ByteBuffer;
import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;

public class KanataKpb1FooterRosterTest {
    private static byte[] fixture() {
        ByteBuffer bytes = ByteBuffer.allocate(KanataKpb1FooterRoster.FOOTER_BYTES);
        bytes.position(52);
        for (int i = 1; i <= 50; i++) {
            byte[] digest = new byte[32];
            Arrays.fill(digest, (byte) i);
            bytes.putShort((short) i).putLong(i == 50 ? Long.MIN_VALUE : i).put(digest);
        }
        return bytes.array();
    }

    @Test public void readsAllFiftyAndPreservesCountBitsAndDigest() {
        byte[] source = fixture();
        var parsed = KanataKpb1FooterRoster.parse(source, i -> i + 1);
        Arrays.fill(source, (byte) 0);
        assertEquals(50, parsed.size());
        assertEquals(50, parsed.get(49).tableId());
        assertEquals(Long.MIN_VALUE, parsed.get(49).rowCountBits());
        assertEquals(50, parsed.get(49).digest()[31]);
    }

    @Test public void rejectsTruncatedExtendedDuplicatedAndWrongCatalogRosters() {
        for (int n : new int[]{0, 2151, 2153}) {
            assertThrows(IllegalArgumentException.class,
                () -> KanataKpb1FooterRoster.parse(Arrays.copyOf(fixture(), n), i -> i + 1));
        }
        byte[] duplicate = fixture();
        ByteBuffer.wrap(duplicate).putShort(94, (short) 1);
        assertThrows(IllegalArgumentException.class,
            () -> KanataKpb1FooterRoster.parse(duplicate, i -> i + 1));
        assertThrows(IllegalArgumentException.class,
            () -> KanataKpb1FooterRoster.parse(fixture(), i -> i + 2));
    }
}
