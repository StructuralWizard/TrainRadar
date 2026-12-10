package com.metranos.trainradar.nativeapp.more

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/**
 * JSON as JavaScript reads and writes it, for the files the WebView app and
 * the native app share (backups, the settings' copy): JSON.parse's values in
 * their order (null, Boolean, String, Double, List, LinkedHashMap) and
 * JSON.stringify's text, byte for byte, so a file round trips unchanged.
 * Free of Android classes (Android's org.json escapes "/" and reorders keys
 * on the JVM).
 */
object Js {
    /** JSON.parse; throws [IllegalArgumentException] when [text] isn't JSON. */
    fun parse(text: String): Any? {
        val p = Parser(text)
        p.space()
        val v = p.value()
        p.space()
        require(p.i == text.length) { "not JSON" }
        return v
    }

    /** JSON.parse, or null when [text] is null or isn't JSON. */
    fun parseOrNull(text: String?): Any? = text?.let { runCatching { parse(it) }.getOrNull() }

    /** JSON.stringify(value, null, indent); NaN and the infinities as null, as there. */
    fun stringify(value: Any?, indent: Int = 0): String = StringBuilder().also { write(it, value, indent, "") }.toString()

    /** JavaScript's Number#toString: "3", "-3.69072", "1e+21", "1.5e-7". */
    fun number(d: Double): String {
        if (d.isNaN()) return "NaN"
        if (d.isInfinite()) return if (d > 0) "Infinity" else "-Infinity"
        if (d == 0.0) return "0"
        // The fewest digits that read back as the same double, as ECMAScript asks.
        val exact = BigDecimal(d)
        var b = exact
        for (p in 1..17) {
            val r = exact.round(MathContext(p, RoundingMode.HALF_EVEN))
            if (r.toDouble() == d) {
                b = r
                break
            }
        }
        b = b.stripTrailingZeros()
        val digits = b.unscaledValue().abs().toString()
        val k = digits.length
        val n = k - b.scale()
        val sign = if (d < 0) "-" else ""
        val body = when {
            n in k..21 -> digits + "0".repeat(n - k)
            n in 1..21 -> digits.substring(0, n) + "." + digits.substring(n)
            n in -5..0 -> "0." + "0".repeat(-n) + digits
            else -> {
                val e = n - 1
                val mant = if (k == 1) digits else digits[0] + "." + digits.substring(1)
                mant + "e" + (if (e >= 0) "+" else "-") + kotlin.math.abs(e)
            }
        }
        return sign + body
    }

    /** JavaScript's String(v), for a parsed JSON value. */
    fun str(v: Any?): String = when (v) {
        null -> "null"
        is String -> v
        is Double -> number(v)
        is Number -> number(v.toDouble())
        is Boolean -> v.toString()
        is List<*> -> v.joinToString(",") { if (it == null) "" else str(it) }
        else -> "[object Object]"
    }

    /** JavaScript's truthiness, for a parsed JSON value. */
    fun truthy(v: Any?): Boolean = when (v) {
        null -> false
        is Boolean -> v
        is String -> v.isNotEmpty()
        is Double -> v != 0.0 && !v.isNaN()
        is Number -> v.toDouble() != 0.0
        else -> true
    }

    /** JSON's quoting of a string, as JSON.stringify writes it. */
    fun quote(s: String): String = StringBuilder().also { quote(it, s) }.toString()

