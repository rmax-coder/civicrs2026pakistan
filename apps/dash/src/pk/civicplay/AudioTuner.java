package pk.civicplay;

import android.content.Context;
import android.media.audiofx.BassBoost;
import android.media.audiofx.Equalizer;
import android.media.audiofx.LoudnessEnhancer;
import android.util.Log;

/**
 * Tunes the whole system's sound through Android's audio-effect engine (session 0): a tasteful
 * equalizer, a loudness lift so it stays full at low volume, and a little bass. The unit's own audio
 * engine has no equalizer to set, so this does it in software, before the signal reaches the amplifier.
 *
 * The effect objects are kept alive here: releasing them would switch the effect off. Main process.
 */
final class AudioTuner {
    private AudioTuner() { }

    private static Equalizer eq;
    private static LoudnessEnhancer loud;
    private static BassBoost bass;

    /** A sound preset: an equalizer curve (frequency in Hz to gain in dB), plus loudness and bass. */
    static final class Preset {
        final String name;
        final float[] hz, db;
        final int loudnessMb;   // millibels of overall loudness lift
        final int bass;         // 0..1000
        Preset(String name, float[] hz, float[] db, int loudnessMb, int bass) {
            this.name = name; this.hz = hz; this.db = db; this.loudnessMb = loudnessMb; this.bass = bass;
        }
    }

    // Off is index 0, so Cfg.sound() maps straight to this list.
    static final Preset[] PRESETS = {
        new Preset("Off", new float[]{}, new float[]{}, 0, 0),
        new Preset("Balanced",
            new float[]{60, 250, 1000, 3500, 14000}, new float[]{2.5f, 0.5f, 0f, 1.5f, 2.5f}, 100, 150),
        // "Premium": a refined full-range curve — warm low end, clean mids, present vocals, airy top.
        new Preset("Premium",
            new float[]{45, 90, 180, 450, 1000, 2500, 4000, 8000, 16000},
            new float[]{4.5f, 4f, 2f, 0f, -2f, 1.5f, 3f, 3.5f, 5.5f}, 300, 320),
        new Preset("Deep bass",
            new float[]{45, 90, 180, 1000, 4000, 12000}, new float[]{7f, 5f, 2.5f, -1f, 1f, 2.5f}, 200, 650),
        new Preset("Vocal clarity",
            new float[]{60, 300, 1200, 3000, 5000, 11000}, new float[]{0f, -1.5f, 0.5f, 3f, 4f, 2.5f}, 250, 120),
    };

    static String name(int i) { return i >= 0 && i < PRESETS.length ? PRESETS[i].name : "Off"; }

    /** (Re)applies the preset chosen in Settings. Safe to call often; silently does nothing if the
     *  unit's audio engine has no output effects. */
    static synchronized void apply(Context c) {
        int which = Cfg.sound(c);
        release();
        if (which <= 0 || which >= PRESETS.length) return;
        Preset p = PRESETS[which];
        try {
            eq = new Equalizer(0, 0);
            short[] range = eq.getBandLevelRange();
            short lo = range[0], hi = range[1];
            short bands = eq.getNumberOfBands();
            for (short b = 0; b < bands; b++) {
                float centerHz = eq.getCenterFreq(b) / 1000f;
                int mb = Math.round(gainDb(p, centerHz) * 100);
                eq.setBandLevel(b, (short) Math.max(lo, Math.min(hi, mb)));
            }
            eq.setEnabled(true);
            Log.e(Ui.TAG, "audio: equalizer on, " + bands + " bands, preset " + p.name);
        } catch (Throwable t) {
            Log.e(Ui.TAG, "audio: equalizer unavailable: " + t);
            eq = null;
        }
        try {
            if (p.loudnessMb > 0) { loud = new LoudnessEnhancer(0); loud.setTargetGain(p.loudnessMb); loud.setEnabled(true); }
        } catch (Throwable t) { Log.e(Ui.TAG, "audio: loudness unavailable: " + t); loud = null; }
        try {
            if (p.bass > 0) { bass = new BassBoost(0, 0); if (bass.getStrengthSupported()) { bass.setStrength((short) p.bass); bass.setEnabled(true); } }
        } catch (Throwable t) { Log.e(Ui.TAG, "audio: bass unavailable: " + t); bass = null; }
    }

    /** The preset's gain at a frequency, straight-line between its points (flat beyond the ends). */
    private static float gainDb(Preset p, float hz) {
        if (p.hz.length == 0) return 0;
        if (hz <= p.hz[0]) return p.db[0];
        if (hz >= p.hz[p.hz.length - 1]) return p.db[p.db.length - 1];
        for (int i = 1; i < p.hz.length; i++) {
            if (hz <= p.hz[i]) {
                float t = (hz - p.hz[i - 1]) / (p.hz[i] - p.hz[i - 1]);
                return p.db[i - 1] + (p.db[i] - p.db[i - 1]) * t;
            }
        }
        return p.db[p.db.length - 1];
    }

    private static void release() {
        if (eq != null) { try { eq.release(); } catch (Throwable ignored) { } eq = null; }
        if (loud != null) { try { loud.release(); } catch (Throwable ignored) { } loud = null; }
        if (bass != null) { try { bass.release(); } catch (Throwable ignored) { } bass = null; }
    }
}
