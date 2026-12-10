package com.metranos.trainradar.nativeapp.buses

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

/** A place of a bus journey: a stop. */
data class JPlace(val id: String, val name: String, val lon: Double, val lat: Double)

/** A leg of a bus journey: a ride, or a walk between two stops. */
sealed interface JLeg {
    val from: JPlace
    val to: JPlace

    data class Ride(val route: String, val operator: String, val head: String, val trip: String, override val from: JPlace, override val to: JPlace, val dep: Long, val arr: Long) : JLeg

    data class Walk(override val from: JPlace, override val to: JPlace, val secs: Long, val m: Int) : JLeg
}

/** One bus journey: when it leaves and arrives (unix seconds) and its legs. */
data class BusJourney(val dep: Long, val arr: Long, val changes: Int, val legs: List<JLeg>)

/** A stop in the journeys' graph, with the routes ("number|operator") that call there. */
class GStop(val id: String, val name: String, val lon: Double, val lat: Double, val key: String, val routes: MutableSet<String> = LinkedHashSet())

/** What the planner asks the Worker: a stop's board and a trip's stops, each null on failure. */
interface JourneyIo {
    suspend fun board(stop: GStop): JSONObject?
    suspend fun trip(id: String): JSONArray?
}

/**
 * The stops and routes of the line tiles, and the stops near a place
 * (web/js/busjourney.js busGraph).
 */
class BusGraph(tiles: Map<String, LinesTile>) {
    val stops = LinkedHashMap<String, GStop>()
    val routes = HashMap<String, MutableSet<String>>()
    private val grid = HashMap<String, MutableList<GStop>>()

    init {
        for ((key, tile) in tiles) {
            for (s in tile.stops) {
                val stop = stops.getOrPut(s.id) {
                    GStop(s.id, s.name, s.lon, s.lat, key).also { grid.getOrPut(cell(it.lon, it.lat)) { ArrayList() } += it }
                }
                for (r in s.routes) {
                    val k = BusJourneys.routeKey(r.number, r.operator)
                    stop.routes += k
                    routes.getOrPut(k) { LinkedHashSet() } += stop.id
                }
            }
        }
    }

    private fun cell(lon: Double, lat: Double) = "${floor(lon / CELL).toInt()}/${floor(lat / CELL).toInt()}"

    /** The stops within [m] metres, nearest first. */
    fun near(lon: Double, lat: Double, m: Double): List<Pair<GStop, Double>> {
        val out = ArrayList<Pair<GStop, Double>>()
        val cx = floor(lon / CELL).toInt()
        val cy = floor(lat / CELL).toInt()
        val span = ceil(m / (CELL * 111_320 * cos(lat * PI / 180))).toInt() + 1
        for (x in cx - span..cx + span) for (y in cy - span..cy + span) {
            for (stop in grid["$x/$y"] ?: continue) {
                val d = BusJourneys.metres(lon, lat, stop.lon, stop.lat)
                if (d <= m) out += stop to d
            }
        }
        return out.sortedBy { it.second }
    }

    private companion object {
        const val CELL = 0.004 // degrees: the grid the stops are looked up by
    }
}

/**
 * Bus journeys from one stop to another, planned on the device
 * (docs/plan-buses.md; web/js/busjourney.js ported): no journey planner on
 * a server. From the line tiles, how many more buses each route is from
 * the destination; then, ride by ride from the origin, only the routes that
 * can still get there are asked for, and their real trips say where and
 * when they go. Changes are at a shared stop or a short walk.
 */
object BusJourneys {
    private const val WALK_MPS = 1.25

    /** Stops this near count as the same place: the other side of the road. */
    const val SAME_PLACE_M = 150.0

    /** A change on foot between two stops, at most. */
    const val CHANGE_WALK_M = 250.0
    private const val CHANGE_S = 60
    private const val MAX_BOARDS = 8
    private const val MAX_TRIPS = 16

    fun metres(aLon: Double, aLat: Double, bLon: Double, bLat: Double): Double {
        val x = (bLon - aLon) * cos((aLat + bLat) / 2 * PI / 180)
        val y = bLat - aLat
        return sqrt(x * x + y * y) * 111_320
    }

    private fun walkS(m: Double): Long = (m / WALK_MPS).roundToLong()

    fun routeKey(number: String, operator: String) = "$number|$operator"

    /**
     * How many more buses each route is from the stops [destIds]: 0 when
     * it calls at one, 1 when it meets a route that does… up to [max].
     */
    fun routeHops(graph: BusGraph, destIds: Collection<String>, max: Int = 3): Map<String, Int> {
        val hops = LinkedHashMap<String, Int>()
        var frontier = ArrayList<String>()
        for (id in destIds) for (k in graph.stops[id]?.routes ?: emptySet()) {
            if (k !in hops) {
                hops[k] = 0
                frontier += k
            }
        }
        var h = 1
        while (h <= max && frontier.isNotEmpty()) {
            val next = ArrayList<String>()
            val seen = HashSet<String>()
            for (k in frontier) for (id in graph.routes[k] ?: emptySet()) {
                if (!seen.add(id)) continue
                val stop = graph.stops[id] ?: continue
                for ((other, _) in graph.near(stop.lon, stop.lat, CHANGE_WALK_M)) for (r in other.routes) {
                    if (r !in hops) {
                        hops[r] = h
                        next += r
                    }
                }
            }
            frontier = next
            h++
        }
        return hops
    }

