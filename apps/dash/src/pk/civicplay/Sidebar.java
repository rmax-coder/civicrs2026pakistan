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
 * The dock along the driver's side: clock and signal at the top, the Home, Work, Claude, YouTube and Netflix
 * shortcuts (and recent apps, if switched on), and the button that switches between the Dashboard
 * and the app pages.
 */
final class Sidebar extends View implements Apps.Listener {
    private final Apps apps;
    private final TextPaint clock;
    private final Paint bg = Ui.fill(Ui.SIDEBAR), line = Ui.fill(0x14FFFFFF), press = Ui.fill(0x40FFFFFF),
        glyph = Ui.fill(Ui.WHITE), btnBg = Ui.fill(0x1FFFFFFF), dot = Ui.fill(Ui.WHITE);
    private final TextPaint net = Ui.text(Ui.bold, 12, Ui.WHITE);
    /** One button in the dock. */
    static final class Item {
        static final int HOME = 0, WORK = 1, APP = 2, CLAUDE = 3, SETTINGS = 4, FUEL = 5;
        final int kind;
        final String label, pkg;
        Apps.Entry entry;   // the installed app, if any
        Item(int kind, String label, String pkg) { this.kind = kind; this.label = label; this.pkg = pkg; }
    }

    private final List<Item> shown = new ArrayList<>();
    private final java.util.HashMap<String, Bitmap> badges = new java.util.HashMap<>();
    private TextPaint itemLabel;
    private final List<RectF> slots = new ArrayList<>();
    private final RectF toggle = new RectF(), clockR = new RectF();
    boolean vertical = true;      // false: a bar along the bottom (portrait screens)
    boolean onDashboard = true;
    boolean edgeOnLeft;           // the hairline faces the content
    private int pressed = -2;     // -1 toggle, -3 clock, >= 0 slot
    private int clockTaps; private long clockTapAt;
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

    /** How many dock buttons fit. */
    private int slotCount() {
        float s = Ui.s;
        if (vertical) {
            float avail = getHeight() - 100 * s - 100 * s;
            return Math.max(0, Math.min(6, (int) (avail / pitch())));
        }
        float avail = getWidth() - 160 * s - 100 * s;
        return Math.max(0, Math.min(8, (int) (avail / pitch())));
    }

    private float iconSize() {
        float s = Ui.s;
        return vertical ? Math.min(getWidth() - 34 * s, 54 * s) : Math.min(getHeight() - 40 * s, 58 * s);
    }

    /** Space one button takes: icon, label and gap. */
    private float pitch() { return iconSize() + 30 * Ui.s; }

    private void rebuildItems(int n) {
        shown.clear();
        Item[] fixed = {new Item(Item.HOME, "Home", null), new Item(Item.WORK, "Work", null),
            new Item(Item.CLAUDE, "Claude", null),
            new Item(Item.APP, "YouTube", Cfg.YOUTUBE), new Item(Item.FUEL, "Fuel", null),
            new Item(Item.SETTINGS, "CivicPlay", null)};
        for (Item it : fixed) {
            if (shown.size() >= n) break;
            if (it.pkg != null) it.entry = apps.findPackage(it.pkg);
            if (it.kind == Item.SETTINGS) it.entry = apps.self();
            shown.add(it);
        }
        if (Cfg.dockApps(getContext())) {
            for (Apps.Entry e : apps.recents(n)) {
                if (shown.size() >= n) break;
                if (Cfg.YOUTUBE.equals(e.pkg) || Cfg.NETFLIX.equals(e.pkg)) continue;
                Item it = new Item(Item.APP, e.label, e.pkg);
                it.entry = e;
                shown.add(it);
            }
        }
    }

