package com.metranos.trainradar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeShortcutsTest {
    private val link = { kind: String, country: String, id: String -> "trainradar://$kind/$country/$id" }

    @Test
    fun stationsThenTheFirstCommuteThenTrainsFourAtMost() {
        val items = NativeShortcuts.items(
            "es",
            stations = listOf("18000" to "Madrid-Atocha Cercanías con un nombre largo", "17000" to "Chamartín"),
            commute = "Atocha → Chamartín",
            trains = listOf("03047" to "AVE 3047", "28007" to ""),
            link = link,
        )
        // As web/main.js syncShortcuts: ids "<kind>-<country>-<id>", labels cut at 24, four at most.
        assertEquals(listOf("station-es-18000", "station-es-17000", "commute-es-0", "train-es-03047"), items.map { it.id })
        assertEquals("Madrid-Atocha Cercanías ", items[0].label)
        assertEquals("trainradar://commute/es/0", items[2].url)
        assertEquals("train", items[3].kind)
        assertTrue(items.all { TrainRadarPlugin.ourLink(it.url) })
        // A train without a label is named by its number; nothing saved, nothing set.
        assertEquals("28007", NativeShortcuts.items("es", emptyList(), null, listOf("28007" to ""), link).single().label)
        assertTrue(NativeShortcuts.items("uk", emptyList(), null, emptyList(), link).isEmpty())
    }
}
