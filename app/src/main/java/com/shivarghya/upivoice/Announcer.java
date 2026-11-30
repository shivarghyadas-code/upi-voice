package com.shivarghya.upivoice;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Set;

/**
 * Speaks "₹X received" as fast as possible.
 *
 * Speed:
 *  - The voice engine is kept WARM: it is started as soon as the listener connects, and the
 *    voice model is pre-loaded with a silent dummy utterance. A payment is spoken immediately,
 *    with no 1–2 s cold start.
 *  - If MIUI kills the voice engine in the background, the first failed speak() restarts it
 *    and the payment is retried automatically.
 *  - The amount is said first ("500 টাকা পাওয়া গেছে").
 *
 * Reliability: a short wake lock keeps the CPU awake while speaking; volume is raised for the
 * announcement and restored after; the same payment seen in the UPI app and the bank SMS is
 * spoken once. Everything runs on the main thread, so no locking is needed.
 */
final class Announcer implements TextToSpeech.OnInitListener {

    /**
     * On slow mobile data the GPay/PhonePe alert can arrive minutes after the bank SMS (SMS uses
     * the signal, not data). A 10-minute window still recognises it as the same payment.
     * The counting method below keeps genuine repeat payments of the same amount working.
     */
    private static final long DEDUPE_WINDOW_MS = 10 * 60_000L;
    private static final long CALLBACK_TIMEOUT_MS = 9_000L;   // SMS receiver must finish < 10 s
    private static final long SPEECH_SAFETY_MS = 25_000L;
    private static final long INIT_TIMEOUT_MS = 6_000L;
    private static final String WARM_ID = "warm";

    private static Announcer instance;

    static Announcer get(Context c) {
        if (instance == null) instance = new Announcer(c.getApplicationContext());
        return instance;
    }

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AudioManager audio;
    private final PowerManager.WakeLock wakeLock;

    private TextToSpeech tts;
    private boolean ready;
    private String speakLang = "en";
    private int seq;
    private int restarts;

    private final ArrayDeque<Long> queue = new ArrayDeque<>();
    private final HashSet<String> speaking = new HashSet<>();
    private final ArrayList<Runnable> doneCallbacks = new ArrayList<>();


    private boolean audioActive;
    private AudioFocusRequest focus;
    private int savedStream = -1, savedVolume = -1;

    private final Runnable endAudioRunnable = this::endAudio;
    private final Runnable safetyRunnable = () -> {
        speaking.clear();
        queue.clear();
        endAudio();
        runCallbacks();
    };
    private final Runnable initTimeout = () -> {
        if (!ready) {
            killTts();
            if (!queue.isEmpty() && restarts++ < 2) startTts();   // one more try
            else {
                queue.clear();
                runCallbacks();
            }
        }
    };

