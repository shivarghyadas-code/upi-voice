package com.shivarghya.upivoice;

import android.content.Context;

import java.util.LinkedHashSet;

/**
 * One place that handles a bank SMS, whichever way it reached the app:
 *  - the instant SMS broadcast (SmsReceiver), or
 *  - the inbox watcher (SmsWatcher) — catches SMS that MIUI hid from the broadcast.
 * The same SMS is processed only once, so it is never announced twice. Works fully offline.
 */
final class SmsHandler {
    private SmsHandler() {}

    /**
     * @param sentTs  bank's send time (SMS centre timestamp) — identical in both paths
     * @return true if it was handled now (false = already handled by the other path)
     */
    static boolean handle(Context c, String sender, String body, long sentTs, long recvTs, String via, Runnable onDone) {
        if (sender == null || body == null) {
            if (onDone != null) onDone.run();
            return false;
        }
        if (!sender.matches(".*[A-Za-z].*")) {          // from a phone number: never a real bank SMS
            ScamAlert.message(c, ScamText.check(body, ScamText.From.PHONE_SMS), "SMS from " + sender, body);
            if (onDone != null) onDone.run();
            return false;
        }
        String id = sentTs + ":" + Integer.toHexString(body.hashCode());
        if (!firstTime(c, id)) {
            if (onDone != null) onDone.run();
            return false;
        }
        String norm = Learned.normSender(sender);
        String kind = CreditParser.classify(body);
        long paise = Decide.credit(c, norm, body);

        BankLog.Entry e = new BankLog.Entry();
        e.time = recvTs;
        e.id = id;
        e.sender = norm;
        e.body = body;
        e.paise = paise > 0 ? paise : Math.max(0, CreditParser.amountOnly(body));

        if (paise > 0) {
            long now = System.currentTimeMillis();
            String smsName = Payer.from(body);                   // "from RAHUL KUMAR" or a UPI ID
            String fromAlert = Payer.recall(paise, now);         // saved-contact name from the GPay/PhonePe alert
            String who = PayerNames.forSms(c, smsName, fromAlert);   // contact name first, legal name last
            Payer.remember(paise, who, now);
            if (Prefs.enabled(c)) {
                boolean spoken = Announcer.get(c).offer(Sources.SMS, paise, onDone, "sms:" + sentTs + ":" + paise,
                        PayerNames.smsForMatching(c, smsName));
                e.status = spoken ? "ANNOUNCED" : "DUPLICATE";
                Prefs.diag(c, "SMS " + norm + " (" + via + ")", body, spoken ? "ANNOUNCED " + Speech.formatRupees(paise)
                        : "duplicate of " + Speech.formatRupees(paise) + " already spoken");
            } else {
                e.status = "OFF";
                if (onDone != null) onDone.run();
            }
            // The bank itself confirmed it: vibrate + green ✓ once (after the QR screen's own flash, if any).
            BankConfirm.credited(c, paise, norm, who, id);
        } else {
            e.status = "CREDIT".equals(kind) ? "TAUGHT_NOT" : kind;   // CREDIT here = user taught "not received"
            Prefs.diag(c, "SMS " + norm + " (" + via + ")", body, "not an incoming payment");
            if (onDone != null) onDone.run();
        }
        if (!"NONE".equals(e.status)) BankLog.add(c, e);
        if (paise <= 0) ScamAlert.message(c, ScamText.check(body, ScamText.From.BANK_SENDER), "SMS from " + norm, body);
        return true;
    }

    private static synchronized boolean firstTime(Context c, String id) {
        String stored = Prefs.sp(c).getString("sms_seen", "");
        LinkedHashSet<String> set = new LinkedHashSet<>();
        for (String s : stored.split("\n")) if (!s.isEmpty()) set.add(s);
        if (set.contains(id)) return false;
        set.add(id);
        while (set.size() > 150) set.remove(set.iterator().next());
        Prefs.sp(c).edit().putString("sms_seen", String.join("\n", set)).commit();
        return true;
    }
}
