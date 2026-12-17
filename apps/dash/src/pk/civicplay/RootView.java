package pk.civicplay;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.TextPaint;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;

/** Lays out the wallpaper, the dock on the driver's side, the pages, a hint banner and the sheet. */
final class RootView extends ViewGroup {
    interface SizeListener { void onScaleChanged(); void onPageSize(int w, int h); }

    final Wallpaper wallpaper;
    final Sidebar sidebar;
    final Pager pager;
    final Banner banner;
    final Sheet sheet;
    SizeListener sizeListener;
    private float lastScale = -1;
    private int lastPageW, lastPageH;

    RootView(Context c) {
        super(c);
        wallpaper = new Wallpaper(c);
        sidebar = new Sidebar(c);
        pager = new Pager(c);
        banner = new Banner(c);
        sheet = new Sheet(c);
        addView(wallpaper);
        addView(pager);
        addView(sidebar);
        addView(banner);
        addView(sheet);
        // No background: the wallpaper covers every pixel, so a fill under it would only cost GPU time each frame.
    }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec), h = MeasureSpec.getSize(hSpec);
        setMeasuredDimension(w, h);
        float sc = Ui.scaleFor(w, h);
        if (Math.abs(sc - lastScale) > 0.001f) {
            lastScale = sc;
            Ui.s = sc;
            if (sizeListener != null) sizeListener.onScaleChanged();
        }
        Rect3 r = regions(w, h);
        if (Math.round(r.pg.width()) != lastPageW || Math.round(r.pg.height()) != lastPageH) {
            lastPageW = Math.round(r.pg.width()); lastPageH = Math.round(r.pg.height());
            if (sizeListener != null) sizeListener.onPageSize(lastPageW, lastPageH); // may add pages: before measuring them
        }
        measureExactly(wallpaper, w, h);
        measureExactly(sidebar, r.sb.width(), r.sb.height());
        measureExactly(pager, r.pg.width(), r.pg.height());
        measureExactly(sheet, w, h);
        measureExactly(banner, Math.round(r.pg.width()), Math.round(64 * Ui.s));
    }

    int pageWidth() { return lastPageW; }
    int pageHeight() { return lastPageH; }

    private static void measureExactly(View v, float w, float h) {
        v.measure(MeasureSpec.makeMeasureSpec(Math.max(0, Math.round(w)), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(Math.max(0, Math.round(h)), MeasureSpec.EXACTLY));
    }

    static final class Rect3 { final RectF sb = new RectF(), pg = new RectF(); }

    Rect3 regions(int w, int h) {
        Rect3 r = new Rect3();
        float s = Ui.scaleFor(w, h);
        boolean right = Cfg.driverRight(getContext());
        if (w >= h) {
            float sw = Math.round((Cfg.dockApps(getContext()) ? 108 : 96) * s);
            if (right) { r.sb.set(w - sw, 0, w, h); r.pg.set(0, 0, w - sw, h); }
            else { r.sb.set(0, 0, sw, h); r.pg.set(sw, 0, w, h); }
            sidebar.vertical = true;
            sidebar.edgeOnLeft = right;
        } else {
            float sh = Math.round(100 * s);
            r.sb.set(0, h - sh, w, h); r.pg.set(0, 0, w, h - sh);
            sidebar.vertical = false;
        }
        return r;
    }

    @Override protected void onLayout(boolean changed, int l, int t, int rr, int b) {
        int w = rr - l, h = b - t;
        Rect3 r = regions(w, h);
        wallpaper.layout(0, 0, w, h);
        sidebar.layout(Math.round(r.sb.left), Math.round(r.sb.top), Math.round(r.sb.right), Math.round(r.sb.bottom));
        pager.layout(Math.round(r.pg.left), Math.round(r.pg.top), Math.round(r.pg.right), Math.round(r.pg.bottom));
        int bh = banner.getMeasuredHeight();
        int by = Math.round(14 * Ui.s);
        banner.layout(Math.round(r.pg.left), by, Math.round(r.pg.right), by + bh);
        sheet.layout(0, 0, w, h);
    }

    /** A pill at the top of the pages with a hint and an action, such as "make this your Home screen". */
    static final class Banner extends View {
        private String text, action;
        private Runnable onTap, onClose;
        private final RectF pill = new RectF(), close = new RectF();
        private final Paint bg = Ui.fill(0xF2232326), btn = Ui.fill(Ui.BLUE), edge = Ui.stroke(0x26FFFFFF, 1), x = Ui.stroke(0xB3FFFFFF, 2.2f);
        private TextPaint tp, ap;

        Banner(Context c) { super(c); setVisibility(GONE); }

        void show(String text, String action, Runnable onTap, Runnable onClose) {
            this.text = text; this.action = action; this.onTap = onTap; this.onClose = onClose;
            tp = Ui.text(Ui.semibold, 16 * Ui.s, Ui.WHITE);
            ap = Ui.text(Ui.bold, 15 * Ui.s, Ui.WHITE);
            setVisibility(VISIBLE);
            invalidate();
        }

        void hide() { setVisibility(GONE); }

        @Override protected void onDraw(Canvas c) {
            if (text == null) return;
            float s = Ui.s;
            float h = Math.min(getHeight(), 54 * s);
            float aw = action == null ? 0 : ap.measureText(action) + 34 * s;
            float tw = Math.min(tp.measureText(text), getWidth() - aw - 120 * s);
            float pw = tw + aw + 32 * s + 44 * s;
            pill.set(getWidth() / 2f - pw / 2f, 0, getWidth() / 2f + pw / 2f, h);
            c.drawRoundRect(pill, h / 2, h / 2, bg);
            edge.setStrokeWidth(Math.max(1, s));
            c.drawRoundRect(pill, h / 2, h / 2, edge);
            float xx = pill.left + 22 * s;
            close.set(xx - 12 * s, h / 2 - 12 * s, xx + 12 * s, h / 2 + 12 * s);
            x.setStrokeWidth(2.2f * s);
            float k = 6 * s;
            c.drawLine(xx - k, h / 2 - k, xx + k, h / 2 + k, x);
            c.drawLine(xx + k, h / 2 - k, xx - k, h / 2 + k, x);
            String t = Ui.fit(text, tp, tw);
            c.drawText(t, pill.left + 44 * s, Ui.centerBaseline(tp, h / 2), tp);
            if (action != null) {
                RectF b = new RectF(pill.right - aw - 8 * s, 7 * s, pill.right - 8 * s, h - 7 * s);
                c.drawRoundRect(b, b.height() / 2, b.height() / 2, btn);
                Ui.drawCentered(c, action, b.centerX(), b.centerY(), ap, 0);
            }
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (!pill.contains(e.getX(), e.getY())) return false;
            if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                float s = Ui.s;
                if (e.getX() < close.right + 12 * s) { hide(); if (onClose != null) onClose.run(); }
                else if (onTap != null) onTap.run();
            }
            return true;
        }
    }
}
