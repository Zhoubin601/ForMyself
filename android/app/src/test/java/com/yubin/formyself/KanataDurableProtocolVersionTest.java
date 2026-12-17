package com.yubin.formyself;

import static org.junit.Assert.assertEquals;
import org.junit.Test;

public final class KanataDurableProtocolVersionTest {
    @Test public void preservesTheExactIntegerForTheCallerToAuthorize() {
        assertEquals(1, KanataDurableProtocolVersion.readExact(1));
        assertEquals(2, KanataDurableProtocolVersion.readExact(2L));
        assertEquals(3, KanataDurableProtocolVersion.readExact(3));
    }

    @Test public void refusesVersionsThatOnlyCoerceToAnInteger() {
        for (Object raw : new Object[] {
                null, true, "1", "2", 1.0, 1.5, -1, 0, 1f, Double.NaN, Long.MAX_VALUE,
                ((long) Integer.MAX_VALUE) + 1
        }) assertEquals(-1, KanataDurableProtocolVersion.readExact(raw));
    }
}
