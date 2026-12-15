package app.f1rth;

import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.RippleDrawable;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.AbsListView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import app.f1rth.core.ChatLog;
import app.f1rth.core.SecureChannel;
import java.nio.charset.StandardCharsets;
import java.text.DateFormat;
import java.util.Date;

/** Owns the live conversation view tree, recycling ListView, scroll anchoring, and message composer. */
final class ChatScreen {
    interface Host {
        BluetoothLink.SendStatus send(long localId, String text);
        void onVerifyIdentity();
        void onEndRequested();
    }

    private final UiKit ui;
    private final Host host;
    private final ChatLog log = new ChatLog();

    private ListView list;
    private ChatListAdapter adapter;
    private Button jumpLatest;
    private EditText input;
    private TextView headerTrust;
    private Button verifyButton;

    ChatScreen(UiKit ui, Host host) {
        this.ui = ui;
        this.host = host;
    }

    void attachTo(LinearLayout root, String peer, BluetoothLink.Info info) {
        log.clear();
        boolean verified = info != null && info.verified;

        LinearLayout header = new LinearLayout(ui.activity);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(ui.iconButton("back", R.string.end_conversation_cd, host::onEndRequested));

        LinearLayout person = ui.column();
        TextView title = ui.text(peer, 20, ui.palette.ink);
        title.setTypeface(null, Typeface.BOLD);
        person.addView(title);

        headerTrust = ui.text(
                verified ? R.string.chat_trust_verified : R.string.chat_trust_unverified,
                11,
                verified ? ui.palette.sageInk : ui.palette.clay);
        ui.add(person, headerTrust, 4);
        header.addView(person, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(ui.iconButton("close", R.string.end_conversation_cd, host::onEndRequested));
        root.addView(header);

        verifyButton = ui.button(
                verified ? R.string.view_connection_identity : R.string.verify_identity,
                false,
                host::onVerifyIdentity);
        verifyButton.setTextSize(12);
        ui.add(root, verifyButton, 8);

        list = new ListView(ui.activity);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setSelector(android.R.color.transparent);
        list.setStackFromBottom(false);
        list.setClipToPadding(false);
        list.setPadding(0, ui.dp(4), 0, ui.dp(8));

        TextView tip = ui.text(R.string.chat_ephemeral_tip, 12, ui.palette.muted);
        tip.setGravity(Gravity.CENTER);
        tip.setPadding(ui.dp(10), ui.dp(18), ui.dp(10), ui.dp(22));
        list.addHeaderView(tip, null, false);

        adapter = new ChatListAdapter(ui.activity, ui.palette, log, peer);
        list.setAdapter(adapter);
        list.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView view, int scrollState) { }
            @Override public void onScroll(AbsListView view, int firstVisible, int visibleCount, int totalCount) {
                if (jumpLatest != null && jumpLatest.getVisibility() == View.VISIBLE && isAtBottom(view)) {
                    jumpLatest.setVisibility(View.GONE);
                }
            }
        });
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));

        // Placed between list and composer so it never obscures message text and keeps a 48dp touch target.
        jumpLatest = ui.button(R.string.jump_new_messages, true, this::scrollToLatest);
        jumpLatest.setTextSize(13);
        jumpLatest.setVisibility(View.GONE);
        ui.add(root, jumpLatest, 6);

        LinearLayout composer = new LinearLayout(ui.activity);
        composer.setGravity(Gravity.CENTER_VERTICAL);
        composer.setPadding(ui.dp(14), ui.dp(5), ui.dp(5), ui.dp(5));
        composer.setBackground(ui.shape(ui.palette.card, 25, true));

        input = new EditText(ui.activity);
        input.setId(R.id.message_input);
        input.setSaveEnabled(false);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        input.setHint(R.string.message_hint);
        input.setHintTextColor(ui.palette.muted);
        input.setTextColor(ui.palette.ink);
        input.setTextSize(16);
        input.setMaxLines(4);
        input.setBackgroundColor(Color.TRANSPARENT);
        input.setPadding(0, ui.dp(8), ui.dp(7), ui.dp(8));
        input.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(4096)});
        composer.addView(input, new LinearLayout.LayoutParams(0, -2, 1));

        ImageButton sendButton = ui.iconButton("send", R.string.send_cd, this::sendDraft);
        sendButton.setId(R.id.send_message);
        sendButton.setImageDrawable(new F1rthUi.Icon("send", ui.palette.onGreen));
        sendButton.setBackground(new RippleDrawable(
                ColorStateList.valueOf(ui.palette.sage),
                ui.shape(ui.palette.green, 24, false),
                null));
        composer.addView(sendButton);
        ui.add(root, composer, 8);

        TextView foot = ui.text(R.string.chat_footer, 10, ui.palette.muted);
        foot.setGravity(Gravity.CENTER);
        ui.add(root, foot, 8);
    }

    void markTrustVerified() {
        if (headerTrust != null) {
            headerTrust.setText(R.string.chat_trust_verified);
            headerTrust.setTextColor(ui.palette.sageInk);
        }
        if (verifyButton != null) {
            verifyButton.setText(R.string.view_connection_identity);
        }
    }

    void onSent(long localId, long wireId, String value) {
        if (adapter == null) return;
        updateList(false, false, () -> {
            if (localId > 0) log.markSent(localId, wireId, now());
            else log.addSent(wireId, value, now());
        });
    }

    void onReceived(String value) {
        if (adapter == null) return;
        updateList(false, true, () -> log.addIncoming(value, now()));
    }

    void onDelivered(long wireId) {
        if (adapter == null) return;
        updateList(false, false, () -> log.markDelivered(wireId, now()));
    }

    void clear() {
        if (input != null) input.getText().clear();
        log.clear();
        if (list != null) {
            list.setOnScrollListener(null);
            list.setAdapter(null);
        }
        if (adapter != null) adapter.notifyDataSetChanged();
        adapter = null;
        input = null;
        list = null;
        jumpLatest = null;
        headerTrust = null;
        verifyButton = null;
    }

    private void sendDraft() {
        if (input == null || adapter == null) return;
        String value = input.getText().toString();
        if (value.trim().isEmpty()) return;
        if (value.getBytes(StandardCharsets.UTF_8).length > SecureChannel.MAX_TEXT_BYTES) {
            Toast.makeText(ui.activity, R.string.err_max_bytes, Toast.LENGTH_SHORT).show();
            return;
        }
        long localId = log.reserveLocalId();
        BluetoothLink.SendStatus result = host.send(localId, value);
        if (result == BluetoothLink.SendStatus.QUEUE_FULL) {
            Toast.makeText(ui.activity, R.string.err_wait_for_delivery, Toast.LENGTH_SHORT).show();
            return;
        }
        if (result == BluetoothLink.SendStatus.NOT_READY) {
            Toast.makeText(ui.activity, R.string.err_not_ready_to_send, Toast.LENGTH_SHORT).show();
            return;
        }
        input.getText().clear();
        updateList(true, false, () -> log.addSending(localId, value, now()));
    }

    private boolean isAtBottom(AbsListView view) {
        return view == null || view.getCount() == 0 || !view.canScrollVertically(1);
    }

    private void scrollToLatest() {
        ListView current = list;
        if (current == null) return;
        if (jumpLatest != null) jumpLatest.setVisibility(View.GONE);
        current.post(() -> {
            if (list != current) return;
            int last = current.getCount() - 1;
            if (last >= 0) current.setSelectionFromTop(last, -100000);
        });
    }

    private void updateList(boolean forceBottom, boolean incoming, Runnable mutate) {
        ListView current = list;
        if (current == null || adapter == null) {
            mutate.run();
            return;
        }
        boolean followBottom = forceBottom || isAtBottom(current);
        long anchorLocalId = -1L;
        int anchorTop = 0;
        if (!followBottom && current.getChildCount() > 0) {
            View topChild = current.getChildAt(0);
            anchorLocalId = ChatListAdapter.localIdOf(topChild);
            if (anchorLocalId > 0) {
                anchorTop = topChild.getTop() - current.getPaddingTop();
            }
        }
        mutate.run();
        adapter.notifyDataSetChanged();
        if (followBottom) {
            scrollToLatest();
        } else {
            if (anchorLocalId > 0) {
                int newIndex = log.indexOfLocalId(anchorLocalId);
                if (newIndex >= 0) {
                    current.setSelectionFromTop(newIndex + current.getHeaderViewsCount(), anchorTop);
                }
            }
            if (incoming && jumpLatest != null) jumpLatest.setVisibility(View.VISIBLE);
        }
    }

    private static String now() {
        return DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date());
    }
}
