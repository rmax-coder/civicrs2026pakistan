package pk.civicplay;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

/** Symbols drawn from paths on a 24 x 24 grid, so they stay sharp at any size. */
final class Glyph {
    private Glyph() { }

    static final Path PLAY = new Path(), PAUSE = new Path(), NEXT = new Path(), PREV = new Path(),
        GRID = new Path(), DASH = new Path(), LOCATION = new Path(), ARROW = new Path(), GEAR = new Path(),
        NOTE = new Path(), PLUS = new Path(), MINUS = new Path(), NEEDLE_N = new Path(), NEEDLE_S = new Path(),
        CHEVRON = new Path(), CHECK = new Path(), CROSS = new Path(), MAP = new Path(), SPEEDO = new Path(),
        HOUSE = new Path(), BRIEFCASE = new Path(), SPARK = new Path(), NOZZLE = new Path();

    static {
        tri(PLAY, 7.5f, 4.8f, 19.6f, 12f, 7.5f, 19.2f);
        rr(PAUSE, 6.2f, 4.6f, 10.2f, 19.4f, 1.3f);
        rr(PAUSE, 13.8f, 4.6f, 17.8f, 19.4f, 1.3f);
        tri(NEXT, 2.6f, 6.4f, 12.2f, 12f, 2.6f, 17.6f);
        tri(NEXT, 11.8f, 6.4f, 21.4f, 12f, 11.8f, 17.6f);
        tri(PREV, 21.4f, 6.4f, 11.8f, 12f, 21.4f, 17.6f);
        tri(PREV, 12.2f, 6.4f, 2.6f, 12f, 12.2f, 17.6f);
        // Home: a 3 x 2 grid of app squares.
        for (int row = 0; row < 2; row++)
            for (int col = 0; col < 3; col++) {
                float x = 1.6f + col * 7.6f, y = 5.4f + row * 7.6f;
                rr(GRID, x, y, x + 5.6f, y + 5.6f, 1.6f);
            }
        // Dashboard: one large panel and two small ones.
        rr(DASH, 1.8f, 4.2f, 13.2f, 19.8f, 2f);
        rr(DASH, 15.0f, 4.2f, 22.2f, 11.1f, 1.8f);
        rr(DASH, 15.0f, 12.9f, 22.2f, 19.8f, 1.8f);
        // Location arrow (paper plane).
        LOCATION.moveTo(20.5f, 3.5f); LOCATION.lineTo(3.5f, 11f); LOCATION.lineTo(11.3f, 12.7f);
        LOCATION.lineTo(13f, 20.5f); LOCATION.close();
        // Navigation arrow for the position puck, pointing up.
        ARROW.moveTo(12f, 2.2f); ARROW.lineTo(19.6f, 20.6f); ARROW.lineTo(12f, 16.6f); ARROW.lineTo(4.4f, 20.6f); ARROW.close();
        gear();
        note();
        rr(PLUS, 10.9f, 4.5f, 13.1f, 19.5f, 1.1f);
        rr(PLUS, 4.5f, 10.9f, 19.5f, 13.1f, 1.1f);
        rr(MINUS, 4.5f, 10.9f, 19.5f, 13.1f, 1.1f);
        NEEDLE_N.moveTo(12f, 2.5f); NEEDLE_N.lineTo(16f, 12f); NEEDLE_N.lineTo(8f, 12f); NEEDLE_N.close();
        NEEDLE_S.moveTo(8f, 12f); NEEDLE_S.lineTo(16f, 12f); NEEDLE_S.lineTo(12f, 21.5f); NEEDLE_S.close();
        CHEVRON.moveTo(9f, 5f); CHEVRON.lineTo(16f, 12f); CHEVRON.lineTo(9f, 19f);
        CHECK.moveTo(5f, 12.5f); CHECK.lineTo(10f, 17.5f); CHECK.lineTo(19f, 7f);
        CROSS.moveTo(6f, 6f); CROSS.lineTo(18f, 18f); CROSS.moveTo(18f, 6f); CROSS.lineTo(6f, 18f);
        // Folded map.
        MAP.moveTo(2.5f, 6f); MAP.lineTo(8.5f, 3.5f); MAP.lineTo(15.5f, 6f); MAP.lineTo(21.5f, 3.5f);
        MAP.lineTo(21.5f, 18f); MAP.lineTo(15.5f, 20.5f); MAP.lineTo(8.5f, 18f); MAP.lineTo(2.5f, 20.5f); MAP.close();
        // House: roof, walls and a door.
        HOUSE.moveTo(12f, 2.8f); HOUSE.lineTo(22f, 11.6f); HOUSE.lineTo(19.2f, 11.6f); HOUSE.lineTo(19.2f, 20.8f);
        HOUSE.lineTo(14.4f, 20.8f); HOUSE.lineTo(14.4f, 14.8f); HOUSE.lineTo(9.6f, 14.8f); HOUSE.lineTo(9.6f, 20.8f);
        HOUSE.lineTo(4.8f, 20.8f); HOUSE.lineTo(4.8f, 11.6f); HOUSE.lineTo(2f, 11.6f); HOUSE.close();
        // Briefcase: handle ring (outer clockwise, hole anticlockwise) and body.
        BRIEFCASE.addRoundRect(new RectF(8.2f, 3.6f, 15.8f, 9f), 1.8f, 1.8f, Path.Direction.CW);
        BRIEFCASE.addRoundRect(new RectF(9.9f, 5.2f, 14.1f, 9f), 0.8f, 0.8f, Path.Direction.CCW);
        BRIEFCASE.addRoundRect(new RectF(2.6f, 7.6f, 21.4f, 20.2f), 2.4f, 2.4f, Path.Direction.CW);
        // Speedometer.
        SPEEDO.addArc(new RectF(2.5f, 4f, 21.5f, 23f), 150, 240);
        SPEEDO.moveTo(12f, 13.5f); SPEEDO.lineTo(17f, 8.5f);
        // Fuel pump nozzle: spout, barrel, trigger guard, handle, and the hose leaving the handle.
        NOZZLE.moveTo(0.8f, 12.6f); NOZZLE.lineTo(6.8f, 5.4f); NOZZLE.lineTo(6.8f, 7.0f); NOZZLE.lineTo(2.0f, 13.4f); NOZZLE.close();
        NOZZLE.addRoundRect(new RectF(6.4f, 3.8f, 17.4f, 8.4f), 1.2f, 1.2f, Path.Direction.CW);
        NOZZLE.moveTo(12.8f, 8.0f); NOZZLE.lineTo(17.4f, 8.0f); NOZZLE.lineTo(18.4f, 17.0f); NOZZLE.lineTo(14.6f, 17.0f); NOZZLE.close();
        NOZZLE.addCircle(16.5f, 16.9f, 1.7f, Path.Direction.CW);
        NOZZLE.addRoundRect(new RectF(7.8f, 8.0f, 13.4f, 13.0f), 1.6f, 1.6f, Path.Direction.CW);
        NOZZLE.addRoundRect(new RectF(9.2f, 8.4f, 12.6f, 11.6f), 1.0f, 1.0f, Path.Direction.CCW);   // the guard's opening
        NOZZLE.moveTo(10.4f, 8.4f); NOZZLE.lineTo(11.6f, 8.4f); NOZZLE.lineTo(12.0f, 10.8f); NOZZLE.lineTo(11.0f, 10.8f); NOZZLE.close();
        // (Drawn clockwise like the rest: an opposite direction would cut a hole where it meets the handle.)
        NOZZLE.moveTo(17.3f, 17.6f); NOZZLE.quadTo(15.6f, 21.0f, 17.0f, 24.0f); NOZZLE.lineTo(14.6f, 24.0f);
        NOZZLE.quadTo(13.1f, 21.0f, 14.9f, 17.4f); NOZZLE.close();
        // Spark: six rounded rays, for Claude.
        android.graphics.Matrix m = new android.graphics.Matrix();
        for (int k = 0; k < 6; k++) {
            Path ray = new Path();
            ray.addRoundRect(new RectF(10.6f, 2f, 13.4f, 22f), 1.4f, 1.4f, Path.Direction.CW);
            m.setRotate(k * 30f + (k % 2) * 30f, 12f, 12f);
            ray.transform(m);
            SPARK.addPath(ray);
        }
    }

