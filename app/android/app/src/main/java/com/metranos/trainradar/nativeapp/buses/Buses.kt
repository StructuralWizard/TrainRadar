package com.metranos.trainradar.nativeapp.buses

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan

/** One live bus from a tile row: `[id, route, lon, lat, bearing, seen (s), trip, route id, operator]`. */
data class Bus(
    val id: String,
    val route: String,
    val lon: Double,
    val lat: Double,
    /** Degrees from north, null when the operator doesn't give it. */
    val bearing: Double?,
    /** Unix seconds of its fix, 0 when unknown. */
    val seen: Long,
    val trip: String,
    val operator: String,
)

/** A live tile: the buses in a zoom-11 tile. */
data class BusTile(val at: Long, val buses: List<Bus>)

/** A route in a lines tile: its number and operator. */
data class BusRoute(val number: String, val operator: String)

/** A stop in a lines tile, with the routes that call at it. */
data class BusStop(val id: String, val key: String, val name: String, val lon: Double, val lat: Double, val routes: List<BusRoute>)

/** A lines tile (weekly): the routes, their lines `[lon, lat, …]` in degrees, and the stops. */
data class LinesTile(val routes: List<BusRoute>, val lines: List<Pair<Int, DoubleArray>>, val stops: List<BusStop>)

/** A departure on a stop's board. */
data class BusDeparture(val t: Long, val route: String, val operator: String, val head: String, val trip: String)

/**
 * UK buses (docs/plan-buses.md; web/js/buses.js ported): the tiles to ask
 * the buses Worker for and what they hold. Pure: the model fetches.
 */
object Buses {
    /** Buses appear from this zoom (MapLibre's scale, as the web), their stops and numbers from [LABEL_ZOOM]. */
    const val BUS_ZOOM = 12.0
    const val LABEL_ZOOM = 15.0

    /** With routes chosen, their lines and buses show from here already. */
    const val ROUTES_ZOOM = 10.0

    /** The Worker's tile zoom, and how often the app asks again. */
    const val TILE_Z = 11
    const val EVERY_MS = 15_000L
    const val MAX_TILES = 9
    const val MAX_ROUTES = 4

    /** The stored choice (shared with the WebView app's localStorage key name): "buses" or trains. */
    const val MODE_KEY = "map-mode"

    val COUNTRIES = setOf("uk")

    fun offered(country: String, base: String): Boolean = base.isNotEmpty() && country in COUNTRIES

    fun tileXY(lon: Double, lat: Double, z: Int = TILE_Z): Pair<Int, Int> {
        val n = 1 shl z
        val x = floor((lon + 180) / 360 * n).toInt()
        val r = lat.coerceIn(-85.0, 85.0) * PI / 180
        val y = floor((1 - ln(tan(r) + 1 / cos(r)) / PI) / 2 * n).toInt()
        return x.coerceIn(0, n - 1) to y.coerceIn(0, n - 1)
    }

    /**
     * The zoom-11 tiles covering a view [west, south, east, north], as
     * "x/y", nearest the centre first, at most [MAX_TILES]; none below
     * [minZoom].
     */
    fun tilesFor(bounds: DoubleArray, zoom: Double, minZoom: Double = BUS_ZOOM): List<String> {
        if (zoom < minZoom) return emptyList()
        val (x0, y0) = tileXY(bounds[0], bounds[3])
        val (x1, y1) = tileXY(bounds[2], bounds[1])
        val cx = (x0 + x1) / 2.0
        val cy = (y0 + y1) / 2.0
        val out = ArrayList<Pair<Int, Int>>()
        for (x in x0..x1) for (y in y0..y1) out += x to y
        return out.sortedBy { hypot(it.first - cx, it.second - cy) }.take(MAX_TILES).map { "${it.first}/${it.second}" }
    }

    fun tileUrl(base: String, key: String) = "${base}v1/tile/$TILE_Z/$key"

    fun linesUrl(base: String, key: String) = "${base}v1/lines/$TILE_Z/$key"

    fun stopUrl(base: String, stop: BusStop) = "${base}v1/stop/$TILE_Z/${stop.key}/${URLEncoder.encode(stop.id, "UTF-8").replace("+", "%20")}"

