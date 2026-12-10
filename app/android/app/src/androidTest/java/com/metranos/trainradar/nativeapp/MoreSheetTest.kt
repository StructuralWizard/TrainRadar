package com.metranos.trainradar.nativeapp

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.metranos.trainradar.nativeapp.more.MoreAction
import com.metranos.trainradar.nativeapp.more.MoreActions
import com.metranos.trainradar.nativeapp.more.MoreSettings
import com.metranos.trainradar.nativeapp.more.MoreSheet
import com.metranos.trainradar.nativeapp.more.MoreUi
import com.metranos.trainradar.nativeapp.text.WebTexts
import com.metranos.trainradar.nativeapp.ui.theme.BrandTheme
import com.metranos.trainradar.nativeapp.ui.theme.LocalMotion
import com.metranos.trainradar.nativeapp.ui.theme.Motion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The More sheet (step N4, brand step 5) as TalkBack and the tests see it:
 * the greeting as a heading, Radi decorative, the rows with their switches,
 * the language list, settings and About; in the app's real texts (English).
 */
@RunWith(AndroidJUnit4::class)
class MoreSheetTest {
    @get:Rule
    val compose = createComposeRule()

    private val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
    private val tx = WebTexts.fromAssets(assets, "en")
    private val rows = ArrayList<MoreAction>()
    private val langs = ArrayList<String>()
    private var exported = 0
    private var deleted = 0

    private fun show(country: String = "es", reduced: Boolean = false, message: String? = null) {
        val ui = MoreUi(
            settings = MoreSettings("en", "small", lefty = false, nativePreview = true, basemap = null),
            pro = null, country = country, liveTrains = 412, liveBucket = true,
            site = "https://mytrainradar.com/", version = "3.9.4", message = message,
        )
        val actions = MoreActions(
            onRow = { rows.add(it) }, onLang = { langs.add(it) }, onLink = {},
            onExport = { exported++ }, onImport = {}, onDeleteAll = { deleted++ },
        )
        compose.setContent {
            BrandTheme {
                CompositionLocalProvider(LocalMotion provides Motion(reduced)) {
                    MoreSheet(ui, tx, actions, onDismiss = {}, langName = { WebTexts.fromAssets(assets, it).t("moreLanguageValue") })
                }
            }
        }
    }

    @Test
    fun headerAndRows() {
        show()
        compose.onNodeWithTag("more-title").assertTextContains("Hello, traveller!")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        compose.onNodeWithTag("more-live").assertTextContains("412 trains live")
        // Radi is decorative: no description for TalkBack.
        compose.onNodeWithTag("more-radi").assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
        for (tag in listOf("more-lang", "more-settings", "more-downloads", "more-lefty", "more-train-size", "more-native-preview", "more-about", "more-feedback")) {
            compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
        }
        compose.onNodeWithTag("more-lang", useUnmergedTree = false).assertTextContains("English", substring = true)
        // The switches are switches, with their state.
        compose.onNodeWithTag("more-lefty").assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
        compose.onNodeWithTag("more-native-preview").assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
        compose.onNodeWithTag("more-lefty").performClick()
        compose.onNodeWithTag("more-train-size").performScrollTo().performClick()
        compose.onNodeWithTag("more-feedback").performScrollTo().performClick()
        assertEquals(listOf(MoreAction.LEFTY, MoreAction.TRAIN_SIZE, MoreAction.FEEDBACK), rows)
    }

    @Test
    fun languagesThenBack() {
        show(reduced = true)
        compose.onNodeWithTag("more-lang").performClick()
        compose.onNodeWithTag("more-title").assertTextContains("Language", substring = true)
        compose.onNodeWithTag("lang-en").assertIsSelected()
        compose.onNodeWithTag("lang-fr").performScrollTo().assertTextContains("Français", substring = true).performClick()
        assertEquals(listOf("fr"), langs)
        compose.onNodeWithTag("more-back").performClick()
        compose.onNodeWithTag("more-title").assertTextContains("Hello, traveller!")
    }

    @Test
    fun settingsBackupAndDeleteAll() {
        show(message = "Imported: 2 new favourites.")
        compose.onNodeWithTag("more-settings").performClick()
        compose.onNodeWithTag("backup-export").performClick()
        assertEquals(1, exported)
        compose.onNodeWithTag("settings-msg").performScrollTo().assertTextContains("Imported: 2 new favourites.")
        // Delete all asks first.
        compose.onNodeWithTag("delete-all").performScrollTo().performClick()
        assertEquals(0, deleted)
        compose.onNodeWithTag("delete-confirm").performClick()
        assertEquals(1, deleted)
    }

    @Test
    fun aboutOutsideSpainShowsTheCountrysSources() {
        show(country = "uk")
        compose.onNodeWithTag("more-about").performScrollTo().performClick()
        compose.onNodeWithTag("about-text").assertIsDisplayed()
        compose.onNodeWithTag("about-credit").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("about-version").performScrollTo().assertTextContains("3.9.4", substring = true)
        assertTrue(rows.isEmpty())
    }
}
