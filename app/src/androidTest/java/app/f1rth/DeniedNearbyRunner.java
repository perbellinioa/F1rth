package app.f1rth;

import android.app.*;
import android.content.*;
import android.os.*;
import java.lang.reflect.Field;

/** Run on a disposable API-35 debug install with POST_NOTIFICATIONS deliberately not granted. */
public final class DeniedNearbyRunner extends Instrumentation {
    @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }
    @Override public void onStart() {
        Bundle result=new Bundle(); MainActivity activity=null; int code=Activity.RESULT_CANCELED;
        try {
            Context c=getTargetContext(); NotificationManager manager=c.getSystemService(NotificationManager.class);
            if(manager.areNotificationsEnabled())throw new AssertionError("Test requires denied notification permission");
            activity=(MainActivity)startActivitySync(new Intent(c,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            Field serviceField=MainActivity.class.getDeclaredField("service"); serviceField.setAccessible(true);
            NearbyService s=null;
            for(int i=0;i<100 && s==null;i++) { waitForIdleSync(); s=(NearbyService)serviceField.get(activity); if(s==null)Thread.sleep(50); }
            if(s==null)throw new AssertionError("No bound service");
            // Exactly the production launch path: a foreground Activity starts a normal
            // service, which promotes only after prerequisites pass. No FGS-start obligation.
            c.startService(new Intent(c,NearbyService.class).setAction(NearbyService.START).putExtra("minutes",15));
            Thread.sleep(15000); waitForIdleSync();
            if(s.active())throw new AssertionError("Invisible availability started");
            Field wake=NearbyService.class.getDeclaredField("wakeLock");wake.setAccessible(true);
            if(((PowerManager.WakeLock)wake.get(s)).isHeld())throw new AssertionError("Denied start held wake lease");
            if(activity.isFinishing())throw new AssertionError("Foreground Activity closed");
            result.putString("stream","\nPASS: denied notification startup stays inactive, holds no CPU lease, and survives 15 seconds with notification permission denied (API 35).\n");
            code=Activity.RESULT_OK;
        } catch(Throwable e) { result.putString("stream","\nFAIL: "+android.util.Log.getStackTraceString(e)); }
        finally { MainActivity a=activity; if(a!=null)runOnMainSync(a::finish); }
        finish(code,result);
    }
}
