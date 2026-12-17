package pk.civicplay;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;

/**
 * Petrol burned since the car was started, and the burn rate right now, worked out from physics
 * until an OBD-II adapter can read the engine directly.
 *
 * Every GPS fix (about once a second) gives speed, acceleration and climb. From those, the force the
 * engine has to supply is the sum of: speeding the car up, tyre rolling drag, air drag, and going
 * uphill. Force times speed is the power at the wheels; through the gearbox losses and a petrol
 * engine's efficiency that becomes litres per hour. On top comes the engine idling and the
 * alternator and accessories. Coasting with the foot off (negative power) cuts the fuel almost to
 * nothing, as modern engines do. A calibration setting scales it to match real fill-ups.
 *
 * It assumes the engine runs whenever the unit is on. Main thread only.
 */
final class Fuel {
    private Fuel() { }

    // ---- The car (a Civic with one person in it) ---------------------------------------------
    static final float MASS = 1430f;            // kg, car and driver
    static final float CRR = 0.011f;            // tyre rolling resistance
    static final float CDA = 0.62f;             // drag coefficient x frontal area, m²
    static final float RHO = 1.20f;             // air density, kg/m³
    static final float DRIVETRAIN = 0.88f;      // gearbox and driveshaft efficiency
    static final float ACCESSORY_KW = 0.6f;     // alternator, pumps
    static final float IDLE_LPH = 0.75f;        // litres per hour just running
    static final float COAST_LPH = 0.15f;       // fuel cut while coasting
    /** Litres per hour for each kW the engine makes: 3.6 MJ/kWh / (34.2 MJ/L x 33% efficiency). */
    static final float LPH_PER_KW = 3.6f / (34.2f * 0.33f);

    /** Litres since the car was started. */
    static volatile double litres;
    /** Current burn rate, litres per hour, smoothed a little. */
    static volatile float rateLph = IDLE_LPH;
    /** Current consumption, litres per 100 km (only meaningful when moving), or -1. */
    static volatile float per100 = -1;
    /** Kilometres driven since the car was started. */
    static volatile double km;
    /** Current economy, km per litre (only when moving), or -1. */
    static volatile float kmPerL = -1;

    private static float lastSpeed = -1, accel, climb;
    private static double lastAlt = Double.NaN;
    private static long lastFixAt, lastTickAt, lastSaveAt;
    private static float instantLph = IDLE_LPH;
    private static Context app;
    private static boolean started;

    /** This drive's average, km per litre, or -1 until there is enough to go on. */
    static float averageKmPerL() { return litres > 0.02 && km > 0.2 ? (float) (km / litres) : -1; }

    /** Starts the once-a-second counter. Main process, once. */
    static void start(Context c) {
        if (started) return;
        started = true;
        app = c.getApplicationContext();
        SharedPreferences p = Cfg.p(app);
        // Keep the count if the app restarted in the middle of a drive.
        if (System.currentTimeMillis() - p.getLong("fuelAt", 0) < 3 * 60_000) {
            litres = p.getFloat("fuelLitres", 0); km = p.getFloat("fuelKm", 0);
        }
        lastTickAt = SystemClock.elapsedRealtime();
        App.MAIN.postDelayed(TICK, 1000);
    }

    /** The car was just started: count from zero. */
    static void carStarted() {
        litres = 0; km = 0;
        lastSpeed = -1; lastAlt = Double.NaN; accel = 0; climb = 0;
        instantLph = IDLE_LPH; rateLph = IDLE_LPH; per100 = -1; kmPerL = -1;
        lastTickAt = SystemClock.elapsedRealtime();
        save(true);
    }

    /** Each GPS fix: speed in m/s, altitude in metres if known. */
    static void onFix(float speed, boolean hasAlt, double alt) {
        if (app == null) return;
        long now = SystemClock.elapsedRealtime();
        float dt = lastFixAt == 0 ? 1f : Math.max(0.2f, Math.min(4f, (now - lastFixAt) / 1000f));
        lastFixAt = now;
        float v = speed < 0.4f ? 0 : speed;
        if (v > 0.5f) km += v * dt / 1000.0;
        if (lastSpeed >= 0) {
            float a = Ui.clamp((v - lastSpeed) / dt, -5f, 4f);
            accel += (a - accel) * 0.55f;                         // a little smoothing: GPS speed is jumpy
        }
        lastSpeed = v;
        if (hasAlt && v > 3f) {
            if (!Double.isNaN(lastAlt)) {
                float vz = (float) ((alt - lastAlt) / dt);
                climb += (Ui.clamp(vz, -3f, 3f) - climb) * 0.12f;   // GPS height is noisy: smooth hard
            }
            lastAlt = alt;
        } else if (v <= 3f) { lastAlt = hasAlt ? alt : Double.NaN; climb *= 0.8f; }

        float grade = v > 3f ? Ui.clamp(climb / v, -0.08f, 0.08f) : 0f;
        float g = 9.81f;
        float force = MASS * accel                                  // speeding up
            + (v > 0.5f ? MASS * g * CRR : 0)                       // tyres
            + 0.5f * RHO * CDA * v * v                              // air
            + MASS * g * grade;                                     // hill
        float wheelKw = force * v / 1000f;
        float lph;
        if (v < 0.5f) lph = IDLE_LPH;                               // stopped, engine idling
        else if (wheelKw <= 0) lph = v > 4f ? COAST_LPH : IDLE_LPH; // foot off: fuel cut
        else {
            float engineKw = wheelKw / DRIVETRAIN + ACCESSORY_KW;
            // Petrol engines waste more at light load (throttle losses): up to 45% more at a crawl.
            float partLoad = 1f + 0.45f * (float) Math.exp(-engineKw / 9f);
            lph = IDLE_LPH + LPH_PER_KW * engineKw * partLoad;
        }
        lph *= Cfg.fuelScale(app) / 100f;
        instantLph = Math.min(lph, 40f);
    }

    private static final Runnable TICK = new Runnable() {
        @Override public void run() {
            long now = SystemClock.elapsedRealtime();
            float dt = Math.max(0f, Math.min(5f, (now - lastTickAt) / 1000f));
            lastTickAt = now;
            // No fix for a while (tunnel, parked indoors): assume idling.
            float target = now - lastFixAt > 4000 ? IDLE_LPH * Cfg.fuelScale(app) / 100f : instantLph;
            rateLph += (target - rateLph) * 0.5f;
            litres += rateLph * dt / 3600.0;
            float v = lastSpeed;
            boolean moving = v > 2f && now - lastFixAt < 4000;
            per100 = moving ? rateLph / (v * 3.6f) * 100f : -1;
            kmPerL = moving && rateLph > 0.05f ? Math.min(99.9f, v * 3.6f / rateLph) : -1;
            save(false);
            App.MAIN.postDelayed(this, 1000);
        }
    };

    private static void save(boolean now) {
        if (app == null) return;
        long wall = System.currentTimeMillis();
        if (!now && wall - lastSaveAt < 15000) return;
        lastSaveAt = wall;
        Cfg.p(app).edit().putFloat("fuelLitres", (float) litres).putFloat("fuelKm", (float) km).putLong("fuelAt", wall).apply();
    }
}
