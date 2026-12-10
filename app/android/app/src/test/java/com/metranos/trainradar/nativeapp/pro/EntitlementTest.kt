package com.metranos.trainradar.nativeapp.pro

import com.metranos.trainradar.nativeapp.pro.Entitlements.OFFLINE_DAYS
import com.metranos.trainradar.nativeapp.pro.Entitlements.OFFLINE_LIFETIME_DAYS
import com.metranos.trainradar.nativeapp.pro.Entitlements.decide
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** web/js/pro.test.mjs's entitlement cases, ported, and the states the native screens show. */
class EntitlementTest {
    private val day = 86_400_000L
    private fun play(owned: Boolean, renewing: Boolean = false, lifetime: Boolean = false) = PlayStatus(owned, renewing, lifetime)

    @Test
    fun noneActiveCancelledExpiredOfflineRestore() {
        var e = decide(play(false), null, 0)
        assertEquals(Entitlement(false, EntitlementState.NONE, 0), e)
        e = decide(play(true, renewing = true), e, 1000)
        assertEquals(EntitlementState.ACTIVE, e.state)
        assertTrue(e.pro)
        // Grace period: Play still lists it, renewing.
        assertEquals(EntitlementState.ACTIVE, decide(play(true, renewing = true), e, 2000).state)
        // Cancelled but paid up: still Pro.
        val c = decide(play(true), e, 3000)
        assertEquals(true to EntitlementState.CANCELLED, c.pro to c.state)
        // On hold / expired: Play no longer lists it.
        val x = decide(play(false), c, 4000)
        assertEquals(false to EntitlementState.EXPIRED, x.pro to x.state)
        // Offline: the cached Pro holds for OFFLINE_DAYS, then lapses.
        assertEquals(Entitlement(true, EntitlementState.OFFLINE, 1000), decide(null, e, 1000 + OFFLINE_DAYS * day))
        assertFalse(decide(null, e, 1001 + OFFLINE_DAYS * day).pro)
        assertFalse(decide(null, null, 5).pro)
        // New install: no cache, Play lists the purchase after restore → Pro.
        assertTrue(decide(play(true, renewing = true), null, 9).pro)
    }

    @Test
    fun proForLifeTrustedThirtyDaysOfflineAndRefundRemovesIt() {
        val e = decide(play(true, lifetime = true), null, 1000)
        assertEquals(Entitlement(true, EntitlementState.LIFETIME, 1000, lifetime = true), e)
        assertEquals(EntitlementState.LIFETIME, decide(play(true, renewing = true, lifetime = true), null, 5).state)
        assertTrue(decide(null, e, 1000 + 20 * day).pro)
        assertEquals(EntitlementState.LIFETIME, decide(null, e, 1000 + 20 * day).state)
        assertFalse(decide(null, e, 1001 + OFFLINE_LIFETIME_DAYS * day).pro)
        // Refunded: Play no longer lists it.
        val r = decide(play(false), e, 2000)
        assertEquals(false to EntitlementState.EXPIRED, r.pro to r.state)
    }

    /** The cache is the WebView app's: the same JSON both ways. */
    @Test
    fun cacheIsTheWebViewAppsJson() {
        val web = """{"pro":true,"state":"active","checkedAt":1765000000000}"""
        val e = Entitlement.parseCache(web)!!
        assertEquals(Entitlement(true, EntitlementState.ACTIVE, 1765000000000), e)
        assertEquals(web, e.toJson())
        val life = """{"pro":true,"state":"lifetime","checkedAt":1765000000000,"lifetime":true}"""
        assertEquals(life, Entitlement.parseCache(life)!!.toJson())
        assertEquals("""{"pro":false,"state":"none","checkedAt":7}""", Entitlement(false, EntitlementState.NONE, 7).toJson())
        for (bad in listOf(null, "", "{bad", """{"pro":"yes","checkedAt":1}""", """{"pro":true}""", """{"pro":true,"checkedAt":"x"}""", "null")) {
            assertNull(bad, Entitlement.parseCache(bad))
        }
    }

    @Test
    fun playStatusFromPurchases() {
        // none
        assertEquals(PlayStatus(false), PlayStatus.of(emptyList()))
        // pending: not Pro, shown as pending
        assertEquals(PlayStatus(false, pending = true), PlayStatus.of(listOf(FakePlayStore.lifetime(state = PurchaseState.PENDING))))
        // purchased: yearly renewing, the old monthly plan, Pro for life
        assertEquals(PlayStatus(true, renewing = true), PlayStatus.of(listOf(FakePlayStore.sub())))
        assertEquals(PlayStatus(true, renewing = false), PlayStatus.of(listOf(FakePlayStore.sub(id = "pro_monthly", renewing = false))))
        assertEquals(PlayStatus(true, lifetime = true), PlayStatus.of(listOf(FakePlayStore.lifetime())))
        // a pending purchase beside an owned one: owned wins
        assertEquals(PlayStatus(true, renewing = true), PlayStatus.of(listOf(FakePlayStore.sub(), FakePlayStore.lifetime(state = PurchaseState.PENDING))))
        // tips and unknown products unlock nothing
        assertEquals(PlayStatus(false), PlayStatus.of(listOf(FakePlayStore.tip(), PlayPurchase(listOf("other"), PurchaseState.PURCHASED, "o"))))
        assertEquals(PlayStatus(false), PlayStatus.of(listOf(FakePlayStore.sub(state = PurchaseState.UNSPECIFIED))))
    }
}
