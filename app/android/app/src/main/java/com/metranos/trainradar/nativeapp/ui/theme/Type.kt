package com.metranos.trainradar.nativeapp.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.metranos.trainradar.R

/**
 * The brand's type (docs/design/brand/PROMPT_BRAND_MOTION.md): Nunito 800/900
 * for display (screen titles on blue, tiles, stats, Radi's captions), Inter
 * for all UI text and numbers, as on the web. Both are Google Fonts' variable
 * files in res/font (OFL 1.1; the licences are in assets/licenses), bundled
 * so they work offline and draw the same in screenshot tests.
 */
@OptIn(ExperimentalTextApi::class)
object BrandType {
    private fun weight(w: Int) = FontVariation.Settings(FontVariation.weight(w))

    val Nunito = FontFamily(
        Font(R.font.nunito, FontWeight.ExtraBold, variationSettings = weight(800)),
        Font(R.font.nunito, FontWeight.Black, variationSettings = weight(900)),
    )

    val Inter = FontFamily(
        Font(R.font.inter, FontWeight.Normal, variationSettings = weight(400)),
        Font(R.font.inter, FontWeight.Medium, variationSettings = weight(500)),
        Font(R.font.inter, FontWeight.SemiBold, variationSettings = weight(600)),
        Font(R.font.inter, FontWeight.Bold, variationSettings = weight(700)),
    )

    /** Inter's tabular figures, for times, delays and counts that line up. */
    const val TABULAR = "tnum"

    /** A big title on a Radar Blue screen ("Pick a country"). */
    val screenTitle = TextStyle(fontFamily = Nunito, fontWeight = FontWeight.Black, fontSize = 30.sp, lineHeight = 34.sp)

    /** Tiles, stats and Radi's captions. */
    val tile = TextStyle(fontFamily = Nunito, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp, lineHeight = 20.sp)

    /** A stat's number (the year card's trips, minutes, km). */
    val stat = TextStyle(fontFamily = Nunito, fontWeight = FontWeight.Black, fontSize = 28.sp, lineHeight = 32.sp)

    /**
     * Material's type scale on the brand's families: display and headline in
     * Nunito, everything else in Inter (body and label with tabular figures).
     */
    fun typography(base: Typography = Typography()): Typography {
        fun TextStyle.nunito(w: FontWeight) = copy(fontFamily = Nunito, fontWeight = w)
        fun TextStyle.inter(tabular: Boolean = false) =
            copy(fontFamily = Inter, fontFeatureSettings = if (tabular) TABULAR else fontFeatureSettings)
        return base.copy(
            displayLarge = base.displayLarge.nunito(FontWeight.Black),
            displayMedium = base.displayMedium.nunito(FontWeight.Black),
            displaySmall = base.displaySmall.nunito(FontWeight.Black),
            headlineLarge = base.headlineLarge.nunito(FontWeight.ExtraBold),
            headlineMedium = base.headlineMedium.nunito(FontWeight.ExtraBold),
            headlineSmall = base.headlineSmall.nunito(FontWeight.ExtraBold),
            titleLarge = base.titleLarge.inter(),
            titleMedium = base.titleMedium.inter(),
            titleSmall = base.titleSmall.inter(),
            bodyLarge = base.bodyLarge.inter(tabular = true),
            bodyMedium = base.bodyMedium.inter(tabular = true),
            bodySmall = base.bodySmall.inter(tabular = true),
            labelLarge = base.labelLarge.inter(tabular = true),
            labelMedium = base.labelMedium.inter(tabular = true),
            labelSmall = base.labelSmall.inter(tabular = true),
        )
    }
}

/**
 * The brand's colours for each theme. `primary` is for what is filled with
 * the accent (buttons, "New", switches), white on blue in both; accent text
 * takes [accentTextColor], as Radar Blue is hard to read on dark.
 */
fun brandColors(dark: Boolean): ColorScheme = if (dark) {
    darkColorScheme(primary = Brand.RadarBlue, onPrimary = Color.White, secondary = Brand.Headlamp)
} else {
    lightColorScheme(primary = Brand.BrandBlue, onPrimary = Color.White, secondary = Brand.NightLine)
}

/**
 * The native app's brand theme: the system's light or dark colours with the
 * brand blue as accent, the brand type, and the motion that follows "Remove
 * animations". Screens move onto it one by one, with their brand step
 * (docs/plan-native-android.md, "Brand and motion, step by step").
 */
@Composable
fun BrandTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = brandColors(dark), typography = BrandType.typography()) {
        ProvideMotion(content)
    }
}
