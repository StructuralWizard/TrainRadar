package com.metranos.trainradar.nativeapp.trips

import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metranos.trainradar.nativeapp.more.Js
import com.metranos.trainradar.nativeapp.more.JsObject
import com.metranos.trainradar.nativeapp.more.KeyValues
import com.metranos.trainradar.nativeapp.more.Trips
import com.metranos.trainradar.nativeapp.text.WebTexts
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * "I'm on this train" (Pro; web main.js tripButton, logTrip, trackTrips):
 * a trip is started or ended from a train's sheet, and the trips in
 * progress are followed while the screen is open. The log is the WebView
 * app's (`trips`); it is read again before every change, so a trip logged
 * or deleted there meanwhile isn't lost.
 */
class TripLogModel(
    private val store: KeyValues,
    private val isPro: () -> Boolean,
    /** A train's `trainJson` and `tripJson` now, by its number (and its trip id where known); null when it isn't on the map. */
    private val trainNow: suspend (number: String, tripId: String?) -> Pair<String, String>?,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private val _active = MutableStateFlow(activeIn(read()))
    /** The numbers (no leading zeros) of the trains being logged. */
    val active: StateFlow<Set<String>> = _active

    private fun read() = Trips.parse(store.get(Trips.STORE_KEY))

    private fun activeIn(trips: List<JsObject>) = trips.filter { !Js.truthy(it["endedAt"]) }.map { TripLog.num(it["trainNo"]) }.toSet()

    private fun save(trips: List<JsObject>) {
        store.set(Trips.STORE_KEY, Trips.serialize(trips))
        _active.value = activeIn(trips)
    }

    /** Coming back to the screen: the WebView app may have changed the log. */
    fun reload() {
        _active.value = activeIn(read())
    }

    @Suppress("UNCHECKED_CAST")
    private fun obj(json: String?): JsObject? = Js.parseOrNull(json) as? JsObject

    /** The button on a train's sheet. False without Pro (the caller shows what Pro gives). */
    fun toggle(number: String, tripId: String? = null): Boolean {
        if (!isPro()) return false
        val trips = read()
        if (TripLog.active(trips, number) != null) {
            save(TripLog.stop(trips, number, clock().toDouble()))
            return true
        }
        viewModelScope.launch {
            val (info, route) = trainNow(number, tripId) ?: return@launch
            val i = obj(info) ?: return@launch
            // Read again: this ran after a wait.
            val now = read()
            val next = TripLog.start(now, i, obj(route), clock().toDouble())
            if (next !== now) save(next)
        }
        return true
    }

    /**
     * "Am I on this train?" is sure (main.js: logged by itself, Pro): the
     * trip starts as if its button had been tapped, marked "onboard"; not
     * when that train's trip is already in progress.
     */
    fun auto(number: String, tripId: String?) {
        if (!isPro() || number.isEmpty() || TripLog.active(read(), number) != null) return
        viewModelScope.launch {
            val (info, route) = trainNow(number, tripId?.ifEmpty { null }) ?: return@launch
            val i = obj(info) ?: return@launch
            val now = read()
            val next = TripLog.start(now, i, obj(route), clock().toDouble(), "onboard")
            if (next !== now) save(next)
        }
    }

    /** Follow the trips in progress (the caller calls this every 15 s or so). */
    suspend fun track() {
        if (!isPro() || _active.value.isEmpty()) return
        val before = read()
        val live = HashMap<String, JsObject?>()
        for (t in before) {
            if (Js.truthy(t["endedAt"])) continue
            val no = t["trainNo"] as? String ?: continue
            live[no] = trainNow(no, null)?.first?.let(::obj)
        }
        // The log may have changed while the trains were asked for.
        val trips = read()
        val now = clock().toDouble()
        var changed = false
        val next = trips.map { t ->
            val no = t["trainNo"] as? String
            if (Js.truthy(t["endedAt"]) || no == null || no !in live) return@map t
            val u = TripLog.update(t, live[no], now)
            if (u !== t && TripLog.changed(t, u)) changed = true
            u
        }
        if (changed) save(next)
    }

    companion object {
        /** How often the trips in progress are followed (main.js trackTrips). */
        const val TRACK_MS = 15_000L
    }
}

/** For a train's sheet: which trains are being logged, whether Pro is there, and the button's tap. */
class TripLogHooks(val active: Set<String>, val pro: Boolean, val onToggle: (number: String, tripId: String) -> Unit)

val LocalTripLog = compositionLocalOf<TripLogHooks?> { null }

/** "I'm on this train" / "Logging this trip · stop" on a train's sheet; "(Pro)" without it. */
@Composable
fun TripChip(number: String, tripId: String, tx: WebTexts) {
    val h = LocalTripLog.current ?: return
    // A train with no number (London's Underground) can't be followed in the log, which keeps a train by its number.
    if (TripLog.num(number).isEmpty()) return
    val on = TripLog.num(number) in h.active
    FilterChip(
        selected = on,
        onClick = { h.onToggle(number, tripId) },
        label = { Text(tx.t(if (on) "tripOn" else if (h.pro) "tripStart" else "tripStartPro"), maxLines = 1, softWrap = false) },
        modifier = Modifier.testTag("trip-btn"),
    )
}
