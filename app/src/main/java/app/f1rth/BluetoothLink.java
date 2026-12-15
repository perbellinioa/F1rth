package app.f1rth;

import android.os.Handler;
import android.os.Looper;
import app.f1rth.core.*;
import java.util.Arrays;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Session/consent layer over the BLE byte stream. Never forwards to any other peer. */
final class BluetoothLink {
    static final class Info {
        final String code, address, handle;
        final byte[] key;
        final TrustPolicy.Status trust;
        final TrustPolicy.Contact conflict;
        final boolean autoVerified;
        volatile boolean verified;
        Info(SecureChannel channel, String address, IdentityStore store) {
            code = channel.verificationCode(); key = channel.peerIdentity(); this.address = address;
            trust = store.assess(key, address); conflict=store.conflict(key,address);
            autoVerified = trust == TrustPolicy.Status.VERIFIED; verified = autoVerified;
            String known = store.trustedName(key); handle = known != null && verified ? known : channel.peerHandle();
        }
    }
    enum SendStatus { ACCEPTED, QUEUE_FULL, NOT_READY }
    static final int MAX_IN_FLIGHT_SENDS = 32;
    interface Listener {
        void incoming(String name);
        void verifying(Info info);
        void ready(Info info);
        void trustUpdated(Info info);
        void received(String text);
        void sent(long localId, long id, String text);
        void delivered(long id);
        void ended(String reason);
    }
    private final IdentityStore store;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1);
    private volatile Session current;
    BluetoothLink(IdentityStore store, Listener listener) {
        this.store = store; this.listener = listener;
        timer.setRemoveOnCancelPolicy(true); timer.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    }
    boolean busy() { return current != null; }
    boolean pendingRequest() { Session s = current; return s != null && !s.started.get() && !s.closed.get(); }
    boolean conversationReady() { Session s=current; return s!=null && s.ready.get() && !s.closed.get(); }
    void cancelUnready() { Session s=current; if(s!=null && !s.ready.get())s.end("Nearby mode stopped. Pending conversation canceled. Messages cleared."); }
    void incoming(NearbyRadio.Pipe pipe, String name) {
        if (current != null) { pipe.close(); return; }
        Session s = new Session(pipe); current = s;
        s.deadline = timer.schedule(() -> s.end("Chat request expired."), 30, TimeUnit.SECONDS);
        post(s, () -> listener.incoming(name));
    }
    void connected(NearbyRadio.Pipe pipe) {
        if (current != null) { pipe.close(); return; }
        Session s = new Session(pipe); current = s; s.start();
    }
    boolean transportClosed(NearbyRadio.Pipe pipe) {
        Session s = current;
        if (s == null || s.pipe != pipe) return false;
        s.end("Peer left. Messages cleared."); return true;
    }
    void accept() { Session s = current; if (s != null && !s.pipe.initiator) s.start(); }
    boolean disconnect() { Session s = current; if(s==null)return false; s.end("Conversation ended. Messages cleared."); return true; }
    void destroy() { disconnect(); timer.shutdownNow(); }
    void approve(boolean verified) {
        Session s = current;
        if (s != null) s.enqueue(() -> {
            if (s.info == null || s.info.trust == TrustPolicy.Status.KEY_CHANGED) throw new IllegalStateException("Identity changed");
            s.info.verified = verified || s.info.trust == TrustPolicy.Status.VERIFIED;
            s.channel.approve(s.info.verified); s.checkReady();
        });
    }
    void rememberVerified() {
        Session s = current;
        if (s != null) s.enqueue(() -> {
            if (s.info == null || !s.channel.isReady() || s.info.trust == TrustPolicy.Status.KEY_CHANGED) throw new IllegalStateException("Cannot verify this connection");
            store.remember(s.info.key, s.info.handle, s.info.address, true); s.info.verified = true;
            post(s, () -> listener.trustUpdated(s.info));
        });
    }
    SendStatus send(long localId, String text) {
        Session s = current;
        if (s == null || !s.ready.get() || s.closed.get()) return SendStatus.NOT_READY;
        boolean accepted = s.ledger.reserveAndEnqueue(() -> s.tryEnqueue(() -> {
            SendLedger.WriteLease lease = s.ledger.beginWrite();
            if (lease == null) return;
            long id = s.channel.sendText(text);
            lease.complete();
            s.receiptOrder.sent(id, () -> post(s, () -> listener.sent(localId, id, text)));
        }));
        if (!accepted) return s.closed.get() ? SendStatus.NOT_READY : SendStatus.QUEUE_FULL;
        return SendStatus.ACCEPTED;
    }
    private void post(Session s, Runnable action) {
        if (s.uiPending.incrementAndGet() > 128) { s.uiPending.decrementAndGet(); s.end("Too much peer data. Connection closed."); return; }
        main.post(() -> { try { if (current == s && !s.closed.get()) action.run(); } finally { s.uiPending.decrementAndGet(); } });
    }
    interface Work { void run() throws Exception; }
    private final class Session {
        final NearbyRadio.Pipe pipe;
        final AtomicBoolean closed = new AtomicBoolean(), started = new AtomicBoolean(), ready = new AtomicBoolean();
        final AtomicInteger uiPending = new AtomicInteger();
        final SendLedger ledger = new SendLedger(MAX_IN_FLIGHT_SENDS);
        final ThreadPoolExecutor writer = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(32), new ThreadPoolExecutor.AbortPolicy());
        volatile SecureChannel channel;
        volatile Info info;
        volatile ScheduledFuture<?> deadline, heartbeat;
        final HeartbeatWatch liveness=new HeartbeatWatch();
        final ReceiptOrder receiptOrder=new ReceiptOrder();
        final Object readyLock=new Object();
        Session(NearbyRadio.Pipe pipe) { this.pipe = pipe; }
        void start() {
            if (!started.compareAndSet(false, true) || closed.get()) return;
            if (deadline != null) deadline.cancel(false);
            deadline = timer.schedule(() -> end("Connection or consent timed out."), 120, TimeUnit.SECONDS);
            new Thread(() -> {
                try {
                    byte[] privateKey = store.privateKey();
                    pipe.handshakeReading(true);
                    try { channel = new SecureChannel(pipe.input, pipe.output, pipe.initiator, privateKey, store.handle()); }
                    finally { pipe.handshakeReading(false); Arrays.fill(privateKey, (byte) 0); }
                    if (closed.get()) return;
                    info = new Info(channel, pipe.address(), store);
                    post(this, () -> listener.verifying(info));
                    if (info.trust == TrustPolicy.Status.VERIFIED) enqueue(() -> { channel.approve(true); checkReady(); });
                    while (!closed.get()) {
                        SecureChannel.Event event = channel.receive();
                        checkReady();
                        // Control bookkeeping never waits behind BLE output. The receipt barrier
                        // still posts Sent before Delivered, even if an ACK wins the wire race.
                        if(event.type==SecureChannel.PONG)liveness.acknowledged();
                        else if(event.type==SecureChannel.ACK) {
                            // Ledger release runs inside receiptOrder so an early ACK never beats finishWrite().
                            receiptOrder.acknowledged(event.id,() -> {
                                ledger.acknowledged();
                                post(this,() -> listener.delivered(event.id));
                            });
                        }
                        else if(event.type==SecureChannel.TEXT) {
                            post(this,() -> listener.received(event.text)); enqueue(() -> channel.acknowledge(event.id));
                        } else if(event.type==SecureChannel.PING)enqueue(() -> channel.pong(event.id));
                    }
                } catch (TrustPolicy.Full e) { end(e.getMessage()+" Messages cleared."); }
                catch (Exception e) { end("Disconnected. Peer left or the secure connection failed. Messages cleared."); }
                finally {
                    writer.shutdownNow();
                    try { if (writer.awaitTermination(5, TimeUnit.SECONDS) && channel != null) channel.close(); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                }
            }, "f1rth-handshake").start();
        }
        void checkReady() throws Exception {
            synchronized(readyLock) {
            if (!closed.get() && channel.isReady() && !ready.get()) {
                if (info.trust == TrustPolicy.Status.KEY_CHANGED) throw new IllegalStateException("Identity changed");
                // Never accept a remote verification claim as local verification.
                // For auto-verified reconnects, atomically confirm the pin wasn't forgotten mid-handshake.
                store.remember(info.key, info.handle, info.address, info.verified, info.autoVerified);
                if (ready.compareAndSet(false, true)) {
                    if (deadline != null) deadline.cancel(false); post(this, () -> listener.ready(info));
                    heartbeat = timer.scheduleAtFixedRate(this::heartbeat,15,15,TimeUnit.SECONDS);
                }
            }
            }
        }
        void heartbeat() {
            if(closed.get() || current!=this || !ready.get())return;
            long ticket=liveness.begin(); if(ticket==0)return;
            enqueue(() -> {
                channel.ping();
                liveness.arm(ticket,timer,30,TimeUnit.SECONDS,() -> end("Peer stopped responding. Messages cleared."));
            });
        }
        boolean tryEnqueue(Work work) {
            if (closed.get()) return false;
            try {
                writer.execute(() -> runWork(work));
                return true;
            } catch (RejectedExecutionException e) {
                return false;
            }
        }
        void enqueue(Work work) {
            if (!tryEnqueue(work) && !closed.get()) end("Too many queued messages. Reconnect to continue.");
        }
        private void runWork(Work work) {
            if (closed.get()) return;
            ScheduledFuture<?> timeout = null;
            try {
                timeout = timer.schedule(() -> end("Peer stopped responding. Messages cleared."), 60, TimeUnit.SECONDS);
                work.run();
            } catch (TrustPolicy.Full e) { end(e.getMessage() + " Messages cleared."); }
            catch (Exception e) { end("Secure operation failed. Messages cleared. Review local contacts if an identity changed."); }
            finally { if (timeout != null) timeout.cancel(false); }
        }
        void end(String reason) {
            if (!closed.compareAndSet(false, true)) return;
            if (deadline != null) deadline.cancel(false);
            if (heartbeat != null) heartbeat.cancel(false); liveness.close();
            String finalReason = reason + ledger.closeAndSnapshot().teardownNote();
            pipe.close(); writer.shutdownNow(); receiptOrder.clear();
            main.post(() -> { if (current == this) { current = null; listener.ended(finalReason); } });
        }
    }
}
