package app.f1rth;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import app.f1rth.core.SecureChannel;
import app.f1rth.core.Identity;
import app.f1rth.core.PqIdentity;
import app.f1rth.core.TrustPolicy;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.io.*;
import java.util.concurrent.*;

/** Dependency-free device checks. UI callbacks are exercised directly; radio testing is separate. */
public final class SmokeRunner extends OverlayProbeRunner {
    private int checks;
    private boolean overlayProbe;
    @Override public void onCreate(Bundle args) {
        overlayProbe = "true".equals(args.getString("overlay_probe"));
        super.onCreate(args);
    }
    private void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); checks++; }
    private boolean contains(View v, String text) {
        if (v instanceof TextView && ((TextView)v).getText().toString().contains(text)) return true;
        if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup)v).getChildCount(); i++) if (contains(((ViewGroup)v).getChildAt(i), text)) return true;
        return false;
    }
    private ListView findListView(View root) {
        ArrayDeque<View> queue = new ArrayDeque<>(); queue.add(root);
        while (!queue.isEmpty()) {
            View v = queue.removeFirst();
            if (v instanceof ListView) return (ListView) v;
            if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) queue.add(((ViewGroup) v).getChildAt(i));
        }
        return null;
    }
    private View find(View v, String exact) {
        if (v instanceof TextView && ((TextView)v).getText().toString().equals(exact)) return v;
        if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup)v).getChildCount(); i++) { View found = find(((ViewGroup)v).getChildAt(i), exact); if (found != null) return found; }
        return null;
    }
    private void androidCrypto() throws Exception {
        PipedInputStream ai = new PipedInputStream(16384), bi = new PipedInputStream(16384);
        PipedOutputStream ao = new PipedOutputStream(bi), bo = new PipedOutputStream(ai);
        ExecutorService ex = Executors.newSingleThreadExecutor();
        // Keep the responder's thread alive while its piped stream is in use.
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<SecureChannel> peer = new CompletableFuture<>();
        ex.submit(() -> { try { peer.complete(new SecureChannel(bi, bo, false)); release.await(); } catch (Exception e) { peer.completeExceptionally(e); } });
        try (SecureChannel a = new SecureChannel(ai, ao, true)) {
            SecureChannel b = peer.get(10, TimeUnit.SECONDS);
            try {
                check(a.verificationCode().equals(b.verificationCode()), "Android handshake fingerprints");
                a.approve(); b.receive(); b.approve(); a.receive();
                check(a.isVerified() && b.isVerified(), "Android mutual consent");
                a.sendText("Hello 👋 from Android"); SecureChannel.Event e = b.receive();
                check(e.text.equals("Hello 👋 from Android"), "Android Unicode encryption");
                b.acknowledge(e.id); check(a.receive().type == SecureChannel.ACK, "Android delivery receipt");
            } finally { b.close(); }
        } finally { release.countDown(); ex.shutdownNow(); ai.close(); bi.close(); ao.close(); bo.close(); }
    }
    private void identitiesAndBoundedBle() throws Exception {
        IdentityStore one = new IdentityStore(getTargetContext()), two = new IdentityStore(getTargetContext());
        byte[] a = one.privateKey(), b = two.privateKey(), remote = Identity.publicKey(Identity.generate());
        String key = Identity.hex(remote), address = "TEST-LOCATOR";
        Identity.requirePublic(remote); check(true,"Android accepts a valid X25519 public identity");
        try { Identity.requirePublic(new byte[32]); throw new AssertionError("Low-order identity accepted"); }
        catch (java.io.IOException expected) { checks++; }
        try {
            check(Arrays.equals(a,b), "Android identity persists across store instances");
            byte[] sealedBytes = java.nio.file.Files.readAllBytes(new File(getTargetContext().getFilesDir(), "identity-v3.sealed").toPath());
            check(!new String(sealedBytes, java.nio.charset.StandardCharsets.ISO_8859_1).contains(Identity.hex(a)), "Encrypted identity file does not contain plaintext private-key encoding");
            one.remember(remote,"qa-peer",address,false);
            check(one.assess(remote,address) == TrustPolicy.Status.KNOWN_UNVERIFIED, "First seen is not verified");
            check(new IdentityStore(getTargetContext()).assess(remote,address) == TrustPolicy.Status.KNOWN_UNVERIFIED, "First seen persists across store instances");
            one.remember(remote,"qa-peer",address,true);
            check(new IdentityStore(getTargetContext()).assess(remote,"NEW-LOCATOR") == TrustPolicy.Status.VERIFIED, "Trust follows cryptographic key, not radio address");
            one.remember(remote,"spoofed-name",address,false);
            IdentityStore reloaded = new IdentityStore(getTargetContext());
            check(reloaded.assess(remote,address) == TrustPolicy.Status.VERIFIED, "Unverified consent cannot demote verified contact");
            check(reloaded.trustedName(remote).equals("qa-peer"), "Verified contact label cannot be overwritten by remote handle");
            byte[] changed = Identity.publicKey(Identity.generate());
            check(reloaded.assess(changed,address) == TrustPolicy.Status.KEY_CHANGED, "Changed key is blocked at known locator");
            try { reloaded.remember(changed,"qa-peer",address,false); throw new AssertionError("Changed key overwritten"); }
            catch (IllegalStateException expected) { checks++; }
            // Forgotten verified contact must not be silently recreated by an auto-verified reconnect.
            one.forget(key);
            try { one.remember(remote,"qa-peer",address,true,true); throw new AssertionError("Forgotten verified contact resurrected"); }
            catch (IllegalStateException expected) { checks++; }
        } finally { one.forget(key); Arrays.fill(a,(byte)0); Arrays.fill(b,(byte)0); }
        check(new IdentityStore(getTargetContext()).assess(remote,address) == TrustPolicy.Status.NEW, "Explicit forget removes old continuity record");
        NearbyRadio radio = new NearbyRadio(getTargetContext(),new NearbyRadio.Listener() {
            public void found(NearbyRadio.Peer p) { } public void incoming(NearbyRadio.Pipe p) { }
            public void connected(NearbyRadio.Pipe p) { } public void closed(NearbyRadio.Pipe p) { }
            public void error(String s) { } public void unavailable(String s) { }
        });
        android.bluetooth.BluetoothAdapter adapter = getTargetContext().getSystemService(android.bluetooth.BluetoothManager.class).getAdapter();
        NearbyRadio.Pipe pipe = radio.new Pipe(adapter.getRemoteDevice("00:11:22:33:44:55"),false);
        try {
            check(!pipe.offer(new byte[513]), "BLE chunks bounded before buffering");
            byte[] packet = new byte[257]; Arrays.fill(packet,(byte)7); packet[0] = 0;
            for (int i=0;i<64;i++) check(pipe.offer(packet), "Bounded stream accepts available capacity");
            check(!pipe.offer(new byte[]{0,7}), "BLE stream rejects overflow");
            byte[] read = new byte[512], expected = new byte[512]; Arrays.fill(expected,(byte)7);
            check(pipe.input.read(read) == 512 && Arrays.equals(read,expected), "BLE stream preserves bytes in order");
            check(!pipe.offer(new byte[]{2,7}), "Unknown GATT envelope rejected");
            check(pipe.offer(new byte[]{1}), "Explicit peer close accepted independently of physical BLE link");
            check(pipe.input.read() == -1, "Close wakes and ends the byte stream");
        } finally { pipe.close(); radio.close(); }
    }
    @Override public void onStart() {
        if (overlayProbe) { super.onStart(); return; }
        Bundle result = new Bundle();
        try {
            PackageInfo info = getTargetContext().getPackageManager().getPackageInfo(getTargetContext().getPackageName(), PackageManager.GET_PERMISSIONS);
            for (String permission : info.requestedPermissions) check(!permission.equals("android.permission.INTERNET"), "No Internet permission");
            check((info.applicationInfo.flags & ApplicationInfo.FLAG_ALLOW_BACKUP) == 0, "Backup disabled");
            androidCrypto(); identitiesAndBoundedBle();
            MainActivity activity = (MainActivity) startActivitySync(new Intent(getTargetContext(), MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            checks += new SecureUiChecks().run(this, activity);
            checks += new ReviewRegressionChecks().run(this, activity);
            runOnMainSync(() -> {
                View view = activity.getWindow().getDecorView();
                check(contains(view, "F1rth"), "Home screen");
                check(contains(view, "Go nearby"), "Opt-in discovery action");
                check((activity.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0, "Screenshot protection");
                // Test rendering through callbacks without pretending this is a Bluetooth session.
                activity.ready(null); view = activity.getWindow().getDecorView();
                check(contains(view, "identity not verified"), "No false verified claim in example header");
                EditText draft = activity.findViewById(R.id.message_input);
                check(!draft.isSaveEnabled(), "Draft is not saved into instance state");
                check(draft.getImportantForAutofill() == View.IMPORTANT_FOR_AUTOFILL_NO, "Draft excluded from autofill");
                char[] longDraft = new char[700]; Arrays.fill(longDraft,'x'); draft.setText(new String(longDraft));
                check(draft.getText().length() == 700, "Four visible editor lines do not truncate long native drafts");
                draft.setText("new unsent draft"); activity.sent(0, 2, "previous submitted message");
                check(draft.getText().toString().equals("new unsent draft"), "Sent callback cannot erase a newer draft");
                check(draft.isEnabled(), "Composer stays enabled while callbacks arrive");
                // Clicking Send while no session is ready must preserve the draft untouched.
                activity.findViewById(R.id.send_message).performClick();
                check(draft.getText().toString().equals("new unsent draft"), "Rejected Send preserves draft");
                draft.setText(""); activity.delivered(2);
                activity.received("Kitchen tea? 👋"); activity.sent(0, 1, "On my way!"); activity.delivered(1);
            });
            // Let the recycling ListView complete its layout pass before asserting rendered bubbles.
            waitForIdleSync();
            runOnMainSync(() -> {
                View view = activity.getWindow().getDecorView();
                check(contains(view, "Kitchen tea? 👋"), "Incoming bubble");
                check(contains(view, "On my way!"), "Outgoing bubble"); check(contains(view, "Delivered"), "Receipt rendering");
                for (int i = 0; i < 210; i++) activity.received("bounded " + i);
            });
            waitForIdleSync();
            runOnMainSync(() -> {
                View view = activity.getWindow().getDecorView();
                ListView list = null;
                ArrayDeque<View> queue = new ArrayDeque<>(); queue.add(view);
                while (!queue.isEmpty()) {
                    View v = queue.removeFirst();
                    if (v instanceof ListView) { list = (ListView) v; break; }
                    if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) queue.add(((ViewGroup) v).getChildAt(i));
                }
                check(list != null && list.getAdapter().getCount() == app.f1rth.core.ChatLog.MAX_ENTRIES + list.getHeaderViewsCount(), "Adapter count bounded at 200 entries + header");
                check(!contains(view, "bounded 0"), "Old messages evicted"); check(contains(view, "bounded 209"), "Latest message retained");
                // Scroll up into history at the 200-row cap, then append a new message:
                // viewport must stay anchored on the same stable message ID despite head eviction.
                list.setSelectionFromTop(20 + list.getHeaderViewsCount(), 0);
            });
            waitForIdleSync();
            final long[] anchoredId = new long[1];
            runOnMainSync(() -> {
                ListView list = findListView(activity.getWindow().getDecorView());
                anchoredId[0] = list.getItemIdAtPosition(list.getFirstVisiblePosition());
                // Two back-to-back appends at the 200-row cap before layout must keep the exact same anchor.
                activity.received("after scroll up 1");
                activity.received("after scroll up 2");
            });
            waitForIdleSync();
            runOnMainSync(() -> {
                View view = activity.getWindow().getDecorView();
                ListView list = findListView(view);
                check(list.getItemIdAtPosition(list.getFirstVisiblePosition()) == anchoredId[0], "Viewport stays anchored on same message ID during head eviction at cap");
                check(contains(view, "New messages"), "Jump-to-latest pill appears when incoming message arrives while scrolled up");
                activity.ended("Test ended"); view = activity.getWindow().getDecorView();
                check(contains(view, "Test ended"), "Disconnect status"); check(!contains(view, "Kitchen tea?"), "Messages cleared");
            });
            // Drain deferred auto-scroll callbacks after clearing history. They must not touch stale views.
            waitForIdleSync();
            runOnMainSync(activity::finish);
            waitForIdleSync();
            result.putString("stream", "\nPASS: " + checks + " Android smoke assertions (crypto, UI, privacy). Radio testing is separate.\n");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable e) {
            result.putString("stream", "\nFAIL: " + android.util.Log.getStackTraceString(e)); finish(Activity.RESULT_CANCELED, result);
        }
    }
}
