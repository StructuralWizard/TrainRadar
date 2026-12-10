package com.metranos.trainradar.nativeapp.buses

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metranos.trainradar.nativeapp.text.Format
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the map draws in Buses mode, and the line under the bar. */
data class BusMapUi(
    val buses: List<Bus> = emptyList(),
    val lines: List<Pair<String, DoubleArray>> = emptyList(),
    val stops: List<BusStop> = emptyList(),
    /** The routes chosen (up to [Buses.MAX_ROUTES]): theirs in colour, the others faint. */
    val chosen: List<String> = emptyList(),
    val selectedBus: String? = null,
    val selectedStop: String? = null,
    /** "Zoom in to see buses", "No buses here right now", "Bus positions aren't arriving", or the count. */
    val status: String = "",
)

/** The card of a tapped bus (web main.js showBus, its first facts). */
data class BusCard(
    val id: String,
    val title: String,
    val operator: String,
    val heading: String,
    val seen: String,
    val route: String,
    /** "Only route 73" / "Also route 73" / null when it has no route or is chosen already. */
    val routeAction: String?,
    val source: String,
)

/** A row of a stop's sheet. */
data class StopRow(val time: String, val route: String, val text: String, val busId: String? = null)

/** The sheet of a tapped stop (web main.js showBusStop): its routes, next departures by timetable, buses on their way. */
data class StopSheet(
    val id: String,
    val name: String,
    val routes: List<String>,
    /** null while loading; empty with [departuresNote] saying why. */
    val departures: List<StopRow>?,
    val departuresNote: String?,
    val coming: List<StopRow>,
    val source: String,
)

/**
 * The map's Buses mode (docs/plan-buses.md; web main.js loadBuses and its
 * cards): the tiles under the view every 15 seconds, the weekly lines and
 * stops once per tile, a tapped bus's card and a tapped stop's sheet.
 * Nothing about the user is sent: only the tiles' coordinates.
 */
