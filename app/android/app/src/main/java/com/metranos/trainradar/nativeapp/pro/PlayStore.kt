package com.metranos.trainradar.nativeapp.pro

import kotlinx.coroutines.flow.Flow

/** Play's purchase states (Purchase.PurchaseState). */
enum class PurchaseState { PURCHASED, PENDING, UNSPECIFIED }

/** A purchase as Play lists it. */
data class PlayPurchase(
    val products: List<String>,
    val state: PurchaseState,
    val token: String,
    val acknowledged: Boolean = false,
    val autoRenewing: Boolean = false,
)

/** A product's localized title and price from Play; [canBuy] false when Play has no offer for it. */
data class PlayProduct(val id: String, val title: String?, val price: String?, val canBuy: Boolean)

/** What Play's purchase sheet opens over: the Android store unwraps its activity. */
interface PurchaseHost

/** The outcome of a purchase sheet, from Play's purchases listener. */
data class PurchaseUpdate(val result: Result, val purchases: List<PlayPurchase> = emptyList(), val message: String? = null) {
    enum class Result { OK, CANCELLED, ERROR }
}

/** Asking for the sheet: [LAUNCHED] (the outcome comes as a [PurchaseUpdate]), or why not. */
sealed interface Launch {
    data object Launched : Launch
    data object Unavailable : Launch
    data class Failed(val message: String) : Launch
}

/**
 * Google Play Billing as the Pro screen needs it, so the logic is tested
 * with a fake: [GooglePlayStore] is the real one.
 */
interface PlayStore {
    /** Connects to Play; false when it can't be reached (offline, no Play services). */
    suspend fun connect(): Boolean

    /** Every purchase Play lists (subscriptions and one-time); null when it couldn't answer. */
    suspend fun purchases(): List<PlayPurchase>?

    /** Titles and prices; null when Play failed. A product missing from Play Console is listed with canBuy false. */
    suspend fun products(products: List<ProProduct>): List<PlayProduct>?

    /** Acknowledges a Pro purchase (else Play refunds it after three days). */
    suspend fun acknowledge(token: String): Boolean

    /** Consumes a tip, so it can be given again. */
    suspend fun consume(token: String): Boolean

    /** Opens Play's purchase sheet for [id] over [host]. Needs [products] first. */
    fun launch(host: PurchaseHost, id: String): Launch

    /** Purchase sheets' outcomes. */
    val updates: Flow<PurchaseUpdate>
}
