package pk.civicplay;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.util.Log;
import android.util.LruCache;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The installed apps: their order on the Home pages, hidden ones, recents, and squircle icons. */
final class Apps {
    interface Listener {
        /** The app list, order or hidden set changed. */
        void onAppsChanged();
        /** Only icons or recents changed: repaint, no need to rebuild anything. */
        default void onIconsChanged() { onAppsChanged(); }
    }

    static final String SETTINGS_KEY = "civicplay:settings";

    /** The head unit's factory launcher. */
    static final String ORIGINAL_HOME = "com.android.launcher3";

    static final class Entry {
        final String key;           // flattened component, or SETTINGS_KEY
        final ComponentName cn;     // null for the built-in settings tile
        final String label, pkg;
        Drawable raw;
        Entry(String key, ComponentName cn, String label, String pkg) {
            this.key = key; this.cn = cn; this.label = label; this.pkg = pkg;
        }
        boolean internal() { return cn == null; }
    }

    private static Apps I;
    static Apps get(Context c) {
        if (I == null) I = new Apps(c.getApplicationContext());
        return I;
    }

    private final Context ctx;
    private final ExecutorService loader = Executors.newSingleThreadExecutor();
    private final ExecutorService painter = Executors.newSingleThreadExecutor();
    private final List<Listener> listeners = new ArrayList<>();
    private final LruCache<String, Bitmap> icons = new LruCache<String, Bitmap>(24 * 1024 * 1024) {
        @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
    };
    private final Set<String> painting = new HashSet<>();
    private final Map<String, Entry> byKey = new HashMap<>();
    private List<Entry> all = new ArrayList<>();
    boolean loaded;

    private Apps(Context c) { ctx = c; }

    void addListener(Listener l) { if (!listeners.contains(l)) listeners.add(l); }
    void removeListener(Listener l) { listeners.remove(l); }

    private void changed() {
        for (int i = listeners.size() - 1; i >= 0; i--) listeners.get(i).onAppsChanged();
    }

    private void iconsChanged() {
        for (int i = listeners.size() - 1; i >= 0; i--) listeners.get(i).onIconsChanged();
    }

    /** Reloads the app list in the background. */
    void load() {
        loader.execute(new Runnable() {
            @Override public void run() {
                final List<Entry> list = new ArrayList<>();
                try {
                    PackageManager pm = ctx.getPackageManager();
                    Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
                    List<ResolveInfo> ris = pm.queryIntentActivities(i, 0);
                    Set<String> seen = new HashSet<>();
                    for (ResolveInfo ri : ris) {
                        if (ri.activityInfo == null) continue;
                        String p = ri.activityInfo.packageName;
                        if (ctx.getPackageName().equals(p)) continue;
                        ComponentName cn = new ComponentName(p, ri.activityInfo.name);
                        String k = cn.flattenToShortString();
                        if (!seen.add(k)) continue;
                        CharSequence lab = ri.loadLabel(pm);
                        Entry e = new Entry(k, cn, lab == null ? p : lab.toString().trim(), p);
                        try { e.raw = ri.loadIcon(pm); } catch (Throwable t) { e.raw = null; }
                        list.add(e);
                    }
                } catch (Throwable t) { Log.e(Ui.TAG, "app list", t); }
                // The unit's own home screen, to look at the original interface (Home brings CivicPlay back).
                try {
                    ComponentName orig = new ComponentName(ORIGINAL_HOME, ORIGINAL_HOME + ".Launcher");
                    PackageManager opm = ctx.getPackageManager();
                    android.content.pm.ActivityInfo ai = opm.getActivityInfo(orig, 0);
                    Entry e = new Entry(orig.flattenToShortString(), orig, "Civic original", ORIGINAL_HOME);
                    try { e.raw = ai.loadIcon(opm); } catch (Throwable t) { e.raw = null; }
                    list.add(e);
                } catch (Throwable ignored) { }   // not on this unit
                list.add(new Entry(SETTINGS_KEY, null, "CivicPlay", ctx.getPackageName()));
                App.MAIN.post(new Runnable() {
                    @Override public void run() {
                        all = list;
                        byKey.clear();
                        for (Entry e : list) byKey.put(e.key, e);
                        icons.evictAll();
                        loaded = true;
                        changed();
                    }
                });
            }
        });
    }

    Entry find(String key) { return byKey.get(key); }

    /** CivicPlay's own entry (opens its settings), as shown on the app pages. */
    Entry self() {
        for (Entry e : all) if (e.internal()) return e;
        return null;
    }

    Entry findPackage(String pkg) {
        if (pkg == null) return null;
        for (Entry e : all) if (pkg.equals(e.pkg) && !e.internal()) return e;
        return null;
    }

