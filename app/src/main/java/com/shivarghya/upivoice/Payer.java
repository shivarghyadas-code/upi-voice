package com.shivarghya.upivoice;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Who paid: the customer's name (or UPI ID) from a bank SMS or a UPI-app alert.
 * Pure Java, unit-tested. Bank SMS often only say "from RAHUL" or a UPI ID, while the
 * Google Pay / PhonePe alert has the full name, so names seen in alerts are remembered briefly.
 */
final class Payer {
    private Payer() {}

    private static final int F = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
    private static final String NAME = "([A-Za-z][A-Za-z'&]*(?:\\s+(?!(?:has|have|paid|sent)\\b)[A-Za-z][A-Za-z'&]*){0,4})";

    /** "Rahul Kumar paid you ₹500" / "Rahul Kumar has sent you" (title line + body). */
    private static final Pattern PAID_YOU = Pattern.compile(
            "(?:^|\\n)\\s*" + NAME + "\\s*(?:\\n\\s*)?(?:has\\s+)?(?:paid|sent)\\s+you", F);
    /** "Received ₹500 from Rahul Kumar", "transfer from RAHUL KUMAR Ref", "trf from RAHUL". */
    private static final Pattern FROM = Pattern.compile(
            "\\b(?:from|frm|by)\\s+(?:mr\\.?\\s+|ms\\.?\\s+|mrs\\.?\\s+)?" + NAME
                    + "(?=\\s*(?:$|\\n|[.,(\\-:;/]|\\s(?:ref|refno|upi|imps|neft|on|via|to|in|at|for|a/?c|acct|vpa|txn|rrn|ac)\\b))", F);
    private static final Pattern VPA = Pattern.compile("\\b([a-z0-9][a-z0-9.\\-_]{1,48}@[a-z][a-z0-9]{1,30})\\b", F);
    /** Words that are never a person's name. */
    private static final Pattern NOT_NAME = Pattern.compile(
            "^(?:your|you|a|an|the|a/?c|acct|account|bank|upi|vpa|mobile|ac|ref|transfer|trf|imps|neft|rtgs"
                    + "|linked|beneficiary|sender|customer|user|dear|sbi|pnb|hdfc|icici|axis|kotak|phonepe|google|paytm"
                    + "|gpay|bhim|amazon|cred|link|other|same|self|rs|inr|rupees?)\\b", F);

    /** Name or UPI ID of whoever paid, or null. */
    static String from(String text) {
        if (text == null || text.isEmpty()) return null;
        Matcher m = PAID_YOU.matcher(text);
        if (m.find()) { String n = clean(m.group(1)); if (n != null) return n; }
        m = FROM.matcher(text);
        while (m.find()) { String n = clean(m.group(1)); if (n != null) return n; }
        m = VPA.matcher(text);
        if (m.find()) return m.group(1).toLowerCase(Locale.ENGLISH);
        return null;
    }

    private static String clean(String raw) {
        if (raw == null) return null;
        String s = raw.trim().replaceAll("\\s+", " ");
        // drop trailing filler words ("RAHUL KUMAR Ref" is cut by the lookahead; this catches the rest)
        s = s.replaceAll("(?i)\\s+(?:on|via|to|in|at|for|and|the)$", "");
        if (s.length() < 2 || NOT_NAME.matcher(s).find()) return null;
        if (s.length() > 32) s = s.substring(0, 32).trim();
        return titleCase(s);
    }

    /** "RAHUL KUMAR" → "Rahul Kumar"; mixed case kept as written. */
    static String titleCase(String s) {
        if (!s.equals(s.toUpperCase(Locale.ENGLISH)) && !s.equals(s.toLowerCase(Locale.ENGLISH))) return s;
        StringBuilder b = new StringBuilder();
        for (String w : s.toLowerCase(Locale.ENGLISH).split(" ")) {
            if (w.isEmpty()) continue;
            if (b.length() > 0) b.append(' ');
            b.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return b.toString();
    }

    // ------------------------------------------------------------------ short memory (alert → bank SMS)

    private static final long KEEP_MS = 15 * 60_000L;
    private static final Map<Long, long[]> times = new LinkedHashMap<>();
    private static final Map<Long, String> names = new LinkedHashMap<>();

    static synchronized void remember(long paise, String name, long now) {
        if (name == null || paise <= 0) return;
        names.put(paise, name);
        times.put(paise, new long[]{now});
        prune(now);
    }

    static synchronized String recall(long paise, long now) {
        prune(now);
        return names.get(paise);
    }

    private static void prune(long now) {
        Iterator<Map.Entry<Long, long[]>> it = times.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, long[]> e = it.next();
            if (now - e.getValue()[0] > KEEP_MS) { names.remove(e.getKey()); it.remove(); }
        }
    }
}
