package com.metranos.trainradar.nativeapp.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** web/js/places.test.mjs, ported; and the lists checked against places.js itself. */
class PlacesTest {
    private val st = listOf(
        Station("60000", "Madrid-Puerta de Atocha", 40.4065, -3.6895),
        Station("17000", "Madrid-Chamartín-Clara Campoamor", 40.472, -3.682),
        Station("18002", "Nuevos Ministerios", 40.446, -3.692),
        Station("10000", "Getafe Centro", 40.309, -3.73),
        Station("51003", "Sevilla-Santa Justa", 37.3917, -5.975),
        Station("65000", "València Estació del Nord", 39.466, -0.377),
        Station("60911", "Alacant Terminal", 38.344, -0.495),
        Station("71801", "Barcelona-Sants", 41.3793, 2.1404),
    )

    @Test
    fun foldIgnoresAccentsCaseAndPunctuation() {
        assertEquals("valencia nord", Places.fold("València-Nord"))
        assertEquals("l hospitalet", Places.fold("  L'Hospitalet "))
    }

    @Test
    fun editDistanceCountsSwapsAsOne() {
        assertEquals(1, Places.editDistance("sevilla", "sevila"))
        assertEquals(1, Places.editDistance("atocha", "aotcha"))
        assertEquals("stops past the limit", 2, Places.editDistance("abc", "xyz", 1))
    }

    @Test
    fun matchScoreExactPrefixAnyOrderInsideTypos() {
        assertEquals(100, Places.matchScore("Sevilla", "Sevilla"))
        assertEquals(90, Places.matchScore("madrid", "Madrid-Puerta de Atocha"))
        assertEquals(80, Places.matchScore("atocha madrid", "Madrid-Puerta de Atocha"))
        assertEquals(80, Places.matchScore("chamar", "Madrid-Chamartín-Clara Campoamor"))
        assertEquals(80, Places.matchScore("ministerio", "Nuevos Ministerios"))
        assertEquals(-1, Places.matchScore("ntos", "Getafe Centro"))
        assertEquals("one typo", 50, Places.matchScore("sevila", "Sevilla-Santa Justa"))
        assertEquals(50, Places.matchScore("chamartn", "Madrid-Chamartín"))
        assertEquals(40, Places.matchScore("barclona sans", "Barcelona-Sants"))
        assertEquals(-1, Places.matchScore("bilbao", "Sevilla-Santa Justa"))
        assertEquals("only short words: substring", 70, Places.matchScore("de", "Madrid-Puerta de Atocha"))
    }

    @Test
    fun citiesFirstThenTheirStationsAndCoOfficialNames() {
        val r = Places.search("madrid", st)
        assertTrue(r[0] is PlaceHit.OfCity)
        assertEquals("Madrid", r[0].name)
        assertTrue(r.any { it is PlaceHit.OfStation && it.station.id == "60000" })
        assertTrue(r.any { it is PlaceHit.OfProvince && it.name == "Madrid" })
        assertTrue(r.any { it is PlaceHit.OfCommunity && it.name == "Comunidad de Madrid" })
        assertEquals("Alicante", Places.search("alacant", st)[0].name)
        assertEquals("San Sebastián", Places.search("donostia", st)[0].name)
        assertEquals("typo", "Sevilla", Places.search("sevlla", st)[0].name)
        assertTrue("too short", Places.search("m", st).isEmpty())
        assertTrue(Places.search("madrid", st, 8, setOf(Places.Kind.STATION)).all { it is PlaceHit.OfStation })
        // Outside Spain: stations only.
        assertTrue(Places.search("madrid", st, areas = false).all { it is PlaceHit.OfStation })
    }

    @Test
    fun whereTheQuerySitsInAName() {
        assertEquals(0 until 3, Places.matchRange("Avenue Road", "ave"))
        assertEquals(8 until 11, Places.matchRange("Warwick Avenue", "AVE"))
        assertEquals(0 until 5, Places.matchRange("Córdoba", "cordo"))
        assertEquals(0 until 4, Places.matchRange("León", "LEON"))
        assertEquals(7 until 16, Places.matchRange("Madrid-Chamartín", "chamartin"))
        assertEquals(2 until 8, Places.matchRange("A Coruña", "coruña"))
        assertEquals(5 until 8, Places.matchRange("Abergavenny", "ave"))
        assertNull("a typo: nothing to mark", Places.matchRange("Barcelona-Sants", "barcelna"))
        assertNull(Places.matchRange("Madrid", ""))
        assertNull(Places.matchRange("", "x"))
    }

    @Test
    fun placesDataCodesBoxesCommunities() {
        assertEquals(52, Places.PROVINCES.size)
        assertEquals(19, Places.COMMUNITIES.size)
        val cc = Places.COMMUNITIES.map { it.code }.toSet()
        for (p in Places.PROVINCES) {
            assertTrue(p.name, p.community in cc)
            val (s, w, n, e) = p.bbox.toList()
            assertTrue(p.name, s < n && w < e && s > 27 && n < 44 && w > -19 && e < 5)
        }
        assertEquals(Places.CITIES.size, Places.CITIES.map { it.code }.toSet().size)
        val box = Places.cityBox(Places.CITIES.first { it.code == "madrid" })
        assertTrue(box[0] < 40.42 && box[2] > 40.42)
    }

    /** The lists are places.js's: same codes and names, same order (a change there needs one here). */
    @Test
    fun listsMatchTheWebs() {
        val js = File("../../../web/js/places.js").takeIf { it.exists() }?.readText() ?: return
        val areas = Regex("""\{ code: "([^"]+)", name: "([^"]+)"""").findAll(js).map { it.groupValues[1] to it.groupValues[2] }.toList()
        assertEquals(areas, (Places.COMMUNITIES + Places.PROVINCES).map { it.code to it.name })
        val cities = Regex("""^\s+\["([^"]+)", "([^"]+)", \[""", RegexOption.MULTILINE).findAll(js).map { it.groupValues[1] to it.groupValues[2] }.toList()
        assertEquals(cities, Places.CITIES.map { it.code to it.name })
    }

    @Test
    fun searchJoinsTrainsAndPlaces() {
        val json = """[{"i":3,"number":"21345","trip_id":"t1","line":"C5","route":"C5","origin":"Móstoles","destination":"Humanes"},
            {"i":7,"number":"2134","trip_id":"t2","line":""}]"""
        val hits = Search.trainHits(json)
        assertEquals(TrainHit(3, "t1", "21345", "C5 21345", "Humanes"), hits[0])
        assertEquals("2134", hits[1].title)
        val bare = Search.run("2134", json, st, spain = true)
        assertTrue("a number finds no places", bare.places.isEmpty())
        assertEquals(2, bare.trains.size)
        val none = Search.run("zzzz", "[]", st, spain = true)
        assertTrue(none.none)
        assertTrue(!Search.run("", "[]", st, spain = true).none)
    }
}
