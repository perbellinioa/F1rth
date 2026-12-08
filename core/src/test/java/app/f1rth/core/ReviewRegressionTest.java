package app.f1rth.core;

import org.junit.Test;
import static org.junit.Assert.*;
import java.io.*;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

public final class ReviewRegressionTest {
    private static void malicious(SecureChannel c,int type,long id) throws Exception {
        Method m=SecureChannel.class.getDeclaredMethod("send",byte[].class); m.setAccessible(true);
        m.invoke(c,(Object)ByteBuffer.allocate(9).put((byte)type).putLong(id).array());
    }
    @Test public void inboundTextCompletesWhileOutboundWriteIsBlocked() throws Exception {
        ExecutorService workers=Executors.newFixedThreadPool(2);
        try(SecureChannelTest.Pair p=new SecureChannelTest.Pair()) {
            p.verify(); p.wire.pause();
            Future<Long> send=workers.submit(() -> p.a.sendText("Slow local BLE write"));
            assertTrue(p.wire.blocked.await(2,TimeUnit.SECONDS));
            try {
                p.b.sendText("Incoming still works");
                assertEquals("Incoming still works",workers.submit(() -> p.a.receive().text).get(1,TimeUnit.SECONDS));
                assertTrue(p.a.isReady());
            } finally { p.wire.resume(); }
            assertEquals(1L,(long)send.get(2,TimeUnit.SECONDS)); assertEquals("Slow local BLE write",p.b.receive().text);
        } finally { workers.shutdownNow(); }
    }
    @Test public void inboundPongCompletesWhileAnotherWriteIsBlocked() throws Exception {
        ExecutorService workers=Executors.newFixedThreadPool(2);
        try(SecureChannelTest.Pair p=new SecureChannelTest.Pair()) {
            p.verify(); p.a.ping(); SecureChannel.Event ping=p.b.receive();
            p.wire.pause(); Future<Long> slow=workers.submit(() -> p.a.sendText("slow"));
            assertTrue(p.wire.blocked.await(2,TimeUnit.SECONDS));
            try { p.b.pong(ping.id); assertEquals(SecureChannel.PONG,(int)workers.submit(() -> p.a.receive().type).get(1,TimeUnit.SECONDS)); }
            finally { p.wire.resume(); }
            slow.get(2,TimeUnit.SECONDS); p.b.receive();
            assertEquals(2,p.a.ping());
        } finally { workers.shutdownNow(); }
    }
    @Test public void deferredSequentialPingsCanBeAnsweredInOrder() throws Exception {
        try(SecureChannelTest.Pair p=new SecureChannelTest.Pair()) {
            p.verify(); malicious(p.a,SecureChannel.PING,1); malicious(p.a,SecureChannel.PING,2);
            long one=p.b.receive().id,two=p.b.receive().id; p.b.pong(one); p.b.pong(two);
            try { p.b.pong(one); fail(); } catch(IOException expected) { }
        }
    }
    @Test public void duplicateAndOutOfOrderAuthenticatedAcksFailClosed() throws Exception {
        for(boolean duplicate:new boolean[]{false,true})try(SecureChannelTest.Pair p=new SecureChannelTest.Pair()) {
            p.verify(); p.a.sendText("one"); p.b.receive(); p.a.sendText("two"); p.b.receive();
            if(duplicate) { p.b.acknowledge(1); assertEquals(1,p.a.receive().id); }
            malicious(p.b,SecureChannel.ACK,duplicate?1:2);
            try { p.a.receive(); fail("Invalid ACK accepted"); } catch(IOException expected) { }
            assertFalse(p.a.isReady());
            try { p.a.sendText("reuse failed channel"); fail(); } catch(IOException expected) { }
        }
    }
    @Test public void earlyAckCannotOvertakeSentCallback() {
        ReceiptOrder order=new ReceiptOrder(); List<String> events=new ArrayList<>();
        order.acknowledged(1,() -> events.add("delivered1")); assertTrue(events.isEmpty());
        order.sent(1,() -> events.add("sent1"));
        order.sent(2,() -> events.add("sent2")); order.acknowledged(2,() -> events.add("delivered2"));
        assertEquals(Arrays.asList("sent1","delivered1","sent2","delivered2"),events);
    }
    @Test public void heartbeatReplyBeforeArmCannotExpireNextGeneration() throws Exception {
        ScheduledExecutorService scheduler=Executors.newSingleThreadScheduledExecutor();
        try(HeartbeatWatch watch=new HeartbeatWatch()) {
            AtomicInteger expired=new AtomicInteger(); long old=watch.begin(); watch.acknowledged();
            long fresh=watch.begin(); assertTrue(fresh>old);
            watch.arm(old,scheduler,0,TimeUnit.MILLISECONDS,expired::incrementAndGet);
            CountDownLatch fired=new CountDownLatch(1);
            watch.arm(fresh,scheduler,0,TimeUnit.MILLISECONDS,() -> { expired.incrementAndGet(); fired.countDown(); });
            assertTrue(fired.await(1,TimeUnit.SECONDS)); assertEquals(1,expired.get());
        } finally { scheduler.shutdownNow(); }
    }
    @Test public void processedPongCancelsTimerWithoutWriterExecution() throws Exception {
        ScheduledThreadPoolExecutor scheduler=new ScheduledThreadPoolExecutor(1); scheduler.setRemoveOnCancelPolicy(true);
        try(HeartbeatWatch watch=new HeartbeatWatch()) {
            AtomicInteger expired=new AtomicInteger(); long ticket=watch.begin();
            watch.arm(ticket,scheduler,1,TimeUnit.DAYS,expired::incrementAndGet);
            assertEquals(1,scheduler.getQueue().size()); watch.acknowledged();
            assertTrue(scheduler.getQueue().isEmpty()); assertEquals(0,expired.get());
            watch.close(); assertEquals(0,watch.begin());
        } finally { scheduler.shutdownNow(); }
    }
    private static byte[] key(int i) { return ByteBuffer.allocate(32).putInt(i+1).array(); }
    @Test public void verifiedPinAlwaysOutranksReusedLocatorButStrangerIsBlocked() {
        List<TrustPolicy.Contact> records=Arrays.asList(
                new TrustPolicy.Contact(Identity.hex(key(1)),"unverified",false,Arrays.asList("AA")),
                new TrustPolicy.Contact(Identity.hex(key(2)),"sam",true,Arrays.asList("BB")));
        assertEquals(TrustPolicy.Status.VERIFIED,TrustPolicy.assess(key(2),"AA",records));
        assertNull(TrustPolicy.conflict(key(2),"AA",records));
        assertEquals(TrustPolicy.Status.KEY_CHANGED,TrustPolicy.assess(key(3),"BB",records));
        assertEquals("sam",TrustPolicy.conflict(key(3),"BB",records).name);
        assertEquals("unverified",TrustPolicy.conflict(key(3),"AA",records).name);
    }
    @Test public void fullContactStoreEvictsOnlyLeastRecentUnverified() {
        List<TrustPolicy.Contact> records=new ArrayList<>();
        for(int i=0;i<64;i++)records.add(new TrustPolicy.Contact(Identity.hex(key(i)),"peer"+i,i!=3 && i!=4,Collections.singletonList("A"+i)));
        records=TrustPolicy.remember(records,key(70),"new","new-address",false);
        assertEquals(64,records.size()); assertNull(TrustPolicy.byKey(key(3),records));
        assertNotNull(TrustPolicy.byKey(key(4),records)); assertTrue(TrustPolicy.byKey(key(0),records).verified);
    }
    @Test public void verifiedPinsNeverEvictedWhenAllContactSlotsVerified() {
        List<TrustPolicy.Contact> records=new ArrayList<>();
        for(int i=0;i<64;i++)records.add(new TrustPolicy.Contact(Identity.hex(key(i)),"peer",true,Collections.singletonList("A"+i)));
        try { TrustPolicy.remember(records,key(70),"new","CC",false); fail(); } catch(TrustPolicy.Full expected) { }
        assertEquals(64,records.size());
        assertEquals(64,TrustPolicy.remember(records,key(1),"spoof","moved",false).size());
    }
}
