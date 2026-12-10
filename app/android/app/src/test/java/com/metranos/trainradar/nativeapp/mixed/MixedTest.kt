package com.metranos.trainradar.nativeapp.mixed

import com.metranos.trainradar.nativeapp.buses.BusJourney
import com.metranos.trainradar.nativeapp.buses.JLeg
import com.metranos.trainradar.nativeapp.buses.JPlace
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** One search for rail and buses with walks (web mixed.test.mjs), on fake searches. */
@OptIn(ExperimentalCoroutinesApi::class)
class MixedTest {
    private val now = 1_797_060_000L

    // Two stations 20 km apart on one latitude; 0.01 degrees of longitude is about 690 m here.
    private val stA = MPlace("A", "Alpha", -0.30, 51.50, "station")
    private val stB = MPlace("B", "Beta", 0.00, 51.50, "station")
    private val home = MPlace(null, "Home", -0.305, 51.50) // 350 m from Alpha
    private val work = MPlace(null, "Work", 0.004, 51.50) // 280 m from Beta
    private val farm = MPlace(null, "Farm", -0.36, 51.50) // 4 km from Alpha: a bus to the railway
    private val stopFarm = MPlace("sF", "Farm Lane", -0.3605, 51.50, "stop", "1/1")
    private val stopAlpha = MPlace("sA", "Alpha Station", -0.3005, 51.50, "stop", "1/1")

    private fun railJson(dep: Long, arr: Long, delay: String = "null") = """[{"dep":$dep,"arr":$arr,"changes":0,"steps":[
        {"kind":"ride","trip_id":"t1","route":"R1","number":"100","headsign":"Beta","from":"A","from_name":"Alpha","to":"B","to_name":"Beta",
         "dep":$dep,"arr":$arr,"delay":$delay,"expected_dep":$dep,"expected_arr":$arr,"live":true}]}]"""

    private open inner class Io : MixedIo {
        val asked = ArrayList<String>()
        override val stations = listOf(stA, stB)
        var rail: String? = railJson(now + 900, now + 2100)
        var stops: Map<String, List<MPlace>> = emptyMap()
        var buses: List<BusJourney> = emptyList()
        override suspend fun stopsNear(place: MPlace, m: Double): List<MPlace> = stops[place.name] ?: emptyList()
        override suspend fun rail(fromIds: List<String>, toIds: List<String>, departS: Long, links: String): String? {
            asked += "rail ${fromIds.joinToString(",")}>${toIds.joinToString(",")}@${departS - now}"
            return rail
        }
        override suspend fun bridges(fromIds: List<String>, toIds: List<String>, departS: Long): String? = "[]"
        override suspend fun bus(from: MPlace, to: MPlace, departS: Long): List<BusJourney> {
            asked += "bus ${from.id}>${to.id}"
            return buses
        }
    }

    private fun ride(from: MPlace, to: MPlace, dep: Long, arr: Long) =
        BusJourney(dep, arr, 0, listOf(JLeg.Ride("7", "Op", "Town", "b7", JPlace(from.id!!, from.name, from.lon, from.lat), JPlace(to.id!!, to.name, to.lon, to.lat), dep, arr)))

    @Test
    fun aWalkATrainAndAWalk() = runTest {
        val io = Io()
        val js = Mixed.plan(home, work, now, io)
        assertEquals(1, js.size)
        val j = js[0]
        assertEquals(listOf("rail"), j.modes)
        assertEquals(0, j.changes)
        assertTrue(j.legs.first() is MLeg.Walk)
        assertTrue(j.legs.last() is MLeg.Walk)
        // It leaves the first train's time less the walk to it, and arrives after the walk from the last.
        val toStation = (j.legs.first() as MLeg.Walk).secs
        assertEquals(now + 900 - toStation, j.dep)
        assertEquals(now + 2100 + (j.legs.last() as MLeg.Walk).secs, j.arr)
        // The railway was asked from when one can be on the platform: the walk and two minutes.
        assertEquals("rail A>B@${toStation + 120}", io.asked.single())
    }

    @Test
    fun aTrainThatLeavesBeforeOneCanReachItIsNotOffered() = runTest {
        val io = Io().apply { rail = railJson(now + 60, now + 1200) }
        assertTrue(Mixed.plan(home, work, now, io).isEmpty())
    }

    @Test
    fun aBusToTheRailwayWhereNoStationIsWithinAWalk() = runTest {
        val io = Io().apply {
            stops = mapOf("Farm" to listOf(stopFarm), "Alpha" to listOf(stopAlpha))
            buses = listOf(ride(stopFarm, stopAlpha, now + 300, now + 900))
            rail = railJson(now + 1500, now + 2700)
        }
        val j = Mixed.plan(farm, work, now, io).single()
        assertEquals(listOf("bus", "rail"), j.modes)
        assertEquals(1, j.changes)
        assertEquals(listOf("bus sF>sA"), io.asked.filter { it.startsWith("bus") })
    }

