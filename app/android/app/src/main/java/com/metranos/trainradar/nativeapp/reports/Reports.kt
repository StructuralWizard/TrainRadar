package com.metranos.trainradar.nativeapp.reports

import org.json.JSONObject
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** A location fix: used for the on-phone check only, never sent or kept. */
data class ReportFix(val lat: Double, val lon: Double, val accuracy: Double)

/** What the check allows to be sent: where the user is ("train" or "station"), and rough bands only. */
data class Place(val where: String, val station: String, val band: String, val acc: String)

/** The check's answer: a [place] to send, or why not ("accuracy", "where"). */
data class PlaceCheck(val place: Place? = null, val error: String? = null)

/** A train's shown count: the kind, how many phones, the last report (unix ms). */
data class ReportCount(val kind: String, val n: Int, val last: Long)

/** The phone's reporting token and the month (YYYY-MM, UTC) it is for. */
data class MonthToken(val month: String, val token: String)

/** The body of a report, as the backend takes it (backend-reports). */
data class ReportBody(
    val country: String,
    val trip: String,
    val train: String,
    val kind: String,
    val where: String,
    val station: String,
    val band: String,
    val acc: String,
    val at: Long,
    val token: String,
)

/**
 * Travellers' reports (docs/plan-crowd-reports.md; web/js/reports.js
 * ported), the UK only. Sending is with the user's consent, after a check
 * ON THE PHONE that they are on the train or at one of its stations: the
 * location fix never leaves the phone; only the check's result and rough
 * bands are sent, with a Play Integrity token and a random token that
 * changes every month.
 */
object Reports {
    /** What can be reported: where from, and the phones needed to show it (backend-reports rules.js KINDS). */
    class Kind(val where: Set<String>, val min: Int)

    val KINDS: Map<String, Kind> = linkedMapOf(
        "delay" to Kind(setOf("train", "station"), 3),
        "cancel" to Kind(setOf("station"), 3),
        "incident" to Kind(setOf("train", "station"), 5),
    )
    val COUNTRIES = setOf("uk")

    private const val ON_TRAIN_M = 300.0 // from the train's track
    private const val NEAR_TRAIN_M = 3000.0 // from where the app places the train
    private const val AT_STATION_M = 400.0
    private const val BEFORE_S = 30 * 60 // at a station: from 30 min before the train's time…
    private const val AFTER_S = 90 * 60 // …to 90 min after

    /** "Undo" is offered this long after sending a report. */
    const val UNDO_MS = 60_000L

    private const val RAD = Math.PI / 180

    /** Metres between two points (haversine). */
    fun distM(lon1: Double, lat1: Double, lon2: Double, lat2: Double): Double {
        val a = sin((lat2 - lat1) * RAD / 2).pow(2) + cos(lat1 * RAD) * cos(lat2 * RAD) * sin((lon2 - lon1) * RAD / 2).pow(2)
        return 2 * 6_371_000 * asin(sqrt(a))
    }

    /** Metres from a point to a polyline `[lon, lat, …]` (flat-earth, fine at these distances). */
    fun lineDistM(lon: Double, lat: Double, line: DoubleArray): Double {
        val n = line.size / 2
        if (n == 0) return Double.POSITIVE_INFINITY
        if (n == 1) return distM(lon, lat, line[0], line[1])
        val kx = 111_320 * cos(lat * RAD)
        val ky = 110_540.0
        var best = Double.POSITIVE_INFINITY
        for (i in 1 until n) {
            val ax = (line[2 * i - 2] - lon) * kx
            val ay = (line[2 * i - 1] - lat) * ky
            val bx = (line[2 * i] - lon) * kx
            val by = (line[2 * i + 1] - lat) * ky
            val dx = bx - ax
            val dy = by - ay
            val len = dx * dx + dy * dy
            val t = if (len > 0) (-(ax * dx + ay * dy) / len).coerceIn(0.0, 1.0) else 0.0
            best = minOf(best, hypot(ax + t * dx, ay + t * dy))
        }
        return best
    }

    private fun band(m: Double) = if (m < 300) "300" else if (m < 1000) "1000" else "3000"

    /**
     * The on-phone check. [info]: the train as the engine shows it (lon,
     * lat, delay); [trip]: its tripJson (`line`: [[lon, lat]…], `stops`:
     * [{name, lon, lat, time}], times expected, unix seconds). What may be
     * sent, or why not: "accuracy" (the fix is too rough), "where" (neither
     * on the train nor at one of its stations around its time).
     */
    fun placeCheck(kind: String, fix: ReportFix?, info: JSONObject?, trip: JSONObject?, nowSecs: Long): PlaceCheck {
        val spec = KINDS[kind]
        if (spec == null || fix == null) return PlaceCheck(error = "where")
        if (!(fix.accuracy <= 500)) return PlaceCheck(error = "accuracy")
        val acc = if (fix.accuracy <= 20) "20" else if (fix.accuracy <= 100) "100" else "500"
        val tLon = info?.optDouble("lon") ?: Double.NaN
        val tLat = info?.optDouble("lat") ?: Double.NaN
        if ("train" in spec.where && !tLon.isNaN() && !tLat.isNaN()) {
            val near = distM(fix.lon, fix.lat, tLon, tLat)
            val line = trip?.optJSONArray("line")?.let { a ->
                DoubleArray(a.length() * 2).also { xy ->
                    for (i in 0 until a.length()) {
                        val p = a.optJSONArray(i)
                        xy[2 * i] = p?.optDouble(0) ?: Double.NaN
                        xy[2 * i + 1] = p?.optDouble(1) ?: Double.NaN
                    }
                }
            }?.takeIf { it.isNotEmpty() && it.none(Double::isNaN) }
            val track = if (line != null) lineDistM(fix.lon, fix.lat, line) else near
            if (near <= NEAR_TRAIN_M && track <= ON_TRAIN_M) return PlaceCheck(Place("train", "", band(near), acc))
        }
        if ("station" in spec.where) {
            val delay = if (info == null || info.isNull("delay")) 0 else info.optInt("delay")
            var best: Pair<String, Double>? = null
            val stops = trip?.optJSONArray("stops")
            if (stops != null) for (i in 0 until stops.length()) {
                val s = stops.optJSONObject(i) ?: continue
                val sched = s.optLong("time") - delay
                if (nowSecs < sched - BEFORE_S || nowSecs > sched + AFTER_S) continue
                val d = distM(fix.lon, fix.lat, s.optDouble("lon"), s.optDouble("lat"))
                if (d <= AT_STATION_M && d < (best?.second ?: Double.POSITIVE_INFINITY)) best = s.optString("name") to d
            }
            best?.let { return PlaceCheck(Place("station", it.first, band(it.second), acc)) }
        }
        return PlaceCheck(error = "where")
    }

