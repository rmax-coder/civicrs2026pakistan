package pk.civicplay;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.Address;
import android.location.Geocoder;
import android.location.GnssStatus;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Position and speed from the head unit's GPS.
 *
 * The GPS chip delivers a fix a few times a second at best (often once a second). The screen is
 * redrawn 60 times a second, so between fixes this class predicts where the car is now from the last
 * fix's position, speed, acceleration and turn rate, using the time the fix was measured (which also
 * removes the chip's reporting delay). When a new fix arrives, the difference between the prediction
 * and the fix is faded out over a fraction of a second instead of jumping.
 */
final class Nav implements LocationListener {
    interface Listener { void onNavChanged(); }

    static final class State {
        boolean valid;      // a position is known (possibly old)
        boolean live;       // from a GPS fix in the last few seconds
        double lat, lon;
        float speed;        // m/s
        float bearing;      // degrees
        float accuracy;     // m
    }

    static final double R = 6371008.8;
    static final float MOVING = 0.7f;          // m/s; below this the car is treated as stopped
    static final float MAX_EXTRAPOLATE = 2.0f; // s; a 1 Hz GPS fix can arrive late without the map stopping
    static final float TAU = 0.45f;            // s, fade time for the prediction error
    static final double DEFAULT_LAT = 31.5204, DEFAULT_LON = 74.3587; // Lahore, until the first fix

    private static Nav I;
    static Nav get(Context c) {
        if (I == null) I = new Nav(c.getApplicationContext());
        return I;
    }

    final Context ctx;
    private LocationManager lm;
    private boolean started;
    private final List<Listener> listeners = new ArrayList<>();

    // Current fix model.
    boolean hasFix;
    long fixNanos;
    double fixLat, fixLon;
    float fixSpeed, fixBearing, fixAccel, fixTurn, fixAccuracy;
    double altitude; boolean hasAltitude;
    String fixProvider = "";
    long lastGpsNanos;

    // Error fade between the old prediction and the new fix.
    private double offN, offE;
    private float offSpeed, offBearing;
    private long offNanos;

    // Last known position for the map before any fix.
    double lastLat, lastLon;

    // Signal statistics.
    int satsUsed, satsSeen;
    float rateHz;
    private float avgInterval = 0;

    // Trip.
    double tripMeters;
    /** Distance driven today and this week (Monday to Sunday), kept across restarts. */
    double dayMeters, weekMeters;
    private int dayKey, weekKey;
    float tripMax;
    long tripMovingMs;
    private long lastSave;

    // Road name from the geocoder.
    String road;
    private double roadLat, roadLon;
    private long roadAt;
    private boolean roadBusy;
    private final ExecutorService geo = Executors.newSingleThreadExecutor();

    private Nav(Context c) {
        ctx = c;
        SharedPreferences p = Cfg.p(c);
        lastLat = Double.longBitsToDouble(p.getLong("lastLat", Double.doubleToLongBits(DEFAULT_LAT)));
        lastLon = Double.longBitsToDouble(p.getLong("lastLon", Double.doubleToLongBits(DEFAULT_LON)));
        dayKey = p.getInt("dayKey", 0); weekKey = p.getInt("weekKey", 0);
        dayMeters = p.getFloat("dayMeters", 0); weekMeters = p.getFloat("weekMeters", 0);
        rollOver();
        long last = p.getLong("tripLast", 0);
        if (System.currentTimeMillis() - last < 3 * 3600 * 1000L) {
            tripMeters = p.getFloat("tripMeters", 0);
            tripMax = p.getFloat("tripMax", 0);
            tripMovingMs = p.getLong("tripMoving", 0);
        }
    }

    /** Starts today's and this week's counts afresh when the day or the week has changed. */
    void rollOver() {
        java.util.Calendar c = java.util.Calendar.getInstance();
        int d = c.get(java.util.Calendar.YEAR) * 1000 + c.get(java.util.Calendar.DAY_OF_YEAR);
        c.setFirstDayOfWeek(java.util.Calendar.MONDAY);
        c.setMinimalDaysInFirstWeek(4);
        int w = c.getWeekYear() * 100 + c.get(java.util.Calendar.WEEK_OF_YEAR);
        if (d != dayKey) { dayKey = d; dayMeters = 0; }
        if (w != weekKey) { weekKey = w; weekMeters = 0; }
    }

