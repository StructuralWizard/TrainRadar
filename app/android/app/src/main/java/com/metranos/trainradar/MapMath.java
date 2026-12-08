package com.metranos.trainradar;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Base64;

/**
 * The arithmetic behind Google's map in the app (docs/plan-google-map.md),
 * kept free of Android classes so the JVM unit tests can run it.
 *
 * The page's points (trains, buses, stations) are drawn on a canvas above
 * the map, not as one Google marker each. Their screen positions come from
 * a homography: the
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
     * The homography from Mercator to screen for four points of the map's
     * projection, centred and scaled first so the system is well
     * conditioned at street zoom; null when degenerate.
     */
    static double[] screenHomography(double[] x, double[] y, double[] u, double[] v) {
        double cx = (x[0] + x[2]) / 2, cy = (y[0] + y[2]) / 2;
        double k = Math.max(Math.abs(x[1] - x[0]), Math.abs(y[2] - y[0]));
        if (k == 0) return null;
        double[] xs = new double[4], ys = new double[4];
        for (int i = 0; i < 4; i++) {
            xs[i] = (x[i] - cx) / k;
            ys[i] = (y[i] - cy) / k;
        }
        double[] hm = homography(xs, ys, u, v);
        if (hm == null) return null;
        // H · T, T = [[1/k,0,-cx/k],[0,1/k,-cy/k],[0,0,1]].
        return new double[] {
            hm[0] / k, hm[1] / k, hm[2] - (hm[0] * cx + hm[1] * cy) / k,
            hm[3] / k, hm[4] / k, hm[5] - (hm[3] * cx + hm[4] * cy) / k,
            hm[6] / k, hm[7] / k, hm[8] - (hm[6] * cx + hm[7] * cy) / k,
        };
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

}
