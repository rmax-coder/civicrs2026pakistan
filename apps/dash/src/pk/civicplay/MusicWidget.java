package pk.civicplay;

import android.appwidget.AppWidgetHost;
import android.appwidget.AppWidgetHostView;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.ComponentName;
import android.content.Context;
import android.util.Log;
import android.view.View;

/**
 * YouTube Music's own home-screen widget (cover, song, controls), hosted on the Dashboard the way any
 * launcher hosts widgets. Binding a widget needs permission once: over adb with
 * "appwidget grantbind --package pk.civicplay". Main thread only.
 */
final class MusicWidget {
    private MusicWidget() { }

    static final ComponentName PROVIDER = new ComponentName("com.google.android.apps.youtube.music",
        "com.google.android.apps.youtube.music.player.widget.MusicWidgetProvider");
    private static AppWidgetHost host;

    static void startListening(Context c) { try { host(c).startListening(); } catch (Throwable ignored) { } }
    static void stopListening(Context c) { try { host(c).stopListening(); } catch (Throwable ignored) { } }

    private static AppWidgetHost host(Context c) {
        if (host == null) host = new AppWidgetHost(c.getApplicationContext(), 2026);
        return host;
    }

    /** The widget's view, or null if YouTube Music has no widget or binding is not allowed yet. */
    static View create(Context ctx) {
        Context c = ctx.getApplicationContext();
        try {
            AppWidgetManager m = AppWidgetManager.getInstance(c);
            AppWidgetProviderInfo info = null;
            for (AppWidgetProviderInfo i : m.getInstalledProviders()) if (PROVIDER.equals(i.provider)) { info = i; break; }
            if (info == null) { Log.e(Ui.TAG, "music widget: YouTube Music has no widget"); return null; }
            int id = Cfg.p(c).getInt("ytWidget", -1);
            if (id == -1 || m.getAppWidgetInfo(id) == null) {
                if (id != -1) host(c).deleteAppWidgetId(id);
                id = host(c).allocateAppWidgetId();
                if (!m.bindAppWidgetIdIfAllowed(id, PROVIDER)) {
                    host(c).deleteAppWidgetId(id);
                    Log.e(Ui.TAG, "music widget: binding not allowed yet");
                    return null;
                }
                Cfg.p(c).edit().putInt("ytWidget", id).apply();
            }
            AppWidgetHostView v = host(c).createView(c, id, info);
            v.setAppWidget(id, info);
            Log.e(Ui.TAG, "music widget: on, id " + id);
            return v;
        } catch (Throwable t) {
            Log.e(Ui.TAG, "music widget: " + t);
            return null;
        }
    }
}
