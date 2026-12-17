package pk.civicplay;

import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * What is playing, from any app that publishes a media session (YouTube Music, Spotify, the unit's
 * Bluetooth music, ...). Needs notification access, which is how Android lets a launcher see other
 * apps' sessions. Older players that only send "metachanged" broadcasts are picked up too.
 */
final class Media {
    interface Listener { void onMediaChanged(); }

    private static Media I;
    static Media get(Context c) {
        if (I == null) I = new Media(c.getApplicationContext());
        return I;
    }

    final Context ctx;
    final ComponentName listenerName;
    private MediaSessionManager msm;
    private boolean attached;
    private final List<MediaController> controllers = new ArrayList<>();
    private MediaController cur;
    private final List<Listener> listeners = new ArrayList<>();
    private final ExecutorService art = Executors.newSingleThreadExecutor();

    // What the card shows.
    String title, artist, album, pkg, appLabel;
    /** The song last seen, so a pop-up shows only when it changes (not on pause and play). */
    private String lastSongKey;
    Bitmap artwork, artBlur;
    boolean playing, hasSession;
    long duration, position, positionAt;
    float speed = 1f;
    private String artKey;

    private Media(Context c) {
        ctx = c;
        listenerName = new ComponentName(c, MediaListener.class);
        IntentFilter f = new IntentFilter();
        for (String a : new String[]{"com.android.music.metachanged", "com.android.music.playstatechanged",
            "com.spotify.music.metadatachanged", "com.spotify.music.playbackstatechanged", "com.htc.music.metachanged",
            "com.sec.android.app.music.metachanged", "com.miui.player.metachanged", "com.samsung.sec.android.MusicPlayer.metachanged",
            "com.amazon.mp3.metachanged", "com.andrew.apollo.metachanged", "com.maxmpz.audioplayer.TRACK_CHANGED",
            "com.maxmpz.audioplayer.STATUS_CHANGED", "fm.last.android.metachanged", "com.sonyericsson.music.metachanged"}) {
            f.addAction(a);
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) c.registerReceiver(legacy, f, Context.RECEIVER_EXPORTED);
            else c.registerReceiver(legacy, f);
        } catch (Throwable t) { Log.w(Ui.TAG, "legacy media receiver: " + t); }
    }

    void addListener(Listener l) { if (!listeners.contains(l)) listeners.add(l); }
    void removeListener(Listener l) { listeners.remove(l); }

    private void changed() {
        for (int i = listeners.size() - 1; i >= 0; i--) listeners.get(i).onMediaChanged();
    }

    /** True when the user has allowed notification access (needed to read other apps' sessions). */
    private boolean accessCached;
    private long accessAt = -1;

    boolean access() {
        long now = SystemClock.uptimeMillis();
        if (accessAt >= 0 && now - accessAt < 3000) return accessCached;
        accessAt = now;
        accessCached = accessNow();
        return accessCached;
    }

    void recheckAccess() { accessAt = -1; }

    private boolean accessNow() {
        try {
            if (Build.VERSION.SDK_INT >= 27) {
                NotificationManager nm = ctx.getSystemService(NotificationManager.class);
                if (nm != null) return nm.isNotificationListenerAccessGranted(listenerName);
            }
            String s = Settings.Secure.getString(ctx.getContentResolver(), "enabled_notification_listeners");
            return s != null && s.contains(listenerName.flattenToString());
        } catch (Throwable t) { return false; }
    }

    /**
     * Repairs notification access if it was granted once but the firmware cleared it, which some head
     * units do at shutdown. Works only if WRITE_SECURE_SETTINGS was granted over adb (optional).
     */
    void repairAccess() {
        if (access()) return;
        if (!Cfg.p(ctx).getBoolean("hadAccess", false)) return;
        if (ctx.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") != PackageManager.PERMISSION_GRANTED) return;
        try {
            String me = listenerName.flattenToString();
            String cur = Settings.Secure.getString(ctx.getContentResolver(), "enabled_notification_listeners");
            if (cur == null || !cur.contains(me)) {
                Settings.Secure.putString(ctx.getContentResolver(), "enabled_notification_listeners",
                    cur == null || cur.isEmpty() ? me : cur + ":" + me);
                Log.i(Ui.TAG, "notification access restored");
            }
        } catch (Throwable t) { Log.w(Ui.TAG, "repair access: " + t); }
    }

    /** Starts following media sessions, if access was given. Safe to call often. */
    void attach() {
        if (attached) { pick(); return; }
        recheckAccess();
        if (!access()) { repairAccess(); if (!access()) return; }
        Cfg.put(ctx, "hadAccess", true);
        try {
            msm = (MediaSessionManager) ctx.getSystemService(Context.MEDIA_SESSION_SERVICE);
            msm.addOnActiveSessionsChangedListener(sessions, listenerName, App.MAIN);
            setControllers(msm.getActiveSessions(listenerName));
            attached = true;
            Log.i(Ui.TAG, "media sessions attached");
        } catch (Throwable t) {
            Log.w(Ui.TAG, "media sessions: " + t);
        }
    }

    boolean attached() { return attached; }

    /** The session of an app, if it has one. Any thread (reads a copy of the list). */
    MediaController find(String pkg) {
        Object[] list = controllers.toArray();
        for (Object o : list) { MediaController c = (MediaController) o; if (c != null && pkg.equals(c.getPackageName())) return c; }
        return null;
    }

    private final MediaSessionManager.OnActiveSessionsChangedListener sessions = new MediaSessionManager.OnActiveSessionsChangedListener() {
        @Override public void onActiveSessionsChanged(List<MediaController> list) { setControllers(list); }
    };

    private final MediaController.Callback callback = new MediaController.Callback() {
        @Override public void onPlaybackStateChanged(PlaybackState state) { pick(); }
        @Override public void onMetadataChanged(MediaMetadata metadata) { pick(); }
        @Override public void onSessionDestroyed() {
            if (msm != null) {
                try { setControllers(msm.getActiveSessions(listenerName)); } catch (Throwable ignored) { }
            }
        }
    };

    private void setControllers(List<MediaController> list) {
        for (MediaController c : controllers) {
            try { c.unregisterCallback(callback); } catch (Throwable ignored) { }
        }
        controllers.clear();
        if (list != null) {
            for (MediaController c : list) {
                if (c == null || ctx.getPackageName().equals(c.getPackageName())) continue;
                controllers.add(c);
                try { c.registerCallback(callback, App.MAIN); } catch (Throwable ignored) { }
            }
        }
        pick();
    }

    /** The session to show: one that is playing, else the one shown before, else the most recent. */
    private void pick() {
        MediaController best = null;
        for (MediaController c : controllers) {
            PlaybackState s = c.getPlaybackState();
            if (s != null && isPlaying(s.getState())) { best = c; break; }
        }
        if (best == null && cur != null) {
            for (MediaController c : controllers) if (same(c, cur)) { best = c; break; }
        }
        if (best == null) {
            for (MediaController c : controllers) {
                if (c.getMetadata() != null) { best = c; break; }
            }
        }
        cur = best;
        read();
    }

    private static boolean same(MediaController a, MediaController b) {
        try { return a.getSessionToken().equals(b.getSessionToken()); } catch (Throwable t) { return a == b; }
    }

    static boolean isPlaying(int state) {
        return state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING
            || state == PlaybackState.STATE_FAST_FORWARDING || state == PlaybackState.STATE_REWINDING
            || state == PlaybackState.STATE_SKIPPING_TO_NEXT || state == PlaybackState.STATE_SKIPPING_TO_PREVIOUS
            || state == PlaybackState.STATE_CONNECTING;
    }

    private void read() {
        MediaController c = cur;
        if (c == null) {
            hasSession = false;
            if (legacyAt == 0 || SystemClock.elapsedRealtime() - legacyAt > 30 * 60 * 1000) {
                title = null; artist = null; album = null; pkg = null; appLabel = null; playing = false;
                setArt(null, null);
            }
            changed();
            return;
        }
        hasSession = true;
        pkg = c.getPackageName();
        appLabel = label(pkg);
        MediaMetadata m = c.getMetadata();
        String t = null, ar = null, al = null;
        Bitmap bmp = null;
        long dur = 0;
        if (m != null) {
            t = text(m, MediaMetadata.METADATA_KEY_DISPLAY_TITLE, MediaMetadata.METADATA_KEY_TITLE);
            ar = text(m, MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, MediaMetadata.METADATA_KEY_ARTIST);
            if (ar == null) ar = text(m, MediaMetadata.METADATA_KEY_ALBUM_ARTIST, MediaMetadata.METADATA_KEY_AUTHOR);
            al = text(m, MediaMetadata.METADATA_KEY_ALBUM, null);
            dur = m.getLong(MediaMetadata.METADATA_KEY_DURATION);
            bmp = m.getBitmap(MediaMetadata.METADATA_KEY_ART);
            if (bmp == null) bmp = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (bmp == null) bmp = m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
            if (bmp == null) {
                String uri = m.getString(MediaMetadata.METADATA_KEY_ART_URI);
                if (uri == null) uri = m.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI);
                if (uri == null) uri = m.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI);
                if (uri != null) loadArtUri(uri, pkg + "|" + t + "|" + ar);
            }
        }
        title = t; artist = ar; album = al;
        duration = dur > 0 ? dur : 0;
        PlaybackState s = c.getPlaybackState();
        if (s != null) {
            playing = isPlaying(s.getState());
            position = s.getPosition();
            positionAt = s.getLastPositionUpdateTime();
            if (positionAt <= 0) positionAt = SystemClock.elapsedRealtime();
            speed = s.getPlaybackSpeed() == 0 ? 1f : s.getPlaybackSpeed();
        } else {
            playing = false; position = 0; positionAt = SystemClock.elapsedRealtime();
        }
        String key = pkg + "|" + t + "|" + ar;
        // A new song while music plays (next, previous, or the next track starting): a short pop-up.
        if (t != null && !key.equals(lastSongKey)) {
            if (lastSongKey != null && playing) SongToast.show(ctx, t, ar, bmp);   // no cover yet: a music note, never the previous cover
            lastSongKey = key;
        }
        if (bmp != null) setArt(bmp, key + "|" + System.identityHashCode(bmp));
        else if (!key.equals(pendingUriKey)) setArt(null, key);
        changed();
    }

    private static String text(MediaMetadata m, String k1, String k2) {
        CharSequence cs = m.getText(k1);
        if ((cs == null || cs.length() == 0) && k2 != null) cs = m.getText(k2);
        return cs == null || cs.length() == 0 ? null : cs.toString();
    }

    String label(String p) {
        if (p == null) return null;
        try {
            PackageManager pm = ctx.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(p, 0);
            return pm.getApplicationLabel(ai).toString();
        } catch (Throwable t) { return null; }
    }

    /** Current playback position in ms. */
    long positionNow() {
        if (!playing) return position;
        long p = position + (long) ((SystemClock.elapsedRealtime() - positionAt) * speed);
        if (duration > 0 && p > duration) p = duration;
        return Math.max(0, p);
    }

    // ---- Artwork ---------------------------------------------------------------------------------

    private String pendingUriKey;

    private void setArt(Bitmap b, String key) {
        if (key != null && key.equals(artKey)) return;
        artKey = key;
        if (b == null) { artwork = null; artBlur = null; return; }
        artwork = scaled(b, 320);
        artBlur = blur(b);
    }

    private void loadArtUri(final String uri, final String key) {
        if (key.equals(pendingUriKey)) return;
        pendingUriKey = key;
        art.execute(new Runnable() {
            @Override public void run() {
                Bitmap b = null;
                try {
                    Uri u = Uri.parse(uri);
                    String scheme = u.getScheme();
                    if ("content".equals(scheme) || "android.resource".equals(scheme) || "file".equals(scheme)) {
                        InputStream in = ctx.getContentResolver().openInputStream(u);
                        if (in != null) { b = android.graphics.BitmapFactory.decodeStream(in); in.close(); }
                    }
                } catch (Throwable t) { /* not readable by us */ }
                final Bitmap result = b;
                App.MAIN.post(new Runnable() {
                    @Override public void run() {
                        if (!key.equals(pendingUriKey)) return;
                        if (result != null) { setArt(result, key + "|uri"); changed(); }
                    }
                });
            }
        });
    }

    static Bitmap scaled(Bitmap b, int max) {
        int w = b.getWidth(), h = b.getHeight();
        if (w <= max && h <= max) return b;
        float k = max / (float) Math.max(w, h);
        return Bitmap.createScaledBitmap(b, Math.max(1, Math.round(w * k)), Math.max(1, Math.round(h * k)), true);
    }

    /** A soft, dark copy of the artwork for the card background. */
    static Bitmap blur(Bitmap src) {
        try {
            final int n = 40;
            Bitmap small = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(small);
            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
            int w = src.getWidth(), h = src.getHeight(), side = Math.min(w, h);
            c.drawBitmap(src, new Rect((w - side) / 2, (h - side) / 2, (w + side) / 2, (h + side) / 2), new Rect(0, 0, n, n), p);
            int[] px = new int[n * n];
            small.getPixels(px, 0, n, 0, 0, n, n);
            for (int pass = 0; pass < 3; pass++) boxBlur(px, n, 4);
            small.setPixels(px, 0, n, 0, 0, n, n);
            return small;
        } catch (Throwable t) { return null; }
    }

    private static void boxBlur(int[] px, int n, int r) {
        int[] tmp = new int[px.length];
        for (int dir = 0; dir < 2; dir++) {
            int[] in = dir == 0 ? px : tmp, out = dir == 0 ? tmp : px;
            for (int a = 0; a < n; a++) {
                for (int b = 0; b < n; b++) {
                    int rs = 0, gs = 0, bs = 0, cnt = 0;
                    for (int k = -r; k <= r; k++) {
                        int bb = Math.max(0, Math.min(n - 1, b + k));
                        int v = dir == 0 ? in[a * n + bb] : in[bb * n + a];
                        rs += (v >> 16) & 255; gs += (v >> 8) & 255; bs += v & 255; cnt++;
                    }
                    int o = 0xFF000000 | ((rs / cnt) << 16) | ((gs / cnt) << 8) | (bs / cnt);
                    if (dir == 0) out[a * n + b] = o; else out[b * n + a] = o;
                }
            }
        }
    }

    // ---- Controls --------------------------------------------------------------------------------

    void playPause() {
        MediaController c = cur;
        if (c != null) {
            try {
                if (playing) c.getTransportControls().pause(); else c.getTransportControls().play();
                playing = !playing; changed();
                return;
            } catch (Throwable ignored) { }
        }
        key(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
    }

    void next() {
        MediaController c = cur;
        if (c != null) { try { c.getTransportControls().skipToNext(); return; } catch (Throwable ignored) { } }
        key(KeyEvent.KEYCODE_MEDIA_NEXT);
    }

    void previous() {
        MediaController c = cur;
        if (c != null) { try { c.getTransportControls().skipToPrevious(); return; } catch (Throwable ignored) { } }
        key(KeyEvent.KEYCODE_MEDIA_PREVIOUS);
    }

    /** Without a session to talk to, send the media key the way a steering-wheel button would. */
    private void key(int code) {
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            long t = SystemClock.uptimeMillis();
            am.dispatchMediaKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0));
            am.dispatchMediaKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0));
        } catch (Throwable t) { Log.w(Ui.TAG, "media key: " + t); }
    }

    /** The player's own screen, if it published one. */
    boolean openPlayer() {
        MediaController c = cur;
        if (c != null && c.getSessionActivity() != null) {
            try { c.getSessionActivity().send(); return true; } catch (Throwable ignored) { }
        }
        return false;
    }

    // ---- Legacy broadcasts -----------------------------------------------------------------------

    private long legacyAt;

    private final BroadcastReceiver legacy = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (cur != null) return; // a media session is more complete
            try {
                String t = i.getStringExtra("track");
                String a = i.getStringExtra("artist");
                if (t == null && i.getExtras() != null) {
                    Object o = i.getExtras().get("track");
                    if (o != null) t = o.toString();
                }
                if (t == null && a == null && i.hasExtra("playing")) {
                    playing = i.getBooleanExtra("playing", playing);
                } else {
                    title = t; artist = a; album = i.getStringExtra("album");
                    if (i.hasExtra("playing")) playing = i.getBooleanExtra("playing", true);
                    else if (i.hasExtra("isPlaying")) playing = i.getBooleanExtra("isPlaying", true);
                    else playing = true;
                    duration = Math.max(0, i.getLongExtra("duration", 0));
                    position = Math.max(0, i.getLongExtra("position", 0));
                    positionAt = SystemClock.elapsedRealtime();
                    pkg = null; appLabel = null;
                    setArt(null, "legacy|" + t);
                }
                legacyAt = SystemClock.elapsedRealtime();
                changed();
            } catch (Throwable ignored) { }
        }
    };
}
