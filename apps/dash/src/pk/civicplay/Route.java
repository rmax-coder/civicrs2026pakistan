package pk.civicplay;

import android.content.Context;
import android.location.Address;
import android.location.Geocoder;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;
import java.util.Locale;

/**
 * The route line on the Home map while navigating.
 *
 * Google Maps keeps its route to itself, so when navigation is started from this launcher (the Home
 * and Work buttons, or Hey Claude) the launcher works out the same trip itself: it finds the
 * destination, asks the OpenStreetMap routing service (OSRM) for a driving route from the car, and
 * draws it. Only the car's position and the destination are sent. The route is worked out again if
 * the car leaves it, and cleared on arrival or when Google Maps stops navigating.
 */
final class Route {
    private Route() { }

    static final String OSRM = "https://router.project-osrm.org/route/v1/driving/";

    /** The route as Web Mercator coordinates from 0 to 1 (x east, y south), point after point. */
    static volatile double[] mx, my;
    static volatile long updatedAt;
    /** The point of the route nearest the car: the line is drawn from here on. */
    static volatile int nearest;
    static double destLat = Double.NaN, destLon = Double.NaN;
    static volatile double totalMetres, totalSeconds;
    /** Metres from each route point to the end. */
    static volatile double[] toEnd;
    static String destName;
    private static long fetchedAt, startedAt;
    private static int offRouteFixes;
    private static volatile boolean fetching;

    static boolean active() { return mx != null; }

    // ---- Starting ------------------------------------------------------------------------------

    /**
     * Starts a route to a destination given as text: "Home" or "Work" (the saved spots, see Settings),
     * an address, or a place name. Does nothing visible if the place cannot be found.
     */
    static void start(Context ctx, String query, String label) { start(ctx, query, label, null); }

    /** As above; onFail runs on the main thread if the place or a route cannot be found. */
    static void start(final Context ctx, final String query, final String label, final Runnable onFail) {
        final Context c = ctx.getApplicationContext();
        clear();
        startedAt = SystemClock.uptimeMillis();
        new Thread(new Runnable() {
            @Override public void run() {
                double[] d = resolve(c, query, label);
                if (d == null) { Log.e(Ui.TAG, "route: no place found for " + query); fail(onFail); return; }
                destLat = d[0]; destLon = d[1]; destName = label != null ? label : query;
                fetch(c);
                if (mx == null) fail(onFail);
            }
        }, "route").start();
    }

    private static void fail(Runnable r) { if (r != null) App.MAIN.post(r); }

    /** Coordinates for the destination, or null. */
    static double[] resolve(Context c, String query, String label) {
        String q = query == null ? "" : query.trim();
        boolean home = "home".equalsIgnoreCase(q) || ("Home".equals(label) && q.equalsIgnoreCase(Cfg.homeDest(c)));
        boolean work = "work".equalsIgnoreCase(q) || ("Work".equals(label) && q.equalsIgnoreCase(Cfg.workDest(c)));
        if (home && Cfg.hasSpot(c, "home")) return Cfg.spot(c, "home");
        if (work && Cfg.hasSpot(c, "work")) return Cfg.spot(c, "work");
        if (home) q = Cfg.homeDest(c);
        if (work) q = Cfg.workDest(c);
        if (q.isEmpty() || "home".equalsIgnoreCase(q) || "work".equalsIgnoreCase(q)) return null;   // Maps' own saved places
        if (q.matches("\\s*-?\\d+(\\.\\d+)?\\s*,\\s*-?\\d+(\\.\\d+)?\\s*")) {
            String[] p = q.split(",");
            return new double[]{Double.parseDouble(p[0].trim()), Double.parseDouble(p[1].trim())};
        }
        try {
            if (!Geocoder.isPresent()) return null;
            Nav nav = Nav.get(c);
            double lat = nav.hasFix ? nav.fixLat : nav.lastLat, lon = nav.hasFix ? nav.fixLon : nav.lastLon;
            Geocoder g = new Geocoder(c, Locale.ENGLISH);
            // Prefer a match within about 300 km of the car, then anywhere.
            List<Address> a = g.getFromLocationName(q, 1, lat - 3, lon - 3, lat + 3, lon + 3);
            if (a == null || a.isEmpty()) a = g.getFromLocationName(q, 1);
            if (a != null && !a.isEmpty() && a.get(0).hasLatitude()) return new double[]{a.get(0).getLatitude(), a.get(0).getLongitude()};
        } catch (Throwable t) { Log.e(Ui.TAG, "route: place lookup " + t); }
        return null;
    }

    // ---- Fetching ------------------------------------------------------------------------------

    private static void fetch(Context c) {
        if (fetching || Double.isNaN(destLat)) return;
        fetching = true;
        fetchedAt = SystemClock.uptimeMillis();
        try {
            Nav nav = Nav.get(c);
            double lat = nav.hasFix ? nav.fixLat : nav.lastLat, lon = nav.hasFix ? nav.fixLon : nav.lastLon;
            String u = OSRM + String.format(Locale.US, "%.6f,%.6f;%.6f,%.6f", lon, lat, destLon, destLat)
                + "?overview=full&geometries=polyline6";
            HttpURLConnection h = (HttpURLConnection) new URL(u).openConnection();
            h.setConnectTimeout(8000);
            h.setReadTimeout(12000);
            h.setRequestProperty("User-Agent", Tiles.UA);
            int code = h.getResponseCode();
            if (code != 200) { Log.e(Ui.TAG, "route: OSRM " + code); return; }
            String body = read(h.getInputStream());
            h.disconnect();
            JSONObject o = new JSONObject(body);
            JSONArray routes = o.optJSONArray("routes");
            if (routes == null || routes.length() == 0) { Log.e(Ui.TAG, "route: none " + o.optString("code")); return; }
            JSONObject r0 = routes.getJSONObject(0);
            totalMetres = r0.optDouble("distance", 0);
            totalSeconds = r0.optDouble("duration", 0);
            decode(r0.getString("geometry"));
            Log.e(Ui.TAG, "route: " + mx.length + " points to " + destName);
        } catch (Throwable t) {
            Log.e(Ui.TAG, "route: " + t);
        } finally {
            fetching = false;
        }
    }

