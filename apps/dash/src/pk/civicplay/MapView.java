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

import java.util.Calendar;

/**
 * The live map: follows the car every frame, heading-up (or north-up), drawn from raster tiles with
 * no map library.
 *
 * Smoothness, in order of what matters most:
 *  - Each frame shows where the car is at the moment that frame reaches the screen: Nav predicts the
 *    position from the last GPS fix for the frame's vsync time plus the display pipeline's delay.
 *  - The zoom is a ground scale (metres per pixel) that changes smoothly with speed. The tile level
 *    under it only changes at wide, hysteresis-protected boundaries, so normal driving never reloads
 *    tiles; between boundaries the same tiles are simply scaled.
 *  - Tiles around the view, and at the neighbouring level when a boundary is near, are fetched before
 *    they are needed; missing tiles are drawn from a coarser or finer level meanwhile.
 *  - Tiles are uploaded to the GPU as soon as they are decoded, with mipmaps for clean scaling.
 *  - Nothing is allocated per frame.
 */
final class MapView extends View implements Ticker.Tick, Tiles.Listener, Nav.Listener {
    static final int DARK_BG = 0xFF1A1D22, LIGHT_BG = 0xFFF2EFE9;
    /** A tile level is kept while one tile pixel covers this many screen pixels. */
    static final float LEVEL_MIN = 0.9f, LEVEL_MAX = 2.0f;

    private final Nav nav;
    private final Tiles tiles;
    private final Nav.State st = new Nav.State();

    private float logScale = Float.NaN;   // log2 of metres per screen pixel, smoothed
    private int level = -1;
    private float bearing, puckY = 0.64f;
    private float userZoom;               // + = closer, in powers of two
    private long userZoomAt;
    private boolean northUp, dirty = true, animating, running, logged;
    private long lastFrame;
    private int style = Tiles.DARK;
    private long styleCheckedAt;
    private boolean largeText;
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
    private final float[] cornerX = new float[4], cornerY = new float[4];
    private String chip;
    // Cached text, so frames allocate nothing.
    private String roadSrc, roadFit;
    private float roadFitW = -1;
    private int chipSats = -1;
    private String chipSatsText;
    private static final String ATTRIBUTION = "© OpenStreetMap contributors";
    private String attribution() { return VectorMap.active() ? VectorMap.ATTRIBUTION : ATTRIBUTION; }

