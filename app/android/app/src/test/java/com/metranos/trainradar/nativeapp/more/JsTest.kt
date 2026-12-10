package com.metranos.trainradar.nativeapp.more

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** [Js] writes what JavaScript's JSON.stringify and Number#toString write. */
class JsTest {
    @Test
    fun numbersAsJavaScript() {
        val cases = mapOf(
            0.0 to "0", -0.0 to "0", 1.0 to "1", -3.69072 to "-3.69072", 40.40693 to "40.40693", 0.1 to "0.1",
            0.125 to "0.125", 1762333200000.0 to "1762333200000", 1e21 to "1e+21", 1.5e-7 to "1.5e-7",
            1e-6 to "0.000001", 123456789012345680000.0 to "123456789012345680000", 0.1 + 0.2 to "0.30000000000000004",
            2.0 / 3 to "0.6666666666666666", 5e-324 to "5e-324", Double.MAX_VALUE to "1.7976931348623157e+308",
        )
        for ((d, s) in cases) assertEquals("$d", s, Js.number(d))
    }

    @Test
    fun stringifyAsJavaScript() {
        val v = Js.parse("""{"a":[1,2.5,{"b":null,"c":true}],"e":{},"f":[],"s":"x/y \"q\" \\ \t\u0001 é 東京 😀"}""")
        assertEquals("""{"a":[1,2.5,{"b":null,"c":true}],"e":{},"f":[],"s":"x/y \"q\" \\ \t\u0001 é 東京 😀"}""", Js.stringify(v))
        assertEquals(
            "{\n  \"a\": [\n    1,\n    2.5,\n    {\n      \"b\": null,\n      \"c\": true\n    }\n  ],\n  \"e\": {},\n  \"f\": [],\n" +
                "  \"s\": \"x/y \\\"q\\\" \\\\ \\t\\u0001 é 東京 😀\"\n}",
            Js.stringify(v, 2),
        )
        // A lone surrogate is escaped, as well-formed JSON.stringify does.
        assertEquals("\"\\ud800\"", Js.stringify("\ud800"))
        assertEquals("null", Js.stringify(Double.NaN))
    }

    @Test
    fun parsesAsJavaScript() {
        val o = Js.parse("""{"z":1,"a":2,"z":3}""") as Map<*, *>
        assertEquals(listOf("z", "a"), o.keys.toList())
        assertEquals(3.0, o["z"])
        assertEquals("é\n", Js.parse("\"\\u00e9\\n\""))
        assertEquals(-0.5e3, Js.parse(" -0.5e3 "))
        for (bad in listOf("", "{", "[1,]", "01", "'x'", "{\"a\" 1}", "tru", "1 2", "\"a\nb\"")) {
            assertThrows(bad, IllegalArgumentException::class.java) { Js.parse(bad) }
        }
        assertNull(Js.parseOrNull("{"))
    }

    @Test
    fun stringsAndTruthAsJavaScript() {
        assertEquals("19", Js.str(19.0))
        assertEquals("1,,a", Js.str(listOf(1.0, null, "a")))
        assertEquals("[object Object]", Js.str(mapOf("a" to 1)))
        assertEquals(false, Js.truthy(""))
        assertEquals(false, Js.truthy(0.0))
        assertEquals(true, Js.truthy(emptyList<Any>()))
    }
}
