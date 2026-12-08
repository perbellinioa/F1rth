package app.f1rth;

import android.app.*;
import android.bluetooth.*;
import android.os.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Deterministic callback/lifetime injection. No mock success claims for physical-radio behavior. */
final class ReviewRegressionChecks {
    private int checks;
    private void check(boolean value,String label) { if(!value)throw new AssertionError(label); checks++; }
    private static Field field(Object target,String name) throws Exception {
        Field f=target.getClass().getDeclaredField(name); f.setAccessible(true); return f;
    }
    private static Object get(Object target,String name) throws Exception { return field(target,name).get(target); }
    private static void set(Object target,String name,Object value) throws Exception { field(target,name).set(target,value); }
    private static void invoke(Object target,String name,Class<?>[] types,Object... args) throws Exception {
        Method m=target.getClass().getDeclaredMethod(name,types); m.setAccessible(true); m.invoke(target,args);
    }
    private interface Checked { void run() throws Exception; }
    private static void onMain(Instrumentation i,Checked task) { i.runOnMainSync(() -> { try { task.run(); } catch(Exception e) { throw new RuntimeException(e); } }); }
    int run(Instrumentation instrumentation,MainActivity activity) throws Exception {
        BluetoothAdapter adapter=activity.getSystemService(BluetoothManager.class).getAdapter();
        BluetoothDevice device=adapter.getRemoteDevice("00:11:22:33:44:55");
        NearbyService[] service=new NearbyService[1];
        for(int i=0;i<100 && service[0]==null;i++) {
            onMain(instrumentation,() -> service[0]=(NearbyService)get(activity,"service"));
            if(service[0]==null)Thread.sleep(30);
        }
        if(service[0]==null)throw new AssertionError("Service did not bind for review regression checks");
        NearbyService s=service[0];
        NearbyRadio[] radios=new NearbyRadio[1];
        CompletableFuture<Void> completion=new CompletableFuture<>();
        AtomicInteger errors=new AtomicInteger();
        NearbyRadio.Listener listener=new NearbyRadio.Listener() {
            public void found(NearbyRadio.Peer p) { } public void incoming(NearbyRadio.Pipe p) { }
            public void connected(NearbyRadio.Pipe p) { } public void closed(NearbyRadio.Pipe p) { }
            public void error(String message) { errors.incrementAndGet(); }
            public void unavailable(String message) { }
        };
        try {
            onMain(instrumentation,() -> {
                NearbyRadio r=new NearbyRadio(activity,listener); radios[0]=r;
                // No real GATT write required: explicitly inject a callback from retired
                // server generation 1 while generation 2 has a pending indication.
                Class<?> callback=Class.forName("app.f1rth.NearbyRadio$ServerCallbacks");
                Constructor<?> constructor=callback.getDeclaredConstructor(NearbyRadio.class,long.class); constructor.setAccessible(true);
                set(r,"serverGeneration",1L);
                BluetoothGattServerCallback old=(BluetoothGattServerCallback)constructor.newInstance(r,1L);
                old.onNotificationSent(device,BluetoothGatt.GATT_SUCCESS); // already queued on main
                invoke(r,"retireServer",new Class<?>[0]);
                NearbyRadio.Pipe next=r.new Pipe(device,false); set(next,"pending",completion); set(r,"serverPipe",next);
                set(r,"serverCallbacks",constructor.newInstance(r,2L));
                BluetoothGattCharacteristic rx=new BluetoothGattCharacteristic(java.util.UUID.fromString("a13e7304-619d-4778-bc41-e7601878ed25"),BluetoothGattCharacteristic.PROPERTY_WRITE,BluetoothGattCharacteristic.PERMISSION_WRITE);
                old.onCharacteristicWriteRequest(device,1,rx,false,true,0,new byte[]{1});
            });
            instrumentation.waitForIdleSync();
            check(!completion.isDone(),"Queued old registration completion cannot acknowledge a new pipe");
            check(!((NearbyRadio.Pipe)get(radios[0],"serverPipe")).ended.get(),"Old registration CLOSE cannot terminate the new pipe");
            onMain(instrumentation,() -> {
                NearbyRadio r=radios[0];
                ((BluetoothGattServerCallback)get(r,"serverCallbacks")).onNotificationSent(device,BluetoothGatt.GATT_SUCCESS);
            });
            instrumentation.waitForIdleSync();
            check(completion.isDone() && !completion.isCompletedExceptionally(),"Current registration completes its own indication");
            onMain(instrumentation,() -> {
                NearbyRadio r=radios[0]; set(r,"serverPipe",null);
                set(r,"available",true); set(r,"availabilityDeadline",SystemClock.elapsedRealtime()+60000);
                invoke(r,"connectionFailed",new Class<?>[]{String.class},"Injected pre-subscription connection failure");
                Handler handler=(Handler)get(r,"main"); Runnable scan=(Runnable)get(r,"scanWindow");
                check(handler.hasCallbacks(scan),"Early connection failure schedules discovery recovery");
                check(!handler.hasCallbacks((Runnable)get(r,"clientTimeout")),"Failure cancels obsolete client timeout");
                check(errors.get()==1,"Failure reports one explicit error");
                r.stopNearby(); check(!handler.hasCallbacks(scan),"Stopping availability removes recovery scan");
            });
            onMain(instrumentation,() -> {
                NearbyRadio r=radios[0];
                Class<?> candidate=Class.forName("app.f1rth.NearbyRadio$Candidate");
                Constructor<?> constructor=candidate.getDeclaredConstructor(BluetoothDevice.class,byte[].class); constructor.setAccessible(true);
                set(r,"probeCandidate",constructor.newInstance(device,new byte[8]));
                invoke(r,"finishProbe",new Class<?>[0]);
                @SuppressWarnings("unchecked") Map<String,Long> cache=(Map<String,Long>)get(r,"probed");
                long age=SystemClock.elapsedRealtime()-cache.get("0000000000000000");
                check(age>=40000 && age<41000,"Failed probe gets short backoff instead of 45-second suppression");
                NearbyRadio.Pipe idle=r.new Pipe(device,false); idle.handshakeReading(true);
                set(idle,"handshakeDataAt",SystemClock.elapsedRealtime()-16000);
                try { idle.input.read(); throw new AssertionError("Idle handshake read did not expire"); }
                catch(java.io.IOException expected) { checks++; }
                idle.close();
            });
            onMain(instrumentation,() -> {
                set(s,"active",true); set(s,"expires",SystemClock.elapsedRealtime()+60000);
                NearbyRadio serviceRadio=(NearbyRadio)get(s,"radio"); NearbyRadio.Pipe pending=serviceRadio.new Pipe(device,false);
                set(s,"requestName","qa-pending"); s.incoming(pending);
            });
            instrumentation.waitForIdleSync();
            onMain(instrumentation,() -> {
                BluetoothLink link=(BluetoothLink)get(s,"link");
                check(link.pendingRequest(),"Pending request exists before Stop");
                AlertDialog dialog=(AlertDialog)get(activity,"dialog"); check(dialog!=null && dialog.isShowing(),"Pending request dialog is visible");
                s.stopNearby(); check(!link.pendingRequest(),"Stop cancels pending request immediately");
                s.accept(); check(!link.conversationReady(),"Accept after Stop cannot start a conversation");
            });
            instrumentation.waitForIdleSync();
            onMain(instrumentation,() -> {
                AlertDialog dialog=(AlertDialog)get(activity,"dialog"); check(dialog==null || !dialog.isShowing(),"Stop dismisses obsolete request dialog");
            });
            // Same invariant through the actual expiry runnable, not just the Stop method.
            onMain(instrumentation,() -> {
                set(s,"active",true); set(s,"expires",SystemClock.elapsedRealtime()+60000);
                NearbyRadio radio=(NearbyRadio)get(s,"radio"); s.incoming(radio.new Pipe(device,false));
            });
            instrumentation.waitForIdleSync();
            onMain(instrumentation,() -> {
                ((Runnable)get(s,"expiration")).run();
                check(!((BluetoothLink)get(s,"link")).pendingRequest(),"Expiry also cancels pending consent");
                s.accept(); check(!s.active(),"Late Accept cannot reactivate expired availability");
            });
            instrumentation.waitForIdleSync();
            // Inject an already-ready session to verify availability policy independently
            // of transport crypto (the separate normal-UI BLE suite exercises real chats).
            onMain(instrumentation,() -> {
                set(s,"active",true); set(s,"expires",SystemClock.elapsedRealtime()+60000);
                NearbyRadio r=(NearbyRadio)get(s,"radio"); NearbyRadio.Pipe pipe=r.new Pipe(device,false);
                s.incoming(pipe); BluetoothLink link=(BluetoothLink)get(s,"link"); Object session=get(link,"current");
                ((java.util.concurrent.atomic.AtomicBoolean)get(session,"started")).set(true);
                ((java.util.concurrent.atomic.AtomicBoolean)get(session,"ready")).set(true);
                s.stopNearby(); check(link.conversationReady() && !pipe.ended.get(),"Stopping discovery preserves an already-ready foreground chat");
                s.disconnect(); check(pipe.ended.get(),"Explicit conversation end still closes the preserved stream");
            });
            instrumentation.waitForIdleSync();
        } finally {
            onMain(instrumentation,() -> { if(radios[0]!=null)radios[0].close(); s.disconnect(); });
            instrumentation.waitForIdleSync();
        }
        return checks;
    }
}
