package app.f1rth;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.os.Handler;
import android.os.SystemClock;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Bounded, acknowledged BLE GATT byte-stream adapter with explicit DATA(0) / CLOSE(1) framing.
 * Decoupled from BluetoothGatt/BluetoothGattServer via {@link Transport} so stream buffering,
 * fragmentation, backpressure, and close signaling are isolated from BLE discovery/connection state.
 */
final class GattPipe implements AutoCloseable {
    static final int RING_CAPACITY = 16384;
    private static final int MAX_CHUNK_PAYLOAD = 180;
    private static final long HANDSHAKE_IDLE_TIMEOUT_MS = 15000;
    private static final long WRITE_TIMEOUT_SECONDS = 10;

    interface Transport {
        boolean isActive(GattPipe pipe);
        boolean sendChunk(GattPipe pipe, byte[] chunk);
        void onClosed(GattPipe pipe);
        void closeTransport(GattPipe pipe);
    }

    final BluetoothDevice device;
    final boolean initiator;
    volatile int mtu = 23;
    final AtomicBoolean ended = new AtomicBoolean();

    private final Handler main;
    private final Transport transport;
    private final Object writeLock = new Object();
    private final byte[] queue = new byte[RING_CAPACITY];
    private int head;
    private int length;
    private long handshakeDataAt;
    private boolean handshakeReading;
    private CompletableFuture<Void> pending;
    private int inflightGattOps;
    private boolean awaitingCloseAck;
    private final Runnable closeTransportTask = new Runnable() {
        @Override public void run() {
            awaitingCloseAck = false;
            transport.closeTransport(GattPipe.this);
        }
    };

    GattPipe(BluetoothDevice device, boolean initiator, Handler main, Transport transport) {
        this.device = device;
        this.initiator = initiator;
        this.main = main;
        this.transport = transport;
    }

    String address() { return device.getAddress(); }

    synchronized void handshakeReading(boolean enabled) {
        handshakeReading = enabled;
        handshakeDataAt = SystemClock.elapsedRealtime();
        notifyAll();
    }

    synchronized boolean offer(byte[] bytes) {
        if (ended.get() || bytes == null || bytes.length == 0 || bytes.length > 512) return false;
        // GATT connection lifetime can be shared with metadata probes. Explicit CLOSE ends
        // this logical stream even when Android retains the underlying physical BLE link.
        if (bytes.length == 1 && bytes[0] == 1) {
            close(false);
            return true;
        }
        if (bytes[0] != 0 || bytes.length < 2 || bytes.length - 1 > queue.length - length) return false;
        for (int i = 1; i < bytes.length; i++) {
            queue[(head + length) % queue.length] = bytes[i];
            length++;
        }
        handshakeDataAt = SystemClock.elapsedRealtime();
        notifyAll();
        return true;
    }

