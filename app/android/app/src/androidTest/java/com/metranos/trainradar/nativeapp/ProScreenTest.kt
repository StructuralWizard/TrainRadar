package com.metranos.trainradar.nativeapp

import android.content.Context
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import com.metranos.trainradar.nativeapp.pro.Launch
import com.metranos.trainradar.nativeapp.pro.MemoryEntitlementStore
import com.metranos.trainradar.nativeapp.pro.PlayProduct
import com.metranos.trainradar.nativeapp.pro.PlayPurchase
import com.metranos.trainradar.nativeapp.pro.PlayStore
import com.metranos.trainradar.nativeapp.pro.Pro
import com.metranos.trainradar.nativeapp.pro.ProActivity
import com.metranos.trainradar.nativeapp.pro.ProCatalog
import com.metranos.trainradar.nativeapp.pro.ProFeature
import com.metranos.trainradar.nativeapp.pro.ProProduct
import com.metranos.trainradar.nativeapp.pro.PurchaseHost
import com.metranos.trainradar.nativeapp.pro.PurchaseState
import com.metranos.trainradar.nativeapp.pro.PurchaseUpdate
import com.metranos.trainradar.nativeapp.ui.NativeMapActivity
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Pro screen (step N5) with a stand-in for Google Play: it opens, a
 * gated feature is shown first, Subscribe asks for Play's purchase sheet, and
 * Radi cheers when Play reports Pro. Nothing is bought: the stand-in only
 * records the sheet it was asked for, and the real `pro-entitlement` isn't
 * touched.
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class ProScreenTest {
    @get:org.junit.Rule
    val compose = createEmptyComposeRule()

    private val play = StandInPlay()

    @Before
    fun standIn() {
        Pro.reset()
        Pro.storeFactory = { play }
        Pro.cacheFactory = { MemoryEntitlementStore() }
    }

    @After
    fun real() {
        Pro.reset()
    }

    private fun shown(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun opensAndAsksForThePurchaseSheet() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ActivityScenario.launch<ProActivity>(ProActivity.intent(context, "en", ProFeature.REPLAY)).use {
            compose.waitUntil(10_000) { shown("pro-buy") }
            compose.onNodeWithTag("pro-screen").assertExists()
            compose.onNodeWithTag("pro-feature-asked").assertExists()
            compose.onNodeWithTag("pro-radi").assertExists()
            compose.onNodeWithTag("pro-buy").performScrollTo().performClick()
            compose.waitUntil(5_000) { play.sheets.isNotEmpty() }
            assertEquals(listOf("pro_yearly"), play.sheets)
            // Play reports the purchase (the stand-in; nothing is charged): Pro, Radi's yay.
            runBlocking { play.complete(PlayPurchase(listOf("pro_yearly"), PurchaseState.PURCHASED, "t", false, true)) }
            compose.waitUntil(5_000) { shown("pro-radi-yay") }
            compose.onNodeWithTag("pro-manage").assertExists()
            assertEquals(listOf("t"), play.acknowledged)
        }
    }

    /** More's "TrainRadar Pro" row (step N4's hook, set by Pro.installMore) opens this screen. */
    @Test
    fun moreOpensTheProScreen() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val args = "{\"country\":\"es\",\"live\":\"rt/\",\"status\":false,\"data\":\"data/\",\"remote\":\"\",\"lang\":\"en\",\"lon\":-3.7,\"lat\":40.2,\"zoom\":5.2}"
        ActivityScenario.launch<NativeMapActivity>(NativeMapActivity.intent(context, args)!!).use {
            compose.waitUntil(30_000) { shown("native-more") }
            compose.onNodeWithTag("native-more").performClick()
            compose.waitUntil(10_000) { shown("more-pro") }
            compose.onNodeWithTag("more-pro").performScrollTo().performClick()
            compose.waitUntil(10_000) { shown("pro-screen") }
            compose.waitUntil(10_000) { shown("pro-buy") }
            assertEquals(emptyList<String>(), play.sheets)
        }
    }

    /** Google Play's stand-in: sells the catalogue, records sheets, never charges. */
    class StandInPlay : PlayStore {
        private val listed = mutableListOf<PlayPurchase>()
        val sheets = mutableListOf<String>()
        val acknowledged = mutableListOf<String>()
        override val updates = MutableSharedFlow<PurchaseUpdate>(extraBufferCapacity = 4)

        override suspend fun connect() = true
        override suspend fun purchases(): List<PlayPurchase> = listed.toList()
        override suspend fun products(products: List<ProProduct>) = ProCatalog.PRODUCTS.map { PlayProduct(it.id, it.id, "9,99 €", true) }
        override suspend fun acknowledge(token: String): Boolean {
            acknowledged += token
            return true
        }
        override suspend fun consume(token: String) = true
        override fun launch(host: PurchaseHost, id: String): Launch {
            sheets += id
            return Launch.Launched
        }

        suspend fun complete(p: PlayPurchase) {
            listed += p
            updates.emit(PurchaseUpdate(PurchaseUpdate.Result.OK, listOf(p)))
        }
    }
}
