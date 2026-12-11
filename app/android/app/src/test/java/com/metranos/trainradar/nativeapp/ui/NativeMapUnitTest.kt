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
                "remote":"https://trainradar.pages.dev/data/uk/","lang":"en","lon":-2.6,"lat":54.2,"zoom":5.0,
                "zone":"Europe/London","site":"https://mytrainradar.com/"}""",
        )
        assertNotNull(a)
        assertEquals("uk", a!!.country)
        assertTrue(a.status)
        assertEquals(54.2, a.start.lat, 1e-9)
        assertEquals(5.5f, a.start.zoom)
        assertEquals("Europe/London", a.zone)
        assertEquals("https://mytrainradar.com/", a.site)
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
        // A zone the phone doesn't know, or a site that isn't https: Madrid's time, no links.
        val odd = NativeMapArgs.parse("""{"country":"es","live":"rt/","data":"data/","zone":"Mars/Base","site":"http://x/"}""")!!
        assertEquals("Europe/Madrid", odd.zone)
        assertEquals("", odd.site)
        assertEquals("Europe/Madrid", NativeMapArgs.zoneOrDefault("../etc"))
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

    @Test
    fun nearYouAndAmIOnThisTrain() {
        val st = nearStations("""[{"id":"17000","name":"Madrid-Chamartín","lat":40.47,"lon":-3.68,"distance_m":350,"services":3}]""")
        assertEquals(listOf(NearStation("17000", "Madrid-Chamartín", 40.47, -3.68, 350.0)), st)
        assertEquals("350 m", tx.distance(347.0))
        assertEquals("2.4 km", tx.distance(2_412.0))
        assertEquals("24 km", tx.distance(24_300.0))
        val title = { i: Int -> if (i == 7) "Train 2K36 · LM" else null }
        val key = { i: Int -> if (i == 7) "W1" else null }
        assertEquals("Watching how you move (40 s)…" to null, onboardSentence("""{"status":"collecting","samples":3,"span_secs":40,"candidates":[]}""", tx, title, key))
        assertEquals(tx.onboardNone to null, onboardSentence("""{"status":"none","candidates":[]}""", tx, title, key))
        assertEquals(
            "You're probably on Train 2K36 · LM (high confidence)." to "W1",
            onboardSentence("""{"status":"match","candidates":[{"index":7,"trip_id":"W1","number":"2K36","median_m":40,"confidence":"high"}]}""", tx, title, key),
        )
        assertEquals(
            "You could be on Train 2K36 · LM, Train 2K38. I can't tell them apart yet." to null,
            onboardSentence(
                """{"status":"ambiguous","candidates":[{"index":7,"number":"2K36","confidence":"medium"},{"index":-1,"number":"2K38","confidence":"low"}]}""",
                tx, title, key,
            ),
        )
    }

    @Test
    fun aLinksTargetIsOnlyATrainOrAStationAsTheWebAcceptsThem() {
        val base = """"country":"es","live":"rt/","data":"data/""""
        fun open(v: String) = NativeMapArgs.parse("""{$base,"open":"$v"}""")!!.open
        assertEquals("train:03020", open("train:03020"))
        // Germany's station ids have colons.
        assertEquals("station:de:11000:900003201", open("station:de:11000:900003201"))
        // Anything else is dropped, and the map still opens.
        assertEquals("", open("station:../x"))
        // A commute's and a saved bus route's shortcuts open natively too.
        assertEquals("commute:1", open("commute:1"))
        assertEquals("busroute:132@0.1,51.4", open("busroute:132@0.1,51.4"))
        assertEquals("", open("commute:123"))
        assertEquals("", open("busroute:a/b@0.1,51.4"))
        assertEquals("", open("train:"))
        assertEquals("", open("javascript:alert(1)"))
        assertEquals("", NativeMapArgs.parse("{$base}")!!.open)
        // It survives the round trip (a rotation keeps the arguments).
        val a = NativeMapArgs.parse("""{$base,"open":"station:18000"}""")!!
        assertEquals("station:18000", NativeMapArgs.parse(a.toJson())!!.open)
    }

    @Test
    fun onlyASureMatchLogsATripByItself() {
        assertEquals(7, onboardSure("""{"status":"match","candidates":[{"index":7,"number":"28007","confidence":"high"}]}"""))
        assertEquals(null, onboardSure("""{"status":"match","candidates":[{"index":7,"number":"28007","confidence":"medium"}]}"""))
        // A match that isn't on the map, an ambiguous one, nothing yet.
        assertEquals(null, onboardSure("""{"status":"match","candidates":[{"index":-1,"number":"28007","confidence":"high"}]}"""))
        assertEquals(null, onboardSure("""{"status":"ambiguous","candidates":[{"index":7,"confidence":"high"},{"index":8,"confidence":"high"}]}"""))
        assertEquals(null, onboardSure("""{"status":"collecting","candidates":[]}"""))
        assertEquals(null, onboardSure("not json"))
    }
}
