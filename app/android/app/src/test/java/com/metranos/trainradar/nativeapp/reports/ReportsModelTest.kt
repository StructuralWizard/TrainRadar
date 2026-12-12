package com.metranos.trainradar.nativeapp.reports

import com.metranos.trainradar.nativeapp.text.Format
import com.metranos.trainradar.nativeapp.text.WebTexts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Sending a report: consent first, the check on the phone, and only the
 * check's result sent. A fake backend records every POST, so each test can
 * say exactly what left the phone.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReportsModelTest {
    private val en = """{"reportChecking":"Checking where you are…","reportErrLocation":"TrainRadar needs your location to check the report.",
        "reportErrAccuracy":"Your location isn't precise enough.","reportErrWhere":"You don't seem to be on this train.","reportErrSend":"Couldn't send the report ({why}).",
        "reportErrRepeat":"You've already reported this recently.","reportSent":"Thanks: report sent.","reportUndone":"Report withdrawn.","reportDisputed":"Thanks: noted.",
        "reportCount_delay":"{n} travellers report a delay","reportLast":"latest report {age}","ago":"{t} ago","reportResolved_delay":"{n} travellers reported a delay; now on time.",
        "reportTrust":"Confirmed {pct}%."}"""
    private val f = Format(WebTexts("en") { if (it == "en") en else null }, "Europe/London")
    private val dispatcher = StandardTestDispatcher()
    private var now = 1_797_060_000_000L

    @Before
    fun main() = Dispatchers.setMain(dispatcher)

    @After
    fun reset() = Dispatchers.resetMain()

    private class Store(override var consent: Boolean = false, override var token: String? = null) : ReportsStore

    private inner class Io : ReportsIo {
        var doc: JSONObject? = JSONObject("""{"on":true,"trips":{"T123":{"delay":{"n":4,"last":1797059000000}}}}""")
        var fix: ReportFix? = ReportFix(51.5285, -0.1338, 15.0)
        var integrity: String? = "INTEGRITY"
        var answer: String? = null
        var info = """{"lon":-0.1335,"lat":51.5281,"delay":300}"""
        val posts = ArrayList<Pair<String, JSONObject>>()
        val nonces = ArrayList<String>()
        var fixesAsked = 0
        override suspend fun doc() = doc
        override suspend fun stats(): JSONObject? = null
        override suspend fun fix(): ReportFix? {
            fixesAsked++
            return fix
        }
        override suspend fun integrity(nonce: String): String? {
            nonces += nonce
            return integrity
        }
        override suspend fun post(path: String, body: String): String? {
            posts += path to JSONObject(body)
            return answer
        }
        override suspend fun train(tripId: String, number: String, nowMs: Long): Pair<JSONObject, JSONObject?>? =
            JSONObject(info) to JSONObject("""{"line":[[-0.1335,51.5281],[-0.14,51.54]],"stops":[{"name":"London Euston","lon":-0.1335,"lat":51.5281,"time":1797060300}]}""")
    }

    private fun model(io: Io, store: Store, sends: Boolean = true, country: String = "uk") =
        ReportsModel(country, sends, io, store, f, clock = { now }, random = { n -> ByteArray(n) { (it * 7).toByte() } })

    @Test
    fun showsTheCountsAndOffersToReport() = runTest(dispatcher) {
        val io = Io()
        val m = model(io, Store())
        m.show("T123", "1A23")
        runCurrent()
        val ui = m.ui.value
        assertEquals("4 travellers report a delay · latest report 17 min ago", ui.counts.single().text)
        assertTrue(ui.canReport)
        // "Not right?" only once the user has consented.
        assertFalse(ui.counts.single().canDispute)
        m.hide()
    }

    @Test
    fun notOfferedWhereItCantSendOrTheBackendSaysOffOrOutsideTheUk() = runTest(dispatcher) {
        val off = model(Io().apply { doc = JSONObject("""{"on":false,"trips":{}}""") }, Store())
        off.show("T123", "1A23")
        runCurrent()
        assertFalse(off.ui.value.canReport)
        off.hide()
        val reader = model(Io(), Store(), sends = false)
        reader.show("T123", "1A23")
        runCurrent()
        // The counts are for everyone; sending isn't offered.
        assertEquals(1, reader.ui.value.counts.size)
        assertFalse(reader.ui.value.canReport)
        reader.hide()
        // A train with no number: its counts show, but the backend would refuse a report without it.
        val unnumbered = model(Io(), Store())
        unnumbered.show("T123", "")
        runCurrent()
        assertEquals(1, unnumbered.ui.value.counts.size)
        assertFalse(unnumbered.ui.value.canReport)
        unnumbered.hide()
        val spain = model(Io(), Store(), country = "es")
        spain.show("T123", "1A23")
        runCurrent()
        assertEquals("", spain.ui.value.tripId)
    }

    @Test
    fun consentComesBeforeAnyLocationOrSending() = runTest(dispatcher) {
        val io = Io()
        val store = Store()
        val m = model(io, store)
        m.show("T123", "1A23")
        runCurrent()
        m.toggle()
        assertTrue(m.ui.value.askConsent)
        assertFalse(m.ui.value.open)
        // A kind can't be picked without consent, whatever calls it.
        m.pick("delay")
        runCurrent()
        m.consent(false)
        assertFalse(store.consent)
        assertFalse(m.ui.value.open)
        assertEquals(0, io.fixesAsked)
        assertTrue(io.posts.isEmpty())
        assertNull(store.token)
        m.toggle()
        m.consent(true)
        assertTrue(store.consent)
        assertTrue(m.ui.value.open)
        assertEquals(0, io.fixesAsked)
        m.hide()
    }

    @Test
    fun sendsOnlyTheChecksResultAndCanUndoForAMinute() = runTest(dispatcher) {
        val io = Io()
        val store = Store(consent = true)
        val m = model(io, store)
        m.show("T123", "1A23")
        runCurrent()
        m.toggle()
        m.pick("delay")
        assertEquals("Checking where you are…", m.ui.value.msg)
        assertTrue(m.ui.value.busy)
        runCurrent()
        val (path, body) = io.posts.single()
        assertEquals("", path)
        // Exactly these fields: no latitude, longitude or accuracy in metres.
        assertEquals(setOf("country", "trip", "train", "kind", "where", "station", "band", "acc", "at", "token", "integrity"), body.keys().asSequence().toSet())
        assertEquals("train", body.getString("where"))
        assertEquals("300", body.getString("band"))
        assertEquals("20", body.getString("acc"))
        assertEquals("1A23", body.getString("train"))
        assertEquals("INTEGRITY", body.getString("integrity"))
        assertFalse(body.toString().contains("51.5"))
        // The nonce Play Integrity signed is the hash of what the backend will rebuild.
        val token = body.getString("token")
        assertEquals(Reports.sha256b64("report|uk|T123|delay|train||$now|$token"), io.nonces.single())
        assertEquals("""{"month":"2026-12","token":"$token"}""", store.token!!.replace(" ", "").let { JSONObject(it) }.let { """{"month":"${it.getString("month")}","token":"${it.getString("token")}"}""" })
        assertEquals("Thanks: report sent.", m.ui.value.msg)
        assertTrue(m.ui.value.canUndo)
        assertFalse(m.ui.value.open)
        assertFalse(m.ui.value.busy)

        m.undo()
        runCurrent()
        val (undoPath, undo) = io.posts.last()
        assertEquals("/undo", undoPath)
        assertEquals(setOf("country", "trip", "kind", "token"), undo.keys().asSequence().toSet())
        assertEquals(token, undo.getString("token"))
        assertEquals("Report withdrawn.", m.ui.value.msg)
        assertFalse(m.ui.value.canUndo)
        m.hide()
    }

    @Test
    fun undoGoesAfterAMinute() = runTest(dispatcher) {
        val io = Io()
        val m = model(io, Store(consent = true))
        m.show("T123", "1A23")
        runCurrent()
        m.toggle()
        m.pick("delay")
        runCurrent()
        assertTrue(m.ui.value.canUndo)
        now += 61_000
        advanceTimeBy(61_000)
        runCurrent()
        assertFalse(m.ui.value.canUndo)
        m.undo()
        runCurrent()
        assertEquals(1, io.posts.size)
        m.hide()
    }

    @Test
    fun nothingIsSentWhenTheCheckFails() = runTest(dispatcher) {
        fun tryWith(change: Io.() -> Unit): Pair<Io, String> {
            val io = Io().apply(change)
            val m = model(io, Store(consent = true))
            m.show("T123", "1A23")
            runCurrent()
            m.toggle()
            m.pick("delay")
            runCurrent()
            val msg = m.ui.value.msg
            m.hide()
            return io to msg
        }
        val (noFix, m1) = tryWith { fix = null }
        assertEquals("TrainRadar needs your location to check the report.", m1)
        assertTrue(noFix.posts.isEmpty())
        assertTrue(noFix.nonces.isEmpty())
        val (rough, m2) = tryWith { fix = ReportFix(51.5285, -0.1338, 900.0) }
        assertEquals("Your location isn't precise enough.", m2)
        assertTrue(rough.posts.isEmpty())
        val (away, m3) = tryWith { fix = ReportFix(52.5, -1.9, 10.0) }
        assertEquals("You don't seem to be on this train.", m3)
        assertTrue(away.posts.isEmpty())
        assertTrue(away.nonces.isEmpty())
        // Play Integrity refuses (not the real app on a real phone): nothing sent.
        val (noPlay, m4) = tryWith { integrity = null }
        assertEquals("Couldn't send the report (Google Play).", m4)
        assertTrue(noPlay.posts.isEmpty())
        // The backend's own reasons are shown.
        assertEquals("You've already reported this recently.", tryWith { answer = "repeat" }.second)
        assertEquals("Couldn't send the report (HTTP 500).", tryWith { answer = "HTTP 500" }.second)
    }

    @Test
    fun aDisputeIsSignedAndSentOnlyWithConsent() = runTest(dispatcher) {
        val io = Io()
        val store = Store()
        val m = model(io, store)
        m.show("T123", "1A23")
        runCurrent()
        m.dispute("delay")
        runCurrent()
        assertTrue(io.posts.isEmpty())
        store.consent = true
        m.dispute("delay")
        runCurrent()
        val (path, body) = io.posts.single()
        assertEquals("/dispute", path)
        assertEquals(setOf("country", "trip", "kind", "at", "token", "integrity"), body.keys().asSequence().toSet())
        assertEquals(Reports.sha256b64("dispute|uk|T123|delay|$now|${body.getString("token")}"), io.nonces.single())
        assertEquals("Thanks: noted.", m.ui.value.msg)
        m.hide()
    }

    @Test
    fun aCancelledTrainCantBeReportedAndOfficialDataResolvesACount() = runTest(dispatcher) {
        val io = Io().apply { info = """{"lon":-0.1335,"lat":51.5281,"delay":60,"canceled":true,"official_at":1797059500}""" }
        val m = model(io, Store(consent = true))
        m.show("T123", "1A23")
        runCurrent()
        assertFalse(m.ui.value.canReport)
        assertEquals("4 travellers reported a delay; now on time.", m.ui.value.counts.single().text)
        assertFalse(m.ui.value.counts.single().canDispute)
        m.hide()
    }
}
