package com.metranos.trainradar.nativeapp.notices

import org.json.JSONObject
import java.time.LocalDate

/** The notices history's state (main.js noticesHist): the day shown, the first day there is, and that day's notices. */
data class NoticesHistoryUi(
    val day: LocalDate,
    val min: LocalDate,
    val max: LocalDate,
    val state: State = State.LOADING,
    val notices: List<Notice> = emptyList(),
) {
    enum class State { LOADING, OK, ERROR }
}

/** What an address answered: its text, or that it isn't there (404), or that it couldn't be read. */
sealed interface Fetched {
    data class Text(val text: String) : Fetched
    data object Missing : Fetched
    data object Failed : Fetched
}

/**
 * Notices history (TrainRadar Pro; web/main.js openNoticesHistory): the
 * operator's notices the recorder saw on a past day, from the files the
 * replay's recorder writes next to the live feeds. The same two requests
 * the WebView app makes: `notices/first.json` and `notices/<day>.json`.
 */
object NoticesHistory {
    /** Where the recorder's files are for a live base ("…/rt/" → "…/"; web replay.js replayRoot); "" when there is none. */
    fun root(liveBase: String): String = if (liveBase.startsWith("https://")) liveBase.replace(Regex("rt/?$"), "") else ""

    fun firstUrl(root: String) = "${root}notices/first.json"

    fun dayUrl(root: String, day: LocalDate) = "${root}notices/$day.json"

    /** `{"day":"2026-11-12"}`: the first day with notices, or null. */
    fun firstDay(text: String?): LocalDate? = runCatching { LocalDate.parse(JSONObject(text ?: return null).optString("day")) }.getOrNull()

    /** A day's file: `{v, day, notices: […]}`, the notices as the engine gives them. */
    fun notices(text: String): List<Notice> {
        val a = runCatching { JSONObject(text).optJSONArray("notices") }.getOrNull() ?: return emptyList()
        return Notices.parse(a.toString())
    }

    /** The state after a day's file was asked for: a day without a file has no notices; anything else unread is an error. */
    fun loaded(ui: NoticesHistoryUi, got: Fetched): NoticesHistoryUi = when (got) {
        is Fetched.Text -> ui.copy(state = NoticesHistoryUi.State.OK, notices = notices(got.text))
        Fetched.Missing -> ui.copy(state = NoticesHistoryUi.State.OK, notices = emptyList())
        Fetched.Failed -> ui.copy(state = NoticesHistoryUi.State.ERROR, notices = emptyList())
    }

    /** Another day, kept between the first day and today. */
    fun onDay(ui: NoticesHistoryUi, day: LocalDate): NoticesHistoryUi =
        ui.copy(day = day.coerceIn(ui.min, ui.max), state = NoticesHistoryUi.State.LOADING, notices = emptyList())
}

/**
 * What the notices panel needs for the history: [get] reads an address
 * (off the main thread), [pro] says whether Pro is on now, [onPro] opens
 * the Pro screen, [since] is the build's first day ("2026-11-04") until
 * the server says its own.
 */
class NoticesHistorySource(val root: String, val since: String, val pro: () -> Boolean, val onPro: () -> Unit, val get: (url: String) -> Fetched)
