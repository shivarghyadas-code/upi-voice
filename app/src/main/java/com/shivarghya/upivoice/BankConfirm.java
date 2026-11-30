package com.shivarghya.upivoice;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.app.KeyguardManager;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.view.View;
import android.view.WindowManager;

/**
 * "Money is surely in the bank account": called only when the BANK's own SMS confirms a credit
 * (not for a payment-app alert alone). Vibrates once and shows a green ✓ with the amount and the
 * customer's name for 4 seconds — exactly once per credit.
 */
final class BankConfirm {
    private BankConfirm() {}

    private static final String CHANNEL = "bank_confirmed";
    /** Two strong buzzes and one long, at full strength: easy to feel in a pocket, unlike calls/messages. */
    private static final long[] PATTERN = {0, 450, 150, 450, 150, 1000};
    private static final int[] STRENGTH = {0, 255, 0, 255, 0, 255};

    /** SMS ids already confirmed — the green ✓ appears exactly once per credit. */
    private static final java.util.LinkedHashSet<String> shown = new java.util.LinkedHashSet<>();

    private static synchronized boolean firstTime(String id) {
        if (!shown.add(id)) return false;
        while (shown.size() > 60) shown.remove(shown.iterator().next());
        return true;
    }

    /**
     * Shows the green ✓ ONCE, in ONE place:
     *  1. UPI QR screen open → the green screen opens right there;
     *  2. phone unlocked → drawn ON TOP of whatever app is open ("Display over other apps").
     *     MIUI blocks background apps from opening screens, but not this;
     *  3. phone locked (or that permission off) → full-screen alert that wakes the phone and shows
     *     the same green screen over the lock screen.
     */
    static void credited(Context c, long paise, String bank, String name, String id) {
        if (!firstTime(id)) return;
        QrActivity qr = QrActivity.current;
        if (qr != null) qr.bankConfirmed(paise);   // QR screen open: ready for the next customer
        if (!Prefs.confirmPop(c)) return;
        vibrate(c);
        long now = System.currentTimeMillis();
        KeyguardManager km = (KeyguardManager) c.getSystemService(Context.KEYGUARD_SERVICE);
        boolean locked = km != null && km.isKeyguardLocked();
        int nid = (int) (now & 0x7FFFFFFF);
        Intent show = new Intent(c, ConfirmActivity.class)
                .putExtra("paise", paise)
                .putExtra("bank", bank)
                .putExtra("name", name)
                .putExtra("time", now)
                .putExtra("notif_id", nid)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);

        if (qr != null && !locked) {
            try {
                c.startActivity(show);
                log(c, "shown over the UPI QR screen");
                return;
            } catch (RuntimeException ignored) {}
        }
        if (!locked && Settings.canDrawOverlays(c) && showOnTop(c, paise, name, bank, now)) {
            log(c, "shown on top of the open app");
            return;
        }
        // Locked phone, or "Display over other apps" is off: full-screen alert (+ direct try).
        notify(c, nid, paise, bank, name, show);
        try { c.startActivity(show); } catch (RuntimeException ignored) {}
        log(c, locked ? "shown as full-screen alert (phone locked)"
                : "shown as alert — allow \"Display over other apps\" for the full green screen");
    }

    private static void log(Context c, String how) {
        android.util.Log.i("UPIVoiceConfirm", how);
        Prefs.diag(c, "Green ✓", null, how);
    }

    // ------------------------------------------------------------------ drawn on top of other apps

    private static View onTop;
    private static final Handler main = new Handler(Looper.getMainLooper());

    @SuppressWarnings("deprecation")
    private static boolean showOnTop(Context c, long paise, String name, String bank, long time) {
        Context app = c.getApplicationContext();
        WindowManager wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
        if (wm == null) return false;
        removeOnTop(wm);
        final View[] holder = new View[1];
        final Runnable close = () -> {
            if (holder[0] != null && onTop == holder[0]) removeOnTop(wm);
        };
        View v = ConfirmView.build(app, paise, name, bank, time, close);
        holder[0] = v;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                PixelFormat.OPAQUE);
        lp.setTitle("UPIVoiceConfirm");
        try {
            wm.addView(v, lp);
        } catch (RuntimeException e) {
            return false;
        }
        onTop = v;
        main.postDelayed(close, 4_000);
        // Light up the screen if it had gone dark (phone without a screen lock).
        try {
            PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
            PowerManager.WakeLock wl = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                    | PowerManager.ACQUIRE_CAUSES_WAKEUP, "UpiVoice:green");
            wl.acquire(4_500);
        } catch (RuntimeException ignored) {}
        return true;
    }

    private static void removeOnTop(WindowManager wm) {
        if (onTop == null) return;
        try { wm.removeView(onTop); } catch (RuntimeException ignored) {}
        onTop = null;
    }

    @SuppressWarnings("deprecation")
    private static void vibrate(Context c) {
        try {
            Vibrator v = (Vibrator) c.getSystemService(Context.VIBRATOR_SERVICE);
            if (v == null || !v.hasVibrator()) return;
            AudioAttributes aa = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)                // vibrates even on silent
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build();
            v.vibrate(VibrationEffect.createWaveform(PATTERN, STRENGTH, -1), aa);
        } catch (RuntimeException ignored) {}
    }

    private static void notify(Context c, int id, long paise, String bank, String name, Intent show) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Money credited (bank confirmed)",
                    NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("Green ✓ when the bank's SMS confirms money reached the account");
            ch.enableVibration(false);          // we vibrate ourselves with our own pattern
            ch.setSound(null, null);            // the voice announcement is the sound
            nm.createNotificationChannel(ch);
        }
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(c, id, show, flags);
        String amt = Speech.formatRupees(paise);
        Notification.Builder b = new Notification.Builder(c, CHANNEL)
                .setSmallIcon(android.R.drawable.checkbox_on_background)
                .setColor(0xFF1B8A5A)
                .setContentTitle("✅ " + amt + " credited")
                .setContentText((name == null ? "" : "from " + name + " · ") + "confirmed by bank SMS"
                        + (bank == null || bank.isEmpty() ? "" : " · " + bank))
                .setCategory(Notification.CATEGORY_STATUS)
                .setAutoCancel(true)
                .setTimeoutAfter(15_000L)
                .setContentIntent(pi)
                .setFullScreenIntent(pi, true);
        try { nm.notify(id, b.build()); } catch (RuntimeException ignored) {}
    }

    /** True if the green ✓ can pop up over other apps (otherwise only a notification appears). */
    static boolean canPopUp(Context c) {
        return Settings.canDrawOverlays(c);
    }
}
