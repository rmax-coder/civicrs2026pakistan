package pk.civicplay;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.SystemClock;
import android.util.Log;

/**
 * Keeps the steering-wheel buttons working. They belong to a separate app, Voice Key
 * (dev.bilal.voicekey), which this launcher never changes.
 *
 * Voice Key used to be the Home app so that the system would start it at every boot. Once this
 * launcher is the Home app instead, it takes over that job: whenever it starts or comes back to the
 * front it sends Voice Key's own start-up receiver an explicit broadcast. That receiver only starts
 * Voice Key's key service, and starting it again while it runs does nothing, so this is harmless.
 */
final class Buttons {
    private Buttons() { }

    static final String PKG = "dev.bilal.voicekey";
    static final String RECEIVER = "dev.bilal.voicekey.Boot";
    private static long lastWake;

    static boolean installed(Context c) {
        try {
            c.getPackageManager().getPackageInfo(PKG, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) { return false; }
        catch (Throwable t) { return false; }
    }

    static boolean enabled(Context c) {
        try { return c.getPackageManager().getApplicationInfo(PKG, 0).enabled; } catch (Throwable t) { return false; }
    }

    static void wake(Context c, String why) {
        long now = SystemClock.elapsedRealtime();
        if (lastWake != 0 && now - lastWake < 15000) return;
        if (!installed(c)) return;
        lastWake = now;
        try {
            c.sendBroadcast(new Intent("pk.civicplay.WAKE_BUTTONS")
                .setComponent(new ComponentName(PKG, RECEIVER))
                .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES | Intent.FLAG_RECEIVER_FOREGROUND));
            Log.i(Ui.TAG, "steering-wheel button service woken (" + why + ")");
        } catch (Throwable t) {
            Log.w(Ui.TAG, "button wake failed: " + t);
        }
    }

    private static boolean fallbackUsed;

    /**
     * A few seconds after a wake, checks that Voice Key's key service is really running (it always
     * shows a foreground notification). If it is not, or if that cannot be checked right after a
     * cold boot, starts it through Voice Key's own invisible start activity instead. Once per boot.
     */
    static void verifySoon(final Context c) {
        if (fallbackUsed || !installed(c)) return;
        App.MAIN.postDelayed(new Runnable() {
            @Override public void run() {
                if (fallbackUsed) return;
                Boolean running = MediaListener.hasNotificationFrom(PKG);
                boolean coldBoot = SystemClock.elapsedRealtime() < 5 * 60 * 1000;
                if (Boolean.FALSE.equals(running) || (running == null && coldBoot)) {
                    fallbackUsed = true;
                    Log.i(Ui.TAG, "button service " + (running == null ? "unknown at boot" : "not running") + ": starting it directly");
                    startActivity(c);
                }
            }
        }, 6000);
    }

    /** Last resort if the broadcast route is ever blocked: Voice Key's invisible start activity. */
    static void startActivity(Context c) {
        if (!installed(c)) return;
        try {
            c.startActivity(new Intent(Intent.ACTION_MAIN).setComponent(new ComponentName(PKG, PKG + ".Start"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
        } catch (Throwable t) { Log.w(Ui.TAG, "button start failed: " + t); }
    }
}
