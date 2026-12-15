package pk.civicplay;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.SweepGradient;
import android.os.SystemClock;
import android.text.TextPaint;
import android.view.MotionEvent;
import android.view.View;

import java.util.Locale;

/**
 * Speed from GPS, redrawn every frame (60 times a second) while the car moves. Between the chip's
 * fixes the value comes from Nav's prediction, so it changes smoothly instead of once a second.
 */
final class SpeedCard extends View implements Ticker.Tick {
    private final Nav nav;
    private final Nav.State st = new Nav.State();
    private final Paint fill = Ui.fill(Ui.CARD), edge = Ui.stroke(Ui.STROKE, 1.5f), trackP = Ui.stroke(0x26FFFFFF, 10),
        arcP = Ui.stroke(Ui.BLUE, 10), tick = Ui.stroke(0x4DFFFFFF, 2), divider = Ui.fill(0x1AFFFFFF);
    private TextPaint numP, unitP, labelP, valueP;
    private final RectF r = new RectF(), arc = new RectF();
    private boolean running, logged;
    private float shownKmh = -1;     // smoothed for the gauge
    private int shownInt = -1;
    private SweepGradient sweep;
    private float sweepCx, sweepCy;
    private boolean sweepWarn;

    SpeedCard(Context c) {
        super(c);
        nav = Nav.get(c);
        restyle();
    }

    void restyle() {
        float s = Ui.s;
        numP = Ui.text(Ui.bold, 90 * s, Ui.WHITE);
        numP.setFontFeatureSettings("tnum");
        numP.setLetterSpacing(-0.02f);
        unitP = Ui.text(Ui.semibold, 16 * s, Ui.TEXT2);
        labelP = Ui.text(Ui.semibold, 12.5f * s, Ui.TEXT3);
        labelP.setLetterSpacing(0.08f);
        valueP = Ui.text(Ui.semibold, 21 * s, Ui.WHITE);
        valueP.setFontFeatureSettings("tnum");
        edge.setStrokeWidth(Math.max(1, 1.2f * s));
        sweep = null;
        invalidate();
    }

    void setRunning(boolean on) {
        if (on == running) return;
        running = on;
        if (on) Ticker.I.add(this); else Ticker.I.remove(this);
    }

    private long lastSlow;

    @Override public void tick(long frameNanos) {
        nav.predict(SystemClock.elapsedRealtimeNanos(), st);
        float kmh = st.live ? st.speed * 3.6f : 0;
        // Every frame while the value moves; twice a second otherwise (satellite count, clock-like text).
        if (Math.abs(kmh - shownKmh) > 0.02f || (st.live && st.speed > 0.1f)) invalidate();
        else {
            long now = SystemClock.uptimeMillis();
            if (now - lastSlow > 500) { lastSlow = now; invalidate(); }
        }
    }

    @Override protected void onDraw(Canvas c) {
        try { render(c); } catch (Throwable t) { if (!logged) { logged = true; android.util.Log.e(Ui.TAG, "speed", t); } }
    }

