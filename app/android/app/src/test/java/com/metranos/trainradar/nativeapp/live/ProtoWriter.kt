package com.metranos.trainradar.nativeapp.live

import java.io.ByteArrayOutputStream

/** Builds protocol-buffers bytes for the tests: what Renfe's feeds would send. */
class ProtoWriter {
    private val out = ByteArrayOutputStream()

    fun bytes(): ByteArray = out.toByteArray()

    private fun rawVarint(v: Long) {
        var x = v
        while (true) {
            if (x and 0x7fL.inv() == 0L) {
                out.write(x.toInt())
                return
            }
            out.write(((x and 0x7f) or 0x80).toInt())
            x = x ushr 7
        }
    }

    private fun tag(field: Int, wire: Int) = rawVarint(((field shl 3) or wire).toLong())

    /** int32, uint64, enum, bool: negative int32s take ten bytes, as protobuf sends them. */
    fun varint(field: Int, v: Long) = apply { tag(field, 0); rawVarint(v) }

    fun float(field: Int, v: Float) = apply {
        tag(field, 5)
        val b = java.lang.Float.floatToIntBits(v)
        for (i in 0 until 4) out.write((b ushr (8 * i)) and 0xff)
    }

    fun double(field: Int, v: Double) = apply {
        tag(field, 1)
        val b = java.lang.Double.doubleToLongBits(v)
        for (i in 0 until 8) out.write(((b ushr (8 * i)) and 0xff).toInt())
    }

    fun bytes(field: Int, b: ByteArray) = apply { tag(field, 2); rawVarint(b.size.toLong()); out.write(b) }

    fun string(field: Int, s: String) = bytes(field, s.toByteArray(Charsets.UTF_8))

    fun message(field: Int, build: ProtoWriter.() -> Unit) = bytes(field, ProtoWriter().apply(build).bytes())
}

/** GTFS-RT feeds for the tests. */
object Feeds {
    class Vehicle(
        val tripId: String?,
        val label: String?,
        val lat: Float,
        val lon: Float,
        val id: String? = null,
        val bearing: Float? = null,
        val timestamp: Long? = null,
        val deleted: Boolean = false,
    )

    class Update(val tripId: String, val delay: Int? = null, val stops: List<Pair<Int?, Int?>> = emptyList(), val cancelled: Boolean = false)

    private fun header(w: ProtoWriter) = w.message(1) { string(1, "2.0"); varint(3, 1765222800) }

    fun vehicles(vararg vs: Vehicle): ByteArray = ProtoWriter().apply {
        header(this)
        for ((i, v) in vs.withIndex()) {
            message(2) {
                string(1, "e$i")
                message(4) {
                    if (v.tripId != null) message(1) { string(1, v.tripId) }
                    message(2) {
                        float(1, v.lat)
                        float(2, v.lon)
                        if (v.bearing != null) float(3, v.bearing)
                        double(4, 12345.0) // odometer: a field the reader skips
                    }
                    if (v.timestamp != null) varint(5, v.timestamp)
                    if (v.id != null || v.label != null) message(8) {
                        if (v.id != null) string(1, v.id)
                        if (v.label != null) string(2, v.label)
                    }
                }
                // After the payload, as a feed may put it.
                if (v.deleted) varint(2, 1)
            }
        }
    }.bytes()

    /** stops: (arrival delay, departure delay) for each stop; null = no such event. */
    fun updates(vararg us: Update): ByteArray = ProtoWriter().apply {
        header(this)
        for ((i, u) in us.withIndex()) {
            message(2) {
                string(1, "t$i")
                message(3) {
                    message(1) {
                        string(1, u.tripId)
                        if (u.cancelled) varint(4, 3)
                    }
                    for ((arr, dep) in u.stops) {
                        message(2) {
                            varint(1, 1)
                            if (arr != null) message(2) { varint(1, arr.toLong()) }
                            if (dep != null) message(3) { varint(1, dep.toLong()) }
                            string(4, "17000")
                        }
                    }
                    if (u.delay != null) varint(5, u.delay.toLong())
                }
            }
        }
    }.bytes()
}
