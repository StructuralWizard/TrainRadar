package com.metranos.trainradar.nativeapp.live

import com.metranos.trainradar.nativeapp.live.ProtoReader.Companion.WIRE_BYTES
import com.metranos.trainradar.nativeapp.live.ProtoReader.Companion.WIRE_FIXED32
import com.metranos.trainradar.nativeapp.live.ProtoReader.Companion.WIRE_VARINT

/** One vehicle of a GTFS-RT VehiclePositions feed. */
data class VehicleFix(
    val tripId: String,
    val vehicleId: String,
    val label: String,
    val lat: Double,
    val lon: Double,
    /** Degrees clockwise from north, when the feed gives one. */
    val bearing: Float?,
    /** Unix seconds of the fix (Renfe's Cercanías give it, AV/LD/MD don't). */
    val timestamp: Long?,
)

/** One trip of a GTFS-RT TripUpdates feed: its delay, as the engine reads it. */
data class TripDelay(val tripId: String, val delaySecs: Int?, val cancelled: Boolean)

/**
 * The GTFS-RT fields the native map reads (gtfs-realtime.proto, as
 * crates/engine/src/gtfs_rt.rs and renfe.rs read them):
 *
 * - FeedMessage: entity = 2.
 * - FeedEntity: is_deleted = 2, trip_update = 3, vehicle = 4.
 * - VehiclePosition: trip = 1, position = 2, timestamp = 5, vehicle = 8.
 * - Position: latitude = 1, longitude = 2, bearing = 3 (floats).
 * - TripDescriptor: trip_id = 1, schedule_relationship = 4 (3 = CANCELED).
 * - VehicleDescriptor: id = 1, label = 2.
 * - TripUpdate: trip = 1, stop_time_update = 2, delay = 5.
 * - StopTimeUpdate: arrival = 2, departure = 3; StopTimeEvent: delay = 1.
 */
object GtfsRt {
    private const val TRIP_CANCELED = 3L

    /** The vehicles with a position, deleted entities left out. */
    fun vehicles(bytes: ByteArray): List<VehicleFix> {
        val out = ArrayList<VehicleFix>()
        entities(bytes) { deleted, field, r ->
            if (field == 4 && !deleted) vehicle(r)?.let(out::add)
        }
        return out
    }

    /** Each trip's delay: the trip's own, else the last stop that has one. */
    fun tripUpdates(bytes: ByteArray): List<TripDelay> {
        val out = ArrayList<TripDelay>()
        entities(bytes) { deleted, field, r ->
            if (field == 3 && !deleted) tripUpdate(r)?.let(out::add)
        }
        return out
    }

    /**
     * Each entity's trip_update (3) or vehicle (4) as a reader. is_deleted may
     * come after the payload, so the payload is kept until the entity ends.
     */
    private inline fun entities(bytes: ByteArray, each: (deleted: Boolean, field: Int, r: ProtoReader) -> Unit) {
        ProtoReader(bytes).fields { field, wire, r ->
            if (field == 2 && wire == WIRE_BYTES) {
                var deleted = false
                var payloadField = 0
                var payload: ProtoReader? = null
                r.message().fields { f, w, e ->
                    when {
                        f == 2 && w == WIRE_VARINT -> { deleted = e.varint() != 0L; true }
                        (f == 3 || f == 4) && w == WIRE_BYTES -> { payloadField = f; payload = e.message(); true }
                        else -> false
                    }
                }
                payload?.let { each(deleted, payloadField, it) }
                true
            } else {
                false
            }
        }
    }

    private class Trip(var id: String? = null, var cancelled: Boolean = false)

    private fun trip(r: ProtoReader): Trip {
        val t = Trip()
        r.fields { f, w, e ->
            when {
                f == 1 && w == WIRE_BYTES -> { t.id = e.string(); true }
                f == 4 && w == WIRE_VARINT -> { t.cancelled = e.varint() == TRIP_CANCELED; true }
                else -> false
            }
        }
        return t
    }

    private fun vehicle(r: ProtoReader): VehicleFix? {
        var tripId = ""
        var id = ""
        var label = ""
        var lat: Float? = null
        var lon: Float? = null
        var bearing: Float? = null
        var timestamp: Long? = null
        r.fields { f, w, e ->
            when {
                f == 1 && w == WIRE_BYTES -> { tripId = trip(e.message()).id.orEmpty(); true }
                f == 2 && w == WIRE_BYTES -> {
                    e.message().fields { pf, pw, p ->
                        if (pw != WIRE_FIXED32) return@fields false
                        val v = Float.fromBits(p.fixed32())
                        when (pf) {
                            1 -> lat = v
                            2 -> lon = v
                            3 -> bearing = v
                        }
                        true
                    }
                    true
                }
                f == 5 && w == WIRE_VARINT -> { timestamp = e.varint(); true }
                f == 8 && w == WIRE_BYTES -> {
                    e.message().fields { df, dw, d ->
                        when {
                            df == 1 && dw == WIRE_BYTES -> { id = d.string(); true }
                            df == 2 && dw == WIRE_BYTES -> { label = d.string(); true }
                            else -> false
                        }
                    }
                    true
                }
                else -> false
            }
        }
        val la = lat ?: return null
        val lo = lon ?: return null
        return VehicleFix(tripId, id, label, la.toDouble(), lo.toDouble(), bearing, timestamp)
    }

    private fun tripUpdate(r: ProtoReader): TripDelay? {
        var trip: Trip? = null
        var delay: Int? = null
        // Each stop's delay (arrival if the stop has one, else departure),
        // in order; null where that event has none.
        val stops = ArrayList<Int?>()
        r.fields { f, w, e ->
            when {
                f == 1 && w == WIRE_BYTES -> { trip = trip(e.message()); true }
                f == 2 && w == WIRE_BYTES -> { stops.add(stopDelay(e.message())); true }
                f == 5 && w == WIRE_VARINT -> { delay = e.varint().toInt(); true }
                else -> false
            }
        }
        val id = trip?.id ?: return null
        return TripDelay(id, delay ?: stops.lastOrNull { it != null }, trip?.cancelled == true)
    }

    private fun stopDelay(r: ProtoReader): Int? {
        var arrival: ProtoReader? = null
        var departure: ProtoReader? = null
        r.fields { f, w, e ->
            when {
                f == 2 && w == WIRE_BYTES -> { arrival = e.message(); true }
                f == 3 && w == WIRE_BYTES -> { departure = e.message(); true }
                else -> false
            }
        }
        val ev = arrival ?: departure ?: return null
        var delay: Int? = null
        ev.fields { f, w, e ->
            if (f == 1 && w == WIRE_VARINT) {
                delay = e.varint().toInt()
                true
            } else {
                false
            }
        }
        return delay
    }
}
