package com.metranos.trainradar.nativeapp.mixed

import com.metranos.trainradar.nativeapp.buses.BusGraph
import com.metranos.trainradar.nativeapp.buses.BusJourney
import com.metranos.trainradar.nativeapp.buses.BusJourneys
import com.metranos.trainradar.nativeapp.buses.BusStop
import com.metranos.trainradar.nativeapp.buses.Buses
import com.metranos.trainradar.nativeapp.buses.GStop
import com.metranos.trainradar.nativeapp.buses.JourneyIo
import com.metranos.trainradar.nativeapp.buses.LinesTile
import com.metranos.trainradar.nativeapp.ui.EngineMapViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/** The planner's mixed search (the UK, where there are buses): places to pick as ends, and the journeys between two. */
interface MixedSearch {
    /** Bus stops and places by name (the Worker's search and places); empty on failure. */
    suspend fun places(query: String): List<MPlace>

    suspend fun plan(from: MPlace, to: MPlace, nowS: Long, onStage: (String) -> Unit = {}): List<MJourney>
}

/**
 * The mixed search on the native map's engine and the buses Worker (web
 * main.js planJourney). What goes to the Worker: the tiles around the two
 * ends (a tile says nothing of who asks), stop ids, trip ids and, for the
 * ends' names, the words typed with the map's centre to a tenth of a
 * degree. Never where the phone is.
 */
class EngineMixed(
    private val map: EngineMapViewModel,
    private val base: String,
    private val fetch: (String) -> String,
    /** The map's centre (lon, lat), for the search's `near`, or null. */
    private val centre: () -> Pair<Double, Double>? = { null },
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : MixedSearch {
    private val tiles = ConcurrentHashMap<String, LinesTile>()

    private suspend fun tile(key: String): LinesTile? = tiles[key] ?: withContext(io) {
        runCatching { Buses.parseLines(fetch(Buses.linesUrl(base, key)), key) }.getOrNull()
    }?.also { tiles[key] = it }

    private suspend fun graph(keys: Collection<String>) = BusGraph(keys.mapNotNull { k -> tile(k)?.let { k to it } }.toMap())

    private fun key(lon: Double, lat: Double) = Buses.tileXY(lon, lat).let { "${it.first}/${it.second}" }

    /** The bus stops within [m] of a place, nearest first, at most four; its tiles of stops are fetched if they aren't here. */
    private suspend fun stopsNear(p: MPlace, m: Double): List<MPlace> {
        val d = m / 111_320
        val keys = listOf(p.lon - d to p.lat - d, p.lon + d to p.lat - d, p.lon - d to p.lat + d, p.lon + d to p.lat + d).map { key(it.first, it.second) }.distinct()
        return graph(keys).near(p.lon, p.lat, m).take(4).map { (s, _) -> MPlace(s.id, s.name, s.lon, s.lat, "stop", s.key) }
    }

    private suspend fun busBetween(from: MPlace, to: MPlace, departS: Long): List<BusJourney> {
        val a = from.id ?: return emptyList()
        val b = to.id ?: return emptyList()
        val keys = BusJourneys.journeyTiles(from.key ?: key(from.lon, from.lat), to.key ?: key(to.lon, to.lat)) ?: return emptyList()
        val g = graph(keys)
        val reader = object : JourneyIo {
            override suspend fun board(stop: GStop) = withContext(io) {
                runCatching { JSONObject(fetch(Buses.stopUrl(base, BusStop(stop.id, stop.key, stop.name, stop.lon, stop.lat, emptyList())))) }.getOrNull()
            }

            override suspend fun trip(id: String): JSONArray? = withContext(io) {
                runCatching { JSONObject(fetch(Buses.tripUrl(base, id))).optJSONArray("s") }.getOrNull()
            }
        }
        return BusJourneys.plan(g, a, b, departS, reader)
    }

    override suspend fun places(query: String): List<MPlace> {
        val q = query.trim()
        if (q.length < 3) return emptyList()
        val near = centre()
        val out = ArrayList<MPlace>()
        withContext(io) {
            runCatching { Buses.parseSearch(fetch(Buses.searchUrl(base, q, near))) }.getOrNull()?.stops?.take(4)?.forEach {
                out += MPlace(it.id, it.name, it.lon, it.lat, "stop", it.key)
            }
            runCatching { parsePlaces(fetch(placesUrl(base, q, near))) }.getOrNull()?.take(4)?.let(out::addAll)
        }
        return out
    }

    override suspend fun plan(from: MPlace, to: MPlace, nowS: Long, onStage: (String) -> Unit): List<MJourney> {
        val stations = map.stations().map { MPlace(it.id, it.name, it.lon, it.lat, "station") }
        val search = object : MixedIo {
            override val stations = stations
            override suspend fun stopsNear(place: MPlace, m: Double) = this@EngineMixed.stopsNear(place, m)

            // The engine's search between stations (trains, Underground, DLR, trams), as the web: 3 changes, 6 journeys, 4 hours.
            override suspend fun rail(fromIds: List<String>, toIds: List<String>, departS: Long, links: String) =
                map.readEngine { it.journeysLinksJson(fromIds.joinToString(","), toIds.joinToString(","), departS * 1000, 3, 6, 4 * 3600, links) }

            override suspend fun bridges(fromIds: List<String>, toIds: List<String>, departS: Long) =
                map.readEngine { it.bridgesJson(fromIds.joinToString(","), toIds.joinToString(","), departS * 1000, 3) }

            override suspend fun bus(from: MPlace, to: MPlace, departS: Long) = busBetween(from, to, departS)
        }
        return Mixed.plan(from, to, nowS, search, onStage)
    }

    companion object {
        /** Places by name for a journey's ends (the Worker's /v1/places): postcodes, towns, streets, points of interest. */
        fun placesUrl(base: String, q: String, near: Pair<Double, Double>? = null): String =
            "${base}v1/places?q=${URLEncoder.encode(q.trim().take(60), "UTF-8").replace("+", "%20")}" +
                (near?.let { "&near=%.1f,%.1f".format(java.util.Locale.ROOT, it.first, it.second) } ?: "")

        /** Its answer `{p: [[name, kind, town, lon, lat]]}` → places ("Name, Town"), malformed rows dropped. */
        fun parsePlaces(json: String): List<MPlace> {
            val p = runCatching { JSONObject(json).optJSONArray("p") }.getOrNull() ?: return emptyList()
            return (0 until p.length()).mapNotNull { i ->
                val r = p.optJSONArray(i) ?: return@mapNotNull null
                val lon = r.optDouble(3)
                val lat = r.optDouble(4)
                val name = if (r.isNull(0)) "" else r.optString(0).take(100)
                if (name.isEmpty() || lon.isNaN() || lat.isNaN() || kotlin.math.abs(lon) > 180 || kotlin.math.abs(lat) > 90) return@mapNotNull null
                val town = if (r.isNull(2)) "" else r.optString(2).take(80)
                MPlace(null, if (town.isNotEmpty() && town != name) "$name, $town" else name, lon, lat, "place")
            }
        }
    }
}
