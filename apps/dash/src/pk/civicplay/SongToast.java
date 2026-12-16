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
 * A short pop-up with the song that just started, shown over whatever is on screen (Google Maps,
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

    /** The pill: cover art, then the title in bold and the artist below. */
    static final class Pill extends View {
        private final TextPaint titleP, artistP;
        private final Paint bg = Ui.fill(0xF21C1C1E), edge = Ui.stroke(0x29FFFFFF, 1), artP = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG),
            note = Ui.fill(0xFF3A3A3C), glyph = Ui.fill(Ui.WHITE);
        private final RectF box = new RectF(), artR = new RectF();
        private String title = "", artist;
        private Bitmap art;

        Pill(Context c) {
            super(c);
            float s = Ui.s;
            titleP = Ui.text(Ui.bold, 19 * s, Ui.WHITE);
            artistP = Ui.text(Ui.medium, 15 * s, 0xB3FFFFFF);
            edge.setStrokeWidth(Math.max(1, s));
        }

        void set(String t, String a, Bitmap b) { title = t; artist = a; art = b != null && !b.isRecycled() ? b : null; }

        private float maxText() { return 520 * Ui.s; }

        @Override protected void onMeasure(int w, int h) {
            float s = Ui.s;
            float tw = Math.min(maxText(), Math.max(titleP.measureText(title), artist == null ? 0 : artistP.measureText(artist)));
            setMeasuredDimension(Math.round(14 * s + 52 * s + 14 * s + tw + 22 * s), Math.round(76 * s));
        }

        @Override protected void onDraw(Canvas c) {
            float s = Ui.s, w = getWidth(), h = getHeight(), r = h / 2f;
            box.set(0.5f, 0.5f, w - 0.5f, h - 0.5f);
            c.drawRoundRect(box, r, r, bg);
            c.drawRoundRect(box, r, r, edge);
            float a = 52 * s, ax = 14 * s, ay = (h - a) / 2f;
            artR.set(ax, ay, ax + a, ay + a);
            if (art != null) {
                c.save();
                android.graphics.Path clip = new android.graphics.Path();
                clip.addRoundRect(artR, 10 * s, 10 * s, android.graphics.Path.Direction.CW);
                c.clipPath(clip);
                c.drawBitmap(art, null, artR, artP);
                c.restore();
            } else {
                c.drawRoundRect(artR, 10 * s, 10 * s, note);
                Glyph.center(c, Glyph.NOTE, artR.centerX(), artR.centerY(), a * 0.55f, glyph);
            }
            float tx = ax + a + 14 * s, maxW = w - tx - 22 * s;
            if (artist == null) {
                c.drawText(Ui.fit(title, titleP, maxW), tx, Ui.centerBaseline(titleP, h / 2f), titleP);
            } else {
                c.drawText(Ui.fit(title, titleP, maxW), tx, h / 2f - 2 * s, titleP);
                c.drawText(Ui.fit(artist, artistP, maxW), tx, h / 2f + 20 * s, artistP);
            }
        }
    }
}
