package com.metranos.trainradar.nativeapp.route

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metranos.trainradar.nativeapp.plan.PlanSheets
import com.metranos.trainradar.nativeapp.plan.When
import com.metranos.trainradar.nativeapp.search.PlaceHit
import com.metranos.trainradar.nativeapp.search.Places
import com.metranos.trainradar.nativeapp.search.Station
import com.metranos.trainradar.nativeapp.text.Format
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** What the planner reads: the stations, the engine's journeys now, the plan-ahead engine's for a date. */
interface RouteData {
    fun stations(): List<Station>

    /** Dates can be chosen (the plan-ahead files are offered). */
    val planOffered: Boolean

    /** The plan's last day (YYYY-MM-DD) once it has started, or null. */
    val planUntil: String?

    /** journeysJson from the live engine, null when it isn't ready or fails. */
    suspend fun journeys(from: String, to: String, nowMs: Long): String?

    /** journeysJson by timetable from [whenMs], the plan loaded for [points] (lat, lon); null on failure. */
    suspend fun planned(points: List<Pair<Double, Double>>, from: String, to: String, whenMs: Long): String?

    /** Trains and buses together, with walks (the UK): null where there are no buses. */
    val mixed: com.metranos.trainradar.nativeapp.mixed.MixedSearch? get() = null
}

enum class RouteField { FROM, TO }

/** The suggestions under the field being typed in. */
data class RouteSuggest(val field: RouteField, val hits: List<PlaceHit>, val places: List<com.metranos.trainradar.nativeapp.mixed.MPlace> = emptyList())

/** The planner's sheet. [journeys] null: nothing to show yet (an end missing, or loading). */
data class RouteUi(
    val fromText: String = "",
    val toText: String = "",
    val from: End? = null,
    val to: End? = null,
    /** The date field, null where plan ahead isn't offered. */
    val plan: When? = null,
    val loading: Boolean = false,
    val journeys: List<JourneyRow>? = null,
    val count: String = "",
    /** "No way found from A to B…", when the search found nothing. */
    val none: String? = null,
    /** The mixed search's orders ("fastest", "fewest"…), empty where it isn't offered, and the one chosen. */
    val options: List<String> = emptyList(),
    val option: String = "fastest",
    /** A journey under way ("Start" on a mixed journey), or null. */
    val go: GoUi? = null,
)

/** A leg of the journey under way: done, in hand, or still to come. */
data class GoLeg(val text: String, val state: Int)

/** "On the way" (sheetui.js journeyGo): what to do now, when, the legs, and what the get-off alerts are doing ("on", "location", ""). */
data class GoUi(val what: String, val whenText: String, val legs: List<GoLeg>, val alerts: String = "")

/** The phone's get-off alerts (TripService): started with a journey's description, "on" / "location" / "". */
interface GoAlerts {
    fun start(tripJson: String): String
    fun stop()
}

/**
 * Origin → destination (web main.js renderRoute): how to get there in the
 * next hours between two stations or cities, direct or with up to three
 * changes, with live delays; for a chosen date, by timetable from the
 * plan-ahead engine. Searched again when an end or the date changes, and
 * each minute while the sheet is open (the delays move).
 */
