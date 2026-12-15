package app.f1rth;

import android.Manifest;
import android.app.*;
import android.bluetooth.BluetoothAdapter;
import android.content.*;
import android.content.pm.*;
import android.os.*;
import app.f1rth.core.Identity;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** User-started, timed foreground availability. Never starts at boot or persists chat history. */
public final class NearbyService extends Service implements NearbyRadio.Listener, BluetoothLink.Listener {
    static final String START = "app.f1rth.START_NEARBY", STOP = "app.f1rth.STOP_NEARBY";
    private static final int ONGOING = 101, ARRIVAL = 102, REQUEST = 103;
    interface Ui extends BluetoothLink.Listener { void nearbyChanged(); void nearbyError(String message); }
    final class LocalBinder extends Binder { NearbyService service() { return NearbyService.this; } }
    private final IBinder binder = new LocalBinder();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService identityIo = Executors.newSingleThreadExecutor(r -> new Thread(r, "f1rth-identity"));
    private final LinkedHashMap<String, NearbyRadio.Peer> peers = new LinkedHashMap<>();
    private final LinkedHashMap<String, Long> alerts = new LinkedHashMap<>();
    private Ui ui;
    private NearbyRadio radio;
    private BluetoothLink link;
    private IdentityStore store;
    private PowerManager.WakeLock wakeLock;
    private String error, requestName;
    private boolean active, arrivalAlerts, destroyed, identityLoaded;
    private long availabilityGeneration;
    private Intent pendingStart;
    private long pendingStartGeneration;
    private long expires, lastAlert;
    private boolean registered;
    private final Runnable expiration = this::stopNearby;
    private final Runnable tick = new Runnable() { @Override public void run() {
        if (!active) return;
        if (!visibleNotificationAllowed()) { stopNearby(); error("Nearby mode stopped because its notification is disabled."); return; }
        if (SystemClock.elapsedRealtime() >= expires) { stopNearby(); return; }
        notifications().notify(ONGOING, ongoing()); prune(); if (ui != null) ui.nearbyChanged(); main.postDelayed(this, 15000);
    } };
    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) disconnect();
            else if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(intent.getAction())) {
                android.bluetooth.BluetoothManager manager = getSystemService(android.bluetooth.BluetoothManager.class);
                try {
                    if (manager == null || manager.getAdapter() == null || !manager.getAdapter().isEnabled()) { disconnect(); stopNearby(); error("Bluetooth is off."); }
                } catch (SecurityException e) { disconnect(); stopNearby(); error("Nearby devices permission was revoked."); }
            }
        }
    };
    @Override public void onCreate() {
        super.onCreate();
        wakeLock = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"F1rth:Nearby");
        wakeLock.setReferenceCounted(false);
        notifications().createNotificationChannel(new NotificationChannel("nearby", "Nearby mode", NotificationManager.IMPORTANCE_LOW));
        notifications().createNotificationChannel(new NotificationChannel("peers", "Nearby peers and requests", NotificationManager.IMPORTANCE_DEFAULT));
        radio = new NearbyRadio(this, this);
        // Load/decrypt or generate the local identity off the main thread to avoid cold-start jank.
        identityIo.execute(() -> {
            try {
                IdentityStore opened = IdentityStore.openShared(getApplicationContext());
                main.post(() -> {
                    if (destroyed) return;
                    store = opened;
                    link = new BluetoothLink(opened, NearbyService.this);
                    identityLoaded = true;
                    if (ui != null) ui.nearbyChanged();
                    if (pendingStart != null && pendingStartGeneration == availabilityGeneration) {
                        Intent deferred = pendingStart;
                        pendingStart = null;
                        startAvailability(deferred);
                    } else {
                        pendingStart = null;
                    }
                });
            } catch (Exception e) {
                main.post(() -> {
                    if (destroyed) return;
                    identityLoaded = true;
                    pendingStart = null;
                    error("Local identity could not be opened. Chat is disabled; existing keys were not replaced. Check device storage and try again.");
                });
            }
        });
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF); filter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        // Bluetooth state broadcasts can originate from the privileged Bluetooth UID,
        // not just system UID. Keep EXPORTED for these protected system actions; do not
        // accept custom/unprotected actions or trust extras over the actual adapter state.
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED); else registerReceiver(receiver, filter);
        registered = true;
    }
    @Override public IBinder onBind(Intent intent) { return binder; }
    void attach(Ui listener) {
        if (ui != null && ui != listener) disconnect();
        ui = listener;
        if (radio != null) radio.setForegroundUi(true);
        if (active && SystemClock.elapsedRealtime() >= expires) stopNearby();
        if (error != null) ui.nearbyError(error); ui.nearbyChanged();
        notifications().cancel(REQUEST);
        if (link != null && link.pendingRequest()) ui.incoming(requestName == null ? "Nearby F1rth peer" : requestName);
    }
    void detach(Ui listener) { if (ui == listener) { ui = null; if (radio != null) radio.setForegroundUi(false); disconnect(); } }
    IdentityStore.Snapshot identitySnapshot() { return store == null ? null : store.snapshot(); }
    boolean identityLoading() { return !identityLoaded; }
    void saveHandleAndStart(String handle, int minutes, boolean alerts) {
        IdentityStore currentStore = store;
        if (currentStore == null) {
            error("Local identity is not ready. Try again in a moment.");
            return;
        }
        String clean = Identity.handle(handle);
        long gen = ++availabilityGeneration;
        identityIo.execute(() -> {
            try {
                currentStore.setHandle(clean);
                main.post(() -> {
                    if (destroyed || gen != availabilityGeneration) return;
                    startService(new Intent(this, NearbyService.class)
                            .setAction(START).putExtra("minutes", minutes).putExtra("alerts", alerts).putExtra("generation", gen));
                });
            } catch (Exception e) {
                main.post(() -> {
                    if (!destroyed && gen == availabilityGeneration) error("Nearby mode could not save your handle. Check local storage.");
                });
            }
        });
    }
    void forgetContact(String key, Runnable onSuccess, Runnable onFailure) {
        IdentityStore currentStore = store;
        if (currentStore == null) {
            if (onFailure != null) onFailure.run();
            return;
        }
        identityIo.execute(() -> {
            try {
                currentStore.forget(key);
                main.post(() -> { if (!destroyed && onSuccess != null) onSuccess.run(); });
            } catch (Exception e) {
                main.post(() -> { if (!destroyed && onFailure != null) onFailure.run(); });
            }
        });
    }
    boolean active() { return active && SystemClock.elapsedRealtime() < expires; }
    boolean busy() { return link != null && link.busy() || radio != null && radio.busy(); }
    int remainingMinutes() { return Math.max(0, (int) Math.ceil((expires-SystemClock.elapsedRealtime()) / 60000.0)); }
    List<NearbyRadio.Peer> peers() { prune(); return new ArrayList<>(peers.values()); }
    NearbyRadio.Peer peerById(String id) { prune(); return peers.get(id); }
    private void prune() { long now = SystemClock.elapsedRealtime(); peers.values().removeIf(peer -> now-peer.seen > 90000); }
    @Override public int onStartCommand(Intent intent, int flags, int id) {
        if (intent == null || STOP.equals(intent.getAction())) { pendingStart = null; stopNearby(); return START_NOT_STICKY; }
        if (!START.equals(intent.getAction())) { stopSelf(); return START_NOT_STICKY; }
        long intentGen = intent.getLongExtra("generation", -1L);
        if (intentGen >= 0 && intentGen != availabilityGeneration) return START_NOT_STICKY;
        if (!identityLoaded) {
            pendingStart = new Intent(intent);
            pendingStartGeneration = intentGen >= 0 ? intentGen : ++availabilityGeneration;
            return START_NOT_STICKY;
        }
        startAvailability(intent);
        return START_NOT_STICKY;
    }
    private void startAvailability(Intent intent) {
        if (!visibleNotificationAllowed()) {
            error("Allow notifications to use background Nearby mode."); stopNearby(); return;
        }
        int minutes = intent.getIntExtra("minutes", 30);
        if (minutes != 15 && minutes != 30 && minutes != 60) minutes = 30;
        expires = SystemClock.elapsedRealtime()+minutes*60000L;
        arrivalAlerts = intent.getBooleanExtra("alerts", true); active = true;
        try {
            startForeground(ONGOING, ongoing(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            if (store == null || radio == null) throw new IllegalStateException();
            if (wakeLock.isHeld()) wakeLock.release();
            wakeLock.acquire(minutes*60000L+1000); // Bounded, screen-off CPU lease; never acquired by opening the app.
            radio.start(store.handle(),expires); error = null;
            main.removeCallbacks(expiration); main.postDelayed(expiration, Math.max(1,expires-SystemClock.elapsedRealtime()));
            main.removeCallbacks(tick); main.post(tick); if (ui != null) ui.nearbyChanged();
        } catch (Exception e) { error("Nearby mode could not start. Check Bluetooth permissions, notification permission and BLE advertising support."); stopNearby(); }
    }
    void stopNearby() {
        availabilityGeneration++; pendingStart = null;
        active = false; expires = 0; peers.clear();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        main.removeCallbacks(expiration); main.removeCallbacks(tick);
        // Availability may end while an already-ready foreground chat continues. It
        // must never leave an unaccepted request/unfinished handshake actionable.
        boolean pendingTransport = radio != null && radio.busy() && (link == null || !link.busy());
        if(link!=null)link.cancelUnready();
        if (radio != null) { radio.stopNearby(); if(link==null || !link.conversationReady())radio.cancelConnect(); }
        stopForeground(STOP_FOREGROUND_REMOVE); notifications().cancel(ARRIVAL); notifications().cancel(REQUEST);
        if (pendingTransport && ui != null) ui.ended("Nearby mode stopped. Pending request canceled.");
        else if (ui != null) ui.nearbyChanged();
        stopSelf();
    }
    void connect(NearbyRadio.Peer peer) throws Exception {
        if (ui == null || radio == null || !active()) throw new IllegalStateException("Enable Nearby mode first.");
        error = null; radio.connect(peer);
    }
    void accept() { if(ui!=null && link!=null && active())link.accept(); else disconnect(); }
    void approve(boolean verified) { if(ui!=null && link!=null && active())link.approve(verified); else disconnect(); }
    void rememberVerified() { if (ui != null && link != null) link.rememberVerified(); }
    BluetoothLink.SendStatus send(long localId, String text) {
        if (ui == null || link == null) return BluetoothLink.SendStatus.NOT_READY;
        return link.send(localId, text);
    }
    void disconnect() {
        boolean owned=link!=null && link.disconnect();
        if(radio!=null)radio.cancelConnect(); notifications().cancel(REQUEST);
        if(!owned && ui!=null)ui.ended("Request canceled. Messages cleared.");
    }
    @Override public void found(NearbyRadio.Peer peer) {
        if (!active()) return;
        boolean fresh = !peers.containsKey(peer.id());
        peers.values().removeIf(previous -> previous.address().equals(peer.address()) && !previous.id().equals(peer.id()));
        peers.put(peer.id(),peer);
        while (peers.size() > 32) peers.remove(peers.keySet().iterator().next());
        if (ui != null) ui.nearbyChanged();
        else if (arrivalAlerts && fresh) {
            long now = SystemClock.elapsedRealtime(); Long previous = alerts.get(peer.handle);
            if (lastAlert != 0 && now-lastAlert < 90000 || previous != null && now-previous < 300000) return;
            alerts.put(peer.handle, now); while (alerts.size() > 64) alerts.remove(alerts.keySet().iterator().next()); lastAlert = now;
            Notification publicVersion = basic("peers", "A F1rth user is nearby", "Open F1rth to see who's available.").build();
            Notification notification = basic("peers", "A F1rth user is nearby", "Open F1rth to see who's available.")
                    .setPublicVersion(publicVersion).setAutoCancel(true).setOnlyAlertOnce(true).build();
            notifications().notify(ARRIVAL, notification);
        }
    }
    @Override public void incoming(NearbyRadio.Pipe pipe) {
        if (!active() || link == null) { pipe.close(); return; }
        NearbyRadio.Peer peer = null;
        for(NearbyRadio.Peer candidate:peers.values()) if(candidate.address().equals(pipe.address())) { peer=candidate; break; }
        link.incoming(pipe, peer == null ? "Nearby F1rth peer" : "@" + peer.handle + " (not verified)");
    }
    @Override public void connected(NearbyRadio.Pipe pipe) {
        if (ui == null || link == null || !active()) { pipe.close(); return; }
        link.connected(pipe);
    }
    @Override public void closed(NearbyRadio.Pipe pipe) {
        boolean handled = link != null && link.transportClosed(pipe);
        if (!handled && pipe.initiator && ui != null) error("Peer left before the request completed.");
    }
    @Override public void error(String message) {
        error = message;
        if (ui != null) {
            ui.nearbyError(message);
            if (link != null && !link.busy()) ui.ended(message + " Messages cleared.");
        }
    }
    @Override public void unavailable(String message) { stopNearby(); error(message); }
    @Override public void incoming(String name) {
        requestName = name;
        if (ui != null) ui.incoming(name);
        else {
            notifications().notify(REQUEST, basic("peers", "Nearby chat request", "Open F1rth to accept or decline. Identity not verified.").setAutoCancel(true).build());
        }
    }
    @Override public void verifying(BluetoothLink.Info info) { if (ui != null) ui.verifying(info); else disconnect(); }
    @Override public void ready(BluetoothLink.Info info) { if (ui != null && active()) ui.ready(info); else disconnect(); }
    @Override public void trustUpdated(BluetoothLink.Info info) { if (ui != null) ui.trustUpdated(info); else disconnect(); }
    @Override public void received(String text) { if (ui != null) ui.received(text); else disconnect(); }
    @Override public void sent(long localId, long id, String text) { if (ui != null) ui.sent(localId, id, text); }
    @Override public void delivered(long id) { if (ui != null) ui.delivered(id); }
    @Override public void ended(String reason) { requestName = null; notifications().cancel(REQUEST); if (ui != null) ui.ended(reason); }
    private NotificationManager notifications() { return getSystemService(NotificationManager.class); }
    private boolean visibleNotificationAllowed() {
        if (!notifications().areNotificationsEnabled()) return false;
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false;
        NotificationChannel channel = notifications().getNotificationChannel("nearby");
        return channel != null && channel.getImportance() != NotificationManager.IMPORTANCE_NONE;
    }
    private PendingIntent open() { return PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE); }
    private Notification.Builder basic(String channel, String title, String text) {
        return new Notification.Builder(this, channel).setSmallIcon(R.drawable.ic_notification).setContentTitle(title)
                .setContentText(text).setContentIntent(open()).setVisibility(Notification.VISIBILITY_PRIVATE).setLocalOnly(true);
    }
    private Notification ongoing() {
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, NearbyService.class).setAction(STOP), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = basic("nearby", "F1rth · Nearby mode active", "Looking for F1rth peers · " + remainingMinutes() + " min left")
                .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
                .addAction(new Notification.Action.Builder(null, "Open F1rth", open()).build())
                .addAction(new Notification.Action.Builder(null, "Stop nearby", stop).build());
        builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        return builder.build();
    }
    @Override public void onDestroy() {
        destroyed = true; pendingStart = null;
        if (registered) unregisterReceiver(receiver);
        active = false; main.removeCallbacksAndMessages(null); ui = null;
        identityIo.shutdownNow();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        if (link != null) link.destroy(); if (radio != null) radio.close();
        notifications().cancel(ONGOING); notifications().cancel(ARRIVAL); notifications().cancel(REQUEST);
        super.onDestroy();
    }
}
