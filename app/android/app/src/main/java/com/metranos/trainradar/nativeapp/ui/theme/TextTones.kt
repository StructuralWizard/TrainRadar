package com.metranos.trainradar.nativeapp.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

/**
 * The colours of text that says how late a train is (web/app.css
 * `--tr-ontime-text` and the others): darker than the map's dots on a light
 * screen, pale on a dark one, at least 4.5:1 on every surface either way
 * (TextTonesTest computes it). The dots and the map keep DELAY_COLORS.
 */
object TextTones {
    /** On time, 5–14 minutes, 15 or more, no data. */
    private val LIGHT = longArrayOf(0xFF166534, 0xFF9A3412, 0xFF991B1B, 0xFF475569)
    private val DARK = longArrayOf(0xFF86EFAC, 0xFFFDBA74, 0xFFFCA5A5, 0xFF94A3B8)

    fun delay(cls: Int, dark: Boolean): Color = Color((if (dark) DARK else LIGHT)[cls.coerceIn(0, 3)])

    /** The same as Android's colour numbers, for what is drawn on white whatever the theme (the trip's image). */
    fun onWhite(cls: Int): Int = LIGHT[cls.coerceIn(0, 3)].toInt()

    /** Links, text buttons and other text in the accent's colour. */
    fun accent(dark: Boolean): Color = if (dark) Brand.DarkAccent else Brand.BrandBlue

    /** Quieter text on [Brand.RadarBlue], and a warning there. */
    val BlueSoft = Color.White.copy(alpha = 0.92f)
    val BlueWarning = Color(0xFFFEF3C7)
}

/** The accent as text in the theme shown; what is filled with it takes `colorScheme.primary`. */
@Composable
@ReadOnlyComposable
fun accentTextColor(): Color = TextTones.accent(isSystemInDarkTheme())

/** Material's text button in the accent's text colour: screens import this one. */
@Composable
fun TextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: ButtonColors = ButtonDefaults.textButtonColors(contentColor = accentTextColor()),
    contentPadding: PaddingValues = ButtonDefaults.TextButtonContentPadding,
    content: @Composable RowScope.() -> Unit,
) = androidx.compose.material3.TextButton(onClick, modifier, enabled, colors = colors, contentPadding = contentPadding, content = content)

/** The text colour of delay class [cls] in the theme shown. */
@Composable
@ReadOnlyComposable
fun delayTextColor(cls: Int): Color = TextTones.delay(cls, isSystemInDarkTheme())
