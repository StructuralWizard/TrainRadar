package com.metranos.trainradar.nativeapp.notices

import com.metranos.trainradar.nativeapp.text.Format
import com.metranos.trainradar.nativeapp.text.WebTexts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The delays-now list's order and filter (onscreen.test.mjs), and the notices model on a fake engine. */
@OptIn(ExperimentalCoroutinesApi::class)
class DelaysAndModelTest {
    private val en = """{"late":"+{m} min","onTime":"On time","noticeShare":"Share a notice","noticeStopped":"Stopped",
        "noticeVia":"A traveller's heads-up, shared from TrainRadar","noticeOfficial":"Official: {status}"}"""
    private val f = Format(WebTexts("en") { if (it == "en") en else null }, "Europe/Madrid")

    private fun row(n: String, delay: Int, lon: Double, lat: Double) =
        """{"trip_id":"t$n","number":"$n","route":"C$n","destination":"D$n","next_stop":"S$n","next_arrival":1796817600,"delay":$delay,"lat":$lat,"lon":$lon}"""

    private val delayed = "[" + listOf(
        row("1", 1800, -3.7, 40.4), // Madrid, 30 min
        row("2", 600, 2.17, 41.38), // Barcelona, 10 min
        row("3", 900, -3.6, 40.5), // Madrid, 15 min
        row("4", 420, 179.5, -16.0), // across the antimeridian
    ).joinToString(",") + "]"

    @Before
    fun main() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun reset() = Dispatchers.resetMain()

    @Test
    fun parsesTheEnginesDelayedTrains() {
        val list = DelaysNow.parse(delayed)
        assertEquals(4, list.size)
        val r = list[0]
        assertEquals("C1", r.route)
        assertEquals("D1", r.destination)
        assertEquals(1800, r.delay)
        assertEquals("S1 · 13:00", DelaysNow.sub(f, r))
        assertEquals("+30 min", DelaysNow.pill(f, r).text)
        // Minor under 15 min, major from 15 (ui.js delayedItem).
        assertEquals(2, DelaysNow.pill(f, r).cls)
        assertEquals(1, DelaysNow.pill(f, list[1]).cls)
        assertEquals(2, DelaysNow.pill(f, list[2]).cls)
        // No line, no number: the trip; a line alone: nothing more.
        val bare = DelaysNow.parse("""[{"trip_id":"X9","number":"","delay":300,"lat":0,"lon":0},{"trip_id":"Y","number":"","line":"R1","delay":300,"lat":0,"lon":0}]""")
        assertEquals("X9", bare[0].label)
        assertEquals("", bare[1].label)
        assertEquals("R1", bare[1].route)
        assertEquals("", DelaysNow.sub(f, bare[0]))
        // A train without a delay isn't one of the list's.
        assertTrue(DelaysNow.parse("""[{"trip_id":"Z","delay":null}]""").isEmpty())
    }

    @Test
    fun theViewsTrainsWorstFirst() {
        val list = DelaysNow.parse(delayed)
        val madrid = doubleArrayOf(-4.0, 40.0, -3.0, 41.0)
        assertEquals(listOf("1", "3"), DelaysNow.inView(list, madrid).map { it.number })
        // No view (no map): the whole country, worst first.
        assertEquals(listOf("1", "3", "2", "4"), DelaysNow.inView(list.shuffled(), null).map { it.number })
        // A view across the antimeridian (west > east).
        assertEquals(listOf("4"), DelaysNow.inView(list, doubleArrayOf(170.0, -20.0, -170.0, -10.0)).map { it.number })
        assertEquals(1, DelaysNow.inView(list, null, max = 1).size)
        assertFalse(DelaysNow.inBounds(Double.NaN, 40.0, madrid))
        // The first 8, then "Show all".
        val many = (1..12).map { list[0].copy(number = "$it") }
        assertEquals(8, DelaysNow.shown(many, all = false).size)
        assertEquals(12, DelaysNow.shown(many, all = true).size)
    }

