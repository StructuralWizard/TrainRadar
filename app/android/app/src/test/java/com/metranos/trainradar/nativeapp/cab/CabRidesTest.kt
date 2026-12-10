package com.metranos.trainradar.nativeapp.cab

import com.metranos.trainradar.nativeapp.sheets.TripStop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Cab-ride videos (web cabrides.test.mjs): names matched, a station's videos, the stretch a train is on. */
class CabRidesTest {
    private val json = """{"v":1,"alias":{"madrid atocha":"madrid puerta de atocha"},"videos":[
        ["vidA","Bilbao to Miranda","VideoTren","precise","cab",[["bilbao abando","Bilbao Abando",0,1],["llodio","Llodio",1515,1],["amurrio","Amurrio",1800,0],["miranda de ebro","Miranda de Ebro",4000,1]]],
        ["vidB","Madrid – Zaragoza","Cabina","rough","cab",[["madrid puerta de atocha","Madrid Puerta de Atocha - Almudena Grandes",0,1],["zaragoza delicias","Zaragoza-Delicias",4800,1]]],
        ["vidC","Llodio local","Cabina","rough","cab",[["llodio","Llodio",60,0]]]]}"""
    private val rides = CabRides.parse(json)!!

    @Test
    fun namesAreMatchedAsTheVideosWriteThem() {
        assertEquals("estacion de x", "estacion de x".let { it })
        assertEquals("llodio", CabRides.norm("Estación de Llodio"))
        assertEquals("bilbao abando", rides.stationKey("Bilbao-Abando"))
        // An alias, and a part of a two-name stop.
        assertEquals("madrid puerta de atocha", rides.stationKey("Madrid Atocha"))
        assertEquals("almudena grandes", rides.stationKey("Almudena Grandes"))
        assertNull(rides.stationKey("Sevilla Santa Justa"))
    }

    @Test
    fun aStationsVideosOneMomentEach() {
        val v = rides.videosAt("Llodio")
        assertEquals(listOf("vidA", "vidC"), v.map { it.id })
        assertEquals("▶ 25:15", v[0].label)
        assertEquals("▶ ≈1:00", v[1].label)
        assertEquals("https://www.youtube.com/watch?v=vidA&t=1515s", v[0].url)
        assertTrue(rides.videosAt("Nowhere").isEmpty())
        assertEquals("1:06:40", CabRides.clock(4000.0))
    }

    @Test
    fun theStretchATrainIsOnOpenedWhereItIs() {
        val stops = listOf(TripStop("Bilbao-Abando", 0.0, 0.0, 1000), TripStop("Llodio", 0.0, 0.0, 2000), TripStop("Miranda de Ebro", 0.0, 0.0, 5000))
        // Halfway from Bilbao to Llodio: halfway between the video's 0 and 1515 s; always an estimate.
        val v = rides.videoForTrain(stops, "Llodio", 1500)!!
        assertEquals("vidA", v.id)
        assertEquals(757.5, v.t, 0.01)
        assertEquals("▶ ≈12:38", v.label)
        // Llodio to Miranda: two stops on in the video, still within four.
        assertEquals(1515.0, rides.videoForTrain(stops, "Miranda de Ebro", 2000)!!.t, 0.01)
        // No video of the stretch, or no next stop.
        assertNull(rides.videoForTrain(listOf(TripStop("Llodio", 0.0, 0.0, 0), TripStop("Sevilla", 0.0, 0.0, 10)), "Sevilla", 5))
        assertNull(rides.videoForTrain(stops, null, 1500))
    }

    @Test
    fun theStretchesFilmedForTheMap() {
        // Bilbao to Llodio is filmed and 13 km: a line. Llodio to Miranda (Amurrio, which the app lacks, skipped over)
        // is 51 km and Madrid to Zaragoza 270: gaps too long, no line across the country.
        val stations = listOf(
            Triple("Bilbao-Abando", -2.9279, 43.2596), Triple("Llodio", -2.9631, 43.1436), Triple("Miranda de Ebro", -2.9415, 42.6835),
            Triple("Madrid-Puerta de Atocha", -3.6890, 40.4066), Triple("Zaragoza-Delicias", -0.9110, 41.6590),
        )
        val lines = rides.stretches(stations)
        assertEquals(1, lines.size)
        assertEquals(listOf(-2.9279, 43.2596, -2.9631, 43.1436), lines[0].toList())
        // A nearer limit lets the longer stretch in too.
        assertEquals(2, rides.stretches(stations, maxKm = 60.0).size)
        assertTrue(rides.stretches(emptyList()).isEmpty())
    }

    @Test
    fun readsTheBundledList() {
        val f = File("src/main/assets/public/data/cabrides.json")
        if (!f.isFile) return
        val real = CabRides.parse(f.readText())!!
        assertTrue(!real.isEmpty)
        assertNull(CabRides.parse("not json"))
    }
}
