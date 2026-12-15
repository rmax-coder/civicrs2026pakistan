package pk.civicplay;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.text.TextPaint;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewOutlineProvider;

/**
 * The live map: follows the car at 60 frames a second, heading-up (or north-up), zooming out as the
 * speed rises. Drawn from raster tiles with no map library.
 */
final class MapView extends View implements Ticker.Tick, Tiles.Listener, Nav.Listener {
    static final int DARK_BG = 0xFF1A1D22, LIGHT_BG = 0xFFF2EFE9;

    private final Nav nav;
    private final Tiles tiles;
    private final Nav.State st = new Nav.State();

    private float zoom = 16f, bearing, puckY = 0.64f;
    private float userZoom;
    private long userZoomAt;
    private boolean northUp, first = true, dirty = true, animating, running, logged;
    private long lastFrame;
    private int style = Tiles.DARK;
    private long styleCheckedAt;
    float radius;

    private final Paint tilePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Rect src = new Rect();
    private final RectF dst = new RectF();
    private final Paint puckWhite = Ui.fill(0xFFFFFFFF), puckBlue = Ui.fill(Ui.BLUE), halo = Ui.fill(0x220A84FF),
        haloEdge = Ui.stroke(0x550A84FF, 1.5f), shadow = new Paint(Paint.ANTI_ALIAS_FLAG), btn = Ui.fill(0xFA25262A),
        btnLight = Ui.fill(0xFAFFFFFF), btnEdge = Ui.stroke(0x1F000000, 1), btnEdgeDark = Ui.stroke(0x29FFFFFF, 1),
        btnShadow = Ui.fill(0x47000000), glyph = Ui.fill(Ui.WHITE), red = Ui.fill(Ui.RED),
        edge = Ui.stroke(Ui.STROKE, 1.5f), divider = Ui.fill(0x33FFFFFF), ring = Ui.stroke(Ui.BLUE, 2.5f);
    private RadialGradient puckShadow;
    private float puckShadowR;
    private TextPaint chipText, roadText, attrText;
    private final RectF compassR = new RectF(), plusR = new RectF(), minusR = new RectF(), chipR = new RectF(), tmp = new RectF();
    private String chip;