    private class FakeData(var incidents: String? = null, var delayed: String? = null) : NoticesData {
        override suspend fun incidents(nowMs: Long) = incidents
        override suspend fun upcoming(nowMs: Long) = "[]"
        override suspend fun stopped(nowMs: Long) = "[]"
        override suspend fun delayed(nowMs: Long, limit: Int) = delayed
        override suspend fun train(tripId: String, number: String, nowMs: Long): Pair<String, String>? =
            if (tripId == "t1") """{"trip_id":"t1","number":"23","route":"C3","delay":0}""" to "null" else null
        override fun modifiedMs(key: String): Long? = if (key == "alerts") 1L else null
    }

    private class MapStore : SeenStore {
        val map = HashMap<String, String>()
        override fun get(key: String) = map[key]
        override fun set(key: String, value: String) {
            map[key] = value
        }
    }

    @Test
    fun theModelCountsMarksAndFollowsTheView() = runTest {
        val data = FakeData(incidents = """[{"id":"a","kind":"works","text":"x"},{"id":"b","kind":"other","text":"y"}]""", delayed = delayed)
        val store = MapStore()
        val m = NoticesModel("es", data, store, null, live = true, fmt = f, site = "https://mytrainradar.com/", clock = { 1_796_817_600_000L })
        // Before the engine: nothing, nothing loaded.
        assertEquals(0, m.unread.value)
        m.refreshNotices()
        assertEquals(2, m.unread.value)
        assertTrue(m.notices.value.loaded)
        assertEquals(1L, m.notices.value.modifiedMs)
        // The WebView app marked one as read: the next read sees it.
        store.map["trainradar.noticesSeen.es"] = """["a"]"""
        m.refreshNotices()
        assertEquals(1, m.unread.value)
        // "Mark all as read": stored where the WebView app reads it.
        assertEquals(1, m.markAllRead())
        assertEquals(0, m.unread.value)
        assertEquals(setOf("a", "b"), NoticesSeen.parse(store.map["trainradar.noticesSeen.es"]).ids)
        // The delays list follows the view while it is open.
        m.setDelaysOpen(true)
        assertEquals(listOf("1", "3", "2", "4"), m.delays.value.rows.map { it.number })
        m.setBounds(doubleArrayOf(-4.0, 40.0, -3.0, 41.0))
        assertEquals(listOf("1", "3"), m.delays.value.rows.map { it.number })
        m.showAllDelays()
        assertTrue(m.delays.value.all)
        m.setDelaysOpen(false)
        assertFalse(m.delays.value.all)
        // The shared notice: its title, the message and the train's link.
        val (title, text) = m.noticeMessage("t1", "23", "stopped")!!
        assertEquals("Share a notice", title)
        assertTrue(text, text.startsWith("⚠️ C3 23: Stopped · Official: On time\n"))
        assertTrue(text.endsWith("\nhttps://mytrainradar.com/?train=23"))
        assertNull(m.noticeMessage("gone", "1", "late"))
    }

    @Test
    fun aTimetableOnlyCountryHasNoNoticesYet() = runTest {
        val m = NoticesModel("de", FakeData(), MapStore(), null, live = false, fmt = f, site = null)
        assertTrue(m.notYet)
        assertEquals("SNCF", NoticesModel("fr", FakeData(), MapStore(), null, live = true, fmt = f, site = null).operator)
        // Spain without live feeds still reads Renfe's notices from the engine.
        assertFalse(NoticesModel("es", FakeData(), MapStore(), null, live = false, fmt = f, site = null).notYet)
    }

    @Test
    fun theUksNoticesComeFromItsFile() = runTest {
        val m = NoticesModel(
            "uk", FakeData(), MapStore(),
            ukFetch = { """{"incidents":[{"id":"K1","summary":"Leeds"},{"id":"K2","summary":"York"}],"upcoming":[],"source":"National Rail"}""" },
            live = true, fmt = f, site = null,
        )
        assertTrue(m.uk)
        assertNull(m.notices.value.uk)
        m.refreshNotices() // the engine's notices aren't the UK's
        assertTrue(m.notices.value.notices.isEmpty())
        m.refreshUk()
        assertEquals(listOf("K1", "K2"), m.notices.value.ids(uk = true))
        assertEquals(2, m.unread.value)
        m.markAllRead()
        assertEquals(0, m.unread.value)
    }
}
