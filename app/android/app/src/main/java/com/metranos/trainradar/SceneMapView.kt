package com.metranos.trainradar

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.view.View
import android.view.animation.LinearInterpolator
import android.util.Log
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.GoogleMapOptions
import com.google.android.gms.maps.MapView
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.MapStyleOptions

/**
 * Google's map with #255's renderers over it, for the native screens
 * (docs/plan-native-android.md, step N2): a MapView, the lines drawn into
 * its tiles (SceneTiles) and the points on a canvas above it (SceneOverlay),
 * as NativeMapPlugin draws the web app's layers, but fed natively. One
 * FrameLayout, so touches the canvas doesn't take reach the map.
 *
 * The map's display only (no Places, Directions or other Google data); no
 * location layer.
 */
class SceneMapView(context: Context, start: CameraPosition) : FrameLayout(context), DefaultLifecycleObserver {
    private val images = SceneImages().also(NativeIcons::install)
    private val mapView: MapView
    private val overlay = SceneOverlay(context, images)
    private val ping = PingView(context)
    private var map: GoogleMap? = null
    private var tiles: SceneTiles? = null
    private val layers = LinkedHashMap<String, Scene.Layer>()
    private var satellite = false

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

    init {
        val opts = GoogleMapOptions()
            .camera(start)
            .compassEnabled(false)
            .mapToolbarEnabled(false)
            .zoomControlsEnabled(false)
            .rotateGesturesEnabled(false)
            .minZoomPreference(3f)
            .maxZoomPreference(21f)
        mapView = MapView(context, opts)
        mapView.onCreate(null)
        addView(mapView, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(overlay, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(ping, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        mapView.getMapAsync { m ->
            map = m
            // As NativeMapPlugin: styled from JSON, not a cloud Map ID.
            try {
                if (!m.setMapStyle(MapStyleOptions.loadRawResourceStyle(context, R.raw.google_map_style))) Log.w(TAG, "map style not applied")
            } catch (e: android.content.res.Resources.NotFoundException) {
                Log.w(TAG, "map style missing", e)
            }
            m.isIndoorEnabled = false
            m.uiSettings.isMyLocationButtonEnabled = false
            m.uiSettings.isIndoorLevelPickerEnabled = false
            m.mapType = if (satellite) GoogleMap.MAP_TYPE_HYBRID else GoogleMap.MAP_TYPE_NORMAL
            overlay.setMap(m)
            ping.map = m
            tiles = SceneTiles(m).also { t -> layers.values.filter { it.mode == "tile" }.forEach(t::put) }
            m.setOnCameraMoveListener {
                overlay.invalidate()
                ping.invalidate()
            }
            m.setOnCameraIdleListener {
                overlay.cameraIdle()
                tiles?.zoomed(m.cameraPosition.zoom.toDouble())
                overlay.invalidate()
                val b = m.projection.visibleRegion.latLngBounds
                onViewBounds(doubleArrayOf(b.southwest.longitude, b.southwest.latitude, b.northeast.longitude, b.northeast.latitude, m.cameraPosition.zoom - 1.0))
            }
            m.setOnMapClickListener(::tapped)
        }
    }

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
        ping.set(if (lat == null || lon == null || !loops) null else LatLng(lat, lon), k)
    }

    /** The buses' layers (NativeScene.buses), or none (Trains mode). */
    fun setBuses(next: List<Scene.Layer>) {
        setLayers(NativeScene.BUS_LAYERS, next)
    }

    /** London's cycle hire docks (NativeScene.bikeDocks), or none. */
    fun setBikes(next: List<Scene.Layer>) {
        setLayers(NativeScene.BIKE_LAYERS, next)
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
                tiles?.remove(id)
            }
        }
        for (l in next) {
            layers[l.id] = l
            if (l.mode == "tile") {
                overlay.put(l) // for taps; drawn by the tiles
                tiles?.put(l)
            } else {
                tiles?.remove(l.id)
                overlay.put(l)
            }
        }
        overlay.invalidate()
    }

    /** Google's satellite imagery with its labels, or the plain map. */
    fun setSatellite(on: Boolean) {
        satellite = on
        map?.mapType = if (on) GoogleMap.MAP_TYPE_HYBRID else GoogleMap.MAP_TYPE_NORMAL
    }

    /** Go to a point, at [googleZoom] or the zoom it is at (null). */
    fun moveTo(lat: Double, lon: Double, googleZoom: Float?) {
        val at = LatLng(lat, lon)
        map?.animateCamera(if (googleZoom == null) CameraUpdateFactory.newLatLng(at) else CameraUpdateFactory.newLatLngZoom(at, googleZoom))
    }

    /** Show a box [south, west, north, east] (a city, a province). */
    fun fitBox(box: DoubleArray) {
        val m = map ?: return
        val bounds = com.google.android.gms.maps.model.LatLngBounds(LatLng(box[0], box[1]), LatLng(box[2], box[3]))
        val pad = (40 * resources.displayMetrics.density).toInt()
        try {
            m.animateCamera(CameraUpdateFactory.newLatLngBounds(bounds, pad))
        } catch (e: IllegalStateException) {
            // Before the map's first layout.
            Log.w(TAG, "fit box", e)
        }
    }

    private fun tapped(at: LatLng) {
        val m = map ?: return
        val p: Point = m.projection.toScreenLocation(at)
        val density = resources.displayMetrics.density
        val hits = overlay.hits(p.x.toFloat(), p.y.toFloat(), 12 * density)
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

    // ---- Lifecycle (the MapView's, from the screen's) -----------------

    override fun onStart(owner: LifecycleOwner) = mapView.onStart()

    override fun onResume(owner: LifecycleOwner) = mapView.onResume()

    override fun onPause(owner: LifecycleOwner) = mapView.onPause()

    override fun onStop(owner: LifecycleOwner) = mapView.onStop()

    override fun onDestroy(owner: LifecycleOwner) {
        ping.set(null, 1.0)
        mapView.onDestroy()
    }

    companion object {
        private const val TAG = "TrainRadarMap"
        private val TRAIN_LAYERS = setOf("selected-ring", "stopped-ring", "trains", "trains-ring", "train-labels")
        private val USER_LAYERS = setOf("user-accuracy", "user")
    }
}

/** The selected train's ping ring, over the overlay; it takes no touches. */
private class PingView(context: Context) : View(context) {
    var map: GoogleMap? = null
    private var at: LatLng? = null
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

    fun set(point: LatLng?, scale: Double) {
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
        val m = map ?: return
        val s = m.projection.toScreenLocation(p)
        val density = resources.displayMetrics.density
        // Scale 0 → 1.8 of the train's ring, alpha 1 → 0.
        val r = (BASE_DP * (0.6 + k) * density * 1.8f * phase).toFloat()
        paint.strokeWidth = 2.5f * density
        paint.alpha = (255 * (1f - phase)).toInt().coerceIn(0, 255)
        canvas.drawCircle(s.x.toFloat(), s.y.toFloat(), r, paint)
    }

    companion object {
        const val PING_MS = 1_200L
        const val BASE_DP = 12.0
    }
}
