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
    /** Its route is saved (the star); null when it has no route. */
    val routeFav: Boolean? = null,
    /** "Only route 73" / "Also route 73" / null when it has no route or is chosen already. */
    val routeAction: String?,
    val source: String,
    /** "towards Pimlico · +3 min", once its trip is known. */
    val trip: String = "",
    /** Its route's diversions and notices here. */
    val notices: List<NoticeRow> = emptyList(),
    val noticesSource: String = "",
    /** Its next stops with their estimated times; null until its trip is known. */
    val next: List<StopRow>? = null,
    /** "Looking for its trip…", "The operator doesn't say which trip…", "Estimated from where the bus is…". */
    val tripNote: String? = null,
)

/** A tapped dock's card: its name, bikes, free spaces and TfL's credit. */
data class BikeCard(val id: String, val name: String, val bikes: String, val spaces: String, val source: String)

/** London's cycle hire docks on the map. */
data class BikesUi(val offered: Boolean = false, val on: Boolean = false, val docks: List<BikeDock> = emptyList(), val card: BikeCard? = null)

/** A notice on a card: "Diversion · 24 · until 14 Dec" and its text. */
data class NoticeRow(val head: String, val text: String)

/** A row of a stop's sheet. */
data class StopRow(val time: String, val route: String, val text: String, val busId: String? = null, val stopId: String? = null)

/** The bus search (web main.js renderBusSearch): stops by name and routes by number. */
data class BusSearchUi(
    val query: String = "",
    val note: String? = null,
    val stops: List<BusStop> = emptyList(),
    val routes: List<RouteHit> = emptyList(),
    /** The saved stops, shown while nothing is typed. */
    val saved: List<BusStop> = emptyList(),
    /** The saved routes, with them. */
    val savedRoutes: List<RouteHit> = emptyList(),
)

/** A journey in the bus journey panel: its times, how long and how many changes, and its legs in words. */
data class BusJourneyRow(val times: String, val meta: String, val legs: List<String>)

/** The bus journey panel (web main.js renderBusJourney): two stops, then the journeys between them. */
data class BusJourneyUi(val from: BusStop? = null, val to: BusStop? = null, val note: String? = null, val journeys: List<BusJourneyRow> = emptyList())

