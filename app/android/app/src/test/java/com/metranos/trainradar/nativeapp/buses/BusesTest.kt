package com.metranos.trainradar.nativeapp.buses

import com.metranos.trainradar.nativeapp.text.Format
import com.metranos.trainradar.nativeapp.text.WebTexts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The buses' tiles and facts (web buses.test.mjs), and Buses mode on a fake Worker. */
@OptIn(ExperimentalCoroutinesApi::class)
class BusesTest {
    /** The same lopsided town as the website's test: a block of docks and an arm to the east. */
    @Test
    fun theAreaTheDocksCoverHoldsThemAll() {
        fun dock(lon: Int, lat: Int) = Buses.parseBikes("""{"d":[["x","",$lon,$lat,1,0,1]]}""").single()
        val docks = (0 until 8).flatMap { x -> (0 until 5).map { y -> dock(-14000 + x * 400, 5150000 + y * 300) } } + (1 until 6).map { dock(-10800 + it * 900, 5150600) }
        val ring = Buses.bikesArea(docks)!!.chunked(2)
        assertEquals(37, ring.size)
        assertEquals(ring.first(), ring.last())
        fun inside(x: Double, y: Double): Boolean = ring.zipWithNext().count { (a, b) ->
            (a[1] > y) != (b[1] > y) && x < (b[0] - a[0]) * (y - a[1]) / (b[1] - a[1]) + a[0]
        } % 2 == 1
        for (d in docks) assertTrue("${d.lon} ${d.lat}", inside(d.lon, d.lat))
        assertFalse(inside(-0.07, 51.53)) // north of the arm: no docks, no shade
    }

    // Trafalgar Square, London: zoom-11 tile 1023/681.
    private val london = doubleArrayOf(-0.14, 51.48, -0.11, 51.5075, 14.0)

    @Test
    fun theTilesUnderAView() {
        assertEquals(1023 to 681, Buses.tileXY(-0.128, 51.508))
        assertEquals(listOf("1023/681"), Buses.tilesFor(london, 14.0))
        // Below the buses' zoom: none; with routes chosen they show from zoom 10.
        assertTrue(Buses.tilesFor(london, 11.0).isEmpty())
        assertEquals(listOf("1023/681"), Buses.tilesFor(london, 11.0, Buses.ROUTES_ZOOM))
        // A wide view: at most nine, the centre's first.
        val wide = Buses.tilesFor(doubleArrayOf(-1.0, 51.0, 1.0, 52.0), 12.0)
        assertEquals(9, wide.size)
        assertEquals("https://b.example/v1/tile/11/1023/681", Buses.tileUrl("https://b.example/", "1023/681"))
        assertEquals("https://b.example/v1/lines/11/1023/681", Buses.linesUrl("https://b.example/", "1023/681"))
    }

    private val tile = """{"at":1797060000,"z":11,"x":1023,"y":681,"b":[
        ["b1","24",-0.1281,51.5072,90,1797059990,"t24","r24","TfL"],
        ["b2","N9",-0.1300,51.5080,null,1797059980,null,null,null],
        ["b3","9",-0.1400,51.5080,270,1797059970,"t9","r9","TfL"],
        ["b4",null,-0.1290,51.5075,0,0,null,null,"Op"],
        ["bad","1",null,null,0,0,null,null,null]]}"""

    // Route 24 along the Strand; stop S at Trafalgar Square served by 24 and 9.
    private val lines = """{"z":11,"x":1023,"y":681,"r":[["24","TfL"],["9","TfL"]],
        "l":[[0,-12810,5150720,100,0,100,10],[1,-12900,5150800]],
        "s":[["490S","Trafalgar Square (Stop S)",-12760,5150740,0,1],["490X","Whitehall",-12700,5150500,1]]}"""

    @Test
    fun aLiveTilesBuses() {
        val t = Buses.parseTile(tile)!!
        assertEquals(1_797_060_000L, t.at)
        assertEquals(listOf("b1", "b2", "b3", "b4"), t.buses.map { it.id })
        val b = t.buses[0]
        assertEquals("24", b.route)
        assertEquals(90.0, b.bearing!!, 0.0)
        assertEquals("TfL", b.operator)
        assertNull(t.buses[1].bearing)
        assertEquals("", t.buses[3].route)
        assertNull(Buses.parseTile("not json"))
        // "9" before "24", night buses after the numbers; no empty route.
        assertEquals(listOf("9", "24", "N9"), Buses.routesOf(t.buses))
        // A bus in two tiles counts once.
        assertEquals(4, Buses.all(listOf(t, t)).size)
    }

