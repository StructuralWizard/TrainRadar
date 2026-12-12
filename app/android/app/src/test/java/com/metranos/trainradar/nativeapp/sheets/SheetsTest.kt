package com.metranos.trainradar.nativeapp.sheets

import com.metranos.trainradar.nativeapp.notices.NoticeShare
import com.metranos.trainradar.nativeapp.plan.PLANNED_INDEX
import com.metranos.trainradar.nativeapp.plan.PlanSheets
import com.metranos.trainradar.nativeapp.search.Station
import com.metranos.trainradar.nativeapp.text.Format
import com.metranos.trainradar.nativeapp.text.WebTexts
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SheetsTest {
    // The texts the tests read, as the web's English has them.
    private val en = """{"onTime":"On time","late":"+{m} min","canceled":"Cancelled","unknown":"—","legendUnknown":"no data",
        "cercanias":"Cercanías {region}","platform":"Platform {p}","gpsAgo":"GPS {age}","ago":"{t} ago","estimatedPos":"estimated · last GPS {age}",
        "nowBetween":"Now: between {a} and {b}","journeyStops":"Route","nextStops":"Next stops","allStops":"Show all ({n})",
        "ahead":"Train ahead","behind":"Train behind","delay":"Delay","sourceRenfe":"from Renfe","shareTrain":"{train} live on TrainRadar",
        "trainNo":"Train {n}","leavesAt":"leaves {time}","arrivesAt":"arrives {time}","fromOrigin":"from {origin}","shareStation":"{station}: next departures on TrainRadar",
        "awayDistance":"{d} away","now":"now","inMin":"in {m} min","srcPosCer":"Positions: Renfe.","srcDelayRenfe":"Delays: Renfe.","srcTimetable":"Timetable: Renfe.",
        "linkRenfe":"Renfe live","stoppedLikely":"Probably stopped between {a} and {b} for {t}"}"""
    private val f = Format(WebTexts("en") { if (it == "en") en else null }, "Europe/Madrid")

    // 2026-12-09 12:00 UTC, 13:00 in Madrid.
    private val now = 1_796_817_600L

    private fun stops(vararg s: Pair<String, Long>) = s.map { TripStop(it.first, 40.0, -3.0, it.second) }

    @Test
    fun upcomingStopsFromTheNextStopByName() {
        val st = stops("A" to now - 600, "B" to now + 120, "C" to now + 600, "B" to now + 3600)
        val up = Sheets.upcomingStops(st, "B", 120, now)
        assertEquals(listOf("B", "C", "B"), up.map { it.name })
        assertEquals(now, up[0].sched)
        assertEquals(now + 120, up[0].expected)
        // No next stop: the first not yet reached.
        assertEquals("C", Sheets.upcomingStops(st, null, 0, now + 300)[0].name)
        assertTrue(Sheets.upcomingStops(st, null, 0, now + 9999).isEmpty())
        assertTrue(Sheets.upcomingStops(emptyList(), "B", 0, now).isEmpty())
    }

    /** Toei's, Transport for NSW's or the Underground's trains are never credited to Renfe or Network Rail. */
    @Test
    fun anOperatorNotListedIsCreditedByItsOwnName() {
        val texts = """{"srcGpsPos":"Position: GPS published by {by}.","srcPlacedPos":"Position: estimated.","srcUkPos":"Position: Network Rail.",
            "srcPosCer":"Position: Renfe.","srcUkDelay":"Delay: Network Rail.","srcUkTimetable":"Timetable: Network Rail.","delay":"Delay","sourceBy":"from {by}",
            "srcDelayEstimated":"Delay: estimated by TrainRadar.","linkNationalRail":"National Rail","linkRenfe":"Renfe live"}"""
        val g = Format(WebTexts("en") { if (it == "en") texts else null }, "Europe/Madrid")
        fun note(op: String, feed: String, by: String) = Sheets.sourceNote(g, JSONObject().put("operator", op).put("feed", feed).put("delay_source", by))
        assertEquals("Position: GPS published by Toei. Delay: from Toei." to null, note("Toei", "vp_cer", "renfe"))
        assertEquals("Position: GPS published by Transport for NSW. Delay: estimated by TrainRadar." to null, note("TfNSW", "vp_cer", "position"))
        assertEquals("Position: estimated. Delay: from TfL." to null, note("TfL", "timetable", "renfe"))
        assertTrue(note("National Rail", "timetable", "renfe").first.contains("Network Rail"))
        assertTrue(note("Renfe", "vp_cer", "renfe").first.contains("Renfe"))
    }

    /** Lisbon's metro and most of Sweden's trains have no number: no "Train" with nothing after it. */
    @Test
    fun aTrainWithNoNumberShowsNone() {
        assertEquals("Train 2C65", Sheets.trainNo(f.tx, "2C65"))
        assertEquals("", Sheets.trainNo(f.tx, ""))
        val row = """[{"index":1,"trip_id":"t","number":"","route":"Az","destination":"Reboleira","eta":${now + 120},"distance_m":630,"delay":null}]"""
        val s = Sheets.station(f, "1", "Baixa", 38.7, -9.1, "[]", row, now * 1000, null, null, null)
        assertEquals("in 2 min · 630 m", s.arriving.single().sub)
        // Its link is the site's, not "?train=" with nothing after it.
        assertEquals("https://mytrainradar.com/", NoticeShare.url("https://mytrainradar.com/", ""))
        assertEquals("https://mytrainradar.com/?train=2C65", NoticeShare.url("https://mytrainradar.com/", "2C65"))
        val sheet = Sheets.train(f, """{"number":"","route":"Az","delay":null,"feed":"timetable"}""", null, now * 1000, null, "https://mytrainradar.com/")!!
        assertEquals("https://mytrainradar.com/", sheet.share.url)
        // On a chosen date its row opens nothing: a train's day is looked up by its number.
        fun planned(n: String) = PlanSheets.departures(f, """[{"trip_id":"t","number":"$n","route":"Az","other_end":"Reboleira","sched":$now}]""").single().index
        assertEquals(null, planned(""))
        assertEquals(PLANNED_INDEX, planned("2C65"))
    }

    /** "Cercanías" is Spain's own word: no "Cercanías Great Britain". */
    @Test
    fun onlySpainsNetworksAreCercanias() {
        assertEquals("Cercanías Madrid", Sheets.network(f.tx, "es", "Madrid"))
        assertEquals("Great Britain", Sheets.network(f.tx, "uk", "Great Britain"))
    }

    @Test
    fun longDistanceTrainsStayOnABoardFullOfCercanias() {
        val rows = (0 until 30).map { JSONObject().put("n", "C$it").put("region", "madrid").put("sched", it * 60) } +
            listOf(JSONObject().put("n", "OUIGO 6102").put("region", "ouigo").put("sched", 3000), JSONObject().put("n", "AVE 3100").put("region", "ld").put("sched", 5000))
        val out = Sheets.keepLongDistance(rows, 12)
        assertEquals(14, out.size)
        assertEquals(listOf("OUIGO 6102", "AVE 3100"), out.drop(12).map { it.getString("n") })
        assertEquals(5, Sheets.keepLongDistance(rows.take(5), 12).size)
        assertEquals(13, Sheets.keepLongDistance(rows, 12, 1).size)
    }

    private val train = """{"index":4,"trip_id":"t1","number":"21345","line":"C5","route":"C5","feed":"vp_cer","platform":"2",
        "delay":420,"delay_source":"renfe","fix_age":20,"position":"gps","canceled":false,"region":"10","origin":"Móstoles","destination":"Humanes",
        "next_stop":"Atocha","speed_kmh":62,"speed_measured":true,"operator":"Renfe","timetable_only":false,"incidents":0,
        "stopped":null,"ahead":{"trip_id":"t0","title":"C5 21343","i":2,"distance_m":3200,"time_secs":240,"estimated":false},"behind":null}"""

    private fun trip(n: Int) = JSONObject().put(
        "stops",
        org.json.JSONArray((0 until n).map { i -> JSONObject().put("name", if (i == 3) "Atocha" else "S$i").put("lat", 40.4).put("lon", -3.7).put("time", now - 900 + i * 300 + 420) }),
    ).toString()

    @Test
    fun theTrainSheetAsTheWebShowsIt() {
        val s = Sheets.train(f, train, trip(10), now * 1000, Sheets.network(f.tx, "es", "Madrid"), "https://mytrainradar.com/") { if (it == "C5") "#FFCC00" else null }!!
        assertEquals("21345", s.title)
        assertEquals("C5", s.route)
        assertEquals("#ffcc00", s.routeColor)
        assertEquals(Pill("+7", 1), s.pill)
        assertEquals("Cercanías Madrid · Platform 2 · GPS 20 s ago", s.meta)
        // The last stop passed, "now between", the next and four more.
        assertEquals(listOf(StopKind.PASSED, StopKind.NOW, StopKind.NEXT, StopKind.LATER, StopKind.LATER, StopKind.LATER, StopKind.LATER), s.stops.map { it.kind })
        assertEquals("Now: between S2 and Atocha · 62 km/h", s.stops[1].name)
        assertEquals(7, s.stops[2].late)
        assertEquals("Route", s.stopsTitle)
        assertEquals("Show all (10)", s.showAll)
        assertEquals(listOf(Gap("Train ahead", "C5 21343 · 4 min", 2)), s.gaps)
        assertEquals(InfoRow("Delay", "+7 min (from Renfe)"), s.details.first { it.label == "Delay" })
        assertEquals("Positions: Renfe. Delays: Renfe. Timetable: Renfe.", s.sources)
        assertEquals("https://tiempo-real.renfe.com/", s.sourceLink?.second)
        assertEquals(Share("C5 21345", "C5 21345 live on TrainRadar", "https://mytrainradar.com/?train=21345"), s.share)
        // Every stop.
        val all = Sheets.train(f, train, trip(10), now * 1000, Sheets.network(f.tx, "es", "Madrid"), null, all = true)!!
        assertEquals(10 + 1, all.stops.size)
        assertNull(all.showAll)
        assertNull(all.share.url)
        assertNull(Sheets.train(f, "null", null, now * 1000, null, null))
    }

    @Test
    fun aCancelledOrUnmatchedTrain() {
        val s = Sheets.train(f, """{"number":"1","line":"R1","delay":null,"canceled":true,"feed":"vp_ld","fix_age":300,"position":"interpolated"}""", null, now * 1000, null, null)!!
        assertEquals(Pill("Cancelled", 2), s.pill)
        assertTrue("Cancelled" in s.alerts)
        assertNull(s.stopsTitle)
        assertTrue(s.stops.isEmpty())
        assertEquals("estimated · last GPS 5 min ago", s.meta)
    }

    @Test
    fun theStationBoard() {
        val board = """[{"trip_id":"a","route":"C5","number":"21345","other_end":"Humanes","terminates":false,"sched":$now,"delay":180,"expected":${now + 180},"canceled":false,"live":true,"region":"10"},
            {"trip_id":"b","route":"AVE","number":"3100","other_end":"Sevilla","terminates":true,"sched":${now + 600},"delay":null,"expected":${now + 600},"canceled":false,"live":false,"region":"ld"},
            {"trip_id":"c","route":"C1","number":"1","other_end":"Príncipe Pío","terminates":false,"sched":${now + 60},"delay":0,"expected":${now + 60},"canceled":true,"live":true,"region":"10"}]"""
        val approaching = """[{"index":4,"trip_id":"t1","number":"21345","route":"C5","destination":"Humanes","delay":420,"eta":${now + 240},"distance_m":3200}]"""
        val s = Sheets.station(f, "60000", "Atocha", 40.4, -3.69, board, approaching, now * 1000, Sheets.network(f.tx, "es", "Madrid"), 1500.0, "https://mytrainradar.com/")
        assertEquals("Cercanías Madrid · 1.5 km away", s.meta)
        assertEquals(listOf("C5", "AVE", "C1"), s.routes.map { it.first })
        val d = s.departures
        assertEquals("13:00", d[0].time)
        assertEquals("Humanes", d[0].dest)
        assertEquals("Train 21345 · leaves 13:03", d[0].sub)
        assertEquals(Pill("+3", 0), d[0].pill)
        assertEquals("from Sevilla", d[1].dest)
        assertEquals(Pill("no data", 3), d[1].pill)
        assertEquals(Pill("Cancelled", 2), d[2].pill)
        assertEquals("Train 1", d[2].sub)
        val a = s.arriving.single()
        assertEquals(4, a.index)
        assertEquals("Train 21345 · in 4 min · 3.2 km", a.sub)
        assertEquals("https://mytrainradar.com/?station=60000", s.share.url)
    }

    @Test
    fun aStopsStationByNameElseTheNearest() {
        val st = listOf(Station("1", "Atocha", 40.4065, -3.6895), Station("2", "Sol", 40.4169, -3.7033))
        assertEquals("1", Sheets.stationForStop("Atocha", 40.41, -3.69, st)?.id)
        assertEquals("2", Sheets.stationForStop("Puerta del Sol", 40.417, -3.703, st)?.id)
        assertNull(Sheets.stationForStop("Lejos", 41.0, -3.0, st))
        assertNull(Sheets.stationForStop("Atocha", Double.NaN, -3.69, st))
    }

    @Test
    fun coloursAndTheirText() {
        assertEquals("#ff00aa", Sheets.cleanColor("FF00AA"))
        assertNull(Sheets.cleanColor("red"))
        assertEquals("#111827", Sheets.textOn("#ffcc00"))
        assertEquals("#ffffff", Sheets.textOn("#004a9f"))
        val lines = """{"type":"FeatureCollection","features":[{"properties":{"line":"C5","color":"#FFCC00"}},{"properties":{"line":"C5","color":"#000000"}},{"properties":{"line":"X","color":""}}]}"""
        assertEquals(mapOf("C5" to "#ffcc00"), Sheets.lineColors(lines))
    }
}
