package com.metranos.trainradar.nativeapp

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.metranos.trainradar.nativeapp.country.AreaGroup
import com.metranos.trainradar.nativeapp.country.CountryArea
import com.metranos.trainradar.nativeapp.country.CountryPicker
import com.metranos.trainradar.nativeapp.country.CountryRow
import com.metranos.trainradar.nativeapp.country.CountryTexts
import com.metranos.trainradar.nativeapp.country.PickerUi
import com.metranos.trainradar.nativeapp.text.WebTexts
import com.metranos.trainradar.nativeapp.ui.theme.BrandTheme
import com.metranos.trainradar.nativeapp.ui.theme.LocalMotion
import com.metranos.trainradar.nativeapp.ui.theme.Motion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The country picker (brand step 6) by its semantics: rows, the current country, its areas, LIST / MAP. */
@RunWith(AndroidJUnit4::class)
class CountryPickerTest {
    @get:Rule
    val compose = createComposeRule()

    private val tx = CountryTexts(WebTexts.fromAssets(ApplicationProvider.getApplicationContext<Context>().assets, "en"))
    private val box = listOf(40.0, -4.0, 41.0, -3.0)
    private val ui = PickerUi(
        rows = listOf(CountryRow("es", "Spain", true), CountryRow("fr", "France", false), CountryRow("uk", "United Kingdom", false)),
        current = "es",
        allLabel = "All of Spain",
        areas = listOf(CountryArea("51", "Barcelona", box), CountryArea("10", "Madrid", box)),
        groups = listOf(AreaGroup("netProvinces", (1..9).map { CountryArea("prov:0$it", "Province $it", box) })),
    )

    private fun show(ui: PickerUi, mapAvailable: Boolean = false, reduced: Boolean = false, onCountry: (String) -> Unit = {}, onArea: (CountryArea?) -> Unit = {}) {
        compose.setContent {
            BrandTheme {
                CompositionLocalProvider(LocalMotion provides Motion(reduced)) {
                    CountryPicker(ui, tx, mapAvailable, onCountry, onArea, onClose = {})
                }
            }
        }
    }

    @Test
    fun aRowPerCountryTheCurrentOneFirstAndSelected() {
        val picked = ArrayList<String>()
        show(ui, onCountry = { picked += it })
        compose.onNodeWithTag("country-picker").assertIsDisplayed()
        compose.onNodeWithTag("country-row-es").assertIsSelected()
        compose.onNodeWithTag("country-row-fr").assertIsNotSelected()
        compose.onNodeWithTag("country-row-uk").assertIsDisplayed()
        // The header's title, in the app's language.
        assertTrue(compose.onAllNodesWithTag("country-picker").fetchSemanticsNodes().isNotEmpty())
        compose.onNode(hasText("Choose a country")).assertIsDisplayed()
        // No Google map in the test: no LIST / MAP toggle.
        assertEquals(0, compose.onAllNodesWithTag("country-mode-map").fetchSemanticsNodes().size)
        compose.onNodeWithTag("country-row-fr").performClick()
        assertEquals(listOf("fr"), picked)
    }

    @Test
    fun theCurrentCountryOpensItsAreas() {
        val areas = ArrayList<CountryArea?>()
        val countries = ArrayList<String>()
        show(ui, onCountry = { countries += it }, onArea = { areas += it })
        assertEquals(0, compose.onAllNodesWithTag("country-area-all").fetchSemanticsNodes().size)
        compose.onNodeWithTag("country-row-es").performClick()
        assertTrue("the current country isn't switched to", countries.isEmpty())
        // More than eight areas: a search box; "All of Spain", the núcleos, the provinces.
        compose.onNodeWithTag("country-area-search").assertIsDisplayed()
        compose.onNodeWithTag("country-area-all").assertIsSelected()
        compose.onNodeWithTag("country-area-10").assertIsNotSelected().performClick()
        assertEquals("10", areas.single()?.code)
        compose.onNodeWithTag("country-area-search").performTextInput("province 9")
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodesWithTag("country-area-10").fetchSemanticsNodes().size)
        compose.onNodeWithTag("country-list").performScrollToNode(hasText("Province 9"))
        compose.onNodeWithTag("country-area-prov:09").assertIsDisplayed()
    }

    @Test
    fun theAreaChosenLastIsMarked() {
        show(ui.copy(area = "51"))
        compose.onNodeWithTag("country-row-es").performClick()
        compose.onNodeWithTag("country-area-51").assertIsSelected()
        compose.onNodeWithTag("country-area-all").assertIsNotSelected()
    }

    @Test
    fun withRemoveAnimationsTheRowsAreThereAtOnce() {
        compose.mainClock.autoAdvance = false
        show(ui, reduced = true)
        // A fade of at most 80 ms, no stagger.
        compose.mainClock.advanceTimeBy(Motion.REDUCED_MS.toLong() + 32)
        compose.onNodeWithTag("country-row-uk").assertIsDisplayed()
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun withAMapTheListAndMapToggle() {
        show(ui, mapAvailable = true)
        compose.onNodeWithTag("country-mode-list").assertIsSelected()
        compose.onNodeWithTag("country-mode-map").assertIsNotSelected()
        compose.onNode(hasText("MAP")).assertIsDisplayed()
        compose.onNode(hasText("LIST")).assertIsDisplayed()
    }
}