    @Test
    fun aLinesTilesRoutesAndStops() {
        val t = Buses.parseLines(lines, "1023/681")!!
        assertEquals(listOf("24", "9"), t.routes.map { it.number })
        // The second line has one point only: dropped.
        assertEquals(1, t.lines.size)
        val (route, pts) = t.lines[0]
        assertEquals(0, route)
        assertEquals(listOf(-0.1281, 51.5072, -0.1271, 51.5072, -0.1261, 51.5073), pts.map { Math.round(it * 1e5) / 1e5 })
        val s = t.stops[0]
        assertEquals("490S", s.id)
        assertEquals("1023/681", s.key)
        assertEquals(-0.1276, s.lon, 1e-9)
        assertEquals(listOf("24", "9"), s.routes.map { it.number })
        assertEquals(listOf("490X"), Buses.stops(listOf(t), listOf("9")).filter { it.id == "490X" }.map { it.id })
        assertEquals(listOf("490S"), Buses.stops(listOf(t), listOf("24")).map { it.id })
        assertEquals("https://b.example/v1/stop/11/1023/681/490S", Buses.stopUrl("https://b.example/", s))
    }

    @Test
    fun stopLettersAndCompass() {
        assertEquals("S", Buses.stopLetter("Trafalgar Square (Stop S)"))
        assertEquals("B", Buses.stopLetter("Victoria Stand B"))
        assertEquals("", Buses.stopLetter("Whitehall"))
        assertEquals(0, Buses.compass(350.0))
        assertEquals(2, Buses.compass(90.0))
        assertEquals(7, Buses.compass(-45.0))
        assertNull(Buses.compass(null))
    }

    private val board = """{"id":"490S","r":[["24","TfL"],["9","TfL"]],"h":["Pimlico","Aldwych"],
        "d":[[1797059000,0,0,"old"],[1797059950,1,1,"t9"],[1797060300,0,0,"t24"]]}"""

    @Test
    fun aStopsDeparturesFromAMinuteAgo() {
        val d = Buses.departures(board, 1_797_060_000)!!
        assertEquals(listOf("t9", "t24"), d.map { it.trip })
        assertEquals("9", d[0].route)
        assertEquals("Aldwych", d[0].head)
        assertEquals(1, Buses.departures(board, 1_797_060_000, max = 1)!!.size)
        assertNull(Buses.departures("x", 0))
    }

    @Test
    fun busesOnTheirWayToAStop() {
        val buses = Buses.parseTile(tile)!!.buses
        val stop = Buses.parseLines(lines, "1023/681")!!.stops[0]
        val coming = Buses.coming(buses, stop)
        // b1 (24, heading east towards the stop); b3 (9) is heading west, away; N9 isn't the stop's route.
        assertEquals(listOf("b1"), coming.map { it.first.id })
        assertTrue(coming[0].second in 30.0..60.0)
    }

    // ---- The model ----

    private val en = """{"busZoomHint":"Zoom in to see buses","busesNone":"No buses here right now","busesError":"Bus positions aren't arriving",
        "busesOnMap":"{n} buses on the map","busesOnMapOne":"1 bus on the map","busTitle":"Bus","busHeading":"Heading {dir}","busOnlyRoute":"Only route {r}",
        "busAlsoRoute":"Also route {r}","busSource":"Live position from BODS.","busNoRoute":"Route not given by the operator","busStopSource":"Weekly timetable; buses live.",
        "busTowards":"towards {dest}","busNoticeDiversion":"Diversion","busNoticeClosure":"Closure","busNoticeOther":"Notice","busNoticeUntil":"until {date}",
        "busNoticesSource":"TfL's notices.","busNoticesSourceEngland":"BODS notices.","busStopNoTimes":"Times not available right now","busStopNoDepartures":"No departures in the next 3 hours","ago":"{t} ago"}"""
    private val f = Format(WebTexts("en") { if (it == "en") en else null }, "Europe/London")

    @Before
    fun main() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun reset() = Dispatchers.resetMain()

    private class Worker(val tile: String, val lines: String, val board: String?, val notices: String = "{}") {
        val asked = ArrayList<String>()
        var down = false
        fun fetch(url: String): String {
            asked += url.removePrefix("https://b.example/v1/")
            if (down) throw java.io.IOException("down")
            return when {
                url.contains("/tile/") -> tile
                url.contains("/lines/") -> lines
                url.endsWith("/notices") -> notices
                else -> board ?: throw java.io.IOException("no board")
            }
        }
    }

    private fun model(w: Worker, stored: String? = "buses", saved: ArrayList<String> = ArrayList()) =
        BusModel("https://b.example/", w::fetch, f, stored, { saved += it }, clock = { 1_797_060_000_000 }, io = UnconfinedTestDispatcher())

