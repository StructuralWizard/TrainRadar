package com.metranos.trainradar.nativeapp.pro

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow

/**
 * Google Play as the tests need it: what it lists, what it sells, what was
 * acknowledged, consumed and asked for. No purchase is ever made: [complete]
 * plays the part of Play's sheet reporting one.
 */
class FakePlayStore(
    var reachable: Boolean = true,
    purchases: List<PlayPurchase> = emptyList(),
    var catalogue: List<PlayProduct>? = ProCatalog.PRODUCTS.map { PlayProduct(it.id, it.id, PRICES[it.id], true) },
) : PlayStore {
    val listed = purchases.toMutableList()
    val acknowledged = mutableListOf<String>()
    val consumed = mutableListOf<String>()
    /** The purchase sheets asked for. */
    val sheets = mutableListOf<String>()
    var launchResult: Launch = Launch.Launched
    var productQueries = 0

    private val _updates = MutableSharedFlow<PurchaseUpdate>(extraBufferCapacity = 8)
    override val updates: Flow<PurchaseUpdate> = _updates

    override suspend fun connect() = reachable

    override suspend fun purchases(): List<PlayPurchase>? = if (reachable) listed.toList() else null

    override suspend fun products(products: List<ProProduct>): List<PlayProduct>? {
        productQueries++
        return if (reachable) catalogue else null
    }

    override suspend fun acknowledge(token: String): Boolean {
        acknowledged += token
        listed.replaceAll { if (it.token == token) it.copy(acknowledged = true) else it }
        return true
    }

    override suspend fun consume(token: String): Boolean {
        consumed += token
        listed.removeAll { it.token == token }
        return true
    }

    override fun launch(host: PurchaseHost, id: String): Launch {
        sheets += id
        return launchResult
    }

    /** Play's sheet reports [p] (it's now listed too, as Play would). */
    suspend fun complete(p: PlayPurchase) {
        listed.removeAll { it.token == p.token }
        listed += p
        _updates.emit(PurchaseUpdate(PurchaseUpdate.Result.OK, listOf(p)))
    }

    suspend fun report(update: PurchaseUpdate) = _updates.emit(update)

    companion object {
        val PRICES = mapOf("pro_yearly" to "9,99 €", "pro_lifetime" to "24,99 €", "tip_small" to "1,99 €", "tip_medium" to "4,99 €", "tip_large" to "9,99 €")

        fun sub(token: String = "sub", state: PurchaseState = PurchaseState.PURCHASED, acknowledged: Boolean = true, renewing: Boolean = true, id: String = "pro_yearly") =
            PlayPurchase(listOf(id), state, token, acknowledged, renewing)

        fun lifetime(token: String = "life", state: PurchaseState = PurchaseState.PURCHASED, acknowledged: Boolean = true) =
            PlayPurchase(listOf("pro_lifetime"), state, token, acknowledged, false)

        fun tip(token: String = "tip", id: String = "tip_small") = PlayPurchase(listOf(id), PurchaseState.PURCHASED, token, false, false)
    }
}

object TestHost : PurchaseHost
