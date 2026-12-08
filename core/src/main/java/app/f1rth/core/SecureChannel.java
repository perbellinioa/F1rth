package app.f1rth.core;

import com.southernstorm.noise.protocol.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.Arrays;
import java.util.Locale;

/** One bounded ordered stream. v3 mandates hybrid X-Wing encryption and ML-DSA identity proof. */
public final class SecureChannel implements AutoCloseable {
    public static final String PROTOCOL = "NoisePSK_XX_25519_ChaChaPoly_SHA256";
    public static final String PROLOGUE = "F1rth/direct/v3/XWing/ML-DSA-65";
    public static final int MAX_TEXT_BYTES = 4096;
    private static final int MAX_FRAME = 8192;
    private final DataInputStream in;
    private final DataOutputStream out;
    private final CipherStatePair keys;
    private final String code, peerHandle;
    private final byte[] peerKey, peerClassicalKey;
    private final Object sendLock = new Object(), receiveLock = new Object();
    private volatile boolean closed;
    private boolean destroyed, localApproved, remoteApproved, localVerified, remoteVerified;
    private long nextSend = 1, nextReceive = 1, nextAck = 1, nextPing = 1, nextPeerPing = 1, pendingPing, lastPong;
    public static final int APPROVE = 1, TEXT = 2, ACK = 3, HELLO = 4, PING = 5, PONG = 6;

