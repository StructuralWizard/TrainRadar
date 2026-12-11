package com.metranos.trainradar;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The page's layers as Google's map draws them (docs/plan-google-map.md,
 * step 2): parsed from what web/js/mapstyle.js sends, kept free of Android
 * classes so the JVM unit tests can run it.
 *
 * Each layer has styles (values given once, or for every MapLibre zoom
 * 0–22 when they depend on the zoom) and items in Web Mercator: points
 * (trains, buses, stations, labels), lines, polygons or heat points.
 */
public final class Scene {
    private Scene() {}

    static final int ZOOMS = 23;

    /** A number given once or for every zoom. */
    public static final class Num {
        final float one;
        final float[] by;

        Num(float one, float[] by) {
            this.one = one;
            this.by = by;
        }

        float at(double zoom) {
            if (by == null) return one;
            if (zoom <= 0) return by[0];
            if (zoom >= ZOOMS - 1) return by[ZOOMS - 1];
            int i = (int) Math.floor(zoom);
            float t = (float) (zoom - i);
            return by[i] + (by[i + 1] - by[i]) * t;
        }

        static Num of(Object v, float dflt) {
            if (v instanceof JSONArray) {
                JSONArray a = (JSONArray) v;
                float[] by = new float[ZOOMS];
                for (int i = 0; i < ZOOMS; i++) by[i] = (float) a.optDouble(Math.min(i, a.length() - 1), dflt);
                return new Num(by[0], by);
            }
            if (v instanceof Number) return new Num(((Number) v).floatValue(), null);
            return new Num(dflt, null);
        }
    }

    /** An ARGB colour given once or for every zoom. */
    public static final class Colour {
        final int one;
        final int[] by;

        Colour(int one, int[] by) {
            this.one = one;
            this.by = by;
        }

        int at(double zoom) {
            if (by == null) return one;
            int i = (int) Math.max(0, Math.min(ZOOMS - 1, Math.round(zoom)));
            return by[i];
        }

        static Colour of(Object v) {
            if (v instanceof JSONArray) {
                JSONArray a = (JSONArray) v;
                int[] by = new int[ZOOMS];
                for (int i = 0; i < ZOOMS; i++) by[i] = (int) a.optLong(Math.min(i, a.length() - 1), 0);
                return new Colour(by[0], by);
            }
            if (v instanceof Number) return new Colour(((Number) v).intValue(), null);
            return new Colour(0, null);
        }
    }

    /** A style: what is set depends on its type t (c circle, s symbol, l line
     * label, ln line, f fill, h heat). */
    public static final class Style {
        String t = "";
        // circle
        Num r, sw;
        Colour fill, stroke;
        // symbol
        String icon = "";
        Num isz, iop, ihw;
        float iox, ioy;
        Colour icol, ihalo;
        String ialign = "auto";
        boolean iallow, iignore, iopt, tallow, tignore, topt;
        String fit = "none";
        float[] fitpad = new float[4];
        // text (symbols and line labels)
        Num tsz, thw;
        Colour tcol, thalo;
        String anchor = "center";
        float tox, toy, tmaxw = 10;
        // line and fill
        Num w;
        Colour col, out;
        float[] dash;
        String cap = "butt";
        // heat
        Num hr, hk, hop;
        int[] ramp = new int[0];
        // The tinted icon drawn last (SceneOverlay), and what it was for.
        Object bm;
        float bmScale = -1, bmHalo = -1;
        int bmIcol, bmIhalo;

