package pk.civicplay;

import android.content.Context;
import android.content.SharedPreferences;

/** User settings, all stored in one preferences file. */
final class Cfg {
    private Cfg() { }

    static final String MAPS = "com.google.android.apps.maps";
    static final String YT_MUSIC = "com.google.android.apps.youtube.music";

    static SharedPreferences p(Context c) { return App.prefs(c); }

    /** 0 = dark from 4 PM until sunrise (default), 1 = always dark, 2 = always light, 3 = dark from sunset to sunrise. */
    static int mapStyle(Context c) { return p(c).getInt("mapStyle", 0); }
    static boolean northUp(Context c) { return p(c).getBoolean("northUp", false); }
    /** 0 = normal map text, 1 = large. */
    static int mapText(Context c) { return p(c).getInt("mapText", 0); }
    static boolean mph(Context c) { return p(c).getBoolean("mph", false); }
    /** Speed warning in km/h, 0 = off. */
    static int warn(Context c) { return p(c).getInt("warn", 0); }
    /** 0 = system, 1 = 12-hour, 2 = 24-hour. */
    static int clock(Context c) { return p(c).getInt("clock", 0); }
    static int wallpaper(Context c) { return p(c).getInt("wall", 0); }
    static boolean immersive(Context c) { return p(c).getBoolean("immersive", true); }
    /** Driver side. Pakistan drives on the left, so the driver sits on the right: the dock goes there by default. */
    static boolean driverRight(Context c) { return p(c).getBoolean("driverRight", true); }
    static String navApp(Context c) { return p(c).getString("navPkg", MAPS); }
    static String musicApp(Context c) { return p(c).getString("musicPkg", YT_MUSIC); }
    static int gaugeMax(Context c) { return p(c).getInt("gaugeMax", 200); }
    /** Speed (km/h) that triggers a notification; 0 turns it off. */
    static int speedAlert(Context c) { return p(c).getInt("speedAlert", 100); }
    /** Where the dock's Home and Work buttons navigate to. "Home" and "Work" mean the places saved in Google Maps. */
    static String homeDest(Context c) { return p(c).getString("homeDest", "Home"); }
    static String workDest(Context c) { return p(c).getString("workDest", "Work"); }
    static final String YOUTUBE = "com.google.android.youtube", NETFLIX = "com.netflix.mediaclient";

    /** "Hey Claude": on/off and the owner's Anthropic API key (stored only on the unit). */
    static boolean claudeOn(Context c) { return p(c).getBoolean("claudeOn", true); }
    static String claudeKey(Context c) { return p(c).getString("claudeKey", null); }

    /** Recently used apps in the dock. Off by default: the dock is just the clock, status and Home button. */
    static boolean dockApps(Context c) { return p(c).getBoolean("dockApps", false); }

    /** Changes every time a setting is saved, so screens know to refresh. */
    static int version(Context c) { return p(c).getInt("ver", 0); }

    /** How much darker the whole screen is made, in percent (0 = off). See Dimmer. */
    static int dim(Context c) { return p(c).getInt("dim", 40); }

    /** Sound preset (index into AudioTuner.PRESETS); 2 = Premium by default. */
    static int sound(Context c) { return p(c).getInt("sound", 2); }

    /** 1: soften the sound tuning near full volume so the amplifier does not clip; 0: full boost always. */
    static int volGuard(Context c) { return p(c).getInt("volGuard", 1); }

    /** 1: send "car parked" to the phone (ntfy) when switched off; 0: off. */
    static int parkAlert(Context c) { return p(c).getInt("parkAlert", 1); }
    /** 1: the over-speed alert also goes to the phone (ntfy); 0: on the screen only. */
    static int speedPhone(Context c) { return p(c).getInt("speedPhone", 1); }
    /** 1: CivicPlay takes the Source button from the car's own software (YouTube Music only); 0: off. */
    static int sourceTakeover(Context c) { return p(c).getInt("sourceTakeover", 1); }
    /** Priority CivicPlay registers the Source key at with the car service (higher goes first). */
    static int sourcePriority(Context c) { return p(c).getInt("sourcePrio", 10); }
    /** The private ntfy topic the phone subscribes to; empty until set. */
    static String ntfyTopic(Context c) { return p(c).getString("ntfyTopic", ""); }

    /** Fuel estimate calibration in percent (100 = as modelled). */
    static int fuelScale(Context c) { return p(c).getInt("fuelScale", 100); }

    /** A saved spot ("home" or "work") for the route line: where the car was when it was saved. */
    static boolean hasSpot(Context c, String name) { return p(c).contains(name + "SpotLat"); }
    static double[] spot(Context c, String name) {
        return new double[]{Double.longBitsToDouble(p(c).getLong(name + "SpotLat", 0)), Double.longBitsToDouble(p(c).getLong(name + "SpotLon", 0))};
    }
    static void setSpot(Context c, String name, double lat, double lon) {
        p(c).edit().putLong(name + "SpotLat", Double.doubleToLongBits(lat)).putLong(name + "SpotLon", Double.doubleToLongBits(lon))
            .putInt("ver", p(c).getInt("ver", 0) + 1).apply();
    }

    static void put(Context c, String key, Object v) {
        SharedPreferences.Editor e = p(c).edit();
        if (v instanceof Boolean) e.putBoolean(key, (Boolean) v);
        else if (v instanceof Integer) e.putInt(key, (Integer) v);
        else if (v instanceof Float) e.putFloat(key, (Float) v);
        else if (v instanceof Long) e.putLong(key, (Long) v);
        else if (v == null) e.remove(key);
        else e.putString(key, v.toString());
        e.putInt("ver", p(c).getInt("ver", 0) + 1);
        e.apply();
    }
}
