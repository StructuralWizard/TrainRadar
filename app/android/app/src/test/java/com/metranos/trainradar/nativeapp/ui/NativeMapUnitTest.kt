package com.metranos.trainradar.nativeapp.ui

import com.metranos.trainradar.NativeTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeMapUnitTest {
    private val tx = NativeTexts("en")

    @Test
    fun argsFromTheWebApp() {
        val a = NativeMapArgs.parse(
            """{"country":"uk","live":"https://live.mytrainradar.com/uk/rt/","status":true,"data":"data/uk/",
                "remote":"https://trainradar.pages.dev/data/uk/","lang":"en","lon":-2.6,"lat":54.2,"zoom":5.0}""",
        )
        assertNotNull(a)
        assertEquals("uk", a!!.country)
        assertTrue(a.status)
        assertEquals(54.2, a.start.lat, 1e-9)
        assertEquals(5.5f, a.start.zoom)
        // Round trip through the intent.
        assertEquals(a, NativeMapArgs.parse(a.toJson()))
    }

    @Test
    fun argsItRefuses() {
        val ok = """"country":"es","live":"rt/","data":"data/","lang":"es""""
        assertNotNull(NativeMapArgs.parse("{$ok}"))
        for (bad in listOf(
            """{"country":"ES","live":"rt/","data":"data/"}""",
            """{"country":"es","live":"http://x/rt/","data":"data/"}""",
            """{"country":"es","live":"rt/","data":"../data/"}""",
            """{"country":"es","live":"rt/","data":"data/","remote":"http://x/data/"}""",
            """{"country":"es","live":"rt/","data":"data/","lang":"es;x"}""",
            """{"country":"es"}""",
            "nonsense",
        )) {
            assertNull(bad, NativeMapArgs.parse(bad))
        }
        // No status.json without an https bucket; a bad view opens on Spain.
        val a = NativeMapArgs.parse("""{"country":"es","live":"rt/","status":true,"data":"data/","lat":999}""")!!
        assertEquals(false, a.status)
        assertEquals(CameraStart.SPAIN, a.start)
        // A timetable-only country: no feeds.
        assertNotNull(NativeMapArgs.parse("""{"country":"lu","live":"","data":"data/lu/"}"""))
    }

    @Test
    fun positionsBecomeMapTrains() {
        val nan = Double.NaN
        val p = doubleArrayOf(
            -3.70, 40.41, 1.0, 90.0, 5.0, 8.0, // Cercanías, 5–14 min late
            2.17, 41.38, 0.0, nan, 0.0, 4.0, // timetable only: grey whatever its class
            nan, nan, 0.0, nan, 0.0, 0.0, // no position: left out
            -5.99, 37.39, 2.0, nan, 30.0, 16.0,
        )
        val t = Positions.trains(p)
        assertEquals(listOf("0", "1", "3"), t.map { it.key })
        assertEquals(listOf(1, 3, 2), t.map { it.delayClass })
        assertEquals(40.41, t[0].lat, 1e-9)
        assertEquals(-3.70, t[0].lon, 1e-9)
        assertEquals("", t[0].label)
        val labelled = Positions.trains(p) { i -> "Train $i" to "late" }
        assertEquals("Train 3", labelled[2].label)
    }

    @Test
    fun aCardFromTrainJson() {
        val c = cardFromTrainJson(
            """{"index":3,"number":"03021","line":"","route":"AVE","origin":"Madrid-Puerta de Atocha","destination":"Sevilla-Santa Justa",
                "delay":420,"canceled":false,"timetable_only":false,"platform":"4","operator":"Renfe"}""",
            tx,
        )!!
        assertEquals("Train 03021 · AVE", c.title)
        assertEquals(listOf("Madrid-Puerta de Atocha → Sevilla-Santa Justa", "7 min late", "Platform 4", "Renfe"), c.lines)
        val cancelled = cardFromTrainJson("""{"number":"1","line":"C1","delay":null,"canceled":true}""", tx)!!
        assertEquals(listOf("Cancelled"), cancelled.lines)
        val scheduled = cardFromTrainJson("""{"number":"2","delay":null,"timetable_only":true,"platform":null}""", tx)!!
        assertEquals(listOf("No delay data"), scheduled.lines)
        assertNull(cardFromTrainJson("null", tx))
    }

    @Test
    fun countsByDelayClass() {
        val t = listOf(0, 1, 1, 3, 2).mapIndexed { i, c -> MapTrain("$i", 0.0, 0.0, c) }
        assertEquals(listOf(1, 2, 1, 1), countsByClass(t).toList())
    }
}