    private static void tri(Path p, float x1, float y1, float x2, float y2, float x3, float y3) {
        p.moveTo(x1, y1); p.lineTo(x2, y2); p.lineTo(x3, y3); p.close();
    }

    private static void rr(Path p, float l, float t, float r, float b, float rad) {
        p.addRoundRect(new RectF(l, t, r, b), rad, rad, Path.Direction.CW);
    }

    private static void gear() {
        final int teeth = 8;
        for (int i = 0; i < teeth * 4; i++) {
            double a = Math.PI * 2 * (i - 0.5) / (teeth * 4);
            float r = (i % 4 == 0 || i % 4 == 1) ? 10.6f : 8.2f;
            float x = 12f + (float) (Math.cos(a) * r), y = 12f + (float) (Math.sin(a) * r);
            if (i == 0) GEAR.moveTo(x, y); else GEAR.lineTo(x, y);
        }
        GEAR.close();
        GEAR.addCircle(12f, 12f, 3.6f, Path.Direction.CCW);
        GEAR.setFillType(Path.FillType.EVEN_ODD);
    }

    private static void note() {
        NOTE.addOval(new RectF(3.2f, 15.2f, 10.4f, 20.6f), Path.Direction.CW);
        NOTE.addOval(new RectF(12.6f, 13.2f, 19.8f, 18.6f), Path.Direction.CW);
        NOTE.addRect(8.7f, 5.8f, 10.4f, 18f, Path.Direction.CW);
        NOTE.addRect(18.1f, 3.8f, 19.8f, 16f, Path.Direction.CW);
        NOTE.moveTo(8.7f, 5.8f); NOTE.lineTo(19.8f, 3.2f); NOTE.lineTo(19.8f, 6.4f); NOTE.lineTo(8.7f, 9f); NOTE.close();
    }

