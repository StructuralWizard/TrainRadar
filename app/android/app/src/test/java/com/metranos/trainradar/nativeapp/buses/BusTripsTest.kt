package com.metranos.trainradar.nativeapp.buses

import com.metranos.trainradar.nativeapp.text.Format
import com.metranos.trainradar.nativeapp.text.WebTexts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDate

/** A bus against its trip's timetable, TfL's arrivals and the search (web buses.test.mjs), and the model's card. */
@OptIn(ExperimentalCoroutinesApi::class)
class BusTripsTest {
    // Saturday 12 December 2026, London (GMT): midnight is 1797033600.
    private val midnight = 1_797_033_600L

    @Test
    fun aServiceDaysMidnightInLondon() {
        assertEquals(midnight, Buses.serviceMidnightS(LocalDate.of(2026, 12, 12)))
        // British Summer Time: an hour earlier in UTC.
        assertEquals(1_781_218_800L, Buses.serviceMidnightS(LocalDate.of(2026, 6, 12)))
    }

    // Route 24 eastwards along one latitude: stops A, B, C a kilometre or so apart, at 08:00, 08:05, 08:10; runs on base day + 2.
    private val tripJson = """{"id":"t24","r":["24","TfL"],"h":"Pimlico","m":4,"base":"2026-12-10",
        "s":[["A",28800,-13000,5150700],["B",29100,-12000,5150700],["C",29400,-11000,5150700]]}"""
    private val trip = Buses.parseTrip(tripJson)!!

    private fun bus(lon: Double, seen: Long, bearing: Double? = 90.0, lat: Double = 51.507, trip: String = "t24") =
        Bus("b1", "24", lon, lat, bearing, seen, trip, "TfL")

    @Test
    fun aBusHalfwayBetweenTwoStopsThreeMinutesLate() {
        assertEquals(3, trip.stops.size)
        // Halfway A–B is due 08:02:30; seen at 08:05:30.
        val p = Buses.tripProgress(trip, bus(-0.125, midnight + 28_800 + 330), midnight + 30_000)!!
        assertEquals(180, p.delayS)
        assertEquals(0, p.at)
        assertEquals(listOf("B", "C"), p.next.map { it.id })
        assertEquals(midnight + 29_100, p.next[0].sched)
        assertEquals(midnight + 29_100 + 180, p.next[0].eta)
    }

    @Test
    fun notOnTheTripWhenOffItsRoadItsDayOrItsHours() {
        val at = midnight + 28_800 + 330
        // A kilometre north of the road.
        assertNull(Buses.tripProgress(trip, bus(-0.125, at, lat = 51.517), at))
        // The day after: the trip doesn't run (only bit 2).
        assertNull(Buses.tripProgress(trip, bus(-0.125, at + 86_400), at + 86_400))
        // Four hours late isn't this run.
        assertNull(Buses.tripProgress(trip, bus(-0.125, at + 4 * 3600), at + 4 * 3600))
        assertNull(Buses.parseTrip("""{"id":"x","base":"2026-12-10","s":[["A",1,1,1]]}"""))
    }

    @Test
    fun guessesTheTripThatFitsWhereTheBusIsAndItsHeading() {
        val later = Buses.parseTrip(tripJson.replace("t24", "t24b").replace("28800", "30000").replace("29100", "30300").replace("29400", "30600"))!!
        val at = midnight + 28_800 + 330
        assertEquals("t24", Buses.guessTrip(bus(-0.125, at, trip = ""), listOf(later, trip), at)!!.id)
        // Heading west: the other way along the road, not this trip.
        assertNull(Buses.guessTrip(bus(-0.125, at, bearing = 270.0, trip = ""), listOf(trip), at))
        // No heading given (0): the fit alone decides.
        assertNotNull(Buses.guessTrip(bus(-0.125, at, bearing = 0.0, trip = ""), listOf(trip), at))
    }

    @Test
    fun theTripsLeavingAStopAboutNow() {
        val now = midnight + 29_000
        val board = """{"r":[["24","TfL"],["9","TfL"]],"h":["Pimlico"],
            "d":[[${now - 3600},0,0,"old"],[${now - 600},0,0,"late"],[${now + 60},0,0,"due"],[${now + 30},1,0,"other"],[${now + 3600},0,0,"far"]]}"""
        assertEquals(listOf("due", "late"), Buses.tripsAboutNow(board, "24", now))
    }