    /** A live tile's document, or null when it doesn't read. */
    fun parseTile(json: String): BusTile? {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val b = o.optJSONArray("b") ?: JSONArray()
        val buses = (0 until b.length()).mapNotNull { i ->
            val r = b.optJSONArray(i) ?: return@mapNotNull null
            val lon = r.optDouble(2)
            val lat = r.optDouble(3)
            if (lon.isNaN() || lat.isNaN()) return@mapNotNull null
            Bus(
                id = r.optString(0),
                route = if (r.isNull(1)) "" else r.optString(1),
                lon = lon,
                lat = lat,
                bearing = if (r.isNull(4)) null else r.optDouble(4).takeIf { !it.isNaN() },
                seen = r.optLong(5),
                trip = if (r.isNull(6)) "" else r.optString(6),
                operator = if (r.isNull(8)) "" else r.optString(8),
            )
        }
        return BusTile(o.optLong("at"), buses)
    }

    /**
     * A lines tile: `{r: [[number, operator]], l: [[route index, lon0, lat0,
     * dlon, dlat, …]], s: [[id, name, lon, lat, route index…]]}` in 1e-5
     * degrees, each line point after the first a difference.
     */
    fun parseLines(json: String, key: String): LinesTile? {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val r = o.optJSONArray("r") ?: JSONArray()
        val routes = (0 until r.length()).map { i ->
            val a = r.optJSONArray(i)
            BusRoute(a?.optString(0) ?: "", if (a == null || a.isNull(1)) "" else a.optString(1))
        }
        val l = o.optJSONArray("l") ?: JSONArray()
        val lines = (0 until l.length()).mapNotNull { i ->
            val a = l.optJSONArray(i) ?: return@mapNotNull null
            if (a.length() < 5) return@mapNotNull null
            var lon = a.optLong(1)
            var lat = a.optLong(2)
            val pts = ArrayList<Double>()
            pts += lon / 1e5; pts += lat / 1e5
            var k = 3
            while (k + 1 < a.length()) {
                lon += a.optLong(k); lat += a.optLong(k + 1)
                pts += lon / 1e5; pts += lat / 1e5
                k += 2
            }
            a.optInt(0) to pts.toDoubleArray()
        }
        val s = o.optJSONArray("s") ?: JSONArray()
        val stops = (0 until s.length()).mapNotNull { i ->
            val a = s.optJSONArray(i) ?: return@mapNotNull null
            if (a.length() < 4) return@mapNotNull null
            BusStop(a.optString(0), key, a.optString(1), a.optLong(2) / 1e5, a.optLong(3) / 1e5, (4 until a.length()).mapNotNull { routes.getOrNull(a.optInt(it)) })
        }
        return LinesTile(routes, lines, stops)
    }

    /** Every bus in the tiles, each once. */
    fun all(tiles: Collection<BusTile>): List<Bus> {
        val seen = HashSet<String>()
        return tiles.flatMap { it.buses }.filter { seen.add(it.id) }
    }

    /** Every stop in the lines tiles, each once; with [routes] chosen, only the stops they call at. */
    fun stops(tiles: Collection<LinesTile>, routes: List<String> = emptyList()): List<BusStop> {
        val seen = HashSet<String>()
        return tiles.flatMap { it.stops }.filter { s -> (routes.isEmpty() || s.routes.any { it.number in routes }) && seen.add(s.id) }
    }

    /** The route numbers of some buses, in order ("9" before "10", "N9" after the numbers), each once. */
    fun routesOf(buses: List<Bus>): List<String> = buses.map { it.route }.filter { it.isNotEmpty() }.distinct()
        .sortedWith(compareBy<String>({ if (it.first().isDigit()) 0 else 1 }, { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }, { it }))

    /** The compass point for a bearing (0 = north), as an index 0–7 into N, NE, E… */
    fun compass(deg: Double?): Int? = deg?.let { ((((it % 360) + 360) % 360) / 45).roundToInt() % 8 }

    private val LETTER_PAREN = Regex("""\((?:Stop|Stand|Bay)\s+([A-Za-z0-9]{1,3})\)\s*$""")
    private val LETTER_END = Regex("""\b(?:Stop|Stand|Bay)\s+([A-Za-z0-9]{1,3})\s*$""")

