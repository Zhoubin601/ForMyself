package com.yubin.formyself;

import org.junit.Test;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import static org.junit.Assert.*;

/** Exercise both actual isolated M6 importer frame-decoding call sites, without DB or Android I/O. */
public class KanataM6FrameHeaderParityTest {
    private static Constructor<?> decoder(Class<?> consumer) throws Exception {
        Constructor<?> constructor = Class.forName(consumer.getName() + "$FrameHeader").getDeclaredConstructor(byte[].class);
        constructor.setAccessible(true);
        return constructor;
    }

    private static byte[] frame(String hex) {
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) out[i] = (byte) Integer.parseInt(hex.substring(2*i, 2*i+2), 16);
        return out;
    }

    @Test public void bothM6PathsDecodeExactManifestDataAndFooterGoldenFrames() throws Exception {
        String[] goldens = { "0000010000000000000000000000002800000038",
            "0001020100000000000000000000074c0000075c", "0000030000000000000000000000086800000878" };
        String[] fields = { "streamId", "type", "flags", "index", "plainLen", "cipherLen" };
        long[][] expected = {{0,1,0,0,40,56}, {1,2,1,0,1868,1884}, {0,3,0,0,2152,2168}};
        for (Class<?> target : new Class<?>[]{ KanataM6SchemeCImporter.class, KanataM6StagingRestoreEngine.class }) {
            var read = decoder(target);
            for (int i = 0; i < goldens.length; i++) {
                Object h = read.newInstance((Object) frame(goldens[i]));
                for (int j = 0; j < fields.length; j++) {
                    Field field = h.getClass().getDeclaredField(fields[j]);
                    field.setAccessible(true);
                    assertEquals(expected[i][j], ((Number) field.get(h)).longValue());
                }
            }
        }
    }

    @Test public void bothM6PathsPreserveErrorCodeStageAndOrder() throws Exception {
        for (Class<?> target : new Class<?>[]{ KanataM6SchemeCImporter.class, KanataM6StagingRestoreEngine.class }) {
            var read = decoder(target);
            ByteBuffer h = ByteBuffer.wrap(frame("0001020100000000000000000000074c0000075c"));
            checkFailure(read, h.putInt(12, -1).putInt(16, 17).array(), "RESOURCE_LIMIT", "frame-limit");
            checkFailure(read, h.putInt(12, 1).putInt(16, -1).array(), "RESOURCE_LIMIT", "frame-limit");
            checkFailure(read, h.putInt(12, 1).putInt(16, 16).array(), "INVALID_CONTAINER", "frame-cipher-len");
        }
    }

    private static void checkFailure(Constructor<?> read, byte[] header, String code, String stage) {
        var thrown = assertThrows(InvocationTargetException.class, () -> read.newInstance((Object) header));
        assertTrue(thrown.getCause() instanceof KanataM6PortableCrypto.PortableException);
        var error = (KanataM6PortableCrypto.PortableException) thrown.getCause();
        assertEquals(code, error.code);
        assertEquals(stage, error.stage);
    }
}
