package pk.civicplay;

import android.Manifest;
import android.app.Application;
import android.content.ComponentName;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.location.Location;
import android.location.LocationManager;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;

import org.junit.FixMethodOrder;
import org.junit.Test;
import org.junit.runners.MethodSorters;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowSystemClock;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.robolectric.Shadows.shadowOf;

/** Renders the real views off-device so the layout can be checked before installing. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = App.class, qualifiers = "w640dp-h360dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
// screens() first: the app keeps a static main-thread Handler, and Robolectric gives each test a new
// main message queue, so only the first test in the sandbox can use the app's own posting.
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
public class PreviewTest {
    static final File OUT = new File(System.getProperty("preview.out", "build/shots"));

    static void fonts() {
        String d = System.getProperty("preview.fonts");
        Ui.regular = Typeface.createFromFile(d + "/Inter-400.ttf");
        Ui.medium = Typeface.createFromFile(d + "/Inter-500.ttf");
        Ui.semibold = Typeface.createFromFile(d + "/Inter-600.ttf");
        Ui.bold = Typeface.createFromFile(d + "/Inter-700.ttf");
    }

    static Bitmap fakeIcon(int c1, int c2, String glyph) {
        int n = 192;
        Bitmap b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, n, c1, c2, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, n, n, p);
        Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);
        t.setColor(0xFFFFFFFF);
        t.setTypeface(Ui.bold);
        t.setTextSize(n * 0.46f);
        float w = t.measureText(glyph);
        c.drawText(glyph, n / 2f - w / 2f, n / 2f - (t.ascent() + t.descent()) / 2f, t);
        return b;
    }

    static Bitmap fakeArt() {
        int n = 400;
        Bitmap b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, n, n, 0xFFFF6A3D, 0xFF7B2FF7, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, n, n, p);
        p.setShader(new RadialGradient(n * 0.65f, n * 0.38f, n * 0.32f, 0xFFFFE08A, 0x00FFE08A, Shader.TileMode.CLAMP));
        c.drawCircle(n * 0.65f, n * 0.38f, n * 0.32f, p);
        p.setShader(null);
        p.setColor(0xCC1B0B3A);
        android.graphics.Path hills = new android.graphics.Path();
        hills.moveTo(0, n * 0.78f);
        hills.cubicTo(n * 0.3f, n * 0.6f, n * 0.55f, n * 0.9f, n, n * 0.68f);
        hills.lineTo(n, n); hills.lineTo(0, n); hills.close();
        c.drawPath(hills, p);
        return b;
    }

    static void injectApps(Application app) throws Exception {
        Object[][] spec = {
            {"Maps", 0xFF34C759, 0xFF0A7D33, "M", "com.google.android.apps.maps"},
            {"YouTube Music", 0xFFFF3B30, 0xFFB3140C, "▶", "com.google.android.apps.youtube.music"},
            {"Phone", 0xFF5AF05E, 0xFF1DB33A, "P", "com.bw.bt"},
            {"Waze", 0xFF6FD3FF, 0xFF1C9BD6, "W", "com.waze"},
            {"Spotify", 0xFF1ED760, 0xFF0E8A3B, "S", "com.spotify.music"},
            {"Radio", 0xFFFF9F0A, 0xFFD46B00, "R", "com.bw.radio"},
            {"Bluetooth Music", 0xFF0A84FF, 0xFF0050C0, "B", "com.bw.btmusic"},
            {"Camera", 0xFF8E8E93, 0xFF48484A, "C", "com.bw.adas"},
            {"Chrome", 0xFFFFD60A, 0xFFE0A800, "G", "com.android.chrome"},
            {"Video", 0xFFBF5AF2, 0xFF7D2BB5, "V", "com.bw.video"},
            {"Settings", 0xFF98989D, 0xFF636366, "⚙", "com.android.settings"},
            {"Weather", 0xFF64D2FF, 0xFF2A7FD4, "☀", "com.weather"},
            {"Calendar", 0xFFFFFFFF, 0xFFE5E5EA, "15", "com.calendar"},
            {"Files", 0xFF0A84FF, 0xFF0064D2, "F", "com.files"},
        };
        List<Apps.Entry> list = new ArrayList<>();
        Map<String, Apps.Entry> byKey = new HashMap<>();
        for (Object[] s : spec) {
            String pkg = (String) s[4];
            ComponentName cn = new ComponentName(pkg, pkg + ".Main");
            Apps.Entry e = new Apps.Entry(cn.flattenToShortString(), cn, (String) s[0], pkg);
            Bitmap ic = fakeIcon((Integer) s[1], (Integer) s[2], (String) s[3]);
            if ("Calendar".equals(s[0])) {
                Canvas c = new Canvas(ic);
                Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);
                t.setColor(0xFFFF3B30); t.setTextSize(36); t.setTypeface(Ui.semibold);
                c.drawText("TUE", 96 - t.measureText("TUE") / 2, 52, t);
            }
            e.raw = new BitmapDrawable(app.getResources(), ic);
            list.add(e);
            byKey.put(e.key, e);
        }
        Apps.Entry settings = new Apps.Entry(Apps.SETTINGS_KEY, null, "CivicPlay", app.getPackageName());
        list.add(settings);
        byKey.put(settings.key, settings);
        Apps apps = Apps.get(app);
        set(apps, "all", list);
        Map<String, Apps.Entry> real = get(apps, "byKey");
        real.clear(); real.putAll(byKey);
        apps.loaded = true;
    }

    static void set(Object o, String name, Object v) throws Exception {
        Field f = o.getClass().getDeclaredField(name); f.setAccessible(true); f.set(o, v);
    }

    @SuppressWarnings("unchecked")
    static <T> T get(Object o, String name) throws Exception {
        Field f = o.getClass().getDeclaredField(name); f.setAccessible(true); return (T) f.get(o);
    }

    static Location lastFix;

    /** Moves the (otherwise frozen) test clock on and repeats the last fix, so the car stays "live". */
    static void tickClock(android.content.Context c, long ms) {
        ShadowSystemClock.advanceBy(Duration.ofMillis(ms));
        if (lastFix != null) {
            Location l = new Location(lastFix);
            l.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
            Nav.get(c).accept(l);
            ShadowSystemClock.advanceBy(Duration.ofMillis(16));
        }
    }

    /** Drives along a straight road: 0.2 s fixes at the given speed and heading. */
    static void drive(Nav nav, double lat, double lon, float kmh, float bearing, int fixes) {
        double v = kmh / 3.6;
        for (int i = 0; i < fixes; i++) {
            ShadowSystemClock.advanceBy(Duration.ofMillis(200));
            double d = v * 0.2 * i;
            double la = lat + Math.toDegrees(d * Math.cos(Math.toRadians(bearing)) / Nav.R);
            double lo = lon + Math.toDegrees(d * Math.sin(Math.toRadians(bearing)) / (Nav.R * Math.cos(Math.toRadians(lat))));
            Location l = new Location(LocationManager.GPS_PROVIDER);
            l.setLatitude(la); l.setLongitude(lo);
            l.setSpeed((float) v); l.setBearing(bearing); l.setAccuracy(4f); l.setAltitude(214);
            l.setTime(System.currentTimeMillis());
            l.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
            nav.accept(l);
            lastFix = l;
        }
        ShadowSystemClock.advanceBy(Duration.ofMillis(120));
    }

    static void tickTiles(View v) {
        if (v instanceof Ticker.Tick && !(v instanceof MapView)) {
            for (int i = 0; i < 30; i++) ((Ticker.Tick) v).tick(0);   // a half second of frames
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) tickTiles(g.getChildAt(i));
        }
    }

    static void render(View v, int w, int h, String name, boolean waitTiles) throws Exception {
        long until = System.currentTimeMillis() + (waitTiles ? 90000 : 2500);
        Bitmap bmp = null;
        int stable = 0;
        while (System.currentTimeMillis() < until) {
            v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
            v.layout(0, 0, w, h);
            bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            v.draw(new Canvas(bmp));
            Thread.sleep(250);
            tickClock(v.getContext(), 1000);   // lets failed tiles be retried, as they are on the car
            shadowOf(Looper.getMainLooper()).idle();
            Map<?, ?> pending = get(Tiles.get(v.getContext()), "pending");
            if (pending.isEmpty()) { if (++stable >= 4) break; } else stable = 0;
        }
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        v.layout(0, 0, w, h);
        tickTiles(v);   // what the frame clock does on the car: let the tiles take their values for this frame
        bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        v.draw(new Canvas(bmp));
        OUT.mkdirs();
        FileOutputStream f = new FileOutputStream(new File(OUT, name + ".png"));
        bmp.compress(Bitmap.CompressFormat.PNG, 100, f);
        f.close();
        System.out.println("wrote " + new File(OUT, name + ".png"));
    }

    void setupWorld(Application app, boolean light) throws Exception {
        fonts();
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION);
        LocationManager lm = (LocationManager) app.getSystemService(android.content.Context.LOCATION_SERVICE);
        shadowOf(lm).setProviderEnabled(LocationManager.GPS_PROVIDER, true);
        Cfg.p(app).edit().putBoolean("welcomed", true).putInt("mapStyle", light ? 2 : 1).commit();
    }

    void fillMedia(Application app) {
        Media m = Media.get(app);
        m.title = "Midnight Highway Drive";
        m.artist = "The Night Signals";
        m.album = "City Lights";
        m.appLabel = "YouTube Music";
        m.pkg = "com.google.android.apps.youtube.music";
        Bitmap art = fakeArt();
        m.artwork = Media.scaled(art, 320);
        m.artBlur = Media.blur(art);
        m.playing = true;
        m.duration = 214000;
        m.position = 83000;
        m.positionAt = SystemClock.elapsedRealtime();
        m.hasSession = true;
    }

    @Test public void screens() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        setupWorld(app, false);
        org.robolectric.shadows.ShadowChoreographer.setPaused(true); // vsync only when the clock is moved by hand
        Launcher l = Robolectric.buildActivity(Launcher.class).setup().get();
        // Robolectric's simulated vsync advances its clock on every frame, so a frame loop that keeps
        // re-posting itself never lets the looper go idle. Screens are drawn by hand here instead.
        Ticker.I.setActive(false);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1000));
        Ticker.I.setActive(false);
        injectApps(app);            // after the real (empty) app list has loaded
        Nav nav = Nav.get(app);
        nav.satsUsed = 11; nav.satsSeen = 17;
        // Lahore, Main Boulevard Gulberg heading north-east at city speed.
        drive(nav, 31.5100, 74.3440, 52f, 32f, 12);
        nav.road = "Main Boulevard Gulberg";
        nav.tripMeters = 18400; nav.tripMax = 104; nav.tripMovingMs = 32 * 60 * 1000L;
        l.onAppsChanged();
        RootView root = l.root();
        root.banner.hide();
        render(root, 1280, 720, "01-dashboard-1280x720", true);

        root.pager.goTo(1, false);
        render(root, 1280, 720, "02-apps-1280x720", false);

        Apps.Entry first = Apps.get(app).visible().get(0);
        l.appMenu(first);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400));
        root.sheet.animate().cancel();
        root.sheet.setAlpha(1f);
        render(root, 1280, 720, "03-app-menu", false);
        root.sheet.setVisibility(View.GONE);

        root.pager.goTo(0, false);
        render(root, 1024, 600, "04-dashboard-1024x600", true);

        // Robolectric's clock stands still, so tile jobs never expire: let the queue drain first.
        long drain = System.currentTimeMillis() + 60000;
        while (!((Map<?, ?>) get(Tiles.get(app), "pending")).isEmpty() && System.currentTimeMillis() < drain) {
            Thread.sleep(250);
            shadowOf(Looper.getMainLooper()).idle();
        }
        drive(nav, 31.5100, 74.3440, 64f, 32f, 12);
        Cfg.p(app).edit().putInt("mapStyle", 2).putInt("warn", 70).commit();
        l.dashboard().restyle();
        render(root, 1280, 720, "06-dashboard-day", true);

        SettingsActivity sa = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        render(sa.getWindow().getDecorView(), 1280, 720, "07-settings", false);
    }
    /**
     * The speed shown between GPS fixes: a car accelerating from 40 to 100 km/h with fixes once a
     * second (the slowest common GPS chip), sampled every 16 ms like the screen. The value must move
     * smoothly: many distinct values per second and no jump at a fix.
     */
    @Test public void speedBetweenFixes() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        // A fresh GPS engine: Robolectric restarts its clock for each test, a real clock never goes back.
        Field inst = Nav.class.getDeclaredField("I"); inst.setAccessible(true); inst.set(null, null);
        Nav nav = Nav.get(app);
        Nav.State st = new Nav.State();
        double lat = 31.5, lon = 74.35, dist = 0;
        float kmh = 40f, accel = 2.0f; // m/s^2
        float last = -1, maxJump = 0;
        int changes = 0, samples = 0;
        java.util.Set<Integer> distinctInFirstSecond = new java.util.HashSet<>();
        for (int sec = 0; sec < 10; sec++) {
            Location l = new Location(LocationManager.GPS_PROVIDER);
            double la = lat + Math.toDegrees(dist / Nav.R);
            l.setLatitude(la); l.setLongitude(lon); l.setSpeed(kmh / 3.6f); l.setBearing(0f); l.setAccuracy(4f);
            l.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
            nav.accept(l);
            for (int f = 0; f < 62; f++) {
                ShadowSystemClock.advanceBy(Duration.ofMillis(16));
                nav.predict(SystemClock.elapsedRealtimeNanos(), st);
                float shown = st.speed * 3.6f;
                if (last >= 0) {
                    float jump = Math.abs(shown - last);
                    if (sec > 1) maxJump = Math.max(maxJump, jump);
                    if (jump > 0.01f) changes++;
                }
                if (sec == 5) distinctInFirstSecond.add(Math.round(shown));
                last = shown;
                samples++;
            }
            ShadowSystemClock.advanceBy(Duration.ofMillis(8));
            dist += (kmh / 3.6) * 1.0 + 0.5 * accel;
            kmh = Math.min(100f, kmh + accel * 3.6f);
        }
        System.out.println("speed samples " + samples + ", changes " + changes + ", max jump between frames "
            + maxJump + " km/h, distinct whole numbers in one second " + distinctInFirstSecond.size());
        org.junit.Assert.assertTrue("speed should change on most frames", changes > samples * 0.5);
        org.junit.Assert.assertTrue("no visible jump at a fix", maxJump < 1.5f);
    }
}