    /** A stop's letter from its name ("Trafalgar Square (Stop S)" → "S"), or "". */
    fun stopLetter(name: String): String = (LETTER_PAREN.find(name) ?: LETTER_END.find(name))?.groupValues?.get(1)?.uppercase() ?: ""

    /**
     * A stop's board `{r: [[number, operator]], h: [headsign], d: [[unix
     * seconds, route index, headsign index, trip id]]}` → its departures
     * from a minute ago on, at most [max].
     */
    fun departures(json: String, nowS: Long, max: Int = 12): List<BusDeparture>? {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val r = o.optJSONArray("r") ?: JSONArray()
        val h = o.optJSONArray("h") ?: JSONArray()
        val d = o.optJSONArray("d") ?: JSONArray()
        return (0 until d.length()).mapNotNull { d.optJSONArray(it) }.filter { it.optLong(0) >= nowS - 60 }.take(max).map { row ->
            val route = r.optJSONArray(row.optInt(1))
            BusDeparture(row.optLong(0), route?.optString(0) ?: "", if (route == null || route.isNull(1)) "" else route.optString(1), h.optString(row.optInt(2), ""), row.optString(3))
        }
    }

    fun metres(lon0: Double, lat0: Double, lon1: Double, lat1: Double): Double {
        val kx = 111_320 * cos((lat0 + lat1) / 2 * PI / 180)
        return hypot((lon1 - lon0) * kx, (lat1 - lat0) * 110_540)
    }

    private fun bearingTo(lon0: Double, lat0: Double, lon1: Double, lat1: Double): Double {
        val kx = cos((lat0 + lat1) / 2 * PI / 180)
        return (atan2((lon1 - lon0) * kx, lat1 - lat0) * 180 / PI + 360) % 360
    }

    /**
     * The live buses of a stop's routes on their way to it: within [maxM],
     * and heading towards it (within 75° of the stop's direction; any
     * heading when the bus has none or is almost there). Nearest first.
     */
    fun coming(buses: List<Bus>, stop: BusStop, maxM: Double = 5000.0, max: Int = 8): List<Pair<Bus, Double>> {
        val numbers = stop.routes.map { it.number }.toSet()
        return buses.filter { it.route in numbers }.mapNotNull { bus ->
            val m = metres(bus.lon, bus.lat, stop.lon, stop.lat)
            if (m > maxM) return@mapNotNull null
            if (bus.bearing != null && m > 80) {
                val d = abs(((bearingTo(bus.lon, bus.lat, stop.lon, stop.lat) - bus.bearing + 540) % 360) - 180)
                if (d > 75) return@mapNotNull null
            }
            bus to m
        }.sortedBy { it.second }.take(max)
    }

    // ---- Live estimates: a bus against its trip's timetable (buses.js tripProgress) ----

    fun tripUrl(base: String, tripId: String) = "${base}v1/trip/${enc(tripId)}"

    /** A stop's board with the departures of the last half hour too. */
    fun pastStopUrl(base: String, stop: BusStop) = "${stopUrl(base, stop)}?past=1"

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private val LONDON: java.time.ZoneId = java.time.ZoneId.of("Europe/London")

    /** The unix seconds of a service day's "midnight" in London: noon less 12 h (right when the clocks change). */
    fun serviceMidnightS(date: java.time.LocalDate): Long = date.atTime(12, 0).atZone(LONDON).toEpochSecond() - 12 * 3600

    /** `{id, r: [number, operator], h, m: days, base, s: [[stop id, seconds after midnight, lon, lat]…]}` (1e-5 degrees). */
    fun parseTrip(json: String): BusTrip? {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val base = runCatching { java.time.LocalDate.parse(o.optString("base")) }.getOrNull() ?: return null
        val a = o.optJSONArray("s") ?: return null
        val stops = (0 until a.length()).mapNotNull { i ->
            val r = a.optJSONArray(i) ?: return@mapNotNull null
            if (r.length() < 4) null else TripStop(r.optString(0), r.optLong(1), r.optLong(2) / 1e5, r.optLong(3) / 1e5)
        }
        if (stops.size < 2) return null
        return BusTrip(o.optString("id"), o.optJSONArray("r")?.optString(0) ?: "", o.optString("h", ""), o.optLong("m"), base, stops)
    }

