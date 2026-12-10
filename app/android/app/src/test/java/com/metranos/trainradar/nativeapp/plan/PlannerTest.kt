package com.metranos.trainradar.nativeapp.plan

import com.metranos.trainradar.nativeapp.engine.DataSource
import com.metranos.trainradar.nativeapp.engine.EngineLoader
import com.metranos.trainradar.nativeapp.engine.Manifest
import com.metranos.trainradar.nativeapp.text.Format
import com.metranos.trainradar.nativeapp.text.WebTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class PlannerTest {
    // As the site's data/plan/manifest.json: long distance (until Feb), Madrid's núcleo, OUIGO.
    private val manifestJson = """{"window_start":"2026-12-08","generated_at":1796853218,"stations":{"file":"stations.bin.gz"},
        "regions":[
          {"code":"ld","name":"Larga distancia","file":"tt-ld.bin.gz","bytes":433109,"geometry":null,"until":"2027-02-08","tz":"Europe/Madrid","bbox":[36.1,-8.8,45.7,5.4]},
          {"code":"10","name":"Madrid","file":"tt-10.bin.gz","bytes":9000,"until":"2027-01-31","tz":"Europe/Madrid","bbox":[39.9,-4.2,40.8,-3.1]},
          {"code":"40","name":"Valencia","file":"tt-40.bin.gz","bytes":8000,"until":"2027-02-01","bbox":[39.0,-0.9,39.9,0.0]},
          {"code":"ouigo","name":"OUIGO","file":"tt-ouigo.bin.gz","bytes":100,"until":null,"live":false}
        ]}"""
    private val manifest = Manifest.parse(manifestJson)

    private class Fake : EngineLoader, PlanEngine {
        val loaded = ArrayList<String>()
        val zones = ArrayList<String>()
        var stations = 0
        override fun loadStations(bytes: ByteArray) { stations++ }
        override fun setRegionZone(code: String, tz: String) { zones += "$code=$tz" }
        override fun loadTimetable(bytes: ByteArray) { loaded += String(bytes) }
        override fun loadGeometry(bytes: ByteArray) = error("plan ahead has no track")
        override fun loadNetwork(bytes: ByteArray) = error("plan ahead has no network")
        override fun stationBoardJson(id: String, nowMs: Long, horizonSecs: Int, limit: Int) = "[]"
        override fun stationArrivalsJson(id: String, nowMs: Long, horizonSecs: Int, limit: Int) = "[]"
        override fun trainOnDateJson(number: String, atMs: Long) = "[]"
    }

    private class Source(private val json: String) : DataSource {
        var fail = false
        val read = ArrayList<String>()
        override fun manifest(): Manifest {
            if (fail) throw java.io.IOException("offline")
            return Manifest.parse(json)
        }
        override fun file(name: String): ByteArray {
            read += name
            return name.toByteArray()
        }
    }

    @Test
    fun theManifestKeepsEachRegionsLastDay() {
        assertEquals("2027-02-08", manifest.region("ld")?.until)
        assertNull(manifest.region("ouigo")?.until)
        assertEquals("2027-02-08", Planner.until(manifest))
        assertNull(Planner.until(null))
    }

    @Test
    fun regionsForAPlaceAreTheNationalOnesAndItsNucleo() {
        // Atocha, Madrid: long distance, OUIGO and Madrid's Cercanías, not Valencia's.
        assertEquals(listOf("ld", "10", "ouigo"), Planner.codes(manifest, listOf(40.4065 to -3.6895)))
        // No place: the national ones only.
        assertEquals(listOf("ld", "ouigo"), Planner.codes(manifest, emptyList()))
    }

    @Test
    fun loadsOnlyWhatIsAskedOnceAndRetriesAfterAFailure() {
        val src = Source(manifestJson)
        val engines = ArrayList<Fake>()
        val p = Planner(src) { Fake().also { engines += it } }
        src.fail = true
        assertTrue(runCatching { p.ready(emptyList()) }.isFailure)
        assertNull(p.until)
        src.fail = false
        val e = p.ready(listOf(40.4065 to -3.6895))
        assertEquals(1, engines.size)
        assertEquals(1, e.stations)
        assertEquals(listOf("tt-ld.bin.gz", "tt-10.bin.gz", "tt-ouigo.bin.gz"), e.loaded)
        assertEquals(listOf("ld=Europe/Madrid", "10=Europe/Madrid"), e.zones)
        // Again, and Valencia: only Valencia's file is new; the same engine.
        assertSame(e, p.ready(listOf(39.47 to -0.377)))
        assertEquals(listOf("tt-ld.bin.gz", "tt-10.bin.gz", "tt-ouigo.bin.gz", "tt-40.bin.gz"), e.loaded)
        assertEquals("2027-02-08", p.until)
    }

    private val madrid = ZoneId.of("Europe/Madrid")

    // 2026-12-09 23:30 in Madrid (22:30 UTC).
    private val lateNight = 1_796_855_400_000L

    @Test
    fun theChipsCountDaysInTheCountrysZone() {
        assertEquals(PlanSheets.Which.NOW, PlanSheets.which(null, lateNight, madrid))
        assertEquals(PlanSheets.Which.TODAY, PlanSheets.which(lateNight + 10 * 60_000, lateNight, madrid))
        // 00:30 on the 10th in Madrid, still the 9th in UTC: tomorrow.
        assertEquals(PlanSheets.Which.TOMORROW, PlanSheets.which(lateNight + 3_600_000, lateNight, madrid))
        assertEquals(PlanSheets.Which.OTHER, PlanSheets.which(lateNight + 2 * 86_400_000, lateNight, madrid))
    }

    @Test
    fun aDayAndATimeInMadrid() {
        val ms = PlanSheets.at(LocalDate.of(2026, 12, 12), LocalTime.of(8, 15), madrid)
        assertEquals(LocalDate.of(2026, 12, 12), PlanSheets.dayOf(ms, madrid))
        assertEquals(LocalTime.of(8, 15), PlanSheets.timeOf(ms, madrid))
        assertEquals(1_797_059_700_000L, ms)
    }

    @Test
    fun anotherDayStopsAtThePlansLastDay() {
        assertEquals(LocalDate.of(2026, 12, 11), PlanSheets.laterDay(lateNight, "2027-02-08", madrid))
        assertEquals(LocalDate.of(2026, 12, 10), PlanSheets.laterDay(lateNight, "2026-12-10", madrid))
        assertEquals(LocalDate.of(2026, 12, 11), PlanSheets.laterDay(lateNight, null, madrid))
        assertTrue(PlanSheets.beyond(PlanSheets.at(LocalDate.of(2027, 2, 9), LocalTime.NOON, madrid), "2027-02-08", madrid))
        assertFalse(PlanSheets.beyond(PlanSheets.at(LocalDate.of(2027, 2, 8), LocalTime.NOON, madrid), "2027-02-08", madrid))
        assertFalse(PlanSheets.beyond(lateNight, null, madrid))
    }

    @Test
    fun trainNumbersTheSearchOffersOnAnotherDay() {
        assertEquals("3045", PlanSheets.dayNumber("3045"))
        assertEquals("3045", PlanSheets.dayNumber(" 03045 "))
        assertEquals("1A23", PlanSheets.dayNumber("1a23"))
        assertNull(PlanSheets.dayNumber("7"))
        assertNull(PlanSheets.dayNumber("1234567"))
        assertNull(PlanSheets.dayNumber("Atocha"))
        assertNull(PlanSheets.dayNumber("00"))
    }

    private val f = Format(WebTexts("en") { if (it == "en") """{"trainNo":"Train {n}","fromOrigin":"from {origin}"}""" else null }, "Europe/Madrid")

    @Test
    fun aDatesBoardByTimetable() {
        // 08:15 and 08:40 in Madrid on 12 Dec 2026.
        val board = """[{"trip_id":"a","route":"C5","number":"25001","other_end":"Fuenlabrada","terminates":false,"sched":1797059700,"delay":null},
            {"trip_id":"b","route":"C5","number":"25003","other_end":"Atocha","terminates":true,"sched":1797061200,"delay":null}]"""
        val dep = PlanSheets.departures(f, board)
        assertEquals(1, dep.size)
        assertEquals("08:15", dep[0].time)
        assertEquals("Fuenlabrada", dep[0].dest)
        assertEquals("Train 25001", dep[0].sub)
        assertEquals(PLANNED_INDEX, dep[0].index)
        assertEquals("", dep[0].pill.text)
        val arr = PlanSheets.arrivals(f, board)
        assertEquals("from Atocha", arr[1].dest)
        assertNull(arr[1].index)
        assertEquals(listOf("C5" to null), PlanSheets.routes(board))
        assertTrue(PlanSheets.departures(f, "null").isEmpty())
    }

    @Test
    fun aTrainOnADate() {
        val json = """[{"trip_id":"t","route":"AVE","number":"3045","stops":[
            {"id":"60000","name":"Madrid-Puerta de Atocha","arr":1797059700,"dep":1797060000},
            {"id":"71801","name":"Barcelona-Sants","arr":1797069000,"dep":1797069000}]}]"""
        val runs = PlanSheets.trainDay(f, json)
        assertEquals(1, runs.size)
        assertEquals("AVE 3045", runs[0].title)
        assertEquals("Madrid-Puerta de Atocha → Barcelona-Sants", runs[0].sub)
        // The first stop's departure, then arrivals.
        assertEquals(listOf("08:20", "10:50"), runs[0].stops.map { it.time })
        assertEquals(1797060000L, runs[0].stops[0].dep)
        assertTrue(PlanSheets.trainDay(f, "[]").isEmpty())
    }
}
