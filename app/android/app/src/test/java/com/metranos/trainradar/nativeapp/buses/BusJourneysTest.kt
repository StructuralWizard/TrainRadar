package com.metranos.trainradar.nativeapp.buses

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bus journeys planned on the device (web busjourney.test.mjs): the graph, the hops and the plan on a fake Worker. */
@OptIn(ExperimentalCoroutinesApi::class)
class BusJourneysTest {
    // A west–east road: A, B (route 1), then B2 across the road from B, C, D (route 2); E off on its own (route 9).
    // 0.01 degrees of longitude here is about 690 m.
    private val lines = Buses.parseLines(
        """{"r":[["1","Op"],["2","Op"],["9","Op"]],"l":[],"s":[
            ["A","Stop A",-20000,5150000,0],["B","Stop B",-10000,5150000,0],
            ["B2","Stop B opposite",-9900,5150050,1],["C","Stop C",0,5150000,1],["D","Stop D",10000,5150000,1],
            ["D2","Stop D opposite",10100,5150050],["E","Stop E",90000,5190000,2]]}""",
        "1/1",
    )!!
    private val graph = BusGraph(mapOf("1/1" to lines))
    private val now = 1_797_060_000L

    @Test
    fun theGraphKnowsWhichRoutesCallWhere() {
        assertEquals(setOf("1|Op"), graph.stops.getValue("A").routes)
        assertEquals(setOf("B2", "C", "D"), graph.routes.getValue("2|Op"))
        // B and the stop across the road from it, nearest first.
        assertEquals(listOf("B", "B2"), graph.near(-0.1, 51.5, 150.0).map { it.first.id })
        assertTrue(graph.near(-0.1, 51.5, 50.0).map { it.first.id } == listOf("B"))
    }

    @Test
    fun howManyBusesEachRouteIsFromTheDestination() {
        val hops = BusJourneys.routeHops(graph, listOf("D"))
        // Route 2 calls there; route 1 meets it at B (a short walk to B2); route 9 never does.
        assertEquals(mapOf("2|Op" to 0, "1|Op" to 1), hops)
    }

    private class Worker : JourneyIo {
        val boards = HashMap<String, String>()
        val trips = HashMap<String, String>()
        val asked = ArrayList<String>()
        override suspend fun board(stop: GStop): JSONObject? {
            asked += "board ${stop.id}"
            return boards[stop.id]?.let(::JSONObject)
        }
        override suspend fun trip(id: String): JSONArray? {
            asked += "trip $id"
            return trips[id]?.let(::JSONArray)
        }
    }

    private fun worker() = Worker().apply {
        boards["A"] = """{"r":[["1","Op"]],"h":["Stop B"],"d":[[${now + 300},0,0,"t1"],[${now + 900},0,0,"t1b"],[${now + 1500},0,0,"t1c"]]}"""
        boards["B2"] = """{"r":[["2","Op"]],"h":["Stop D"],"d":[[${now + 600},0,0,"early"],[${now + 1000},0,0,"t2"],[${now + 2000},0,0,"t2b"]]}"""
        boards["C"] = """{"r":[["2","Op"]],"h":["Stop D"],"d":[[${now + 400},0,0,"t2c"]]}"""
        trips["t1"] = """[["A",1000,-20000,5150000],["B",1300,-10000,5150000]]"""
        trips["t1b"] = """[["A",1600,-20000,5150000],["B",1900,-10000,5150000]]"""
        trips["t2"] = """[["B2",5000,-9900,5150050],["C",5200,0,5150000],["D",5400,10000,5150000]]"""
        trips["t2b"] = """[["B2",6000,-9900,5150050],["C",6200,0,5150000],["D",6400,10000,5150000]]"""
        trips["early"] = """[["B2",4600,-9900,5150050],["D",5000,10000,5150000]]"""
        trips["t2c"] = """[["C",100,0,5150000],["D",400,10000,5150000]]"""
    }

    @Test
    fun aDirectJourneyAndAWalkAcrossTheRoadAtTheEnd() = runTest {
        // C to "D opposite": route 2 to D, then on foot.
        val js = BusJourneys.plan(graph, "C", "D2", now, worker())
        assertEquals(1, js.size)
        val j = js[0]
        assertEquals(0, j.changes)
        assertEquals(now + 400, j.dep)
        val ride = j.legs[0] as JLeg.Ride
        assertEquals("2", ride.route)
        assertEquals("Stop D", ride.to.name)
        assertEquals(now + 700, ride.arr)
        val walk = j.legs[1] as JLeg.Walk
        assertEquals("D2", walk.to.id)
        assertEquals(ride.arr + walk.secs, j.arr)
    }

    @Test
    fun aChangeWithAShortWalkBetweenStops() = runTest {
        val w = worker()
        val js = BusJourneys.plan(graph, "A", "D", now, w)
        assertTrue(js.isNotEmpty())
        val j = js[0]
        assertEquals(1, j.changes)
        // Route 1 to B (arrives now + 600), a walk across to B2, then route 2: the 600 one leaves too soon to change onto.
        assertEquals(listOf("t1", "t2"), j.legs.filterIsInstance<JLeg.Ride>().map { it.trip })
        assertTrue(j.legs[1] is JLeg.Walk)
        assertEquals(now + 1400, j.arr)
        // Only stops with a route that can still get there were asked: never E's.
        assertTrue(w.asked.none { it == "board E" })
    }

    @Test
    fun nothingWhereNoRouteGetsThereAndAWalkWhenAcrossTheRoad() = runTest {
        assertTrue(BusJourneys.plan(graph, "A", "E", now, worker()).isEmpty())
        assertTrue(BusJourneys.plan(graph, "A", "A", now, worker()).isEmpty())
        val across = BusJourneys.plan(graph, "B", "B2", now, worker()).single()
        assertEquals(0, across.changes)
        assertTrue(across.legs.single() is JLeg.Walk)
    }

    @Test
    fun theTilesAJourneyMayNeed() {
        assertEquals(9, BusJourneys.journeyTiles("10/10", "10/10")!!.size)
        assertEquals(12, BusJourneys.journeyTiles("10/10", "11/10")!!.size)
        assertNull(BusJourneys.journeyTiles("10/10", "20/10"))
    }
}
