package com.metranos.trainradar.nativeapp.sheets

import com.metranos.trainradar.nativeapp.search.Places
import com.metranos.trainradar.nativeapp.search.Station
import com.metranos.trainradar.nativeapp.text.Format
import com.metranos.trainradar.nativeapp.text.Format.Companion.roundHalfUp
import com.metranos.trainradar.nativeapp.text.WebTexts
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import kotlin.math.abs

/** A delay as a pill: its text and colour band (0 on time, 1 5–14 min, 2 15+ or cancelled, 3 none). */
data class Pill(val text: String, val cls: Int)

/** A trip's stop (tripJson): name, place, expected time (unix seconds). */
data class TripStop(val name: String, val lat: Double, val lon: Double, val time: Long)

/** A stop still ahead: timetable and expected times. */
data class Upcoming(val name: String, val sched: Long, val expected: Long, val lat: Double, val lon: Double)

enum class StopKind { PASSED, NOW, NEXT, LATER }

/** A row of the stop timeline; [late] minutes for the stops ahead (null: none shown). */
data class StopRow(val kind: StopKind, val time: String, val name: String, val late: Int?, val lat: Double = Double.NaN, val lon: Double = Double.NaN)

/** The train ahead or behind: what it is, how far, and its engine index to open it. */
data class Gap(val label: String, val text: String, val index: Int?)

/** A row of "More details": label and value. */
data class InfoRow(val label: String, val value: String)

/** Something to share: a title, a sentence and a link to the site. */
data class Share(val title: String, val text: String, val url: String?)

/** The train sheet (web/js/sheetui.js trainSheet), from the engine's JSON. */
data class TrainSheet(
    val index: Int,
    val tripId: String,
    val number: String,
    val route: String,
    val routeColor: String?,
    val title: String,
    val destination: String,
    val pill: Pill,
    val meta: String,
    val alerts: List<String>,
    val stopsTitle: String?,
    val stops: List<StopRow>,
    val noStops: Boolean,
    /** "Show all (n)", or null when every stop is shown. */
    val showAll: String?,
    val gaps: List<Gap>,
    val details: List<InfoRow>,
    /** Who publishes the position, delay and timetable (ui.js sourceNote), and their live page. */
    val sources: String?,
    val sourceLink: Pair<String, String>?,
    val share: Share,
    /** "Watch from the cab": a video of the stretch the train is on, or null. */
    val video: com.metranos.trainradar.nativeapp.cab.CabVideo? = null,
    /** The history API's key of its line and its kind of service (Spain), or null. */
    val historyLine: String? = null,
    val historyProduct: String? = null,
)

/** A row of a station's board: departures (or trains ending here), or trains on their way. */
data class BoardRow(
    val time: String,
    val route: String,
    val routeColor: String?,
    val dest: String,
    val sub: String,
    val pill: Pill,
    val canceled: Boolean,
    /** To open the train: its trip and number (departures) or its engine index (on their way). */
    val tripId: String,
    val number: String,
    val index: Int? = null,
)

/** The station sheet (web/js/sheetui.js stationSheet). */
data class StationSheet(
    val id: String,
    val name: String,
    val lat: Double,
    val lon: Double,
    val routes: List<Pair<String, String?>>,
    val meta: String,
    val departures: List<BoardRow>,
    val arriving: List<BoardRow>,
    val share: Share,
    /** Cab-ride videos that pass the station, best first. */
    val videos: List<com.metranos.trainradar.nativeapp.cab.CabVideo> = emptyList(),
)

/** The engine's JSON as the native sheets show it. */
object Sheets {
    /** Spain's long-distance timetables (web/js/board.js LONG_DISTANCE). */
    val LONG_DISTANCE = setOf("ld", "ouigo")

    /** The first [first] rows, then up to [extra] later long-distance ones (board.js keepLongDistance). */
    fun keepLongDistance(rows: List<JSONObject>, first: Int, extra: Int = 12): List<JSONObject> =
        rows.take(first) + rows.drop(first).filter { it.optString("region") in LONG_DISTANCE }.take(extra)

    fun trainTitle(o: JSONObject): String {
        val route = o.str("route") ?: o.str("line")
        return if (route != null) "$route ${o.optString("number")}".trim() else o.str("number") ?: o.optString("trip_id")
    }

