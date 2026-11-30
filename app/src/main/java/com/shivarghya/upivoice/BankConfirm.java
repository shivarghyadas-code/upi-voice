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
     * Shows the green ✓ ONCE, in ONE place: the UPI QR screen if it is open, otherwise a
     * full-screen pop-up, otherwise (pop-ups not allowed) a full-screen notification.
     */
    static void credited(Context c, long paise, String bank, String name, String id) {
        if (!firstTime(id)) return;
        QrActivity qr = QrActivity.current;
        if (qr != null) qr.bankConfirmed(paise);   // QR screen open: ready for the next customer
        if (!Prefs.confirmPop(c)) return;
        vibrate(c);
        Intent show = new Intent(c, ConfirmActivity.class)
                .putExtra("paise", paise)
                .putExtra("bank", bank)
                .putExtra("name", name)
                .putExtra("time", System.currentTimeMillis())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        // The same full green screen everywhere. With the QR screen open our app is in front,
        // so Android always allows it; otherwise it needs "Display over other apps".
        if (qr != null || Settings.canDrawOverlays(c)) {
            try {
                c.startActivity(show);
                return;
            } catch (RuntimeException ignored) {}
        }
        notify(c, paise, bank, name, show);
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

    private static void notify(Context c, long paise, String bank, String name, Intent show) {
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
                .setContentText((name == null ? "" : "from " + name + " · ") + "confirmed by bank SMS"
                        + (bank == null || bank.isEmpty() ? "" : " · " + bank))
                .setCategory(Notification.CATEGORY_STATUS)
                .setAutoCancel(true)
                .setTimeoutAfter(4_000L)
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
