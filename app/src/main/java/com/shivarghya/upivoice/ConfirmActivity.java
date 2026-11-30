package com.shivarghya.upivoice;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Full-screen green ✓ "₹X credited" — shown only when the bank's SMS confirms the money. */
public class ConfirmActivity extends Activity {

    private static final int GREEN = 0xFF1B8A5A;
    private static final long SHOW_MS = 4_000;

    private final Handler h = new Handler(Looper.getMainLooper());
    private TextView amount, who, detail;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        // Show over the lock screen and switch the screen on.
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        } else {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                    | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(GREEN);
        root.setOnClickListener(v -> finish());

        TextView tick = new TextView(this);
        tick.setText("✓");
        tick.setTextSize(110);
        tick.setTextColor(GREEN);
        tick.setTypeface(Typeface.DEFAULT_BOLD);
        tick.setGravity(Gravity.CENTER);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(Color.WHITE);
        tick.setBackground(circle);
        int side = Math.round(200 * getResources().getDisplayMetrics().density);
        root.addView(tick, new LinearLayout.LayoutParams(side, side));

        amount = text(60, true);
        amount.setPadding(0, side / 6, 0, 0);
        root.addView(amount);
        who = text(28, true);
        root.addView(who);
        root.addView(text(24, true, "Credited to bank account"));
        root.addView(text(22, false, "টাকা অ্যাকাউন্টে জমা হয়েছে"));
        detail = text(16, false);
        detail.setPadding(0, side / 8, 0, 0);
        root.addView(detail);
        TextView close = text(14, false, "\nTap anywhere to close");
        close.setAlpha(0.8f);
        root.addView(close);

        setContentView(root);
        fill(getIntent());
    }

    @Override
    protected void onNewIntent(Intent i) {      // another credit while this is still showing
        super.onNewIntent(i);
        setIntent(i);
        fill(i);
    }

    private void fill(Intent i) {
        long paise = i.getLongExtra("paise", 0);
        String bank = i.getStringExtra("bank");
        long time = i.getLongExtra("time", System.currentTimeMillis());
        amount.setText(Speech.formatRupees(paise));
        String name = i.getStringExtra("name");
        who.setText(name == null || name.isEmpty() ? "" : "from " + name);
        who.setVisibility(name == null || name.isEmpty() ? android.view.View.GONE : android.view.View.VISIBLE);
        detail.setText("Confirmed by bank SMS" + (bank == null || bank.isEmpty() ? "" : " · " + bank)
                + " · " + new SimpleDateFormat("h:mm a", Locale.ENGLISH).format(new Date(time)));
        h.removeCallbacksAndMessages(null);
        h.postDelayed(this::finish, SHOW_MS);
    }

    @Override
    protected void onDestroy() {
        h.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private TextView text(int sp, boolean bold) { return text(sp, bold, ""); }

    private TextView text(int sp, boolean bold, String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(Color.WHITE);
        t.setGravity(Gravity.CENTER);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }
}
