package com.metranos.trainradar

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import androidx.lifecycle.DefaultLifecycleObserver

/**
 * A map with #255's renderers over it, for the native screens
 * (docs/plan-native-android.md, step N2): the lines drawn into tiles and
 * the points on a canvas above (SceneOverlay), fed natively (NativeScene).
 * Two maps can be under them: Google's (SceneMapView) and the app's own,
 * OpenStreetMap's data drawn by MapLibre (OsmMapView), for phones without
 * Google's services and for use offline. What the screens ask of either is
 * here; one FrameLayout, so touches the canvas doesn't take reach the map.
 */
abstract class SceneMap(context: Context) : FrameLayout(context), DefaultLifecycleObserver {
    protected val images = SceneImages().also(NativeIcons::install)
    protected val overlay = SceneOverlay(context, images)
    private val ping = PingView(context)
    protected val layers = LinkedHashMap<String, Scene.Layer>()

    /** A tap on a train (its key), or on the map elsewhere (null). */
    var onTrainTap: (String?) -> Unit = {}

    /** A tap on a station (its id). */
    var onStationTap: (String) -> Unit = {}

    /** A tap on a bus (its id) or a bus stop (its id), while the buses are drawn. */
    var onBusTap: (String) -> Unit = {}
    var onBusStopTap: (String) -> Unit = {}

    /** A tap on a cycle hire dock (its id), while the docks are drawn. */
    var onBikeTap: (String) -> Unit = {}

    /**
     * The camera stopped: the view's [west, south, east, north, zoom] (the
     * delays-now list and the buses follow it); the zoom on MapLibre's
     * scale, Google's less one.
     */
    var onViewBounds: (DoubleArray) -> Unit = {}

