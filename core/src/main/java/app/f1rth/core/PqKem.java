package app.f1rth.core;

import org.bouncycastle.crypto.*;
import org.bouncycastle.pqc.crypto.xwing.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.Arrays;

/** Fixed X-Wing (ML-KEM-768 + X25519), implemented by pinned Bouncy Castle, not a local combiner. */
public final class PqKem {
    public static final int PUBLIC_BYTES=1216, CIPHERTEXT_BYTES=1120;
    private static final byte[] OFFER="F1rth/v3/XWing/offer\0".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ANSWER="F1rth/v3/XWing/answer\0".getBytes(StandardCharsets.US_ASCII);
    public interface Reader { byte[] read() throws Exception; }
    public interface Writer { void write(byte[] bytes) throws Exception; }
    public static final class Result implements AutoCloseable {
        public final byte[] secret, transcript;
        Result(byte[] secret,byte[] transcript) { this.secret=secret; this.transcript=transcript; }
        @Override public void close() { Arrays.fill(secret,(byte)0); }
    }
    private static byte[] frame(byte[] tag,byte[] value) { return ByteBuffer.allocate(tag.length+value.length).put(tag).put(value).array(); }
    private static byte[] value(byte[] frame,byte[] tag,int size) throws IOException {
        if(frame.length!=tag.length+size || !MessageDigest.isEqual(tag,Arrays.copyOf(frame,tag.length)))
            throw new IOException("Peer does not support the mandatory F1rth v3 PQ suite");
        return Arrays.copyOfRange(frame,tag.length,frame.length);
    }
    public static void validatePublic(byte[] encoded) throws Exception {
        if(encoded.length!=PUBLIC_BYTES)throw new IOException("Invalid X-Wing encapsulation key size");
        Identity.requirePublic(Arrays.copyOfRange(encoded,1184,1216));
        new XWingPublicKeyParameters(encoded); // Library checks the ML-KEM encapsulation-key modulus/encoding.
    }
    public static void validateCiphertext(byte[] encoded) throws Exception {
        if(encoded.length!=CIPHERTEXT_BYTES)throw new IOException("Invalid X-Wing ciphertext size");
        Identity.requirePublic(Arrays.copyOfRange(encoded,1088,1120));
    }
    public static Result exchange(boolean initiator,Reader reader,Writer writer) throws Exception {
        byte[] offer,answer,secret=null;
        try {
            if(initiator) {
                XWingKeyPairGenerator generator=new XWingKeyPairGenerator(); generator.init(new XWingKeyGenerationParameters(new SecureRandom()));
                AsymmetricCipherKeyPair pair=generator.generateKeyPair();
                byte[] pk=((XWingPublicKeyParameters)pair.getPublic()).getEncoded(); validatePublic(pk);
                offer=frame(OFFER,pk); writer.write(offer);
                answer=reader.read(); byte[] ct=value(answer,ANSWER,CIPHERTEXT_BYTES); validateCiphertext(ct);
                secret=new XWingKEMExtractor((XWingPrivateKeyParameters)pair.getPrivate()).extractSecret(ct);
                // BC's X-Wing key object lacks a complete destroy API; object/VM copies remain a documented limit.
            } else {
                offer=reader.read(); byte[] pk=value(offer,OFFER,PUBLIC_BYTES); validatePublic(pk);
                SecretWithEncapsulation encapsulation=new XWingKEMGenerator(new SecureRandom()).generateEncapsulated(new XWingPublicKeyParameters(pk));
                try {
                    byte[] ct=encapsulation.getEncapsulation(); validateCiphertext(ct); secret=encapsulation.getSecret();
                    answer=frame(ANSWER,ct); writer.write(answer);
                } finally { encapsulation.destroy(); }
            }
            if(secret.length!=32)throw new IOException("Invalid hybrid shared secret");
            MessageDigest hash=MessageDigest.getInstance("SHA-256"); hash.update(offer); byte[] digest=hash.digest(answer);
            Result result=new Result(secret,digest); secret=null; return result;
        } finally { if(secret!=null)Arrays.fill(secret,(byte)0); }
    }
    private PqKem() { }
}
