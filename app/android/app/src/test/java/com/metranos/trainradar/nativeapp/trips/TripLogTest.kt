package com.metranos.trainradar.nativeapp.trips

import com.metranos.trainradar.nativeapp.more.Js
import com.metranos.trainradar.nativeapp.more.JsObject
import com.metranos.trainradar.nativeapp.more.Trips
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** web/js/trips.js startTrip / updateTrip ported: a trip as the web writes it, and the same decisions. */
class TripLogTest {
    @Suppress("UNCHECKED_CAST")
    private fun obj(json: String) = Js.parse(json) as JsObject

    // 2026-12-10 08:00:00 in Madrid.
    private val now = 1796886000000.0
    private val info = obj("""{"number":"03020","route":"AVE","origin":"Madrid","destination":"Barcelona","delay":240,"delay_source":"estimate","next_stop":"Zaragoza","trip_id":"T1"}""")
    private val route = obj("""{"stops":[{"name":"Madrid","time":1796886240},{"name":"Zaragoza","time":1796891040},{"name":"Barcelona","time":1796896440}]}""")

    @Test
    fun aNewTripIsTheWebsObjectKeyForKey() {
        val trips = TripLog.start(emptyList(), info, route, now)
        assertEquals(1, trips.size)
        // JSON.stringify of what startTrip builds: the keys in its order, the timetable's times (expected less the delay).
        assertEquals(
            """{"id":"2026-12-10-3020-1796886000000","day":"2026-12-10","trainNo":"03020","label":"AVE 3020","origin":"Madrid","destination":"Barcelona","schedArr":1796896200,""" +
                """"stops":[{"name":"Madrid","sched":1796886000,"delayMin":null},{"name":"Zaragoza","sched":1796890800,"delayMin":null},{"name":"Barcelona","sched":1796896200,"delayMin":null}],""" +
                """"lastDelayMin":4,"maxDelayMin":4,"arrDelayMin":null,"estimated":true,"how":"manual","startedAt":1796886000000,"lastSeen":1796886000000,"endedAt":null}""",
            Js.stringify(trips[0]),
        )
        // The log as the web's serializeTrips writes it reads back the same.
        assertEquals(1, Trips.parse(Trips.serialize(trips)).size)
    }

    @Test
    fun oneTripPerTrainAndDay() {
        val trips = TripLog.start(emptyList(), info, route, now)
        // Already being logged: unchanged.
        assertSame(trips, TripLog.start(trips, info, route, now + 60_000))
        // Stopped, then "I'm on this train" again the same day: that trip carries on.
        val stopped = TripLog.stop(trips, "3020", now + 120_000)
        assertEquals(now + 120_000, stopped[0]["endedAt"])
        val again = TripLog.start(stopped, info, route, now + 180_000)
        assertEquals(1, again.size)
        assertNull(again[0]["endedAt"])
        assertEquals(false, again[0]["arrivalChecked"])
        // Arrived today: not logged again.
        val arrived = again.map { LinkedHashMap(it).apply { put("arrDelayMin", 3.0); put("endedAt", now) } }
        assertSame(arrived, TripLog.start(arrived, info, route, now + 240_000))
        // No number, no trip.
        assertEquals(0, TripLog.start(emptyList(), obj("""{"route":"AVE"}"""), route, now).size)
    }

    @Test
    fun theDelayAtEachStopReachedAndTheArrival() {
        var t = TripLog.start(emptyList(), info, route, now)[0]
        // Still before Zaragoza, later: Madrid (before the next stop) gets the delay now; the highest is kept.
        t = TripLog.update(t, obj("""{"delay":420,"delay_source":"estimate","next_stop":"Zaragoza"}"""), now + 600_000)
        @Suppress("UNCHECKED_CAST")
        fun stops(x: JsObject) = (x["stops"] as List<JsObject>).map { it["delayMin"] }
        assertEquals(listOf(7.0, null, null), stops(t))
        assertEquals(7.0, t["lastDelayMin"])
        assertEquals(7.0, t["maxDelayMin"])
        // Next stop Barcelona, with Renfe's own delay: Zaragoza recorded; no longer an estimate.
        t = TripLog.update(t, obj("""{"delay":180,"delay_source":"renfe","next_stop":"Barcelona"}"""), now + 5_000_000)
        assertEquals(listOf(7.0, 3.0, null), stops(t))
        assertEquals(3.0, t["lastDelayMin"])
        assertEquals(7.0, t["maxDelayMin"])
        assertEquals(false, t["estimated"])
        assertNull(t["endedAt"])
        // No next stop: arrived, with the delay at the last stop.
        t = TripLog.update(t, obj("""{"delay":120,"delay_source":"renfe"}"""), now + 10_000_000)
        assertEquals(listOf(7.0, 3.0, 2.0), stops(t))
        assertEquals(2.0, t["arrDelayMin"])
        assertEquals(now + 10_000_000, t["endedAt"])
        // An ended trip isn't touched again.
        assertSame(t, TripLog.update(t, null, now + 99_000_000))
    }

    @Test
    fun aTrainGoneFromTheFeedEndsAfterFifteenMinutes() {
        val t = TripLog.start(emptyList(), info, route, now)[0]
        assertSame(t, TripLog.update(t, null, now + 14 * 60_000))
        val gone = TripLog.update(t, null, now + 16 * 60_000)
        assertEquals(now + 16 * 60_000, gone["endedAt"])
        assertNull(gone["arrDelayMin"])
        assertTrue(TripLog.changed(t, gone))
        // Seen once: the first stop's delay is recorded, which is worth saving; seen again the same, it isn't.
        val seen = TripLog.update(t, obj("""{"delay":240,"delay_source":"estimate","next_stop":"Zaragoza"}"""), now + 30_000)
        assertTrue(TripLog.changed(t, seen))
        assertTrue(!TripLog.changed(seen, TripLog.update(seen, obj("""{"delay":240,"delay_source":"estimate","next_stop":"Zaragoza"}"""), now + 60_000)))
    }

    @Test
    fun theDayIsMadrids() {
        // 23:30 UTC on the 10th is 00:30 on the 11th in Madrid.
        assertEquals("2026-12-11", TripLog.madridDay(1796945400000.0))
        assertEquals("2026-12-10", TripLog.madridDay(now))
    }
}