    @Test
    fun tflsArrivalsComeFirstAndTheTimetableFillsTheRest() {
        val now = 1_797_060_000L
        val timetable = listOf(
            BusDeparture(now + 120, "24", "TfL", "Pimlico", "a"), // the bus TfL predicts
            BusDeparture(now + 1800, "24", "TfL", "Pimlico", "b"), // beyond its predictions
            BusDeparture(now + 300, "9", "TfL", "Aldwych", "c"), // a route TfL doesn't mention
        )
        val arrivals = Buses.parseArrivals("""{"a":[["24","Pimlico",${now + 200},"LX1"],["24","Pimlico",${now - 600},"gone"],[null,"x",1,"y"]]}""")
        assertEquals(2, arrivals.size)
        val rows = Buses.withArrivals(timetable, arrivals, now)
        assertEquals(listOf(now + 200 to true, now + 300 to false, now + 1800 to false), rows.map { it.first.t to it.second })
        // No prediction: the timetable as it is.
        assertEquals(3, Buses.withArrivals(timetable, emptyList(), now).count { !it.second })
        assertTrue(Buses.isLondonStop("490000235S"))
        assertFalse(Buses.isLondonStop("0100BRP90310"))
    }

    @Test
    fun theSearch() {
        assertTrue(Buses.searchable("38"))
        assertTrue(Buses.searchable("N29"))
        assertTrue(Buses.searchable("high st"))
        assertFalse(Buses.searchable("a"))
        assertEquals("https://b.example/v1/search?q=high%20street&near=-0.1,51.5", Buses.searchUrl("https://b.example/", " high street ", -0.128 to 51.508))
        val r = Buses.parseSearch("""{"s":[["490S","Trafalgar Square (Stop S)",-0.1276,51.5074],["bad"]],"r":[["24","TfL",-0.13,51.5],[null,"x",0,0]]}""")!!
        assertEquals(listOf("490S"), r.stops.map { it.id })
        assertEquals("1023/681", r.stops[0].key)
        assertEquals(listOf("24"), r.routes.map { it.route })
        assertNull(Buses.parseSearch("x"))
    }

    // ---- The model ----

    private val en = """{"busTitle":"Bus","busHeading":"Heading {dir}","busOnlyRoute":"Only route {r}","busSource":"Live.","busNoRoute":"No route","ago":"{t} ago",
        "busTripLooking":"Looking for its trip in the timetable…","busNoTrip":"No trip.","busTripGuessed":"Guessed.","busEstimated":"Estimated.","busTowards":"towards {dest}",
        "late":"+{m} min","onTime":"On time","busesOnMap":"{n} buses on the map","busesOnMapOne":"1 bus on the map","busStopSource":"Timetable.","busStopSourceTfl":"TfL.",
        "busDepLive":"Live","busSearchHint":"Type a route number or a stop's name","busSearchLoading":"Searching…","busSearchNone":"None","busSearchError":"Error"}"""
    private val f = Format(WebTexts("en") { if (it == "en") en else null }, "Europe/London")
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun main() = Dispatchers.setMain(dispatcher)

    @After
    fun reset() = Dispatchers.resetMain()

    private val seen = midnight + 28_800 + 330
    private val view = doubleArrayOf(-0.14, 51.48, -0.11, 51.5075, 14.0)
    private val lines = """{"r":[["24","TfL"]],"l":[],"s":[["A","Stop A",-13000,5150700,0],["B","Stop B",-12000,5150700,0],["C","Stop C",-11000,5150700,0],["490000C","Stop C London",-11000,5150750,0]]}"""

