package com.metranos.trainradar.nativeapp.replay

import com.metranos.trainradar.nativeapp.ui.MapTrain
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.time.Instant
import java.time.ZoneOffset
import java.util.zip.GZIPInputStream

/** A train at a past moment. [delay] in seconds, null when it wasn't known; [flags] as the engine's. */
data class ReplayTrain(val key: String, val route: String, val number: String, val dest: String, val lon: Double, val lat: Double, val bearing: Float?, val delay: Int?, val flags: Int)

/**
 * One of the recorder's hourly files (backend/src/replay.js): the trains
 * seen in the hour and a frame per minute. A frame's row is
 * `[train index, lon·1e5, lat·1e5, bearing or -1, delay seconds or null, flags]`.
 */
class HourDoc(val trains: List<List<String>>, val frames: List<Pair<Double, List<Row>>>) {
    class Row(val i: Int, val lon: Double, val lat: Double, val bearing: Double, val delay: Int?, val flags: Int)

    companion object {
        fun parse(text: String): HourDoc? = runCatching {
            val o = JSONObject(text)
            val ts = o.getJSONArray("trains")
            val trains = (0 until ts.length()).map { k -> ts.getJSONArray(k).let { a -> (0 until 4).map { a.optString(it, "") } } }
            val fs = o.getJSONArray("frames")
            val frames = (0 until fs.length()).map { k ->
                val f = fs.getJSONArray(k)
                val rows = f.getJSONArray(1)
                f.getDouble(0) to (0 until rows.length()).map { j ->
                    val r: JSONArray = rows.getJSONArray(j)
                    Row(r.getInt(0), r.getDouble(1), r.getDouble(2), r.optDouble(3, -1.0), if (r.isNull(4)) null else r.optInt(4), r.optInt(5, 0))
                }
            }
            HourDoc(trains, frames)
        }.getOrNull()
    }
}

/**
 * Replay (TrainRadar Pro; web/js/replay.js): where every train was at a
 * past moment, from the recorder's hourly files next to the live feeds.
 * Times are UTC in the files.
 */
object Replay {
    const val STEP_MS = 5 * 60_000L
    val SPEEDS = listOf(1, 10, 60, 300)

    // The engine's flags (web/js/map.js FLAG).
    const val STOPPED = 1
    const val SCHEDULED = 4
    const val COMMUTER = 8

    /** "2026-11-08T14" (the UTC hour) for a time. */
    fun hourId(ms: Long): String = Instant.ofEpochMilli(ms).atOffset(ZoneOffset.UTC).let { "%04d-%02d-%02dT%02d".format(it.year, it.monthValue, it.dayOfMonth, it.hour) }

    fun hourUrl(root: String, id: String) = "${root}replay/${id.substring(0, 10)}/${id.substring(11, 13)}.json.gz"

    fun firstUrl(root: String) = "${root}replay/first.json"

    /** `{"hour":"2026-11-04T17"}`: that hour's start (ms), or null. */
    fun firstHourMs(text: String?): Long? = runCatching { Instant.parse(JSONObject(text ?: return null).getString("hour") + ":00:00Z").toEpochMilli() }.getOrNull()

    /** A file's bytes as text: gzip when it starts with gzip's two bytes, else as they are. */
    fun text(bytes: ByteArray): String =
        if (bytes.size > 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()) GZIPInputStream(ByteArrayInputStream(bytes)).use { String(it.readBytes(), Charsets.UTF_8) }
        else String(bytes, Charsets.UTF_8)

    /** Delay class as the live map colours it: 0 under 5 min, 1 under 15, 2 more, 3 unknown. */
    fun delayClass(delaySecs: Int?): Int = if (delaySecs == null) 3 else if (delaySecs < 300) 0 else if (delaySecs < 900) 1 else 2

