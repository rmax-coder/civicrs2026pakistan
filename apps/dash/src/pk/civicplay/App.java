package pk.civicplay;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Process-wide state: preferences, the main-thread handler and the crash guard. */
public class App extends Application {
    static App I;
    static final Handler MAIN = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;

    @Override public void onCreate() {
        super.onCreate();
        I = this;
        prefs = getSharedPreferences("civicplay", 0);
        Ui.initFonts(this);
        // Only the Home screen's own crashes count towards its safe mode, not the ":voice" process.
        String proc = android.os.Build.VERSION.SDK_INT >= 28 ? getProcessName() : getPackageName();
        if (proc != null && (proc.endsWith(":voice") || proc.endsWith(":keys"))) return;
        App.MAIN.postDelayed(new Runnable() {   // after Voice Key has restored its own helper at boot
            @Override public void run() { MenuKey.ensureEnabled(App.this); }
        }, 20000);
        App.MAIN.postDelayed(new Runnable() {   // check again once it has had time to connect
            @Override public void run() { MenuKey.ensureEnabled(App.this); }
        }, 45000);
        try {   // one-off setup over adb: set Home/Work and their map spots without the UI
            registerReceiver(new android.content.BroadcastReceiver() {
                @Override public void onReceive(android.content.Context c, android.content.Intent i) {
                    String key = i.getStringExtra("key"), val = i.getStringExtra("value");
                    if (key != null && val != null) Cfg.put(c, key, val);
                    if (key != null && i.hasExtra("ivalue")) Cfg.put(c, key, i.getIntExtra("ivalue", 0));
                    if ("sound".equals(key) || "volGuard".equals(key)) AudioTuner.apply(c);
                    if (i.getBooleanExtra("pastePlaylist", false)) {
                        c.startActivity(new android.content.Intent(c, SettingsActivity.class).putExtra("pastePlaylist", true)
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
                    }
                    if (i.getBooleanExtra("duaTest", false)) Dua.test(i.getBooleanExtra("noCard", false));
                    if (i.hasExtra("duaSleepTest")) Dua.testSleep(i.getIntExtra("duaSleepTest", 120));
                    if (i.getBooleanExtra("duaKillTest", false)) Dua.testKill();
                    if (i.getBooleanExtra("speedTest", false)) {
                        ParkNotify.post(c, "Speed 104 km/h (test)", "Test: above " + Cfg.speedAlert(c) + " km/h alert. Tap to see where.",
                            null, "warning", "high");
                    }
                    if (i.getBooleanExtra("parkTest", false)) {
                        Nav n = Nav.get(c);
                        ParkNotify.send(c, n.hasFix ? n.fixLat : n.lastLat, n.hasFix ? n.fixLon : n.lastLon, n.road, true);
                    }
                    String spot = i.getStringExtra("spot");
                    try {
                        if (spot != null) Cfg.setSpot(c, spot, Double.parseDouble(i.getStringExtra("lat")), Double.parseDouble(i.getStringExtra("lon")));
                    } catch (Throwable t) { Log.w(Ui.TAG, "config spot: " + t); }
                }
            }, new android.content.IntentFilter("pk.civicplay.CONFIG"));
        } catch (Throwable t) { Log.w(Ui.TAG, "config receiver: " + t); }
        try {   // route requests from Hey Claude (another process)
            registerReceiver(new android.content.BroadcastReceiver() {
                @Override public void onReceive(android.content.Context c, android.content.Intent i) {
                    Route.start(c, i.getStringExtra("dest"), i.getStringExtra("label"));
                }
            }, new android.content.IntentFilter("pk.civicplay.ROUTE"));
        } catch (Throwable t) { Log.w(Ui.TAG, "route receiver: " + t); }
        try { Dimmer.apply(this); } catch (Throwable t) { Log.w(Ui.TAG, "dimmer: " + t); }
        try { CarSource.start(this); } catch (Throwable t) { Log.w(Ui.TAG, "source takeover: " + t); }
        try { VolumeKey.start(this); } catch (Throwable t) { Log.w(Ui.TAG, "volume key: " + t); }
        try { ReverseCamera.start(this); } catch (Throwable t) { Log.w(Ui.TAG, "camera: " + t); }
        try { SourceButton.start(this); } catch (Throwable t) { Log.w(Ui.TAG, "source button: " + t); }
        try { Fuel.start(this); } catch (Throwable t) { Log.w(Ui.TAG, "fuel: " + t); }
        try { AudioTuner.apply(this); } catch (Throwable t) { Log.w(Ui.TAG, "audio: " + t); }
        try { Dua.watch(this); } catch (Throwable t) { Log.w(Ui.TAG, "dua watch: " + t); }
        try { CarAcc.start(this); } catch (Throwable t) { Log.w(Ui.TAG, "car acc: " + t); }
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override public void uncaughtException(Thread t, Throwable e) {
                try { recordCrash(App.this, e); } catch (Throwable ignored) { }
                if (prev != null) prev.uncaughtException(t, e);
            }
        });
    }

    static SharedPreferences prefs(Context c) {
        if (I != null && I.prefs != null) return I.prefs;
        return c.getApplicationContext().getSharedPreferences("civicplay", 0);
    }

    // ---- Crash guard -----------------------------------------------------------------------------
    // This app is the car's Home screen. If it ever crashes over and over, the launcher shows a plain
    // safe screen with a way out (the original launcher and Android settings) instead of a loop.

    static final long CRASH_WINDOW_MS = 3 * 60 * 1000;
    static final int CRASH_LIMIT = 3;

    static void recordCrash(Context c, Throwable e) {
        SharedPreferences p = prefs(c);
        String list = p.getString("crashes", "");
        long now = System.currentTimeMillis();
        StringBuilder kept = new StringBuilder();
        for (String s : list.split(",")) {
            try {
                long t = Long.parseLong(s.trim());
                if (now - t < CRASH_WINDOW_MS && t <= now) kept.append(t).append(',');
            } catch (NumberFormatException ignored) { }
        }
        kept.append(now);
        p.edit().putString("crashes", kept.toString()).commit();
        try {
            File f = new File(c.getFilesDir(), "crash.txt");
            if (f.length() > 100000) f.delete();
            PrintWriter w = new PrintWriter(new FileWriter(f, true));
            w.println("---- " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()));
            e.printStackTrace(w);
            w.close();
        } catch (Throwable ignored) { }
        Log.e(Ui.TAG, "crash", e);
    }

    static boolean crashLoop(Context c) {
        String list = prefs(c).getString("crashes", "");
        long now = System.currentTimeMillis();
        int n = 0;
        for (String s : list.split(",")) {
            try {
                long t = Long.parseLong(s.trim());
                if (now - t < CRASH_WINDOW_MS && t <= now) n++;
            } catch (NumberFormatException ignored) { }
        }
        return n >= CRASH_LIMIT;
    }

    static void clearCrashes(Context c) { prefs(c).edit().remove("crashes").commit(); }
}
