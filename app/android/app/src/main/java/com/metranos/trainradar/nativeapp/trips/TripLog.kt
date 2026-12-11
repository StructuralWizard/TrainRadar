package com.metranos.trainradar.nativeapp.trips

import com.metranos.trainradar.nativeapp.more.Js
import com.metranos.trainradar.nativeapp.more.JsObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Logging a trip (Pro): web/js/trips.js startTrip, updateTrip and
 * activeTrip ported. A trip is the object the WebView app writes, with its
 * keys in the same order, so the log both apps share reads the same from
 * either. Only the train and its times: never a position.
 */
object TripLog {
    /** A train gone from the feed this long has arrived or been withdrawn (trips.js GONE_MS). */
    const val GONE_MS = 15 * 60_000.0
    private val MADRID: ZoneId = ZoneId.of("Europe/Madrid")
    private val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT).withZone(MADRID)

    /** "YYYY-MM-DD" in Madrid (trips.js madridDay; the web keys every country's trips by it). */
    fun madridDay(ms: Double): String = DAY.format(Instant.ofEpochMilli(ms.toLong()))

    /** A train number without its leading zeros. */
    fun num(n: Any?): String = (n as? String ?: "").trimStart('0')

    private fun d(v: Any?): Double? = (v as? Double)?.takeIf { it.isFinite() }

    /** Seconds to whole minutes, as Math.round does. */
    private fun mins(secs: Double?): Double? = secs?.let { Math.floor(it / 60 + 0.5) }

    private fun ended(t: JsObject) = Js.truthy(t["endedAt"])

    /** The open trip on this train, if any. */
    fun active(trips: List<JsObject>, trainNo: String): JsObject? = trips.firstOrNull { !ended(it) && num(it["trainNo"]) == num(trainNo) }

    /**
     * Start logging a train. [info]: the engine's trainJson; [route]: its
     * tripJson (stops with expected times: timetable plus the delay now).
     * The list unchanged when this train is already being logged, or
     * arrived today.
     */
    fun start(trips: List<JsObject>, info: JsObject, route: JsObject?, now: Double, how: String = "manual"): List<JsObject> {
        val number = info["number"] as? String ?: return trips
        if (active(trips, number) != null) return trips
        val day = madridDay(now)
        // The same train today again: carry on with that trip.
        val same = trips.firstOrNull { it["day"] == day && num(it["trainNo"]) == num(number) }
        if (same != null) {
            if (same["arrDelayMin"] != null) return trips
            return trips.map { t ->
                if (t !== same) t else LinkedHashMap(t).apply {
                    put("endedAt", null)
                    put("arrivalChecked", false)
                    put("lastSeen", now)
                }
            }
        }
        val delay = d(info["delay"]) ?: 0.0
        val stops = ((route?.get("stops") as? List<*>) ?: emptyList<Any?>()).mapNotNull { s ->
            val o = s as? Map<*, *> ?: return@mapNotNull null
            linkedMapOf<String, Any?>("name" to o["name"], "sched" to (d(o["time"]) ?: 0.0) - delay, "delayMin" to null)
        }
        val routeName = info["route"] as? String
        val trip = linkedMapOf<String, Any?>(
            "id" to "$day-${num(number)}-${Js.number(now)}",
            "day" to day,
            "trainNo" to number,
            "label" to listOf(routeName, num(number)).filter { !it.isNullOrEmpty() }.joinToString(" "),
            "origin" to ((info["origin"] as? String)?.takeIf { it.isNotEmpty() } ?: ""),
            "destination" to ((info["destination"] as? String)?.takeIf { it.isNotEmpty() } ?: ""),
            "schedArr" to stops.lastOrNull()?.get("sched"),
            "stops" to stops,
            "lastDelayMin" to mins(d(info["delay"])),
            "maxDelayMin" to mins(d(info["delay"])),
            "arrDelayMin" to null,
            "estimated" to (info["delay_source"] != "renfe"),
            "how" to how,
            "startedAt" to now,
            "lastSeen" to now,
            "endedAt" to null,
        )
        return trips + trip
    }

    /** "I'm on this train" tapped again: the trip ends now. */
    fun stop(trips: List<JsObject>, trainNo: String, now: Double): List<JsObject> {
        val t = active(trips, trainNo) ?: return trips
        return trips.map { if (it === t) LinkedHashMap(it).apply { put("endedAt", now) } else it }
    }

    /** Take in the train's state now ([info] null when it isn't in the feed). The same object when nothing changes. */
    fun update(trip: JsObject, info: JsObject?, now: Double): JsObject {
        if (ended(trip)) return trip
        if (info == null) {
            return if (now - (d(trip["lastSeen"]) ?: 0.0) > GONE_MS) LinkedHashMap(trip).apply { put("endedAt", now) } else trip
        }
        val t = LinkedHashMap(trip)
        val stops = ((trip["stops"] as? List<*>) ?: emptyList<Any?>()).map { LinkedHashMap(it as Map<String, Any?>) }
        t["stops"] = stops
        t["lastSeen"] = now
        val delay = mins(d(info["delay"]))
        if (delay != null) {
            t["lastDelayMin"] = delay
            t["maxDelayMin"] = maxOf(d(t["maxDelayMin"]) ?: delay, delay)
            if (info["delay_source"] == "renfe") t["estimated"] = false
        }
        // Stops before the next one have been reached: record the delay there.
        val nextStop = (info["next_stop"] as? String)?.takeIf { it.isNotEmpty() }
        val next = if (nextStop != null) {
            stops.withIndex().indexOfFirst { (i, s) -> s["name"] == nextStop && s["delayMin"] == null && i > 0 }
        } else {
            stops.size
        }
        val reached = if (next < 0) 0 else next
        for (i in 0 until reached) if (stops[i]["delayMin"] == null) stops[i]["delayMin"] = delay
        if (nextStop == null && stops.isNotEmpty()) {
            t["arrDelayMin"] = stops.last()["delayMin"] ?: delay
            t["endedAt"] = now
        }
        return t
    }

    /** What trackTrips compares to decide a trip changed enough to be saved. */
    fun changed(a: JsObject, b: JsObject): Boolean =
        Js.stringify(a["stops"]) != Js.stringify(b["stops"]) || a["endedAt"] != b["endedAt"] || a["lastDelayMin"] != b["lastDelayMin"]
}