    /** Home and Work badges, and stand-ins for YouTube or Netflix if they are not installed. */
    private Bitmap badge(Item it, int size) {
        String key = it.kind + ":" + it.pkg + "@" + size;
        Bitmap b = badges.get(key);
        if (b != null) return b;
        int c1, c2, fg;
        android.graphics.Path g;
        if (it.kind == Item.HOME) { c1 = 0xFF5AB0FF; c2 = 0xFF0A63D6; g = Glyph.HOUSE; fg = Ui.WHITE; }
        else if (it.kind == Item.WORK) { c1 = 0xFFFFB648; c2 = 0xFFE07400; g = Glyph.BRIEFCASE; fg = Ui.WHITE; }
        else if (it.kind == Item.CLAUDE) { c1 = 0xFFE38A63; c2 = 0xFFB85432; g = Glyph.SPARK; fg = Ui.WHITE; }
        else if (it.kind == Item.FUEL) { c1 = 0xFF34C46E; c2 = 0xFF0E7A45; g = Glyph.NOZZLE; fg = Ui.WHITE; }
        else if (Cfg.YOUTUBE.equals(it.pkg)) { c1 = 0xFFFF4D4D; c2 = 0xFFD10000; g = Glyph.PLAY; fg = Ui.WHITE; }
        else { c1 = 0xFF2A2A2E; c2 = 0xFF0A0A0B; g = Glyph.PLAY; fg = 0xFFE50914; }
        b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas bc = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new android.graphics.LinearGradient(0, 0, 0, size, c1, c2, android.graphics.Shader.TileMode.CLAMP));
        bc.drawPath(Ui.squircle(0, 0, size), p);
        Paint gp = new Paint(Paint.ANTI_ALIAS_FLAG);
        gp.setColor(fg);
        Glyph.center(bc, g, size / 2f, size / 2f, size * 0.56f, gp);
        badges.put(key, b);
        return b;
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
        clock.setColor(Recorder.isRecording() ? Ui.RED : Ui.WHITE);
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

        // Shortcuts.
        int n = slotCount();
        if (recentsDirty || n != recentsFor) {
            recentsDirty = false;
            recentsFor = n;
            rebuildItems(n);
        }
        if (itemLabel == null || itemLabel.getTextSize() != 12 * s) itemLabel = Ui.text(Ui.medium, 12 * s, 0xB3FFFFFF);
        while (slots.size() < shown.size()) slots.add(new RectF());
        float is = iconSize(), pt = pitch();
        int size = Math.round(is);
        for (int i = 0; i < shown.size(); i++) {
            RectF r = slots.get(i);
            if (vertical) {
                float top = 100 * s + i * pt;
                r.set(w / 2f - is / 2f, top, w / 2f + is / 2f, top + is);
            } else {
                float left = 160 * s + i * pt;
                r.set(left, 8 * s, left + is, 8 * s + is);
            }
            Item it = shown.get(i);
            Bitmap b = it.entry != null ? apps.icon(it.entry, size) : badge(it, size);
            if (b != null) c.drawBitmap(b, r.left, r.top, null);
            else c.drawPath(Ui.squircle(r.left, r.top, is), btnBg);
            if (pressed == i) c.drawPath(Ui.squircle(r.left, r.top, is), press);
            Ui.drawCentered(c, it.label, r.centerX(), r.bottom + 12 * s, itemLabel, pt - 4 * s);
            if (nowPlayingPkg != null && nowPlayingPkg.equals(it.pkg)) {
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
                if (p == -3) {   // clock: three quick taps start or stop recording (long-press still opens settings)
                    long now = SystemClock.uptimeMillis();
                    clockTaps = now - clockTapAt < 600 ? clockTaps + 1 : 1;
                    clockTapAt = now;
                    if (clockTaps >= 3) { clockTaps = 0; l.toggleRecording(); }
                } else if (p == -1) l.toggleDashboard();
                else if (p >= 0 && p < shown.size()) {
                    Item it = shown.get(p);
                    if (it.kind == Item.HOME) l.routeTo(Cfg.homeDest(getContext()), "Home");
                    else if (it.kind == Item.WORK) l.routeTo(Cfg.workDest(getContext()), "Work");
                    else if (it.kind == Item.CLAUDE) l.askClaude();
                    else if (it.kind == Item.SETTINGS) l.openSettings();
                    else if (it.kind == Item.FUEL) l.showFuel();
                    else if (it.entry != null) l.launch(it.entry, this, slots.get(p));
                    else l.openOrInstall(it.pkg, it.label);
                }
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
