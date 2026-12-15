package app.f1rth;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.*;
import android.bluetooth.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.*;
import android.os.*;
import android.provider.Settings;
import android.text.InputFilter;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import app.f1rth.core.*;
import java.nio.charset.StandardCharsets;
import java.text.DateFormat;
import java.util.*;

/** Native implementation of the approved warm UI; sensitive conversation state stays in this Activity. */
@SuppressLint({"MissingPermission", "SetTextI18n"})
public final class MainActivity extends Activity implements NearbyService.Ui {
    private F1rthUi palette;
    private NearbyService service;
    private boolean bound, foreground, updatingSwitch;
    private SessionPhase phase = SessionPhase.HOME;
    private LinearLayout root, devices;
    private ScrollView homeScroll;
    private int savedHomeScrollY;
    private final Map<String, PeerRow> peerRows = new LinkedHashMap<>();
    private TextView emptyPeers;
    private Button durationButton, cancelAction;
    private int preferredMinutes = 30;
    private boolean preferredAlerts = true;
    private ListView messages;
    private ChatListAdapter chatAdapter;
    private final ChatLog chatLog = new ChatLog();
    private Button jumpLatest;
    private TextView status, availabilityTitle, availabilityDetail, count, headerTrust;
    private Switch availabilitySwitch;
    private EditText input;
    private Button verifyButton;
    private AlertDialog dialog;
    private BluetoothLink.Info session;
    private String peer = "Nearby peer";
    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (!foreground) return;
            service = ((NearbyService.LocalBinder) binder).service(); service.attach(MainActivity.this);
        }
        @Override public void onServiceDisconnected(ComponentName name) { service = null; ended("Nearby mode stopped. Messages cleared."); }
    };
    private static final class PeerRow {
        final LinearLayout root;
        final TextView avatar;
        final TextView label;
        NearbyRadio.Peer peer;
        String handle;

        PeerRow(LinearLayout root, TextView avatar, TextView label, NearbyRadio.Peer peer) {
            this.root = root; this.avatar = avatar; this.label = label;
            this.peer = peer; this.handle = peer.handle;
        }
    }

    @Override public void onCreate(Bundle state) {
        palette = new F1rthUi(this); setTheme(palette.dark ? R.style.AppThemeDark : R.style.AppTheme);
        SharedPreferences prefs = getSharedPreferences("appearance", MODE_PRIVATE);
        int savedMinutes = prefs.getInt("nearby_minutes", 30);
        preferredMinutes = (savedMinutes == 15 || savedMinutes == 30 || savedMinutes == 60) ? savedMinutes : 30;
        preferredAlerts = prefs.getBoolean("nearby_alerts", true);
        super.onCreate(state); SecureUi.protect(getWindow()); home("");
    }
    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }
    private LinearLayout column() { LinearLayout v = new LinearLayout(this); v.setOrientation(LinearLayout.VERTICAL); return v; }
    private TextView text(String value, int size, int color) {
        TextView v = new TextView(this); v.setText(value); v.setTextSize(size); v.setTextColor(color); v.setIncludeFontPadding(false); v.setLineSpacing(dp(3), 1); return v;
    }
    private TextView heading(String value, int size) { TextView v = text(value, size, palette.ink); v.setTypeface(Typeface.create("serif", Typeface.NORMAL)); return v; }
    private GradientDrawable shape(int color, int radius, boolean border) {
        GradientDrawable d = new GradientDrawable(); d.setColor(color); d.setCornerRadius(dp(radius)); if (border) d.setStroke(dp(1), palette.line); return d;
    }
    private void gap(LinearLayout parent, int height) { parent.addView(new View(this), new LinearLayout.LayoutParams(1, dp(height))); }
    private void add(LinearLayout parent, View child, int margin) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1,-2); p.setMargins(0,dp(margin),0,0); parent.addView(child,p);
    }
    private Button button(String label, boolean primary, Runnable action) {
        Button b = new Button(this); b.setText(label); b.setAllCaps(false); b.setTextSize(14); b.setTypeface(null, Typeface.BOLD);
        b.setMinHeight(dp(50)); b.setMinimumHeight(dp(50)); b.setTextColor(primary ? palette.onGreen : palette.muted);
        b.setPadding(dp(14),dp(10),dp(14),dp(10));
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(palette.sage), shape(primary ? palette.green : palette.paper,16,!primary),null));
        b.setOnClickListener(v -> action.run()); return b;
    }
    private ImageButton iconButton(String icon, String label, Runnable action) {
        ImageButton b = new ImageButton(this); b.setImageDrawable(new F1rthUi.Icon(icon,palette.ink));
        b.setContentDescription(label); b.setPadding(dp(12),dp(12),dp(12),dp(12)); b.setBackground(new RippleDrawable(ColorStateList.valueOf(palette.sage),null,shape(palette.card,24,false)));
        b.setOnClickListener(v -> action.run()); b.setLayoutParams(new LinearLayout.LayoutParams(dp(48),dp(48))); return b;
    }
    private ImageView icon(String name, int color, int size) {
        ImageView v = new ImageView(this); v.setImageDrawable(new F1rthUi.Icon(name,color)); v.setLayoutParams(new LinearLayout.LayoutParams(dp(size),dp(size))); v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO); return v;
    }
    private void base() {
        root = column(); root.setBackgroundColor(palette.paper); root.setPadding(dp(20),dp(8),dp(20),dp(8));
        getWindow().setStatusBarColor(palette.paper); getWindow().setNavigationBarColor(palette.paper);
        int flags = palette.dark ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        getWindow().getDecorView().setSystemUiVisibility(flags);
        root.setOnApplyWindowInsetsListener((v,insets) -> {
            v.setPadding(dp(20)+insets.getSystemWindowInsetLeft(),dp(8)+insets.getSystemWindowInsetTop(),dp(20)+insets.getSystemWindowInsetRight(),dp(8)+insets.getSystemWindowInsetBottom()); return insets;
        });
        setContentView(root); root.requestApplyInsets();
    }
    private void home(String note) {
        dismissDialog(); chatLog.clear(); phase = SessionPhase.HOME; session = null;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); base();
        LinearLayout header = new LinearLayout(this); header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView brand = icon("f1rth",palette.clay,36); brand.setBackground(shape(palette.peach,12,false)); brand.setPadding(dp(5),dp(5),dp(5),dp(5)); header.addView(brand);
        TextView title = text("F1rth",24,palette.ink); title.setTypeface(null,Typeface.BOLD); title.setPadding(dp(10),0,0,0); header.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        header.addView(iconButton("settings","Nearby mode settings",this::settings)); root.addView(header);
        homeScroll = new ScrollView(this); homeScroll.setFillViewport(true); LinearLayout body = column(); homeScroll.addView(body); root.addView(homeScroll,new LinearLayout.LayoutParams(-1,0,1));
        gap(body,28); TextView eyebrow = text("OFFLINE. ON YOUR TERMS.",11,palette.clay); eyebrow.setLetterSpacing(.12f); body.addView(eyebrow);
        add(body,heading("Good company.\nA little closer.",36),8);
        add(body,text("A quiet place to find each other.\nNo accounts. No internet needed.",14,palette.muted),16);
        LinearLayout availability = column(); availability.setPadding(dp(16),dp(16),dp(16),dp(16)); availability.setBackground(shape(palette.sage,22,false));
        LinearLayout top = new LinearLayout(this); top.setGravity(Gravity.CENTER_VERTICAL); top.addView(icon("waves",palette.sageInk,24));
        availabilityTitle = text("Go nearby",16,palette.ink); availabilityTitle.setTypeface(null,Typeface.BOLD); availabilityTitle.setPadding(dp(10),0,0,0); top.addView(availabilityTitle,new LinearLayout.LayoutParams(0,-2,1));
        availabilitySwitch = new Switch(this); availabilitySwitch.setContentDescription("Go nearby"); availabilitySwitch.setMinHeight(dp(48));
        availabilitySwitch.setThumbTintList(ColorStateList.valueOf(palette.green)); availabilitySwitch.setTrackTintList(ColorStateList.valueOf(palette.muted));
        top.addView(availabilitySwitch); availability.addView(top);
        availabilityDetail = text("Find each other when you choose.",12,palette.sageInk); add(availability,availabilityDetail,5);
        durationButton = button(durationLabel(),false,this::settings); durationButton.setTextSize(12); durationButton.setBackgroundColor(android.graphics.Color.TRANSPARENT); availability.addView(durationButton);
        add(body,availability,22);
        availabilitySwitch.setOnCheckedChangeListener((b,on) -> {
            if (updatingSwitch) return;
            if (on) {
                if (service == null || service.identitySnapshot() == null) {
                    setSwitchQuietly(false);
                    nearbyError("Local identity is not ready. Try again in a moment.");
                    return;
                }
                if (!permissions()) {
                    setSwitchQuietly(false);
                    return;
                }
                // Direct 1-tap start using saved handle, duration, and alert preference.
                startService(new Intent(this, NearbyService.class)
                        .setAction(NearbyService.START)
                        .putExtra("minutes", preferredMinutes)
                        .putExtra("alerts", preferredAlerts));
            } else if (service != null) {
                service.stopNearby();
            }
        });
        LinearLayout label = new LinearLayout(this); label.setGravity(Gravity.CENTER_VERTICAL);
        TextView here = text("Here with you",16,palette.ink); here.setTypeface(null,Typeface.BOLD); label.addView(here,new LinearLayout.LayoutParams(0,-2,1)); count = text("Nearby mode is off",11,palette.muted); label.addView(count); add(body,label,24);
        devices = column(); peerRows.clear();
        emptyPeers = text("Your space, your pace.\nGo nearby when you want to be found.",14,palette.muted);
        emptyPeers.setPadding(dp(14),dp(18),dp(14),dp(18));
        devices.addView(emptyPeers);
        add(body,devices,12);
        cancelAction = button("Cancel request", false, () -> { if (service != null) service.disconnect(); });
        cancelAction.setVisibility(View.GONE);
        add(body, cancelAction, 10);
        status = text(note,13,palette.clay); add(body,status,10);
        TextView privacy = text("Only peers advertising F1rth appear here.\nNames aren't verified until you compare security codes.",11,palette.muted); add(body,privacy,12);
        TextView footer = text("One to one. No saved chat history.",12,palette.muted); footer.setGravity(Gravity.CENTER); add(body,footer,24);
        add(body,button("Privacy, simply explained",false,this::about),12); gap(body,12); nearbyChanged();
    }
    private void setSwitchQuietly(boolean checked) {
        if (availabilitySwitch == null) return;
        updatingSwitch = true; availabilitySwitch.setChecked(checked); updatingSwitch = false;
    }
    private String durationLabel() {
        return "Nearby for " + (preferredMinutes == 60 ? "1 hour" : preferredMinutes + " min") + " · change";
    }
    @Override public void nearbyChanged() {
        if (!phase.isHome() || availabilitySwitch == null || devices == null) return;
        if (cancelAction != null && cancelAction.getVisibility() != View.GONE) cancelAction.setVisibility(View.GONE);
        if (devices.getVisibility() != View.VISIBLE) devices.setVisibility(View.VISIBLE);
        boolean active = service != null && service.active();
        setSwitchQuietly(active);
        availabilityTitle.setText(active ? "You're nearby." : "Go nearby");
        IdentityStore.Snapshot identity = service == null ? null : service.identitySnapshot();
        String name = identity != null ? "@" + identity.handle : "your handle";
        availabilityDetail.setText(active ? "Visible as " + name + " · " + service.remainingMinutes()+" min left" : "Find each other when you choose.");
        if (durationButton != null) durationButton.setText(durationLabel());
        List<NearbyRadio.Peer> peers = service == null ? Collections.emptyList() : service.peers();
        count.setText(active ? peers.size()+" · looking nearby" : "Nearby mode is off");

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
                String msg = active
                        ? "Looking for company…\nEnable Nearby mode on the other phone too."
                        : "Your space, your pace.\nGo nearby when you want to be found.";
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
                    existing.label.setText("@" + p.handle);
                    existing.root.setContentDescription("Request chat with @" + p.handle + ", identity not verified");
                }
            } else {
                PeerRow created = createPeerRow(p);
                peerRows.put(p.id(), created);
                add(devices, created.root, 8);
            }
        }
    }
    private PeerRow createPeerRow(NearbyRadio.Peer p) {
        LinearLayout row = new LinearLayout(this); row.setGravity(Gravity.CENTER_VERTICAL); row.setPadding(dp(14),dp(14),dp(14),dp(14));
        row.setBackground(new RippleDrawable(ColorStateList.valueOf(palette.sage),shape(palette.card,20,true),null));
        TextView avatar = text(p.handle.substring(0,1).toUpperCase(Locale.ROOT),25,palette.sageInk); avatar.setTypeface(Typeface.create("serif",Typeface.NORMAL)); avatar.setGravity(Gravity.CENTER); avatar.setBackground(shape(palette.sage,16,false)); row.addView(avatar,new LinearLayout.LayoutParams(dp(48),dp(48)));
        LinearLayout info = column(); info.setPadding(dp(12),0,dp(8),0); TextView label = text("@"+p.handle,16,palette.ink); label.setTypeface(null,Typeface.BOLD); info.addView(label); add(info,text("Available · identity not verified",11,palette.muted),4); row.addView(info,new LinearLayout.LayoutParams(0,-2,1)); row.addView(icon("chevron",palette.muted,18));
        row.setContentDescription("Request chat with @"+p.handle+", identity not verified"); row.setFocusable(true); row.setClickable(true);
        PeerRow holder = new PeerRow(row, avatar, label, p);
        row.setOnClickListener(v -> requestChat(holder.peer));
        return holder;
    }
    private boolean permissions() {
        BluetoothManager manager = getSystemService(BluetoothManager.class); BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        if (adapter == null) { nearbyError("This device does not support Bluetooth."); return false; }
        List<String> missing = new ArrayList<>();
        String[] required = new String[]{Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT,Manifest.permission.BLUETOOTH_ADVERTISE};
        for (String p : required) if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) missing.add(p);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) missing.add(Manifest.permission.POST_NOTIFICATIONS);
        if (!missing.isEmpty()) { requestPermissions(missing.toArray(new String[0]),1); return false; }
        NotificationManager notifications = getSystemService(NotificationManager.class);
        NotificationChannel ongoing = notifications.getNotificationChannel("nearby");
        if (!notifications.areNotificationsEnabled() || ongoing != null && ongoing.getImportance() == NotificationManager.IMPORTANCE_NONE) {
            dialog = SecureUi.show(new AlertDialog.Builder(this).setTitle("Nearby mode needs its Stop notification")
                    .setMessage("Allow F1rth notifications and the Nearby mode category so availability stays visible and easy to stop.")
                    .setNegativeButton("Not now",null).setPositiveButton("Settings",(d,w) -> startActivityForResult(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,getPackageName()),4)));
            return false;
        }
        if (!adapter.isEnabled()) { startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE),2); return false; }
        return true;
    }
    private void appPermissions() {
        startActivityForResult(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,android.net.Uri.parse("package:"+getPackageName())),5);
    }
    private void sheet(String title, LinearLayout body) {
        dismissDialog(); body.setPadding(dp(22),dp(20),dp(22),dp(18));
        ScrollView scroll = new ScrollView(this); scroll.addView(body);
        dialog = SecureUi.show(new AlertDialog.Builder(this).setView(scroll));
        Window window = dialog.getWindow(); if (window != null) { window.setBackgroundDrawable(shape(palette.paper,24,false)); window.setGravity(Gravity.BOTTOM); window.setLayout(-1,-2); }
        dialog.setTitle(title);
    }
    private void settings() {
        IdentityStore.Snapshot identity = service == null ? null : service.identitySnapshot();
        if (identity == null) { nearbyError("Local identity is not ready. Try again in a moment."); return; }
        LinearLayout body = column(); body.addView(heading("Be nearby. By choice.",28));
        add(body,text("Make yourself available for a little while—even when F1rth isn't on screen.",14,palette.muted),12);
        add(body,text("Your local handle",12,palette.ink),18); EditText handle = new EditText(this); handle.setSingleLine(); handle.setTextSize(16); handle.setSaveEnabled(false); handle.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO); handle.setTextColor(palette.ink); handle.setBackgroundTintList(ColorStateList.valueOf(palette.green));
        handle.setText(identity.handle);
        handle.setFilters(new InputFilter[]{new InputFilter.LengthFilter(24)}); body.addView(handle);
        add(body,text("Shared with nearby peers who ask. Not a verified identity.",11,palette.muted),7);
        add(body,text("Stay nearby for",12,palette.ink),18); RadioGroup times = new RadioGroup(this); times.setOrientation(LinearLayout.HORIZONTAL);
        for (int minutes : new int[]{15,30,60}) { RadioButton b = new RadioButton(this); b.setId(View.generateViewId()); b.setTag(minutes); b.setText(minutes == 60 ? "1 hour" : minutes+" min"); b.setTextColor(palette.ink); b.setButtonTintList(ColorStateList.valueOf(palette.green)); times.addView(b,new RadioGroup.LayoutParams(0,-2,1)); if (minutes == preferredMinutes) times.check(b.getId()); } body.addView(times);
        CheckBox alerts = new CheckBox(this); alerts.setText("Let me know when someone appears"); alerts.setTextSize(13); alerts.setTextColor(palette.ink); alerts.setChecked(preferredAlerts); alerts.setButtonTintList(ColorStateList.valueOf(palette.green)); add(body,alerts,12);
        add(body,text("Names hidden on the lock screen. Repeated sightings are rate-limited.",11,palette.muted),3);
        TextView warning = text("Nearby mode uses Bluetooth and keeps the CPU awake (not the screen), so it uses battery. Stops at the selected time. Nearby observers can detect F1rth and request your handle. No automatic start at boot.",12,palette.sageInk); warning.setPadding(dp(12),dp(12),dp(12),dp(12)); warning.setBackground(shape(palette.sage,14,false)); add(body,warning,16);
        add(body,button("Start nearby mode",true,() -> {
            if (phase.isActiveSession() || (service != null && service.busy())) {
                dismissDialog();
                Toast.makeText(this, "Finish or cancel the current request first.", Toast.LENGTH_SHORT).show();
                return;
            }
            int minutes = 30; for (int i=0;i<times.getChildCount();i++) if (((RadioButton)times.getChildAt(i)).isChecked()) minutes = (Integer)times.getChildAt(i).getTag();
            String value = Identity.handle(handle.getText().toString()); boolean notify = alerts.isChecked();
            dismissDialog();
            if (!permissions()) return;
            // Persist preferences only after permissions pass so the form never half-saves.
            preferredMinutes = minutes; preferredAlerts = notify;
            getSharedPreferences("appearance", MODE_PRIVATE).edit()
                    .putInt("nearby_minutes", minutes).putBoolean("nearby_alerts", notify).apply();
            if (durationButton != null) durationButton.setText(durationLabel());
            if (service != null) service.saveHandleAndStart(value, minutes, notify);
        }),18);
        add(body,button("Remembered contacts",false,this::contacts),10);
        add(body,button("Appearance: system / light / dark",false,this::appearance),8);
        add(body,button("Android app permissions",false,this::appPermissions),8);
        add(body,button("Close",false,this::dismissDialog),8); sheet("Nearby mode settings",body);
    }
    private void appearance() {
        dismissDialog(); String[] values = {"system","light","dark"};
        String current = getSharedPreferences("appearance",MODE_PRIVATE).getString("theme","system"); int selected = Arrays.asList(values).indexOf(current);
        dialog = SecureUi.show(new AlertDialog.Builder(this).setTitle("Appearance").setSingleChoiceItems(new String[]{"Follow Android","Warm ivory","Forest dark"},selected,(d,w) -> {
            getSharedPreferences("appearance",MODE_PRIVATE).edit().putString("theme",values[w]).apply(); d.dismiss(); recreate();
        }).setNegativeButton("Cancel",null));
    }
    private void contacts() {
        IdentityStore.Snapshot identity = service == null ? null : service.identitySnapshot();
        if (identity == null) return;
        LinearLayout body = column(); body.addView(heading("People you remember.",28));
        add(body,text("Only a verified public key grants automatic trust. Handles and radio addresses do not.",13,palette.muted),12);
        List<TrustPolicy.Contact> contacts = identity.contacts;
        if (contacts.isEmpty()) add(body,text("No remembered contacts yet.",14,palette.muted),20);
        for (TrustPolicy.Contact c : contacts) {
            add(body,text("@"+c.name+" · "+(c.verified ? "Verified contact" : "First-seen key · unverified"),14,palette.ink),18);
            add(body,text("Identity: "+c.key.substring(0,12)+"…",11,palette.muted),5);
            add(body,button("Forget @"+c.name,false,() -> {
                dismissDialog(); dialog = SecureUi.show(new AlertDialog.Builder(this).setTitle("Forget this identity?")
                        .setMessage("This removes the remembered public key and change warnings for @"+c.name+". Future connections will be unverified until you verify again. Do not do this just because a stranger asks.")
                        .setNegativeButton("Keep contact",null).setPositiveButton("Forget",(d,w) -> {
                            dismissDialog();
                            if (service != null) service.forgetContact(c.key, () -> {
                                if (foreground && phase.isHome() && dialog == null) contacts();
                            }, () -> nearbyError("Contact could not be removed."));
                        }));
            }),8);
        }
        add(body,button("Close",false,this::dismissDialog),18); sheet("Remembered contacts",body);
    }
    private void requestChat(NearbyRadio.Peer p) {
        if(service==null)return;
        if(service.busy()) { Toast.makeText(this,"Finishing the previous Bluetooth connection. Try again in a moment.",Toast.LENGTH_SHORT).show(); return; }
        final String peerId = p.id();
        LinearLayout body = column(); body.addView(heading("Say hello to @"+p.handle+".",30));
        add(body,text("Ask for a moment together. They'll choose whether to accept. This discovery handle is not verified.",15,palette.muted),18);
        add(body,button("Request a chat",true,() -> {
            dismissDialog();
            NearbyRadio.Peer target = service == null ? null : service.peerById(peerId);
            if (target == null) {
                nearbyChanged();
                nearbyError("That peer is no longer nearby. Wait for discovery to refresh.");
                return;
            }
            try {
                service.connect(target); phase = SessionPhase.OUTGOING_REQUEST; peer = "@"+target.handle;
                showWaitingAction("Requesting " + peer + "… waiting for their approval.", "Cancel request");
            } catch (Exception e) { nearbyError("Could not request this phone. Make sure both phones run F1rth 0.3 and Nearby mode is active."); }
        }),22); add(body,button("Not now",false,this::dismissDialog),10); sheet("Chat request",body);
    }
    @Override public void incoming(String name) {
        if (!foreground) return;
        phase = SessionPhase.INCOMING_CONSENT; peer = name; LinearLayout body = column(); body.addView(heading("Someone's here.",32));
        add(body,text(name+" would like to chat. Identity not verified.",16,palette.ink),20);
        add(body,text("Accept only if you're expecting this person. After connecting, verify a security code or explicitly choose an unverified chat.",14,palette.muted),14);
        add(body,button("Accept request",true,() -> {
            dismissDialog();
            phase = SessionPhase.HANDSHAKING;
            showWaitingAction("Establishing hybrid-PQ encrypted connection…", "Cancel handshake");
            service.accept();
        }),26);
        add(body,button("Not now",false,() -> { dismissDialog(); service.disconnect(); }),10); sheet("Nearby chat request",body);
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
        session = info; peer = "@"+info.handle;
        if (info.trust == TrustPolicy.Status.KEY_CHANGED) {
            dismissDialog(); dialog = SecureUi.show(new AlertDialog.Builder(this).setTitle("Identity changed · connection blocked")
                    .setMessage("This radio address conflicts with remembered " + (info.conflict==null ? "identity" : "@"+info.conflict.name+" ("+(info.conflict.verified ? "verified" : "unverified")+", key "+info.conflict.key.substring(0,12)+"…)") + ". The presented key is different. It might be a reinstall, address reuse, or an impersonator. No messages can be sent. Independently review that conflicting record—do not delete another person's verified key because a radio address was reused.")
                    .setPositiveButton("Disconnect",(d,w) -> service.disconnect()).setOnCancelListener(d -> service.disconnect())); return;
        }
        if (info.verified) { dismissDialog(); status.setText("Known identity confirmed for "+peer+" · waiting for their consent."); return; }
        codeSheet(false);
    }
    private void codeSheet(boolean inChat) {
        if (session == null) return;
        LinearLayout body = column(); body.addView(heading("Same code.\nSame conversation.",30));
        add(body,text("Compare all eight groups with "+peer+" in person, or through an independent trusted channel. Every group must match.",14,palette.muted),16);
        LinearLayout codes = column(); codes.setBackground(shape(palette.card,20,true)); codes.setPadding(dp(12),dp(15),dp(12),dp(15));
        String[] groups = session.code.split(" ");
        for (int row=0;row<2;row++) { LinearLayout line = new LinearLayout(this); for (int col=0;col<4;col++) { TextView group = text(groups[row*4+col],19,palette.ink); group.setTypeface(Typeface.MONOSPACE); group.setGravity(Gravity.CENTER); group.setPadding(0,dp(9),0,dp(9)); line.addView(group,new LinearLayout.LayoutParams(0,-2,1)); } codes.addView(line); }
        codes.setContentDescription("Security code: "+session.code); add(body,codes,20);
        add(body,text("Don't approve a different code—or one supplied only through the connection you're checking. Verification remembers this public identity key, not your messages.",12,palette.muted),14);
        if (!session.verified) add(body,button("All eight groups match · remember",true,() -> {
            dismissDialog(); if (inChat) service.rememberVerified(); else { status.setText("Approved by you · waiting for the other person…"); service.approve(true); }
        }),22);
        if (!inChat) add(body,button("Chat without verification",false,() -> {
            dismissDialog(); dialog = SecureUi.show(new AlertDialog.Builder(this).setTitle("Encrypted, but identity not verified")
                    .setMessage("This connection encrypts messages, but you have not established who holds the other key. An initial impersonator or man-in-the-middle cannot be ruled out. F1rth will remember the first-seen key without marking it verified.")
                    .setNegativeButton("Go back",(d,w) -> codeSheet(false)).setPositiveButton("Continue unverified",(d,w) -> { status.setText("Unverified consent sent · waiting for the other person…"); service.approve(false); }).setOnCancelListener(d -> service.disconnect()));
        }),10);
        add(body,button(inChat ? "Close" : "Codes don't match · stop",false,() -> { dismissDialog(); if (!inChat && service != null) service.disconnect(); }),10);
        sheet(inChat ? "Connection identity" : "Verify connection",body);
        if (!inChat) { dialog.setCanceledOnTouchOutside(false); dialog.setOnCancelListener(d -> service.disconnect()); }
    }
    @Override public void ready(BluetoothLink.Info info) {
        dismissDialog(); chatLog.clear(); session = info; if (info != null) peer = "@"+info.handle; phase = SessionPhase.CHATTING; base();
        devices = null; homeScroll = null; peerRows.clear(); emptyPeers = null; cancelAction = null; durationButton = null; availabilitySwitch = null; status = null;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout header = new LinearLayout(this); header.setGravity(Gravity.CENTER_VERTICAL); header.addView(iconButton("back","End conversation",this::confirmEnd));
        LinearLayout person = column(); TextView title = text(peer,20,palette.ink); title.setTypeface(null,Typeface.BOLD); person.addView(title);
        headerTrust = text(info != null && info.verified ? "Verified contact · direct Bluetooth · hybrid PQ" : "Encrypted · identity not verified · hybrid PQ",11,info != null && info.verified ? palette.sageInk : palette.clay); add(person,headerTrust,4); header.addView(person,new LinearLayout.LayoutParams(0,-2,1)); header.addView(iconButton("close","End conversation",this::confirmEnd)); root.addView(header);
        verifyButton = button(info != null && info.verified ? "View connection identity" : "Verify identity",false,() -> codeSheet(true)); verifyButton.setTextSize(12); add(root,verifyButton,8);

        messages = new ListView(this);
        messages.setDivider(null);
        messages.setDividerHeight(0);
        messages.setSelector(android.R.color.transparent);
        messages.setStackFromBottom(false);
        messages.setClipToPadding(false);
        messages.setPadding(0, dp(4), 0, dp(8));
        TextView tip = text("Just between you two.\nMessages disappear when this session ends.\nLeaving the chat or locking your phone ends it.",12,palette.muted);
        tip.setGravity(Gravity.CENTER); tip.setPadding(dp(10),dp(18),dp(10),dp(22));
        messages.addHeaderView(tip, null, false);
        chatAdapter = new ChatListAdapter(this, palette, chatLog, peer);
        messages.setAdapter(chatAdapter);
        messages.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView view, int scrollState) { }
            @Override public void onScroll(AbsListView view, int firstVisible, int visibleCount, int totalCount) {
                if (jumpLatest != null && jumpLatest.getVisibility() == View.VISIBLE && isListAtBottom(view)) {
                    jumpLatest.setVisibility(View.GONE);
                }
            }
        });
        root.addView(messages, new LinearLayout.LayoutParams(-1, 0, 1));

        // Placed between list and composer so it never obscures message text and keeps a 48dp touch target.
        jumpLatest = button("↓ New messages", true, this::scrollToLatest);
        jumpLatest.setTextSize(13);
        jumpLatest.setVisibility(View.GONE);
        add(root, jumpLatest, 6);

        LinearLayout composer = new LinearLayout(this); composer.setGravity(Gravity.CENTER_VERTICAL); composer.setPadding(dp(14),dp(5),dp(5),dp(5)); composer.setBackground(shape(palette.card,25,true));
        input = new EditText(this); input.setId(R.id.message_input); input.setSaveEnabled(false); input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO); input.setHint("Say something…"); input.setHintTextColor(palette.muted); input.setTextColor(palette.ink); input.setTextSize(16); input.setMaxLines(4); input.setBackgroundColor(android.graphics.Color.TRANSPARENT); input.setPadding(0,dp(8),dp(7),dp(8));
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING); input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(4096)}); composer.addView(input,new LinearLayout.LayoutParams(0,-2,1));
        ImageButton sendButton = iconButton("send","Send",this::sendMessage); sendButton.setId(R.id.send_message); sendButton.setImageDrawable(new F1rthUi.Icon("send",palette.onGreen)); sendButton.setBackground(new RippleDrawable(ColorStateList.valueOf(palette.sage),shape(palette.green,24,false),null)); composer.addView(sendButton); add(root,composer,8);
        TextView foot = text("No saved history. Just this moment.",10,palette.muted); foot.setGravity(Gravity.CENTER); add(root,foot,8);
    }
    private boolean isListAtBottom(AbsListView list) {
        return list == null || list.getCount() == 0 || !list.canScrollVertically(1);
    }
    private void scrollToLatest() {
        ListView list = messages;
        if (list == null) return;
        if (jumpLatest != null) jumpLatest.setVisibility(View.GONE);
        list.post(() -> {
            if (messages != list) return;
            int last = list.getCount() - 1;
            if (last >= 0) list.setSelectionFromTop(last, -100000);
        });
    }
    private void updateChat(boolean forceBottom, boolean incoming, Runnable mutate) {
        ListView list = messages;
        if (list == null || chatAdapter == null) {
            mutate.run();
            return;
        }
        // Read the anchor ID directly from the currently bound top row view so back-to-back
        // appends before the next layout pass cannot shift the anchor even at the 200-row cap.
        boolean followBottom = forceBottom || isListAtBottom(list);
        long anchorLocalId = -1;
        int anchorTop = 0;
        if (!followBottom && list.getChildCount() > 0) {
            View topChild = list.getChildAt(0);
            anchorLocalId = ChatListAdapter.localIdOf(topChild);
            if (anchorLocalId > 0) {
                anchorTop = topChild.getTop() - list.getPaddingTop();
            }
        }
        mutate.run();
        chatAdapter.notifyDataSetChanged();
        if (followBottom) {
            scrollToLatest();
        } else {
            if (anchorLocalId > 0) {
                int newIndex = chatLog.indexOfLocalId(anchorLocalId);
                if (newIndex >= 0) {
                    list.setSelectionFromTop(newIndex + list.getHeaderViewsCount(), anchorTop);
                }
            }
            if (incoming && jumpLatest != null) jumpLatest.setVisibility(View.VISIBLE);
        }
    }
    @Override public void trustUpdated(BluetoothLink.Info info) {
        session = info; if (headerTrust != null) { headerTrust.setText("Verified contact · direct Bluetooth · hybrid PQ"); headerTrust.setTextColor(palette.sageInk); } if (verifyButton != null) verifyButton.setText("View connection identity");
        Toast.makeText(this,"Identity verified and remembered",Toast.LENGTH_SHORT).show();
    }
    private void sendMessage() {
        if (input == null || service == null || chatAdapter == null) return;
        String value = input.getText().toString(); if (value.trim().isEmpty()) return;
        if (value.getBytes(StandardCharsets.UTF_8).length > SecureChannel.MAX_TEXT_BYTES) { Toast.makeText(this,"Maximum 4,096 UTF-8 bytes",Toast.LENGTH_SHORT).show(); return; }
        long localId = chatLog.reserveLocalId();
        BluetoothLink.SendStatus result = service.send(localId, value);
        if (result == BluetoothLink.SendStatus.QUEUE_FULL) {
            Toast.makeText(this, "Wait for delivery before sending more", Toast.LENGTH_SHORT).show();
            return;
        }
        if (result == BluetoothLink.SendStatus.NOT_READY) {
            Toast.makeText(this, "Conversation is not ready to send", Toast.LENGTH_SHORT).show();
            return;
        }
        // Only append and clear the draft after the session accepts ownership of the send.
        input.getText().clear();
        updateChat(true, false, () -> chatLog.addSending(localId, value, time()));
    }
    @Override public void sent(long localId, long id, String value) {
        if (chatAdapter == null || !phase.isChatting()) return;
        updateChat(false, false, () -> {
            if (localId > 0) chatLog.markSent(localId, id, time());
            else chatLog.addSent(id, value, time());
        });
    }
    @Override public void received(String value) {
        if (chatAdapter == null || !phase.isChatting()) return;
        updateChat(false, true, () -> chatLog.addIncoming(value, time()));
    }
    @Override public void delivered(long id) {
        if (chatAdapter == null || !phase.isChatting()) return;
        updateChat(false, false, () -> chatLog.markDelivered(id, time()));
    }
    private String time() { return DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date()); }
    private void confirmEnd() {
        dialog = SecureUi.show(new AlertDialog.Builder(this).setTitle("Leave this moment?").setMessage("End the conversation and clear its messages. Nothing is saved in F1rth's chat history.")
                .setNegativeButton("Keep chatting",null).setPositiveButton("End & clear",(d,w) -> { if (service != null) service.disconnect(); else ended("Conversation ended. Messages cleared."); }));
    }
    private void clearChat() {
        if (input != null) input.getText().clear();
        chatLog.clear();
        if (messages != null) {
            messages.setOnScrollListener(null);
            messages.setAdapter(null);
        }
        if (chatAdapter != null) chatAdapter.notifyDataSetChanged();
        chatAdapter = null; input = null; messages = null; jumpLatest = null;
        headerTrust = null; verifyButton = null; session = null;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
    @Override public void ended(String reason) {
        boolean wasChatting = phase.isChatting();
        boolean wasActive = phase.isActiveSession();
        clearChat();
        if (!wasChatting && devices != null && status != null) {
            // Stay on the existing home view tree when canceling a pending request so rows and scroll stay intact.
            // If already in HOME, preserve any open Settings/Contacts/Privacy sheet.
            if (wasActive) dismissDialog();
            phase = SessionPhase.HOME;
            status.setText(reason);
            nearbyChanged();
            ScrollView scroller = homeScroll;
            int targetY = savedHomeScrollY;
            if (wasActive && scroller != null && targetY > 0) {
                scroller.post(() -> { if (homeScroll == scroller && phase.isHome()) scroller.scrollTo(0, targetY); });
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
    private void dismissDialog() { if (dialog != null) { dialog.dismiss(); dialog = null; } }
    private void about() {
        LinearLayout body = column(); body.addView(heading("Close by. Not online.",29));
        add(body,text("No accounts. No server.\nDiscovery and conversations happen over Bluetooth. Nearby handles and advertisements can be imitated.",14,palette.muted),18);
        add(body,text("A remembered key, not a saved chat.\nVerify once to remember a contact's public identity key. First-seen keys are unverified; changed keys at known endpoints block chat. A new radio address and handle never grant trust.",14,palette.muted),18);
        add(body,text("A conversation, not a record.\nMessages stay in memory (latest 200 shown). Leaving the chat or locking the phone ends it. Screenshots and backups remain disabled. The other person can still photograph or copy messages.",14,palette.muted),18);
        add(body,text("Available only by choice.\nNearby mode is timed and user-started, with an ongoing stop notification. It keeps the CPU awake, not the screen, and uses battery while active. Nearby observers can detect the signal and request your handle. No automatic start at boot.",14,palette.muted),18);
        add(body,text("Hybrid PQ key establishment: X-Wing (ML-KEM-768 + X25519), with ML-DSA-65 identity signatures and NoisePSK XX transport encryption. Uses pinned Bouncy Castle 1.87. This custom protocol integration is experimental and not independently audited—not quantum-proof or Signal's Double Ratchet. Unverified chats still cannot rule out an initial impersonator. Both phones need 0.3; older trusted identities must be verified again.",12,palette.muted),18);
        add(body,button("Got it",true,this::dismissDialog),22); sheet("Privacy",body);
    }
    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request,permissions,results);
        boolean denied = false; for (int result : results) if (result != PackageManager.PERMISSION_GRANTED) denied = true;
        nearbyError(denied ? "Permission denied. Use Nearby settings → Android app permissions to allow Bluetooth/Location and notifications, then try again." : "Permission updated. Tap Go nearby again. Background Nearby mode also needs notifications.");
    }
    @Override protected void onActivityResult(int request, int result, Intent data) { super.onActivityResult(request,result,data); nearbyError("Tap Go nearby again when Bluetooth is ready."); }
    @Override public void onBackPressed() { if (phase.isActiveSession()) confirmEnd(); else super.onBackPressed(); }
    @Override protected void onStart() {
        super.onStart(); foreground = true;
        if (phase.isActiveSession()) { ended("Previous conversation ended. Messages cleared."); }
        bound = bindService(new Intent(this,NearbyService.class),connection,Context.BIND_AUTO_CREATE);
    }
    @Override protected void onStop() {
        foreground = false;
        if (service != null) service.detach(this);
        if (bound) { unbindService(connection); bound = false; } service = null;
        if (phase.isActiveSession()) { ended("Conversation ended. Messages cleared."); }
        dismissDialog(); super.onStop();
    }
}
