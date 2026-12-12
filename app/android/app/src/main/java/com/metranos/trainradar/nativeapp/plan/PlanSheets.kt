package com.metranos.trainradar.nativeapp.plan

import com.metranos.trainradar.nativeapp.sheets.BoardRow
import com.metranos.trainradar.nativeapp.sheets.Pill
import com.metranos.trainradar.nativeapp.sheets.Sheets
import com.metranos.trainradar.nativeapp.text.Format
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * A sheet's "when" (web/js/sheetui.js whenField): now ([valueMs] null) or a
 * date and time up to the plan's last day [until] (YYYY-MM-DD), in [zone].
 * [loading] while the plan's files load; [noData] past the published
 * timetables.
 */
data class When(
    val valueMs: Long?,
    val until: String?,
    val zone: String,
    val loading: Boolean = false,
    val noData: Boolean = false,
)

/** One stop of a train on a date: [dep] unix seconds (to open its station's board then). */
data class DayStop(val time: String, val name: String, val id: String, val dep: Long)

/** One run of a train on a date (sheetui.js trainDayList). */
data class DayRun(val title: String, val sub: String, val stops: List<DayStop>)

/** A departure from a plan-ahead board: opens the train on that date, not a train on the map. */
const val PLANNED_INDEX = -1

object PlanSheets {
    enum class Which { NOW, TODAY, TOMORROW, OTHER }

    private const val DAY_MS = 86_400_000L

    fun zoneOf(zone: String): ZoneId = runCatching { ZoneId.of(zone) }.getOrDefault(ZoneId.of("Europe/Madrid"))

    fun dayOf(ms: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()

    fun timeOf(ms: Long, zone: ZoneId): LocalTime = Instant.ofEpochMilli(ms).atZone(zone).toLocalTime().withSecond(0).withNano(0)

    /** Which chip is on: now, today, tomorrow or another day. */
    fun which(valueMs: Long?, nowMs: Long, zone: ZoneId): Which {
        if (valueMs == null) return Which.NOW
        val d = dayOf(valueMs, zone)
        return when (d) {
            dayOf(nowMs, zone) -> Which.TODAY
            dayOf(nowMs + DAY_MS, zone) -> Which.TOMORROW
            else -> Which.OTHER
        }
    }

    /** A day and a time in [zone], as unix ms (web fromZonedInput). */
    fun at(day: LocalDate, time: LocalTime, zone: ZoneId): Long = day.atTime(time).atZone(zone).toInstant().toEpochMilli()

    /** "Another day" starts the day after tomorrow, or the plan's last day when that is sooner. */
    fun laterDay(nowMs: Long, until: String?, zone: ZoneId): LocalDate {
        val later = dayOf(nowMs + 2 * DAY_MS, zone)
        val last = until?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return later
        return if (later > last) last else later
    }

    /** Past the plan's last day: no timetables published yet. */
    fun beyond(valueMs: Long, until: String?, zone: ZoneId): Boolean {
        val last = until?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return false
        return dayOf(valueMs, zone) > last
    }

    /**
     * A train number the search can show on another day (main.js
     * renderSearch dayN): 2–6 digits without leading zeros, or a UK
     * headcode ("1A23"); null for anything else.
     */
    fun dayNumber(query: String): String? {
        val q = query.trim()
        if (Regex("^\\d{2,6}$").matches(q)) return q.trimStart('0').ifEmpty { null }
        if (Regex("^\\d[A-Za-z]\\d\\d$").matches(q)) return q.uppercase()
        return null
    }

    /**
     * A plan-ahead board (main.js showStation with a date): departures that
     * don't end here and arrivals, each the first 30 plus the long-distance
     * ones, by timetable only.
     */
    fun departures(f: Format, boardJson: String, lineColor: (String) -> String? = { null }): List<BoardRow> =
        Sheets.keepLongDistance(objects(boardJson).filter { !it.optBoolean("terminates") }, 30).map { r ->
            val route = r.optString("route")
            BoardRow(
                time = f.clock(r.optLong("sched")),
                route = route,
                routeColor = Sheets.cleanColor(lineColor(route)),
                dest = r.optString("other_end"),
                sub = Sheets.trainNo(f.tx, r.optString("number")),
                pill = Pill("", 3),
                canceled = false,
                tripId = r.optString("trip_id"),
                number = r.optString("number"),
                // A train's day is looked up by its number: without one the row opens nothing.
                index = PLANNED_INDEX.takeIf { r.optString("number").isNotEmpty() },
            )
        }

    fun arrivals(f: Format, arrivalsJson: String, lineColor: (String) -> String? = { null }): List<BoardRow> =
        Sheets.keepLongDistance(objects(arrivalsJson), 30).map { r ->
            val route = r.optString("route")
            BoardRow(
                time = f.clock(r.optLong("sched")),
                route = route,
                routeColor = Sheets.cleanColor(lineColor(route)),
                dest = f.tx.t("fromOrigin", "origin" to r.optString("other_end")),
                sub = Sheets.trainNo(f.tx, r.optString("number")),
                pill = Pill("", 3),
                canceled = false,
                tripId = r.optString("trip_id"),
                number = r.optString("number"),
                index = null,
            )
        }

    /** The lines of a plan-ahead board, as the station sheet's badges. */
    fun routes(boardJson: String, lineColor: (String) -> String? = { null }): List<Pair<String, String?>> =
        objects(boardJson).map { it.optString("route") }.filter { it.isNotEmpty() }.distinct().take(6).map { it to Sheets.cleanColor(lineColor(it)) }

    /** The engine's trainOnDateJson as the sheet's runs: the first stop's departure, then arrivals. */
    fun trainDay(f: Format, json: String): List<DayRun> = objects(json).mapNotNull { r ->
        val stops = r.optJSONArray("stops") ?: return@mapNotNull null
        if (stops.length() == 0) return@mapNotNull null
        val list = (0 until stops.length()).map { i ->
            val s = stops.getJSONObject(i)
            val dep = s.optLong("dep")
            DayStop(f.clock(if (i == 0) dep else s.optLong("arr")), s.optString("name"), s.optString("id"), dep)
        }
        DayRun(
            title = listOf(r.optString("route"), r.optString("number")).filter { it.isNotEmpty() }.joinToString(" "),
            sub = "${list.first().name} → ${list.last().name}",
            stops = list,
        )
    }

    private fun objects(json: String): List<JSONObject> {
        if (json.isBlank() || json == "null") return emptyList()
        val a = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }
}
