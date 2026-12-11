package com.metranos.trainradar.nativeapp.route

import com.metranos.trainradar.nativeapp.search.City
import com.metranos.trainradar.nativeapp.search.Places
import com.metranos.trainradar.nativeapp.search.Station
import com.metranos.trainradar.nativeapp.text.Format
import com.metranos.trainradar.nativeapp.text.Format.Companion.roundHalfUp
import org.json.JSONArray
import org.json.JSONObject

/** One end of a journey: a station, or a city (any of its main stations). */
sealed interface End {
    val name: String

    data class OfStation(val station: Station) : End {
        override val name get() = station.name
    }

    data class OfCity(val city: City) : End {
        override val name get() = city.name
    }

    /** A bus stop or a place by name (the UK's mixed search). */
    data class OfPlace(val place: com.metranos.trainradar.nativeapp.mixed.MPlace) : End {
        override val name get() = place.name
    }
}

/** A row inside an opened journey: a train to ride, a change, or a walk. */
sealed interface LegRow {
    /** [live]: the train is on the map and opens its sheet. */
    data class Ride(
        val times: String,
        val train: String,
        val towards: String,
        val stations: String,
        val delay: String,
        val delayClass: Int,
        val live: Boolean,
        val tripId: String,
        val number: String,
    ) : LegRow

    data class Change(val text: String, val atRisk: Boolean) : LegRow

    data class Walk(val text: String) : LegRow
}

/** One way to get there (web/js/sheetui.js journeyResults). */
data class JourneyRow(
    /** Its trains, in order: the same journey across refreshes. */
    val key: String,
    val times: String,
    val meta: String,
    val trains: String,
    val changes: Int,
    /** A change shorter than 5 minutes with the delays now. */
    val atRisk: Boolean,
    val delay: String,
    val delayClass: Int,
    val legs: List<LegRow>,
    /** Every ride is a train (a journey that can be saved with a commute). */
    val railOnly: Boolean = false,
)

/** Origin → destination (web/js/route.js and the journeys of sheetui.js). */
object Routes {
    /** At most this many stations per end: a city's main ones. */
    const val MAX_ENDS = 10

    /** A change with less than this is at risk (sheetui.js CHANGE_RISK_SECS). */
    const val CHANGE_RISK_SECS = 5 * 60

    /** The search: the next 6 hours, up to 3 changes, 10 journeys (main.js). */
    const val HORIZON_SECS = 6 * 3600
    const val MAX_CHANGES = 3
    const val LIMIT = 10

    /**
     * A city's stations (web/js/places.js cityStations): within its radius,
     * or within 30 km and named after it ("Getafe Industrial"); nearest the
     * centre first.
     */
    fun cityStations(city: City, stations: Collection<Station>): List<Station> {
        val names = (listOf(city.name) + city.alt).map(Places::fold)
        return stations
            .map { it to Places.km(city.lat, city.lon, it.lat, it.lon) }
            .filter { (s, d) -> d <= city.r || (d <= 30 && names.any { n -> " ${Places.fold(s.name)} ".contains(" $n ") }) }
            .sortedBy { it.second }
            .map { it.first }
    }

    /**
     * The stations for one end: a station is itself; a city gives its
     * stations, the long-distance ones first (services bit 1), then the
     * nearest to the centre, at most [max].
     */
    fun endStations(end: End?, stations: Collection<Station>, max: Int = MAX_ENDS): List<Station> = when (end) {
        null -> emptyList()
        is End.OfStation -> listOf(end.station)
        is End.OfPlace -> emptyList()
        is End.OfCity -> {
            val list = cityStations(end.city, stations)
            (list.filter { it.services and 1 != 0 } + list.filter { it.services and 1 == 0 }).take(max)
        }
    }

    /** A journey's identity across refreshes: its trains, in order (route.js journeyKey). */
    fun journeyKey(j: JSONObject): String = steps(j).filter { it.optString("kind") == "ride" }
        .joinToString(">") { "${it.optString("route")} ${it.optString("number")}@${it.optString("from_name")}" }

    /** The engine's journeysJson as the sheet's rows. */
    fun journeys(f: Format, json: String?): List<JourneyRow> {
        if (json.isNullOrBlank() || json == "null") return emptyList()
        val a = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { journey(f, it) }
    }

    /** "3 ways to get there (1 direct)". */
    fun count(f: Format, rows: List<JourneyRow>): String =
        f.tx.t("routeCountJ", "n" to f.count(rows.size.toLong()), "d" to f.count(rows.count { it.changes == 0 }.toLong()))

