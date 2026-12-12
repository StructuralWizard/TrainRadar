package com.metranos.trainradar.nativeapp.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metranos.trainradar.LayerMatrix
import com.metranos.trainradar.NativeScene
import com.metranos.trainradar.SceneTrain
import com.metranos.trainradar.NativeTexts
import com.metranos.trainradar.Scene
import com.metranos.trainradar.nativeapp.country.AreaMap
import com.metranos.trainradar.nativeapp.cab.CabRides
import com.metranos.trainradar.nativeapp.engine.DataSource
import com.metranos.trainradar.nativeapp.engine.EngineFeeds
import com.metranos.trainradar.nativeapp.engine.FeedSink
import com.metranos.trainradar.nativeapp.engine.Manifest
import com.metranos.trainradar.nativeapp.engine.RefData
import com.metranos.trainradar.nativeapp.engine.RefDataLoader
import com.metranos.trainradar.nativeapp.engine.RustEngine
import com.metranos.trainradar.nativeapp.live.FeedSource
import com.metranos.trainradar.nativeapp.plan.PlanSheets
import com.metranos.trainradar.nativeapp.plan.Planner
import com.metranos.trainradar.nativeapp.plan.When
import com.metranos.trainradar.nativeapp.search.PlaceHit
import com.metranos.trainradar.nativeapp.search.Places
import com.metranos.trainradar.nativeapp.search.Search
import com.metranos.trainradar.nativeapp.search.SearchUi
import com.metranos.trainradar.nativeapp.search.Station
import com.metranos.trainradar.nativeapp.search.TrainHit
import com.metranos.trainradar.nativeapp.sheets.Sheets
import com.metranos.trainradar.nativeapp.text.Format
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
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
import kotlinx.coroutines.yield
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
    /** The train the phone is surely on (a match with high confidence): its number and trip, for the trip log. */
    val sure: Pair<String, String>? = null,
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
/**
 * The engine's onboardJson when it is sure (main.js: a match, its first
 * candidate of high confidence and on the map): that train's engine index,
 * or null.
 */
