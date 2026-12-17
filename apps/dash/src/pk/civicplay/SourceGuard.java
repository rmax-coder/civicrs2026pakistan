package pk.civicplay;

import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.util.Log;

/**
 * Keeps YouTube Music playing when the Source button is pressed. The unit's own media app flashes
 * its Bluetooth or iPod screen for a moment first, which takes the audio and makes YouTube Music
 * pause; Voice Key then brings YouTube Music back, still paused. When YouTube Music pauses at the
 * same moment one of those screens came up, this presses play again straight away (and checks twice
 * more in the next half second, in case the other app still held the audio). A pause by hand has no
 * such screen, so it stays paused. Needs usage access (granted over adb). Main thread only.
 */
final class SourceGuard {
    private SourceGuard() { }

    static final String YT_MUSIC = "com.google.android.apps.youtube.music";
    private static final String[] SOURCE_APPS = {"com.bw.mediaplayer", "com.bw.ipod"};
    private static long resumedAt;

    /** Each playback change of any session: when YouTube Music is paused, checks for a Source press. */
    static void onPlaybackChanged(final Context c, Iterable<MediaController> controllers) {
        for (final MediaController m : controllers) {
            if (!YT_MUSIC.equals(m.getPackageName())) continue;
            if (playing(m)) return;
            // The unit records the screen change a moment after the pause can arrive: look now and twice more.
            for (long d : new long[]{0, 100, 200, 300, 400, 550, 700, 900}) {   // every 0.1 s until the unit reports it
                App.MAIN.postDelayed(new Runnable() {
                    @Override public void run() { if (!playing(m) && sourceScreenJustShown(c)) resume(m); }
                }, d);
            }
            return;
        }
    }

    private static boolean playing(MediaController m) {
        PlaybackState s = m.getPlaybackState();
        return s != null && Media.isPlaying(s.getState());
    }

    /** True if the unit's Bluetooth, iPod, radio or AUX screen came to the front in the last 2 s. */
    private static boolean sourceScreenJustShown(Context c) {
        try {
            UsageStatsManager u = (UsageStatsManager) c.getSystemService(Context.USAGE_STATS_SERVICE);
            long now = System.currentTimeMillis();
            UsageEvents ev = u.queryEvents(now - 2500, now + 1000);
            UsageEvents.Event e = new UsageEvents.Event();
            while (ev != null && ev.hasNextEvent()) {
                ev.getNextEvent(e);
                if (e.getEventType() != UsageEvents.Event.MOVE_TO_FOREGROUND) continue;
                for (String p : SOURCE_APPS) if (p.equals(e.getPackageName())) return true;
            }
        } catch (Throwable t) { Log.e(Ui.TAG, "source guard: " + t); }
        return false;
    }

    private static void resume(final MediaController m) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - resumedAt < 3000) return;          // once per press
        resumedAt = now;
        Log.e(Ui.TAG, "source guard: YouTube Music paused by the Source button, playing again");
        play(m);                                       // straight away
        for (long d : new long[]{150, 400}) {          // and again only if it is still paused
            App.MAIN.postDelayed(new Runnable() {
                @Override public void run() {
                    if (!playing(m)) play(m);
                }
            }, d);
        }
    }

    private static void play(MediaController m) {
        try { m.getTransportControls().play(); } catch (Throwable t) { Log.e(Ui.TAG, "source guard play: " + t); }
    }
}
