package com.metranos.trainradar.nativeapp.mixed

import com.metranos.trainradar.nativeapp.buses.BusJourney
import com.metranos.trainradar.nativeapp.buses.JLeg
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** A place of a journey: a station or stop ([id]), or just somewhere. [kind]: "station", "stop" or "place". [key]: a stop's tile. */
data class MPlace(val id: String?, val name: String, val lon: Double, val lat: Double, val kind: String = "place", val key: String? = null)

/** A leg of a mixed journey. */
sealed interface MLeg {
    val from: MPlace
    val to: MPlace

    /** [mode]: "rail" or "bus". [delay]: seconds, null when unknown (buses, timetable-only trains). */
    data class Ride(
        val mode: String,
        val route: String,
        val number: String,
        val head: String,
        val trip: String,
        override val from: MPlace,
        override val to: MPlace,
        val dep: Long,
        val arr: Long,
        val delay: Int? = null,
    ) : MLeg

    data class Walk(override val from: MPlace, override val to: MPlace, val secs: Long, val m: Int) : MLeg
}

/** One journey: when it leaves and arrives, its changes, its seconds on foot and its modes. */
data class MJourney(val dep: Long, val arr: Long, val changes: Int, val walkS: Long, val modes: List<String>, val legs: List<MLeg>)

/** A bus between two stations, handed to the engine's search as a link. */
class BridgeLink(val from: String, val to: String, val dep: Long, val arr: Long, val legs: List<MLeg>)

/** What the search asks: the stations, the stops near a place, the engine's journeys and bridges, the bus planner. */
interface MixedIo {
    val stations: List<MPlace>

    /** The bus stops within [m] metres of a place, nearest first. */
    suspend fun stopsNear(place: MPlace, m: Double): List<MPlace>

    /** The engine's journeys between stations (journeysLinksJson), as its JSON; [links] one per line. */
    suspend fun rail(fromIds: List<String>, toIds: List<String>, departS: Long, links: String = ""): String?

    /** The engine's station pairs a bus might help with (bridgesJson), or null where there are none to ask. */
    suspend fun bridges(fromIds: List<String>, toIds: List<String>, departS: Long): String?

    suspend fun bus(from: MPlace, to: MPlace, departS: Long): List<BusJourney>
}

/**
 * One journey search for rail, the Underground and buses, with walks, on
 * the device (docs/uk-multimodal/PLAN.md M1; web/js/mixed.js ported). It
 * puts together what the app's two searches answer: the engine's journeys
 * between stations and the bus planner's between stops, with a walk at
 * each end, or a bus to and from the railway where no station is within a
 * walk. Where the user is, or is going, stays on the device: only stops
 * and stations are ever asked about.
 */
object Mixed {
    private const val WALK_MPS = 1.2

    /** A walk is this much longer than the straight line. */
    private const val DETOUR = 1.3

    /** A station this near is walked to; further, a bus is looked for. */
    const val STATION_WALK_M = 1000.0

    /** Stations this near can be the railway's end of a bus ride. */
    const val HUB_M = 8000.0
    const val STOP_WALK_M = 500.0

    /** Ends this near are simply walked. */
    const val WALK_ONLY_M = 1500.0
    private const val BUS_ONLY_M = 40_000.0

    /** Time to get from a street to a platform, or off a bus to one. */
    private const val STATION_S = 120L
    private const val BRIDGE_MIN_M = 5000.0
    private const val BRIDGES = 3
    private const val BRIDGE_BUSES = 3

    val OPTIONS = listOf("fastest", "fewest", "walkless", "stepfree", "bus", "rail")

    fun metres(a: MPlace, b: MPlace): Double {
        val x = (b.lon - a.lon) * cos((a.lat + b.lat) / 2 * PI / 180)
        return hypot(x, b.lat - a.lat) * 111_320
    }

    fun walkSecs(m: Double): Long = (m * DETOUR / WALK_MPS).roundToLong()

    private fun walk(from: MPlace, to: MPlace): MLeg.Walk {
        val m = metres(from, to)
        return MLeg.Walk(from, to, walkSecs(m), (m * DETOUR).roundToInt())
    }

