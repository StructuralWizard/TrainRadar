package com.metranos.trainradar.nativeapp.route

import com.metranos.trainradar.nativeapp.search.City
import com.metranos.trainradar.nativeapp.search.PlaceHit
import com.metranos.trainradar.nativeapp.search.Station
import com.metranos.trainradar.nativeapp.text.Format
import com.metranos.trainradar.nativeapp.text.WebTexts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The journey planner's ends and rows (web route.test.mjs), and its model on a fake engine. */
@OptIn(ExperimentalCoroutinesApi::class)
class RoutesTest {
    private val en = """{"routeDirect":"direct","routeChange1":"1 change","routeChanges":"{n} changes","routeChangeAt":"Change at {station} · {min} min",
        "routeWalk":"Walk to {to} · {min} min","routeTowards":"towards {to}","routeCountJ":"{n} ways to get there ({d} direct)",
        "routeNone":"No way found from {from} to {to} in the next hours (with up to 3 changes).","onTime":"On time","legendUnknown":"no data"}"""
    private val f = Format(WebTexts("en") { if (it == "en") en else null }, "Europe/Madrid")

    private val atocha = Station("18000", "Madrid-Atocha Cercanías", 40.4065, -3.6895, services = 2)
    private val puerta = Station("60000", "Madrid-Puerta de Atocha", 40.4066, -3.6890, services = 1)
    private val chamartin = Station("17000", "Madrid-Chamartín", 40.4722, -3.6825, services = 3)
    private val getafe = Station("35001", "Getafe Industrial", 40.3050, -3.7100, services = 2)
    private val sants = Station("71801", "Barcelona-Sants", 41.3790, 2.1400, services = 3)
    private val stations = listOf(atocha, puerta, chamartin, getafe, sants)
    private val madrid = City("madrid", "Madrid", emptyList(), 40.4168, -3.7038, 12.0)
    private val getafeCity = City("getafe", "Getafe", emptyList(), 40.3083, -3.7327, 1.0)

    @Test
    fun aCitysStationsAreItsOwnOrNamedAfterIt() {
        // Within Madrid's radius, nearest the centre first; Getafe (13 km) and Barcelona are out.
        assertEquals(listOf("18000", "60000", "17000"), Routes.cityStations(madrid, stations).map { it.id })
        // "Getafe Industrial" is outside Getafe's 1 km but carries its name.
        assertEquals(listOf("35001"), Routes.cityStations(getafeCity, stations).map { it.id })
    }

    @Test
    fun anEndIsAStationOrACitysMainStationsLongDistanceFirst() {
        assertEquals(listOf(sants), Routes.endStations(End.OfStation(sants), stations))
        assertEquals(listOf("60000", "17000", "18000"), Routes.endStations(End.OfCity(madrid), stations).map { it.id })
        assertEquals(listOf("60000", "17000"), Routes.endStations(End.OfCity(madrid), stations, max = 2).map { it.id })
        assertTrue(Routes.endStations(null, stations).isEmpty())
    }

    // 12 Dec 2026, Madrid: 08:20 → 10:50 direct; 08:15 → 11:40 with a 3-minute change after a 7-minute delay and a walk.
    private val journeys = """[
      {"dep":1797060000,"arr":1797069000,"changes":0,"tightest_change":null,"steps":[
        {"kind":"ride","trip_id":"t1","route":"AVE","number":"3083","headsign":"Barcelona-Sants","from":"60000","from_name":"Madrid-Puerta de Atocha",
         "to":"71801","to_name":"Barcelona-Sants","dep":1797060000,"arr":1797069000,"delay":null,"expected_dep":1797060000,"expected_arr":1797069000,"live":false}]},
      {"dep":1797059700,"arr":1797072000,"changes":1,"tightest_change":180,"steps":[
        {"kind":"ride","trip_id":"t2","route":"C4","number":"25001","headsign":"Chamartín","from":"18000","from_name":"Madrid-Atocha Cercanías",
         "to":"17000","to_name":"Madrid-Chamartín","dep":1797059700,"arr":1797060300,"delay":420,"expected_dep":1797060120,"expected_arr":1797060720,"live":true},
        {"kind":"walk","from":"17000","from_name":"Madrid-Chamartín","to":"17001","to_name":"Chamartín AV","secs":120},
        {"kind":"ride","trip_id":"t3","route":"AVE","number":"3093","headsign":"","from":"17001","from_name":"Chamartín AV",
         "to":"71801","to_name":"Barcelona-Sants","dep":1797061020,"arr":1797072000,"delay":0,"expected_dep":1797061020,"expected_arr":1797072000,"live":false}]}
    ]"""

