package com.metranos.trainradar.nativeapp.pro

import android.app.Activity
import android.content.Context
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.ConsumeParams
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/** The screen's activity, which Play's purchase sheet opens over. */
class ActivityHost(val activity: Activity) : PurchaseHost

/**
 * [PlayStore] on the Google Play Billing Library the app already has
 * (`com.android.billingclient:billing`, the version cordova-plugin-purchase
 * brings): one client for the app's process, pending purchases allowed for
 * one-time products as the WebView app's are, the service reconnected by
 * the library.
 */
class GooglePlayStore(context: Context) : PlayStore {
    private val _updates = MutableSharedFlow<PurchaseUpdate>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val updates: Flow<PurchaseUpdate> = _updates.asSharedFlow()

    private val details = ConcurrentHashMap<String, ProductDetails>()

    private val client: BillingClient = BillingClient.newBuilder(context.applicationContext)
        .setListener { result, purchases ->
            val update = when (result.responseCode) {
                BillingClient.BillingResponseCode.OK -> PurchaseUpdate(PurchaseUpdate.Result.OK, purchases.orEmpty().map(::toPlay))
                BillingClient.BillingResponseCode.USER_CANCELED -> PurchaseUpdate(PurchaseUpdate.Result.CANCELLED)
                // Already owned (bought in the other app, say): asking Play again shows it.
                BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> PurchaseUpdate(PurchaseUpdate.Result.OK)
                else -> PurchaseUpdate(PurchaseUpdate.Result.ERROR, message = describe(result))
            }
            _updates.tryEmit(update)
        }
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .enableAutoServiceReconnection()
        .build()

    override suspend fun connect(): Boolean {
        if (client.isReady) return true
        return suspendCancellableCoroutine { cont ->
            val done = AtomicBoolean(false)
            client.startConnection(object : BillingClientStateListener {
                override fun onBillingSetupFinished(result: BillingResult) {
                    if (done.compareAndSet(false, true)) cont.resume(result.responseCode == BillingClient.BillingResponseCode.OK)
                }

                override fun onBillingServiceDisconnected() {
                    if (done.compareAndSet(false, true)) cont.resume(false)
                }
            })
        }
    }

    override suspend fun purchases(): List<PlayPurchase>? {
        val subs = query(BillingClient.ProductType.SUBS) ?: return null
        val inapp = query(BillingClient.ProductType.INAPP) ?: return null
        return (subs + inapp).map(::toPlay)
    }

    private suspend fun query(type: String): List<Purchase>? = suspendCancellableCoroutine { cont ->
        client.queryPurchasesAsync(QueryPurchasesParams.newBuilder().setProductType(type).build()) { result, list ->
            cont.resume(if (result.responseCode == BillingClient.BillingResponseCode.OK) list else null)
        }
    }

    override suspend fun products(products: List<ProProduct>): List<PlayProduct>? {
        val subs = products.filter { it.kind == ProductKind.SUBSCRIPTION }
        val inapp = products.filter { it.kind != ProductKind.SUBSCRIPTION }
        val found = (queryDetails(subs, BillingClient.ProductType.SUBS) ?: return null) +
            (queryDetails(inapp, BillingClient.ProductType.INAPP) ?: return null)
        found.forEach { details[it.productId] = it }
        return products.map { p ->
            val d = details[p.id]
            val price = d?.let(::priceOf)
            PlayProduct(p.id, d?.title, price, d != null && buyable(d))
        }
    }

    private suspend fun queryDetails(products: List<ProProduct>, type: String): List<ProductDetails>? {
        if (products.isEmpty()) return emptyList()
        val params = QueryProductDetailsParams.newBuilder().setProductList(
            products.map { QueryProductDetailsParams.Product.newBuilder().setProductId(it.id).setProductType(type).build() },
        ).build()
        return suspendCancellableCoroutine { cont ->
            client.queryProductDetailsAsync(params) { result, found ->
                // Products missing from Play Console are "unfetched", not a failure.
                cont.resume(if (result.responseCode == BillingClient.BillingResponseCode.OK) found.productDetailsList else null)
            }
        }
    }

    override suspend fun acknowledge(token: String): Boolean = suspendCancellableCoroutine { cont ->
        client.acknowledgePurchase(AcknowledgePurchaseParams.newBuilder().setPurchaseToken(token).build()) { result ->
            cont.resume(result.responseCode == BillingClient.BillingResponseCode.OK)
        }
    }

    override suspend fun consume(token: String): Boolean = suspendCancellableCoroutine { cont ->
        client.consumeAsync(ConsumeParams.newBuilder().setPurchaseToken(token).build()) { result, _ ->
            cont.resume(result.responseCode == BillingClient.BillingResponseCode.OK)
        }
    }

    override fun launch(host: PurchaseHost, id: String): Launch {
        val d = details[id] ?: return Launch.Unavailable
        if (!buyable(d)) return Launch.Unavailable
        val activity = (host as? ActivityHost)?.activity ?: return Launch.Unavailable
        val product = BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(d)
        offerToken(d)?.let(product::setOfferToken)
        val params = BillingFlowParams.newBuilder().setProductDetailsParamsList(listOf(product.build())).build()
        val result = client.launchBillingFlow(activity, params)
        return if (result.responseCode == BillingClient.BillingResponseCode.OK) Launch.Launched else Launch.Failed(describe(result))
    }

    private fun describe(r: BillingResult) = r.debugMessage.ifBlank { "Play ${r.responseCode}" }

    private fun toPlay(p: Purchase) = PlayPurchase(
        products = p.products,
        state = when (p.purchaseState) {
            Purchase.PurchaseState.PURCHASED -> PurchaseState.PURCHASED
            Purchase.PurchaseState.PENDING -> PurchaseState.PENDING
            else -> PurchaseState.UNSPECIFIED
        },
        token = p.purchaseToken,
        acknowledged = p.isAcknowledged,
        autoRenewing = p.isAutoRenewing,
    )

    companion object {
        /** A subscription's base plan (else its first offer); a one-time product's first offer. */
        private fun subscriptionOffer(d: ProductDetails) =
            d.subscriptionOfferDetails?.let { offers -> offers.firstOrNull { it.offerId == null } ?: offers.firstOrNull() }

        private fun oneTimeOffer(d: ProductDetails) =
            d.oneTimePurchaseOfferDetailsList?.firstOrNull() ?: d.oneTimePurchaseOfferDetails

        /** A subscription needs an offer; a one-time product an offer or its price. */
        fun buyable(d: ProductDetails): Boolean =
            if (d.productType == BillingClient.ProductType.SUBS) subscriptionOffer(d) != null else oneTimeOffer(d) != null

        fun offerToken(d: ProductDetails): String? =
            if (d.productType == BillingClient.ProductType.SUBS) subscriptionOffer(d)?.offerToken else oneTimeOffer(d)?.offerToken

        /** As billing.js: the offer's first pricing phase, else the one-time price. */
        fun priceOf(d: ProductDetails): String? =
            if (d.productType == BillingClient.ProductType.SUBS) {
                subscriptionOffer(d)?.pricingPhases?.pricingPhaseList?.firstOrNull()?.formattedPrice
            } else {
                oneTimeOffer(d)?.formattedPrice
            }
    }
}
