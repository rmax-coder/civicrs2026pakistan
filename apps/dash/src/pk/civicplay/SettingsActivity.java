package pk.civicplay;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.role.RoleManager;
import android.content.ComponentName;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** CivicPlay settings, laid out like a grouped settings list on a car screen. */
public class SettingsActivity extends Activity {
    private LinearLayout list;
    private ScrollView scroll;
    private float s;

    @Override protected void onPause() { super.onPause(); Recorder.stopPlayback(); }

    /** Opened with "pastePlaylist": once on screen (only then may the clipboard be read), saves the
     *  YouTube Music playlist link copied on the unit for the Recent-apps key, then closes. */
    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (!focus || !getIntent().getBooleanExtra("pastePlaylist", false)) return;
        getIntent().removeExtra("pastePlaylist");
        String link = null;
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            android.content.ClipData clip = cm.getPrimaryClip();
            if (clip != null && clip.getItemCount() > 0) {
                CharSequence t = clip.getItemAt(0).coerceToText(this);
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("https?://\\S*list=[A-Za-z0-9_-]+\\S*").matcher(t == null ? "" : t);
                if (m.find()) link = m.group();
            }
        } catch (Throwable t) { android.util.Log.e(Ui.TAG, "paste playlist: " + t); }
        if (link != null) {
            Cfg.put(this, "playlistUrl", link);
            android.util.Log.e(Ui.TAG, "paste playlist: saved " + link);
            android.widget.Toast.makeText(this, "Playlist saved for the Recent-apps key", android.widget.Toast.LENGTH_SHORT).show();
        } else {
            android.util.Log.e(Ui.TAG, "paste playlist: no playlist link on the clipboard");
            android.widget.Toast.makeText(this, "No playlist link copied", android.widget.Toast.LENGTH_LONG).show();
        }
        finish();
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        Ui.initFonts(this);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        s = Ui.scaleFor(dm.widthPixels, dm.heightPixels);
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(0xFF000000);
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        int side = (int) (28 * s);
        list.setPadding(side, (int) (20 * s), side, (int) (40 * s));
        scroll.addView(list, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        int maxW = (int) Math.min(dm.widthPixels, 900 * s);
        frame.addView(scroll, new FrameLayout.LayoutParams(maxW, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER_HORIZONTAL));
        setContentView(frame);
    }

    @Override protected void onResume() {
        super.onResume();
        build();
    }

    // ---- Building blocks -------------------------------------------------------------------------

    private TextView text(String t, float size, Typeface tf, int color) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * s);
        v.setTypeface(tf);
        v.setTextColor(color);
        v.setSingleLine(false);
        return v;
    }

    private LinearLayout group;

    private void header(String title) {
        TextView t = text(title.toUpperCase(Locale.ROOT), 14, Ui.semibold, 0x8CEBEBF5);
        t.setLetterSpacing(0.06f);
        t.setPadding((int) (18 * s), (int) (26 * s), 0, (int) (8 * s));
        list.addView(t);
        group = new LinearLayout(this);
        group.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Ui.CARD_SOLID);
        bg.setCornerRadius(16 * s);
        group.setBackground(bg);
        group.setClipToOutline(true);
        list.addView(group, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private TextView row(String title, String value, int valueColor, final Runnable onTap) {
        if (group.getChildCount() > 0) {
            View d = new View(this);
            d.setBackgroundColor(0x26FFFFFF);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, (int) (0.8f * s)));
            lp.leftMargin = (int) (20 * s);
            group.addView(d, lp);
        }
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setMinimumHeight((int) (64 * s));
        r.setPadding((int) (20 * s), (int) (10 * s), (int) (16 * s), (int) (10 * s));
        TextView t = text(title, 19, Ui.medium, Ui.WHITE);
        r.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView v = text(value == null ? "" : value, 18, Ui.regular, valueColor);
        v.setGravity(Gravity.END);
        v.setPadding((int) (12 * s), 0, (int) (6 * s), 0);
        r.addView(v, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (onTap != null) {
            TextView ch = text("›", 28, Ui.regular, 0x4DEBEBF5);
            r.addView(ch);
            r.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null, new ColorDrawable(0xFFFFFFFF)));
            r.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View view) { onTap.run(); }
            });
        }
        group.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return v;
    }

    private void note(String t) {
        TextView v = text(t, 14.5f, Ui.regular, 0x8CEBEBF5);
        v.setPadding((int) (18 * s), (int) (8 * s), (int) (18 * s), 0);
        list.addView(v);
    }

    /** A row that cycles through choices on each tap. */
    private void recordings() {
        header("Voice recordings");
        note("Triple-tap the clock to start or stop recording. The clock turns red while recording.");
        java.util.List<java.io.File> recs = Recorder.all(this);
        if (recs.isEmpty()) { row("No recordings yet", "", Ui.TEXT2, null); return; }
        for (final java.io.File f : recs) {
            boolean playing = Recorder.isPlaying(f);
            row(recName(f), playing ? "Playing \u00b7 tap to stop" : recLength(f), playing ? Ui.GREEN : Ui.BLUE, new Runnable() {
                @Override public void run() {
                    if (Recorder.isPlaying(f)) Recorder.stopPlayback();
                    else Recorder.play(f, new Runnable() { @Override public void run() { build(); } });
                    build();
                }
            });
        }
        row("Delete all recordings", recs.size() + " file" + (recs.size() == 1 ? "" : "s"), Ui.RED, new Runnable() {
            @Override public void run() {
                Recorder.stopPlayback();
                for (java.io.File f : Recorder.all(SettingsActivity.this)) { try { f.delete(); } catch (Throwable ignored) { } }
                build();
            }
        });
    }

    private String recName(java.io.File f) {
        try {
            java.util.Date d = new java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                .parse(f.getName().replace("REC_", "").replace(".m4a", ""));
            return new java.text.SimpleDateFormat("d MMM, h:mm a", Locale.US).format(d);
        } catch (Throwable t) { return f.getName(); }
    }

    private String recLength(java.io.File f) {
        try {
            android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
            r.setDataSource(f.getAbsolutePath());
            String d = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION);
            r.release();
            long s = (d == null ? 0 : Long.parseLong(d)) / 1000;
            return String.format(Locale.US, "%d:%02d \u00b7 tap to play", s / 60, s % 60);
        } catch (Throwable t) { return (f.length() / 1024) + " KB \u00b7 tap to play"; }
    }

    /** "Home spot: Set to here": saves where the car is, so the Home button can draw the route line. */
    private void spotRow(final String name, final String label) {
        boolean has = Cfg.hasSpot(this, name);
        row(label + " spot for route line", has ? "Saved · tap to set to here" : "Tap to set to here", has ? Ui.GREEN : Ui.BLUE, new Runnable() {
            @Override public void run() {
                Nav n = Nav.get(SettingsActivity.this);
                if (!n.hasFix) { android.widget.Toast.makeText(SettingsActivity.this, "Waiting for GPS: try again in a moment", android.widget.Toast.LENGTH_LONG).show(); return; }
                Cfg.setSpot(SettingsActivity.this, name, n.fixLat, n.fixLon);
                android.widget.Toast.makeText(SettingsActivity.this, label + " spot saved here", android.widget.Toast.LENGTH_SHORT).show();
                build();
            }
        });
    }

    private void cycle(String title, final String key, final int[] values, final String[] names, int current) {
        int idx = 0;
        for (int i = 0; i < values.length; i++) if (values[i] == current) idx = i;
        final int next = (idx + 1) % values.length;
        row(title, names[idx], Ui.TEXT2, new Runnable() {
            @Override public void run() {
                Cfg.put(SettingsActivity.this, key, values[next]);
                if ("dim".equals(key)) Dimmer.apply(SettingsActivity.this);   // see the change straight away
                if ("sound".equals(key) || "volGuard".equals(key)) AudioTuner.apply(SettingsActivity.this);   // hear it straight away
                build();
            }
        });
    }

    private void toggle(String title, final String key, final boolean value, String on, String off) {
        row(title, value ? on : off, Ui.TEXT2, new Runnable() {
            @Override public void run() { Cfg.put(SettingsActivity.this, key, !value); build(); }
        });
    }

    // ---- Content ---------------------------------------------------------------------------------

    private void build() {
        int y = scroll.getScrollY();
        list.removeAllViews();
        TextView title = text("CivicPlay", 34, Ui.bold, Ui.WHITE);
        title.setPadding((int) (18 * s), (int) (10 * s), 0, 0);
        list.addView(title);

        final Nav nav = Nav.get(this);
        final Media media = Media.get(this);

        header("Status");
        boolean home = isDefaultHome();
        row("Home screen", home ? "CivicPlay" : "Not set", home ? Ui.GREEN : Ui.ORANGE, new Runnable() {
            @Override public void run() { chooseHome(); }
        });
        boolean loc = nav.permitted();
        row("Location", loc ? (nav.gpsOn() ? "Allowed" : "Allowed, GPS off") : "Not allowed", loc ? Ui.GREEN : Ui.ORANGE, new Runnable() {
            @Override public void run() {
                if (nav.permitted()) startSafe(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));
                else requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, 7);
            }
        });
        boolean acc = media.access();
        row("Now Playing access", acc ? "On" : "Off", acc ? Ui.GREEN : Ui.ORANGE, new Runnable() {
            @Override public void run() { openNotificationAccess(); }
        });
        String btn;
        int btnColor;
        if (!Buttons.installed(this)) { btn = "Voice Key not installed"; btnColor = Ui.TEXT2; }
        else {
            Boolean running = MediaListener.hasNotificationFrom(Buttons.PKG);
            if (Boolean.TRUE.equals(running)) { btn = "Working"; btnColor = Ui.GREEN; }
            else if (Boolean.FALSE.equals(running)) { btn = "Not running, tap to start"; btnColor = Ui.ORANGE; }
            else { btn = "Voice Key installed"; btnColor = Ui.TEXT2; }
        }
        row("Steering-wheel buttons", btn, btnColor, Buttons.installed(this) ? new Runnable() {
            @Override public void run() {
                Buttons.startActivity(SettingsActivity.this);
                toast("Voice Key started");
            }
        } : null);
        String gps;
        boolean live = nav.hasFix && SystemClock.elapsedRealtimeNanos() - nav.lastGpsNanos < 4_000_000_000L;
        if (live) gps = nav.satsUsed + " satellites · " + Math.max(1, Math.round(nav.rateHz)) + " fixes/s · ±" + Math.round(nav.fixAccuracy) + " m";
        else gps = nav.satsSeen > 0 ? "Searching (" + nav.satsSeen + " seen)" : "No fix yet";
        row("GPS", gps, Ui.TEXT2, null);

        header("Recent-apps key");
        String pl = Cfg.p(this).getString("playlistUrl", "");
        row("Opens YouTube Music playlist", pl.isEmpty() ? "Not set" : "music x", pl.isEmpty() ? Ui.TEXT2 : Ui.GREEN, null);
        note("The head unit's Recent-apps key opens your playlist and goes straight to the end, to the songs added last.");
        header("Source button");
        cycle("Source button", "sourceTakeover", new int[]{1, 0}, new String[]{"YouTube Music only", "Car decides (as before)"}, Cfg.sourceTakeover(this));
        note("YouTube Music only: one press opens and plays it, two quick presses pause. The car's own Bluetooth, "
            + "iPod and radio switching no longer reacts to the button (open those from the apps instead).");
        header("Parking alert");
        cycle("Car parked notification to phone", "parkAlert", new int[]{1, 0}, new String[]{"On", "Off"}, Cfg.parkAlert(this));
        cycle("Over " + Cfg.speedAlert(this) + " km/h alert to phone", "speedPhone", new int[]{1, 0}, new String[]{"On", "Off"}, Cfg.speedPhone(this));
        final String topic = Cfg.ntfyTopic(this);
        row("ntfy topic", topic.isEmpty() ? "Not set" : topic, Ui.TEXT2, null);
        row("Send a test to the phone", "Send", Ui.BLUE, topic.isEmpty() ? null : new Runnable() {
            @Override public void run() {
                Nav n = Nav.get(SettingsActivity.this);
                ParkNotify.send(SettingsActivity.this, n.hasFix ? n.fixLat : n.lastLat, n.hasFix ? n.fixLon : n.lastLon, n.road, true);
                android.widget.Toast.makeText(SettingsActivity.this, "Test sent", android.widget.Toast.LENGTH_SHORT).show();
            }
        });
        note("When the car is switched off while stopped, your phone gets the spot through the free ntfy app "
            + "(subscribe to the topic above). Needs internet at that moment. Only the position, road and time are sent.");
        header("Fuel");
        cycle("Fuel estimate calibration", "fuelScale", new int[]{80, 90, 100, 110, 120, 130},
            new String[]{"80%", "90%", "100%", "110%", "120%", "130%"}, Cfg.fuelScale(this));
        note("Petrol used since the car started and the km per litre right now, shown on the Speed tile. Worked out from "
            + "speed, acceleration, hills and drag until an OBD adapter can read the engine. If a full tank lasts "
            + "longer than it says, lower this; if shorter, raise it.");
        header("Sound");
        int[] sv = new int[AudioTuner.PRESETS.length]; String[] sn = new String[AudioTuner.PRESETS.length];
        for (int i = 0; i < sv.length; i++) { sv[i] = i; sn[i] = AudioTuner.PRESETS[i].name; }
        cycle("Sound tuning", "sound", sv, sn, Cfg.sound(this));
        cycle("Full-volume protection", "volGuard", new int[]{1, 0}, new String[]{"On (clean when loud)", "Off (full boost)"}, Cfg.volGuard(this));
        note("Tunes all sound through the unit's speakers: equalizer, loudness and bass. \"Premium\" is a full, "
            + "detailed curve. If it ever sounds worse, set it to Off.");
        recordings();
        header("Dashboard");
        cycle("Screen dim (darker than lowest brightness)", "dim", new int[]{0, 20, 30, 40, 50, 60, 70},
            new String[]{"Off", "20% darker", "30% darker", "40% darker", "50% darker", "60% darker", "70% darker"}, Cfg.dim(this));
        cycle("Map appearance", "mapStyle", new int[]{0, 3, 1, 2},
            new String[]{"Dark after 4 PM", "Dark after sunset", "Always dark", "Always light"}, Cfg.mapStyle(this));
        toggle("Map direction", "northUp", Cfg.northUp(this), "North up", "Direction of travel");
        cycle("Map text", "mapText", new int[]{0, 1}, new String[]{"Normal", "Large"}, Cfg.mapText(this));
        toggle("Speed unit", "mph", Cfg.mph(this), "mph", "km/h");
        cycle("Speed warning", "warn", new int[]{0, 60, 80, 100, 120, 140}, new String[]{"Off", "60 km/h", "80 km/h", "100 km/h", "120 km/h", "140 km/h"}, Cfg.warn(this));
        cycle("Speedometer range", "gaugeMax", new int[]{160, 200, 240}, new String[]{"0–160", "0–200", "0–240"}, Cfg.gaugeMax(this));
        row("Home button goes to", destName(Cfg.homeDest(this), "Home"), Ui.TEXT2, new Runnable() {
            @Override public void run() { editDest("Home button goes to", "homeDest", Cfg.homeDest(SettingsActivity.this), "Home"); }
        });
        row("Work button goes to", destName(Cfg.workDest(this), "Work"), Ui.TEXT2, new Runnable() {
            @Override public void run() { editDest("Work button goes to", "workDest", Cfg.workDest(SettingsActivity.this), "Work"); }
        });
        spotRow("home", "Home");
        spotRow("work", "Work");
        row("Map opens", appName(Cfg.navApp(this)), Ui.TEXT2, new Runnable() {
            @Override public void run() { pickApp("Map opens", "navPkg"); }
        });
        row("Music app", appName(Cfg.musicApp(this)), Ui.TEXT2, new Runnable() {
            @Override public void run() { pickApp("Music app", "musicPkg"); }
        });
        row("Reset trip", String.format(Locale.US, "%.1f km", nav.tripMeters / 1000.0), Ui.TEXT2, new Runnable() {
            @Override public void run() { nav.resetTrip(); build(); }
        });

        header("Hey Claude");
        final String key = Cfg.claudeKey(this);
        final boolean mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        final boolean overlay = Settings.canDrawOverlays(this);
        boolean on = Cfg.claudeOn(this);
        String state = !on ? "Off" : key == null ? "Needs API key" : !mic ? "Needs microphone" : "Listening";
        row("Hey Claude", state, on && key != null && mic ? Ui.GREEN : Ui.TEXT2, new Runnable() {
            @Override public void run() {
                boolean nowOn = !Cfg.claudeOn(SettingsActivity.this);
                Cfg.put(SettingsActivity.this, "claudeOn", nowOn);
                if (nowOn && Cfg.claudeKey(SettingsActivity.this) == null) editKey();
                else if (nowOn && !mic) requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 9);
                VoiceService.sync(SettingsActivity.this);
                build();
            }
        });
        row("API key", key == null ? "Not set" : "•••• " + key.substring(Math.max(0, key.length() - 4)),
            key == null ? Ui.ORANGE : Ui.TEXT2, new Runnable() {
            @Override public void run() { editKey(); }
        });
        row("Microphone", mic ? "Allowed" : "Not allowed", mic ? Ui.GREEN : Ui.ORANGE, mic ? null : new Runnable() {
            @Override public void run() { requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 9); }
        });
        row("Answers on screen, open apps", overlay ? "Allowed" : "Not allowed", overlay ? Ui.GREEN : Ui.ORANGE, new Runnable() {
            @Override public void run() {
                if (!startSafe(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:" + getPackageName()))))
                    toast("Over adb: appops set " + getPackageName() + " SYSTEM_ALERT_WINDOW allow");
            }
        });
        row("Try it", "Ask Claude now", Ui.BLUE, key == null || !mic ? null : new Runnable() {
            @Override public void run() { VoiceService.test(SettingsActivity.this); finish(); }
        });
        note("Say \"Hey Claude\", wait for the beep, then speak in Urdu. Claude can answer questions, search the web, start "
            + "navigation (\"ghar le chalo\") and open YouTube or Netflix. Uses your Anthropic API key: each question costs "
            + "well under one US cent (about one cent with a web search), billed to your Anthropic account. Listening pauses during phone calls.");

        header("Safar ki dua");
        final java.io.File dua = Dua.file(this);
        toggle("Play when the car starts", "duaOn", Dua.on(this), "On", "Off");
        row("Recording", dua == null ? "Not chosen" : "Chosen", dua == null ? Ui.ORANGE : Ui.GREEN, new Runnable() {
            @Override public void run() {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*");
                try { startActivityForResult(i, 31); }
                catch (Throwable t) { toast("No file picker on this unit: the recording can be copied in over adb"); }
            }
        });
        row("Play now", null, Ui.BLUE, dua == null ? null : new Runnable() {
            @Override public void run() { Dua.play(SettingsActivity.this); }
        });

        header("Appearance");
        cycle("Wallpaper", "wall", new int[]{0, 1, 2, 3, 4, 5}, Wallpaper.NAMES, Cfg.wallpaper(this));
        toggle("Dock side", "driverRight", Cfg.driverRight(this), "Right (driver)", "Left");
        toggle("Recent apps in dock", "dockApps", Cfg.dockApps(this), "On", "Off");
        cycle("Clock", "clock", new int[]{0, 1, 2}, new String[]{"System", "12-hour", "24-hour"}, Cfg.clock(this));
        toggle("Full screen", "immersive", Cfg.immersive(this), "On", "Off");

        header("Apps");
        final Apps apps = Apps.get(this);
        int hiddenCount = 0;
        Set<String> hidden = apps.hidden();
        for (Apps.Entry e : apps.ordered()) if (hidden.contains(e.key)) hiddenCount++;
        row("Hidden apps", hiddenCount == 0 ? "None" : String.valueOf(hiddenCount), Ui.TEXT2, new Runnable() {
            @Override public void run() { editHidden(); }
        });
        row("Reset app order", null, Ui.TEXT2, new Runnable() {
            @Override public void run() { apps.resetOrder(); toast("App order reset"); }
        });

        header("Unit");
        final Tiles tiles = Tiles.get(this);
        row("Saved map", String.format(Locale.US, "%.0f MB", tiles.diskBytes() / 1048576.0), Ui.TEXT2, new Runnable() {
            @Override public void run() {
                new AlertDialog.Builder(SettingsActivity.this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("Delete the saved map?")
                    .setMessage("Map tiles are kept so roads you drive often show without internet. They download again when needed.")
                    .setPositiveButton("Delete", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) { tiles.clearDisk(); build(); }
                    })
                    .setNegativeButton("Cancel", null).show();
            }
        });
        row("Original launcher", null, Ui.TEXT2, new Runnable() {
            @Override public void run() {
                Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                    .setComponent(new ComponentName("com.android.launcher3", "com.android.launcher3.Launcher"));
                if (!startSafe(i)) toast("Launcher3 is not on this unit");
            }
        });
        row("Android settings", null, Ui.TEXT2, new Runnable() {
            @Override public void run() { startSafe(new Intent(Settings.ACTION_SETTINGS)); }
        });

        header("About");
        String ver = "";
        try { ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Throwable ignored) { }
        row("Version", ver, Ui.TEXT2, null);
        note("Map data and tiles © OpenStreetMap contributors (ODbL), served by the OpenStreetMap Foundation. Font: Inter (SIL Open Font License). "
            + "Speed comes from GPS and is shown 60 times a second, predicted between the GPS chip's fixes. "
            + "Long-press the speed card to reset the trip; long-press an app for its options.");

        final int keep = y;
        scroll.post(new Runnable() {
            @Override public void run() { scroll.scrollTo(0, Math.max(0, keep)); }
        });
    }

    /** The Anthropic API key: typed on the unit, kept only in CivicPlay's private storage. */
    private void editKey() {
        final android.widget.EditText e = new android.widget.EditText(this);
        e.setSingleLine(true);
        e.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        e.setHint("sk-ant-...");
        int pad = (int) (20 * s);
        FrameLayout box = new FrameLayout(this);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(e);
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Claude API key")
            .setMessage("Create one at console.anthropic.com > API keys. It stays on this unit.")
            .setView(box)
            .setPositiveButton("Save", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) {
                    String v = e.getText().toString().trim();
                    if (v.isEmpty()) return;
                    Cfg.put(SettingsActivity.this, "claudeKey", v);
                    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 9);
                    VoiceService.sync(SettingsActivity.this);
                    build();
                }
            })
            .setNeutralButton("Remove", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) {
                    Cfg.put(SettingsActivity.this, "claudeKey", null);
                    VoiceService.sync(SettingsActivity.this);
                    build();
                }
            })
            .setNegativeButton("Cancel", null).show();
    }

    private static String destName(String dest, String label) {
        return label.equalsIgnoreCase(dest) ? "Your Google Maps " + label : dest;
    }

    /** Lets the owner type an address or place name, or go back to the place saved in Google Maps. */
    private void editDest(String title, final String key, String current, final String label) {
        final android.widget.EditText e = new android.widget.EditText(this);
        e.setSingleLine(true);
        e.setText(label.equalsIgnoreCase(current) ? "" : current);
        e.setHint("Address or place name");
        int pad = (int) (20 * s);
        FrameLayout box = new FrameLayout(this);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(e);
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(title)
            .setMessage("Leave empty to use the " + label + " saved in your Google Maps.")
            .setView(box)
            .setPositiveButton("Save", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) {
                    String v = e.getText().toString().trim();
                    Cfg.put(SettingsActivity.this, key, v.isEmpty() ? null : v);
                    build();
                }
            })
            .setNegativeButton("Cancel", null).show();
    }

    private String appName(String pkg) {
        String l = Media.get(this).label(pkg);
        return l == null ? "Not installed" : l;
    }

    private void pickApp(String title, final String key) {
        PackageManager pm = getPackageManager();
        List<ResolveInfo> ris = pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0);
        final List<String[]> items = new ArrayList<>();
        for (ResolveInfo ri : ris) {
            if (ri.activityInfo == null || getPackageName().equals(ri.activityInfo.packageName)) continue;
            String lab = String.valueOf(ri.loadLabel(pm));
            boolean dup = false;
            for (String[] it : items) if (it[1].equals(ri.activityInfo.packageName)) dup = true;
            if (!dup) items.add(new String[]{lab, ri.activityInfo.packageName});
        }
        Collections.sort(items, new Comparator<String[]>() {
            @Override public int compare(String[] a, String[] b) { return a[0].compareToIgnoreCase(b[0]); }
        });
        String[] names = new String[items.size()];
        for (int i = 0; i < names.length; i++) names[i] = items.get(i)[0];
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(title)
            .setItems(names, new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    Cfg.put(SettingsActivity.this, key, items.get(which)[1]);
                    build();
                }
            }).setNegativeButton("Cancel", null).show();
    }

    private void editHidden() {
        final Apps apps = Apps.get(this);
        final List<Apps.Entry> all = apps.ordered();
        Collections.sort(all, new Comparator<Apps.Entry>() {
            @Override public int compare(Apps.Entry a, Apps.Entry b) { return a.label.compareToIgnoreCase(b.label); }
        });
        Set<String> hidden = apps.hidden();
        final String[] names = new String[all.size()];
        final boolean[] checked = new boolean[all.size()];
        for (int i = 0; i < names.length; i++) { names[i] = all.get(i).label; checked[i] = hidden.contains(all.get(i).key); }
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Hide from Home")
            .setMultiChoiceItems(names, checked, new DialogInterface.OnMultiChoiceClickListener() {
                @Override public void onClick(DialogInterface d, int which, boolean isChecked) { checked[which] = isChecked; }
            })
            .setPositiveButton("Done", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) {
                    for (int i = 0; i < names.length; i++) apps.setHidden(all.get(i).key, checked[i]);
                    build();
                }
            }).setNegativeButton("Cancel", null).show();
    }

    private boolean isDefaultHome() {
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

    private void chooseHome() {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                RoleManager rm = getSystemService(RoleManager.class);
                if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_HOME) && !rm.isRoleHeld(RoleManager.ROLE_HOME)) {
                    startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_HOME), 41);
                    return;
                }
            } catch (Throwable ignored) { }
        }
        if (!startSafe(new Intent(Settings.ACTION_HOME_SETTINGS))) startSafe(new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS));
    }

    private void openNotificationAccess() {
        ComponentName cn = Media.get(this).listenerName;
        if (Build.VERSION.SDK_INT >= 30) {
            Intent i = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, cn.flattenToString());
            if (startSafe(i)) return;
        }
        if (startSafe(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))) return;
        toast("This unit hides that setting. Over adb: cmd notification allow_listener " + cn.flattenToString());
    }

    private boolean startSafe(Intent i) {
        try { startActivity(i); return true; } catch (Throwable t) { return false; }
    }

    private void toast(String t) { Toast.makeText(this, t, Toast.LENGTH_LONG).show(); }

    /** Copies the chosen recording into CivicPlay's own storage as dua.<extension>. */
    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != 31 || res != RESULT_OK || data == null || data.getData() == null) return;
        try {
            android.net.Uri u = data.getData();
            String type = getContentResolver().getType(u);
            String ext = type == null ? "mp3" : android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(type);
            if (ext == null) ext = "mp3";
            java.io.File dir = getExternalFilesDir(null);
            java.io.File old = Dua.file(this);
            if (old != null) old.delete();
            java.io.InputStream in = getContentResolver().openInputStream(u);
            java.io.OutputStream out = new java.io.FileOutputStream(new java.io.File(dir, "dua." + ext));
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            out.close();
            Dua.cache(this);
            toast("Saved. It plays each time the car starts.");
        } catch (Throwable t) { toast("Could not copy that file"); }
        build();
    }

    @Override public void onRequestPermissionsResult(int req, String[] p, int[] r) {
        super.onRequestPermissionsResult(req, p, r);
        if (Nav.get(this).permitted()) Nav.get(this).start();
        VoiceService.sync(this);
        build();
    }
}
