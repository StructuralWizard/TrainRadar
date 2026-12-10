package com.metranos.trainradar.nativeapp.notices

import com.metranos.trainradar.nativeapp.sheets.Sheets
import com.metranos.trainradar.nativeapp.sheets.TripStop
import com.metranos.trainradar.nativeapp.text.Format
import com.metranos.trainradar.nativeapp.text.WebTexts
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Step N4's notices: the engine's JSON, the read ones, the panel's lines, the shared message (notice.test.mjs). */
class NoticesTest {
    private val es = """{"onTime":"A su hora","late":"+{m} min","canceled":"Cancelado","nowBetween":"Ahora: entre {a} y {b}",
        "noticeStopped":"Está parado","noticeNext":"Próxima parada: {stop}","noticeOfficial":"Dato oficial: {status}",
        "noticeVia":"Aviso de un viajero, compartido desde TrainRadar","incidentsTitle":"Avisos de Renfe",
        "incidentsAge":"Actualizados por Renfe el {date} ({ago}).","incidentsStale":"Renfe no actualiza estos avisos desde el {date} ({ago}): algunos pueden haber terminado ya.",
        "incidentsTitleOp":"Avisos de {op}","incidentsAgeOp":"Actualizados por {op} el {date} ({ago}).","ago":"hace {t}","countryEs":"España"}"""
    private val en = """{"onTime":"On time","late":"+{m} min","canceled":"Cancelled","nowBetween":"Now: between {a} and {b}",
        "noticeLate":"Running late","noticeNoShow":"Hasn't turned up","noticeNext":"Next stop: {stop}","noticeOfficial":"Official: {status}",
        "noticeVia":"A traveller's heads-up, shared from TrainRadar","countryFr":"France"}"""
    private fun texts(lang: String) = WebTexts(lang) { mapOf("es" to es, "en" to en)[it] }
    private val fEs = Format(texts("es"), "Europe/Madrid")

    private val incidents = """[
      {"id":"a1","kind":"works","text":"<b>Obras</b> en Atocha","tags":[],"lines":["C3","C4"],"nucleos":["10"],
       "stops":[{"id":"18000","name":"Madrid-Atocha","lat":40.4,"lon":-3.69},{"id":"x","name":"Sin sitio","lat":null,"lon":null}],"from":1796800000,"until":null},
      {"id":7,"kind":"disruption","text":"Retrasos","lines":[],"nucleos":[],"stops":[]},
      {"kind":"strike","text":"Huelga sin id","lines":[],"nucleos":[],"stops":[],"from":null,"until":1797000000}
    ]"""

    @Test
    fun parsesTheEnginesNotices() {
        val list = Notices.parse(incidents)
        assertEquals(3, list.size)
        val a = list[0]
        assertEquals("a1", a.id)
        assertEquals("works", a.kind)
        // Feed text stays text: nothing is interpreted.
        assertEquals("<b>Obras</b> en Atocha", a.text)
        assertEquals(listOf("C3", "C4"), a.lines)
        assertEquals(listOf("10"), a.nucleos)
        assertEquals(NoticeStop("18000", "Madrid-Atocha", 40.4, -3.69), a.stops[0])
        assertNull(a.stops[1].lat)
        assertEquals(1_796_800_000L, a.from)
        assertNull(a.until)
        // A numeric id reads as JavaScript's String(id).
        assertEquals("7", list[1].id)
        assertNull(list[2].id)
        assertEquals(1_797_000_000L, list[2].until)
        assertEquals(listOf("a1", "7"), Notices.ids(list))
        assertTrue(Notices.parse("not json").isEmpty())
        assertTrue(Notices.parse("[]").isEmpty())
    }

