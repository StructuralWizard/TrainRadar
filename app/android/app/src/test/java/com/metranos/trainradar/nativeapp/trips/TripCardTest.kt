package com.metranos.trainradar.nativeapp.trips

import com.metranos.trainradar.nativeapp.more.Js
import com.metranos.trainradar.nativeapp.more.JsObject
import com.metranos.trainradar.nativeapp.text.WebTexts
import org.junit.Assert.assertEquals
import org.junit.Test

class TripCardTest {
    private val tx = WebTexts("en") { l -> if (l == "en") """{"cardOnTime":"On time","cardDelay":"Delay","tripEstimated":"(estimated)"}""" else null }

    @Suppress("UNCHECKED_CAST")
    private fun trip(rest: String) = Js.parse("""{"label":"AVE 3047","trainNo":"03047","day":"2026-12-09","origin":"Madrid-Puerta de Atocha-Almudena Grandes","destination":"Barcelona-Sants",$rest}""") as JsObject

    @Test
    fun theCardsLinesAsTheWebDrawsThem() {
        val late = TripCard.lines(trip(""""arrDelayMin":17,"lastDelayMin":20,"estimated":false"""), tx, "https://mytrainradar.com/")
        assertEquals("AVE 3047", late.label)
        assertEquals("Madrid-Puerta de Atocha-Almudena Grandes → Barcel", late.ends) // 48 characters, as the web cuts it
        assertEquals("09/12/2026", late.day)
        assertEquals("+17 min", late.delay)
        assertEquals(2, late.delayClass)
        assertEquals("Delay · mytrainradar.com", late.footer)
        val onTime = TripCard.lines(trip(""""arrDelayMin":null,"lastDelayMin":0,"estimated":true"""), tx, "")
        assertEquals("On time", onTime.delay)
        assertEquals(0, onTime.delayClass)
        assertEquals("Delay (estimated)", onTime.footer)
        val unknown = TripCard.lines(trip(""""arrDelayMin":null,"lastDelayMin":null"""), tx, "")
        assertEquals("—", unknown.delay)
        assertEquals(3, unknown.delayClass)
        assertEquals(1, TripCard.lines(trip(""""arrDelayMin":5"""), tx, "").delayClass)
    }

    @Test
    fun theFilesNameIsSafe() {
        assertEquals("trainradar-2026-12-09-03047.png", TripCard.fileName(trip(""""arrDelayMin":1""")))
        @Suppress("UNCHECKED_CAST")
        val odd = Js.parse("""{"day":"../x","trainNo":"a/b"}""") as JsObject
        assertEquals("trainradar-.._x-a_b.png", TripCard.fileName(odd))
    }
}
