package com.metranos.trainradar.nativeapp.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metranos.trainradar.LayerMatrix
import com.metranos.trainradar.NativeScene
import com.metranos.trainradar.SceneTrain
import com.metranos.trainradar.NativeTexts
import com.metranos.trainradar.Scene
import com.metranos.trainradar.nativeapp.engine.EngineFeeds
import com.metranos.trainradar.nativeapp.engine.FeedSink
import com.metranos.trainradar.nativeapp.engine.RefData
import com.metranos.trainradar.nativeapp.engine.RefDataLoader
import com.metranos.trainradar.nativeapp.engine.RustEngine
import com.metranos.trainradar.nativeapp.live.FeedSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Position array layout of the engine's `positions()` (web/js/map.js STRIDE, FLAG). */
object Positions {
    const val STRIDE = 6
    const val FLAG_SCHEDULED = 4

    /** The trains in a `positions()` array; [label] gives the list's texts when they're needed. */
    fun trains(p: DoubleArray, label: ((Int) -> Pair<String, String>)? = null): List<MapTrain> {
        val n = p.size / STRIDE
        val out = ArrayList<MapTrain>(n)
        for (i in 0 until n) {
            val lon = p[i * STRIDE]
            val lat = p[i * STRIDE + 1]
            if (lat.isNaN() || lon.isNaN()) continue
            val flags = p[i * STRIDE + 5].toInt()
            val cls = if (flags and FLAG_SCHEDULED != 0) 3 else p[i * STRIDE + 2].toInt().coerceIn(0, 3)
            val (l, d) = label?.invoke(i) ?: ("" to "")
            out += MapTrain(i.toString(), lat, lon, cls, l, d)
        }
        return out
    }
}

/** A train's card from the engine's `trainJson` (the browser popup's fields). */
fun cardFromTrainJson(json: String, tx: NativeTexts): TrainCard? {
    if (json.isBlank() || json == "null") return null
    val o = JSONObject(json)
    val number = o.optString("number")
    val line = o.optString("line").ifEmpty { o.optString("route") }
    val from = o.optString("origin")
    val to = o.optString("destination")
    val delay = if (o.has("delay") && !o.isNull("delay")) o.optInt("delay") else null
    val timetableOnly = o.optBoolean("timetable_only")
    val lines = listOfNotNull(
        if (from.isNotEmpty() || to.isNotEmpty()) listOf(from, to).filter { it.isNotEmpty() }.joinToString(" → ") else null,
        if (timetableOnly && delay == null) tx.noData else delayText(o.optBoolean("canceled"), delay, tx),
        o.optString("platform").takeIf { it.isNotEmpty() && !o.isNull("platform") }?.let(tx::platform),
        o.optString("operator").takeIf { it.isNotEmpty() },
    )
    return TrainCard(tx.train(number) + if (line.isNotEmpty()) " · $line" else "", lines)
}

/** One station near the user. */
data class NearStation(val id: String, val name: String, val lat: Double, val lon: Double, val distanceM: Double)

/** Near you: the user's fix (drawn only), the nearest stations, "Am I on this train?". */
data class NearUi(
    val lat: Double,
    val lon: Double,
    val accuracyM: Double,
    val stations: List<NearStation> = emptyList(),
    /** The match's sentence (web/js/i18n.js onboard*), null before any. */
    val onboard: String? = null,
    /** The matched train's key, to open it. */
    val onboardKey: String? = null,
)

/** The engine's nearestStationsJson. */
fun nearStations(json: String): List<NearStation> {
    val a = JSONArray(json)
    return (0 until a.length()).map {
        val o = a.getJSONObject(it)
        NearStation(o.optString("id"), o.optString("name"), o.optDouble("lat"), o.optDouble("lon"), o.optDouble("distance_m"))
    }
}

/**
 * The engine's onboardJson as the web says it (main.js onboard block): the
 * sentence, and the best candidate's key when it is a match. [titleOf]
 * names a train by its engine index ("Train 2K36 · LM"), [keyOf] gives its key.
 */
fun onboardSentence(json: String, tx: NativeTexts, titleOf: (Int) -> String?, keyOf: (Int) -> String?): Pair<String?, String?> {
    val o = JSONObject(json)
    val cands = o.optJSONArray("candidates") ?: JSONArray()
    val first = cands.optJSONObject(0)
    return when (o.optString("status")) {
        "collecting" -> tx.onboardCollecting(o.optInt("span_secs")) to null
        "stationary" -> tx.onboardStationary to null
        "none" -> tx.onboardNone to null
        "match" -> {
            val i = first?.optInt("index", -1) ?: -1
            val name = titleOf(i) ?: tx.train(first?.optString("number") ?: "")
            tx.onboardMatch(name, tx.confidence(first?.optString("confidence") ?: "low")) to keyOf(i)
        }
        "ambiguous" -> {
            val names = (0 until cands.length()).map { j ->
                val c = cands.getJSONObject(j)
                titleOf(c.optInt("index", -1)) ?: tx.train(c.optString("number"))
            }
            tx.onboardAmbiguous(names.joinToString(", ")) to null
        }
        else -> null to null
    }
}