    @Test
    fun readsTheTilesUnderTheViewOnceInBusesMode() {
        val w = Worker(tile, lines, board)
        val saved = ArrayList<String>()
        val m = model(w, stored = null, saved = saved)
        assertFalse(m.mode.value)
        m.setView(london)
        assertTrue(w.asked.isEmpty())
        m.setMode(true)
        assertEquals(listOf("buses"), saved)
        assertEquals(listOf("tile/11/1023/681", "notices", "lines/11/1023/681"), w.asked)
        assertEquals("4 buses on the map", m.ui.value.status)
        assertEquals(1, m.ui.value.lines.size)
        assertEquals(2, m.ui.value.stops.size)
        // Zoomed out: nothing asked, a hint.
        m.setView(doubleArrayOf(-0.14, 51.48, -0.11, 51.5075, 9.0))
        assertEquals("Zoom in to see buses", m.ui.value.status)
        assertTrue(m.ui.value.buses.isEmpty())
        m.setMode(false)
        assertEquals(listOf("buses", "trains"), saved)
        assertTrue(m.ui.value.buses.isEmpty())
    }

    @Test
    fun aBusCardAndItsRoute() {
        val w = Worker(tile, lines, board)
        val m = model(w)
        m.setView(london)
        m.start()
        m.tapBus("b1")
        val c = m.card.value!!
        assertEquals("Bus 24", c.title)
        assertEquals("Heading E", c.heading)
        assertEquals("10 s ago", c.seen)
        assertEquals("Only route 24", c.routeAction)
        assertEquals("b1", m.ui.value.selectedBus)
        m.toggleRoute("24")
        assertEquals(listOf("24"), m.ui.value.chosen)
        assertNull(m.card.value!!.routeAction)
        // Only route 24's stops now.
        assertEquals(listOf("490S"), m.ui.value.stops.map { it.id })
        m.tapBus("b3")
        assertEquals("Also route 9", m.card.value!!.routeAction)
        m.tapBus("b4")
        assertEquals("Bus", m.card.value!!.title)
        assertNull(m.card.value!!.routeAction)
        m.close()
        assertNull(m.card.value)
        assertNull(m.ui.value.selectedBus)
        m.pause()
    }

    @Test
    fun aStopsSheetWithItsDeparturesAndBuses() {
        val w = Worker(tile, lines, board)
        val m = model(w)
        m.setView(london)
        m.start()
        m.tapStop("490S")
        val s = m.stop.value!!
        assertEquals("Trafalgar Square (Stop S)", s.name)
        assertEquals(listOf("24", "9"), s.routes)
        assertEquals(listOf("9" to "towards Aldwych", "24" to "towards Pimlico"), s.departures!!.map { it.route to it.text })
        assertEquals(listOf("b1"), s.coming.map { it.busId })
        assertEquals("490S", m.ui.value.selectedStop)
        m.pause()
        // No board: it says so.
        val m2 = model(Worker(tile, lines, null))
        m2.setView(london)
        m2.start()
        m2.tapStop("490S")
        assertEquals("Times not available right now", m2.stop.value!!.departuresNote)
        m2.pause()
    }

    // London's (TfL, by route) and the rest of England's (BODS: [kind, text, until, lon, lat, km, lines, stops]).
    private val noticesJson = """{"at":1,"r":{"24":[["diversion","Diverted via Whitehall",1797638400]],"9":[["notice","Lift out of order",0]]},
        "e":[["closure","High Street closed",0,-0.1276,51.5074,2,["24"],[]],["weird","At this stop only",0,-0.1276,51.5074,1,[],["490S"]],
             ["diversion","Far away",0,-2.0,53.0,1,["24"],[]]]}"""

    @Test
    fun theNoticesOfRoutesAtAPlace() {
        val doc = org.json.JSONObject(noticesJson)
        val here = Buses.routeNotices(doc, listOf("24"), -0.128, 51.507, "490S")
        // The diversion first, then the closure; the stop's own notice has no route; the far one is out.
        assertEquals(listOf("diversion" to "24", "closure" to "24", "notice" to ""), here.map { it.kind to it.route })
        assertTrue(here[0].tfl)
        assertFalse(here[1].tfl)
        // Outside London, TfL's route numbers mean nothing: a route 24 in Leeds has no TfL notice.
        assertTrue(Buses.routeNotices(doc, listOf("24"), -1.55, 53.80).isEmpty())
        assertTrue(Buses.routeNotices(null, listOf("24"), -0.128, 51.507).isEmpty())
    }

    @Test
    fun aCardAndAStopShowTheirNotices() {
        val w = Worker(tile, lines, board, noticesJson)
        val m = model(w)
        m.setView(london)
        m.start()
        m.tapBus("b1")
        val c = m.card.value!!
        assertEquals(2, c.notices.size)
        assertEquals("Diverted via Whitehall", c.notices[0].text)
        m.tapStop("490S")
        // Its routes' (24 and 9) and its own.
        assertEquals(4, m.stop.value!!.notices.size)
        m.pause()
    }

