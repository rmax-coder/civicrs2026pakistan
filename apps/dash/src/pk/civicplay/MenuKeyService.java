package pk.civicplay;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * The head unit's Recent-apps key (code 187) opens the owner's YouTube Music playlist and goes to its
 * end, where the songs added last are. Only that key is taken; every other key passes straight
 * through. Runs in its own small process so key handling never waits on the Home screen.
 *
 * Going to the end: once the playlist's list is on screen, it is paged down with the accessibility
 * "scroll forward" action every 50 ms (each is an instant page jump, no animation to stutter). When it
 * can go no further it waits for YouTube Music to load more songs and carries on; it stops when the
 * list has not grown for a while, or after 25 s at most.
 */
public class MenuKeyService extends AccessibilityService {
    static final int KEYCODE_APP_SWITCH = 187;
    static final String YT_MUSIC = "com.google.android.apps.youtube.music";
    static final long STEP_MS = 50, WAIT_FOR_LIST_MS = 6000, STOP_AFTER_IDLE_MS = 1600, MAX_MS = 25000;

    private final Handler h = new Handler(Looper.getMainLooper());
    private long startedAt, lastMoveAt;
    private boolean running;

    @Override protected boolean onKeyEvent(KeyEvent e) {
        if (e.getKeyCode() != KEYCODE_APP_SWITCH) return false;               // not ours: untouched
        if (e.getAction() == KeyEvent.ACTION_UP && e.getRepeatCount() == 0) h.post(new Runnable() {
            @Override public void run() { openPlaylist(); }
        });
        return true;                                                          // the recents screen stays closed
    }

    private void openPlaylist() {
        // Settings are written by the Home screen's process: read them fresh.
        SharedPreferences p = getSharedPreferences("civicplay", Context.MODE_MULTI_PROCESS);
        String url = p.getString("playlistUrl", "");
        try {
            Intent i = url.isEmpty() ? getPackageManager().getLaunchIntentForPackage(YT_MUSIC)
                : new Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(YT_MUSIC);
            if (i == null) return;
            startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
        } catch (Throwable t) { Log.e(Ui.TAG, "menu key: open " + t); return; }
        if (url.isEmpty()) return;
        startedAt = SystemClock.uptimeMillis();
        lastMoveAt = startedAt;
        if (!running) { running = true; h.postDelayed(step, 300); }
    }

    private final Runnable step = new Runnable() {
        @Override public void run() {
            long now = SystemClock.uptimeMillis();
            if (now - startedAt > MAX_MS) { finish("time limit"); return; }
            AccessibilityNodeInfo list = biggestList(getRootInActiveWindow());
            if (list == null) {
                if (now - startedAt > WAIT_FOR_LIST_MS) { finish("no list"); return; }
                h.postDelayed(this, 100);
                return;
            }
            if (list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) lastMoveAt = now;
            else if (now - lastMoveAt > STOP_AFTER_IDLE_MS) { finish("end of list"); return; }
            h.postDelayed(this, STEP_MS);
        }
    };

    private void finish(String why) {
        running = false;
        Log.e(Ui.TAG, "menu key: playlist " + why + " after " + (SystemClock.uptimeMillis() - startedAt) + " ms");
    }

    /** The tallest scrollable view in YouTube Music's window: the playlist's song list. */
    private static AccessibilityNodeInfo biggestList(AccessibilityNodeInfo root) {
        if (root == null || root.getPackageName() == null || !YT_MUSIC.contentEquals(root.getPackageName())) return null;
        AccessibilityNodeInfo[] best = {null};
        int[] bestH = {0};
        find(root, best, bestH, new Rect(), 0);
        return best[0];
    }

    private static void find(AccessibilityNodeInfo n, AccessibilityNodeInfo[] best, int[] bestH, Rect r, int depth) {
        if (n == null || depth > 40) return;
        if (n.isScrollable()) {
            n.getBoundsInScreen(r);
            if (r.height() > bestH[0] && r.height() > r.width() / 3) { bestH[0] = r.height(); best[0] = n; }
        }
        for (int i = 0; i < n.getChildCount(); i++) find(n.getChild(i), best, bestH, r, depth + 1);
    }

    /** True while Android has this helper connected; MenuKey re-toggles it when it is not. */
    static volatile boolean connected;

    @Override protected void onServiceConnected() { connected = true; Log.e(Ui.TAG, "menu key: helper connected"); }
    @Override public boolean onUnbind(Intent i) { connected = false; return super.onUnbind(i); }
    @Override public void onDestroy() { connected = false; super.onDestroy(); }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) { }
    @Override public void onInterrupt() { }
}
