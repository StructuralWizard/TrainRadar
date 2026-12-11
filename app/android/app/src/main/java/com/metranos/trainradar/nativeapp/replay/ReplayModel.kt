package com.metranos.trainradar.nativeapp.replay

import com.metranos.trainradar.nativeapp.ui.MapTrain
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The replay as the screen shows it: the moment, the controls' state and the trains then. */
data class ReplayUi(
    val tMs: Long,
    val playing: Boolean = false,
    val speed: Int = 60,
    /** The first moment with data (ms), once the server said. */
    val sinceMs: Long? = null,
    val trains: List<MapTrain> = emptyList(),
    /** Trains 5 minutes late or more then. */
    val late: Int = 0,
    /** The moment's trains have been read at least once. */
    val loaded: Boolean = false,
)

/**
 * The replay's controller (web/main.js startReplay, setReplayTime,
 * tickReplay, drawReplay): it opens an hour back, paused; the time never
 * goes before the first data or past a minute ago; playing advances it by
 * the speed and stops at the end.
 */
class ReplayModel(
    private val scope: CoroutineScope,
    private val data: ReplayData,
    private val now: () -> Long = System::currentTimeMillis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _ui = MutableStateFlow(ReplayUi(now() - 3_600_000))
    val ui: StateFlow<ReplayUi> = _ui
    private var drawing: Job? = null
    private var playing: Job? = null

    fun start() {
        draw()
        scope.launch {
            val first = withContext(io) { data.first() } ?: return@launch
            var since = first
            var t = _ui.value.tMs
            if (t < since) {
                // Recording began part-way through that hour: start at its first frame.
                since = withContext(io) { data.hour(Replay.hourId(first))?.frames?.firstOrNull()?.first }?.let { (it * 1000).toLong() } ?: since
                t = since
            }
            _ui.value = _ui.value.copy(sinceMs = since, tMs = maxOf(_ui.value.tMs, t))
            draw()
        }
    }

    private fun max() = now() - 60_000

    fun setTime(ms: Long) {
        val t = ms.coerceAtMost(max()).coerceAtLeast(_ui.value.sinceMs ?: 0)
        val stopped = _ui.value.playing && t >= max()
        _ui.value = _ui.value.copy(tMs = t, playing = _ui.value.playing && !stopped)
        if (stopped) playing?.cancel()
        draw()
    }

    fun step(forward: Boolean) = setTime(_ui.value.tMs + if (forward) Replay.STEP_MS else -Replay.STEP_MS)

    fun setSpeed(x: Int) {
        if (x in Replay.SPEEDS) _ui.value = _ui.value.copy(speed = x)
    }

    fun togglePlay() {
        val on = !_ui.value.playing
        _ui.value = _ui.value.copy(playing = on)
        playing?.cancel()
        if (!on) return
        playing = scope.launch {
            while (_ui.value.playing) {
                delay(TICK_MS)
                val u = _ui.value
                val t = minOf(u.tMs + TICK_MS * u.speed, max())
                if (t == u.tMs) {
                    _ui.value = u.copy(playing = false)
                    break
                }
                _ui.value = _ui.value.copy(tMs = t)
                draw()
            }
        }
    }

    /** The trains at the moment shown: the latest moment wins when one is still being read. */
    private fun draw() {
        if (drawing?.isActive == true) {
            again = true
            return
        }
        drawing = scope.launch {
            do {
                again = false
                val t = _ui.value.tMs
                val trains = withContext(io) { runCatching { data.at(t) }.getOrDefault(emptyList()) }
                _ui.value = _ui.value.copy(trains = trains.map(Replay::mapTrain), late = trains.count { (it.delay ?: 0) >= 300 }, loaded = true)
            } while (again)
        }
    }

    private var again = false

    fun close() {
        playing?.cancel()
        drawing?.cancel()
    }

    companion object {
        /** A few redraws a second, as the web. */
        const val TICK_MS = 200L
    }
}
