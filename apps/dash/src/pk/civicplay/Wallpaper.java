package pk.civicplay;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.View;

/** Soft gradient wallpapers in the style of the CarPlay backgrounds, drawn once per size. */
final class Wallpaper extends View {
    static final String[] NAMES = {"Midnight", "Aurora", "Sunset", "Ocean", "Graphite", "Black"};

    // base top, base bottom, then blobs as {x, y, radius (in heights), colour}
    private static final int[][] BASE = {
        {0xFF0E1230, 0xFF04050C}, {0xFF03181B, 0xFF010607}, {0xFF1D0A16, 0xFF070206},
        {0xFF021226, 0xFF01060E}, {0xFF1C1C1F, 0xFF09090A}, {0xFF000000, 0xFF000000}};
    private static final float[][][] BLOBS = {
        {{0.12f, 0.15f, 0.95f}, {0.88f, 0.92f, 1.05f}, {0.62f, 0.05f, 0.65f}},
        {{0.10f, 0.90f, 1.00f}, {0.85f, 0.10f, 0.90f}, {0.50f, 0.55f, 0.55f}},
        {{0.08f, 0.10f, 0.90f}, {0.92f, 0.85f, 1.05f}, {0.55f, 0.95f, 0.60f}},
        {{0.20f, 0.05f, 0.90f}, {0.80f, 0.95f, 1.00f}, {0.95f, 0.20f, 0.55f}},
        {{0.15f, 0.10f, 0.90f}, {0.85f, 0.95f, 0.95f}, {0.50f, 0.50f, 0.40f}},
        {}};
    private static final int[][] BLOB_COLORS = {
        {0x8C3B2FB0, 0x7A0A5BD0, 0x66A23DB5},
        {0x8017A89A, 0x701E8A55, 0x500B5A9A},
        {0x8CD2471A, 0x80A01653, 0x667C3AED},
        {0x800A84FF, 0x7014B8A6, 0x5A5E5CE6},
        {0x553A3A3C, 0x4448484A, 0x22636366},
        {}};

    private Bitmap cache;
    private int cachedFor = -1;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final android.graphics.Rect dst = new android.graphics.Rect();

    Wallpaper(Context c) { super(c); }

    void refresh() { cachedFor = -1; invalidate(); }

    @Override protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        int preset = Math.max(0, Math.min(NAMES.length - 1, Cfg.wallpaper(getContext())));
        int id = preset * 100000 + w * 7 + h;
        if (cache == null || cachedFor != id) {
            try {
                if (cache != null) cache.recycle();
                cache = Ui.gpu(render(preset, Math.max(1, w / 2), Math.max(1, h / 2)));
                cachedFor = id;
            } catch (Throwable t) { cache = null; }
        }
        if (cache != null) { dst.set(0, 0, w, h); c.drawBitmap(cache, null, dst, paint); }
        else c.drawColor(0xFF000000);
    }

    static Bitmap render(int preset, int w, int h) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, h, BASE[preset][0], BASE[preset][1], Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        float[][] blobs = BLOBS[preset];
        for (int i = 0; i < blobs.length; i++) {
            float x = blobs[i][0] * w, y = blobs[i][1] * h, r = blobs[i][2] * h;
            int col = BLOB_COLORS[preset][i];
            p.setShader(new RadialGradient(x, y, r, new int[]{col, col & 0x00FFFFFF},
                new float[]{0f, 1f}, Shader.TileMode.CLAMP));
            c.drawCircle(x, y, r, p);
        }
        // Gentle vignette so text on top stays readable.
        p.setShader(new LinearGradient(0, 0, 0, h, 0x00000000, 0x59000000, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        return b;
    }
}