class RouteModel(
    private val data: RouteData,
    private val fmt: Format,
    /** Spain: cities can be ends too. */
    private val cities: Boolean,
    /** A station's step-free state (1, 0 or null: not known), for the mixed search's "Step-free" option; null: not offered. */
    private val stepFree: ((String?) -> Int?)? = null,
    /** The get-off alerts; null: none (the journey under way is shown without them). */
    private val alerts: GoAlerts? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private var going: com.metranos.trainradar.nativeapp.mixed.MJourney? = null
    private var goAlerts = ""
    private var goJob: Job? = null

    /** "Start" on a mixed journey (its index in the list shown): it is followed by the clock, and the phone alerts before each stop to get off at. */
    /** The journey at [index] of the list shown, to save it (its trains as they were found). */
    /** The engine's journeys last shown (the rail planner's JSON), to save one. */
    private var railFound: String? = null

    /**
     * The trains of the journey at [index] of the list shown, to save with
     * a commute, and when it leaves (unix seconds): a mixed journey's when
     * that planner is showing, else the engine's. Null when it can't be saved.
     */
    fun saveLegsAt(index: Int): Pair<List<com.metranos.trainradar.nativeapp.commute.Commutes.SaveLeg>, Long>? {
        if (_ui.value.options.isNotEmpty()) {
            val j = journeyAt(index) ?: return null
            return Routes.saveLegs(fmt, j)?.let { it to j.dep }
        }
        return Routes.saveLegsRail(fmt, railFound, index)
    }

    fun journeyAt(index: Int): com.metranos.trainradar.nativeapp.mixed.MJourney? = ranked(mixedFound, _ui.value.option).getOrNull(index)

    fun go(index: Int) {
        val j = ranked(mixedFound, _ui.value.option).getOrNull(index) ?: return
        going = j
        goAlerts = ""
        startGoAlerts()
        goJob?.cancel()
        goJob = viewModelScope.launch {
            while (true) {
                drawGo()
                delay(GO_EVERY_MS)
            }
        }
    }

    /** The alerts, tried (again): after "My location" was allowed, they can start. */
    fun startGoAlerts() {
        val j = going ?: return
        val tx = fmt.tx
        fun name(p: com.metranos.trainradar.nativeapp.mixed.MPlace) = p.name.ifEmpty { tx.t("busStopTitle") }
        val trip = com.metranos.trainradar.nativeapp.mixed.Mixed.tripForAlerts(j, tx.t("goTitle")) { l ->
            tx.t("goGetOff", "to" to name(l.to)) to tx.t("goGetOffSoon", "route" to l.route.ifEmpty { l.number }, "to" to name(l.to))
        } ?: return
        goAlerts = alerts?.start(trip) ?: ""
        drawGo()
    }

    fun stopGo() {
        goJob?.cancel()
        goJob = null
        going = null
        goAlerts = ""
        alerts?.stop()
        _ui.value = _ui.value.copy(go = null)
    }

    private fun drawGo() {
        val j = going ?: return
        val tx = fmt.tx
        val now = clock() / 1000
        val step = com.metranos.trainradar.nativeapp.mixed.Mixed.journeyStep(j, now)
        fun name(p: com.metranos.trainradar.nativeapp.mixed.MPlace) = p.name.ifEmpty { tx.t("busStopTitle") }
        val l = step.leg
        val what = when {
            step.phase == "done" || l == null -> tx.t("goArrived")
            step.phase == "walk" -> tx.t("goWalkTo", "to" to name(l.to))
            step.phase == "wait" -> (l as com.metranos.trainradar.nativeapp.mixed.MLeg.Ride).let { tx.t("goBoard", "route" to it.route.ifEmpty { it.number }, "from" to name(it.from)) }
            else -> tx.t("goGetOff", "to" to name(l.to))
        }
        val mins = maxOf(0L, Math.round((step.at - now) / 60.0))
        val whenText = if (step.phase == "done") "" else "${fmt.clock(step.at)} · " + if (mins <= 0) tx.t("goNow") else tx.t("goIn", "min" to mins)
        val legs = j.legs.mapIndexed { i, leg ->
            val text = when (leg) {
                is com.metranos.trainradar.nativeapp.mixed.MLeg.Walk -> tx.t("routeWalk", "to" to name(leg.to), "min" to maxOf(1L, Math.round(leg.secs / 60.0)))
                is com.metranos.trainradar.nativeapp.mixed.MLeg.Ride ->
                    "${leg.route.ifEmpty { leg.number }.ifEmpty { "?" }} ${fmt.clock(leg.dep)} ${name(leg.from)} → ${fmt.clock(leg.arr)} ${name(leg.to)}"
            }
            GoLeg(text, if (i < step.i) -1 else if (i == step.i) 0 else 1)
        }
        _ui.value = _ui.value.copy(go = GoUi(what, whenText, legs, goAlerts))
    }

    override fun onCleared() {
        // The alerts go on without the screen (a foreground service); only "Stop" ends them.
        goJob?.cancel()
    }

    private val _ui = MutableStateFlow(RouteUi(plan = planWhen(null)))
    private val _suggest = MutableStateFlow<RouteSuggest?>(null)
    val ui: StateFlow<RouteUi> = _ui
    val suggest: StateFlow<RouteSuggest?> = _suggest

    private var whenMs: Long? = null
    private var seq = 0
    private var ticking: Job? = null
    private var placesJob: Job? = null
    private var mixedFound: List<com.metranos.trainradar.nativeapp.mixed.MJourney> = emptyList()

    private fun ranked(list: List<com.metranos.trainradar.nativeapp.mixed.MJourney>, option: String) =
        com.metranos.trainradar.nativeapp.mixed.Mixed.rank(list, option, stepFree ?: { null })

    private fun mixedOptions() = if (stepFree != null) MIXED_OPTIONS.take(3) + "stepfree" + MIXED_OPTIONS.drop(3) else MIXED_OPTIONS

    /** The mixed search's order: the journeys found are shown again that way. */
    fun setOption(option: String) {
        val u = _ui.value
        if (option !in u.options) return
        val rows = Routes.mixedRows(fmt, ranked(mixedFound, option))
        _ui.value = u.copy(option = option, journeys = if (u.journeys == null) null else rows, count = if (rows.isEmpty()) "" else Routes.count(fmt, rows))
    }

    /** A bus stop or a place from the suggestions (the UK). */
    fun pickPlace(field: RouteField, place: com.metranos.trainradar.nativeapp.mixed.MPlace) {
        val end = End.OfPlace(place)
        _ui.value = when (field) {
            RouteField.FROM -> _ui.value.copy(from = end, fromText = end.name)
            RouteField.TO -> _ui.value.copy(to = end, toText = end.name)
        }
        placesJob?.cancel()
        _suggest.value = null
        search()
    }

    private fun asPlace(end: End): com.metranos.trainradar.nativeapp.mixed.MPlace? = when (end) {
        is End.OfStation -> com.metranos.trainradar.nativeapp.mixed.MPlace(end.station.id, end.station.name, end.station.lon, end.station.lat, "station")
        is End.OfPlace -> end.place
        is End.OfCity -> null
    }

    /** The sheet opens; an end given here ("Trains to…" on a station) replaces the one chosen before. */
    fun open(from: End? = null, to: End? = null) {
        var u = _ui.value
        if (from != null) u = u.copy(from = from, fromText = from.name)
        if (to != null) u = u.copy(to = to, toText = to.name)
        _ui.value = u
        _suggest.value = null
        search()
        ticking?.cancel()
        ticking = viewModelScope.launch {
            while (true) {
                delay(REFRESH_MS)
                if (whenMs == null) search(quiet = true)
            }
        }
    }

    fun close() {
        ticking?.cancel()
        ticking = null
        _suggest.value = null
    }

    /** Typing in a field: that end is no longer chosen; places are suggested from two letters. */
    fun type(field: RouteField, text: String) {
        seq++
        _ui.value = when (field) {
            RouteField.FROM -> _ui.value.copy(fromText = text, from = null, journeys = null, none = null, loading = false)
            RouteField.TO -> _ui.value.copy(toText = text, to = null, journeys = null, none = null, loading = false)
        }
        val hits = Places.search(text, data.stations(), 8, setOf(Places.Kind.CITY, Places.Kind.STATION), areas = cities)
        _suggest.value = if (hits.isEmpty()) null else RouteSuggest(field, hits)
        // The UK: bus stops and places by name too, once typing pauses.
        placesJob?.cancel()
        val mixed = data.mixed ?: return
        placesJob = viewModelScope.launch {
            delay(PLACES_DEBOUNCE_MS)
            val places = mixed.places(text)
            if (places.isNotEmpty()) _suggest.value = RouteSuggest(field, hits.take(4), places)
        }
    }

    fun pick(field: RouteField, hit: PlaceHit) {
        val end = when (hit) {
            is PlaceHit.OfStation -> End.OfStation(hit.station)
            is PlaceHit.OfCity -> End.OfCity(hit.city)
            else -> return
        }
        _ui.value = when (field) {
            RouteField.FROM -> _ui.value.copy(from = end, fromText = end.name)
            RouteField.TO -> _ui.value.copy(to = end, toText = end.name)
        }
        _suggest.value = null
        search()
    }

    fun swap() {
        val u = _ui.value
        _ui.value = u.copy(from = u.to, to = u.from, fromText = u.toText, toText = u.fromText)
        _suggest.value = null
        search()
    }

    /** The date and time (plan ahead), or null for now. */
    fun setWhen(ms: Long?) {
        whenMs = ms
        search()
    }

    private fun planWhen(ms: Long?, loading: Boolean = false, noData: Boolean = false): When? =
        if (data.planOffered) When(ms, data.planUntil, fmt.zoneId.id, loading, noData) else null

    /** Search with the ends and date as they are; [quiet]: the minute's refresh keeps the list while it reads. */
    private fun search(quiet: Boolean = false) {
        val mine = ++seq
        val u = _ui.value
        val from = u.from
        val to = u.to
        val ms = whenMs
        if (from == null || to == null) {
            _ui.value = u.copy(plan = planWhen(ms), journeys = null, none = null, loading = false)
            return
        }
        val mixed = data.mixed
        val pa = asPlace(from)
        val pb = asPlace(to)
        if (mixed != null && ms == null && pa != null && pb != null) {
            if (!quiet) _ui.value = u.copy(plan = planWhen(null), loading = true, journeys = null, none = null, options = mixedOptions())
            viewModelScope.launch {
                val list = mixed.plan(pa, pb, clock() / 1000)
                if (mine != seq) return@launch
                mixedFound = list
                val rows = Routes.mixedRows(fmt, ranked(list, _ui.value.option))
                _ui.value = _ui.value.copy(
                    plan = planWhen(null), loading = false, journeys = rows, options = mixedOptions(),
                    count = if (rows.isEmpty()) "" else Routes.count(fmt, rows),
                    none = if (list.isEmpty()) fmt.tx.t("routeNone", "from" to from.name, "to" to to.name) else null,
                )
            }
            return
        }
        val stations = data.stations()
        val a = Routes.endStations(from, stations)
        val b = Routes.endStations(to, stations)
        val noData = ms != null && PlanSheets.beyond(ms, data.planUntil, fmt.zoneId)
        if (noData) {
            _ui.value = u.copy(plan = planWhen(ms, noData = true), journeys = emptyList(), count = "", none = null, loading = false)
            return
        }
        if (!quiet) _ui.value = u.copy(plan = planWhen(ms, loading = ms != null), loading = true, journeys = null, none = null)
        viewModelScope.launch {
            val ids = a.joinToString(",") { it.id } to b.joinToString(",") { it.id }
            val json = if (ms == null) {
                data.journeys(ids.first, ids.second, clock())
            } else {
                data.planned((a + b).map { it.lat to it.lon }, ids.first, ids.second, ms)
            }
            if (mine != seq) return@launch
            railFound = json
            val rows = Routes.journeys(fmt, json)
            _ui.value = _ui.value.copy(
                plan = planWhen(ms),
                loading = false,
                journeys = rows,
                count = if (rows.isEmpty()) "" else Routes.count(fmt, rows),
                none = if (rows.isEmpty()) fmt.tx.t("routeNone", "from" to from.name, "to" to to.name) else null,
            )
        }
    }

    companion object {
        /** The live delays move: the search runs again each minute (main.js renderRoute). */
        const val REFRESH_MS = 60_000L
        const val PLACES_DEBOUNCE_MS = 350L

        /** The journey under way is drawn again this often (main.js: fifteen seconds). */
        const val GO_EVERY_MS = 15_000L

        /** The orders offered for mixed journeys; "stepfree" is added where the stations' access data is. */
        val MIXED_OPTIONS = listOf("fastest", "fewest", "walkless", "bus", "rail")
    }
}
