package app.f1rth.core;

import org.junit.Test;
import static org.junit.Assert.*;

public final class ChatLogTest {
    @Test public void outgoingLifecycleTrackedByLocalId() {
        ChatLog log = new ChatLog();
        long id = log.reserveLocalId();
        assertEquals(0, log.size());

        ChatLog.Entry queued = log.addSending(id, "Coffee?", "10:24");
        assertEquals(1, log.size());
        assertEquals(ChatLog.Status.SENDING, queued.status());
        assertEquals("Sending…", queued.receiptLabel());

        assertTrue(log.markSent(id, 1L, "10:24"));
        assertEquals(1, log.size());
        assertEquals(1L, queued.wireId());
        assertEquals(ChatLog.Status.SENT, queued.status());
        assertEquals("Sent · 10:24", queued.receiptLabel());

        assertTrue(log.markDelivered(1L, "10:25"));
        assertEquals(ChatLog.Status.DELIVERED, queued.status());
        assertEquals("Delivered · 10:25", queued.receiptLabel());
        assertFalse(log.markDelivered(1L, "10:26"));
    }

    @Test public void evictedDuplicateTextCallbackCannotMutateLaterDuplicate() {
        ChatLog log = new ChatLog();
        long firstId = log.reserveLocalId();
        log.addSending(firstId, "ping", "10:00");
        for (int i = 0; i < 199; i++) {
            log.addIncoming("filler " + i, "10:01");
        }
        long secondId = log.reserveLocalId();
        ChatLog.Entry second = log.addSending(secondId, "ping", "10:02");
        assertEquals(ChatLog.MAX_ENTRIES, log.size());
        assertEquals(-1, log.indexOfLocalId(firstId));

        // Stale callback for evicted firstId must NOT resurrect it or mark secondId sent.
        assertFalse(log.markSent(firstId, 1L, "10:02"));
        assertEquals(ChatLog.Status.SENDING, second.status());
        assertEquals(0L, second.wireId());

        assertTrue(log.markSent(secondId, 2L, "10:02"));
        assertEquals(ChatLog.Status.SENT, second.status());
        assertEquals(2L, second.wireId());
    }

    @Test public void duplicateWireIdCannotOverwriteExistingReceiptMapping() {
        ChatLog log = new ChatLog();
        long id1 = log.reserveLocalId();
        long id2 = log.reserveLocalId();
        ChatLog.Entry e1 = log.addSending(id1, "one", "10:00");
        ChatLog.Entry e2 = log.addSending(id2, "two", "10:00");
        assertTrue(log.markSent(id1, 1L, "10:00"));
        assertFalse(log.markSent(id2, 1L, "10:00"));
        assertEquals(ChatLog.Status.SENDING, e2.status());
        assertTrue(log.markDelivered(1L, "10:01"));
        assertEquals(ChatLog.Status.DELIVERED, e1.status());
    }

    @Test public void boundedAtTwoHundredEntriesAndEvictsOldest() {
        ChatLog log = new ChatLog();
        long firstId = log.reserveLocalId();
        log.addSending(firstId, "evict-me", "10:00");
        assertTrue(log.markSent(firstId, 1L, "10:00"));
        for (int i = 0; i < 205; i++) {
            log.addIncoming("msg " + i, "10:01");
        }
        assertEquals(ChatLog.MAX_ENTRIES, log.size());
        assertEquals("msg 5", log.get(0).text);
        assertEquals("msg 204", log.get(log.size() - 1).text);
        assertFalse(log.markDelivered(1L, "10:02"));
    }

    @Test public void clearRemovesAllEntries() {
        ChatLog log = new ChatLog();
        long id = log.reserveLocalId();
        log.addSending(id, "one", "10:00");
        log.addIncoming("two", "10:01");
        log.clear();
        assertEquals(0, log.size());
        assertFalse(log.markSent(id, 1L, "10:01"));
    }
}