/** Where the map should go: a stop or a route the search found. */
data class BusFocus(val lat: Double, val lon: Double, val seq: Int)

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
    /** The stop is saved (its star). */
    val fav: Boolean = false,
    /** The diversions and notices of its routes, and its own. */
    val notices: List<NoticeRow> = emptyList(),
    val noticesSource: String = "",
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
    /** The UK live bucket's base (https), where bikes.json is; "": no bike docks. */
    private val liveBase: String = "",
    bikesStored: String? = null,
    private val storeBikes: (String) -> Unit = {},
    /** The saved stops where the WebView app and the bus stop widget read them (Capacitor Preferences), read and written. */
    private val readStopFavs: () -> String? = { null },
    private val writeStopFavs: (String) -> Unit = {},
    /** The saved routes, shared with the WebView app the same way. */
    /** Null until the WebView app has published its list (its mark is there): no route is saved before, so none of its own is lost. */
    private val readRouteFavs: () -> String? = { null },
    private val writeRouteFavs: (String) -> Unit = {},
) : ViewModel() {
    private val _bikes = MutableStateFlow(BikesUi(offered = liveBase.startsWith("https://"), on = bikesStored == "1"))

    /** London's cycle hire docks: a layer of its own, with trains or buses. */
    val bikes: StateFlow<BikesUi> = _bikes
    private var bikesJob: Job? = null

    fun setBikes(on: Boolean) {
        if (!_bikes.value.offered || _bikes.value.on == on) return
        storeBikes(if (on) "1" else "0")
        _bikes.value = _bikes.value.copy(on = on, docks = if (on) _bikes.value.docks else emptyList(), card = null)
        if (on) startBikes() else stopBikes()
    }

    /** The screen is visible with the docks on: read them every two minutes until [stopBikes]. */
    fun startBikes() {
        if (!_bikes.value.on || !_bikes.value.offered || bikesJob != null) return
        bikesJob = viewModelScope.launch {
            while (true) {
                val docks = withContext(io) { runCatching { Buses.parseBikes(fetch("${liveBase}bikes.json?t=${clock() / 60_000}")) }.getOrNull() }
                if (docks != null) _bikes.value = _bikes.value.copy(docks = docks)
                delay(Buses.BIKES_EVERY_MS)
            }
        }
    }

    fun stopBikes() {
        bikesJob?.cancel()
        bikesJob = null
    }

    /** A dock tapped (null closes its card): its bikes and free spaces. */
    fun tapDock(id: String?) {
        val d = id?.let { x -> _bikes.value.docks.firstOrNull { it.id == x } }
        _bikes.value = _bikes.value.copy(
            card = d?.let { BikeCard(it.id, it.name, tx.t("bikeDockBikes", "n" to it.bikes, "e" to it.ebikes), tx.t("bikeDockSpaces", "n" to it.spaces), tx.t("bikeDocksSource")) },
        )
    }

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
    private var tripJob: Job? = null
    private var noticesDoc: org.json.JSONObject? = null
    private var noticesAt = 0L
    private val day = java.time.format.DateTimeFormatter.ofPattern("d MMM").withZone(fmt.zoneId).withLocale(fmt.tx.locale)

    /** The notices at a place, as the cards show them, and whose they are. */
    private fun noticeRows(routes: List<String>, lon: Double, lat: Double, stopId: String? = null): Pair<List<NoticeRow>, String> {
        val list = Buses.routeNotices(noticesDoc, routes, lon, lat, stopId).take(6)
        val rows = list.map { n ->
            val kind = tx.t(when (n.kind) {
                "diversion" -> "busNoticeDiversion"
                "closure" -> "busNoticeClosure"
                else -> "busNoticeOther"
            })
            val until = if (n.until > 0) tx.t("busNoticeUntil", "date" to day.format(java.time.Instant.ofEpochSecond(n.until))) else ""
            NoticeRow(listOf(kind, n.route, until).filter { it.isNotEmpty() }.joinToString(" · "), n.text)
        }
        val source = when {
            list.isEmpty() -> ""
            list.all { it.tfl } -> tx.t("busNoticesSource")
            else -> tx.t("busNoticesSourceEngland")
        }
        return rows to source
    }
    private var searchJob: Job? = null
    private val trips = HashMap<String, BusTrip>()

    /** The open card's trip: the bus's own, or the one guessed for it. */
    private var cardTrip: Pair<BusTrip, Boolean>? = null
    private var cardNote: String? = null

    /** Stops the search found, outside the tiles loaded. */
    private val found = HashMap<String, BusStop>()
    private val _search = MutableStateFlow<BusSearchUi?>(null)
    private val _focus = MutableStateFlow<BusFocus?>(null)
    val search: StateFlow<BusSearchUi?> = _search
    private val _journey = MutableStateFlow<BusJourneyUi?>(null)

    /** The bus journey panel, null while it is closed. */
    val journey: StateFlow<BusJourneyUi?> = _journey
    private var journeyJob: Job? = null
    val focus: StateFlow<BusFocus?> = _focus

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
        // The diversions and notices: every five minutes.
        if (clock() - noticesAt >= Buses.NOTICES_EVERY_MS) {
            noticesAt = clock()
            withContext(io) { runCatching { org.json.JSONObject(fetch(Buses.noticesUrl(base))) }.getOrNull() }?.let { noticesDoc = it }
        }
        // The weekly lines and stops: once per tile.
        val missing = keys.filter { asked.add(it) }
        if (missing.isNotEmpty()) {
            val lines = withContext(io) { missing.associateWith { k -> runCatching { Buses.parseLines(fetch(Buses.linesUrl(base, k)), k) }.getOrNull() } }
            for ((k, t) in lines) if (t != null) lineTiles[k] = t else asked.remove(k)
        }
        publish()
        // An open card follows its bus; an open stop its buses on their way.
        _card.value?.let { c -> Buses.all(live.values).firstOrNull { it.id == c.id }?.let { _card.value = cardOf(it) } }
        // (A stop opened by a link to one that isn't saved gets its name and routes now.)
        _stop.value?.let { s ->
            findStop(s.id)?.let { st ->
                _stop.value = s.copy(name = s.name.ifEmpty { st.name }, routes = s.routes.ifEmpty { st.routes.map { it.number }.distinct() }, coming = comingRows(st))
            }
        }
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

    private fun findStop(id: String): BusStop? = lineTiles.values.firstNotNullOfOrNull { t -> t.stops.firstOrNull { it.id == id } } ?: found[id]

    fun tapBus(id: String) {
        val bus = Buses.all(live.values).firstOrNull { it.id == id } ?: return
        stopJob?.cancel()
        tripJob?.cancel()
        _stop.value = null
        cardTrip = null
        cardNote = if (bus.route.isEmpty() && bus.trip.isEmpty()) null else tx.t("busTripLooking")
        _card.value = cardOf(bus)
        _ui.value = _ui.value.copy(selectedBus = id, selectedStop = null)
        if (cardNote != null) tripJob = viewModelScope.launch { findTrip(bus) }
    }

    private suspend fun trip(id: String): BusTrip? = trips[id] ?: withContext(io) {
        runCatching { Buses.parseTrip(fetch(Buses.tripUrl(base, id))) }.getOrNull()
    }?.also { trips[id] = it }

    /**
     * The open card's trip (web main.js loadBusTrip): the one the bus
     * names; else, or when the timetable doesn't know it, the trip of its
     * route leaving the stops near it about now that best fits where it is.
     */
    private suspend fun findTrip(bus: Bus) {
        val now = clock() / 1000
        var own = if (bus.trip.isEmpty()) null else trip(bus.trip)?.takeIf { Buses.tripProgress(it, bus, now) != null }
        var guessed = false
        if (own == null && bus.route.isNotEmpty()) {
            val stops = Buses.routeStopsNear(lineTiles.values, bus)
            val ids = withContext(io) {
                stops.flatMap { st -> runCatching { Buses.tripsAboutNow(fetch(Buses.pastStopUrl(base, st)), bus.route, now) }.getOrDefault(emptyList()) }
            }.distinct().take(8)
            own = Buses.guessTrip(bus, ids.mapNotNull { trip(it) }, now)
            guessed = own != null
        }
        if (_card.value?.id != bus.id) return
        cardTrip = own?.let { it to guessed }
        cardNote = when {
            own == null -> tx.t("busNoTrip")
            guessed -> tx.t("busTripGuessed")
            else -> tx.t("busEstimated")
        }
        val cur = Buses.all(live.values).firstOrNull { it.id == bus.id } ?: bus
        _card.value = cardOf(cur)
    }

    private fun cardOf(bus: Bus): BusCard {
        val chosen = _ui.value.chosen
        val dirs = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        val t = cardTrip
        val notes = if (bus.route.isEmpty()) emptyList<NoticeRow>() to "" else noticeRows(listOf(bus.route), bus.lon, bus.lat)
        val progress = t?.let { Buses.tripProgress(it.first, bus, clock() / 1000) }
        return BusCard(
            id = bus.id,
            title = if (bus.route.isEmpty()) tx.t("busTitle") else "${tx.t("busTitle")} ${bus.route}",
            operator = bus.operator,
            heading = Buses.compass(bus.bearing)?.let { tx.t("busHeading", "dir" to dirs[it]) } ?: "",
            seen = if (bus.seen > 0) fmt.ago(maxOf(0.0, clock() / 1000.0 - bus.seen)) else "",
            route = bus.route,
            routeFav = if (bus.route.isEmpty() || !routesShared) null else routeFavs.any { it.route == bus.route && it.operator == bus.operator },
            routeAction = when {
                bus.route.isEmpty() -> null
                bus.route in chosen -> null
                chosen.isEmpty() -> tx.t("busOnlyRoute", "r" to bus.route)
                chosen.size < Buses.MAX_ROUTES -> tx.t("busAlsoRoute", "r" to bus.route)
                else -> null
            },
            source = if (bus.route.isEmpty()) tx.t("busNoRoute") else tx.t("busSource"),
            trip = progress?.let { p -> listOf(t!!.first.head.takeIf { it.isNotEmpty() }?.let { tx.t("busTowards", "dest" to it) }, fmt.delay(p.delayS.toInt())).filterNotNull().joinToString(" · ") } ?: "",
            next = progress?.next?.take(12)?.map { n ->
                StopRow(fmt.clock(n.eta), "", Buses.stopName(lineTiles.values, n.id) ?: n.id, stopId = n.id.takeIf { id -> findStop(id) != null })
            },
            tripNote = cardNote,
            notices = notes.first,
            noticesSource = notes.second,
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
        val notes = noticeRows(st.routes.map { it.number }, st.lon, st.lat, st.id)
        val sheet = StopSheet(
            id = st.id,
            name = st.name,
            routes = st.routes.map { it.number }.distinct(),
            departures = null,
            departuresNote = null,
            coming = comingRows(st),
            source = tx.t("busStopSource"),
            fav = stopFavs.any { it.id == st.id },
            notices = notes.first,
            noticesSource = notes.second,
        )
        _stop.value = sheet
        stopJob?.cancel()
        stopJob = viewModelScope.launch {
            val now = clock() / 1000
            val deps = withContext(io) { runCatching { Buses.departures(fetch(Buses.stopUrl(base, st)), now) }.getOrNull() }
            // London's stops: TfL's predictions first-hand, the timetable where it says nothing.
            val arrivals = if (Buses.isLondonStop(st.id)) {
                withContext(io) { runCatching { Buses.parseArrivals(fetch(Buses.arrivalsUrl(base, st.id))) }.getOrDefault(emptyList()) }
            } else {
                emptyList()
            }
            val rows = Buses.withArrivals(deps ?: emptyList(), arrivals, now).take(12)
            val cur = _stop.value?.takeIf { it.id == id } ?: return@launch
            _stop.value = cur.copy(
                departures = rows.map { (d, isLive) ->
                    val towards = if (d.head.isEmpty()) "" else tx.t("busTowards", "dest" to d.head)
                    StopRow(fmt.clock(d.t), d.route, listOf(towards, if (isLive) tx.t("busDepLive") else "").filter { it.isNotEmpty() }.joinToString(" · "))
                },
                departuresNote = when {
                    rows.isNotEmpty() -> null
                    deps == null -> tx.t("busStopNoTimes")
                    else -> tx.t("busStopNoDepartures")
                },
                source = if (rows.any { it.second }) tx.t("busStopSourceTfl") else cur.source,
            )
        }
    }

    private fun comingRows(st: BusStop): List<StopRow> =
        Buses.coming(Buses.all(live.values), st).map { (bus, m) -> StopRow("", bus.route, fmt.distance(m), bus.id) }

    /** "From here" / "To here" on a stop: an end of the bus journey; with both, it is planned. */
    fun journeyEnd(stopId: String, from: Boolean) {
        val st = findStop(stopId) ?: return
        val cur = _journey.value ?: BusJourneyUi()
        val next = if (from) cur.copy(from = st, to = cur.to?.takeIf { it.id != st.id }) else cur.copy(to = st, from = cur.from?.takeIf { it.id != st.id })
        stopJob?.cancel()
        _stop.value = null
        _ui.value = _ui.value.copy(selectedStop = null)
        journeyJob?.cancel()
        val a = next.from
        val b = next.to
        if (a == null || b == null) {
            _journey.value = next.copy(note = tx.t("busJourneyHelp"), journeys = emptyList())
            return
        }
        val keys = BusJourneys.journeyTiles(a.key, b.key)
        if (keys == null) {
            _journey.value = next.copy(note = tx.t("busJourneyFar"), journeys = emptyList())
            return
        }
        _journey.value = next.copy(note = tx.t("busJourneyLooking"), journeys = emptyList())
        journeyJob = viewModelScope.launch {
            // The lines tiles around both ends: the stops and which routes meet.
            val missing = keys.filter { it !in lineTiles && asked.add(it) }
            if (missing.isNotEmpty()) {
                val got = withContext(io) { missing.associateWith { k -> runCatching { Buses.parseLines(fetch(Buses.linesUrl(base, k)), k) }.getOrNull() } }
                for ((k, t) in got) if (t != null) lineTiles[k] = t else asked.remove(k)
            }
            val graph = BusGraph(keys.mapNotNull { k -> lineTiles[k]?.let { k to it } }.toMap())
            val reader = object : JourneyIo {
                override suspend fun board(stop: GStop) = withContext(io) {
                    runCatching { org.json.JSONObject(fetch(Buses.stopUrl(base, BusStop(stop.id, stop.key, stop.name, stop.lon, stop.lat, emptyList())))) }.getOrNull()
                }

                override suspend fun trip(id: String) = withContext(io) {
                    runCatching { org.json.JSONObject(fetch(Buses.tripUrl(base, id))).optJSONArray("s") }.getOrNull()
                }
            }
            val list = BusJourneys.plan(graph, a.id, b.id, clock() / 1000, reader)
            if (_journey.value?.from?.id != a.id || _journey.value?.to?.id != b.id) return@launch
            _journey.value = next.copy(note = tx.t(if (list.isEmpty()) "busJourneyNone" else "busJourneyNote"), journeys = list.map(::journeyRow))
        }
    }

    private fun journeyRow(j: BusJourney): BusJourneyRow = BusJourneyRow(
        times = "${fmt.clock(j.dep)} → ${fmt.clock(j.arr)}",
        meta = fmt.duration((j.arr - j.dep).toDouble()) + " · " + when (j.changes) {
            0 -> tx.t("routeDirect")
            1 -> tx.t("routeChange1")
            else -> tx.t("routeChanges", "n" to j.changes)
        },
        legs = j.legs.map { l ->
            when (l) {
                is JLeg.Walk -> tx.t("routeWalk", "to" to l.to.name, "min" to maxOf(1L, Math.round(l.secs / 60.0)))
                is JLeg.Ride -> "${fmt.clock(l.dep)} – ${fmt.clock(l.arr)} · ${l.route}" +
                    (if (l.head.isEmpty()) "" else " " + tx.t("busTowards", "dest" to l.head)) + " · ${l.from.name} → ${l.to.name}"
            }
        },
    )

    fun closeJourney() {
        journeyJob?.cancel()
        _journey.value = null
    }

    private var stopFavs: List<BusStop> = emptyList()

    /** The saved stops again (coming back to the screen: the WebView app may have changed them). */
    fun reloadStopFavs() {
        stopFavs = Buses.parseStopFavs(readStopFavs())
        for (s in stopFavs) if (findStop(s.id) == null) found[s.id] = s
        _stop.value?.let { _stop.value = it.copy(fav = stopFavs.any { f -> f.id == it.id }) }
    }

    private var routeFavs: List<RouteHit> = emptyList()

    /** The WebView app's list is there to add to. */
    private var routesShared = false

    /** The saved routes again (coming back to the screen). */
    fun reloadRouteFavs() {
        val stored = readRouteFavs()
        routesShared = stored != null
        routeFavs = Buses.parseRouteFavs(stored)
        _card.value?.let { c -> Buses.all(live.values).firstOrNull { it.id == c.id }?.let { _card.value = cardOf(it) } }
    }

    /** The star on a bus's card: its route saved or forgotten, with where the bus is now (the map goes there for it). */
    fun toggleRouteFav(busId: String) {
        val bus = Buses.all(live.values).firstOrNull { it.id == busId }?.takeIf { it.route.isNotEmpty() } ?: return
        val stored = readRouteFavs() ?: return
        routeFavs = Buses.toggleRouteFav(Buses.parseRouteFavs(stored), RouteHit(bus.route, bus.operator, bus.lon, bus.lat))
        writeRouteFavs(Buses.routeFavsJson(routeFavs))
        _card.value?.takeIf { it.id == busId }?.let { _card.value = cardOf(bus) }
    }

    /** The star on a stop's sheet: saved or forgotten. */
    fun toggleStopFav(stopId: String) {
        val st = findStop(stopId) ?: return
        stopFavs = Buses.toggleStopFav(Buses.parseStopFavs(readStopFavs()), st)
        writeStopFavs(Buses.stopFavsJson(stopFavs))
        _stop.value?.takeIf { it.id == stopId }?.let { _stop.value = it.copy(fav = stopFavs.any { f -> f.id == stopId }) }
    }

    /** The search box in Buses mode: null closes it; from two letters (or a route's number) the Worker is asked. */
    fun search(query: String?) {
        // The view's centre, which the Worker gets to a tenth of a degree only.
        val near = view?.let { (it[0] + it[2]) / 2 to (it[1] + it[3]) / 2 }
        searchJob?.cancel()
        if (query == null) {
            _search.value = null
            return
        }
        val q = query.trim()
        if (q.length < Buses.SEARCH_MIN || !Buses.searchable(q)) {
            _search.value = BusSearchUi(query, tx.t("busSearchHint"), saved = stopFavs, savedRoutes = routeFavs)
            return
        }
        _search.value = (_search.value ?: BusSearchUi()).copy(query = query, note = tx.t("busSearchLoading"))
        searchJob = viewModelScope.launch {
            delay(SEARCH_DEBOUNCE_MS)
            val r = withContext(io) { runCatching { Buses.parseSearch(fetch(Buses.searchUrl(base, q, near))) }.getOrNull() }
            _search.value = when {
                r == null -> BusSearchUi(query, tx.t("busSearchError"))
                r.stops.isEmpty() && r.routes.isEmpty() -> BusSearchUi(query, tx.t("busSearchNone"))
                else -> BusSearchUi(query, null, r.stops.take(8), r.routes.take(6))
            }
        }
    }

    /** A stop from the search: the map goes there and its sheet opens. */
    fun pickStop(stop: BusStop) {
        _search.value = null
        if (findStop(stop.id) == null) found[stop.id] = stop
        _focus.value = BusFocus(stop.lat, stop.lon, (_focus.value?.seq ?: 0) + 1)
        tapStop(stop.id)
    }

    /**
     * A saved stop's link (the bus stop widget, a shortcut): "<id>@<lon>,<lat>"
     * (web buses.js busLinkId). Buses mode on, the map there, its sheet open.
     */
    fun openLinkStop(link: String) {
        val id = link.substringBefore('@')
        val at = link.substringAfter('@', "").split(',').mapNotNull { it.toDoubleOrNull() }
        if (id.isEmpty() || at.size != 2) return
        val (x, y) = Buses.tileXY(at[0], at[1])
        setMode(true)
        // The saved stops may not be read yet (the screen is just opening): its name is there.
        reloadStopFavs()
        pickStop(stopFavs.firstOrNull { it.id == id } ?: BusStop(id, "$x/$y", "", at[0], at[1], emptyList()))
    }

    /** A saved route's link (a shortcut): "<route>@<lon>,<lat>". Buses mode on, the route chosen, the map there. */
    fun openLinkRoute(link: String) {
        val id = link.substringBefore('@')
        val at = link.substringAfter('@', "").split(',').mapNotNull { it.toDoubleOrNull() }
        if (id.isEmpty() || at.size != 2) return
        setMode(true)
        pickRoute(RouteHit(id, "", at[0], at[1]))
    }

    /** A route from the search: it is chosen and the map goes to it. */
    fun pickRoute(hit: RouteHit) {
        _search.value = null
        if (hit.route !in _ui.value.chosen) toggleRoute(hit.route)
        _focus.value = BusFocus(hit.lat, hit.lon, (_focus.value?.seq ?: 0) + 1)
    }

    /** The card or the stop's sheet closes. */
    fun close() {
        tripJob?.cancel()
        cardTrip = null
        cardNote = null
        stopJob?.cancel()
        _card.value = null
        _stop.value = null
        _ui.value = _ui.value.copy(selectedBus = null, selectedStop = null)
    }

    companion object {
        /** The Worker is asked once typing pauses. */
        const val SEARCH_DEBOUNCE_MS = 300L
    }
}