    /** Further than this from every stretch between two stops: not on this trip. */
    const val OFF_ROUTE_M = 400.0
    private const val MAX_EARLY_S = 20 * 60
    private const val MAX_LATE_S = 3 * 3600

    /**
     * Where a live bus is on its trip, at its fix ([Bus.seen], else [nowS]):
     * its delay, the stop it last passed and every stop still ahead with its
     * timetable time and estimate; null when the trip doesn't run now or the
     * bus isn't on it. The bus is put on the nearest stretch between two
     * consecutive stops; where the route passes a place twice, the stretch
     * whose timetable is nearest the bus's time wins.
     */
    fun tripProgress(trip: BusTrip, bus: Bus, nowS: Long): TripProgress? {
        val s = trip.stops
        val fix = if (bus.seen > 0) bus.seen else nowS
        val today = java.time.Instant.ofEpochSecond(fix).atZone(LONDON).toLocalDate()
        var best: DoubleArray? = null // score, k, mid, delay
        // Yesterday's service day too: trips past midnight.
        for (date in listOf(today.minusDays(1), today)) {
            val i = java.time.temporal.ChronoUnit.DAYS.between(trip.base, date)
            if (i < 0 || i > 30 || (trip.days shr i.toInt()) and 1L == 0L) continue
            val mid = serviceMidnightS(date)
            for (k in 0 until s.size - 1) {
                val a = s[k]
                val b = s[k + 1]
                val kx = cos(a.lat * PI / 180)
                val dx = (b.lon - a.lon) * kx
                val dy = b.lat - a.lat
                val len2 = dx * dx + dy * dy
                val f = if (len2 > 0) ((((bus.lon - a.lon) * kx) * dx + (bus.lat - a.lat) * dy) / len2).coerceIn(0.0, 1.0) else 0.0
                val off = flat(bus.lon, bus.lat, a.lon + (b.lon - a.lon) * f, a.lat + (b.lat - a.lat) * f)
                if (off > OFF_ROUTE_M) continue
                val sched = mid + a.secs + f * (b.secs - a.secs)
                val delay = fix - sched
                if (delay < -MAX_EARLY_S || delay > MAX_LATE_S) continue
                val score = off + abs(delay) / 60
                if (best == null || score < best[0]) best = doubleArrayOf(score, k.toDouble(), mid.toDouble(), delay)
            }
        }
        val b = best ?: return null
        val at = b[1].toInt()
        val mid = b[2].toLong()
        val delayS = Math.round(b[3])
        val next = (at + 1 until s.size).map { k ->
            val sched = mid + s[k].secs
            NextStop(s[k].id, s[k].lon, s[k].lat, sched, maxOf(fix, sched + delayS))
        }
        return TripProgress(delayS, at, next)
    }

    /** Metres between two points (equirectangular: fine over a bus route). */
    private fun flat(lon1: Double, lat1: Double, lon2: Double, lat2: Double): Double {
        val k = cos((lat1 + lat2) / 2 * (PI / 180))
        return hypot((lon2 - lon1) * k, lat2 - lat1) * 111_320
    }

    // A bus whose trip the timetable doesn't know (most of London's): the
    // trip of its route that fits where it is now, shown as a guess.
    private const val GUESS_EARLY_S = 5 * 60
    private const val GUESS_LATE_S = 25 * 60

    /**
     * Stops of a bus's route to ask for their departures: the two nearest
     * and the two after them from 400 m on, within [maxM]; nearest first.
     */
    fun routeStopsNear(tiles: Collection<LinesTile>, bus: Bus, maxM: Double = 1500.0): List<BusStop> {
        val seen = HashSet<String>()
        val all = tiles.flatMap { it.stops }.filter { st -> st.routes.any { it.number == bus.route } && seen.add(st.id) }
            .map { it to flat(bus.lon, bus.lat, it.lon, it.lat) }.filter { it.second <= maxM }.sortedBy { it.second }
        fun band(from: Double) = all.filter { it.second >= from }.take(2).map { it.first }
        return (band(0.0) + band(400.0)).distinct()
    }