    void addListener(Listener l) { if (!listeners.contains(l)) listeners.add(l); }
    void removeListener(Listener l) { listeners.remove(l); }

    // These ask the system over IPC, and the map wants them every frame: keep each answer for 2 s.
    private boolean cPermitted, cGpsOn, cHasGps;
    private long cAt = -1;

    private void refreshChecks() {
        long now = SystemClock.uptimeMillis();
        if (cAt >= 0 && now - cAt < 2000) return;
        cAt = now;
        cPermitted = ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        try {
            if (lm == null) lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
            cHasGps = lm != null && lm.getAllProviders().contains(LocationManager.GPS_PROVIDER);
            cGpsOn = cHasGps && lm.isProviderEnabled(LocationManager.GPS_PROVIDER);
        } catch (Throwable t) { cHasGps = false; cGpsOn = false; }
    }

    void recheck() { cAt = -1; }

    boolean permitted() { refreshChecks(); return cPermitted; }
    boolean gpsOn() { refreshChecks(); return cGpsOn; }
    boolean hasGpsHardware() { refreshChecks(); return cHasGps; }

    @SuppressWarnings("MissingPermission")
    void start() {
        recheck();
        if (started || !permitted()) return;
        try {
            lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) return;
            List<String> all = lm.getAllProviders();
            if (all.contains(LocationManager.GPS_PROVIDER)) {
                // minTime 0: every fix the chip produces.
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 0L, 0f, this, Looper.getMainLooper());
            }
            if (all.contains(LocationManager.NETWORK_PROVIDER)) {
                try { lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 5000L, 0f, this, Looper.getMainLooper()); }
                catch (Throwable t) { Log.w(Ui.TAG, "network location: " + t); }
            }
            try { lm.registerGnssStatusCallback(gnss, App.MAIN); } catch (Throwable t) { Log.w(Ui.TAG, "gnss status: " + t); }
            started = true;
            Location best = null;
            for (String p : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER}) {
                try {
                    Location l = all.contains(p) ? lm.getLastKnownLocation(p) : null;
                    if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
                } catch (Throwable ignored) { }
            }
            if (best != null) { lastLat = best.getLatitude(); lastLon = best.getLongitude(); }
            Log.i(Ui.TAG, "location started; providers " + all);
        } catch (Throwable t) {
            Log.e(Ui.TAG, "location start failed", t);
        }
    }

    private final GnssStatus.Callback gnss = new GnssStatus.Callback() {
        @Override public void onSatelliteStatusChanged(GnssStatus s) {
            int used = 0, n = s.getSatelliteCount();
            for (int i = 0; i < n; i++) if (s.usedInFix(i)) used++;
            satsUsed = used;
            satsSeen = n;
        }
        @Override public void onStopped() { satsUsed = 0; }
    };

    // ---- Fixes -----------------------------------------------------------------------------------

    private final State before = new State();

    @Override public void onLocationChanged(Location l) {
        try { accept(l); } catch (Throwable t) { Log.e(Ui.TAG, "fix", t); }
    }

    void accept(Location l) {
        long arrival = SystemClock.elapsedRealtimeNanos();
        long t = l.getElapsedRealtimeNanos();
        // Some GPS drivers fill this in badly. Trust it only if it is a little in the past.
        if (t <= 0 || t > arrival + 100_000_000L || arrival - t > 2_500_000_000L) t = arrival;
        boolean gps = LocationManager.GPS_PROVIDER.equals(l.getProvider());
        if (!gps && arrival - lastGpsNanos < 10_000_000_000L && lastGpsNanos != 0) return; // GPS is live: ignore network
        boolean had = hasFix && arrival - fixNanos < 3_000_000_000L;
        if (had) predict(arrival, before);

        float dtFix = hasFix ? (t - fixNanos) / 1e9f : 0f;
        boolean sequential = hasFix && dtFix > 0.02f && dtFix < 4f;
        if (gps && hasFix && dtFix <= 0.0f && LocationManager.GPS_PROVIDER.equals(fixProvider)) return; // duplicate

        float moved = 0;
        if (hasFix) {
            float[] res = new float[2];
            Location.distanceBetween(fixLat, fixLon, l.getLatitude(), l.getLongitude(), res);
            moved = res[0];
        }
        float speed;
        if (l.hasSpeed()) speed = l.getSpeed();
        else if (sequential) speed = moved / dtFix;
        else speed = 0;
        if (!gps) speed = 0;

        float bearing = fixBearing;
        if (l.hasBearing() && speed > 1.2f) bearing = l.getBearing();
        else if (hasFix && moved > 6 && speed > 1.2f) bearing = (float) bearingBetween(fixLat, fixLon, l.getLatitude(), l.getLongitude());

        float accel = 0, turn = 0;
        if (sequential && gps && hasFix) {
            accel = Ui.clamp((speed - fixSpeed) / dtFix, -6f, 6f) * 0.8f;
            if (speed > 3f && fixSpeed > 3f) turn = Ui.clamp(Ui.angleDiff(bearing, fixBearing) / dtFix, -30f, 30f) * 0.7f;
            float iv = Math.min(dtFix, 2f);
            avgInterval = avgInterval == 0 ? iv : avgInterval * 0.85f + iv * 0.15f;
            rateHz = 1f / avgInterval;
            // Trip: only while moving and only plausible steps.
            if (speed > MOVING && moved < 90f * dtFix + 30f) {
                tripMeters += moved;
                tripMovingMs += (long) (dtFix * 1000);
                rollOver();
                dayMeters += moved;
                weekMeters += moved;
            }
        }
        if (gps && speed * 3.6f > tripMax && l.getAccuracy() < 40) tripMax = speed * 3.6f;
        if (gps && l.getAccuracy() < 40) SpeedAlert.check(ctx, speed * 3.6f);

        hasFix = true;
        fixNanos = t;
        fixLat = l.getLatitude();
        fixLon = l.getLongitude();
        fixSpeed = speed < MOVING * 0.5f ? 0 : speed;
        fixBearing = Ui.norm360(bearing);
        fixAccel = fixSpeed == 0 ? 0 : accel;
        fixTurn = turn;
        fixAccuracy = l.hasAccuracy() ? l.getAccuracy() : 30;
        fixProvider = l.getProvider() == null ? "" : l.getProvider();
        if (l.hasAltitude()) { altitude = l.getAltitude(); hasAltitude = true; }
        if (gps) lastGpsNanos = arrival;
        lastLat = fixLat; lastLon = fixLon;
        if (gps) Route.onFix(ctx, fixLat, fixLon);
        if (gps) Fuel.onFix(fixSpeed, l.hasAltitude(), l.getAltitude());

        // Fade from what was on screen to the new fix's prediction.
        offN = offE = 0; offSpeed = 0; offBearing = 0; offNanos = arrival;
        if (had) {
            State now = new State();
            predict(arrival, now);
            double dn = Math.toRadians(before.lat - now.lat) * R;
            double de = Math.toRadians(before.lon - now.lon) * R * Math.cos(Math.toRadians(now.lat));
            if (Math.hypot(dn, de) < 60) { offN = dn; offE = de; }
            offSpeed = Ui.clamp(before.speed - now.speed, -8f, 8f);
            offBearing = Ui.angleDiff(before.bearing, now.bearing);
            if (Math.abs(offBearing) > 120) offBearing = 0;
        }

        long wall = System.currentTimeMillis();
        if (wall - lastSave > 15000) {
            lastSave = wall;
            Cfg.p(ctx).edit()
                .putLong("lastLat", Double.doubleToLongBits(fixLat)).putLong("lastLon", Double.doubleToLongBits(fixLon))
                .putFloat("tripMeters", (float) tripMeters).putFloat("tripMax", tripMax).putLong("tripMoving", tripMovingMs)
                .putLong("tripLast", wall)
                .putFloat("dayMeters", (float) dayMeters).putFloat("weekMeters", (float) weekMeters)
                .putInt("dayKey", dayKey).putInt("weekKey", weekKey).apply();
        }
        lookUpRoad();
        for (int i = listeners.size() - 1; i >= 0; i--) listeners.get(i).onNavChanged();
    }

    /** Where the car is at elapsed-realtime `now` (nanoseconds). */
    void predict(long now, State o) {
        if (!hasFix) {
            o.valid = true; o.live = false;
            o.lat = lastLat; o.lon = lastLon;
            o.speed = 0; o.bearing = fixBearing; o.accuracy = 0;
            return;
        }
        float dt = (now - fixNanos) / 1e9f;
        if (dt < 0) dt = 0;
        o.valid = true;
        o.live = dt < 3.5f && LocationManager.GPS_PROVIDER.equals(fixProvider);
        float de = Math.min(dt, MAX_EXTRAPOLATE);
        float v0 = fixSpeed, a = fixAccel;
        float v = v0 + a * Math.min(de, 0.8f);
        if (v < 0) v = 0;
        float dist = v0 * de + 0.5f * a * de * de;
        if (dist < 0 || v0 == 0) dist = 0;
        float b = fixBearing + fixTurn * de;
        double mid = Math.toRadians(fixBearing + fixTurn * de * 0.5f);
        double dn = dist * Math.cos(mid), dE = dist * Math.sin(mid);
        float k = (float) Math.exp(-((now - offNanos) / 1e9) / TAU);
        if (k > 0.002f) { dn += offN * k; dE += offE * k; }
        o.lat = fixLat + Math.toDegrees(dn / R);
        o.lon = fixLon + Math.toDegrees(dE / (R * Math.cos(Math.toRadians(fixLat))));
        o.speed = Math.max(0, v + offSpeed * k);
        if (!o.live) o.speed = 0;
        o.bearing = Ui.norm360(b + offBearing * k);
        o.accuracy = fixAccuracy;
    }

    static double bearingBetween(double lat1, double lon1, double lat2, double lon2) {
        double p1 = Math.toRadians(lat1), p2 = Math.toRadians(lat2), dl = Math.toRadians(lon2 - lon1);
        double y = Math.sin(dl) * Math.cos(p2);
        double x = Math.cos(p1) * Math.sin(p2) - Math.sin(p1) * Math.cos(p2) * Math.cos(dl);
        return (Math.toDegrees(Math.atan2(y, x)) + 360) % 360;
    }

    static String compass(float bearing) {
        String[] d = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};
        return d[Math.round(Ui.norm360(bearing) / 45f) % 8];
    }

    void resetTrip() {
        tripMeters = 0; tripMax = 0; tripMovingMs = 0;
        Cfg.p(ctx).edit().putFloat("tripMeters", 0).putFloat("tripMax", 0).putLong("tripMoving", 0).apply();
        for (int i = listeners.size() - 1; i >= 0; i--) listeners.get(i).onNavChanged();
    }

    // ---- Road name -------------------------------------------------------------------------------

    private void lookUpRoad() {
        if (roadBusy || !Geocoder.isPresent()) return;
        long now = SystemClock.elapsedRealtime();
        if (now - roadAt < 8000) return;
        if (road != null) {
            float[] res = new float[1];
            Location.distanceBetween(roadLat, roadLon, fixLat, fixLon, res);
            if (res[0] < 60) return;
        }
        roadBusy = true; roadAt = now;
        final double la = fixLat, lo = fixLon;
        geo.execute(new Runnable() {
            @Override public void run() {
                String name = null;
                try {
                    List<Address> a = new Geocoder(ctx, Locale.getDefault()).getFromLocation(la, lo, 1);
                    if (a != null && !a.isEmpty()) {
                        Address ad = a.get(0);
                        name = ad.getThoroughfare();
                        if (name == null || name.isEmpty()) name = ad.getSubLocality();
                        if (name == null || name.isEmpty()) name = ad.getLocality();
                        if (name != null && name.matches("^[0-9A-Z]{4}\\+[0-9A-Z]{2,}.*")) name = ad.getLocality(); // plus codes
                    }
                } catch (Throwable t) { /* offline or no geocoder backend */ }
                final String result = name;
                App.MAIN.post(new Runnable() {
                    @Override public void run() {
                        roadBusy = false;
                        if (result != null) { road = result; roadLat = la; roadLon = lo; }
                    }
                });
            }
        });
    }

    @Override public void onStatusChanged(String provider, int status, Bundle extras) { }
    @Override public void onProviderEnabled(String provider) { }
    @Override public void onProviderDisabled(String provider) { }
}