        static Style of(JSONObject o) {
            Style s = new Style();
            s.t = o.optString("t", "");
            s.r = Num.of(o.opt("r"), 5);
            s.sw = Num.of(o.opt("sw"), 0);
            s.fill = Colour.of(o.opt("fill"));
            s.stroke = Colour.of(o.opt("stroke"));
            s.icon = o.optString("icon", "");
            s.isz = Num.of(o.opt("isz"), 1);
            s.iop = Num.of(o.opt("iop"), 1);
            s.ihw = Num.of(o.opt("ihw"), 0);
            JSONArray off = o.optJSONArray("ioff");
            if (off != null) {
                s.iox = (float) off.optDouble(0, 0);
                s.ioy = (float) off.optDouble(1, 0);
            }
            s.icol = Colour.of(o.opt("icol"));
            s.ihalo = Colour.of(o.opt("ihalo"));
            s.ialign = o.optString("ialign", "auto");
            s.iallow = o.optBoolean("iallow", false);
            s.iignore = o.optBoolean("iignore", false);
            s.iopt = o.optBoolean("iopt", false);
            s.fit = o.optString("fit", "none");
            JSONArray fp = o.optJSONArray("fitpad");
            if (fp != null) for (int i = 0; i < 4 && i < fp.length(); i++) s.fitpad[i] = (float) fp.optDouble(i, 0);
            s.tsz = Num.of(o.opt("tsz"), 16);
            s.thw = Num.of(o.opt("thw"), 0);
            s.tcol = Colour.of(o.opt("tcol"));
            s.thalo = Colour.of(o.opt("thalo"));
            s.anchor = o.optString("anchor", "center");
            JSONArray toff = o.optJSONArray("toff");
            if (toff != null) {
                s.tox = (float) toff.optDouble(0, 0);
                s.toy = (float) toff.optDouble(1, 0);
            }
            s.tallow = o.optBoolean("tallow", false);
            s.tignore = o.optBoolean("tignore", false);
            s.topt = o.optBoolean("topt", false);
            s.tmaxw = (float) o.optDouble("tmaxw", 10);
            s.w = Num.of(o.opt("w"), 1);
            s.col = Colour.of(o.opt("col"));
            s.out = Colour.of(o.opt("out"));
            JSONArray d = o.optJSONArray("dash");
            if (d != null && d.length() >= 2) {
                s.dash = new float[d.length() % 2 == 0 ? d.length() : d.length() * 2];
                for (int i = 0; i < s.dash.length; i++) s.dash[i] = (float) d.optDouble(i % d.length(), 1);
            }
            s.cap = o.optString("cap", "butt");
            s.hr = Num.of(o.opt("r"), 30);
            s.hk = Num.of(o.opt("k"), 1);
            s.hop = Num.of(o.opt("op"), 1);
            JSONArray ramp = o.optJSONArray("ramp");
            if (ramp != null) {
                s.ramp = new int[ramp.length()];
                for (int i = 0; i < s.ramp.length; i++) s.ramp[i] = (int) ramp.optLong(i, 0);
            }
            return s;
        }
    }

    /** One layer of the page's, as drawn natively. */
    public static final class Layer {
        String id = "";
        String kind = "points";
        String mode = "canvas";
        String group = "";
        int z;
        float minzoom = 0, maxzoom = 24;
        float spacing = 250;
        Style[] styles = new Style[0];
        long at; // when it came (uptime ms), for gliding
        /** Where each point glides from (Mercator), over glideMs from `at`. */
        double[] gx, gy;
        long glideMs;
        /** Each label's layout, kept between frames (SceneOverlay). */
        Object[] boxes;

        // points: one item per point
        int n;
        double[] x = new double[0], y = new double[0];
        int[] style = new int[0];
        float[] rot = new float[0], sort = new float[0], weight = new float[0];
        String[] keys = new String[0], texts = new String[0];
        // lines, fills, line labels: one item per feature; each has parts
        // (lines) or rings (polygons) of Mercator x, y pairs
        double[][][] parts = new double[0][][];
        double[] bbox = new double[0]; // minx, miny, maxx, maxy per item

        boolean visibleAt(double zoom) {
            return zoom >= minzoom && zoom < maxzoom;
        }

        boolean isPoints() {
            return kind.equals("points") || kind.equals("heat");
        }
    }

    /** Parse a layer from web/js/nativemap.js. */
    static Layer parse(JSONObject o) {
        Layer l = new Layer();
        l.id = o.optString("id", "");
        l.kind = o.optString("kind", "points");
        l.mode = o.optString("mode", "canvas");
        l.group = o.optString("group", l.id);
        l.z = o.optInt("z", 0);
        l.minzoom = (float) o.optDouble("minzoom", 0);
        l.maxzoom = (float) o.optDouble("maxzoom", 24);
        l.spacing = (float) o.optDouble("spacing", 250);
        JSONArray st = o.optJSONArray("styles");
        int ns = st == null ? 0 : st.length();
        l.styles = new Style[ns];
        for (int i = 0; i < ns; i++) {
            JSONObject so = st.optJSONObject(i);
            l.styles[i] = so == null ? new Style() : Style.of(so);
        }
        float[] f = floats(o.optString("data", ""));
        switch (l.kind) {
            case "points":
                points(l, f, 5);
                l.keys = split(o.optString("keys", ""), l.n);
                l.texts = split(o.optString("texts", ""), l.n);
                break;
            case "heat":
                points(l, f, 3);
                break;
            default:
                shapes(l, f);
                l.texts = split(o.optString("texts", ""), l.parts.length);
                break;
        }
        return l;
    }

