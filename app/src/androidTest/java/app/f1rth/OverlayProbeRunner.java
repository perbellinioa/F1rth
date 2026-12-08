package app.f1rth;

import android.app.*;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;

/** Test-only foreground window fixture. Not included in release; no simulated Bluetooth claims. */
public class OverlayProbeRunner extends Instrumentation {
    private boolean unprotectedControl;
    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        unprotectedControl = "true".equals(args.getString("unprotected_control"));
        start();
    }
    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            if (unprotectedControl && Build.VERSION.SDK_INT >= 31)
                throw new IllegalArgumentException("Unprotected control only valid on pre-31 QA emulator");
            MainActivity activity = (MainActivity) startActivitySync(new Intent(getTargetContext(), MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            final AlertDialog[] dialog = new AlertDialog[1];
            runOnMainSync(() -> {
                AlertDialog.Builder builder = new AlertDialog.Builder(activity).setTitle("Overlay verification fixture")
                        .setMessage("TEST ONLY · no Bluetooth session\n1234 5678 9ABC DEF0 1234 5678 9ABC DEF0")
                        .setPositiveButton("Approve test", (d,w) -> activity.ended("QA clean approval accepted"));
                if (unprotectedControl) { dialog[0] = builder.create(); dialog[0].show(); }
                else dialog[0] = SecureUi.show(builder);
            });
            waitForIdleSync();
            Bundle ready = new Bundle(); ready.putString("stream", "PROBE_READY\n"); sendStatus(0, ready);
            Thread.sleep(45000); // host tests the actual touch path; no app-private broadcast hooks.
            runOnMainSync(() -> { dialog[0].dismiss(); activity.finish(); });
            result.putString("stream", "Fixture closed normally. Host assertions are separate.\n");
            finish(Activity.RESULT_OK,result);
        } catch (Throwable e) {
            result.putString("stream", "FAIL: "+android.util.Log.getStackTraceString(e));
            finish(Activity.RESULT_CANCELED,result);
        }
    }
}
