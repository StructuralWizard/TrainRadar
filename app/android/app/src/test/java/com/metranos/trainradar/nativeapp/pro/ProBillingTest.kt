package com.metranos.trainradar.nativeapp.pro

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The native billing against a fake Play: the entitlement's states (none,
 * pending, purchased, refunded, restored), sharing the WebView app's cache,
 * finishing purchases, and the purchase sheet asked for (never completed).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ProBillingTest {
    private val day = 86_400_000L
    private var clock = 1_765_000_000_000L

    private fun TestScope.billing(play: FakePlayStore, cache: MemoryEntitlementStore = MemoryEntitlementStore()): ProBilling {
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        return ProBilling(play, cache, scope, now = { clock }).also { it.start() }
    }

    @Test
    fun none() = runTest {
        val cache = MemoryEntitlementStore()
        val b = billing(FakePlayStore(), cache)
        val s = b.state.value
        assertFalse(s.pro)
        assertEquals(EntitlementState.NONE, s.entitlement.state)
        assertFalse(s.pending)
        assertFalse(s.unlocked)
        // Play's answer is kept, as the WebView app keeps it.
        assertEquals("""{"pro":false,"state":"none","checkedAt":$clock}""", cache.json)
        // The catalogue: the yearly plan sold, the monthly one not; tips.
        assertEquals("pro_yearly", s.subscription?.product?.id)
        assertEquals("24,99 €", s.lifetime?.price)
        assertEquals(listOf("tip_small", "tip_medium", "tip_large"), s.tips.map { it.product.id })
    }

    @Test
    fun purchasedFromTheSheet() = runTest {
        val play = FakePlayStore()
        val cache = MemoryEntitlementStore()
        val b = billing(play, cache)
        assertEquals(Launch.Launched, b.buy(TestHost, "pro_yearly"))
        assertEquals("the purchase sheet is asked for", listOf("pro_yearly"), play.sheets)
        assertFalse("nothing changes until Play reports", b.state.value.pro)
        play.complete(FakePlayStore.sub(token = "t1", acknowledged = false))
        val s = b.state.value
        assertTrue(s.pro)
        assertEquals(EntitlementState.ACTIVE, s.entitlement.state)
        assertEquals("acknowledged on the phone, as billing.js does", listOf("t1"), play.acknowledged)
        assertTrue("Radi's yay", s.unlocked)
        assertEquals(ProMessage.Thanks, s.message)
        assertEquals("""{"pro":true,"state":"active","checkedAt":$clock}""", cache.json)
        assertTrue(b.entitlement.value.pro)
    }

    @Test
    fun pendingThenConfirmed() = runTest {
        val play = FakePlayStore()
        val b = billing(play)
        b.buy(TestHost, "pro_lifetime")
        play.complete(FakePlayStore.lifetime(token = "p", state = PurchaseState.PENDING, acknowledged = false))
        var s = b.state.value
        assertTrue(s.pending)
        assertFalse("pending isn't Pro", s.pro)
        assertTrue("a pending purchase isn't acknowledged", play.acknowledged.isEmpty())
        assertNull(s.message)
        assertFalse(s.unlocked)
        // Paid: Play reports it purchased.
        play.complete(FakePlayStore.lifetime(token = "p", acknowledged = false))
        s = b.state.value
        assertFalse(s.pending)
        assertTrue(s.pro)
        assertEquals(EntitlementState.LIFETIME, s.entitlement.state)
        assertEquals(listOf("p"), play.acknowledged)
        assertTrue(s.unlocked)
    }

    @Test
    fun refunded() = runTest {
        // Pro yesterday (cached); today Play no longer lists it.
        val cache = MemoryEntitlementStore("""{"pro":true,"state":"active","checkedAt":${clock - day}}""")
        val play = FakePlayStore(reachable = false)
        val b = billing(play, cache)
        assertTrue("offline, the cache holds", b.state.value.pro)
        assertEquals(EntitlementState.OFFLINE, b.state.value.entitlement.state)
        play.reachable = true
        b.refresh()
        val s = b.state.value
        assertFalse(s.pro)
        assertEquals(EntitlementState.EXPIRED, s.entitlement.state)
        assertEquals("""{"pro":false,"state":"expired","checkedAt":$clock}""", cache.json)
        assertFalse(b.entitlement.value.pro)
    }

    @Test
    fun lifetimeRefunded() = runTest {
        val cache = MemoryEntitlementStore("""{"pro":true,"state":"lifetime","checkedAt":${clock - 20 * day},"lifetime":true}""")
        val b = billing(FakePlayStore(), cache)
        assertEquals(EntitlementState.EXPIRED, b.state.value.entitlement.state)
        assertFalse(b.state.value.pro)
    }

    @Test
    fun restoredOnANewInstall() = runTest {
        // Bought before (in either app): no cache here, Play lists it.
        val cache = MemoryEntitlementStore()
        val b = billing(FakePlayStore(purchases = listOf(FakePlayStore.sub())), cache)
        val s = b.state.value
        assertTrue(s.pro)
        assertTrue("restored is unlocked too: Radi's yay", s.unlocked)
        assertEquals("""{"pro":true,"state":"active","checkedAt":$clock}""", cache.json)
    }

    @Test
    fun restoreAfterPlayWasUnreachable() = runTest {
        val play = FakePlayStore(reachable = false, purchases = listOf(FakePlayStore.lifetime()))
        val b = billing(play)
        assertFalse(b.state.value.pro)
        assertEquals("Play unreachable: the screen stops waiting", emptyList<Offer>(), b.state.value.catalogue)
        play.reachable = true
        b.restore()
        assertTrue(b.state.value.pro)
        assertEquals(EntitlementState.LIFETIME, b.state.value.entitlement.state)
        assertTrue("the catalogue is asked for again", b.state.value.catalogue!!.isNotEmpty())
    }

    /** Bought in the WebView app: its cache is read at once, and Play's answer agrees. */
    @Test
    fun sharedWithTheWebViewApp() = runTest {
        val web = """{"pro":true,"state":"cancelled","checkedAt":${clock - 2 * day}}"""
        val cache = MemoryEntitlementStore(web)
        val play = FakePlayStore(reachable = false, purchases = listOf(FakePlayStore.sub(renewing = false)))
        val b = billing(play, cache)
        assertTrue("before Play answers: the WebView app's answer", b.entitlement.value.pro)
        // Kept as the WebView app keeps it offline: Pro, checked when Play last answered.
        assertEquals("""{"pro":true,"state":"offline","checkedAt":${clock - 2 * day}}""", cache.json)
        play.reachable = true
        b.refresh()
        assertEquals(EntitlementState.CANCELLED, b.state.value.entitlement.state)
        assertTrue(play.acknowledged.isEmpty())
        assertTrue("no second purchase", play.sheets.isEmpty())
        // Offline beyond 7 days: no longer Pro, as the WebView app decides.
        clock += 8 * day
        play.reachable = false
        b.refresh()
        assertFalse(b.state.value.pro)
    }

    /** An unacknowledged purchase (the app closed before finishing) is acknowledged at start. */
    @Test
    fun unfinishedPurchasesAreFinishedAtStart() = runTest {
        val play = FakePlayStore(purchases = listOf(FakePlayStore.sub(token = "late", acknowledged = false), FakePlayStore.tip(token = "tp")))
        val b = billing(play)
        assertEquals(listOf("late"), play.acknowledged)
        assertEquals(listOf("tp"), play.consumed)
        assertEquals(ProMessage.TipThanks, b.state.value.message)
    }

    @Test
    fun tipsAreConsumedAndUnlockNothing() = runTest {
        val play = FakePlayStore()
        val b = billing(play)
        b.buy(TestHost, "tip_medium")
        play.complete(FakePlayStore.tip(token = "tm", id = "tip_medium"))
        assertEquals(listOf("tm"), play.consumed)
        assertFalse(b.state.value.pro)
        assertEquals(ProMessage.TipThanks, b.state.value.message)
        assertFalse(b.state.value.unlocked)
    }

    @Test
    fun cancelledSheetSaysNothingAnErrorSaysWhy() = runTest {
        val play = FakePlayStore()
        val b = billing(play)
        b.buy(TestHost, "pro_yearly")
        play.report(PurchaseUpdate(PurchaseUpdate.Result.CANCELLED))
        assertNull(b.state.value.message)
        play.report(PurchaseUpdate(PurchaseUpdate.Result.ERROR, message = "Play said no"))
        assertEquals(ProMessage.Error("Play said no"), b.state.value.message)
        play.launchResult = Launch.Failed("no sheet")
        assertEquals(Launch.Failed("no sheet"), b.buy(TestHost, "pro_yearly"))
        assertEquals(ProMessage.Error("no sheet"), b.state.value.message)
    }

    /** A product missing from Play Console doesn't block the others, and isn't sold. */
    @Test
    fun missingProductIsntSold() = runTest {
        val play = FakePlayStore()
        play.catalogue = play.catalogue!!.map { if (it.id == "tip_large" || it.id == "pro_lifetime") it.copy(canBuy = false, price = null) else it }
        val b = billing(play)
        assertEquals(listOf("tip_small", "tip_medium"), b.state.value.tips.map { it.product.id })
        assertEquals(Launch.Unavailable, b.buy(TestHost, "pro_lifetime"))
        assertEquals(ProMessage.Unavailable, b.state.value.message)
        assertTrue("no sheet for it", play.sheets.isEmpty())
        assertEquals(Launch.Launched, b.buy(TestHost, "pro_yearly"))
    }

    @Test
    fun startIsIdempotent() = runTest {
        val play = FakePlayStore()
        val b = billing(play)
        b.start()
        b.refresh()
        assertEquals("the catalogue is read once", 1, play.productQueries)
    }
}
