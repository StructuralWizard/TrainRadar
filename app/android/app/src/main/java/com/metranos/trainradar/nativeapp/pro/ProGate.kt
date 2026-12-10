package com.metranos.trainradar.nativeapp.pro

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.flow.StateFlow

/**
 * What Pro unlocks, as the Pro screen lists it (web/js/ui.js settingsPanel):
 * [textKey] is the line's text. A gated screen names its feature when it asks
 * for the upgrade, and the Pro screen shows that line first.
 */
enum class ProFeature(val textKey: String) {
    FAVOURITES("proFavourites"),
    SHORTCUTS("proShortcuts"),
    TRIPS("proTrips"),
    ALERTS("proAlerts"),
    WIDGET("proWidget"),
    HISTORY("proHistory"),
    COMMUTE("proCommute"),
    REPLAY("proReplay"),
    NOTICES("proNotices"),
    ;

    companion object {
        fun of(name: String?): ProFeature? = entries.firstOrNull { it.name == name }
    }
}

/**
 * The one way native screens ask about Pro (commutes, My trips, replay, the
 * More sheet's Pro card…):
 *
 * ```
 * val gate = rememberProGate(lang)
 * val pro by gate.collectPro()
 * Button(onClick = { if (gate.require(ProFeature.REPLAY)) openReplay() }) { … }
 * ```
 *
 * Pro comes from Play's answer, or the cached one offline (the same as the
 * WebView app's: one purchase, one entitlement).
 */
interface ProGate {
    /** Pro now, with its state; follows Play's answers. */
    val entitlement: StateFlow<Entitlement>

    fun isPro(): Boolean = entitlement.value.pro

    /**
     * For a gated action: true with Pro (go ahead); without, opens the Pro
     * screen with [feature] first and returns false.
     */
    fun require(feature: ProFeature): Boolean

    /** Opens the Pro screen (the More sheet's Pro card); [feature] shown first when given. */
    fun open(feature: ProFeature? = null)

    /** How many favourites can be kept (web: favLimit()). */
    fun favouriteLimit(): Int = if (isPro()) Int.MAX_VALUE else ProCatalog.FREE_FAVOURITES
}

/** [ProGate] over an entitlement; [upgrade] opens the Pro screen. */
class EntitlementGate(
    override val entitlement: StateFlow<Entitlement>,
    private val upgrade: (ProFeature?) -> Unit,
) : ProGate {
    override fun require(feature: ProFeature): Boolean {
        if (isPro()) return true
        upgrade(feature)
        return false
    }

    override fun open(feature: ProFeature?) = upgrade(feature)
}

/** Pro or not, as Compose state. */
@Composable
fun ProGate.collectPro(): State<Boolean> {
    val e = entitlement.collectAsState()
    return remember(e) { derivedStateOf { e.value.pro } }
}

/**
 * The app's [ProGate] for a screen in [lang] (the web's language code). Play
 * is asked again each time the screen resumes, as the WebView app does.
 */
@Composable
fun rememberProGate(lang: String): ProGate {
    val context = LocalContext.current
    val gate = remember(lang) { Pro.gate(context, lang) }
    LifecycleResumeEffect(gate) {
        Pro.billing(context).refreshAsync()
        onPauseOrDispose { }
    }
    return gate
}

/** [EntitlementStore] on Capacitor's preferences: the WebView app's own `pro-entitlement`. */
class CapacitorEntitlementStore(context: Context) : EntitlementStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun read(): String? = prefs.getString(KEY, null)

    override fun write(json: String) {
        prefs.edit().putString(KEY, json).apply()
    }

    companion object {
        /** @capacitor/preferences' file (AlertsWorker.PREFS). */
        const val PREFS = "CapacitorStorage"

        /** web/js/billing.js ENTITLEMENT_KEY. */
        const val KEY = "pro-entitlement"
    }
}

/** For tests and previews. */
class MemoryEntitlementStore(var json: String? = null) : EntitlementStore {
    override fun read(): String? = json

    override fun write(json: String) {
        this.json = json
    }
}
