package com.metranos.trainradar.nativeapp.reports

import androidx.compose.runtime.compositionLocalOf
import org.json.JSONObject

/**
 * Which of London's stations are step-free (web main.js loadStepFree,
 * reports.js stepFreeState): TfL's lift flag (Underground, DLR and trams;
 * the UK live bucket's stepfree.json `{s: {id: 1|0}}`) and, where several
 * travellers agree, their answer (stepfree-reports.json `{on, s}`), which
 * comes first. National Rail's stations aren't known. Read-only here.
 */
class StepFree(
    /** Reads a file of the UK live bucket by name with its cache-busting query (throws on failure). */
    private val fetch: (String) -> String,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    @Volatile
    private var tfl: Map<String, Int> = emptyMap()

    @Volatile
    private var travellers: Map<String, Int> = emptyMap()
    private var tflAt = 0L
    private var travellersAt = 0L

    /** Read what is due (TfL's every six hours, travellers' every five minutes); call off the main thread. */
    fun refresh() {
        val now = clock()
        if (tflAt == 0L || now - tflAt >= TFL_EVERY_MS) {
            tflAt = now
            runCatching { parse(fetch("stepfree.json?t=${now / 3_600_000}")) }.getOrNull()?.let { tfl = it }
        }
        if (travellersAt == 0L || now - travellersAt >= TRAVELLERS_EVERY_MS) {
            travellersAt = now
            runCatching { parse(fetch("stepfree-reports.json?t=${now / 300_000}")) }.getOrNull()?.let { travellers = it }
        }
    }

    /** 1 (step-free), 0 (not) or null (not known), and who says so: travellers where they agree, else TfL. */
    fun state(id: String?): Pair<Int, String>? = state(id, tfl, travellers)

    /** For the planner's "Step-free" option. */
    fun of(id: String?): Int? = state(id)?.first

    companion object {
        const val TFL_EVERY_MS = 6 * 3_600_000L
        const val TRAVELLERS_EVERY_MS = 5 * 60_000L

        fun state(id: String?, tfl: Map<String, Int>, travellers: Map<String, Int>): Pair<Int, String>? {
            if (id == null) return null
            travellers[id]?.takeIf { it == 0 || it == 1 }?.let { return it to "travellers" }
            return tfl[id]?.takeIf { it == 0 || it == 1 }?.let { it to "tfl" }
        }

        /** `{s: {id: 1|0}}` → the map, anything else dropped. */
        fun parse(json: String): Map<String, Int>? {
            val s = runCatching { JSONObject(json).optJSONObject("s") }.getOrNull() ?: return null
            val out = HashMap<String, Int>()
            for (k in s.keys()) {
                val v = s.opt(k)
                if (v is Int && (v == 0 || v == 1)) out[k] = v
            }
            return out
        }

        /** The station sheet's line: the text's key (web i18n), or null when nothing is known. */
        fun lineKey(state: Pair<Int, String>?): String? = when {
            state == null -> null
            state.first == 1 -> if (state.second == "travellers") "stepFreeYesTravellers" else "stepFreeYes"
            else -> if (state.second == "travellers") "stepFreeNoTravellers" else "stepFreeNo"
        }
    }
}

/** The step-free data for the station sheet, null where there is none (not the UK). */
val LocalStepFree = compositionLocalOf<StepFree?> { null }
