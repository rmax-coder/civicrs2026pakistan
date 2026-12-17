package pk.civicplay;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;

/**
 * Notifies once each time the car goes above the speed set in settings (100 km/h by default). It
 * re-arms only after slowing below 5 km/h less, so speed hovering around the limit does not
 * notify over and over.
 */
final class SpeedAlert {
    private SpeedAlert() { }

    private static boolean armed = true;
    private static long lastAt;
    private static final String CHANNEL = "speed_silent";

    static void check(Context c, float kmh) {
        int limit = Cfg.speedAlert(c);
        if (limit <= 0) { armed = true; return; }
        if (kmh < limit - 5) { armed = true; return; }
        if (!armed || kmh < limit) return;
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastAt < 30_000) return;
        armed = false;
        lastAt = now;
        notify(c, Math.round(kmh), limit);
        if (Cfg.speedPhone(c) == 1) {   // and to the phone, for when someone else is driving
            Nav n = Nav.get(c);
            String time = new java.text.SimpleDateFormat("h:mm a", java.util.Locale.US).format(new java.util.Date());
            String where = n.road != null && !n.road.isEmpty() ? " on " + n.road : "";
            ParkNotify.post(c, "Speed " + Math.round(kmh) + " km/h",
                "Above " + limit + " km/h" + where + " at " + time + ". Tap to see where.",
                String.format(java.util.Locale.US, "https://maps.google.com/?q=%.6f,%.6f", n.fixLat, n.fixLon),
                "warning", "high");
        }
    }

    private static void notify(Context c, int kmh, int limit) {
        try {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            // Silent: shown on screen, no sound or vibration.
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Speed alert (silent)", NotificationManager.IMPORTANCE_HIGH);
            ch.setSound(null, null);
            ch.enableVibration(false);
            nm.createNotificationChannel(ch);
            try { nm.deleteNotificationChannel("speed"); } catch (Throwable ignored) { }   // the old, noisy one
            Notification n = new Notification.Builder(c, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle("Speed " + kmh + " km/h")
                .setContentText("You are above " + limit + " km/h. Please slow down.")
                .setAutoCancel(true)
                .build();
            nm.notify(41, n);
        } catch (Throwable t) {
            android.util.Log.w(Ui.TAG, "speed alert: " + t);
        }
    }
}
