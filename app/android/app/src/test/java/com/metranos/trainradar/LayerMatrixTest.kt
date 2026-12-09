package com.metranos.trainradar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The cases of web/js/layermatrix.test.mjs. */
class LayerMatrixTest {
    @Test
    fun rows() {
        assertEquals(listOf("commuter", "av", "ld", "md"), LayerMatrix.rowsFor("es"))
        assertEquals(listOf("commuter", "av", "ld", "md"), LayerMatrix.rowsFor("fr"))
        assertEquals(listOf("nr", "lo", "xr"), LayerMatrix.rowsFor("uk"))
        assertEquals(listOf("nr", "lo", "xr", "tube", "dlr", "tram"), LayerMatrix.rowsFor("uk", true))
    }

    @Test
    fun keptAsTheWebKeepsIt() {
        val rows = LayerMatrix.rowsFor("uk", true)
        var m = LayerMatrix.full(rows)
        assertEquals("{}", m.store())
        m = m.toggled("tube", 'l').toggled("tube", 't').toggled("nr", 's')
        val kept = m.store()
        assertEquals("""{"nr":"s","tube":"lt"}""", kept)
        assertEquals(m, LayerMatrix.load(kept, rows))
        assertEquals(LayerMatrix.full(rows), LayerMatrix.load(null, rows))
        assertEquals(LayerMatrix.full(rows), LayerMatrix.load("not json", rows))
        // A row kept from another country is ignored.
        assertEquals(LayerMatrix.full(rows), LayerMatrix.load("""{"av":"l"}""", rows))
    }

    @Test
    fun anyCellOfAColumn() {
        var m = LayerMatrix.full(listOf("a", "b")).toggled("a", 's')
        assertTrue(m.anyOn('s'))
        assertFalse(m.anyOn('s', listOf("a")))
        m = m.toggled("b", 's')
        assertFalse(m.anyOn('s'))
        assertFalse(m.every('s'))
        assertTrue(m.every('l'))
    }

    @Test
    fun aTrainsRowByItsFlags() {
        assertEquals("commuter", LayerMatrix.classRow(8))
        assertEquals("av", LayerMatrix.classRow(16 or 1))
        assertEquals("md", LayerMatrix.classRow(32))
        assertEquals("ld", LayerMatrix.classRow(0))
    }

    @Test
    fun aStationsRows() {
        assertEquals(listOf("av", "ld"), LayerMatrix.classStationRows(16 or 64, 1, true))
        assertEquals(listOf("commuter", "md"), LayerMatrix.classStationRows(8 or 32, 3, true))
        assertEquals(listOf("commuter"), LayerMatrix.classStationRows(0, 2, true))
        assertEquals(listOf("av", "ld", "md"), LayerMatrix.classStationRows(0, 1, true))
        assertEquals(listOf("commuter", "av", "ld", "md"), LayerMatrix.classStationRows(0, 3, true))
        assertEquals(listOf("ld"), LayerMatrix.classStationRows(64, 2, false))
        assertEquals(listOf("commuter"), LayerMatrix.classStationRows(0, 2, false))
    }

    @Test
    fun theUk() {
        assertEquals("tube", LayerMatrix.ukLineRow("uk-tfl", "Bakerloo"))
        assertEquals("dlr", LayerMatrix.ukLineRow("uk-tfl", "DLR"))
        assertEquals("tram", LayerMatrix.ukLineRow("uk-tfl", "Trams"))
        assertEquals("lo", LayerMatrix.ukLineRow("uk", "LO"))
        assertEquals("xr", LayerMatrix.ukLineRow("uk", "XR"))
        assertEquals("nr", LayerMatrix.ukLineRow("uk", "SW"))
        assertEquals("nr", LayerMatrix.ukLineRow("ni", "Bangor"))
        assertEquals("tube", LayerMatrix.ukTrainRow("tfl:123", "Victoria"))
        assertEquals("dlr", LayerMatrix.ukTrainRow("tfl:9", "DLR"))
        assertEquals("lo", LayerMatrix.ukTrainRow("W33939:2026-05-18:P", "LO"))
        assertEquals("nr", LayerMatrix.ukTrainRow("W33939:2026-05-18:P", "VT"))
        assertEquals(listOf("tube"), LayerMatrix.ukStationRows("940GZZLUOXC", ""))
        assertEquals(listOf("dlr"), LayerMatrix.ukStationRows("940GZZDLBNK", ""))
        assertEquals(listOf("tram"), LayerMatrix.ukStationRows("940GZZCRWIM", ""))
        assertEquals(listOf("nr", "lo", "xr"), LayerMatrix.ukStationRows("STFD", "uk|LE,uk|LO,uk|XR"))
        assertEquals(listOf("lo"), LayerMatrix.ukStationRows("HKNYCEN", "uk|LO"))
    }

    @Test
    fun appliedAsMainJsDoes() {
        val es = LayerMatrix.full(LayerMatrix.rowsFor("es")).toggled("commuter", 't').toggled("av", 'l').toggled("md", 's')
        assertFalse(es.showsTrain("es", 8, "c1", "C5"))
        assertTrue(es.showsTrain("es", 16, "av1", "AVE"))
        assertEquals(setOf("ld", "md"), es.trackKinds("es"))
        assertTrue(es.showsLine("es", "10", "C5"))
        assertFalse(es.toggled("commuter", 'l').showsLine("es", "10", "C5"))
        // A station shows while any of its rows' cells does.
        assertTrue(es.showsStation("es", "17000", 32 or 8, 3, ""))
        assertFalse(es.showsStation("es", "x", 32, 1, ""))
        val uk = LayerMatrix.full(LayerMatrix.rowsFor("uk", true)).toggled("tube", 't').toggled("tube", 'l').toggled("nr", 'l')
        assertFalse(uk.showsTrain("uk", 0, "tfl:1", "Victoria"))
        assertTrue(uk.showsTrain("uk", 0, "W1:2026-12-09:P", "LO"))
        assertFalse(uk.showsLine("uk", "uk-tfl", "Bakerloo"))
        assertTrue(uk.showsLine("uk", "uk", "LO"))
        assertEquals(emptySet<String>(), uk.trackKinds("uk"))
        assertTrue(uk.showsStation("uk", "940GZZLUOXC", 0, 0, ""))
        assertEquals("layer-matrix-uk", LayerMatrix.storeKey("uk"))
        assertEquals("layer-matrix-kind", LayerMatrix.storeKey("es"))
    }
}