    @Test
    fun theEnginesJourneysCanBeSavedWithACommute() {
        assertTrue(Routes.journeys(f, journeys).all { it.railOnly })
        val (legs, dep) = Routes.saveLegsRail(f, journeys, 1)!!
        assertEquals(1797059700L, dep)
        assertEquals(listOf("25001", "3093"), legs.map { it.number })
        assertEquals(listOf("t2", "t3"), legs.map { it.tripId })
        assertEquals(listOf("18000" to "17000", "17001" to "71801"), legs.map { it.from to it.to })
        assertEquals("Madrid-Atocha Cercanías", legs[0].fromName)
        // The walk between the two stations goes with the train after it.
        assertEquals(listOf(0, 120), legs.map { it.walk })
        assertEquals(f.clock(1797059700) to f.clock(1797060300), legs[0].dep to legs[0].arr)
        assertEquals(null, Routes.saveLegsRail(f, journeys, 5))
        assertEquals(null, Routes.saveLegsRail(f, "null", 0))
    }

    @Test
    fun journeysAsTheSheetShowsThem() {
        val rows = Routes.journeys(f, journeys)
        assertEquals(2, rows.size)
        val direct = rows[0]
        assertEquals("08:20 → 10:50", direct.times)
        assertEquals("2 h 30 min · direct", direct.meta)
        assertEquals("AVE 3083", direct.trains)
        assertEquals("", direct.delay)
        assertFalse(direct.atRisk)
        val ride = direct.legs.single() as LegRow.Ride
        assertEquals("08:20 – 10:50", ride.times)
        assertEquals("towards Barcelona-Sants", ride.towards)
        assertEquals("Madrid-Puerta de Atocha → Barcelona-Sants", ride.stations)
        assertFalse(ride.live)

        val change = rows[1]
        assertEquals("1 change", change.meta.substringAfter(" · "))
        assertEquals("C4 25001 → AVE 3093", change.trains)
        assertTrue(change.atRisk)
        assertEquals("+7", change.delay)
        assertEquals(1, change.delayClass)
        assertEquals(4, change.legs.size)
        val first = change.legs[0] as LegRow.Ride
        assertTrue(first.live)
        assertEquals("t2", first.tripId)
        assertEquals("08:22 – 08:32", first.times)
        assertEquals("Walk to Chamartín AV · 2 min", (change.legs[1] as LegRow.Walk).text)
        // 08:32 arrival, 2 minutes' walk, 08:37 departure: 3 minutes, at risk.
        val c = change.legs[2] as LegRow.Change
        assertEquals("Change at Chamartín AV · 3 min", c.text)
        assertTrue(c.atRisk)
        assertEquals("", (change.legs[3] as LegRow.Ride).towards)
        assertEquals("2 ways to get there (1 direct)", Routes.count(f, rows))
        assertTrue(Routes.journeys(f, "null").isEmpty())
        assertTrue(Routes.journeys(f, null).isEmpty())
    }

    @Test
    fun aJourneyKeepsItsKeyWhenItsTimesMove() {
        val j = JSONArray(journeys).getJSONObject(1)
        val key = Routes.journeyKey(j)
        assertEquals("C4 25001@Madrid-Atocha Cercanías>AVE 3093@Chamartín AV", key)
        j.put("dep", 1).put("arr", 2)
        assertEquals(key, Routes.journeyKey(j))
    }

    // ---- The model ----

    private class Fake(val list: List<Station>, var answer: String?, var plan: Boolean = true) : RouteData {
        val asked = ArrayList<String>()
        override fun stations() = list
        override val planOffered get() = plan
        override val planUntil: String? = "2027-02-08"
        override suspend fun journeys(from: String, to: String, nowMs: Long): String? {
            asked += "now $from>$to"
            return answer
        }
        override suspend fun planned(points: List<Pair<Double, Double>>, from: String, to: String, whenMs: Long): String? {
            asked += "plan $from>$to@$whenMs ${points.size}"
            return answer
        }
    }

    @Before
    fun main() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun reset() = Dispatchers.resetMain()

    @Test
    fun searchesOnceBothEndsAreChosen() {
        val data = Fake(stations, journeys)
        val m = RouteModel(data, f, cities = true) { 1_797_050_000_000 }
        m.open()
        assertNull(m.ui.value.journeys)
        assertTrue(data.asked.isEmpty())
        m.type(RouteField.FROM, "madr")
        val s = m.suggest.value!!
        assertEquals(RouteField.FROM, s.field)
        // The city first, then its stations.
        assertTrue(s.hits.first() is PlaceHit.OfCity)
        m.pick(RouteField.FROM, s.hits.first())
        assertNull(m.suggest.value)
        assertEquals("Madrid", m.ui.value.fromText)
        assertTrue(data.asked.isEmpty())
        m.type(RouteField.TO, "sants")
        m.pick(RouteField.TO, m.suggest.value!!.hits.first())
        assertEquals(listOf("now 60000,17000,18000>71801"), data.asked)
        assertEquals(2, m.ui.value.journeys!!.size)
        assertEquals("2 ways to get there (1 direct)", m.ui.value.count)
        // Typing again clears that end and the results.
        m.type(RouteField.TO, "bar")
        assertNull(m.ui.value.to)
        assertNull(m.ui.value.journeys)
        m.close()
    }

