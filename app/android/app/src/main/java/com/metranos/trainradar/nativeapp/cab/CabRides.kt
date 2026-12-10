package com.metranos.trainradar.nativeapp.cab

import com.metranos.trainradar.nativeapp.sheets.TripStop
import org.json.JSONObject
import java.net.URLEncoder
import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.roundToLong

/** A cab-ride video at a moment: opened on YouTube at [t] seconds; [real]: the moment is the video's own, not an estimate. */
data class CabVideo(val id: String, val title: String, val channel: String, val t: Double, val real: Boolean) {
    val url: String get() = CabRides.videoUrl(id, t)

    /** "▶ 41:10", or "▶ ≈41:10" for an estimated moment. */
    val label: String get() = "▶ ${if (real) "" else "≈"}${CabRides.clock(t)}"
}

/**
 * Cab-ride videos (docs/plan-cab-rides.md; web/js/cabrides.js ported): a
 * country's `cabrides.json` lists videos filmed from the cab with the
 * moment each passes a station. Pure: nothing is fetched here, and the
 * videos open on YouTube only when the user taps one.
 */
class CabRides private constructor(
    private val videos: List<Video>,
    /** station key → (video index, stop index). */
    private val at: Map<String, List<Pair<Int, Int>>>,
    private val alias: Map<String, String>,
) {
    private class Stop(val key: String, val name: String, val t: Double, val real: Boolean)

    private class Video(val id: String, val title: String, val channel: String, val stops: List<Stop>)

    val isEmpty: Boolean get() = videos.isEmpty()

    /** The station key the videos use for an app station name, or null. */
    fun stationKey(name: String): String? {
        fun hit(n: String): String? {
            val k = canon(alias[n] ?: n)
            if (k in at) return k
            return alias[k]?.let(::canon)?.takeIf { it in at }
        }
        val n = norm(name)
        val tries = arrayListOf(n, n.replace(Regex(" ([a-z]{2}|bf|obec|zast)$"), ""))
        val dash = name.split(Regex("\\s+[-–—]\\s+"))
        if (dash.size > 1) tries += norm(dash[0])
        return tries.firstNotNullOfOrNull(::hit)
    }

    /** Videos that pass a station, best first, one moment each. */
    fun videosAt(name: String): List<CabVideo> {
        val k = stationKey(name) ?: return emptyList()
        val seen = HashSet<Int>()
        return at.getValue(k).filter { seen.add(it.first) }.map { (vi, si) ->
            val v = videos[vi]
            val s = v.stops[si]
            CabVideo(v.id, v.title, v.channel, s.t, s.real)
        }
    }

    /**
     * A video of the stretch a train is on: one that passes its previous
     * stop and then its next one (at most four stations apart), opened
     * where the train is between them; always an estimate.
     */
    fun videoForTrain(stops: List<TripStop>, next: String?, nowS: Long): CabVideo? {
        if (next == null || stops.size < 2) return null
        var b = -1
        for (i in 1 until stops.size) {
            if (stops[i].name != next) continue
            if (b < 0 || abs(stops[i].time - nowS) < abs(stops[b].time - nowS)) b = i
        }
        if (b < 1) return null
        val from = stops[b - 1]
        val to = stops[b]
        val ka = stationKey(from.name) ?: return null
        val kb = stationKey(to.name) ?: return null
        val span = to.time - from.time
        val p = if (span > 0) ((nowS - from.time).toDouble() / span).coerceIn(0.0, 1.0) else 0.0
        for ((vi, si) in at.getValue(ka)) {
            val v = videos[vi]
            val sj = (si + 1..minOf(si + 4, v.stops.size - 1)).firstOrNull { v.stops[it].key == kb } ?: continue
            return CabVideo(v.id, v.title, v.channel, v.stops[si].t + p * (v.stops[sj].t - v.stops[si].t), false)
        }
        return null
    }

    /**
     * The stretches the videos film, for the map's "Videos from the cab"
     * layer (cabrides.js ridesGeoJson): a line `[lon, lat, lon, lat]`
     * between consecutive filmed stations the app has. A station the app
     * lacks is skipped over, but not a gap longer than [maxKm]: no line
     * across the country. [stations]: (name, lon, lat).
     */
    fun stretches(stations: List<Triple<String, Double, Double>>, maxKm: Double = 40.0): List<DoubleArray> {
        val place = HashMap<String, Pair<Double, Double>>()
        for ((name, lon, lat) in stations) {
            val k = stationKey(name) ?: continue
            if (k !in place && !lon.isNaN() && !lat.isNaN()) place[k] = lon to lat
        }
        val segs = LinkedHashMap<String, DoubleArray>()
        for (v in videos) {
            var prev: Pair<String, Pair<Double, Double>>? = null
            for (s in v.stops) {
                val p = place[s.key] ?: continue
                val was = prev
                if (was != null && was.first != s.key && km(was.second, p) <= maxKm) {
                    segs.getOrPut(listOf(was.first, s.key).sorted().joinToString("|")) { doubleArrayOf(was.second.first, was.second.second, p.first, p.second) }
                }
                prev = s.key to p
            }
        }
        return segs.values.toList()
    }

    private fun km(a: Pair<Double, Double>, b: Pair<Double, Double>): Double {
        val r = Math.PI / 180
        val x = (b.first - a.first) * r * kotlin.math.cos((a.second + b.second) / 2 * r)
        val y = (b.second - a.second) * r
        return 6371 * kotlin.math.hypot(x, y)
    }

    companion object {
        /** A station name as the database's station_key. */
        fun norm(name: String): String {
            var n = Normalizer.normalize(name.lowercase(), Normalizer.Form.NFKD).replace(Regex("[\\u0300-\\u036f]"), "")
            n = n.replace("&", " ").replace(Regex("['’]"), "")
            n = n.replace(Regex("^(estacion|estacio|apeadero) de "), "")
            return n.replace(Regex("[^a-z0-9]+"), " ").trim()
        }

        /** Words that differ between the app's names and the videos' only in form. */
        private fun canon(k: String): String = k
            .replace(Regex("\\bhauptbahnhof\\b"), "hbf")
            .replace(Regex("\\b(railway station|train station|station|stazione|estacion|gare|bahnhof|bf)$"), "")
            .replace(Regex("^(gare de|gare d|stazione di|bahnhof) "), "")
            .replace(Regex("\\s+"), " ")
            .trim()

        /** Separators between two names in one stop (not a plain hyphen: "Budapest-Déli"). */
        private val PARTS = Regex("\\s+[-–—]\\s+|\\s*[/→]\\s*|\\s*->\\s*|\\s*–\\s*|\\s*—\\s*")

        /** The YouTube address that opens video [id] at [t] seconds. */
        fun videoUrl(id: String, t: Double): String = "https://www.youtube.com/watch?v=${URLEncoder.encode(id, "UTF-8")}&t=${maxOf(0L, t.roundToLong())}s"

        /** "41:10" or "1:02:05". */
        fun clock(t: Double): String {
            val s = maxOf(0L, t.roundToLong())
            val h = s / 3600
            val m = s % 3600 / 60
            val ss = "%02d".format(s % 60)
            return if (h > 0) "$h:${"%02d".format(m)}:$ss" else "$m:$ss"
        }

        /** A country's `cabrides.json` (`{alias, videos: [[id, title, channel, quality, view, [[key, name, t, real]]]]}`), or null when it doesn't read. */
        fun parse(json: String): CabRides? {
            val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
            val alias = HashMap<String, String>()
            o.optJSONObject("alias")?.let { a -> for (k in a.keys()) alias[k] = a.optString(k) }
            val list = o.optJSONArray("videos") ?: return null
            val videos = (0 until list.length()).mapNotNull { i ->
                val v = list.optJSONArray(i) ?: return@mapNotNull null
                val st = v.optJSONArray(5) ?: return@mapNotNull null
                Video(v.optString(0), v.optString(1), v.optString(2), (0 until st.length()).mapNotNull { j ->
                    val s = st.optJSONArray(j) ?: return@mapNotNull null
                    Stop(canon(s.optString(0)), s.optString(1), s.optDouble(2, 0.0), s.optInt(3) != 0 || s.optBoolean(3))
                })
            }
            val at = LinkedHashMap<String, MutableList<Pair<Int, Int>>>()
            fun add(k: String, vi: Int, si: Int) {
                if (k.isEmpty()) return
                val l = at.getOrPut(k) { ArrayList() }
                if ((vi to si) !in l) l += vi to si
            }
            videos.forEachIndexed { vi, v ->
                v.stops.forEachIndexed { si, s ->
                    add(s.key, vi, si)
                    val parts = s.name.split(PARTS)
                    if (parts.size > 1) for (part in parts) add(canon(norm(part)), vi, si)
                }
            }
            return CabRides(videos, at, alias)
        }
    }
}