    /** The trip's stops (tripJson's `stops`). */
    fun tripStops(tripJson: String?): List<TripStop> {
        if (tripJson.isNullOrBlank() || tripJson == "null") return emptyList()
        val a = JSONObject(tripJson).optJSONArray("stops") ?: return emptyList()
        return (0 until a.length()).map {
            val s = a.getJSONObject(it)
            TripStop(s.optString("name"), s.optDouble("lat"), s.optDouble("lon"), s.optLong("time"))
        }
    }

    /**
     * The stops still ahead of a train (sheetui.js upcomingStops): from its
     * next stop by name (closest in time if a name repeats), else the first
     * not yet reached; each with its timetable time.
     */
    fun upcomingStops(stops: List<TripStop>, nextStop: String?, delaySecs: Int?, nowSecs: Long): List<Upcoming> {
        if (stops.isEmpty()) return emptyList()
        val d = delaySecs ?: 0
        var from = -1
        for (i in stops.indices) {
            if (stops[i].name != nextStop) continue
            if (from < 0 || abs(stops[i].time - nowSecs) < abs(stops[from].time - nowSecs)) from = i
        }
        if (from < 0) from = stops.indexOfFirst { it.time >= nowSecs - 30 }
        if (from < 0) return emptyList()
        return stops.drop(from).map { Upcoming(it.name, it.time - d, it.time, it.lat, it.lon) }
    }

    fun pill(f: Format, delay: Int?, canceled: Boolean): Pill {
        val tx = f.tx
        if (canceled) return Pill(tx.t("canceled"), 2)
        if (delay == null) return Pill("—", 3)
        val m = (delay / 60.0).roundHalfUp()
        return if (m <= 0) Pill(tx.t("onTime"), 0) else Pill("+${f.count(m)}", Format.delayClass(delay))
    }

