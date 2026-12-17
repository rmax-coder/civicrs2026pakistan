package pk.civicplay;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.text.TextPaint;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import java.util.ArrayList;
import java.util.List;

/** One page of app icons in a grid, CarPlay style: squircle icons with their names below. */
final class AppsPage extends View implements Apps.Listener {
    static final class Grid {
        int cols, rows;
        float icon;
        int perPage() { return cols * rows; }
    }

    /** Grid that fits a page of this size. */
    static Grid grid(int w, int h) {
        float s = Ui.s;
        Grid g = new Grid();
        float top = 34 * s, bottom = 44 * s;
        float availH = h - top - bottom, availW = w - 60 * s;
        float icon = 128 * s;
        float cellH = icon + 44 * s;
        g.rows = Math.max(1, Math.min(4, (int) ((availH + 24 * s) / (cellH + 24 * s))));
        if (w > h * 1.25f) g.rows = Math.min(g.rows, 2);
        g.cols = Math.max(3, Math.min(8, (int) (availW / (icon * 1.5f))));
        // Grow icons a little when there is room to spare.
        float maxIcon = Math.min(availW / g.cols / 1.38f, (availH / g.rows - 44 * s) * 0.9f);
        g.icon = Math.max(64 * s, Math.min(maxIcon, 150 * s));
        return g;
    }

    private final Apps apps;
    private List<Apps.Entry> entries = new ArrayList<>();
    private Grid grid;
    private final List<RectF> cells = new ArrayList<>();
    private final TextPaint label;
    private final Paint press = Ui.fill(0x59000000), empty = Ui.fill(0x1FFFFFFF);
    private int pressed = -1;
    private float downX, downY;
    private boolean longFired;

    AppsPage(Context c) {
        super(c);
        apps = Apps.get(c);
        label = Ui.text(Ui.medium, 17 * Ui.s, Ui.WHITE);
        label.setShadowLayer(4 * Ui.s, 0, 1 * Ui.s, 0x80000000);
    }

    void set(List<Apps.Entry> list, Grid g) {
        entries = list;
        grid = g;
        label.setTextSize(Math.max(12 * Ui.s, Math.min(18 * Ui.s, g.icon * 0.135f)));
        label.setShadowLayer(4 * Ui.s, 0, 1 * Ui.s, 0x80000000);
        invalidate();
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); apps.addListener(this); }
    @Override protected void onDetachedFromWindow() { apps.removeListener(this); super.onDetachedFromWindow(); }
    @Override public void onAppsChanged() { invalidate(); }

    private void layoutCells() {
        cells.clear();
        if (grid == null) return;
        float s = Ui.s;
        int w = getWidth(), h = getHeight();
        float top = 34 * s, bottom = 44 * s;
        float availH = h - top - bottom;
        float colW = (w - 40 * s) / grid.cols;
        float rowH = availH / grid.rows;
        float labelH = 34 * s;
        for (int i = 0; i < entries.size(); i++) {
            int col = i % grid.cols, row = i / grid.cols;
            float cx = 20 * s + colW * (col + 0.5f);
            float cy = top + rowH * (row + 0.5f) - labelH / 2f;
            cells.add(new RectF(cx - grid.icon / 2f, cy - grid.icon / 2f, cx + grid.icon / 2f, cy + grid.icon / 2f));
        }
    }

    @Override protected void onDraw(Canvas c) {
        try { render(c); } catch (Throwable t) { android.util.Log.e(Ui.TAG, "apps page", t); }
    }

    private void render(Canvas c) {
        if (grid == null) return;
        layoutCells();
        int size = Math.round(grid.icon);
        float s = Ui.s;
        for (int i = 0; i < entries.size() && i < cells.size(); i++) {
            Apps.Entry e = entries.get(i);
            RectF r = cells.get(i);
            Bitmap b = apps.icon(e, size);
            Path sq = null;
            if (b != null) c.drawBitmap(b, r.left, r.top, null);
            else { sq = Ui.squircle(r.left, r.top, size); c.drawPath(sq, empty); }
            if (pressed == i) {
                if (sq == null) sq = Ui.squircle(r.left, r.top, size);
                c.drawPath(sq, press);
            }
            String t = Ui.fit(e.label, label, r.width() * 1.32f);
            c.drawText(t, r.centerX() - label.measureText(t) / 2f, r.bottom + 12 * s - label.ascent(), label);
        }
    }

    // ---- Touch -----------------------------------------------------------------------------------

    private final Runnable longPress = new Runnable() {
        @Override public void run() {
            if (pressed < 0 || pressed >= entries.size()) return;
            longFired = true;
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            final int i = pressed;
            pressed = -1;
            invalidate();
            if (getContext() instanceof Launcher) ((Launcher) getContext()).appMenu(entries.get(i));
        }
    };

    private int hit(float x, float y) {
        float pad = 12 * Ui.s;
        for (int i = 0; i < cells.size(); i++) {
            RectF r = cells.get(i);
            if (x >= r.left - pad && x <= r.right + pad && y >= r.top - pad && y <= r.bottom + 40 * Ui.s) return i;
        }
        return -1;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX(); downY = e.getY(); longFired = false;
                pressed = hit(downX, downY);
                if (pressed >= 0) postDelayed(longPress, ViewConfiguration.getLongPressTimeout() + 150);
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (pressed >= 0 && Math.hypot(e.getX() - downX, e.getY() - downY) > ViewConfiguration.get(getContext()).getScaledTouchSlop() * 1.5f) {
                    pressed = -1; removeCallbacks(longPress); invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP: {
                removeCallbacks(longPress);
                int p = pressed;
                pressed = -1;
                invalidate();
                if (!longFired && p >= 0 && p < entries.size() && getContext() instanceof Launcher) {
                    ((Launcher) getContext()).launch(entries.get(p), this, cells.get(p));
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(longPress);
                pressed = -1;
                invalidate();
                return true;
        }
        return super.onTouchEvent(e);
    }
}
