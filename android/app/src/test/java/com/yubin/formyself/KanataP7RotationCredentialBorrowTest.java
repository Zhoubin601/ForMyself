package com.yubin.formyself;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;

import static org.junit.Assert.*;

public class KanataP7RotationCredentialBorrowTest {
    @Test public void erasesConfirmationImmediatelyAndBothBorrowedBuffersAfterCompletion() throws Exception {
        char[] current = {'a'}, replacement = {'b', 'c'}, confirm = {'b', 'c'};
        var borrow = KanataP7RotationCredentialBorrow.capture(current, replacement, confirm);
        assertNotNull(borrow);
        assertArrayEquals(new char[2], confirm);
        borrow.run(() -> {}, (old, next, guard) -> {
            guard.assertCurrent();
            assertSame(current, old);
            assertSame(replacement, next);
            assertArrayEquals(new char[] {'b', 'c'}, next);
        });
        assertArrayEquals(new char[1], current);
        assertArrayEquals(new char[2], replacement);
        assertThrows(IOException.class, () -> borrow.run(() -> {}, (a, b, guard) -> fail("used")));
    }

    @Test public void mismatchAndAliasingNeverYieldBorrow() {
        char[] current = {'a'}, replacement = {'b'}, confirm = {'c'};
        assertNull(KanataP7RotationCredentialBorrow.capture(current, replacement, confirm));
        assertArrayEquals(new char[1], current);
        assertArrayEquals(new char[1], replacement);
        assertArrayEquals(new char[1], confirm);
        char[] reused = {'b'}, old = {'a'};
        assertNull(KanataP7RotationCredentialBorrow.capture(old, reused, reused));
        assertArrayEquals(new char[1], old);
        assertArrayEquals(new char[1], reused);
    }

    @Test public void revokedBeforeRunOrMissingOwnerNeverHandsOff() {
        char[] current = {'a'}, replacement = {'b'};
        var borrow = KanataP7RotationCredentialBorrow.capture(current, replacement, new char[] {'b'});
        borrow.close();
        assertThrows(IOException.class, () -> borrow.run(() -> {}, (a, b, guard) -> fail("revoked")));
        assertArrayEquals(new char[1], current);
        assertArrayEquals(new char[1], replacement);
        char[] c2 = {'a'}, r2 = {'b'};
        var pending = KanataP7RotationCredentialBorrow.capture(c2, r2, new char[] {'b'});
        assertThrows(IOException.class, () -> pending.run(
                () -> { throw new IOException("session expired"); },
                (a, b, guard) -> fail("stale owner")));
        assertArrayEquals(new char[1], c2);
        assertArrayEquals(new char[1], r2);
    }

    @Test public void revokingAnInFlightBorrowFencesTheWorkerBeforeErasure() throws Exception {
        char[] current = {'a'}, replacement = {'b'};
        var borrow = KanataP7RotationCredentialBorrow.capture(current, replacement, new char[] {'b'});
        var running = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        var refused = new AtomicBoolean();
        var pool = Executors.newSingleThreadExecutor();
        try {
            var task = pool.submit(() -> {
                try {
                    borrow.run(() -> {}, (a, b, guard) -> {
                        running.countDown();
                        assertTrue(proceed.await(5, TimeUnit.SECONDS));
                        assertArrayEquals(new char[] {'a'}, a);
                        assertArrayEquals(new char[] {'b'}, b);
                        guard.assertCurrent();
                        fail("revoked worker must not proceed");
                    });
                } catch (IOException expected) {
                    refused.set(true);
                } catch (Exception unexpected) {
                    throw new AssertionError(unexpected);
                }
            });
            assertTrue(running.await(5, TimeUnit.SECONDS));
            borrow.close();
            proceed.countDown();
            task.get(5, TimeUnit.SECONDS);
            assertTrue(refused.get());
            assertArrayEquals(new char[1], current);
            assertArrayEquals(new char[1], replacement);
        } finally {
            proceed.countDown();
            pool.shutdownNow();
        }
    }

    @Test public void thrownWorkerStillErasesBothBuffers() {
        char[] current = {'a'}, replacement = {'b'};
        var borrow = KanataP7RotationCredentialBorrow.capture(current, replacement, new char[] {'b'});
        assertThrows(IOException.class, () -> borrow.run(() -> {},
                (a, b, guard) -> { throw new IOException("worker"); }));
        assertArrayEquals(new char[1], current);
        assertArrayEquals(new char[1], replacement);
    }

    @Test public void oversizedInputIsRejectedAndEveryCopyErased() {
        char[] current = "current".toCharArray();
        char[] replacement = new char[KanataP7RotationCredentialBorrow.MAX_PASSWORD_CHARS + 1];
        java.util.Arrays.fill(replacement, 'x');
        char[] confirm = replacement.clone();
        assertNull(KanataP7RotationCredentialBorrow.capture(current, replacement, confirm));
        assertArrayEquals(new char[current.length], current);
        assertArrayEquals(new char[replacement.length], replacement);
        assertArrayEquals(new char[confirm.length], confirm);
    }
}
