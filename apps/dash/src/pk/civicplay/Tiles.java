package pk.civicplay;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.SystemClock;
import android.util.Log;
import android.util.LruCache;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Map tiles: memory cache, disk cache (so roads you drive often work offline) and two downloaders
 * that fetch the tiles nearest the car first. Where the offline map ({@link VectorMap}) covers a
 * tile, it is drawn from that instead and nothing is downloaded.
 *
 * Tiles come from the OpenStreetMap tile server, which needs no account. Its usage policy asks for
 * an identifying User-Agent, the attribution on the map, local caching, at most two connections and
 * no bulk downloading: all of which this class does. The day map is the standard OpenStreetMap
 * style; the night map is the same tile recoloured pixel by pixel (see {@link #night}).
 */
final class Tiles {
    interface Listener { void onTileLoaded(); }

    static final int DARK = 0, LIGHT = 1;
    static final String UA = "CivicPlay/1.0 (Android car head-unit launcher; personal use)";
    static final long DISK_MAX = 300L * 1024 * 1024, DISK_TRIM_TO = 220L * 1024 * 1024;
    static final long REFRESH_AFTER_MS = 45L * 24 * 3600 * 1000;

    private static Tiles I;
    static Tiles get(Context c) {
        if (I == null) I = new Tiles(c.getApplicationContext());
        return I;
    }

    final File dir;
    private final Context ctx;
    private final LruCache<Long, Bitmap> mem;
    private final ConcurrentHashMap<Long, Long> wanted = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Boolean> pending = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Long> failedAt = new ConcurrentHashMap<>();
    private final ThreadPoolExecutor pool;
    private final AtomicLong seq = new AtomicLong();
    private final List<Listener> listeners = new ArrayList<>();
    volatile int failuresInARow;
    volatile boolean everLoaded;
    private int written;

    private Tiles(Context c) {
        ctx = c;
        dir = new File(c.getCacheDir(), "tiles");
        // Tiles live in graphics memory (see Ui.gpu), so this budget is not taken from the app's heap.
        int maxBytes = (int) Math.min(96L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 3);
        mem = new LruCache<Long, Bitmap>(maxBytes) {
            @Override protected int sizeOf(Long k, Bitmap b) { return b.getWidth() * b.getHeight() * 4; }
        };
        pool = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS, new PriorityBlockingQueue<Runnable>());
        pool.allowCoreThreadTimeOut(true);
        pool.execute(new Job(-1, 0, 0, 0, 0, Integer.MAX_VALUE) {
            @Override public void run() { trimDisk(); }
        });
    }

    void addListener(Listener l) { if (!listeners.contains(l)) listeners.add(l); }
    void removeListener(Listener l) { listeners.remove(l); }

    boolean offline() { return failuresInARow >= 3; }

    static long key(int style, int z, int x, int y) {
        return ((long) style << 58) | ((long) z << 52) | ((long) x << 26) | (long) y;
    }

    /** The tile if it is in memory; otherwise null, and it is fetched (main thread). */
    Bitmap get(int style, int z, int x, int y, int priority) {
        long k = key(style, z, x, y);
        Bitmap b = mem.get(k);
        if (b != null) return b;
        long now = SystemClock.uptimeMillis();
        wanted.put(k, now);
        if (!pending.containsKey(k)) {
            Long f = failedAt.get(k);
            if (f == null || now - f > (offline() ? 20000 : 8000)) {
                pending.put(k, Boolean.TRUE);
                pool.execute(new Job(k, style, z, x, y, priority));
            }
        }
        return null;
    }

    /** True if this tile's last download failed (it is retried a few seconds later). */
    boolean failed(int style, int z, int x, int y) {
        return failedAt.containsKey(key(style, z, x, y));
    }

    // ---- Fade-in -----------------------------------------------------------------------------------
    // Tiles that just arrived fade in over what was there (the coarser tile, or the background) rather
    // than popping in. A small ring of recent arrivals, so a lookup allocates nothing. Main thread only.

    static final int FADE_MS = 240;
    private final long[] bornKey = new long[64], bornAt = new long[64];
    private int bornNext;

    /** How far a tile has faded in, 0 to 1; 1 for any tile that did not arrive just now. */
    float fade(int style, int z, int x, int y) {
        long k = key(style, z, x, y);
        for (int i = 0; i < bornKey.length; i++) {
            if (bornAt[i] == 0 || bornKey[i] != k) continue;
            long age = SystemClock.uptimeMillis() - bornAt[i];
            if (age >= FADE_MS) { bornAt[i] = 0; return 1f; }
            return Math.max(0f, age / (float) FADE_MS);
        }
        return 1f;
    }

    /** The tile only if already in memory. */
    Bitmap peek(int style, int z, int x, int y) {
        if (z < 0) return null;
        return mem.get(key(style, z, x, y));
    }

    static String url(int z, int x, int y) {
        return "https://tile.openstreetmap.org/" + z + "/" + x + "/" + y + ".png";
    }

    /** One file per tile on disk; the night colours are applied when it is decoded. */
    File file(int z, int x, int y) {
        return new File(dir, "osm/" + z + "/" + x + "/" + y + ".png");
    }

    class Job implements Runnable, Comparable<Job> {
        final long k, order;
        final int style, z, x, y, priority;
        Job(long k, int style, int z, int x, int y, int priority) {
            this.k = k; this.style = style; this.z = z; this.x = x; this.y = y; this.priority = priority;
            this.order = seq.incrementAndGet();
        }
        @Override public int compareTo(Job o) {
            if (priority != o.priority) return priority < o.priority ? -1 : 1;
            return Long.compare(o.order, order); // newer first
        }
        @Override public void run() {
            Bitmap bmp = null;
            boolean failed = false;
            try {
                Long w = wanted.get(k);
                if (w == null || SystemClock.uptimeMillis() - w > 4000) return; // scrolled away
                // The offline map first; the online map only where it has nothing.
                if (VectorMap.ready(ctx) && VectorMap.covers(z, x, y)) {
                    Bitmap v = VectorMap.render(style, z, x, y);
                    if (v != null) { bmp = Ui.gpu(v); return; }
                }
                File f = file(z, x, y);
                byte[] data = null;
                boolean stale = false;
                if (f.exists() && f.length() > 0) {
                    data = read(f);
                    stale = System.currentTimeMillis() - f.lastModified() > REFRESH_AFTER_MS;
                }
                if (data == null || (stale && !offline())) {
                    byte[] fresh = download(url(z, x, y));
                    if (fresh != null) {
                        data = fresh;
                        save(f, fresh);
                        failuresInARow = 0;
                    } else if (data == null) {
                        failed = true;
                    }
                }
                if (data != null) {
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inPreferredConfig = Bitmap.Config.ARGB_8888;
                    bmp = BitmapFactory.decodeByteArray(data, 0, data.length, o);
                    if (bmp == null) { failed = true; f.delete(); }
                    else {
                        if (style == DARK) bmp = night(bmp);
                        bmp.setHasMipMap(true);   // clean when drawn smaller than its size
                        bmp = Ui.gpu(bmp);        // straight to graphics memory, here on the worker thread
                    }
                }
            } catch (Throwable t) {
                failed = true;
                Log.w(Ui.TAG, "tile " + z + "/" + x + "/" + y + ": " + t);
            } finally {
                final Bitmap result = bmp;
                final boolean fail = failed;
                App.MAIN.post(new Runnable() {
                    @Override public void run() { delivered(k, result, fail); }
                });
            }
        }
    }

    // ---- Night colours ----------------------------------------------------------------------------
    // A plain colour inversion would make roads darker than the land around them, like a photo
    // negative. Instead each colour class of the OpenStreetMap style gets its own night colour:
    // white roads become light grey, main roads a muted amber, land and buildings dark blue-grey,
    // parks dark green, water dark blue, and dark text and icons light. Computed once as a lookup
    // table over 6 bits per channel.

    private static int[] lut;

    static synchronized int[] nightLut() {
        if (lut != null) return lut;
        int[] t = new int[64 * 64 * 64];
        for (int r = 0; r < 64; r++)
            for (int g = 0; g < 64; g++)
                for (int b = 0; b < 64; b++)
                    t[(r << 12) | (g << 6) | b] = nightColor(r * 4 + 2, g * 4 + 2, b * 4 + 2);
        lut = t;
        return t;
    }

    static Bitmap night(Bitmap src) {
        int w = src.getWidth(), h = src.getHeight();
        int[] px = new int[w * h];
        src.getPixels(px, 0, w, 0, 0, w, h);
        int[] t = nightLut();
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            px[i] = t[((c >> 18) & 0x3F) << 12 | ((c >> 10) & 0x3F) << 6 | ((c >> 2) & 0x3F)];
        }
        src.recycle();
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);   // immutable, so it can be pre-uploaded
    }

    static int nightColor(int r8, int g8, int b8) {
        float r = r8 / 255f, g = g8 / 255f, b = b8 / 255f;
        float mx = Math.max(r, Math.max(g, b)), mn = Math.min(r, Math.min(g, b));
        float l = (mx + mn) / 2, d = mx - mn;
        float s = d == 0 ? 0 : d / (1 - Math.abs(2 * l - 1));
        float h;
        if (d == 0) h = 0;
        else if (mx == r) h = 60 * ((((g - b) / d) % 6 + 6) % 6);
        else if (mx == g) h = 60 * ((b - r) / d + 2);
        else h = 60 * ((r - g) / d + 4);
        if (l >= 0.985f && s < 0.2f) return hsl(218, 0.10f, 0.33f);            // minor roads
        if (s > 0.30f && l > 0.55f) {                                          // coloured features
            if (h >= 75 && h < 165) return hsl(140, 0.22f, 0.16f + (l - 0.75f) * 0.2f); // parks
            if (h >= 165 && h < 235) return hsl(212, 0.38f, 0.17f);             // water
            if (l >= 0.885f) return hsl(h, 0.16f, 0.165f);                      // pale land use
            if (h >= 40 && h < 75) return hsl(44, 0.28f, 0.36f);                // secondary roads
            if (h >= 15 && h < 40) return hsl(34, 0.33f, 0.40f);                // primary roads
            if (h >= 330 || h < 15) return hsl(12, 0.30f, 0.42f);               // trunk, motorway
            return hsl(h, 0.20f, 0.24f);
        }
        float lp = l > 0.40f ? 0.115f + (0.935f - l) * 1.05f : 0.93f - l * 0.85f;  // greys; ink turns light
        lp = Math.max(0.06f, Math.min(0.95f, lp));
        return s < 0.3f ? hsl(222, 0.12f, lp) : hsl(h, 0.25f, lp);
    }

    private static int hsl(float h, float s, float l) {
        float c = (1 - Math.abs(2 * l - 1)) * s;
        float hp = (h % 360) / 60f;
        float x = c * (1 - Math.abs(hp % 2 - 1));
        float r = 0, g = 0, b = 0;
        if (hp < 1) { r = c; g = x; } else if (hp < 2) { r = x; g = c; } else if (hp < 3) { g = c; b = x; }
        else if (hp < 4) { g = x; b = c; } else if (hp < 5) { r = x; b = c; } else { r = c; b = x; }
        float m = l - c / 2;
        return 0xFF000000 | (Math.round((r + m) * 255) << 16) | (Math.round((g + m) * 255) << 8) | Math.round((b + m) * 255);
    }

    private void delivered(long k, Bitmap b, boolean failed) {
        pending.remove(k);
        if (b != null) {
            mem.put(k, b);
            bornKey[bornNext] = k; bornAt[bornNext] = SystemClock.uptimeMillis(); bornNext = (bornNext + 1) % bornKey.length;
            b.prepareToDraw();   // software fallback only: upload now, not in the frame that first shows it
            failedAt.remove(k);
            everLoaded = true;
            for (int i = listeners.size() - 1; i >= 0; i--) listeners.get(i).onTileLoaded();
        } else if (failed) {
            failedAt.put(k, SystemClock.uptimeMillis());
        }
    }

    private byte[] download(String u) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(u).openConnection();
            c.setConnectTimeout(7000);
            c.setReadTimeout(10000);
            c.setRequestProperty("User-Agent", UA);
            int code = c.getResponseCode();
            if (code != 200) {
                Log.w(Ui.TAG, "tile http " + code + " " + u);
                if (code >= 500 || code == 429) failuresInARow++;
                return null;
            }
            InputStream in = c.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream(64 * 1024);
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            return out.toByteArray();
        } catch (Throwable t) {
            failuresInARow++;
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static byte[] read(File f) {
        try {
            FileInputStream in = new FileInputStream(f);
            byte[] b = new byte[(int) f.length()];
            int off = 0, n;
            while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
            in.close();
            return off == b.length ? b : null;
        } catch (Throwable t) { return null; }
    }

    private void save(File f, byte[] data) {
        try {
            File parent = f.getParentFile();
            if (parent != null) parent.mkdirs();
            File tmp = new File(f.getPath() + ".tmp" + Thread.currentThread().getId());
            FileOutputStream out = new FileOutputStream(tmp);
            out.write(data);
            out.close();
            if (!tmp.renameTo(f)) tmp.delete();
            synchronized (this) {
                if (++written % 300 == 0) trimDisk();
            }
        } catch (Throwable t) { Log.w(Ui.TAG, "tile save: " + t); }
    }

    /** Keeps the disk cache under its limit by deleting the least recently written tiles. */
    synchronized void trimDisk() {
        try {
            List<File> files = new ArrayList<>();
            collect(dir, files);
            long total = 0;
            for (File f : files) total += f.length();
            if (total <= DISK_MAX) return;
            final long[] mod = new long[files.size()];
            Integer[] idx = new Integer[files.size()];
            for (int i = 0; i < idx.length; i++) { idx[i] = i; mod[i] = files.get(i).lastModified(); }
            Arrays.sort(idx, new Comparator<Integer>() {
                @Override public int compare(Integer a, Integer b) { return Long.compare(mod[a], mod[b]); }
            });
            for (Integer i : idx) {
                if (total <= DISK_TRIM_TO) break;
                File f = files.get(i);
                total -= f.length();
                f.delete();
            }
        } catch (Throwable t) { Log.w(Ui.TAG, "trim: " + t); }
    }

    long diskBytes() {
        List<File> files = new ArrayList<>();
        collect(dir, files);
        long total = 0;
        for (File f : files) total += f.length();
        return total;
    }

    void clearDisk() {
        List<File> files = new ArrayList<>();
        collect(dir, files);
        for (File f : files) f.delete();
        mem.evictAll();
    }

    private static void collect(File d, List<File> out) {
        File[] list = d.listFiles();
        if (list == null) return;
        for (File f : list) {
            if (f.isDirectory()) collect(f, out); else out.add(f);
        }
    }
}
