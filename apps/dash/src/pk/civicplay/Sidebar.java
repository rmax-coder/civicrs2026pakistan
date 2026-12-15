package pk.civicplay;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiManager;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.format.DateFormat;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/**
 * The dock along the driver's side: clock and signal at the top, recently used apps, and the button
 * that switches between the Dashboard and the app pages.
 */
final class Sidebar extends View implements Apps.Listener {
    private final Apps apps;
    private final TextPaint clock;
    private final Paint bg = Ui.fill(Ui.SIDEBAR), line = Ui.fill(0x14FFFFFF), press = Ui.fill(0x40FFFFFF),
        glyph = Ui.fill(Ui.WHITE), btnBg = Ui.fill(0x1FFFFFFF), dot = Ui.fill(Ui.WHITE);
    private final TextPaint net = Ui.text(Ui.bold, 12, Ui.WHITE);
    private final List<Apps.Entry> shown = new ArrayList<>();
    private final List<RectF> slots = new ArrayList<>();
    private final RectF toggle = new RectF(), clockR = new RectF();
    boolean vertical = true;      // false: a bar along the bottom (portrait screens)
    boolean onDashboard = true;
    boolean edgeOnLeft;           // the hairline faces the content
    private int pressed = -2;     // -1 toggle, -3 clock, >= 0 slot
    private int wifiLevel = -1;   // -1 no Wi-Fi
    private String cell;          // "LTE" etc. when on mobile data
    private long netAt;
    String nowPlayingPkg;

