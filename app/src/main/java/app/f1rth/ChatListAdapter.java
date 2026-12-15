package app.f1rth;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.TextView;
import app.f1rth.core.ChatLog;

/** Recycling ViewHolder adapter for the bounded in-memory conversation log. */
final class ChatListAdapter extends BaseAdapter {
    private static final int TYPE_INCOMING = 0;
    private static final int TYPE_OUTGOING = 1;

    private final Context context;
    private final F1rthUi palette;
    private final ChatLog log;
    private final String peerLabel;
    private final float density;

    ChatListAdapter(Context context, F1rthUi palette, ChatLog log, String peerLabel) {
        this.context = context;
        this.palette = palette;
        this.log = log;
        this.peerLabel = peerLabel;
        this.density = context.getResources().getDisplayMetrics().density;
    }

    private int dp(int n) { return Math.round(n * density); }

    @Override public int getCount() { return log.size(); }
    @Override public ChatLog.Entry getItem(int position) { return log.get(position); }
    @Override public long getItemId(int position) { return log.get(position).localId; }
    @Override public boolean hasStableIds() { return true; }
    @Override public int getViewTypeCount() { return 2; }
    @Override public int getItemViewType(int position) { return log.get(position).mine ? TYPE_OUTGOING : TYPE_INCOMING; }
    // Keep rows enabled so ListView.setSelectionFromTop works reliably in both touch and non-touch modes.
    @Override public boolean isEnabled(int position) { return true; }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        ChatLog.Entry entry = log.get(position);
        Holder holder;
        if (convertView == null) {
            holder = createHolder(entry.mine);
            convertView = holder.row;
            convertView.setTag(holder);
        } else {
            holder = (Holder) convertView.getTag();
        }
        holder.boundLocalId = entry.localId;
        boolean changed = false;
        if (!entry.text.equals(holder.lastText)) {
            holder.content.setText(entry.text);
            holder.lastText = entry.text;
            changed = true;
        }
        String receipt = entry.receiptLabel();
        if (!receipt.equals(holder.lastReceipt)) {
            holder.receipt.setText(receipt);
            holder.lastReceipt = receipt;
            changed = true;
        }
        if (changed) {
            holder.row.setContentDescription((entry.mine ? "You" : peerLabel) + ": " + entry.text + ", " + receipt);
        }
        return convertView;
    }

    private Holder createHolder(boolean mine) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setGravity(mine ? Gravity.END : Gravity.START);
        row.setPadding(mine ? dp(34) : 0, dp(6), mine ? 0 : dp(34), dp(6));

        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(11), dp(14), dp(10));
        GradientDrawable background = new GradientDrawable();
        background.setColor(mine ? palette.outgoing : palette.card);
        if (!mine) background.setStroke(dp(1), palette.line);
        float a = dp(20), b = dp(5);
        background.setCornerRadii(mine
                ? new float[]{a, a, a, a, b, b, a, a}
                : new float[]{a, a, a, a, a, a, b, b});
        box.setBackground(background);

        TextView content = new TextView(context);
        content.setTextSize(17);
        content.setTextColor(palette.ink);
        content.setIncludeFontPadding(false);
        content.setLineSpacing(dp(3), 1);
        content.setTextIsSelectable(false);
        box.addView(content);

        TextView receipt = new TextView(context);
        receipt.setTextSize(11);
        // Outgoing bubbles use sageInk for accessible contrast on both light and dark outgoing fills.
        receipt.setTextColor(mine ? palette.sageInk : palette.muted);
        receipt.setIncludeFontPadding(false);
        receipt.setGravity(mine ? Gravity.END : Gravity.START);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-2, -2);
        rp.setMargins(0, dp(6), 0, 0);
        box.addView(receipt, rp);

        row.addView(box, new LinearLayout.LayoutParams(-2, -2));
        return new Holder(row, content, receipt);
    }

    static long localIdOf(View rowView) {
        Object tag = rowView == null ? null : rowView.getTag();
        return tag instanceof Holder ? ((Holder) tag).boundLocalId : -1L;
    }

    private static final class Holder {
        final LinearLayout row;
        final TextView content;
        final TextView receipt;
        long boundLocalId = -1L;
        String lastText;
        String lastReceipt;

        Holder(LinearLayout row, TextView content, TextView receipt) {
            this.row = row;
            this.content = content;
            this.receipt = receipt;
        }
    }
}
