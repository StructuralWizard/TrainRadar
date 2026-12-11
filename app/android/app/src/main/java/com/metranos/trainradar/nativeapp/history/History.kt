package com.metranos.trainradar.nativeapp.history

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.floor

/** One day of a line's or a station's punctuality, for the chart. */
data class DayPoint(val date: String, val onTimePct: Int, val runs: Int)

/** One run of a train on a past day. */
data class PastRun(val date: String, val delayMin: Int?, val cancelled: Boolean, val line: String?, val product: String?)

/** A range's button: longer ranges are Pro's. */
data class HistoryRange(val days: Int, val locked: Boolean)

/**
 * The delay history's figures (web/js/history.js), from the public history
 * API (backend/src/api.js): the same requests the WebView app makes.
 */
object History {
    /** Ranges of the history screen: 7 days for everyone, longer with Pro. */
    val RANGES = listOf(7, 30, 90, 365)
    const val FREE_DAYS = 7

    /** Renfe's official monthly punctuality reports: linked, never mixed into our figures. */
    const val RENFE_PUNCTUALITY = "https://grupo.renfe.com/es/es/gobierno-y-transparencia/puntualidad-en-los-servicios"
    private val LONG_DISTANCE = setOf("AVE", "AVLO", "ALVIA", "EUROMED", "INTERCITY", "LD", "TRENHOTEL")

    fun ranges(pro: Boolean): List<HistoryRange> = RANGES.map { HistoryRange(it, it > FREE_DAYS && !pro) }

    fun renfeOfficialUrl(product: String?): String = when {
        product.isNullOrEmpty() -> RENFE_PUNCTUALITY
        product == "CERCANIAS" -> "$RENFE_PUNCTUALITY/cercanias"
        product in LONG_DISTANCE -> "$RENFE_PUNCTUALITY/ave-larga-distancia"
        else -> "$RENFE_PUNCTUALITY/media-distancia"
    }

    /** Whether a range of [days] ending yesterday (UTC) starts before [since] ("2026-11-04"). */
    fun rangeBefore(since: String?, days: Int, nowMs: Long): Boolean {
        if (since.isNullOrEmpty()) return false
        val yesterday = Instant.ofEpochMilli(nowMs - 86_400_000L).atZone(ZoneOffset.UTC).toLocalDate()
        return yesterday.minusDays((days - 1).toLong()).toString() < since
    }

    /** A line's last days in a sentence's figures (history.js summarize): null when there are too few runs. */
    data class Summary(val trips: Int, val onTimePct: Int, val late5Pct: Int, val cancelled: Int, val medianMin: Int?, val days: Int)

    const val TEASER_DAYS = 7
    const val MIN_RUNS = 5

    fun summarize(days: JSONArray?, product: String?): Summary? {
        var trips = 0; var onTime = 0; var late5 = 0; var cancelled = 0
        var medianSum = 0.0; var medianWeight = 0
        val dates = HashSet<String>()
        for (i in 0 until (days?.length() ?: 0)) {
            val d = days!!.optJSONObject(i) ?: continue
            if (!product.isNullOrEmpty() && d.optString("product") != product) continue
            dates += d.optString("date")
            trips += d.count("trips"); onTime += d.count("on_time"); late5 += d.count("late_5"); cancelled += d.count("cancelled")
            if (!d.isNull("median_delay") && d.has("median_delay")) {
                val w = d.count("on_time") + d.count("late_5")
                medianSum += d.optDouble("median_delay") * w
                medianWeight += w
            }
        }
        val known = onTime + late5
        if (trips < MIN_RUNS || known == 0) return null
        fun pct(n: Int) = floor(100.0 * n / known + 0.5).toInt()
        return Summary(trips, pct(onTime), pct(late5), cancelled, if (medianWeight > 0) floor(medianSum / medianWeight + 0.5).toInt() else null, dates.size)
    }

    /** The request's address: [kind] is line, train or station. */
    fun url(base: String, kind: String, id: String, days: Int): String =
        "${base}v1/history/$kind/${URLEncoder.encode(id, "UTF-8").replace("+", "%20")}?days=$days"

    private fun JSONObject.count(key: String): Int = if (isNull(key)) 0 else optInt(key, 0)

    /**
     * Per day, for the chart, from line or station rows (line rows only of
     * [product]); days without a known outcome are left out.
     */
    fun dailySeries(days: JSONArray?, product: String? = null): List<DayPoint> {
        class Sum(var onTime: Int = 0, var known: Int = 0, var runs: Int = 0)
        val by = sortedMapOf<String, Sum>()
        for (i in 0 until (days?.length() ?: 0)) {
            val d = days!!.optJSONObject(i) ?: continue
            if (product != null && d.has("product") && d.optString("product") != product) continue
            val e = by.getOrPut(d.optString("date")) { Sum() }
            val known = d.count("on_time") + d.count("late_5")
            e.onTime += d.count("on_time")
            e.known += known
            e.runs += if (d.has("trips") && !d.isNull("trips")) d.count("trips") else if (d.has("calls") && !d.isNull("calls")) d.count("calls") else known
        }
        return by.filter { it.value.known > 0 }.map { (date, e) -> DayPoint(date, floor(100.0 * e.onTime / e.known + 0.5).toInt(), e.runs) }
    }

    /** A train's runs (`/v1/history/train/:n`), oldest first as the server sends them. */
    fun runs(a: JSONArray?): List<PastRun> = (0 until (a?.length() ?: 0)).mapNotNull { i ->
        val r = a!!.optJSONObject(i) ?: return@mapNotNull null
        val d = when {
            !r.isNull("arr_delay_min") -> r.optInt("arr_delay_min")
            !r.isNull("last_delay_min") -> r.optInt("last_delay_min")
            else -> null
        }
        PastRun(r.optString("date"), d, r.optBoolean("cancelled") || r.optInt("cancelled", 0) == 1, r.optString("line").ifEmpty { null }, r.optString("product").ifEmpty { null })
    }

    /** The average of the days' on-time shares, as the web shows it. */
    fun average(series: List<DayPoint>): Int = floor(series.sumOf { it.onTimePct }.toDouble() / series.size + 0.5).toInt()

    /** "04/11/2026" for a run's "2026-11-04". */
    fun runDay(date: String): String = date.split("-").reversed().joinToString("/")

    /** Noon UTC of [since], for the day's text; null when it isn't a date. */
    fun sinceDay(since: String?): LocalDate? = runCatching { LocalDate.parse(since) }.getOrNull()
}