    @Test
    fun londonsBikeDocks() {
        val json = """{"d":[["BikePoints_1","River Street, Clerkenwell",-10960,5152916,5,2,14],["BikePoints_2","Empty Dock",-11000,5153000,0,0,20],["bad",null,null,null,1,1,1],["short"]]}"""
        val docks = Buses.parseBikes(json)
        assertEquals(listOf("BikePoints_1", "BikePoints_2"), docks.map { it.id })
        assertEquals(-0.1096, docks[0].lon, 1e-9)
        assertEquals(5, docks[0].bikes)
        assertTrue(Buses.parseBikes("x").isEmpty())
        assertNull(Buses.bikesArea(docks))

        val saved = ArrayList<String>()
        val asked = ArrayList<String>()
        val m = BusModel(
            "https://b.example/", { url -> asked += url; json }, f, null, {}, clock = { 1_797_060_000_000 }, io = UnconfinedTestDispatcher(),
            liveBase = "https://live.example/uk/rt/", bikesStored = null, storeBikes = { saved += it },
        )
        assertTrue(m.bikes.value.offered)
        assertFalse(m.bikes.value.on)
        m.setBikes(true)
        assertEquals(listOf("1"), saved)
        assertEquals("https://live.example/uk/rt/bikes.json?t=29951000", asked.single())
        assertEquals(2, m.bikes.value.docks.size)
        m.tapDock("BikePoints_1")
        assertEquals("River Street, Clerkenwell", m.bikes.value.card!!.name)
        m.tapDock(null)
        assertNull(m.bikes.value.card)
        m.setBikes(false)
        assertTrue(m.bikes.value.docks.isEmpty())
        // Not offered without a live bucket.
        assertFalse(model(Worker(tile, lines, board)).bikes.value.offered)
    }

    @Test
    fun savedStopsAsTheWebKeepsThem() {
        // What the WebView app wrote (its mirror for the widget), with one that isn't a stop.
        val web = """[{"id":"490S","key":"1023/681","name":"Trafalgar Square (Stop S)","lon":-0.1276,"lat":51.5074},{"id":"bad id!","lon":0,"lat":0},{"id":"x"}]"""
        val favs = Buses.parseStopFavs(web)
        assertEquals(listOf("490S"), favs.map { it.id })
        assertEquals("1023/681", favs[0].key)
        // A new one goes first; the same one again forgets it.
        val other = BusStop("490X", "1023/681", "Whitehall", -0.127, 51.505, listOf(BusRoute("9", "TfL")))
        val two = Buses.toggleStopFav(favs, other)
        assertEquals(listOf("490X", "490S"), two.map { it.id })
        assertEquals(listOf("490S"), Buses.toggleStopFav(two, other).map { it.id })
        // Written with the web's fields, and it reads back the same.
        val json = Buses.stopFavsJson(two)
        assertEquals(setOf("id", "key", "name", "lon", "lat"), org.json.JSONArray(json).getJSONObject(0).keys().asSequence().toSet())
        assertEquals(two.map { it.id to it.name }, Buses.parseStopFavs(json).map { it.id to it.name })
        assertTrue(Buses.parseStopFavs("not json").isEmpty())
        assertTrue(Buses.parseStopFavs(null).isEmpty())
    }

    @Test
    fun theStarOnAStopSavesItWhereTheWidgetReads() {
        var stored: String? = null
        val w = Worker(tile, lines, board)
        val m = BusModel(
            "https://b.example/", w::fetch, f, "buses", {}, clock = { 1_797_060_000_000 }, io = UnconfinedTestDispatcher(),
            readStopFavs = { stored }, writeStopFavs = { stored = it },
        )
        m.setView(london)
        m.start()
        m.tapStop("490S")
        assertFalse(m.stop.value!!.fav)
        m.toggleStopFav("490S")
        assertTrue(m.stop.value!!.fav)
        assertEquals(listOf("490S"), Buses.parseStopFavs(stored).map { it.id })
        // Under the empty bus search.
        m.search("")
        assertEquals(listOf("490S"), m.search.value!!.saved.map { it.id })
        // Forgotten in the WebView app meanwhile: taken on coming back.
        stored = "[]"
        m.reloadStopFavs()
        assertFalse(m.stop.value!!.fav)
        m.pause()
    }

    @Test
    fun saysWhenTheBusesAreNotArriving() {
        val w = Worker(tile, lines, board)
        w.down = true
        val m = model(w)
        m.setView(london)
        m.start()
        assertEquals("Bus positions aren't arriving", m.ui.value.status)
        m.pause()
    }
}
