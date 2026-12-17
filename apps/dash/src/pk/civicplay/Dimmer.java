package pk.civicplay;

import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

/**
 * Makes the whole screen dimmer than the unit's lowest brightness: a see-through black layer over
 * everything (the launcher, Google Maps, CarPlay, video), which never takes a touch. On this unit
 * the backlight is set by the car's own hardware, so Android's brightness setting changes nothing.
 * Needs "display over other apps", which the launcher already has. Main process only.
 */
final class Dimmer {
    private Dimmer() { }

    private static View layer;
    /** The car's camera (front or back) is on screen: no dimming over it. */
    private static boolean camera;

    /** From ReverseCamera: the camera screen came up or went away. Any thread. */
    static void camera(final Context c, final boolean up) {
        App.MAIN.post(new Runnable() {
            @Override public void run() {
                if (camera == up) return;
                camera = up;
                Log.e(Ui.TAG, "dimmer: " + (up ? "off for the camera" : "back on"));
                apply(c);
            }
        });
    }

    /** Puts the layer up at the strength set in Settings (0 removes it). Safe to call often. */
    static void apply(Context ctx) {
        final Context c = ctx.getApplicationContext();
        int pct = Cfg.dim(c);
        try {
            WindowManager wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
            if (pct <= 0 || !Settings.canDrawOverlays(c)) {
                if (layer != null) { wm.removeView(layer); layer = null; }
                return;
            }
            int colour = camera ? 0 : Math.round(pct * 2.55f) << 24;   // black at that opacity; clear over the camera
            if (layer != null) { layer.setBackgroundColor(colour); return; }
            View v = new View(c);
            v.setBackgroundColor(colour);
            WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
            p.gravity = Gravity.TOP | Gravity.START;
            // Reach the very edges, status bar included, and some more for rotations or odd panels.
            p.width = 4000; p.height = 4000;
            p.x = -500; p.y = -500;
            wm.addView(v, p);
            layer = v;
        } catch (Throwable t) {
            Log.e(Ui.TAG, "dimmer: " + t);
        }
    }
}