    /** The canvas and the ping, over the map's own view (added first by the subclass). */
    protected fun addScene() {
        addView(overlay, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(ping, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    /** Where a place is on screen (pixels), once the map is ready: for the ping. */
    protected fun setProjector(project: (lat: Double, lon: Double) -> PointF?) {
        ping.project = project
    }

    /** The camera moved: the canvas and the ping follow. */
    protected fun cameraMoved() {
        overlay.invalidate()
        ping.invalidate()
    }

    /** A tile-mode layer for the map's tiles, new or sent again; and one gone. */
    protected abstract fun tilesPut(l: Scene.Layer)

    protected abstract fun tilesRemove(id: String)

    private val staticIds = HashSet<String>()

    /** The layers that change rarely (NativeScene: track, lines, stations), already filtered. */
    fun setStatic(all: List<Scene.Layer>) {
        val owned = HashSet(staticIds).apply { addAll(all.map { it.id }) }
        staticIds.clear()
        staticIds.addAll(owned)
        setLayers(owned, all)
    }

    /**
     * The trains, their arrows, labels and rings (NativeScene.trains), at
     * the size factor [k]; [selected] ringed in blue, stopped ones in red
     * when [stopped].
     */
    fun setTrains(trains: List<SceneTrain>, k: Double, selected: String?, stopped: Boolean) {
        setLayers(TRAIN_LAYERS, NativeScene.trains(trains, k, selected, stopped))
    }

    /**
     * The brand's ping (docs/design/brand/PROMPT_BRAND_MOTION.md, step 8): a
     * ring growing from the selected live train and fading, every 1.2 s.
     * None at [lat] null, or when animations are off ([loops] false): the
     * selected train keeps its still blue ring.
     */
    fun setPing(lat: Double?, lon: Double?, k: Double, loops: Boolean) {
        ping.set(if (lat == null || lon == null || !loops) null else doubleArrayOf(lat, lon), k)
    }

    /** The buses' layers (NativeScene.buses), or none (Trains mode). */
    fun setBuses(next: List<Scene.Layer>) {
        setLayers(NativeScene.BUS_LAYERS, next)
    }

    /** London's cycle hire docks (NativeScene.bikeDocks), or none. */
    fun setBikes(next: List<Scene.Layer>) {
        setLayers(NativeScene.BIKE_LAYERS, next)
    }

    /** The area the docks cover, shaded zoomed out (NativeScene.bikeArea), or none. */
    fun setBikeArea(next: List<Scene.Layer>) {
        setLayers(NativeScene.BIKE_AREA_LAYERS, next)
    }

    /** The user's position, or none. Drawn only. */
    fun setUser(lat: Double?, lon: Double?, accuracyM: Double) {
        setLayers(USER_LAYERS, if (lat == null || lon == null) emptyList() else NativeScene.user(lat, lon, accuracyM))
    }

    /** Replace the layers with these ids ([ids] all the ids this caller owns); the others stay. */
    private fun setLayers(ids: Collection<String>, next: List<Scene.Layer>) {
        val keep = next.associateBy { it.id }
        for (id in ids) {
            if (id !in keep) {
                layers.remove(id)
                overlay.remove(id)
                tilesRemove(id)
            }
        }
        for (l in next) {
            layers[l.id] = l
            if (l.mode == "tile") {
                overlay.put(l) // for taps; drawn by the tiles
                tilesPut(l)
            } else {
                tilesRemove(l.id)
                overlay.put(l)
            }
        }
        overlay.invalidate()
    }

    /** Satellite imagery with its labels, or the plain map (Google's map only). */
    abstract fun setSatellite(on: Boolean)

    /** Go to a point, at [googleZoom] or the zoom it is at (null). */
    abstract fun moveTo(lat: Double, lon: Double, googleZoom: Float?)

    /** Show a box [south, west, north, east] (a city, a province). */
    abstract fun fitBox(box: DoubleArray)

    /** A tap at a screen point (pixels): a bus, a stop, a dock, a train or a station under it, or none. */
    protected fun tappedAt(x: Float, y: Float) {
        val density = resources.displayMetrics.density
        val hits = overlay.hits(x, y, 12 * density)
        // Buses and their stops first, while they are drawn.
        for ((layer, tap) in listOf("buses" to onBusTap, "bus-stops" to onBusStopTap, "bike-docks" to onBikeTap)) {
            for (h in hits) {
                if (h.layer != layer) continue
                val id = layers[layer]?.keys?.getOrNull(h.index)
                if (!id.isNullOrEmpty()) {
                    tap(id)
                    return
                }
            }
        }
        // Trains first, then stations (their discs; labels name them, they aren't targets).
        for (h in hits) {
            if (h.layer !in TRAIN_LAYERS) continue
            val key = layers[h.layer]?.keys?.getOrNull(h.index)
            if (!key.isNullOrEmpty()) {
                onTrainTap(key)
                return
            }
        }
        for (h in hits) {
            if (h.layer !in NativeScene.STATION_LAYERS) continue
            val id = layers[h.layer]?.keys?.getOrNull(h.index)
            if (!id.isNullOrEmpty()) {
                onStationTap(id)
                return
            }
        }
        onTrainTap(null)
    }

    /** The ping stops with the screen. */
    protected fun stopPing() = ping.set(null, 1.0)

    companion object {
        private val TRAIN_LAYERS = setOf("selected-ring", "stopped-ring", "trains", "trains-ring", "train-labels")
        private val USER_LAYERS = setOf("user-accuracy", "user")

        /**
         * Whether [box] is [south, west, north, east] on the globe, the right
         * way round: a region whose source came out empty is published with an
         * inside-out box, and Google's map throws on one.
         */
        fun isBox(box: DoubleArray): Boolean =
            box.size == 4 && box.all { it.isFinite() } && box[0] >= -90.0 && box[2] <= 90.0 && box[0] <= box[2] &&
                box[1] >= -180.0 && box[3] <= 180.0 && box[1] <= box[3]
    }
}

/** The selected train's ping ring, over the overlay; it takes no touches. */
private class PingView(context: Context) : View(context) {
    var project: ((Double, Double) -> PointF?)? = null
    private var at: DoubleArray? = null
    private var k = 1.0
    private var phase = 0f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFF2563EB.toInt() // Radar Blue
    }
    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = PING_MS
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun set(point: DoubleArray?, scale: Double) {
        at = point
        k = scale
        if (point == null) {
            animator.cancel()
            invalidate()
        } else if (!animator.isStarted) {
            animator.start()
        }
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val p = at ?: return
        val s = project?.invoke(p[0], p[1]) ?: return
        val density = resources.displayMetrics.density
        // Scale 0 → 1.8 of the train's ring, alpha 1 → 0.
        val r = (BASE_DP * (0.6 + k) * density * 1.8f * phase).toFloat()
        paint.strokeWidth = 2.5f * density
        paint.alpha = (255 * (1f - phase)).toInt().coerceIn(0, 255)
        canvas.drawCircle(s.x, s.y, r, paint)
    }

    companion object {
        const val PING_MS = 1_200L
        const val BASE_DP = 12.0
    }
}