    @Test
    fun endsNearEachOtherAreSimplyWalked() = runTest {
        val near = MPlace(null, "Shop", -0.298, 51.50)
        val io = Io().apply { rail = "[]" }
        val j = Mixed.plan(home, near, now, io).single()
        assertTrue(j.modes.isEmpty())
        assertEquals(j.walkS, j.arr - j.dep)
    }

    private fun j(dep: Long, arr: Long, changes: Int, walkS: Long, mode: String, trip: String): MJourney {
        val legs = ArrayList<MLeg>()
        if (walkS > 0) legs += MLeg.Walk(home, stA, walkS, 100)
        repeat(changes + 1) { i -> legs += MLeg.Ride(mode, "r", "", "", "$trip$i", stA, stB, dep + walkS, arr) }
        return MJourney(dep, arr, changes, walkS, listOf(mode), legs)
    }

    @Test
    fun theBestAndTheSheetsOrders() {
        val fast = j(now, now + 1000, 1, 600, "rail", "a")
        val calm = j(now, now + 1500, 0, 60, "bus", "b")
        val worse = j(now - 60, now + 1600, 1, 700, "rail", "c") // leaves earlier, arrives later, more of everything than fast
        val best = Mixed.bestOf(listOf(worse, fast, calm, fast))
        assertEquals(listOf(fast, calm), best)
        assertEquals(listOf(calm, fast), Mixed.rank(best, "fewest"))
        assertEquals(listOf(calm, fast), Mixed.rank(best, "walkless"))
        assertEquals(listOf(calm), Mixed.rank(best, "bus"))
        assertEquals(listOf(fast), Mixed.rank(best, "rail"))
        // Step-free: a known 0 rules a journey out; buses don't count against it.
        assertEquals(listOf(calm), Mixed.rank(best, "stepfree") { if (it == "A") 0 else null })
        assertEquals(listOf(fast, calm), Mixed.rank(best, "stepfree") { if (it == "A") 1 else null })
        assertFalse(Mixed.isStepFree(fast) { null })
    }

    @Test
    fun whereOneIsInAJourneyUnderWay() {
        val stop = MPlace("s1", "High Street", -0.29, 51.50, "stop")
        val walk1 = MLeg.Walk(home, stA, 300, 350)
        val train = MLeg.Ride("rail", "R1", "100", "Beta", "t1", stA, stB, now + 900, now + 2100)
        val walk2 = MLeg.Walk(stB, stop, 240, 300)
        val bus = MLeg.Ride("bus", "7", "", "Town", "b7", stop, MPlace("s2", "Work Road", 0.01, 51.5, "stop"), now + 2700, now + 3300)
        val j = Mixed.journeyOf(listOf(walk1, train, walk2, bus), now)
        // The first walk ends when the train leaves; then waiting isn't a step of its own here.
        assertEquals(Mixed.Step("walk", walk1, 0, now + 900), Mixed.journeyStep(j, now + 700))
        assertEquals(Mixed.Step("ride", train, 1, now + 2100), Mixed.journeyStep(j, now + 1000))
        // Off the train: the walk to the stop starts when it arrived.
        assertEquals(Mixed.Step("walk", walk2, 2, now + 2340), Mixed.journeyStep(j, now + 2200))
        assertEquals(Mixed.Step("wait", bus, 3, now + 2700), Mixed.journeyStep(j, now + 2400))
        assertEquals("done", Mixed.journeyStep(j, now + 4000).phase)
    }

    @Test
    fun theJourneyAsTheGetOffAlertsTakeIt() {
        val train = MLeg.Ride("rail", "R1", "100", "Beta", "t1", stA, stB, now + 900, now + 2100)
        val bus = MLeg.Ride("bus", "7", "", "Town", "b7", stB, MPlace("s2", "Work Road", 0.01, 51.5, "stop"), now + 2700, now + 3300)
        val j = Mixed.journeyOf(listOf(MLeg.Walk(home, stA, 300, 350), train, bus), now)
        val trip = org.json.JSONObject(Mixed.tripForAlerts(j, "On the way") { l -> "Get off at ${l.to.name}" to "Get ready to leave the ${l.route}" }!!)
        assertEquals("On the way", trip.getString("ongoing"))
        val legs = trip.getJSONArray("legs")
        // A leg per ride, none for the walk; a station is announced from further away than a bus stop.
        assertEquals(2, legs.length())
        assertEquals("Beta", legs.getJSONObject(0).getString("name"))
        assertEquals(1200, legs.getJSONObject(0).getInt("near"))
        assertEquals(350, legs.getJSONObject(1).getInt("near"))
        assertEquals(now + 3300, legs.getJSONObject(1).getLong("arr"))
        assertEquals("Get off at Work Road", legs.getJSONObject(1).getString("title"))
        // Only what the service needs: no ids, no origin.
        assertEquals(setOf("name", "lat", "lon", "arr", "near", "title", "text"), legs.getJSONObject(0).keys().asSequence().toSet())
        // A walk alone has nothing to alert for.
        assertEquals(null, Mixed.tripForAlerts(Mixed.journeyOf(listOf(MLeg.Walk(home, stA, 300, 350)), now), "x") { "" to "" })
    }
}