class BusModel(
    private val base: String,
    /** Reads an https URL (throws on failure). */
    private val fetch: (String) -> String,
    private val fmt: Format,
    stored: String?,
    private val store: (String) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val _mode = MutableStateFlow(stored == "buses")
    private val _ui = MutableStateFlow(BusMapUi())
    private val _card = MutableStateFlow<BusCard?>(null)
    private val _stop = MutableStateFlow<StopSheet?>(null)

    /** Buses instead of trains. */
    val mode: StateFlow<Boolean> = _mode
    val ui: StateFlow<BusMapUi> = _ui
    val card: StateFlow<BusCard?> = _card
    val stop: StateFlow<StopSheet?> = _stop

    private val tx get() = fmt.tx
    private var view: DoubleArray? = null
    private var live: Map<String, BusTile> = emptyMap()
    private val lineTiles = HashMap<String, LinesTile>()
    private val asked = HashSet<String>()
    private var failed = false
    private var loop: Job? = null
    private var stopJob: Job? = null

    fun setMode(on: Boolean) {
        if (_mode.value == on) return
        _mode.value = on
        store(if (on) "buses" else "trains")
        if (on) start() else {
            loop?.cancel()
            loop = null
            close()
            _ui.value = BusMapUi(chosen = _ui.value.chosen)
        }
    }

    /** The screen is visible in Buses mode: read the tiles until [pause]. */
    fun start() {
        if (!_mode.value || loop != null) return
        loop = viewModelScope.launch {
            while (true) {
                refresh()
                delay(Buses.EVERY_MS)
            }
        }
    }

    fun pause() {
        loop?.cancel()
        loop = null
    }

    /** The camera stopped: [west, south, east, north, zoom]. */
    fun setView(b: DoubleArray) {
        if (b.size < 5) return
        val moved = view?.let { tilesOf(it) != tilesOf(b) } ?: true
        view = b
        if (_mode.value && moved) viewModelScope.launch { refresh() } else publish()
    }

    private fun tilesOf(b: DoubleArray): List<String> =
        Buses.tilesFor(b, b[4], if (_ui.value.chosen.isEmpty()) Buses.BUS_ZOOM else Buses.ROUTES_ZOOM)

    private suspend fun refresh() {
        val b = view ?: return
        val keys = tilesOf(b)
        if (keys.isEmpty()) {
            live = emptyMap()
            publish()
            return
        }
        val got = withContext(io) {
            keys.associateWith { k -> runCatching { Buses.parseTile(fetch(Buses.tileUrl(base, k))) }.getOrNull() }
        }
        failed = got.values.all { it == null }
        // A tile that failed keeps its last buses for this round.
        live = keys.mapNotNull { k -> (got[k] ?: live[k])?.let { k to it } }.toMap()
        // The weekly lines and stops: once per tile.
        val missing = keys.filter { asked.add(it) }
        if (missing.isNotEmpty()) {
            val lines = withContext(io) { missing.associateWith { k -> runCatching { Buses.parseLines(fetch(Buses.linesUrl(base, k)), k) }.getOrNull() } }
            for ((k, t) in lines) if (t != null) lineTiles[k] = t else asked.remove(k)
        }
        publish()
        // An open card follows its bus; an open stop its buses on their way.
        _card.value?.let { c -> Buses.all(live.values).firstOrNull { it.id == c.id }?.let { _card.value = cardOf(it) } }
        _stop.value?.let { s -> findStop(s.id)?.let { st -> _stop.value = s.copy(coming = comingRows(st)) } }
    }

    private fun publish() {
        val b = view
        val u = _ui.value
        if (!_mode.value || b == null) return
        val keys = tilesOf(b)
        val buses = Buses.all(live.values)
        val tiles = keys.mapNotNull { lineTiles[it] }
        val status = when {
            keys.isEmpty() -> tx.t("busZoomHint")
            failed -> tx.t("busesError")
            buses.isEmpty() -> tx.t("busesNone")
            buses.size == 1 -> tx.t("busesOnMapOne")
            else -> tx.t("busesOnMap", "n" to fmt.count(buses.size.toLong()))
        }
        _ui.value = u.copy(
            buses = buses,
            lines = tiles.flatMap { t -> t.lines.mapNotNull { (ri, pts) -> t.routes.getOrNull(ri)?.let { it.number to pts } } },
            stops = Buses.stops(tiles, u.chosen),
            status = status,
        )
    }

    private fun findStop(id: String): BusStop? = lineTiles.values.firstNotNullOfOrNull { t -> t.stops.firstOrNull { it.id == id } }

    fun tapBus(id: String) {
        val bus = Buses.all(live.values).firstOrNull { it.id == id } ?: return
        stopJob?.cancel()
        _stop.value = null
        _card.value = cardOf(bus)
        _ui.value = _ui.value.copy(selectedBus = id, selectedStop = null)
    }

    private fun cardOf(bus: Bus): BusCard {
        val chosen = _ui.value.chosen
        val dirs = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        return BusCard(
            id = bus.id,
            title = if (bus.route.isEmpty()) tx.t("busTitle") else "${tx.t("busTitle")} ${bus.route}",
            operator = bus.operator,
            heading = Buses.compass(bus.bearing)?.let { tx.t("busHeading", "dir" to dirs[it]) } ?: "",
            seen = if (bus.seen > 0) fmt.ago(maxOf(0.0, clock() / 1000.0 - bus.seen)) else "",
            route = bus.route,
            routeAction = when {
                bus.route.isEmpty() -> null
                bus.route in chosen -> null
                chosen.isEmpty() -> tx.t("busOnlyRoute", "r" to bus.route)
                chosen.size < Buses.MAX_ROUTES -> tx.t("busAlsoRoute", "r" to bus.route)
                else -> null
            },
            source = if (bus.route.isEmpty()) tx.t("busNoRoute") else tx.t("busSource"),
        )
    }

    /** Add a route to the chosen ones (up to four), or take it off. */
    fun toggleRoute(route: String) {
        if (route.isEmpty()) return
        val c = _ui.value.chosen
        val next = if (route in c) c - route else if (c.size < Buses.MAX_ROUTES) c + route else c
        _ui.value = _ui.value.copy(chosen = next)
        _card.value?.let { card -> Buses.all(live.values).firstOrNull { it.id == card.id }?.let { _card.value = cardOf(it) } }
        // Chosen routes show from further out: the tiles may change.
        viewModelScope.launch { refresh() }
    }

    fun tapStop(id: String) {
        val st = findStop(id) ?: return
        _card.value = null
        _ui.value = _ui.value.copy(selectedStop = id, selectedBus = null)
        val sheet = StopSheet(
            id = st.id,
            name = st.name,
            routes = st.routes.map { it.number }.distinct(),
            departures = null,
            departuresNote = null,
            coming = comingRows(st),
            source = tx.t("busStopSource"),
        )
        _stop.value = sheet
        stopJob?.cancel()
        stopJob = viewModelScope.launch {
            val now = clock() / 1000
            val deps = withContext(io) { runCatching { Buses.departures(fetch(Buses.stopUrl(base, st)), now) }.getOrNull() }
            val cur = _stop.value?.takeIf { it.id == id } ?: return@launch
            _stop.value = cur.copy(
                departures = deps?.map { d -> StopRow(fmt.clock(d.t), d.route, if (d.head.isEmpty()) "" else tx.t("busTowards", "dest" to d.head)) } ?: emptyList(),
                departuresNote = when {
                    deps == null -> tx.t("busStopNoTimes")
                    deps.isEmpty() -> tx.t("busStopNoDepartures")
                    else -> null
                },
            )
        }
    }

    private fun comingRows(st: BusStop): List<StopRow> =
        Buses.coming(Buses.all(live.values), st).map { (bus, m) -> StopRow("", bus.route, fmt.distance(m), bus.id) }

    /** The card or the stop's sheet closes. */
    fun close() {
        stopJob?.cancel()
        _card.value = null
        _stop.value = null
        _ui.value = _ui.value.copy(selectedBus = null, selectedStop = null)
    }
}
