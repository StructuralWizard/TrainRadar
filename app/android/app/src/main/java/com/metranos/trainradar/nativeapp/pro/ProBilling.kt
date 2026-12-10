package com.metranos.trainradar.nativeapp.pro

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Where the last answer is kept: Capacitor's `pro-entitlement`, shared with the WebView app. */
interface EntitlementStore {
    fun read(): String?
    fun write(json: String)
}

/** A product on the Pro screen: Play's title and price (billing.js catalogue()). */
data class Offer(val product: ProProduct, val title: String?, val price: String?, val canBuy: Boolean)

/** What the Pro screen says after an action. */
sealed interface ProMessage {
    /** A Pro purchase went through ("proThanks"). */
    data object Thanks : ProMessage
    /** A tip went through ("tipThanks"). */
    data object TipThanks : ProMessage
    /** Play has no offer for it now ("proUnavailable"). */
    data object Unavailable : ProMessage
    /** The sheet couldn't open or Play failed ("proError"). */
    data class Error(val why: String) : ProMessage
}

/**
 * The Pro screen's state. [catalogue] is null while Play is being asked and
 * empty when it can't be (the screen says so instead of waiting). [unlocked]
 * turns true when Pro comes on while the app is open (bought, restored, or a
 * pending purchase confirmed): Radi's yay.
 */
data class ProState(
    val entitlement: Entitlement,
    val pending: Boolean = false,
    val catalogue: List<Offer>? = null,
    val message: ProMessage? = null,
    val unlocked: Boolean = false,
) {
    val pro: Boolean get() = entitlement.pro

    fun offer(id: String): Offer? = catalogue?.firstOrNull { it.product.id == id }

    /** The yearly subscription, the one sold. */
    val subscription: Offer? get() = catalogue?.firstOrNull { it.product.kind == ProductKind.SUBSCRIPTION && it.product.sell }

    val lifetime: Offer? get() = catalogue?.firstOrNull { it.product.kind == ProductKind.LIFETIME }

    val tips: List<Offer> get() = catalogue.orEmpty().filter { it.product.kind == ProductKind.TIP && it.canBuy }
}

/**
 * The native app's Play Billing (web/js/billing.js and main.js's
 * refreshEntitlement, ported). The same products, the same rules, the same
 * cache: Play is asked at start and on resume, purchases are acknowledged
 * (Pro) or consumed (tips) on the phone as the WebView app does, and the
 * answer is written to `pro-entitlement` where the WebView app, the widgets
 * and the delay alerts read it. Purchases are Play's, so whichever app made
 * one, the other finds it with no second purchase and no second restore.
 */
class ProBilling(
    private val store: PlayStore,
    private val cache: EntitlementStore,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    private val products: List<ProProduct> = ProCatalog.PRODUCTS,
) {
    private val _state = MutableStateFlow(ProState(Entitlements.decide(null, Entitlement.parseCache(cache.read()), now())))
    val state: StateFlow<ProState> = _state.asStateFlow()

    private val _entitlement = MutableStateFlow(_state.value.entitlement)

    /** Pro or not, for [ProGate]: the cached answer until Play's comes. */
    val entitlement: StateFlow<Entitlement> = _entitlement.asStateFlow()

    private val lock = Mutex()
    private var started = false

    /** Listens for purchase sheets and asks Play once. Idempotent. */
    fun start() {
        if (started) return
        started = true
        scope.launch { store.updates.collect { onUpdate(it) } }
        refreshAsync()
    }

    fun refreshAsync() {
        scope.launch { refresh() }
    }

    /**
     * Asks Play (start, resume, "Restore purchases"): finishes what's
     * unfinished, reads the catalogue if it isn't there, decides Pro and keeps
     * the answer.
     */
    suspend fun refresh() = lock.withLock {
        val connected = store.connect()
        val purchases = if (connected) store.purchases() else null
        if (purchases != null) finish(purchases)
        if (!connected) {
            if (_state.value.catalogue == null) _state.update { it.copy(catalogue = emptyList()) }
        } else if (_state.value.catalogue.isNullOrEmpty()) {
            val listed = store.products(products)
            _state.update { it.copy(catalogue = listed?.let(::offers) ?: emptyList()) }
        }
        apply(purchases?.let { PlayStatus.of(it, products) })
    }

    /** Restores purchases: with Play Billing that's asking Play again. */
    suspend fun restore() = refresh()

    /** Opens Play's sheet for [id]. Its outcome comes through the store's updates. */
    suspend fun buy(host: PurchaseHost, id: String): Launch {
        _state.update { it.copy(message = null) }
        if (_state.value.offer(id)?.canBuy != true) refresh()
        val launch = if (_state.value.offer(id)?.canBuy == true) store.launch(host, id) else Launch.Unavailable
        when (launch) {
            is Launch.Failed -> _state.update { it.copy(message = ProMessage.Error(launch.message)) }
            Launch.Unavailable -> _state.update { it.copy(message = ProMessage.Unavailable) }
            Launch.Launched -> Unit
        }
        return launch
    }

    /** The message has been read. */
    fun clearMessage() = _state.update { it.copy(message = null) }

    private suspend fun onUpdate(u: PurchaseUpdate) {
        when (u.result) {
            PurchaseUpdate.Result.CANCELLED -> return
            PurchaseUpdate.Result.ERROR -> {
                _state.update { it.copy(message = ProMessage.Error(u.message ?: "")) }
                return
            }
            PurchaseUpdate.Result.OK -> Unit
        }
        refresh()
        val boughtPro = u.purchases.any { p -> p.state == PurchaseState.PURCHASED && p.products.any { ProCatalog.byId(it, products)?.pro == true } }
        if (boughtPro && _state.value.pro) _state.update { it.copy(message = ProMessage.Thanks) }
    }

    /** billing.js `approved → finish()`: acknowledge Pro, consume tips; pending ones wait. */
    private suspend fun finish(purchases: List<PlayPurchase>) {
        for (p in purchases) {
            if (p.state != PurchaseState.PURCHASED) continue
            val kinds = p.products.mapNotNull { ProCatalog.byId(it, products) }
            if (kinds.any { it.kind == ProductKind.TIP }) {
                if (store.consume(p.token)) _state.update { it.copy(message = ProMessage.TipThanks) }
            } else if (kinds.any { it.pro } && !p.acknowledged) {
                store.acknowledge(p.token)
            }
        }
    }

    private fun offers(listed: List<PlayProduct>): List<Offer> = products.map { p ->
        val l = listed.firstOrNull { it.id == p.id }
        Offer(p, l?.title, l?.price, l?.canBuy == true)
    }

    private fun apply(play: PlayStatus?) {
        val before = _state.value
        val next = Entitlements.decide(play, Entitlement.parseCache(cache.read()) ?: before.entitlement.takeIf { it.checkedAt > 0 }, now())
        if (next.checkedAt != 0L) cache.write(next.toJson())
        _state.update {
            it.copy(
                entitlement = next,
                pending = play?.pending ?: it.pending,
                unlocked = it.unlocked || (!before.pro && next.pro),
            )
        }
        _entitlement.value = next
    }
}
