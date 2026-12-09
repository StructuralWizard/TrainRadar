package com.metranos.trainradar.nativeapp.live

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** A Renfe vehicle label split up: `"C1-23537-PLATF.(3)"` → C1, 23537, 3. */
data class RenfeLabel(val line: String, val number: String, val platform: String?)

/** Delay classes as the engine and the map have them (crates/proto Delay::class). */
object DelayClass {
    const val ON_TIME = 0
    const val MINOR = 1
    const val MAJOR = 2
    const val UNKNOWN = 3

    /** Under 5 minutes on time, under 15 minor, else major; no delay: unknown. */
    fun of(delaySecs: Int?): Int = when {
        delaySecs == null -> UNKNOWN
        delaySecs < 5 * 60 -> ON_TIME
        delaySecs < 15 * 60 -> MINOR
        else -> MAJOR
    }
}

/** One train on the native map: a GPS fix and, when known, its delay. */
data class LiveTrain(
    /** Unique on the map: the feed and the trip (or number). */
    val key: String,
    val number: String,
    /** Cercanías line (C1, R2…); empty for AV/LD/MD. */
    val line: String,
    val platform: String?,
    val lat: Double,
    val lon: Double,
    val bearing: Float?,
    val delaySecs: Int?,
    val cancelled: Boolean,
    val commuter: Boolean,
) {
    /** Cancelled trains still on the feed count as late (red). */
    val delayClass: Int get() = if (cancelled) DelayClass.MAJOR else DelayClass.of(delaySecs)
}

/**
 * Spain's live trains from Renfe's feeds alone (docs/plan-native-android.md,
 * step N0): each vehicle's GPS fix, joined by trip id with its trip update's
 * delay. The engine does more (track, timetables, moving between fixes);
 * this is what the feeds give before it is reached natively (step N1).
 */
object LiveTrains {
    /** Same train number within this distance in one feed: a duplicate. */
    const val DUPLICATE_METRES = 500.0

    /** Port of crates/engine/src/renfe.rs `parse_label`. */
    fun parseLabel(label: String): RenfeLabel {
        val parts = label.split('-')
        val first = parts[0].trim()
        val rest = parts.drop(1)
        if (rest.isEmpty()) return RenfeLabel("", first, null)
        val platform = rest.firstOrNull { it.startsWith("PLATF") }?.let { p ->
            val open = p.indexOf('(')
            val close = if (open < 0) -1 else p.indexOf(')', open + 1)
            if (close < 0) null else p.substring(open + 1, close).trim().ifEmpty { null }
        }
        return RenfeLabel(first, rest[0].trim(), platform)
    }

    /**
     * The trains of one pair of feeds (vehicle positions and trip updates).
     * Positions near (0, 0) are left out, as the engine does; the number
     * comes from the label, else the vehicle id; a number seen twice within
     * [DUPLICATE_METRES] is kept once (AV/LD/MD sends some trains twice).
     */
    fun join(vehicles: List<VehicleFix>, updates: List<TripDelay>, commuter: Boolean): List<LiveTrain> {
        val byTrip = HashMap<String, TripDelay>(updates.size * 2)
        for (u in updates) byTrip[u.tripId] = u
        val out = ArrayList<LiveTrain>(vehicles.size)
        for (v in vehicles) {
            if (!(kotlin.math.abs(v.lat) > 1.0 && kotlin.math.abs(v.lon) > 0.0)) continue
            val label = parseLabel(v.label)
            val number = label.number.ifEmpty { v.vehicleId }
            if (number.isEmpty()) continue
            if (out.any { it.number == number && metres(it.lat, it.lon, v.lat, v.lon) < DUPLICATE_METRES }) continue
            val u = if (v.tripId.isEmpty()) null else byTrip[v.tripId]
            out.add(
                LiveTrain(
                    key = (if (commuter) "cer:" else "ld:") + v.tripId.ifEmpty { number },
                    number = number,
                    line = label.line,
                    platform = label.platform,
                    lat = v.lat,
                    lon = v.lon,
                    bearing = v.bearing?.takeIf { !it.isNaN() },
                    delaySecs = u?.delaySecs,
                    cancelled = u?.cancelled == true,
                    commuter = commuter,
                ),
            )
        }
        return out
    }

    /** Great-circle distance in metres. */
    fun metres(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dp = p2 - p1
        val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2).pow(2) + cos(p1) * cos(p2) * sin(dl / 2).pow(2)
        return 2 * r * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }

    /** How many trains are in each delay class (on time, minor, major, unknown). */
    fun counts(trains: List<LiveTrain>): IntArray {
        val c = IntArray(4)
        for (t in trains) c[t.delayClass]++
        return c
    }
}