    /**
     * The train sheet from the engine's `trainJson` and `tripJson`.
     * [network] names its network ([Sheets.network]); [all]: every stop, not the
     * last passed and the next five; [lineColor] a route's colour.
     */
    fun train(
        f: Format,
        trainJson: String,
        tripJson: String?,
        nowMs: Long,
        network: String?,
        site: String?,
        all: Boolean = false,
        lineColor: (String) -> String? = { null },
    ): TrainSheet? {
        if (trainJson.isBlank() || trainJson == "null") return null
        val tx = f.tx
        val info = JSONObject(trainJson)
        val now = nowMs / 1000
        val delay = info.int("delay")
        val canceled = info.optBoolean("canceled")
        val route = info.str("route") ?: info.str("line") ?: ""
        val origin = info.str("origin")
        val stopsAll = tripStops(tripJson)
        val timetableOnly = info.optBoolean("timetable_only")

        // Sub-line: where it runs, the platform, how fresh the position is.
        val sub = ArrayList<String>()
        if (info.optString("feed") == "vp_cer" && network != null) sub += network
        else if (origin != null && stopsAll.size > 1) {
            sub += "$origin ${f.clock(stopsAll.first().time)}"
            sub += "${info.str("destination") ?: stopsAll.last().name} ${f.clock(stopsAll.last().time)}"
        }
        info.str("platform")?.let { sub += tx.t("platform", "p" to it) }
        val position = info.optString("position")
        val fixAge = info.optDouble("fix_age", 0.0)
        if (position == "scheduled" && !timetableOnly) sub += tx.t("ukPosition")
        else if (!timetableOnly) {
            val age = f.ago(fixAge)
            sub += if (position == "gps" || fixAge < 60) tx.t("gpsAgo", "age" to age) else tx.t("estimatedPos", "age" to age)
        }
        info.str("accessible")?.let { sub += tx.t(if (it == "yes") "accessibleYes" else "accessibleNo").removePrefix("♿").trim() }

        // Alerts (ui.js trainAlerts): cancelled, by timetable, stopped.
        val alerts = ArrayList<String>()
        if (canceled) alerts += tx.t("canceled")
        val op = info.optString("operator")
        if (timetableOnly && info.optString("trip_id").startsWith("est-")) alerts += tx.t("estimatedPosition")
        else if (timetableOnly) alerts += tx.t(if (op == "NI Railways") "timetableOnlyNi" else if (op == "TfL") "timetableOnlyTfl" else "timetableOnly", "op" to op)
        info.optJSONObject("stopped")?.let { st ->
            val vars = arrayOf("a" to st.optString("after"), "b" to st.optString("before"), "t" to f.duration((now - st.optLong("since")).toDouble()))
            alerts += tx.t(if (st.optBoolean("confirmed")) "stoppedConfirmed" else "stoppedLikely", *vars)
        }
        val incidents = info.optInt("incidents", 0)
        if (incidents > 0) alerts += if (incidents == 1) tx.t("trainIncident") else tx.t("trainIncidents", "n" to incidents)

        // The stop timeline: the last stop passed, "Now: between X and Y", the next and the ones after.
        val up = upcomingStops(stopsAll, info.str("next_stop"), delay, now)
        val nextIdx = if (up.isNotEmpty()) stopsAll.size - up.size else -1
        val passed = if (nextIdx > 0) stopsAll.take(nextIdx).map { Upcoming(it.name, it.time - (delay ?: 0), it.time, it.lat, it.lon) } else emptyList()
        val before = if (all) passed else passed.takeLast(1)
        val after = if (all) up else up.take(5)
        val showLate = !timetableOnly && delay != null
        fun late(s: Upcoming) = ((s.expected - s.sched) / 60.0).roundHalfUp().toInt()
        val rows = ArrayList<StopRow>()
        for (s in before) rows += StopRow(StopKind.PASSED, f.clock(s.sched), s.name, null, s.lat, s.lon)
        if (passed.isNotEmpty() && up.isNotEmpty()) {
            val speed = info.int("speed_kmh")
            val measured = info.optBoolean("speed_measured")
            val text = listOfNotNull(
                tx.t("nowBetween", "a" to passed.last().name, "b" to up.first().name),
                if (speed != null && (measured || speed > 0)) "$speed km/h" else null,
            ).joinToString(" · ")
            rows += StopRow(StopKind.NOW, "", text, null)
        }
        after.forEachIndexed { i, s -> rows += StopRow(if (i == 0) StopKind.NEXT else StopKind.LATER, f.clock(s.expected), s.name, if (showLate) late(s) else null, s.lat, s.lon) }

        // The trains ahead and behind.
        val gaps = listOf("ahead" to "ahead", "behind" to "behind").mapNotNull { (k, label) ->
            val g = info.optJSONObject(k) ?: return@mapNotNull null
            if (origin == null) return@mapNotNull null
            val text = listOfNotNull(g.str("title"), (if (g.optBoolean("estimated")) "≈ " else "") + f.duration(g.optDouble("time_secs", 0.0))).joinToString(" · ")
            Gap(tx.t(label), text, g.int("i"))
        }

        // More details (ui.js trainRows, without what the sheet shows above).
        val details = ArrayList<InfoRow>()
        if (origin == null) details += InfoRow("", tx.t("unmatched"))
        val placed = isPlaced(info)
        val delaySource = info.optString("delay_source")
        if (delay != null || info.has("delay")) {
            val src = when {
                delaySource.isEmpty() -> ""
                placed || (op != "Renfe" && delaySource == "renfe") -> " (${tx.t("sourceBy", "by" to publisher(op))})"
                delaySource == "renfe" -> " (${tx.t("sourceRenfe")})"
                else -> " (${tx.t("sourceEstimated")})"
            }
            details += InfoRow(tx.t("delay"), f.delay(delay) + src)
        }
        val speed = info.int("speed_kmh")
        if (speed != null && (info.optBoolean("speed_measured") || speed > 0)) {
            details += InfoRow(tx.t("speed"), tx.t(if (info.optBoolean("speed_measured")) "speedMeasured" else "speedScheduled", "v" to speed))
        }
        val tracks = info.optInt("tracks", 0)
        val electrified = info.optInt("electrified", 0)
        val gauge = info.optInt("gauge_mm", 0)
        val maxKmh = info.optInt("max_kmh", 0)
        if (tracks > 0 || electrified > 0 || gauge > 0 || maxKmh > 0) {
            val parts = ArrayList<String>()
            if (tracks > 0) parts += tx.t(if (tracks == 1) "trackSingle" else if (tracks == 2) "trackDouble" else "trackMany", "n" to tracks)
            if (electrified > 0) parts += tx.t(if (electrified == 2) "electrified" else "notElectrified")
            gaugeKey(gauge)?.let { parts += tx.t(it) }
            if (maxKmh > 0) parts += tx.t("maxSpeed", "v" to maxKmh)
            val src = tx.t(if (tracks > 0 || electrified > 0) "trackSourceIgn" else "trackSource")
            details += InfoRow(tx.t("track"), "${parts.joinToString(" · ")} $src")
        }
        val (sources, sourceLink) = if (timetableOnly) null to null else sourceNote(f, info)

        val title = trainTitle(info)
        val number = info.optString("number")
        return TrainSheet(
            index = info.optInt("index", -1),
            tripId = info.optString("trip_id"),
            number = number,
            route = route,
            routeColor = if (route.isEmpty()) null else cleanColor(lineColor(route)),
            title = number.ifEmpty { title },
            destination = info.str("destination") ?: "",
            pill = pill(f, delay, canceled),
            meta = sub.joinToString(" · "),
            alerts = alerts,
            stopsTitle = if (origin != null) tx.t(if (before.isNotEmpty()) "journeyStops" else "nextStops") else null,
            stops = rows,
            noStops = origin != null && up.isEmpty(),
            showAll = if (origin != null && !all && (up.size > 5 || passed.size > 1)) tx.t("allStops", "n" to stopsAll.size) else null,
            gaps = gaps,
            details = details.filter { it.value.isNotEmpty() },
            sources = sources,
            sourceLink = sourceLink,
            share = Share(title, tx.t("shareTrain", "train" to title), site?.let { if (number.isEmpty()) it else "$it?train=${enc(number)}" }),
            historyLine = if (timetableOnly) null else info.str("history_line"),
            historyProduct = info.str("history_product"),
        )
    }

