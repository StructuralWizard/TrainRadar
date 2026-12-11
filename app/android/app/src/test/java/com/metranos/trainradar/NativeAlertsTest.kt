package com.metranos.trainradar

import org.junit.Assert.assertEquals
import org.junit.Test

/** The alerts' setting as web/main.js writeAlertConfig writes it (AlertsWorker and the widgets read it). */
class NativeAlertsTest {
    @Test
    fun theSettingIsTheWebsText() {
        // JSON.stringify({ enabled, lang, liveBase, minor: 5, major: 15 })
        assertEquals(
            """{"enabled":true,"lang":"en","liveBase":"https://live.example.com/rt/","minor":5,"major":15}""",
            NativeAlerts.config(true, "en", "https://live.example.com/rt/"),
        )
        assertEquals(
            """{"enabled":false,"lang":"es","liveBase":"","minor":5,"major":15}""",
            NativeAlerts.config(false, "es", ""),
        )
    }

    @Test
    fun aLiveTrainAsTheSummaryGivesIt() {
        // The engine's delay in seconds becomes the summary's minutes, rounded; a cancelled train says so.
        val late = NativeAlerts.liveRow("3047", 450, false)
        assertEquals("3047", late.getString("trainNo"))
        assertEquals(8, late.getInt("delayMin"))
        assertEquals(2, AlertRules.level(NativeAlerts.liveRow("3047", 900, false), 5, 15))
        assertEquals(1, AlertRules.level(late, 5, 15))
        assertEquals(0, AlertRules.level(NativeAlerts.liveRow("3047", null, false), 5, 15))
        assertEquals(3, AlertRules.level(NativeAlerts.liveRow("3047", null, true), 5, 15))
    }
}
