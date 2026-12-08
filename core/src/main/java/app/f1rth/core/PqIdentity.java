package app.f1rth.core;

import org.bouncycastle.crypto.params.*;
import org.bouncycastle.crypto.signers.MLDSASigner;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.Arrays;

/** Hybrid remembered identity: X25519 scalar plus independently random ML-DSA-65 seed. */
public final class PqIdentity implements AutoCloseable {
    public static final int PRIVATE_BYTES = 64, PUBLIC_BYTES = 1952, SIGNATURE_BYTES = 3309;
    private static final byte[] DOMAIN = "F1rth/PQ-identity/v3".getBytes(StandardCharsets.US_ASCII);
    private final byte[] classicalPrivate;
    private final MLDSAPrivateKeyParameters signing;
    private final byte[] classicalPublic, pqPublic;
    public static byte[] generate() throws Exception {
        byte[] result = new byte[PRIVATE_BYTES], x = Identity.generate(), seed = new byte[32];
        try { new SecureRandom().nextBytes(seed); System.arraycopy(x,0,result,0,32); System.arraycopy(seed,0,result,32,32); return result; }
        finally { Arrays.fill(x,(byte)0); Arrays.fill(seed,(byte)0); }
    }
    public static byte[] parse(String hex) {
        if (!hex.matches("[0-9a-f]{128}")) throw new IllegalArgumentException("Invalid hybrid identity");
        byte[] result = new byte[64];
        for(int i=0;i<64;i++)result[i]=(byte)Integer.parseInt(hex.substring(2*i,2*i+2),16);
        return result;
    }
    public PqIdentity(byte[] encoded) throws Exception {
        if(encoded.length!=PRIVATE_BYTES)throw new IOException("Hybrid identity must contain both private keys");
        classicalPrivate=Arrays.copyOf(encoded,32); classicalPublic=Identity.publicKey(classicalPrivate);
        byte[] seed=Arrays.copyOfRange(encoded,32,64);
        try { signing=new MLDSAPrivateKeyParameters(MLDSAParameters.ml_dsa_65,seed); pqPublic=signing.getPublicKey(); }
        finally { Arrays.fill(seed,(byte)0); }
        if(pqPublic.length!=PUBLIC_BYTES)throw new IOException("Invalid ML-DSA identity size");
    }
    public byte[] classicalPrivate() { return classicalPrivate.clone(); }
    public byte[] classicalPublic() { return classicalPublic.clone(); }
    public byte[] pqPublic() { return pqPublic.clone(); }
    public byte[] id() throws Exception { return id(classicalPublic,pqPublic); }
    public static byte[] id(byte[] x,byte[] pq) throws Exception {
        Identity.requirePublic(x); if(pq.length!=PUBLIC_BYTES)throw new IOException("Invalid PQ public identity");
        MessageDigest hash=MessageDigest.getInstance("SHA-256"); hash.update(DOMAIN); hash.update(x); return hash.digest(pq);
    }
    private static byte[] statement(byte[] transcript,boolean initiator,byte[] x,byte[] other,byte[] pq,String handle) {
        byte[] label="F1rth/PQ-auth/v3".getBytes(StandardCharsets.US_ASCII), name=handle.getBytes(StandardCharsets.US_ASCII);
        return ByteBuffer.allocate(label.length+1+32+32+32+PUBLIC_BYTES+1+name.length)
                .put(label).put((byte)(initiator?1:2)).put(transcript).put(x).put(other).put(pq).put((byte)name.length).put(name).array();
    }
    public byte[] sign(byte[] transcript,boolean initiator,byte[] other,String handle) throws Exception {
        byte[] message=statement(transcript,initiator,classicalPublic,other,pqPublic,handle);
        MLDSASigner signer=new MLDSASigner();
        try {
            signer.init(true,new ParametersWithRandom(signing,new SecureRandom())); signer.update(message,0,message.length);
            byte[] signature=signer.generateSignature();
            if(signature.length!=SIGNATURE_BYTES)throw new IOException("Invalid PQ signature size"); return signature;
        } finally {
            Arrays.fill(message,(byte)0);
            // Drop signer-owned private-key references/clones; the VM still prevents forensic erasure.
            signer.init(false,new MLDSAPublicKeyParameters(MLDSAParameters.ml_dsa_65,pqPublic));
        }
    }
    public static boolean verify(byte[] pq,byte[] signature,byte[] transcript,boolean initiator,byte[] x,byte[] other,String handle) throws Exception {
        if(pq.length!=PUBLIC_BYTES || signature.length!=SIGNATURE_BYTES || transcript.length!=32)return false;
        byte[] message=statement(transcript,initiator,x,other,pq,handle);
        try {
            MLDSASigner verifier=new MLDSASigner(); verifier.init(false,new MLDSAPublicKeyParameters(MLDSAParameters.ml_dsa_65,pq));
            verifier.update(message,0,message.length); return verifier.verifySignature(signature);
        } finally { Arrays.fill(message,(byte)0); }
    }
    @Override public void close() { Arrays.fill(classicalPrivate,(byte)0); signing.destroy(); }
}
