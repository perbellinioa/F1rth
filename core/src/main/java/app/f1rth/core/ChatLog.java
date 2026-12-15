package app.f1rth.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Bounded in-memory message log for one live conversation. Never persisted.
 * Main-thread confined; callers must not access concurrently.
 * Delivery ordering relative to Sent is guaranteed upstream by {@link ReceiptOrder}.
 */
public final class ChatLog {
    public static final int MAX_ENTRIES = 200;

    public enum Status { RECEIVED, SENDING, SENT, DELIVERED }

    public static final class Entry {
        public final long localId;
        public final boolean mine;
        public final String text;
        private long wireId;
        private Status status;
        private String timestamp;

        Entry(long localId, long wireId, boolean mine, String text, Status status, String timestamp) {
            this.localId = localId;
            this.wireId = wireId;
            this.mine = mine;
            this.text = text;
            this.status = status;
            this.timestamp = timestamp;
        }

        public long wireId() { return wireId; }
        public Status status() { return status; }
        public String timestamp() { return timestamp; }

        public String receiptLabel() {
            switch (status) {
                case SENDING: return "Sending…";
                case SENT: return "Sent · " + timestamp;
                case DELIVERED: return "Delivered · " + timestamp;
                default: return timestamp;
            }
        }
    }

    private final List<Entry> entries = new ArrayList<>();
    private final Map<Long, Entry> byLocalId = new HashMap<>();
    private final Map<Long, Entry> byWireId = new HashMap<>();
    private long nextLocalId = 1;

    public int size() { return entries.size(); }

    public Entry get(int index) { return entries.get(index); }

    public int indexOfLocalId(long localId) {
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).localId == localId) return i;
        }
        return -1;
    }

    /** Reserve a unique local message identity without mutating visible history. */
    public long reserveLocalId() { return nextLocalId++; }

    /** Append an outgoing message only after the session has accepted ownership of the send. */
    public Entry addSending(long localId, String text, String timestamp) {
        if (localId <= 0 || byLocalId.containsKey(localId)) {
            throw new IllegalArgumentException("Duplicate or invalid local message ID");
        }
        Entry entry = new Entry(localId, 0L, true, text, Status.SENDING, timestamp);
        append(entry);
        return entry;
    }

    /**
     * Transition an existing SENDING entry identified by localId to SENT with its wireId.
     * Never matches by text and never resurrects an evicted entry or overwrites a wireId.
     */
    public boolean markSent(long localId, long wireId, String timestamp) {
        if (localId <= 0 || wireId <= 0 || byWireId.containsKey(wireId)) return false;
        Entry entry = byLocalId.get(localId);
        if (entry == null || !entry.mine || entry.status != Status.SENDING) return false;
        entry.wireId = wireId;
        entry.status = Status.SENT;
        entry.timestamp = timestamp;
        byWireId.put(wireId, entry);
        return true;
    }

    /** Append an already-sent outgoing entry (used by direct UI callback tests). */
    public Entry addSent(long wireId, String text, String timestamp) {
        if (wireId <= 0 || byWireId.containsKey(wireId)) {
            throw new IllegalArgumentException("Duplicate or invalid wire ID");
        }
        Entry entry = new Entry(nextLocalId++, wireId, true, text, Status.SENT, timestamp);
        byWireId.put(wireId, entry);
        append(entry);
        return entry;
    }

    public boolean markDelivered(long wireId, String timestamp) {
        Entry entry = byWireId.remove(wireId);
        if (entry == null || entry.status == Status.DELIVERED) return false;
        entry.status = Status.DELIVERED;
        entry.timestamp = timestamp;
        return true;
    }

    public Entry addIncoming(String text, String timestamp) {
        Entry entry = new Entry(nextLocalId++, 0L, false, text, Status.RECEIVED, timestamp);
        append(entry);
        return entry;
    }

    public void clear() {
        entries.clear();
        byLocalId.clear();
        byWireId.clear();
    }

    private void append(Entry entry) {
        entries.add(entry);
        byLocalId.put(entry.localId, entry);
        while (entries.size() > MAX_ENTRIES) {
            Entry evicted = entries.remove(0);
            byLocalId.remove(evicted.localId);
            if (evicted.wireId > 0) {
                byWireId.remove(evicted.wireId);
            }
        }
    }
}
