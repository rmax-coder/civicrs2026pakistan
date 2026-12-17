package pk.civicplay;

import android.content.ContentResolver;
import android.content.Context;
import android.provider.Settings;
import android.util.Log;

/**
 * Keeps CivicPlay's Recent-apps key helper (MenuKeyService) switched on. This firmware clears the
 * accessibility settings at shutdown, so it is added back at every start, after anything already
 * there (Voice Key's helper stays). Needs WRITE_SECURE_SETTINGS, granted over adb.
 */
final class MenuKey {
    private MenuKey() { }

    static void ensureEnabled(Context c) {
        try {
            String me = c.getPackageName() + "/" + MenuKeyService.class.getName();
            ContentResolver cr = c.getContentResolver();
            String cur = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (cur == null) cur = "";
            if (cur.contains(me) && MenuKeyService.connected) return;
            // Listed but not connected (e.g. stuck after an update): take it out, then put it back.
            String others = cur.replace(":" + me, "").replace(me + ":", "").replace(me, "");
            if (cur.contains(me)) {
                Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, others);
                Thread.sleep(400);
            }
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, others.isEmpty() ? me : others + ":" + me);
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1);
            Log.e(Ui.TAG, "menu key: helper switched on");
        } catch (Throwable t) { Log.e(Ui.TAG, "menu key: " + t); }
    }
}