    /** A walk worth showing (the stop or station isn't the place itself). */
    private fun walkIf(from: MPlace, to: MPlace): List<MLeg> = if (metres(from, to) > 40) listOf(walk(from, to)) else emptyList()

    /** The bus planner's legs as a mixed journey's. */
    fun busLegs(j: BusJourney): List<MLeg> = j.legs.map { l ->
        fun p(x: com.metranos.trainradar.nativeapp.buses.JPlace) = MPlace(x.id, x.name, x.lon, x.lat, "stop")
        when (l) {
            is JLeg.Walk -> MLeg.Walk(p(l.from), p(l.to), l.secs, l.m)
            is JLeg.Ride -> MLeg.Ride("bus", l.route, "", l.head, l.trip, p(l.from), p(l.to), l.dep, l.arr)
        }
    }

    /** The engine's journey → legs; a link step is the bus between two stations, with its own legs. */
    fun railLegs(j: JSONObject, stationById: Map<String, MPlace>, links: List<BridgeLink> = emptyList()): List<MLeg> {
        fun at(id: String, name: String) = stationById[id] ?: MPlace(id, name, Double.NaN, Double.NaN, "station")
        val steps = j.optJSONArray("steps") ?: return emptyList()
        return (0 until steps.length()).mapNotNull { steps.optJSONObject(it) }.flatMap { s ->
            val from = at(s.optString("from"), s.optString("from_name"))
            val to = at(s.optString("to"), s.optString("to_name"))
            when (s.optString("kind")) {
                "link" -> links.getOrNull(s.optInt("index", -1))?.legs ?: emptyList()
                "walk" -> listOf(MLeg.Walk(from, to, s.optLong("secs"), (s.optLong("secs") * WALK_MPS).roundToInt()))
                else -> listOf(
                    MLeg.Ride(
                        "rail", s.optString("route"), s.optString("number"), s.optString("headsign"), s.optString("trip_id"), from, to,
                        s.optLong("expected_dep"), s.optLong("expected_arr"), if (s.isNull("delay")) null else s.optInt("delay"),
                    ),
                )
            }
        }
    }

    /** Legs → a journey: when it leaves (the first ride less the walk to it) and arrives, its changes, its time on foot and its modes. */
    fun journeyOf(legs: List<MLeg>, nowS: Long): MJourney {
        val rides = legs.filterIsInstance<MLeg.Ride>()
        val walkS = legs.sumOf { if (it is MLeg.Walk) it.secs else 0L }
        if (rides.isEmpty()) return MJourney(nowS, nowS + walkS, 0, walkS, emptyList(), legs)
        fun secs(l: MLeg) = if (l is MLeg.Walk) l.secs else 0L
        val before = legs.subList(0, legs.indexOf(rides.first())).sumOf(::secs)
        val after = legs.subList(legs.lastIndexOf(rides.last()) + 1, legs.size).sumOf(::secs)
        return MJourney(rides.first().dep - before, rides.last().arr + after, rides.size - 1, walkS, rides.map { it.mode }.distinct(), legs)
    }

    private fun keyOf(j: MJourney) = j.legs.joinToString(">") { l ->
        when (l) {
            is MLeg.Walk -> "w"
            is MLeg.Ride -> "${l.mode}:${l.trip.ifEmpty { "${l.route}@${l.dep}" }}"
        }
    }

    /** The best of some journeys: each set of rides once; none that another beats or equals on every count. */
    fun bestOf(list: List<MJourney>, limit: Int = 8): List<MJourney> {
        val byKey = LinkedHashMap<String, MJourney>()
        for (j in list) {
            val had = byKey[keyOf(j)]
            if (had == null || j.arr < had.arr) byKey[keyOf(j)] = j
        }
        val all = byKey.values.sortedWith(compareBy({ it.arr }, { it.changes }))
        return all.filter { j ->
            all.none { o ->
                o !== j && o.arr <= j.arr && o.dep >= j.dep && o.changes <= j.changes && o.walkS <= j.walkS &&
                    (o.arr < j.arr || o.dep > j.dep || o.changes < j.changes || o.walkS < j.walkS)
            }
        }.take(limit)
    }

