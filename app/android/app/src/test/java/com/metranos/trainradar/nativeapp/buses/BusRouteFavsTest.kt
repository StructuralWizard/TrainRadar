package com.metranos.trainradar.nativeapp.buses

import org.junit.Assert.assertEquals
import org.junit.Test

/** The saved bus routes as web/js/buses.js keeps them (parseBusRouteFavs, toggleBusRouteFav, sameBusRoute). */
class BusRouteFavsTest {
    private val r38 = RouteHit("38", "Arriva London", -0.12, 51.5)
    private val r73 = RouteHit("73", "Arriva London", -0.1, 51.53)

    @Test
    fun readsAndWritesTheWebsList() {
        val web = """[{"route":"38","operator":"Arriva London","lon":-0.12,"lat":51.5}]"""
        assertEquals(listOf(r38), Buses.parseRouteFavs(web))
        // What is written reads back the same (the keys' order is the JSON library's, and matters to neither app).
        assertEquals(listOf(r73, r38), Buses.parseRouteFavs(Buses.routeFavsJson(listOf(r73, r38))))
        // Malformed entries are dropped: no route, an odd route, no place; not a list at all.
        val bad = """[{"operator":"X","lon":1,"lat":2},{"route":"<b>","lon":1,"lat":2},{"route":"9"},{"route":"38","operator":"Arriva London","lon":-0.12,"lat":51.5}]"""
        assertEquals(listOf(r38), Buses.parseRouteFavs(bad))
        assertEquals(emptyList<RouteHit>(), Buses.parseRouteFavs("{}"))
        assertEquals(emptyList<RouteHit>(), Buses.parseRouteFavs(null))
    }

    @Test
    fun aNewRouteGoesFirstAndTheSameOneIsForgotten() {
        val one = Buses.toggleRouteFav(listOf(r38), r73)
        assertEquals(listOf(r73, r38), one)
        // The same number and operator, wherever the bus was: forgotten.
        assertEquals(listOf(r38), Buses.toggleRouteFav(one, r73.copy(lon = 0.0, lat = 0.0)))
        // Another operator's 73 is another route.
        assertEquals(3, Buses.toggleRouteFav(one, r73.copy(operator = "Metroline")).size)
        // Thirty at most.
        val many = (1..40).fold(emptyList<RouteHit>()) { l, i -> Buses.toggleRouteFav(l, RouteHit("$i", "Op", 0.0, 0.0)) }
        assertEquals(Buses.FAVS_MAX, many.size)
        assertEquals("40", many.first().route)
    }
}
