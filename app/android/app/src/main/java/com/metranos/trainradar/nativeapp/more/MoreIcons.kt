package com.metranos.trainradar.nativeapp.more

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * More's icons: web/js/icons.js's (24 × 24, round 2-unit strokes), so both
 * apps draw the same ones. Circles and rounded rectangles as paths.
 */
object MoreIcons {
    private fun circle(cx: Float, cy: Float, r: Float) = "M${cx - r} ${cy}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-2 * r} 0z"

    private fun icon(name: String, vararg paths: String): ImageVector {
        val b = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        for (d in paths) {
            b.addPath(
                pathData = addPathNodes(d),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
        return b.build()
    }

    val globe by lazy {
        icon("globe", circle(12f, 12f, 9f), "M3 12h18M12 3c2.5 2.6 3.8 5.6 3.8 9s-1.3 6.4-3.8 9c-2.5-2.6-3.8-5.6-3.8-9S9.5 5.6 12 3z")
    }
    val settings by lazy {
        icon(
            "settings",
            circle(12f, 12f, 3f),
            "M19.4 15a1.7 1.7 0 0 0 .3 1.8l.1.1a2 2 0 1 1-2.8 2.8l-.1-.1a1.7 1.7 0 0 0-1.8-.3 1.7 1.7 0 0 0-1 1.5V21a2 2 0 1 1-4 0v-.1a1.7 1.7 0 0 0-1.1-1.5 1.7 1.7 0 0 0-1.8.3l-.1.1a2 2 0 1 1-2.8-2.8l.1-.1a1.7 1.7 0 0 0 .3-1.8 1.7 1.7 0 0 0-1.5-1H3a2 2 0 1 1 0-4h.1a1.7 1.7 0 0 0 1.5-1.1 1.7 1.7 0 0 0-.3-1.8l-.1-.1a2 2 0 1 1 2.8-2.8l.1.1a1.7 1.7 0 0 0 1.8.3H9a1.7 1.7 0 0 0 1-1.5V3a2 2 0 1 1 4 0v.1a1.7 1.7 0 0 0 1 1.5 1.7 1.7 0 0 0 1.8-.3l.1-.1a2 2 0 1 1 2.8 2.8l-.1.1a1.7 1.7 0 0 0-.3 1.8V9a1.7 1.7 0 0 0 1.5 1H21a2 2 0 1 1 0 4h-.1a1.7 1.7 0 0 0-1.5 1z",
        )
    }
    val swap by lazy { icon("swap", "M7 4v16M3 8l4-4 4 4M17 20V4M13 16l4 4 4-4") }
    val train by lazy {
        icon("train", "M9 3h6a3 3 0 0 1 3 3v8a3 3 0 0 1-3 3H9a3 3 0 0 1-3-3V6a3 3 0 0 1 3-3z", "M6 11h12M9.5 14h.01M14.5 14h.01M8 17l-2 4M16 17l2 4")
    }
    val map by lazy { icon("map", "M9 4L3 6v14l6-2 6 2 6-2V4l-6 2-6-2z", "M9 4v14M15 6v14") }
    val info by lazy { icon("info", circle(12f, 12f, 9f), "M12 11v5M12 8v.5") }
    val message by lazy { icon("message", "M4 5h16v11H9l-5 4V5z", "M8 9h8M8 12h5") }
    val star by lazy { icon("star", "M12 3l2.8 5.7 6.2.9-4.5 4.4 1 6.2L12 17.3 6.5 20.2l1-6.2L3 9.6l6.2-.9L12 3z") }
    val chevronRight by lazy { icon("chevronRight", "M9 6l6 6-6 6") }
    val chevronLeft by lazy { icon("chevronLeft", "M15 18l-6-6 6-6") }
    val arrowUpRight by lazy { icon("arrowUpRight", "M7 17L17 7M9 7h8v8") }
    val more by lazy { icon("menu", "M4 7h16M4 12h16M4 17h16") }
    val suitcase by lazy { icon("suitcase", "M4 8h16v11H4V8z", "M9 8V5h6v3") }
    val replay by lazy { icon("replay", "M4 12a8 8 0 1 0 2.5-5.8", "M4 4v5h5", "M12 8v4l3 2") }
    val chart by lazy { icon("chart", "M4 20V10M10 20V4M16 20v-7M22 20H2") }
    val bell by lazy { icon("bell", "M6 16V11a6 6 0 0 1 12 0v5l2 2H4l2-2z", "M10 20a2 2 0 0 0 4 0") }
}
