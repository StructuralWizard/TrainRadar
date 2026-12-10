package com.metranos.trainradar.nativeapp.country

import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** A country's summary in world.json (crates/refdata-build summary.rs): its network and trains by half hour. */
data class CountrySummary(
    val lines: Int,
    val stations: Int,
    /** YYYY-MM-DD, the first day of [running]. */
    val windowStart: String,
    /** Trains running, per day of the window, per half hour (48 a day). */
    val running: List<List<Int>>,
)

/**
 * The overview of every country (main.js refreshOverview): data/world.json,
 * each country's network and the trains its timetable has running now.
 */
object Overview {
    fun parse(json: String): Map<String, CountrySummary> {
        val countries = JSONObject(json).optJSONObject("countries") ?: return emptyMap()
        val out = LinkedHashMap<String, CountrySummary>()
        for (code in countries.keys()) {
            val c = countries.optJSONObject(code) ?: continue
            val running = c.optJSONArray("running")?.let { days ->
                (0 until days.length()).map { d -> days.optJSONArray(d)?.let { h -> (0 until h.length()).map { h.optInt(it) } } ?: emptyList() }
            } ?: emptyList()
            out[code] = CountrySummary(c.optInt("lines"), c.optInt("stations"), c.optString("window_start", ""), running)
        }
        return out
    }

    /**
     * Trains [s]'s timetable has running now (web/js/map.js scheduledNow): the
     * half hour of the country's local date and time, or null outside its window.
     */
    fun scheduledNow(s: CountrySummary?, zone: String, nowMs: Long): Int? {
        if (s == null || s.running.isEmpty() || s.windowStart.isEmpty()) return null
        val z = runCatching { ZoneId.of(zone) }.getOrNull() ?: return null
        val start = runCatching { LocalDate.parse(s.windowStart) }.getOrNull() ?: return null
        val local = Instant.ofEpochMilli(nowMs).atZone(z)
        val day = ChronoUnit.DAYS.between(start, local.toLocalDate()).toInt()
        val row = s.running.getOrNull(day) ?: return null
        return row.getOrNull((local.hour * 60 + local.minute) / 30)
    }
}
