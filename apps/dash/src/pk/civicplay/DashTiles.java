package pk.civicplay;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.text.TextPaint;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Toast;

import java.util.Locale;

/**
 * The Dashboard's glass tiles beside the map: speed, trip, and compass.
 *
 * Every tile works out on each frame what it would show and redraws only if that changed, and keeps
 * its text in caches keyed by the value, so a frame where nothing changed costs nothing and a frame
 * where something did allocates nothing.
 */
final class DashTiles {
    private DashTiles() { }

    /** A translucent rounded tile over the wallpaper. */
    abstract static class Glass extends View implements Ticker.Tick {
        final Nav nav;
        final Nav.State st = new Nav.State();
        final Paint fill = Ui.fill(0xA6121520), edge = Ui.stroke(0x1FFFFFFF, 1.5f);
        final RectF box = new RectF();
        TextPaint label;
        boolean mph;
        int warn, gaugeMax;
        private boolean running, logged;

        Glass(Context c) {
            super(c);
            nav = Nav.get(c);
            // restyle() is called by each subclass once its own fields exist.
        }

        void restyle() {
            label = Ui.text(Ui.semibold, 13 * Ui.s, 0x8CFFFFFF);
            label.setLetterSpacing(0.12f);
            edge.setStrokeWidth(Math.max(1, 1.2f * Ui.s));
            mph = Cfg.mph(getContext());
            warn = Cfg.warn(getContext());
            gaugeMax = Cfg.gaugeMax(getContext());
            invalidate();
        }

        void setRunning(boolean on) {
            if (on == running) return;
            running = on;
            if (on) { Ticker.I.add(this); invalidate(); } else Ticker.I.remove(this);
        }

        /** Set when this frame's tick already advanced the tile's smoothing. */
        boolean ticked;

        @Override public void tick(long frameNanos) {
            nav.predict(Ticker.renderTime(), st);
            ticked = true;
            if (changed()) invalidate();
        }

        /** True if what the tile shows has changed since it was last drawn. */
        abstract boolean changed();