    /** ui.js gaugeName: the gauge's text key, or null. */
    fun gaugeKey(mm: Int): String? = when (mm) {
        1668 -> "gaugeIberian"
        1435 -> "gaugeStandard"
        1000 -> "gaugeMetric"
        1 -> "gaugeDual"
        else -> null
    }

    /** Who publishes a placed train's delay and timetable (ui.js PLACED_SOURCES). */
    data class Placed(val by: String, val delay: String, val timetable: String, val link: Pair<String, String>?)

    val PLACED_SOURCES = mapOf(
        "National Rail" to Placed("Network Rail", "srcUkDelay", "srcUkTimetable", "linkNationalRail" to "https://www.nationalrail.co.uk/"),
        "Iarnród Éireann" to Placed("NTA", "srcIeDelay", "srcIeTimetable", null),
        "SNCF" to Placed("SNCF", "srcFrDelay", "srcFrTimetable", null),
        "NS" to Placed("NDOV", "srcNlDelay", "srcNlTimetable", null),
        "VR" to Placed("Fintraffic", "srcFiDelay", "srcFiTimetable", null),
        "Entur" to Placed("Entur", "srcNoDelay", "srcNoTimetable", null),
        "SBB" to Placed("opentransportdata.swiss", "srcChDelay", "srcChTimetable", null),
        "Trafiklab" to Placed("Trafiklab", "srcSeDelay", "srcSeTimetable", null),
        "PKP PLK" to Placed("PKP PLK", "srcPlDelay", "srcPlTimetable", null),
        "ČD" to Placed("PID", "srcCzDelay", "srcCzTimetable", null),
        "DSB" to Placed("Rejseplanen", "srcDkDelay", "srcDkTimetable", null),
        "DB" to Placed("DB", "srcDeDelay", "srcDeTimetable", null),
    )

    private fun isPlaced(info: JSONObject) = info.optString("feed") == "timetable" && !info.optBoolean("timetable_only")

    /** Operators whose name on the sheet isn't their code in the data. */
    private val OPERATOR_NAMES = mapOf("TfNSW" to "Transport for NSW", "AT" to "Auckland Transport")

    /** Who publishes [op]'s trains and delays: never another operator's name (it was Renfe's or Network Rail's for those not listed). */
    private fun publisher(op: String) = PLACED_SOURCES[op]?.by ?: OPERATOR_NAMES[op] ?: op

