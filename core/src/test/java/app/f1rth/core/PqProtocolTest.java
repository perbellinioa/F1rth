package app.f1rth.core;

import org.junit.Test;
import static org.junit.Assert.*;
import org.bouncycastle.crypto.*;
import org.bouncycastle.pqc.crypto.xwing.*;
import org.bouncycastle.util.encoders.Hex;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import com.southernstorm.noise.protocol.*;

public final class PqProtocolTest {
    static final class FixedRandom extends SecureRandom {
        final byte[] bytes; int offset;
        FixedRandom(byte[] bytes) { this.bytes=bytes; }
        @Override public void nextBytes(byte[] out) { if(offset+out.length>bytes.length)throw new AssertionError("Vector randomness exhausted"); System.arraycopy(bytes,offset,out,0,out.length); offset+=out.length; }
    }
    @Test public void publishedXWingVectors() throws Exception {
        Properties vectors=new Properties();
        try(InputStream in=getClass().getResourceAsStream("/xwing-vectors.properties")) { vectors.load(in); }
        for(int i=1;i<=3;i++) {
            byte[] seed=Hex.decode(vectors.getProperty(i+".seed")), eseed=Hex.decode(vectors.getProperty(i+".eseed"));
            XWingKeyPairGenerator generator=new XWingKeyPairGenerator(); generator.init(new XWingKeyGenerationParameters(new FixedRandom(seed)));
            AsymmetricCipherKeyPair pair=generator.generateKeyPair();
            byte[] pk=((XWingPublicKeyParameters)pair.getPublic()).getEncoded(); assertArrayEquals(Hex.decode(vectors.getProperty(i+".pubEnc")),pk);
            assertArrayEquals(Hex.decode(vectors.getProperty(i+".privEnc")),((XWingPrivateKeyParameters)pair.getPrivate()).getEncoded());
            SecretWithEncapsulation result=new XWingKEMGenerator(new FixedRandom(eseed)).generateEncapsulated(new XWingPublicKeyParameters(pk));
            try {
                byte[] ct=result.getEncapsulation(), secret=result.getSecret();
                assertArrayEquals(Hex.decode(vectors.getProperty(i+".ct")),ct); assertArrayEquals(Hex.decode(vectors.getProperty(i+".ss")),secret);
                assertArrayEquals(secret,new XWingKEMExtractor(new XWingPrivateKeyParameters(seed)).extractSecret(ct));
                assertEquals(1216,pk.length); assertEquals(1120,ct.length); assertEquals(32,secret.length);
            } finally { result.destroy(); }
        }
    }
    @Test public void invalidKemInputsRejected() throws Exception {
        XWingKeyPairGenerator generator=new XWingKeyPairGenerator(); generator.init(new XWingKeyGenerationParameters(new SecureRandom()));
        byte[] pk=((XWingPublicKeyParameters)generator.generateKeyPair().getPublic()).getEncoded();
        for(byte[] bad:new byte[][]{new byte[1215],new byte[1217],new byte[1216]}) {
            try { PqKem.validatePublic(bad); fail(); } catch(Exception expected) { }
        }
        byte[] malformed=pk.clone(); malformed[0]=(byte)255; malformed[1]=(byte)255;
        try { PqKem.validatePublic(malformed); fail("Noncanonical ML-KEM key accepted"); } catch(IllegalArgumentException expected) { }
        for(byte[] bad:new byte[][]{new byte[1119],new byte[1121],new byte[1120]}) {
            try { PqKem.validateCiphertext(bad); fail(); } catch(Exception expected) { }
        }
    }
    @Test public void ciphertextTamperDoesNotRecoverOriginalSecret() throws Exception {
        XWingKeyPairGenerator generator=new XWingKeyPairGenerator(); generator.init(new XWingKeyGenerationParameters(new SecureRandom()));
        AsymmetricCipherKeyPair pair=generator.generateKeyPair();
        SecretWithEncapsulation result=new XWingKEMGenerator(new SecureRandom()).generateEncapsulated(pair.getPublic());
        try {
            byte[] ct=result.getEncapsulation(); ct[17]^=1;
            assertFalse(Arrays.equals(result.getSecret(),new XWingKEMExtractor((XWingPrivateKeyParameters)pair.getPrivate()).extractSecret(ct)));
        } finally { result.destroy(); }
    }
    @Test public void signatureBindsTranscriptRoleHandleAndBothClassicalKeys() throws Exception {
        byte[] seed=PqIdentity.generate(), transcript=new byte[32]; new SecureRandom().nextBytes(transcript);
        byte[] other=Identity.publicKey(Identity.generate());
        try(PqIdentity identity=new PqIdentity(seed)) {
            byte[] signature=identity.sign(transcript,true,other,"willow"), pub=identity.pqPublic(), x=identity.classicalPublic();
            assertTrue(PqIdentity.verify(pub,signature,transcript,true,x,other,"willow"));
            assertFalse(PqIdentity.verify(pub,signature,transcript,false,x,other,"willow"));
            assertFalse(PqIdentity.verify(pub,signature,transcript,true,x,other,"nora"));
            byte[] changed=transcript.clone(); changed[0]^=1;
            assertFalse(PqIdentity.verify(pub,signature,changed,true,x,other,"willow"));
            assertFalse(PqIdentity.verify(pub,signature,transcript,true,other,x,"willow"));
            signature[20]^=1; assertFalse(PqIdentity.verify(pub,signature,transcript,true,x,other,"willow"));
            assertFalse(PqIdentity.verify(pub,new byte[3308],transcript,true,x,other,"willow"));
        } finally { Arrays.fill(seed,(byte)0); }
    }
    @Test public void replacingPqIdentityChangesPinEvenWithSameX25519Key() throws Exception {
        byte[] a=PqIdentity.generate(), b=a.clone(); new SecureRandom().nextBytes(b); System.arraycopy(a,0,b,0,32);
        try(PqIdentity one=new PqIdentity(a); PqIdentity two=new PqIdentity(b)) {
            assertArrayEquals(one.classicalPublic(),two.classicalPublic()); assertFalse(Arrays.equals(one.id(),two.id()));
            List<TrustPolicy.Contact> contacts=Collections.singletonList(new TrustPolicy.Contact(Identity.hex(one.id()),"nora",true,Collections.singletonList("AA")));
            assertEquals(TrustPolicy.Status.KEY_CHANGED,TrustPolicy.assess(two.id(),"AA",contacts));
            assertEquals(TrustPolicy.Status.NEW,TrustPolicy.assess(two.id(),"BB",contacts));
        } finally { Arrays.fill(a,(byte)0); Arrays.fill(b,(byte)0); }
    }
    @Test public void classicalOnlyLocalIdentityCannotStart() throws Exception {
        ByteArrayOutputStream wire=new ByteArrayOutputStream();
        try { new SecureChannel(new ByteArrayInputStream(new byte[0]),wire,true,Identity.generate(),"nora"); fail(); }
        catch(IOException expected) { assertEquals(0,wire.size()); }
    }
    @Test public void kemPrefaceTamperFailsBeforeConsent() throws Exception {
        ExecutorService executor=Executors.newSingleThreadExecutor();
        try(ServerSocket listener=new ServerSocket(0,1,InetAddress.getLoopbackAddress());
            Socket a=new Socket(InetAddress.getLoopbackAddress(),listener.getLocalPort()); Socket b=listener.accept()) {
            a.setSoTimeout(5000); b.setSoTimeout(5000);
            Future<?> peer=executor.submit(() -> {
                OutputStream tamper=new FilterOutputStream(b.getOutputStream()) {
                    @Override public void write(byte[] bytes,int off,int len) throws IOException {
                        byte[] copy=Arrays.copyOfRange(bytes,off,off+len);
                        byte[] tag="F1rth/v3/XWing/answer\0".getBytes(StandardCharsets.US_ASCII);
                        if(copy.length==tag.length+1120 && Arrays.equals(tag,Arrays.copyOf(copy,tag.length)))copy[tag.length+10]^=1;
                        out.write(copy);
                    }
                };
                try { new SecureChannel(b.getInputStream(),tamper,false); throw new AssertionError("Tampered PSK accepted"); }
                catch(Exception expected) { return null; } finally { b.close(); }
            });
            try { new SecureChannel(a.getInputStream(),a.getOutputStream(),true); fail("Tampered KEM reached ready state"); } catch(Exception expected) { }
            peer.get(10,TimeUnit.SECONDS);
        } finally { executor.shutdownNow(); }
    }
    private static byte[] read(DataInputStream in) throws IOException { int n=in.readInt(); if(n<1 || n>8192)throw new IOException(); byte[] b=new byte[n]; in.readFully(b); return b; }
    private static void write(DataOutputStream out,byte[] frame) throws IOException { out.writeInt(frame.length); out.write(frame); out.flush(); }
    @Test public void validEncryptedButForgedPqHelloIsRejected() throws Exception {
        ExecutorService executor=Executors.newSingleThreadExecutor();
        try(ServerSocket listener=new ServerSocket(0,1,InetAddress.getLoopbackAddress());
            Socket a=new Socket(InetAddress.getLoopbackAddress(),listener.getLocalPort()); Socket b=listener.accept()) {
            a.setSoTimeout(5000); b.setSoTimeout(5000);
            Future<?> peer=executor.submit(() -> {
                DataInputStream in=new DataInputStream(b.getInputStream()); DataOutputStream out=new DataOutputStream(b.getOutputStream());
                byte[] privateKey=PqIdentity.generate(); HandshakeState hs=new HandshakeState(SecureChannel.PROTOCOL,HandshakeState.RESPONDER);
                CipherStatePair keys=null;
                try(PqIdentity own=new PqIdentity(privateKey); PqKem.Result kem=PqKem.exchange(false,()->read(in),frame->write(out,frame))) {
                    byte[] domain=SecureChannel.PROLOGUE.getBytes(StandardCharsets.US_ASCII);
                    byte[] prologue=ByteBuffer.allocate(domain.length+1+32).put(domain).put((byte)0).put(kem.transcript).array();
                    hs.setPrologue(prologue,0,prologue.length); hs.setPreSharedKey(kem.secret,0,32);
                    byte[] x=own.classicalPrivate(); try { hs.getLocalKeyPair().setPrivateKey(x,0); } finally { Arrays.fill(x,(byte)0); }
                    hs.start();
                    while(hs.getAction()!=HandshakeState.SPLIT) {
                        if(hs.getAction()==HandshakeState.READ_MESSAGE) { byte[] frame=read(in); hs.readMessage(frame,0,frame.length,new byte[8192],0); }
                        else { byte[] frame=new byte[8192]; int n=hs.writeMessage(frame,0,new byte[0],0,0); write(out,Arrays.copyOf(frame,n)); }
                    }
                    keys=hs.split();
                    byte[] remote=read(in); keys.getReceiver().decryptWithAd(null,remote,0,new byte[8192],0,remote.length);
                    byte[] hello=ByteBuffer.allocate(2+4+1952+3309).put((byte)4).put((byte)4).put("nora".getBytes(StandardCharsets.US_ASCII)).put(own.pqPublic()).put(new byte[3309]).array();
                    byte[] encrypted=new byte[hello.length+16]; int n=keys.getSender().encryptWithAd(null,hello,0,encrypted,0,hello.length); write(out,Arrays.copyOf(encrypted,n));
                    return null;
                } finally { if(keys!=null)keys.destroy(); hs.destroy(); Arrays.fill(privateKey,(byte)0); }
            });
            try { new SecureChannel(a.getInputStream(),a.getOutputStream(),true); fail("Forged signature accepted"); }
            catch(IOException expected) { assertTrue(expected.getMessage().contains("signature")); }
            peer.get(10,TimeUnit.SECONDS);
        } finally { executor.shutdownNow(); }
    }
}
