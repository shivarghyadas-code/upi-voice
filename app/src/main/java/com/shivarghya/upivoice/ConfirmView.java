package com.shivarghya.upivoice;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** The green "✓ ₹X from NAME — credited to bank account" screen. One design, used everywhere. */
final class ConfirmView {
    private ConfirmView() {}

    static final int GREEN = 0xFF1B8A5A;

    /** {@code via}: "bank SMS · SBIUPI", "Google Pay", … */
    static View build(Context c, long paise, String name, String via, long time, Runnable onTap) {
        float d = c.getResources().getDisplayMetrics().density;
        LinearLayout root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(GREEN);
        root.setClickable(true);
        root.setOnClickListener(v -> { if (onTap != null) onTap.run(); });

        TextView tick = text(c, "✓", 110, true);
        tick.setTextColor(GREEN);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(Color.WHITE);
        tick.setBackground(circle);
        int side = Math.round(200 * d);
        root.addView(tick, new LinearLayout.LayoutParams(side, side));

        TextView amount = text(c, Speech.formatRupees(paise), 60, true);
        amount.setPadding(0, side / 6, 0, 0);
        root.addView(amount);
        if (name != null && !name.isEmpty()) root.addView(text(c, "from " + name, 28, true));
        root.addView(text(c, "Credited to bank account", 24, true));
        root.addView(text(c, "টাকা অ্যাকাউন্টে জমা হয়েছে", 22, false));
        TextView detail = text(c, "Confirmed by " + (via == null || via.isEmpty() ? "payment alert" : via)
                + " · " + new SimpleDateFormat("h:mm a", Locale.ENGLISH).format(new Date(time)), 16, false);
        detail.setPadding(0, side / 8, 0, 0);
        root.addView(detail);
        TextView close = text(c, "\nTap anywhere to close", 14, false);
        close.setAlpha(0.8f);
        root.addView(close);
        return root;
    }

    private static TextView text(Context c, String s, int sp, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(Color.WHITE);
        t.setGravity(Gravity.CENTER);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }
}
