package com.metranos.trainradar.nativeapp

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.metranos.trainradar.nativeapp.buses.BusCard
import com.metranos.trainradar.nativeapp.buses.BusCardView
import com.metranos.trainradar.nativeapp.buses.BusHooks
import com.metranos.trainradar.nativeapp.buses.BusMapUi
import com.metranos.trainradar.nativeapp.buses.BusModeSwitch
import com.metranos.trainradar.nativeapp.buses.StopRow
import com.metranos.trainradar.nativeapp.buses.StopSheet
import com.metranos.trainradar.nativeapp.buses.StopSheetView
import com.metranos.trainradar.nativeapp.text.WebTexts
import com.metranos.trainradar.nativeapp.ui.theme.BrandTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Buses mode's switch, the bus card and the stop sheet (step N7), in the app's real English texts. */
@RunWith(AndroidJUnit4::class)
class BusViewsTest {
    @get:Rule
    val compose = createComposeRule()

    private val tx = WebTexts.fromAssets(InstrumentationRegistry.getInstrumentation().targetContext.assets, "en")
    private val events = ArrayList<String>()

    private fun hooks(mode: Boolean, chosen: List<String> = emptyList()) = BusHooks(
        mode, BusMapUi(chosen = chosen), null, null, tx,
        onMode = { events += "mode $it" }, onView = {}, onBus = { events += "bus $it" }, onStop = {}, onRoute = { events += "route $it" }, onClose = { events += "close" },
    )

    @Test
    fun theSwitchAndTheChosenRoutes() {
        compose.setContent { BrandTheme { BusModeSwitch(hooks(mode = true, chosen = listOf("24"))) } }
        compose.onNodeWithTag("mode-buses").assertIsSelected()
        compose.onNodeWithTag("mode-trains").performClick()
        compose.onNodeWithText("Route 24").performClick()
        assertEquals(listOf("mode false", "route 24"), events)
    }

    @Test
    fun aBusCardAndAStopSheet() {
        val card = BusCard("b1", "Bus 24", "TfL", "Heading E", "10 s ago", "24", false, "Only route 24", "Live position from the Bus Open Data Service (Department for Transport).")
        val stop = StopSheet(
            "490S", "Trafalgar Square (Stop S)", listOf("24", "9"),
            departures = listOf(StopRow("08:05", "24", "towards Pimlico")), departuresNote = null,
            coming = listOf(StopRow("", "24", "350 m", "b1")), source = "Weekly timetable; buses live.",
        )
        compose.setContent {
            BrandTheme {
                Column {
                    BusCardView(card, tx, onRoute = { events += "route $it" }, onClose = { events += "close" })
                    StopSheetView(stop, tx, onBus = { events += "bus $it" }, onClose = {})
                }
            }
        }
        compose.onNodeWithTag("bus-title").assertTextEquals("Bus 24")
        compose.onNodeWithTag("bus-only-route").performClick()
        compose.onNodeWithTag("bus-stop-name").assertTextEquals("Trafalgar Square (Stop S)")
        compose.onNodeWithText("Next departures").assertExists()
        compose.onNodeWithText("Buses on their way").assertExists()
        // The departure isn't a button; the bus on its way opens its card.
        compose.onAllNodesWithTag("bus-stop-row").onFirst().performClick()
        compose.onAllNodesWithTag("bus-stop-row").onLast().performClick()
        assertEquals(listOf("route 24", "bus b1"), events)
    }
}
