package app.f1rth;

import android.annotation.SuppressLint;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.Context;
import android.os.*;
import app.f1rth.core.Identity;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** BLE-only discovery and reliable, acknowledged GATT streams. All control state lives on main. */
@SuppressLint("MissingPermission")
final class NearbyRadio implements AutoCloseable {
    static final UUID SERVICE = UUID.fromString("a13e7302-619d-4778-bc41-e7601878ed25");
    private static final UUID INFO = UUID.fromString("a13e7303-619d-4778-bc41-e7601878ed25");
    private static final UUID RX = UUID.fromString("a13e7304-619d-4778-bc41-e7601878ed25");
    private static final UUID TX = UUID.fromString("a13e7305-619d-4778-bc41-e7601878ed25");
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    enum State { OFF, DISCOVERING, RESOLVING_PEER, CONNECTING, CONNECTED, CLOSING, CLOSED }
    interface Listener {
        void found(Peer peer);
        void incoming(GattPipe pipe);
        void connected(GattPipe pipe);
        void closed(GattPipe pipe);
        void error(String message);
        void unavailable(String message);
    }
    static final class Peer {
        final BluetoothDevice device;
        final String handle;
        final long seen;
        final byte[] token;
        Peer(BluetoothDevice d,String handle,long seen) { this(d,handle,seen,new byte[0]); }
        Peer(BluetoothDevice d,String handle,long seen,byte[] token) { this.device=d; this.handle=handle; this.seen=seen; this.token=token.clone(); }
        String address() { return device.getAddress(); }
        String id() { return token.length==8 ? Identity.hex(token) : address(); }
    }
    private static final class Candidate {
        final BluetoothDevice device; final byte[] token;
        Candidate(BluetoothDevice device,byte[] token) { this.device=device; this.token=token.clone(); }
    }
    private final Context context;
    private final BluetoothManager manager;
    private final BluetoothAdapter adapter;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SecureRandom random = new SecureRandom();
    private volatile BluetoothGattServer server;
    private volatile long serverGeneration;
    private BluetoothGattCharacteristic tx;
    private BluetoothLeAdvertiser advertiser;
    private BluetoothLeScanner scanner;
    private ScanCallback activeScanCallback;
    private long scanGeneration;
    private AdvertisingSetCallback advertiseCallback;
    private AdvertisingSet advertisingSet;
    private boolean available, ready, advertising, scanning, foregroundUi;
    private volatile boolean closed;
    private boolean clientReady, clientServicesDiscovered;
    private String handle = "nearby";
    private long availabilityDeadline;
    private volatile GattPipe serverPipe, clientPipe;
    private volatile BluetoothGatt client;
    private BluetoothGatt probe;
    private Candidate probeCandidate;
    private Peer pendingPeer;
    private final Map<String, Integer> mtus = new LinkedHashMap<>();
    private final Map<String, Runnable> idleConnections = new HashMap<>();
    private final AtomicInteger scanPending = new AtomicInteger(), writeCallbacksPending=new AtomicInteger();
    private final Set<String> serverDevices = new HashSet<>();
    private final Map<String, Long> probed = new LinkedHashMap<>();
    private final ArrayDeque<Candidate> probes = new ArrayDeque<>();
    private final Runnable scanWindow = this::scanWindow;
    private final Runnable rotate = this::rotate;
    private final Runnable resumeAdvertising = this::beginAdvertising;
    private final Runnable probeTimeout = this::finishProbe;
    private final Runnable clientTimeout = this::connectionTimeout;
    private final Runnable scanEnd = () -> {
        stopScan();
        if (availableNow() && !closed) main.postDelayed(scanWindow, foregroundUi ? 3000 : 12000);
    };

    void setForegroundUi(boolean foreground) {
        if (foregroundUi == foreground) return;
        foregroundUi = foreground;
        if (foreground && availableNow() && !closed && !busy()) {
            // Immediately upgrade an idle or background low-power scan to foreground balanced mode.
            if (scanning) stopScan();
            main.removeCallbacks(scanWindow);
            main.removeCallbacks(scanEnd);
            main.post(scanWindow);
        }
    }

