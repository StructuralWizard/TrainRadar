package com.metranos.trainradar.nativeapp.trips

import com.metranos.trainradar.nativeapp.more.Trips
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** web/js/trips.js's showing of a trip, ported: expected values worked out from that file. */
class MyTripsTest {
    // 2026-12-10 08:15 in Madrid is 07:15 UTC: 1796886900.
    private val log = """{"schema":1,"trips":[
      {"id":"2026-12-10-3020-1","day":"2026-12-10","trainNo":"03020","label":"AVE 3020","origin":"Madrid","destination":"Barcelona","schedArr":1796886900,"stops":[],"lastDelayMin":9,"maxDelayMin":14,"arrDelayMin":12,"estimated":false,"startedAt":1000,"lastSeen":2000,"endedAt":3000},
      {"id":"2026-12-09-18021-1","day":"2026-12-09","trainNo":"18021","label":"C4 18021","origin":"Parla","destination":"Colmenar","schedArr":1796886900,"stops":[],"lastDelayMin":2,"maxDelayMin":3,"arrDelayMin":null,"estimated":true,"startedAt":500,"lastSeen":900,"endedAt":950},
      {"id":"2026-11-30-3021-1","day":"2026-11-30","trainNo":"03021","label":"=AVE; 3021","origin":"Sevilla","destination":"Madrid","schedArr":null,"stops":[],"lastDelayMin":null,"maxDelayMin":null,"arrDelayMin":null,"estimated":true,"startedAt":100,"lastSeen":200,"endedAt":300},
      {"id":"2026-12-10-9999-1","day":"2026-12-10","trainNo":"9999","label":"MD 9999","origin":"A","destination":"B","schedArr":1796886900,"stops":[],"lastDelayMin":1,"maxDelayMin":1,"arrDelayMin":null,"estimated":true,"startedAt":4000,"lastSeen":4100,"endedAt":null}
    ]}"""
    private val trips = Trips.parse(log)

    @Test
    fun theRowsNewestFirstWithTheDelayCounted() {
        val rows = MyTrips.rows(trips)
        assertEquals(listOf("MD 9999", "AVE 3020", "C4 18021", "=AVE; 3021"), rows.map { it.label })
        assertEquals("10/12/2026 · Madrid → Barcelona", rows[1].line)
        // At arrival when known, else the last seen; none known.
        assertEquals(12, rows[1].delayMin)
        assertEquals(2, rows[2].delayMin)
        assertNull(rows[3].delayMin)
        // In progress: no claim yet.
        assertTrue(!rows[0].ended && rows[1].ended)
        assertTrue(rows[2].estimated && !rows[1].estimated)
    }

    @Test
    fun theMonthsCountFinishedTripsOnly() {
        val m = MyTrips.months(trips)
        assertEquals(listOf("2026-12", "2026-11"), m.map { it.month })
        // December: two finished (12 and 2 min), one late; the one in progress isn't counted.
        assertEquals(2, m[0].trips)
        assertEquals(1, m[0].late)
        assertEquals(50, m[0].latePct)
        assertEquals(7.0, m[0].avgDelay!!, 0.0)
        // November: one trip, its delay unknown.
        assertEquals(1, m[1].trips)
        assertNull(m[1].latePct)
        assertNull(m[1].avgDelay)
    }

    @Test
    fun theClaimsTextStatesTheFacts() {
        assertEquals(
            "Train AVE 3020, 10/12/2026, Madrid → Barcelona. Scheduled arrival 08:15; actual arrival about 08:27 (delay 12 min, as published by Renfe).",
            MyTrips.claimText("en", trips[0]),
        )
        assertEquals(
            "Tren C4 18021, 09/12/2026, Parla → Colmenar. Llegada prevista 08:15; llegada real aproximada 08:17 (retraso 2 min, estimado por TrainRadar con las posiciones GPS de Renfe).",
            MyTrips.claimText("es", trips[1]),
        )
        // Nothing known: question marks, as the web writes.
        assertTrue(MyTrips.claimText("en", trips[2]).contains("Scheduled arrival ?; actual arrival about ? (delay ? min"))
        // Any other language reads Spanish, as the web.
        assertTrue(MyTrips.claimText("fr", trips[0]).startsWith("Tren AVE 3020"))
    }

    @Test
    fun theCsvIsTheWebs() {
        assertEquals(
            "date,train,origin,destination,scheduled_arrival,arrival_delay_min,max_delay_min,source\n" +
                "2026-12-10,AVE 3020,Madrid,Barcelona,08:15,12,14,renfe\n" +
                "2026-12-09,C4 18021,Parla,Colmenar,08:15,2,3,estimated\n" +
                // A label that would be a formula is defused and quoted; no time, no delays.
                "2026-11-30,\"'=AVE; 3021\",Sevilla,Madrid,,,,estimated\n",
            MyTrips.csv(trips, "en"),
        )
        val es = MyTrips.csv(trips, "es").lines()
        assertEquals("fecha;tren;origen;destino;llegada_prevista;retraso_llegada_min;retraso_maximo_min;fuente", es[0])
        assertEquals("2026-12-10;AVE 3020;Madrid;Barcelona;08:15;12;14;renfe", es[1])
        assertEquals("2026-12-09;C4 18021;Parla;Colmenar;08:15;2;3;estimado", es[2])
    }
}
