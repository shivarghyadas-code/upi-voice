package com.shivarghya.upivoice;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Decides whether a detected credit is a NEW payment (announce it) or another report of a payment
 * already announced (the UPI-app alert and the bank SMS for the same money). Pure Java, tested.
 *
 * Rules — every real payment is announced, even many of the same amount:
 *  - an announced payment can absorb at most ONE report from each source (app / bank SMS);
 *    a second report from the same source is always a new payment;
 *  - reports only match if the payer names agree (when both are known);
 *  - reports only match within 10 minutes.
 */
final class PaymentMatcher {

    static final long WINDOW_MS = 10 * 60_000L;

    static final class Rec {
        long time, paise;
        Set<String> sources = new HashSet<>();
        String name;
    }

    final ArrayDeque<Rec> recs = new ArrayDeque<>();

    /** @return true = new payment, announce it. */
    boolean isNew(String source, long paise, String name, long now) {
        prune(now);
        for (Rec r : recs) {                       // oldest first: match the earliest open payment
            if (r.paise != paise || r.sources.contains(source)) continue;
            if (!sameName(r.name, name)) continue;
            r.sources.add(source);
            if (r.name == null) r.name = name;
            return false;
        }
        Rec r = new Rec();
        r.time = now;
        r.paise = paise;
        r.sources.add(source);
        r.name = name;
        recs.add(r);
        return true;
    }

    void prune(long now) {
        Iterator<Rec> it = recs.iterator();
        while (it.hasNext()) if (now - it.next().time > WINDOW_MS) it.remove();
    }

    /** Unknown names never block a match; known names must share a word ("Rahul K" ~ "RAHUL KUMAR SAHA", "rahul.k@ybl"). */
    static boolean sameName(String a, String b) {
        List<String> x = words(a), y = words(b);
        if (x.isEmpty() || y.isEmpty()) return true;
        for (String p : x) for (String q : y) {
            if (p.equals(q)) return true;
            if (p.length() >= 3 && q.length() >= 3 && (p.startsWith(q) || q.startsWith(p))) return true;
        }
        return false;
    }

    private static List<String> words(String s) {
        List<String> out = new ArrayList<>();
        if (s == null) return out;
        String t = s.toLowerCase(Locale.ENGLISH);
        int at = t.indexOf('@');
        if (at >= 0) t = t.substring(0, at);       // UPI ID: use the part before @
        for (String w : t.split("[^a-z]+")) if (w.length() >= 2) out.add(w);
        return out;
    }

    // ------------------------------------------------------------------ save / load (survives app restarts)

    String save() {
        StringBuilder sb = new StringBuilder();
        for (Rec r : recs) {
            sb.append(r.time).append('|').append(r.paise).append('|')
                    .append(String.join(",", r.sources)).append('|')
                    .append(r.name == null ? "" : r.name.replace("|", " ").replace("\n", " ")).append('\n');
        }
        return sb.toString();
    }

    void load(String s, long now) {
        recs.clear();
        if (s == null) return;
        for (String line : s.split("\n")) {
            String[] p = line.split("\\|", -1);
            if (p.length != 4) continue;
            try {
                Rec r = new Rec();
                r.time = Long.parseLong(p[0]);
                r.paise = Long.parseLong(p[1]);
                for (String src : p[2].split(",")) if (!src.isEmpty()) r.sources.add(src);
                r.name = p[3].isEmpty() ? null : p[3];
                if (now - r.time <= WINDOW_MS) recs.add(r);
            } catch (NumberFormatException ignored) {}
        }
    }
}
