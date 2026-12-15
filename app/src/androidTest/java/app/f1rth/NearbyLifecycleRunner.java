package app.f1rth;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.os.*;
import android.service.notification.StatusBarNotification;
import java.lang.reflect.Field;

/** Emulator/device instrumentation of opt-in service lifetime. Expiry is triggered, not waited out. */
public final class NearbyLifecycleRunner extends Instrumentation {
    private int checks;
    private void check(boolean value, String label) { if (!value) throw new AssertionError(label); checks++; }
    @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }
    private NearbyService service(MainActivity activity) throws Exception {
        Field field = MainActivity.class.getDeclaredField("service"); field.setAccessible(true); return (NearbyService) field.get(activity);
    }
    private boolean awake(NearbyService service) throws Exception {
        Field field=NearbyService.class.getDeclaredField("wakeLock"); field.setAccessible(true);
        return ((PowerManager.WakeLock)field.get(service)).isHeld();
    }
    private void waitActive(NearbyService service, boolean active) throws Exception {
        long until = SystemClock.elapsedRealtime()+10000;
        while (SystemClock.elapsedRealtime()<until) {
            boolean[] state = new boolean[1]; runOnMainSync(() -> state[0] = service.active());
            if (state[0] == active) return; Thread.sleep(100);
        }
        throw new AssertionError("Availability did not become " + active);
    }
    @Override public void onStart() {
        Bundle results = new Bundle(); MainActivity activity = null; NearbyService nearby = null;
        int resultCode = Activity.RESULT_CANCELED;
        try {
            Context context = getTargetContext();
            ServiceInfo info = context.getPackageManager().getServiceInfo(new ComponentName(context,NearbyService.class),0);
            check(!info.exported,"Nearby service is private");
            check((info.flags & ServiceInfo.FLAG_STOP_WITH_TASK) != 0,"Removing task stops service by manifest policy");
            PackageInfo pkg = context.getPackageManager().getPackageInfo(context.getPackageName(),PackageManager.GET_RECEIVERS);
            check(pkg.receivers == null || pkg.receivers.length == 0,"No boot or persistent manifest receiver");
            activity = (MainActivity) startActivitySync(new Intent(context,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            for (int i=0;i<100 && nearby==null;i++) { waitForIdleSync(); nearby=service(activity); if (nearby==null) Thread.sleep(50); }
            if (nearby==null) throw new AssertionError("Activity did not bind");
            final NearbyService s = nearby; final MainActivity a = activity;
            for (int i=0;i<100 && s.identityLoading();i++) Thread.sleep(50);
            check(s.identitySnapshot() != null,"Async identity initialization completes cleanly");
            check(!s.active(),"Opening app does not start advertising/scanning automatically");
            check(!awake(s),"Opening app does not acquire a CPU wake lease");
            context.startService(new Intent(context,NearbyService.class).setAction(NearbyService.START).putExtra("minutes",15).putExtra("alerts",true));
            waitActive(s,true); Thread.sleep(300); waitForIdleSync();
            check(s.remainingMinutes()>=14 && s.remainingMinutes()<=15,"Explicit availability gets a bounded deadline");
            check(awake(s),"Explicit Nearby mode holds a bounded screen-off CPU lease");
            runOnMainSync(() -> {
                int restart = s.onStartCommand(new Intent(context,NearbyService.class).setAction(NearbyService.START).putExtra("minutes",0),0,0);
                check(restart == Service.START_NOT_STICKY,"Service does not request automatic restart");
                check(s.remainingMinutes()>=29 && s.remainingMinutes()<=30,"Invalid duration falls back to bounded 30 minutes");
                s.detach(a); check(s.active(),"Background discovery survives listener detachment");
                android.bluetooth.BluetoothAdapter adapter = context.getSystemService(android.bluetooth.BluetoothManager.class).getAdapter();
                s.found(new NearbyRadio.Peer(adapter.getRemoteDevice("00:11:22:33:44:55"),"qa-sensitive-handle",SystemClock.elapsedRealtime()));
            });
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            check(manager.areNotificationsEnabled(),"Notifications permitted for lifecycle test");
            // Notification enqueueing is asynchronous in system_server, even after notify() returns.
            for (int i=0;i<100;i++) { if (manager.getActiveNotifications().length>=2) break; Thread.sleep(50); }
            boolean arrival = false, ongoing = false;
            for (StatusBarNotification n : manager.getActiveNotifications()) {
                if (n.getId()==101) { ongoing=true; check((n.getNotification().flags & Notification.FLAG_ONGOING_EVENT)!=0,"Ongoing availability notification"); }
                if (n.getId()==102) {
                    arrival=true; String title=n.getNotification().extras.getString(Notification.EXTRA_TITLE);
                    String body=n.getNotification().extras.getString(Notification.EXTRA_TEXT);
                    check(title.equals("A F1rth user is nearby"),"Arrival notification is generic");
                    check(!body.contains("qa-sensitive-handle"),"No handle in notification body");
                    check(n.getNotification().visibility==Notification.VISIBILITY_PRIVATE,"Private notification visibility");
                }
            }
            check(ongoing && arrival,"Foreground notification and background arrival alert delivered (active="+s.active()+", count="+manager.getActiveNotifications().length+")");
            Field expiration=NearbyService.class.getDeclaredField("expiration"); expiration.setAccessible(true);
            Runnable expire=(Runnable) expiration.get(s);
            runOnMainSync(() -> { s.attach(a); expire.run(); }); waitActive(s,false); waitForIdleSync();
            for (int i=0;i<100 && manager.getActiveNotifications().length>0;i++) Thread.sleep(50);
            check(manager.getActiveNotifications().length==0,"Expiry callback removes discovery notifications");
            check(!awake(s),"Expiry releases the CPU wake lease");
            context.startService(new Intent(context,NearbyService.class).setAction(NearbyService.START).putExtra("minutes",15)); waitActive(s,true); waitForIdleSync();
            for (int i=0;i<100 && manager.getActiveNotifications().length==0;i++) Thread.sleep(50);
            PendingIntent stop=null;
            for (StatusBarNotification n : manager.getActiveNotifications()) if (n.getId()==101)
                for (Notification.Action action : n.getNotification().actions) if (action.title.toString().equals("Stop nearby")) stop=action.actionIntent;
            check(stop!=null,"Ongoing notification exposes explicit Stop action"); stop.send(); waitActive(s,false);
            check(!s.active(),"Notification Stop ends availability");
            check(!awake(s),"Notification Stop releases the CPU wake lease");
            results.putString("stream","\nPASS: "+checks+" Nearby lifecycle/notification assertions. Expiry was triggered through its scheduled callback; no real 15-minute wait.\n");
            resultCode = Activity.RESULT_OK;
        } catch (Throwable e) {
            results.putString("stream","\nFAIL: "+android.util.Log.getStackTraceString(e));
        } finally {
            final NearbyService s=nearby; final MainActivity a=activity;
            runOnMainSync(() -> { if(s!=null)s.stopNearby(); if(a!=null)a.finish(); });
        }
        finish(resultCode,results);
    }
}