    private fun journey(f: Format, j: JSONObject): JourneyRow {
        val tx = f.tx
        val all = steps(j)
        val rides = all.filter { it.optString("kind") == "ride" }
        val changes = j.optInt("changes")
        val tightest = j.int("tightest_change")
        val worst = rides.maxOfOrNull { it.int("delay") ?: 0 } ?: 0
        val anyDelay = rides.any { it.int("delay") != null }
        val dep = j.optLong("dep")
        val arr = j.optLong("arr")
        val changesText = when (changes) {
            0 -> tx.t("routeDirect")
            1 -> tx.t("routeChange1")
            else -> tx.t("routeChanges", "n" to changes)
        }
        val legs = ArrayList<LegRow>()
        var prevArr: Long? = null
        var walked = 0L
        for (s in all) {
            if (s.optString("kind") == "walk") {
                val secs = s.optLong("secs")
                walked += secs
                legs += LegRow.Walk(tx.t("routeWalk", "to" to s.optString("to_name"), "min" to (secs / 60.0).roundHalfUp()))
                continue
            }
            // A ride, or a link from outside the timetables (a bus between stations): its own times.
            val ride = s.optString("kind") == "ride"
            val expDep = if (ride) s.optLong("expected_dep") else s.optLong("dep")
            val expArr = if (ride) s.optLong("expected_arr") else s.optLong("arr")
            prevArr?.let { p ->
                val margin = expDep - p - walked
                legs += LegRow.Change(
                    tx.t("routeChangeAt", "station" to s.optString("from_name"), "min" to maxOf(0L, (margin / 60.0).roundHalfUp())),
                    margin < CHANGE_RISK_SECS,
                )
            }
            val delay = if (ride) s.int("delay") else null
            legs += LegRow.Ride(
                times = "${f.clock(expDep)} – ${f.clock(expArr)}",
                train = trainLabel(s),
                towards = s.optString("headsign").takeIf { it.isNotEmpty() }?.let { tx.t("routeTowards", "to" to it) } ?: "",
                stations = "${s.optString("from_name")} → ${s.optString("to_name")}",
                delay = if (delay == null) "" else f.delayShort(delay),
                delayClass = Format.delayClass(delay),
                live = ride && s.optBoolean("live"),
                tripId = s.optString("trip_id"),
                number = s.optString("number"),
            )
            prevArr = expArr
            walked = 0
        }
        return JourneyRow(
            key = journeyKey(j),
            times = "${f.clock(dep)} → ${f.clock(arr)}",
            meta = "${f.duration((arr - dep).toDouble())} · $changesText",
            trains = rides.joinToString(" → ", transform = ::trainLabel),
            changes = changes,
            atRisk = tightest != null && tightest < CHANGE_RISK_SECS,
            delay = if (anyDelay) f.delayShort(worst) else "",
            delayClass = Format.delayClass(if (anyDelay) worst else null),
            legs = legs,
            // The engine's journeys are trains between stations: each can be saved with a commute.
            railOnly = rides.isNotEmpty() && rides.all { it.optString("number").isNotEmpty() && it.optString("from").isNotEmpty() && it.optString("to").isNotEmpty() },
        )
    }

