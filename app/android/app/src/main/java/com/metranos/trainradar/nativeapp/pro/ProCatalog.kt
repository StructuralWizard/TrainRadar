package com.metranos.trainradar.nativeapp.pro

/** What a Play product is to the app (web/js/config.js `products`, `kind`). */
enum class ProductKind { SUBSCRIPTION, LIFETIME, TIP }

/**
 * A Google Play product, as web/js/config.js lists it: [pro] products unlock
 * Pro, [sell] false ones still do for whoever has them but aren't offered.
 */
data class ProProduct(val id: String, val kind: ProductKind, val pro: Boolean = false, val sell: Boolean = true)

/**
 * The products the WebView app already sells (Play Console ids, unchanged):
 * the same list, so both apps ask Play about the same purchases and a Pro
 * bought in one is Pro in the other. ProCatalogTest checks it against
 * web/js/config.js.
 */
object ProCatalog {
    val PRODUCTS: List<ProProduct> = listOf(
        ProProduct("pro_yearly", ProductKind.SUBSCRIPTION, pro = true),
        // The first, monthly plan: still Pro, no longer sold.
        ProProduct("pro_monthly", ProductKind.SUBSCRIPTION, pro = true, sell = false),
        // "Pro for life": one-time, acknowledged, never consumed.
        ProProduct("pro_lifetime", ProductKind.LIFETIME, pro = true),
        ProProduct("tip_small", ProductKind.TIP),
        ProProduct("tip_medium", ProductKind.TIP),
        ProProduct("tip_large", ProductKind.TIP),
    )

    /** web/js/favourites.js FREE_LIMIT: favourites kept without Pro. */
    const val FREE_FAVOURITES = 2

    fun byId(id: String, products: List<ProProduct> = PRODUCTS): ProProduct? = products.firstOrNull { it.id == id }
}