    private fun delayBy(tx: WebTexts, op: String) = "${tx.t("delay")}: ${tx.t("sourceBy", "by" to publisher(op))}."

    /** ui.js sourceNote: the sources' sentence and the operator's live page (label, address). */
    fun sourceNote(f: Format, info: JSONObject): Pair<String, Pair<String, String>?> {
        val tx = f.tx
        val op = info.optString("operator")
        val delaySource = info.optString("delay_source")
        if (isPlaced(info)) {
            val src = PLACED_SOURCES[op]
            val parts = arrayListOf(tx.t(if (src?.by == "Network Rail") "srcUkPos" else "srcPlacedPos"))
            if (src == null) {
                if (delaySource.isNotEmpty()) parts += delayBy(tx, op)
                return parts.joinToString(" ") to null
            }
            if (delaySource.isNotEmpty()) parts += tx.t(src.delay)
            parts += tx.t(src.timetable)
            return parts.joinToString(" ") to src.link?.let { (k, url) -> "${tx.t(k)} ↗" to url }
        }
        val gps = if (op != "Renfe") PLACED_SOURCES[op] else null
        if (gps != null) {
            val parts = arrayListOf(tx.t("srcGpsPos", "by" to gps.by))
            if (delaySource.isNotEmpty()) parts += tx.t(gps.delay)
            parts += tx.t(gps.timetable)
            return parts.joinToString(" ") to null
        }
        // Any other operator (Toei, Transport for NSW…): its GPS, its delay or ours.
        if (op.isNotEmpty() && op != "Renfe") {
            val parts = arrayListOf(tx.t("srcGpsPos", "by" to publisher(op)))
            if (delaySource == "renfe") parts += delayBy(tx, op) else if (delaySource.isNotEmpty()) parts += tx.t("srcDelayEstimated")
            return parts.joinToString(" ") to null
        }
        val cer = info.optString("feed") == "vp_cer"
        val parts = arrayListOf(tx.t(if (cer) "srcPosCer" else "srcPosLd"))
        if (delaySource == "renfe") parts += tx.t("srcDelayRenfe") else if (delaySource.isNotEmpty()) parts += tx.t("srcDelayEstimated")
        if (info.str("origin") != null) parts += tx.t("srcTimetable")
        val site = if (cer) "https://tiempo-real.renfe.com/" else "https://tiempo-real.largorecorrido.renfe.com/"
        return parts.joinToString(" ") to ("${tx.t(if (cer) "linkRenfe" else "linkRenfeLd")} ↗" to site)
    }

    /** "Train 2C65", or nothing for a train whose data has no number (Lisbon's metro, most of Sweden). */
    fun trainNo(tx: WebTexts, number: String): String = if (number.isEmpty()) "" else tx.t("trainNo", "n" to number)

    /** A commuter network's name: "Cercanías Madrid" in Spain; elsewhere the region's own name, "Great Britain". */
    fun network(tx: WebTexts, country: String, region: String): String = if (country == "es") tx.t("cercanias", "region" to region) else region