    // ---- Order and hidden apps -------------------------------------------------------------------

    private static final String[] FIRST = {
        "com.google.android.apps.maps", "com.waze", "com.google.android.apps.youtube.music", "com.spotify.music",
        "com.google.android.youtube", "com.apple.android.music", "com.soundcloud.android", "com.android.chrome",
    };

    private static int rank(Entry e) {
        if (e.internal()) return 90;
        for (int i = 0; i < FIRST.length; i++) if (FIRST[i].equals(e.pkg)) return i;
        String l = e.label.toLowerCase(Locale.ROOT), p = e.pkg.toLowerCase(Locale.ROOT);
        if (l.contains("phone") || l.contains("dial") || l.equals("bt") || l.contains("bluetooth") || p.contains(".bt") || p.contains("bluetooth")) return 20;
        if (l.contains("music") || l.contains("media")) return 22;
        if (l.contains("radio") || l.equals("fm")) return 24;
        if (l.contains("video")) return 26;
        if (l.contains("camera") || l.contains("avm") || l.contains("360") || p.contains("adas")) return 28;
        if (l.contains("navi")) return 30;
        if (p.equals("com.android.settings") || l.equals("settings")) return 88;
        return 100;
    }

    private List<String> savedOrder() {
        String s = Cfg.p(ctx).getString("order", "");
        List<String> out = new ArrayList<>();
        for (String k : s.split("\n")) if (!k.isEmpty()) out.add(k);
        return out;
    }

    Set<String> hidden() {
        Set<String> h = new HashSet<>(Cfg.p(ctx).getStringSet("hidden", Collections.<String>emptySet()));
        if (!Cfg.p(ctx).getBoolean("hiddenInit", false)) h.add(Buttons.PKG + "/.Start"); // the button helper has nothing to show
        return h;
    }

    void setHidden(String key, boolean hide) {
        Set<String> h = hidden();
        if (hide) h.add(key); else h.remove(key);
        Cfg.p(ctx).edit().putStringSet("hidden", h).putBoolean("hiddenInit", true).apply();
        changed();
    }

    /** All apps in Home-page order, hidden ones included. */
    List<Entry> ordered() {
        List<Entry> list = new ArrayList<>(all);
        final List<String> saved = savedOrder();
        final Map<String, Integer> pos = new HashMap<>();
        for (int i = 0; i < saved.size(); i++) pos.put(saved.get(i), i);
        Collections.sort(list, new Comparator<Entry>() {
            @Override public int compare(Entry a, Entry b) {
                Integer pa = pos.get(a.key), pb = pos.get(b.key);
                if (pa != null && pb != null) return pa - pb;
                if (pa != null) return -1;
                if (pb != null) return 1;
                int ra = rank(a), rb = rank(b);
                if (ra != rb) return ra - rb;
                return a.label.compareToIgnoreCase(b.label);
            }
        });
        return list;
    }

    List<Entry> visible() {
        Set<String> h = hidden();
        List<Entry> out = new ArrayList<>();
        for (Entry e : ordered()) if (!h.contains(e.key)) out.add(e);
        return out;
    }

    /** Moves an app by `delta` places among the visible apps (or to the front if toFront). */
    void move(String key, int delta, boolean toFront) {
        List<Entry> vis = visible();
        int i = -1;
        for (int k = 0; k < vis.size(); k++) if (vis.get(k).key.equals(key)) i = k;
        if (i < 0) return;
        Entry e = vis.remove(i);
        int j = toFront ? 0 : Math.max(0, Math.min(vis.size(), i + delta));
        vis.add(j, e);
        StringBuilder sb = new StringBuilder();
        for (Entry x : vis) sb.append(x.key).append('\n');
        for (Entry x : ordered()) if (!vis.contains(x)) sb.append(x.key).append('\n');
        Cfg.p(ctx).edit().putString("order", sb.toString()).apply();
        changed();
    }

    void resetOrder() {
        Cfg.p(ctx).edit().remove("order").apply();
        changed();
    }

    // ---- Recents for the dock --------------------------------------------------------------------

    List<Entry> recents(int n) {
        List<Entry> out = new ArrayList<>();
        String s = Cfg.p(ctx).getString("recents", "");
        Set<String> hid = hidden();
        for (String k : s.split("\n")) {
            Entry e = byKey.get(k);
            if (e != null && !out.contains(e) && !hid.contains(e.key)) out.add(e);
            if (out.size() >= n) return out;
        }
        for (String p : new String[]{Cfg.navApp(ctx), Cfg.musicApp(ctx)}) {
            Entry e = findPackage(p);
            if (e != null && !out.contains(e)) out.add(e);
            if (out.size() >= n) return out;
        }
        for (Entry e : visible()) {
            if (out.size() >= n) break;
            if (!out.contains(e) && !e.internal()) out.add(e);
        }
        return out;
    }