    private fun model(tripId: String?, asked: ArrayList<String>): BusModel {
        val tile = """{"at":$seen,"b":[["b1","24",-0.125,51.507,90,$seen,${tripId?.let { "\"$it\"" } ?: "null"},"r","TfL"]]}"""
        val fetch = { url: String ->
            val path = url.removePrefix("https://b.example/v1/")
            asked += path
            when {
                path.startsWith("tile/") -> tile
                path.startsWith("lines/") -> lines
                path.startsWith("trip/t24") -> tripJson
                path.startsWith("stop/") && path.endsWith("?past=1") -> """{"r":[["24","TfL"]],"h":["Pimlico"],"d":[[${seen - 300},0,0,"t24"]]}"""
                path.startsWith("stop/") -> """{"r":[["24","TfL"]],"h":["Pimlico"],"d":[[${seen + 100},0,0,"t24"],[${seen + 2000},0,0,"t24x"]]}"""
                path.startsWith("arrivals/") -> """{"a":[["24","Pimlico",${seen + 150},"LX1"]]}"""
                path.startsWith("search") -> """{"s":[["490S","Trafalgar Square",-0.1276,51.5074]],"r":[["24","TfL",-0.13,51.5]]}"""
                else -> throw java.io.IOException(path)
            }
        }
        return BusModel("https://b.example/", fetch, f, "buses", {}, clock = { seen * 1000 }, io = dispatcher)
    }

    @Test
    fun aBusThatNamesItsTripShowsItsNextStops() = runTest(dispatcher) {
        val asked = ArrayList<String>()
        val m = model("t24", asked)
        m.setView(view)
        advanceUntilIdle()
        m.tapBus("b1")
        assertEquals("Looking for its trip in the timetable…", m.card.value!!.tripNote)
        advanceUntilIdle()
        val c = m.card.value!!
        assertEquals("towards Pimlico · +3 min", c.trip)
        assertEquals("Estimated.", c.tripNote)
        // 08:05 and 08:10 by timetable, three minutes late; named from the lines tile.
        assertEquals(listOf("08:08" to "Stop B", "08:13" to "Stop C"), c.next!!.map { it.time to it.text })
        assertEquals("B", c.next!![0].stopId)
        assertTrue("trip/t24" in asked)
        m.close()
    }

    @Test
    fun aBusWithoutATripGetsTheOneThatFits() = runTest(dispatcher) {
        val asked = ArrayList<String>()
        val m = model(null, asked)
        m.setView(view)
        advanceUntilIdle()
        m.tapBus("b1")
        advanceUntilIdle()
        assertEquals("Guessed.", m.card.value!!.tripNote)
        assertEquals(2, m.card.value!!.next!!.size)
        assertTrue(asked.any { it.endsWith("?past=1") })
        m.close()
    }

    @Test
    fun aLondonStopShowsTflsArrivalsAsLive() = runTest(dispatcher) {
        val m = model("t24", ArrayList())
        m.setView(view)
        advanceUntilIdle()
        m.tapStop("490000C")
        advanceUntilIdle()
        val s = m.stop.value!!
        assertEquals(listOf("towards Pimlico · Live", "towards Pimlico"), s.departures!!.map { it.text })
        assertEquals("TfL.", s.source)
        // Outside London: the timetable only.
        m.tapStop("A")
        advanceUntilIdle()
        assertEquals(listOf("towards Pimlico", "towards Pimlico"), m.stop.value!!.departures!!.map { it.text })
        assertEquals("Timetable.", m.stop.value!!.source)
        m.close()
    }

    @Test
    fun theSearchFindsStopsAndRoutes() = runTest(dispatcher) {
        val asked = ArrayList<String>()
        val m = model("t24", asked)
        m.setView(view)
        advanceUntilIdle()
        m.search("")
        assertEquals("Type a route number or a stop's name", m.search.value!!.note)
        m.search("traf")
        assertEquals("Searching…", m.search.value!!.note)
        advanceUntilIdle()
        val s = m.search.value!!
        assertNull(s.note)
        assertEquals(listOf("490S"), s.stops.map { it.id })
        assertTrue(asked.any { it.startsWith("search?q=traf&near=-0.1,51.5") })
        // A stop outside the tiles loaded: the map goes there and its sheet opens.
        m.pickStop(s.stops[0])
        assertNull(m.search.value)
        assertEquals(51.5074, m.focus.value!!.lat, 1e-9)
        assertEquals("Trafalgar Square", m.stop.value!!.name)
        advanceUntilIdle()
        m.search("24")
        advanceUntilIdle()
        m.pickRoute(m.search.value!!.routes[0])
        assertEquals(listOf("24"), m.ui.value.chosen)
        advanceUntilIdle()
        m.search(null)
        m.close()
        m.pause()
    }
}