    /**
     * The station sheet from the engine's `stationBoardJson` (the next 3
     * hours, the first 12 and the long-distance ones after) and
     * `approachingJson` (the next 90 minutes, 10 and the long-distance ones).
     */
    fun station(
        f: Format,
        id: String,
        name: String,
        lat: Double,
        lon: Double,
        boardJson: String,
        approachingJson: String,
        nowMs: Long,
        network: String?,
        awayM: Double?,
        site: String?,
        lineColor: (String) -> String? = { null },
    ): StationSheet {
        val tx = f.tx
        val board = keepLongDistance(objects(boardJson), 12)
        val approaching = keepLongDistance(objects(approachingJson), 10)
        val departures = board.map { r ->
            val delay = r.int("delay")
            val canceled = r.optBoolean("canceled")
            val terminates = r.optBoolean("terminates")
            val late = delay != null && abs(delay) >= 60
            val small = listOf(trainNo(tx, r.optString("number"))).filterTo(ArrayList()) { it.isNotEmpty() }
            if (late && !canceled) small += tx.t(if (terminates) "arrivesAt" else "leavesAt", "time" to f.clock(r.optLong("expected")))
            val route = r.optString("route")
            BoardRow(
                time = f.clock(r.optLong("sched")),
                route = route,
                routeColor = cleanColor(lineColor(route)),
                dest = if (terminates) tx.t("fromOrigin", "origin" to r.optString("other_end")) else r.optString("other_end"),
                sub = small.joinToString(" · "),
                pill = if (canceled) Pill(tx.t("canceled"), 2) else Pill(f.delayShort(delay), Format.delayClass(delay)),
                canceled = canceled,
                tripId = r.optString("trip_id"),
                number = r.optString("number"),
            )
        }
        val arriving = approaching.map { a ->
            val delay = a.int("delay")
            val route = a.str("route") ?: a.str("line") ?: ""
            BoardRow(
                time = f.clock(a.optLong("eta")),
                route = route,
                routeColor = cleanColor(lineColor(route)),
                dest = a.str("destination") ?: trainTitle(a),
                sub = listOf(trainNo(tx, a.optString("number")), f.minutesUntil(a.optLong("eta"), nowMs), f.distance(a.optDouble("distance_m", 0.0))).filter { it.isNotEmpty() }.joinToString(" · "),
                pill = Pill(f.delayShort(delay), Format.delayClass(delay)),
                canceled = false,
                tripId = a.optString("trip_id"),
                number = a.optString("number"),
                index = a.int("index"),
            )
        }
        val routes = board.map { it.optString("route") }.filter { it.isNotEmpty() }.distinct().take(6).map { it to cleanColor(lineColor(it)) }
        val meta = listOfNotNull(network, awayM?.let { tx.t("awayDistance", "d" to f.distance(it)) }).joinToString(" · ")
        return StationSheet(
            id, name, lat, lon, routes, meta, departures, arriving,
            Share(name, tx.t("shareStation", "station" to name), site?.let { "$it?station=${enc(id)}" }),
        )
    }

    /**
     * The station of a stop in a trip (main.js stationForStop): the same
     * name within 1.5 km (a stop's place can sit off the station's), else
     * the nearest within 600 m.
     */
    fun stationForStop(name: String, lat: Double, lon: Double, stations: Collection<Station>): Station? {
        if (lat.isNaN() || lon.isNaN()) return null
        val near = stations.map { it to Places.km(lat, lon, it.lat, it.lon) * 1000 }.sortedBy { it.second }
        return near.firstOrNull { it.second <= 1500 && it.first.name == name }?.first ?: near.firstOrNull { it.second <= 600 }?.first
    }

    /** A GTFS route colour, only if it is one ("#rrggbb"), else null (sheetui.js cleanColor). */
    fun cleanColor(c: String?): String? {
        val m = Regex("^#?([0-9a-fA-F]{6})$").matchEntire(c?.trim() ?: return null) ?: return null
        return "#" + m.groupValues[1].lowercase()
    }

    /** Dark or white text on a colour, by its luminance (sheetui.js textOn). */
    fun textOn(hex: String): String {
        val n = hex.removePrefix("#").toInt(16)
        fun lin(v: Int): Double {
            val c = v / 255.0
            return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
        }
        val lum = 0.2126 * lin(n shr 16) + 0.7152 * lin((n shr 8) and 255) + 0.0722 * lin(n and 255)
        return if (lum > 0.32) "#111827" else "#ffffff"
    }

    /** Route colours by name from the engine's linesGeoJson (the first colour each). */
    fun lineColors(linesGeojson: String): Map<String, String> {
        if (linesGeojson.isBlank()) return emptyMap()
        val fs = JSONObject(linesGeojson).optJSONArray("features") ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (i in 0 until fs.length()) {
            val p = fs.getJSONObject(i).optJSONObject("properties") ?: continue
            val c = cleanColor(p.optString("color")) ?: continue
            out.putIfAbsent(p.optString("line"), c)
        }
        return out
    }

    private fun objects(json: String): List<JSONObject> {
        if (json.isBlank() || json == "null") return emptyList()
        val a = JSONArray(json)
        return (0 until a.length()).map { a.getJSONObject(it) }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun JSONObject.str(k: String): String? = if (has(k) && !isNull(k)) optString(k).takeIf { it.isNotEmpty() } else null

    private fun JSONObject.int(k: String): Int? = if (has(k) && !isNull(k)) optDouble(k).takeIf { !it.isNaN() }?.roundHalfUp()?.toInt() else null
}
