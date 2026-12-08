package com.metranos.trainradar.nativeapp

import android.content.Context
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import com.metranos.trainradar.nativeapp.ui.NativeMapActivity
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The native screen (docs/plan-native-android.md, step N0) on the test
 * build's bundled feeds (RT_FIXTURES: the APK's public/rt/): it reads them
 * and shows their trains, on Google's map when the build has a Maps key,
 * else as a list (CI builds have none).
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class NativeMapTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private fun status(): String =
        compose.onNodeWithTag("native-status").fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("")

    @Test
    fun showsTheBundledFeedsTrains() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val intent = NativeMapActivity.intent(context, "rt/", false, "en")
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

    @Test
    fun refusesBasesItDoesNotKnow() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        for (bad in listOf("http://live.example/rt/", "../rt/", "/data/rt/", "file:rt/", "")) {
            assertNull(bad, NativeMapActivity.intent(context, bad, true, "en"))
        }
    }
}
