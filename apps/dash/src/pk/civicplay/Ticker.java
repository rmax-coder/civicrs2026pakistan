package pk.civicplay;

import android.view.Choreographer;

import java.util.ArrayList;

/** One frame clock for every animated view, running only while the Home screen is on show. */
final class Ticker implements Choreographer.FrameCallback {
    interface Tick { void tick(long frameNanos); }

    static final Ticker I = new Ticker();
    private final ArrayList<Tick> ticks = new ArrayList<>();
    private boolean active, posted;

    void add(Tick t) { if (!ticks.contains(t)) ticks.add(t); post(); }
    void remove(Tick t) { ticks.remove(t); }

    void setActive(boolean a) {
        active = a;
        post();
    }

    private void post() {
        if (active && !posted && !ticks.isEmpty()) {
            posted = true;
            Choreographer.getInstance().postFrameCallback(this);
        }
    }

    /** Time each view should draw for: this frame's vsync on the elapsed-realtime clock GPS fixes use,
     *  plus the time until the frame is actually on screen. */
    static final long PIPELINE_NANOS = 32_000_000L;
    private static volatile long frameRealtime;

    static long renderTime() {
        long wall = android.os.SystemClock.elapsedRealtimeNanos(), f = frameRealtime;
        return f != 0 && Math.abs(f - wall) < 200_000_000L ? f : wall + PIPELINE_NANOS;
    }

    @Override public void doFrame(long frameNanos) {
        frameRealtime = frameNanos + (android.os.SystemClock.elapsedRealtimeNanos() - System.nanoTime()) + PIPELINE_NANOS;
        posted = false;
        if (!active) return;
        for (int i = ticks.size() - 1; i >= 0; i--) {
            if (i >= ticks.size()) continue;
            try { ticks.get(i).tick(frameNanos); } catch (Throwable t) { android.util.Log.e(Ui.TAG, "tick", t); }
        }
        post();
    }

    /** Solar elevation in degrees at a place and time (accurate to well under a degree). */
    static double sunElevation(double lat, double lon, long millis) {
        double d = millis / 86400000.0 + 2440587.5 - 2451545.0;
        double g = Math.toRadians((357.529 + 0.98560028 * d) % 360);
        double q = (280.459 + 0.98564736 * d) % 360;
        double l = Math.toRadians(q + 1.915 * Math.sin(g) + 0.020 * Math.sin(2 * g));
        double e = Math.toRadians(23.439 - 0.00000036 * d);
        double ra = Math.atan2(Math.cos(e) * Math.sin(l), Math.cos(l));
        double dec = Math.asin(Math.sin(e) * Math.sin(l));
        double gmst = (18.697374558 + 24.06570982441908 * d) % 24;
        double lst = gmst + lon / 15.0;
        double h = Math.toRadians(lst * 15.0) - ra;
        double la = Math.toRadians(lat);
        return Math.toDegrees(Math.asin(Math.sin(la) * Math.sin(dec) + Math.cos(la) * Math.cos(dec) * Math.cos(h)));
    }

    static boolean isNight(double lat, double lon) {
        return sunElevation(lat, lon, System.currentTimeMillis()) < -1.5;
    }
}