    final InputStream input = new InputStream() {
        @Override public int read() throws IOException {
            byte[] b = new byte[1];
            return read(b, 0, 1) < 0 ? -1 : b[0] & 255;
        }

        @Override public int read(byte[] b, int off, int count) throws IOException {
            Objects.checkFromIndexSize(off, count, b.length);
            if (count == 0) return 0;
            synchronized (GattPipe.this) {
                while (length == 0 && !ended.get()) {
                    try {
                        if (handshakeReading) {
                            long remaining = HANDSHAKE_IDLE_TIMEOUT_MS - (SystemClock.elapsedRealtime() - handshakeDataAt);
                            if (remaining <= 0) throw new IOException("Handshake peer stopped sending data");
                            GattPipe.this.wait(remaining);
                        } else {
                            GattPipe.this.wait();
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new InterruptedIOException();
                    }
                }
                if (ended.get()) return -1;
                int n = Math.min(count, length);
                for (int i = 0; i < n; i++) {
                    b[off + i] = queue[head];
                    queue[head] = 0;
                    head = (head + 1) % queue.length;
                }
                length -= n;
                return n;
            }
        }
    };

    final OutputStream output = new OutputStream() {
        @Override public void write(int value) throws IOException {
            write(new byte[]{(byte) value}, 0, 1);
        }

        @Override public void write(byte[] bytes, int off, int count) throws IOException {
            Objects.checkFromIndexSize(off, count, bytes.length);
            if (count == 0) return;
            // Serialize whole multi-fragment writes so concurrent callers cannot interleave chunks.
            synchronized (writeLock) {
                for (int sent = 0; sent < count; ) {
                    int n = Math.min(Math.min(Math.max(23, mtu) - 4, MAX_CHUNK_PAYLOAD), count - sent);
                    byte[] chunk = new byte[n + 1];
                    System.arraycopy(bytes, off + sent, chunk, 1, n); // Leading 0 = DATA; singleton {1} = CLOSE.
                    CompletableFuture<Void> task = new CompletableFuture<>();
                    synchronized (GattPipe.this) {
                        if (ended.get() || pending != null) throw new IOException("Bluetooth stream is closed or busy");
                        pending = task;
                    }
                    main.post(() -> {
                        if (ended.get()) {
                            task.completeExceptionally(new IOException("Bluetooth disconnected"));
                            return;
                        }
                        try {
                            synchronized (GattPipe.this) { inflightGattOps++; }
                            if (!transport.sendChunk(GattPipe.this, chunk)) {
                                synchronized (GattPipe.this) { if (inflightGattOps > 0) inflightGattOps--; }
                                task.completeExceptionally(new IOException("Bluetooth write failed"));
                            }
                        } catch (SecurityException | IllegalStateException e) {
                            synchronized (GattPipe.this) { if (inflightGattOps > 0) inflightGattOps--; }
                            task.completeExceptionally(e);
                        }
                    });
                    try {
                        task.get(WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                        synchronized (GattPipe.this) {
                            if (handshakeReading) handshakeDataAt = SystemClock.elapsedRealtime();
                        }
                    } catch (InterruptedException e) {
                        // Acknowledgment state is now ambiguous; close the pipe so no late callback can mis-ack a later write.
                        close();
                        Thread.currentThread().interrupt();
                        throw new InterruptedIOException();
                    } catch (ExecutionException | TimeoutException e) {
                        close();
                        throw new IOException("Bluetooth write timed out or failed", e);
                    } finally {
                        synchronized (GattPipe.this) {
                            if (pending == task) pending = null;
                        }
                    }
                    sent += n;
                }
            }
        }
    };

    void sent(int status) {
        CompletableFuture<Void> currentPending;
        boolean finishClose;
        synchronized (this) {
            if (inflightGattOps > 0) inflightGattOps--;
            currentPending = pending;
            finishClose = awaitingCloseAck && inflightGattOps == 0;
            if (finishClose) awaitingCloseAck = false;
        }
        if (currentPending != null) {
            if (status == BluetoothGatt.GATT_SUCCESS) currentPending.complete(null);
            else currentPending.completeExceptionally(new IOException("Bluetooth transmission failed"));
        }
        if (finishClose) {
            main.removeCallbacks(closeTransportTask);
            main.post(closeTransportTask);
        }
    }

    /** Test seam for injecting a pending completion future without real BLE hardware. */
    synchronized void setPendingForTest(CompletableFuture<Void> future) { pending = future; }

    /** Test seam for deterministic handshake idle-timeout tests. */
    synchronized void setHandshakeDataAtForTest(long elapsedRealtimeMs) { handshakeDataAt = elapsedRealtimeMs; }

    /** Synchronous best-effort CLOSE before hard transport shutdown (e.g. Service.onDestroy). */
    void sendImmediateCloseBestEffort() {
        try { transport.sendChunk(this, new byte[]{1}); }
        catch (SecurityException | IllegalStateException ignored) { }
    }

    @Override public void close() { close(true); }

    private void close(boolean informPeer) {
        if (!ended.compareAndSet(false, true)) return;
        synchronized (this) {
            Arrays.fill(queue, (byte) 0);
            length = 0;
            if (pending != null) pending.completeExceptionally(new IOException("Bluetooth disconnected"));
            notifyAll();
        }
        main.post(() -> transport.onClosed(this));
        if (informPeer) main.post(() -> closeSignal(0));
        else main.postDelayed(closeTransportTask, 200);
    }

    private void closeSignal(int attempt) {
        if (!transport.isActive(this)) return;
        boolean queued = false;
        synchronized (this) {
            inflightGattOps++;
            awaitingCloseAck = true;
        }
        try {
            queued = transport.sendChunk(this, new byte[]{1});
        } catch (SecurityException | IllegalStateException ignored) { }
        if (queued) {
            boolean alreadyDone;
            synchronized (this) {
                alreadyDone = !awaitingCloseAck || inflightGattOps == 0;
                if (alreadyDone) awaitingCloseAck = false;
            }
            main.removeCallbacks(closeTransportTask);
            if (alreadyDone) main.post(closeTransportTask);
            else main.postDelayed(closeTransportTask, 400);
        } else {
            synchronized (this) {
                if (inflightGattOps > 0) inflightGattOps--;
                awaitingCloseAck = false;
            }
            if (attempt < 10 && transport.isActive(this)) {
                main.postDelayed(() -> closeSignal(attempt + 1), 100);
            } else {
                main.removeCallbacks(closeTransportTask);
                main.postDelayed(closeTransportTask, 200);
            }
        }
    }
}
