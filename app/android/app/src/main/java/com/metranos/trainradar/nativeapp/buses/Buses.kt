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
}
