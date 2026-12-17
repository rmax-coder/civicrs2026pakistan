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
    private static boolean ytWasPlaying;
    private static long resumedAt;

    /** Each playback change of any session: notices YouTube Music going from playing to paused. */
    static void onPlaybackChanged(Context c, Iterable<MediaController> controllers) {
        for (MediaController m : controllers) {
            if (!YT_MUSIC.equals(m.getPackageName())) continue;
            PlaybackState s = m.getPlaybackState();
            boolean playing = s != null && Media.isPlaying(s.getState());
            if (ytWasPlaying && !playing && sourceScreenJustShown(c)) resume(m);
            ytWasPlaying = playing;
            return;
        }
    }

    /** True if the unit's Bluetooth, iPod, radio or AUX screen came to the front in the last 2 s. */
    private static boolean sourceScreenJustShown(Context c) {
        try {
            UsageStatsManager u = (UsageStatsManager) c.getSystemService(Context.USAGE_STATS_SERVICE);
            long now = System.currentTimeMillis();
            UsageEvents ev = u.queryEvents(now - 2000, now + 1000);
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
                    PlaybackState s = m.getPlaybackState();
                    if (s == null || !Media.isPlaying(s.getState())) play(m);
                }
            }, d);
        }
    }

    private static void play(MediaController m) {
        try { m.getTransportControls().play(); } catch (Throwable t) { Log.e(Ui.TAG, "source guard play: " + t); }
    }
}
