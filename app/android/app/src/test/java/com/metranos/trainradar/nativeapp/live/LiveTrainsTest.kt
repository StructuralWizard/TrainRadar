package com.metranos.trainradar.nativeapp.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTrainsTest {
    @Test
    fun labelsSplitAsInRenfeRs() {
        // The cases of crates/engine/src/renfe.rs parse_label.
        assertEquals(RenfeLabel("C1", "23537", "3"), LiveTrains.parseLabel("C1-23537-PLATF.(3)"))
        assertEquals(RenfeLabel("", "00141", null), LiveTrains.parseLabel("00141"))
        assertEquals(RenfeLabel("R2N", "77701", null), LiveTrains.parseLabel("R2N-77701"))
        assertEquals(RenfeLabel("C4a", "21001", null), LiveTrains.parseLabel("C4a-21001-PLATF.()"))
        assertEquals(RenfeLabel("C5", "35001", "12B"), LiveTrains.parseLabel(" C5 - 35001 -PLATF.( 12B )"))
        assertEquals(RenfeLabel("", "", null), LiveTrains.parseLabel(""))
    }

    @Test
    fun delayClassesAsTheEngineHasThem() {
        assertEquals(DelayClass.ON_TIME, DelayClass.of(-120))
        assertEquals(DelayClass.ON_TIME, DelayClass.of(0))
        assertEquals(DelayClass.ON_TIME, DelayClass.of(299))
        assertEquals(DelayClass.MINOR, DelayClass.of(300))
        assertEquals(DelayClass.MINOR, DelayClass.of(899))
        assertEquals(DelayClass.MAJOR, DelayClass.of(900))
        assertEquals(DelayClass.UNKNOWN, DelayClass.of(null))
    }

    private fun v(trip: String, label: String, lat: Double, lon: Double, id: String = "") =
        VehicleFix(trip, id, label, lat, lon, null, null)

    @Test
    fun joinsPositionsAndDelaysByTrip() {
        val trains = LiveTrains.join(
            listOf(
                v("T1", "C1-23537-PLATF.(3)", 40.40, -3.69),
                v("T2", "C3-25001", 40.30, -3.70),
                v("T3", "", 40.20, -3.71, id = "29001"),
                v("", "C4-27001", 40.10, -3.72),
            ),
            listOf(TripDelay("T1", 420, false), TripDelay("T2", null, true), TripDelay("X", 60, false)),
            commuter = true,
        )
        assertEquals(listOf("23537", "25001", "29001", "27001"), trains.map { it.number })
        val t1 = trains[0]
        assertEquals("C1", t1.line)
        assertEquals("3", t1.platform)
        assertEquals(420, t1.delaySecs)
        assertEquals(DelayClass.MINOR, t1.delayClass)
        assertTrue(t1.commuter)
        assertEquals("cer:T1", t1.key)
        // Cancelled: red, whatever the delay.
        assertTrue(trains[1].cancelled)
        assertEquals(DelayClass.MAJOR, trains[1].delayClass)
        // No label number: the vehicle id. No trip update: no data.
        assertNull(trains[2].delaySecs)
        assertEquals(DelayClass.UNKNOWN, trains[2].delayClass)
        // No trip id: keyed by its number, no delay.
        assertEquals("cer:27001", trains[3].key)
        assertNull(trains[3].delaySecs)
    }

    @Test
    fun leavesOutPositionsAtZeroAndTrainsWithoutNumber() {
        val trains = LiveTrains.join(
            listOf(v("A", "00141", 0.0, 0.0), v("B", "00142", 0.5, 2.0), v("C", "00143", 41.0, 0.0), v("D", "", 41.0, 2.0)),
            emptyList(),
            commuter = false,
        )
        assertTrue(trains.isEmpty())
    }

    @Test
    fun aTrainSentTwiceNearbyIsKeptOnce() {
        val trains = LiveTrains.join(
            listOf(
                v("A", "00141", 40.4168, -3.7038),
                v("B", "00141", 40.4170, -3.7040), // about 30 m away: the same train
                v("C", "00141", 41.3851, 2.1734), // Barcelona: another run of the number
            ),
            emptyList(),
            commuter = false,
        )
        assertEquals(listOf("ld:A", "ld:C"), trains.map { it.key })
        assertFalse(trains[0].commuter)
    }

    @Test
    fun metresBetweenMadridAndBarcelona() {
        assertEquals(505_000.0, LiveTrains.metres(40.4168, -3.7038, 41.3851, 2.1734), 5_000.0)
        assertEquals(0.0, LiveTrains.metres(40.0, -3.0, 40.0, -3.0), 1e-9)
    }

    @Test
    fun countsByClass() {
        val t = LiveTrain("k", "1", "", null, 40.0, -3.0, null, null, false, false)
        val c = LiveTrains.counts(listOf(t.copy(delaySecs = 0), t.copy(delaySecs = 600), t.copy(delaySecs = 600), t))
        assertEquals(listOf(1, 2, 0, 1), c.toList())
    }
}