    private void render(Canvas c) {
        final float s = Ui.s;
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        float rad = 20 * s;
        r.set(0, 0, w, h);
        c.drawRoundRect(r, rad, rad, fill);
        c.drawRoundRect(r.left + 0.5f, r.top + 0.5f, r.right - 0.5f, r.bottom - 0.5f, rad, rad, edge);

        nav.predict(SystemClock.elapsedRealtimeNanos(), st);
        boolean live = st.live;
        float kmh = live ? st.speed * 3.6f : 0;
        if (kmh < 1.0f) kmh = 0;                       // standing still: GPS noise is not speed
        shownKmh = shownKmh < 0 ? kmh : shownKmh + (kmh - shownKmh) * 0.5f;
        boolean mph = Cfg.mph(getContext());
        float unitVal = mph ? kmh * 0.621371f : kmh;
        // Round with a little hysteresis so the number does not flicker between two values.
        if (shownInt < 0 || Math.abs(unitVal - shownInt) > 0.62f) shownInt = Math.round(unitVal);
        int warn = Cfg.warn(getContext());
        boolean over = warn > 0 && live && kmh >= warn;

        float pad = 18 * s;
        boolean wide = w > h * 1.15f;
        float gaugeSize = wide ? Math.min(h - 2 * pad, w * 0.56f) : Math.min(w - 2 * pad, h - 2 * pad);
        float gcx = wide ? pad + gaugeSize / 2f : w / 2f, gcy = h / 2f + (wide ? 4 * s : 0);
        float stroke = 11 * s;
        float R = gaugeSize / 2f - stroke / 2f;
        arc.set(gcx - R, gcy - R, gcx + R, gcy + R);

        // Gauge: 270 degrees, from bottom-left round to bottom-right.
        trackP.setStrokeWidth(stroke);
        c.drawArc(arc, 135, 270, false, trackP);
        int maxScale = Cfg.gaugeMax(getContext());
        tick.setStrokeWidth(Math.max(1, 1.6f * s));
        for (int v = 20; v < maxScale; v += 20) {
            double a = Math.toRadians(135 + 270f * v / maxScale);
            float r1 = R - stroke * 1.25f, r2 = R - stroke * 1.25f - 6 * s;
            c.drawLine(gcx + (float) Math.cos(a) * r1, gcy + (float) Math.sin(a) * r1,
                gcx + (float) Math.cos(a) * r2, gcy + (float) Math.sin(a) * r2, tick);
        }
        float frac = Ui.clamp(shownKmh / maxScale, 0, 1);
        if (frac > 0.002f) {
            if (sweep == null || sweepCx != gcx || sweepCy != gcy || sweepWarn != over) {
                sweepCx = gcx; sweepCy = gcy; sweepWarn = over;
                int[] cols = over ? new int[]{Ui.ORANGE, Ui.RED, Ui.RED} : new int[]{Ui.TEAL, Ui.BLUE, Ui.INDIGO};
                sweep = new SweepGradient(gcx, gcy, cols, new float[]{0f, 0.5f, 0.75f});
                Matrix m = new Matrix();
                m.setRotate(130, gcx, gcy);
                sweep.setLocalMatrix(m);
                arcP.setShader(sweep);
            }
            arcP.setStrokeWidth(stroke);
            c.drawArc(arc, 135, 270 * frac, false, arcP);
        }

        // The number.
        String txt = live ? String.valueOf(shownInt) : "—";
        numP.setTextSize(Math.min(R * 0.92f, 112 * s));
        numP.setColor(over ? Ui.RED : Ui.WHITE);
        Ui.drawCentered(c, txt, gcx, gcy - R * 0.06f, numP, R * 1.55f);
        unitP.setTextSize(Math.max(12 * s, R * 0.17f));
        Ui.drawCentered(c, mph ? "mph" : "km/h", gcx, gcy + R * 0.46f, unitP, 0);
        if (!live) {
            labelP.setColor(Ui.TEXT3);
            Ui.drawCentered(c, "GPS", gcx, gcy + R * 0.78f, labelP, 0);
        }

        if (!wide) return;

        // Facts column.
        float x0 = gcx + gaugeSize / 2f + 20 * s, x1 = w - pad;
        if (x1 - x0 < 90 * s) return;
        float colH = h - 2 * pad;
        int rows = 4;
        float rh = colH / rows;
        String[] labels = {"HEADING", "TRIP", "TOP SPEED", "GPS"};
        String[] values = new String[4];
        values[0] = live ? Nav.compass(st.bearing) + "  " + Math.round(st.bearing) + "°" : "—";
        double trip = mph ? nav.tripMeters / 1609.344 : nav.tripMeters / 1000.0;
        values[1] = String.format(Locale.US, trip < 100 ? "%.1f %s" : "%.0f %s", trip, mph ? "mi" : "km");
        float top = mph ? nav.tripMax * 0.621371f : nav.tripMax;
        values[2] = Math.round(top) + (mph ? " mph" : " km/h");
        int sats = nav.satsUsed;
        if (live) {
            float hz = nav.rateHz;
            String rate = hz >= 1.5f ? Math.round(hz) + " Hz" : "1 Hz";
            values[3] = (sats > 0 ? sats + " sats · " : "") + rate;
        } else if (!nav.permitted()) values[3] = "Not allowed";
        else values[3] = nav.satsSeen > 0 ? "Searching · " + nav.satsSeen : "Searching";
        for (int i = 0; i < rows; i++) {
            float ry = pad + i * rh;
            if (i > 0) c.drawRect(x0, ry, x1, ry + Math.max(1, s * 0.8f), divider);
            labelP.setColor(Ui.TEXT3);
            float ly = ry + rh * 0.5f - 2 * s;
            c.drawText(Ui.fit(labels[i], labelP, x1 - x0), x0, ly, labelP);
            valueP.setColor(i == 3 && !live ? Ui.TEXT2 : Ui.WHITE);
            Ui.drawFit(c, values[i], x0, ly - valueP.ascent() + 3 * s, valueP, x1 - x0);
        }
    }

    // Long-press resets the trip.
    private final Runnable reset = new Runnable() {
        @Override public void run() {
            nav.resetTrip();
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
            android.widget.Toast.makeText(getContext(), "Trip reset", android.widget.Toast.LENGTH_SHORT).show();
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
