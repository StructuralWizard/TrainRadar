package com.metranos.trainradar.nativeapp.ui

import com.metranos.trainradar.LayerMatrix
import com.metranos.trainradar.Scene
import com.metranos.trainradar.nativeapp.plan.DayRun
import com.metranos.trainradar.nativeapp.plan.When
import com.metranos.trainradar.nativeapp.search.PlaceHit
import com.metranos.trainradar.nativeapp.search.SearchUi
import com.metranos.trainradar.nativeapp.search.TrainHit
import com.metranos.trainradar.nativeapp.sheets.StationSheet
import com.metranos.trainradar.nativeapp.sheets.TrainSheet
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

/** The sheet over the map: a train's or a station's; [back] names where "Back" returns. */
sealed interface Detail {
    val back: String?

    /** [key]: the train on the map (its ring), null when it isn't drawn. */
    data class Train(val sheet: TrainSheet, val key: String?, val lat: Double, val lon: Double, override val back: String? = null) : Detail

    /**
     * [arriving]: the "on their way" tab rather than the departures (with a
     * date: the timetable's arrivals). [plan]: the date field, null where
     * plan ahead isn't offered.
     */
    data class Station(val sheet: StationSheet, val arriving: Boolean = false, override val back: String? = null, val plan: When? = null) : Detail

    /** Train [number] on a date, by timetable (plan ahead); [runs] null while loading. */
    data class TrainDay(val number: String, val runs: List<DayRun>?, val plan: When, override val back: String? = null) : Detail
}

/** Where the map should go: a point at a Google zoom, or a box [south, west, north, east]. */
data class Focus(val lat: Double, val lon: Double, val googleZoom: Float, val box: DoubleArray? = null, val seq: Int = 0) {
    override fun equals(other: Any?) = other is Focus && other.seq == seq && other.lat == lat && other.lon == lon && other.googleZoom == googleZoom && (other.box?.contentEquals(box) ?: (box == null))
    override fun hashCode() = seq
}

private val NO_DETAIL = MutableStateFlow<Detail?>(null)
private val NO_SEARCH = MutableStateFlow<SearchUi?>(null)
private val NO_FOCUS = MutableStateFlow<Focus?>(null)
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

    /** A train tapped (its [MapTrain.key]), or null to close the card and the sheet. */
    fun select(key: String?)

    /** The train or station sheet (step N3). */
    val detail: StateFlow<Detail?> get() = NO_DETAIL

    /** The search box's results, null while it is closed. */
    val search: StateFlow<SearchUi?> get() = NO_SEARCH

    /** Where the map should go next (a search hit, a train opened from a sheet). */
    val focus: StateFlow<Focus?> get() = NO_FOCUS

    /** The search box's text, or null to close it. */
    fun search(query: String?) {}

    fun pickTrain(hit: TrainHit) {}

    fun pickPlace(hit: PlaceHit) {}

    /** A station tapped on the map, or picked near you. */
    fun openStation(id: String) {}

    /** A train by its engine index (the trains ahead and behind, on their way to a station). */
    fun openTrain(index: Int) {}

    /** A departure on a station's board. */
    fun openDeparture(tripId: String, number: String) {}

    /** A stop of the train's: its station. */
    fun openStop(name: String, lat: Double, lon: Double) {}

    fun showAllStops() {}

    fun setArriving(arriving: Boolean) {}

    /** "Back to …": the sheet this one was opened from. */
    fun back() {}

    /** The sheet's date and time (plan ahead), or null for now. */
    fun setWhen(ms: Long?) {}

    /** Train [number]'s timetable on another day (from the search). */
    fun openTrainDay(number: String) {}

    /** A stop of a train on a date: its station's board from just before [depSecs]. */
    fun openDayStop(id: String, depSecs: Long) {}

    /** Reads data while the screen is visible; cancelled when it isn't. */
    suspend fun run()
}