    /**
     * Trains at [t] (unix s) in an hour [doc]: moved in a straight line from
     * their frame before to their frame after (when at most 3 min apart),
     * else left where last seen (at most 2 min ago). [next]: the next hour's
     * first frame (its time, and its rows by the train's key), for the
     * minutes after this hour's last frame.
     */
    fun trainsAt(doc: HourDoc, t: Double, next: Pair<Double, Map<String, HourDoc.Row>>? = null): List<ReplayTrain> {
        val frames = doc.frames
        val k = frames.indexOfLast { it.first <= t }
        if (k < 0) return emptyList()
        val (t0, rows0) = frames[k]
        var t1: Double? = null
        var rowAfter: (Int) -> HourDoc.Row? = { null }
        if (k + 1 < frames.size) {
            t1 = frames[k + 1].first
            val m = frames[k + 1].second.associateBy { it.i }
            rowAfter = { m[it] }
        } else if (next != null) {
            t1 = next.first
            rowAfter = { i -> doc.trains.getOrNull(i)?.get(0)?.let { next.second[it] } }
        }
        val gap = if (t1 == null) Double.POSITIVE_INFINITY else t1 - t0
        if (gap > 180 && t - t0 > 120) return emptyList()
        val f = if (gap <= 180) (t - t0) / gap else 0.0
        return rows0.mapNotNull { r ->
            val tr = doc.trains.getOrNull(r.i) ?: return@mapNotNull null
            val r1 = if (gap <= 180) rowAfter(r.i) else null
            val lon = if (r1 != null) r.lon + (r1.lon - r.lon) * f else r.lon
            val lat = if (r1 != null) r.lat + (r1.lat - r.lat) * f else r.lat
            ReplayTrain(tr[0], tr[1], tr[2], tr[3], lon / 1e5, lat / 1e5, if (r.bearing < 0) null else r.bearing.toFloat(), r.delay, r.flags)
        }
    }

    /** A replayed train as the map draws one: the live look (colour by delay, heading, the label beside it). */
    fun mapTrain(t: ReplayTrain): MapTrain {
        val late = t.delay?.takeIf { it >= 60 }?.let { "+${Math.floor(it / 60.0 + 0.5).toInt()}" }
        val name = if (t.flags and COMMUTER != 0 && t.route.isNotEmpty()) t.route else listOf(t.route, t.number).filter { it.isNotEmpty() }.joinToString(" ")
        return MapTrain(
            key = "replay:${t.key}", lat = t.lat, lon = t.lon, delayClass = if (t.flags and SCHEDULED != 0) 3 else delayClass(t.delay),
            label = listOf(t.route, t.number).filter { it.isNotEmpty() }.joinToString(" "), detail = t.dest,
            bearing = t.bearing, chip = listOfNotNull(name.ifEmpty { null }, late).joinToString(" · ").ifEmpty { null }, flags = t.flags,
        )
    }
}

/** Loads hour files (kept while the replay is open) and answers "where was everyone at t". [get]: an address's bytes, or null. */
class ReplayData(private val root: String, private val get: (url: String) -> ByteArray?, private val now: () -> Long = System::currentTimeMillis) {
    private val hours = HashMap<String, Pair<HourDoc?, Long>>()

    /** The first moment with data (ms), or null. */
    fun first(): Long? = Replay.firstHourMs(get(Replay.firstUrl(root))?.let { runCatching { Replay.text(it) }.getOrNull() })

    @Synchronized
    fun hour(id: String): HourDoc? {
        val kept = hours[id]
        // The current hour is still being written, and a missing file may appear: not kept for long.
        if (kept != null && (kept.first != null && id != Replay.hourId(now()) || now() - kept.second < 60_000)) return kept.first
        val doc = get(Replay.hourUrl(root, id))?.let { runCatching { HourDoc.parse(Replay.text(it)) }.getOrNull() }
        hours[id] = doc to now()
        return doc
    }

    /** Trains at [ms]: none when there is no data for that moment. Blocking: off the main thread. */
    fun at(ms: Long): List<ReplayTrain> {
        val doc = hour(Replay.hourId(ms)) ?: return emptyList()
        val t = ms / 1000.0
        var next: Pair<Double, Map<String, HourDoc.Row>>? = null
        if (doc.frames.isNotEmpty() && t > doc.frames.last().first) {
            val n = hour(Replay.hourId(ms - ms % 3_600_000 + 3_600_000))
            val f = n?.frames?.firstOrNull()
            if (n != null && f != null) next = f.first to f.second.mapNotNull { r -> n.trains.getOrNull(r.i)?.get(0)?.let { it to r } }.toMap()
        }
        return Replay.trainsAt(doc, t, next)
    }
}
