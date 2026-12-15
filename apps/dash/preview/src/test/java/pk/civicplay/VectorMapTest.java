package pk.civicplay;

import android.graphics.Bitmap;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * The offline map's tile decoder and painter, on a small hand-made vector tile: water, a park,
 * buildings, roads of several classes with a name along one, and a place label.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = App.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class VectorMapTest {

    // ---- A minimal vector tile encoder ------------------------------------------------------------

    static final class Pb {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        Pb varint(long v) { while ((v & ~0x7FL) != 0) { out.write((int) ((v & 0x7F) | 0x80)); v >>>= 7; } out.write((int) v); return this; }
        Pb tag(int field, int wire) { return varint((long) field << 3 | wire); }
        Pb bytes(int field, byte[] b) { tag(field, 2); varint(b.length); out.write(b, 0, b.length); return this; }
        Pb str(int field, String s) { return bytes(field, s.getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
        Pb packed(int field, int[] v) { Pb p = new Pb(); for (int x : v) p.varint(x & 0xFFFFFFFFL); return bytes(field, p.out.toByteArray()); }
        byte[] done() { return out.toByteArray(); }
    }

    static int zz(int n) { return (n << 1) ^ (n >> 31); }

    /** Geometry commands for a line through the points, or a closed ring if ring is true. */
    static int[] geom(int[][] pts, boolean ring) {
        List<Integer> g = new ArrayList<>();
        int cx = 0, cy = 0;
        g.add(1 | 1 << 3);
        g.add(zz(pts[0][0] - cx)); g.add(zz(pts[0][1] - cy)); cx = pts[0][0]; cy = pts[0][1];
        g.add(2 | (pts.length - 1) << 3);
        for (int i = 1; i < pts.length; i++) { g.add(zz(pts[i][0] - cx)); g.add(zz(pts[i][1] - cy)); cx = pts[i][0]; cy = pts[i][1]; }
        if (ring) g.add(7 | 1 << 3);
        int[] a = new int[g.size()];
        for (int i = 0; i < a.length; i++) a[i] = g.get(i);
        return a;
    }

    static final class LayerB {
        final String name;
        final List<String> keys = new ArrayList<>(), values = new ArrayList<>();
        final List<byte[]> features = new ArrayList<>();
        LayerB(String name) { this.name = name; }
        int key(String k) { int i = keys.indexOf(k); if (i < 0) { keys.add(k); i = keys.size() - 1; } return i; }
        int val(String v) { int i = values.indexOf(v); if (i < 0) { values.add(v); i = values.size() - 1; } return i; }
        LayerB add(int type, int[] geometry, String... kv) {
            int[] tags = new int[kv.length];
            for (int i = 0; i + 1 < kv.length; i += 2) { tags[i] = key(kv[i]); tags[i + 1] = val(kv[i + 1]); }
            features.add(new Pb().packed(2, tags).tag(3, 0).varint(type).packed(4, geometry).done());
            return this;
        }
        byte[] build() {
            Pb p = new Pb().tag(15, 0).varint(2).str(1, name);
            for (byte[] f : features) p.bytes(2, f);
            for (String k : keys) p.str(3, k);
            for (String v : values) p.bytes(4, new Pb().str(1, v).done());
            p.tag(5, 0).varint(4096);
            return p.done();
        }
    }

    static byte[] sampleTile() {
        int[][] waterRing = {{2600, 2600}, {4200, 2600}, {4200, 4200}, {2600, 4200}, {2600, 2600}};
        int[][] parkRing = {{300, 300}, {1500, 300}, {1500, 1300}, {300, 1300}, {300, 300}};
        LayerB water = new LayerB("water").add(3, geom(waterRing, true), "class", "lake");
        LayerB park = new LayerB("park").add(3, geom(parkRing, true), "class", "park");
        LayerB building = new LayerB("building");
        for (int i = 0; i < 6; i++) {
            int x = 1800 + i * 130, y = 600;
            building.add(3, geom(new int[][]{{x, y}, {x + 100, y}, {x + 100, y + 140}, {x, y + 140}, {x, y}}, true));
        }
        LayerB roads = new LayerB("transportation")
            .add(2, geom(new int[][]{{-100, 3800}, {4200, 200}}, false), "class", "primary")
            .add(2, geom(new int[][]{{-100, 2000}, {4200, 2000}}, false), "class", "minor")
            .add(2, geom(new int[][]{{1000, -100}, {1000, 4200}}, false), "class", "secondary")
            .add(2, geom(new int[][]{{1700, 900}, {2500, 900}}, false), "class", "service")
            .add(2, geom(new int[][]{{200, 1500}, {1400, 1500}}, false), "class", "path");
        LayerB names = new LayerB("transportation_name")
            .add(2, geom(new int[][]{{-100, 3800}, {4200, 200}}, false), "class", "primary", "name", "شارع دستور", "name:en", "Constitution Avenue")
            .add(2, geom(new int[][]{{-100, 2000}, {4200, 2000}}, false), "class", "minor", "name", "Street 12");
        LayerB place = new LayerB("place").add(1, new int[]{1 | 1 << 3, zz(2300), zz(1600)}, "class", "suburb", "name", "Blue Area");
        Pb t = new Pb();
        for (LayerB l : new LayerB[]{water, park, building, roads, names, place}) t.bytes(3, l.build());
        return t.done();
    }

    @Test public void decodesAndDraws() throws Exception {
        VectorMap.Tile t = VectorMap.Mvt.parse(sampleTile());
        assertEquals(6, t.layers.size());
        VectorMap.Layer names = t.layer("transportation_name");
        assertNotNull(names);
        assertEquals("Constitution Avenue", names.str(names.features.get(0), "name:en"));
        assertEquals(4096, names.extent);
        assertEquals(5, t.layer("transportation").features.size());

        File out = new File(System.getProperty("preview.out", "build/shots"));
        out.mkdirs();
        String[] what = {"z14", "z16"};
        for (int style = 0; style < 2; style++) {
            for (String w : what) {
                Bitmap b = w.equals("z14") ? VectorMap.draw(t, style, 14, 0, 0, 0) : VectorMap.draw(t, style, 16, 2, 1, 1);
                // The roads must actually be on the tile: some pixels differ from the land colour.
                int land = style == Tiles.DARK ? VectorMap.Style.DARK.land : VectorMap.Style.LIGHT.land, other = 0;
                for (int y = 0; y < b.getHeight(); y += 8) for (int x = 0; x < b.getWidth(); x += 8) if (b.getPixel(x, y) != land) other++;
                assertTrue("tile has drawing", other > 200);
                try (FileOutputStream f = new FileOutputStream(new File(out, "offline-" + (style == 0 ? "dark" : "light") + "-" + w + ".png"))) {
                    b.compress(Bitmap.CompressFormat.PNG, 100, f);
                }
            }
        }
    }
}
