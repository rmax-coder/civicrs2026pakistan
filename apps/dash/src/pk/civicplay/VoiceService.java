package pk.civicplay;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.location.Location;
import android.location.LocationManager;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.AudioRecordingConfiguration;
import android.media.ToneGenerator;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.text.TextPaint;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

import org.json.JSONArray;
import org.json.JSONObject;
import org.vosk.LibVosk;
import org.vosk.LogLevel;
import org.vosk.Model;
import org.vosk.Recognizer;
import org.vosk.android.SpeechService;
import org.vosk.android.StorageService;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * "Hey Claude". Runs in its own process (":voice") so the always-on listening can never slow down or
 * take down the Home screen.
 *
 *  1. Wake word, offline: Vosk with a tiny grammar. "hey claude" plus look-alike decoys ("hey cloud",
 *     "hey clara", ...) so near misses match a decoy instead; only the exact phrase wakes Claude.
 *     Listening pauses during phone calls and whenever another app records.
 *  2. A beep, other audio pauses, and Android's speech recogniser takes the question in Urdu.
 *  3. Claude answers (with web search, navigation and app tools); the answer is spoken in Urdu, or in
 *     Hindi-voice Devanagari if the unit has no Urdu voice (spoken Urdu and Hindi sound the same).
 */
public class VoiceService extends Service {
    static final String TAG = "CivicPlayVoice";
    static final String EXTRA_KEY = "key";
    static final String[] GRAMMAR = {"hey claude", "hey cloud", "hey clara", "hey claudia", "hey glad", "hey google",
        "hey clod", "hey clock", "hey call", "hey", "claude", "[unk]"};

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Model model;
    private SpeechService wake;
    private SpeechRecognizer stt;
    private TextToSpeech tts;
    private boolean ttsReady, devanagari, busy, paused;
    private Claude claude;
    private String key, homeDest = "Home", workDest = "Work";
    private AudioManager audio;
    private AudioFocusRequest focus;
    private Bubble bubble;

    // ---- Life cycle ------------------------------------------------------------------------------

