package pk.civicplay;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;

/**
 * Plays the owner's recording of the travel prayer (Safar ki dua) when the car is switched on.
 *
 * The unit does not restart when the car is switched off: it sleeps. So "switched on" is a screen-on
 * after the CPU was in deep sleep for over a minute (deep sleep is elapsed-realtime time that
 * uptime does not count). The steering wheel's screen-off button does not count: the car is running
 * then, so the unit stays awake. A full restart counts too. Never more than once in ten minutes.
 */
final class Dua {
    private Dua() { }

    static final String QB_ON = "autochips.intent.action.QB_POWERON", QB_OFF = "autochips.intent.action.QB_POWEROFF";
    static final long MIN_SLEEP_MS = 60_000, MIN_GAP_MS = 10 * 60_000, START_DELAY_MS = 0;
    private static long offElapsed = -1, offUptime = -1, lastPlayed = -1;
    private static boolean bootChecked;
    private static MediaPlayer player;
    private static AudioFocusRequest focus;
    /** The dua plays at this share of full volume; the volume before it is put back afterwards. */
    static final float VOLUME = 0.30f;
    private static int savedVolume = -1;

    /** The recording, in the app's own storage (adb can push it to the same place). */
    static File file(Context c) {
        File dir = c.getExternalFilesDir(null);
        if (dir == null) return null;
        File[] fs = dir.listFiles();
        if (fs == null) return null;
        for (File f : fs) if (f.isFile() && f.getName().startsWith("dua.")) return f;
        return null;
    }

    static boolean on(Context c) { return Cfg.p(c).getBoolean("duaOn", true); }

    /** Starts watching for the car being switched on (main process only). */
    static void watch(final Context app) {
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(QB_ON);    // the unit's own ignition-on signal (quick boot wake-up)
        f.addAction(QB_OFF);   // and ignition-off
        app.registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                if (QB_ON.equals(i.getAction())) {
                    Log.e(Ui.TAG, "ignition on");
                    offElapsed = -1;
                    Fuel.carStarted();
                    playSoon(app);
                    return;
                }
                if (QB_OFF.equals(i.getAction())) {
                    Log.e(Ui.TAG, "ignition off");
                    try { ParkNotify.carOff(app, true); } catch (Throwable t) { Log.e(Ui.TAG, "park: " + t); }
                    return;
                }
                if (Intent.ACTION_SCREEN_OFF.equals(i.getAction())) {
                    try { ParkNotify.carOff(app, false); } catch (Throwable t) { Log.e(Ui.TAG, "park: " + t); }
                    offElapsed = SystemClock.elapsedRealtime();
                    offUptime = SystemClock.uptimeMillis();
                } else if (offElapsed >= 0) {
                    long slept = (SystemClock.elapsedRealtime() - offElapsed) - (SystemClock.uptimeMillis() - offUptime);
                    offElapsed = -1;
                    Log.i(Ui.TAG, "screen on after " + slept / 1000 + " s of deep sleep");
                    if (slept >= MIN_SLEEP_MS) { Fuel.carStarted(); playSoon(app); }
                }
            }
        }, f);
    }

    /** At the first Home screen start after a full restart. */
    static void afterBoot(Context c) {
        if (bootChecked) return;
        bootChecked = true;
        if (SystemClock.elapsedRealtime() < 3 * 60_000) { Fuel.carStarted(); playSoon(c.getApplicationContext()); }
    }

    static void playSoon(final Context c) {
        if (!on(c)) return;
        long now = SystemClock.elapsedRealtime();
        if (lastPlayed >= 0 && now - lastPlayed < MIN_GAP_MS) return;
        lastPlayed = now;
        App.MAIN.postDelayed(new Runnable() { @Override public void run() { play(c); } }, START_DELAY_MS);  // let the amplifier wake
    }

    static boolean play(Context c) {
        final Context app = c.getApplicationContext();
        File f = file(c);
        if (f == null) { Log.i(Ui.TAG, "no dua recording"); return false; }
        stop(c);
        try {
            AudioAttributes aa = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
            final AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(aa).build();
            am.requestAudioFocus(focus);                       // music pauses while the dua plays
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            if (savedVolume < 0) savedVolume = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            am.setStreamVolume(AudioManager.STREAM_MUSIC, Math.max(1, Math.round(max * VOLUME)), 0);
            player = new MediaPlayer();
            player.setAudioAttributes(aa);
            player.setDataSource(f.getAbsolutePath());
            player.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override public void onCompletion(MediaPlayer mp) { stop(app); }
            });
            player.prepare();
            player.start();
            Log.i(Ui.TAG, "playing " + f.getName());
            return true;
        } catch (Throwable t) {
            Log.w(Ui.TAG, "dua: " + t);
            stop(c);
            return false;
        }
    }

    static void stop(Context c) {
        if (player != null) { try { player.release(); } catch (Throwable ignored) { } player = null; }
        if (c != null && savedVolume >= 0) {
            try { ((AudioManager) c.getSystemService(Context.AUDIO_SERVICE)).setStreamVolume(AudioManager.STREAM_MUSIC, savedVolume, 0); }
            catch (Throwable ignored) { }
            savedVolume = -1;
        }
        if (c != null && focus != null) {
            try { ((AudioManager) c.getSystemService(Context.AUDIO_SERVICE)).abandonAudioFocusRequest(focus); } catch (Throwable ignored) { }
            focus = null;
        }
    }
}
