package com.metranos.trainradar.nativeapp.history

import org.json.JSONObject

/** What the history screen is about: a train (with its line, when known) or a station. */
data class HistoryView(
    val station: Boolean,
    /** The station's id, or the train's number. */
    val id: String,
    val title: String,
    val line: String? = null,
    val product: String? = null,
    val days: Int = History.FREE_DAYS,
)

enum class HistoryState { LOADING, ERROR, OK }

data class HistoryUi(val view: HistoryView, val state: HistoryState, val series: List<DayPoint> = emptyList(), val runs: List<PastRun> = emptyList())

/**
 * The history screen's requests (web/main.js renderHistory): [get] reads an
 * address's text, or throws. Answers are kept for the screen's life, as the
 * web's HistoryApi does per page; a failed one is asked again next time.
 */
class HistoryModel(private val base: String, private val get: (url: String) -> String) {
    private val cache = HashMap<String, JSONObject>()

    private fun fetch(kind: String, id: String, days: Int): JSONObject {
        val url = History.url(base, kind, id, days)
        synchronized(cache) { cache[url] }?.let { return it }
        val o = JSONObject(get(url))
        synchronized(cache) { cache[url] = o }
        return o
    }

    /** A line's last week, for the box on a train's sheet; null when it can't be read or says too little. Blocking. */
    fun teaser(line: String, product: String?): History.Summary? =
        runCatching { History.summarize(fetch("line", line, History.TEASER_DAYS).optJSONArray("days"), product) }.getOrNull()

    /** Blocking: call off the main thread. */
    fun load(v: HistoryView): HistoryUi = try {
        if (v.station) {
            HistoryUi(v, HistoryState.OK, History.dailySeries(fetch("station", v.id, v.days).optJSONArray("days")))
        } else {
            // A train found by number (not on the map): its line from its runs.
            val runs = History.runs(fetch("train", v.id, v.days).optJSONArray("runs"))
            val last = runs.lastOrNull()
            val line = v.line ?: last?.line
            val product = v.product ?: last?.product
            val days = line?.let { fetch("line", it, v.days).optJSONArray("days") }
            HistoryUi(v.copy(product = product), HistoryState.OK, History.dailySeries(days, product), runs)
        }
    } catch (e: Exception) {
        HistoryUi(v, HistoryState.ERROR)
    }
}
