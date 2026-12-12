package com.metranos.trainradar.nativeapp.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * TrainRadar's brand colours (docs/design/brand/PROMPT_BRAND_MOTION.md).
 * Radar Blue is for the big brand screens (splash, country picker, search,
 * More); Brand Blue stays the UI accent. Signal green, amber and red are for
 * illustration and motion only: delay pills keep their own accessible colours.
 */
object Brand {
    /** Big brand screens; on dark they stay this blue. */
    val RadarBlue = Color(0xFF2563EB)
    /** The UI accent, unchanged. */
    val BrandBlue = Color(0xFF1D4ED8)
    /** The UI accent as text on dark (web/app.css `--tr-brand` there); fills stay [RadarBlue]. */
    val DarkAccent = Color(0xFF60A5FA)
    val NightLine = Color(0xFF1E3A8A)
    /** The Pro banner. */
    val Navy = Color(0xFF0B1B4D)
    val Headlamp = Color(0xFFFDE047)
    /** Text and line art on white; the cards behind the `_light` drawings on dark. */
    val Ink = Color(0xFF0F172A)

    // Illustration and motion only (Radi's antenna, the ping, the splash dots).
    val SignalGreen = Color(0xFF22C55E)
    val SignalAmber = Color(0xFFF59E0B)
    val SignalRed = Color(0xFFEF4444)
}
