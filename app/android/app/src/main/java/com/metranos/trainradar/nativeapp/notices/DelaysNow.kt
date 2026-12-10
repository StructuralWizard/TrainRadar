package com.metranos.trainradar.nativeapp.notices

import com.metranos.trainradar.nativeapp.sheets.Pill
import com.metranos.trainradar.nativeapp.text.Format
import com.metranos.trainradar.nativeapp.text.Format.Companion.roundHalfUp
import org.json.JSONArray
import org.json.JSONObject

/** One row of the delays-now list (ui.js delayedItem). */
data class DelayedRow(
    val tripId: String,
    val number: String,
    /** The line ("C5", "AVE"), "" when the feed gives none. */
    val route: String,
    val destination: String,
    val nextStop: String,
    /** Unix seconds at the next stop, null when unknown. */
    val nextArrival: Long?,
    /** Seconds late (5 min or more: the engine leaves the rest out). */
    val delay: Int,
    val lat: Double,
    val lon: Double,
) {
    /** What the row's bold part says: the number, else the trip when there's no line either. */
    val label: String get() = number.ifEmpty { if (route.isEmpty()) tripId else "" }
}

/**
 * "Delays now" (main.js renderDelayedList, web/js/onscreen.js): the late
 * trains inside the map's view, worst first, at most [MAX]; the first
 * [FIRST_SHOWN] and "Show all" for the rest.
 */
object DelaysNow {
    /** As main.js: the engine's list (worst first), then the view's trains, at most 50. */
    const val ENGINE_LIMIT = 5000
    const val MAX = 50

    /** A phone's sheet: 8 rows before "Show all". */
    const val FIRST_SHOWN = 8

    /** The engine's delayedJson. */
    fun parse(json: String): List<DelayedRow> {
        val a = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        return (0 until a.length()).mapNotNull { k ->
            val o = a.optJSONObject(k) ?: return@mapNotNull null
            val delay = o.num("delay") ?: return@mapNotNull null
            DelayedRow(
                tripId = o.optString("trip_id"),
                number = o.optString("number"),
                route = o.str("route") ?: o.str("line") ?: "",
                destination = o.str("destination") ?: "",
                nextStop = o.str("next_stop") ?: "",
                nextArrival = o.num("next_arrival")?.toLong(),
                delay = delay.roundHalfUp().toInt(),
                lat = o.num("lat") ?: Double.NaN,
                lon = o.num("lon") ?: Double.NaN,
            )
        }
    }

    /** Whether a point is inside [west, south, east, north] (a view across the antimeridian has west > east). */
    fun inBounds(lon: Double, lat: Double, b: DoubleArray): Boolean {
        if (lat.isNaN() || lon.isNaN()) return false
        val (w, s, e, n) = b.toList()
        if (lat < s || lat > n) return false
        return if (w <= e) lon in w..e else lon >= w || lon <= e
    }

    /** onscreen.js delayedInView: the view's trains (all without a view), worst first, at most [max]. */
    fun inView(list: List<DelayedRow>, bounds: DoubleArray?, max: Int = MAX): List<DelayedRow> =
        (if (bounds == null) list else list.filter { inBounds(it.lon, it.lat, bounds) })
            .sortedByDescending { it.delay }
            .take(max)

    /** The rows shown: the first [FIRST_SHOWN] until "Show all". */
    fun shown(list: List<DelayedRow>, all: Boolean): List<DelayedRow> = if (all) list else list.take(FIRST_SHOWN)

    /** The pill's tone (ui.js delayedItem): minor under 15 min, else major (the map's classes 1 and 2). */
    fun pill(f: Format, d: DelayedRow): Pill = Pill(f.delay(d.delay), if (d.delay < 900) 1 else 2)

    /** "Getafe · 18:42", or just the stop; "" without one. */
    fun sub(f: Format, d: DelayedRow): String =
        if (d.nextStop.isEmpty()) "" else d.nextStop + (d.nextArrival?.let { " · ${f.clock(it)}" } ?: "")

    private fun JSONObject.str(k: String): String? =
        if (has(k) && !isNull(k)) optString(k).takeIf { it.isNotEmpty() } else null

    private fun JSONObject.num(k: String): Double? =
        if (has(k) && !isNull(k)) optDouble(k).takeIf { !it.isNaN() } else null
}
