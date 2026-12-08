package app.f1rth.core;

import com.southernstorm.noise.protocol.DHState;
import com.southernstorm.noise.protocol.Noise;
import java.security.MessageDigest;

/** Stable X25519 identity; ephemeral Noise keys are still generated for each connection. */
public final class Identity {
    private Identity() { }
    public static byte[] generate() throws Exception {
        DHState dh = Noise.createDH("25519");
        try { dh.generateKeyPair(); byte[] key = new byte[32]; dh.getPrivateKey(key, 0); return key; }
        finally { dh.destroy(); }
    }
    public static byte[] publicKey(byte[] privateKey) throws Exception {
        if (privateKey.length != 32) throw new IllegalArgumentException("Invalid identity key");
        DHState dh = Noise.createDH("25519");
        try { dh.setPrivateKey(privateKey, 0); byte[] key = new byte[32]; dh.getPublicKey(key, 0); return key; }
        finally { dh.destroy(); }
    }
    public static String hex(byte[] key) {
        StringBuilder s = new StringBuilder();
        for (byte b : key) s.append(Character.forDigit((b & 255) >>> 4, 16)).append(Character.forDigit(b & 15, 16));
        return s.toString();
    }
    public static byte[] parse(String hex) {
        if (!hex.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("Invalid identity");
        byte[] bytes = new byte[32];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) Integer.parseInt(hex.substring(i*2, i*2+2), 16);
        return bytes;
    }
    public static boolean equal(byte[] a, byte[] b) { return MessageDigest.isEqual(a, b); }
    /** Reject noncanonical encodings and low-order X25519 keys before granting persistent trust. */
    public static void requirePublic(byte[] key) throws Exception {
        if (key.length != 32 || (key[31] & 0x80) != 0) throw new java.io.IOException("Invalid public key");
        byte[] prime = new byte[32]; java.util.Arrays.fill(prime,(byte)0xff); prime[0]=(byte)0xed; prime[31]=0x7f;
        boolean smaller = false;
        for (int i=31;i>=0;i--) {
            int a = key[i] & 255, b = prime[i] & 255;
            if (a != b) { smaller = a < b; break; }
        }
        if (!smaller) throw new java.io.IOException("Noncanonical public key");
        DHState local = Noise.createDH("25519"), remote = Noise.createDH("25519");
        byte[] shared = new byte[32];
        try {
            local.generateKeyPair(); remote.setPublicKey(key,0); local.calculate(shared,0,remote);
            int any = 0; for (byte value : shared) any |= value;
            if (any == 0) throw new java.io.IOException("Low-order public key");
        } finally { java.util.Arrays.fill(shared,(byte)0); local.destroy(); remote.destroy(); }
    }
    public static String handle(String value) {
        if (value == null) return "nearby";
        String clean = value.replaceAll("[^a-zA-Z0-9_.-]", "");
        return clean.isEmpty() ? "nearby" : clean.substring(0, Math.min(24, clean.length()));
    }
}
