package com.metranos.trainradar.nativeapp.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metranos.trainradar.nativeapp.live.LiveFeed
import com.metranos.trainradar.nativeapp.live.LiveTrain
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext

/** What the native map shows. */
data class LiveUiState(
    val trains: List<LiveTrain> = emptyList(),
    /** When the trains last changed (ms), 0 before the first. */
    val updatedAtMs: Long = 0,
    val loading: Boolean = true,
    /** The last read failed; the screen says it is trying again. */
    val offline: Boolean = false,
)

/**
 * Polls the live feeds while the screen is visible (the flow stops 5 s
 * after the last collector goes, as the web app stops when its tab is
 * hidden), every 10 s, backing off after failures.
 */
class LiveMapViewModel(
    private val feed: LiveFeed,
    private val clock: () -> Long = System::currentTimeMillis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    val state: StateFlow<LiveUiState> = flow {
        var s = LiveUiState()
        var failures = 0
        while (true) {
            try {
                val snap = withContext(io) { feed.poll(clock()) }
                failures = 0
                s = if (snap != null) {
                    LiveUiState(snap.trains, snap.updatedAtMs, loading = false, offline = false)
                } else {
                    s.copy(offline = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failures++
                s = s.copy(loading = false, offline = true)
            }
            emit(s)
            delay(nextDelayMs(failures))
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LiveUiState())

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