    private static void points(Layer l, float[] f, int stride) {
        int n = f.length / stride;
        l.n = n;
        l.x = new double[n];
        l.y = new double[n];
        l.style = new int[n];
        l.rot = new float[n];
        l.sort = new float[n];
        l.weight = new float[n];
        for (int i = 0; i < n; i++) {
            int o = i * stride;
            l.x[i] = MapMath.mercX(f[o]);
            l.y[i] = MapMath.mercY(f[o + 1]);
            if (stride == 5) {
                l.style[i] = Math.max(0, Math.min(l.styles.length - 1, Math.round(f[o + 2])));
                l.rot[i] = Float.isNaN(f[o + 3]) ? 0 : f[o + 3];
                l.sort[i] = f[o + 4];
            } else {
                l.weight[i] = f[o + 2];
            }
        }
    }

    /** [style, nparts, (npoints, lon, lat…)…] per item. */
    private static void shapes(Layer l, float[] f) {
        java.util.List<double[][]> items = new java.util.ArrayList<>();
        java.util.List<Integer> styles = new java.util.ArrayList<>();
        int o = 0;
        while (o + 1 < f.length) {
            int s = Math.round(f[o]);
            int np = Math.round(f[o + 1]);
            o += 2;
            double[][] parts = new double[Math.max(0, np)][];
            for (int p = 0; p < np && o < f.length; p++) {
                int n = Math.round(f[o++]);
                double[] xy = new double[Math.max(0, n) * 2];
                for (int k = 0; k < n && o + 1 < f.length; k++, o += 2) {
                    xy[2 * k] = MapMath.mercX(f[o]);
                    xy[2 * k + 1] = MapMath.mercY(f[o + 1]);
                }
                parts[p] = xy;
            }
            items.add(parts);
            styles.add(Math.max(0, Math.min(l.styles.length - 1, s)));
        }
        l.parts = items.toArray(new double[0][][]);
        l.style = new int[styles.size()];
        l.bbox = new double[styles.size() * 4];
        for (int i = 0; i < l.style.length; i++) {
            l.style[i] = styles.get(i);
            double minx = Double.MAX_VALUE, miny = Double.MAX_VALUE, maxx = -Double.MAX_VALUE, maxy = -Double.MAX_VALUE;
            for (double[] xy : l.parts[i]) {
                for (int k = 0; k + 1 < xy.length; k += 2) {
                    minx = Math.min(minx, xy[k]);
                    maxx = Math.max(maxx, xy[k]);
                    miny = Math.min(miny, xy[k + 1]);
                    maxy = Math.max(maxy, xy[k + 1]);
                }
            }
            l.bbox[4 * i] = minx;
            l.bbox[4 * i + 1] = miny;
            l.bbox[4 * i + 2] = maxx;
            l.bbox[4 * i + 3] = maxy;
        }
        l.n = l.style.length;
    }

    static float[] floats(String data) {
        byte[] raw = data == null || data.isEmpty() ? new byte[0] : Base64.getDecoder().decode(data);
        FloatBuffer fb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        float[] out = new float[fb.remaining()];
        fb.get(out);
        return out;
    }

    static String[] split(String list, int n) {
        return MapMath.split(list, n);
    }

    /**
     * Where each point of a layer starts gliding from: where the same key
     * was drawn in the layer it replaces (`t` of the way through that
     * layer's glide), else where it is now. A point with no key has no
     * earlier self: it starts where it is (matching the empty key sent every
     * such point flying from one other point's place).
     */
    static void glideFrom(Layer next, Layer prev, double t, double[] fromX, double[] fromY) {
        Map<String, Integer> was = new HashMap<>(prev == null ? 0 : prev.n * 2);
        if (prev != null && prev.isPoints()) {
            for (int i = 0; i < prev.n; i++) {
                String key = prev.keys.length > i ? prev.keys[i] : "";
                if (key != null && !key.isEmpty()) was.put(key, i);
            }
        }
        for (int i = 0; i < next.n; i++) {
            Integer j = next.keys.length > i && next.keys[i] != null ? was.get(next.keys[i]) : null;
            if (j == null || prev.gx == null || j >= prev.gx.length) {
                fromX[i] = next.x[i];
                fromY[i] = next.y[i];
            } else {
                fromX[i] = prev.gx[j] + (prev.x[j] - prev.gx[j]) * t;
                fromY[i] = prev.gy[j] + (prev.y[j] - prev.gy[j]) * t;
            }
        }
    }
}
