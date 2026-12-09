package com.metranos.trainradar.nativeapp.ui

import androidx.lifecycle.ViewModel
import com.metranos.trainradar.NativeTexts
import com.metranos.trainradar.nativeapp.live.DelayClass
import com.metranos.trainradar.nativeapp.live.LiveFeed
import com.metranos.trainradar.nativeapp.live.LiveTrain
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/** The text for a train's delay. */
fun delayText(cancelled: Boolean, delaySecs: Int?, tx: NativeTexts): String = when {
    cancelled -> tx.cancelled
    delaySecs == null -> tx.noData
    DelayClass.of(delaySecs) == DelayClass.ON_TIME -> tx.onTime
    else -> tx.late(delaySecs / 60)
}

/**
 * Spain's trains from the feeds' own GPS fixes (step N0): what the native map
 * shows when the engine's library can't load on a phone. Polls every 10 s
 * while the screen is visible, backing off after failures.
 */
class LiveMapViewModel(
    private val feed: LiveFeed,
    private val tx: NativeTexts,
    private val clock: () -> Long = System::currentTimeMillis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel(), TrainMapModel {
    private val _ui = MutableStateFlow(MapUi())
    private val _card = MutableStateFlow<TrainCard?>(null)
    override val ui: StateFlow<MapUi> = _ui
    override val card: StateFlow<TrainCard?> = _card
    private var trains: List<LiveTrain> = emptyList()
    private var selected: String? = null

    override fun select(key: String?) {
        selected = key
        _card.value = key?.let { k -> trains.firstOrNull { it.key == k }?.let(::cardOf) }
    }

    override suspend fun run() {
        var failures = 0
        while (true) {
            try {
                val snap = withContext(io) { feed.poll(clock()) }
                failures = 0
                if (snap != null) {
                    trains = snap.trains
                    _ui.value = MapUi(trains.map(::mapTrain), snap.updatedAtMs, loading = false, offline = false)
                    select(selected)
                } else {
                    _ui.value = _ui.value.copy(offline = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failures++
                _ui.value = _ui.value.copy(loading = false, offline = true)
            }
            delay(nextDelayMs(failures))
        }
    }

    private fun mapTrain(t: LiveTrain) = MapTrain(
        key = t.key,
        lat = t.lat,
        lon = t.lon,
        delayClass = t.delayClass,
        label = tx.train(t.number) + if (t.line.isNotEmpty()) " · ${t.line}" else "",
        detail = delayText(t.cancelled, t.delaySecs, tx),
    )

    private fun cardOf(t: LiveTrain) = TrainCard(
        title = tx.train(t.number) + if (t.line.isNotEmpty()) " · ${t.line}" else "",
        lines = listOfNotNull(delayText(t.cancelled, t.delaySecs, tx), t.platform?.let(tx::platform)),
    )

    companion object {
        const val MAX_DELAY_MS = 120_000L

        /** 10 s; after failures 20, 40, 80 s, then every 2 minutes. */
        fun nextDelayMs(failures: Int): Long {
            if (failures <= 0) return LiveFeed.STATUS_EVERY_MS
            val shift = failures.coerceAtMost(4)
            return (LiveFeed.STATUS_EVERY_MS shl shift).coerceAtMost(MAX_DELAY_MS)
        }
    }
}
