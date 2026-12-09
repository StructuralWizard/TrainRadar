package com.metranos.trainradar.nativeapp.ui

import com.metranos.trainradar.LayerMatrix
import com.metranos.trainradar.Scene
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** One train on the native map, whatever placed it (the engine, or the feed's GPS fix). */
data class MapTrain(
    /** Stable while the train is drawn; what a tap selects. */
    val key: String,
    val lat: Double,
    val lon: Double,
    /** 0 on time, 1 5–14 min, 2 15+ or cancelled, 3 no data or timetable only. */
    val delayClass: Int,
    /** For the list (no map): "Train 141 · C1". Empty when not needed. */
    val label: String = "",
    /** For the list: the delay's text. */
    val detail: String = "",
    /** Degrees from north (the heading arrow), null when unknown. */
    val bearing: Float? = null,
    /** The map's label beside the train from zoom 11 ("C5 · +3"), null for none. */
    val chip: String? = null,
    /** The engine's flags (stopped rings), 0 when not the engine's. */
    val flags: Int = 0,
)

/** What the screen draws. */
data class MapUi(
    val trains: List<MapTrain> = emptyList(),
    /** When the live data last changed (ms), 0 before the first. */
    val updatedAtMs: Long = 0,
    val loading: Boolean = true,
    /** The last read failed; the screen says it is trying again. */
    val offline: Boolean = false,
    /** The data couldn't be loaded at all (nothing to show). */
    val failed: Boolean = false,
)

/** A tapped train's card. */
data class TrainCard(val title: String, val lines: List<String>)

/** Where the map opens: the web app's view of the country (country.js center and zoom). */
data class CameraStart(val lat: Double, val lon: Double, val zoom: Float) {
    companion object {
        /** Spain, as the web app opens it. */
        val SPAIN = CameraStart(40.2, -3.7, 5.7f)

        /** Google's zoom is MapLibre's plus one; half a level less fits the native screen's map. */
        fun fromWeb(lat: Double, lon: Double, maplibreZoom: Double): CameraStart = CameraStart(lat, lon, (maplibreZoom + 0.5).toFloat())
    }
}

private val NO_LAYERS = MutableStateFlow<List<Scene.Layer>>(emptyList())
private val NO_NEAR = MutableStateFlow<NearUi?>(null)

/** What the screen needs from a view model. */
interface TrainMapModel {
    val ui: StateFlow<MapUi>
    val card: StateFlow<TrainCard?>

    /** The map's layers that change rarely: track, lines, stations (NativeScene). */
    val layers: StateFlow<List<Scene.Layer>> get() = NO_LAYERS

    /** Near you, while "My location" is on. */
    val near: StateFlow<NearUi?> get() = NO_NEAR

    /** The layer matrix and the timetable-only switch changed. */
    fun setMatrix(m: LayerMatrix, scheduled: Boolean) {}

    /** A fix of the user's (only ever kept on the phone). */
    fun onFix(lat: Double, lon: Double, accuracyM: Double) {}

    /** "My location" turned off: forget the fixes. */
    fun locationOff() {}

    /** A train tapped (its [MapTrain.key]), or null to close the card. */
    fun select(key: String?)

    /** Reads data while the screen is visible; cancelled when it isn't. */
    suspend fun run()
}
