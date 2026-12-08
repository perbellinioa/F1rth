# 0.3.0 — hybrid-PQ integration record

The user requested the post-quantum update before testing on phones. 0.2 artifacts remain intact.

## Selected primitives

- Bouncy Castle 1.87 lightweight X-Wing: final FIPS-203 ML-KEM-768 + X25519 with X-Wing's specified SHA3-256 combiner. This is a CFRG Internet-Draft construction, not an RFC/FIPS-certified whole application.
- Persistent ML-DSA-65 (FIPS 204) signing identity alongside persistent Noise X25519 identity. Signature covers completed handshake hash, direction, both classical keys, PQ public identity and handle.
- Unmodified pinned Noise-Java legacy `NoisePSK_XX_25519_ChaChaPoly_SHA256` consumes the mandatory X-Wing secret as PSK. This is not described as modern `XXpsk3` or a reviewed end-to-end Hearth protocol.

Why signatures as well as PQ encryption: a future active quantum attacker could forge an X25519-only remembered identity even while using valid PQ KEM sessions. Composite pins and transcript signatures retain a PQ authentication component. First-use human identity still needs independent code comparison or remains explicitly unverified.

## Binding and migration

The complete offer/answer transcript is hashed into the versioned Noise prologue. Encrypted introductions include ML-DSA public key/proof; failure aborts before returning identity/ready state. The displayed 128-bit code also includes both PQ public keys in role order. Human verification remains eight complete groups, not a shortened PIN.

The new v3 document contains a 32-byte classical private scalar + independent 32-byte PQ signing seed, wrapped with an Android Keystore AES-GCM key. Old v2 identity/contact files are kept but are not silently trusted with a newly attached PQ key. Both phones need 0.3 and fresh hybrid verification.

## Dependency / limits

Exact vendored JAR SHA-256 is enforced at build time. Runtime makes no network downloads and registers no replacement JCA provider. Licenses are packaged. Three published X-Wing fixtures check complete known-answer encodings/ciphertexts/secrets.

BC X-Wing private objects lack a complete destroy API; signer/library/Java/JSON copies cannot be reliably zeroized. This remains explicitly outside a forensic-erasure claim. The classical Android/APK signing and operating-system trust chain is not converted to PQ by this chat update.

No Double Ratchet, per-message forward secrecy, post-compromise healing, anonymity or independent audit. See `SECURITY.md` for exact protocol and `TESTING.md` for executed 0.3 checks and outstanding actual-phone acceptance. Primitive correctness tests do not prove this custom composition.
