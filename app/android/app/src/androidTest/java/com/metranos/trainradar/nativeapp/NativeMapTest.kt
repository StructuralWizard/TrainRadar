package com.metranos.trainradar.nativeapp

import android.content.Context
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import com.metranos.trainradar.nativeapp.engine.RustEngine
import com.metranos.trainradar.nativeapp.ui.NativeMapActivity
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The native map (docs/plan-native-android.md, steps N0 and N1) on the test
 * build's bundled data and feeds (DATA_DIR, RT_FIXTURES: the APK's
 * native/data/ and native/rt/): the engine loads them and the screen shows
 * the trains, on Google's map when the build has a Maps key, else as a list
 * (CI builds have none).
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class NativeMapTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    /**
     * The bar is one row at any width. On a 360 dp phone its buttons once
     * left the title no room: it wrapped a letter a line, the bar grew down
     * the whole screen and the map was gone (CI runs this at 360 dp too).
     */
    @Test
    fun theBarStaysOneRowAndLeavesTheMapItsRoom() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val args = "{\"country\":\"es\",\"live\":\"rt/\",\"status\":false,\"data\":\"data/\",\"remote\":\"\",\"lang\":\"en\",\"lon\":-3.7,\"lat\":40.2,\"zoom\":5.2,\"zone\":\"Europe/Madrid\",\"site\":\"https://mytrainradar.com/\"}"
        ActivityScenario.launch<NativeMapActivity>(NativeMapActivity.intent(context, args)!!).use {
            compose.waitUntil(60_000) { runCatching { status().contains("Updated") }.getOrDefault(false) }
            val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
            val line = compose.onNodeWithTag("native-status").fetchSemanticsNode().boundsInRoot
            // The status is one line of text, near the top.
            assertTrue("the status line is ${line.height} px high of ${root.height}", line.height < root.height / 12)
            assertTrue("the status line ends at ${line.bottom} px of ${root.height}", line.bottom < root.height / 5)
            // The search, the notices and More are all on screen, in that row.
            for (tag in listOf("native-search", "native-more")) {
                val b = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
                assertTrue("$tag is on screen (${b.left}..${b.right} of ${root.width})", b.left >= 0f && b.right <= root.width && b.bottom < root.height / 5)
            }
            // The country, the layers and the location float over the map, on screen too.
            for (tag in listOf("native-location")) {
                val b = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
                assertTrue("$tag is on screen", b.left >= 0f && b.right <= root.width && b.bottom < root.height)
            }
        }
    }

    /**
     * The app's own map (OpenStreetMap's data, MapLibre) under the same
     * layers: chosen in Layers where Google's map can be shown, and the only
     * map where it can't (this build has no Maps key: then the sheet says so).
     */
    @Test
    fun theOpenStreetMapMapShowsTheTrains() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val args = "{\"country\":\"es\",\"live\":\"rt/\",\"status\":false,\"data\":\"data/\",\"remote\":\"\",\"lang\":\"en\",\"lon\":-3.7,\"lat\":40.2,\"zoom\":5.2,\"zone\":\"Europe/Madrid\",\"site\":\"https://mytrainradar.com/\"}"
        ActivityScenario.launch<NativeMapActivity>(NativeMapActivity.intent(context, args)!!).use {
            compose.waitUntil(60_000) { runCatching { status().contains("Updated") }.getOrDefault(false) }
            compose.onNodeWithTag("native-layers").performClick()
            compose.waitUntil(UI_WAIT_MS) { shown("native-osm") || shown("native-osm-only") }
            if (shown("native-osm")) {
                compose.onNodeWithTag("native-osm").performScrollTo().performClick()
                // Google's satellite imagery is not offered on the other map.
                compose.waitUntil(UI_WAIT_MS) { shown("native-osm") }
            }
            androidx.test.espresso.Espresso.pressBack()
            // The map is there, and the trains are still counted on it.
            compose.waitUntil(UI_WAIT_MS) { shown("native-map") }
            assertTrue(status().contains("trains"))
        }
        // (The choice is kept: put it back for the tests that follow.)
        context.getSharedPreferences("native-map", Context.MODE_PRIVATE).edit().remove("osm").apply()
    }

    private fun status(): String =
        compose.onNodeWithTag("native-status").fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("")

    @Test
    fun showsTheBundledFeedsTrains() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // What web/main.js openNativeMap sends in a test build, Spain.
        val args = "{\"country\":\"es\",\"live\":\"rt/\",\"status\":false,\"data\":\"data/\",\"remote\":\"\",\"lang\":\"en\",\"lon\":-3.7,\"lat\":40.2,\"zoom\":5.2}"
        assertTrue("the engine's library loads", RustEngine.available())
        val intent = NativeMapActivity.intent(context, args)
        assertNotNull(intent)
        ActivityScenario.launch<NativeMapActivity>(intent!!).use {
            val trains = Regex("^([0-9]+) trains")
            compose.waitUntil(60_000) {
                runCatching { (trains.find(status())?.groupValues?.get(1)?.toInt() ?: 0) > 0 }.getOrDefault(false)
            }
            assertTrue(status(), status().contains("Updated"))
            val shown = compose.onAllNodesWithTag("native-map").fetchSemanticsNodes().size +
                compose.onAllNodesWithTag("native-list").fetchSemanticsNodes().size
            assertTrue("neither the map nor the list", shown == 1)
        }
    }

    /** How long a sheet or the search may take on CI's slower emulator, while regions still load. */
    private val UI_WAIT_MS = 30_000L

    private fun shown(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    /**
     * Type into the search field once it is there and the screen is idle.
     * On CI's slower emulator the field could be reached while the search
     * bar was still coming in, when only the unmerged tree had it ("Failed
     * to perform text input"); the field's own node takes the text either way.
     */
    private fun typeInSearch(text: String) {
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithTag("search-q", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        compose.onNodeWithTag("search-q", useUnmergedTree = true).performTextReplacement(text)
    }

    /**
     * Step N3: the search finds a station and a train; each opens its
     * sheet, the station's with its departures and trains on their way.
     */
    @Test
    fun searchOpensAStationAndATrain() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val args = "{\"country\":\"es\",\"live\":\"rt/\",\"status\":false,\"data\":\"data/\",\"remote\":\"\",\"lang\":\"en\",\"lon\":-3.7,\"lat\":40.2,\"zoom\":5.2,\"zone\":\"Europe/Madrid\",\"site\":\"https://mytrainradar.com/\"}"
        ActivityScenario.launch<NativeMapActivity>(NativeMapActivity.intent(context, args)!!).use {
            compose.waitUntil(60_000) { runCatching { status().contains("Updated") }.getOrDefault(false) }
            // A station by name: its board.
            compose.onNodeWithTag("native-search").performClick()
            typeInSearch("atocha")
            compose.waitUntil(UI_WAIT_MS) { shown("search-place") }
            compose.onAllNodesWithTag("search-place").onFirst().performClick()
            compose.waitUntil(UI_WAIT_MS) { shown("native-station-sheet") }
            compose.onNodeWithTag("seg-arr").performClick()
            compose.onNodeWithTag("seg-dep").performClick()
            // A train by the first digit of its number: its sheet.
            compose.onNodeWithTag("native-search").performClick()
            var found = false
            for (d in "123456789") {
                typeInSearch(d.toString())
                found = runCatching { compose.waitUntil(3_000) { shown("search-train") }; true }.getOrDefault(false)
                if (found) break
            }
            assertTrue("no train found by number", found)
            compose.onAllNodesWithTag("search-train").onFirst().performClick()
            compose.waitUntil(UI_WAIT_MS) { shown("native-train-sheet") }
            assertTrue(shown("train-number"))
        }
    }

    /**
     * Plan ahead: a station's date field and a train number on another
     * day. The plan's site is unreachable here, so each sheet says it is
     * by timetable and shows no trains, without the network.
     */
    @Test
    fun planAheadOffersADateAndATrainOnAnotherDay() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val args = "{\"country\":\"es\",\"live\":\"rt/\",\"status\":false,\"data\":\"data/\",\"remote\":\"https://plan.invalid/data/\",\"lang\":\"en\",\"lon\":-3.7,\"lat\":40.2,\"zoom\":5.2,\"zone\":\"Europe/Madrid\",\"site\":\"https://mytrainradar.com/\"}"
        ActivityScenario.launch<NativeMapActivity>(NativeMapActivity.intent(context, args)!!).use {
            compose.waitUntil(60_000) { runCatching { status().contains("Updated") }.getOrDefault(false) }
            compose.onNodeWithTag("native-search").performClick()
            typeInSearch("atocha")
            compose.waitUntil(UI_WAIT_MS) { shown("search-place") }
            compose.onAllNodesWithTag("search-place").onFirst().performClick()
            compose.waitUntil(UI_WAIT_MS) { shown("station-when") }
            compose.onNodeWithTag("when-tomorrow").performClick()
            compose.waitUntil(20_000) { shown("station-planned") }
            compose.onNodeWithTag("when-now").performClick()
            compose.waitUntil(UI_WAIT_MS) { !shown("station-planned") }
            // A train number: its timetable on another day.
            compose.onNodeWithTag("native-search").performClick()
            typeInSearch("3045")
            compose.waitUntil(UI_WAIT_MS) { shown("search-trainday") }
            compose.onNodeWithTag("search-trainday").performClick()
            compose.waitUntil(UI_WAIT_MS) { shown("native-trainday-sheet") }
            compose.waitUntil(20_000) { shown("trainday-none") }
            assertTrue(shown("trainday-title"))
        }
    }

    /**
     * Step N6: "Trains to…" on a station opens the planner from it; a
     * destination picked, it answers with ways to get there or says there
     * are none, and the ends swap.
     */
    @Test
    fun thePlannerSearchesFromAStation() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val args = "{\"country\":\"es\",\"live\":\"rt/\",\"status\":false,\"data\":\"data/\",\"remote\":\"\",\"lang\":\"en\",\"lon\":-3.7,\"lat\":40.2,\"zoom\":5.2,\"zone\":\"Europe/Madrid\",\"site\":\"https://mytrainradar.com/\"}"
        ActivityScenario.launch<NativeMapActivity>(NativeMapActivity.intent(context, args)!!).use {
            compose.waitUntil(60_000) { runCatching { status().contains("Updated") }.getOrDefault(false) }
            compose.onNodeWithTag("native-search").performClick()
            typeInSearch("atocha")
            compose.waitUntil(UI_WAIT_MS) { shown("search-place") }
            compose.onAllNodesWithTag("search-place").onFirst().performClick()
            compose.waitUntil(UI_WAIT_MS) { shown("station-route") }
            compose.onNodeWithTag("station-route").performClick()
            compose.waitUntil(UI_WAIT_MS) { shown("native-route-sheet") }
            assertTrue(shown("route-help"))
            compose.onNodeWithTag("route-to").performTextReplacement("sants")
            compose.waitUntil(UI_WAIT_MS) { shown("route-sugg-row") }
            compose.onAllNodesWithTag("route-sugg-row").onFirst().performClick()
            compose.waitUntil(UI_WAIT_MS) { shown("route-count") || shown("route-none") }
            compose.onNodeWithTag("route-swap").performClick()
            compose.waitUntil(UI_WAIT_MS) { shown("route-count") || shown("route-none") }
        }
    }

    /** Step N4: a link's station opens its sheet once the map is ready (the web sends it as `open`). */
    @Test
    fun aLinkToAStationOpensItsSheet() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val args = "{\"country\":\"es\",\"live\":\"rt/\",\"status\":false,\"data\":\"data/\",\"remote\":\"\",\"lang\":\"en\",\"lon\":-3.7,\"lat\":40.2,\"zoom\":5.2,\"zone\":\"Europe/Madrid\",\"site\":\"https://mytrainradar.com/\",\"open\":\"station:60000\"}"
        ActivityScenario.launch<NativeMapActivity>(NativeMapActivity.intent(context, args)!!).use {
            compose.waitUntil(60_000) { shown("native-station-sheet") }
            compose.onNodeWithTag("station-name").assertTextEquals("Madrid-Puerta de Atocha")
        }
    }

    @Test
    fun refusesBasesItDoesNotKnow() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        for (bad in listOf("http://live.example/rt/", "../rt/", "/data/rt/", "file:rt/")) {
            assertNull(bad, NativeMapActivity.intent(context, "{\"country\":\"es\",\"live\":\"$bad\",\"data\":\"data/\"}"))
        }
        assertNull(NativeMapActivity.intent(context, "not json"))
    }
}