    /** Draws a filled glyph in the square (x, y, size). */
    static void draw(Canvas c, Path g, float x, float y, float size, Paint p) {
        c.save();
        c.translate(x, y);
        c.scale(size / 24f, size / 24f);
        c.drawPath(g, p);
        c.restore();
    }

    /** Draws a glyph centred on (cx, cy). */
    static void center(Canvas c, Path g, float cx, float cy, float size, Paint p) {
        draw(c, g, cx - size / 2f, cy - size / 2f, size, p);
    }

    /** Draws a filled glyph with softened corners (stroke of the same colour around the fill). */
    static void soft(Canvas c, Path g, float cx, float cy, float size, int color) {
        Paint p = SOFT;
        p.setColor(color);
        p.setStrokeWidth(1.6f);
        center(c, g, cx, cy, size, p);
    }

    private static final Paint SOFT = new Paint(Paint.ANTI_ALIAS_FLAG);
    static {
        SOFT.setStyle(Paint.Style.FILL_AND_STROKE);
        SOFT.setStrokeJoin(Paint.Join.ROUND);
        SOFT.setStrokeCap(Paint.Cap.ROUND);
    }

    /** Wi-Fi fan with `level` of 3 bars lit (0..3). */
    static void wifi(Canvas c, float cx, float cy, float size, int level, int on, int off) {
        Paint p = WIFI;
        float u = size / 24f;
        p.setStrokeWidth(2.6f * u);
        float ox = cx, oy = cy + size * 0.34f;
        float[] radii = {6.2f, 11.4f, 16.6f};
        for (int i = 0; i < 3; i++) {
            float r = radii[i] * u * 0.82f;
            p.setColor(level > i ? on : off);
            c.drawArc(ox - r, oy - r, ox + r, oy + r, -135, 90, false, p);
        }
        Paint d = WIFI_DOT;
        d.setColor(level > 0 ? on : off);
        c.drawCircle(ox, oy - 0.6f * u, 2.0f * u, d);
    }

    private static final Paint WIFI = Ui.stroke(0xFFFFFFFF, 2f);
    private static final Paint WIFI_DOT = Ui.fill(0xFFFFFFFF);
}
