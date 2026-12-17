package com.yubin.formyself;

import static org.junit.Assert.*;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;
import org.junit.Test;

public class KanataP7RestoreSourceSealTest {
    private static final byte[] DATA = {97, 98, 99};
    private static final String HASH = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    @Test public void exactStagedBytesAndEofSealOnlyOnce() throws Exception {
        try (var source = new KanataP7RestoreSourceSeal(new ByteArrayInputStream(DATA), 3, () -> {})) {
            assertEquals(97, source.read());
            var tail = new byte[2];
            assertEquals(2, source.read(tail, 0, tail.length));
            assertArrayEquals(new byte[] {98, 99}, tail);
            assertEquals(-1, source.read());
            var seal = source.finish();
            assertTrue(seal.matches(HASH, 3));
            assertFalse(seal.matches(HASH, 2));
            assertFalse(seal.matches("0".repeat(64), 3));
            assertThrows(IOException.class, source::finish);
        }
    }

    @Test public void noSealIfParserNeverProbesEof() throws Exception {
        try (var source = new KanataP7RestoreSourceSeal(new ByteArrayInputStream(DATA), 3, () -> {})) {
            assertArrayEquals(DATA, source.readNBytes(3));
            assertThrows(IOException.class, source::finish);
            assertThrows(IOException.class, source::read);
        }
    }

    @Test public void trailingBytesCannotProduceSeal() throws Exception {
        byte[] more = Arrays.copyOf(DATA, 4);
        try (var source = new KanataP7RestoreSourceSeal(new ByteArrayInputStream(more), 3, () -> {})) {
            assertArrayEquals(DATA, source.readNBytes(3));
            assertEquals("P7_DOCUMENT_TOO_LARGE", assertThrows(IOException.class, source::read).getMessage());
            assertThrows(IOException.class, source::finish);
        }
    }

    @Test public void closeFailureOrOwnerRevocationCannotProduceSeal() throws Exception {
        var broken = new ByteArrayInputStream(DATA) {
            @Override public void close() throws IOException { throw new IOException("provider"); }
        };
        try (var source = new KanataP7RestoreSourceSeal(broken, 3, () -> {})) {
            assertArrayEquals(DATA, source.readAllBytes());
            assertEquals("P7_DOCUMENT_CLOSE_FAILED", assertThrows(IOException.class, source::finish).getMessage());
        }
        boolean[] revoked = {false};
        var closingRevokes = new ByteArrayInputStream(DATA) {
            @Override public void close() { revoked[0] = true; }
        };
        try (var source = new KanataP7RestoreSourceSeal(closingRevokes, 3, () -> {
            if (revoked[0]) throw new IOException("owner lost");
        })) {
            assertArrayEquals(DATA, source.readAllBytes());
            assertThrows(IOException.class, source::finish);
        }
    }
}
