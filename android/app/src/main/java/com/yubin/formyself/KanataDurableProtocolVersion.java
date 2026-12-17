package com.yubin.formyself;

/** Decodes the exact integral JSON versions emitted by the control writer. */
final class KanataDurableProtocolVersion {
    private KanataDurableProtocolVersion() {}

    static int readExact(Object raw) {
        // JSONObject's numeric coercions can turn 1.5 or "1" into the old protocol.
        if (!(raw instanceof Integer) && !(raw instanceof Long)) return -1;
        long value = ((Number) raw).longValue();
        return value > 0 && value <= Integer.MAX_VALUE ? (int) value : -1;
    }
}