    @Test
    fun swapsAndSaysWhenThereIsNoWay() {
        val data = Fake(stations, "[]")
        val m = RouteModel(data, f, cities = false) { 1_797_050_000_000 }
        m.open(from = End.OfStation(atocha), to = End.OfStation(sants))
        assertEquals("No way found from Madrid-Atocha Cercanías to Barcelona-Sants in the next hours (with up to 3 changes).", m.ui.value.none)
        m.swap()
        assertEquals("Barcelona-Sants", m.ui.value.fromText)
        assertEquals(listOf("now 18000>71801", "now 71801>18000"), data.asked)
        // No cities outside Spain.
        m.type(RouteField.FROM, "madrid")
        assertTrue(m.suggest.value!!.hits.all { it is PlaceHit.OfStation })
        m.close()
    }

    @Test
    fun aDateAsksThePlanAndStopsAtItsLastDay() {
        val data = Fake(stations, journeys)
        val m = RouteModel(data, f, cities = true) { 1_797_050_000_000 }
        m.open(from = End.OfStation(atocha), to = End.OfStation(sants))
        m.setWhen(1_797_140_000_000) // 13 Dec 2026
        assertEquals("plan 18000>71801@1797140000000 2", data.asked.last())
        assertEquals(1_797_140_000_000, m.ui.value.plan!!.valueMs)
        assertFalse(m.ui.value.plan!!.noData)
        val before = data.asked.size
        m.setWhen(1_803_000_000_000) // 19 Feb 2027, past the plan
        assertEquals(before, data.asked.size)
        assertTrue(m.ui.value.plan!!.noData)
        assertTrue(m.ui.value.journeys!!.isEmpty())
        // Where plan ahead isn't offered there is no date field.
        assertNull(RouteModel(Fake(stations, "[]", plan = false), f, cities = true).ui.value.plan)
        m.close()
    }

    // ---- The UK: trains and buses together ----

    private val mAlpha = com.metranos.trainradar.nativeapp.mixed.MPlace("A", "Alpha", -0.30, 51.50, "station")
    private val mStop = com.metranos.trainradar.nativeapp.mixed.MPlace("sB", "Beta Road", 0.0, 51.5, "stop", "1/1")

    private inner class FakeMixed : com.metranos.trainradar.nativeapp.mixed.MixedSearch {
        val asked = ArrayList<String>()
        override suspend fun places(query: String) = listOf(mStop).also { asked += "places $query" }
        override suspend fun plan(from: com.metranos.trainradar.nativeapp.mixed.MPlace, to: com.metranos.trainradar.nativeapp.mixed.MPlace, nowS: Long, onStage: (String) -> Unit): List<com.metranos.trainradar.nativeapp.mixed.MJourney> {
            asked += "plan ${from.name}>${to.name}"
            val walk = com.metranos.trainradar.nativeapp.mixed.MLeg.Walk(from, mAlpha, 300, 400)
            val train = com.metranos.trainradar.nativeapp.mixed.MLeg.Ride("rail", "R1", "100", "Beta", "t1", mAlpha, to, 1_797_060_000, 1_797_061_200, 420)
            val bus = com.metranos.trainradar.nativeapp.mixed.MLeg.Ride("bus", "7", "", "Town", "b7", from, to, 1_797_060_300, 1_797_062_400)
            return listOf(
                com.metranos.trainradar.nativeapp.mixed.Mixed.journeyOf(listOf(walk, train), nowS),
                com.metranos.trainradar.nativeapp.mixed.Mixed.journeyOf(listOf(bus), nowS),
            )
        }
    }

