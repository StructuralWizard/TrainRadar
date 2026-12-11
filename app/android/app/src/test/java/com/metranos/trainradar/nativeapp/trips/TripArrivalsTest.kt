package com.metranos.trainradar.nativeapp.trips

import com.metranos.trainradar.nativeapp.more.Js
import com.metranos.trainradar.nativeapp.more.JsObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TripArrivalsTest {
    private val now = 1_796_000_000_000.0

    @Suppress("UNCHECKED_CAST")
    private fun obj(json: String) = Js.parse(json) as JsObject

    private fun trip(ended: Double? = now - 3_600_000, arr: String = "null", extra: String = "") = obj(
        """{"id":"t1","trainNo":"28007","label":"C3 28007","day":"2026-11-29","schedArr":1795999000,
           "stops":[{"name":"A","sched":1795996000,"delayMin":2},{"name":"B","sched":1795999000,"delayMin":null}],
           "arrDelayMin":$arr,"lastDelayMin":2,"maxDelayMin":2,"endedAt":${ended?.let { Js.number(it) } ?: "null"},"estimated":true$extra}""",
    )

    @Test
    fun whichTripsStillNeedTheirArrival() {
        assertTrue(TripArrivals.needsArrival(trip(), now))
        assertFalse(TripArrivals.needsArrival(trip(ended = null), now)) // in progress
        assertFalse(TripArrivals.needsArrival(trip(arr = "4"), now))
        assertFalse(TripArrivals.needsArrival(trip(extra = ""","arrivalChecked":true"""), now))
        assertFalse(TripArrivals.needsArrival(trip(ended = now - 4 * 86_400_000.0), now))
    }

    @Test
    fun theRunFillsInTheArrivalAndTheStops() {
        val runs = """{"runs":[{"date":"2026-11-28","sched_arr":1795912600,"arr_delay_min":1},
            {"date":"2026-11-29","sched_arr":1795999060,"arr_delay_min":6,"max_delay_min":9,"last_delay_min":6,"source_quality":"renfe_tu",
             "stops":[{"sched":1795999000,"delay":6}]}]}"""
        val asked = ArrayList<String>()
        val out = TripArrivals.fill(listOf(trip()), now) { n -> asked += n; runs }!!
        assertEquals(listOf("28007"), asked)
        val t = out.single()
        assertEquals(6.0, t["arrDelayMin"])
        assertEquals(6.0, t["lastDelayMin"])
        assertEquals(9.0, t["maxDelayMin"])
        assertEquals(false, t["estimated"])
        assertEquals(true, t["fromServer"])
        assertEquals(true, t["arrivalChecked"])
        @Suppress("UNCHECKED_CAST")
        val stops = t["stops"] as List<JsObject>
        assertEquals(listOf(2.0, 6.0), stops.map { it["delayMin"] })
        // The object keeps the web's keys in place, with the new ones last.
        assertEquals(listOf("id", "trainNo", "label", "day", "schedArr", "stops", "arrDelayMin", "lastDelayMin", "maxDelayMin", "endedAt", "estimated", "fromServer", "arrivalChecked"), t.keys.toList())
    }

    @Test
    fun noRunYetIsAskedAgainUntilADayHasPassed() {
        val none = """{"runs":[]}"""
        // An hour after the end: nothing changes, it is asked again later.
        assertNull(TripArrivals.fill(listOf(trip()), now) { none })
        // The server can't be read: nothing changes either.
        assertNull(TripArrivals.fill(listOf(trip()), now) { null })
        // More than a day after: marked as checked, the delay stays the last one seen.
        val old = trip(ended = now - 2 * 86_400_000.0)
        val t = TripArrivals.fill(listOf(old), now) { none }!!.single()
        assertEquals(true, t["arrivalChecked"])
        assertNull(t["arrDelayMin"])
        assertEquals(2.0, t["lastDelayMin"])
        // Nothing to complete: nothing asked.
        assertNull(TripArrivals.fill(listOf(trip(arr = "3")), now) { error("not asked") })
        val same = trip()
        assertSame(same, TripArrivals.completeFromRun(same, null, final = false))
    }
}