    /**
     * Whether a journey is step-free as far as is known: [stepFree] gives 1,
     * 0 or null (not known) for a station. Every station a train is boarded
     * or left at must not be a known 0, and at least one a known 1. Buses
     * and walks don't count against it (Britain's buses are low-floor).
     */
    fun isStepFree(j: MJourney, stepFree: (String?) -> Int?): Boolean {
        var known = 0
        for (l in j.legs) {
            if (l !is MLeg.Ride || l.mode != "rail") continue
            for (id in listOf(l.from.id, l.to.id)) when (stepFree(id)) {
                0 -> return false
                1 -> known++
                else -> {}
            }
        }
        return known > 0 || j.legs.none { it is MLeg.Ride && it.mode == "rail" }
    }

    /** The journeys ordered and kept as an option asks (the sheet's chips). */
    fun rank(list: List<MJourney>, option: String = "fastest", stepFree: (String?) -> Int? = { null }): List<MJourney> {
        fun only(mode: String) = list.filter { j -> j.modes.isNotEmpty() && j.modes.all { it == mode } }.sortedBy { it.arr }
        return when (option) {
            "stepfree" -> list.filter { j -> j.legs.any { it is MLeg.Ride } && isStepFree(j, stepFree) }.sortedBy { it.arr }
            "bus" -> only("bus")
            "rail" -> only("rail")
            "fewest" -> list.sortedWith(compareBy({ it.changes }, { it.arr }))
            "walkless" -> list.sortedWith(compareBy({ (it.walkS / 120.0).roundToLong() }, { it.arr }))
            else -> list.sortedWith(compareBy({ it.arr }, { it.changes }))
        }
    }

    /** Where one is in a journey under way, by the clock: the phase, the leg in hand and its index, and when it ends. */
    data class Step(val phase: String, val leg: MLeg?, val i: Int, val at: Long)

    /**
     * Where one is in a journey under way ("on the way", mixed.js
     * journeyStep), by the clock: "walk" (walking to the leg's end, there
     * at [Step.at]), "wait" (at the leg's start, it leaves at [Step.at]),
     * "ride" (on it, off at [Step.at]) or "done". A walk's times come from
     * the rides around it.
     */
    fun journeyStep(j: MJourney, nowS: Long): Step {
        val legs = j.legs
        val span = arrayOfNulls<LongArray>(legs.size)
        legs.forEachIndexed { i, l -> if (l is MLeg.Ride) span[i] = longArrayOf(l.dep, l.arr) }
        for (i in legs.indices) {
            if (span[i] != null) continue
            val prev = (i - 1 downTo 0).firstNotNullOfOrNull { span[it] }
            val nextIdx = (i + 1 until legs.size).firstOrNull { legs[it] is MLeg.Ride }
            val start = when {
                prev != null -> prev[1]
                nextIdx != null -> (legs[nextIdx] as MLeg.Ride).dep - (i until nextIdx).sumOf { (legs[it] as? MLeg.Walk)?.secs ?: 0L }
                else -> j.dep
            }
            span[i] = longArrayOf(start, start + (legs[i] as MLeg.Walk).secs)
        }
        for (i in legs.indices) {
            val l = legs[i]
            val (start, end) = span[i]!!.let { it[0] to it[1] }
            if (l is MLeg.Walk) {
                if (nowS < end) return Step("walk", l, i, end)
            } else {
                if (nowS < start) return Step("wait", l, i, start)
                if (nowS < end) return Step("ride", l, i, end)
            }
        }
        return Step("done", legs.lastOrNull(), legs.size, j.arr)
    }

    /**
     * A journey as the app's get-off service takes it (TripRules.java;
     * mixed.js tripForAlerts): a leg per ride, the stop to get off at,
     * when, and how near to say it (a bus stop 350 m before, a station
     * 1.2 km: trains are faster). [text] gives each alert's title and text.
     * Null when there is nothing to alert for.
     */
    fun tripForAlerts(j: MJourney, ongoing: String, text: (MLeg.Ride) -> Pair<String, String>): String? {
        val legs = org.json.JSONArray()
        for (l in j.legs) {
            if (l !is MLeg.Ride || l.to.lat.isNaN() || l.to.lon.isNaN()) continue
            val (title, body) = text(l)
            legs.put(
                JSONObject().put("name", l.to.name).put("lat", l.to.lat).put("lon", l.to.lon).put("arr", l.arr)
                    .put("near", if (l.mode == "rail") 1200 else 350).put("title", title).put("text", body),
            )
        }
        return if (legs.length() == 0) null else JSONObject().put("ongoing", ongoing).put("legs", legs).toString()
    }

