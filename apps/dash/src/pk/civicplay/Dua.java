package pk.civicplay;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Plays the owner's recording of the travel prayer (Safar ki dua) every time the car is switched on.
 *
 * The unit does not restart when the car is switched off: it sleeps (deep sleep is elapsed-realtime
 * time that uptime does not count). A start is caught by whichever of these comes first, and counted
 * once:
 *  - the car's ignition (ACC) going from off to on, read from the car service four times a second
 *    (CarAcc): the only signal for a short stop, when Android itself notices nothing;
 *  - the unit's own ignition-on broadcast (QB_POWERON);
 *  - a once-a-second check that sees the screen on after 60 s or more of deep sleep (this needs no
 *    broadcast at all, so it also works when the firmware does not send one);
 *  - the app starting up after the firmware killed it while the car was off: the last "awake" time
 *    is saved, so the sleep since then is still seen;
 *  - a full restart of the unit.
 * The steering wheel's screen-off button does not count: the car is running then, so the unit stays
 * awake. If the recording or the audio system is not ready yet, it keeps trying for 60 s, and it
 * restarts the recording if playback does not move. Every decision is written to dua-log.txt.
 */
final class Dua {
    private Dua() { }

    static final String QB_ON = "autochips.intent.action.QB_POWERON", QB_OFF = "autochips.intent.action.QB_POWEROFF";
    /** Deep sleep at least this long means the car was switched off. */
    static final long MIN_SLEEP_MS = 60_000;
    /** Two signals of the same start (ignition broadcast, the wake check) count as one. */
    static final long SAME_START_MS = 45_000;
    /** A start noticed late (the app was not running at the time) still plays within this much awake time. */
    static final long LATE_LIMIT_MS = 5 * 60_000;
    static final long TICK_MS = 1000, SAVE_MS = 30_000, RETRY_MS = 700, RETRY_FOR_MS = 60_000, CHECK_MS = 1500;
    /** The dua plays at this share of full volume; the volume before it is put back afterwards. */
    static final float VOLUME = 0.30f;

    private static Context app;
    private static long awakeE = -1, awakeU = -1, lastSavedE = -1;   // the last moment the screen was seen on
    private static long lastPlayed = -1, qbOffE = -1, accOffE = -1;  // elapsed-realtime clock, this boot
    private static long awakeAtStartU = -1;                           // the saved awake time found at app start
    private static boolean bootStart;
    private static long playStartE;
    private static String playWhy = "";
    private static int attempts, regains, generation;
    private static MediaPlayer player;
    private static AudioFocusRequest focus;
    private static int savedVolume = -1, duaVolume = -1;

    // ---- The recording -------------------------------------------------------------------------

    /** The recording: in the app's storage on the SD card, else the private copy kept for early wake-up. */
    static File file(Context c) {
        File f = testNoCard ? null : find(c.getExternalFilesDir(null));
        if (f != null && f.canRead()) return f;
        return find(c.getFilesDir());
    }

    private static File find(File dir) {
        if (dir == null) return null;
        File[] fs = dir.listFiles();
        if (fs == null) return null;
        for (File f : fs) if (f.isFile() && f.getName().startsWith("dua.") && f.length() > 0) return f;
        return null;
    }

