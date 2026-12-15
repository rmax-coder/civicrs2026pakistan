package pk.civicplay;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.Log;

/** Design system: colours, fonts, scale and the shapes every screen shares. */
final class Ui {
    private Ui() { }

    static final String TAG = "CivicPlay";

    // Dark-mode system colours, the same family of values the CarPlay interface uses.
    static final int WHITE = 0xFFFFFFFF;
    static final int TEXT2 = 0x99EBEBF5;      // secondary label
    static final int TEXT3 = 0x5CEBEBF5;      // tertiary label
    static final int CARD = 0xE61C1C1E;       // dashboard card
    static final int CARD_SOLID = 0xFF1C1C1E;
    static final int CARD_HI = 0xFF2C2C2E;    // control on a card
    static final int CARD_HI2 = 0xFF3A3A3C;
    static final int STROKE = 0x1AFFFFFF;
    static final int SIDEBAR = 0xE6050506;
    static final int BLUE = 0xFF0A84FF, GREEN = 0xFF30D158, RED = 0xFFFF453A, ORANGE = 0xFFFF9F0A,
        TEAL = 0xFF64D2FF, PINK = 0xFFFF375F, YELLOW = 0xFFFFD60A, PURPLE = 0xFFBF5AF2, INDIGO = 0xFF5E5CE6;

    /** One design pixel, laid out for a 1280 x 720 screen and scaled to the real one. */
    static float s = 1f;

    static float scaleFor(int w, int h) {
        if (w <= 0 || h <= 0) return 1f;
        float land = Math.max(w, h), port = Math.min(w, h);
        return Math.max(0.45f, Math.min(port / 720f, land / 1180f));
    }

    static Typeface regular = Typeface.DEFAULT, medium = Typeface.DEFAULT, semibold = Typeface.DEFAULT_BOLD, bold = Typeface.DEFAULT_BOLD;
    private static boolean fontsLoaded;

    static void initFonts(Context c) {
        if (fontsLoaded) return;
        fontsLoaded = true;
        regular = font(c, "Inter-400.ttf", Typeface.DEFAULT);
        medium = font(c, "Inter-500.ttf", regular);
        semibold = font(c, "Inter-600.ttf", Typeface.DEFAULT_BOLD);
        bold = font(c, "Inter-700.ttf", Typeface.DEFAULT_BOLD);
    }

    private static Typeface font(Context c, String name, Typeface fallback) {
        try {
            return Typeface.createFromAsset(c.getAssets(), "fonts/" + name);
        } catch (Throwable t) {
            Log.w(TAG, "font " + name + " not loaded: " + t);
            return fallback;
        }
    }

    static TextPaint text(Typeface tf, float size, int color) {
        TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        p.setTypeface(tf);
        p.setTextSize(size);
        p.setColor(color);
        return p;
    }

    static Paint fill(int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        return p;
    }

    static Paint stroke(int color, float width) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(width);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setColor(color);
        return p;
    }

    static String fit(String s, TextPaint p, float width) {
        if (s == null) return "";
        if (width <= 0) return "";
        return TextUtils.ellipsize(s, p, width, TextUtils.TruncateAt.END).toString();
    }

    /** Baseline that centres a line of text on y. */
    static float centerBaseline(Paint p, float y) {
        Paint.FontMetrics fm = p.getFontMetrics();
        return y - (fm.ascent + fm.descent) / 2f;
    }

    /** Draws text centred on (x, y), shrinking it to fit maxWidth if needed. */
    static void drawCentered(Canvas c, String s, float x, float y, TextPaint p, float maxWidth) {
        if (s == null) return;
        float size = p.getTextSize();
        float w = p.measureText(s);
        if (maxWidth > 0 && w > maxWidth) {
            p.setTextSize(size * maxWidth / w);
            w = p.measureText(s);
        }
        c.drawText(s, x - w / 2f, centerBaseline(p, y), p);
        p.setTextSize(size);
    }

    /** Draws left-aligned text, shrinking it (to 75% at most) before cutting it short with an ellipsis. */
    static void drawFit(Canvas c, String s, float x, float baseline, TextPaint p, float maxWidth) {
        if (s == null) return;
        float size = p.getTextSize();
        float w = p.measureText(s);
        if (w > maxWidth && maxWidth > 0) p.setTextSize(Math.max(size * 0.75f, size * maxWidth / w));
        c.drawText(fit(s, p, maxWidth), x, baseline, p);
        p.setTextSize(size);
    }

    /** iOS-style "squircle": the superellipse |x|^5 + |y|^5 = 1, used for app icons. */
    static Path squircle(float left, float top, float size) {
        Path p = new Path();
        float r = size / 2f, cx = left + r, cy = top + r;
        final int n = 96;
        for (int i = 0; i < n; i++) {
            double t = 2 * Math.PI * i / n;
            double c = Math.cos(t), sn = Math.sin(t);
            float x = (float) (cx + r * Math.signum(c) * Math.pow(Math.abs(c), 0.4));
            float y = (float) (cy + r * Math.signum(sn) * Math.pow(Math.abs(sn), 0.4));
            if (i == 0) p.moveTo(x, y); else p.lineTo(x, y);
        }
        p.close();
        return p;
    }

    /** A dashboard card: dark fill with a hairline edge. */
    static void card(Canvas c, RectF r, float radius, Paint fill, Paint edge) {
        c.drawRoundRect(r, radius, radius, fill);
        if (edge != null) c.drawRoundRect(r, radius, radius, edge);
    }

    static float clamp(float v, float lo, float hi) { return v < lo ? lo : (v > hi ? hi : v); }

    static int lerpColor(int a, int b, float t) {
        t = clamp(t, 0, 1);
        int aa = a >>> 24, ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255;
        int ba = b >>> 24, br = (b >> 16) & 255, bg = (b >> 8) & 255, bb = b & 255;
        return ((int) (aa + (ba - aa) * t) << 24) | ((int) (ar + (br - ar) * t) << 16)
            | ((int) (ag + (bg - ag) * t) << 8) | (int) (ab + (bb - ab) * t);
    }

    static int alpha(int color, float a) {
        return (Math.round(((color >>> 24) & 255) * clamp(a, 0, 1)) << 24) | (color & 0xFFFFFF);
    }

    /** Smallest signed difference a - b between two angles in degrees, in (-180, 180]. */
    static float angleDiff(float a, float b) {
        float d = (a - b) % 360f;
        if (d > 180f) d -= 360f;
        if (d <= -180f) d += 360f;
        return d;
    }

    static float norm360(float a) {
        a %= 360f;
        return a < 0 ? a + 360f : a;
    }

    /** Fraction to move towards a target this frame for an exponential follow with time constant tau. */
    static float follow(float dt, float tau) {
        if (tau <= 0) return 1f;
        return 1f - (float) Math.exp(-dt / tau);
    }

    /**
     * A copy of a finished bitmap that lives in graphics memory. It is uploaded here, on the calling
     * thread, and unlike a normal bitmap it is not thrown away and re-uploaded each time the Home
     * screen comes back to the front. Falls back to the bitmap itself if the unit cannot do it.
     */
    static android.graphics.Bitmap gpu(android.graphics.Bitmap b) {
        if (b == null || android.os.Build.VERSION.SDK_INT < 26 || b.getConfig() == android.graphics.Bitmap.Config.HARDWARE) return b;
        try {
            android.graphics.Bitmap h = b.copy(android.graphics.Bitmap.Config.HARDWARE, false);
            if (h != null) { b.recycle(); return h; }
        } catch (Throwable ignored) { }
        return b;
    }
}
