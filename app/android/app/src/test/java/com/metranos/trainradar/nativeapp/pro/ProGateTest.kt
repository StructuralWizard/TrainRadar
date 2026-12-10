package com.metranos.trainradar.nativeapp.pro

import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** How native screens ask about Pro, and ask for it. */
class ProGateTest {
    private val asked = mutableListOf<ProFeature?>()
    private val entitlement = MutableStateFlow(Entitlement.NONE)
    private val gate: ProGate = EntitlementGate(entitlement) { asked += it }

    @Test
    fun freeAsksForTheUpgradeNamingTheFeature() {
        assertFalse(gate.isPro())
        assertFalse(gate.require(ProFeature.REPLAY))
        assertEquals(listOf<ProFeature?>(ProFeature.REPLAY), asked)
        assertEquals(ProCatalog.FREE_FAVOURITES, gate.favouriteLimit())
    }

    @Test
    fun proGoesAhead() {
        entitlement.value = Entitlement(true, EntitlementState.ACTIVE, 1)
        assertTrue(gate.isPro())
        assertTrue(gate.require(ProFeature.COMMUTE))
        assertTrue("no upgrade screen", asked.isEmpty())
        assertEquals(Int.MAX_VALUE, gate.favouriteLimit())
    }

    @Test
    fun followsTheEntitlement() {
        assertFalse(gate.require(ProFeature.TRIPS))
        // Bought (or restored, or a pending purchase confirmed).
        entitlement.value = Entitlement(true, EntitlementState.LIFETIME, 2, lifetime = true)
        assertTrue(gate.require(ProFeature.TRIPS))
        // Refunded.
        entitlement.value = Entitlement(false, EntitlementState.EXPIRED, 3)
        assertFalse(gate.require(ProFeature.TRIPS))
        assertEquals(listOf<ProFeature?>(ProFeature.TRIPS, ProFeature.TRIPS), asked)
    }

    @Test
    fun theMoreSheetOpensTheProScreen() {
        gate.open()
        entitlement.value = Entitlement(true, EntitlementState.ACTIVE, 1)
        gate.open(ProFeature.WIDGET)
        assertEquals(listOf(null, ProFeature.WIDGET), asked)
    }

    @Test
    fun offlineTheCachedAnswerHolds() = kotlinx.coroutines.test.runTest {
        val cache = MemoryEntitlementStore("""{"pro":true,"state":"active","checkedAt":1000}""")
        val scope = kotlinx.coroutines.CoroutineScope(backgroundScope.coroutineContext)
        val billing = ProBilling(FakePlayStore(reachable = false), cache, scope, now = { 1000 + 86_400_000L })
        val g = EntitlementGate(billing.entitlement) { asked += it }
        assertTrue(g.require(ProFeature.ALERTS))
    }

    @Test
    fun featuresByName() {
        assertEquals(ProFeature.HISTORY, ProFeature.of("HISTORY"))
        assertEquals(null, ProFeature.of("nope"))
        assertEquals(null, ProFeature.of(null))
    }
}
