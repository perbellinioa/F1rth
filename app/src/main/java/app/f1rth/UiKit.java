package app.f1rth;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Shared native view builders used across MainActivity, ChatScreen, and SettingsSheets. */
final class UiKit {
    final Activity activity;
    final F1rthUi palette;

    UiKit(Activity activity, F1rthUi palette) {
        this.activity = activity;
        this.palette = palette;
    }

    int dp(int n) {
        return Math.round(n * activity.getResources().getDisplayMetrics().density);
    }

    LinearLayout column() {
        LinearLayout v = new LinearLayout(activity);
        v.setOrientation(LinearLayout.VERTICAL);
        return v;
    }

    TextView text(CharSequence value, int size, int color) {
        TextView v = new TextView(activity);
        v.setText(value);
        v.setTextSize(size);
        v.setTextColor(color);
        v.setIncludeFontPadding(false);
        v.setLineSpacing(dp(3), 1);
        return v;
    }

    TextView text(int resId, int size, int color) {
        return text(activity.getString(resId), size, color);
    }

    TextView heading(CharSequence value, int size) {
        TextView v = text(value, size, palette.ink);
        v.setTypeface(Typeface.create("serif", Typeface.NORMAL));
        return v;
    }

    TextView heading(int resId, int size) {
        return heading(activity.getString(resId), size);
    }

    GradientDrawable shape(int color, int radius, boolean border) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        if (border) d.setStroke(dp(1), palette.line);
        return d;
    }

    void gap(LinearLayout parent, int height) {
        parent.addView(new View(activity), new LinearLayout.LayoutParams(1, dp(height)));
    }

    void add(LinearLayout parent, View child, int topMarginDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(0, dp(topMarginDp), 0, 0);
        parent.addView(child, p);
    }

    Button button(CharSequence label, boolean primary, Runnable action) {
        Button b = new Button(activity);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTypeface(null, Typeface.BOLD);
        b.setMinHeight(dp(50));
        b.setMinimumHeight(dp(50));
        b.setTextColor(primary ? palette.onGreen : palette.muted);
        b.setPadding(dp(14), dp(10), dp(14), dp(10));
        b.setBackground(new RippleDrawable(
                ColorStateList.valueOf(palette.sage),
                shape(primary ? palette.green : palette.paper, 16, !primary),
                null));
        b.setOnClickListener(v -> action.run());
        return b;
    }

    Button button(int resId, boolean primary, Runnable action) {
        return button(activity.getString(resId), primary, action);
    }

    ImageButton iconButton(String icon, CharSequence contentDescription, Runnable action) {
        ImageButton b = new ImageButton(activity);
        b.setImageDrawable(new F1rthUi.Icon(icon, palette.ink));
        b.setContentDescription(contentDescription);
        b.setPadding(dp(12), dp(12), dp(12), dp(12));
        b.setBackground(new RippleDrawable(
                ColorStateList.valueOf(palette.sage),
                null,
                shape(palette.card, 24, false)));
        b.setOnClickListener(v -> action.run());
        b.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
        return b;
    }

    ImageButton iconButton(String icon, int cdResId, Runnable action) {
        return iconButton(icon, activity.getString(cdResId), action);
    }

    ImageView icon(String name, int color, int sizeDp) {
        ImageView v = new ImageView(activity);
        v.setImageDrawable(new F1rthUi.Icon(name, color));
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return v;
    }

    AlertDialog showSheet(CharSequence title, LinearLayout body) {
        body.setPadding(dp(22), dp(20), dp(22), dp(18));
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(body);
        AlertDialog dialog = SecureUi.show(new AlertDialog.Builder(activity).setView(scroll));
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(shape(palette.paper, 24, false));
            window.setGravity(Gravity.BOTTOM);
            window.setLayout(-1, -2);
        }
        dialog.setTitle(title);
        return dialog;
    }
}
