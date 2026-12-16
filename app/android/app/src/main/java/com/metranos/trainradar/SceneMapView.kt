package com.metranos.trainradar

import android.content.Context
import android.graphics.PointF
import android.util.Log
import android.view.ViewGroup
import androidx.lifecycle.LifecycleOwner
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.GoogleMapOptions
import com.google.android.gms.maps.MapView
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.MapStyleOptions

/**
 * Google's map under the native screens' layers (SceneMap): a MapView, the
 * lines drawn into its tile overlays (SceneTiles) and the points on the
 * canvas above it, as the WebView app's map plugin drew the web app's layers.
 *
 * The map's display only (no Places, Directions or other Google data); no
 * location layer.
 */
class SceneMapView(context: Context, lat: Double, lon: Double, googleZoom: Float) : SceneMap(context) {
    private val mapView: MapView
    private var map: GoogleMap? = null
    private var tiles: SceneTiles? = null
    private var satellite = false

    init {
        val opts = GoogleMapOptions()
            .camera(CameraPosition.fromLatLngZoom(LatLng(lat, lon), googleZoom))
            .compassEnabled(false)
            .mapToolbarEnabled(false)
            .zoomControlsEnabled(false)
            .rotateGesturesEnabled(false)
            .minZoomPreference(3f)
            .maxZoomPreference(21f)
        mapView = MapView(context, opts)
        mapView.onCreate(null)
        addView(mapView, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addScene()
        mapView.getMapAsync { m ->
            map = m
            // Styled from JSON, not a cloud Map ID.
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
            setProjector { la, lo -> m.projection.toScreenLocation(LatLng(la, lo)).let { PointF(it.x.toFloat(), it.y.toFloat()) } }
            tiles = SceneTiles(m).also { t -> layers.values.filter { it.mode == "tile" }.forEach(t::put) }
            m.setOnCameraMoveListener { cameraMoved() }
            m.setOnCameraIdleListener {
                overlay.cameraIdle()
                tiles?.zoomed(m.cameraPosition.zoom.toDouble())
                overlay.invalidate()
                val b = m.projection.visibleRegion.latLngBounds
                onViewBounds(doubleArrayOf(b.southwest.longitude, b.southwest.latitude, b.northeast.longitude, b.northeast.latitude, m.cameraPosition.zoom - 1.0))
            }
            m.setOnMapClickListener { at ->
                val p = m.projection.toScreenLocation(at)
                tappedAt(p.x.toFloat(), p.y.toFloat())
            }
        }
    }

    override fun tilesPut(l: Scene.Layer) {
        tiles?.put(l)
    }

    override fun tilesRemove(id: String) {
        tiles?.remove(id)
    }

    /** Google's satellite imagery with its labels, or the plain map. */
    override fun setSatellite(on: Boolean) {
        satellite = on
        map?.mapType = if (on) GoogleMap.MAP_TYPE_HYBRID else GoogleMap.MAP_TYPE_NORMAL
    }

    override fun moveTo(lat: Double, lon: Double, googleZoom: Float?) {
        val at = LatLng(lat, lon)
        map?.animateCamera(if (googleZoom == null) CameraUpdateFactory.newLatLng(at) else CameraUpdateFactory.newLatLngZoom(at, googleZoom))
    }

    override fun fitBox(box: DoubleArray) {
        val m = map ?: return
        if (!isBox(box)) return
        val bounds = com.google.android.gms.maps.model.LatLngBounds(LatLng(box[0], box[1]), LatLng(box[2], box[3]))
        val pad = (40 * resources.displayMetrics.density).toInt()
        try {
            m.animateCamera(CameraUpdateFactory.newLatLngBounds(bounds, pad))
        } catch (e: IllegalStateException) {
            // Before the map's first layout.
            Log.w(TAG, "fit box", e)
        }
    }

    // ---- Lifecycle (the MapView's, from the screen's) -----------------

    override fun onStart(owner: LifecycleOwner) = mapView.onStart()

    override fun onResume(owner: LifecycleOwner) = mapView.onResume()

    override fun onPause(owner: LifecycleOwner) = mapView.onPause()

    override fun onStop(owner: LifecycleOwner) = mapView.onStop()

    override fun onDestroy(owner: LifecycleOwner) {
        stopPing()
        mapView.onDestroy()
    }

    private companion object {
        const val TAG = "TrainRadarMap"
    }
}
