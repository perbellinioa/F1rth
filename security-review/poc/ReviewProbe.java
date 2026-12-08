import house.hearth.core.SecureChannel;
import com.southernstorm.noise.protocol.HandshakeState;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.*;

/** Independent review harness: no production changes, no non-loopback traffic. */
public final class ReviewProbe {
    interface Attempt { void run() throws Exception; }
    static int checks;
    static void check(boolean value, String label) {
        if (!value) throw new AssertionError(label);
        checks++; System.out.println("PASS " + label);
    }
    static void rejects(Attempt a, String label) throws Exception {
        try { a.run(); } catch (Exception expected) {
            if (expected instanceof SocketTimeoutException) throw new AssertionError("Timeout is not validation: " + label);
            check(true, label); return;
        }
        throw new AssertionError("Accepted invalid input: " + label);
    }
    static final class Capture extends OutputStream {
        final OutputStream target; final ByteArrayOutputStream data = new ByteArrayOutputStream();
        boolean hold;
        Capture(OutputStream target) { this.target = target; }
        public synchronized void write(int b) throws IOException { data.write(b); if (!hold) target.write(b); }
        public synchronized void write(byte[] b, int o, int n) throws IOException { data.write(b,o,n); if (!hold) target.write(b,o,n); }
        public void flush() throws IOException { target.flush(); }
        void raw(byte[] b) throws IOException { target.write(b); target.flush(); }
    }
    static final class Pair implements AutoCloseable {
        final Socket aSocket, bSocket; final Capture aWire; final SecureChannel a, b;
        Pair() throws Exception {
            try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
                aSocket = new Socket(InetAddress.getLoopbackAddress(),server.getLocalPort()); bSocket = server.accept();
            }
            aSocket.setSoTimeout(3000); bSocket.setSoTimeout(3000);
            aWire = new Capture(aSocket.getOutputStream());
            ExecutorService worker = Executors.newSingleThreadExecutor();
            try {
                Future<SecureChannel> bFuture = worker.submit(() -> new SecureChannel(bSocket.getInputStream(), bSocket.getOutputStream(), false));
                a = new SecureChannel(aSocket.getInputStream(), aWire, true); b = bFuture.get(5,TimeUnit.SECONDS);
            } finally { worker.shutdownNow(); }
        }
        void verified() throws Exception { a.approve(); b.receive(); b.approve(); a.receive(); aWire.data.reset(); }
        public void close() throws Exception { aSocket.close(); bSocket.close(); a.close(); b.close(); }
    }
    static void authenticatedRaw(SecureChannel peer, byte[] record) throws Exception {
        Method m = SecureChannel.class.getDeclaredMethod("send",byte[].class); m.setAccessible(true); m.invoke(peer,(Object)record);
    }
    static byte[] record(int type, long id, byte[] data) {
        return ByteBuffer.allocate(9+data.length).put((byte)type).putLong(id).put(data).array();
    }
    static void malformedRecord(byte[] record, String label) throws Exception {
        try (Pair p = new Pair()) { p.verified(); authenticatedRaw(p.a,record); rejects(p.b::receive,label); }
    }
    static void handshakePayload() throws Exception {
        try (ServerSocket server = new ServerSocket(0,1,InetAddress.getLoopbackAddress());
             Socket attacker = new Socket(InetAddress.getLoopbackAddress(),server.getLocalPort()); Socket victim = server.accept()) {
            victim.setSoTimeout(3000);
            HandshakeState h = new HandshakeState(SecureChannel.PROTOCOL,HandshakeState.INITIATOR);
            try {
                byte[] prologue = "Hearth/direct/v1".getBytes(StandardCharsets.US_ASCII);
                h.setPrologue(prologue,0,prologue.length); h.getLocalKeyPair().generateKeyPair(); h.start();
                byte[] frame = new byte[1024]; byte[] payload = "not an empty handshake payload".getBytes(StandardCharsets.UTF_8);
                int n = h.writeMessage(frame,0,payload,0,payload.length);
                DataOutputStream out = new DataOutputStream(attacker.getOutputStream()); out.writeInt(n); out.write(frame,0,n); out.flush();
                rejects(() -> new SecureChannel(victim.getInputStream(),victim.getOutputStream(),false),"nonempty handshake payload rejected");
            } finally { h.destroy(); }
        }
    }
    public static void main(String[] args) throws Exception {
        try (Pair p = new Pair()) {
            rejects(() -> p.a.sendText("early"),"zero approvals cannot send");
            p.a.approve(); p.b.receive();
            rejects(() -> p.a.sendText("early"),"only local approval cannot send");
            rejects(() -> p.b.sendText("early"),"only remote approval cannot send");
            authenticatedRaw(p.a,record(2,1,new byte[]{'x'}));
            rejects(p.b::receive,"authenticated peer cannot send text before local approval");
        }
        try (Pair p = new Pair(); Pair q = new Pair()) {
            p.verified(); q.verified(); p.aWire.hold=true; p.a.sendText("cross-session secret");
            q.aWire.raw(p.aWire.data.toByteArray()); rejects(q.b::receive,"ciphertext cannot cross sessions");
            p.aSocket.getOutputStream().flush();
            p.bSocket.getOutputStream().write(p.aWire.data.toByteArray()); p.bSocket.getOutputStream().flush();
            rejects(p.a::receive,"ciphertext cannot reflect into opposite direction");
        }
        malformedRecord(new byte[]{1},"duplicate encrypted approval rejected");
        malformedRecord(record(2,2,new byte[]{'x'}),"skipped message ID rejected");
        malformedRecord(record(2,0,new byte[]{'x'}),"zero message ID rejected");
        malformedRecord(record(2,-1,new byte[]{'x'}),"negative message ID rejected");
        malformedRecord(record(2,1,new byte[]{(byte)0xc0,(byte)0xaf}),"overlong UTF-8 rejected");
        malformedRecord(record(2,1,new byte[]{(byte)0xed,(byte)0xa0,(byte)0x80}),"UTF-8 surrogate rejected");
        malformedRecord(record(2,1,new byte[]{(byte)0xf4,(byte)0x90,(byte)0x80,(byte)0x80}),"out-of-range Unicode rejected");
        malformedRecord(record(2,1,new byte[4097]),"authenticated oversized text rejected");
        malformedRecord(record(3,1,new byte[0]),"ACK for unsent message rejected");
        malformedRecord(new byte[]{127},"unknown record rejected");
        for (int len : new int[]{Integer.MIN_VALUE,-1,0,8193,Integer.MAX_VALUE}) {
            try (Pair p = new Pair()) {
                p.aWire.raw(ByteBuffer.allocate(4).putInt(len).array());
                rejects(p.b::receive,"invalid length " + len + " rejected without payload");
            }
        }
        for (int bit = 0; bit < 48; bit++) {
            try (Pair p = new Pair()) {
                p.verified(); p.aWire.hold=true; p.a.sendText("targeted bit-flip probe");
                byte[] frame=p.aWire.data.toByteArray(); int pos=4+(bit/8)%(frame.length-4); frame[pos]^=1<<(bit%8);
                p.aWire.raw(frame); rejects(p.b::receive,"fresh ciphertext bit flip " + bit + " rejected");
            }
        }
        Random random = new Random(0x484541525448L); // deterministic test data, NOT production crypto RNG.
        for (int i=0;i<64;i++) {
            try (Pair p = new Pair()) {
                int len=1+random.nextInt(8192); byte[] bytes=new byte[len]; random.nextBytes(bytes);
                p.aWire.raw(ByteBuffer.allocate(4).putInt(len).array()); p.aWire.raw(bytes);
                rejects(p.b::receive,"random unauthenticated record " + i + " rejected");
            }
        }
        Set<String> codes=new HashSet<>();
        for (int i=0;i<32;i++) try (Pair p=new Pair()) {
            if (!p.a.verificationCode().equals(p.b.verificationCode()) || !codes.add(p.a.verificationCode())) throw new AssertionError("fingerprint equality/freshness");
        }
        check(codes.size()==32,"32 fresh sessions: matching peer fingerprints, no duplicate across sessions");
        try (Pair p=new Pair()) {
            p.verified(); ExecutorService e=Executors.newFixedThreadPool(4); int n=200;
            try {
                Future<?> ar=e.submit(() -> { try { for(int i=1;i<=n;i++) if(!p.a.receive().text.equals("B"+i)) throw new AssertionError("A order"); } catch(Exception x){throw new RuntimeException(x);} });
                Future<?> br=e.submit(() -> { try { for(int i=1;i<=n;i++) if(!p.b.receive().text.equals("A"+i)) throw new AssertionError("B order"); } catch(Exception x){throw new RuntimeException(x);} });
                Future<?> as=e.submit(() -> { try { for(int i=1;i<=n;i++) p.a.sendText("A"+i); } catch(Exception x){throw new RuntimeException(x);} });
                Future<?> bs=e.submit(() -> { try { for(int i=1;i<=n;i++) p.b.sendText("B"+i); } catch(Exception x){throw new RuntimeException(x);} });
                for(Future<?> f:List.of(ar,br,as,bs)) f.get(15,TimeUnit.SECONDS);
                check(true,"200 simultaneous messages in each direction: intact and ordered");
            } finally { e.shutdownNow(); }
        }
        handshakePayload();
        System.out.println("SUMMARY " + checks + " review checks passed");
    }
}
