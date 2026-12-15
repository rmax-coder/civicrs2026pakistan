package pk.civicplay;

import android.service.notification.NotificationListenerService;
import android.util.Log;

/**
 * Exists so Android lets this launcher read other apps' media sessions ("notification access").
 * Notifications themselves are ignored. The system also re-binds this service at boot, which gives
 * the app an early start: it uses that to wake the steering-wheel button service.
 */
public class MediaListener extends NotificationListenerService {
    static volatile MediaListener connected;

    @Override public void onListenerDisconnected() { connected = null; }
    @Override public void onDestroy() { connected = null; super.onDestroy(); }

    /** True if the given app currently shows a notification (a foreground service always does). */
    static Boolean hasNotificationFrom(String pkg) {
        MediaListener l = connected;
        if (l == null) return null;
        try {
            for (android.service.notification.StatusBarNotification n : l.getActiveNotifications()) {
                if (pkg.equals(n.getPackageName())) return Boolean.TRUE;
            }
            return Boolean.FALSE;
        } catch (Throwable t) { return null; }
    }

    @Override public void onListenerConnected() {
        connected = this;
        Log.i(Ui.TAG, "notification listener connected");
        try {
            Media.get(this).attach();
            Buttons.wake(this, "listener");
        } catch (Throwable t) { Log.e(Ui.TAG, "listener connect", t); }
    }
}