    /** The trips of a route leaving a stop about now (its board with the past), nearest to now first. */
    fun tripsAboutNow(boardJson: String, route: String, nowS: Long, max: Int = 8): List<String> {
        val o = runCatching { JSONObject(boardJson) }.getOrNull() ?: return emptyList()
        val r = o.optJSONArray("r") ?: return emptyList()
        val d = o.optJSONArray("d") ?: return emptyList()
        return (0 until d.length()).mapNotNull { d.optJSONArray(it) }
            .filter { row -> r.optJSONArray(row.optInt(1))?.optString(0) == route && row.optString(3).isNotEmpty() && row.optLong(0) >= nowS - GUESS_LATE_S - 300 && row.optLong(0) <= nowS + GUESS_EARLY_S + 300 }
            .sortedBy { abs(it.optLong(0) - nowS) }.take(max).map { it.optString(3) }
    }

    /**
     * Among trips' timetables, the one a bus is most likely running: on its
     * line, heading its way (within 135° when the bus says where it is
     * heading; 0 counts as not said), nearest its timetable (5 minutes
     * early to 25 late).
     */
    fun guessTrip(bus: Bus, trips: List<BusTrip>, nowS: Long): BusTrip? {
        var best: Pair<Long, BusTrip>? = null
        for (t in trips) {
            val p = tripProgress(t, bus, nowS) ?: continue
            if (p.delayS < -GUESS_EARLY_S || p.delayS > GUESS_LATE_S || p.next.isEmpty()) continue
            val a = t.stops[p.at]
            val b = t.stops.getOrNull(p.at + 1)
            if (bus.bearing != null && bus.bearing > 0 && b != null) {
                val way = bearingTo(a.lon, a.lat, b.lon, b.lat)
                if (abs(((way - bus.bearing + 540) % 360) - 180) > 135) continue
            }
            val score = abs(p.delayS)
            if (best == null || score < best.first) best = score to t
        }
        return best?.second
    }

    /** A stop's name by its id in the line tiles loaded, or null. */
    fun stopName(tiles: Collection<LinesTile>, id: String): String? = tiles.firstNotNullOfOrNull { t -> t.stops.firstOrNull { it.id == id }?.name }

    // ---- London's live arrivals (TfL, through the Worker) ----

    private val LONDON_STOP = Regex("^490[0-9A-Z]{4,12}$")

    fun isLondonStop(id: String) = LONDON_STOP.matches(id)

    fun arrivalsUrl(base: String, id: String) = "${base}v1/arrivals/${enc(id)}"