    @Test
    fun countsTheUnreadAsTheWebDoes() {
        val ids = listOf("a1", "7", "9")
        // Nothing read yet: every notice counts, and none is marked "New".
        assertEquals(3, NoticesSeen.NONE.unread(ids))
        assertNull(NoticesSeen.NONE.isNew())
        // The WebView's stored list, numbers or strings.
        val seen = NoticesSeen.parse("""["a1",7]""")
        assertEquals(1, seen.unread(ids))
        val isNew = seen.isNew()!!
        assertTrue(isNew("9"))
        assertFalse(isNew("7"))
        assertFalse(isNew(null))
        // "Mark all as read": just the ids shown now.
        val all = NoticesSeen.markAll(ids)
        assertEquals(0, all.unread(ids))
        assertEquals(setOf("a1", "7", "9"), NoticesSeen.parse(all.toJson()).ids)
        assertEquals(1, all.unread(ids + "new"))
        // Anything else stored: nothing read.
        assertEquals(NoticesSeen.NONE.ids, NoticesSeen.parse("{oops").ids)
        assertEquals(NoticesSeen.NONE.ids, NoticesSeen.parse(null).ids)
        assertEquals("trainradar.noticesSeen.es", NoticesSeen.key("es"))
    }

    @Test
    fun theBadgeAndTheReadOrder() {
        assertEquals("", Notices.badge(0))
        assertEquals("7", Notices.badge(7))
        assertEquals("99", Notices.badge(99))
        assertEquals("99+", Notices.badge(100))
        val list = listOf("a", "b", "c", "d")
        // Without any read: as they came, no heading.
        assertEquals(ReadOrder(list, -1), Notices.readOrder(list, null))
        // New first, then the read ones after a heading.
        assertEquals(ReadOrder(listOf("b", "d", "a", "c"), 2), Notices.readOrder(list) { it == "b" || it == "d" })
        // All new: no heading.
        assertEquals(-1, Notices.readOrder(list) { true }.sep)
        assertEquals(0, Notices.readOrder(list) { false }.sep)
    }

    @Test
    fun theAgeLineAndTheTitle() {
        val now = 1_796_817_600_000L
        val day = { _: Long -> "9 dic" }
        val (fresh, stale) = Notices.ageLine(fEs, "Renfe", now - 3_600_000, now, day)!!
        assertEquals("Actualizados por Renfe el 9 dic (hace 1 h).", fresh)
        assertFalse(stale)
        val old = Notices.ageLine(fEs, "Renfe", now - 3 * 86_400_000L, now, day)!!
        assertTrue(old.first.startsWith("Renfe no actualiza"))
        assertTrue(old.second)
        assertEquals("Actualizados por SNCF el 9 dic (hace 1 h).", Notices.ageLine(fEs, "SNCF", now - 3_600_000, now, day)!!.first)
        assertNull(Notices.ageLine(fEs, "Renfe", null, now, day))
        assertEquals("Avisos de Renfe", Notices.title(fEs.tx, "Renfe"))
        assertEquals("Avisos de SNCF", Notices.title(fEs.tx, Notices.operator("fr")))
        assertEquals("Renfe", Notices.operator("zz"))
        assertEquals("España", Notices.countryName(fEs.tx, "es"))
        assertEquals("ZZ", Notices.countryName(fEs.tx, "zz"))
    }

    @Test
    fun renfesLastModified() {
        assertEquals(1_796_817_600_000L, Notices.lastModifiedMs("Wed, 9 Dec 2026 12:00:00 GMT"))
        assertEquals(1_796_817_600_000L, Notices.lastModifiedMs("1796817600000"))
        assertNull(Notices.lastModifiedMs("yesterday"))
        assertNull(Notices.lastModifiedMs(null))
    }

