package pk.civicplay;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityOptions;
import android.app.role.RoleManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** The Home screen. */
public class Launcher extends Activity implements Apps.Listener, Media.Listener, RootView.SizeListener, Pager.Listener {
    private RootView root;
    private DashboardPage dashboard;
    private Apps apps;
    private Media media;
    private Nav nav;
    private boolean resumed, askedLocation, safeMode, homeBannerDismissed;
    private final List<AppsPage> pages = new ArrayList<>();
    private AppsPage.Grid grid;
    private long roleAskedAt;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        Ui.initFonts(this);
        Buttons.wake(this, "home start");
        Buttons.verifySoon(this);
        Dua.afterBoot(this);
        if (App.crashLoop(this)) { showSafeMode(); return; }

        apps = Apps.get(this);
        media = Media.get(this);
        nav = Nav.get(this);
        root = new RootView(this);
        root.sizeListener = this;
        dashboard = new DashboardPage(this);
        dashboard.setMusic(new NowPlayingTile(this));
        root.pager.addView(dashboard);
        root.pager.listener = this;
        setContentView(root);
        getWindow().setBackgroundDrawable(null);   // the wallpaper covers the window: skip a full-screen fill every frame
        applySettings();

        apps.addListener(this);
        media.addListener(this);
        apps.load();

