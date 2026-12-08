package app.f1rth.core;

import org.junit.Test;
import static org.junit.Assert.*;
import java.io.*;
import java.net.*;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.*;

public class SecureChannelTest {
    interface Throwing { void run() throws Exception; }
    private static void rejected(Throwing action) throws Exception {
        try { action.run(); fail("Expected rejection"); } catch (Exception expected) { /* fail closed */ }
    }
    static final class Wire extends OutputStream {
        final OutputStream target; final ByteArrayOutputStream capture = new ByteArrayOutputStream();
        boolean hold;
        volatile CountDownLatch blocked, released;
        void pause() { blocked=new CountDownLatch(1); released=new CountDownLatch(1); }
        void resume() { if(released!=null)released.countDown(); }
        private void gate() throws IOException {
            CountDownLatch waiting=released;
            if(waiting!=null) { blocked.countDown(); try { if(!waiting.await(5,TimeUnit.SECONDS))throw new IOException("Test write barrier timed out"); }
                catch(InterruptedException e) { Thread.currentThread().interrupt(); throw new InterruptedIOException(); } }
        }
        Wire(OutputStream target) { this.target = target; }
        @Override public synchronized void write(int b) throws IOException { gate(); if (!hold) target.write(b); capture.write(b); }
        @Override public synchronized void write(byte[] b, int o, int n) throws IOException { gate(); if (!hold) target.write(b, o, n); capture.write(b, o, n); }
        @Override public void flush() throws IOException { target.flush(); }
        byte[] captured() { return capture.toByteArray(); }
        void reset() { capture.reset(); }
        void inject(byte[] b) throws IOException { target.write(b); target.flush(); }
    }
    static final class Pair implements AutoCloseable {
        final Socket left, right; final Wire wire; final SecureChannel a, b;
        Pair() throws Exception { this(null, null); }
        Pair(byte[] aKey, byte[] bKey) throws Exception {
            try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
                left = new Socket(InetAddress.getLoopbackAddress(), server.getLocalPort()); right = server.accept();
            }
            left.setSoTimeout(3000); right.setSoTimeout(3000);
            wire = new Wire(left.getOutputStream());
            ExecutorService ex = Executors.newSingleThreadExecutor();
            try {
                Future<SecureChannel> future = ex.submit(() -> new SecureChannel(right.getInputStream(), right.getOutputStream(), false, bKey, "nora"));
                a = new SecureChannel(left.getInputStream(), wire, true, aKey, "willow"); b = future.get(5, TimeUnit.SECONDS);
            } finally { ex.shutdownNow(); }
        }
        void verify() throws Exception {
            a.approve(); assertEquals(SecureChannel.APPROVE, b.receive().type);
            b.approve(); assertEquals(SecureChannel.APPROVE, a.receive().type);
            assertTrue(a.isVerified()); assertTrue(b.isVerified()); wire.reset();
        }
        @Override public void close() throws Exception { left.close(); right.close(); a.close(); b.close(); }
    }
    private static void maliciousSend(SecureChannel c, byte[] plain) throws Exception {
        Method method = SecureChannel.class.getDeclaredMethod("send", byte[].class); method.setAccessible(true); method.invoke(c, (Object) plain);
    }
    @Test public void identicalTranscriptCodeAndFreshSessions() throws Exception {
        String old;
        try (Pair p = new Pair()) {
            old = p.a.verificationCode(); assertEquals(old, p.b.verificationCode());
            assertTrue(old.matches("[A-F0-9]{4}( [A-F0-9]{4}){7}"));
        }
        try (Pair p = new Pair()) { assertNotEquals(old, p.a.verificationCode()); }
    }
    @Test public void mutualConsentIsRequired() throws Exception {
        try (Pair p = new Pair()) {
            rejected(() -> p.a.sendText("not yet")); p.a.approve(); p.b.receive();
            assertFalse(p.a.isVerified()); assertFalse(p.b.isVerified());
            rejected(() -> p.a.sendText("still not")); rejected(() -> p.b.sendText("no"));
            p.b.approve(); p.a.receive(); assertTrue(p.a.isVerified()); assertTrue(p.b.isVerified());
            rejected(p.a::approve);
        }
    }
    @Test public void bidirectionalUnicodeAndReceipts() throws Exception {
        try (Pair p = new Pair()) {
            p.verify(); String text = "Hello 👋\nمرحبا · Bonjour · 日本語";
            long id = p.a.sendText(text); SecureChannel.Event e = p.b.receive();
            assertEquals(text, e.text); assertEquals(id, e.id);
            p.b.acknowledge(id); assertEquals(SecureChannel.ACK, p.a.receive().type);
            long reply = p.b.sendText("Tea in the kitchen?"); assertEquals(1L, reply);
            assertEquals("Tea in the kitchen?", p.a.receive().text);
        }
    }
    @Test public void orderedStreamHandlesManyMessages() throws Exception {
        try (Pair p = new Pair()) {
            p.verify();
            for (int i = 1; i <= 250; i++) {
                assertEquals(i, p.a.sendText("Message " + i));
                SecureChannel.Event e = p.b.receive(); assertEquals(i, e.id); assertEquals("Message " + i, e.text);
                p.b.acknowledge(e.id); assertEquals(i, p.a.receive().id);
            }
        }
    }
    @Test public void ciphertextDoesNotContainMessage() throws Exception {
        try (Pair p = new Pair()) {
            p.verify(); String secret = "The secret cupboard contains a lemon";
            p.a.sendText(secret); assertEquals(secret, p.b.receive().text);
            assertFalse(new String(p.wire.captured(), java.nio.charset.StandardCharsets.ISO_8859_1).contains(secret));
        }
    }
    @Test public void replayIsRejected() throws Exception {
        try (Pair p = new Pair()) {
            p.verify(); p.a.sendText("one"); byte[] frame = p.wire.captured(); p.b.receive();
            p.wire.inject(frame); rejected(() -> p.b.receive());
        }
    }
    @Test public void tamperingIsRejected() throws Exception {
        try (Pair p = new Pair()) {
            p.verify(); p.wire.hold = true;
            p.a.sendText("one"); byte[] frame = p.wire.captured();
            // Corrupt the FIRST delivery at the expected nonce, rather than replaying a corrupt old frame.
            frame[frame.length - 1] ^= 0x40; p.wire.inject(frame); rejected(() -> p.b.receive());
        }
    }
    @Test public void messageLimitsAndEmptyText() throws Exception {
        try (Pair p = new Pair()) {
            p.verify(); rejected(() -> p.a.sendText("")); rejected(() -> p.a.sendText(" \n\t"));
            rejected(() -> p.a.sendText("x".repeat(4097))); rejected(() -> p.a.sendText("👋".repeat(1025)));
            String max = "x".repeat(4096); p.a.sendText(max); assertEquals(max, p.b.receive().text);
        }
    }
    @Test public void authenticatedPeerCannotSkipApproval() throws Exception {
        try (Pair p = new Pair()) {
            maliciousSend(p.a, ByteBuffer.allocate(10).put((byte)2).putLong(1).put((byte)'x').array());
            rejected(() -> p.b.receive());
        }
    }
    @Test public void unknownMessageTypeRejected() throws Exception {
        try (Pair p = new Pair()) { p.verify(); maliciousSend(p.a, new byte[]{99}); rejected(() -> p.b.receive()); }
    }
    @Test public void invalidUtf8Rejected() throws Exception {
        try (Pair p = new Pair()) {
            p.verify(); maliciousSend(p.a, ByteBuffer.allocate(11).put((byte)2).putLong(1).put((byte)0xc3).put((byte)0x28).array());
            rejected(() -> p.b.receive());
        }
    }
    @Test public void wrongSequenceRejected() throws Exception {
        try (Pair p = new Pair()) {
            p.verify(); maliciousSend(p.a, ByteBuffer.allocate(10).put((byte)2).putLong(2).put((byte)'x').array());
            rejected(() -> p.b.receive());
        }
    }
    @Test public void oversizedAndNegativeFrameRejectedBeforeAllocation() throws Exception {
        for (int n : new int[]{-1, 0, 8193, Integer.MAX_VALUE}) {
            try (Pair p = new Pair()) {
                p.wire.inject(ByteBuffer.allocate(4).putInt(n).array()); rejected(() -> p.b.receive());
            }
        }
    }
    @Test public void truncationAndDisconnectRejected() throws Exception {
        try (Pair p = new Pair()) {
            p.wire.inject(new byte[]{0,0,0,20,1,2}); p.left.shutdownOutput(); rejected(() -> p.b.receive());
        }
    }
    @Test public void forgedFutureReceiptRejected() throws Exception {
        try (Pair p = new Pair()) {
            p.verify(); maliciousSend(p.a, ByteBuffer.allocate(9).put((byte)3).putLong(99).array()); rejected(() -> p.b.receive());
        }
    }
}