    private fun quote(out: StringBuilder, s: String) {
        out.append('"')
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '"' -> out.append("\\\"")
                c == '\\' -> out.append("\\\\")
                c == '\b' -> out.append("\\b")
                c == '\u000C' -> out.append("\\f")
                c == '\n' -> out.append("\\n")
                c == '\r' -> out.append("\\r")
                c == '\t' -> out.append("\\t")
                c < ' ' -> out.append("\\u").append(hex4(c))
                c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate() -> {
                    out.append(c).append(s[i + 1])
                    i++
                }
                // A lone surrogate: escaped (well-formed JSON.stringify).
                c.isSurrogate() -> out.append("\\u").append(hex4(c))
                else -> out.append(c)
            }
            i++
        }
        out.append('"')
    }

    private fun hex4(c: Char) = c.code.toString(16).padStart(4, '0')

    private fun write(out: StringBuilder, v: Any?, indent: Int, at: String) {
        when (v) {
            null -> out.append("null")
            is String -> quote(out, v)
            is Boolean -> out.append(v)
            is Double -> out.append(if (v.isNaN() || v.isInfinite()) "null" else number(v))
            is Number -> write(out, v.toDouble(), indent, at)
            is List<*> -> {
                if (v.isEmpty()) {
                    out.append("[]")
                    return
                }
                val inner = at + " ".repeat(indent)
                out.append('[')
                v.forEachIndexed { i, x ->
                    if (i > 0) out.append(',')
                    if (indent > 0) out.append('\n').append(inner)
                    write(out, x, indent, inner)
                }
                if (indent > 0) out.append('\n').append(at)
                out.append(']')
            }
            is Map<*, *> -> {
                if (v.isEmpty()) {
                    out.append("{}")
                    return
                }
                val inner = at + " ".repeat(indent)
                out.append('{')
                var first = true
                for ((k, x) in v) {
                    if (!first) out.append(',')
                    first = false
                    if (indent > 0) out.append('\n').append(inner)
                    quote(out, k.toString())
                    out.append(if (indent > 0) ": " else ":")
                    write(out, x, indent, inner)
                }
                if (indent > 0) out.append('\n').append(at)
                out.append('}')
            }
            else -> quote(out, v.toString())
        }
    }

    private class Parser(val s: String) {
        var i = 0

        fun space() {
            while (i < s.length && (s[i] == ' ' || s[i] == '\t' || s[i] == '\n' || s[i] == '\r')) i++
        }

        fun value(): Any? {
            require(i < s.length) { "not JSON" }
            return when (val c = s[i]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> string()
                't' -> word("true", true)
                'f' -> word("false", false)
                'n' -> word("null", null)
                else -> if (c == '-' || c in '0'..'9') num() else throw IllegalArgumentException("not JSON")
            }
        }

        private fun word(w: String, v: Any?): Any? {
            require(s.startsWith(w, i)) { "not JSON" }
            i += w.length
            return v
        }

        private fun obj(): LinkedHashMap<String, Any?> {
            val m = LinkedHashMap<String, Any?>()
            i++
            space()
            if (i < s.length && s[i] == '}') {
                i++
                return m
            }
            while (true) {
                space()
                require(i < s.length && s[i] == '"') { "not JSON" }
                val k = string()
                space()
                require(i < s.length && s[i] == ':') { "not JSON" }
                i++
                space()
                m[k] = value()
                space()
                require(i < s.length) { "not JSON" }
                when (s[i++]) {
                    ',' -> continue
                    '}' -> return m
                    else -> throw IllegalArgumentException("not JSON")
                }
            }
        }

        private fun arr(): List<Any?> {
            val l = ArrayList<Any?>()
            i++
            space()
            if (i < s.length && s[i] == ']') {
                i++
                return l
            }
            while (true) {
                space()
                l.add(value())
                space()
                require(i < s.length) { "not JSON" }
                when (s[i++]) {
                    ',' -> continue
                    ']' -> return l
                    else -> throw IllegalArgumentException("not JSON")
                }
            }
        }

        private fun string(): String {
            i++
            val b = StringBuilder()
            while (true) {
                require(i < s.length) { "not JSON" }
                val c = s[i++]
                when {
                    c == '"' -> return b.toString()
                    c == '\\' -> {
                        require(i < s.length) { "not JSON" }
                        when (val e = s[i++]) {
                            '"' -> b.append('"')
                            '\\' -> b.append('\\')
                            '/' -> b.append('/')
                            'b' -> b.append('\b')
                            'f' -> b.append('\u000C')
                            'n' -> b.append('\n')
                            'r' -> b.append('\r')
                            't' -> b.append('\t')
                            'u' -> {
                                require(i + 4 <= s.length) { "not JSON" }
                                val h = s.substring(i, i + 4)
                                require(h.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) { "not JSON" }
                                b.append(h.toInt(16).toChar())
                                i += 4
                            }
                            else -> throw IllegalArgumentException("not JSON: \\$e")
                        }
                    }
                    c < ' ' -> throw IllegalArgumentException("not JSON")
                    else -> b.append(c)
                }
            }
        }

        private fun num(): Double {
            val start = i
            if (s[i] == '-') i++
            require(i < s.length && s[i] in '0'..'9') { "not JSON" }
            if (s[i] == '0') i++ else while (i < s.length && s[i] in '0'..'9') i++
            if (i < s.length && s[i] == '.') {
                i++
                require(i < s.length && s[i] in '0'..'9') { "not JSON" }
                while (i < s.length && s[i] in '0'..'9') i++
            }
            if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
                i++
                if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
                require(i < s.length && s[i] in '0'..'9') { "not JSON" }
                while (i < s.length && s[i] in '0'..'9') i++
            }
            return s.substring(start, i).toDouble()
        }
    }
}
