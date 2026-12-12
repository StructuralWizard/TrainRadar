package com.metranos.trainradar

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeSceneTest {
    @Test
    fun theBikeDocksShowFromTheZoomTheBusesDo() {
        val docks = NativeScene.bikeDocks(listOf(SceneBikeDock("1", 51.5, -0.1, 3))).first { it.id == "bike-docks" }
        val buses = NativeScene.buses(emptyList(), emptyList(), listOf(SceneBus("b", "12", 51.5, -0.1, null)), emptyList(), null, null).first { it.id == "buses" }
        assertEquals(buses.minzoom, docks.minzoom, 0f)
        // Below it, the shade over the area they cover: under the track, in the tiles.
        val area = NativeScene.bikeArea(listOf(-0.2, 51.5, 0.0, 51.5, -0.1, 51.6, -0.2, 51.5))
        assertEquals(NativeScene.BIKE_AREA_LAYERS, area.map { it.id }.toSet())
        assertEquals(listOf("fills", "lines"), area.map { it.kind })
        for (l in area) {
            assertEquals(docks.minzoom, l.maxzoom, 0f)
            assertEquals("tile", l.mode)
            assertTrue(l.z < 10)
        }
    }

    @Test
    fun zoomCurvesAsMapLibreInterpolates() {
        val stops = doubleArrayOf(5.0, 2.5, 6.0, 4.0, 9.0, 5.5)
        assertEquals(2.5, NativeScene.interpolate(stops, 0.0), 1e-9) // clamped below
        assertEquals(3.25, NativeScene.interpolate(stops, 5.5), 1e-9)
        assertEquals(5.0, NativeScene.interpolate(stops, 8.0), 1e-9)
        assertEquals(5.5, NativeScene.interpolate(stops, 22.0), 1e-9) // clamped above
        assertEquals(5.5 + 3, NativeScene.interpolate(stops, 22.0, 3.0), 1e-9)
        val c = NativeScene.curve(stops, 0.5)
        assertEquals(Scene.ZOOMS, c.by.size)
        assertEquals(2.0f, c.at(6.0), 1e-6f)
        assertEquals(2.375f, c.at(7.5), 1e-6f) // between whole zooms, as Scene.Num does
    }

    @Test
    fun coloursAndHex() {
        assertEquals(0xF2DC2626.toInt(), NativeScene.colour(0xFFDC2626, 0.95).one)
        assertEquals(0xFF0F766E, NativeScene.hex("#0f766e"))
        assertNull(NativeScene.hex("red"))
        assertNull(NativeScene.hex(null))
    }

    // As the engine writes them (trackGeoJson, linesGeoJson, stationsGeoJson).
    private val track = """{"type":"FeatureCollection","features":[
        {"type":"Feature","properties":{"av":true,"ld":false,"md":false},"geometry":{"type":"LineString","coordinates":[[-3.69,40.41],[-4.0,39.9]]}},
        {"type":"Feature","properties":{"av":false,"ld":true,"md":false,"disused":true},"geometry":{"type":"MultiLineString","coordinates":[[[-3.0,40.0],[-2.9,40.1]],[[-2.8,40.2],[-2.7,40.3]]]}},
        {"type":"Feature","properties":{"av":false,"ld":false,"md":true,"kind":"metric"},"geometry":{"type":"LineString","coordinates":[[-5.8,43.3],[-5.9,43.4]]}},
        {"type":"Feature","properties":{"av":false,"ld":true,"md":false},"geometry":{"type":"Point","coordinates":[-3.0,40.0]}}]}"""

    @Test
    fun trackByKindWithCasingsFadedWhenOutOfUse() {
        val ls = NativeScene.track(track, 0.5)
        assertEquals(listOf("track-md-casing", "track-md", "track-ld-casing", "track-ld", "track-av-casing", "track-av"), ls.map { it.id })
        assertTrue(ls.all { it.kind == "lines" && it.mode == "tile" && it.group == "rail" })
        val ld = ls.first { it.id == "track-ld" }
        assertEquals(1, ld.n) // the point is left out
        assertEquals(2, ld.parts[0].size) // two parts
        assertEquals(0x66, (ld.styles[ld.style[0]].col.one ushr 24) and 0xff) // 0.4 opacity
        val md = ls.first { it.id == "track-md" }
        assertEquals(0xB45309, md.styles[md.style[0]].col.one and 0xffffff) // metre gauge
        val av = ls.first { it.id == "track-av" }
        assertEquals(0x6D28D9, av.styles[0].col.one and 0xffffff)
        // Mercator, with each item's box.
        assertEquals(MapMath.mercX(-3.69), av.parts[0][0][0], 1e-12)
        assertTrue(av.bbox[0] < av.bbox[2] && av.bbox[1] < av.bbox[3])
        // Small trains, thinner track: half the web's width at zoom 9.
        assertEquals(2.75f, av.styles[0].w.at(9.0), 1e-5f)
    }

    @Test
    fun linesInTheirColoursWithNoticesDashed() {
        val lines = """{"type":"FeatureCollection","features":[
            {"type":"Feature","properties":{"color":"#00a1e4","notice":true},"geometry":{"type":"LineString","coordinates":[[-3.7,40.4],[-3.6,40.5]]}},
            {"type":"Feature","properties":{"color":"#00a1e4"},"geometry":{"type":"LineString","coordinates":[[-3.7,40.4],[-3.8,40.3]]}},
            {"type":"Feature","properties":{"color":"bad"},"geometry":{"type":"LineString","coordinates":[[-3.7,40.4],[-3.9,40.2]]}}]}"""
        val ls = NativeScene.lines(lines, 1.0)
        assertEquals(listOf("lines-casing", "lines", "lines-notice"), ls.map { it.id })
        val l = ls[1]
        assertEquals(3, l.n)
        assertEquals(2, l.styles.size) // one per colour (the bad one red)
        assertEquals(0x00A1E4, l.styles[l.style[0]].col.one and 0xffffff)
        assertEquals(0xDC2626, l.styles[l.style[2]].col.one and 0xffffff)
        assertEquals(1, ls[2].n)
        assertArrayEquals(floatArrayOf(1.5f, 1.5f), ls[2].styles[0].dash, 0f)
    }

    @Test
    fun stationsByServiceAndZoom() {
        val st = """{"type":"FeatureCollection","features":[
            {"type":"Feature","properties":{"name":"Madrid-Puerta de Atocha","services":3},"geometry":{"type":"Point","coordinates":[-3.69,40.41]}},
            {"type":"Feature","properties":{"name":"Getafe Centro","services":2},"geometry":{"type":"Point","coordinates":[-3.73,40.31]}},
            {"type":"Feature","properties":{"name":"Toledo","services":1},"geometry":{"type":"Point","coordinates":[-4.02,39.86]}}]}"""
        val ls = NativeScene.stations(st).associateBy { it.id }
        assertEquals(2, ls["stations-ld"]!!.n) // long distance: 1 and 3
        assertEquals(6f, ls["stations-ld"]!!.minzoom)
        assertEquals(9f, ls["stations-ld"]!!.maxzoom)
        assertEquals(3, ls["stations"]!!.n)
        assertEquals(listOf("Madrid-Puerta de Atocha"), ls["station-labels-big"]!!.texts.toList())
        assertEquals(8f, ls["station-labels-big"]!!.minzoom)
        assertEquals(listOf("Getafe Centro", "Toledo"), ls["station-labels"]!!.texts.toList())
        val all = ls["stations"]!!
        // The interchange's ring is dark; Cercanías red; long distance teal.
        assertEquals(listOf(0x1F2937, 0xDC2626, 0x0F766E), all.style.map { all.styles[it].stroke.one and 0xffffff })
    }

    @Test
    fun trainsWithArrowsAndLabels() {
        val ts = listOf(
            SceneTrain("t1", 40.4, -3.7, 1, 90f, "C5 · +12"),
            SceneTrain("t2", 41.4, 2.1, 3, null, null),
        )
        val ls = NativeScene.trains(ts, 0.5).associateBy { it.id }
        val discs = ls["trains"]!!
        assertEquals(listOf("t1", "t2"), discs.keys.toList())
        assertEquals(listOf(1, 3), discs.style.toList())
        assertEquals(0xB45309, discs.styles[1].icol.one and 0xffffff)
        assertEquals(NativeScene.ICON_DOT, discs.styles[0].icon)
        // Small (0.5): the web's 1.15 at zoom 9, halved.
        assertEquals(0.575f, discs.styles[0].isz.at(9.0), 1e-5f)
        val heads = ls["trains-ring"]!!
        assertEquals(1, heads.n)
        assertEquals(90f, heads.rot[0])
        assertEquals("map", heads.styles[0].ialign)
        assertEquals(9f, heads.minzoom)
        val labels = ls["train-labels"]!!
        assertEquals(listOf("C5 · +12"), labels.texts.toList())
        assertEquals(11f, labels.minzoom)
        assertEquals("both", labels.styles[0].fit)
    }

    @Test
    fun trainLabelsAsFormatJs() {
        // The cases of web/js/format.test.mjs.
        assertEquals("C5 · +12", NativeScene.trainLabel("C5", "21047", 720, true, ""))
        assertEquals("AVE 3047 · +3", NativeScene.trainLabel("AVE", "03047", 180, false, ""))
        assertEquals("C3", NativeScene.trainLabel("C3", "20047", 20, true, ""))
        assertEquals("C3 · a su hora", NativeScene.trainLabel("C3", "20047", 20, true, "a su hora"))
        assertEquals("R2 · -2", NativeScene.trainLabel("R2", "1", -120, true, ""))
        assertNull(NativeScene.trainLabel("", "", 600, false, ""))
        assertEquals("MD 18000", NativeScene.trainLabel("MD", "18000", null, false, ""))
    }

    @Test
    fun trainsFromTheEnginesFrame() {
        val frame = """[["1023537C1","C1","23537","Atocha",-3.69,40.41,90.5,420,8],
            ["ld_00141","AVE","00141","Sevilla",-4.0,39.9,null,null,0],
            ["ouigo_1","OUIGO","06001","Barcelona",-3.0,40.5,null,null,4],
            ["nowhere","X","1","",null,null,null,null,0]]"""
        val t = NativeScene.trainsFromFrame(frame, "on time") { i -> if (i == 0) 2 else null }
        assertEquals(listOf("1023537C1", "ld_00141", "ouigo_1"), t.map { it.key })
        assertEquals(listOf(0, 1, 2), t.map { it.index })
        assertEquals(2, t[0].delayClass) // positions' class wins
        assertEquals(3, t[1].delayClass) // no delay: no data
        assertEquals(3, t[2].delayClass) // timetable only
        assertEquals(90.5f, t[0].bearing)
        assertNull(t[1].bearing)
        assertEquals("C1 · +7", t[0].label)
        assertEquals("AVE 141", t[1].label)
    }

    @Test
    fun iconsAreExactDistanceFields() {
        // The disc: inside positive, the edge at alpha 192 (SceneImages' 192 ± 24 a pixel).
        assertEquals(15.0, NativeIcons.dot(32.0, 32.0), 1e-9)
        assertEquals(0.0, NativeIcons.dot(32.0 + 15, 32.0), 1e-9)
        assertEquals(-5.0, NativeIcons.dot(32.0 + 20, 32.0), 1e-9)
        val px = NativeIcons.sdf(distance = NativeIcons::dot)
        assertEquals(64 * 64, px.size)
        assertEquals(255, px[32 * 64 + 32] ushr 24) // centre: well inside
        assertEquals(0, px[0] ushr 24) // corner: well outside
        // The arrow: inside its triangle, outside beside it, its tip on the edge.
        assertTrue(NativeIcons.head(32.0, 32.0) > 0)
        assertTrue(NativeIcons.head(20.0, 20.0) < 0)
        assertEquals(0.0, NativeIcons.head(32.0, 20.0), 1e-9)
        // A unit square: half a unit inside at its centre.
        assertEquals(0.5, NativeIcons.polygon(doubleArrayOf(0.0, 0.0, 1.0, 0.0, 1.0, 1.0, 0.0, 1.0), 0.5, 0.5), 1e-9)
    }

    @Test
    fun ringsForStoppedAndSelectedTrains() {
        val ts = listOf(
            SceneTrain("a", 40.0, -3.0, 0, null, null, flags = 1),
            SceneTrain("b", 40.1, -3.1, 0, null, null, flags = 2),
            SceneTrain("c", 40.2, -3.2, 0, null, null),
        )
        val ls = NativeScene.trains(ts, 1.0, selected = "c").associateBy { it.id }
        val stopped = ls["stopped-ring"]!!
        assertEquals(listOf("a", "b"), stopped.keys.toList())
        assertEquals(listOf(0, 1), stopped.style.toList()) // stopped thick, likely thin
        assertEquals(2.5f, stopped.styles[0].sw.at(10.0))
        assertEquals(listOf("c"), ls["selected-ring"]!!.keys.toList())
        assertEquals(0, NativeScene.trains(ts, 1.0, null, stopped = false).first { it.id == "stopped-ring" }.n)
        assertEquals(0, NativeScene.trains(ts, 1.0).first { it.id == "selected-ring" }.n)
    }

    @Test
    fun theUsersDotAndAccuracy() {
        val ls = NativeScene.user(40.0, -3.0, 100.0).associateBy { it.id }
        val dot = ls["user"]!!
        assertEquals(MapMath.mercX(-3.0), dot.x[0], 1e-12)
        val area = ls["user-accuracy"]!!
        assertEquals("fills", area.kind)
        // 100 m across in latitude: the ring's height in Mercator around 40°N.
        val ring = area.parts[0][0]
        val ys = ring.filterIndexed { i, _ -> i % 2 == 1 }
        val height = ys.max() - ys.min()
        assertEquals(MapMath.mercY(40.0 - 100 / 111_320.0) - MapMath.mercY(40.0 + 100 / 111_320.0), height, 1e-9)
    }

    /** A bus's arrow and label carry its id, so they glide with its dot (they once flew in from another bus's place). */
    @Test
    fun aBusesArrowAndLabelKeepItsKey() {
        val buses = listOf(SceneBus("b1", "12", 51.5, -0.1, 90f), SceneBus("b2", "", 51.6, -0.2, null), SceneBus("b3", "73", 51.7, -0.3, 10f))
        val ls = NativeScene.buses(emptyList(), emptyList(), buses, emptyList(), "b1", null).associateBy { it.id }
        assertEquals(listOf("b1", "b2", "b3"), ls["buses"]!!.keys.toList())
        assertEquals(listOf("b1", "b3"), ls["bus-heading"]!!.keys.toList())
        assertEquals(listOf("b1", "b3"), ls["bus-labels"]!!.keys.toList())
    }

    @Test
    fun busModeDrawsNoRailLayers() {
        val rail = NativeScene.user(40.0, -3.0, 100.0)
        assertEquals(rail, NativeScene.railShown(false, rail))
        assertTrue(NativeScene.railShown(true, rail).isEmpty())
    }
}
