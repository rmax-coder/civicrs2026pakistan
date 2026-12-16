package pk.civicplay;

import android.app.Notification;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;

/**
 * The next turn while Google Maps is navigating, for the Home screen map.
 *
 * Google Maps does not share its route with other apps, but during navigation it shows an ongoing
 * notification with the next manoeuvre: an arrow picture, the distance ("300 m") and the instruction
 * ("Turn left onto Jinnah Avenue"), and the time and distance left. This reads that notification,
 * which the launcher may see because it has notification access. Main thread only.
 */
final class NavGuide {
    private NavGuide() { }

    static final String MAPS = "com.google.android.apps.maps";

    static volatile boolean active;
    static String title, text, sub;
    static Bitmap arrow;
    static long updatedAt;

    /** True for the notification Google Maps shows while navigating. */
    static boolean isNavigation(StatusBarNotification n) {
        if (n == null || !MAPS.equals(n.getPackageName())) return false;
        Notification no = n.getNotification();
        if (no == null) return false;
        if (Notification.CATEGORY_NAVIGATION.equals(no.category)) return true;
        return (no.flags & Notification.FLAG_ONGOING_EVENT) != 0 && no.extras != null
            && no.extras.getCharSequence(Notification.EXTRA_TITLE) != null;
    }

    static void posted(Context c, StatusBarNotification n) {
        if (!isNavigation(n)) return;
        Notification no = n.getNotification();
        Bundle x = no.extras;
        title = str(x.getCharSequence(Notification.EXTRA_TITLE));
        text = str(x.getCharSequence(Notification.EXTRA_TEXT));
        if (text == null) text = str(x.getCharSequence(Notification.EXTRA_BIG_TEXT));
        sub = str(x.getCharSequence(Notification.EXTRA_SUB_TEXT));
        Bitmap b = null;
        try {
            Icon ic = no.getLargeIcon();
            if (ic != null) b = toBitmap(ic.loadDrawable(c));
        } catch (Throwable ignored) { }
        if (b == null) {
            try {
                Object o = x.get(Notification.EXTRA_LARGE_ICON);
                if (o instanceof Bitmap) b = (Bitmap) o;
                else if (o instanceof Icon) b = toBitmap(((Icon) o).loadDrawable(c));
            } catch (Throwable ignored) { }
        }
        arrow = b;
        android.util.Log.i(Ui.TAG, "maps turn: " + title + " / " + text + (b == null ? " (no arrow)" : " arrow " + b.getWidth() + "x" + b.getHeight()));
        updatedAt = SystemClock.uptimeMillis();
        active = title != null || text != null;
    }

    static void removed(StatusBarNotification n) {
        if (n == null || !MAPS.equals(n.getPackageName())) return;
        Notification no = n.getNotification();
        if (no != null && !Notification.CATEGORY_NAVIGATION.equals(no.category)
            && (no.flags & Notification.FLAG_ONGOING_EVENT) == 0) return;
        active = false;
        title = text = sub = null;
        Route.mapsEnded();
        arrow = null;
    }

    private static String str(CharSequence s) {
        if (s == null) return null;
        String t = s.toString().trim();
        return t.isEmpty() ? null : t;
    }

    private static Bitmap toBitmap(Drawable d) {
        if (d == null) return null;
        if (d instanceof BitmapDrawable && ((BitmapDrawable) d).getBitmap() != null) return ((BitmapDrawable) d).getBitmap();
        int w = Math.max(1, d.getIntrinsicWidth()), h = Math.max(1, d.getIntrinsicHeight());
        if (w > 512 || h > 512) { w = 192; h = 192; }
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        d.setBounds(0, 0, w, h);
        d.draw(c);
        return b;
    }
}