    @Override public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("voice", "Hey Claude", NotificationManager.IMPORTANCE_MIN));
        Notification n = new Notification.Builder(this, "voice").setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Listening for \"Hey Claude\"").build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(11, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
        else startForeground(11, n);
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        bubble = new Bubble(this);
        tts = new TextToSpeech(this, new TextToSpeech.OnInitListener() {
            @Override public void onInit(int status) { main.post(new Runnable() { @Override public void run() { setUpVoice(status); } }); }
        });
        loadModel();
        watchMicrophone();
    }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        String k = i == null ? null : i.getStringExtra(EXTRA_KEY);
        if (k != null && !k.equals(key)) { key = k; claude = null; }
        if (i != null && i.hasExtra("home")) homeDest = i.getStringExtra("home");
        if (i != null && i.hasExtra("work")) workDest = i.getStringExtra("work");
        if (i != null && i.getBooleanExtra("test", false)) main.post(new Runnable() { @Override public void run() { woke(); } });
        return START_STICKY;
    }

    @Override public void onDestroy() {
        stopWake();
        if (stt != null) { try { stt.destroy(); } catch (Throwable ignored) { } }
        if (tts != null) tts.shutdown();
        bubble.hide();
        worker.shutdownNow();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent i) { return null; }

    private void setUpVoice(int status) {
        if (status != TextToSpeech.SUCCESS) { Log.w(TAG, "no text-to-speech"); return; }
        Locale ur = new Locale("ur", "PK"), hi = new Locale("hi", "IN");
        if (tts.isLanguageAvailable(ur) >= TextToSpeech.LANG_AVAILABLE) { tts.setLanguage(ur); devanagari = false; }
        else if (tts.isLanguageAvailable(hi) >= TextToSpeech.LANG_AVAILABLE) { tts.setLanguage(hi); devanagari = true; }
        else tts.setLanguage(Locale.getDefault());
        tts.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) { }
            @Override public void onDone(String id) { main.post(new Runnable() { @Override public void run() { finished(4000); } }); }
            @Override public void onError(String id) { main.post(new Runnable() { @Override public void run() { finished(2000); } }); }
        });
        ttsReady = true;
        Log.i(TAG, "voice ready: " + (devanagari ? "Hindi voice, Devanagari replies" : "Urdu voice"));
    }

    // ---- 1. Wake word ----------------------------------------------------------------------------

    private void loadModel() {
        try {
            LibVosk.setLogLevel(LogLevel.WARNINGS);
            StorageService.unpack(this, "model-en-us", "model", new StorageService.Callback<Model>() {
                @Override public void onComplete(Model m) { model = m; startWake(); }
            }, new StorageService.Callback<java.io.IOException>() {
                @Override public void onComplete(java.io.IOException e) { Log.e(TAG, "wake model", e); }
            });
        } catch (Throwable t) { Log.e(TAG, "wake word unavailable", t); }
    }

    private void startWake() {
        if (model == null || wake != null || busy || paused) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return;
        try {
            Recognizer r = new Recognizer(model, 16000.0f, new JSONArray(java.util.Arrays.asList(GRAMMAR)).toString());
            r.setWords(true);
            wake = new SpeechService(r, 16000.0f);
            wake.startListening(new org.vosk.android.RecognitionListener() {
                @Override public void onPartialResult(String h) { }
                @Override public void onResult(String h) { if (isWake(h)) main.post(new Runnable() { @Override public void run() { woke(); } }); }
                @Override public void onFinalResult(String h) { if (isWake(h)) main.post(new Runnable() { @Override public void run() { woke(); } }); }
                @Override public void onError(Exception e) { Log.w(TAG, "wake: " + e); stopWake(); main.postDelayed(new Runnable() { @Override public void run() { startWake(); } }, 3000); }
                @Override public void onTimeout() { }
            });
        } catch (Throwable t) { Log.e(TAG, "wake start", t); wake = null; }
    }

    private void stopWake() {
        if (wake == null) return;
        try { wake.stop(); wake.shutdown(); } catch (Throwable ignored) { }
        wake = null;
    }

    /** True only for "hey" directly followed by "claude" (decoys match their own phrases). */
    static boolean isWake(String json) {
        try {
            JSONArray w = new JSONObject(json).optJSONArray("result");
            if (w == null) return false;
            for (int i = 0; i + 1 < w.length(); i++) {
                if ("hey".equals(w.getJSONObject(i).optString("word")) && "claude".equals(w.getJSONObject(i + 1).optString("word"))) return true;
            }
        } catch (Throwable ignored) { }
        return false;
    }

    /** Pauses the wake word in a phone call or while another app records, so the car's mic is never taken. */
    private void watchMicrophone() {
        try {
            audio.registerAudioRecordingCallback(new AudioManager.AudioRecordingCallback() {
                @Override public void onRecordingConfigChanged(List<AudioRecordingConfiguration> configs) { checkMic(); }
            }, main);
        } catch (Throwable ignored) { }
        main.postDelayed(new Runnable() { @Override public void run() { checkMic(); main.postDelayed(this, 2000); } }, 2000);
    }

    private void checkMic() {
        if (busy) return;
        int mode = audio.getMode();
        boolean call = mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION || mode == AudioManager.MODE_RINGTONE;
        int others = 0;
        try { others = audio.getActiveRecordingConfigurations().size() - (wake != null ? 1 : 0); } catch (Throwable ignored) { }
        boolean shouldPause = call || others > 0;
        if (shouldPause && !paused) { paused = true; stopWake(); Log.i(TAG, "wake word paused (call or other recorder)"); }
        else if (!shouldPause && paused) { paused = false; startWake(); }
        else if (!paused && wake == null) startWake();
    }

    // ---- 2. The question -------------------------------------------------------------------------

    private void woke() {
        if (busy) return;
        if (key == null || key.isEmpty()) { Log.w(TAG, "no API key"); return; }
        busy = true;
        stopWake();
        Log.i(TAG, "Hey Claude");
        grabFocus(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT);
        try {
            final ToneGenerator tone = new ToneGenerator(AudioManager.STREAM_MUSIC, 70);
            tone.startTone(ToneGenerator.TONE_PROP_BEEP2, 150);
            main.postDelayed(new Runnable() { @Override public void run() { tone.release(); } }, 400);
        } catch (Throwable ignored) { }
        bubble.show(Bubble.LISTENING, "بولیے…");   // "بولیے…" (speak)
        main.postDelayed(new Runnable() { @Override public void run() { listen(); } }, 250);
    }

    private void listen() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { fail("Speech recognition is not available"); return; }
        if (stt == null) stt = SpeechRecognizer.createSpeechRecognizer(this);
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ur-PK")
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ur-PK")
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        stt.setRecognitionListener(new RecognitionListener() {
            @Override public void onReadyForSpeech(Bundle b) { }
            @Override public void onBeginningOfSpeech() { }
            @Override public void onRmsChanged(float db) { bubble.level(db); }
            @Override public void onBufferReceived(byte[] b) { }
            @Override public void onEndOfSpeech() { }
            @Override public void onError(int e) { Log.w(TAG, "speech error " + e); finished(0); }
            @Override public void onPartialResults(Bundle b) {
                ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                if (r != null && !r.isEmpty() && !r.get(0).isEmpty()) bubble.show(Bubble.LISTENING, r.get(0));
            }
            @Override public void onResults(Bundle b) {
                ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                String q = r == null || r.isEmpty() ? "" : r.get(0).trim();
                if (q.isEmpty()) finished(0); else ask(q);
            }
            @Override public void onEvent(int t, Bundle b) { }
        });
        stt.startListening(i);
    }

    // ---- 3. The answer ---------------------------------------------------------------------------

    private void ask(final String question) {
        bubble.show(Bubble.THINKING, question);
        if (claude == null) claude = new Claude(key, new CarActions());
        final String context = context();
        final JSONObject where = place();
        final boolean dev = devanagari;
        worker.execute(new Runnable() {
            @Override public void run() {
                String reply;
                try { reply = claude.ask(question, context, where, dev); }
                catch (Claude.ApiError e) {
                    Log.e(TAG, "api " + e.code + ": " + e.getMessage());   // Log.e: this unit hides warnings
                    claude.forget();   // never let one bad turn spoil the next questions
                    reply = e.code == 401 ? "API key is not valid. Please check it in CivicPlay settings." : "معاف کیجیے، ابھی جواب نہیں مل سکا۔";
                } catch (Throwable t) {
                    Log.e(TAG, "ask: " + t);
                    reply = "انٹرنیٹ نہیں مل رہا۔";   // "internet not available"
                }
                final String say = reply;
                main.post(new Runnable() { @Override public void run() { speak(say); } });
            }
        });
    }

    private void speak(String text) {
        bubble.show(Bubble.SPEAKING, text);
        if (!ttsReady || text.isEmpty()) { finished(6000); return; }
        grabFocus(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK);
        Bundle p = new Bundle();
        p.putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC);
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, p, "answer");
    }

    private void finished(long keepBubbleMs) {
        releaseFocus();
        busy = false;
        bubble.hideAfter(keepBubbleMs);
        main.postDelayed(new Runnable() { @Override public void run() { if (!busy) startWake(); } }, 400);
    }

    private void fail(String why) {
        Log.w(TAG, why);
        finished(0);
    }

    // ---- Context sent with each question ---------------------------------------------------------

    private Location lastLocation() {
        try {
            LocationManager lm = (LocationManager) getSystemService(LOCATION_SERVICE);
            Location best = null;
            for (String p : lm.getProviders(true)) {
                @SuppressWarnings("MissingPermission") Location l = lm.getLastKnownLocation(p);
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            }
            return best;
        } catch (Throwable t) { return null; }
    }

    private String context() {
        StringBuilder sb = new StringBuilder();
        sb.append("Now: ").append(new SimpleDateFormat("EEEE d MMMM yyyy, h:mm a", Locale.ENGLISH).format(new Date()));
        Location l = lastLocation();
        if (l != null) {
            sb.append(String.format(Locale.US, ". Car at %.4f, %.4f", l.getLatitude(), l.getLongitude()));
            if (l.hasSpeed()) sb.append(String.format(Locale.US, ", %d km/h", Math.round(l.getSpeed() * 3.6f)));
        }
        return sb.toString();
    }

    private JSONObject place() {
        try {
            // No "country": web search refuses PK ("Country code PK is not supported"), which failed every question.
            JSONObject o = new JSONObject().put("type", "approximate").put("timezone", "Asia/Karachi");
            Location l = lastLocation();
            if (l != null && android.location.Geocoder.isPresent()) {
                List<android.location.Address> a = new android.location.Geocoder(this, Locale.ENGLISH).getFromLocation(l.getLatitude(), l.getLongitude(), 1);
                if (a != null && !a.isEmpty() && a.get(0).getLocality() != null) o.put("city", a.get(0).getLocality());
            }
            return o;
        } catch (Throwable t) { return null; }
    }

    // ---- Audio focus -----------------------------------------------------------------------------

    private void grabFocus(int kind) {
        releaseFocus();
        focus = new AudioFocusRequest.Builder(kind).setAudioAttributes(new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()).build();
        try { audio.requestAudioFocus(focus); } catch (Throwable ignored) { }
    }

    private void releaseFocus() {
        if (focus != null) { try { audio.abandonAudioFocusRequest(focus); } catch (Throwable ignored) { } focus = null; }
    }

    // ---- Tools that act on the car ---------------------------------------------------------------

    private final class CarActions implements Claude.Actions {
        @Override public String navigate(String destination) {
            if (destination == null || destination.trim().isEmpty()) return "No destination given";
            final String d = destination.trim().equalsIgnoreCase("home") ? homeDest
                : destination.trim().equalsIgnoreCase("work") ? workDest : destination.trim();
            // The route line is drawn by the Home screen, which runs in the main process.
            try {
                sendBroadcast(new Intent("pk.civicplay.ROUTE").setPackage(getPackageName()).putExtra("dest", d)
                    .putExtra("label", destination.trim().equalsIgnoreCase("home") ? "Home" : destination.trim().equalsIgnoreCase("work") ? "Work" : d));
            } catch (Throwable ignored) { }
            final Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + Uri.encode(d) + "&mode=d"))
                .setPackage(Cfg.MAPS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            return start(i) ? "Navigation to " + d + " started in Google Maps" : "Could not open Google Maps";
        }

        @Override public String openApp(String app) {
            String pkg = "youtube".equals(app) ? Cfg.YOUTUBE : "netflix".equals(app) ? Cfg.NETFLIX
                : "youtube_music".equals(app) ? Cfg.YT_MUSIC : "maps".equals(app) ? Cfg.MAPS : null;
            if (pkg == null) return "Unknown app";
            Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
            if (i == null) return app + " is not installed";
            return start(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) ? app + " opened" : "Could not open " + app;
        }

        /** Starts an activity from the main thread (a background service may only do this with the overlay permission). */
        private boolean start(final Intent i) {
            final boolean[] ok = {false};
            final Object lock = new Object();
            main.post(new Runnable() {
                @Override public void run() {
                    try { startActivity(i); ok[0] = true; } catch (Throwable t) { Log.w(TAG, "start: " + t); }
                    synchronized (lock) { lock.notifyAll(); }
                }
            });
            synchronized (lock) { try { lock.wait(3000); } catch (InterruptedException ignored) { } }
            return ok[0];
        }
    }

    // ---- On-screen pill --------------------------------------------------------------------------

    /** A small pill at the top of the screen, over any app, showing what Claude hears and says. */
    static final class Bubble extends View {
        static final int LISTENING = 0, THINKING = 1, SPEAKING = 2;
        private final WindowManager wm;
        private boolean added;
        private int state;
        private String text = "";
        private float level;
        private final Paint bg = Ui.fill(0xF21C1C1E), edge = Ui.stroke(0x33FFFFFF, 2), dot = Ui.fill(0xFFD97757);
        private final TextPaint tp;
        private final Runnable hide = new Runnable() { @Override public void run() { hide(); } };
        private final RectF r = new RectF();

        Bubble(Context c) {
            super(c);
            wm = (WindowManager) c.getSystemService(WINDOW_SERVICE);
            tp = Ui.text(Ui.medium, 24, Ui.WHITE);
        }

        void show(int state, String text) {
            this.state = state;
            this.text = text == null ? "" : text;
            removeCallbacks(hide);
            if (!added && Settings.canDrawOverlays(getContext())) {
                int w = (int) (getResources().getDisplayMetrics().widthPixels * 0.6f);
                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(w, (int) (96 * scale()),
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                    PixelFormat.TRANSLUCENT);
                lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
                lp.y = (int) (16 * scale());
                try { wm.addView(this, lp); added = true; } catch (Throwable t) { Log.w(TAG, "overlay: " + t); }
            }
            invalidate();
        }

        void level(float db) { level = Math.max(0, Math.min(1, (db + 2) / 12f)); if (state == LISTENING) invalidate(); }

        void hideAfter(long ms) { removeCallbacks(hide); if (ms <= 0) hide(); else postDelayed(hide, ms); }

        void hide() {
            removeCallbacks(hide);
            if (added) { try { wm.removeView(this); } catch (Throwable ignored) { } added = false; }
        }

        private float scale() {
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            return Ui.scaleFor(dm.widthPixels, dm.heightPixels);
        }

        @Override protected void onDraw(Canvas c) {
            float s = scale(), w = getWidth(), h = getHeight();
            r.set(2 * s, 2 * s, w - 2 * s, h - 2 * s);
            float rad = r.height() / 2;
            c.drawRoundRect(r, rad, rad, bg);
            c.drawRoundRect(r, rad, rad, edge);
            float cx = r.left + rad, cy = r.centerY();
            float pulse = state == LISTENING ? 0.6f + 0.4f * level
                : state == THINKING ? 0.75f + 0.25f * (float) Math.sin(android.os.SystemClock.uptimeMillis() / 160.0) : 0.8f;
            c.drawCircle(cx, cy, rad * 0.45f * pulse, dot);
            tp.setTextSize(24 * s);
            String t = Ui.fit(text, tp, w - rad * 2 - 30 * s);
            c.drawText(t, r.left + rad * 2, Ui.centerBaseline(tp, cy), tp);
            if (state == THINKING) postInvalidateDelayed(32);
        }
    }

    // ---- Starting from the launcher --------------------------------------------------------------

    /** Starts or updates the service if Hey Claude is on and everything it needs is there. */
    static void test(Context c) {
        try { c.startForegroundService(new Intent(c, VoiceService.class).putExtra(EXTRA_KEY, Cfg.claudeKey(c)).putExtra("test", true)
            .putExtra("home", Cfg.homeDest(c)).putExtra("work", Cfg.workDest(c))); }
        catch (Throwable t) { Log.w(TAG, "voice test: " + t); }
    }

    static void sync(Context c) {
        try {
            String key = Cfg.claudeKey(c);
            boolean on = Cfg.claudeOn(c) && key != null && !key.isEmpty()
                && c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
            Intent i = new Intent(c, VoiceService.class);
            if (on) c.startForegroundService(i.putExtra(EXTRA_KEY, key)
                .putExtra("home", Cfg.homeDest(c)).putExtra("work", Cfg.workDest(c)));
            else c.stopService(i);
        } catch (Throwable t) { Log.w(TAG, "voice sync: " + t); }
    }
}