    private fun array(json: String?): List<JSONObject> {
        if (json.isNullOrBlank() || json == "null") return emptyList()
        val a = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }

    private suspend fun <T> soft(default: T, block: suspend () -> T): T = try {
        block()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        default
    }

    /** The buses between the pairs of stations the engine proposes, as links for its search. */
    suspend fun bridgeLinks(io: MixedIo, stationById: Map<String, MPlace>, fromIds: List<String>, toIds: List<String>, depart: Long, onStage: (String) -> Unit = {}): List<BridgeLink> {
        val pairs = array(soft(null) { io.bridges(fromIds, toIds, depart) }).take(BRIDGES)
        if (pairs.isEmpty()) return emptyList()
        onStage("railToBus")
        return coroutineScope {
            pairs.map { p ->
                async {
                    val x = stationById[p.optString("from")] ?: return@async emptyList<BridgeLink>()
                    val y = stationById[p.optString("to")] ?: return@async emptyList<BridgeLink>()
                    val a = soft(emptyList()) { io.stopsNear(x, 300.0) }.firstOrNull() ?: return@async emptyList()
                    val b = soft(emptyList()) { io.stopsNear(y, 300.0) }.firstOrNull() ?: return@async emptyList()
                    if (a.id == b.id) return@async emptyList()
                    val ready = p.optLong("ready")
                    val off = ready + walkSecs(metres(x, a)) + STATION_S
                    soft(emptyList()) { io.bus(a, b, off) }.filter { j -> j.legs.any { it is JLeg.Ride } }.sortedBy { it.arr }.take(BRIDGE_BUSES).map { j ->
                        val legs = walkIf(x, a) + busLegs(j) + walkIf(b, y)
                        val whole = journeyOf(legs, ready)
                        BridgeLink(x.id!!, y.id!!, whole.dep - STATION_S, whole.arr + STATION_S, legs)
                    }
                }
            }.awaitAll().flatten()
        }
    }

    private class Side(val near: List<MPlace>, val hubs: List<MPlace>, val stops: List<MPlace>)

