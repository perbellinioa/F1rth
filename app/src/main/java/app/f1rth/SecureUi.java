package app.f1rth;

import android.app.AlertDialog;
import android.os.Build;
import android.view.*;
import android.view.accessibility.AccessibilityEvent;
import java.util.List;

/** Apply to every app window, including dialogs: screen capture and tapjacking are distinct risks. */
final class SecureUi {
    private SecureUi() { }

    static void protect(Window window) {
        if (window == null) throw new IllegalArgumentException("Missing app window");
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        if (Build.VERSION.SDK_INT >= 31) window.setHideOverlayWindows(true);
        Window.Callback callback = window.getCallback();
        if (callback == null) throw new IllegalStateException("Missing window callback");
        if (!(callback instanceof TouchGuard)) window.setCallback(new TouchGuard(callback));
    }

    /** Guard before showing, so no first-frame approval can escape protection. */
    static AlertDialog show(AlertDialog.Builder builder) {
        AlertDialog dialog = builder.create();
        protect(dialog.getWindow());
        dialog.show();
        return dialog;
    }

    static boolean obscured(MotionEvent event) {
        if ((event.getFlags() & MotionEvent.FLAG_WINDOW_IS_OBSCURED) != 0) return true;
        return Build.VERSION.SDK_INT >= 29
                && (event.getFlags() & MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED) != 0;
    }

    /** A Window-level guard also covers dialog buttons, not just the Activity underneath them. */
    static final class TouchGuard implements Window.Callback {
        private final Window.Callback delegate;
        private boolean blockedGesture;
        TouchGuard(Window.Callback delegate) { this.delegate = delegate; }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) blockedGesture = false;
            if (obscured(event)) {
                // Cancel a press that started unobscured, so hiding an overlay before UP cannot click it.
                if (!blockedGesture) {
                    MotionEvent cancel = MotionEvent.obtain(event);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    try { delegate.dispatchTouchEvent(cancel); } finally { cancel.recycle(); }
                }
                blockedGesture = true;
            }
            if (blockedGesture) {
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) blockedGesture = false;
                return true;
            }
            return delegate.dispatchTouchEvent(event);
        }

        // Forward the complete API-26 Window.Callback contract without reflection or changing behavior.
        @Override public boolean dispatchKeyEvent(KeyEvent e) { return delegate.dispatchKeyEvent(e); }
        @Override public boolean dispatchKeyShortcutEvent(KeyEvent e) { return delegate.dispatchKeyShortcutEvent(e); }
        @Override public boolean dispatchTrackballEvent(MotionEvent e) { return delegate.dispatchTrackballEvent(e); }
        @Override public boolean dispatchGenericMotionEvent(MotionEvent e) { return delegate.dispatchGenericMotionEvent(e); }
        @Override public boolean dispatchPopulateAccessibilityEvent(AccessibilityEvent e) { return delegate.dispatchPopulateAccessibilityEvent(e); }
        @Override public View onCreatePanelView(int feature) { return delegate.onCreatePanelView(feature); }
        @Override public boolean onCreatePanelMenu(int feature, Menu menu) { return delegate.onCreatePanelMenu(feature, menu); }
        @Override public boolean onPreparePanel(int feature, View view, Menu menu) { return delegate.onPreparePanel(feature, view, menu); }
        @Override public boolean onMenuOpened(int feature, Menu menu) { return delegate.onMenuOpened(feature, menu); }
        @Override public boolean onMenuItemSelected(int feature, MenuItem item) { return delegate.onMenuItemSelected(feature, item); }
        @Override public void onWindowAttributesChanged(WindowManager.LayoutParams attrs) { delegate.onWindowAttributesChanged(attrs); }
        @Override public void onContentChanged() { delegate.onContentChanged(); }
        @Override public void onWindowFocusChanged(boolean focus) { delegate.onWindowFocusChanged(focus); }
        @Override public void onAttachedToWindow() { delegate.onAttachedToWindow(); }
        @Override public void onDetachedFromWindow() { delegate.onDetachedFromWindow(); }
        @Override public void onPanelClosed(int feature, Menu menu) { delegate.onPanelClosed(feature, menu); }
        @Override public boolean onSearchRequested() { return delegate.onSearchRequested(); }
        @Override public boolean onSearchRequested(SearchEvent event) { return delegate.onSearchRequested(event); }
        @Override public ActionMode onWindowStartingActionMode(ActionMode.Callback callback) { return delegate.onWindowStartingActionMode(callback); }
        @Override public ActionMode onWindowStartingActionMode(ActionMode.Callback callback, int type) { return delegate.onWindowStartingActionMode(callback, type); }
        @Override public void onActionModeStarted(ActionMode mode) { delegate.onActionModeStarted(mode); }
        @Override public void onActionModeFinished(ActionMode mode) { delegate.onActionModeFinished(mode); }
        @Override public void onProvideKeyboardShortcuts(List<KeyboardShortcutGroup> groups, Menu menu, int device) { delegate.onProvideKeyboardShortcuts(groups, menu, device); }
        @Override public void onPointerCaptureChanged(boolean captured) { delegate.onPointerCaptureChanged(captured); }
    }
}
