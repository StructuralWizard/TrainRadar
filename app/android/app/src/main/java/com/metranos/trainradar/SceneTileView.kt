package com.metranos.trainradar

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.View
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sinh

/**
 * The tile-mode layers (the network's track, its lines, bus lines, country
 * outlines) over the app's own map (OsmMapView), which has no tile overlays
 * to give them to as Google's has. The same tiles SceneTiles draws for
 * Google's map (SceneTiles.render), drawn here in the background, kept, and
 * laid on a canvas where the map's projection puts their corners: they
 * follow every gesture, stretched until the map stops and they are drawn
 * again for the zoom it stopped at. The map is neither turned nor tilted.
 * It takes no touches.
 */
internal class SceneTileView(context: Context) : View(context) {
    /** Where a place is on screen (pixels), once the map is ready. */
    var project: ((lat: Double, lon: Double) -> PointF?)? = null

    /** The map's zoom on Google's scale and its view [west, south, east, north], or null before it is ready. */
    var camera: (() -> DoubleArray?)? = null

    private val ui = Handler(Looper.getMainLooper())
    private val worker = Executors.newFixedThreadPool(2)
    private var layers: List<Scene.Layer> = emptyList()

    /** Bumped when a layer changes: tiles drawn before are stale (shown until their successors are ready). */
    private var generation = 0

    /** Google's zoom the tiles are drawn for (quarter steps); NaN until the map first stops. */
    private var shown = Double.NaN
    private val pending = HashSet<String>()

    /** About 32 tiles of 512 × 512 (1 MB each): a phone's screen takes 8 to 15. */
    private val cache = object : LruCache<String, Entry>(32) {}
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val rect = RectF()

    private class Entry(val x: Int, val y: Int, val z: Int, val generation: Int, val shown: Double, val bitmap: Bitmap?)

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** A tile-mode layer, new or sent again (UI thread). */
    fun put(l: Scene.Layer) {
        layers = (layers.filter { it.id != l.id } + l).sortedBy { it.z }
        changed()
    }

    /** A layer gone (or moved to the canvas). */
    fun remove(id: String) {
        if (layers.none { it.id == id }) return
        layers = layers.filter { it.id != id }
        changed()
    }

    private val bump = Runnable {
        generation++
        invalidate()
    }

    private fun changed() {
        ui.removeCallbacks(bump)
        ui.postDelayed(bump, REDRAW_DELAY_MS)
    }

    /** The map stopped at Google zoom [zoom]: tiles drawn again if the quarter step changed. */
    fun zoomed(zoom: Double) {
        val q = Math.round(zoom * 4) / 4.0
        if (q != shown) shown = q
        invalidate()
    }

    override fun onDetachedFromWindow() {
        ui.removeCallbacks(bump)
        super.onDetachedFromWindow()
    }

    /** The view is going for good. */
    fun close() {
        worker.shutdownNow()
        cache.evictAll()
    }

    override fun onDraw(canvas: Canvas) {
        val project = project ?: return
        val cam = camera?.invoke() ?: return
        if (layers.isEmpty()) return
        val z = floor(if (shown.isNaN()) cam[0] else shown).toInt().coerceIn(0, 22)
        val n = 2.0.pow(z)
        val x0 = floor(mercX(cam[1]) * n).toInt()
        val x1 = floor(mercX(cam[3]) * n).toInt()
        val y0 = floor(mercY(cam[4]) * n).toInt().coerceIn(0, n.toInt() - 1)
        val y1 = floor(mercY(cam[2]) * n).toInt().coerceIn(0, n.toInt() - 1)
        if ((x1 - x0 + 1).toLong() * (y1 - y0 + 1) > MAX_TILES) return
        // Tiles of another zoom level still kept (the map is between two, or
        // its new tiles aren't drawn yet): under this level's, stretched.
        var missing = false
        val wanted = ArrayList<Entry?>()
        for (y in y0..y1) {
            for (x in x0..x1) {
                val wx = Math.floorMod(x, n.toInt())
                val e = cache.get(key(wx, y, z))
                if (e == null || e.generation != generation || e.shown != shown) {
                    request(wx, y, z)
                    if (e == null) missing = true
                }
                wanted.add(e?.let { Entry(x, y, z, it.generation, it.shown, it.bitmap) })
            }
        }
        if (missing) {
            for (e in cache.snapshot().values) {
                if (e.z != z && e.bitmap != null) drawTile(canvas, project, e)
            }
        }
        for (e in wanted) if (e?.bitmap != null) drawTile(canvas, project, e)
    }

    private fun drawTile(canvas: Canvas, project: (Double, Double) -> PointF?, e: Entry) {
        val n = 2.0.pow(e.z)
        val nw = project(latOf(e.y / n), e.x / n * 360.0 - 180.0) ?: return
        val se = project(latOf((e.y + 1) / n), (e.x + 1) / n * 360.0 - 180.0) ?: return
        if (se.x < 0 || se.y < 0 || nw.x > width || nw.y > height) return
        rect.set(nw.x, nw.y, se.x, se.y)
        canvas.drawBitmap(e.bitmap!!, null, rect, paint)
    }

    private fun request(x: Int, y: Int, z: Int) {
        val k = "${key(x, y, z)}@$generation/$shown"
        if (!pending.add(k)) return
        val ls = layers
        val gen = generation
        val at = shown
        try {
            worker.execute {
                val bm = try {
                    SceneTiles.render(ls, x, y, z, at)
                } catch (e: OutOfMemoryError) {
                    null
                }
                ui.post {
                    pending.remove(k)
                    // Only the newest drawing of a tile is kept.
                    if (gen == generation && at == shown) {
                        cache.put(key(x, y, z), Entry(x, y, z, gen, at, bm))
                        invalidate()
                    }
                }
            }
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            pending.remove(k)
        }
    }

    private fun key(x: Int, y: Int, z: Int) = "$z/$x/$y"

    private companion object {
        const val REDRAW_DELAY_MS = 250L

        /** More tiles than a screen can need: the camera isn't settled. */
        const val MAX_TILES = 64

        fun mercX(lon: Double) = (lon + 180.0) / 360.0

        fun mercY(lat: Double): Double {
            val r = Math.toRadians(max(-85.0511, min(85.0511, lat)))
            return (1 - Math.log(Math.tan(r) + 1 / Math.cos(r)) / PI) / 2
        }

        fun latOf(my: Double) = Math.toDegrees(atan(sinh(PI * (1 - 2 * my))))
    }
}
