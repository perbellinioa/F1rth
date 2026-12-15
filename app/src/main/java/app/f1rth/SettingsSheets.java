package app.f1rth;

import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.text.InputFilter;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;
import app.f1rth.core.Identity;
import app.f1rth.core.TrustPolicy;
import java.util.Arrays;
import java.util.List;

/** Owns the Nearby Settings, Appearance, Remembered Contacts, and Privacy explanation sheets. */
final class SettingsSheets {
    interface Host {
        IdentityStore.Snapshot identitySnapshot();
        boolean canStartNearbyFromSettings();
        boolean checkPermissions();
        void onStartNearbyWithHandle(String handle, int minutes, boolean alerts);
        void onForgetContact(String key, Runnable onSuccess, Runnable onFailure);
        void onOpenAppPermissions();
        void onThemeChanged();
        void onError(String message);
        void showDialog(AlertDialog dialog);
        void showSheet(CharSequence title, LinearLayout body);
        void dismissDialog();
    }

    private final UiKit ui;
    private final Host host;

    SettingsSheets(UiKit ui, Host host) {
        this.ui = ui;
        this.host = host;
    }

    void showNearbySettings() {
        IdentityStore.Snapshot identity = host.identitySnapshot();
        if (identity == null) {
            host.onError(ui.activity.getString(R.string.err_identity_not_ready));
            return;
        }
        LinearLayout body = ui.column();
        body.addView(ui.heading(R.string.settings_heading, 28));
        ui.add(body, ui.text(R.string.settings_subtitle, 14, ui.palette.muted), 12);
        ui.add(body, ui.text(R.string.settings_handle_label, 12, ui.palette.ink), 18);

        EditText handle = new EditText(ui.activity);
        handle.setSingleLine();
        handle.setTextSize(16);
        handle.setSaveEnabled(false);
        handle.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        handle.setTextColor(ui.palette.ink);
        handle.setBackgroundTintList(ColorStateList.valueOf(ui.palette.green));
        handle.setText(identity.handle);
        handle.setFilters(new InputFilter[]{new InputFilter.LengthFilter(24)});
        body.addView(handle);

        ui.add(body, ui.text(R.string.settings_handle_note, 11, ui.palette.muted), 7);
        ui.add(body, ui.text(R.string.settings_duration_label, 12, ui.palette.ink), 18);

        int currentMinutes = UiPrefs.nearbyMinutes();
        RadioGroup times = new RadioGroup(ui.activity);
        times.setOrientation(LinearLayout.HORIZONTAL);
        for (int minutes : new int[]{15, 30, 60}) {
            RadioButton b = new RadioButton(ui.activity);
            b.setId(View.generateViewId());
            b.setTag(minutes);
            b.setText(minutes == 60
                    ? ui.activity.getString(R.string.duration_hour_short)
                    : ui.activity.getString(R.string.duration_minutes_short, minutes));
            b.setTextColor(ui.palette.ink);
            b.setButtonTintList(ColorStateList.valueOf(ui.palette.green));
            times.addView(b, new RadioGroup.LayoutParams(0, -2, 1));
            if (minutes == currentMinutes) times.check(b.getId());
        }
        body.addView(times);

        CheckBox alerts = new CheckBox(ui.activity);
        alerts.setText(R.string.settings_alerts_checkbox);
        alerts.setTextSize(13);
        alerts.setTextColor(ui.palette.ink);
        alerts.setChecked(UiPrefs.nearbyAlerts());
        alerts.setButtonTintList(ColorStateList.valueOf(ui.palette.green));
        ui.add(body, alerts, 12);
        ui.add(body, ui.text(R.string.settings_alerts_note, 11, ui.palette.muted), 3);

        TextView warning = ui.text(R.string.settings_battery_warning, 12, ui.palette.sageInk);
        warning.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12));
        warning.setBackground(ui.shape(ui.palette.sage, 14, false));
        ui.add(body, warning, 16);

        ui.add(body, ui.button(R.string.start_nearby_mode, true, () -> {
            if (!host.canStartNearbyFromSettings()) {
                host.dismissDialog();
                Toast.makeText(ui.activity, R.string.err_finish_current_request, Toast.LENGTH_SHORT).show();
                return;
            }
            int minutes = 30;
            for (int i = 0; i < times.getChildCount(); i++) {
                RadioButton rb = (RadioButton) times.getChildAt(i);
                if (rb.isChecked()) minutes = (Integer) rb.getTag();
            }
            String value = Identity.handle(handle.getText().toString());
            boolean notify = alerts.isChecked();
            host.dismissDialog();
            if (!host.checkPermissions()) return;
            UiPrefs.setNearby(ui.activity, minutes, notify);
            host.onStartNearbyWithHandle(value, minutes, notify);
        }), 18);

        ui.add(body, ui.button(R.string.remembered_contacts, false, this::showContacts), 10);
        ui.add(body, ui.button(R.string.appearance_button, false, this::showAppearance), 8);
        ui.add(body, ui.button(R.string.android_app_permissions, false, host::onOpenAppPermissions), 8);
        ui.add(body, ui.button(R.string.close, false, host::dismissDialog), 8);
        host.showSheet(ui.activity.getString(R.string.nearby_settings_cd), body);
    }

    void showAppearance() {
        host.dismissDialog();
        String[] values = {"system", "light", "dark"};
        int selected = Math.max(0, Arrays.asList(values).indexOf(UiPrefs.theme()));
        String[] labels = {
                ui.activity.getString(R.string.theme_system),
                ui.activity.getString(R.string.theme_light),
                ui.activity.getString(R.string.theme_dark)
        };
        AlertDialog dialog = SecureUi.show(new AlertDialog.Builder(ui.activity)
                .setTitle(R.string.appearance_title)
                .setSingleChoiceItems(labels, selected, (d, w) -> {
                    UiPrefs.setTheme(ui.activity, values[w]);
                    d.dismiss();
                    host.onThemeChanged();
                })
                .setNegativeButton(R.string.cancel, null));
        host.showDialog(dialog);
    }

    void showContacts() {
        IdentityStore.Snapshot identity = host.identitySnapshot();
        if (identity == null) return;
        LinearLayout body = ui.column();
        body.addView(ui.heading(R.string.contacts_heading, 28));
        ui.add(body, ui.text(R.string.contacts_subtitle, 13, ui.palette.muted), 12);

        List<TrustPolicy.Contact> contacts = identity.contacts;
        if (contacts.isEmpty()) {
            ui.add(body, ui.text(R.string.contacts_empty, 14, ui.palette.muted), 20);
        }
        for (TrustPolicy.Contact c : contacts) {
            String trustLabel = ui.activity.getString(c.verified
                    ? R.string.contact_verified_label
                    : R.string.contact_unverified_label);
            ui.add(body, ui.text(ui.activity.getString(R.string.contact_row_label, c.name, trustLabel), 14, ui.palette.ink), 18);
            ui.add(body, ui.text(ui.activity.getString(R.string.contact_key_prefix, c.key.substring(0, 12)), 11, ui.palette.muted), 5);
            ui.add(body, ui.button(ui.activity.getString(R.string.forget_contact_button, c.name), false, () -> {
                host.dismissDialog();
                AlertDialog confirm = SecureUi.show(new AlertDialog.Builder(ui.activity)
                        .setTitle(R.string.forget_confirm_title)
                        .setMessage(ui.activity.getString(R.string.forget_confirm_body, c.name))
                        .setNegativeButton(R.string.keep_contact, null)
                        .setPositiveButton(R.string.forget_action, (d, w) -> {
                            host.dismissDialog();
                            host.onForgetContact(c.key, this::showContacts,
                                    () -> host.onError(ui.activity.getString(R.string.err_contact_not_removed)));
                        }));
                host.showDialog(confirm);
            }), 8);
        }
        ui.add(body, ui.button(R.string.close, false, host::dismissDialog), 18);
        host.showSheet(ui.activity.getString(R.string.remembered_contacts), body);
    }

    void showPrivacyAbout() {
        LinearLayout body = ui.column();
        body.addView(ui.heading(R.string.about_heading, 29));
        ui.add(body, ui.text(R.string.about_p1, 14, ui.palette.muted), 18);
        ui.add(body, ui.text(R.string.about_p2, 14, ui.palette.muted), 18);
        ui.add(body, ui.text(R.string.about_p3, 14, ui.palette.muted), 18);
        ui.add(body, ui.text(R.string.about_p4, 14, ui.palette.muted), 18);
        ui.add(body, ui.text(R.string.about_p5, 12, ui.palette.muted), 18);
        ui.add(body, ui.button(R.string.got_it, true, host::dismissDialog), 22);
        host.showSheet(ui.activity.getString(R.string.about_sheet_title), body);
    }
}