    @Test
    fun inTheUkThePlannerSearchesTrainsAndBusesTogether() = kotlinx.coroutines.test.runTest(UnconfinedTestDispatcher()) {
        val mixed = FakeMixed()
        val data = object : RouteData by Fake(stations, "[]") {
            override val mixed get() = mixed
        }
        val m = RouteModel(data, Format(WebTexts("en") { if (it == "en") en.dropLast(1) + ""","busTitle":"Bus","journeyOpt_fastest":"Fastest"}""" else null }, "Europe/London"), cities = false) { 1_797_059_000_000 }
        m.open(from = End.OfStation(atocha))
        m.type(RouteField.TO, "beta")
        kotlinx.coroutines.delay(RouteModel.PLACES_DEBOUNCE_MS + 50)
        // A bus stop by name, from the Worker's search.
        assertEquals(listOf("Beta Road"), m.suggest.value!!.places.map { it.name })
        m.pickPlace(RouteField.TO, m.suggest.value!!.places[0])
        assertEquals("plan Madrid-Atocha Cercanías>Beta Road", mixed.asked.last())
        val ui = m.ui.value
        assertEquals(RouteModel.MIXED_OPTIONS, ui.options)
        assertEquals(2, ui.journeys!!.size)
        // The train with its walk first (it arrives sooner), seven minutes late; the bus has no delay to show.
        assertEquals("R1 100", ui.journeys!![0].trains)
        assertEquals("+7", ui.journeys!![0].delay)
        assertTrue(ui.journeys!![0].legs.first() is LegRow.Walk)
        assertEquals("7", ui.journeys!![1].trains)
        assertEquals("", ui.journeys!![1].delay)
        m.setOption("bus")
        assertEquals(listOf("7"), m.ui.value.journeys!!.map { it.trains })
        m.setOption("rail")
        assertEquals(listOf("R1 100"), m.ui.value.journeys!!.map { it.trains })
        m.close()
    }

    @Test
    fun startFollowsAJourneyAndStartsTheGetOffAlerts() = kotlinx.coroutines.test.runTest(UnconfinedTestDispatcher()) {
        val mixed = FakeMixed()
        val data = object : RouteData by Fake(stations, "[]") {
            override val mixed get() = mixed
        }
        val started = ArrayList<String>()
        var answer = "location"
        val alerts = object : GoAlerts {
            override fun start(tripJson: String): String {
                started += tripJson
                return answer
            }
            override fun stop() {
                started += "stop"
            }
        }
        val texts = en.dropLast(1) + ""","busTitle":"Bus","goTitle":"On the way","goGetOff":"Get off at {to}","goGetOffSoon":"Get ready to leave the {route}: {to}",
            "goWalkTo":"Walk to {to}","goBoard":"Board the {route} at {from}","goArrived":"You have arrived","goIn":"in {min} min","goNow":"now","busStopTitle":"Bus stop"}"""
        var nowMs = 1_797_059_000_000
        val m = RouteModel(data, Format(WebTexts("en") { if (it == "en") texts else null }, "Europe/London"), cities = false, clock = { nowMs }, alerts = alerts)
        m.open(from = End.OfStation(atocha))
        m.pickPlace(RouteField.TO, mStop)
        m.go(0)
        // The walk to Alpha, then the train at 08:00 London time.
        val go = m.ui.value.go!!
        assertEquals("Walk to Alpha", go.what)
        assertEquals(listOf(0, 1), go.legs.map { it.state })
        assertEquals("location", go.alerts)
        val trip = org.json.JSONObject(started.single())
        assertEquals("Get off at Beta Road", trip.getJSONArray("legs").getJSONObject(0).getString("title"))
        // "My location" allowed: tried again, now on.
        answer = "on"
        m.startGoAlerts()
        assertEquals("on", m.ui.value.go!!.alerts)
        // On the train.
        nowMs = 1_797_060_600_000
        kotlinx.coroutines.delay(RouteModel.GO_EVERY_MS + 100)
        assertEquals("Get off at Beta Road", m.ui.value.go!!.what)
        assertEquals(listOf(-1, 0), m.ui.value.go!!.legs.map { it.state })
        m.stopGo()
        assertNull(m.ui.value.go)
        assertEquals("stop", started.last())
        m.close()
    }

    @Test
    fun theStepFreeOptionWhereTheStationsAccessIsKnown() = kotlinx.coroutines.test.runTest(UnconfinedTestDispatcher()) {
        val mixed = FakeMixed()
        val data = object : RouteData by Fake(stations, "[]") {
            override val mixed get() = mixed
        }
        val texts = en.dropLast(1) + ""","busTitle":"Bus"}"""
        // Alpha, where the train is boarded, has no lift: the train journey is out, the bus stays.
        val m = RouteModel(data, Format(WebTexts("en") { if (it == "en") texts else null }, "Europe/London"), cities = false, stepFree = { id -> if (id == "A") 0 else null }) { 1_797_059_000_000 }
        m.open(from = End.OfStation(atocha))
        m.pickPlace(RouteField.TO, mStop)
        assertEquals(listOf("fastest", "fewest", "walkless", "stepfree", "bus", "rail"), m.ui.value.options)
        m.setOption("stepfree")
        assertEquals(listOf("7"), m.ui.value.journeys!!.map { it.trains })
        m.close()
    }
}