    /** Google's encoded polyline, 6 decimal places, into Mercator coordinates. */
    static void decode(String s) {
        int n = 0, i = 0, len = s.length();
        double[] lats = new double[len / 2 + 2], lons = new double[len / 2 + 2];
        long lat = 0, lon = 0;
        while (i < len) {
            long[] r = next(s, i); lat += r[0]; i = (int) r[1];
            r = next(s, i); lon += r[0]; i = (int) r[1];
            lats[n] = lat / 1e6; lons[n] = lon / 1e6; n++;
        }
        double[] x = new double[n], y = new double[n];
        for (int k = 0; k < n; k++) {
            x[k] = (lons[k] + 180) / 360;
            double la = Math.toRadians(Math.max(-85, Math.min(85, lats[k])));
            y[k] = (1 - Math.log(Math.tan(la) + 1 / Math.cos(la)) / Math.PI) / 2;
        }
        double[] rest = new double[n];
        for (int k = n - 2; k >= 0; k--) rest[k] = rest[k + 1] + metres(lats[k], lons[k], lats[k + 1], lons[k + 1]);
        toEnd = rest;
        nearest = 0;
        my = y;
        mx = x;
        updatedAt = SystemClock.uptimeMillis();
    }

    private static long[] next(String s, int i) {
        long result = 0;
        int shift = 0, b;
        do {
            b = s.charAt(i++) - 63;
            result |= (long) (b & 0x1F) << shift;
            shift += 5;
        } while (b >= 0x20 && i < s.length());
        return new long[]{(result & 1) != 0 ? ~(result >> 1) : (result >> 1), i};
    }

    private static String read(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = in.read(b)) > 0) out.write(b, 0, n);
        in.close();
        return out.toString("UTF-8");
    }

    // ---- Following the car ---------------------------------------------------------------------

    /** Each GPS fix (main thread): moves the start of the line, re-routes if off it, ends on arrival. */
    static void onFix(final Context c, double lat, double lon) {
        double[] x = mx, y = my;
        if (x == null || y == null) return;
        if (metres(lat, lon, destLat, destLon) < 40) { Log.e(Ui.TAG, "route: arrived"); clear(); return; }
        double cx = (lon + 180) / 360, la = Math.toRadians(lat);
        double cy = (1 - Math.log(Math.tan(la) + 1 / Math.cos(la)) / Math.PI) / 2;
        // Nearest segment, searching from the last nearest point onwards (and a little back).
        int from = Math.max(0, nearest - 5), best = nearest;
        double bestD = Double.MAX_VALUE;
        for (int i = from; i < x.length - 1; i++) {
            double d = segDist(cx, cy, x[i], y[i], x[i + 1], y[i + 1]);
            if (d < bestD) { bestD = d; best = i; }
        }
        nearest = best;
        double metresPerUnit = 40075016.686 * Math.cos(la);
        double off = bestD * metresPerUnit;
        offRouteFixes = off > 60 ? offRouteFixes + 1 : 0;
        if (offRouteFixes >= 4 && SystemClock.uptimeMillis() - fetchedAt > 15000 && !fetching) {
            offRouteFixes = 0;
            new Thread(new Runnable() { @Override public void run() { fetch(c.getApplicationContext()); } }, "reroute").start();
        }
    }

    /** Google Maps stopped navigating: the trip is over (or cancelled). */
    static void mapsEnded() {
        if (active() && SystemClock.uptimeMillis() - startedAt > 20000) clear();
    }

    /** Metres left to drive, or -1. */
    static double metresLeft() {
        double[] r = toEnd;
        if (r == null || r.length == 0) return -1;
        return r[Math.max(0, Math.min(nearest, r.length - 1))];
    }

    /** Minutes left at the route's own average speed, or -1. */
    static int minutesLeft() {
        double m = metresLeft();
        if (m < 0 || totalMetres <= 0) return -1;
        return (int) Math.max(1, Math.round(totalSeconds * (m / totalMetres) / 60));
    }

    static void clear() {
        mx = null; my = null; toEnd = null; nearest = 0; offRouteFixes = 0;
        destLat = destLon = Double.NaN;
        updatedAt = SystemClock.uptimeMillis();
    }

    private static double segDist(double px, double py, double ax, double ay, double bx, double by) {
        double dx = bx - ax, dy = by - ay, l2 = dx * dx + dy * dy;
        double t = l2 == 0 ? 0 : Math.max(0, Math.min(1, ((px - ax) * dx + (py - ay) * dy) / l2));
        double qx = ax + t * dx - px, qy = ay + t * dy - py;
        return Math.sqrt(qx * qx + qy * qy);
    }

    static double metres(double lat1, double lon1, double lat2, double lon2) {
        double r = 6371000, p1 = Math.toRadians(lat1), p2 = Math.toRadians(lat2);
        double dp = p2 - p1, dl = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return 2 * r * Math.asin(Math.sqrt(a));
    }
}
