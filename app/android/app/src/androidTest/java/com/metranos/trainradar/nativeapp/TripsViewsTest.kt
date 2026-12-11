package com.metranos.trainradar.nativeapp

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.metranos.trainradar.nativeapp.more.KeyValues
import com.metranos.trainradar.nativeapp.more.Trips
import com.metranos.trainradar.nativeapp.text.WebTexts
import com.metranos.trainradar.nativeapp.trips.TripsDialog
import com.metranos.trainradar.nativeapp.ui.theme.BrandTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** My trips (step N5) from the WebView app's log, in the app's real English texts. */
@RunWith(AndroidJUnit4::class)
class TripsViewsTest {
    @get:Rule
    val compose = createComposeRule()

    private val tx = WebTexts.fromAssets(InstrumentationRegistry.getInstrumentation().targetContext.assets, "en")

    private class Store(var text: String?) : KeyValues {
        override fun get(key: String) = if (key == Trips.STORE_KEY) text else null

        override fun set(key: String, value: String) {
            if (key == Trips.STORE_KEY) text = value
        }
    }

    private val log = """{"schema":1,"trips":[
      {"id":"a","day":"2026-12-10","trainNo":"03020","label":"AVE 3020","origin":"Madrid","destination":"Barcelona","schedArr":1796886900,"stops":[],"lastDelayMin":9,"maxDelayMin":14,"arrDelayMin":12,"estimated":false,"startedAt":1000,"lastSeen":2000,"endedAt":3000},
      {"id":"b","day":"2026-12-09","trainNo":"18021","label":"C4 18021","origin":"Parla","destination":"Colmenar","schedArr":1796886900,"stops":[],"lastDelayMin":0,"maxDelayMin":3,"arrDelayMin":0,"estimated":true,"startedAt":500,"lastSeen":900,"endedAt":950}
    ]}"""

    @Test
    fun theTripsAClaimAndADelete() {
        val store = Store(log)
        val links = ArrayList<String>()
        compose.setContent { BrandTheme { TripsDialog(store, "en", tx, onLink = { links += it }, onClose = {}) } }
        compose.onAllNodesWithTag("trip-row").assertCountEquals(2)
        compose.onAllNodesWithTag("trips-month").assertCountEquals(1)
        compose.onNodeWithText("AVE 3020").assertExists()
        compose.onNodeWithText("10/12/2026 · Madrid → Barcelona").assertExists()
        // A claim's facts, for the first (newest) trip.
        compose.onAllNodesWithTag("trip-claim").onFirst().performScrollTo().performClick()
        compose.onNodeWithTag("trip-claim-box").assertExists()
        compose.onNodeWithText("delay 12 min", substring = true).assertExists()
        compose.onNodeWithText("Renfe ↗").performClick()
        assertEquals(listOf("https://www.renfe.com/es/en/ayuda/punctuality-commitment"), links)
        // Deleting it: gone from the list and from the stored log; the other stays as the web wrote it.
        compose.onAllNodesWithTag("trip-delete").onFirst().performScrollTo().performClick()
        compose.onAllNodesWithTag("trip-row").assertCountEquals(1)
        assertTrue(store.text!!.contains("\"id\":\"b\""))
        assertTrue(!store.text!!.contains("\"id\":\"a\""))
    }

    @Test
    fun withNoTripsItSaysHowOneIsLogged() {
        compose.setContent { BrandTheme { TripsDialog(Store(null), "en", tx, onLink = {}, onClose = {}) } }
        compose.onNodeWithTag("trips-empty").assertExists()
        compose.onAllNodesWithTag("trip-row").assertCountEquals(0)
    }
}