    MapView(Context c) {
        super(c);
        nav = Nav.get(c);
        tiles = Tiles.get(c);
        northUp = Cfg.northUp(c);
        setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius); }
        });
        setClipToOutline(true);
        restyle();
    }

    void restyle() {
        float s = Ui.s;
        radius = 26 * s;
        chipText = Ui.text(Ui.semibold, 15 * s, Ui.WHITE);
        roadText = Ui.text(Ui.bold, 19 * s, Ui.WHITE);
        attrText = Ui.text(Ui.medium, 10 * s, 0x99FFFFFF);
        edge.setStrokeWidth(Math.max(1, 1.2f * s));
        northUp = Cfg.northUp(getContext());
        largeText = Cfg.mapText(getContext()) == 1;
        styleCheckedAt = 0;
        roadFitW = -1;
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

    private long seenGuide, seenRoute;
    private boolean seenGuideActive;

    @Override public void tick(long frameNanos) {
        if (NavGuide.updatedAt != seenGuide || NavGuide.active != seenGuideActive) {   // next turn changed
            seenGuide = NavGuide.updatedAt; seenGuideActive = NavGuide.active; dirty = true;
        }
        if (Route.updatedAt != seenRoute) { seenRoute = Route.updatedAt; dirty = true; }   // route line changed
        if (dirty || animating) { dirty = false; invalidate(); }
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) { invalidateOutline(); }

    // ---- Map style: dark from 4 PM until sunrise -------------------------------------------------

    /**
     * The map style for now. Setting 0 (the default): dark from 4 PM, and in the early morning until
     * the sun is up. 1: always dark. 2: always light. 3: dark from sunset to sunrise.
     */
    static int styleNow(Context c, double lat, double lon) {
        int pref = Cfg.mapStyle(c);
        if (pref == 1) return Tiles.DARK;
        if (pref == 2) return Tiles.LIGHT;
        boolean sunDown = Ticker.isNight(lat, lon);
        if (pref == 3) return sunDown ? Tiles.DARK : Tiles.LIGHT;
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        return hour >= 16 || sunDown ? Tiles.DARK : Tiles.LIGHT;
    }

    // ---- Zoom ------------------------------------------------------------------------------------

    /**
     * Ground scale in metres per pixel of a 720-pixel-high screen: close in town so the road you are on
     * is easy to read, wider at motorway speed so you see further ahead.
     */
    static float groundScale(float kmh) {
        final float[] k = {0, 30, 60, 90, 120, 150};
        final float[] m = {0.78f, 0.88f, 1.06f, 1.38f, 1.72f, 2.0f};
        if (kmh <= k[0]) return m[0];
        for (int i = 1; i < k.length; i++) {
            if (kmh <= k[i]) return m[i - 1] + (m[i] - m[i - 1]) * (kmh - k[i - 1]) / (k[i] - k[i - 1]);
        }
        return m[m.length - 1];
    }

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

    private void render(Canvas c) {
        final float s = Ui.s;
        final int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        long now = Ticker.renderTime();
        float dt = lastFrame == 0 ? 0.016f : Ui.clamp((now - lastFrame) / 1e9f, 0.001f, 0.1f);
        lastFrame = now;
        nav.predict(now, st);

        long nowMs = SystemClock.uptimeMillis();
        if (styleCheckedAt == 0 || nowMs - styleCheckedAt > 10000) {
            styleCheckedAt = nowMs;
            style = styleNow(getContext(), st.lat, st.lon);
        }
        boolean light = style == Tiles.LIGHT;

        // Zoom: ground scale from speed (smoothed in log space), the +/- offset fading back after 30 s.
        if (userZoom != 0 && nowMs - userZoomAt > 30000) {
            userZoom *= 1 - Ui.follow(dt, 1.2f);
            if (Math.abs(userZoom) < 0.01f) userZoom = 0;
        }
        double latR = Math.toRadians(Ui.clamp((float) st.lat, -85f, 85f));
        float kmh = st.speed * 3.6f;
        float metres = groundScale(kmh) / s * (largeText ? 0.8f : 1f);
        if (!nav.hasFix && !st.live) metres = 12f / s;            // no position yet: show the city
        float target = (float) (Math.log(metres) / Math.log(2)) - userZoom;
        float bt = northUp ? 0f : st.bearing;
        float pt = northUp ? 0.5f : 0.64f;
        if (Float.isNaN(logScale)) { logScale = target; bearing = bt; puckY = pt; }
        logScale += (target - logScale) * Ui.follow(dt, 0.9f);
        bearing = Ui.norm360(bearing + Ui.angleDiff(bt, bearing) * Ui.follow(dt, 0.2f));
        puckY += (pt - puckY) * Ui.follow(dt, 0.3f);
        animating = st.speed > 0.2f || Math.abs(target - logScale) > 0.002f || Math.abs(Ui.angleDiff(bt, bearing)) > 0.05f
            || Math.abs(pt - puckY) > 0.001f || (nav.hasFix && now - nav.fixNanos < 1_500_000_000L) || userZoom != 0;

        // Tile level: keep it while a tile pixel covers LEVEL_MIN..LEVEL_MAX screen pixels.
        double screenMetres = Math.pow(2, logScale);
        double m0 = 40075016.686 * Math.cos(latR) / 256.0;      // metres per tile pixel at level 0
        if (level < 0) level = (int) Math.round(Math.log(m0 / (screenMetres * 1.3)) / Math.log(2));
        level = Math.max(3, Math.min(18, level));
        for (int guard = 0; guard < 20; guard++) {
            double fl = m0 / Math.pow(2, level) / screenMetres;
            if (fl < LEVEL_MIN && level > 3) level--;
            else if (fl > LEVEL_MAX && level < 18) level++;
            else break;
        }
        final int z = level;
        final double n = Math.pow(2, z);
        final float f = (float) (m0 / n / screenMetres);        // screen pixels per tile pixel

        c.drawColor(light ? LIGHT_BG : DARK_BG);

        double X = (st.lon + 180.0) / 360.0 * n * 256.0;
        double Y = (1 - Math.log(Math.tan(latR) + 1 / Math.cos(latR)) / Math.PI) / 2 * n * 256.0;
        float px = w / 2f, py = h * puckY;

        // Tile range covering the rotated view.
        double rad = Math.toRadians(bearing), cs = Math.cos(rad), sn = Math.sin(rad);
        cornerX[0] = -px; cornerX[1] = w - px; cornerX[2] = -px; cornerX[3] = w - px;
        cornerY[0] = -py; cornerY[1] = -py; cornerY[2] = h - py; cornerY[3] = h - py;
        double minU = Double.MAX_VALUE, maxU = -Double.MAX_VALUE, minV = Double.MAX_VALUE, maxV = -Double.MAX_VALUE;
        for (int i = 0; i < 4; i++) {
            double u = (cornerX[i] * cs - cornerY[i] * sn) / f, v = (cornerX[i] * sn + cornerY[i] * cs) / f;
            minU = Math.min(minU, u); maxU = Math.max(maxU, u); minV = Math.min(minV, v); maxV = Math.max(maxV, v);
        }
        int tx0 = (int) Math.floor((X + minU) / 256), tx1 = (int) Math.floor((X + maxU) / 256);
        int ty0 = (int) Math.floor((Y + minV) / 256), ty1 = (int) Math.floor((Y + maxV) / 256);
        int max = (int) n;

        c.save();
        c.translate(px, py);
        c.rotate(-bearing);
        c.scale(f, f);
        boolean fading = false;
        for (int ty = ty0; ty <= ty1; ty++) {
            if (ty < 0 || ty >= max) continue;
            for (int tx = tx0; tx <= tx1; tx++) {
                int wx = ((tx % max) + max) % max;
                float dx = (float) (tx * 256.0 - X), dy = (float) (ty * 256.0 - Y);
                float ddx = (dx + 128) / 256f, ddy = (dy + 128) / 256f;
                int pri = (int) (ddx * ddx + ddy * ddy);
                dst.set(dx - 0.35f, dy - 0.35f, dx + 256.35f, dy + 256.35f);
                Bitmap b = tiles.get(style, z, wx, ty, pri);
                if (b == null) b = tiles.peek(1 - style, z, wx, ty);     // day/night switch: old style until ready
                float in = b == null ? 1f : tiles.fade(style, z, wx, ty);
                if (b != null && in < 1f) {
                    // Just arrived: fade it in over the coarser tile (or the background).
                    fading = true;
                    fallback(c, z, wx, ty, dx, dy);
                    dst.set(dx - 0.35f, dy - 0.35f, dx + 256.35f, dy + 256.35f);
                    tilePaint.setAlpha(Math.round(255 * in * in * (3 - 2 * in)));
                    c.drawBitmap(b, null, dst, tilePaint);
                    tilePaint.setAlpha(255);
                } else if (b != null) c.drawBitmap(b, null, dst, tilePaint);
                else if (!fallback(c, z, wx, ty, dx, dy) && z > 3 && tiles.failed(style, z, wx, ty)) {
                    tiles.get(style, z - 1, wx >> 1, ty >> 1, pri + 20);   // show the coarser tile meanwhile
                }
            }
        }
        drawRoute(c, X, Y, n * 256.0, f);
        c.restore();
        if (fading) animating = true;
        prefetch(z, max, tx0, tx1, ty0, ty1, f);

        // Accuracy halo and position puck.
        float pxPerMeter = (float) (1 / screenMetres);
        if (st.live && st.accuracy > 15) {
            float r = Math.min(st.accuracy * pxPerMeter, Math.max(w, h));
            if (r > 22 * s) { c.drawCircle(px, py, r, halo); haloEdge.setStrokeWidth(1.2f * s); c.drawCircle(px, py, r, haloEdge); }
        }
        drawPuck(c, px, py, Ui.angleDiff(st.bearing, bearing), st.live);

        // Controls: compass, zoom.
        float bs = 46 * s, m = 16 * s;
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

        // Top left: a status chip when something is wrong, then the road you are on.
        float top = m;
        chip = status(st);
        chipR.setEmpty();
        if (chip != null) {
            float tw = chipText.measureText(chip);
            float ch = 36 * s;
            chipR.set(m, top, m + tw + 30 * s, top + ch);
            c.drawRoundRect(chipR, ch / 2, ch / 2, btn);
            c.drawRoundRect(chipR, ch / 2, ch / 2, btnEdgeDark);
            chipText.setColor(Ui.WHITE);
            c.drawText(chip, chipR.left + 15 * s, Ui.centerBaseline(chipText, chipR.centerY()), chipText);
            top = chipR.bottom + 8 * s;
        }
        String road = nav.road;
        routeR.setEmpty();
        if (NavGuide.active) {
            drawTurn(c, m, top, w - 2 * m - bs - 16 * s, s, light);
        } else if (Route.active()) {
            drawRouteCard(c, m, top, w - 2 * m - bs - 16 * s, s);
        } else if (road != null && nav.hasFix && st.live) {
            float maxW = w - 2 * m - bs - 60 * s;
            if (!road.equals(roadSrc) || maxW != roadFitW) { roadSrc = road; roadFitW = maxW; roadFit = Ui.fit(road, roadText, maxW); }
            float tw = roadText.measureText(roadFit);
            float rh = 48 * s, r = 16 * s;
            tmp.set(m, top, m + tw + 36 * s, top + rh);
            c.drawRoundRect(tmp.left - sh / 2, tmp.top + sh / 2, tmp.right + sh / 2, tmp.bottom + sh * 1.5f, r, r, btnShadow);
            c.drawRoundRect(tmp, r, r, light ? btnLight : btn);
            c.drawRoundRect(tmp, r, r, edgeP);
            roadText.setColor(fg);
            c.drawText(roadFit, tmp.left + 18 * s, Ui.centerBaseline(roadText, tmp.centerY()), roadText);
        }

        // Attribution (required by the map data licence).
        attrText.setColor(light ? 0x99000000 : 0x8CFFFFFF);
        String attr = attribution();
        c.drawText(attr, w - attrText.measureText(attr) - 12 * s, h - 9 * s, attrText);

        c.drawRoundRect(0.5f, 0.5f, w - 0.5f, h - 0.5f, radius, radius, edge);
    }

    // ---- Route line ---------------------------------------------------------------------------------

    private final android.graphics.Path routePath = new android.graphics.Path();
    private final Paint routeLine = Ui.stroke(0xFF3B8BFF, 1), routeEdge = Ui.stroke(0xFF0B4FB3, 1);
    {
        for (Paint p : new Paint[]{routeLine, routeEdge}) { p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND); }
    }

    /** The route from the car onwards, in the tile drawing's coordinates (tile pixels around the car). */
    private void drawRoute(Canvas c, double X, double Y, double world, float f) {
        double[] rx = Route.mx, ry = Route.my;
        if (rx == null || ry == null || rx.length < 2) return;
        int from = Math.max(0, Math.min(Route.nearest, rx.length - 2));
        routePath.reset();
        for (int i = from; i < rx.length; i++) {
            float x = (float) (rx[i] * world - X), y = (float) (ry[i] * world - Y);
            if (i == from) routePath.moveTo(x, y); else routePath.lineTo(x, y);
        }
        float s = Ui.s;
        routeEdge.setStrokeWidth(13 * s / f);
        routeLine.setStrokeWidth(8.5f * s / f);
        c.drawPath(routePath, routeEdge);
        c.drawPath(routePath, routeLine);
    }

    // ---- Next turn while Google Maps navigates ----------------------------------------------------

    private final Paint turnBg = Ui.fill(0xF2106B3E), turnIcon = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private TextPaint turnDist, turnText, turnSub;
    private String turnSrcT, turnSrcX, turnSrcS, turnFitX, turnFitS;
    private float turnFitW = -1;
    private final RectF turnR = new RectF(), iconR = new RectF();

    /** A green card like the one in Google Maps: arrow, distance, then the instruction. */
    private void drawTurn(Canvas c, float x, float y, float maxW, float s, boolean light) {
        if (turnDist == null || turnDist.getTextSize() != 30 * s) {
            turnDist = Ui.text(Ui.bold, 30 * s, Ui.WHITE);
            turnText = Ui.text(Ui.semibold, 19 * s, Ui.WHITE);
            turnSub = Ui.text(Ui.medium, 14 * s, 0xD9FFFFFF);
            turnFitW = -1;
        }
        String t = NavGuide.title, x2 = NavGuide.text, sb = NavGuide.sub;
        float w = Math.min(maxW, 430 * s);
        float icon = 64 * s, pad = 16 * s, textX = x + pad + icon + 14 * s, textW = x + w - pad - textX;
        if (!eq(t, turnSrcT) || !eq(x2, turnSrcX) || !eq(sb, turnSrcS) || textW != turnFitW) {
            turnSrcT = t; turnSrcX = x2; turnSrcS = sb; turnFitW = textW;
            turnFitX = x2 == null ? null : Ui.fit(x2, turnText, textW);
            turnFitS = sb == null ? null : Ui.fit(sb, turnSub, textW);
        }
        float h = pad * 2 + Math.max(icon, 34 * s + (turnFitX != null ? 26 * s : 0) + (turnFitS != null ? 20 * s : 0));
        turnR.set(x, y, x + w, y + h);
        float r = 20 * s;
        c.drawRoundRect(turnR.left, turnR.top + 3 * s, turnR.right, turnR.bottom + 4 * s, r, r, btnShadow);
        c.drawRoundRect(turnR, r, r, turnBg);
        Bitmap a = NavGuide.arrow;
        if (turnIcon.getColorFilter() == null)   // Maps' arrow is dark: draw its shape in white
            turnIcon.setColorFilter(new android.graphics.PorterDuffColorFilter(Ui.WHITE, android.graphics.PorterDuff.Mode.SRC_IN));
        if (a != null && !a.isRecycled()) {
            iconR.set(x + pad, y + (h - icon) / 2, x + pad + icon, y + (h - icon) / 2 + icon);
            c.drawBitmap(a, null, iconR, turnIcon);
        }
        float ty = y + pad + 28 * s;
        if (t != null) { c.drawText(Ui.fit(t, turnDist, textW), textX, ty, turnDist); ty += 28 * s; }
        if (turnFitX != null) { c.drawText(turnFitX, textX, ty, turnText); ty += 22 * s; }
        if (turnFitS != null) c.drawText(turnFitS, textX, ty, turnSub);
    }

    private final RectF routeR = new RectF();
    private TextPaint routeBig, routeSmall;
    private long routeKey = -1;
    private String routeTop = "", routeSub = "";

    /** "Home · 5.2 km" and "12 min · tap to end", on blue. Tapping it ends the route. */
    private void drawRouteCard(Canvas c, float x, float y, float maxW, float s) {
        if (routeBig == null || routeBig.getTextSize() != 24 * s) {
            routeBig = Ui.text(Ui.bold, 24 * s, Ui.WHITE);
            routeSmall = Ui.text(Ui.medium, 15 * s, 0xE6FFFFFF);
        }
        double left = Route.metresLeft();
        int min = Route.minutesLeft();
        long key = Math.round(left / 100) * 10000 + min;
        if (key != routeKey) {
            routeKey = key;
            String dist = left < 0 ? "" : left >= 10000 ? Math.round(left / 1000) + " km" : String.format(java.util.Locale.US, "%.1f km", left / 1000);
            routeTop = (Route.destName == null ? "Route" : Route.destName) + (dist.isEmpty() ? "" : " · " + dist);
            routeSub = (min > 0 ? min + " min · " : "") + "tap to end";
        }
        float pad = 16 * s, w = Math.min(maxW, Math.max(routeBig.measureText(routeTop), routeSmall.measureText(routeSub)) + 2 * pad);
        float h = 74 * s, r = 20 * s;
        routeR.set(x, y, x + w, y + h);
        c.drawRoundRect(routeR.left, routeR.top + 3 * s, routeR.right, routeR.bottom + 4 * s, r, r, btnShadow);
        turnBg.setColor(0xF20A63D6);
        c.drawRoundRect(routeR, r, r, turnBg);
        turnBg.setColor(0xF2106B3E);
        c.drawText(Ui.fit(routeTop, routeBig, w - 2 * pad), x + pad, y + pad + 22 * s, routeBig);
        c.drawText(Ui.fit(routeSub, routeSmall, w - 2 * pad), x + pad, y + pad + 46 * s, routeSmall);
    }

    private static boolean eq(String a, String b) { return a == null ? b == null : a.equals(b); }

    /**
     * Asks for the ring of tiles just outside the view (the car will be there in a moment), and for the
     * neighbouring level when the zoom is close to switching to it. Visible tiles are always first.
     */
    private void prefetch(int z, int max, int tx0, int tx1, int ty0, int ty1, float f) {
        for (int ty = ty0 - 1; ty <= ty1 + 1; ty++) {
            if (ty < 0 || ty >= max) continue;
            for (int tx = tx0 - 1; tx <= tx1 + 1; tx++) {
                if (ty >= ty0 && ty <= ty1 && tx >= tx0 && tx <= tx1) continue;
                tiles.get(style, z, ((tx % max) + max) % max, ty, 40);
            }
        }
        if (f < LEVEL_MIN * 1.12f && z > 3) {                     // about to zoom out a level
            for (int ty = ty0 >> 1; ty <= ty1 >> 1; ty++)
                for (int tx = tx0 >> 1; tx <= tx1 >> 1; tx++) {
                    int m2 = max >> 1;
                    if (ty >= 0 && ty < m2) tiles.get(style, z - 1, ((tx % m2) + m2) % m2, ty, 60);
                }
        } else if (f > LEVEL_MAX / 1.12f && z < 18) {              // about to zoom in a level: the centre first
            int cx = (tx0 + tx1) / 2, cy = (ty0 + ty1) / 2, m2 = max << 1;
            for (int ty = cy * 2 - 1; ty <= cy * 2 + 2; ty++)
                for (int tx = cx * 2 - 1; tx <= cx * 2 + 2; tx++)
                    if (ty >= 0 && ty < m2) tiles.get(style, z + 1, ((tx % m2) + m2) % m2, ty, 60);
        }
    }

    private String status(Nav.State st) {
        if (!nav.permitted()) return "Tap to allow location";
        if (!nav.hasGpsHardware()) return "No GPS on this unit";
        if (!nav.gpsOn()) return "GPS is switched off";
        if (!st.live) {
            int n = nav.satsUsed > 0 ? nav.satsUsed : nav.satsSeen;
            if (n != chipSats) {
                chipSats = n;
                chipSatsText = n > 0 ? "Finding GPS · " + n + " satellites" : "Finding GPS…";
            }
            return chipSatsText;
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
            userZoom = Math.min(userZoom + 0.6f, 3f); userZoomAt = SystemClock.uptimeMillis();
        } else if (hit(minusR, x, y)) {
            userZoom = Math.max(userZoom - 0.6f, -5f); userZoomAt = SystemClock.uptimeMillis();
        } else if (hit(routeR, x, y)) {
            Route.clear();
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
