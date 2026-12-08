package com.metranos.trainradar.nativeapp.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class GtfsRtTest {
    @Test
    fun readsVarintsOfEveryLength() {
        for (v in listOf(0L, 1L, 127L, 128L, 300L, 1765222800L, -1L, -300L, Long.MAX_VALUE)) {
            val r = ProtoReader(ProtoWriter().varint(1, v).bytes())
            assertEquals(1 shl 3, r.tag())
            assertEquals(v, r.varint())
            assertFalse(r.hasMore())
        }
    }

    @Test
    fun negativeInt32DelaysComeBack() {
        // A train 2 minutes early: int32 -120, sent as a ten-byte varint.
        val us = GtfsRt.tripUpdates(Feeds.updates(Feeds.Update("T1", delay = -120)))
        assertEquals(-120, us.single().delaySecs)
    }

    @Test
    fun rejectsTruncatedAndOversizedMessages() {
        val good = Feeds.vehicles(Feeds.Vehicle("T1", "C1-23537-PLATF.(3)", 40.4f, -3.7f))
        for (bad in listOf(good.copyOf(good.size - 3), byteArrayOf(0x12, 0x7f, 0x01), byteArrayOf(0x0a, 0xff.toByte()))) {
            try {
                GtfsRt.vehicles(bad)
                fail("parsed bad bytes")
            } catch (e: ProtoException) {
                // expected
            }
        }
    }

    @Test
    fun readsVehicles() {
        val vs = GtfsRt.vehicles(
            Feeds.vehicles(
                Feeds.Vehicle("1023537C1", "C1-23537-PLATF.(3)", 40.4065f, -3.6895f, id = "23537", bearing = 90f, timestamp = 1765222790),
                Feeds.Vehicle("ld_00141", "00141", 41.38f, 2.14f),
                Feeds.Vehicle("gone", "99999", 40.0f, -4.0f, deleted = true),
            ),
        )
        assertEquals(2, vs.size)
        val c = vs[0]
        assertEquals("1023537C1", c.tripId)
        assertEquals("C1-23537-PLATF.(3)", c.label)
        assertEquals("23537", c.vehicleId)
        assertEquals(40.4065, c.lat, 1e-4)
        assertEquals(-3.6895, c.lon, 1e-4)
        assertEquals(90f, c.bearing)
        assertEquals(1765222790L, c.timestamp)
        assertNull(vs[1].bearing)
        assertNull(vs[1].timestamp)
    }

    @Test
    fun aVehicleWithoutPositionIsSkipped() {
        val bytes = ProtoWriter().message(2) {
            string(1, "e0")
            message(4) { message(8) { string(2, "00141") } }
        }.bytes()
        assertTrue(GtfsRt.vehicles(bytes).isEmpty())
    }

    @Test
    fun tripDelaysAsTheEngineReadsThem() {
        val us = GtfsRt.tripUpdates(
            Feeds.updates(
                // The trip's own delay wins.
                Feeds.Update("A", delay = 300, stops = listOf(60 to null)),
                // Else the last stop with a delay: arrival before departure.
                Feeds.Update("B", stops = listOf(60 to null, 420 to 480, null to null)),
                // A stop's arrival without a delay hides its departure's.
                Feeds.Update("C", stops = listOf(120 to null)),
                Feeds.Update("D", cancelled = true),
                Feeds.Update("E"),
            ),
        )
        assertEquals(listOf("A", "B", "C", "D", "E"), us.map { it.tripId })
        assertEquals(300, us[0].delaySecs)
        assertEquals(420, us[1].delaySecs)
        assertEquals(120, us[2].delaySecs)
        assertTrue(us[3].cancelled)
        assertNull(us[3].delaySecs)
        assertNull(us[4].delaySecs)
        assertFalse(us[4].cancelled)
    }

    @Test
    fun unknownFieldsAreSkipped() {
        val bytes = ProtoWriter()
            .varint(99, 7)
            .float(98, 1f)
            .double(97, 2.0)
            .string(96, "x")
            .bytes() + Feeds.vehicles(Feeds.Vehicle("T", "00141", 41f, 2f))
        assertEquals("00141", GtfsRt.vehicles(bytes).single().label)
    }
}
