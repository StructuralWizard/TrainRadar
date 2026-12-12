package com.metranos.trainradar.nativeapp.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import com.metranos.trainradar.nativeapp.ui.DELAY_COLORS
import com.metranos.trainradar.nativeapp.ui.PILL_TINT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Coloured text reads on every surface it is on: 4.5:1 or more (WCAG AA for small text), light and dark. */
class TextTonesTest {
    private fun contrast(text: Color, on: Color): Double {
        val a = text.compositeOver(on).luminance() + 0.05
        val b = on.luminance() + 0.05
        return (maxOf(a, b) / minOf(a, b)).toDouble()
    }

    private fun check(what: String, text: Color, on: Color) {
        val c = contrast(text, on)
        assertTrue("$what: ${"%.2f".format(c)}", c >= 4.5)
    }

    /** The app's sheets, cards and floating buttons. */
    private fun surfaces(s: ColorScheme) = mapOf(
        "surface" to s.surface, "background" to s.background,
        "1 dp" to s.surfaceColorAtElevation(1.dp), "3 dp" to s.surfaceColorAtElevation(3.dp), "6 dp" to s.surfaceColorAtElevation(6.dp),
        "low" to s.surfaceContainerLow, "container" to s.surfaceContainer, "high" to s.surfaceContainerHigh,
    )

    @Test
    fun delayTextReadsOnEverySurfaceAndInItsPill() {
        for (dark in listOf(false, true)) for ((name, surface) in surfaces(brandColors(dark))) for (cls in 0..3) {
            val text = TextTones.delay(cls, dark)
            check("class $cls on $name, dark $dark", text, surface)
            val pill = Color(DELAY_COLORS[cls]).copy(alpha = PILL_TINT).compositeOver(surface)
            check("class $cls in its pill on $name, dark $dark", text, pill)
        }
    }

    @Test
    fun theAccentErrorsAndQuietTextRead() {
        for (dark in listOf(false, true)) {
            val s = brandColors(dark)
            for ((name, surface) in surfaces(s)) {
                check("accent on $name, dark $dark", TextTones.accent(dark), surface)
                check("error on $name, dark $dark", s.error, surface)
                check("quiet text on $name, dark $dark", s.onSurfaceVariant, surface)
            }
            check("filled buttons, dark $dark", s.onPrimary, s.primary)
            check("filled red buttons, dark $dark", s.onError, s.error)
        }
    }

    /** What is filled with the accent stays blue with white text, in dark too. */
    @Test
    fun filledButtonsAreBlueInBothThemes() {
        assertEquals(Brand.RadarBlue, brandColors(true).primary)
        assertEquals(Brand.BrandBlue, brandColors(false).primary)
        for (dark in listOf(false, true)) assertEquals(Color.White, brandColors(dark).onPrimary)
        check("white on Radar Blue", Color.White, Brand.RadarBlue)
        check("white on Brand Blue", Color.White, Brand.BrandBlue)
    }

    @Test
    fun textOnTheBlueScreensAndOnWhiteReads() {
        check("quiet on blue", TextTones.BlueSoft, Brand.RadarBlue)
        check("a warning on blue", TextTones.BlueWarning, Brand.RadarBlue)
        for (cls in 0..3) check("the trip's image, class $cls", Color(TextTones.onWhite(cls)), Color.White)
    }

    /** What was wrong: the map's red as text was under 3:1 on a dark sheet. */
    @Test
    fun theMapsColoursAreNotForText() {
        assertTrue(contrast(Color(DELAY_COLORS[2]), brandColors(true).surfaceContainerLow) < 3.0)
    }
}