    public SecureChannel(InputStream input, OutputStream output, boolean initiator) throws Exception {
        this(input, output, initiator, null, "nearby");
    }
    public SecureChannel(InputStream input, OutputStream output, boolean initiator,
                         byte[] identityPrivateKey, String handle) throws Exception {
        in = new DataInputStream(input); out = new DataOutputStream(output);
        byte[] encoded = identityPrivateKey == null ? PqIdentity.generate() : identityPrivateKey.clone();
        HandshakeState hs = new HandshakeState(PROTOCOL,initiator ? HandshakeState.INITIATOR : HandshakeState.RESPONDER);
        CipherStatePair split = null;
        try (PqIdentity own = new PqIdentity(encoded);
             PqKem.Result kem = PqKem.exchange(initiator,this::readFrame,this::writeFrame)) {
            byte[] label = PROLOGUE.getBytes(StandardCharsets.US_ASCII);
            byte[] prologue = ByteBuffer.allocate(label.length+1+kem.transcript.length).put(label).put((byte)0).put(kem.transcript).array();
            hs.setPrologue(prologue,0,prologue.length);
            // Use the pinned library's NoisePSK extension exactly as implemented/tested upstream.
            // This is not labelled a modern XXpsk3 protocol or an audited Hearth composition.
            hs.setPreSharedKey(kem.secret,0,32); Arrays.fill(kem.secret,(byte)0);
            byte[] xPrivate=own.classicalPrivate();
            try { hs.getLocalKeyPair().setPrivateKey(xPrivate,0); } finally { Arrays.fill(xPrivate,(byte)0); }
            hs.start(); boolean firstRead=true, identityChecked=false;
            while(hs.getAction()!=HandshakeState.SPLIT) {
                if(hs.getAction()==HandshakeState.WRITE_MESSAGE) {
                    byte[] buf=new byte[MAX_FRAME];
                    try { int n=hs.writeMessage(buf,0,new byte[0],0,0); writeFrame(Arrays.copyOf(buf,n)); }
                    finally { Arrays.fill(buf,(byte)0); }
                } else if(hs.getAction()==HandshakeState.READ_MESSAGE) {
                    byte[] frame=readFrame(), plain=new byte[MAX_FRAME];
                    try {
                        if(firstRead) {
                            if(frame.length<32)throw new IOException("Truncated ephemeral key");
                            Identity.requirePublic(Arrays.copyOf(frame,32)); firstRead=false;
                        }
                        if(hs.readMessage(frame,0,frame.length,plain,0)!=0)throw new IOException("Unexpected handshake payload");
                        if(hs.getRemotePublicKey().hasPublicKey()) {
                            byte[] key=new byte[32]; hs.getRemotePublicKey().getPublicKey(key,0); Identity.requirePublic(key); identityChecked=true;
                        }
                    } finally { Arrays.fill(plain,(byte)0); }
                } else throw new IOException("Invalid handshake state");
            }
            if(!identityChecked)throw new IOException("Peer identity was not validated");
            byte[] transcript=hs.getHandshakeHash().clone();
            peerClassicalKey=new byte[32]; hs.getRemotePublicKey().getPublicKey(peerClassicalKey,0);
            split=hs.split(); keys=split;
            String localHandle=Identity.handle(handle); byte[] name=localHandle.getBytes(StandardCharsets.US_ASCII);
            byte[] localPq=own.pqPublic(), signature=own.sign(transcript,initiator,peerClassicalKey,localHandle);
            byte[] introduction=ByteBuffer.allocate(2+name.length+localPq.length+signature.length)
                    .put((byte)HELLO).put((byte)name.length).put(name).put(localPq).put(signature).array();
            if(initiator)send(introduction);
            byte[] encrypted=readFrame(), plain=new byte[encrypted.length], remotePq;
            try {
                int n=keys.getReceiver().decryptWithAd(null,encrypted,0,plain,0,encrypted.length);
                int nameLength=n>=2 ? plain[1]&255 : 0;
                if(n!=2+nameLength+PqIdentity.PUBLIC_BYTES+PqIdentity.SIGNATURE_BYTES || plain[0]!=HELLO || nameLength<1 || nameLength>24)
                    throw new IOException("Invalid mandatory PQ identity proof");
                String value=StandardCharsets.US_ASCII.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(plain,2,nameLength)).toString();
                if(!value.matches("[a-zA-Z0-9_.-]{1,24}"))throw new IOException("Invalid peer handle");
                remotePq=Arrays.copyOfRange(plain,2+nameLength,2+nameLength+PqIdentity.PUBLIC_BYTES);
                byte[] proof=Arrays.copyOfRange(plain,2+nameLength+PqIdentity.PUBLIC_BYTES,n);
                if(!PqIdentity.verify(remotePq,proof,transcript,!initiator,peerClassicalKey,own.classicalPublic(),value))
                    throw new IOException("PQ identity signature failed");
                peerHandle=value; peerKey=PqIdentity.id(peerClassicalKey,remotePq);
            } finally { Arrays.fill(plain,(byte)0); }
            if(!initiator)send(introduction); // Role-sequenced, avoiding simultaneous large GATT bursts.
            java.security.MessageDigest fingerprint=java.security.MessageDigest.getInstance("SHA-256");
            fingerprint.update("F1rth/PQ-code/v3".getBytes(StandardCharsets.US_ASCII)); fingerprint.update(transcript);
            fingerprint.update(initiator ? localPq : remotePq); fingerprint.update(initiator ? remotePq : localPq);
            byte[] hash=fingerprint.digest(); StringBuilder display=new StringBuilder();
            for(int i=0;i<16;i++) { if(i>0 && i%2==0)display.append(' '); display.append(String.format(Locale.ROOT,"%02X",hash[i]&255)); }
            code=display.toString();
        } catch(Exception e) { if(split!=null)split.destroy(); throw e; }
        finally { hs.destroy(); Arrays.fill(encoded,(byte)0); }
    }
    public String verificationCode() { return code; }
    public String peerHandle() { return peerHandle; }
    public byte[] peerIdentity() { return peerKey.clone(); }
    public byte[] peerClassicalIdentity() { return peerClassicalKey.clone(); }
    public synchronized boolean isReady() { return !closed && localApproved && remoteApproved; }
    private void requireOpen() throws IOException { if(closed)throw new IOException("Channel is closed"); }
    private void fail() { closed=true; }
    /** Both peers claimed verification; remote claims alone never grant local trust. */
    public synchronized boolean isVerified() { return isReady() && localVerified && remoteVerified; }
    public void approve() throws Exception { approve(true); }
    public void approve(boolean identityVerified) throws Exception {
        synchronized(sendLock) {
            synchronized(this) {
                requireOpen(); if(localApproved)throw new IOException("Already approved");
                // Record the user's decision before writing so a fast peer cannot race its reply.
                // Outgoing text still serializes behind this approval; a failed write closes the channel.
                localVerified=identityVerified; localApproved=true;
            }
            send(new byte[]{APPROVE,(byte)(identityVerified?1:0)});
        }
    }
    public long sendText(String text) throws Exception {
        byte[] body=text.getBytes(StandardCharsets.UTF_8);
        try {
            if(body.length==0 || body.length>MAX_TEXT_BYTES || text.trim().isEmpty())throw new IOException("Message must be 1–4096 UTF-8 bytes");
            synchronized(sendLock) {
                long id;
                synchronized(this) { requireOpen(); if(!isReady() || nextSend<=0)throw new IOException("Both people must consent first"); id=nextSend++; }
                send(ByteBuffer.allocate(9+body.length).put((byte)TEXT).putLong(id).put(body).array()); return id;
            }
        } finally { Arrays.fill(body,(byte)0); }
    }
    public void acknowledge(long id) throws Exception {
        synchronized(sendLock) {
            synchronized(this) { requireOpen(); if(!isReady() || id<=0 || id>=nextReceive)throw new IOException("Invalid acknowledgment"); }
            send(ByteBuffer.allocate(9).put((byte)ACK).putLong(id).array());
        }
    }
    public long ping() throws Exception {
        synchronized(sendLock) {
            long id;
            synchronized(this) { requireOpen(); if(!isReady() || pendingPing!=0 || nextPing<=0)throw new IOException("Invalid heartbeat state"); id=nextPing++; pendingPing=id; }
            send(ByteBuffer.allocate(9).put((byte)PING).putLong(id).array()); return id;
        }
    }
    public void pong(long id) throws Exception {
        synchronized(sendLock) {
            synchronized(this) { requireOpen(); if(!isReady() || id<=0 || id!=lastPong+1 || id>=nextPeerPing)throw new IOException("Invalid heartbeat response"); lastPong=id; }
            send(ByteBuffer.allocate(9).put((byte)PONG).putLong(id).array());
        }
    }
    private void send(byte[] plain) throws Exception {
        synchronized(sendLock) {
            byte[] encrypted=new byte[plain.length+16];
            try { requireOpen(); int n=keys.getSender().encryptWithAd(null,plain,0,encrypted,0,plain.length); writeFrame(Arrays.copyOf(encrypted,n)); }
            catch(Exception error) { fail(); throw error; }
            finally { Arrays.fill(plain,(byte)0); }
        }
    }
    public Event receive() throws Exception {
        synchronized(receiveLock) { requireOpen(); return receiveRecord(); }
    }
    private Event receiveRecord() throws Exception {
        byte[] plain=null;
        try {
            byte[] encrypted=readFrame(); plain=new byte[encrypted.length];
            requireOpen(); int n = keys.getReceiver().decryptWithAd(null, encrypted, 0, plain, 0, encrypted.length);
            synchronized (this) {
                requireOpen();
                if (n == 2 && plain[0] == APPROVE && (plain[1] == 0 || plain[1] == 1) && !remoteApproved) {
                    remoteVerified = plain[1] == 1; remoteApproved = true; return new Event(APPROVE, 0, "");
                }
                if (!isReady() || n < 9) throw new IOException("Unapproved or invalid message");
                ByteBuffer b = ByteBuffer.wrap(plain, 0, n);
                int type = b.get(); long id = b.getLong();
                if (type == PING && n == 9 && id > 0 && id == nextPeerPing) { nextPeerPing++; return new Event(PING,id,""); }
                if (type == PONG && n == 9 && id > 0 && id == pendingPing) { pendingPing=0; return new Event(PONG,id,""); }
                if (type == ACK && n == 9 && id > 0 && id == nextAck && id < nextSend) { nextAck++; return new Event(ACK, id, ""); }
                if (type != TEXT || id != nextReceive || n <= 9 || n > MAX_TEXT_BYTES + 9)
                    throw new IOException("Invalid message sequence or length");
                String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(b).toString();
                if (text.trim().isEmpty()) throw new IOException("Empty message");
                nextReceive++; return new Event(TEXT, id, text);
            }
        } catch(Exception error) { fail(); throw error; }
        finally { if(plain!=null)Arrays.fill(plain, (byte) 0); }
    }
    private byte[] readFrame() throws IOException {
        int n = in.readInt();
        if (n <= 0 || n > MAX_FRAME) throw new IOException("Invalid frame length");
        byte[] data = new byte[n]; in.readFully(data); return data;
    }
    private void writeFrame(byte[] data) throws IOException { out.writeInt(data.length); out.write(data); out.flush(); }
    /** Close the transport and stop I/O tasks before destroying keys. */
    @Override public void close() {
        closed=true;
        synchronized(sendLock) { synchronized(receiveLock) {
            if(!destroyed) { keys.destroy(); Arrays.fill(peerKey,(byte)0); Arrays.fill(peerClassicalKey,(byte)0); destroyed=true; }
        } }
    }
    public static final class Event {
        public final int type; public final long id; public final String text;
        Event(int type, long id, String text) { this.type = type; this.id = id; this.text = text; }
    }
}
