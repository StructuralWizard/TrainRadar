package com.metranos.trainradar.nativeapp.reports

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportsSettingsTest {
    private class Store(override var consent: Boolean = false, override var token: String? = null) : ReportsStore

    private val now = java.time.Instant.parse("2026-12-11T08:00:00Z").toEpochMilli()

    @Test
    fun offeredInTheUkWithABackend() {
        assertTrue(ReportsSettings.offered("uk", "https://reports.example/"))
        assertFalse(ReportsSettings.offered("es", "https://reports.example/"))
        assertFalse(ReportsSettings.offered("uk", ""))
    }

    @Test
    fun forgetSendsThisPhonesTokenAndNothingElse() = runBlocking {
        val saved = Reports.tokenJson(Reports.monthlyToken(null, now) { n -> ByteArray(n) { 7 } })
        val token = JSONObject(saved).getString("token")
        val store = Store(consent = true, token = saved)
        val sent = ArrayList<Pair<String, String>>()
        val why = ReportsSettings.forget("uk", store, now, random = { error("the month's token is kept") }) { path, body ->
            sent += path to body
            null
        }
        assertNull(why)
        assertEquals(1, sent.size)
        assertEquals("/forget", sent[0].first)
        val body = JSONObject(sent[0].second)
        assertEquals(setOf("country", "token"), body.keys().asSequence().toSet())
        assertEquals("uk", body.getString("country"))
        assertEquals(token, body.getString("token"))
        // Consent is its own switch: deleting doesn't change it.
        assertTrue(store.consent)
    }

    @Test
    fun theBackendsReasonComesBack() = runBlocking {
        val store = Store()
        val why = ReportsSettings.forget("uk", store, now, random = { n -> ByteArray(n) { 1 } }) { _, _ -> "HTTP 503" }
        assertEquals("HTTP 503", why)
    }
}