    MapView(Context c) {
        super(c);
        nav = Nav.get(c);
        tiles = Tiles.get(c);
        northUp = Cfg.northUp(c);
        setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius); }
        });
        setClipToOutline(true);
        if (nav.hasFix) zoom = 16f;
        restyle();
    }

    void restyle() {
        float s = Ui.s;
        radius = 20 * s;
        chipText = Ui.text(Ui.semibold, 15 * s, Ui.WHITE);
        roadText = Ui.text(Ui.semibold, 17 * s, Ui.WHITE);
        attrText = Ui.text(Ui.medium, 10 * s, 0x99FFFFFF);
        edge.setStrokeWidth(Math.max(1, 1.2f * s));
        northUp = Cfg.northUp(getContext());
        styleCheckedAt = 0;
        invalidateOutline();
        dirty = true;
        invalidate();
    }

    /** Called when the map is on screen or not; stops the frame loop when hidden. */
    void setRunning(boolean r) {
        if (r == running) return;
        running = r;
        if (r) {
            Ticker.I.add(this);
            tiles.addListener(this);
            nav.addListener(this);
            lastFrame = 0;
            dirty = true;
        } else {
            Ticker.I.remove(this);
            tiles.removeListener(this);
            nav.removeListener(this);
        }
    }

    @Override public void onTileLoaded() { dirty = true; }
    @Override public void onNavChanged() { dirty = true; }

    @Override public void tick(long frameNanos) {
        if (dirty || animating) { dirty = false; invalidate(); }
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) { invalidateOutline(); }

    // ---- Drawing ---------------------------------------------------------------------------------

    private final android.graphics.Path softClip = new android.graphics.Path();

    @Override protected void onDraw(Canvas c) {
        boolean soft = !c.isHardwareAccelerated();
        if (soft) {   // outline clipping only applies on the GPU path; clip by hand for software rendering
            c.save();
            softClip.reset();
            softClip.addRoundRect(0, 0, getWidth(), getHeight(), radius, radius, android.graphics.Path.Direction.CW);
            c.clipPath(softClip);
        }
        try { render(c); }
        catch (Throwable t) { if (!logged) { logged = true; Log.e(Ui.TAG, "map draw", t); } }
        if (soft) c.restore();
    }

    static float autoZoom(float kmh) {
        float[][] pts = {{0, 16.6f}, {25, 16.3f}, {50, 16.0f}, {80, 15.5f}, {110, 15.0f}, {140, 14.7f}};
        if (kmh <= pts[0][0]) return pts[0][1];
        for (int i = 1; i < pts.length; i++) {
            if (kmh <= pts[i][0]) {
                float t = (kmh - pts[i - 1][0]) / (pts[i][0] - pts[i - 1][0]);
                return pts[i - 1][1] + (pts[i][1] - pts[i - 1][1]) * t;
            }
        }
        return pts[pts.length - 1][1];
    }

    private void render(Canvas c) {
        final float s = Ui.s;
        final int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        long now = SystemClock.elapsedRealtimeNanos();
        float dt = lastFrame == 0 ? 0.016f : Ui.clamp((now - lastFrame) / 1e9f, 0.001f, 0.1f);
        lastFrame = now;
        nav.predict(now, st);

        long nowMs = SystemClock.uptimeMillis();
        if (nowMs - styleCheckedAt > 5000 || styleCheckedAt == 0) {
            styleCheckedAt = nowMs;
            int pref = Cfg.mapStyle(getContext());
            style = pref == 1 ? Tiles.DARK : pref == 2 ? Tiles.LIGHT : (Ticker.isNight(st.lat, st.lon) ? Tiles.DARK : Tiles.LIGHT);
        }
        boolean light = style == Tiles.LIGHT;

        // Zoom follows the speed; the +/- buttons add an offset that fades back after 30 s.
        if (userZoom != 0 && nowMs - userZoomAt > 30000) {
            userZoom *= 1 - Ui.follow(dt, 1.2f);
            if (Math.abs(userZoom) < 0.01f) userZoom = 0;
        }
        float kmh = st.speed * 3.6f;
        float zt = Ui.clamp(autoZoom(kmh) + userZoom, 4f, 18.4f);
        if (!nav.hasFix && !st.live) zt = Ui.clamp(13.5f + userZoom, 4f, 18.4f);
        float bt = northUp ? 0f : st.bearing;
        float pt = northUp ? 0.5f : 0.64f;
        if (first) { zoom = zt; bearing = bt; puckY = pt; first = false; }
        zoom += (zt - zoom) * Ui.follow(dt, 0.9f);
        bearing = Ui.norm360(bearing + Ui.angleDiff(bt, bearing) * Ui.follow(dt, 0.2f));
        puckY += (pt - puckY) * Ui.follow(dt, 0.3f);
        animating = st.speed > 0.2f || Math.abs(zt - zoom) > 0.003f || Math.abs(Ui.angleDiff(bt, bearing)) > 0.05f
            || Math.abs(pt - puckY) > 0.001f || (nav.hasFix && now - nav.fixNanos < 1_500_000_000L) || userZoom != 0;

        c.drawColor(light ? LIGHT_BG : DARK_BG);

        final float tilePx = (Cfg.mapText(getContext()) == 1 ? 420f : 340f) * s;   // 256 px tiles, enlarged for a car screen
        int z = Math.max(3, Math.min(18, Math.round(zoom)));
        double n = Math.pow(2, z);
        double X = (st.lon + 180.0) / 360.0 * n * 256.0;
        double latR = Math.toRadians(Ui.clamp((float) st.lat, -85f, 85f));
        double Y = (1 - Math.log(Math.tan(latR) + 1 / Math.cos(latR)) / Math.PI) / 2 * n * 256.0;
        float f = tilePx / 256f * (float) Math.pow(2, zoom - z);
        float px = w / 2f, py = h * puckY;

        // Tile range covering the rotated view.
        double rad = Math.toRadians(bearing), cs = Math.cos(rad), sn = Math.sin(rad);
        double minU = Double.MAX_VALUE, maxU = -Double.MAX_VALUE, minV = Double.MAX_VALUE, maxV = -Double.MAX_VALUE;
        float[] cx = {-px, w - px, -px, w - px}, cy = {-py, -py, h - py, h - py};
        for (int i = 0; i < 4; i++) {
            double u = (cx[i] * cs - cy[i] * sn) / f, v = (cx[i] * sn + cy[i] * cs) / f;
            minU = Math.min(minU, u); maxU = Math.max(maxU, u); minV = Math.min(minV, v); maxV = Math.max(maxV, v);
        }
        int tx0 = (int) Math.floor((X + minU) / 256), tx1 = (int) Math.floor((X + maxU) / 256);
        int ty0 = (int) Math.floor((Y + minV) / 256), ty1 = (int) Math.floor((Y + maxV) / 256);
        int max = (int) n;

        c.save();
        c.translate(px, py);
        c.rotate(-bearing);
        c.scale(f, f);
        for (int ty = ty0; ty <= ty1; ty++) {
            if (ty < 0 || ty >= max) continue;
            for (int tx = tx0; tx <= tx1; tx++) {
                int wx = ((tx % max) + max) % max;
                float dx = (float) (tx * 256.0 - X), dy = (float) (ty * 256.0 - Y);
                float ddx = (dx + 128) / 256f, ddy = (dy + 128) / 256f;
                int pri = (int) (ddx * ddx + ddy * ddy);
                dst.set(dx - 0.35f, dy - 0.35f, dx + 256.35f, dy + 256.35f);
                Bitmap b = tiles.get(style, z, wx, ty, pri);
                if (b != null) c.drawBitmap(b, null, dst, tilePaint);
                else if (!fallback(c, z, wx, ty, dx, dy) && z > 3 && tiles.failed(style, z, wx, ty)) {
                    tiles.get(style, z - 1, wx >> 1, ty >> 1, pri + 20);   // show the coarser tile meanwhile
                }
            }
        }
        c.restore();

        // Accuracy halo and position puck.
        double metersPerUnit = 40075016.686 * Math.cos(latR) / (256 * n);
        float pxPerMeter = (float) (f / metersPerUnit);
        if (st.live && st.accuracy > 15) {
            float r = Math.min(st.accuracy * pxPerMeter, Math.max(w, h));
            if (r > 22 * s) { c.drawCircle(px, py, r, halo); haloEdge.setStrokeWidth(1.2f * s); c.drawCircle(px, py, r, haloEdge); }
        }
        drawPuck(c, px, py, Ui.angleDiff(st.bearing, bearing), st.live);

        // Controls: compass, zoom.
        float bs = 46 * s, m = 14 * s;
        Paint bg = light ? btnLight : btn;
        int fg = light ? 0xFF1C1C1E : Ui.WHITE;
        compassR.set(w - m - bs, m, w - m, m + bs);
        Paint edgeP = light ? btnEdge : btnEdgeDark;
        edgeP.setStrokeWidth(Math.max(1, s));
        float sh = 2 * s;
        c.drawOval(compassR.left - sh / 2, compassR.top + sh / 2, compassR.right + sh / 2, compassR.bottom + sh * 1.5f, btnShadow);
        c.drawOval(compassR, bg);
        c.drawOval(compassR, edgeP);
        c.save();
        c.rotate(-bearing, compassR.centerX(), compassR.centerY());
        red.setColor(Ui.RED);
        Glyph.center(c, Glyph.NEEDLE_N, compassR.centerX(), compassR.centerY(), bs * 0.62f, red);
        glyph.setColor(light ? 0xFF8E8E93 : 0xFFAEAEB2);
        Glyph.center(c, Glyph.NEEDLE_S, compassR.centerX(), compassR.centerY(), bs * 0.62f, glyph);
        c.restore();
        if (northUp) {
            ring.setStrokeWidth(2.5f * s);
            c.drawOval(compassR.left + 1.5f * s, compassR.top + 1.5f * s, compassR.right - 1.5f * s, compassR.bottom - 1.5f * s, ring);
        }
        plusR.set(w - m - bs, compassR.bottom + 10 * s, w - m, compassR.bottom + 10 * s + bs);
        minusR.set(w - m - bs, plusR.bottom, w - m, plusR.bottom + bs);
        tmp.set(plusR.left, plusR.top, minusR.right, minusR.bottom);
        c.drawRoundRect(tmp.left - sh / 2, tmp.top + sh / 2, tmp.right + sh / 2, tmp.bottom + sh * 1.5f, bs / 2, bs / 2, btnShadow);
        c.drawRoundRect(tmp, bs / 2, bs / 2, bg);
        c.drawRoundRect(tmp, bs / 2, bs / 2, edgeP);
        divider.setColor(light ? 0x22000000 : 0x33FFFFFF);
        c.drawRect(plusR.left + 10 * s, plusR.bottom - 0.6f * s, plusR.right - 10 * s, plusR.bottom + 0.6f * s, divider);
        glyph.setColor(fg);
        Glyph.center(c, Glyph.PLUS, plusR.centerX(), plusR.centerY(), bs * 0.46f, glyph);
        Glyph.center(c, Glyph.MINUS, minusR.centerX(), minusR.centerY(), bs * 0.46f, glyph);

        // Status chip.
        chip = status(st);
        chipR.setEmpty();
        if (chip != null) {
            float tw = chipText.measureText(chip);
            float ch = 36 * s;
            chipR.set(m, m, m + tw + 30 * s, m + ch);
            c.drawRoundRect(chipR, ch / 2, ch / 2, btn);
            c.drawRoundRect(chipR, ch / 2, ch / 2, btnEdgeDark);
            chipText.setColor(Ui.WHITE);
            c.drawText(chip, chipR.left + 15 * s, Ui.centerBaseline(chipText, chipR.centerY()), chipText);
        }

        // Current road.
        String road = nav.road;
        if (road != null && nav.hasFix && st.live) {
            String t = Ui.fit(road, roadText, w * 0.7f);
            float tw = roadText.measureText(t);
            float rh = 40 * s;
            tmp.set(w / 2f - tw / 2f - 18 * s, h - m - rh - 8 * s, w / 2f + tw / 2f + 18 * s, h - m - 8 * s);
            c.drawRoundRect(tmp.left - sh / 2, tmp.top + sh / 2, tmp.right + sh / 2, tmp.bottom + sh * 1.5f, rh / 2, rh / 2, btnShadow);
            c.drawRoundRect(tmp, rh / 2, rh / 2, light ? btnLight : btn);
            c.drawRoundRect(tmp, rh / 2, rh / 2, edgeP);
            roadText.setColor(fg);
            c.drawText(t, w / 2f - tw / 2f, Ui.centerBaseline(roadText, tmp.centerY()), roadText);
        }

        // Attribution (required by the map data licence).
        attrText.setColor(light ? 0x99000000 : 0x8CFFFFFF);
        String a = "© OpenStreetMap contributors";
        c.drawText(a, w - attrText.measureText(a) - 10 * s, h - 8 * s, attrText);

        c.drawRoundRect(0.5f, 0.5f, w - 0.5f, h - 0.5f, radius, radius, edge);
    }

    private String status(Nav.State st) {
        if (!nav.permitted()) return "Tap to allow location";
        if (!nav.hasGpsHardware()) return "No GPS on this unit";
        if (!nav.gpsOn()) return "GPS is switched off";
        if (!st.live) {
            int n = nav.satsUsed > 0 ? nav.satsUsed : nav.satsSeen;
            return n > 0 ? "Finding GPS · " + n + " satellites" : "Finding GPS…";
        }
        if (tiles.offline() && !tiles.everLoaded) return "Offline · map needs internet once";
        if (tiles.offline()) return "Offline · saved map";
        return null;
    }

    /** Draws parent tiles (or child tiles) in place of one that has not arrived yet. */
    private boolean fallback(Canvas c, int z, int x, int y, float dx, float dy) {
        for (int up = 1; up <= 5 && z - up >= 0; up++) {
            Bitmap p = tiles.peek(style, z - up, x >> up, y >> up);
            if (p != null) {
                int div = 1 << up, sub = p.getWidth() / div;
                int ox = (x - ((x >> up) << up)) * sub, oy = (y - ((y >> up) << up)) * sub;
                src.set(ox, oy, ox + sub, oy + sub);
                dst.set(dx - 0.35f, dy - 0.35f, dx + 256.35f, dy + 256.35f);
                c.drawBitmap(p, src, dst, tilePaint);
                return true;
            }
        }
        boolean any = false;
        if (z + 1 <= 19) {
            for (int j = 0; j < 2; j++)
                for (int i = 0; i < 2; i++) {
                    Bitmap ch = tiles.peek(style, z + 1, x * 2 + i, y * 2 + j);
                    if (ch == null) continue;
                    dst.set(dx + i * 128 - 0.35f, dy + j * 128 - 0.35f, dx + i * 128 + 128.35f, dy + j * 128 + 128.35f);
                    c.drawBitmap(ch, null, dst, tilePaint);
                    any = true;
                }
        }
        return any;
    }

    private void drawPuck(Canvas c, float x, float y, float rot, boolean live) {
        float s = Ui.s, r = 19 * s;
        if (puckShadow == null || puckShadowR != r) {
            puckShadowR = r;
            puckShadow = new RadialGradient(0, 0, r * 1.7f, new int[]{0x66000000, 0x00000000}, new float[]{0.55f, 1f}, Shader.TileMode.CLAMP);
            shadow.setShader(puckShadow);
        }
        c.save();
        c.translate(x, y + 2 * s);
        c.drawCircle(0, 0, r * 1.7f, shadow);
        c.restore();
        c.drawCircle(x, y, r, puckWhite);
        puckBlue.setColor(live ? Ui.BLUE : 0xFF8E8E93);
        c.save();
        c.rotate(rot, x, y);
        Glyph.center(c, Glyph.ARROW, x, y - 0.5f * s, r * 1.45f, puckBlue);
        c.restore();
    }

    // ---- Touch -----------------------------------------------------------------------------------

    private float downX, downY;
    private long downAt;
    private boolean tapCandidate;

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX(); downY = e.getY(); downAt = SystemClock.uptimeMillis(); tapCandidate = true;
                return true;
            case MotionEvent.ACTION_MOVE:
                if (Math.hypot(e.getX() - downX, e.getY() - downY) > ViewConfiguration.get(getContext()).getScaledTouchSlop() * 1.5f) tapCandidate = false;
                return true;
            case MotionEvent.ACTION_UP:
                if (tapCandidate && SystemClock.uptimeMillis() - downAt < 800) tap(e.getX(), e.getY());
                tapCandidate = false;
                return true;
            case MotionEvent.ACTION_CANCEL:
                tapCandidate = false;
                return true;
        }
        return super.onTouchEvent(e);
    }

    private boolean hit(RectF r, float x, float y) {
        float slop = 8 * Ui.s;
        return !r.isEmpty() && x >= r.left - slop && x <= r.right + slop && y >= r.top - slop && y <= r.bottom + slop;
    }

    private void tap(float x, float y) {
        if (hit(compassR, x, y)) {
            northUp = !northUp;
            Cfg.put(getContext(), "northUp", northUp);
        } else if (hit(plusR, x, y)) {
            userZoom = Math.min(userZoom + 0.75f, 3f); userZoomAt = SystemClock.uptimeMillis();
        } else if (hit(minusR, x, y)) {
            userZoom = Math.max(userZoom - 0.75f, -5f); userZoomAt = SystemClock.uptimeMillis();
        } else if (hit(chipR, x, y) && !nav.permitted()) {
            if (getContext() instanceof Launcher) ((Launcher) getContext()).askLocation(true);
        } else if (hit(chipR, x, y) && nav.hasGpsHardware() && !nav.gpsOn()) {
            if (getContext() instanceof Launcher) ((Launcher) getContext()).openLocationSettings();
        } else {
            if (getContext() instanceof Launcher) ((Launcher) getContext()).openNav();
            return;
        }
        animating = true;
        dirty = true;
        invalidate();
    }
}
