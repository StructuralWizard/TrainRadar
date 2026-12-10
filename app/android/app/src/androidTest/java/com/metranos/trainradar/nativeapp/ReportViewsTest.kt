package com.metranos.trainradar.nativeapp

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.metranos.trainradar.nativeapp.reports.CountRow
import com.metranos.trainradar.nativeapp.reports.LocalReports
import com.metranos.trainradar.nativeapp.reports.ReportHooks
import com.metranos.trainradar.nativeapp.reports.ReportSection
import com.metranos.trainradar.nativeapp.reports.ReportUi
import com.metranos.trainradar.nativeapp.reports.ReportsConsent
import com.metranos.trainradar.nativeapp.text.WebTexts
import com.metranos.trainradar.nativeapp.ui.theme.BrandTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Travellers' reports on the train sheet and the consent screen (step N7), in the app's real English texts. */
@RunWith(AndroidJUnit4::class)
class ReportViewsTest {
    @get:Rule
    val compose = createComposeRule()

    private val tx = WebTexts.fromAssets(InstrumentationRegistry.getInstrumentation().targetContext.assets, "en")
    private val events = ArrayList<String>()

    private fun hooks(ui: ReportUi) = ReportHooks(
        ui, onShow = { t, n -> events += "show $t $n" }, onHide = { events += "hide" }, onToggle = { events += "toggle" },
        onPick = { events += "pick $it" }, onUndo = { events += "undo" }, onDispute = { events += "dispute $it" },
    )

    private fun show(ui: ReportUi) = compose.setContent {
        BrandTheme { CompositionLocalProvider(LocalReports provides hooks(ui)) { ReportSection("T123", "1A23", tx) } }
    }

    @Test
    fun theCountsTheKindsAndUndo() {
        show(
            ReportUi(
                tripId = "T123", counts = listOf(CountRow("delay", "4 travellers report a delay", null, canDispute = true)),
                canReport = true, open = true, kinds = listOf("delay", "cancel", "incident"), msg = "Thanks: report sent.", canUndo = true,
            ),
        )
        assertEquals("show T123 1A23", events.first())
        compose.onNodeWithText("⚠ 4 travellers report a delay").assertExists()
        // Not confirmed by the operator, and the emergency number, are always beside a count.
        compose.onNodeWithText("TrainRadar travellers' reports, not confirmed by the operator. In an emergency, call 999.").assertExists()
        compose.onNodeWithTag("report-kind-cancel").assertIsEnabled().performClick()
        compose.onNodeWithTag("report-dispute").performClick()
        compose.onNodeWithTag("report-undo").performClick()
        compose.onNodeWithTag("report-btn").performClick()
        assertEquals(listOf("pick cancel", "dispute delay", "undo", "toggle"), events.drop(1))
    }

    @Test
    fun whileCheckingTheKindsCantBePickedAgain() {
        show(ReportUi(tripId = "T123", canReport = true, open = true, kinds = listOf("delay"), busy = true, msg = "Checking where you are…"))
        compose.onNodeWithTag("report-kind-delay").assertIsNotEnabled()
        compose.onNodeWithTag("report-msg").assertExists()
    }

    @Test
    fun nothingForAnotherTrainOrWhereReportsArentOffered() {
        compose.setContent { BrandTheme { ReportSection("T123", "1A23", tx) } }
        compose.onNodeWithTag("report-section").assertDoesNotExist()
    }

    @Test
    fun theConsentScreenSaysWhatIsTakenAndNothingIsPreChosen() {
        val answers = ArrayList<Boolean>()
        compose.setContent { BrandTheme { ReportsConsent(tx, "https://mytrainradar.com/legal/privacy.html#reports", onAnswer = { answers += it }, onLink = { events += it }) } }
        compose.onNodeWithText("Travellers' reports").assertExists()
        // The disclosure itself: what is taken, why, how long it is kept, the rules.
        for (key in listOf("reportsIntro", "reportsWhat", "reportsWhy", "reportsKeep", "reportsRules")) compose.onNodeWithText(tx.t(key)).assertExists()
        assertTrue(answers.isEmpty())
        compose.onNodeWithText("Privacy policy").performScrollTo().performClick()
        compose.onNodeWithTag("consent-no").performScrollTo().performClick()
        compose.onNodeWithTag("consent-yes").performScrollTo().performClick()
        assertEquals(listOf(false, true), answers)
        assertEquals("https://mytrainradar.com/legal/privacy.html#reports", events.single())
    }
}