    void used(Entry e) {
        if (e == null || e.internal()) return;
        SharedPreferences p = Cfg.p(ctx);
        StringBuilder sb = new StringBuilder(e.key).append('\n');
        int n = 1;
        for (String k : p.getString("recents", "").split("\n")) {
            if (k.isEmpty() || k.equals(e.key)) continue;
            sb.append(k).append('\n');
            if (++n >= 6) break;
        }
        p.edit().putString("recents", sb.toString()).apply();
        iconsChanged();
    }

    // ---- Icons -----------------------------------------------------------------------------------

    /** The squircle icon at `size` px, or null while it is being drawn (listeners hear when ready). */
    Bitmap icon(final Entry e, final int size) {
        if (size <= 0) return null;
        final String k = e.key + "@" + size;
        Bitmap b = icons.get(k);
        if (b != null) return b;
        if (painting.add(k)) {
            painter.execute(new Runnable() {
                @Override public void run() {
                    Bitmap out = null;
                    try { out = render(e, size); } catch (Throwable t) { Log.w(Ui.TAG, "icon " + e.key + ": " + t); }
                    final Bitmap r = out;
                    App.MAIN.post(new Runnable() {
                        @Override public void run() {
                            painting.remove(k);
                            if (r != null) { icons.put(k, r); iconsChanged(); }
                        }
                    });
                }
            });
        }
        return null;
    }

    private Bitmap render(Entry e, int size) {
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Path sq = Ui.squircle(0, 0, size);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        if (e.internal()) {
            p.setShader(new LinearGradient(0, 0, 0, size, 0xFF3C3C41, 0xFF1C1C1F, Shader.TileMode.CLAMP));
            c.drawPath(sq, p);
            Paint g = new Paint(Paint.ANTI_ALIAS_FLAG);
            g.setShader(new LinearGradient(0, 4, 0, 20, 0xFF64D2FF, 0xFF0A84FF, Shader.TileMode.CLAMP)); // glyph units
            Glyph.draw(c, Glyph.SPEEDO, size * 0.2f, size * 0.17f, size * 0.6f, strokeGlyph(g, size));
            return b;
        }
        Drawable d = e.raw;
        if (d == null) {
            p.setColor(0xFF3A3A3C);
            c.drawPath(sq, p);
            return b;
        }
        c.save();
        c.clipPath(sq);
        if (d instanceof AdaptiveIconDrawable) {
            AdaptiveIconDrawable a = (AdaptiveIconDrawable) d;
            int inset = size / 4;
            Drawable bg = a.getBackground(), fg = a.getForeground();
            if (bg != null) { bg.setBounds(-inset, -inset, size + inset, size + inset); bg.draw(c); }
            else c.drawColor(Color.WHITE);
            if (fg != null) { fg.setBounds(-inset, -inset, size + inset, size + inset); fg.draw(c); }
            c.restore();
            return b;
        }
        // A legacy icon: if it fills its square, crop it to the squircle; otherwise place it on a tile.
        Bitmap raw = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas rc = new Canvas(raw);
        d.setBounds(0, 0, size, size);
        d.draw(rc);
        int[] px = new int[size * size];
        raw.getPixels(px, 0, size, 0, 0, size, size);
        int opaque = 0, lum = 0, lumN = 0;
        for (int v : px) {
            int a = v >>> 24;
            if (a > 200) {
                opaque++;
                lum += (299 * ((v >> 16) & 255) + 587 * ((v >> 8) & 255) + 114 * (v & 255)) / 1000;
                lumN++;
            }
        }
        boolean fullBleed = opaque > px.length * 0.92f;
        if (fullBleed) {
            c.drawBitmap(raw, 0, 0, null);
        } else {
            int avg = lumN == 0 ? 128 : lum / lumN;
            if (avg > 170) p.setShader(new LinearGradient(0, 0, 0, size, 0xFF48484D, 0xFF2A2A2E, Shader.TileMode.CLAMP));
            else p.setShader(new LinearGradient(0, 0, 0, size, 0xFFFFFFFF, 0xFFE9E9EE, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, size, size, p);
            int in = Math.round(size * 0.14f);
            d.setBounds(in, in, size - in, size - in);
            d.draw(c);
        }
        c.restore();
        raw.recycle();
        return b;
    }

    private static Paint strokeGlyph(Paint g, int size) {
        g.setStyle(Paint.Style.STROKE);
        g.setStrokeWidth(2.4f);
        g.setStrokeCap(Paint.Cap.ROUND);
        return g;
    }
}
