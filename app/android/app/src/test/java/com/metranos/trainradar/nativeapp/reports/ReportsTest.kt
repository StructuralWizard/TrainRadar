package com.metranos.trainradar.nativeapp.reports

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Travellers' reports: what is checked on the phone and what is sent. The
 * expected values were computed with the web app's own code
 * (web/js/reports.js, in Node), so both apps send the same for the same
 * case and the backend's nonce check accepts either.
 */
class ReportsTest {
    private val body = ReportBody("uk", "T123", "1A23", "delay", "station", "London Euston", "300", "20", 1_797_060_000_000, "abcdefghijklmnopqrstuvwxyz012345")

    @Test
    fun theNonceIsTheWebsToTheLetter() {
        assertEquals("report|uk|T123|delay|station|London Euston|1797060000000|abcdefghijklmnopqrstuvwxyz012345", Reports.nonceText(body))
        assertEquals("Gis25h5qGigSc28Kpqlrd6jvaBKPU4HLZPQa5qO_C9c", Reports.sha256b64(Reports.nonceText(body)))
        // On the train: no station in the nonce, whatever the body carries.
        assertEquals("report|uk|T123|delay|train||1797060000000|abcdefghijklmnopqrstuvwxyz012345", Reports.nonceText(body.copy(where = "train")))
        val dispute = Reports.disputeNonce("uk", "T123", "delay", 1_797_060_000_000, "abcdefghijklmnopqrstuvwxyz012345")
        assertEquals("dispute|uk|T123|delay|1797060000000|abcdefghijklmnopqrstuvwxyz012345", dispute)
        assertEquals("S8Vkd2cuzGctbAOCHiS5JbsqTDdCVMomFmI0TatbbGc", Reports.sha256b64(dispute))
    }

    @Test
    fun theBodyCarriesNoLocationOnlyTheChecksResult() {
        val o = JSONObject(Reports.bodyJson(body, "INTEGRITY"))
        assertEquals(setOf("country", "trip", "train", "kind", "where", "station", "band", "acc", "at", "token", "integrity"), o.keys().asSequence().toSet())
        assertEquals("300", o.getString("band"))
        assertEquals(1_797_060_000_000, o.getLong("at"))
    }

    // Euston to Watford Junction, five minutes late; the train is at Euston.
    private val info = JSONObject("""{"lon":-0.1335,"lat":51.5281,"delay":300}""")
    private val trip = JSONObject(
        """{"line":[[-0.1335,51.5281],[-0.14,51.54],[-0.15,51.56]],
           "stops":[{"name":"London Euston","lon":-0.1335,"lat":51.5281,"time":1797060300},{"name":"Watford Junction","lon":-0.3958,"lat":51.6635,"time":1797061500}]}""",
    )
    private val now = 1_797_060_000L

    private fun check(kind: String, lat: Double, lon: Double, acc: Double, at: Long = now) = Reports.placeCheck(kind, ReportFix(lat, lon, acc), info, trip, at)

    @Test
    fun onTheTrainOrAtOneOfItsStationsAroundItsTime() {
        assertEquals(Place("train", "", "300", "20"), check("delay", 51.5285, -0.1338, 15.0).place)
        // Further along its track, still within 3 km of where the app places it.
        assertEquals(Place("train", "", "3000", "100"), check("delay", 51.5405, -0.1402, 80.0).place)
        // "Hasn't come" is only from a station.
        assertEquals(Place("station", "London Euston", "300", "20"), check("cancel", 51.5285, -0.1338, 15.0).place)
        assertEquals(Place("station", "Watford Junction", "300", "500"), check("cancel", 51.6636, -0.3960, 150.0).place)
        assertEquals(Place("train", "", "300", "20"), check("incident", 51.5300, -0.1350, 10.0).place)
    }

    @Test
    fun refusedWhenTheFixIsRoughOrElsewhereOrLongAfter() {
        assertEquals("accuracy", check("delay", 51.5285, -0.1338, 600.0).error)
        assertEquals("where", check("delay", 52.0, -1.0, 10.0).error)
        // At Watford two and a half hours later: past its time there.
        assertEquals("where", check("cancel", 51.6636, -0.3960, 150.0, now + 9000).error)
        assertEquals("where", Reports.placeCheck("delay", null, info, trip, now).error)
        assertEquals("where", check("nonsense", 51.5285, -0.1338, 15.0).error)
    }

