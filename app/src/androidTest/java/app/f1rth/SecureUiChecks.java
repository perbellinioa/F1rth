package app.f1rth;

import android.app.AlertDialog;
import android.app.Instrumentation;
import android.os.Build;
import android.os.SystemClock;
import android.view.*;
import android.widget.Button;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** Regression checks for full/partial overlays and mid-gesture overlay changes. No Bluetooth mocking. */
final class SecureUiChecks {
    private int checks;
    private void check(boolean value, String label) {
        if (!value) throw new AssertionError(label);
        checks++;
    }
    private static boolean touch(Window.Callback callback, int action, int flags, float x, float y) {
        long now = SystemClock.uptimeMillis();
        MotionEvent.PointerProperties pointer = new MotionEvent.PointerProperties();
        pointer.id = 0; pointer.toolType = MotionEvent.TOOL_TYPE_FINGER;
        MotionEvent.PointerCoords coords = new MotionEvent.PointerCoords();
        coords.x = x; coords.y = y; coords.pressure = 1; coords.size = 1;
        MotionEvent e = MotionEvent.obtain(now, now, action, 1,
                new MotionEvent.PointerProperties[]{pointer}, new MotionEvent.PointerCoords[]{coords},
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, flags);
        try { return callback.dispatchTouchEvent(e); } finally { e.recycle(); }
    }
    int run(Instrumentation instrumentation, MainActivity activity) {
        instrumentation.runOnMainSync(() -> {
            check(activity.getWindow().getCallback() instanceof SecureUi.TouchGuard, "Activity window guarded");
            List<Integer> actions = new ArrayList<>();
            // Test-only recorder; production forwarding contains no reflection.
            Window.Callback sink = (Window.Callback) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[]{Window.Callback.class}, (p, method, args) -> {
                        if (method.getName().equals("dispatchTouchEvent")) actions.add(((MotionEvent) args[0]).getActionMasked());
                        return method.getReturnType() == boolean.class ? false : null;
                    });
            SecureUi.TouchGuard guard = new SecureUi.TouchGuard(sink);
            touch(guard, MotionEvent.ACTION_DOWN, 0, 0, 0); touch(guard, MotionEvent.ACTION_UP, 0, 0, 0);
            check(actions.equals(Arrays.asList(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)), "Clean gestures forwarded");
            actions.clear();
            check(touch(guard, MotionEvent.ACTION_DOWN, MotionEvent.FLAG_WINDOW_IS_OBSCURED, 0, 0), "Obscured DOWN consumed");
            check(touch(guard, MotionEvent.ACTION_UP, 0, 0, 0), "Clean UP cannot finish an obscured DOWN");
            check(actions.equals(Arrays.asList(MotionEvent.ACTION_CANCEL)), "Only CANCEL forwarded for blocked gesture");
            actions.clear();
            touch(guard, MotionEvent.ACTION_DOWN, 0, 0, 0);
            touch(guard, MotionEvent.ACTION_MOVE, MotionEvent.FLAG_WINDOW_IS_OBSCURED, 0, 0);
            touch(guard, MotionEvent.ACTION_UP, 0, 0, 0);
            check(actions.equals(Arrays.asList(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL)), "Mid-gesture overlay cancels press");
            actions.clear();
            touch(guard, MotionEvent.ACTION_DOWN, 0, 0, 0); touch(guard, MotionEvent.ACTION_UP, 0, 0, 0);
            check(actions.equals(Arrays.asList(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)), "New clean gesture works after rejection");
        });
        final AlertDialog[] dialog = new AlertDialog[1];
        AtomicInteger clicks = new AtomicInteger();
        instrumentation.runOnMainSync(() -> {
            dialog[0] = SecureUi.show(new AlertDialog.Builder(activity).setTitle("Overlay regression check")
                    .setMessage("QA only").setPositiveButton("Approve", null));
            dialog[0].getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> clicks.incrementAndGet());
        });
        instrumentation.waitForIdleSync();
        instrumentation.runOnMainSync(() -> {
            AlertDialog d = dialog[0];
            try {
                Window window = d.getWindow();
                check(window.getCallback() instanceof SecureUi.TouchGuard, "Dialog window guarded, not only Activity");
                check((window.getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0, "Dialog screenshot flag");
                Button button = d.getButton(AlertDialog.BUTTON_POSITIVE);
                int[] location = new int[2]; button.getLocationInWindow(location);
                float x = location[0] + button.getWidth() / 2f, y = location[1] + button.getHeight() / 2f;
                check(button.getWidth() > 0 && button.getHeight() > 0, "Dialog button laid out");
                Window.Callback callback = window.getCallback();
                touch(callback, MotionEvent.ACTION_DOWN, MotionEvent.FLAG_WINDOW_IS_OBSCURED, x, y);
                touch(callback, MotionEvent.ACTION_UP, 0, x, y);
                check(clicks.get() == 0, "Real dialog rejects obscured DOWN with clean UP");
                if (Build.VERSION.SDK_INT >= 29) {
                    touch(callback, MotionEvent.ACTION_DOWN, MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED, x, y);
                    touch(callback, MotionEvent.ACTION_UP, MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED, x, y);
                    check(clicks.get() == 0, "Real dialog rejects partial obscuration");
                }
                touch(callback, MotionEvent.ACTION_DOWN, 0, x, y);
                touch(callback, MotionEvent.ACTION_MOVE, MotionEvent.FLAG_WINDOW_IS_OBSCURED, x, y);
                touch(callback, MotionEvent.ACTION_UP, 0, x, y);
                check(clicks.get() == 0, "Real dialog cancels mid-press overlay");
                touch(callback, MotionEvent.ACTION_DOWN, 0, x, y); touch(callback, MotionEvent.ACTION_UP, 0, x, y);
            } catch (Throwable failure) { d.dismiss(); throw failure; }
        });
        instrumentation.waitForIdleSync();
        instrumentation.runOnMainSync(() -> {
            try { check(clicks.get() == 1, "Real dialog still accepts unobscured approval"); }
            finally { dialog[0].dismiss(); }
        });
        instrumentation.waitForIdleSync();
        return checks;
    }
}
