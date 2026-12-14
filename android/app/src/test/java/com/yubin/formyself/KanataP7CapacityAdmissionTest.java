package com.yubin.formyself;

import java.util.concurrent.locks.ReentrantLock;
import org.junit.Test;
import static org.junit.Assert.*;

public class KanataP7CapacityAdmissionTest {
    private static KanataSqlitePlugin.AdmissionManager open() throws Exception {
        var manager = new KanataSqlitePlugin.AdmissionManager();
        var field = manager.getClass().getDeclaredField("state");
        field.setAccessible(true);
        for (Object state : field.getType().getEnumConstants()) {
            if (((Enum<?>) state).name().equals("OPEN")) field.set(manager, state);
        }
        return manager;
    }

    @Test public void noImplicitInitializationOrBusyAdmission() throws Exception {
        var cold = new KanataSqlitePlugin.AdmissionManager();
        assertNull(cold.tryBorrowCapacityObservation());
        assertEquals("UNINITIALIZED", cold.getState().name());
        var open = open();
        assertNull(open.tryBorrowCapacityObservation());
        var conn = open.tryRegisterConnectionLease(open.getBarrierEpoch());
        var tx = open.tryRegisterTransactionLease("synthetic", open.getBarrierEpoch());
        assertNull(open.tryBorrowCapacityObservation());
        tx.release();
        var loan = open.tryBorrowCapacityObservation();
        assertTrue(open.retainsCapacityObservation(loan, conn));
        assertNull(open.tryBorrowCapacityObservation());
        loan.release();
        assertFalse(open.retainsCapacityObservation(loan, conn));
        conn.release();
    }

    @Test public void foreignRevokedOrBrieflyOverlappedLoanIsNotCurrent() throws Exception {
        var open = open();
        var conn = open.tryRegisterConnectionLease(open.getBarrierEpoch());
        var loan = open.tryBorrowCapacityObservation();
        var other = open();
        var foreign = other.tryRegisterConnectionLease(other.getBarrierEpoch());
        assertFalse(open.retainsCapacityObservation(loan, foreign));
        foreign.release();

        var leaf = open.getClass().getDeclaredField("stateLock");
        leaf.setAccessible(true);
        var lock = (ReentrantLock) leaf.get(open);
        var allocate = open.getClass().getDeclaredMethod("addOperationLocked", String.class);
        allocate.setAccessible(true);
        lock.lock();
        try {
            var work = (KanataSqlitePlugin.AdmissionManager.OperationLease) allocate.invoke(open, "ordinary");
            assertFalse(open.retainsCapacityObservation(loan, conn));
            work.release();
        } finally {
            lock.unlock();
        }
        assertFalse(open.retainsCapacityObservation(loan, conn));
        loan.release();
        var newLoan = open.tryBorrowCapacityObservation();
        assertTrue(open.retainsCapacityObservation(newLoan, conn));
        open.closeAdmission();
        assertFalse(open.retainsCapacityObservation(newLoan, conn));
        newLoan.release();
        conn.release();
        assertEquals(0, open.getActiveOperationCount());
    }
}