        abstract void draw(Canvas c, int w, int h, float s);

        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            if (w == 0 || h == 0) return;
            float s = Ui.s, r = 26 * s;
            box.set(0, 0, w, h);
            c.drawRoundRect(box, r, r, fill);
            c.drawRoundRect(0.5f, 0.5f, w - 0.5f, h - 0.5f, r, r, edge);
            try {
                nav.predict(Ticker.renderTime(), st);
                draw(c, w, h, s);
                ticked = false;
            } catch (Throwable t) { if (!logged) { logged = true; android.util.Log.e(Ui.TAG, "tile", t); } }
        }
    }

    // ---- Speed -----------------------------------------------------------------------------------

    /** The big number, a bar coloured from green to red, the limit or top speed, and the heading. */
    static final class Speed extends Glass {
        private TextPaint number, unit, foot;
        private final Paint track = Ui.fill(0x1FFFFFFF), bar = new Paint(Paint.ANTI_ALIAS_FLAG), tick = Ui.fill(Ui.WHITE);
        private float barFor = -1;
        private float shownKmh = -1;  // smoothed for the bar
        private int shownInt = -1, drawnInt = -2, drawnBar = -1, drawnHeading = -1, drawnFootKey = -1;
        private boolean drawnLive, drawnOver;
        private String numText = "", headingText = "", footText = "";
        private int headingKey = -1, footKey = -1;

        Speed(Context c) { super(c); restyle(); }

        @Override void restyle() {
            super.restyle();
            float s = Ui.s;
            number = Ui.text(Ui.bold, 122 * s, Ui.WHITE);
            number.setFontFeatureSettings("tnum");
            number.setLetterSpacing(-0.02f);
            unit = Ui.text(Ui.semibold, 26 * s, 0x99FFFFFF);
            foot = Ui.text(Ui.regular, 18 * s, 0xBFFFFFFF);
            foot.setFontFeatureSettings("tnum");
            barFor = -1;
        }

        private float kmh() {
            float k = st.live ? st.speed * 3.6f : 0;
            return k < 1.0f ? 0 : k;   // parked: GPS noise is not speed
        }

        private void update() {
            float k = kmh();
            shownKmh = shownKmh < 0 ? k : shownKmh + (k - shownKmh) * 0.5f;
            float unitVal = mph ? k * 0.621371f : k;
            // Round with a little hysteresis so the number does not flicker between two values.
            if (shownInt < 0 || Math.abs(unitVal - shownInt) > 0.62f) shownInt = Math.round(unitVal);
        }

        @Override boolean changed() {
            update();
            boolean over = warn > 0 && st.live && kmh() >= warn;
            int barPx = Math.round(shownKmh * 4);
            int hd = fuelKey();
            return shownInt != drawnInt || st.live != drawnLive || over != drawnOver || barPx != drawnBar
                || hd != drawnHeading || footKey() != drawnFootKey;
        }

        /** Changes when the fuel figures shown would change (0.01 L, 0.1 L/h). */
        private int fuelKey() {
            return (int) Math.round(Fuel.litres * 100) * 1000 + (Fuel.kmPerL < 0 ? 999 : Math.min(998, Math.round(Fuel.kmPerL * 10)));
        }

        private int footKey() {
            return warn > 0 ? warn : 100000 + Math.round(nav.tripMax);
        }

        @Override void draw(Canvas c, int w, int h, float s) {
            if (!ticked || shownInt < 0) update();
            boolean live = st.live;
            boolean over = warn > 0 && live && kmh() >= warn;
            float pad = 28 * s;

            // The number and its unit, sized to the tile; the whole block centred vertically.
            float size = Math.min(122 * s, Math.min(h * 0.37f, (w - 2 * pad) * 0.42f));
            float block = 13 * s + 24 * s + size * 0.73f + 30 * s + 10 * s + 42 * s;
            float top = Math.max(pad, (h - block) / 2f);
            c.drawText("SPEED", pad, top + 13 * s, label);
            number.setTextSize(size);
            number.setColor(over ? Ui.RED : Ui.WHITE);
            if (!live) numText = "—";
            else if (shownInt != drawnInt || numText.length() == 0 || "—".equals(numText)) numText = String.valueOf(shownInt);
            float base = top + 13 * s + 24 * s + size * 0.73f;
            c.drawText(numText, pad - size * 0.04f, base, number);
            unit.setTextSize(Math.max(14 * s, size * 0.21f));
            c.drawText(mph ? "mph" : "km/h", pad + number.measureText(numText) + 10 * s, base, unit);

            // Bar from green to red, against the warning speed if one is set, else the speedometer range.
            float by = base + 30 * s, bh = 10 * s, bx0 = pad, bx1 = w - pad;
            float range = warn > 0 ? warn * 1.25f : gaugeMax;
            if (barFor != bx1 - bx0) {
                barFor = bx1 - bx0;
                bar.setShader(new LinearGradient(bx0, 0, bx1, 0,
                    new int[]{Ui.GREEN, Ui.YELLOW, Ui.ORANGE, Ui.RED}, new float[]{0f, 0.45f, 0.75f, 1f}, Shader.TileMode.CLAMP));
            }
            c.drawRoundRect(bx0, by, bx1, by + bh, bh / 2, bh / 2, track);
            float frac = Ui.clamp(shownKmh / range, 0, 1);
            if (frac > 0.003f) c.drawRoundRect(bx0, by, bx0 + Math.max(bh, (bx1 - bx0) * frac), by + bh, bh / 2, bh / 2, bar);
            if (warn > 0) {
                float tx = bx0 + (bx1 - bx0) * (warn / range);
                c.drawRoundRect(tx - 1.5f * s, by - 4 * s, tx + 1.5f * s, by + bh + 4 * s, 1.5f * s, 1.5f * s, tick);
            }

            // Limit (or top speed) on the left, heading on the right.
            int fk = footKey();
            if (fk != footKey) {
                footKey = fk;
                if (warn > 0) footText = "Limit " + (mph ? Math.round(warn * 0.621371f) : warn);
                else footText = "Top " + Math.round(mph ? nav.tripMax * 0.621371f : nav.tripMax) + (mph ? " mph" : " km/h");
            }
            int hk = fuelKey();
            if (hk != headingKey) {
                headingKey = hk;
                float e = Fuel.kmPerL;
                headingText = e < 0 ? String.format(Locale.US, "%.2f L used \u00b7 idle", Fuel.litres)
                    : String.format(Locale.US, "%.2f L used \u00b7 %.1f km/L", Fuel.litres, e);
            }
            float fy = by + bh + 42 * s;
            c.drawText(footText, pad, fy, foot);
            c.drawText(headingText, w - pad - foot.measureText(headingText), fy, foot);

            drawnInt = shownInt; drawnLive = live; drawnOver = over; drawnBar = Math.round(shownKmh * 4);
            drawnHeading = fuelKey(); drawnFootKey = fk;
        }
    }

    // ---- Trip ------------------------------------------------------------------------------------

    /** Distance and moving time of this drive. Long-press to start a new trip. */
    static final class Trip extends Glass {
        private TextPaint value, sub;
        private long tripKey = -1, driveKey = -1, drawnTrip = -2, drawnDrive = -2;
        private String tripText = "", driveText = "", unitText = "";

        Trip(Context c) { super(c); restyle(); }

        @Override void restyle() {
            super.restyle();
            value = Ui.text(Ui.bold, 44 * Ui.s, Ui.WHITE);
            value.setFontFeatureSettings("tnum");
            sub = Ui.text(Ui.regular, 16 * Ui.s, 0x99FFFFFF);
        }

        private long tripTenths() {
            double v = mph ? nav.tripMeters / 1609.344 : nav.tripMeters / 1000.0;
            return Math.round(v * 10);
        }

        private long periodKey() {
            double f = mph ? 1 / 1609.344 : 1 / 1000.0;
            return Math.round(nav.dayMeters * f * 10) * 100000 + Math.round(nav.weekMeters * f);
        }
        private long drawnPeriod = -1, periodTextKey = -2;
        private String periodText = "";

        @Override boolean changed() {
            return tripTenths() != drawnTrip || nav.tripMovingMs / 60000 != drawnDrive || periodKey() != drawnPeriod;
        }

        @Override void draw(Canvas c, int w, int h, float s) {
            float pad = 24 * s;
            long t = tripTenths(), d = nav.tripMovingMs / 60000;
            if (t != tripKey) {
                tripKey = t;
                tripText = t < 1000 ? String.format(Locale.US, "%.1f", t / 10.0) : String.valueOf(t / 10);
                unitText = mph ? "miles this trip" : "km this trip";
            }
            if (d != driveKey) { driveKey = d; driveText = (d / 60) + ":" + (d % 60 < 10 ? "0" : "") + (d % 60); }
            float max = w - 2 * pad;
            c.drawText("TRIP", pad, h * 0.11f + 6 * s, label);
            Ui.drawFit(c, tripText, pad, h * 0.27f + 6 * s, value, max);
            c.drawText(Ui.fit(unitText, sub, max), pad, h * 0.35f + 6 * s, sub);
            c.drawText("DRIVING", pad, h * 0.55f + 6 * s, label);
            Ui.drawFit(c, driveText, pad, h * 0.71f + 6 * s, value, max);
            c.drawText(Ui.fit("hours : minutes", sub, max), pad, h * 0.79f + 6 * s, sub);
            // Today and this week, small, along the bottom.
            nav.rollOver();
            long pk = periodKey();
            if (pk != periodTextKey) {
                periodTextKey = pk;
                double f = mph ? 1 / 1609.344 : 1 / 1000.0;
                periodText = String.format(Locale.US, "Today %.1f · Week %d %s", nav.dayMeters * f, Math.round(nav.weekMeters * f), mph ? "mi" : "km");
            }
            Ui.drawFit(c, periodText, pad, h - 20 * s, sub, max);
            drawnTrip = t; drawnDrive = d; drawnPeriod = pk;
        }

        private final Runnable reset = new Runnable() {
            @Override public void run() {
                nav.resetTrip();
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                Toast.makeText(getContext(), "New trip started", Toast.LENGTH_SHORT).show();
                invalidate();
            }
        };

        @Override public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: postDelayed(reset, 1200); return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: removeCallbacks(reset); return true;
            }
            return true;
        }
    }

    // ---- Compass ---------------------------------------------------------------------------------

    /** A north-up dial whose red needle points where the car is going, with the satellite count. */
    static final class Compass extends Glass {
        private static final String[] CARDINALS = {"N", "E", "S", "W"};
        private TextPaint big, sub, cardinal;
        private final Paint ring = Ui.stroke(0x40FFFFFF, 3), needle = Ui.fill(Ui.RED), tail = Ui.fill(0x8CFFFFFF),
            hub = Ui.fill(Ui.WHITE), mark = Ui.fill(0x8CFFFFFF);
        private final Path needlePath = new Path(), tailPath = new Path();
        private float shown = Float.NaN, needleFor = -1;
        private int drawnAngle = -1000, drawnSats = -1, satsKey = -2, dirKey = -2;
        private boolean drawnLive;
        private String satsText = "", dirText = "";
        private long lastNanos;

        Compass(Context c) { super(c); restyle(); }

        @Override void restyle() {
            super.restyle();
            float s = Ui.s;
            big = Ui.text(Ui.bold, 30 * s, Ui.WHITE);
            sub = Ui.text(Ui.regular, 15 * s, 0x99FFFFFF);
            cardinal = Ui.text(Ui.semibold, 11 * s, 0x8CFFFFFF);
            ring.setStrokeWidth(3 * s);
            needleFor = -1;
        }

        private void follow() {
            long now = Ticker.renderTime();
            float dt = lastNanos == 0 ? 0.016f : Ui.clamp((now - lastNanos) / 1e9f, 0.001f, 0.1f);
            lastNanos = now;
            float target = st.live ? st.bearing : (Float.isNaN(shown) ? 0 : shown);
            if (Float.isNaN(shown)) shown = target;
            shown = Ui.norm360(shown + Ui.angleDiff(target, shown) * Ui.follow(dt, 0.25f));
        }

        @Override boolean changed() {
            follow();
            int sats = st.live ? nav.satsUsed : -1 - nav.satsSeen;
            return Math.round(shown * 4) != drawnAngle || sats != drawnSats || st.live != drawnLive;
        }

        @Override void draw(Canvas c, int w, int h, float s) {
            if (!ticked || Float.isNaN(shown)) follow();
            boolean live = st.live;
            float cx = w / 2f, cy = h * 0.38f;
            float r = Math.min(w * 0.33f, h * 0.24f);
            c.drawCircle(cx, cy, r, ring);
            // N, E, S, W marks inside the ring, and a red dot for north on it.
            for (int i = 0; i < 4; i++) {
                double a = Math.toRadians(i * 90 - 90);
                float mx = cx + (float) Math.cos(a) * (r - 14 * s), my = cy + (float) Math.sin(a) * (r - 14 * s);
                Ui.drawCentered(c, CARDINALS[i], mx, my, cardinal, 0);
            }
            mark.setColor(Ui.RED);
            c.drawCircle(cx, cy - r, 3.5f * s, mark);

            // Needle, built once per size and rotated.
            if (needleFor != r) {
                needleFor = r;
                float bw = 7 * s;
                needlePath.reset();
                needlePath.moveTo(0, -r * 0.78f); needlePath.lineTo(bw, 0); needlePath.lineTo(-bw, 0); needlePath.close();
                tailPath.reset();
                tailPath.moveTo(bw, 0); tailPath.lineTo(0, r * 0.42f); tailPath.lineTo(-bw, 0); tailPath.close();
            }
            c.save();
            c.translate(cx, cy);
            c.rotate(shown);
            needle.setColor(live ? Ui.RED : 0xFF636366);
            c.drawPath(needlePath, needle);
            c.drawPath(tailPath, tail);
            c.restore();
            c.drawCircle(cx, cy, 4 * s, hub);

            int dk = live ? Math.round(Ui.norm360(st.bearing) / 45f) % 8 : -1;
            if (dk != dirKey) { dirKey = dk; dirText = live ? Nav.compass(st.bearing) : "—"; }
            int sats = live ? nav.satsUsed : -1 - nav.satsSeen;
            if (sats != satsKey) {
                satsKey = sats;
                if (live) satsText = nav.satsUsed > 0 ? nav.satsUsed + " satellites" : "GPS fix";
                else satsText = nav.satsSeen > 0 ? "Searching · " + nav.satsSeen : "Searching";
            }
            float ty = cy + r + 44 * s;
            Ui.drawCentered(c, dirText, cx, ty, big, w - 20 * s);
            Ui.drawCentered(c, satsText, cx, ty + 30 * s, sub, w - 20 * s);
            drawnAngle = Math.round(shown * 4); drawnSats = sats; drawnLive = live;
        }
    }
}