    /** Keeps a private copy, which can be read even before the SD card storage is back after sleep. */
    static void cache(final Context c) {
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    File ext = find(c.getExternalFilesDir(null));
                    if (ext == null) return;
                    File mine = new File(c.getFilesDir(), ext.getName());
                    if (mine.exists() && mine.length() == ext.length()) return;
                    File[] old = c.getFilesDir().listFiles();
                    if (old != null) for (File f : old) if (f.getName().startsWith("dua.")) f.delete();
                    InputStream in = new FileInputStream(ext);
                    OutputStream out = new FileOutputStream(mine);
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    in.close();
                    out.close();
                    log(c, "kept a private copy of " + ext.getName());
                } catch (Throwable t) { log(c, "copy: " + t); }
            }
        }, "dua-copy").start();
    }

    /** True while the dua is playing. */
    static boolean playing() { return player != null; }

    static boolean on(Context c) { return Cfg.p(c).getBoolean("duaOn", true); }

    // ---- Noticing the car being switched on ----------------------------------------------------

    /** Starts watching for the car being switched on (main process only, once). */
    static void watch(final Context context) {
        if (app != null) return;
        app = context.getApplicationContext();
        SharedPreferences p = Cfg.p(app);
        long nowE = SystemClock.elapsedRealtime(), nowU = SystemClock.uptimeMillis();
        int boot = bootCount(app);
        long savedE = p.getLong("duaAwakeE", -1), savedU = p.getLong("duaAwakeU", -1);
        boolean sameBoot = p.getInt("duaBoot", -2) == boot && savedE >= 0 && savedE <= nowE && savedU <= nowU;
        if (sameBoot) {
            lastPlayed = p.getLong("duaPlayedE", -1);
            qbOffE = p.getLong("duaQbOffE", -1);
            accOffE = p.getLong("duaAccOffE", -1);
            awakeAtStartU = savedU;
            awakeE = savedE;          // the first check with the screen on sees any sleep since then
            awakeU = savedU;
        } else {
            p.edit().putInt("duaBoot", boot).putLong("duaPlayedE", -1).putLong("duaQbOffE", -1).putLong("duaAccOffE", -1)
                .putLong("duaAwakeE", -1).putLong("duaAwakeU", -1).commit();
            bootStart = nowE < LATE_LIMIT_MS;
        }
        int left = p.getInt("duaVolume", -1);
        if (left >= 0) {
            try { ((AudioManager) app.getSystemService(Context.AUDIO_SERVICE)).setStreamVolume(AudioManager.STREAM_MUSIC, left, 0); } catch (Throwable ignored) { }
            p.edit().remove("duaVolume").commit();
            log(app, "volume put back to " + left + " (the last dua was cut short)");
        }
        log(app, "app started (" + (sameBoot ? "same boot" : "new boot") + ", unit up " + nowE / 1000 + " s, slept "
            + (nowE - nowU) / 1000 + " s in all)");

        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(QB_ON);    // the unit's own ignition-on signal (quick boot wake-up)
        f.addAction(QB_OFF);   // and ignition-off
        app.registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                String a = i.getAction();
                if (QB_ON.equals(a)) {
                    log(app, "ignition on");
                    start("ignition on", qbOffE);
                } else if (QB_OFF.equals(a)) {
                    log(app, "ignition off");
                    qbOffE = SystemClock.elapsedRealtime();
                    App.MAIN.removeCallbacks(retry);
                    if (player != null) { log(app, "car off during the dua: stopped, volume put back"); stop(app); }
                    markAwake(true);
                    try { ParkNotify.carOff(app, true); } catch (Throwable t) { Log.e(Ui.TAG, "park: " + t); }
                } else if (Intent.ACTION_SCREEN_OFF.equals(a)) {
                    log(app, "screen off");
                    markAwake(true);
                    try { ParkNotify.carOff(app, false); } catch (Throwable t) { Log.e(Ui.TAG, "park: " + t); }
                } else {
                    log(app, "screen on (asleep " + ((SystemClock.elapsedRealtime() - SystemClock.uptimeMillis()) - (awakeE - awakeU)) + " ms since last seen awake)");
                    App.MAIN.removeCallbacks(tick);   // check right now rather than within the second
                    tick.run();
                }
            }
        }, f);
        cache(app);
        tick.run();
    }

    /** Once a second: with the screen on, has the unit been in deep sleep since it was last seen awake? */
    private static final Runnable tick = new Runnable() {
        @Override public void run() {
            App.MAIN.removeCallbacks(this);
            try {
                if (interactive()) {
                    long e = SystemClock.elapsedRealtime(), u = SystemClock.uptimeMillis();
                    if (bootStart) {
                        bootStart = false;
                        if (e < LATE_LIMIT_MS) start("unit restarted", -1);
                    } else if (awakeE >= 0) {
                        long slept = (e - awakeE) - (u - awakeU);
                        if (slept >= 500 && slept < MIN_SLEEP_MS) log(app, "short sleep: " + slept + " ms, not counted");
                        if (slept >= MIN_SLEEP_MS) {
                            long awakeSince = u - awakeU;
                            if (awakeSince <= LATE_LIMIT_MS) start("woke after " + slept / 1000 + " s asleep", awakeE);
                            else log(app, "woke after " + slept / 1000 + " s asleep, but noticed " + awakeSince / 1000 + " s late: skipped");
                        }
                    }
                    awakeE = e;
                    awakeU = u;
                    if (lastSavedE < 0 || e - lastSavedE >= SAVE_MS) markAwake(false);
                }
            } catch (Throwable t) { Log.e(Ui.TAG, "dua tick: " + t); }
            App.MAIN.postDelayed(this, TICK_MS);
        }
    };

    /** Saves "awake now", so a sleep is still seen if the firmware kills the app while the car is off. */
    private static void markAwake(boolean now) {
        long e = SystemClock.elapsedRealtime(), u = SystemClock.uptimeMillis();
        awakeE = e;
        awakeU = u;
        lastSavedE = e;
        SharedPreferences.Editor ed = Cfg.p(app).edit().putLong("duaAwakeE", e).putLong("duaAwakeU", u).putLong("duaQbOffE", qbOffE)
            .putLong("duaAccOffE", accOffE);
        if (now) ed.commit(); else ed.apply();
    }

    /** From CarAcc: the car's ignition changed (first: the first reading since the app started). */
    static void accChanged(boolean on, boolean first, String detail) {
        if (app == null) return;
        if (!on) {
            log(app, "car switched off (" + detail + ")");
            accOffE = SystemClock.elapsedRealtime();
            App.MAIN.removeCallbacks(retry);
            if (player != null) { log(app, "car off during the dua: stopped, volume put back"); stop(app); }
            markAwake(true);
            return;
        }
        if (!first) { start("car switched on (" + detail + ")", accOffE); return; }
        // The first reading since the app started: a switch-off seen before the app was closed, and
        // not yet followed by a dua, means this is a new start, if it was not long ago.
        long awakeSince = awakeAtStartU < 0 ? Long.MAX_VALUE : SystemClock.uptimeMillis() - awakeAtStartU;
        if (accOffE >= 0 && accOffE > lastPlayed && awakeSince <= LATE_LIMIT_MS) {
            start("car switched on (" + detail + ", seen as the app started)", accOffE);
        } else {
            log(app, "car is on (" + detail + ")");
        }
    }

    /**
     * The car was switched on. offAt is when it went off (-1: not known): a start whose off came
     * before the last dua was already counted.
     */
    private static void start(String why, long offAt) {
        long now = SystemClock.elapsedRealtime();
        boolean ignition = why.startsWith("ignition");
        // The wake check knows exactly when the car went off. The ignition signal may come without its
        // "off" (the app was not running then), so it also counts once SAME_START_MS has passed.
        boolean same = lastPlayed >= 0 && offAt <= lastPlayed && (!ignition || now - lastPlayed < SAME_START_MS);
        if (same) {
            log(app, why + ": same start as the last dua, " + (now - lastPlayed) / 1000 + " s ago");
            return;
        }
        lastPlayed = now;
        Cfg.p(app).edit().putLong("duaPlayedE", now).commit();
        try { Fuel.carStarted(); } catch (Throwable t) { Log.e(Ui.TAG, "fuel: " + t); }
        if (!on(app)) { log(app, why + ": car started, dua is switched off in Settings"); return; }
        log(app, why + ": car started, playing the dua");
        playWhy = why;
        playStartE = now;
        attempts = 0;
        App.MAIN.removeCallbacks(retry);
        attempt();
    }

    /** Test over adb: a car start as after a restart; noCard plays as if the SD card storage were not back yet. */
    static boolean testNoCard;
    static void test(boolean noCard) {
        testNoCard = noCard;
        lastPlayed = -1;
        start("test start" + (noCard ? " without the SD card" : ""), -1);
        App.MAIN.postDelayed(new Runnable() { @Override public void run() { testNoCard = false; } }, 10_000);
    }

    /** Test over adb: as if the unit had been asleep (car off) for this long just now. */
    static void testSleep(int seconds) {
        log(app, "test: pretending the unit slept " + seconds + " s");
        if (awakeE >= 0) awakeE -= seconds * 1000L;
    }

    /** Test over adb: as if the firmware killed the app while the car was off for 2 minutes. */
    static void testKill() {
        long e = SystemClock.elapsedRealtime(), u = SystemClock.uptimeMillis();
        log(app, "test: closing the app as if killed during 120 s of sleep");
        Cfg.p(app).edit().putInt("duaBoot", bootCount(app)).putLong("duaAwakeE", e - 120_000).putLong("duaAwakeU", u - 3_000)
            .putLong("duaPlayedE", e - 600_000).commit();   // the last dua was at the start of the last drive
        App.MAIN.removeCallbacks(tick);
        android.os.Process.killProcess(android.os.Process.myPid());
    }

    /** After "duaReport" is set over adb: the next start's result goes to the phone (ntfy), once. */
    private static void report(final String result) {
        try {
            if (Cfg.p(app).getInt("duaReport", 0) != 1) return;
            Cfg.p(app).edit().putInt("duaReport", 0).commit();
            log(app, "sending the result to the phone in 40 s");
            App.MAIN.postDelayed(new Runnable() {   // the hotspot needs a moment after a restart
                @Override public void run() {
                    ParkNotify.post(app, "Dua test: " + result, "Unit up " + SystemClock.elapsedRealtime() / 1000 + " s. CivicPlay dua check.",
                        null, "pray", "default");
                }
            }, 40_000);
        } catch (Throwable t) { Log.e(Ui.TAG, "dua report: " + t); }
    }

    private static final Runnable retry = new Runnable() { @Override public void run() { attempt(); } };

    private static void attempt() {
        attempts++;
        String err = playNow(app);
        if (err == null) {
            final int gen = generation;
            App.MAIN.postDelayed(new Runnable() {   // make sure it is really playing
                @Override public void run() {
                    if (gen != generation || player == null) return;
                    int pos;
                    try { pos = player.getCurrentPosition(); } catch (Throwable t) { pos = -1; }
                    if (pos >= 300) { log(app, "playing (" + pos + " ms in, try " + attempts + ")"); report("played (" + playWhy + ", try " + attempts + ")"); return; }
                    if (attempts < 5) { log(app, "playback did not move (" + pos + " ms): starting again"); stop(app); attempt(); }
                    else { log(app, "playback did not move (" + pos + " ms): gave up"); report("FAILED: playback did not move"); }
                }
            }, CHECK_MS);
        } else if (SystemClock.elapsedRealtime() - playStartE < RETRY_FOR_MS) {
            if (attempts == 1 || attempts % 10 == 0) log(app, "not yet (" + err + "): trying again");
            App.MAIN.postDelayed(retry, RETRY_MS);
        } else {
            log(app, "gave up after " + attempts + " tries: " + err);
            report("FAILED after " + attempts + " tries: " + err);
        }
    }

    // ---- Playing -------------------------------------------------------------------------------

    /** Plays the recording now (also the Settings "Play" button). */
    static boolean play(Context c) {
        String err = playNow(c);
        if (err != null) Log.e(Ui.TAG, "dua: " + err);
        return err == null;
    }

    /** Returns null when it started, else why not. */
    private static String playNow(Context c) {
        final Context ctx = c.getApplicationContext();
        File f = file(ctx);
        if (f == null) return "no recording found";
        stop(ctx);
        generation++;
        try {
            AudioAttributes aa = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
            final AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            regains = 0;
            focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(aa)
                .setOnAudioFocusChangeListener(new AudioManager.OnAudioFocusChangeListener() {
                    @Override public void onAudioFocusChange(int change) {
                        // Music that starts by itself as the car wakes would talk over the dua: pause it again.
                        if (change < 0 && player != null && regains < 8) {
                            regains++;
                            App.MAIN.postDelayed(new Runnable() {
                                @Override public void run() {
                                    try { if (player != null && focus != null) am.requestAudioFocus(focus); } catch (Throwable ignored) { }
                                }
                            }, 300);
                        }
                    }
                }, App.MAIN).build();
            am.requestAudioFocus(focus);                       // music pauses while the dua plays
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            if (savedVolume < 0) {
                // A dua cut short by a switch-off left the volume at 30%: put back the one from before it.
                int left = Cfg.p(ctx).getInt("duaVolume", -1);
                savedVolume = left >= 0 ? left : am.getStreamVolume(AudioManager.STREAM_MUSIC);
                Cfg.p(ctx).edit().putInt("duaVolume", savedVolume).commit();
            }
            duaVolume = Math.max(1, Math.round(max * VOLUME));
            am.setStreamVolume(AudioManager.STREAM_MUSIC, duaVolume, 0);
            player = new MediaPlayer();
            player.setAudioAttributes(aa);
            player.setDataSource(f.getAbsolutePath());
            player.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override public void onCompletion(MediaPlayer mp) { stop(ctx); }
            });
            player.prepare();
            player.start();
            return null;
        } catch (Throwable t) {
            stop(ctx);
            return String.valueOf(t);
        }
    }

    static void stop(Context c) {
        if (player != null) { try { player.release(); } catch (Throwable ignored) { } player = null; }
        if (c != null && savedVolume >= 0) {
            try {
                AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
                // Turned up or down during the dua: that is the volume wanted now, so it stays.
                if (duaVolume < 0 || am.getStreamVolume(AudioManager.STREAM_MUSIC) == duaVolume)
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, savedVolume, 0);
            } catch (Throwable ignored) { }
            duaVolume = -1;
            savedVolume = -1;
            try { Cfg.p(c).edit().remove("duaVolume").commit(); } catch (Throwable ignored) { }
        }
        if (c != null && focus != null) {
            try { ((AudioManager) c.getSystemService(Context.AUDIO_SERVICE)).abandonAudioFocusRequest(focus); } catch (Throwable ignored) { }
            focus = null;
        }
    }

    // ---- Helpers -------------------------------------------------------------------------------

    private static boolean interactive() {
        try { return ((PowerManager) app.getSystemService(Context.POWER_SERVICE)).isInteractive(); }
        catch (Throwable t) { return true; }
    }

    private static int bootCount(Context c) {
        try { return Settings.Global.getInt(c.getContentResolver(), Settings.Global.BOOT_COUNT, -1); }
        catch (Throwable t) { return -1; }
    }

    /** Logs at error level (this unit hides lower levels) and to dua-log.txt next to the recording. */
    static void log(Context c, String s) {
        Log.e(Ui.TAG, "dua: " + s);
        if (c == null) return;
        String line = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date()) + "  " + s + "\n";
        File[] dirs = { c.getExternalFilesDir(null), c.getFilesDir() };
        for (File dir : dirs) {
            if (dir == null) continue;
            try {
                File f = new File(dir, "dua-log.txt");
                if (f.length() > 64000) f.delete();
                FileWriter w = new FileWriter(f, true);
                w.write(line);
                w.close();
                return;
            } catch (Throwable ignored) { }
        }
    }
}
