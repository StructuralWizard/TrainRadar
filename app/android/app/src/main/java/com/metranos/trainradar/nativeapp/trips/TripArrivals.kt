package com.metranos.trainradar.nativeapp.trips

import com.metranos.trainradar.nativeapp.more.Js
import com.metranos.trainradar.nativeapp.more.JsObject
import kotlin.math.abs

/**
 * Trips that ended without the app seeing the arrival (it was closed): the
 * history server records every run (web/js/trips.js needsArrival,
 * runForTrip, completeFromRun and main.js fillArrivals). A trip stays the
 * object the WebView app writes: keys keep their place, new ones go last.
 */
object TripArrivals {
    /** How long after a trip's end its arrival is still asked for: three days. */
    const val LOOKUP_MS = 3 * 86_400_000.0

    private fun d(v: Any?): Double? = (v as? Double)?.takeIf { it.isFinite() }

    @Suppress("UNCHECKED_CAST")
    private fun list(v: Any?): List<JsObject> = (v as? List<*>)?.filterIsInstance<Map<String, Any?>>() ?: emptyList()

    fun needsArrival(t: JsObject, now: Double): Boolean {
        val ended = d(t["endedAt"])?.takeIf { Js.truthy(it) } ?: return false
        return t["arrDelayMin"] == null && !Js.truthy(t["arrivalChecked"]) && now - ended < LOOKUP_MS
    }

    /** The server's run for this trip: by its scheduled arrival, else its day and departure (within 3 min). */
    fun runForTrip(t: JsObject, runs: List<JsObject>): JsObject? {
        fun near(a: Double?, b: Double?) = a != null && b != null && abs(a - b) <= 180
        val first = d(list(t["stops"]).firstOrNull()?.get("sched"))
        return runs.firstOrNull { near(d(it["sched_arr"]), d(t["schedArr"])) }
            ?: runs.firstOrNull { it["date"] == t["day"] && near(d(it["sched_dep"]), first) }
    }

    /**
     * Fill in what the app missed from the server's [run]: the arrival
     * delay, the highest delay and each stop's delay. [final]: no point
     * asking again (found, or the run is too old to appear).
     */
    fun completeFromRun(t: JsObject, run: JsObject?, final: Boolean = run != null): JsObject {
        if (run == null) return if (final) LinkedHashMap(t).also { it["arrivalChecked"] = true } else t
        val arr = d(run["arr_delay_min"])
        val runStops = list(run["stops"])
        val stops = list(t["stops"]).map { s ->
            if (s["delayMin"] != null) return@map s
            val sched = d(s["sched"])
            val r = runStops.firstOrNull { x -> sched != null && d(x["sched"])?.let { abs(it - sched) <= 180 } == true }
            val delay = d(r?.get("delay"))
            if (delay != null) LinkedHashMap(s).also { it["delayMin"] = delay } else s
        }
        val known = listOfNotNull(d(t["maxDelayMin"]), d(run["max_delay_min"]), arr)
        return LinkedHashMap(t).also {
            it["stops"] = stops
            it["arrDelayMin"] = arr
            it["lastDelayMin"] = arr ?: d(run["last_delay_min"]) ?: t["lastDelayMin"]
            it["maxDelayMin"] = known.maxOrNull()
            it["estimated"] = run["source_quality"] != "renfe_tu"
            it["fromServer"] = true
            it["arrivalChecked"] = arr != null || final
        }
    }

    /**
     * main.js fillArrivals: for each train with a trip to complete, its runs
     * from [runsOf] (the history server's answer for `train/<n>?days=4&today=1`,
     * or null when it can't be read: asked again another time). The trips,
     * or null when nothing changed.
     */
    fun fill(trips: List<JsObject>, now: Double, runsOf: (trainNo: String) -> String?): List<JsObject>? {
        val pending = trips.filter { needsArrival(it, now) }
        if (pending.isEmpty()) return null
        val found = HashMap<Any?, JsObject>()
        for (trainNo in pending.mapNotNull { it["trainNo"] as? String }.distinct()) {
            val body = Js.parseOrNull(runsOf(trainNo)) as? Map<*, *> ?: continue
            val runs = list(body["runs"])
            for (t in pending.filter { it["trainNo"] == trainNo }) {
                val run = runForTrip(t, runs)
                val ended = d(t["endedAt"]) ?: 0.0
                // Not recorded yet (the server writes a run once it's over): asked again later, unless it ended over a day ago.
                val u = completeFromRun(t, run, final = run != null || now - ended > 86_400_000)
                if (u !== t) found[t["id"]] = u
            }
        }
        return if (found.isEmpty()) null else trips.map { found[it["id"]] ?: it }
    }
}
