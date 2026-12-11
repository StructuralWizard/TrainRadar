package com.metranos.trainradar.nativeapp.replay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.zip.GZIPOutputStream

class ReplayTest {
    private val h14 = Instant.parse("2026-11-08T14:00:00Z").epochSecond

    // Two trains; a frame at 14:00, 14:01 and 14:10 (a gap).
    private fun doc(base: Long = h14) = """{"trains":[["k1","C3","28007","Aranjuez"],["k2","AVE","3083","Barcelona-Sants"]],"frames":[
        [$base,[[0,-370000,4040000,90,120,9],[1,-360000,4050000,-1,null,16]]],
        [${base + 60},[[0,-369000,4041000,95,360,8]]],
        [${base + 600},[[0,-368000,4042000,95,900,8]]]]}"""

    @Test
    fun theHoursFile() {
        assertEquals("2026-11-08T14", Replay.hourId(h14 * 1000 + 59 * 60_000))
        assertEquals("https://live.example/replay/2026-11-08/14.json.gz", Replay.hourUrl("https://live.example/", "2026-11-08T14"))
        assertEquals(Instant.parse("2026-11-04T17:00:00Z").toEpochMilli(), Replay.firstHourMs("""{"hour":"2026-11-04T17"}"""))
        assertNull(Replay.firstHourMs("{}"))
        val gz = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(doc().toByteArray()) } }.toByteArray()
        assertEquals(doc(), Replay.text(gz))
        assertEquals(doc(), Replay.text(doc().toByteArray()))
        assertNull(HourDoc.parse("not json"))
    }

    @Test
    fun trainsMoveBetweenFramesAndStayPutAcrossAGap() {
        val d = HourDoc.parse(doc())!!
        assertTrue(Replay.trainsAt(d, h14 - 1.0).isEmpty())
        // Half a minute in: the first train half way to its next frame; the second, not in the next frame, where it was.
        val mid = Replay.trainsAt(d, h14 + 30.0)
        assertEquals(listOf("k1", "k2"), mid.map { it.key })
        assertEquals(-3.695, mid[0].lon, 1e-9)
        assertEquals(40.405, mid[0].lat, 1e-9)
        assertEquals(90f, mid[0].bearing)
        assertEquals(120, mid[0].delay)
        assertEquals(-3.6, mid[1].lon, 1e-9)
        assertNull(mid[1].bearing)
        assertNull(mid[1].delay)
        // After 14:01 the next frame is 9 minutes away: left where last seen for two minutes, then no data.
        assertEquals(-3.69, Replay.trainsAt(d, h14 + 60.0 + 100).single().lon, 1e-9)
        assertTrue(Replay.trainsAt(d, h14 + 60.0 + 121).isEmpty())
        // After the hour's last frame: towards the next hour's first, matched by the train's key.
        val last = h14 + 600.0
        val next = last + 60 to mapOf("k1" to HourDoc.Row(5, -367000.0, 4043000.0, 95.0, 0, 8))
        assertEquals(-3.675, Replay.trainsAt(d, last + 30, next).single().lon, 1e-9)
    }

    @Test
    fun aReplayedTrainLooksLikeALiveOne() {
        val d = HourDoc.parse(doc())!!
        val (c3, ave) = Replay.trainsAt(d, h14 + 0.0).map(Replay::mapTrain)
        assertEquals("replay:k1", c3.key)
        assertEquals(0, c3.delayClass) // 2 minutes late
        assertEquals("C3 · +2", c3.chip) // a commuter train: its line says enough
        assertEquals(9, c3.flags)
        assertEquals(3, ave.delayClass)
        assertEquals("AVE 3083", ave.chip)
        assertEquals(1, Replay.delayClass(360))
        assertEquals(2, Replay.delayClass(900))
    }

    @Test
    fun hoursAreAskedOnceAndTheNextHourWhenNeeded() {
        val asked = ArrayList<String>()
        val now = (h14 + 5 * 3600) * 1000
        val data = ReplayData("https://live.example/", { url ->
            asked += url.removePrefix("https://live.example/replay/")
            when {
                url.endsWith("first.json") -> """{"hour":"2026-11-04T17"}""".toByteArray()
                url.endsWith("/14.json.gz") -> doc().toByteArray()
                url.endsWith("/15.json.gz") -> doc(h14 + 3600).toByteArray()
                else -> null
            }
        }, now = { now })
        assertEquals(Instant.parse("2026-11-04T17:00:00Z").toEpochMilli(), data.first())
        assertEquals(2, data.at(h14 * 1000 + 30_000).size)
        assertEquals(2, data.at(h14 * 1000 + 40_000).size)
        // Past 14:10's frame the next hour is read; it is 50 minutes away, so there is no data for 14:30.
        assertTrue(data.at(h14 * 1000 + 30 * 60_000).isEmpty())
        assertTrue(data.at((h14 - 3600) * 1000).isEmpty()) // no file for 13h
        assertEquals(listOf("first.json", "2026-11-08/14.json.gz", "2026-11-08/15.json.gz", "2026-11-08/13.json.gz"), asked)
    }
}
