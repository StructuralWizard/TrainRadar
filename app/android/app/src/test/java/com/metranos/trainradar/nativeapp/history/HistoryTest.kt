package com.metranos.trainradar.nativeapp.history

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryTest {
    @Test
    fun daysOfOneProductBecomeTheChart() {
        val days = JSONArray(
            """[{"date":"2026-12-02","product":"CERCANIAS","trips":10,"on_time":8,"late_5":2,"late_15":1,"cancelled":0},
               {"date":"2026-12-01","product":"CERCANIAS","trips":4,"on_time":1,"late_5":2,"late_15":0,"cancelled":1},
               {"date":"2026-12-01","product":"MD","trips":9,"on_time":9,"late_5":0,"late_15":0,"cancelled":0},
               {"date":"2026-11-30","product":"CERCANIAS","trips":3,"on_time":0,"late_5":0,"late_15":0,"cancelled":3}]""",
        )
        assertEquals(listOf(DayPoint("2026-12-01", 33, 4), DayPoint("2026-12-02", 80, 10)), History.dailySeries(days, "CERCANIAS"))
        // A station's rows have no product and count calls.
        val station = JSONArray("""[{"date":"2026-12-01","calls":7,"on_time":5,"late_5":1}]""")
        assertEquals(listOf(DayPoint("2026-12-01", 83, 7)), History.dailySeries(station, "AVE"))
        assertEquals(57, History.average(History.dailySeries(days, "CERCANIAS")))
    }

    @Test
    fun aLinesWeekInFigures() {
        val days = JSONArray(
            """[{"date":"2026-12-02","product":"CERCANIAS","trips":10,"on_time":8,"late_5":2,"late_15":1,"cancelled":1,"median_delay":2},
               {"date":"2026-12-01","product":"CERCANIAS","trips":4,"on_time":1,"late_5":3,"late_15":0,"cancelled":0,"median_delay":9},
               {"date":"2026-12-01","product":"MD","trips":9,"on_time":9,"late_5":0,"late_15":0,"cancelled":0}]""",
        )
        assertEquals(History.Summary(trips = 14, onTimePct = 64, late5Pct = 36, cancelled = 1, medianMin = 4, days = 2), History.summarize(days, "CERCANIAS"))
        // Too few runs to say anything.
        assertEquals(null, History.summarize(JSONArray("""[{"date":"2026-12-01","product":"MD","trips":4,"on_time":4,"late_5":0}]"""), "MD"))
        assertEquals(null, History.summarize(null, null))
    }

    @Test
    fun aTrainsRuns() {
        val runs = History.runs(
            JSONArray(
                """[{"date":"2026-12-01","arr_delay_min":4,"last_delay_min":9,"cancelled":false,"line":"10-C3","product":"CERCANIAS"},
                   {"date":"2026-12-02","arr_delay_min":null,"last_delay_min":2},
                   {"date":"2026-12-03","cancelled":true}]""",
            ),
        )
        assertEquals(listOf(4, 2, null), runs.map { it.delayMin })
        assertEquals(listOf(false, false, true), runs.map { it.cancelled })
        assertEquals("10-C3", runs[0].line)
        assertEquals("03/12/2026", History.runDay(runs[2].date))
    }

    @Test
    fun rangesLinksAndTheStartOfTheHistory() {
        assertEquals(listOf(false, true, true, true), History.ranges(false).map { it.locked })
        assertTrue(History.ranges(true).none { it.locked })
        assertEquals(History.RENFE_PUNCTUALITY, History.renfeOfficialUrl(null))
        assertTrue(History.renfeOfficialUrl("CERCANIAS").endsWith("/cercanias"))
        assertTrue(History.renfeOfficialUrl("AVE").endsWith("/ave-larga-distancia"))
        assertTrue(History.renfeOfficialUrl("MD").endsWith("/media-distancia"))
        val now = java.time.Instant.parse("2026-12-11T08:00:00Z").toEpochMilli()
        assertFalse(History.rangeBefore("2026-11-04", 7, now))
        assertFalse(History.rangeBefore("2026-11-04", 30, now)) // from 11 November
        assertTrue(History.rangeBefore("2026-11-04", 90, now))
        assertFalse(History.rangeBefore(null, 365, now))
        assertEquals("https://api.example/v1/history/line/10-C3?days=7", History.url("https://api.example/", "line", "10-C3", 7))
        assertEquals("https://api.example/v1/history/station/a%20b%2Fc?days=30", History.url("https://api.example/", "station", "a b/c", 30))
    }

    @Test
    fun aTrainAsksForItsRunsThenItsLine() {
        val asked = ArrayList<String>()
        val m = HistoryModel("https://api.example/") { url ->
            asked += url.removePrefix("https://api.example/v1/history/")
            when {
                "/train/" in url -> """{"runs":[{"date":"2026-12-01","arr_delay_min":3,"line":"10-C3","product":"CERCANIAS"}]}"""
                "/line/" in url -> """{"days":[{"date":"2026-12-01","product":"CERCANIAS","trips":6,"on_time":3,"late_5":3}]}"""
                else -> throw java.io.IOException("HTTP 500")
            }
        }
        // Found by number: the line comes from its last run.
        val ui = m.load(HistoryView(false, "28007", "Train 28007"))
        assertEquals(HistoryState.OK, ui.state)
        assertEquals(listOf(DayPoint("2026-12-01", 50, 6)), ui.series)
        assertEquals(1, ui.runs.size)
        assertEquals("CERCANIAS", ui.view.product)
        m.load(HistoryView(false, "28007", "Train 28007"))
        assertEquals(listOf("train/28007?days=7", "line/10-C3?days=7"), asked) // the second time from memory
        assertEquals(HistoryState.ERROR, m.load(HistoryView(true, "60000", "Station")).state)
    }
}
