package pk.civicplay;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.os.Build;
import android.provider.Settings;
import android.text.TextPaint;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

/**
 * A short pop-up with the name of the song that just started, shown over whatever is on screen (Google Maps,
 * YouTube Music, the Home screen) for about a second, then faded out. Never takes a touch.
 * Needs "display over other apps", which the launcher already has. Main thread only.
 */
final class SongToast {
    private SongToast() { }

    static final long SHOW_MS = 1300, FADE_MS = 220;

    private static Pill pill;
    private static boolean added;
    private static final Runnable HIDE = new Runnable() {
        @Override public void run() {
            if (pill != null) pill.animate().alpha(0f).setDuration(FADE_MS).withEndAction(REMOVE).start();
        }
    };
    private static final Runnable REMOVE = new Runnable() {
        @Override public void run() {
            if (pill != null && added) {
                try { ((WindowManager) pill.getContext().getSystemService(Context.WINDOW_SERVICE)).removeView(pill); }
                catch (Throwable ignored) { }
                added = false;
            }
        }
    };

    static void show(Context ctx, String title, String artist, Bitmap art) {
        Context c = ctx.getApplicationContext();
        if (title == null || !Settings.canDrawOverlays(c)) return;
        try {
            WindowManager wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
            if (pill == null) pill = new Pill(c);
            pill.set(title, artist, art);
            App.MAIN.removeCallbacks(HIDE);
            pill.animate().cancel();
            if (!added) {
                WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                    Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
                p.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
                p.y = Math.round(18 * Ui.s);
                pill.setAlpha(0f);
                wm.addView(pill, p);
                added = true;
            } else {
                pill.requestLayout();
                pill.invalidate();
            }
            pill.animate().alpha(1f).setDuration(FADE_MS).start();
            App.MAIN.postDelayed(HIDE, SHOW_MS);
        } catch (Throwable t) {
            Log.e(Ui.TAG, "song toast: " + t);
        }
    }

    /** The pill: just the song's name. */
    static final class Pill extends View {
        private final TextPaint titleP;
        private final Paint bg = Ui.fill(0xF21C1C1E), edge = Ui.stroke(0x29FFFFFF, 1);
        private final RectF box = new RectF();
        private String title = "";

        Pill(Context c) {
            super(c);
            titleP = Ui.text(Ui.bold, 20 * Ui.s, Ui.WHITE);
            edge.setStrokeWidth(Math.max(1, Ui.s));
        }

        void set(String t, String a, Bitmap b) { title = t; }   // artist and cover not shown

        @Override protected void onMeasure(int w, int h) {
            float s = Ui.s;
            float tw = Math.min(560 * s, titleP.measureText(title));
            setMeasuredDimension(Math.round(tw + 48 * s), Math.round(56 * s));
        }

        @Override protected void onDraw(Canvas c) {
            float s = Ui.s, w = getWidth(), h = getHeight(), r = h / 2f;
            box.set(0.5f, 0.5f, w - 0.5f, h - 0.5f);
            c.drawRoundRect(box, r, r, bg);
            c.drawRoundRect(box, r, r, edge);
            String t = Ui.fit(title, titleP, w - 48 * s);
            c.drawText(t, (w - titleP.measureText(t)) / 2f, Ui.centerBaseline(titleP, h / 2f), titleP);
        }
    }
}