/**
 * The native map on the engine (steps N1, N2): the country's reference data
 * loaded once, the live feeds read while the screen is visible, and the
 * trains every second from the engine's frame (key, position, heading,
 * label, flags), so they glide along their track between fixes. The track,
 * the lines and the stations are built as layers (NativeScene) once the
 * data has loaded, again when the layer matrix changes, and the lines every
 * 5 minutes. The user's fixes, when "My location" is on, go to the engine
 * only (near you, "Am I on this train?").
 *
 * The engine is only ever called from [engineThread].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class EngineMapViewModel(
    private val country: String,
    private val data: RefDataLoader,
    private val feeds: FeedSource?,
    private val tx: NativeTexts,
    /** "Train and line size" (NativeScene.TRAIN_SIZES). */
    private val sizeFactor: Double = 0.5,
    matrix: LayerMatrix = LayerMatrix.full(LayerMatrix.rowsFor(country, true)),
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel(), TrainMapModel {
    private val engineThread = Dispatchers.IO.limitedParallelism(1)
    private val _ui = MutableStateFlow(MapUi())
    private val _card = MutableStateFlow<TrainCard?>(null)
    private val _layers = MutableStateFlow<List<Scene.Layer>>(emptyList())
    private val _near = MutableStateFlow<NearUi?>(null)
    override val ui: StateFlow<MapUi> = _ui
    override val card: StateFlow<TrainCard?> = _card
    override val layers: StateFlow<List<Scene.Layer>> = _layers
    override val near: StateFlow<NearUi?> = _near

    /** The selected train, by what survives the engine reordering its trains. */
    private var selectedId: Pair<String, String>? = null
    private var engine: RustEngine? = null

    /** The last frame's trains by key and by engine index (a tap gives a key). */
    @Volatile
    private var indexOf: Map<String, Int> = emptyMap()

    @Volatile
    private var keyAt: Map<Int, String> = emptyMap()

    @Volatile
    private var matrix: LayerMatrix = matrix

    @Volatile
    private var showScheduled = true

    // The engine's GeoJSON, kept to rebuild the layers when the matrix changes.
    private var trackJson = ""
    private var linesJson = ""
    private var stationsJson = ""

    private val ready = viewModelScope.async(engineThread) {
        val e = RustEngine(country)
        engine = e
        val m = data.open()
        data.loadStations(e)
        val order = RefData.loadOrder(m)
        val first = RefData.firstCount(m)
        for (r in order.take(first)) data.loadRegion(e, r)
        stationsJson = e.stationsGeojson()
        readLines(e)
        // The rest (Cercanías núcleos, TER areas…) one by one, between
        // frames; then the rail network, which the track is drawn from.
        viewModelScope.launch(engineThread) {
            for (r in order.drop(first)) runCatching { data.loadRegion(e, r) }
            runCatching { data.loadNetwork(e) }
            stationsJson = e.stationsGeojson()
            readLines(e)
        }
        e
    }

    /** Track and lines from the engine (on its thread), then the layers. */
    private fun readLines(e: RustEngine) {
        trackJson = runCatching { e.trackGeojson() }.getOrDefault(trackJson)
        linesJson = runCatching { e.linesGeojson(clock()) }.getOrDefault(linesJson)
        rebuildLayers()
    }

    /** The static layers as the matrix shows them (main.js applyLayerVisibility, drawStations). */
    private fun rebuildLayers() {
        val m = matrix
        val track = if (trackJson.isEmpty()) emptyList() else runCatching { NativeScene.track(trackJson, sizeFactor, m.trackKinds(country)) }.getOrDefault(emptyList())
        val lines = if (linesJson.isEmpty()) emptyList() else runCatching {
            NativeScene.lines(linesJson, sizeFactor) { p -> m.showsLine(country, p.optString("region"), p.optString("line")) }
        }.getOrDefault(emptyList())
        val stations = if (stationsJson.isEmpty()) emptyList() else runCatching {
            NativeScene.stations(stationsJson) { p -> m.showsStation(country, p.optString("id"), p.optInt("kinds"), p.optInt("services"), p.optString("lines")) }
        }.getOrDefault(emptyList())
        _layers.value = track + lines + stations
    }

    override fun setMatrix(m: LayerMatrix, scheduled: Boolean) {
        val changed = m != matrix
        matrix = m
        showScheduled = scheduled
        if (changed) viewModelScope.launch(engineThread) { rebuildLayers() }
    }

    override fun select(key: String?) {
        val e = engine
        if (key == null || e == null) {
            selectedId = null
            _card.value = null
            return
        }
        viewModelScope.launch(engineThread) {
            val i = indexOf[key] ?: return@launch
            val json = e.trainJson(i, clock())
            val o = runCatching { JSONObject(json) }.getOrNull()
            selectedId = o?.let { it.optString("trip_id") to it.optString("number") }
            _card.value = cardFromTrainJson(json, tx)
        }
    }

    override fun onFix(lat: Double, lon: Double, accuracyM: Double) {
        val e = engine ?: return
        viewModelScope.launch(engineThread) {
            val now = clock()
            e.onboardAdd(lat, lon, accuracyM, now)
            val stations = runCatching { nearStations(e.nearestStationsJson(lat, lon, NEAR_COUNT, NEAR_MAX_M)) }
                .onFailure { android.util.Log.w("TrainRadarNative", "near stations", it) }
                .getOrDefault(emptyList())
            val (sentence, key) = runCatching {
                onboardSentence(e.onboardJson(), tx, { i -> if (i < 0) null else cardFromTrainJson(e.trainJson(i, now), tx)?.title }, { i -> keyAt[i] })
            }.getOrDefault(null to null)
            _near.value = NearUi(lat, lon, accuracyM, stations, sentence, key)
        }
    }

    override fun locationOff() {
        _near.value = null
        val e = engine ?: return
        viewModelScope.launch(engineThread) { e.onboardClear() }
    }

    override suspend fun run() {
        val e = try {
            ready.await()
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
            _ui.value = MapUi(loading = false, failed = true)
            return
        }
        coroutineScope {
            if (feeds != null) launch { feedLoop(e, feeds) }
            launch { tickLoop(e) }
            launch {
                while (true) {
                    delay(LINES_EVERY_MS)
                    withContext(engineThread) { readLines(e) }
                }
            }
        }
    }

    private suspend fun feedLoop(e: RustEngine, source: FeedSource) {
        val poller = withContext(engineThread) { EngineFeeds(source, EngineFeeds.parse(e.feedsJson())) }
        var failures = 0
        while (true) {
            try {
                // Network reads on IO; each ingest on the engine's thread.
                val changed = withContext(Dispatchers.IO) { poller.poll(sinkOn(e), clock()) }
                failures = 0
                if (changed) _ui.value = _ui.value.copy(updatedAtMs = clock(), offline = false)
                else if (_ui.value.offline) _ui.value = _ui.value.copy(offline = false)
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                failures++
                _ui.value = _ui.value.copy(offline = true)
            }
            delay(LiveMapViewModel.nextDelayMs(failures))
        }
    }

    /** The engine as the feeds' sink, each call on its own thread. */
    private fun sinkOn(e: RustEngine) = object : FeedSink {
        override fun ingest(key: String, bytes: ByteArray, nowMs: Long) =
            runBlocking(engineThread) { e.ingest(key, bytes, nowMs) }

        override fun applyFixSince(text: String, nowMs: Long) =
            runBlocking(engineThread) { e.applyFixSince(text, nowMs) }
    }

    private suspend fun tickLoop(e: RustEngine) {
        while (true) {
            val now = clock()
            val trains = withContext(engineThread) {
                val p = e.positions(now)
                val frame = e.replayFrameJson(now)
                val n = p.size / Positions.STRIDE
                val rows = NativeScene.trainsFromFrame(frame, tx.onTime) { i -> if (i < n) p[i * Positions.STRIDE + 2].toInt().coerceIn(0, 3) else null }
                indexOf = rows.associate { it.key to it.index }
                keyAt = rows.associate { it.index to it.key }
                val m = matrix
                val scheduled = showScheduled
                rows.filter { t ->
                    (scheduled || t.flags and NativeScene.FLAG_SCHEDULED == 0) && m.showsTrain(country, t.flags, t.key, t.route)
                }
            }
            _ui.value = _ui.value.copy(trains = trains.map(::mapTrain), loading = false)
            refreshCard(e, now)
            delay(TICK_MS)
        }
    }

    private fun mapTrain(t: SceneTrain) = MapTrain(t.key, t.lat, t.lon, t.delayClass, t.label ?: "", "", t.bearing, t.label, t.flags)

    private suspend fun refreshCard(e: RustEngine, now: Long) {
        val (trip, number) = selectedId ?: return
        _card.value = withContext(engineThread) {
            val i = e.findTrain(trip, number)
            if (i < 0) null else cardFromTrainJson(e.trainJson(i, now), tx)
        }
    }

    override fun onCleared() {
        // UniFFI frees the engine once the calls in flight have returned.
        engine?.close()
        engine = null
    }

    companion object {
        /** How often the trains move on the map. */
        const val TICK_MS = 1_000L

        /** How often the lines in service are drawn again. */
        const val LINES_EVERY_MS = 5 * 60_000L

        /** Near you: as main.js (3 stations within 30 km). */
        const val NEAR_COUNT = 3
        const val NEAR_MAX_M = 30_000.0
    }
}
