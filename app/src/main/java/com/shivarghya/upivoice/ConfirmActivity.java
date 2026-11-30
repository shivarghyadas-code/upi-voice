package com.shivarghya.upivoice;

import android.app.Activity;
import android.app.NotificationManager;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.WindowManager;

/**
 * Full-screen green ✓ as a screen of its own: used over the LOCK SCREEN (opened by the full-screen
 * alert) and over the UPI QR screen. When the phone is unlocked, the same design is drawn on top of
 * other apps instead (BankConfirm), because MIUI blocks apps from opening screens in the background.
 */
public class ConfirmActivity extends Activity {

    private static final long SHOW_MS = 4_000;
    private final Handler h = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        } else {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                    | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        fill(getIntent());
    }

    @Override
    protected void onNewIntent(Intent i) {      // another credit while this is still showing
        super.onNewIntent(i);
        setIntent(i);
        fill(i);
    }

    private void fill(Intent i) {
        // It's showing now: remove the backup alert, so there is only ONE pop-up.
        int nid = i.getIntExtra("notif_id", 0);
        if (nid != 0) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(nid);
        }
        setContentView(ConfirmView.build(this, i.getLongExtra("paise", 0), i.getStringExtra("name"),
                i.getStringExtra("bank"), i.getLongExtra("time", System.currentTimeMillis()), this::finish));
        h.removeCallbacksAndMessages(null);
        h.postDelayed(this::finish, SHOW_MS);
    }

    @Override
    protected void onDestroy() {
        h.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