    NearbyRadio(Context context, Listener listener) {
        this.context = context; this.listener = listener;
        manager = context.getSystemService(BluetoothManager.class); adapter = manager == null ? null : manager.getAdapter();
    }
    void start(String name, long deadline) throws IOException {
        if (closed || adapter == null || !adapter.isEnabled()) throw new IOException("Turn Bluetooth on to go nearby.");
        if (!adapter.isMultipleAdvertisementSupported()) throw new IOException("This phone cannot advertise Bluetooth LE. Nearby mode is unavailable.");
        if (deadline <= SystemClock.elapsedRealtime()) throw new IOException("Nearby window has ended.");
        handle = Identity.handle(name); availabilityDeadline = deadline; available = true;
        if(server==null)openServer();
        else if(ready && !busy())resumeDiscovery();
    }
    private void openServer() throws IOException {
        ServerCallbacks callbacks = new ServerCallbacks(++serverGeneration);
        server = manager.openGattServer(context, callbacks);
        if(server==null)throw new IOException("Could not start Bluetooth LE.");
        BluetoothGattService service=new BluetoothGattService(SERVICE,BluetoothGattService.SERVICE_TYPE_PRIMARY);
        service.addCharacteristic(new BluetoothGattCharacteristic(INFO,BluetoothGattCharacteristic.PROPERTY_READ,BluetoothGattCharacteristic.PERMISSION_READ));
        service.addCharacteristic(new BluetoothGattCharacteristic(RX,BluetoothGattCharacteristic.PROPERTY_WRITE,BluetoothGattCharacteristic.PERMISSION_WRITE));
        tx=new BluetoothGattCharacteristic(TX,BluetoothGattCharacteristic.PROPERTY_INDICATE,BluetoothGattCharacteristic.PERMISSION_READ);
        tx.addDescriptor(new BluetoothGattDescriptor(CCCD,BluetoothGattDescriptor.PERMISSION_READ|BluetoothGattDescriptor.PERMISSION_WRITE));
        service.addCharacteristic(tx);
        if(!server.addService(service))throw new IOException("Could not register F1rth's Bluetooth service.");
    }
    void retireServer() {
        // Android gives no operation ID in onNotificationSent. A fresh registration /
        // callback generation is the ownership barrier between responder sessions.
        serverGeneration++; ready=false;
        BluetoothGattServer old=server; server=null; tx=null;
        if(old!=null)try { old.close(); } catch(SecurityException ignored) { }
        for(Runnable idle:idleConnections.values())main.removeCallbacks(idle);
        idleConnections.clear(); serverDevices.clear(); mtus.clear();
    }
    private void resumeDiscovery() {
        main.removeCallbacks(clientTimeout); main.removeCallbacks(scanWindow); main.removeCallbacks(scanEnd);
        if(availableNow() && !closed) {
            if(server==null)try { openServer(); } catch(IOException | SecurityException e) { listener.unavailable("Could not reopen Bluetooth service."); return; }
            beginAdvertising(); main.postDelayed(scanWindow,1000);
        }
    }
    private void connectionTimeout() {
        if (pendingPeer != null || client != null && !clientReady) connectionFailed("Chat request could not connect. Refresh nearby peers and try again.");
    }
    void connectionFailed(String message) {
        main.removeCallbacks(clientTimeout); cancelConnect(); resumeDiscovery(); listener.error(message);
    }
    State state() {
        if (closed) return State.CLOSED;
        GattPipe sp = serverPipe, cp = clientPipe;
        if (sp != null) return sp.ended.get() ? State.CLOSING : State.CONNECTED;
        if (cp != null) {
            if (cp.ended.get()) return State.CLOSING;
            if (clientReady) return State.CONNECTED;
        }
        if (client != null) return State.CONNECTING;
        if (pendingPeer != null) return State.RESOLVING_PEER;
        return availableNow() ? State.DISCOVERING : State.OFF;
    }
    BluetoothGattServerCallback newServerCallbacksForTest(long generation) { return new ServerCallbacks(generation); }
    boolean hasPendingScanCallback() { return main.hasCallbacks(scanWindow); }
    boolean hasPendingClientTimeout() { return main.hasCallbacks(clientTimeout); }
    GattPipe newPipeForTest(BluetoothDevice d, boolean initiator) { return new GattPipe(d, initiator, main, pipeTransport); }
    private boolean availableNow() { return available && SystemClock.elapsedRealtime() < availabilityDeadline; }
    boolean busy() { return serverPipe != null || clientPipe != null || client != null || pendingPeer != null; }
    void connect(Peer peer) throws IOException {
        if (busy()) throw new IOException("One conversation at a time.");
        if (!availableNow()) throw new IOException("Enable Nearby mode first.");
        if (peer.token.length != 8) throw new IOException("Refresh this discovery entry.");
        finishProbe(); stopScan(); pauseAdvertising(); clientReady = false;
        main.removeCallbacks(scanWindow); main.removeCallbacks(scanEnd); pendingPeer=peer;
        // A peripheral can rotate its private address after a metadata connection. Resolve the
        // same unauthenticated discovery token again immediately before opening the chat.
        scanner=adapter.getBluetoothLeScanner();
        if (scanner == null) { pendingPeer=null; resumeDiscovery(); throw new IOException("Bluetooth scanner unavailable"); }
        try {
            if (!startScanWithMode(ScanSettings.SCAN_MODE_LOW_LATENCY)) {
                pendingPeer = null;
                throw new IOException("Bluetooth scanner unavailable");
            }
            main.postDelayed(clientTimeout,15000);
        } catch(SecurityException | IllegalStateException e) {
            pendingPeer=null; resumeDiscovery(); throw new IOException("Discovery refresh could not start",e);
        }
    }
    private void openClient(BluetoothDevice device) {
        main.removeCallbacks(clientTimeout); stopScan(); pendingPeer=null; clientServicesDiscovered=false;
        try {
            client=device.connectGatt(context,false,clientCallback,BluetoothDevice.TRANSPORT_LE);
            if(client==null) { connectionFailed("Could not request this phone."); return; }
            main.postDelayed(clientTimeout,15000);
        } catch(SecurityException | IllegalStateException e) { client=null; connectionFailed("Bluetooth connection could not start."); }
    }
    void cancelConnect() {
        main.removeCallbacks(clientTimeout);
        if(pendingPeer!=null) { pendingPeer=null; stopScan(); resumeDiscovery(); }
        if (clientPipe != null) clientPipe.close();
        else if (client != null) { BluetoothGatt old=client; client=null; clientServicesDiscovered=false; try { old.disconnect(); old.close(); } catch(SecurityException ignored) { } resumeDiscovery(); }
    }
    void stopNearby() {
        available = false; main.removeCallbacks(scanWindow); main.removeCallbacks(scanEnd); main.removeCallbacks(rotate); main.removeCallbacks(resumeAdvertising);
        if(pendingPeer!=null) { pendingPeer=null; main.removeCallbacks(clientTimeout); listener.error("Nearby mode stopped. Request canceled."); }
        probes.clear(); probed.clear(); finishProbe(); stopScan(); stopAdvertising();
    }
    private AdvertiseData discoveryToken() {
        byte[] token = new byte[8]; random.nextBytes(token);
        return new AdvertiseData.Builder().addServiceData(new ParcelUuid(SERVICE),token).build();
    }
    private int advertisingDuration() {
        return (int)Math.min(12000,Math.max(1,(availabilityDeadline-SystemClock.elapsedRealtime())/10));
    }
    private void beginAdvertising() {
        if (!available || closed || !ready || advertising || busy()) return;
        if (availabilityDeadline-SystemClock.elapsedRealtime() < 1000) { listener.unavailable("Nearby availability window ended."); return; }
        try {
            if (advertisingSet != null) {
                advertising = true; advertisingSet.enableAdvertising(true,advertisingDuration(),0); return;
            }
            if (advertiseCallback != null) return; // One asynchronous start at a time.
            advertiser = adapter.getBluetoothLeAdvertiser();
            if (advertiser == null) { listener.unavailable("Bluetooth advertising is unavailable."); return; }
            advertiseCallback = freshAdvertiseCallback();
            AdvertisingSetParameters parameters = new AdvertisingSetParameters.Builder().setLegacyMode(true)
                    .setConnectable(true).setScannable(true).setInterval(AdvertisingSetParameters.INTERVAL_LOW)
                    .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_MEDIUM).build();
            AdvertiseData data = new AdvertiseData.Builder().addServiceUuid(new ParcelUuid(SERVICE)).build();
            advertiser.startAdvertisingSet(parameters,data,discoveryToken(),null,null,advertisingDuration(),0,advertiseCallback);
        } catch (SecurityException | IllegalStateException e) { listener.unavailable("Bluetooth advertising stopped. Check Nearby devices permission."); }
    }
    private void rotate() {
        if (closed || !availableNow() || advertisingSet == null) return;
        try { advertisingSet.setScanResponseData(discoveryToken()); }
        catch (SecurityException | IllegalStateException e) { listener.unavailable("Bluetooth advertising stopped."); return; }
        main.postDelayed(rotate,110000);
    }
    private void pauseAdvertising() {
        try { if (advertisingSet != null && advertising) advertisingSet.enableAdvertising(false,0,0); }
        catch (SecurityException | IllegalStateException ignored) { }
        advertising = false;
    }
    private void stopAdvertising() {
        AdvertisingSetCallback previous = advertiseCallback; advertiseCallback = null; advertisingSet = null; advertising = false;
        try { if (advertiser != null && previous != null) advertiser.stopAdvertisingSet(previous); }
        catch (SecurityException | IllegalStateException ignored) { }
    }
    private AdvertisingSetCallback freshAdvertiseCallback() {
        return new AdvertisingSetCallback() {
            @Override public void onAdvertisingSetStarted(AdvertisingSet set,int power,int status) { main.post(() -> {
                if (this != NearbyRadio.this.advertiseCallback || closed) return;
                if (status != 0) { listener.unavailable("Could not advertise F1rth (Bluetooth error " + status + ")."); return; }
                advertisingSet = set; advertising = true;
                if (!availableNow() || busy()) pauseAdvertising();
                main.removeCallbacks(rotate); main.postDelayed(rotate,110000);
            }); }
            @Override public void onAdvertisingEnabled(AdvertisingSet set,boolean enabled,int status) { main.post(() -> {
                if (this != NearbyRadio.this.advertiseCallback || set != advertisingSet || closed) return;
                if (status != 0) { listener.unavailable("Could not update Bluetooth availability."); return; }
                advertising = enabled;
                // Keep one advertising set/address across metadata connections. Deleting and
                // recreating a set rotates its private address and makes just-discovered peers stale.
                main.removeCallbacks(resumeAdvertising);
                if (!enabled && availableNow() && !busy()) main.postDelayed(resumeAdvertising,500);
            }); }
            @Override public void onAdvertisingSetStopped(AdvertisingSet set) { main.post(() -> {
                if (this != NearbyRadio.this.advertiseCallback || closed) return;
                advertisingSet = null; advertiseCallback = null; advertising = false;
                if (availableNow()) beginAdvertising();
            }); }
        };
    }
    private void scanWindow() {
        main.removeCallbacks(scanWindow);
        if (!availableNow() || closed) return;
        if (!busy()) {
            // Some controllers silently disable a connectable set after a connection; keep
            // the same set/address, but explicitly renew its bounded enabled state.
            advertising=false; beginAdvertising();
            // beginAdvertising() may synchronously stop Nearby if the window expired or failed.
            if (!availableNow() || closed || busy()) return;
            try {
                if (!scanning) {
                    int mode = foregroundUi ? ScanSettings.SCAN_MODE_BALANCED : ScanSettings.SCAN_MODE_LOW_POWER;
                    if (!startScanWithMode(mode)) return;
                }
                main.removeCallbacks(scanEnd); main.postDelayed(scanEnd, foregroundUi ? 6000 : 5000);
            } catch (SecurityException | IllegalStateException e) { listener.unavailable("Bluetooth scanning stopped. Check Nearby devices permission."); }
        } else main.postDelayed(scanWindow, 5000);
    }
    private boolean startScanWithMode(int mode) {
        stopScan();
        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) { listener.unavailable("Bluetooth scanning is unavailable."); return false; }
        long gen = ++scanGeneration;
        ScanCallback cb = createScanCallback(gen);
        activeScanCallback = cb;
        scanner.startScan(Collections.singletonList(new ScanFilter.Builder().setServiceUuid(new ParcelUuid(SERVICE)).build()),
                new ScanSettings.Builder().setScanMode(mode).build(), cb);
        scanning = true;
        return true;
    }
    private void stopScan() {
        scanGeneration++;
        ScanCallback previous = activeScanCallback;
        activeScanCallback = null;
        try { if (scanner != null && scanning && previous != null) scanner.stopScan(previous); } catch (SecurityException | IllegalStateException ignored) { }
        scanning = false;
    }
    private ScanCallback createScanCallback(long generation) {
        return new ScanCallback() {
            @Override public void onScanResult(int type, ScanResult result) {
                if (scanPending.incrementAndGet() > 64) { scanPending.decrementAndGet(); return; }
                main.post(() -> {
                    try {
                        if (generation != scanGeneration || !availableNow() || closed) return;
                        ScanRecord record=result.getScanRecord();
                        byte[] token=record==null ? null : record.getServiceData(new ParcelUuid(SERVICE));
                        if(token==null || token.length!=8) return;
                        if(pendingPeer!=null) {
                            // Tokens rotate independently of a still-current private address. Both
                            // are convenience locators only; Noise/pinned keys grant identity trust.
                            if(Arrays.equals(token,pendingPeer.token) || result.getDevice().getAddress().equals(pendingPeer.address())) openClient(result.getDevice());
                            return;
                        }
                        if(busy())return;
                        BluetoothDevice d = result.getDevice(); String id=Identity.hex(token); long now = SystemClock.elapsedRealtime();
                        Long previous = probed.get(id);
                        if (previous != null && now - previous < 45000) return;
                        if (probes.size() >= 16) return;
                        probed.put(id, now); while (probed.size() > 64) probed.remove(probed.keySet().iterator().next());
                        probes.add(new Candidate(d,token)); nextProbe();
                    } finally { scanPending.decrementAndGet(); }
                });
            }
            @Override public void onScanFailed(int error) {
                main.post(() -> {
                    if (generation != scanGeneration || !availableNow() || closed) return;
                    scanning = false; activeScanCallback = null;
                    listener.unavailable("Could not scan for F1rth (Bluetooth error " + error + ").");
                });
            }
        };
    }
    private void nextProbe() {
        if (probe != null || probes.isEmpty() || !availableNow() || busy()) return;
        probeCandidate=probes.removeFirst(); BluetoothDevice d=probeCandidate.device;
        try {
            probe = d.connectGatt(context, false, probeCallback, BluetoothDevice.TRANSPORT_LE);
            main.removeCallbacks(probeTimeout); main.postDelayed(probeTimeout, 5000);
            if (probe == null) finishProbe();
        } catch (SecurityException | IllegalStateException e) { finishProbe(); }
    }
    private void finishProbe() {
        main.removeCallbacks(probeTimeout);
        if(probeCandidate!=null)probed.put(Identity.hex(probeCandidate.token),SystemClock.elapsedRealtime()-40000);
        finishProbeConnection();
    }
    private void finishProbeConnection() {
        if (probe != null) { try { probe.disconnect(); probe.close(); } catch (SecurityException ignored) { } probe = null; }
        probeCandidate=null;
        if (!closed && available) main.post(this::nextProbe);
    }
    private final BluetoothGattCallback probeCallback = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt g, int status, int state) { main.post(() -> {
            if (g != probe) return;
            if (status == BluetoothGatt.GATT_SUCCESS && state == BluetoothProfile.STATE_CONNECTED) { if (!g.discoverServices()) finishProbe(); }
            else if (state == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) finishProbe();
        }); }
        @Override public void onServicesDiscovered(BluetoothGatt g, int status) { main.post(() -> {
            if (g != probe) return;
            BluetoothGattService s = g.getService(SERVICE);
            BluetoothGattCharacteristic info = s == null ? null : s.getCharacteristic(INFO);
            if (status != BluetoothGatt.GATT_SUCCESS || info == null || !g.readCharacteristic(info)) finishProbe();
        }); }
        @Override public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic c, int status) { read(g, c, c.getValue(), status); }
        @Override public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value, int status) { read(g, c, value, status); }
        private void read(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value, int status) { main.post(() -> {
            if (g != probe) return;
            boolean success=false;
            if (status == BluetoothGatt.GATT_SUCCESS && INFO.equals(c.getUuid()) && value != null && value.length <= 26) {
                String payload = new String(value, StandardCharsets.US_ASCII);
                if (payload.matches("3:[a-zA-Z0-9_.-]{1,24}")) {
                    success=true; probed.put(Identity.hex(probeCandidate.token),SystemClock.elapsedRealtime());
                    listener.found(new Peer(g.getDevice(),payload.substring(2),SystemClock.elapsedRealtime(),probeCandidate.token));
                }
            }
            if(success) { main.removeCallbacks(probeTimeout); finishProbeConnection(); } else finishProbe();
        }); }
    };
    private boolean metadataClient(BluetoothDevice d) {
        String address=d.getAddress();
        if (!serverDevices.contains(address) && serverDevices.size()>=4) return false;
        serverDevices.add(address);
        Runnable idle=() -> {
            if (server != null && (serverPipe == null || !serverPipe.device.equals(d)) && (clientPipe == null || !clientPipe.device.equals(d)))
                server.cancelConnection(d);
        };
        Runnable old=idleConnections.put(address,idle); if(old!=null)main.removeCallbacks(old);
        main.postDelayed(idle,15000); return true;
    }
    private final class ServerCallbacks extends BluetoothGattServerCallback {
        final long generation;
        ServerCallbacks(long generation) { this.generation=generation; }
        boolean current() { return !closed && generation==serverGeneration; }
        @Override public void onServiceAdded(int status, BluetoothGattService service) { main.post(() -> {
            if (!current()) return;
            if (status != BluetoothGatt.GATT_SUCCESS) { listener.unavailable("Could not register Bluetooth service."); return; }
            ready = true; if (available) { beginAdvertising(); scanWindow(); }
        }); }
        @Override public void onConnectionStateChange(BluetoothDevice d, int status, int state) { main.post(() -> {
            if (!current() || server == null) return;
            String a = d.getAddress();
            // Physical LE events can include a watch/headset or another app's connection.
            // Only clients reading/subscribing to our attributes are tracked or timed out.
            if (state == BluetoothProfile.STATE_DISCONNECTED) {
                serverDevices.remove(a); mtus.remove(a);
                Runnable idle = idleConnections.remove(a); if (idle != null) main.removeCallbacks(idle);
                // A physical GATT link may also carry a short metadata probe. Logical streams
                // end via CLOSE, write failure, or authenticated heartbeat—not this shared event.
                if (serverPipe == null) { advertising=false; beginAdvertising(); }
            }
        }); }
        @Override public void onMtuChanged(BluetoothDevice d, int mtu) { main.post(() -> {
            if(!current())return;
            mtus.put(d.getAddress(), Math.min(517, Math.max(23, mtu)));
            while(mtus.size()>32)mtus.remove(mtus.keySet().iterator().next());
            if (serverPipe != null && serverPipe.device.equals(d)) serverPipe.mtu = Math.min(517, Math.max(23, mtu));
        }); }
        @Override public void onCharacteristicReadRequest(BluetoothDevice d, int request, int offset, BluetoothGattCharacteristic c) { main.post(() -> {
            if (!current() || server == null) return;
            byte[] data = ("3:" + handle).getBytes(StandardCharsets.US_ASCII);
            if (!availableNow() || !INFO.equals(c.getUuid()) || offset < 0 || offset > data.length || !metadataClient(d))
                server.sendResponse(d, request, BluetoothGatt.GATT_FAILURE, offset, null);
            else server.sendResponse(d, request, BluetoothGatt.GATT_SUCCESS, offset, Arrays.copyOfRange(data, offset, data.length));
        }); }
        @Override public void onDescriptorReadRequest(BluetoothDevice d, int request, int offset, BluetoothGattDescriptor descriptor) { main.post(() -> {
            if (current() && server != null) server.sendResponse(d, request, BluetoothGatt.GATT_SUCCESS, 0,
                    serverPipe != null && serverPipe.device.equals(d) ? BluetoothGattDescriptor.ENABLE_INDICATION_VALUE : BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE);
        }); }
        @Override public void onDescriptorWriteRequest(BluetoothDevice d, int request, BluetoothGattDescriptor descriptor,
                boolean prepared, boolean response, int offset, byte[] value) { main.post(() -> {
            if (!current() || server == null) return;
            boolean valid = availableNow() && !closed && !prepared && response && offset == 0 && CCCD.equals(descriptor.getUuid())
                    && TX.equals(descriptor.getCharacteristic().getUuid()) && Arrays.equals(value, BluetoothGattDescriptor.ENABLE_INDICATION_VALUE)
                    && serverPipe == null && client == null && pendingPeer == null && (serverDevices.contains(d.getAddress()) || serverDevices.size()<4);
            if (!valid) { if (response) server.sendResponse(d, request, BluetoothGatt.GATT_FAILURE, 0, null); server.cancelConnection(d); return; }
            serverDevices.add(d.getAddress());
            Runnable idle = idleConnections.remove(d.getAddress()); if (idle != null) main.removeCallbacks(idle);
            serverPipe = new GattPipe(d, false, main, pipeTransport); serverPipe.mtu = mtus.getOrDefault(d.getAddress(), 23);
            server.sendResponse(d, request, BluetoothGatt.GATT_SUCCESS, 0, null);
            pauseAdvertising(); stopScan(); listener.incoming(serverPipe);
        }); }
        @Override public void onCharacteristicWriteRequest(BluetoothDevice d, int request, BluetoothGattCharacteristic c,
                boolean prepared, boolean response, int offset, byte[] value) {
            GattPipe sourcePipe=serverPipe;
            if(!current())return;
            if(writeCallbacksPending.incrementAndGet()>64) {
                writeCallbacksPending.decrementAndGet();
                if(sourcePipe!=null && sourcePipe.device.equals(d))sourcePipe.close();
                return;
            }
            main.post(() -> {
                try {
                    if(!current() || server==null)return;
                    GattPipe p=serverPipe;
                    boolean valid=p!=null && p.device.equals(d) && RX.equals(c.getUuid()) && !prepared && response && offset==0 && p.offer(value);
                    if(!valid && p!=null && p.device.equals(d))p.close();
                    if(response)server.sendResponse(d,request,valid ? BluetoothGatt.GATT_SUCCESS : BluetoothGatt.GATT_FAILURE,0,null);
                    if(!valid)server.cancelConnection(d);
                } finally { writeCallbacksPending.decrementAndGet(); }
            });
        }
        @Override public void onExecuteWrite(BluetoothDevice d, int request, boolean execute) { main.post(() -> { if (current() && server != null) server.sendResponse(d, request, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, 0, null); }); }
        @Override public void onNotificationSent(BluetoothDevice d,int status) {
            // Serialize callback ownership with retirement/new registration on main.
            main.post(() -> { if(!current())return; GattPipe p=serverPipe; if(p!=null && p.device.equals(d))p.sent(status); });
        }
    }
    private final BluetoothGattCallback clientCallback = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt g, int status, int state) { main.post(() -> {
            if (g != client) return;
            if (status == BluetoothGatt.GATT_SUCCESS && state == BluetoothProfile.STATE_CONNECTED) { if (!g.discoverServices()) connectionFailed("Could not discover this peer's services."); }
            else if (state == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                boolean wasReady = clientReady;
                if(!wasReady)connectionFailed("Peer declined or disconnected before the request completed.");
                else if(clientPipe!=null)clientPipe.close();
                else { g.close(); client=null; resumeDiscovery(); }
            }
        }); }
        @Override public void onServicesDiscovered(BluetoothGatt g, int status) { main.post(() -> {
            if (g != client) return;
            BluetoothGattService s = g.getService(SERVICE);
            if (status != BluetoothGatt.GATT_SUCCESS || s == null || s.getCharacteristic(RX) == null || s.getCharacteristic(TX) == null) { cancelConnect(); listener.error("This peer doesn't support F1rth 0.3 PQ. Update both phones."); return; }
            clientServicesDiscovered = true;
            if (!g.requestMtu(185)) subscribe(g, 23);
        }); }
        @Override public void onMtuChanged(BluetoothGatt g, int mtu, int status) { main.post(() -> { if (g == client && clientServicesDiscovered && clientPipe == null) subscribe(g, status == BluetoothGatt.GATT_SUCCESS ? mtu : 23); }); }
        private void subscribe(BluetoothGatt g, int mtu) {
            BluetoothGattCharacteristic c = g.getService(SERVICE).getCharacteristic(TX);
            BluetoothGattDescriptor descriptor = c.getDescriptor(CCCD);
            if (descriptor == null || !g.setCharacteristicNotification(c, true)) { connectionFailed("This peer cannot accept a chat subscription."); return; }
            clientPipe = new GattPipe(g.getDevice(), true, main, pipeTransport); clientPipe.mtu = Math.min(517, Math.max(23, mtu));
            Runnable idle = idleConnections.remove(g.getDevice().getAddress()); if (idle != null) main.removeCallbacks(idle);
            descriptor.setValue(BluetoothGattDescriptor.ENABLE_INDICATION_VALUE);
            if (!g.writeDescriptor(descriptor)) { cancelConnect(); listener.error("Could not request this phone."); }
        }
        @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor descriptor, int status) { main.post(() -> {
            if (g != client || clientPipe == null) return;
            main.removeCallbacks(clientTimeout);
            if (status != BluetoothGatt.GATT_SUCCESS || !CCCD.equals(descriptor.getUuid()) || clientPipe.ended.get()) { cancelConnect(); listener.error("Peer is unavailable, declined, or already chatting."); return; }
            clientReady = true; listener.connected(clientPipe);
        }); }
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) { changed(g, c, c.getValue()); }
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value) { changed(g, c, value); }
        private void changed(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value) {
            GattPipe p = clientPipe;
            if (g == client && p != null && TX.equals(c.getUuid()) && !p.offer(value)) p.close();
        }
        @Override public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) { GattPipe p = clientPipe; if (g == client && p != null && RX.equals(c.getUuid())) p.sent(status); }
    };
    private final GattPipe.Transport pipeTransport = new GattPipe.Transport() {
        @Override public boolean isActive(GattPipe pipe) {
            return !closed && (clientPipe == pipe || serverPipe == pipe);
        }
        @Override public boolean sendChunk(GattPipe pipe, byte[] chunk) {
            if (closed) return false;
            if (pipe.initiator) {
                BluetoothGatt g = client;
                BluetoothGattService s = g == null ? null : g.getService(SERVICE);
                BluetoothGattCharacteristic c = s == null ? null : s.getCharacteristic(RX);
                if (c == null) return false;
                c.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
                c.setValue(chunk);
                return g.writeCharacteristic(c);
            }
            if (server == null || tx == null) return false;
            tx.setValue(chunk);
            return server.notifyCharacteristicChanged(pipe.device, tx, true);
        }
        @Override public void onClosed(GattPipe pipe) { listener.closed(pipe); }
        @Override public void closeTransport(GattPipe pipe) {
            if (clientPipe == pipe) {
                clientPipe = null;
                clientServicesDiscovered = false;
                if (client != null) {
                    try { client.disconnect(); client.close(); } catch (SecurityException ignored) { }
                    client = null;
                }
            }
            if (serverPipe == pipe) {
                serverPipe = null;
                if (server != null) try { server.cancelConnection(pipe.device); } catch (SecurityException ignored) { }
                retireServer();
            }
            resumeDiscovery();
        }
    };
    @Override public void close() {
        // Send a best-effort synchronous CLOSE before clearing pending callbacks and tearing down GATT.
        GattPipe sp = serverPipe, cp = clientPipe;
        if (sp != null) sp.sendImmediateCloseBestEffort();
        if (cp != null) cp.sendImmediateCloseBestEffort();
        closed = true; stopNearby(); main.removeCallbacksAndMessages(null);
        if (sp != null) sp.close(); if (cp != null) cp.close();
        clientServicesDiscovered = false;
        if (client != null) { try { client.disconnect(); client.close(); } catch (SecurityException ignored) { } client = null; }
        retireServer();
    }
}
