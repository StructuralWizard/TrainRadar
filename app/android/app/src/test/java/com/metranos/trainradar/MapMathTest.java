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
    public void busesDecodeAsTheBridgeSendsThem() {
        ByteBuffer b = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
        b.putFloat(-0.1278f).putFloat(51.5074f).putFloat(90f).putFloat(2f);
        b.putFloat(-0.2f).putFloat(51.4f).putFloat(Float.NaN).putFloat(100f);
        String data = Base64.getEncoder().encodeToString(b.array());
        MapMath.Buses buses = MapMath.Buses.parse("a1\nb2", "9\n", data);
        assertEquals(2, buses.n);
        assertEquals("a1", buses.ids[0]);
        assertEquals("b2", buses.ids[1]);
        assertEquals("9", buses.routes[0]);
        assertEquals("", buses.routes[1]);
        assertEquals(-0.1278f, buses.lon[0], 1e-6);
        assertEquals(90f, buses.bearing[0], 0);
        assertTrue(Float.isNaN(buses.bearing[1]));
        assertEquals(2, buses.style[0]);
        assertEquals(100, buses.style[1]);
        assertEquals(MapMath.mercX(-0.2f), buses.x[1], 1e-12);
        assertEquals(0, MapMath.Buses.parse("", "", "").n);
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
    public void busDotsGrowWithZoom() {
        assertEquals(3f, MapMath.busRadius(9), 0);
        assertEquals(3.5f, MapMath.busRadius(12), 1e-6);
        assertEquals(8f, MapMath.busRadius(19), 0);
        assertTrue(MapMath.busRadius(15) > MapMath.busRadius(13));
    }
}
