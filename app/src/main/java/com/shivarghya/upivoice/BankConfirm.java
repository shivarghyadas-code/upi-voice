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

/**
 * "Money is surely in the bank account": called only when the BANK's own SMS confirms a credit
 * (not for a payment-app alert alone). Vibrates and shows a full-screen green ✓ with the amount.
 */
final class BankConfirm {
    private BankConfirm() {}

    private static final String CHANNEL = "bank_confirmed";
    /** Two short buzzes and one long: easy to tell apart from calls and messages. */
    private static final long[] PATTERN = {0, 300, 120, 300, 120, 700};

    static void credited(Context c, long paise, String bank) {
        if (!Prefs.confirmPop(c)) return;
        vibrate(c);
        Intent show = new Intent(c, ConfirmActivity.class)
                .putExtra("paise", paise)
                .putExtra("bank", bank)
                .putExtra("time", System.currentTimeMillis())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        // 1) Straight onto the screen when Android allows it ("Display over other apps" granted).
        if (Settings.canDrawOverlays(c)) {
            try { c.startActivity(show); } catch (RuntimeException ignored) {}
        }
        // 2) Always also as a full-screen notification: wakes a locked phone, and is the
        //    fallback pop-up when the phone is in use and (1) wasn't allowed.
        notify(c, paise, bank, show);
    }

    @SuppressWarnings("deprecation")
    private static void vibrate(Context c) {
        try {
            Vibrator v = (Vibrator) c.getSystemService(Context.VIBRATOR_SERVICE);
            if (v == null || !v.hasVibrator()) return;
            AudioAttributes aa = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)                // vibrates even on silent
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build();
            v.vibrate(VibrationEffect.createWaveform(PATTERN, -1), aa);
        } catch (RuntimeException ignored) {}
    }

    private static void notify(Context c, long paise, String bank, Intent show) {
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
        int id = (int) (System.currentTimeMillis() & 0x7FFFFFFF);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(c, id, show, flags);
        String amt = Speech.formatRupees(paise);
        Notification.Builder b = new Notification.Builder(c, CHANNEL)
                .setSmallIcon(android.R.drawable.checkbox_on_background)
                .setColor(0xFF1B8A5A)
                .setContentTitle("✅ " + amt + " credited")
                .setContentText("Confirmed by bank SMS" + (bank == null || bank.isEmpty() ? "" : " · " + bank))
                .setCategory(Notification.CATEGORY_STATUS)
                .setAutoCancel(true)
                .setTimeoutAfter(10 * 60_000L)
                .setContentIntent(pi)
                .setFullScreenIntent(pi, true);
        try { nm.notify(id, b.build()); } catch (RuntimeException ignored) {}
    }

    /** True if the green ✓ can pop up over other apps (otherwise only a notification appears). */
    static boolean canPopUp(Context c) {
        return Settings.canDrawOverlays(c) && (Build.VERSION.SDK_INT < 34
                || ((NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE)).canUseFullScreenIntent());
    }
}