fun onboardSure(json: String): Int? {
    val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
    if (o.optString("status") != "match") return null
    val first = o.optJSONArray("candidates")?.optJSONObject(0) ?: return null
    return first.optInt("index", -1).takeIf { it >= 0 && first.optString("confidence") == "high" }
}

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
    /** The sheets' texts and times (the web's texts, the country's time zone); none: no sheets. */
    private val fmt: Format? = null,
    /** The site, for links to share ("https://mytrainradar.com/"), or null. */
    private val site: String? = null,
    /** The plan-ahead files (the site's `data/plan/`); null: no date field. */
    private val plan: DataSource? = null,
    /** Reads the country's `cabrides.json` (null when there is none): the cab-ride videos, step N8. */
    private val cab: (() -> String?)? = null,
) : ViewModel(), TrainMapModel, AreaMap {
    private val engineThread = Dispatchers.IO.limitedParallelism(1)

    /** Plan ahead's engine: its own thread, so loading a date's files never holds up the map. */
    private val planThread = Dispatchers.IO.limitedParallelism(1)
    private val planner = plan?.let { src -> Planner(src) { RustEngine(country) } }
    private val _ui = MutableStateFlow(MapUi())
    private val _card = MutableStateFlow<TrainCard?>(null)
    private val _layers = MutableStateFlow<List<Scene.Layer>>(emptyList())
    private val _near = MutableStateFlow<NearUi?>(null)
    override val ui: StateFlow<MapUi> = _ui
    override val card: StateFlow<TrainCard?> = _card
    override val layers: StateFlow<List<Scene.Layer>> = _layers
    override val near: StateFlow<NearUi?> = _near
    private val _detail = MutableStateFlow<Detail?>(null)
    private val _search = MutableStateFlow<SearchUi?>(null)
    private val _focus = MutableStateFlow<Focus?>(null)
    override val detail: StateFlow<Detail?> = _detail
    override val search: StateFlow<SearchUi?> = _search
    override val focus: StateFlow<Focus?> = _focus

    /** What the sheet shows, by what survives the engine reordering its trains. */
    private sealed interface Open {
        data class Train(val tripId: String, val number: String, val all: Boolean = false) : Open

        /** [whenMs]: the board from that date and time (plan ahead), null for now. */
        data class Station(val id: String, val arriving: Boolean = false, val whenMs: Long? = null) : Open

        /** Train [number] on the day of [whenMs], by timetable. */
        data class TrainDay(val number: String, val whenMs: Long) : Open
    }

    /** A plan-ahead answer for [key] (station|when, or number|when); null JSON while loading. */
    private data class Planned(val key: String, val a: String?, val b: String? = null)

    // Only touched on the engine's thread.
    private var open: Open? = null
    private var backTo: Pair<Open, String>? = null
    private var stationAt = 0L
    private var planned: Planned? = null

    /** The cab-ride videos, read the first time a sheet opens. */
    @Volatile
    private var rides: CabRides? = null
    private var ridesAsked = false

    private fun cabRides(): CabRides? {
        val read = cab ?: return null
        if (!ridesAsked) {
            ridesAsked = true
            viewModelScope.launch(Dispatchers.IO) {
                rides = runCatching { read()?.let(CabRides::parse) }.getOrNull()?.takeIf { !it.isEmpty } ?: return@launch
                // The open sheet again, with its videos; and the map's layer, if it is on.
                withContext(engineThread) {
                    engine?.let { render(it, clock()) }
                    if (showCab) rebuildLayers()
                }
            }
        }
        return rides
    }
    private var tripCache: Triple<String, Int?, String>? = null

    @Volatile
    private var manifest: Manifest? = null

    @Volatile
    private var stationIndex: Map<String, Station> = emptyMap()

    @Volatile
    private var colors: Map<String, String> = emptyMap()

    @Volatile
    private var lastFix: Pair<Double, Double>? = null

    /** The last station opened: where plan ahead loads its núcleo for a train on a date. */
    private var lastStation: Pair<Double, Double>? = null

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
        manifest = m
        data.loadStations(e)
        val order = RefData.loadOrder(m)
        val first = RefData.firstCount(m)
        for (r in order.take(first)) data.loadRegion(e, r)
        stationsJson = e.stationsGeojson()
        indexStations()
        readLines(e)
        // The rest (Cercanías núcleos, TER areas…) one by one, between
        // frames; then the rail network, which the track is drawn from.
        viewModelScope.launch(engineThread) {
            for (r in order.drop(first)) {
                runCatching { data.loadRegion(e, r) }
                // Let the frames, the search and the sheets in between regions:
                // the engine has one thread, and all of Spain's núcleos take a while.
                yield()
            }
            runCatching { data.loadNetwork(e) }
            stationsJson = e.stationsGeojson()
            indexStations()
            readLines(e)
        }
        e
    }

    /** Track and lines from the engine (on its thread), then the layers. */
    private fun readLines(e: RustEngine) {
        trackJson = runCatching { e.trackGeojson() }.getOrDefault(trackJson)
        linesJson = runCatching { e.linesGeojson(clock()) }.getOrDefault(linesJson)
        colors = runCatching { Sheets.lineColors(linesJson) }.getOrDefault(colors)
        rebuildLayers()
    }

    /** The stations by id, for the search and the sheets (stationsGeoJson). */
    private fun indexStations() {
        val fs = runCatching { JSONObject(stationsJson).optJSONArray("features") }.getOrNull() ?: return
        val out = LinkedHashMap<String, Station>()
        for (i in 0 until fs.length()) {
            val f = fs.getJSONObject(i)
            val p = f.optJSONObject("properties") ?: continue
            val c = f.optJSONObject("geometry")?.optJSONArray("coordinates") ?: continue
            val id = p.optString("id")
            if (id.isNotEmpty()) out[id] = Station(id, p.optString("name"), c.optDouble(1), c.optDouble(0), p.optInt("services"))
        }
        stationIndex = out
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
        // "Videos from the cab": the stretches filmed, once the list is in.
        val cab = if (showCab) {
            cabRides()?.let { r ->
                runCatching { NativeScene.cab(r.stretches(stationIndex.values.map { Triple(it.name, it.lon, it.lat) }), sizeFactor) }.getOrNull()
            } ?: emptyList()
        } else {
            emptyList()
        }
        _layers.value = track + cab + lines + stations
    }

    @Volatile
    private var showCab = false

    /** The layers sheet's "Videos from the cab": the filmed stretches on the map. */
    fun setCab(on: Boolean) {
        if (showCab == on) return
        showCab = on
        viewModelScope.launch(engineThread) { rebuildLayers() }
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
            viewModelScope.launch(engineThread) {
                open = null
                backTo = null
                _detail.value = null
            }
            return
        }
        viewModelScope.launch(engineThread) {
            val i = indexOf[key] ?: return@launch
            showTrain(e, i, fly = false, from = null)
        }
    }

    /** Open train [i]'s sheet (or, without texts, its card); [from]: the sheet it was opened from, for "Back". */
    private fun showTrain(e: RustEngine, i: Int, fly: Boolean, from: Pair<Open, String>?) {
        val now = clock()
        val json = e.trainJson(i, now)
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return
        val id = o.optString("trip_id") to o.optString("number")
        selectedId = id
        if (fmt == null) {
            _card.value = cardFromTrainJson(json, tx)
        } else {
            backTo = from
            open = Open.Train(id.first, id.second)
            render(e, now)
        }
        if (fly) focusOn(o.optDouble("lat"), o.optDouble("lon"), 12f)
    }

    /** The country picker's areas (nativeapp/country): the manifest and stations, once loaded. */
    override fun areaData(): Pair<Manifest, List<Station>>? = manifest?.let { it to stationIndex.values.toList() }

    /** An area picked in the country picker. */
    override fun goTo(lat: Double, lon: Double, googleZoom: Float, box: DoubleArray?) = focusOn(lat, lon, googleZoom, box)

    private fun focusOn(lat: Double, lon: Double, zoom: Float, box: DoubleArray? = null) {
        if (lat.isNaN() || lon.isNaN()) return
        _focus.value = Focus(lat, lon, zoom, box, (_focus.value?.seq ?: 0) + 1)
    }

    /** The open sheet from the engine, now (on its thread). */
    private fun render(e: RustEngine, now: Long) {
        val f = fmt ?: return
        val back = backTo?.second
        when (val o = open) {
            null -> _detail.value = null
            is Open.Train -> {
                val i = e.findTrain(o.tripId, o.number)
                if (i < 0) {
                    // Gone from the map (arrived, or the feed dropped it).
                    open = null
                    selectedId = null
                    _detail.value = null
                    return
                }
                val json = e.trainJson(i, now)
                val info = JSONObject(json)
                val delay = if (info.isNull("delay")) null else info.optInt("delay")
                // The trip's stops change with its delay only.
                val cached = tripCache
                val trip = if (cached != null && cached.first == "${o.tripId}|${o.number}" && cached.second == delay) cached.third else e.tripJson(i)
                tripCache = Triple("${o.tripId}|${o.number}", delay, trip)
                val region = info.optString("region").takeIf { it.isNotEmpty() }?.let { manifest?.region(it)?.name }?.let { Sheets.network(f.tx, country, it) }
                val sheet = Sheets.train(f, json, trip, now, region, site, o.all) { colors[it] } ?: return
                val video = cabRides()?.videoForTrain(Sheets.tripStops(trip), info.optString("next_stop").takeIf { it.isNotEmpty() }, now / 1000)
                _detail.value = Detail.Train(sheet.copy(video = video), keyAt[i], info.optDouble("lat"), info.optDouble("lon"), back)
            }
            is Open.Station -> {
                val st = stationIndex[o.id] ?: return
                stationAt = now
                val region = manifest?.regions?.firstOrNull { it.code != "ld" && it.near(st.lat, st.lon, 0.05) }?.name?.let { Sheets.network(f.tx, country, it) }
                val away = lastFix?.let { (lat, lon) -> Places.km(lat, lon, st.lat, st.lon) * 1000 }
                val whenMs = o.whenMs
                if (whenMs != null) {
                    // A chosen date: that day's timetable from the plan-ahead engine.
                    val base = Sheets.station(f, st.id, st.name, st.lat, st.lon, "[]", "[]", now, region, away, site) { colors[it] }
                        .copy(videos = cabRides()?.videosAt(st.name) ?: emptyList())
                    val key = "${st.id}|$whenMs"
                    val p = planned?.takeIf { it.key == key }
                    val noData = planner?.let { PlanSheets.beyond(whenMs, it.until, f.zoneId) } ?: false
                    if (p == null && !noData) loadPlan(key, listOf(st.lat to st.lon), 0.05) { pl ->
                        pl.stationBoardJson(st.id, whenMs, BOARD_HORIZON_SECS, 300) to pl.stationArrivalsJson(st.id, whenMs, BOARD_HORIZON_SECS, 300)
                    }
                    val board = p?.a ?: "[]"
                    val sheet = base.copy(
                        routes = PlanSheets.routes(board) { colors[it] },
                        departures = PlanSheets.departures(f, board) { colors[it] },
                        arriving = PlanSheets.arrivals(f, p?.b ?: "[]") { colors[it] },
                    )
                    _detail.value = Detail.Station(sheet, o.arriving, back, planWhen(whenMs, loading = p?.a == null && !noData, noData = noData))
                    return
                }
                val sheet = Sheets.station(
                    f, st.id, st.name, st.lat, st.lon,
                    e.stationBoardJson(st.id, now, BOARD_HORIZON_SECS, 200),
                    e.approachingJson(st.id, now, APPROACH_HORIZON_SECS),
                    now, region, away, site,
                ) { colors[it] }
                // Departures open their train while it is on the map.
                val rows = sheet.departures.map { r -> r.copy(index = e.findTrain(r.tripId, r.number).takeIf { it >= 0 }) }
                _detail.value = Detail.Station(sheet.copy(departures = rows, videos = cabRides()?.videosAt(st.name) ?: emptyList()), o.arriving, back, planWhen(null))
            }
            is Open.TrainDay -> {
                val key = "${o.number}|${o.whenMs}"
                val p = planned?.takeIf { it.key == key }
                val noData = planner?.let { PlanSheets.beyond(o.whenMs, it.until, f.zoneId) } ?: false
                if (p == null && !noData) {
                    // Long distance everywhere, and the núcleos near the user or the last station.
                    val near = listOfNotNull(lastFix, lastStation)
                    loadPlan(key, near, 0.5) { pl -> pl.trainOnDateJson(o.number, o.whenMs) to null }
                }
                val runs = when {
                    noData -> emptyList()
                    p?.a == null -> null
                    else -> PlanSheets.trainDay(f, p.a)
                }
                _detail.value = Detail.TrainDay(o.number, runs, planWhen(o.whenMs, loading = runs == null, noData = noData) ?: return, back)
            }
        }
    }

    /** The date field's state, or null where plan ahead isn't offered. */
    private fun planWhen(whenMs: Long?, loading: Boolean = false, noData: Boolean = false): When? {
        val p = planner ?: return null
        return When(whenMs, p.until, fmt?.zoneId?.id ?: "Europe/Madrid", loading, noData)
    }

    /**
     * Ask the plan-ahead engine (on its own thread) for [key]'s answer, then
     * draw the open sheet again; a failure shows an empty board, as the web.
     */
    private fun loadPlan(key: String, points: List<Pair<Double, Double>>, d: Double, ask: (RustEngine) -> Pair<String, String?>) {
        val pl = planner ?: return
        if (planned?.key == key) return
        planned = Planned(key, null)
        viewModelScope.launch(planThread) {
            val answer = runCatching { ask(pl.ready(points, d)) }
                .onFailure { android.util.Log.w("TrainRadarNative", "plan ahead", it) }
                .getOrDefault("[]" to "[]")
            withContext(engineThread) {
                if (planned?.key != key) return@withContext
                planned = Planned(key, answer.first, answer.second ?: "[]")
                engine?.let { render(it, clock()) }
            }
        }
    }

    private fun currentLabel(): Pair<Open, String>? {
        val o = open ?: return null
        return when (val d = _detail.value) {
            is Detail.Train -> o to d.sheet.share.title
            is Detail.Station -> o to d.sheet.name
            is Detail.TrainDay -> o to (fmt?.tx?.t("trainDayTitle", "n" to d.number) ?: d.number)
            null -> null
        }
    }

    override fun search(query: String?) {
        if (query == null) {
            _search.value = null
            return
        }
        val e = engine ?: return run { _search.value = SearchUi(query) }
        viewModelScope.launch(engineThread) {
            val q = query.trim()
            _search.value = if (q.isEmpty()) {
                SearchUi(query)
            } else {
                val day = if (planner != null) PlanSheets.dayNumber(q) else null
                Search.run(q, e.searchJson(q, 8), stationIndex.values.toList(), country == "es").copy(query = query, trainDay = day)
            }
        }
    }

    override fun pickTrain(hit: TrainHit) {
        val e = engine ?: return
        _search.value = null
        viewModelScope.launch(engineThread) {
            // Indexes shift as feeds update: find it again by its ids.
            val i = e.findTrain(hit.tripId, hit.number).takeIf { it >= 0 } ?: return@launch
            showTrain(e, i, fly = true, from = null)
        }
    }

    /**
     * A link's target (step N4; web main.js openLink): a station's sheet,
     * or a train's once the trains are in (up to 20 seconds, as the web
     * waits). Nothing when it isn't found.
     */
    fun openLink(open: String) {
        val kind = open.substringBefore(':')
        val value = open.substringAfter(':', "")
        if (value.isEmpty()) return
        viewModelScope.launch {
            val e = runCatching { ready.await() }.getOrNull() ?: return@launch
            if (kind == "station") {
                // Its region may still be loading: try for a while.
                repeat(LINK_TRIES) {
                    if (stationIndex.containsKey(value)) {
                        openStationAt(value, fly = true, from = null)
                        return@launch
                    }
                    delay(LINK_EVERY_MS)
                }
                return@launch
            }
            if (kind != "train") return@launch
            val number = value.trimStart('0')
            repeat(LINK_TRIES) {
                val found = withContext(engineThread) {
                    val hit = Search.trainHits(e.searchJson(value, 8)).firstOrNull { it.number.trimStart('0') == number } ?: return@withContext false
                    val i = e.findTrain(hit.tripId, hit.number).takeIf { it >= 0 } ?: return@withContext false
                    showTrain(e, i, fly = true, from = null)
                    true
                }
                if (found) return@launch
                delay(LINK_EVERY_MS)
            }
        }
    }

    override fun pickPlace(hit: PlaceHit) {
        _search.value = null
        when (hit) {
            is PlaceHit.OfStation -> openStationAt(hit.station.id, fly = true, from = null)
            else -> {
                val b = hit.box() ?: return
                focusOn((b[0] + b[2]) / 2, (b[1] + b[3]) / 2, 10f, b)
            }
        }
    }

    override fun openStation(id: String) = openStationAt(id, fly = false, from = null)

    private fun openStationAt(id: String, fly: Boolean, from: Pair<Open, String>?, whenMs: Long? = null) {
        val e = engine ?: return
        if (fmt == null) return
        viewModelScope.launch(engineThread) {
            val st = stationIndex[id] ?: return@launch
            selectedId = null
            backTo = from
            lastStation = st.lat to st.lon
            open = Open.Station(id, whenMs = whenMs)
            render(e, clock())
            if (fly) focusOn(st.lat, st.lon, 15f)
        }
    }

    override fun openTrain(index: Int) {
        val e = engine ?: return
        viewModelScope.launch(engineThread) {
            // The index came from a sheet drawn up to a second ago: check it is still that train.
            showTrain(e, index, fly = true, from = currentLabel())
        }
    }

    override fun openDeparture(tripId: String, number: String) {
        val e = engine ?: return
        viewModelScope.launch(engineThread) {
            // From a board on a date: the train that day, by timetable.
            val whenMs = (open as? Open.Station)?.whenMs
            if (whenMs != null) {
                backTo = currentLabel()
                selectedId = null
                open = Open.TrainDay(number, whenMs)
                render(e, clock())
                return@launch
            }
            val i = e.findTrain(tripId, number).takeIf { it >= 0 } ?: return@launch
            showTrain(e, i, fly = true, from = currentLabel())
        }
    }

    override fun openStop(name: String, lat: Double, lon: Double) {
        viewModelScope.launch(engineThread) {
            val st = Sheets.stationForStop(name, lat, lon, stationIndex.values) ?: return@launch
            val from = currentLabel()
            openStationAt(st.id, fly = true, from = from)
        }
    }

    override fun showAllStops() {
        val e = engine ?: return
        viewModelScope.launch(engineThread) {
            val o = open as? Open.Train ?: return@launch
            open = o.copy(all = true)
            render(e, clock())
        }
    }

    override fun setArriving(arriving: Boolean) {
        val e = engine ?: return
        viewModelScope.launch(engineThread) {
            val o = open as? Open.Station ?: return@launch
            open = o.copy(arriving = arriving)
            render(e, clock())
        }
    }

    override fun setWhen(ms: Long?) {
        val e = engine ?: return
        viewModelScope.launch(engineThread) {
            open = when (val o = open) {
                is Open.Station -> o.copy(whenMs = ms)
                is Open.TrainDay -> o.copy(whenMs = ms ?: clock())
                else -> return@launch
            }
            render(e, clock())
        }
    }

    override fun openTrainDay(number: String) {
        val e = engine ?: return
        if (planner == null || fmt == null) return
        _search.value = null
        viewModelScope.launch(engineThread) {
            selectedId = null
            backTo = null
            // Tomorrow at this time, as the web.
            open = Open.TrainDay(number, clock() + DAY_MS)
            render(e, clock())
        }
    }

    override fun openDayStop(id: String, depSecs: Long) {
        val from = currentLabel()
        // Its board from five minutes before the train leaves (main.js renderTrainDay).
        openStationAt(id, fly = true, from = from, whenMs = depSecs * 1000 - 5 * 60_000)
    }

    override fun back() {
        val e = engine ?: return
        viewModelScope.launch(engineThread) {
            val (o, _) = backTo ?: return@launch
            backTo = null
            when (o) {
                is Open.Station -> openStationAt(o.id, fly = true, from = null, whenMs = o.whenMs)
                is Open.TrainDay -> {
                    open = o
                    render(e, clock())
                }
                is Open.Train -> {
                    val i = e.findTrain(o.tripId, o.number).takeIf { it >= 0 } ?: return@launch
                    showTrain(e, i, fly = true, from = null)
                }
            }
        }
    }

    override fun onFix(lat: Double, lon: Double, accuracyM: Double) {
        lastFix = lat to lon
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
            val sure = runCatching {
                onboardSure(e.onboardJson())?.let { i -> JSONObject(e.trainJson(i, now)).let { t -> t.optString("number").takeIf { n -> n.isNotEmpty() }?.let { n -> n to t.optString("trip_id") } } }
            }.getOrNull()
            _near.value = NearUi(lat, lon, accuracyM, stations, sentence, key, sure)
        }
    }

    override fun locationOff() {
        _near.value = null
        lastFix = null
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

    /** The feeds' poller, for their Last-Modified (the notices' age). */
    @Volatile
    private var poller: EngineFeeds? = null

    /** Step N4 (nativeapp/notices): [read] on the engine's thread, null before it exists or when it fails. */
    suspend fun <T> readEngine(read: (RustEngine) -> T): T? = withContext(engineThread) {
        engine?.let { e -> runCatching { read(e) }.getOrNull() }
    }

    /**
     * Each leg's train today (web main.js journeyRuns): on its station's
     * board by its number and its timetable time, else the live train by
     * its number; null where neither knows it.
     */
    suspend fun journeyRuns(legs: List<com.metranos.trainradar.nativeapp.commute.Commutes.JourneyLeg>, clock: (Long) -> String): List<com.metranos.trainradar.nativeapp.commute.Commutes.LegRun?> =
        legs.map { l ->
            val n = l.number.trimStart('0')
            val onBoard = readEngine { e ->
                val a = org.json.JSONArray(e.stationBoardJson(l.from, System.currentTimeMillis(), 12 * 3600, 200))
                (0 until a.length()).mapNotNull { a.optJSONObject(it) }
                    .firstOrNull { it.optString("number").trimStart('0') == n && clock(it.optLong("sched")) == l.dep }
                    ?.let { com.metranos.trainradar.nativeapp.commute.Commutes.LegRun(if (it.isNull("delay")) null else it.optInt("delay"), it.optBoolean("canceled")) }
            }
            onBoard ?: trainNow(l.number, l.tripId.ifEmpty { null })?.let { (info, _) ->
                val o = org.json.JSONObject(info)
                com.metranos.trainradar.nativeapp.commute.Commutes.LegRun(if (o.isNull("delay") || !o.has("delay")) null else o.optInt("delay"), false)
            }
        }

    /** The stations loaded so far (the journey planner's ends, step N6). */
    fun stations(): List<Station> = stationIndex.values.toList()

    /**
     * A train's `trainJson` and `tripJson` now, by its number (My trips
     * follows a train by its number, as the web's liveTrain); null when it
     * isn't on the map.
     */
    suspend fun trainNow(number: String, tripId: String? = null): Pair<String, String>? {
        val e = engine ?: return null
        return withContext(engineThread) {
            // The sheet knows the train's trip (main.js logTrip finds it by both); a trip in the log only its number.
            val known = tripId?.let { e.findTrain(it, number) }?.takeIf { it >= 0 }
            val n = number.trimStart('0')
            val i = known ?: Search.trainHits(e.searchJson(number, 8)).firstOrNull { it.number.trimStart('0') == n }
                ?.let { e.findTrain(it.tripId, it.number) }?.takeIf { it >= 0 } ?: return@withContext null
            e.trainJson(i, System.currentTimeMillis()) to e.tripJson(i)
        }
    }

    /** Whether dates can be chosen (the plan-ahead files are offered), and the plan's last day once started. */
    val planOffered: Boolean get() = planner != null
    val planUntil: String? get() = planner?.until

    /**
     * [read] on the plan-ahead engine, ready for [points] (lat, lon) within
     * [d] degrees, on its own thread; null without plan ahead or on failure.
     */
    suspend fun <T> readPlan(points: List<Pair<Double, Double>>, d: Double = 0.05, read: (RustEngine) -> T): T? {
        val pl = planner ?: return null
        return withContext(planThread) {
            runCatching { read(pl.ready(points, d)) }
                .onFailure { android.util.Log.w("TrainRadarNative", "plan ahead", it) }
                .getOrNull()
        }
    }

    /** A feed's Last-Modified as status.json gave it, null when unknown. */
    fun feedLastModified(key: String): String? = poller?.lastModified(key)

    /** A line's colour on the map ("#RRGGBB"), null when it has none. */
    fun lineColor(route: String): String? = colors[route]

    /** A region's name (a Cercanías núcleo's), null when unknown. */
    fun regionName(code: String): String? = manifest?.region(code)?.name

    private suspend fun feedLoop(e: RustEngine, source: FeedSource) {
        val poller = withContext(engineThread) { EngineFeeds(source, EngineFeeds.parse(e.feedsJson())) }
        this.poller = poller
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
        if (fmt != null) {
            // The train's sheet every second; a station's board every 15 s.
            withContext(engineThread) {
                when (open) {
                    is Open.Train -> render(e, now)
                    is Open.Station -> if (open.let { it is Open.Station && it.whenMs == null } && now - stationAt >= STATION_EVERY_MS) render(e, now)
                    is Open.TrainDay, null -> {}
                }
            }
            return
        }
        val (trip, number) = selectedId ?: return
        _card.value = withContext(engineThread) {
            val i = e.findTrain(trip, number)
            if (i < 0) null else cardFromTrainJson(e.trainJson(i, now), tx)
        }
    }

    override fun onCleared() {
        // Closed on the engine's own thread, after the call in flight there:
        // this model's scope is cancelled already, but a block that had
        // started keeps running until it next suspends, and closing the
        // engine from here under it threw "NativeEngine object has already
        // been destroyed" (seen in CI on 11 December 2026).
        val closing = engine
        engine = null
        val plans = planner
        CoroutineScope(engineThread).launch {
            closing?.close()
            plans?.close()
        }
    }

    companion object {
        /** How often the trains move on the map. */
        const val TICK_MS = 1_000L

        /** How often the lines in service are drawn again. */
        const val LINES_EVERY_MS = 5 * 60_000L

        /** Near you: as main.js (3 stations within 30 km). */
        const val NEAR_COUNT = 3
        const val NEAR_MAX_M = 30_000.0

        /** A station's board: the next 3 hours; trains on their way: the next 90 minutes (main.js showStationSheet). */
        const val BOARD_HORIZON_SECS = 3 * 3600
        const val APPROACH_HORIZON_SECS = 90 * 60

        /** How often an open station's board is read again. */
        const val STATION_EVERY_MS = 15_000L

        private const val DAY_MS = 86_400_000L

        /** A link's target is looked for every half second for 20 seconds (main.js whenTrains). */
        private const val LINK_TRIES = 40
        private const val LINK_EVERY_MS = 500L
    }
}
