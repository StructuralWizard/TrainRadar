package com.metranos.trainradar

import android.content.Context
import android.graphics.Point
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
    private var map: GoogleMap? = null
    private var tiles: SceneTiles? = null
    private val layers = LinkedHashMap<String, Scene.Layer>()
    private var satellite = false

    /** A tap on a train (its key), or on the map elsewhere (null). */
    var onTrainTap: (String?) -> Unit = {}

    /** A tap on a station (its id). */
    var onStationTap: (String) -> Unit = {}

    /** The camera stopped: the view's [west, south, east, north] (the delays-now list follows it). */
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
            tiles = SceneTiles(m).also { t -> layers.values.filter { it.mode == "tile" }.forEach(t::put) }
            m.setOnCameraMoveListener { overlay.invalidate() }
            m.setOnCameraIdleListener {
                overlay.cameraIdle()
                tiles?.zoomed(m.cameraPosition.zoom.toDouble())
                overlay.invalidate()
                val b = m.projection.visibleRegion.latLngBounds
                onViewBounds(doubleArrayOf(b.southwest.longitude, b.southwest.latitude, b.northeast.longitude, b.northeast.latitude))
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

    override fun onDestroy(owner: LifecycleOwner) = mapView.onDestroy()

    companion object {
        private const val TAG = "TrainRadarMap"
        private val TRAIN_LAYERS = setOf("selected-ring", "stopped-ring", "trains", "trains-ring", "train-labels")
        private val USER_LAYERS = setOf("user-accuracy", "user")
    }
}