    private class Source(val stop: GStop, val t: Long, val legs: List<JLeg>)

    private class Offer(val src: Source, val t: Long, val number: String, val operator: String, val head: String, val trip: String)

    private fun place(s: GStop) = JPlace(s.id, s.name, s.lon, s.lat)

    /**
     * Journeys from the stop [from] to the stop [to] (ids in the graph),
     * leaving from [nowS], with at most [maxChanges] changes; soonest
     * arrival first, up to [limit]. [onRound] is told each round of asking.
     */
    suspend fun plan(
        graph: BusGraph,
        from: String,
        to: String,
        nowS: Long,
        io: JourneyIo,
        maxChanges: Int = 3,
        limit: Int = 5,
        horizonS: Long = 3 * 3600,
        onRound: (Int) -> Unit = {},
    ): List<BusJourney> {
        val origin = graph.stops[from]
        val dest = graph.stops[to]
        if (origin == null || dest == null || from == to) return emptyList()
        // The destination: the stop itself or one across the road, then on foot.
        val destWalk = LinkedHashMap<String, Double>()
        for ((s, m) in graph.near(dest.lon, dest.lat, SAME_PLACE_M)) destWalk[s.id] = m
        destWalk[dest.id] = 0.0
        destWalk[origin.id]?.let { m ->
            return listOf(BusJourney(nowS, nowS + walkS(m), 0, listOf(JLeg.Walk(place(origin), place(dest), walkS(m), m.roundToInt()))))
        }
        val maxRides = maxChanges + 1
        val hops = routeHops(graph, destWalk.keys, maxChanges)
        val found = ArrayList<BusJourney>()
        fun finish(legs: List<JLeg>, stop: GStop, arr: Long) {
            val m = destWalk.getValue(stop.id)
            val all = if (m > 0) legs + JLeg.Walk(place(stop), place(dest), walkS(m), m.roundToInt()) else legs
            val rides = all.filterIsInstance<JLeg.Ride>()
            found += BusJourney(rides.first().dep, arr + if (m > 0) walkS(m) else 0, rides.size - 1, all)
        }

        var sources = graph.near(origin.lon, origin.lat, SAME_PLACE_M).map { (stop, m) ->
            Source(
                stop,
                nowS + if (stop.id == origin.id) 0 else walkS(m),
                if (stop.id == origin.id || m == 0.0) emptyList() else listOf(JLeg.Walk(place(origin), place(stop), walkS(m), m.roundToInt())),
            )
        }
        if (sources.none { it.stop.id == origin.id }) sources = listOf(Source(origin, nowS, emptyList())) + sources

        var ride = 1
        while (ride <= maxRides && sources.isNotEmpty()) {
            onRound(ride)
            val left = maxRides - ride
            fun usable(stop: GStop) = stop.routes.filter { (hops[it] ?: 99) <= left }
            val ask = sources.map { it to (usable(it.stop).minOfOrNull { k -> hops.getValue(k) } ?: 99) }
                .filter { it.second < 99 }
                .sortedWith(compareBy({ it.second }, { it.first.t }))
                .take(MAX_BOARDS).map { it.first }
            val first = ride == 1
            val offers = coroutineScope {
                ask.map { src ->
                    async {
                        val board = io.board(src.stop) ?: return@async emptyList<Offer>()
                        val d = board.optJSONArray("d") ?: return@async emptyList<Offer>()
                        val r = board.optJSONArray("r")
                        val h = board.optJSONArray("h")
                        val ok = usable(src.stop).toSet()
                        val taken = HashMap<String, Int>()
                        val out = ArrayList<Offer>()
                        val wait = if (src.legs.any { it is JLeg.Ride }) CHANGE_S else 0
                        for (i in 0 until d.length()) {
                            val row = d.optJSONArray(i) ?: continue
                            val t = row.optLong(0)
                            if (t < src.t + wait || t > nowS + horizonS) continue
                            val route = r?.optJSONArray(row.optInt(1)) ?: continue
                            val number = route.optString(0)
                            val operator = if (route.isNull(1)) "" else route.optString(1)
                            if (routeKey(number, operator) !in ok) continue
                            // The next two of each route and direction from the origin, then the next one.
                            val k = "${routeKey(number, operator)}|${row.optInt(2)}"
                            if ((taken[k] ?: 0) >= (if (first) 2 else 1)) continue
                            taken[k] = (taken[k] ?: 0) + 1
                            out += Offer(src, t, number, operator, h?.optString(row.optInt(2), "") ?: "", row.optString(3))
                        }
                        out
                    }
                }.awaitAll().flatten()
            }
            fun hop(o: Offer) = hops[routeKey(o.number, o.operator)] ?: 9
            val reached = LinkedHashMap<String, Source>()
            val trips = coroutineScope {
                offers.sortedWith(compareBy({ hop(it) }, { it.t })).take(MAX_TRIPS).map { o -> async { o to io.trip(o.trip) } }.awaitAll()
            }
            for ((o, s) in trips) {
                if (s == null) continue
                val i = (0 until s.length()).firstOrNull { s.optJSONArray(it)?.optString(0) == o.src.stop.id } ?: continue
                val base = s.getJSONArray(i).optLong(1)
                for (j in i + 1 until s.length()) {
                    val row = s.optJSONArray(j) ?: continue
                    val id = row.optString(0)
                    val stop = graph.stops[id] ?: GStop(id, "", row.optLong(2) / 1e5, row.optLong(3) / 1e5, "")
                    val arr = o.t + (row.optLong(1) - base)
                    val legs = o.src.legs + JLeg.Ride(o.number, o.operator, o.head, o.trip, place(o.src.stop), place(stop), o.t, arr)
                    if (stop.id in destWalk) finish(legs, stop, arr)
                    val had = reached[stop.id]
                    if (had == null || arr < had.t) reached[stop.id] = Source(stop, arr, legs)
                }
            }
            // Found some: more changes are only asked for when nothing has been found yet.
            if (found.isNotEmpty() || left == 0) break
            // The next ride's stops: for each route that can still get there, where it
            // can be boarded soonest and where nearest the destination.
            class Cand(val src: Source, val toDest: Double)
            val perRoute = LinkedHashMap<String, MutableList<Cand>>()
            for (at in reached.values) {
                val last = at.legs.filterIsInstance<JLeg.Ride>().lastOrNull()
                for ((stop, m) in graph.near(at.stop.lon, at.stop.lat, CHANGE_WALK_M)) {
                    if (stop.id != at.stop.id && m == 0.0) continue
                    val walk = if (stop.id == at.stop.id) emptyList() else listOf(JLeg.Walk(place(at.stop), place(stop), walkS(m), m.roundToInt()))
                    val cand = Cand(Source(stop, at.t + if (walk.isNotEmpty()) walkS(m) else 0, at.legs + walk), metres(stop.lon, stop.lat, dest.lon, dest.lat))
                    for (k in stop.routes) {
                        val hk = hops[k] ?: continue
                        if (hk > left - 1) continue
                        // Not back on a route already ridden, nor one no nearer than the last.
                        if (at.legs.any { it is JLeg.Ride && routeKey(it.route, it.operator) == k }) continue
                        if (last != null && hk >= (hops[routeKey(last.route, last.operator)] ?: 9)) continue
                        perRoute.getOrPut(k) { ArrayList() } += cand
                    }
                }
            }
            val next = LinkedHashMap<String, Source>()
            fun keep(c: Cand) {
                val had = next[c.src.stop.id]
                if (had == null || c.src.t < had.t) next[c.src.stop.id] = c.src
            }
            for (cands in perRoute.values) {
                keep(cands.minBy { it.src.t })
                keep(cands.minBy { it.toDest })
            }
            sources = next.values.toList()
            ride++
        }

        // Each set of trips once; then none that leaves no later and arrives no
        // sooner than another with no more changes.
        fun key(j: BusJourney) = j.legs.filterIsInstance<JLeg.Ride>().joinToString(">") { it.trip }
        val byKey = LinkedHashMap<String, BusJourney>()
        for (j in found) {
            val had = byKey[key(j)]
            if (had == null || j.arr < had.arr) byKey[key(j)] = j
        }
        val all = byKey.values.sortedWith(compareBy({ it.arr }, { it.changes }))
        return all.filter { j ->
            all.none { o -> o !== j && o.arr <= j.arr && o.dep >= j.dep && o.changes <= j.changes && (o.arr < j.arr || o.dep > j.dep || o.changes < j.changes) }
        }.take(limit)
    }

    /**
     * The tiles ("x/y", zoom 11) a journey between two places may need: the
     * box around both, a tile more each way, at most [max] (else null: too far).
     */
    fun journeyTiles(aKey: String, bKey: String, max: Int = 20): List<String>? {
        val (ax, ay) = aKey.split("/").map { it.toInt() }
        val (bx, by) = bKey.split("/").map { it.toInt() }
        val x0 = minOf(ax, bx) - 1
        val x1 = maxOf(ax, bx) + 1
        val y0 = minOf(ay, by) - 1
        val y1 = maxOf(ay, by) + 1
        if ((x1 - x0 + 1) * (y1 - y0 + 1) > max) return null
        return (x0..x1).flatMap { x -> (y0..y1).map { y -> "$x/$y" } }
    }
}