    /** The mixed search's journeys (trains, buses and walks) as the sheet's rows. */
    fun mixedRows(f: Format, list: List<com.metranos.trainradar.nativeapp.mixed.MJourney>): List<JourneyRow> = list.map { j ->
        val tx = f.tx
        val rides = j.legs.filterIsInstance<com.metranos.trainradar.nativeapp.mixed.MLeg.Ride>()
        fun label(r: com.metranos.trainradar.nativeapp.mixed.MLeg.Ride) = listOf(r.route, r.number).filter { it.isNotEmpty() }.joinToString(" ").ifEmpty { tx.t("busTitle") }
        val worst = rides.maxOfOrNull { it.delay ?: 0 } ?: 0
        val anyDelay = rides.any { it.delay != null }
        val changes = when (j.changes) {
            0 -> tx.t("routeDirect")
            1 -> tx.t("routeChange1")
            else -> tx.t("routeChanges", "n" to j.changes)
        }
        var risk = false
        var prevArr: Long? = null
        var walked = 0L
        val legs = ArrayList<LegRow>()
        for (l in j.legs) when (l) {
            is com.metranos.trainradar.nativeapp.mixed.MLeg.Walk -> {
                walked += l.secs
                legs += LegRow.Walk(tx.t("routeWalk", "to" to l.to.name, "min" to maxOf(1L, (l.secs / 60.0).roundHalfUp())))
            }
            is com.metranos.trainradar.nativeapp.mixed.MLeg.Ride -> {
                prevArr?.let { p ->
                    val margin = l.dep - p - walked
                    risk = risk || margin < CHANGE_RISK_SECS
                    legs += LegRow.Change(tx.t("routeChangeAt", "station" to l.from.name, "min" to maxOf(0L, (margin / 60.0).roundHalfUp())), margin < CHANGE_RISK_SECS)
                }
                legs += LegRow.Ride(
                    times = "${f.clock(l.dep)} – ${f.clock(l.arr)}",
                    train = label(l),
                    towards = l.head.takeIf { it.isNotEmpty() }?.let { tx.t("routeTowards", "to" to it) } ?: "",
                    stations = "${l.from.name} → ${l.to.name}",
                    delay = if (l.delay == null) "" else f.delayShort(l.delay),
                    delayClass = Format.delayClass(l.delay),
                    live = l.mode == "rail" && l.trip.isNotEmpty() && l.delay != null,
                    tripId = l.trip,
                    number = l.number,
                )
                prevArr = l.arr
                walked = 0
            }
        }
        JourneyRow(
            key = rides.joinToString(">") { "${it.mode}:${it.route} ${it.number}@${it.from.name}" }.ifEmpty { "walk" },
            times = "${f.clock(j.dep)} → ${f.clock(j.arr)}",
            meta = "${f.duration((j.arr - j.dep).toDouble())} · " + if (rides.isEmpty()) tx.t("routeWalk", "to" to j.legs.last().to.name, "min" to maxOf(1L, (j.walkS / 60.0).roundHalfUp())) else changes,
            trains = rides.joinToString(" → ", transform = ::label),
            changes = j.changes,
            atRisk = risk,
            delay = if (anyDelay) f.delayShort(worst) else "",
            delayClass = Format.delayClass(if (anyDelay) worst else null),
            legs = legs,
            railOnly = rides.isNotEmpty() && rides.all { it.mode == "rail" && !it.from.id.isNullOrEmpty() && !it.to.id.isNullOrEmpty() },
        )
    }

    /**
     * A journey's trains as a commute keeps them (commutes.js
     * journeyToSave): each ride with the walking before it, its times as
     * the country's clock reads them. Null when a ride isn't a train
     * between two stations.
     */
    fun saveLegs(f: Format, j: com.metranos.trainradar.nativeapp.mixed.MJourney): List<com.metranos.trainradar.nativeapp.commute.Commutes.SaveLeg>? {
        val out = ArrayList<com.metranos.trainradar.nativeapp.commute.Commutes.SaveLeg>()
        var walk = 0L
        for (l in j.legs) {
            when (l) {
                is com.metranos.trainradar.nativeapp.mixed.MLeg.Walk -> walk += l.secs
                is com.metranos.trainradar.nativeapp.mixed.MLeg.Ride -> {
                    val from = l.from.id ?: return null
                    val to = l.to.id ?: return null
                    if (l.mode != "rail") return null
                    out += com.metranos.trainradar.nativeapp.commute.Commutes.SaveLeg(l.number, l.trip, l.route, from, l.from.name, to, l.to.name, f.clock(l.dep), f.clock(l.arr), walk.toInt())
                    walk = 0
                }
            }
        }
        return out.takeIf { it.isNotEmpty() }
    }

    /**
     * The same for one of the engine's journeys (the rail planner's; web
     * commutes.js journeyToSave): the journey at [index] of [json], with
     * the time it leaves (unix seconds). Null when there is none.
     */
    fun saveLegsRail(f: Format, json: String?, index: Int): Pair<List<com.metranos.trainradar.nativeapp.commute.Commutes.SaveLeg>, Long>? {
        if (json.isNullOrBlank() || json == "null") return null
        val a = runCatching { org.json.JSONArray(json) }.getOrNull() ?: return null
        val j = a.optJSONObject(index) ?: return null
        val out = ArrayList<com.metranos.trainradar.nativeapp.commute.Commutes.SaveLeg>()
        var walk = 0
        for (s in steps(j)) {
            if (s.optString("kind") == "walk") {
                walk += s.optInt("secs")
                continue
            }
            out += com.metranos.trainradar.nativeapp.commute.Commutes.SaveLeg(
                s.optString("number"), s.optString("trip_id"), s.optString("route"),
                s.optString("from"), s.optString("from_name"), s.optString("to"), s.optString("to_name"),
                f.clock(s.optLong("dep")), f.clock(s.optLong("arr")), walk,
            )
            walk = 0
        }
        return if (out.isEmpty()) null else out to j.optLong("dep")
    }

    private fun trainLabel(s: JSONObject) = listOf(s.optString("route"), s.optString("number")).filter { it.isNotEmpty() }.joinToString(" ")

    private fun steps(j: JSONObject): List<JSONObject> {
        val a = j.optJSONArray("steps") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }

    private fun JSONObject.int(key: String): Int? = if (has(key) && !isNull(key)) optInt(key) else null
}
