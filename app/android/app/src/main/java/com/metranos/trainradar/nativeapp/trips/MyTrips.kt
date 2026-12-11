package com.metranos.trainradar.nativeapp.trips

import com.metranos.trainradar.nativeapp.more.Js
import com.metranos.trainradar.nativeapp.more.JsObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/** A month of My trips: how many, how many late (5 min or more) and the average delay. */
data class TripMonth(val month: String, val trips: Int, val late: Int, val known: Int, val latePct: Int?, val avgDelay: Double?)

/** One trip as the list shows it. */
data class TripRow(
    val id: String,
    val label: String,
    /** "10/12/2026 · Madrid → Barcelona". */
    val line: String,
    /** Minutes late at arrival (else the last seen); null: not known. */
    val delayMin: Int?,
    /** The train has arrived (or left the feed): a claim and the CSV are for these. */
    val ended: Boolean,
    val estimated: Boolean,
    val startedAt: Double,
)

/**
 * My trips (Pro) on the native screens, read from the log the WebView app
 * keeps (`trips` in Capacitor Preferences; `Trips.parse`). The parts of
 * web/js/trips.js that show a trip: the delay counted, the months, the
 * claim's text and the CSV. Logging a trip is still the WebView app's.
 */
object MyTrips {
    private val MADRID: ZoneId = ZoneId.of("Europe/Madrid")
    private val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT).withZone(MADRID)

    private fun num(v: Any?): Double? = (v as? Double)?.takeIf { it.isFinite() }

    private fun text(v: Any?): String = v as? String ?: ""

    /** tripDelay: at arrival, else the last one seen. */
    fun delay(t: JsObject): Int? = (num(t["arrDelayMin"]) ?: num(t["lastDelayMin"]))?.roundToInt()

    private fun ended(t: JsObject) = Js.truthy(t["endedAt"])

    /** "2026-12-10" as "10/12/2026". */
    private fun date(day: String) = day.split("-").reversed().joinToString("/")

    /** The trips, newest first (ui.js tripsPanel). */
    fun rows(trips: List<JsObject>): List<TripRow> = trips.map { t ->
        TripRow(
            id = text(t["id"]),
            label = text(t["label"]),
            line = "${date(text(t["day"]))} · ${text(t["origin"])} → ${text(t["destination"])}",
            delayMin = delay(t),
            ended = ended(t),
            estimated = Js.truthy(t["estimated"]),
            startedAt = num(t["startedAt"]) ?: 0.0,
        )
    }.sortedByDescending { it.startedAt }

    /** monthlyStats: per month, the finished trips; newest month first. */
    fun months(trips: List<JsObject>): List<TripMonth> {
        class Acc(var trips: Int = 0, var late: Int = 0, var sum: Double = 0.0, var known: Int = 0)
        val by = LinkedHashMap<String, Acc>()
        for (t in trips) {
            if (!ended(t)) continue
            val a = by.getOrPut(text(t["day"]).take(7)) { Acc() }
            a.trips++
            // The web sums arrDelayMin ?? lastDelayMin as they are (minutes, whole in practice).
            val d = num(t["arrDelayMin"]) ?: num(t["lastDelayMin"]) ?: continue
            a.known++
            a.sum += d
            if (d >= 5) a.late++
        }
        return by.entries.sortedByDescending { it.key }.map { (m, a) ->
            TripMonth(
                m, a.trips, a.late, a.known,
                latePct = if (a.known > 0) Math.round(100.0 * a.late / a.known).toInt() else null,
                avgDelay = if (a.known > 0) Math.round(10 * a.sum / a.known) / 10.0 else null,
            )
        }
    }

    private fun clock(unixSecs: Double) = CLOCK.format(Instant.ofEpochSecond(unixSecs.toLong()))

    /** claimText: the facts for a claim, ready to copy. English for "en", Spanish otherwise, as the web. */
    fun claimText(lang: String, t: JsObject): String {
        val d = delay(t)
        val schedArr = num(t["schedArr"])?.takeIf { it != 0.0 }
        val sched = schedArr?.let(::clock) ?: "?"
        val actual = if (schedArr != null && d != null) clock(schedArr + d * 60) else "?"
        val estimated = Js.truthy(t["estimated"])
        val en = lang == "en"
        val src = when {
            estimated && en -> "estimated by TrainRadar from Renfe's GPS positions"
            estimated -> "estimado por TrainRadar con las posiciones GPS de Renfe"
            en -> "as published by Renfe"
            else -> "según los datos publicados por Renfe"
        }
        val day = date(text(t["day"]))
        val late = d?.toString() ?: "?"
        return if (en) {
            "Train ${text(t["label"])}, $day, ${text(t["origin"])} → ${text(t["destination"])}. Scheduled arrival $sched; actual arrival about $actual (delay $late min, $src)."
        } else {
            "Tren ${text(t["label"])}, $day, ${text(t["origin"])} → ${text(t["destination"])}. Llegada prevista $sched; llegada real aproximada $actual (retraso $late min, $src)."
        }
    }

    /** Renfe's punctuality commitment page (trips.js CLAIMS_URL). */
    fun claimsUrl(lang: String) =
        if (lang == "en") "https://www.renfe.com/es/en/ayuda/punctuality-commitment" else "https://www.renfe.com/es/es/ayuda/compromiso-puntualidad"

    /** Quoted where needed, and spreadsheet formulas defused (=, +, -, @ at the start). */
    private fun cell(v: Any?): String {
        val s = when (v) {
            null -> ""
            is Double -> Js.number(v)
            else -> v.toString()
        }
        return when {
            s.isNotEmpty() && s[0] in "=+-@" -> "\"'${s.replace("\"", "\"\"")}\""
            s.any { it in "\",;\n" } -> "\"${s.replace("\"", "\"\"")}\""
            else -> s
        }
    }

    /** tripsCsv: the finished trips; Spain's separator and headings for every language but English. */
    fun csv(trips: List<JsObject>, lang: String): String {
        val en = lang == "en"
        val sep = if (en) "," else ";"
        val head = if (en) {
            listOf("date", "train", "origin", "destination", "scheduled_arrival", "arrival_delay_min", "max_delay_min", "source")
        } else {
            listOf("fecha", "tren", "origen", "destino", "llegada_prevista", "retraso_llegada_min", "retraso_maximo_min", "fuente")
        }
        val estimated = if (en) "estimated" else "estimado"
        val rows = trips.filter(::ended).map { t ->
            listOf(
                t["day"], t["label"], t["origin"], t["destination"],
                num(t["schedArr"])?.takeIf { it != 0.0 }?.let(::clock) ?: "",
                num(t["arrDelayMin"]) ?: num(t["lastDelayMin"]),
                num(t["maxDelayMin"]),
                if (Js.truthy(t["estimated"])) estimated else "renfe",
            )
        }
        return (listOf(head) + rows).joinToString("\n") { r -> r.joinToString(sep) { cell(it) } } + "\n"
    }
}
