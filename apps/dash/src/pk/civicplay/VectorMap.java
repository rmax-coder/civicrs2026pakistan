package pk.civicplay;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.RectF;
import android.os.SystemClock;
import android.text.TextPaint;
import android.util.Log;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.zip.GZIPInputStream;

/**
 * The offline map: an OpenStreetMap vector map of Pakistan (MBTiles, OpenMapTiles layers, made with
 * Planetiler) drawn into ordinary map tiles on the unit itself, in the same colours as the online
 * map. No internet is needed anywhere the file covers; outside it the online tiles are used.
 *
 * The file goes in Android/data/pk.civicplay/files/maps/ (any name ending in .mbtiles). Tiles past
 * the file's deepest level are drawn from that level, scaled up, which is how vector maps work.
 * Everything here runs on the tile worker threads.
 */
final class VectorMap {
    private VectorMap() { }

    static final int SIZE = 512;                 // pixels per tile: sharp up to 2x on screen
    static final String ATTRIBUTION = "© OpenMapTiles © OpenStreetMap contributors";

    private static SQLiteDatabase db;
    private static File dbFile;
    private static long checkedAt;
    private static int maxZoom = 14;
    private static double minLon, minLat, maxLon, maxLat;

    // ---- The file --------------------------------------------------------------------------------

    /** Opens the newest map file if there is one; looks again every minute until one is found. */
    static synchronized boolean ready(Context c) {
        if (db != null) {
            if (dbFile.exists()) return true;
            close();
        }
        long now = SystemClock.uptimeMillis();
        if (checkedAt != 0 && now - checkedAt < 60000) return false;
        checkedAt = now;
        try {
            File dir = c.getExternalFilesDir("maps");
            File[] all = dir == null ? null : dir.listFiles();
            File best = null;
            if (all != null) for (File f : all) {
                if (f.getName().endsWith(".mbtiles") && f.length() > 1024 && (best == null || f.length() > best.length())) best = f;
            }
            if (best == null) return false;
            SQLiteDatabase d = SQLiteDatabase.openDatabase(best.getPath(), null,
                SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS);
            String b = meta(d, "bounds");
            if (b != null) {
                String[] p = b.split(",");
                minLon = Double.parseDouble(p[0].trim()); minLat = Double.parseDouble(p[1].trim());
                maxLon = Double.parseDouble(p[2].trim()); maxLat = Double.parseDouble(p[3].trim());
            } else { minLon = -180; minLat = -85; maxLon = 180; maxLat = 85; }
            String mz = meta(d, "maxzoom");
            maxZoom = mz == null ? 14 : Integer.parseInt(mz.trim());
            db = d; dbFile = best;
            Log.i(Ui.TAG, "offline map: " + best.getName() + " (" + (best.length() >> 20) + " MB, to level " + maxZoom + ")");
            return true;
        } catch (Throwable t) {
            Log.w(Ui.TAG, "offline map: " + t);
            return false;
        }
    }

    static synchronized void close() {
        try { if (db != null) db.close(); } catch (Throwable ignored) { }
        db = null; dbFile = null;
        synchronized (PARSED) { PARSED.clear(); }
    }

    static boolean active() { return db != null; }

    private static String meta(SQLiteDatabase d, String name) {
        try (Cursor c = d.rawQuery("SELECT value FROM metadata WHERE name = ?", new String[]{name})) {
            return c.moveToFirst() ? c.getString(0) : null;
        } catch (Throwable t) { return null; }
    }

    /** True if the file covers any of this tile. */
    static boolean covers(int z, int x, int y) {
        if (db == null) return false;
        double n = 1 << z;
        double lon0 = x / n * 360 - 180, lon1 = (x + 1) / n * 360 - 180;
        double lat0 = lat(y + 1, n), lat1 = lat(y, n);
        return lon1 > minLon && lon0 < maxLon && lat1 > minLat && lat0 < maxLat;
    }