    /**
     * Journeys from [from] to [to], leaving from [nowS]; the soonest
     * arrival first. [onStage] says what is being looked for ("bus",
     * "busToRail", "rail", "railToBus").
     */
    suspend fun plan(from: MPlace, to: MPlace, nowS: Long, io: MixedIo, onStage: (String) -> Unit = {}): List<MJourney> = coroutineScope {
        val found = java.util.Collections.synchronizedList(ArrayList<MJourney>())
        fun add(legs: List<MLeg>) {
            if (legs.any { it is MLeg.Ride }) found += journeyOf(legs, nowS)
        }
        val straight = metres(from, to)
        if (straight <= WALK_ONLY_M) found += journeyOf(listOf(walk(from, to)), nowS)
        val stationById = io.stations.filter { it.id != null }.associateBy { it.id!! }
        suspend fun side(end: MPlace): Side {
            val byDistance = io.stations.map { it to metres(end, it) }.sortedBy { it.second }
            val own = if (end.kind == "station") stationById[end.id] else null
            val near = if (own != null) listOf(own) else byDistance.filter { it.second <= STATION_WALK_M }.take(3).map { it.first }
            val hubs = if (near.isNotEmpty()) emptyList() else byDistance.filter { it.second <= HUB_M }.take(2).map { it.first }
            val stops = if (end.kind == "stop") listOf(end) else soft(emptyList()) { io.stopsNear(end, STOP_WALK_M) }.take(2)
            return Side(near, hubs, stops)
        }
        val sideA = async { side(from) }
        val sideB = async { side(to) }
        val a = sideA.await()
        val b = sideB.await()
        suspend fun busJourneys(x: MPlace?, y: MPlace?, departS: Long): List<BusJourney> =
            if (x != null && y != null && x.id != y.id) soft(emptyList()) { io.bus(x, y, departS) } else emptyList()

        // By bus all the way.
        val busDirect = async {
            if (a.stops.isEmpty() || b.stops.isEmpty() || straight > BUS_ONLY_M) return@async
            onStage("bus")
            val t0 = nowS + walkSecs(metres(from, a.stops[0]))
            for (j in busJourneys(a.stops[0], b.stops[0], t0)) {
                if (j.legs.none { it is JLeg.Ride }) continue
                add(walkIf(from, a.stops[0]) + busLegs(j) + walkIf(b.stops[0], to))
            }
        }

        // By rail, with a walk or a bus at each end.
        val byRail = async {
            class Access(val legs: List<MLeg>, val t: Long)
            val access = LinkedHashMap<String, Access>()
            for (s in a.near) {
                val m = metres(from, s)
                access[s.id!!] = Access(walkIf(from, s), nowS + if (m > 40) walkSecs(m) + STATION_S else 0)
            }
            if (a.near.isEmpty() && a.stops.isNotEmpty()) {
                onStage("busToRail")
                for (hub in a.hubs) {
                    val stop = soft(emptyList()) { io.stopsNear(hub, 300.0) }.firstOrNull() ?: continue
                    val j = busJourneys(a.stops[0], stop, nowS + walkSecs(metres(from, a.stops[0]))).minByOrNull { it.arr } ?: continue
                    if (j.legs.none { it is JLeg.Ride }) continue
                    access[hub.id!!] = Access(walkIf(from, a.stops[0]) + busLegs(j) + walkIf(stop, hub), j.arr + walkSecs(metres(stop, hub)) + STATION_S)
                }
            }
            val ends = b.near.ifEmpty { b.hubs }
            if (access.isEmpty() || ends.isEmpty()) return@async
            onStage("rail")
            val depart = access.values.minOf { it.t }
            val fromIds = access.keys.toList()
            val endIds = ends.map { it.id!! }
            val rail = ArrayList(array(soft(null) { io.rail(fromIds, endIds, depart) }))
            // A bus between two trains: the pairs the engine proposes, then the search again with those rides.
            val links = if (straight > BRIDGE_MIN_M) bridgeLinks(io, stationById, fromIds, endIds, depart, onStage) else emptyList()
            if (links.isNotEmpty()) {
                val text = links.joinToString("\n") { listOf(it.from, it.to, it.dep, it.arr).joinToString("\t") }
                rail += array(soft(null) { io.rail(fromIds, endIds, depart, text) }).filter { j ->
                    val st = j.optJSONArray("steps")
                    st != null && (0 until st.length()).any { st.optJSONObject(it)?.optString("kind") == "link" }
                }
            }
            var egressAsked = 0
            for (rj in rail) {
                val legs = railLegs(rj, stationById, links)
                val rides = legs.filterIsInstance<MLeg.Ride>()
                if (rides.isEmpty()) continue
                val acc = access[legs.first().from.id] ?: continue
                // The first train must leave after one can be on its platform.
                if (rides.first().dep < acc.t) continue
                val last = legs.last().to
                if (b.near.any { it.id == last.id }) {
                    add(acc.legs + legs + walkIf(last, to))
                } else if (b.stops.isNotEmpty() && egressAsked < 3) {
                    // The rest by bus from the station (a few answers at most).
                    egressAsked++
                    onStage("railToBus")
                    val stop = soft(emptyList()) { io.stopsNear(last, 300.0) }.firstOrNull() ?: continue
                    val off = rides.last().arr + walkSecs(metres(last, stop)) + STATION_S
                    val j = busJourneys(stop, b.stops[0], off).minByOrNull { it.arr } ?: continue
                    if (j.legs.any { it is JLeg.Ride }) add(acc.legs + legs + walkIf(last, stop) + busLegs(j) + walkIf(b.stops[0], to))
                }
            }
        }
        busDirect.await()
        byRail.await()
        bestOf(found.toList())
    }
}
