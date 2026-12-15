package pk.civicplay;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;

/** The Dashboard: a large live map beside the Now Playing and speed cards. */
final class DashboardPage extends ViewGroup implements Pager.Page {
    final MapView map;
    final NowPlayingCard playing;
    final SpeedCard speed;
    boolean mapNearDock = true;  // the map sits next to the dock, on the driver's side
    boolean dockOnRight = true;
    private boolean pageVisible = true, resumed;

    DashboardPage(Context c) {
        super(c);
        map = new MapView(c);
        playing = new NowPlayingCard(c);
        speed = new SpeedCard(c);
        addView(map);
        addView(playing);
        addView(speed);
        setClipChildren(false);
    }

    void restyle() {
        map.restyle();
        playing.restyle();
        speed.restyle();
        requestLayout();
    }

    @Override public void setPageVisible(boolean v) { pageVisible = v; update(); }
    void setResumed(boolean r) { resumed = r; update(); }

    private void update() {
        boolean on = pageVisible && resumed;
        map.setRunning(on);
        playing.setRunning(on);
        speed.setRunning(on);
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
        int pad = Math.round(14 * s), bottom = Math.round(30 * s);
        int ih = h - pad - bottom;
        if (w >= h) {
            int mapW = Math.round((w - 3 * pad) * 0.6f);
            int colW = w - 3 * pad - mapW;
            int topH = Math.round((ih - pad) * 0.52f), botH = ih - pad - topH;
            boolean mapRight = mapNearDock == dockOnRight;
            int mapX = mapRight ? w - pad - mapW : pad;
            int colX = mapRight ? pad : pad + mapW + pad;
            place(map, mapX, pad, mapW, ih, measure);
            place(playing, colX, pad, colW, topH, measure);
            place(speed, colX, pad + topH + pad, colW, botH, measure);
        } else {
            int mapH = Math.round((ih - pad) * 0.56f);
            int rowH = ih - pad - mapH;
            int half = (w - 3 * pad) / 2;
            place(map, pad, pad, w - 2 * pad, mapH, measure);
            place(playing, pad, pad + mapH + pad, half, rowH, measure);
            place(speed, pad + half + pad, pad + mapH + pad, w - 3 * pad - half, rowH, measure);
        }
    }

    private static void place(View v, int x, int y, int w, int h, boolean measure) {
        w = Math.max(1, w); h = Math.max(1, h);
        if (measure) v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
        else v.layout(x, y, x + w, y + h);
    }
}