    /** The Worker's answer, checked: `{a: [[route, head, t, vehicle]]}`. */
    fun parseArrivals(json: String): List<BusArrival> {
        val a = runCatching { JSONObject(json).optJSONArray("a") }.getOrNull() ?: return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val r = a.optJSONArray(i) ?: return@mapNotNull null
            val t = r.optDouble(2)
            if (r.isNull(0) || t.isNaN()) null else BusArrival(r.optString(0).take(12), (if (r.isNull(1)) "" else r.optString(1)).take(80), t.toLong())
        }
    }

    /** Timetable rows this near a predicted arrival are that same bus. */
    private const val SAME_BUS_S = 4 * 60

    /**
     * A London stop's board: TfL's predicted arrivals first-hand, and the
     * timetable only where TfL says nothing (buses.js withArrivals). Each
     * row with whether it is live. Soonest first.
     */
    fun withArrivals(list: List<BusDeparture>, arrivals: List<BusArrival>, nowS: Long): List<Pair<BusDeparture, Boolean>> {
        val live = arrivals.filter { it.t >= nowS - 30 }
        if (live.isEmpty()) return list.map { it to false }
        val until = HashMap<String, Long>()
        for (a in live) until[a.route] = maxOf(until[a.route] ?: 0, a.t + SAME_BUS_S)
        val kept = list.filter { d -> until[d.route]?.let { d.t > it } ?: true }
        return (live.map { BusDeparture(it.t, it.route, "", it.head, "") to true } + kept.map { it to false }).sortedBy { it.first.t }
    }

    // ---- Bus notices: London's (TfL) and the rest of England's (BODS) ----

    fun noticesUrl(base: String) = "${base}v1/notices"

    const val NOTICES_EVERY_MS = 5 * 60_000L

    /** Greater London, roughly: TfL's route numbers mean TfL's routes only here. */
    fun inLondon(lon: Double, lat: Double) = lon in -0.53..0.34 && lat in 51.26..51.71

    /**
     * The notices of routes at a place (buses.js routeNotices), the
     * diversions first. London's (`r`, TfL, by route) hold inside London
     * only; the rest of England's (`e`: [kind, text, until, lon, lat, km,
     * lines, stops]) within their own distance of where they are, for the
     * routes they name and, with [stopId], for the stop they name.
     */
    fun routeNotices(doc: JSONObject?, routes: List<String>, lon: Double, lat: Double, stopId: String? = null): List<BusNotice> {
        if (doc == null) return emptyList()
        val rank = mapOf("diversion" to 0, "closure" to 1, "notice" to 2)
        val out = ArrayList<BusNotice>()
        val wanted = routes.distinct()
        val r = doc.optJSONObject("r")
        if (r != null && inLondon(lon, lat)) {
            for (route in wanted) {
                val a = r.optJSONArray(route.uppercase()) ?: continue
                for (i in 0 until a.length()) {
                    val n = a.optJSONArray(i) ?: continue
                    out += BusNotice(route, n.optString(0), n.optString(1), n.optLong(2), tfl = true)
                }
            }
        }
        val e = doc.optJSONArray("e")
        if (e != null) for (i in 0 until e.length()) {
            val n = e.optJSONArray(i) ?: continue
            val nLon = n.optDouble(3)
            val nLat = n.optDouble(4)
            if (n.isNull(1) || nLon.isNaN() || nLat.isNaN()) continue
            if (metres(lon, lat, nLon, nLat) / 1000 > n.optDouble(5, 0.0)) continue
            val lines = n.optJSONArray(6)?.let { l -> (0 until l.length()).map { l.optString(it) } } ?: emptyList()
            val route = wanted.firstOrNull { it.uppercase() in lines }
            val atStop = stopId != null && (n.optJSONArray(7)?.let { s -> (0 until s.length()).any { s.optString(it) == stopId } } ?: false)
            if (route == null && !atStop) continue
            out += BusNotice(route ?: "", n.optString(0).takeIf { it in rank } ?: "notice", n.optString(1), n.optLong(2), tfl = false)
        }
        return out.sortedBy { rank[it.kind] ?: 2 }
    }

    // ---- London's cycle hire docks (TfL, Santander Cycles) ----

    const val BIKES_KEY = "bike-docks"
    /** The docks show from the zoom the buses do (web BIKES_ZOOM). */
    const val BIKES_ZOOM = BUS_ZOOM
    const val BIKES_EVERY_MS = 2 * 60_000L

    /** The UK live bucket's bikes.json (`{d: [[id, name, lon, lat, bikes, ebikes, spaces]]}`, places in 1e-5 degrees), malformed rows dropped. */
    fun parseBikes(json: String): List<BikeDock> {
        val d = runCatching { JSONObject(json).optJSONArray("d") }.getOrNull() ?: return emptyList()
        return (0 until d.length()).mapNotNull { i ->
            val r = d.optJSONArray(i) ?: return@mapNotNull null
            val lon = r.optDouble(2)
            val lat = r.optDouble(3)
            if (r.length() < 7 || lon.isNaN() || lat.isNaN()) return@mapNotNull null
            fun n(k: Int) = maxOf(0, r.optInt(k, 0))
            BikeDock(r.optString(0), (if (r.isNull(1)) "" else r.optString(1)).take(80), lon / 1e5, lat / 1e5, n(4), n(5), n(6))
        }
    }

    /**
     * The area the docks cover (buses.js bikesAreaGeoJson, the same shape),
     * to shade while they are too far out to draw: round the docks' centre,
     * every 10 degrees, as far as the farthest dock near that direction and
     * 500 m more. A closed ring `[lon, lat, …]`; null with fewer than 3 docks.
     */
    fun bikesArea(docks: List<BikeDock>, directions: Int = 36, marginM: Double = 500.0): List<Double>? {
        if (docks.size < 3) return null
        val lon0 = docks.sumOf { it.lon } / docks.size
        val lat0 = docks.sumOf { it.lat } / docks.size
        val mLat = 111_320.0 // metres in a degree of latitude
        val mLon = mLat * cos(Math.toRadians(lat0))
        val step = 2 * Math.PI / directions
        val far = DoubleArray(directions)
        for (d in docks) {
            val x = (d.lon - lon0) * mLon
            val y = (d.lat - lat0) * mLat
            val before = floor((atan2(y, x) + 2 * Math.PI) % (2 * Math.PI) / step).toInt() % directions
            for (i in intArrayOf(before, (before + 1) % directions)) far[i] = maxOf(far[i], hypot(x, y))
        }
        return (0..directions).flatMap { k ->
            val i = k % directions
            listOf(lon0 + (far[i] + marginM) * cos(i * step) / mLon, lat0 + (far[i] + marginM) * sin(i * step) / mLat)
        }
    }

    // ---- Saved bus stops (the stop card's star), newest first, kept on the phone ----

    const val STOP_FAVS_KEY = "bus-stop-favs"

    /** Who wrote the saved stops last: "native" here, so the WebView app takes them; it writes "web". */
    const val STOP_FAVS_BY = "bus-stop-favs-by"
    const val FAVS_MAX = 30
    private val FAV_ID = Regex("^[A-Za-z0-9_-]{1,40}$")

    /** The saved stops as the web keeps them (`[{id, key, name, lon, lat}]`), malformed ones dropped, thirty at most. */
    fun parseStopFavs(json: String?): List<BusStop> {
        val a = runCatching { JSONArray(json ?: "[]") }.getOrNull() ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { f ->
            val id = if (f.isNull("id")) "" else f.optString("id")
            val lon = f.optDouble("lon")
            val lat = f.optDouble("lat")
            if (!FAV_ID.matches(id) || lon.isNaN() || lat.isNaN()) return@mapNotNull null
            val (x, y) = tileXY(lon, lat)
            BusStop(id, "$x/$y", (if (f.isNull("name")) "" else f.optString("name")).take(120), lon, lat, emptyList())
        }.take(FAVS_MAX)
    }

    /** As the web writes them. */
    fun stopFavsJson(list: List<BusStop>): String {
        val a = JSONArray()
        for (s in list) a.put(JSONObject().put("id", s.id).put("key", s.key).put("name", s.name).put("lon", s.lon).put("lat", s.lat))
        return a.toString()
    }

    /** Save or forget a stop: a new one goes first; thirty at most. */
    fun toggleStopFav(list: List<BusStop>, stop: BusStop): List<BusStop> =
        if (list.any { it.id == stop.id }) list.filter { it.id != stop.id } else (listOf(stop.copy(routes = emptyList())) + list).take(FAVS_MAX)

    // ---- Saved bus routes (the bus card's star), newest first ----

    const val ROUTE_FAVS_KEY = "bus-route-favs"

    /** Who wrote the saved routes last, as [STOP_FAVS_BY]. */
    const val ROUTE_FAVS_BY = "bus-route-favs-by"
    private val FAV_ROUTE = Regex("^[A-Za-z0-9 ._-]{1,12}$")

    /** The saved routes as the web keeps them (`[{route, operator, lon, lat}]`: where the map goes for one), thirty at most. */
    fun parseRouteFavs(json: String?): List<RouteHit> {
        val a = runCatching { JSONArray(json ?: "[]") }.getOrNull() ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { f ->
            val route = if (f.isNull("route")) "" else f.optString("route")
            val lon = f.optDouble("lon")
            val lat = f.optDouble("lat")
            if (f.opt("route") !is String || !FAV_ROUTE.matches(route) || !lon.isFinite() || !lat.isFinite()) return@mapNotNull null
            RouteHit(route, (if (f.isNull("operator")) "" else f.optString("operator")).take(80), lon, lat)
        }.take(FAVS_MAX)
    }

    /** As the web writes them. */
    fun routeFavsJson(list: List<RouteHit>): String {
        val a = JSONArray()
        for (r in list) a.put(JSONObject().put("route", r.route).put("operator", r.operator).put("lon", r.lon).put("lat", r.lat))
        return a.toString()
    }

    /** buses.js sameBusRoute: the same number run by the same operator. */
    fun sameRoute(a: RouteHit, b: RouteHit) = a.route == b.route && a.operator == b.operator

    /** Save or forget a route: a new one goes first; thirty at most. */
    fun toggleRouteFav(list: List<RouteHit>, r: RouteHit): List<RouteHit> =
        if (list.any { sameRoute(it, r) }) list.filter { !sameRoute(it, r) } else (listOf(r) + list).take(FAVS_MAX)

    // ---- Search (the Worker's /v1/search) ----

    const val SEARCH_MIN = 2

    /** [near]: the map's centre (lon, lat), sent to a tenth of a degree (some 10 km) so this town's "High Street" comes first. */
    fun searchUrl(base: String, q: String, near: Pair<Double, Double>? = null): String =
        "${base}v1/search?q=${enc(q.trim().take(60))}" + (near?.let { "&near=%.1f,%.1f".format(java.util.Locale.ROOT, it.first, it.second) } ?: "")

    /** Whether a query is worth asking: a route's number ("38", "N29") or three letters of a stop's name. */
    fun searchable(q: String): Boolean {
        val words = Regex("[a-z0-9]+").findAll(q.lowercase()).map { it.value }.toList()
        return words.any { it.length >= 3 } || (words.size == 1 && words[0].any(Char::isDigit)) || (words.size == 1 && words[0].length == 2)
    }

    /** The search's answer `{s: [[id, name, lon, lat]], r: [[route, operator, lon, lat]]}`, dropping anything malformed. */
    fun parseSearch(json: String): BusSearch? {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
        fun rows(key: String) = o.optJSONArray(key)?.let { a -> (0 until a.length()).mapNotNull { a.optJSONArray(it) } } ?: emptyList()
        fun ok(r: JSONArray) = !r.isNull(0) && r.optString(0).length in 1..120 && !r.optDouble(2).isNaN() && !r.optDouble(3).isNaN()
        val stops = rows("s").filter(::ok).map { r ->
            val lon = r.optDouble(2)
            val lat = r.optDouble(3)
            val (x, y) = tileXY(lon, lat)
            BusStop(r.optString(0), "$x/$y", r.optString(1).take(120), lon, lat, emptyList())
        }
        val routes = rows("r").filter(::ok).map { r -> RouteHit(r.optString(0), r.optString(1).take(80), r.optDouble(2), r.optDouble(3)) }
        return BusSearch(stops, routes)
    }
}

