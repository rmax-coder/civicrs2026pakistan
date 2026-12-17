package pk.civicplay;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;

/**
 * The Dashboard: the live map across two thirds of the screen, and beside it, next to the dock, a
 * speed tile above a trip tile and a compass tile.
 */
final class DashboardPage extends ViewGroup implements Pager.Page {
    final MapView map;
    final DashTiles.Speed speed;
    final DashTiles.Trip trip;
    final DashTiles.Compass compass;
    /** YouTube Music's widget in the space under the compass, if hosted. */
    View music;
    boolean dockOnRight = true;
    private boolean pageVisible = true, resumed;

    DashboardPage(Context c) {
        super(c);
        map = new MapView(c);
        speed = new DashTiles.Speed(c);
        trip = new DashTiles.Trip(c);
        compass = new DashTiles.Compass(c);
        addView(map);
        addView(speed);
        addView(trip);
        addView(compass);
        setClipChildren(false);
    }

    void setMusic(View v) {
        if (music != null) removeView(music);
        music = v;
        if (v != null) addView(v);
        requestLayout();
    }

    void restyle() {
        map.restyle();
        speed.restyle();
        trip.restyle();
        compass.restyle();
        requestLayout();
    }

    @Override public void setPageVisible(boolean v) { pageVisible = v; update(); }
    void setResumed(boolean r) { resumed = r; update(); }

    private void update() {
        boolean on = pageVisible && resumed;
        map.setRunning(on);
        speed.setRunning(on);
        trip.setRunning(on);
        compass.setRunning(on);
    }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec), h = MeasureSpec.getSize(hSpec);
        setMeasuredDimension(w, h);
        layoutChildren(w, h, true);
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        layoutChildren(r - l, b - t, false);
    }

    private void layoutChildren(int w, int h, boolean measure) {
        float s = Ui.s;
        int pad = Math.round(14 * s), gap = Math.round(12 * s), bottom = Math.round(26 * s);
        int ih = h - pad - bottom;
        if (w >= h) {
            int mapW = Math.round((w - 2 * pad - gap) * 0.665f);
            int colW = w - 2 * pad - gap - mapW;
            int mapX = dockOnRight ? pad : w - pad - mapW;      // the tiles sit next to the dock
            int colX = dockOnRight ? pad + mapW + gap : pad;
            // Packed at the top, no boxes: the speed, then trip and time on one row, then the compass.
            int speedH = Math.round(110 * s), tripH = Math.round(56 * s), compassH = Math.round(150 * s);
            place(map, mapX, pad, mapW, ih, measure);
            place(speed, colX, pad, colW, speedH, measure);
            place(trip, colX, pad + speedH, colW, tripH, measure);
            place(compass, colX, pad + speedH + tripH + gap, colW, compassH, measure);
            if (music != null) {   // the rest of the column, under the compass
                int my = pad + speedH + tripH + gap + compassH + gap;
                place(music, colX, my, colW, Math.max(1, pad + ih - my), measure);
            }
        } else {
            int mapH = Math.round((ih - gap) * 0.6f), rowH = ih - gap - mapH;
            int third = (w - 2 * pad - 2 * gap) / 3;
            place(map, pad, pad, w - 2 * pad, mapH, measure);
            int y = pad + mapH + gap;
            place(speed, pad, y, third, rowH, measure);
            place(trip, pad + third + gap, y, third, rowH, measure);
            place(compass, pad + 2 * (third + gap), y, w - 2 * pad - 2 * (third + gap), rowH, measure);
        }
    }

    private static void place(View v, int x, int y, int w, int h, boolean measure) {
        w = Math.max(1, w); h = Math.max(1, h);
        if (measure) v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
        else v.layout(x, y, x + w, y + h);
    }
}
