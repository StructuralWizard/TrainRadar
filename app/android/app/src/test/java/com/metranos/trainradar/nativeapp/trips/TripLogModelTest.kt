package com.metranos.trainradar.nativeapp.trips

import com.metranos.trainradar.nativeapp.more.MemoryKeyValues
import com.metranos.trainradar.nativeapp.more.Trips
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** "I'm on this train" over a store and a train, both faked. */
@OptIn(ExperimentalCoroutinesApi::class)
class TripLogModelTest {
    private val dispatcher = StandardTestDispatcher()
    private var now = 1796886000000L
    private var train: Pair<String, String>? =
        """{"number":"03020","route":"AVE","origin":"Madrid","destination":"Barcelona","delay":240,"delay_source":"estimate","next_stop":"Zaragoza"}""" to
            """{"stops":[{"name":"Madrid","time":1796886240},{"name":"Zaragoza","time":1796891040}]}"""

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun model(store: MemoryKeyValues, pro: Boolean = true) = TripLogModel(store, isPro = { pro }, trainNow = { _, _ -> train }, clock = { now })

    @Test
    fun withoutProNothingIsLogged() = runTest(dispatcher) {
        val store = MemoryKeyValues()
        assertFalse(model(store, pro = false).toggle("03020"))
        advanceUntilIdle()
        assertNull(store.get(Trips.STORE_KEY))
    }

    @Test
    fun aTapStartsTheTripAndAnotherEndsIt() = runTest(dispatcher) {
        val store = MemoryKeyValues()
        val m = model(store)
        assertTrue(m.toggle("03020"))
        advanceUntilIdle()
        assertEquals(setOf("3020"), m.active.value)
        val logged = Trips.parse(store.get(Trips.STORE_KEY))
        assertEquals("AVE 3020", logged.single()["label"])
        now += 60_000
        assertTrue(m.toggle("3020"))
        assertEquals(emptySet<String>(), m.active.value)
        assertNotNull(Trips.parse(store.get(Trips.STORE_KEY)).single()["endedAt"])
    }

    @Test
    fun aTripInProgressIsFollowedAndOneLoggedElsewhereIsKept() = runTest(dispatcher) {
        val store = MemoryKeyValues()
        val m = model(store)
        m.toggle("03020")
        advanceUntilIdle()
        // The WebView app logs another train meanwhile, straight into the stored log.
        val other = """{"id":"x","day":"2026-12-10","trainNo":"9999","label":"MD 9999","origin":"A","destination":"B","schedArr":null,"stops":[],"lastDelayMin":null,"maxDelayMin":null,"arrDelayMin":null,"estimated":true,"how":"manual","startedAt":1,"lastSeen":1,"endedAt":5}"""
        val mine = store.get(Trips.STORE_KEY)!!
        store.set(Trips.STORE_KEY, mine.replace("\"trips\":[", "\"trips\":[$other,"))
        // The train arrives: no next stop.
        now += 3_600_000
        train = """{"number":"03020","delay":120,"delay_source":"renfe"}""" to "{}"
        m.track()
        val trips = Trips.parse(store.get(Trips.STORE_KEY))
        assertEquals(listOf("9999", "03020"), trips.map { it["trainNo"] })
        assertEquals(2.0, trips[1]["arrDelayMin"])
        assertEquals(emptySet<String>(), m.active.value)
    }
}
