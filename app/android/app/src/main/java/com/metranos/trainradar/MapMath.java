package com.metranos.trainradar;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Base64;

/**
 * The arithmetic behind Google's map in the app (docs/plan-google-map.md),
 * kept free of Android classes so the JVM unit tests can run it.
 *
 * Thousands of buses are drawn on a canvas above the map, not as one
 * Google marker each. Their screen positions come from a homography: the
 * map is a flat (Web Mercator) plane seen by a camera, so the mapping from
 * that plane to the screen is a projective transform, exact under tilt and
 * rotation. Four points the map's own projection places on the screen fix
 * it; every bus then costs a few multiplications instead of a call into the
 * map.
 */
final class MapMath {
    private MapMath() {}

    /** Web Mercator x in [0, 1) for a longitude. */
    static double mercX(double lon) {
        return (lon + 180.0) / 360.0;
    }

    /** Web Mercator y in [0, 1] for a latitude (0 at the north edge). */
    static double mercY(double lat) {
        double r = Math.toRadians(Math.max(-85.05112878, Math.min(85.05112878, lat)));
        return (1.0 - Math.log(Math.tan(r) + 1.0 / Math.cos(r)) / Math.PI) / 2.0;
    }

    /**
     * The homography taking (x, y) to (u, v) for four pairs, as the nine
     * entries of a 3×3 matrix with h[8] = 1; null when the points are
     * degenerate (three in a line).
     */
    static double[] homography(double[] x, double[] y, double[] u, double[] v) {
        double[][] a = new double[8][9];
        for (int i = 0; i < 4; i++) {
            a[2 * i] = new double[] {x[i], y[i], 1, 0, 0, 0, -u[i] * x[i], -u[i] * y[i], u[i]};
            a[2 * i + 1] = new double[] {0, 0, 0, x[i], y[i], 1, -v[i] * x[i], -v[i] * y[i], v[i]};
        }
        // Gaussian elimination with partial pivoting.
        for (int c = 0; c < 8; c++) {
            int p = c;
            for (int r = c + 1; r < 8; r++) if (Math.abs(a[r][c]) > Math.abs(a[p][c])) p = r;
            if (Math.abs(a[p][c]) < 1e-12) return null;
            double[] t = a[c];
            a[c] = a[p];
            a[p] = t;
            for (int r = 0; r < 8; r++) {
                if (r == c) continue;
                double f = a[r][c] / a[c][c];
                if (f == 0) continue;
                for (int k = c; k < 9; k++) a[r][k] -= f * a[c][k];
            }
        }
        double[] h = new double[9];
        for (int i = 0; i < 8; i++) h[i] = a[i][8] / a[i][i];
        h[8] = 1;
        return h;
    }

    /**
     * Apply a homography to (x, y); writes u and v to out and returns false
     * when the point is behind the camera.
     */
    static boolean apply(double[] h, double x, double y, float[] out) {
        double w = h[6] * x + h[7] * y + h[8];
        if (w <= 1e-12) return false;
        out[0] = (float) ((h[0] * x + h[1] * y + h[2]) / w);
        out[1] = (float) ((h[3] * x + h[4] * y + h[5]) / w);
        return true;
    }

    /**
     * Buses as the page sends them (web/js/nativemap.js busesPayload): ids
     * and route numbers one per line, and per bus four little-endian
     * float32s in base64: longitude, latitude, bearing (NaN when unknown)
     * and style (index into the palette, +100 for a faint bus).
     */
    static final class Buses {
        final int n;
        final String[] ids;
        final String[] routes;
        final double[] x; // Web Mercator
        final double[] y;
        final float[] lon;
        final float[] lat;
        final float[] bearing;
        final int[] style;

        Buses(int n) {
            this.n = n;
            ids = new String[n];
            routes = new String[n];
            x = new double[n];
            y = new double[n];
            lon = new float[n];
            lat = new float[n];
            bearing = new float[n];
            style = new int[n];
        }

        static Buses parse(String idList, String routeList, String data) {
            byte[] raw = data == null || data.isEmpty() ? new byte[0] : Base64.getDecoder().decode(data);
            FloatBuffer f = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
            int n = f.remaining() / 4;
            String[] ids = split(idList, n);
            String[] routes = split(routeList, n);
            Buses b = new Buses(n);
            for (int i = 0; i < n; i++) {
                b.ids[i] = ids[i];
                b.routes[i] = routes[i];
                b.lon[i] = f.get(4 * i);
                b.lat[i] = f.get(4 * i + 1);
                b.bearing[i] = f.get(4 * i + 2);
                b.style[i] = Math.round(f.get(4 * i + 3));
                b.x[i] = mercX(b.lon[i]);
                b.y[i] = mercY(b.lat[i]);
            }
            return b;
        }
    }

    /** Points as the page sends a line: little-endian float32 pairs (lon, lat) in base64. */
    static float[] points(String data) {
        byte[] raw = data == null || data.isEmpty() ? new byte[0] : Base64.getDecoder().decode(data);
        FloatBuffer f = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        float[] out = new float[f.remaining() & ~1];
        f.get(out);
        return out;
    }

    /** "a\nb\nc" as n strings ("" past the end). */
    static String[] split(String list, int n) {
        String[] out = new String[n];
        String[] parts = list == null || list.isEmpty() ? new String[0] : list.split("\n", -1);
        for (int i = 0; i < n; i++) out[i] = i < parts.length ? parts[i] : "";
        return out;
    }

    /** A bus dot's radius in dp at a MapLibre zoom (as web/js/map.js draws them). */
    static float busRadius(double zoom) {
        double[] z = {10, 12, 14, 17};
        double[] r = {3, 3.5, 5.5, 8};
        if (zoom <= z[0]) return (float) r[0];
        for (int i = 1; i < z.length; i++) {
            if (zoom <= z[i]) return (float) (r[i - 1] + (r[i] - r[i - 1]) * (zoom - z[i - 1]) / (z[i] - z[i - 1]));
        }
        return (float) r[r.length - 1];
    }
}