/** A stop of a trip: seconds after its service day's midnight. */
data class TripStop(val id: String, val secs: Long, val lon: Double, val lat: Double)

/** A trip's timetable: the days it runs ([days] bit i: [base] + i). */
data class BusTrip(val id: String, val route: String, val head: String, val days: Long, val base: java.time.LocalDate, val stops: List<TripStop>)

/** A stop still ahead of a bus: its timetable time and the estimate (unix seconds). */
data class NextStop(val id: String, val lon: Double, val lat: Double, val sched: Long, val eta: Long)

/** Where a bus is on its trip: its delay, the index of the stop it last passed, the stops ahead. */
data class TripProgress(val delayS: Long, val at: Int, val next: List<NextStop>)

/** TfL's prediction of a bus at a stop. */
data class BusArrival(val route: String, val head: String, val t: Long)

/** A diversion, closure or other notice of a route ([route] "" for a stop's own); [until] unix seconds or 0. */
data class BusNotice(val route: String, val kind: String, val text: String, val until: Long, val tfl: Boolean)

/** A cycle hire dock: the bikes to take (of them [ebikes] electric) and the free spaces. */
data class BikeDock(val id: String, val name: String, val lon: Double, val lat: Double, val bikes: Int, val ebikes: Int, val spaces: Int)

/** A route the search found, and a place on it. */
data class RouteHit(val route: String, val operator: String, val lon: Double, val lat: Double)

data class BusSearch(val stops: List<BusStop>, val routes: List<RouteHit>)
