package pk.civicplay;

import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;

/**
 * The steering-wheel Source button, counted. Voice Key owns the button (one press opens YouTube
 * Music), but every press also makes the unit's own media app flash one of its screens for a moment,
 * which shows up in the usage events. Watching those every 50 ms gives the presses:
 *   1 press:   YouTube Music, playing (the flash pauses it; it is played again at once)
 *   2 presses: pause
 *   3 presses: the unit's own Bluetooth music screen (radio, USB and the rest are one tap away there)
 * Needs usage access (granted over adb).
 */
final class SourceButton {
    private SourceButton() { }

    static final String YT_MUSIC = "com.google.android.apps.youtube.music";
    private static final String[] SOURCE_APPS = {"com.bw.mediaplayer", "com.bw.ipod"};
    static final ComponentName FACTORY_MEDIA = new ComponentName("com.bw.mediaplayer", "com.bw.mediaplayer.ui.BtActivity");
    static final long POLL_MS = 50, GAP_MS = 700, SAME_PRESS_MS = 150;

    private static Handler h;
    private static Context app;
    private static long lastWall, lastEventTs, lastPressTs, ignoreUntil, lastPlayAt, flashTs;
    private static int count;

    static void start(Context c) {
        if (h != null) return;
        app = c.getApplicationContext();
        HandlerThread t = new HandlerThread("source-button");
        t.start();
        h = new Handler(t.getLooper());
        lastWall = System.currentTimeMillis();
        h.post(POLL);
    }

    private static final Runnable POLL = new Runnable() {
        @Override public void run() {
            try { poll(); } catch (Throwable t) { Log.e(Ui.TAG, "source button: " + t); }
            h.postDelayed(this, POLL_MS);
        }
    };

    private static void poll() {
        long now = System.currentTimeMillis();
        UsageStatsManager u = (UsageStatsManager) app.getSystemService(Context.USAGE_STATS_SERVICE);
        UsageEvents ev = u.queryEvents(lastWall - 300, now + 1000);
        lastWall = now;
        UsageEvents.Event e = new UsageEvents.Event();
        while (ev != null && ev.hasNextEvent()) {
            ev.getNextEvent(e);
            long ts = e.getTimeStamp();
            if (ts <= lastEventTs || e.getEventType() != UsageEvents.Event.MOVE_TO_FOREGROUND) continue;
            lastEventTs = ts;
            String p = e.getPackageName();
            if (isSourceApp(p)) { flashTs = ts; continue; }
            // A press is the unit's screen flashing and, right after, Voice Key bringing YouTube Music up.
            // (Opening the Bluetooth screen by hand has no YouTube Music after it, so it is not counted.)
            if (YT_MUSIC.equals(p) && flashTs > 0 && ts - flashTs <= 500) {
                long press = flashTs;
                flashTs = 0;
                if (press < ignoreUntil || press - lastPressTs < SAME_PRESS_MS) continue;
                press(press);
            }
        }
        if (count == 1 && now - lastPressTs < 1500) keepPlaying();            // the flash takes the audio: play again
        if (count > 0 && now - lastPressTs > GAP_MS) count = 0;                // the presses are over
    }

    private static boolean isSourceApp(String p) {
        for (String s : SOURCE_APPS) if (s.equals(p)) return true;
        return false;
    }

    private static void press(long ts) {
        count++;
        lastPressTs = ts;
        Log.e(Ui.TAG, "source button: press " + count);
        if (count == 1) keepPlaying();
        else if (count == 2) control(false);
        else if (count == 3) {
            count = 0;
            ignoreUntil = System.currentTimeMillis() + 1500;
            // After Voice Key has opened YouTube Music for this press, show the unit's own media screen.
            App.MAIN.postDelayed(new Runnable() {
                @Override public void run() {
                    try {
                        app.startActivity(new Intent(Intent.ACTION_MAIN).setComponent(FACTORY_MEDIA)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
                    } catch (Throwable t) { Log.e(Ui.TAG, "source button open: " + t); }
                }
            }, 250);
        }
    }

    /** Plays YouTube Music if it is paused (at most every 100 ms). */
    private static void keepPlaying() {
        long now = System.currentTimeMillis();
        if (now - lastPlayAt < 100) return;
        MediaController m = Media.get(app).find(YT_MUSIC);
        if (m == null) return;
        PlaybackState s = m.getPlaybackState();
        if (s != null && Media.isPlaying(s.getState())) return;
        lastPlayAt = now;
        control(true);
    }

    private static void control(boolean play) {
        MediaController m = Media.get(app).find(YT_MUSIC);
        if (m == null) return;
        try { if (play) m.getTransportControls().play(); else m.getTransportControls().pause(); }
        catch (Throwable t) { Log.e(Ui.TAG, "source button control: " + t); }
    }
}
