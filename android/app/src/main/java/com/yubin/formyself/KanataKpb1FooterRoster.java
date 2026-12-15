package com.yubin.formyself;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntUnaryOperator;

/**
 * Fixed KPB1 v1 relocated staging gate. Caller must authenticate the footer,
 * check transcript/EOF, and obtain table IDs from the trusted catalog first.
 * Parsing the roster alone is not verification of any staged row.
 */
final class KanataKpb1FooterRoster {
    static final int TABLES = 50, ENTRY_BYTES = 42, PREFIX_BYTES = 52;
    static final int FOOTER_BYTES = PREFIX_BYTES + TABLES * ENTRY_BYTES;
    record Entry(int tableId, long rowCountBits, byte[] digest) {}

    private KanataKpb1FooterRoster() {}

    static List<Entry> parse(byte[] authenticatedFooter, IntUnaryOperator catalogId) {
        if (authenticatedFooter == null || authenticatedFooter.length != FOOTER_BYTES) {
            throw new IllegalArgumentException("FOOTER_LENGTH");
        }
        var wire = ByteBuffer.wrap(authenticatedFooter);
        wire.position(PREFIX_BYTES);
        var entries = new ArrayList<Entry>(TABLES);
        int previous = 0;
        for (int i = 0; i < TABLES; i++) {
            int id = wire.getShort() & 0xffff;
            if (id <= previous || id != catalogId.applyAsInt(i)) {
                throw new IllegalArgumentException("FOOTER_ROSTER");
            }
            long rowCount = wire.getLong(); // Preserve the raw u64 bits for later count verification.
            byte[] digest = new byte[32];
            wire.get(digest);
            entries.add(new Entry(id, rowCount, digest));
            previous = id;
        }
        return entries;
    }
}
