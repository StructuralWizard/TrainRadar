package com.metranos.trainradar.nativeapp.pro

import org.json.JSONObject

/**
 * Pro's states, with web/js/entitlement.js's names (the cache and the
 * `proState_<key>` texts use them): lifetime, active, cancelled (paid up, not
 * renewing), expired (was Pro, Play no longer lists it: lapsed or refunded),
 * none, offline (Pro from the cache, Play not reachable).
 */
enum class EntitlementState(val key: String) {
    NONE("none"),
    ACTIVE("active"),
    CANCELLED("cancelled"),
    EXPIRED("expired"),
    OFFLINE("offline"),
    LIFETIME("lifetime"),
    ;

    companion object {
        fun of(key: String?): EntitlementState = entries.firstOrNull { it.key == key } ?: NONE
    }
}

/**
 * entitlement.decide()'s result, and the cache both apps keep in the
 * `pro-entitlement` key of Capacitor's preferences: the same JSON
 * (`{"pro":true,"state":"active","checkedAt":…}`, `"lifetime":true` for Pro
 * for life), so the WebView app, the native app, the widgets and the delay
 * alerts all read one answer.
 */
data class Entitlement(val pro: Boolean, val state: EntitlementState, val checkedAt: Long, val lifetime: Boolean = false) {
    /** JSON.stringify(decide(…)): the same keys, in the same order. */
    fun toJson(): String = buildString {
        append("{\"pro\":").append(pro)
        append(",\"state\":\"").append(state.key).append('"')
        append(",\"checkedAt\":").append(checkedAt)
        if (lifetime) append(",\"lifetime\":true")
        append('}')
    }

    companion object {
        val NONE = Entitlement(false, EntitlementState.NONE, 0)

        /** entitlement.js parseCache: null unless `pro` is a boolean and `checkedAt` a number. */
        fun parseCache(json: String?): Entitlement? {
            if (json.isNullOrBlank()) return null
            return try {
                val o = JSONObject(json)
                val pro = o.opt("pro") as? Boolean ?: return null
                val at = o.opt("checkedAt") as? Number ?: return null
                val d = at.toDouble()
                if (d.isNaN() || d.isInfinite()) return null
                Entitlement(pro, EntitlementState.of(o.optString("state", "")), at.toLong(), o.optBoolean("lifetime", false))
            } catch (e: Exception) {
                null
            }
        }
    }
}

/**
 * What Play said just now about Pro (billing.js proStatus): [owned] a Pro
 * product, [renewing] a subscription that will renew, [lifetime] Pro for
 * life. [pending] is a purchase Play hasn't confirmed yet (paid in cash, say):
 * not Pro, and not kept in the cache, only shown.
 */
data class PlayStatus(val owned: Boolean, val renewing: Boolean = false, val lifetime: Boolean = false, val pending: Boolean = false) {
    companion object {
        /** From the purchases Play lists. Only confirmed (purchased) ones count. */
        fun of(purchases: List<PlayPurchase>, products: List<ProProduct> = ProCatalog.PRODUCTS): PlayStatus {
            var owned = false
            var renewing = false
            var lifetime = false
            var pending = false
            for (p in purchases) {
                val pro = p.products.mapNotNull { ProCatalog.byId(it, products) }.filter { it.pro }
                if (pro.isEmpty()) continue
                when (p.state) {
                    PurchaseState.PURCHASED -> {
                        owned = true
                        if (pro.any { it.kind == ProductKind.LIFETIME }) lifetime = true
                        if (pro.any { it.kind == ProductKind.SUBSCRIPTION } && p.autoRenewing) renewing = true
                    }
                    PurchaseState.PENDING -> pending = true
                    PurchaseState.UNSPECIFIED -> Unit
                }
            }
            return PlayStatus(owned, renewing, lifetime, pending && !owned)
        }
    }
}

/**
 * web/js/entitlement.js, unchanged. The app is open source, with no accounts
 * and no server: Google Play is the only source of truth, read on the phone,
 * and its last answer is kept so Pro works offline.
 *
 * Play lists a subscription while it's active, in its grace period, or
 * cancelled with time left; not once it's on hold, paused, expired or
 * refunded. So: listed → Pro; not listed while Play answered → not Pro; Play
 * not reachable → the cached answer, for [OFFLINE_DAYS] ([OFFLINE_LIFETIME_DAYS]
 * for Pro for life).
 */
object Entitlements {
    const val OFFLINE_DAYS = 7
    const val OFFLINE_LIFETIME_DAYS = 30
    private const val DAY = 86_400_000L

    /** [play]: Play's answer now, or null when it couldn't be asked; [cache]: the last result. */
    fun decide(play: PlayStatus?, cache: Entitlement?, now: Long): Entitlement {
        if (play != null) {
            if (play.lifetime) return Entitlement(true, EntitlementState.LIFETIME, now, lifetime = true)
            if (play.owned) return Entitlement(true, if (play.renewing) EntitlementState.ACTIVE else EntitlementState.CANCELLED, now)
            return Entitlement(false, if (cache?.pro == true) EntitlementState.EXPIRED else EntitlementState.NONE, now)
        }
        val days = if (cache?.lifetime == true) OFFLINE_LIFETIME_DAYS else OFFLINE_DAYS
        if (cache != null && cache.pro && now - cache.checkedAt <= days * DAY) {
            return if (cache.lifetime) {
                Entitlement(true, EntitlementState.LIFETIME, cache.checkedAt, lifetime = true)
            } else {
                Entitlement(true, EntitlementState.OFFLINE, cache.checkedAt)
            }
        }
        return Entitlement(false, if (cache?.pro == true) EntitlementState.EXPIRED else EntitlementState.NONE, cache?.checkedAt ?: 0)
    }
}
