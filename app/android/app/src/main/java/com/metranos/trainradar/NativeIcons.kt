package com.metranos.trainradar

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import kotlin.math.hypot

/**
 * The native map's icons, as web/js/map.js `addIcons` draws them: shapes on
 * a 48 px grid in a 64 px image (8 px margin), as signed-distance fields
 * (edge at alpha 192, 24 a pixel, SceneImages tints them), pixel ratio 2.
 * The fields are exact distances to the shapes, not a rasteriser's.
 */
object NativeIcons {
    private const val SIZE = 64
    private const val PAD = 8.0

    /** An SDF image's pixels (ARGB, black, the field in the alpha) from a signed distance (inside positive). */
    fun sdf(size: Int = SIZE, distance: (Double, Double) -> Double): IntArray = IntArray(size * size) { i ->
        val x = i % size + 0.5
        val y = i / size + 0.5
        val a = (192 + distance(x, y) * 24).toInt().coerceIn(0, 255)
        a shl 24
    }

    /** "tr-dot": a disc of radius 15 at (24, 24). */
    fun dot(x: Double, y: Double): Double = 15 - hypot(x - (24 + PAD), y - (24 + PAD))

    /** "tr-head": the small arrow drawn on a train's disc, pointing up. */
    private val HEAD = doubleArrayOf(24.0, 12.0, 32.0, 32.0, 24.0, 27.5, 16.0, 32.0)

    fun head(x: Double, y: Double): Double = polygon(HEAD, x - PAD, y - PAD)

    /** Signed distance from (x, y) to a closed polygon (x, y pairs): positive inside. */
    fun polygon(p: DoubleArray, x: Double, y: Double): Double {
        val n = p.size / 2
        var best = Double.MAX_VALUE
        var inside = false
        var j = n - 1
        for (i in 0 until n) {
            val xi = p[2 * i]; val yi = p[2 * i + 1]
            val xj = p[2 * j]; val yj = p[2 * j + 1]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
            best = minOf(best, segment(x, y, xi, yi, xj, yj))
            j = i
        }
        return if (inside) best else -best
    }

    private fun segment(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
        val dx = bx - ax
        val dy = by - ay
        val len = dx * dx + dy * dy
        val t = if (len == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / len).coerceIn(0.0, 1.0)
        return hypot(px - (ax + t * dx), py - (ay + t * dy))
    }

    /** Put the native map's icons in [images]. */
    fun install(images: SceneImages) {
        images.put(NativeScene.ICON_DOT, bitmap(sdf(distance = ::dot)), true, 2f)
        images.put(NativeScene.ICON_HEAD, bitmap(sdf(distance = ::head)), true, 2f)
        // The labels' chip: a dark rounded box, stretched around the text.
        val chip = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE61F2937.toInt() }
        Canvas(chip).drawRoundRect(RectF(0f, 0f, 24f, 24f), 8f, 8f, p)
        images.put(NativeScene.ICON_LABEL, chip, false, 2f)
    }

    private fun bitmap(px: IntArray): Bitmap = Bitmap.createBitmap(px, SIZE, SIZE, Bitmap.Config.ARGB_8888)
}
