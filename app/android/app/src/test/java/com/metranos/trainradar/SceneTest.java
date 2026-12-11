package com.metranos.trainradar;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Base64;
import org.json.JSONObject;
import org.junit.Test;

public class SceneTest {
    static String floats(float... v) {
        ByteBuffer b = ByteBuffer.allocate(v.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (float f : v) b.putFloat(f);
        return Base64.getEncoder().encodeToString(b.array());
    }

    @Test
    public void pointsParseWithStylesTextsAndKeys() throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", "trains");
        o.put("kind", "points");
        o.put("z", 7);
        o.put("minzoom", 4);
        o.put("styles", new org.json.JSONArray("[{\"t\":\"c\",\"r\":[" + "1,".repeat(22) + "9],\"fill\":-15429571},{\"t\":\"s\",\"icon\":\"tr-arrow\",\"tsz\":12}]"));
        o.put("data", floats(-0.1278f, 51.5074f, 1, 90, 2, 2.17f, 41.38f, 0, Float.NaN, 0));
        o.put("keys", "t1\nt2");
        o.put("texts", "C5 +3\n");
        Scene.Layer l = Scene.parse(o);
        assertEquals(2, l.n);
        assertEquals(7, l.z);
        assertEquals(1, l.style[0]);
        assertEquals(90f, l.rot[0], 0);
        assertEquals(0f, l.rot[1], 0);
        assertEquals("C5 +3", l.texts[0]);
        assertEquals("", l.texts[1]);
        assertEquals("t2", l.keys[1]);
        assertEquals(MapMath.mercX(-0.1278f), l.x[0], 1e-12);
        assertEquals("tr-arrow", l.styles[1].icon);
        assertEquals(9f, l.styles[0].r.at(22), 0);
        assertEquals(5f, l.styles[0].r.at(21.5), 1e-5);
        assertEquals(-15429571, l.styles[0].fill.at(10));
        assertFalse(l.visibleAt(3));
        assertTrue(l.visibleAt(4));
    }

    @Test
    public void linesParseIntoPartsWithBoundingBoxes() throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", "track");
        o.put("kind", "lines");
        o.put("mode", "tile");
        o.put("styles", new org.json.JSONArray("[{\"t\":\"ln\",\"w\":3,\"col\":-1}]"));
        o.put("data", floats(0, 2, 2, 0, 0, 1, 1, 3, 2, 2, 3, 3, 4, 4));
        Scene.Layer l = Scene.parse(o);
        assertEquals(1, l.n);
        assertEquals(2, l.parts[0].length);
        assertEquals(6, l.parts[0][1].length);
        assertEquals(MapMath.mercX(0), l.bbox[0], 1e-12);
        assertEquals(MapMath.mercX(4), l.bbox[2], 1e-12);
        assertEquals(3f, l.styles[0].w.at(10), 0);
    }

    @Test
    public void pointsGlideFromWhereTheyWereDrawn() throws Exception {
        JSONObject o = new JSONObject();
        o.put("kind", "points");
        o.put("styles", new org.json.JSONArray("[{\"t\":\"c\"}]"));
        o.put("data", floats(0, 0, 0, 0, 0));
        o.put("keys", "a");
        Scene.Layer prev = Scene.parse(o);
        prev.gx = new double[] {MapMath.mercX(-1)};
        prev.gy = new double[] {prev.y[0]};
        o.put("data", floats(1, 0, 0, 0, 0, 2, 0, 0, 0, 0));
        o.put("keys", "a\nb");
        Scene.Layer next = Scene.parse(o);
        double[] fx = new double[2], fy = new double[2];
        Scene.glideFrom(next, prev, 0.5, fx, fy);
        assertEquals(MapMath.mercX(-0.5), fx[0], 1e-9);
        assertEquals(next.x[1], fx[1], 0);
    }

    /** Points with no key start where they are: they once all flew from the last unkeyed point's place. */
    @Test
    public void pointsWithoutKeysDoNotGlideFromEachOther() throws Exception {
        JSONObject o = new JSONObject();
        o.put("kind", "points");
        o.put("styles", new org.json.JSONArray("[{\"t\":\"c\"}]"));
        o.put("data", floats(0, 0, 0, 0, 0, 5, 5, 0, 0, 0));
        Scene.Layer prev = Scene.parse(o);
        prev.gx = prev.x.clone();
        prev.gy = prev.y.clone();
        o.put("data", floats(1, 1, 0, 0, 0, 2, 2, 0, 0, 0));
        Scene.Layer next = Scene.parse(o);
        double[] fx = new double[2], fy = new double[2];
        Scene.glideFrom(next, prev, 1, fx, fy);
        assertEquals(next.x[0], fx[0], 0);
        assertEquals(next.y[0], fy[0], 0);
        assertEquals(next.x[1], fx[1], 0);
        assertEquals(next.y[1], fy[1], 0);
    }

    @Test
    public void pointInPolygonAndSegmentDistance() {
        double[][] square = {{0, 0, 1, 0, 1, 1, 0, 1, 0, 0}};
        assertTrue(SceneOverlay.inside(square, 0.5, 0.5));
        assertFalse(SceneOverlay.inside(square, 1.5, 0.5));
        assertEquals(1f, SceneOverlay.segment(0, 1, -5, 0, 5, 0), 1e-6);
        assertEquals(5f, SceneOverlay.segment(9, 3, 0, 0, 5, 0), 1e-6);
    }
}
