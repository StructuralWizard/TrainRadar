package com.metranos.trainradar;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Base64;
import org.junit.Test;

public class MapMathTest {
    @Test
    public void mercatorMatchesTheTileGrid() {
        assertEquals(0.5, MapMath.mercX(0), 1e-12);
        assertEquals(0.5, MapMath.mercY(0), 1e-12);
        // London is in zoom-11 tile 1023/681 (js/buses.js tileXY).
        assertEquals(1023, (int) Math.floor(MapMath.mercX(-0.1278) * 2048));
        assertEquals(681, (int) Math.floor(MapMath.mercY(51.5074) * 2048));
    }

    /** A tilted, rotated camera is a projective map; four points recover it exactly. */
    @Test
    public void homographyRecoversAProjectiveMap() {
        double[] truth = {120, -35, 400, 22, 140, 900, 0.0004, 0.0009, 1};
        double[] x = {0, 1000, 1000, 0}, y = {0, 0, 1000, 1000};
        double[] u = new double[4], v = new double[4];
        float[] out = new float[2];
        for (int i = 0; i < 4; i++) {
            assertTrue(MapMath.apply(truth, x[i], y[i], out));
            u[i] = out[0];
            v[i] = out[1];
        }
        double[] h = MapMath.homography(x, y, u, v);
        float[] a = new float[2], b = new float[2];
        for (double[] p : new double[][] {{500, 500}, {137, 912}, {-300, 40}}) {
            assertTrue(MapMath.apply(truth, p[0], p[1], a));
            assertTrue(MapMath.apply(h, p[0], p[1], b));
            assertEquals(a[0], b[0], 0.05);
            assertEquals(a[1], b[1], 0.05);
        }
    }

    @Test
    public void degeneratePointsGiveNoHomography() {
        double[] x = {0, 1, 2, 3}, y = {0, 1, 2, 3};
        assertNull(MapMath.homography(x, y, x, y));
    }

    @Test
    public void behindTheCameraIsNotDrawn() {
        double[] h = {1, 0, 0, 0, 1, 0, 0, -1, 1};
        assertFalse(MapMath.apply(h, 0, 2, new float[2]));
    }

    @Test
    public void linePointsDecode() {
        ByteBuffer b = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
        b.putFloat(1f).putFloat(2f).putFloat(3f).putFloat(4f);
        float[] p = MapMath.points(Base64.getEncoder().encodeToString(b.array()));
        assertEquals(4, p.length);
        assertEquals(3f, p[2], 0);
    }

    @Test
    public void conditionedHomographyMatchesThePlainOne() {
        double[] x = {0.4990, 0.5010, 0.5010, 0.4990}, y = {0.3320, 0.3320, 0.3335, 0.3335};
        double[] u = {216, 864, 900, 180}, v = {800, 800, 2000, 2000};
        double[] h = MapMath.screenHomography(x, y, u, v);
        float[] out = new float[2];
        for (int i = 0; i < 4; i++) {
            assertTrue(MapMath.apply(h, x[i], y[i], out));
            assertEquals(u[i], out[0], 0.01);
            assertEquals(v[i], out[1], 0.01);
        }
    }
}
