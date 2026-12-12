# R8 / ProGuard rules for F1rth

# Keep Bouncy Castle lightweight PQC & crypto primitives used by F1rth
-keep class org.bouncycastle.pqc.crypto.xwing.** { *; }
-keep class org.bouncycastle.crypto.signers.MLDSASigner { *; }
-keep class org.bouncycastle.crypto.signers.mldsa.** { *; }
-keep class org.bouncycastle.crypto.params.MLDSA* { *; }
-keep class org.bouncycastle.crypto.params.MLKEM* { *; }
-keep class org.bouncycastle.crypto.params.X25519* { *; }
-keep class org.bouncycastle.crypto.kems.** { *; }
-keep class org.bouncycastle.crypto.agreement.X25519Agreement { *; }
-keep class org.bouncycastle.crypto.generators.X25519KeyPairGenerator { *; }
-keep class org.bouncycastle.crypto.digests.SHA3Digest { *; }
-keep class org.bouncycastle.crypto.digests.SHAKEDigest { *; }
-keep class org.bouncycastle.crypto.digests.KeccakDigest { *; }
-keep class org.bouncycastle.crypto.CryptoServicesRegistrar { *; }

# Keep vendored Noise-Java protocol classes
-keep class com.southernstorm.noise.protocol.** { *; }
-keep class com.southernstorm.noise.crypto.** { *; }

# bcprov-jdk18on includes optional desktop/JCA/JNDI classes not present on Android
-dontwarn javax.naming.**
-dontwarn java.lang.management.**
-dontwarn org.bouncycastle.jcajce.**
-dontwarn org.bouncycastle.jce.**
-dontwarn org.bouncycastle.x509.**
-dontwarn org.bouncycastle.pqc.jcajce.**
-dontwarn org.bouncycastle.util.io.pem.**
-dontwarn org.bouncycastle.math.ec.custom.**
-dontwarn sun.misc.**
