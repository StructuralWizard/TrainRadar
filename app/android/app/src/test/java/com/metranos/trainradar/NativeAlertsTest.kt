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
}
