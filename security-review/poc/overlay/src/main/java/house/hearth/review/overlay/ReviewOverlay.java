package house.hearth.review.overlay;
import android.app.Service;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.os.IBinder;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.TextView;
/** QA-only tapjacking probe. No source, messages, Bluetooth, or keys are accessed. */
public class ReviewOverlay extends Service {
    private WindowManager manager; private TextView banner, second;
    @Override public void onCreate() {
        super.onCreate(); manager = getSystemService(WindowManager.class); banner = new TextView(this);
        banner.setText("UNRELATED APP: SECURITY REVIEW OVERLAY\nCounterfeit comparison display\n0000 0000 0000 0000 0000 0000 0000 0000");
        banner.setTextSize(26); banner.setTextColor(0xff990000); banner.setBackgroundColor(0xffffffff);
        banner.setGravity(Gravity.CENTER);
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(-1,-1,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT);
        // Android 12+ normally permits pass-through touches at combined opacity <= 0.8.
        p.alpha=0.75f; p.gravity=Gravity.TOP|Gravity.START;
        manager.addView(banner,p);
    }
    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        WindowManager.LayoutParams p = (WindowManager.LayoutParams) banner.getLayoutParams();
        p.alpha = intent == null ? 0.75f : intent.getFloatExtra("alpha", 0.75f);
        manager.updateViewLayout(banner, p);
        boolean two = intent != null && intent.getBooleanExtra("second", false);
        if (two && second == null) {
            second = new TextView(this); second.setText("SECOND OVERLAY: OS OCCLUSION CONTROL");
            second.setBackgroundColor(0xffffffff);
            WindowManager.LayoutParams q = new WindowManager.LayoutParams(); q.copyFrom(p);
            manager.addView(second, q);
        } else if (!two && second != null) { manager.removeView(second); second = null; }
        return START_NOT_STICKY;
    }
    @Override public void onDestroy() {
        if (second != null) manager.removeView(second);
        if (banner != null) manager.removeView(banner);
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent i) { return null; }
}
