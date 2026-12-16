package com.metranos.trainradar

import android.content.Context
import android.graphics.PointF
import android.util.Log
import android.view.ViewGroup
import androidx.lifecycle.LifecycleOwner
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

/**
 * The app's own map under the native screens' layers (SceneMap):
 * OpenStreetMap's data, drawn by MapLibre with the style the website uses
 * (OpenFreeMap's, free vector tiles with no key). For phones without
 * Google's services, for use offline, and for whoever prefers it.
 *
 * Offline the style and its tiles come from what MapLibre kept of earlier
 * visits; where there is nothing, a plain background, and the app's own
 * lines, stations and trains over it, which need no connection.
 *
 * MapLibre sends nothing but the requests for the style and its tiles; no
 * location layer.
 */
class OsmMapView(context: Context, lat: Double, lon: Double, googleZoom: Float, private val styleUrl: String) : SceneMap(context) {
    private val mapView: MapView
    private var map: MapLibreMap? = null
    private val tiles = SceneTileView(context)

    init {
        MapLibre.getInstance(context)
        val opts = MapLibreMapOptions.createFromAttributes(context)
            // MapLibre's zoom is Google's less one.
            .camera(CameraPosition.Builder().target(LatLng(lat, lon)).zoom(googleZoom - 1.0).build())
            .compassEnabled(false)
            .rotateGesturesEnabled(false)
            .tiltGesturesEnabled(false)
            .logoEnabled(false)
            // The "i" with the map data's credits (OpenStreetMap, OpenFreeMap) stays.
            .attributionEnabled(true)
            .minZoomPreference(2.0)
            .maxZoomPreference(20.0)
            .textureMode(true)
        mapView = MapView(context, opts)
        mapView.onCreate(null)
        addView(mapView, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(tiles, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addScene()
        // No style to be had (offline, nothing kept): a plain background.
        mapView.addOnDidFailLoadingMapListener { why ->
            Log.w(TAG, "style not loaded: $why")
            map?.setStyle(Style.Builder().fromJson(PLAIN_STYLE))
        }
        mapView.getMapAsync { m ->
            map = m
            m.setStyle(Style.Builder().fromUri(styleUrl))
            val camera = object : SceneCamera {
                override fun googleZoom() = m.cameraPosition.zoom + 1.0

                override fun at(x: Int, y: Int): DoubleArray {
                    val ll = m.projection.fromScreenLocation(PointF(x.toFloat(), y.toFloat()))
                    return doubleArrayOf(ll.latitude, ll.longitude)
                }
            }
            overlay.setCamera(camera)
            val project = { la: Double, lo: Double -> m.projection.toScreenLocation(LatLng(la, lo)) }
            setProjector(project)
            tiles.project = project
            tiles.camera = {
                val b = m.projection.visibleRegion.latLngBounds
                doubleArrayOf(m.cameraPosition.zoom + 1.0, b.longitudeWest, b.latitudeSouth, b.longitudeEast, b.latitudeNorth)
            }
            m.addOnCameraMoveListener {
                cameraMoved()
                tiles.invalidate()
            }
            m.addOnCameraIdleListener {
                overlay.cameraIdle()
                tiles.zoomed(m.cameraPosition.zoom + 1.0)
                overlay.invalidate()
                val b = m.projection.visibleRegion.latLngBounds
                onViewBounds(doubleArrayOf(b.longitudeWest, b.latitudeSouth, b.longitudeEast, b.latitudeNorth, m.cameraPosition.zoom))
            }
            m.addOnMapClickListener { at ->
                val p = m.projection.toScreenLocation(at)
                tappedAt(p.x, p.y)
                true
            }
            tiles.zoomed(m.cameraPosition.zoom + 1.0)
        }
    }

    override fun tilesPut(l: Scene.Layer) = tiles.put(l)

    override fun tilesRemove(id: String) = tiles.remove(id)

    /** Satellite imagery is Google's: nothing to switch here. */
    override fun setSatellite(on: Boolean) = Unit

    override fun moveTo(lat: Double, lon: Double, googleZoom: Float?) {
        val at = LatLng(lat, lon)
        map?.animateCamera(if (googleZoom == null) CameraUpdateFactory.newLatLng(at) else CameraUpdateFactory.newLatLngZoom(at, googleZoom - 1.0))
    }

    override fun fitBox(box: DoubleArray) {
        val m = map ?: return
        if (!isBox(box)) return
        val bounds = LatLngBounds.Builder().include(LatLng(box[0], box[1])).include(LatLng(box[2], box[3])).build()
        val pad = (40 * resources.displayMetrics.density).toInt()
        try {
            m.animateCamera(CameraUpdateFactory.newLatLngBounds(bounds, pad))
        } catch (e: RuntimeException) {
            // Before the map's first layout, or a box of no size.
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
        tiles.close()
        mapView.onDestroy()
    }

    companion object {
        private const val TAG = "TrainRadarMap"

        /** The website's style (web/js/config.js `style`): OpenFreeMap's Positron. */
        const val STYLE_URL = "https://tiles.openfreemap.org/styles/positron"

        /** With no style to be had: the map's land colour, and the app's own layers over it. */
        private const val PLAIN_STYLE = """{"version":8,"sources":{},"layers":[{"id":"background","type":"background","paint":{"background-color":"#f2f3f0"}}]}"""
    }
}