    @Test
    fun distancesAsTheWeb() {
        assertEquals(23557.4, Reports.distM(-0.1335, 51.5281, -0.3958, 51.6635), 0.05)
        assertEquals(18.2, Reports.lineDistM(-0.137, 51.534, doubleArrayOf(-0.1335, 51.5281, -0.14, 51.54, -0.15, 51.56)), 0.05)
    }

    @Test
    fun theTokenIsRandomAndNewEachMonth() {
        val random = { n: Int -> ByteArray(n) { (it * 7).toByte() } }
        val t = Reports.monthlyToken(null, 1_797_060_000_000, random)
        assertEquals(MonthToken("2026-12", "AAcOFRwjKjE4P0ZNVFtiaXB3foWMk5qh"), t)
        // The same month keeps it; the next month, or a damaged one, makes another.
        assertSame(t, Reports.monthlyToken(t, 1_797_060_000_000 + 86_400_000, { ByteArray(it) { 1 } }))
        assertEquals("2027-01", Reports.monthlyToken(t, 1_799_000_000_000, random).month)
        assertFalse(Reports.monthlyToken(MonthToken("2026-12", "short"), 1_797_060_000_000, random).token == "short")
        // Stored as the web stores it.
        assertEquals(t, Reports.parseToken(Reports.tokenJson(t)))
        // The web's own JSON for it (the value is the made-up bytes above, not a secret).
        val asTheWebStoresIt = "{\"month\":\"2026-12\",\"token\":\"" + t.token + "\"}"
        assertEquals(t, Reports.parseToken(asTheWebStoresIt))
        assertNull(Reports.parseToken("null"))
        assertNull(Reports.parseToken("""{"month":"2026-12","token":"x"}"""))
    }

    @Test
    fun aTrainsCountsShowOnlyOnceEnoughPhonesAgree() {
        val doc = JSONObject("""{"on":true,"trips":{"T123":{"delay":{"n":3,"last":1797059000000},"cancel":{"n":2,"last":1},"incident":{"n":5,"last":1797059500000}}}}""")
        // The biggest worry first; two "hasn't come" are too few.
        assertEquals(listOf("incident" to 5, "delay" to 3), Reports.trainReports(doc, "T123").map { it.kind to it.n })
        assertTrue(Reports.trainReports(doc, "other").isEmpty())
        assertTrue(Reports.trainReports(null, "T123").isEmpty())
    }

    @Test
    fun officialDataAfterTheReportsCanSaySoNoLonger() {
        val delay = ReportCount("delay", 3, 1_797_059_000_000)
        // Official data from after the last report says two minutes: resolved.
        assertTrue(Reports.resolved(delay, JSONObject("""{"delay":120,"official_at":1797059100}""")))
        assertFalse(Reports.resolved(delay, JSONObject("""{"delay":600,"official_at":1797059100}""")))
        // Older official data, or none, or a timetable-only train: not resolved.
        assertFalse(Reports.resolved(delay, JSONObject("""{"delay":0,"official_at":1797058000}""")))
        assertFalse(Reports.resolved(delay, JSONObject("""{"delay":0}""")))
        assertFalse(Reports.resolved(delay, JSONObject("""{"delay":0,"official_at":1797059100,"timetable_only":true}""")))
        assertTrue(Reports.resolved(ReportCount("cancel", 3, 1_797_059_000_000), JSONObject("""{"canceled":false,"official_at":1797059100}""")))
        // Accidents never resolve this way.
        assertFalse(Reports.resolved(ReportCount("incident", 5, 1), JSONObject("""{"delay":0,"official_at":1797059100}""")))
    }

    @Test
    fun theTrustLineNeedsEnoughCounts() {
        val stats = JSONObject("""{"kinds":{"delay":{"shown":40,"confirmed":85,"earlier":30,"earlierMin":6},"cancel":{"shown":5,"confirmed":90},"incident":{"shown":30,"confirmed":null}}}""")
        assertEquals(85 to 6, Reports.trustFor(stats, "delay"))
        assertNull(Reports.trustFor(stats, "cancel"))
        assertNull(Reports.trustFor(stats, "incident"))
        assertNull(Reports.trustFor(null, "delay"))
    }
}
