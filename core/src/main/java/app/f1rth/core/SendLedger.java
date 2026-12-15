package app.f1rth.core;

/**
 * Atomic per-session ledger for outgoing sends: queued -> writing -> unconfirmed -> acknowledged.
 * Enforces the in-flight cap independently of visible chat history eviction and produces exact
 * teardown summaries when a connection ends mid-flight.
 */
public final class SendLedger {
    public interface Enqueuer { boolean enqueue(); }

    public final class WriteLease {
        private boolean finished;

        private WriteLease() { }

        /** Transition this active write from writing -> unconfirmed once wire send succeeds. */
        public void complete() {
            synchronized (SendLedger.this) {
                if (finished) throw new IllegalStateException("WriteLease already completed");
                finished = true;
                writing--;
                unconfirmed++;
            }
        }
    }

    private final int maxInFlight;
    private int queued;
    private int writing;
    private int unconfirmed;
    private boolean closed;

    public static final class Snapshot {
        public final int queued;
        public final int writing;
        public final int unconfirmed;

        Snapshot(int queued, int writing, int unconfirmed) {
            this.queued = queued;
            this.writing = writing;
            this.unconfirmed = unconfirmed;
        }

        public String teardownNote() {
            StringBuilder out = new StringBuilder();
            if (queued > 0) {
                out.append(' ').append(queued)
                        .append(queued == 1 ? " queued message was not sent." : " queued messages were not sent.");
            }
            if (writing > 0) {
                out.append(' ').append(writing)
                        .append(writing == 1 ? " message was interrupted mid-send (outcome unknown)."
                                : " messages were interrupted mid-send (outcome unknown).");
            }
            if (unconfirmed > 0) {
                out.append(' ').append(unconfirmed)
                        .append(unconfirmed == 1 ? " sent message had unconfirmed delivery."
                                : " sent messages had unconfirmed delivery.");
            }
            return out.toString();
        }
    }

    public SendLedger(int maxInFlight) {
        if (maxInFlight <= 0) throw new IllegalArgumentException("maxInFlight must be positive");
        this.maxInFlight = maxInFlight;
    }

    /**
     * Atomically check capacity, invoke {@code enqueuer}, and record the queued send.
     * Teardown cannot observe a rejected reservation because enqueue runs under the ledger lock.
     */
    public synchronized boolean reserveAndEnqueue(Enqueuer enqueuer) {
        if (closed || queued + writing + unconfirmed >= maxInFlight) return false;
        if (!enqueuer.enqueue()) return false;
        queued++;
        return true;
    }

    /** Transition queued -> writing. Returns null if teardown already closed the ledger. */
    public synchronized WriteLease beginWrite() {
        if (closed || queued <= 0) return null;
        queued--;
        writing++;
        return new WriteLease();
    }

    /** Must be invoked only after {@link WriteLease#complete()} (ordered by {@link ReceiptOrder}). */
    public synchronized void acknowledged() {
        if (unconfirmed <= 0) throw new IllegalStateException("No unconfirmed send to acknowledge");
        unconfirmed--;
    }

    public synchronized int inFlight() {
        return queued + writing + unconfirmed;
    }

    public synchronized Snapshot closeAndSnapshot() {
        closed = true;
        return new Snapshot(queued, writing, unconfirmed);
    }
}
