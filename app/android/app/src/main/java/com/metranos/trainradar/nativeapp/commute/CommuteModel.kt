package com.metranos.trainradar.nativeapp.commute

import androidx.lifecycle.ViewModel
import com.metranos.trainradar.nativeapp.more.KeyValues
import com.metranos.trainradar.nativeapp.text.WebTexts
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The commutes and the last thing to say about them ("Commutes are TrainRadar Pro", "You already have 10…"). */
data class CommuteUi(val state: CommuteState = CommuteState(), val message: String? = null)

/**
 * Saved commutes on the native screens (step N5; web main.js setOrigin,
 * setDestination, the commute sheet's Swap and Delete). The stored text is
 * read again before each change, so one made in the WebView app meanwhile
 * isn't written over.
 */
class CommuteModel(
    private val store: KeyValues,
    country: String,
    private val tx: WebTexts,
    /** Commutes are Pro. */
    private val isPro: () -> Boolean,
    /** After a change is saved: the shortcuts and widgets read the same list. */
    private val onSaved: () -> Unit = {},
) : ViewModel() {
    private val key = Commutes.storeKey(country)
    private val _ui = MutableStateFlow(CommuteUi(Commutes.parse(store.get(key))))
    val ui: StateFlow<CommuteUi> = _ui

    /** Coming back to the screen: the WebView app may have changed them. */
    fun reload() {
        _ui.value = _ui.value.copy(state = Commutes.parse(store.get(key)))
    }

    private fun save(next: CommuteState, message: String? = null) {
        store.set(key, Commutes.serialize(next))
        _ui.value = CommuteUi(next, message)
        onSaved()
    }

    private fun gate(): Boolean {
        if (isPro()) return true
        _ui.value = _ui.value.copy(message = tx.t("favCommutePro"))
        return false
    }

    /** "I leave from here". */
    fun from(st: CommuteStation) {
        if (!gate()) return
        val next = Commutes.setOrigin(Commutes.parse(store.get(key)), st)
        save(next, tx.t("commuteDraft", "station" to st.name))
    }

    /** "I go here": true when the commute is the one in use now (added or already there). */
    fun to(st: CommuteStation): Boolean {
        if (!gate()) return false
        val r = Commutes.setDestination(Commutes.parse(store.get(key)), st)
        if (r.full) {
            _ui.value = _ui.value.copy(message = tx.t("commuteFull", "max" to Commutes.MAX))
            return false
        }
        if (!r.added) return false
        save(r.state)
        return true
    }

    /**
     * "Save to my commutes" on a journey: its trains saved on the commute
     * between its ends. The message says what happened; false without Pro
     * (the caller shows what Pro gives).
     */
    fun saveJourney(from: CommuteStation, to: CommuteStation, legs: List<Commutes.SaveLeg>, isoDay: Int): Boolean {
        if (!isPro()) return false
        val r = Commutes.saveJourney(Commutes.parse(store.get(key)), from, to, Commutes.journeyToSave(legs, isoDay))
        when {
            r.full -> _ui.value = _ui.value.copy(message = tx.t("jFull", "n" to Commutes.MAX))
            r.added -> save(r.state, tx.t("jSavedOk", "from" to from.name, "to" to to.name))
        }
        return true
    }

    fun select(i: Int) = save(Commutes.select(Commutes.parse(store.get(key)), i))

    /** The saved journey's days, reminder or one alert changed (Pro: the alerts are Pro's). */
    fun updateJourney(days: List<Int>? = null, remind: Int? = null, notify: Pair<String, Boolean>? = null) =
        save(Commutes.updateJourney(Commutes.parse(store.get(key)), days, remind, notify))

    fun forgetJourney() = save(Commutes.removeJourney(Commutes.parse(store.get(key))))

    fun swap() = save(Commutes.swapActive(Commutes.parse(store.get(key))))

    fun remove() = save(Commutes.removeActive(Commutes.parse(store.get(key))))

    /** The message was read. */
    fun seen() {
        _ui.value = _ui.value.copy(message = null)
    }
}