        IntentFilter time = new IntentFilter();
        time.addAction(Intent.ACTION_TIME_TICK);
        time.addAction(Intent.ACTION_TIME_CHANGED);
        time.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        registerReceiver(clockTick, time);
        IntentFilter pk = new IntentFilter();
        pk.addAction(Intent.ACTION_PACKAGE_ADDED);
        pk.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pk.addAction(Intent.ACTION_PACKAGE_CHANGED);
        pk.addAction(Intent.ACTION_PACKAGE_REPLACED);
        pk.addDataScheme("package");
        registerReceiver(packages, pk);
    }

    @Override protected void onDestroy() {
        if (!safeMode && root != null) {
            try { unregisterReceiver(clockTick); } catch (Throwable ignored) { }
            try { unregisterReceiver(packages); } catch (Throwable ignored) { }
            apps.removeListener(this);
            media.removeListener(this);
            dashboard.setResumed(false);
        }
        super.onDestroy();
    }

    @Override protected void onStart() { super.onStart(); MusicWidget.startListening(this); }
    @Override protected void onStop() { MusicWidget.stopListening(this); super.onStop(); }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (safeMode) { Buttons.wake(this, "home resumed"); return; }
        if (Cfg.version(this) != appliedVersion) applySettings();
        applyImmersive();
        Dimmer.apply(this);   // back if anything removed it
        nav.start();   // only does work the first time
        Ticker.I.setActive(true);
        dashboard.setResumed(true);
        root.sidebar.invalidate();
        App.MAIN.removeCallbacks(statusTick);
        App.MAIN.postDelayed(statusTick, 5000);
        // Everything else waits until the Home screen has finished appearing, so the first frames
        // after coming back from an app are not held up by calls to other apps and services.
        App.MAIN.removeCallbacks(afterResume);
        App.MAIN.postDelayed(afterResume, 450);
        App.MAIN.postDelayed(new Runnable() {
            @Override public void run() { if (resumed) firstRunSteps(); }
        }, 700);
    }

    private final Runnable afterResume = new Runnable() {
        @Override public void run() {
            // Calls to other apps and services: off the main thread, so no frame waits for them.
            final android.content.Context app = getApplicationContext();
            final boolean wasResumed = resumed;
            android.os.AsyncTask.THREAD_POOL_EXECUTOR.execute(new Runnable() {
                @Override public void run() {
                    Buttons.wake(app, "home resumed");
                    if (wasResumed) VoiceService.sync(app);
                }
            });
            if (!resumed || root == null) return;
            media.attach();
            App.MAIN.post(new Runnable() {   // the next frame's turn, not this one's
                @Override public void run() { if (resumed && root != null) onMediaChanged(); }
            });
        }
    };

    @Override protected void onPause() {
        resumed = false;
        if (!safeMode) {
            Ticker.I.setActive(false);
            dashboard.setResumed(false);
            App.MAIN.removeCallbacks(statusTick);
        }
        super.onPause();
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus && !safeMode) applyImmersive();
    }

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (root != null) root.requestLayout();
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (safeMode || root == null) return;
        // Home pressed (or the steering-wheel long press): back to the Dashboard.
        if (root.sheet.showing()) root.sheet.hide();
        root.pager.goTo(0, resumed);
        // Home twice in a row: ask Claude. Works with any Home key, the steering wheel's included,
        // without touching the app that owns the wheel buttons.
        if (i != null && i.hasCategory(Intent.CATEGORY_HOME)) {
            long now = android.os.SystemClock.elapsedRealtime();
            if (lastHomeAt != 0 && now - lastHomeAt < DOUBLE_HOME_MS) { lastHomeAt = 0; askClaude(); }
            else lastHomeAt = now;
        }
    }

    static final long DOUBLE_HOME_MS = 1200;
    private long lastHomeAt;

    /** The Fuel button: petrol used since the car started, economy now and for this drive. */
    void showFuel() {
        if (root == null) return;
        java.util.Locale L = java.util.Locale.US;
        float now = Fuel.kmPerL, avg = Fuel.averageKmPerL();
        String title = String.format(L, "%.2f litres used since start", Fuel.litres);
        String sub = (now < 0 ? "Now: idling (" + String.format(L, "%.1f", Fuel.rateLph) + " L per hour)"
                : String.format(L, "Now: %.1f km/L", now))
            + (avg < 0 ? "" : String.format(L, "  \u00b7  This drive: %.1f km/L over %.1f km", avg, Fuel.km));
        java.util.List<Sheet.Action> a = new java.util.ArrayList<>();
        a.add(new Sheet.Action("Refresh", Ui.BLUE, new Runnable() { @Override public void run() { showFuel(); } }));
        a.add(new Sheet.Action("Start counting from zero", Ui.BLUE, new Runnable() {
            @Override public void run() { Fuel.carStarted(); showFuel(); }
        }));
        final int scale = Cfg.fuelScale(this);
        a.add(new Sheet.Action("Calibration: " + scale + "% (tap to change)", Ui.BLUE, new Runnable() {
            @Override public void run() {
                int[] v = {80, 90, 100, 110, 120, 130};
                int i = 0;
                for (int k = 0; k < v.length; k++) if (v[k] == scale) i = k;
                Cfg.put(Launcher.this, "fuelScale", v[(i + 1) % v.length]);
                showFuel();
            }
        }));
        a.add(new Sheet.Action("Close", Ui.TEXT2, null));
        root.sheet.show(title, sub, fuelIcon(), a);
    }

    private android.graphics.Bitmap fuelBadge;

    private android.graphics.Bitmap fuelIcon() {
        if (fuelBadge != null) return fuelBadge;
        int size = Math.round(72 * Ui.s);
        android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(b);
        android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        p.setShader(new android.graphics.LinearGradient(0, 0, 0, size, 0xFF34C46E, 0xFF0E7A45, android.graphics.Shader.TileMode.CLAMP));
        c.drawPath(Ui.squircle(0, 0, size), p);
        android.graphics.Paint g = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        g.setColor(Ui.WHITE);
        Glyph.center(c, Glyph.NOZZLE, size / 2f, size / 2f, size * 0.6f, g);
        return fuelBadge = b;
    }

    /** Triple-tap the clock: start or stop a microphone recording. */
    void toggleRecording() {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            toast("Allow the microphone first"); openSettings(); return;
        }
        boolean on = Recorder.toggle(this);
        toast(on ? "Recording\u2026" : "Recording saved");
        if (root != null) root.sidebar.invalidate();
    }

    /** Starts listening right away, as if "Hey Claude" had been said. */
    void askClaude() {
        String key = Cfg.claudeKey(this);
        if (key == null || key.isEmpty()) { toast("Add your Claude API key first"); openSettings(); return; }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            toast("Allow the microphone for Claude"); openSettings(); return;
        }
        VoiceService.test(this);
    }

    @Override public void onBackPressed() {
        if (safeMode || root == null) return;
        if (root.sheet.showing()) { root.sheet.hide(); return; }
        if (root.pager.page() != 0) root.pager.goTo(0, true);
        // A launcher never finishes on Back.
    }

    private final Runnable statusTick = new Runnable() {
        @Override public void run() {
            if (!resumed || root == null) return;
            root.sidebar.invalidate();
            App.MAIN.postDelayed(this, 5000);
        }
    };

    private final BroadcastReceiver clockTick = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { if (root != null) root.sidebar.invalidate(); }
    };

    private final BroadcastReceiver packages = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { apps.load(); }
    };

    // ---- Settings and layout ---------------------------------------------------------------------

    private int appliedVersion = -1;

    void applySettings() {
        if (root == null) return;
        appliedVersion = Cfg.version(this);
        Dimmer.apply(this);
        boolean right = Cfg.driverRight(this);
        dashboard.dockOnRight = right;
        root.wallpaper.refresh();
        dashboard.restyle();
        root.requestLayout();
        rebuildPages();
    }

    private void applyImmersive() {
        View d = getWindow().getDecorView();
        if (Cfg.immersive(this)) {
            d.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        } else {
            d.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        }
    }

    @Override public void onScaleChanged() {
        if (dashboard != null) dashboard.restyle();
        if (root != null) root.sidebar.invalidate();
    }

    @Override public void onPageSize(int w, int h) { rebuildPages(); }

    @Override public void onAppsChanged() { rebuildPages(); }

    @Override public void onIconsChanged() {
        if (root == null) return;
        root.sidebar.invalidate();
        for (AppsPage p : pages) p.invalidate();
    }

    /** Makes one app page per screenful of visible apps. */
    void rebuildPages() {
        if (root == null) return;
        int w = root.pageWidth(), h = root.pageHeight();
        if (w <= 0 || h <= 0 || !apps.loaded) return;
        grid = AppsPage.grid(w, h);
        List<Apps.Entry> vis = apps.visible();
        int per = Math.max(1, grid.perPage());
        int n = Math.max(1, (vis.size() + per - 1) / per);
        while (pages.size() < n) {
            AppsPage p = new AppsPage(this);
            pages.add(p);
            root.pager.addView(p);
        }
        while (pages.size() > n) {
            AppsPage p = pages.remove(pages.size() - 1);
            root.pager.removeView(p);
        }
        for (int i = 0; i < n; i++) {
            int from = i * per, to = Math.min(vis.size(), from + per);
            pages.get(i).set(new ArrayList<>(vis.subList(Math.min(from, to), to)), grid);
        }
        root.pager.requestLayout();
        root.pager.invalidate();
    }

    /** Swipe right on the Dashboard: YouTube Music's player for the song now (its video, if it has one). */
    @Override public void onSwipePastStart() { openNowPlaying(); }

    /** Opens the music app on its now-playing screen (the app's own link to it), else the app itself. */
    void openNowPlaying() {
        try {
            android.media.session.MediaController m = Media.get(this).find(SourceButton.YT_MUSIC);
            android.app.PendingIntent pi = m == null ? null : m.getSessionActivity();
            if (pi != null) { pi.send(); return; }
        } catch (Throwable t) { Log.w(Ui.TAG, "now playing: " + t); }
        openPackage(SourceButton.YT_MUSIC);
    }

    @Override public void onPage(int page, float position) {
        if (root != null) root.sidebar.setDashboard(position < 0.5f);
    }

    @Override public void onMediaChanged() {
        if (root == null) return;
        String p = media.playing ? media.pkg : null;
        if (p == null ? root.sidebar.nowPlayingPkg != null : !p.equals(root.sidebar.nowPlayingPkg)) {
            root.sidebar.nowPlayingPkg = p;
            root.sidebar.invalidate();
        }
    }

    // ---- First run -------------------------------------------------------------------------------

    private void firstRunSteps() {
        if (root == null || root.sheet.showing()) return;
        if (!Cfg.p(this).getBoolean("welcomed", false)) {
            List<Sheet.Action> a = new ArrayList<>();
            a.add(new Sheet.Action("Get Started", Ui.BLUE, new Runnable() {
                @Override public void run() {
                    Cfg.put(Launcher.this, "welcomed", true);
                    App.MAIN.postDelayed(new Runnable() {
                        @Override public void run() { if (resumed) firstRunSteps(); }
                    }, 400);
                }
            }));
            root.sheet.show("Welcome to CivicPlay",
                "Your Dashboard shows a live map, your speed and the song that is playing. Swipe left for your apps. "
                    + "Tap the map to open navigation. Long-press the clock for settings.", null, a);
            return;
        }
        if (!nav.permitted() && !askedLocation) { askedLocation = true; askLocation(false); return; }
        if (!isDefaultHome() && !homeBannerDismissed) {
            root.banner.show("Make CivicPlay your Home screen", "Set up", new Runnable() {
                @Override public void run() { requestDefaultHome(); }
            }, new Runnable() {
                @Override public void run() { homeBannerDismissed = true; }
            });
        } else {
            root.banner.hide();
        }
    }

    boolean isDefaultHome() {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                RoleManager rm = getSystemService(RoleManager.class);
                if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_HOME)) return rm.isRoleHeld(RoleManager.ROLE_HOME);
            }
            ResolveInfo ri = getPackageManager().resolveActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                PackageManager.MATCH_DEFAULT_ONLY);
            return ri != null && ri.activityInfo != null && getPackageName().equals(ri.activityInfo.packageName);
        } catch (Throwable t) { return false; }
    }

    void requestDefaultHome() {
        List<Sheet.Action> a = new ArrayList<>();
        a.add(new Sheet.Action("Choose Home App", Ui.BLUE, new Runnable() {
            @Override public void run() { openHomeChooser(); }
        }));
        a.add(new Sheet.Action("Not Now", Ui.BLUE, null));
        String sub = "Pick CivicPlay as the Home app. ";
        if (Buttons.installed(this)) sub += "Your steering-wheel buttons keep working: CivicPlay starts Voice Key by itself.";
        root.sheet.show("Use CivicPlay as Home", sub, null, a);
    }

    private void openHomeChooser() {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                RoleManager rm = getSystemService(RoleManager.class);
                if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_HOME) && !rm.isRoleHeld(RoleManager.ROLE_HOME)) {
                    roleAskedAt = android.os.SystemClock.uptimeMillis();
                    startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_HOME), 41);
                    return;
                }
            } catch (Throwable t) { Log.w(Ui.TAG, "role request: " + t); }
        }
        if (tryStart(new Intent(Settings.ACTION_HOME_SETTINGS))) return;
        if (tryStart(new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))) return;
        toast("Open Android Settings > Apps > Default apps > Home app, and choose CivicPlay");
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == 41 && !isDefaultHome() && android.os.SystemClock.uptimeMillis() - roleAskedAt < 1500) {
            // Answered at once: this firmware hides the role dialog. Fall back to the settings screen.
            if (!tryStart(new Intent(Settings.ACTION_HOME_SETTINGS))) tryStart(new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS));
        }
    }

    // ---- Permissions -----------------------------------------------------------------------------

    void askLocation(boolean tapped) {
        if (nav.permitted()) { nav.start(); return; }
        boolean asked = Cfg.p(this).getBoolean("askedLocation", false);
        if (asked && !shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION)) {
            if (!tapped) return;
            // Denied for good: only the app's settings page can change it now.
            tryStart(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
            toast("Allow Location for CivicPlay, then come back");
            return;
        }
        Cfg.put(this, "askedLocation", true);
        requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, 7);
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        super.onRequestPermissionsResult(req, perms, results);
        nav.recheck();
        if (nav.permitted()) nav.start();
    }

    void openLocationSettings() {
        if (!tryStart(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))) toast("Turn on Location in Android settings");
    }

    void askNotificationAccess() {
        List<Sheet.Action> a = new ArrayList<>();
        a.add(new Sheet.Action("Open Settings", Ui.BLUE, new Runnable() {
            @Override public void run() { openNotificationAccess(); }
        }));
        a.add(new Sheet.Action("Not Now", Ui.BLUE, null));
        root.sheet.show("Show What's Playing",
            "Android lets a Home screen see the song that is playing only with Notification access. "
                + "CivicPlay uses it for the song name, artwork and controls, nothing else.", null, a);
    }

    private void openNotificationAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            Intent i = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, media.listenerName.flattenToString());
            if (tryStart(i)) return;
        }
        if (tryStart(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))) return;
        toast("This unit hides that setting. Over adb: cmd notification allow_listener " + media.listenerName.flattenToString());
    }

    // ---- Opening things --------------------------------------------------------------------------

    private boolean tryStart(Intent i) {
        try {
            startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    void launch(Apps.Entry e, View from, RectF r) {
        if (e.internal()) { openSettings(); return; }
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(e.cn)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            Bundle opts = null;
            if (from != null && r != null) {
                opts = ActivityOptions.makeScaleUpAnimation(from, (int) r.left, (int) r.top, (int) r.width(), (int) r.height()).toBundle();
            }
            startActivity(i, opts);
            apps.used(e);
        } catch (Throwable t) {
            Log.w(Ui.TAG, "launch " + e.key + ": " + t);
            if (!openPackage(e.pkg)) toast("Can't open " + e.label);
        }
    }

    boolean openPackage(String pkg) {
        if (pkg == null) return false;
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
            if (i == null) return false;
            startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
            apps.used(apps.findPackage(pkg));
            return true;
        } catch (Throwable t) { return false; }
    }

    /**
     * Starts Google Maps turn-by-turn navigation. "Home" and "Work" are the places saved in Google
     * Maps; any other text is searched like an address or place name.
     */
    /** Home and Work buttons: the route on this launcher's own map, no app switch. */
    void routeTo(final String dest, final String what) {
        if (root != null) { if (root.sheet.showing()) root.sheet.hide(); root.pager.goTo(0, true); }
        toast("Route to " + what + "…");
        Route.start(this, dest == null || dest.trim().isEmpty() ? what : dest, what, new Runnable() {
            @Override public void run() {   // place not found, or no route: let Google Maps do it
                toast("No route found to " + what + ": opening Google Maps");
                navigate(dest, what);
            }
        });
    }

    void navigate(String dest, String what) {
        if (dest == null || dest.trim().isEmpty()) dest = what;
        Route.start(this, dest, what);   // the route line on the Home map
        Intent nav = new Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + Uri.encode(dest.trim()) + "&mode=d"))
            .setPackage(Cfg.MAPS);
        if (tryStart(nav)) return;
        if (tryStart(new Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(dest.trim()))))) return;
        toast("Google Maps is needed to navigate " + what.toLowerCase(java.util.Locale.ROOT));
    }

    /** Opens an app, or its Play Store page if it is not installed. */
    void openOrInstall(String pkg, String label) {
        if (openPackage(pkg)) return;
        toast(label + " is not installed: opening the Play Store");
        if (tryStart(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + pkg)))) return;
        tryStart(new Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=" + pkg)));
    }

    void openNav() {
        String p = Cfg.navApp(this);
        if (openPackage(p)) return;
        Nav.State st = new Nav.State();
        nav.predict(android.os.SystemClock.elapsedRealtimeNanos(), st);
        if (tryStart(new Intent(Intent.ACTION_VIEW, Uri.parse("geo:" + st.lat + "," + st.lon)))) return;
        toast("No navigation app installed");
    }

    void openMedia() {
        if (media.openPlayer()) return;
        if (openPackage(media.pkg)) return;
        if (openPackage(Cfg.musicApp(this))) return;
        toast("No music app found");
    }

    void openSettings() {
        tryStart(new Intent(this, SettingsActivity.class));
    }

    void toggleDashboard() {
        if (root.sheet.showing()) root.sheet.hide();
        root.pager.goTo(root.pager.page() == 0 ? 1 : 0, true);
    }

    void appMenu(final Apps.Entry e) {
        Bitmap icon = apps.icon(e, Math.round(72 * Ui.s));
        List<Sheet.Action> a = new ArrayList<>();
        a.add(new Sheet.Action("Open", Ui.BLUE, new Runnable() {
            @Override public void run() { launch(e, null, null); }
        }));
        if (!e.internal()) {
            a.add(new Sheet.Action("Move Left", Ui.BLUE, new Runnable() {
                @Override public void run() { apps.move(e.key, -1, false); }
            }));
            a.add(new Sheet.Action("Move Right", Ui.BLUE, new Runnable() {
                @Override public void run() { apps.move(e.key, 1, false); }
            }));
            a.add(new Sheet.Action("Move to First Page", Ui.BLUE, new Runnable() {
                @Override public void run() { apps.move(e.key, 0, true); }
            }));
            a.add(new Sheet.Action("Hide from Home", Ui.RED, new Runnable() {
                @Override public void run() {
                    apps.setHidden(e.key, true);
                    toast(e.label + " hidden. Show it again in CivicPlay settings.");
                }
            }));
            a.add(new Sheet.Action("App Info", Ui.BLUE, new Runnable() {
                @Override public void run() {
                    tryStart(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + e.pkg)));
                }
            }));
        }
        a.add(new Sheet.Action("Cancel", Ui.BLUE, null));
        root.sheet.show(e.label, null, icon, a);
    }

    // ---- Safe mode -------------------------------------------------------------------------------

    /** Shown instead of the Dashboard if CivicPlay crashed three times in three minutes. */
    private void showSafeMode() {
        safeMode = true;
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER);
        l.setBackgroundColor(0xFF000000);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        l.setPadding(pad, pad, pad, pad);
        TextView t = new TextView(this);
        t.setText("CivicPlay stopped several times, so it is in safe mode.");
        t.setTextColor(0xFFFFFFFF);
        t.setTextSize(22);
        t.setGravity(Gravity.CENTER);
        l.addView(t);
        addButton(l, "Try CivicPlay again", new View.OnClickListener() {
            @Override public void onClick(View v) { App.clearCrashes(Launcher.this); recreate(); }
        });
        addButton(l, "Open the original launcher", new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                    .setComponent(new ComponentName("com.android.launcher3", "com.android.launcher3.Launcher"));
                if (!tryStart(i)) toast("Launcher3 not found");
            }
        });
        addButton(l, "Choose another Home app", new View.OnClickListener() {
            @Override public void onClick(View v) { if (!tryStart(new Intent(Settings.ACTION_HOME_SETTINGS))) tryStart(new Intent(Settings.ACTION_SETTINGS)); }
        });
        addButton(l, "Android Settings", new View.OnClickListener() {
            @Override public void onClick(View v) { tryStart(new Intent(Settings.ACTION_SETTINGS)); }
        });
        setContentView(l);
    }

    private void addButton(LinearLayout l, String label, View.OnClickListener c) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(20);
        b.setAllCaps(false);
        b.setOnClickListener(c);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = (int) (16 * getResources().getDisplayMetrics().density);
        l.addView(b, lp);
    }

    // ---- For the test harness --------------------------------------------------------------------

    RootView root() { return root; }
    DashboardPage dashboard() { return dashboard; }
}
