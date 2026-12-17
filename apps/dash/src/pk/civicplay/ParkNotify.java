package pk.civicplay;

import android.content.Context;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * "Car parked" on the owner's phone: when the car is switched off while standing still, sends the
 * spot to a private ntfy.sh topic (the free ntfy app on the phone shows it; tapping opens Google
 * Maps there). Only the position, the road name and the time are sent. Needs internet at that moment.
 */
final class ParkNotify {
    private ParkNotify() { }

    static final String SERVER = "https://ntfy.sh/";
    private static long lastSent;

    /** The screen went off (the car being switched off, or the screen button). */
    static void carOff(Context ctx, boolean ignition) {
        final Context c = ctx.getApplicationContext();
        if (Cfg.parkAlert(c) != 1 || Cfg.ntfyTopic(c).isEmpty()) return;
        Nav n = Nav.get(c);
        if (!n.hasFix) return;
        Nav.State st = new Nav.State();
        n.predict(SystemClock.elapsedRealtimeNanos(), st);
        if (!ignition && st.live && st.speed * 3.6f > 5f) return;   // still driving: only the screen went off
        long now = SystemClock.elapsedRealtime();
        if (lastSent != 0 && now - lastSent < 120_000) return;
        lastSent = now;
        send(c, n.fixLat, n.fixLon, n.road, false);
    }

    /** Posts any message to the phone's ntfy topic on a background thread (a few tries). */
    static void post(final Context c, final String title, final String body, final String click, final String tags, final String priority) {
        final String topic = Cfg.ntfyTopic(c);
        if (topic.isEmpty()) return;
        PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
        final PowerManager.WakeLock wl = pm == null ? null : pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "civicplay:ntfy");
        if (wl != null) wl.acquire(20_000);
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    for (int attempt = 0; attempt < 3; attempt++) {
                        try {
                            HttpURLConnection h = (HttpURLConnection) new URL(SERVER + topic).openConnection();
                            h.setConnectTimeout(6000); h.setReadTimeout(6000);
                            h.setRequestMethod("POST"); h.setDoOutput(true);
                            h.setRequestProperty("Title", title);
                            if (tags != null) h.setRequestProperty("Tags", tags);
                            if (click != null) h.setRequestProperty("Click", click);
                            if (priority != null) h.setRequestProperty("Priority", priority);
                            try (OutputStream o = h.getOutputStream()) { o.write(body.getBytes(StandardCharsets.UTF_8)); }
                            int code = h.getResponseCode();
                            h.disconnect();
                            if (code >= 200 && code < 300) { Log.e(Ui.TAG, "ntfy: sent " + title); return; }
                            Log.e(Ui.TAG, "ntfy: " + code);
                        } catch (Throwable t) { Log.e(Ui.TAG, "ntfy: " + t); }
                        try { Thread.sleep(1500); } catch (InterruptedException ignored) { }
                    }
                } finally {
                    if (wl != null && wl.isHeld()) wl.release();
                }
            }
        }, "ntfy").start();
    }

    /** Sends the notification on a background thread, keeping the unit awake until it is out. */
    static void send(final Context c, final double lat, final double lon, final String road, final boolean test) {
        final String topic = Cfg.ntfyTopic(c);
        if (topic.isEmpty()) return;
        PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
        final PowerManager.WakeLock wl = pm == null ? null : pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "civicplay:park");
        if (wl != null) wl.acquire(20_000);
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    String time = new SimpleDateFormat("h:mm a", Locale.US).format(new Date());
                    String where = road != null && !road.isEmpty() ? road : String.format(Locale.US, "%.5f, %.5f", lat, lon);
                    String body = (test ? "Test: " : "") + "Parked on " + where + " at " + time + ". Tap to open the spot in Google Maps.";
                    String maps = String.format(Locale.US, "https://maps.google.com/?q=%.6f,%.6f", lat, lon);
                    for (int attempt = 0; attempt < 3; attempt++) {
                        try {
                            HttpURLConnection h = (HttpURLConnection) new URL(SERVER + topic).openConnection();
                            h.setConnectTimeout(6000);
                            h.setReadTimeout(6000);
                            h.setRequestMethod("POST");
                            h.setDoOutput(true);
                            h.setRequestProperty("Title", test ? "CivicPlay test" : "Car parked");
                            h.setRequestProperty("Tags", "red_car");
                            h.setRequestProperty("Click", maps);
                            try (OutputStream o = h.getOutputStream()) { o.write(body.getBytes(StandardCharsets.UTF_8)); }
                            int code = h.getResponseCode();
                            h.disconnect();
                            if (code >= 200 && code < 300) { Log.e(Ui.TAG, "park: sent"); return; }
                            Log.e(Ui.TAG, "park: ntfy " + code);
                        } catch (Throwable t) { Log.e(Ui.TAG, "park: " + t); }
                        try { Thread.sleep(1500); } catch (InterruptedException ignored) { }
                    }
                } finally {
                    if (wl != null && wl.isHeld()) wl.release();
                }
            }
        }, "park").start();
    }
}
