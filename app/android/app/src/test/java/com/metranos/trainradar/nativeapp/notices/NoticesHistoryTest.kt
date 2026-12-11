package com.metranos.trainradar.nativeapp.notices

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class NoticesHistoryTest {
    private val day = LocalDate.parse("2026-12-10")
    private val ui = NoticesHistoryUi(day, LocalDate.parse("2026-11-12"), LocalDate.parse("2026-12-11"))

    @Test
    fun whereTheRecordersFilesAre() {
        assertEquals("https://live.example/", NoticesHistory.root("https://live.example/rt/"))
        assertEquals("https://live.example/", NoticesHistory.root("https://live.example/rt"))
        assertEquals("", NoticesHistory.root(""))
        assertEquals("", NoticesHistory.root("rt/")) // the test build's bundled feeds: no history
        assertEquals("https://live.example/notices/first.json", NoticesHistory.firstUrl("https://live.example/"))
        assertEquals("https://live.example/notices/2026-12-10.json", NoticesHistory.dayUrl("https://live.example/", day))
        assertEquals(LocalDate.parse("2026-11-12"), NoticesHistory.firstDay("""{"day":"2026-11-12"}"""))
        assertNull(NoticesHistory.firstDay("""{"day":"soon"}"""))
        assertNull(NoticesHistory.firstDay(null))
    }

    @Test
    fun aDaysFileIsTheEnginesNotices() {
        val text = """{"v":1,"day":"2026-12-10","notices":[
            {"id":"INFO_1","kind":"accessibility","text":"ASCENSOR: fuera de servicio.","tags":[],"lines":[],"nucleos":["10"],
             "stops":[{"id":"35009","name":"Zarzaquemada","lat":40.34085,"lon":-3.74826}],"from":1796925300,"until":null,"seen":[1796925785,1796938029]},
            {"id":"AVISO_2","kind":"disruption","text":"Línea C-4: no presta servicio.","tags":[],"lines":["C4"],"nucleos":[],"stops":[],"from":null,"until":null}]}"""
        val done = NoticesHistory.loaded(ui, Fetched.Text(text))
        assertEquals(NoticesHistoryUi.State.OK, done.state)
        assertEquals(listOf("INFO_1", "AVISO_2"), done.notices.map { it.id })
        assertEquals("Zarzaquemada", done.notices[0].stops.single().name)
        assertEquals(1796925300L, done.notices[0].from)
        assertEquals(listOf("C4"), done.notices[1].lines)
    }

    @Test
    fun aDayWithoutAFileHasNoNoticesAndAFailureSaysSo() {
        val none = NoticesHistory.loaded(ui, Fetched.Missing)
        assertEquals(NoticesHistoryUi.State.OK, none.state)
        assertTrue(none.notices.isEmpty())
        assertEquals(NoticesHistoryUi.State.ERROR, NoticesHistory.loaded(ui, Fetched.Failed).state)
        assertTrue(NoticesHistory.loaded(ui, Fetched.Text("not json")).notices.isEmpty())
    }

    @Test
    fun anotherDayStaysBetweenTheFirstDayAndToday() {
        assertEquals(LocalDate.parse("2026-12-09"), NoticesHistory.onDay(ui, day.minusDays(1)).day)
        assertEquals(NoticesHistoryUi.State.LOADING, NoticesHistory.onDay(ui, day.minusDays(1)).state)
        assertEquals(ui.max, NoticesHistory.onDay(ui, LocalDate.parse("2027-01-01")).day)
        assertEquals(ui.min, NoticesHistory.onDay(ui, LocalDate.parse("2026-01-01")).day)
    }

    @Test
    fun myFavouriteStationsNotices() {
        fun n(id: String, vararg stops: Pair<String, String>) = Notice(id, "other", "", emptyList(), emptyList(), stops.map { NoticeStop(it.first, it.second, null, null) }, null, null)
        val list = listOf(n("a", "18000" to "Madrid-Atocha Cercanías"), n("b", "99" to "MÓSTOLES"), n("c", "35009" to "Zarzaquemada"), n("d"))
        val mine = NoticesMine(setOf("18000"), listOf("Móstoles"))
        // By the station's id, or by its name whatever the capitals and accents.
        assertEquals(listOf("a", "b"), mine.only(list).map { it.id })
        assertTrue(NoticesMine(emptySet(), listOf("")).only(list).isEmpty())
        // A saved commute adds the lines its trains run on.
        val onLine = Notice("e", "other", "", listOf("C4"), emptyList(), emptyList(), null, null)
        assertEquals(listOf("e"), NoticesMine(emptySet(), emptyList(), lines = setOf("C4"), commutes = true).only(list + onLine).map { it.id })
    }
}
