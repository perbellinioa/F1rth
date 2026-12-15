package app.f1rth;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import app.f1rth.core.SessionPhase;
import app.f1rth.core.TrustPolicy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Native UI coordinator; sensitive conversation state stays in volatile Activity memory. */
public final class MainActivity extends Activity implements NearbyService.Ui {
    private F1rthUi palette;
    private UiKit ui;
    private SettingsSheets settingsSheets;
    private ChatScreen chatScreen;
    private NearbyService service;

    private boolean bound;
    private boolean foreground;
    private boolean updatingSwitch;
    private SessionPhase phase = SessionPhase.HOME;

    private LinearLayout root;
    private LinearLayout devices;
    private ScrollView homeScroll;
    private int savedHomeScrollY;
    private final Map<String, PeerRow> peerRows = new LinkedHashMap<>();
    private TextView emptyPeers;
    private Button durationButton;
    private Button cancelAction;
    private TextView status;
    private TextView availabilityTitle;
    private TextView availabilityDetail;
    private TextView count;
    private Switch availabilitySwitch;

    private AlertDialog dialog;
    private BluetoothLink.Info session;
    private String peer;

    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (!foreground) return;
            service = ((NearbyService.LocalBinder) binder).service();
            service.attach(MainActivity.this);
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            service = null;
            ended(getString(R.string.msg_ended));
        }
    };

    private static final class PeerRow {
        final LinearLayout root;
        final TextView avatar;
        final TextView label;
        NearbyRadio.Peer peer;
        String handle;

        PeerRow(LinearLayout root, TextView avatar, TextView label, NearbyRadio.Peer peer) {
            this.root = root;
            this.avatar = avatar;
            this.label = label;
            this.peer = peer;
            this.handle = peer.handle;
        }
    }

    @Override public void onCreate(Bundle state) {
        String initialTheme = UiPrefs.theme();
        palette = new F1rthUi(this);
        setTheme(palette.dark ? R.style.AppThemeDark : R.style.AppTheme);
        super.onCreate(state);
        SecureUi.protect(getWindow());
        peer = getString(R.string.default_peer_name);
        ui = new UiKit(this, palette);
        settingsSheets = new SettingsSheets(ui, settingsHost);
        chatScreen = new ChatScreen(ui, chatHost);
        home("");

        // Preload small UI prefs off the main thread; apply saved theme only while idle on HOME.
        UiPrefs.preload(this, () -> runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (!initialTheme.equals(UiPrefs.theme()) && phase.isHome() && dialog == null) {
                recreate();
            } else if (durationButton != null) {
                durationButton.setText(durationLabel());
            }
        }));
    }

    private final SettingsSheets.Host settingsHost = new SettingsSheets.Host() {
        @Override public IdentityStore.Snapshot identitySnapshot() {
            return service == null ? null : service.identitySnapshot();
        }

        @Override public boolean canStartNearbyFromSettings() {
            return !phase.isActiveSession() && (service == null || !service.busy());
        }

        @Override public boolean checkPermissions() {
            return permissions();
        }

        @Override public void onStartNearbyWithHandle(String handle, int minutes, boolean alerts) {
            if (durationButton != null) durationButton.setText(durationLabel());
            if (service != null) service.saveHandleAndStart(handle, minutes, alerts);
        }

        @Override public void onForgetContact(String key, Runnable onSuccess, Runnable onFailure) {
            if (service != null) {
                service.forgetContact(key, () -> {
                    if (foreground && phase.isHome() && dialog == null) onSuccess.run();
                }, onFailure);
            }
        }

        @Override public void onOpenAppPermissions() {
            appPermissions();
        }

        @Override public void onThemeChanged() {
            recreate();
        }

        @Override public void onError(String message) {
            nearbyError(message);
        }

        @Override public void showDialog(AlertDialog d) {
            dialog = d;
        }

        @Override public void showSheet(CharSequence title, LinearLayout body) {
            dismissDialog();
            dialog = ui.showSheet(title, body);
        }

        @Override public void dismissDialog() {
            MainActivity.this.dismissDialog();
        }
    };

    private final ChatScreen.Host chatHost = new ChatScreen.Host() {
        @Override public BluetoothLink.SendStatus send(long localId, String text) {
            return service == null ? BluetoothLink.SendStatus.NOT_READY : service.send(localId, text);
        }

        @Override public void onVerifyIdentity() {
            codeSheet(true);
        }

        @Override public void onEndRequested() {
            confirmEnd();
        }
    };

    private void base() {
        root = ui.column();
        root.setBackgroundColor(palette.paper);
        root.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(8));
        getWindow().setStatusBarColor(palette.paper);
        getWindow().setNavigationBarColor(palette.paper);
        int flags = palette.dark ? 0
                : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        getWindow().getDecorView().setSystemUiVisibility(flags);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(
                    ui.dp(20) + insets.getSystemWindowInsetLeft(),
                    ui.dp(8) + insets.getSystemWindowInsetTop(),
                    ui.dp(20) + insets.getSystemWindowInsetRight(),
                    ui.dp(8) + insets.getSystemWindowInsetBottom());
            return insets;
        });
        setContentView(root);
        root.requestApplyInsets();
    }

    private void home(String note) {
        dismissDialog();
        chatScreen.clear();
        phase = SessionPhase.HOME;
        session = null;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        base();

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView brand = ui.icon("f1rth", palette.clay, 36);
        brand.setBackground(ui.shape(palette.peach, 12, false));
        brand.setPadding(ui.dp(5), ui.dp(5), ui.dp(5), ui.dp(5));
        header.addView(brand);

        TextView title = ui.text(R.string.app_name, 24, palette.ink);
        title.setTypeface(null, Typeface.BOLD);
        title.setPadding(ui.dp(10), 0, 0, 0);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(ui.iconButton("settings", R.string.nearby_settings_cd, settingsSheets::showNearbySettings));
        root.addView(header);

        homeScroll = new ScrollView(this);
        homeScroll.setFillViewport(true);
        LinearLayout body = ui.column();
        homeScroll.addView(body);
        root.addView(homeScroll, new LinearLayout.LayoutParams(-1, 0, 1));

        ui.gap(body, 28);
        TextView eyebrow = ui.text(R.string.eyebrow_offline, 11, palette.clay);
        eyebrow.setLetterSpacing(.12f);
        body.addView(eyebrow);
        ui.add(body, ui.heading(R.string.home_heading, 36), 8);
        ui.add(body, ui.text(R.string.home_intro, 14, palette.muted), 16);

        LinearLayout availability = ui.column();
        availability.setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16));
        availability.setBackground(ui.shape(palette.sage, 22, false));

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(ui.icon("waves", palette.sageInk, 24));
        availabilityTitle = ui.text(R.string.go_nearby, 16, palette.ink);
        availabilityTitle.setTypeface(null, Typeface.BOLD);
        availabilityTitle.setPadding(ui.dp(10), 0, 0, 0);
        top.addView(availabilityTitle, new LinearLayout.LayoutParams(0, -2, 1));

        availabilitySwitch = new Switch(this);
        availabilitySwitch.setContentDescription(getString(R.string.go_nearby));
        availabilitySwitch.setMinHeight(ui.dp(48));
        availabilitySwitch.setThumbTintList(ColorStateList.valueOf(palette.green));
        availabilitySwitch.setTrackTintList(ColorStateList.valueOf(palette.muted));
        top.addView(availabilitySwitch);
        availability.addView(top);

        availabilityDetail = ui.text(R.string.nearby_idle_detail, 12, palette.sageInk);
        ui.add(availability, availabilityDetail, 5);

        durationButton = ui.button(durationLabel(), false, settingsSheets::showNearbySettings);
        durationButton.setTextSize(12);
        durationButton.setBackgroundColor(Color.TRANSPARENT);
        availability.addView(durationButton);
        ui.add(body, availability, 22);

        availabilitySwitch.setOnCheckedChangeListener((b, on) -> {
            if (updatingSwitch) return;
            if (on) {
                if (!UiPrefs.isLoaded() || service == null || service.identitySnapshot() == null) {
                    setSwitchQuietly(false);
                    nearbyError(getString(R.string.err_identity_not_ready));
                    return;
                }
                if (!permissions()) {
                    setSwitchQuietly(false);
                    return;
                }
                startService(new Intent(this, NearbyService.class)
                        .setAction(NearbyService.START)
                        .putExtra("minutes", UiPrefs.nearbyMinutes())
                        .putExtra("alerts", UiPrefs.nearbyAlerts()));
            } else if (service != null) {
                service.stopNearby();
            }
        });

        LinearLayout label = new LinearLayout(this);
        label.setGravity(Gravity.CENTER_VERTICAL);
        TextView here = ui.text(R.string.here_with_you, 16, palette.ink);
        here.setTypeface(null, Typeface.BOLD);
        label.addView(here, new LinearLayout.LayoutParams(0, -2, 1));
        count = ui.text(R.string.nearby_off_label, 11, palette.muted);
        label.addView(count);
        ui.add(body, label, 24);

        devices = ui.column();
        peerRows.clear();
        emptyPeers = ui.text(R.string.empty_peers_idle, 14, palette.muted);
        emptyPeers.setPadding(ui.dp(14), ui.dp(18), ui.dp(14), ui.dp(18));
        devices.addView(emptyPeers);
        ui.add(body, devices, 12);

        cancelAction = ui.button(R.string.cancel_request, false, () -> {
            if (service != null) service.disconnect();
        });
        cancelAction.setVisibility(View.GONE);
        ui.add(body, cancelAction, 10);

        status = ui.text(note, 13, palette.clay);
        ui.add(body, status, 10);
        ui.add(body, ui.text(R.string.home_privacy_note, 11, palette.muted), 12);

        TextView footer = ui.text(R.string.home_footer, 12, palette.muted);
        footer.setGravity(Gravity.CENTER);
        ui.add(body, footer, 24);
        ui.add(body, ui.button(R.string.privacy_explained, false, settingsSheets::showPrivacyAbout), 12);
        ui.gap(body, 12);
        nearbyChanged();
    }

    private void setSwitchQuietly(boolean checked) {
        if (availabilitySwitch == null) return;
        updatingSwitch = true;
        availabilitySwitch.setChecked(checked);
        updatingSwitch = false;
    }

    private String durationLabel() {
        int mins = UiPrefs.nearbyMinutes();
        return mins == 60
                ? getString(R.string.nearby_duration_hour)
                : getString(R.string.nearby_duration_minutes, mins);
    }

    @Override public void nearbyChanged() {
        if (!phase.isHome() || availabilitySwitch == null || devices == null) return;
        if (cancelAction != null && cancelAction.getVisibility() != View.GONE) {
            cancelAction.setVisibility(View.GONE);
        }
        if (devices.getVisibility() != View.VISIBLE) {
            devices.setVisibility(View.VISIBLE);
        }

        boolean active = service != null && service.active();
        setSwitchQuietly(active);
        availabilityTitle.setText(active ? R.string.you_are_nearby : R.string.go_nearby);

        IdentityStore.Snapshot identity = service == null ? null : service.identitySnapshot();
        String handleDisplay = identity != null ? "@" + identity.handle : getString(R.string.your_handle_fallback);
        availabilityDetail.setText(active
                ? getString(R.string.nearby_visible_detail, handleDisplay, service.remainingMinutes())
                : getString(R.string.nearby_idle_detail));
        if (durationButton != null) durationButton.setText(durationLabel());

        List<NearbyRadio.Peer> peers = service == null ? Collections.emptyList() : service.peers();
        count.setText(active
                ? getString(R.string.nearby_looking_count, peers.size())
                : getString(R.string.nearby_off_label));

        // Diff peer rows in place by stable peer.id() to preserve touch/focus state and ripples.
        Set<String> liveIds = new HashSet<>(peers.size());
        if (active) {
            for (NearbyRadio.Peer p : peers) liveIds.add(p.id());
        }
        Iterator<Map.Entry<String, PeerRow>> it = peerRows.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, PeerRow> entry = it.next();
            if (!liveIds.contains(entry.getKey())) {
                devices.removeView(entry.getValue().root);
                it.remove();
            }
        }
        if (emptyPeers != null) {
            boolean showEmpty = !active || peers.isEmpty();
            emptyPeers.setVisibility(showEmpty ? View.VISIBLE : View.GONE);
            if (showEmpty) {
                String msg = getString(active ? R.string.empty_peers_active : R.string.empty_peers_idle);
                if (!msg.equals(emptyPeers.getText().toString())) emptyPeers.setText(msg);
            }
        }
        if (!active) return;

        for (NearbyRadio.Peer p : peers) {
            PeerRow existing = peerRows.get(p.id());
            if (existing != null) {
                existing.peer = p;
                if (!p.handle.equals(existing.handle)) {
                    existing.handle = p.handle;
                    existing.avatar.setText(p.handle.substring(0, 1).toUpperCase(Locale.ROOT));
                    existing.label.setText(getString(R.string.handle_at, p.handle));
                    existing.root.setContentDescription(getString(R.string.peer_row_cd, p.handle));
                }
            } else {
                PeerRow created = createPeerRow(p);
                peerRows.put(p.id(), created);
                ui.add(devices, created.root, 8);
            }
        }
    }

    private PeerRow createPeerRow(NearbyRadio.Peer p) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(ui.dp(14), ui.dp(14), ui.dp(14), ui.dp(14));
        row.setBackground(new RippleDrawable(
                ColorStateList.valueOf(palette.sage),
                ui.shape(palette.card, 20, true),
                null));

        TextView avatar = ui.text(p.handle.substring(0, 1).toUpperCase(Locale.ROOT), 25, palette.sageInk);
        avatar.setTypeface(Typeface.create("serif", Typeface.NORMAL));
        avatar.setGravity(Gravity.CENTER);
        avatar.setBackground(ui.shape(palette.sage, 16, false));
        row.addView(avatar, new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));

        LinearLayout info = ui.column();
        info.setPadding(ui.dp(12), 0, ui.dp(8), 0);
        TextView label = ui.text(getString(R.string.handle_at, p.handle), 16, palette.ink);
        label.setTypeface(null, Typeface.BOLD);
        info.addView(label);
        ui.add(info, ui.text(R.string.peer_available_unverified, 11, palette.muted), 4);
        row.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(ui.icon("chevron", palette.muted, 18));

        row.setContentDescription(getString(R.string.peer_row_cd, p.handle));
        row.setFocusable(true);
        row.setClickable(true);
        PeerRow holder = new PeerRow(row, avatar, label, p);
        row.setOnClickListener(v -> requestChat(holder.peer));
        return holder;
    }

    private boolean permissions() {
        BluetoothManager manager = getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        if (adapter == null) {
            nearbyError(getString(R.string.err_no_bluetooth));
            return false;
        }
        List<String> missing = new ArrayList<>();
        String[] required = {
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_ADVERTISE
        };
        for (String p : required) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) missing.add(p);
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!missing.isEmpty()) {
            requestPermissions(missing.toArray(new String[0]), 1);
            return false;
        }
        NotificationManager notifications = getSystemService(NotificationManager.class);
        NotificationChannel ongoing = notifications.getNotificationChannel("nearby");
        if (!notifications.areNotificationsEnabled()
                || (ongoing != null && ongoing.getImportance() == NotificationManager.IMPORTANCE_NONE)) {
            dismissDialog();
            dialog = SecureUi.show(new AlertDialog.Builder(this)
                    .setTitle(R.string.notif_required_title)
                    .setMessage(R.string.notif_required_body)
                    .setNegativeButton(R.string.not_now, null)
                    .setPositiveButton(R.string.settings_action, (d, w) -> startActivityForResult(
                            new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()), 4)));
            return false;
        }
        if (!adapter.isEnabled()) {
            startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), 2);
            return false;
        }
        return true;
    }

    private void appPermissions() {
        startActivityForResult(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + getPackageName())), 5);
    }

    private void requestChat(NearbyRadio.Peer p) {
        if (service == null) return;
        if (service.busy()) {
            Toast.makeText(this, R.string.err_finishing_connection, Toast.LENGTH_SHORT).show();
            return;
        }
        final String peerId = p.id();
        LinearLayout body = ui.column();
        body.addView(ui.heading(getString(R.string.request_heading, p.handle), 30));
        ui.add(body, ui.text(R.string.request_body, 15, palette.muted), 18);
        ui.add(body, ui.button(R.string.request_chat_action, true, () -> {
            dismissDialog();
            NearbyRadio.Peer target = service == null ? null : service.peerById(peerId);
            if (target == null) {
                nearbyChanged();
                nearbyError(getString(R.string.err_peer_gone));
                return;
            }
            try {
                service.connect(target);
                phase = SessionPhase.OUTGOING_REQUEST;
                peer = "@" + target.handle;
                showWaitingAction(getString(R.string.requesting_status, peer), getString(R.string.cancel_request));
            } catch (Exception e) {
                nearbyError(getString(R.string.err_could_not_request));
            }
        }), 22);
        ui.add(body, ui.button(R.string.not_now, false, this::dismissDialog), 10);
        dismissDialog();
        dialog = ui.showSheet(getString(R.string.request_sheet_title), body);
    }

    @Override public void incoming(String name) {
        if (!foreground) return;
        phase = SessionPhase.INCOMING_CONSENT;
        peer = name;
        LinearLayout body = ui.column();
        body.addView(ui.heading(R.string.incoming_heading, 32));
        ui.add(body, ui.text(getString(R.string.incoming_body, name), 16, palette.ink), 20);
        ui.add(body, ui.text(R.string.incoming_note, 14, palette.muted), 14);
        ui.add(body, ui.button(R.string.accept_request, true, () -> {
            dismissDialog();
            phase = SessionPhase.HANDSHAKING;
            showWaitingAction(getString(R.string.handshaking_status), getString(R.string.cancel_handshake));
            if (service != null) service.accept();
        }), 26);
        ui.add(body, ui.button(R.string.not_now, false, () -> {
            dismissDialog();
            if (service != null) service.disconnect();
        }), 10);
        dismissDialog();
        dialog = ui.showSheet(getString(R.string.incoming_sheet_title), body);
        dialog.setOnCancelListener(d -> { if (service != null) service.disconnect(); });
    }

    private void showWaitingAction(String message, String cancelLabel) {
        if (homeScroll != null) savedHomeScrollY = homeScroll.getScrollY();
        if (status != null) status.setText(message);
        if (devices != null) devices.setVisibility(View.GONE);
        if (cancelAction != null) {
            cancelAction.setText(cancelLabel);
            cancelAction.setVisibility(View.VISIBLE);
        }
    }

    @Override public void verifying(BluetoothLink.Info info) {
        phase = SessionPhase.VERIFYING;
        session = info;
        peer = "@" + info.handle;
        if (info.trust == TrustPolicy.Status.KEY_CHANGED) {
            dismissDialog();
            String conflictDesc = info.conflict == null
                    ? getString(R.string.key_changed_fallback)
                    : getString(R.string.key_changed_contact_desc,
                            info.conflict.name,
                            getString(info.conflict.verified ? R.string.verified_word : R.string.unverified_word),
                            info.conflict.key.substring(0, 12));
            dialog = SecureUi.show(new AlertDialog.Builder(this)
                    .setTitle(R.string.key_changed_title)
                    .setMessage(getString(R.string.key_changed_body, conflictDesc))
                    .setPositiveButton(R.string.disconnect_action, (d, w) -> { if (service != null) service.disconnect(); })
                    .setOnCancelListener(d -> { if (service != null) service.disconnect(); }));
            return;
        }
        if (info.verified) {
            dismissDialog();
            if (status != null) status.setText(getString(R.string.known_identity_waiting, peer));
            return;
        }
        codeSheet(false);
    }

    private void codeSheet(boolean inChat) {
        if (session == null) return;
        LinearLayout body = ui.column();
        body.addView(ui.heading(R.string.verify_heading, 30));
        ui.add(body, ui.text(getString(R.string.verify_body, peer), 14, palette.muted), 16);

        LinearLayout codes = ui.column();
        codes.setBackground(ui.shape(palette.card, 20, true));
        codes.setPadding(ui.dp(12), ui.dp(15), ui.dp(12), ui.dp(15));
        String[] groups = session.code.split(" ");
        for (int row = 0; row < 2; row++) {
            LinearLayout line = new LinearLayout(this);
            for (int col = 0; col < 4; col++) {
                TextView group = ui.text(groups[row * 4 + col], 19, palette.ink);
                group.setTypeface(Typeface.MONOSPACE);
                group.setGravity(Gravity.CENTER);
                group.setPadding(0, ui.dp(9), 0, ui.dp(9));
                line.addView(group, new LinearLayout.LayoutParams(0, -2, 1));
            }
            codes.addView(line);
        }
        codes.setContentDescription(getString(R.string.verify_code_cd, session.code));
        ui.add(body, codes, 20);
        ui.add(body, ui.text(R.string.verify_warning, 12, palette.muted), 14);

        if (!session.verified) {
            ui.add(body, ui.button(R.string.verify_match_remember, true, () -> {
                dismissDialog();
                if (inChat) {
                    if (service != null) service.rememberVerified();
                } else {
                    if (status != null) status.setText(R.string.verify_approved_waiting);
                    if (service != null) service.approve(true);
                }
            }), 22);
        }
        if (!inChat) {
            ui.add(body, ui.button(R.string.chat_without_verification, false, () -> {
                dismissDialog();
                dialog = SecureUi.show(new AlertDialog.Builder(this)
                        .setTitle(R.string.unverified_confirm_title)
                        .setMessage(R.string.unverified_confirm_body)
                        .setNegativeButton(R.string.go_back, (d, w) -> codeSheet(false))
                        .setPositiveButton(R.string.continue_unverified, (d, w) -> {
                            if (status != null) status.setText(R.string.unverified_waiting);
                            if (service != null) service.approve(false);
                        })
                        .setOnCancelListener(d -> { if (service != null) service.disconnect(); }));
            }), 10);
        }
        ui.add(body, ui.button(inChat ? R.string.close : R.string.codes_dont_match_stop, false, () -> {
            dismissDialog();
            if (!inChat && service != null) service.disconnect();
        }), 10);

        dismissDialog();
        dialog = ui.showSheet(getString(inChat ? R.string.verify_sheet_in_chat : R.string.verify_sheet_title), body);
        if (!inChat) {
            dialog.setCanceledOnTouchOutside(false);
            dialog.setOnCancelListener(d -> { if (service != null) service.disconnect(); });
        }
    }

    @Override public void ready(BluetoothLink.Info info) {
        dismissDialog();
        session = info;
        if (info != null) peer = "@" + info.handle;
        phase = SessionPhase.CHATTING;
        base();
        devices = null;
        homeScroll = null;
        peerRows.clear();
        emptyPeers = null;
        cancelAction = null;
        durationButton = null;
        availabilitySwitch = null;
        status = null;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        chatScreen.attachTo(root, peer, info);
    }

    @Override public void trustUpdated(BluetoothLink.Info info) {
        session = info;
        chatScreen.markTrustVerified();
        Toast.makeText(this, R.string.identity_verified_toast, Toast.LENGTH_SHORT).show();
    }

    @Override public void sent(long localId, long id, String value) {
        if (phase.isChatting()) chatScreen.onSent(localId, id, value);
    }

    @Override public void received(String value) {
        if (phase.isChatting()) chatScreen.onReceived(value);
    }

    @Override public void delivered(long id) {
        if (phase.isChatting()) chatScreen.onDelivered(id);
    }

    private void confirmEnd() {
        dismissDialog();
        dialog = SecureUi.show(new AlertDialog.Builder(this)
                .setTitle(R.string.end_confirm_title)
                .setMessage(R.string.end_confirm_body)
                .setNegativeButton(R.string.keep_chatting, null)
                .setPositiveButton(R.string.end_and_clear, (d, w) -> {
                    if (service != null) service.disconnect();
                    else ended(getString(R.string.msg_ended));
                }));
    }

    private void clearSessionUi() {
        chatScreen.clear();
        session = null;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    @Override public void ended(String reason) {
        boolean wasChatting = phase.isChatting();
        boolean wasActive = phase.isActiveSession();
        clearSessionUi();
        if (!wasChatting && devices != null && status != null) {
            if (wasActive) dismissDialog();
            phase = SessionPhase.HOME;
            status.setText(reason);
            nearbyChanged();
            ScrollView scroller = homeScroll;
            int targetY = savedHomeScrollY;
            if (wasActive && scroller != null && targetY > 0) {
                scroller.post(() -> {
                    if (homeScroll == scroller && phase.isHome()) scroller.scrollTo(0, targetY);
                });
            }
        } else {
            home(reason);
        }
    }

    @Override public void nearbyError(String message) {
        if (status != null && !phase.isChatting()) status.setText(message);
        if (phase.isPendingSession() && service != null && !service.busy()) {
            phase = SessionPhase.HOME;
            nearbyChanged();
        }
    }

    private void dismissDialog() {
        if (dialog != null) {
            dialog.dismiss();
            dialog = null;
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        boolean denied = false;
        for (int result : results) {
            if (result != PackageManager.PERMISSION_GRANTED) denied = true;
        }
        nearbyError(getString(denied ? R.string.err_permission_denied : R.string.msg_permission_updated));
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        nearbyError(getString(R.string.msg_bluetooth_ready_retry));
    }

    @Override public void onBackPressed() {
        if (phase.isActiveSession()) confirmEnd();
        else super.onBackPressed();
    }

    @Override protected void onStart() {
        super.onStart();
        foreground = true;
        if (phase.isActiveSession()) ended(getString(R.string.msg_prev_ended));
        bound = bindService(new Intent(this, NearbyService.class), connection, Context.BIND_AUTO_CREATE);
    }

    @Override protected void onStop() {
        foreground = false;
        if (service != null) service.detach(this);
        if (bound) {
            unbindService(connection);
            bound = false;
        }
        service = null;
        if (phase.isActiveSession()) ended(getString(R.string.msg_ended));
        dismissDialog();
        super.onStop();
    }
}
