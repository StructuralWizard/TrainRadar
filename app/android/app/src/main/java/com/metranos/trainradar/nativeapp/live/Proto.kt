package com.metranos.trainradar.nativeapp.live

/** A protocol-buffers message that doesn't parse (truncated, bad lengths). */
class ProtoException(message: String) : Exception(message)

/**
 * Protocol buffers' wire format, only as much as the GTFS-RT messages in
 * [GtfsRt] need: varints, fixed 32/64-bit values and length-delimited
 * fields. No library and no generated code, as the engine does it
 * (crates/engine/src/gtfs_rt.rs): the feeds use a handful of fields.
 *
 * A reader covers `buf[pos until end]`; [message] gives a reader for one
 * nested message. Every length is checked against the bytes left.
 */
class ProtoReader(private val buf: ByteArray, private var pos: Int = 0, private val end: Int = buf.size) {
    init {
        if (pos < 0 || end > buf.size || pos > end) throw ProtoException("bad bounds")
    }

    fun hasMore(): Boolean = pos < end

    /** The next field's tag: number (tag ushr 3) and wire type (tag and 7). */
    fun tag(): Int {
        val t = varint()
        if (t <= 0 || t > Int.MAX_VALUE) throw ProtoException("bad tag $t")
        return t.toInt()
    }

    fun varint(): Long {
        var shift = 0
        var result = 0L
        while (true) {
            if (pos >= end) throw ProtoException("truncated varint")
            val b = buf[pos++].toInt()
            result = result or ((b and 0x7f).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
            if (shift >= 64) throw ProtoException("varint too long")
        }
    }

    fun fixed32(): Int {
        need(4)
        var v = 0
        for (i in 0 until 4) v = v or ((buf[pos + i].toInt() and 0xff) shl (8 * i))
        pos += 4
        return v
    }

    fun fixed64(): Long {
        need(8)
        var v = 0L
        for (i in 0 until 8) v = v or ((buf[pos + i].toLong() and 0xff) shl (8 * i))
        pos += 8
        return v
    }

    fun string(): String {
        val n = length()
        val s = String(buf, pos, n, Charsets.UTF_8)
        pos += n
        return s
    }

    fun message(): ProtoReader {
        val n = length()
        val r = ProtoReader(buf, pos, pos + n)
        pos += n
        return r
    }

    /** Skip a field of this wire type (0 varint, 1 fixed64, 2 bytes, 5 fixed32). */
    fun skip(wire: Int) {
        when (wire) {
            WIRE_VARINT -> varint()
            WIRE_FIXED64 -> { need(8); pos += 8 }
            WIRE_BYTES -> {
                // Not `pos += length()`: that reads pos before length() moves it.
                val n = length()
                pos += n
            }
            WIRE_FIXED32 -> { need(4); pos += 4 }
            else -> throw ProtoException("unsupported wire type $wire")
        }
    }

    private fun length(): Int {
        val n = varint()
        if (n < 0 || n > end - pos) throw ProtoException("bad length $n")
        return n.toInt()
    }

    private fun need(n: Int) {
        if (end - pos < n) throw ProtoException("truncated")
    }

    companion object {
        const val WIRE_VARINT = 0
        const val WIRE_FIXED64 = 1
        const val WIRE_BYTES = 2
        const val WIRE_FIXED32 = 5
    }
}

/**
 * Reads each field of a message: [onField] gets the field number, its wire
 * type and the reader, and returns true when it read the value; anything
 * else (unknown fields, an unexpected wire type) is skipped.
 */
inline fun ProtoReader.fields(onField: (field: Int, wire: Int, r: ProtoReader) -> Boolean) {
    while (hasMore()) {
        val tag = tag()
        val field = tag ushr 3
        val wire = tag and 7
        if (!onField(field, wire, this)) skip(wire)
    }
}