    private Announcer(Context app) {
        this.app = app;
        audio = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "UpiVoice:speak");
        wakeLock.setReferenceCounted(false);
        loadDedupe();
    }

    // ---------------------------------------------------------------- public API

    /** Start the voice engine now so the next payment is spoken with no delay. Cheap if already warm. */
    void warmUp() {
        if (tts == null) startTts();
    }

    /** A payment was detected by {@code source}. {@code onDone} (may be null) runs when speech ends. */
    /** @return true if announced, false if it was a duplicate of a payment already spoken. */
    boolean offer(String source, long paise, Runnable onDone, String key) {
        return offer(source, paise, onDone, key, null);
    }

    /** {@code name}: the payer's name / UPI ID as written in THIS report (null if unknown). */
    boolean offer(String source, long paise, Runnable onDone, String key, String name) {
        return offer(source, paise, onDone, key, name, null);
    }

    /** {@code via}: where it was confirmed, e.g. "bank SMS · SBIUPI" (null = the app's name). */
    boolean offer(String source, long paise, Runnable onDone, String key, String name, String via) {
        if (onDone != null) addCallback(onDone);
        if (!isNew(source, paise, name)) {
            if (queue.isEmpty() && speaking.isEmpty()) runCallbacks();
            return false;
        }
        enqueue(paise);                       // speak first …
        PaymentBus.post(paise, source);       // … tell the QR screen at the same instant …
        // … and show the green ✓ + vibrate, once per payment, whichever report came first.
        long now = System.currentTimeMillis();
        BankConfirm.credited(app, paise, via != null ? via : Sources.label(app, source),
                Payer.recall(paise, now), key != null ? key : source + ":" + now);
        History.add(app, System.currentTimeMillis(), paise, Sources.label(app, source), key);   // … record after
        return true;
    }

    void test(long paise) { enqueue(paise); }

    private static final long WARNING = -1L;

    /** Speak a scam warning. */
    void warn() { enqueue(WARNING); }

    /** Language / channel changed in settings. */
    void settingsChanged() {
        if (tts != null && ready) {
            applySettings();
            preloadVoice();
        }
    }

    // ---------------------------------------------------------------- de-duplication

    /** Same payment from the UPI-app alert and the bank SMS → spoken once; every real payment → spoken. */
    private final PaymentMatcher matcher = new PaymentMatcher();

    private boolean isNew(String source, long paise, String name) {
        long now = System.currentTimeMillis();     // wall clock: survives app restarts
        boolean fresh = matcher.isNew(source, paise, name, now);
        Prefs.putString(app, "dedupe2", matcher.save());
        return fresh;
    }

    private void loadDedupe() {
        matcher.load(Prefs.sp(app).getString("dedupe2", ""), System.currentTimeMillis());
    }

    // ---------------------------------------------------------------- TTS lifecycle

    private void startTts() {
        ready = false;
        try {
            tts = new TextToSpeech(app, this);
            main.removeCallbacks(initTimeout);
            main.postDelayed(initTimeout, INIT_TIMEOUT_MS);
        } catch (RuntimeException e) {
            tts = null;
            queue.clear();
            runCallbacks();
        }
    }

    private void enqueue(long paise) {
        queue.add(paise);
        if (tts == null) startTts();
        else if (ready) drain();
        // else: onInit() will drain
    }

    @Override
    public void onInit(int status) {
        main.removeCallbacks(initTimeout);
        if (tts == null) return;
        if (status != TextToSpeech.SUCCESS) {
            killTts();
            queue.clear();
            runCallbacks();
            return;
        }
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) {}
            @Override public void onDone(String id) { main.post(() -> utteranceEnded(id, false)); }
            @Override public void onError(String id) { main.post(() -> utteranceEnded(id, true)); }
            @Override public void onError(String id, int code) { main.post(() -> utteranceEnded(id, true)); }
            @Override public void onStop(String id, boolean interrupted) { main.post(() -> utteranceEnded(id, false)); }
        });
        applySettings();
        ready = true;
        if (queue.isEmpty()) preloadVoice();
        else drain();
    }

    private void applySettings() {
        String want = Prefs.lang(app);
        String eff = "en";
        if (!"en".equals(want)) {
            int r = tts.setLanguage(locale(want));
            if (r >= TextToSpeech.LANG_AVAILABLE) eff = want;
        }
        if ("en".equals(eff)) {
            int r = tts.setLanguage(new Locale("en", "IN"));
            if (r < TextToSpeech.LANG_AVAILABLE) tts.setLanguage(Locale.US);
        }
        // Use a voice that is installed ON the phone, so speech never waits for (slow) internet.
        boolean offline = chooseOfflineVoice(locale(eff));
        if (!offline && !"en".equals(eff)) {
            // No offline voice for Bengali/Hindi: an internet voice may stall on slow data,
            // so use an offline English voice instead (the app shows a warning to install it).
            eff = "en";
            tts.setLanguage(new Locale("en", "IN"));
            offline = chooseOfflineVoice(new Locale("en", "IN"));
        }
        Prefs.putBool(app, "voice_offline", offline);
        speakLang = eff;
        Prefs.putBool(app, "lang_ok", eff.equals(want));
        tts.setAudioAttributes(attributes());
        boolean heavy = Prefs.boost(app);
        tts.setSpeechRate(heavy ? 0.9f : 1.0f);     // a little slower = clearer on a small speaker
        tts.setPitch(heavy ? 0.85f : 1.0f);         // a little deeper = "heavier", carries better
        setUpBoost(heavy);
    }

    /** Pick the best installed (no-internet) voice for this language. Returns false if there is none. */
    private boolean chooseOfflineVoice(Locale want) {
        try {
            Set<Voice> voices = tts.getVoices();
            if (voices == null) return false;
            Voice best = null;
            int bestScore = Integer.MIN_VALUE;
            for (Voice v : voices) {
                Locale l = v.getLocale();
                if (l == null || !l.getLanguage().equals(want.getLanguage())) continue;
                if (v.isNetworkConnectionRequired()) continue;
                Set<String> f = v.getFeatures();
                if (f != null && f.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) continue;
                int score = (want.getCountry().equals(l.getCountry()) ? 1000 : 0) + v.getQuality() - v.getLatency();
                if (score > bestScore) { bestScore = score; best = v; }
            }
            return best != null && tts.setVoice(best) == TextToSpeech.SUCCESS;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Synthesize a tiny silent phrase so the voice model is loaded into memory before a payment comes. */
    private void preloadVoice() {
        Bundle p = new Bundle();
        p.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 0f);
        try { tts.speak(Speech.phrase(speakLang, 100), TextToSpeech.QUEUE_FLUSH, p, WARM_ID); }
        catch (RuntimeException ignored) {}
    }

    private void drain() {
        if (queue.isEmpty()) return;
        beginAudio();
        boolean twice = Prefs.repeat(app);
        while (!queue.isEmpty()) {
            long paise = queue.peek();
            String text = paise == WARNING ? Speech.warning(speakLang) : Speech.phrase(speakLang, paise);
            // Nothing real playing? Flush, so a warm-up / silence never delays the announcement.
            int mode = speaking.isEmpty() ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD;
            if (!speakOne(text, mode)) {
                // Engine died in the background (common on MIUI): restart and retry this payment.
                killTts();
                if (restarts++ < 2) startTts();
                else { queue.clear(); endAudio(); runCallbacks(); }
                return;
            }
            queue.poll();
            restarts = 0;
            if (twice) {
                tts.playSilentUtterance(500, TextToSpeech.QUEUE_ADD, "gap" + (++seq));
                speakOne(text, TextToSpeech.QUEUE_ADD);
            }
            tts.playSilentUtterance(250, TextToSpeech.QUEUE_ADD, "gap" + (++seq));
        }
    }

    private boolean speakOne(String text, int mode) {
        String id = "u" + (++seq);
        Bundle p = new Bundle();
        p.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1f);
        p.putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, stream());
        if (boostSession != 0) p.putInt(TextToSpeech.Engine.KEY_PARAM_SESSION_ID, boostSession);
        int r;
        try { r = tts.speak(text, mode, p, id); } catch (RuntimeException e) { r = TextToSpeech.ERROR; }
        if (r == TextToSpeech.SUCCESS) {
            speaking.add(id);
            texts.put(id, text);
            return true;
        }
        return false;
    }

    /** utterance id → text, so a failed announcement can be retried. */
    private final HashMap<String, String> texts = new HashMap<>();
    /** texts already retried once. */
    private final HashSet<String> retried = new HashSet<>();

    private void utteranceEnded(String id, boolean failed) {
        if (!speaking.contains(id)) return;        // warm-up, silent gaps etc.
        String text = texts.remove(id);
        if (failed && text != null && tts != null && ready) {
            // AUTO-FIX: the voice didn't play. Retry once in safe mode (no booster, other channel);
            // if that fails too, sound a loud beep so the payment is never missed.
            if (retried.add(text)) {
                boostBroken = true;
                releaseBoost();
                boostSession = 0;
                useAlarmNow = !useAlarmNow;
                loudEnough(stream());
                try { tts.setAudioAttributes(attributes()); } catch (RuntimeException ignored) {}
                Prefs.diag(app, "Voice", null, "auto-fix: voice failed, retried without booster on the "
                        + (useAlarmNow ? "alarm" : "media") + " channel");
                speaking.remove(id);
                if (speakOne(text, TextToSpeech.QUEUE_ADD)) return;
            }
            Prefs.diag(app, "Voice", null, "auto-fix: voice could not play — beeped instead");
            beep();
        }
        speaking.remove(id);
        if (speaking.isEmpty() && queue.isEmpty()) {
            main.postDelayed(endAudioRunnable, 300); // let the last syllable finish
            runCallbacks();
        }
    }

    // ---------------------------------------------------------------- extra loudness

    /** Audio session the voice plays in, with Android's LoudnessEnhancer on it (louder than max volume). */
    private int boostSession;
    private android.media.audiofx.LoudnessEnhancer boost;
    private static final int BOOST_MB = 900;    // +9 dB ≈ 2.8× louder; more would distort small speakers

    private void setUpBoost(boolean on) {
        if (!on) {
            releaseBoost();
            return;
        }
        if (boost != null || boostBroken) return;
        try {
            if (boostSession == 0) boostSession = audio.generateAudioSessionId();
            boost = new android.media.audiofx.LoudnessEnhancer(boostSession);
            boost.setTargetGain(BOOST_MB);
            boost.setEnabled(true);
        } catch (RuntimeException e) {           // effect not available on this phone: normal volume
            releaseBoost();
            boostSession = 0;
        }
    }

    /** Set when the voice failed with the booster on: stay without it until the app restarts. */
    private boolean boostBroken;

    /** Last resort when speech can't play: three loud beeps on the alarm channel (+ the app's vibration). */
    private void beep() {
        try {
            final android.media.ToneGenerator tg = new android.media.ToneGenerator(AudioManager.STREAM_ALARM, 100);
            for (int i = 0; i < 3; i++) main.postDelayed(() -> tg.startTone(android.media.ToneGenerator.TONE_PROP_BEEP2, 400), i * 600L);
            main.postDelayed(tg::release, 2_200);
        } catch (RuntimeException ignored) {}
    }

    private void releaseBoost() {
        if (boost != null) {
            try { boost.release(); } catch (RuntimeException ignored) {}
            boost = null;
        }
    }

    private void killTts() {
        releaseBoost();
        if (tts != null) {
            try { tts.shutdown(); } catch (RuntimeException ignored) {}
        }
        tts = null;
        ready = false;
        speaking.clear();
    }

    // ---------------------------------------------------------------- audio

    /** Channel used for the current announcement (decided automatically in beginAudio). */
    private boolean useAlarmNow = true;

    private int stream() {
        return useAlarmNow ? AudioManager.STREAM_ALARM : AudioManager.STREAM_MUSIC;
    }

    /** Earphones / Bluetooth connected? Media would go only there; the alarm channel also uses the phone speaker. */
    private boolean headsetConnected() {
        try {
            for (android.media.AudioDeviceInfo d : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                switch (d.getType()) {
                    case android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET:
                    case android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
                    case android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:
                    case android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO:
                    case android.media.AudioDeviceInfo.TYPE_USB_HEADSET:
                        return true;
                    default:
                }
            }
        } catch (RuntimeException ignored) {}
        return false;
    }

    private AudioAttributes attributes() {
        return new AudioAttributes.Builder()
                .setUsage(useAlarmNow ? AudioAttributes.USAGE_ALARM : AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build();
    }

    private void beginAudio() {
        main.removeCallbacks(endAudioRunnable);
        main.removeCallbacks(safetyRunnable);
        main.postDelayed(safetyRunnable, SPEECH_SAFETY_MS);
        if (audioActive) return;
        audioActive = true;
        wakeLock.acquire(SPEECH_SAFETY_MS + 5_000);

        // AUTO-LOUDNESS: pick the channel, make sure it is loud enough, and switch channel if blocked.
        boolean headset = headsetConnected();
        boolean wantAlarm = Prefs.alarm(app) || headset;           // earphones in → still use the speaker
        if (headset && !Prefs.alarm(app))
            Prefs.diag(app, "Voice", null, "auto-fix: earphones/Bluetooth connected → played on the phone speaker too");
        useAlarmNow = wantAlarm;
        if (!loudEnough(stream())) {
            useAlarmNow = !useAlarmNow;                            // e.g. alarms muted by Do Not Disturb
            if (!loudEnough(stream())) useAlarmNow = wantAlarm;    // neither works: keep the chosen one
            else Prefs.diag(app, "Voice", null, "auto-fix: " + (wantAlarm ? "alarm" : "media")
                    + " volume blocked → used the " + (useAlarmNow ? "alarm" : "media") + " channel");
        }
        if (tts != null) {
            try { tts.setAudioAttributes(attributes()); } catch (RuntimeException ignored) {}
        }
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attributes())
                .build();
        try { audio.requestAudioFocus(focus); } catch (RuntimeException ignored) {}
    }

    /**
     * Sets the channel to the chosen loudness (or, if "use phone's volume" and the phone is very
     * quiet, to 70%), unmuting it if needed. Returns false if the phone blocks it.
     */
    /** Original volumes / mute states of every channel we changed, restored after speaking. */
    private final HashMap<Integer, Integer> savedVols = new HashMap<>();
    private final HashSet<Integer> wasMuted = new HashSet<>();

    private boolean loudEnough(int s) {
        try {
            int max = audio.getStreamMaxVolume(s);
            int cur = audio.getStreamVolume(s);
            int pct = Prefs.volume(app);
            int target = pct > 0 ? Math.max(1, Math.round(max * pct / 100f))
                    : (cur < max * 0.4f ? Math.round(max * 0.7f) : cur);     // auto: too quiet → 70%
            if (audio.isStreamMute(s)) {
                audio.adjustStreamVolume(s, AudioManager.ADJUST_UNMUTE, 0);
                wasMuted.add(s);
            }
            if (cur != target) {
                if (!savedVols.containsKey(s)) savedVols.put(s, cur);
                audio.setStreamVolume(s, target, 0);
            }
            return audio.getStreamVolume(s) >= Math.max(1, Math.min(target, max / 2));
        } catch (RuntimeException e) {
            return false;                          // Do Not Disturb / MIUI blocked the change
        }
    }

    private void endAudio() {
        main.removeCallbacks(safetyRunnable);
        main.removeCallbacks(endAudioRunnable);
        if (!audioActive) return;
        audioActive = false;
        if (focus != null) {
            try { audio.abandonAudioFocusRequest(focus); } catch (RuntimeException ignored) {}
            focus = null;
        }
        for (java.util.Map.Entry<Integer, Integer> e : savedVols.entrySet()) {
            try { audio.setStreamVolume(e.getKey(), e.getValue(), 0); } catch (RuntimeException ignored) {}
        }
        savedVols.clear();
        for (int st : wasMuted) {
            try { audio.adjustStreamVolume(st, AudioManager.ADJUST_MUTE, 0); } catch (RuntimeException ignored) {}
        }
        wasMuted.clear();
        retried.clear();
        if (wakeLock.isHeld()) wakeLock.release();
    }

    // ---------------------------------------------------------------- callbacks

    private void addCallback(Runnable r) {
        final boolean[] fired = {false};
        Runnable once = () -> {
            if (!fired[0]) {
                fired[0] = true;
                r.run();
            }
        };
        doneCallbacks.add(once);
        main.postDelayed(once, CALLBACK_TIMEOUT_MS);
    }

    private void runCallbacks() {
        if (doneCallbacks.isEmpty()) return;
        ArrayList<Runnable> copy = new ArrayList<>(doneCallbacks);
        doneCallbacks.clear();
        for (Runnable r : copy) {
            main.removeCallbacks(r);
            r.run();
        }
    }

    private static Locale locale(String lang) {
        switch (lang) {
            case "hi": return new Locale("hi", "IN");
            case "bn": return new Locale("bn", "IN");
            default:   return new Locale("en", "IN");
        }
    }
}