    Sidebar(Context c) {
        super(c);
        apps = Apps.get(c);
        clock = Ui.text(Ui.semibold, 28, Ui.WHITE);
        clock.setFontFeatureSettings("tnum");
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); apps.addListener(this); }
    @Override protected void onDetachedFromWindow() { apps.removeListener(this); super.onDetachedFromWindow(); }
    private boolean recentsDirty = true;
    private int recentsFor = -1;

    @Override public void onAppsChanged() { recentsDirty = true; invalidate(); }
    @Override public void onIconsChanged() { recentsDirty = true; invalidate(); }

    void setDashboard(boolean d) {
        if (d != onDashboard) { onDashboard = d; invalidate(); }
    }

    private int slotCount() {
        float s = Ui.s;
        if (!Cfg.dockApps(getContext())) return 0;
        if (vertical) {
            float avail = getHeight() - 112 * s - 104 * s;
            int n = (int) (avail / (iconSize() + 18 * s));
            return Math.max(0, Math.min(4, n));
        }
        float avail = getWidth() - 200 * s - 100 * s;
        return Math.max(0, Math.min(6, (int) (avail / (iconSize() + 22 * s))));
    }

    private float iconSize() {
        float s = Ui.s;
        return vertical ? Math.min(getWidth() - 30 * s, 72 * s) : Math.min(getHeight() - 26 * s, 72 * s);
    }

    private void refreshNetwork() {
        long now = SystemClock.uptimeMillis();
        if (now - netAt < 5000 && netAt != 0) return;
        netAt = now;
        wifiLevel = -1; cell = null;
        try {
            ConnectivityManager cm = (ConnectivityManager) getContext().getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm.getActiveNetwork();
            NetworkCapabilities caps = n == null ? null : cm.getNetworkCapabilities(n);
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                WifiManager wm = (WifiManager) getContext().getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                int rssi = wm.getConnectionInfo().getRssi();
                wifiLevel = Math.max(1, WifiManager.calculateSignalLevel(rssi, 4));
            } else if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                cell = "4G";
            }
        } catch (Throwable ignored) { }
    }

    String timeText() {
        Calendar cal = Calendar.getInstance();
        int mode = Cfg.clock(getContext());
        boolean h24 = mode == 2 || (mode == 0 && DateFormat.is24HourFormat(getContext()));
        int hr = cal.get(h24 ? Calendar.HOUR_OF_DAY : Calendar.HOUR);
        if (!h24 && hr == 0) hr = 12;
        int min = cal.get(Calendar.MINUTE);
        return (h24 && hr < 10 ? "0" : "") + hr + ":" + (min < 10 ? "0" : "") + min;
    }

    @Override protected void onDraw(Canvas c) {
        try { render(c); } catch (Throwable t) { android.util.Log.e(Ui.TAG, "sidebar", t); }
    }

    private void render(Canvas c) {
        final float s = Ui.s;
        int w = getWidth(), h = getHeight();
        c.drawRect(0, 0, w, h, bg);
        if (vertical) {
            if (edgeOnLeft) c.drawRect(0, 0, Math.max(1, s), h, line); else c.drawRect(w - Math.max(1, s), 0, w, h, line);
        } else {
            c.drawRect(0, 0, w, Math.max(1, s), line);
        }
        refreshNetwork();

        // Clock and status.
        String t = timeText();
        clock.setTextSize((vertical ? 28 : 26) * s);
        float cx = vertical ? w / 2f : 70 * s, cy = vertical ? 38 * s : h / 2f - 10 * s;
        Ui.drawCentered(c, t, cx, cy, clock, vertical ? w - 12 * s : 130 * s);
        clockR.set(cx - 50 * s, cy - 26 * s, cx + 50 * s, cy + 40 * s);
        float sy = cy + 32 * s;
        float gs = 17 * s;
        Nav nav = Nav.get(getContext());
        boolean fix = nav.hasFix && SystemClock.elapsedRealtimeNanos() - nav.lastGpsNanos < 4_000_000_000L;
        if (wifiLevel >= 0 || cell != null) {
            float gx = cx - gs * 0.75f;
            if (wifiLevel >= 0) Glyph.wifi(c, gx, sy, gs, wifiLevel, Ui.WHITE, 0x59FFFFFF);
            else { net.setTextSize(12.5f * s); Ui.drawCentered(c, cell, gx, sy, net, 0); }
            glyph.setColor(fix ? Ui.WHITE : 0x59FFFFFF);
            Glyph.center(c, Glyph.LOCATION, cx + gs * 0.75f, sy, gs * 0.82f, glyph);
        } else {
            glyph.setColor(fix ? Ui.WHITE : 0x59FFFFFF);
            Glyph.center(c, Glyph.LOCATION, cx, sy, gs * 0.82f, glyph);
        }

        // Recent apps.
        int n = slotCount();
        if (recentsDirty || n != recentsFor) {
            recentsDirty = false;
            recentsFor = n;
            shown.clear();
            shown.addAll(apps.recents(n));
        }
        while (slots.size() < shown.size()) slots.add(new RectF());
        float is = iconSize();
        for (int i = 0; i < shown.size(); i++) {
            RectF r = slots.get(i);
            if (vertical) {
                float top = 108 * s + i * (is + 18 * s);
                r.set(w / 2f - is / 2f, top, w / 2f + is / 2f, top + is);
            } else {
                float left = 180 * s + i * (is + 22 * s);
                r.set(left, h / 2f - is / 2f, left + is, h / 2f + is / 2f);
            }
            Apps.Entry e = shown.get(i);
            Bitmap b = apps.icon(e, Math.round(is));
            if (b != null) c.drawBitmap(b, r.left, r.top, null);
            else c.drawPath(Ui.squircle(r.left, r.top, is), btnBg);
            if (pressed == i) c.drawPath(Ui.squircle(r.left, r.top, is), press);
            if (nowPlayingPkg != null && nowPlayingPkg.equals(e.pkg)) {
                float d = 3.2f * s;
                if (vertical) c.drawCircle(edgeOnLeft ? r.right + 8 * s : r.left - 8 * s, r.centerY(), d, dot);
                else c.drawCircle(r.centerX(), r.bottom + 7 * s, d, dot);
            }
        }

        // Dashboard / Home toggle.
        float bs = 62 * s;
        if (vertical) toggle.set(w / 2f - bs / 2f, h - 22 * s - bs, w / 2f + bs / 2f, h - 22 * s);
        else toggle.set(w - 24 * s - bs, h / 2f - bs / 2f, w - 24 * s, h / 2f + bs / 2f);
        if (pressed == -1) c.drawRoundRect(toggle, 16 * s, 16 * s, press);
        glyph.setColor(Ui.WHITE);
        Glyph.center(c, onDashboard ? Glyph.GRID : Glyph.DASH, toggle.centerX(), toggle.centerY(), 34 * s, glyph);
    }

    // ---- Touch -----------------------------------------------------------------------------------

    private float downX, downY;
    private long downAt;
    private final Runnable longPress = new Runnable() {
        @Override public void run() {
            if (pressed == -3 && getContext() instanceof Launcher) {
                pressed = -2; invalidate();
                ((Launcher) getContext()).openSettings();
            }
        }
    };

    private int hit(float x, float y) {
        float slop = 10 * Ui.s;
        if (x >= toggle.left - slop && x <= toggle.right + slop && y >= toggle.top - slop && y <= toggle.bottom + slop) return -1;
        for (int i = 0; i < shown.size() && i < slots.size(); i++) {
            RectF r = slots.get(i);
            if (x >= r.left - slop && x <= r.right + slop && y >= r.top - slop && y <= r.bottom + slop) return i;
        }
        if (clockR.contains(x, y)) return -3;
        return -2;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX(); downY = e.getY(); downAt = SystemClock.uptimeMillis();
                pressed = hit(downX, downY);
                if (pressed == -3) postDelayed(longPress, 700);
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (Math.hypot(e.getX() - downX, e.getY() - downY) > ViewConfiguration.get(getContext()).getScaledTouchSlop() * 2) {
                    if (pressed != -2) { pressed = -2; removeCallbacks(longPress); invalidate(); }
                }
                return true;
            case MotionEvent.ACTION_UP:
                removeCallbacks(longPress);
                int p = pressed;
                pressed = -2;
                invalidate();
                if (!(getContext() instanceof Launcher)) return true;
                Launcher l = (Launcher) getContext();
                if (p == -1) l.toggleDashboard();
                else if (p >= 0 && p < shown.size()) l.launch(shown.get(p), this, slots.get(p));
                return true;
            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(longPress);
                pressed = -2;
                invalidate();
                return true;
        }
        return super.onTouchEvent(e);
    }
}