    @Test
    fun theUksNoticesFile() {
        val doc = Notices.parseUk(
            """{"incidents":[{"id":"K1","planned":false,"summary":"Disruption at Leeds","text":"Lines blocked","routes":"Leeds – York",
               "url":"https://www.nationalrail.co.uk/service-disruptions/leeds/","operators":[{"code":"NT","name":"Northern"},{"code":"TP"}],"from":1796800000},
               {"id":"K2","planned":true,"summary":"Works","url":"https://evil.example/x","operators":[]}],
               "upcoming":[{"id":"U1","planned":true,"summary":"Later works","from":1797800000}],
               "notice":"Accuracy not guaranteed.","source":"National Rail"}""",
        )!!
        assertEquals(2, doc.incidents.size)
        val k1 = doc.incidents[0]
        assertEquals("Disruption at Leeds", k1.summary)
        assertEquals(listOf(UkOperator("NT", "Northern"), UkOperator("TP", "TP")), k1.operators)
        assertEquals("https://www.nationalrail.co.uk/service-disruptions/leeds/", k1.url)
        // Only National Rail's own pages are linked.
        assertNull(doc.incidents[1].url)
        assertTrue(doc.incidents[1].planned)
        assertEquals("Later works", doc.upcoming.single().summary)
        assertEquals("National Rail", doc.source)
        assertEquals(listOf("K1", "K2"), Notices.ukIds(doc))
        assertTrue(Notices.ukIds(null).isEmpty())
        assertNull(Notices.parseUk("nope"))
    }

    @Test
    fun stoppedTrainsAndTheirClusters() {
        val json = """[
          {"trip_id":"t1","number":"23","route":"C3","delay":300.4,"stopped":{"after":"Getafe","before":"Parla","since":1000,"confirmed":true}},
          {"trip_id":"t2","number":"24","route":"C3","delay":null,"stopped":{"after":"Getafe","before":"Parla","since":1100,"confirmed":false}},
          {"trip_id":"t3","number":"25","line":"R2","stopped":{"after":"A","before":"B","since":1200,"confirmed":true}},
          {"trip_id":"t4","number":"26"}
        ]"""
        val list = Notices.parseStopped(json, Sheets::trainTitle)
        assertEquals(3, list.size)
        assertEquals("C3 23", list[0].title)
        assertEquals(300, list[0].delay)
        assertNull(list[1].delay)
        assertFalse(list[1].confirmed)
        assertEquals("R2 25", list[2].title)
        assertEquals(listOf(Triple(2, "Getafe", "Parla")), Notices.clusters(list))
    }

    @Test
    fun theSharedNoticeAsNoticeJsWritesIt() {
        val stops = listOf(TripStop("Madrid-Atocha", 40.4, -3.69, 1000), TripStop("Getafe", 40.3, -3.7, 2000), TripStop("Parla", 40.2, -3.76, 3000))
        val info = JSONObject("""{"number":"C3 12345","destination":"Aranjuez","next_stop":"Getafe","delay":720}""")
        assertEquals(
            "⚠️ C3 12345 → Aranjuez: Está parado · Ahora: entre Madrid-Atocha y Getafe · Dato oficial: +12 min\nAviso de un viajero, compartido desde TrainRadar",
            NoticeShare.text(texts("es"), "stopped", info, "C3 12345", stops, 1500),
        )
        val onTime = JSONObject("""{"number":"C3 12345","destination":"Aranjuez","next_stop":"Getafe","delay":0}""")
        assertTrue(NoticeShare.text(texts("en"), "late", onTime, "C3 12345", stops, 1500).contains("Running late · Now: between Madrid-Atocha and Getafe · Official: On time\n"))
        // Timetable only: no official part; cancelled says so.
        assertEquals(
            "⚠️ 1: Hasn't turned up\nA traveller's heads-up, shared from TrainRadar",
            NoticeShare.text(texts("en"), "noshow", JSONObject("""{"number":"1","timetable_only":true,"delay":null}"""), null, emptyList(), 0),
        )
        assertTrue(NoticeShare.text(texts("en"), "noshow", JSONObject("""{"number":"1","canceled":true}"""), null, emptyList(), 0).contains("Official: Cancelled"))
        // The first stop is next: "Next stop".
        assertTrue(NoticeShare.text(texts("en"), "late", JSONObject("""{"number":"1","next_stop":"Madrid-Atocha"}"""), null, stops, 900).contains("Next stop: Madrid-Atocha"))
        assertEquals(listOf("late", "stopped", "noshow", "crowded", "incident"), NoticeShare.KINDS)
        assertEquals("https://mytrainradar.com/?train=C3%2012345", NoticeShare.url("https://mytrainradar.com/", "C3 12345"))
        assertNull(NoticeShare.url(null, "1"))
    }
}
