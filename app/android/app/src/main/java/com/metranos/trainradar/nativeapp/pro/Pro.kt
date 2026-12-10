package com.metranos.trainradar.nativeapp.pro

import android.content.Context
import android.content.Intent
import androidx.annotation.VisibleForTesting
import com.metranos.trainradar.nativeapp.more.MorePro
import com.metranos.trainradar.nativeapp.more.ProEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * The app process's one [ProBilling] (one Play connection, one answer for
 * every native screen) and the [ProGate]s over it.
 */
object Pro {
    /** The store: Google Play; a test build's tests put a fake here before opening a screen. */
    @VisibleForTesting
    @Volatile
    var storeFactory: (Context) -> PlayStore = { GooglePlayStore(it) }

    /** Where the answer is kept: the WebView app's `pro-entitlement`; tests use memory. */
    @VisibleForTesting
    @Volatile
    var cacheFactory: (Context) -> EntitlementStore = { CapacitorEntitlementStore(it) }

    @Volatile
    private var instance: ProBilling? = null

    /** The process's billing, started (Play asked once) on first use. */
    fun billing(context: Context): ProBilling = instance ?: synchronized(this) {
        instance ?: run {
            val app = context.applicationContext
            ProBilling(storeFactory(app), cacheFactory(app), CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate))
                .also { instance = it }
        }
    }.also { it.start() }

    /** A gate whose upgrade opens [ProActivity] in [lang]. */
    fun gate(context: Context, lang: String): ProGate {
        val app = context.applicationContext
        return EntitlementGate(billing(context).entitlement) { feature ->
            val intent = ProActivity.intent(app, lang, feature).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            app.startActivity(intent)
        }
    }

    /**
     * Gives More (step N4) its Pro row: Pro now and the Pro screen. Called
     * once when the native app starts, before More can open; Play is asked
     * only when More first asks whether Pro is on.
     */
    fun installMore() {
        if (MorePro.entry != null) return
        MorePro.entry = ProEntry(
            isPro = { ctx -> billing(ctx).entitlement.value.pro },
            open = { act, lang -> act.startActivity(ProActivity.intent(act, lang)) },
        )
    }

    /** Forgets the billing (tests, after swapping the factories). */
    @VisibleForTesting
    fun reset() = synchronized(this) { instance = null }
}
