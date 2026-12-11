package com.metranos.trainradar.nativeapp

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.metranos.trainradar.nativeapp.history.DayPoint
import com.metranos.trainradar.nativeapp.history.History
import com.metranos.trainradar.nativeapp.history.HistoryBody
import com.metranos.trainradar.nativeapp.history.HistoryState
import com.metranos.trainradar.nativeapp.history.HistoryUi
import com.metranos.trainradar.nativeapp.history.HistoryView
import com.metranos.trainradar.nativeapp.history.PastRun
import com.metranos.trainradar.nativeapp.text.Format
import com.metranos.trainradar.nativeapp.text.WebTexts
import com.metranos.trainradar.nativeapp.ui.theme.BrandTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The delay history's screen (Spain), in the app's real English texts. */
@RunWith(AndroidJUnit4::class)
class HistoryViewsTest {
    @get:Rule
    val compose = createComposeRule()

    private val f = Format(WebTexts.fromAssets(InstrumentationRegistry.getInstrumentation().targetContext.assets, "en"), "Europe/Madrid")
    private val now = java.time.Instant.parse("2026-12-11T08:00:00Z").toEpochMilli()

    @Test
    fun aTrainsHistoryWithoutPro() {
        val asked = ArrayList<String>()
        val ui = HistoryUi(
            HistoryView(false, "28007", "C3 28007", "10-C3", "CERCANIAS"), HistoryState.OK,
            listOf(DayPoint("2026-12-08", 90, 40), DayPoint("2026-12-09", 50, 38)),
            listOf(PastRun("2026-12-08", 3, false, null, null), PastRun("2026-12-09", null, true, null, null)),
        )
        compose.setContent {
            BrandTheme { Column(Modifier.verticalScroll(rememberScrollState())) { HistoryBody(ui, History.ranges(false), "2026-11-04", now, f, onRange = { asked += "${it.days} ${it.locked}" }, onLink = { asked += it }) } }
        }
        compose.onNodeWithTag("history-name").assertTextContains("C3 28007")
        compose.onNodeWithTag("history-range-7").assertIsSelected()
        compose.onNodeWithTag("history-range-30").assertTextContains("🔒", substring = true).performClick()
        compose.onNodeWithTag("history-avg").assertTextContains("70", substring = true)
        compose.onNodeWithTag("history-chart").assertIsDisplayed()
        compose.onAllNodesWithTag("history-run").assertCountEquals(2)
        compose.onNodeWithTag("hist-since").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("hist-official").performScrollTo().performClick()
        assertEquals(listOf("30 true", History.RENFE_PUNCTUALITY + "/cercanias"), asked)
    }

    @Test
    fun whileItLoads() {
        val v = HistoryView(true, "60000", "Station Madrid")
        val state = HistoryState.LOADING
        compose.setContent { BrandTheme { Column { HistoryBody(HistoryUi(v, state), History.ranges(true), null, now, f, onRange = {}, onLink = {}) } } }
        compose.onNodeWithTag("history-loading").assertIsDisplayed()
        compose.onAllNodesWithTag("hist-since").assertCountEquals(0)
    }
}
