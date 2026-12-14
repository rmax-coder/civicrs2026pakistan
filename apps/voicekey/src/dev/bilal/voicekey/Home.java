package dev.bilal.voicekey;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.os.Bundle;
import android.util.Log;

/**
 * Boot anchor for firmware that force-stops third-party apps at shutdown and then refuses to re-bind
 * their services (seen on V1.28 / Android 11): the system always starts the default Home activity at
 * boot, stopped or not. This invisible Home starts the key service and hands over to the real launcher.
 */
public class Home extends Activity {
    static final String PREFERRED = "com.android.launcher3";

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        try { startForegroundService(new Intent(this, KeyService.class)); }
        catch (Exception e) { Log.e(KeyService.TAG, "home: service start failed", e); }
        try {
            ComponentName target = launcher();
            if (target != null) {
                startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setComponent(target)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
            } else {
                startActivity(new Intent(android.provider.Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
        } catch (Exception e) { Log.e(KeyService.TAG, "home: launcher start failed", e); }
        finish();
        overridePendingTransition(0, 0);
    }

    /** The launcher to show: the one named in prefs ("launcher"), else Launcher3, else any other Home app. */
    ComponentName launcher() {
        String saved = getSharedPreferences("vk", 0).getString("launcher", null);
        ComponentName first = null;
        for (ResolveInfo r : getPackageManager().queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)) {
            if (r.activityInfo == null || getPackageName().equals(r.activityInfo.packageName)) continue;
            ComponentName c = new ComponentName(r.activityInfo.packageName, r.activityInfo.name);
            if (saved != null && saved.equals(c.getPackageName())) return c;
            if (PREFERRED.equals(c.getPackageName()) && saved == null) return c;
            if (first == null && !"com.android.settings".equals(c.getPackageName())) first = c;
        }
        return first;
    }
}
