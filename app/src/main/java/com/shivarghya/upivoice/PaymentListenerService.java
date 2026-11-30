package com.shivarghya.upivoice;

import android.Manifest;
import android.app.Notification;
import android.content.ComponentName;
import android.content.pm.PackageManager;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.util.LinkedHashSet;

/**
 * The system keeps this service bound, so it stays alive without a foreground notification.
 * Each callback does a cheap (cached) package check first; only UPI-app notifications are parsed.
 */
public class PaymentListenerService extends NotificationListenerService {

    static volatile boolean connected;

    private static final long CATCH_UP_MS = 15 * 60_000L;

    private static final java.util.Set<String> CHAT_APPS = new java.util.HashSet<>(java.util.Arrays.asList(
            "com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "org.thunderdog.challegram",
            "com.facebook.orca", "com.instagram.android", "com.truecaller", "com.google.android.gm"));

    /** Scam check for a chat / SMS-app notification (offline; nothing is stored except a warning). */
    private void scanChat(StatusBarNotification sbn, String pkg) {
        Notification n = sbn.getNotification();
        if (n == null || (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0 || !Prefs.scamAlerts(this)) return;
        CharSequence title = n.extras == null ? null : n.extras.getCharSequence(Notification.EXTRA_TITLE);
        scanChatText(this, pkg, title == null ? null : title.toString(), Sources.text(n));
    }

    /** Scam check for a chat / SMS-app message. (Also used by the automatic tests.) */
    static void scanChatText(android.content.Context c, String pkg, String title, String text) {
        boolean sms = Sources.isSmsApp(c, pkg);
        ScamText.Result r = ScamText.check(text, sms ? ScamText.From.PHONE_SMS : ScamText.From.CHAT);
        if (r != null) ScamAlert.message(c, r, Sources.label(c, pkg) + (title == null ? "" : " · " + title), text);
    }

    @Override
    public void onListenerConnected() {
        connected = true;
        Sources.refresh();                 // re-detect UPI apps (new installs / uninstalls)
        Announcer.get(this).warmUp();      // load the voice now, so payments are spoken instantly
        SmsWatcher.start(this);            // second, offline path for bank SMS
        catchUp();
    }

    /**
     * If MIUI stopped the app (or the phone was off), payment alerts that arrived meanwhile are still
     * in the notification shade. Announce the recent ones we haven't handled yet.
     */
    private void catchUp() {
        try {
            StatusBarNotification[] active = getActiveNotifications();
            if (active == null) return;
            long now = System.currentTimeMillis();
            for (StatusBarNotification sbn : active) {
                if (now - sbn.getPostTime() < CATCH_UP_MS) onNotificationPosted(sbn);
            }
        } catch (RuntimeException ignored) {}
    }

    @Override
    public void onListenerDisconnected() {
        connected = false;
        try {
            requestRebind(new ComponentName(this, PaymentListenerService.class));
        } catch (RuntimeException ignored) {}
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null) return;
        String pkg = sbn.getPackageName();

        if (CHAT_APPS.contains(pkg) || (Sources.isSmsApp(this, pkg) && !hasSmsPermission())) {
            scanChat(sbn, pkg);
            if (!Sources.isSmsApp(this, pkg)) return;
        }

        String source;
        if (Sources.isPaymentApp(this, pkg)) {
            source = pkg;
        } else if (Sources.isSmsApp(this, pkg) && !hasSmsPermission()) {
            source = Sources.SMS;      // fallback only; normally SmsReceiver handles SMS
        } else {
            return;                     // the vast majority of notifications exit here
        }
        if (!Prefs.enabled(this)) return;

        Notification n = sbn.getNotification();
        if (n == null || (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;

        String text = Sources.text(n);
        if (text.isEmpty()) return;
        // Same person paying the same amount again can give an IDENTICAL alert text, so include the
        // time the app stamped on the notification: a re-shown old alert keeps it, a new payment doesn't.
        String key = sbn.getKey() + '|' + n.when + '|' + text.hashCode();
        if (alreadySeen(this, key)) return;
        handleAlert(this, pkg, source, text, key);
    }

    /** A payment-app alert's text → announce if it's money received. (Also used by the automatic tests.) */
    static void handleAlert(android.content.Context c, String pkg, String source, String text, String key) {
        long paise = Decide.credit(c, pkg, text);
        String label = Sources.label(c, source);
        if (paise > 0) {
            // Name as saved in the phone's contacts (what Google Pay shows), never the bank's legal name.
            String shown = PayerNames.forAlert(c, Payer.from(text));
            Payer.remember(paise, shown, System.currentTimeMillis());               // name for the green ✓
            boolean spoken = Announcer.get(c).offer(source, paise, null, "n:" + key,
                    PayerNames.forMatching(c, shown));
            Prefs.diag(c, label, text, spoken ? "ANNOUNCED " + Speech.formatRupees(paise)
                    : "duplicate of " + Speech.formatRupees(paise) + " already spoken");
        } else {
            Prefs.diag(c, label, text, "not an incoming payment");
        }
    }

    /** Remembers handled notifications across app restarts (apps often re-post/update the same one). */
    private static boolean alreadySeen(android.content.Context c, String key) {
        String k = key.replace('\n', ' ');
        String stored = Prefs.sp(c).getString("seen", "");
        LinkedHashSet<String> set = new LinkedHashSet<>();
        for (String s : stored.split("\n")) if (!s.isEmpty()) set.add(s);
        if (set.contains(k)) return true;
        set.add(k);
        while (set.size() > 80) set.remove(set.iterator().next());
        Prefs.putString(c, "seen", String.join("\n", set));
        return false;
    }

    private boolean hasSmsPermission() {
        return checkSelfPermission(Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED;
    }
}