    /** What the Play Integrity nonce hashes for a report (backend-reports rules.js nonceText). */
    fun nonceText(b: ReportBody): String =
        listOf("report", b.country, b.trip, b.kind, b.where, if (b.where == "station") b.station else "", b.at, b.token).joinToString("|")

    /** …and for "Not right?" on a count. */
    fun disputeNonce(country: String, trip: String, kind: String, at: Long, token: String): String =
        listOf("dispute", country, trip, kind, at, token).joinToString("|")

    private fun b64url(bytes: ByteArray) = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    /** base64url SHA-256 of [text]: the nonce. */
    fun sha256b64(text: String): String = b64url(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)))

    private val TOKEN = Regex("^[A-Za-z0-9_-]{22,64}$")

    /**
     * The phone's reporting token: random, new every calendar month (UTC).
     * [saved]: the stored one or null. The one to use and store.
     */
    fun monthlyToken(saved: MonthToken?, nowMs: Long, random: (Int) -> ByteArray): MonthToken {
        val month = Instant.ofEpochMilli(nowMs).atOffset(ZoneOffset.UTC).let { "%04d-%02d".format(it.year, it.monthValue) }
        if (saved != null && saved.month == month && TOKEN.matches(saved.token)) return saved
        return MonthToken(month, b64url(random(24)))
    }

    /** The stored token as the web writes it (`{"month":"2026-12","token":"…"}`), or null. */
    fun parseToken(json: String?): MonthToken? {
        val o = runCatching { JSONObject(json ?: return null) }.getOrNull() ?: return null
        val month = o.optString("month")
        val token = o.optString("token")
        return if (month.isNotEmpty() && TOKEN.matches(token)) MonthToken(month, token) else null
    }

    fun tokenJson(t: MonthToken): String = JSONObject().put("month", t.month).put("token", t.token).toString()

    /** The report as the backend's JSON, with its Play Integrity token. */
    fun bodyJson(b: ReportBody, integrity: String): String = JSONObject()
        .put("country", b.country).put("trip", b.trip).put("train", b.train).put("kind", b.kind).put("where", b.where).put("station", b.station)
        .put("band", b.band).put("acc", b.acc).put("at", b.at).put("token", b.token).put("integrity", integrity).toString()

    /** A train's shown counts from reports.json, biggest worry first. */
    fun trainReports(doc: JSONObject?, tripId: String): List<ReportCount> {
        val t = doc?.optJSONObject("trips")?.optJSONObject(tripId) ?: return emptyList()
        return listOf("incident", "cancel", "delay").mapNotNull { k ->
            val r = t.optJSONObject(k) ?: return@mapNotNull null
            val n = r.optInt("n")
            if (n >= KINDS.getValue(k).min) ReportCount(k, n, r.optLong("last")) else null
        }
    }

    /**
     * Whether the operator's own data, updated after the last traveller
     * report, now says otherwise: a reported delay but the train is on time
     * (2 minutes or less), or "hasn't come" but it is running. Accidents
     * and incidents never resolve this way.
     */
    fun resolved(r: ReportCount, info: JSONObject?): Boolean {
        if (info == null || info.optBoolean("timetable_only") || info.isNull("official_at") || !info.has("official_at")) return false
        if (info.optLong("official_at") * 1000 <= r.last) return false
        return when (r.kind) {
            "delay" -> !info.isNull("delay") && Math.round(info.optInt("delay") / 60.0) <= 2
            "cancel" -> !info.optBoolean("canceled")
            else -> false
        }
    }

    /** Fewer shown counts than this in 30 days: too few to say how reliable. */
    const val TRUST_MIN = 20

    /** The trust line's numbers for a kind from reports-stats.json: (confirmed %, minutes earlier or null), or null. */
    fun trustFor(stats: JSONObject?, kind: String): Pair<Int, Int?>? {
        val k = stats?.optJSONObject("kinds")?.optJSONObject(kind) ?: return null
        if (k.optInt("shown") < TRUST_MIN || k.isNull("confirmed") || !k.has("confirmed")) return null
        val earlier = if (k.optInt("earlier") >= 25 && k.optInt("earlierMin") > 0) k.optInt("earlierMin") else null
        return k.optInt("confirmed") to earlier
    }
}