    private static double lat(double y, double n) {
        return Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * y / n))));
    }

    private static byte[] tileData(int z, int x, int y) {
        SQLiteDatabase d = db;
        if (d == null) return null;
        int row = (1 << z) - 1 - y;   // MBTiles rows count from the bottom
        try (Cursor c = d.rawQuery("SELECT tile_data FROM tiles WHERE zoom_level = ? AND tile_column = ? AND tile_row = ?",
                new String[]{String.valueOf(z), String.valueOf(x), String.valueOf(row)})) {
            if (!c.moveToFirst()) return null;
            byte[] b = c.getBlob(0);
            if (b != null && b.length > 2 && (b[0] & 0xFF) == 0x1F && (b[1] & 0xFF) == 0x8B) b = gunzip(b);
            return b;
        } catch (Throwable t) {
            Log.w(Ui.TAG, "offline map tile " + z + "/" + x + "/" + y + ": " + t);
            return null;
        }
    }

    private static final java.util.LinkedHashMap<Long, Tile> PARSED = new java.util.LinkedHashMap<Long, Tile>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<Long, Tile> e) { return size() > 12; }
    };
    private static final Tile EMPTY = new Tile();

    /** The decoded tile, kept for the next few requests: zoomed-in tiles share their source tile. */
    private static Tile parsed(int z, int x, int y) {
        long k = Tiles.key(0, z, x, y);
        synchronized (PARSED) {
            Tile t = PARSED.get(k);
            if (t != null) return t == EMPTY ? null : t;
        }
        byte[] data = tileData(z, x, y);
        Tile t = data == null ? null : Mvt.parse(data);
        synchronized (PARSED) { PARSED.put(k, t == null ? EMPTY : t); }
        return t;
    }

    private static byte[] gunzip(byte[] in) throws java.io.IOException {
        try (GZIPInputStream g = new GZIPInputStream(new ByteArrayInputStream(in))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(in.length * 4);
            byte[] buf = new byte[16384];
            int n;
            while ((n = g.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    // ---- Drawing a tile --------------------------------------------------------------------------

    /**
     * The tile drawn from the offline map, or null if the file has nothing for it (then the online
     * map is used). Past the file's deepest level, the deepest tile above it is used, scaled up.
     */
    static Bitmap render(int style, int z, int x, int y) {
        if (!covers(z, x, y)) return null;
        int dz = Math.max(0, z - maxZoom);
        int sz = z - dz, sx = x >> dz, sy = y >> dz;
        Tile t = parsed(sz, sx, sy);
        if (t == null) return null;
        return draw(t, style, z, dz, x - (sx << dz), y - (sy << dz));
    }

    /** Draws a decoded tile: the part (subX, subY) of it at 2^dz times its size, for level z. */
    static Bitmap draw(Tile t, int style, int z, int dz, int subX, int subY) {
        Style st = style == Tiles.DARK ? Style.DARK : Style.LIGHT;
        Bitmap b = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(st.land);
        new Painter(c, st, t, z, dz, subX, subY).draw();
        return b;
    }

    // ---- Colours -----------------------------------------------------------------------------------

    static final class Style {
        final int land, residential, park, wood, farm, sand, water, building, buildingEdge, rail,
            path, casingMinor, casingMajor, text, halo, placeText, waterText;
        final int[] road;   // motorway, trunk, primary, secondary, tertiary, minor, service
        final int[] casing;

        Style(int land, int residential, int park, int wood, int farm, int sand, int water, int building,
              int buildingEdge, int rail, int path, int casingMinor, int casingMajor, int[] road, int[] casing,
              int text, int halo, int placeText, int waterText) {
            this.land = land; this.residential = residential; this.park = park; this.wood = wood; this.farm = farm;
            this.sand = sand; this.water = water; this.building = building; this.buildingEdge = buildingEdge;
            this.rail = rail; this.path = path; this.casingMinor = casingMinor; this.casingMajor = casingMajor;
            this.road = road; this.casing = casing; this.text = text; this.halo = halo; this.placeText = placeText;
            this.waterText = waterText;
        }

        /** The night map's colours, the same as the recoloured online map. */
        static final Style DARK = new Style(
            MapView.DARK_BG, 0xFF1E2128, 0xFF1F3327, 0xFF1C2E23, 0xFF1D2321, 0xFF25262A, 0xFF1B2B3D,
            0xFF262A31, 0xFF2D3239, 0xFF3F4550, 0xFF3A3F49, 0xFF262A31, 0xFF22252B,
            new int[]{0xFF8B584B, 0xFF8B584B, 0xFF886A44, 0xFF756842, 0xFF5B616D, 0xFF4C525E, 0xFF40454F},
            new int[]{0xFF4A3029, 0xFF4A3029, 0xFF4A3A26, 0xFF403926, 0xFF2C3038, 0xFF2A2E36, 0xFF262A31},
            0xFFE4E6EA, 0xE61A1D22, 0xFFF2F3F5, 0xFF7FA3C9);

        /** The day map's colours, close to the standard OpenStreetMap style. */
        static final Style LIGHT = new Style(
            MapView.LIGHT_BG, 0xFFE4E0DC, 0xFFC8FACC, 0xFFADD19E, 0xFFEEF0D5, 0xFFF5E9C6, 0xFFAAD3DF,
            0xFFD9D0C9, 0xFFC4B6AB, 0xFF8E8E8E, 0xFFA89F96, 0xFFBDB6AE, 0xFF9C8F82,
            new int[]{0xFFE892A2, 0xFFF9B29C, 0xFFFCD6A4, 0xFFF7FABF, 0xFFFFFFFF, 0xFFFFFFFF, 0xFFFFFFFF},
            new int[]{0xFFDC2A67, 0xFFC84E2F, 0xFFA06B00, 0xFF707D05, 0xFF8F8F8F, 0xFFBBBBBB, 0xFFC8C8C8},
            0xFF2B2B2B, 0xE6FFFFFF, 0xFF1C1C1C, 0xFF3B6EA5);
    }

    /** Where along a road its name may go, as a share of the free length: the middle first. */
    private static final float[] PLACES_ALONG = {0.5f, 0.3f, 0.7f, 0.12f, 0.88f};

    /** Road classes, minor first, so major roads are drawn over minor ones. */
    private static final String[] CLASSES = {"service", "minor", "tertiary", "secondary", "primary", "trunk", "motorway"};
    private static final int[] CLASS_COLOUR = {6, 5, 4, 3, 2, 1, 0};
    /** Width on screen at level 17 in pixels, by class as above. */
    private static final float[] WIDTH17 = {5.5f, 9f, 11f, 12.5f, 14f, 15f, 16f};

    private static int roadClass(String cls) {
        if (cls == null) return -1;
        for (int i = 0; i < CLASSES.length; i++) if (CLASSES[i].equals(cls)) return i;
        return -1;
    }

    // ---- The painter -----------------------------------------------------------------------------

    private static final class Painter {
        final Canvas c;
        final Style st;
        final Tile t;
        final int z;
        final float scale, ox, oy;   // tile units to pixels: p * scale - o
        /** Canvas pixels per screen pixel: a tile is shown at 0.9 to 2x its 256-pixel size. */
        static final float K = SIZE / (256f * 1.35f);
        final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG);
        final List<RectF> taken = new ArrayList<>();
        final HashSet<String> named = new HashSet<>();

        Painter(Canvas c, Style st, Tile t, int z, int dz, int subX, int subY) {
            this.c = c; this.st = st; this.t = t; this.z = z;
            int extent = 4096;
            Layer any = t.layers.isEmpty() ? null : t.layers.get(0);
            if (any != null) extent = any.extent;
            float k = (1 << dz);
            scale = SIZE * k / extent;
            ox = subX * SIZE; oy = subY * SIZE;
            fill.setStyle(Paint.Style.FILL);
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeCap(Paint.Cap.ROUND);
            line.setStrokeJoin(Paint.Join.ROUND);
        }

        /** Width in canvas pixels for a level-17 screen width, shrinking about 1.7x per level out. */
        float w(float w17) {
            return w17 * K * (float) Math.pow(2, (z - 17) * 0.78);
        }

        void draw() {
            c.save();
            c.clipRect(0, 0, SIZE, SIZE);
            areas();
            waterways();
            if (z >= 14) buildings();
            roads();
            roadNames();
            places();
            c.restore();
        }

        // Land use, parks, water.
        void areas() {
            Layer l = t.layer("landcover");
            if (l != null) for (Feature f : l.features) {
                if (f.type != 3) continue;
                String cls = l.str(f, "class");
                int col;
                if ("wood".equals(cls)) col = st.wood;
                else if ("grass".equals(cls) || "wetland".equals(cls)) col = st.park;
                else if ("farmland".equals(cls)) col = st.farm;
                else if ("sand".equals(cls) || "rock".equals(cls)) col = st.sand;
                else continue;
                poly(f, col);
            }
            l = t.layer("landuse");
            if (l != null) for (Feature f : l.features) {
                if (f.type != 3) continue;
                String cls = l.str(f, "class");
                if ("residential".equals(cls) || "suburb".equals(cls) || "neighbourhood".equals(cls)) poly(f, st.residential);
                else if ("cemetery".equals(cls) || "pitch".equals(cls) || "playground".equals(cls) || "stadium".equals(cls)) poly(f, st.park);
            }
            l = t.layer("park");
            if (l != null) for (Feature f : l.features) if (f.type == 3) poly(f, st.park);
            l = t.layer("water");
            if (l != null) for (Feature f : l.features) if (f.type == 3) poly(f, st.water);
        }

        void waterways() {
            Layer l = t.layer("waterway");
            if (l == null) return;
            line.setColor(st.water);
            line.setPathEffect(null);
            for (Feature f : l.features) {
                if (f.type != 2) continue;
                String cls = l.str(f, "class");
                float wd = "river".equals(cls) ? 7f : "canal".equals(cls) ? 5f : 2.5f;
                if (z < 12 && !"river".equals(cls)) continue;
                line.setStrokeWidth(Math.max(0.8f, w(wd)));
                c.drawPath(path(f, false), line);
            }
        }

        void buildings() {
            Layer l = t.layer("building");
            if (l == null) return;
            line.setPathEffect(null);
            line.setStrokeWidth(Math.max(0.6f, K * 0.8f));
            line.setColor(st.buildingEdge);
            for (Feature f : l.features) {
                if (f.type != 3) continue;
                Path p = path(f, true);
                fill.setColor(st.building);
                c.drawPath(p, fill);
                if (z >= 16) c.drawPath(p, line);
            }
        }

        void roads() {
            Layer l = t.layer("transportation");
            if (l == null) return;
            // Collect once, then draw: paths and tracks, rail, casings minor to major, fills minor to major.
            List<Path>[] byClass = newLists(CLASSES.length);
            List<Boolean>[] tunnel = newBoolLists(CLASSES.length);
            List<Path> paths = new ArrayList<>(), rails = new ArrayList<>();
            for (Feature f : l.features) {
                if (f.type != 2) continue;
                String cls = l.str(f, "class");
                if (cls == null) continue;
                if (cls.endsWith("_construction")) continue;
                if ("path".equals(cls) || "track".equals(cls)) { if (z >= 15) paths.add(path(f, false)); continue; }
                if ("rail".equals(cls) || "transit".equals(cls)) { if (z >= 12) rails.add(path(f, false)); continue; }
                int rc = roadClass(cls);
                if (rc < 0) continue;
                if (rc <= 1 && z < 13) continue;   // service and minor streets only when close
                byClass[rc].add(path(f, false));
                tunnel[rc].add("tunnel".equals(l.str(f, "brunnel")));
            }
            line.setPathEffect(new DashPathEffect(new float[]{w(4f) + 1, w(3f) + 1}, 0));
            line.setColor(st.path);
            line.setStrokeWidth(Math.max(0.7f, w(2f)));
            for (Path p : paths) c.drawPath(p, line);
            line.setColor(st.rail);
            line.setStrokeWidth(Math.max(0.8f, w(3f)));
            for (Path p : rails) c.drawPath(p, line);
            line.setPathEffect(null);

            for (int rc = 0; rc < CLASSES.length; rc++) {
                float fw = Math.max(rc >= 4 ? 1.1f : 0.6f, w(WIDTH17[rc]));
                line.setStrokeWidth(fw + Math.max(1.2f, K * 1.6f));
                line.setColor(st.casing[CLASS_COLOUR[rc]]);
                for (Path p : byClass[rc]) c.drawPath(p, line);
            }
            for (int rc = 0; rc < CLASSES.length; rc++) {
                float fw = Math.max(rc >= 4 ? 1.1f : 0.6f, w(WIDTH17[rc]));
                line.setStrokeWidth(fw);
                int col = st.road[CLASS_COLOUR[rc]];
                for (int i = 0; i < byClass[rc].size(); i++) {
                    line.setColor(tunnel[rc].get(i) ? (col & 0x00FFFFFF) | 0x99000000 : col);
                    c.drawPath(byClass[rc].get(i), line);
                }
            }
        }

        // ---- Labels ----------------------------------------------------------------------------

        void roadNames() {
            if (z < 14) return;
            Layer l = t.layer("transportation_name");
            if (l == null) return;
            TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
            tp.setTypeface(Ui.semibold);   // English names are taken first, see name()
            TextPaint halo = new TextPaint(tp);
            halo.setStyle(Paint.Style.STROKE);
            halo.setStrokeJoin(Paint.Join.ROUND);
            halo.setColor(st.halo);
            tp.setColor(st.text);
            // Major roads first, so they get the space.
            List<Feature> order = new ArrayList<>();
            for (Feature f : l.features) if (f.type == 2) order.add(f);
            final Layer lf = l;
            java.util.Collections.sort(order, new java.util.Comparator<Feature>() {
                @Override public int compare(Feature a, Feature b) {
                    return roadClass(lf.str(b, "class")) - roadClass(lf.str(a, "class"));
                }
            });
            PathMeasure pm = new PathMeasure();
            float[] pos = new float[2], tan = new float[2];
            for (Feature f : order) {
                String name = name(l, f);
                if (name == null || name.isEmpty() || named.contains(name)) continue;
                int rc = roadClass(l.str(f, "class"));
                if (rc < 1 && z < 16) continue;
                float size = (rc >= 4 ? 17f : 15f) * K;   // large enough to read at a glance in the car
                tp.setTextSize(size);
                halo.setTextSize(size);
                halo.setStrokeWidth(size * 0.28f);
                float tw = tp.measureText(name);
                // Each piece of the road on its own, longest first.
                List<float[]> parts = parts(f);
                java.util.Collections.sort(parts, new java.util.Comparator<float[]>() {
                    @Override public int compare(float[] a, float[] b) { return Float.compare(lengthOf(b), lengthOf(a)); }
                });
                boolean placed = false;
                for (float[] part : parts) {
                    if (placed) break;
                    Path fwd = line(part, false), rev = line(part, true);
                    pm.setPath(fwd, false);
                    float len = pm.getLength();
                    if (len < tw + size * 2) continue;
                    // Somewhere along it where it fits inside the tile, is not too curved, and is not
                    // on top of another label: the middle first, then towards either end.
                    for (float frac : PLACES_ALONG) {
                        float at = (len - tw) * frac;
                        // Text reads left to right: where the road runs right to left here, use it backwards.
                        pm.setPath(fwd, false);
                        pm.getPosTan(at, pos, null);
                        float x0 = pos[0];
                        pm.getPosTan(at + tw, pos, null);
                        Path p = fwd;
                        if (pos[0] < x0) { p = rev; at = len - at - tw; pm.setPath(rev, false); }
                        float bl = Float.MAX_VALUE, bt0 = Float.MAX_VALUE, br = -Float.MAX_VALUE, bb = -Float.MAX_VALUE;
                        float lastAngle = Float.NaN;
                        boolean ok = true;
                        for (int i = 0; i <= 6 && ok; i++) {
                            pm.getPosTan(at + tw * i / 6f, pos, tan);
                            float a = (float) Math.toDegrees(Math.atan2(tan[1], tan[0]));
                            if (!Float.isNaN(lastAngle) && Math.abs(Ui.angleDiff(a, lastAngle)) > 32) ok = false;
                            if (Math.abs(a) > 100) ok = false;   // would read upside down
                            lastAngle = a;
                            // (Not RectF.union(x, y): it misses an edge when the points only move one way.)
                            bl = Math.min(bl, pos[0]); br = Math.max(br, pos[0]); bt0 = Math.min(bt0, pos[1]); bb = Math.max(bb, pos[1]);
                        }
                        if (!ok) continue;
                        RectF box = new RectF(bl - size * 0.7f, bt0 - size * 0.7f, br + size * 0.7f, bb + size * 0.7f);
                        if (box.left < 2 || box.top < 2 || box.right > SIZE - 2 || box.bottom > SIZE - 2) continue;
                        if (collides(box)) continue;
                        taken.add(box);
                        named.add(name);
                        float dy = size * 0.35f;
                        c.drawTextOnPath(name, p, at, dy, halo);
                        c.drawTextOnPath(name, p, at, dy, tp);
                        placed = true;
                        break;
                    }
                }
            }
        }

        void places() {
            Layer l = t.layer("place");
            if (l == null) return;
            TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
            TextPaint halo = new TextPaint(Paint.ANTI_ALIAS_FLAG);
            halo.setStyle(Paint.Style.STROKE);
            halo.setStrokeJoin(Paint.Join.ROUND);
            halo.setColor(st.halo);
            tp.setColor(st.placeText);
            for (Feature f : l.features) {
                if (f.type != 1 || f.geometry.length < 3) continue;
                String cls = l.str(f, "class");
                if (cls == null) continue;
                float size;
                if ("city".equals(cls)) size = 19f;
                else if ("town".equals(cls)) size = 16f;
                else if ("village".equals(cls) || "suburb".equals(cls)) { if (z < 12) continue; size = 14f; }
                else if ("neighbourhood".equals(cls) || "quarter".equals(cls) || "hamlet".equals(cls)) { if (z < 15) continue; size = 12.5f; }
                else continue;
                String name = name(l, f);
                if (name == null || name.isEmpty() || named.contains(name)) continue;
                size *= K;
                tp.setTypeface("city".equals(cls) || "town".equals(cls) ? Ui.bold : Ui.semibold);
                tp.setTextSize(size);
                halo.setTypeface(tp.getTypeface());
                halo.setTextSize(size);
                halo.setStrokeWidth(size * 0.26f);
                float px = px(f.geometry[1]), py = py(f.geometry[2]);
                // Point geometry: command, then zigzag x and y.
                float tw = tp.measureText(name);
                RectF box = new RectF(px - tw / 2 - size * 0.3f, py - size, px + tw / 2 + size * 0.3f, py + size * 0.4f);
                if (box.left < 2 || box.top < 2 || box.right > SIZE - 2 || box.bottom > SIZE - 2) continue;
                if (collides(box)) continue;
                taken.add(box);
                named.add(name);
                c.drawText(name, px - tw / 2, py, halo);
                c.drawText(name, px - tw / 2, py, tp);
            }
        }

        boolean collides(RectF r) {
            for (RectF o : taken) if (RectF.intersects(o, r)) return true;
            return false;
        }

        /** The English name if there is one, else the Latin-script one, else the local one. */
        String name(Layer l, Feature f) {
            String n = l.str(f, "name:en");
            if (n == null) n = l.str(f, "name_en");
            if (n == null) n = l.str(f, "name_int");
            if (n == null) n = l.str(f, "name:latin");
            if (n == null) n = l.str(f, "name");
            return n;
        }

        // ---- Geometry ----------------------------------------------------------------------------

        float px(int zigzag) { return Mvt.unzig(zigzag) * scale - ox; }
        float py(int zigzag) { return Mvt.unzig(zigzag) * scale - oy; }

        void poly(Feature f, int colour) {
            fill.setColor(colour);
            c.drawPath(path(f, true), fill);
        }

        /** The feature's geometry as a path in canvas pixels. */
        Path path(Feature f, boolean closed) {
            Path p = new Path();
            if (closed) p.setFillType(Path.FillType.EVEN_ODD);
            int[] g = f.geometry;
            int cx = 0, cy = 0, i = 0;
            while (i < g.length) {
                int cmd = g[i] & 7, count = g[i] >>> 3;
                i++;
                if (cmd == 7) { p.close(); continue; }
                for (int k = 0; k < count && i + 1 < g.length; k++) {
                    cx += Mvt.unzig(g[i]); cy += Mvt.unzig(g[i + 1]);
                    i += 2;
                    float x = cx * scale - ox, y = cy * scale - oy;
                    if (cmd == 1) p.moveTo(x, y); else p.lineTo(x, y);
                }
            }
            return p;
        }

        /** A line feature's pieces, each as x, y, x, y... in canvas pixels. */
        List<float[]> parts(Feature f) {
            List<float[]> out = new ArrayList<>();
            int[] g = f.geometry;
            int cx = 0, cy = 0, i = 0;
            float[] cur = null;
            int n = 0;
            while (i < g.length) {
                int cmd = g[i] & 7, count = g[i] >>> 3;
                i++;
                if (cmd == 7) continue;
                for (int k = 0; k < count && i + 1 < g.length; k++) {
                    cx += Mvt.unzig(g[i]); cy += Mvt.unzig(g[i + 1]);
                    i += 2;
                    if (cmd == 1) {
                        if (cur != null && n >= 4) out.add(java.util.Arrays.copyOf(cur, n));
                        cur = new float[Math.max(16, g.length)];
                        n = 0;
                    }
                    if (cur == null) continue;
                    if (n + 2 > cur.length) cur = java.util.Arrays.copyOf(cur, cur.length * 2);
                    cur[n++] = cx * scale - ox; cur[n++] = cy * scale - oy;
                }
            }
            if (cur != null && n >= 4) out.add(java.util.Arrays.copyOf(cur, n));
            return out;
        }

        static Path line(float[] pts, boolean backwards) {
            Path p = new Path();
            int m = pts.length / 2;
            for (int k = 0; k < m; k++) {
                int j = backwards ? m - 1 - k : k;
                if (k == 0) p.moveTo(pts[2 * j], pts[2 * j + 1]); else p.lineTo(pts[2 * j], pts[2 * j + 1]);
            }
            return p;
        }

        static float lengthOf(float[] pts) {
            float d = 0;
            for (int k = 2; k + 1 < pts.length; k += 2) d += (float) Math.hypot(pts[k] - pts[k - 2], pts[k + 1] - pts[k - 1]);
            return d;
        }

        /** A line feature's path, last point first. */
        Path reversed(Feature f) {
            ArrayList<float[]> pts = new ArrayList<>();
            int[] g = f.geometry;
            int cx = 0, cy = 0, i = 0;
            while (i < g.length) {
                int cmd = g[i] & 7, count = g[i] >>> 3;
                i++;
                if (cmd == 7) continue;
                for (int k = 0; k < count && i + 1 < g.length; k++) {
                    cx += Mvt.unzig(g[i]); cy += Mvt.unzig(g[i + 1]);
                    i += 2;
                    pts.add(new float[]{cx * scale - ox, cy * scale - oy});
                }
            }
            Path p = new Path();
            for (int k = pts.size() - 1; k >= 0; k--) {
                if (k == pts.size() - 1) p.moveTo(pts.get(k)[0], pts.get(k)[1]); else p.lineTo(pts.get(k)[0], pts.get(k)[1]);
            }
            return p;
        }

        @SuppressWarnings("unchecked")
        static List<Path>[] newLists(int n) {
            List<Path>[] a = new List[n];
            for (int i = 0; i < n; i++) a[i] = new ArrayList<>();
            return a;
        }

        @SuppressWarnings("unchecked")
        static List<Boolean>[] newBoolLists(int n) {
            List<Boolean>[] a = new List[n];
            for (int i = 0; i < n; i++) a[i] = new ArrayList<>();
            return a;
        }
    }

    // ---- Mapbox Vector Tile decoding ---------------------------------------------------------------

    static final class Tile {
        final List<Layer> layers = new ArrayList<>();
        Layer layer(String name) {
            for (Layer l : layers) if (l.name.equals(name)) return l;
            return null;
        }
    }

    static final class Layer {
        String name = "";
        int extent = 4096;
        final List<String> keys = new ArrayList<>();
        final List<Object> values = new ArrayList<>();
        final List<Feature> features = new ArrayList<>();
        private HashMap<String, Integer> keyIndex;

        /** A feature's value for a key, as text, or null. */
        String str(Feature f, String key) {
            if (keyIndex == null) {
                keyIndex = new HashMap<>();
                for (int i = 0; i < keys.size(); i++) keyIndex.put(keys.get(i), i);
            }
            Integer k = keyIndex.get(key);
            if (k == null) return null;
            int[] tags = f.tags;
            for (int i = 0; i + 1 < tags.length; i += 2) {
                if (tags[i] == k) {
                    int v = tags[i + 1];
                    Object o = v >= 0 && v < values.size() ? values.get(v) : null;
                    return o == null ? null : String.valueOf(o);
                }
            }
            return null;
        }
    }

    static final class Feature {
        int type;
        int[] tags = new int[0], geometry = new int[0];
    }

    /** A small protocol-buffer reader for the vector tile format (version 2). */
    static final class Mvt {
        private final byte[] b;
        private int pos;
        private final int end;

        private Mvt(byte[] b, int pos, int end) { this.b = b; this.pos = pos; this.end = end; }

        static int unzig(int n) { return (n >>> 1) ^ -(n & 1); }

        static Tile parse(byte[] data) {
            Tile t = new Tile();
            Mvt r = new Mvt(data, 0, data.length);
            while (r.pos < r.end) {
                long tag = r.varint();
                int field = (int) (tag >>> 3), wire = (int) (tag & 7);
                if (field == 3 && wire == 2) {
                    int len = (int) r.varint();
                    t.layers.add(layer(new Mvt(data, r.pos, r.pos + len)));
                    r.pos += len;
                } else r.skip(wire);
            }
            return t;
        }

        private static Layer layer(Mvt r) {
            Layer l = new Layer();
            while (r.pos < r.end) {
                long tag = r.varint();
                int field = (int) (tag >>> 3), wire = (int) (tag & 7);
                if (wire == 2 && (field == 1 || field == 2 || field == 3 || field == 4)) {
                    int len = (int) r.varint();
                    Mvt sub = new Mvt(r.b, r.pos, r.pos + len);
                    if (field == 1) l.name = sub.string(len);
                    else if (field == 2) l.features.add(feature(sub));
                    else if (field == 3) l.keys.add(sub.string(len));
                    else l.values.add(value(sub));
                    r.pos += len;
                } else if (field == 5 && wire == 0) l.extent = (int) r.varint();
                else r.skip(wire);
            }
            return l;
        }

        private static Feature feature(Mvt r) {
            Feature f = new Feature();
            while (r.pos < r.end) {
                long tag = r.varint();
                int field = (int) (tag >>> 3), wire = (int) (tag & 7);
                if ((field == 2 || field == 4) && wire == 2) {
                    int len = (int) r.varint();
                    int stop = r.pos + len;
                    int[] buf = new int[Math.max(4, len)];
                    int n = 0;
                    while (r.pos < stop) {
                        if (n == buf.length) buf = java.util.Arrays.copyOf(buf, n * 2);
                        buf[n++] = (int) r.varint();
                    }
                    int[] out = java.util.Arrays.copyOf(buf, n);
                    if (field == 2) f.tags = out; else f.geometry = out;
                } else if (field == 3 && wire == 0) f.type = (int) r.varint();
                else r.skip(wire);
            }
            return f;
        }

        private static Object value(Mvt r) {
            Object v = null;
            while (r.pos < r.end) {
                long tag = r.varint();
                int field = (int) (tag >>> 3), wire = (int) (tag & 7);
                switch (field) {
                    case 1: { int len = (int) r.varint(); v = new String(r.b, r.pos, len, java.nio.charset.StandardCharsets.UTF_8); r.pos += len; break; }
                    case 2: v = Float.intBitsToFloat(r.fixed32()); break;
                    case 3: v = Double.longBitsToDouble(r.fixed64()); break;
                    case 4: case 5: v = r.varint(); break;
                    case 6: { long n = r.varint(); v = (n >>> 1) ^ -(n & 1); break; }
                    case 7: v = r.varint() != 0; break;
                    default: r.skip(wire);
                }
            }
            return v;
        }

        private String string(int len) { return new String(b, pos, len, java.nio.charset.StandardCharsets.UTF_8); }

        private long varint() {
            long result = 0;
            int shift = 0;
            while (pos < end) {
                int x = b[pos++] & 0xFF;
                result |= (long) (x & 0x7F) << shift;
                if ((x & 0x80) == 0) break;
                shift += 7;
            }
            return result;
        }

        private int fixed32() {
            int v = (b[pos] & 0xFF) | (b[pos + 1] & 0xFF) << 8 | (b[pos + 2] & 0xFF) << 16 | (b[pos + 3] & 0xFF) << 24;
            pos += 4;
            return v;
        }

        private long fixed64() {
            long lo = fixed32() & 0xFFFFFFFFL, hi = fixed32() & 0xFFFFFFFFL;
            return lo | hi << 32;
        }

        private void skip(int wire) {
            if (wire == 0) varint();
            else if (wire == 1) pos += 8;
            else if (wire == 2) pos += (int) varint();
            else if (wire == 5) pos += 4;
            else pos = end;
        }
    }
}
