package app.f1rth.core;

import org.junit.Test;
import static org.junit.Assert.*;
import java.util.*;
import java.lang.reflect.Method;

public final class IdentityTrustTest {
    private TrustPolicy.Contact contact(byte[] key, String name, boolean verified, String... addresses) {
        return new TrustPolicy.Contact(Identity.hex(key), name, verified, Arrays.asList(addresses));
    }
    @Test public void persistentIdentityAndFreshTranscript() throws Exception {
        byte[] a=PqIdentity.generate(), b=PqIdentity.generate(); String old;
        try(PqIdentity ai=new PqIdentity(a); PqIdentity bi=new PqIdentity(b)) {
            try(SecureChannelTest.Pair p=new SecureChannelTest.Pair(a,b)) {
                assertArrayEquals(bi.id(),p.a.peerIdentity()); assertArrayEquals(ai.id(),p.b.peerIdentity());
                assertArrayEquals(bi.classicalPublic(),p.a.peerClassicalIdentity());
                assertEquals("nora",p.a.peerHandle()); assertEquals("willow",p.b.peerHandle());
                assertEquals(p.a.verificationCode(),p.b.verificationCode()); old=p.a.verificationCode();
                byte[] clone=p.a.peerIdentity(); Arrays.fill(clone,(byte)0); assertArrayEquals(bi.id(),p.a.peerIdentity());
            }
            try(SecureChannelTest.Pair p=new SecureChannelTest.Pair(a,b)) { assertNotEquals(old,p.a.verificationCode()); assertArrayEquals(bi.id(),p.a.peerIdentity()); }
        } finally { Arrays.fill(a,(byte)0); Arrays.fill(b,(byte)0); }
    }
    @Test public void unverifiedConsentAllowsChatButDoesNotClaimVerification() throws Exception {
        try (SecureChannelTest.Pair p = new SecureChannelTest.Pair()) {
            p.a.approve(false); p.b.receive(); assertFalse(p.a.isReady()); assertFalse(p.b.isReady());
            try { p.a.sendText("too soon"); fail(); } catch (java.io.IOException expected) { }
            p.b.approve(false); p.a.receive(); assertTrue(p.a.isReady()); assertTrue(p.b.isReady());
            assertFalse(p.a.isVerified()); assertFalse(p.b.isVerified());
            p.a.sendText("Explicitly unverified"); assertEquals("Explicitly unverified",p.b.receive().text);
        }
    }
    @Test public void remoteVerificationClaimCannotVerifyLocalIdentity() throws Exception {
        try (SecureChannelTest.Pair p = new SecureChannelTest.Pair()) {
            p.a.approve(false); p.b.receive(); p.b.approve(true); p.a.receive();
            assertTrue(p.a.isReady()); assertFalse(p.a.isVerified()); assertFalse(p.b.isVerified());
        }
    }
    @Test public void invalidApprovalFlagAndLegacyApprovalAreRejected() throws Exception {
        for (byte[] value : new byte[][]{{1},{1,2},{1,1,0}}) {
            try (SecureChannelTest.Pair p = new SecureChannelTest.Pair()) {
                Method send = SecureChannel.class.getDeclaredMethod("send",byte[].class); send.setAccessible(true); send.invoke(p.a,(Object)value);
                try { p.b.receive(); fail("Invalid consent accepted"); } catch (java.io.IOException expected) { }
            }
        }
    }
    @Test public void namesAndNewAddressesNeverGrantTrust() throws Exception {
        byte[] known = Identity.publicKey(Identity.generate()), stranger = Identity.publicKey(Identity.generate());
        List<TrustPolicy.Contact> contacts = Arrays.asList(contact(known,"nora",true,"AA"));
        assertEquals(TrustPolicy.Status.NEW,TrustPolicy.assess(stranger,"BB",contacts));
        assertEquals(TrustPolicy.Status.VERIFIED,TrustPolicy.assess(known,"BB",contacts));
        assertEquals(TrustPolicy.Status.KEY_CHANGED,TrustPolicy.assess(stranger,"AA",contacts));
    }
    @Test public void verifiedKeyPossessionWinsOverUnverifiedRadioHistory() throws Exception {
        byte[] one = Identity.publicKey(Identity.generate()), two = Identity.publicKey(Identity.generate());
        List<TrustPolicy.Contact> records = Arrays.asList(contact(one,"nora",false,"AA"),contact(two,"sam",true,"BB"));
        assertEquals(TrustPolicy.Status.KNOWN_UNVERIFIED,TrustPolicy.assess(one,"CC",records));
        assertEquals(TrustPolicy.Status.VERIFIED,TrustPolicy.assess(two,"AA",records));
        assertNull(TrustPolicy.conflict(two,"AA",records));
        assertEquals(TrustPolicy.Status.VERIFIED,TrustPolicy.assess(two,"BB",records));
    }
    @Test public void handlesAndKeyEncodingAreBounded() throws Exception {
        assertEquals("norafake",Identity.handle("@nora\u202E\n fake"));
        assertEquals("nearby",Identity.handle("\n@")); assertEquals(24,Identity.handle("a".repeat(100)).length());
        byte[] key = Identity.generate(); assertArrayEquals(key,Identity.parse(Identity.hex(key)));
        try { Identity.parse("0".repeat(63)); fail(); } catch (IllegalArgumentException expected) { }
        try { Identity.publicKey(new byte[31]); fail(); } catch (IllegalArgumentException expected) { }
    }
    @Test public void heartbeatsRequireConsentAndDoNotGrantIdentityTrust() throws Exception {
        try (SecureChannelTest.Pair p = new SecureChannelTest.Pair()) {
            try { p.a.ping(); fail(); } catch (java.io.IOException expected) { }
            try { p.b.pong(1); fail(); } catch (java.io.IOException expected) { }
            p.a.approve(false); p.b.receive();
            try { p.a.ping(); fail(); } catch (java.io.IOException expected) { }
            p.b.approve(false); p.a.receive();
            assertEquals(1,p.a.ping()); SecureChannel.Event ping=p.b.receive(); assertEquals(SecureChannel.PING,ping.type);
            p.b.pong(ping.id); assertEquals(SecureChannel.PONG,p.a.receive().type);
            assertFalse(p.a.isVerified()); assertFalse(p.b.isVerified());
            assertEquals(1,p.a.sendText("Heartbeats don't consume text IDs")); assertEquals(1,p.b.receive().id);
        }
    }
    @Test public void heartbeatsAreSequentialAndOneOutstanding() throws Exception {
        try (SecureChannelTest.Pair p = new SecureChannelTest.Pair()) {
            p.verify(); assertEquals(1,p.a.ping());
            try { p.a.ping(); fail(); } catch (java.io.IOException expected) { }
            p.b.pong(p.b.receive().id); p.a.receive(); assertEquals(2,p.a.ping());
            p.b.pong(p.b.receive().id); p.a.receive();
            try { p.b.pong(2); fail(); } catch (java.io.IOException expected) { }
            assertEquals(1,p.b.ping()); p.a.pong(p.a.receive().id); assertEquals(SecureChannel.PONG,p.b.receive().type);
        }
    }
    @Test public void forgedHeartbeatCountersAreRejected() throws Exception {
        for (byte[] value : new byte[][]{
                java.nio.ByteBuffer.allocate(9).put((byte)5).putLong(2).array(),
                java.nio.ByteBuffer.allocate(9).put((byte)6).putLong(1).array(),
                java.nio.ByteBuffer.allocate(9).put((byte)5).putLong(0).array(),
                java.nio.ByteBuffer.allocate(10).put((byte)5).putLong(1).put((byte)0).array()}) {
            try (SecureChannelTest.Pair p = new SecureChannelTest.Pair()) {
                p.verify(); Method send=SecureChannel.class.getDeclaredMethod("send",byte[].class); send.setAccessible(true); send.invoke(p.a,(Object)value);
                try { p.b.receive(); fail("Invalid heartbeat accepted"); } catch (java.io.IOException expected) { }
            }
        }
    }
    @Test public void lowOrderAndNoncanonicalKeysFailBeforeTrust() throws Exception {
        for (String hex : new String[]{"00".repeat(32),"01"+"00".repeat(31),"ec"+"ff".repeat(30)+"7f","ed"+"ff".repeat(30)+"7f","00".repeat(31)+"80"}) {
            byte[] key = Identity.parse(hex);
            try { Identity.requirePublic(key); fail("Unsafe identity accepted"); } catch (java.io.IOException expected) { }
            java.io.ByteArrayOutputStream response = new java.io.ByteArrayOutputStream();
            byte[] framed = java.nio.ByteBuffer.allocate(36).putInt(32).put(key).array();
            try { new SecureChannel(new java.io.ByteArrayInputStream(framed),response,false); fail("Unsafe ephemeral accepted"); }
            catch (java.io.IOException expected) { assertEquals(0,response.size()); }
        }
        Identity.requirePublic(Identity.publicKey(Identity.generate()));
    }
    @Test public void legacyNoiseCannotBypassMandatoryPqPreface() throws Exception {
        java.io.ByteArrayOutputStream response=new java.io.ByteArrayOutputStream();
        byte[] oldNoise=java.nio.ByteBuffer.allocate(36).putInt(32).put(new byte[32]).array();
        try { new SecureChannel(new java.io.ByteArrayInputStream(oldNoise),response,false); fail("Accepted a classical handshake"); }
        catch(java.io.IOException expected) { assertEquals(0,response.size()); }
    }
    @Test public void introductionsAreEncrypted() throws Exception {
        try (SecureChannelTest.Pair p = new SecureChannelTest.Pair()) {
            String wire = new String(p.wire.captured(),java.nio.charset.StandardCharsets.ISO_8859_1);
            assertFalse(wire.contains("willow")); assertFalse(wire.contains("nora"));
            assertEquals("F1rth/direct/v3/XWing/ML-DSA-65",SecureChannel.PROLOGUE);
        }
    }
}
