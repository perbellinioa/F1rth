package app.f1rth.core;

import org.junit.Test;
import static org.junit.Assert.*;
import java.util.ArrayList;
import java.util.List;

public final class SendLedgerTest {
    @Test public void capEnforcedAtomicallyAcrossAllInFlightStates() {
        SendLedger ledger = new SendLedger(32);
        for (int i = 0; i < 32; i++) assertTrue(ledger.reserveAndEnqueue(() -> true));
        assertFalse(ledger.reserveAndEnqueue(() -> true));

        assertTrue(ledger.beginWrite());
        assertFalse(ledger.reserveAndEnqueue(() -> true));
        ledger.finishWrite();
        assertFalse(ledger.reserveAndEnqueue(() -> true));

        ledger.acknowledged();
        assertEquals(31, ledger.inFlight());
        assertTrue(ledger.reserveAndEnqueue(() -> true));
        assertFalse(ledger.reserveAndEnqueue(() -> true));
    }

    @Test public void rejectedEnqueueNeverAppearsInTeardownSnapshot() throws Exception {
        SendLedger ledger = new SendLedger(32);
        java.util.concurrent.CountDownLatch insideEnqueue = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch allowReturn = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch closeStarted = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<SendLedger.Snapshot> snapRef = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            java.util.concurrent.Future<Boolean> reserve = pool.submit(() -> ledger.reserveAndEnqueue(() -> {
                insideEnqueue.countDown();
                try { allowReturn.await(2, java.util.concurrent.TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                return false;
            }));
            assertTrue(insideEnqueue.await(2, java.util.concurrent.TimeUnit.SECONDS));
            // Start a thread that enters closeAndSnapshot() and deterministically verify it is BLOCKED on ledger's monitor.
            Thread closeThread = new Thread(() -> {
                closeStarted.countDown();
                snapRef.set(ledger.closeAndSnapshot());
            });
            closeThread.start();
            assertTrue(closeStarted.await(2, java.util.concurrent.TimeUnit.SECONDS));
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(2);
            while (closeThread.getState() != Thread.State.BLOCKED && System.nanoTime() < deadline) {
                Thread.yield();
            }
            assertEquals(Thread.State.BLOCKED, closeThread.getState());
            allowReturn.countDown();
            assertFalse(reserve.get(2, java.util.concurrent.TimeUnit.SECONDS));
            closeThread.join(2000);
            assertFalse(closeThread.isAlive());
            SendLedger.Snapshot snap = snapRef.get();
            assertNotNull(snap);
            assertEquals(0, snap.queued);
            assertEquals(0, ledger.inFlight());
            assertEquals("", snap.teardownNote());
        } finally {
            allowReturn.countDown();
            pool.shutdownNow();
        }
    }

    @Test public void workerCannotBeginWriteAfterCloseAndSnapshot() {
        SendLedger ledger = new SendLedger(32);
        assertTrue(ledger.reserveAndEnqueue(() -> true));
        SendLedger.Snapshot snap = ledger.closeAndSnapshot();
        assertEquals(1, snap.queued);
        assertEquals(0, snap.writing);
        // A worker waking up after closeAndSnapshot() must refuse to start writing.
        assertFalse(ledger.beginWrite());
    }

    @Test public void earlyAckOrderedByReceiptOrderReleasesLedgerSlotAfterFinishWrite() {
        SendLedger ledger = new SendLedger(1);
        ReceiptOrder order = new ReceiptOrder();
        List<String> events = new ArrayList<>();

        assertTrue(ledger.reserveAndEnqueue(() -> true));
        assertTrue(ledger.beginWrite());
        // ACK arrives on reader thread before finishWrite() + receiptOrder.sent() run on writer thread.
        order.acknowledged(1L, () -> { ledger.acknowledged(); events.add("delivered"); });
        assertEquals(1, ledger.inFlight());
        assertTrue(events.isEmpty());

        ledger.finishWrite();
        order.sent(1L, () -> events.add("sent"));
        assertEquals(0, ledger.inFlight());
        assertEquals(List.of("sent", "delivered"), events);
        assertTrue(ledger.reserveAndEnqueue(() -> true));
    }

    @Test public void teardownReportsExactQueuedWritingAndUnconfirmedCounts() {
        SendLedger ledger = new SendLedger(32);
        assertTrue(ledger.reserveAndEnqueue(() -> true));
        assertTrue(ledger.reserveAndEnqueue(() -> true));
        assertTrue(ledger.reserveAndEnqueue(() -> true));

        assertTrue(ledger.beginWrite());
        ledger.finishWrite();
        assertTrue(ledger.beginWrite()); // interrupted before finishWrite()

        SendLedger.Snapshot snap = ledger.closeAndSnapshot();
        assertEquals(1, snap.queued);
        assertEquals(1, snap.writing);
        assertEquals(1, snap.unconfirmed);
        String note = snap.teardownNote();
        assertTrue(note.contains("1 queued message was not sent."));
        assertTrue(note.contains("1 message was interrupted mid-send (outcome unknown)."));
        assertTrue(note.contains("1 sent message had unconfirmed delivery."));
    }
}
