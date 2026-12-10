package com.metranos.trainradar.nativeapp

import android.content.Context
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import com.metranos.trainradar.nativeapp.notices.DelaysNow
import com.metranos.trainradar.nativeapp.notices.DelaysPanel
import com.metranos.trainradar.nativeapp.notices.DelaysUi
import com.metranos.trainradar.nativeapp.notices.Notices
import com.metranos.trainradar.nativeapp.notices.NoticesButton
import com.metranos.trainradar.nativeapp.notices.NoticesHooks
import com.metranos.trainradar.nativeapp.notices.NoticesPanel
import com.metranos.trainradar.nativeapp.notices.NoticesSeen
import com.metranos.trainradar.nativeapp.notices.NoticesUi
import com.metranos.trainradar.nativeapp.text.Format
import com.metranos.trainradar.nativeapp.text.WebTexts
import com.metranos.trainradar.nativeapp.ui.NativeMapActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Step N4's notices and delays-now list (docs/plan-native-android.md) as
 * TalkBack and the tests see them: the badge's count, the new notices
 * first, "Mark all as read", Radi on time when nothing is late.
 */
@RunWith(AndroidJUnit4::class)
class NoticesSemanticsTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val tx = WebTexts.fromAssets(context.assets, "en")
    private val fmt = Format(tx, "Europe/Madrid")

    private val notices = Notices.parse(
        """[{"id":"a","kind":"works","text":"Works at Atocha","lines":["C3"],"nucleos":[],"stops":[{"id":"1","name":"Madrid-Atocha","lat":40.4,"lon":-3.69}]},
            {"id":"b","kind":"disruption","text":"Delays on C5","lines":["C5"],"nucleos":[],"stops":[]}]""",
    )

    @Test
    fun theBadgeSaysHowManyAreUnread() {
        compose.setContent { NoticesButton(NoticesHooks(3, tx, {}, {}, {})) }
        compose.onNodeWithTag("native-notices-badge").assertIsDisplayed()
        compose.onNode(hasContentDescription("${tx.t("tabNotices")}: ${tx.t("noticesCount", "n" to 3)}")).assertIsDisplayed()
    }

    @Test
    fun newNoticesFirstAndMarkAllAsRead() {
        var marked = 0
        val ui = NoticesUi(notices = notices, seen = NoticesSeen.parse("""["a"]"""), loaded = true)
        compose.setContent {
            NoticesPanel(ui, uk = false, notYet = false, operator = "Renfe", country = "es", fmt = fmt, dayOf = { "9 Dec" }, regionName = { null },
                onMarkRead = { marked++ }, onStop = {}, onTrain = {}, onLink = {})
        }
        compose.onNodeWithText(tx.t("incidentsTitle")).assertIsDisplayed()
        // "b" is new: it comes first, with its chip; "a" after the "already read" heading.
        compose.onAllNodesWithTag("notice-new").assertCountEquals(1)
        compose.onNodeWithTag("notices-sep").assertIsDisplayed()
        val texts = compose.onAllNodesWithTag("notice").fetchSemanticsNodes().map { n ->
            n.children.flatMap { c -> if (SemanticsProperties.Text in c.config) c.config[SemanticsProperties.Text].map { it.text } else emptyList() }.joinToString(" ")
        }
        assertEquals(2, texts.size)
        assertTrue(texts.toString(), texts[0].contains("Delays on C5"))
        compose.onNodeWithTag("notices-read").performClick()
        assertEquals(1, marked)
    }

    @Test
    fun radiOnTimeWhenNothingIsLate() {
        compose.setContent { DelaysPanel(DelaysUi(rows = emptyList(), loaded = true), fmt, { null }, {}, {}) }
        compose.onNodeWithTag("radi-on-time").assertIsDisplayed()
        compose.onNodeWithText(tx.t("noDelaysView")).assertIsDisplayed()
    }

    @Test
    fun theDelaysListWorstFirstThenShowAll() {
        val rows = (1..10).map { i ->
            DelaysNow.parse("""[{"trip_id":"t$i","number":"$i","route":"C$i","destination":"End","delay":${300 + i * 60},"lat":40.4,"lon":-3.7}]""").single()
        }
        var all = false
        compose.setContent { DelaysPanel(DelaysUi(rows = DelaysNow.inView(rows, null), loaded = true), fmt, { null }, {}, { all = true }) }
        compose.onAllNodesWithTag("delayed-row").assertCountEquals(DelaysNow.FIRST_SHOWN)
        compose.onNodeWithText("C10").assertIsDisplayed()
        compose.onNodeWithTag("delayed-all").performClick()
        assertTrue(all)
    }
}

/** The map screen's entries: the ⚠ button opens the notices, the legend the delays now. */
@RunWith(AndroidJUnit4::class)
@LargeTest
class NoticesOnTheMapTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private fun shown(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun theNoticesAndTheDelaysOpenFromTheMap() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val args = "{\"country\":\"es\",\"live\":\"rt/\",\"status\":false,\"data\":\"data/\",\"remote\":\"\",\"lang\":\"en\",\"lon\":-3.7,\"lat\":40.2,\"zoom\":5.2,\"zone\":\"Europe/Madrid\"}"
        ActivityScenario.launch<NativeMapActivity>(NativeMapActivity.intent(context, args)!!).use {
            compose.waitUntil(60_000) { shown("native-delays") }
            compose.onNodeWithTag("native-notices").performClick()
            compose.waitUntil(10_000) { shown("native-notices-panel") }
            compose.onNodeWithText(WebTexts.fromAssets(context.assets, "en").t("incidentsTitle")).assertIsDisplayed()
            // Swiped down, the sheet goes.
            compose.onNodeWithTag("native-notices-panel").performTouchInput { swipeDown(durationMillis = 300) }
            compose.waitUntil(10_000) { !shown("native-notices-panel") }
            compose.onNodeWithTag("native-delays").performClick()
            compose.waitUntil(10_000) { shown("native-delays-panel") }
            // Either the late trains in view or Radi on time.
            compose.waitUntil(15_000) { shown("delayed-row") || shown("radi-on-time") }
        }
    }
}
