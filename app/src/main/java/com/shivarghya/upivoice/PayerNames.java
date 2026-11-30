package com.shivarghya.upivoice;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.provider.ContactsContract;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Shows the name SAVED IN THIS PHONE'S CONTACTS instead of the bank's legal name.
 * Order: contact for the phone number inside the UPI ID → name shown by Google Pay / PhonePe
 * (their alerts use the saved contact name) → learned link "legal name → saved name" →
 * bank legal name only as a last resort. Everything stays on the phone.
 */
final class PayerNames {
    private PayerNames() {}

    private static final Map<String, Boolean> isContactCache = new HashMap<>();

    static boolean allowed(Context c) {
        return c.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED;
    }

    /** 10-digit Indian mobile number inside a UPI ID like 98xxxxxxxx@ybl / 91xxxxxxxxxx@paytm, or null. */
    static String phoneIn(String vpa) {
        if (vpa == null || !vpa.contains("@")) return null;
        String d = vpa.substring(0, vpa.indexOf('@')).replaceAll("\\D", "");
        if (d.length() == 12 && d.startsWith("91")) d = d.substring(2);
        return d.length() == 10 && "6789".indexOf(d.charAt(0)) >= 0 ? d : null;
    }

    /** Saved contact name for a phone number, or null. */
    static String contactFor(Context c, String phone) {
        if (phone == null || !allowed(c)) return null;
        Uri u = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(phone));
        try (Cursor cur = c.getContentResolver().query(u,
                new String[]{ContactsContract.PhoneLookup.DISPLAY_NAME}, null, null, null)) {
            if (cur != null && cur.moveToFirst()) return cur.getString(0);
        } catch (RuntimeException ignored) {}
        return null;
    }

    /** True if this exact name is a contact saved on the phone (so it's a nickname, not a legal name). */
    static synchronized boolean isContactName(Context c, String name) {
        if (name == null || name.contains("@") || !allowed(c)) return false;
        String k = name.trim().toLowerCase(Locale.ENGLISH);
        Boolean hit = isContactCache.get(k);
        if (hit != null) return hit;
        boolean found = false;
        try (Cursor cur = c.getContentResolver().query(ContactsContract.Contacts.CONTENT_URI,
                new String[]{ContactsContract.Contacts._ID},
                ContactsContract.Contacts.DISPLAY_NAME + " = ? COLLATE NOCASE", new String[]{name.trim()}, null)) {
            found = cur != null && cur.moveToFirst();
        } catch (RuntimeException ignored) {}
        if (isContactCache.size() > 300) isContactCache.clear();
        isContactCache.put(k, found);
        return found;
    }

    // ------------------------------------------------------------------ learned "legal name → saved name"

    private static String key(String legal) {
        return legal == null ? "" : legal.trim().toLowerCase(Locale.ENGLISH).replaceAll("[^a-z@.0-9]+", " ").trim();
    }

    static String learned(Context c, String legal) {
        String k = key(legal);
        if (k.isEmpty()) return null;
        for (String line : Prefs.sp(c).getString("name_map", "").split("\n")) {
            int bar = line.indexOf('|');
            if (bar > 0 && line.substring(0, bar).equals(k)) return line.substring(bar + 1);
        }
        return null;
    }

    static void learn(Context c, String legal, String saved) {
        String k = key(legal);
        if (k.isEmpty() || saved == null || saved.trim().isEmpty()) return;
        StringBuilder sb = new StringBuilder(k).append('|').append(saved.trim().replace("\n", " "));
        int n = 1;
        for (String line : Prefs.sp(c).getString("name_map", "").split("\n")) {
            if (line.isEmpty() || line.startsWith(k + "|") || n >= 300) continue;
            sb.append('\n').append(line);
            n++;
        }
        Prefs.putString(c, "name_map", sb.toString());
    }

    // ------------------------------------------------------------------ the name to show

    /** Name to show for a UPI-app alert. */
    static String forAlert(Context c, String alertName) {
        String byPhone = contactFor(c, phoneIn(alertName));
        if (byPhone != null) return byPhone;
        return alertName;                                   // what Google Pay / PhonePe show
    }

    /**
     * Name to show for a bank SMS credit.
     * @param smsName   name / UPI ID written in the bank SMS (legal name), may be null
     * @param alertName name shown by the UPI app for the same amount a moment earlier, may be null
     */
    static String forSms(Context c, String smsName, String alertName) {
        String byPhone = contactFor(c, phoneIn(smsName));
        if (byPhone != null) return byPhone;
        if (alertName != null) {
            // Learn "SUBHASIS ROY" → "Dada" so a later SMS-only payment from him shows "Dada" too.
            if (smsName != null && !smsName.contains("@") && isContactName(c, alertName)
                    && !PaymentMatcher.sameName(smsName, alertName)) learn(c, smsName, alertName);
            return alertName;
        }
        String saved = learned(c, smsName);
        if (saved != null) return saved;
        return smsName;                                     // last resort: name as written by the bank
    }

    /** Name to use when matching alert ↔ SMS: a saved nickname can't be compared with a legal name. */
    static String forMatching(Context c, String name) {
        if (name == null) return null;
        if (isContactName(c, name)) {
            return null;                                   // nickname: don't block a match
        }
        return name;
    }

    /** For an SMS legal name that we have learned is a contact: match it by the saved name instead. */
    static String smsForMatching(Context c, String smsName) {
        String saved = learned(c, smsName);
        return saved != null ? null : smsName;
    }
}
