package com.metranos.trainradar.nativeapp.reports

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metranos.trainradar.nativeapp.text.Format
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject

/** What reports need from outside: the counts, one location fix, Play Integrity, the backend, the train. Each null or a failure when it can't. */
interface ReportsIo {
    /** `<live>reports.json`: `{on, trips: {trip: {kind: {n, last}}}}`. */
    suspend fun doc(): JSONObject?

    /** `<live>reports-stats.json`: how often counts were later confirmed. */
    suspend fun stats(): JSONObject?

    /** One precise fix in the foreground, or null when refused or it fails. Used for the check and dropped. */
    suspend fun fix(): ReportFix?

    /** A Play Integrity token for a nonce, or null. */
    suspend fun integrity(nonce: String): String?

    /** POST to the backend's `v1/reports[path]`; null on success, else why ("repeat", "HTTP 500"…). */
    suspend fun post(path: String, body: String): String?

    /** The train now: the engine's trainJson and tripJson, or null when it is gone. */
    suspend fun train(tripId: String, number: String, nowMs: Long): Pair<JSONObject, JSONObject?>?
}

/** The consent and the monthly token, kept where the WebView app keeps its copy (Capacitor Preferences). */
interface ReportsStore {
    var consent: Boolean

    /** `{"month","token"}` as the web writes it, or null. */
    var token: String?
}

/** A shown count on the train's sheet. */
data class CountRow(val kind: String, val text: String, val trust: String?, val canDispute: Boolean)

/** Reports on the open train's sheet (web main.js reportAction). */
data class ReportUi(
    val tripId: String = "",
    val counts: List<CountRow> = emptyList(),
    /** "Tell other travellers" is offered: the backend says reports are on, the train isn't cancelled, and this build can send. */
    val canReport: Boolean = false,
    /** The kinds to pick from are open. */
    val open: Boolean = false,
    val kinds: List<String> = emptyList(),
    val busy: Boolean = false,
    val msg: String = "",
    val canUndo: Boolean = false,
    /** The consent screen is up (Google Play's prominent disclosure): nothing is taken or sent before "Accept". */
    val askConsent: Boolean = false,
)

/**
 * Travellers' reports on the native train sheet (the UK). Reading the
 * counts is for everyone; sending needs the user's consent, a location fix
 * checked ON THE PHONE and dropped there, and a Play Integrity token.
 */
class ReportsModel(
    private val country: String,
    /** This build can send: the web app gave a reports backend. */
    private val sends: Boolean,
    private val io: ReportsIo,
    private val store: ReportsStore,
    private val fmt: Format,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: (Int) -> ByteArray = { n -> ByteArray(n).also { java.security.SecureRandom().nextBytes(it) } },
) : ViewModel() {
    private val _ui = MutableStateFlow(ReportUi())
    val ui: StateFlow<ReportUi> = _ui

    private val tx get() = fmt.tx
    private var doc: JSONObject? = null
    private var stats: JSONObject? = null
    private var statsAt = 0L
    private var number = ""
    private var polling: Job? = null
    private var afterConsent: (() -> Unit)? = null

    /** The last report sent, which "Undo" can take back for a minute. */
    private class Sent(val trip: String, val kind: String, val at: Long)

    private var lastSent: Sent? = null

    val offered: Boolean get() = country in Reports.COUNTRIES

    /** The train sheet shows this train: its counts, read again every 30 seconds while it stays open. */
    fun show(tripId: String, number: String) {
        if (!offered || tripId.isEmpty()) return
        if (_ui.value.tripId == tripId && polling?.isActive == true) return
        this.number = number
        _ui.value = ReportUi(tripId = tripId)
        polling?.cancel()
        polling = viewModelScope.launch {
            while (true) {
                io.doc()?.let { doc = it }
                if (doc?.optJSONObject("trips")?.length() ?: 0 > 0 && clock() - statsAt > STATS_EVERY_MS) {
                    statsAt = clock()
                    io.stats()?.let { stats = it }
                }
                refresh()
                delay(DOC_EVERY_MS)
            }
        }
    }

    fun hide() {
        polling?.cancel()
        polling = null
        _ui.value = ReportUi()
    }

    private suspend fun refresh() {
        val u = _ui.value
        if (u.tripId.isEmpty()) return
        val train = io.train(u.tripId, number, clock())
        val info = train?.first
        val counts = Reports.trainReports(doc, u.tripId).map { r ->
            val n = fmt.count(r.n.toLong())
            val resolved = Reports.resolved(r, info)
            val text = if (resolved) {
                tx.t("reportResolved_${r.kind}", "n" to n)
            } else {
                tx.t("reportCount_${r.kind}", "n" to n) + " · " + tx.t("reportLast", "age" to fmt.ago(maxOf(0.0, (clock() - r.last) / 1000.0)))
            }
            val trust = if (resolved) null else Reports.trustFor(stats, r.kind)?.let { (pct, min) ->
                if (min != null) tx.t("reportTrustEarlier", "pct" to pct, "min" to min) else tx.t("reportTrust", "pct" to pct)
            }
            CountRow(r.kind, text, trust, canDispute = !resolved)
        }
        val canSend = sends && doc?.optBoolean("on") == true && info != null && !info.optBoolean("canceled")
        _ui.value = _ui.value.copy(
            counts = counts.map { it.copy(canDispute = it.canDispute && canSend && store.consent) },
            // The backend takes a report by the train's number too (backend-reports rules.js).
            canReport = canSend && number.isNotEmpty(),
            kinds = Reports.KINDS.keys.toList(),
            canUndo = lastSent?.let { it.trip == u.tripId && clock() - it.at < Reports.UNDO_MS } ?: false,
        )
    }

    private fun say(text: String) {
        _ui.value = _ui.value.copy(msg = text)
    }

    private fun token(): String {
        val saved = Reports.parseToken(store.token)
        val tok = Reports.monthlyToken(saved, clock(), random)
        if (tok !== saved) store.token = Reports.tokenJson(tok)
        return tok.token
    }

    /** "Tell other travellers": the kinds open, after the consent screen the first time. */
    fun toggle() {
        val u = _ui.value
        if (!u.canReport) return
        if (!u.open && !store.consent) {
            afterConsent = { _ui.value = _ui.value.copy(open = true, msg = "") }
            _ui.value = u.copy(askConsent = true)
            return
        }
        _ui.value = u.copy(open = !u.open, msg = "")
    }

    /** The consent screen's answer. Only "Accept" stores consent; nothing was taken or sent before it. */
    fun consent(yes: Boolean) {
        _ui.value = _ui.value.copy(askConsent = false)
        val next = afterConsent
        afterConsent = null
        if (!yes) return
        store.consent = true
        next?.invoke()
    }

    /** A kind picked: the check on the phone, then the report. */
    fun pick(kind: String) {
        val u = _ui.value
        if (u.busy || !u.canReport || !store.consent || kind !in Reports.KINDS) return
        _ui.value = u.copy(busy = true, msg = tx.t("reportChecking"))
        viewModelScope.launch {
            try {
                val fix = io.fix()
                if (fix == null) {
                    say(tx.t("reportErrLocation"))
                    return@launch
                }
                val train = io.train(u.tripId, number, clock())
                val place = Reports.placeCheck(kind, fix, train?.first, train?.second, clock() / 1000)
                // The fix is dropped here: only the check's result goes on.
                val p = place.place
                if (p == null) {
                    say(tx.t(if (place.error == "accuracy") "reportErrAccuracy" else "reportErrWhere"))
                    return@launch
                }
                val b = ReportBody(country, u.tripId, number, kind, p.where, p.station, p.band, p.acc, clock(), token())
                val integrity = io.integrity(Reports.sha256b64(Reports.nonceText(b)))
                if (integrity == null) {
                    say(tx.t("reportErrSend", "why" to "Google Play"))
                    return@launch
                }
                val why = io.post("", Reports.bodyJson(b, integrity))
                if (why != null) {
                    say(if (why == "repeat") tx.t("reportErrRepeat") else tx.t("reportErrSend", "why" to why))
                    return@launch
                }
                lastSent = Sent(b.trip, kind, clock())
                _ui.value = _ui.value.copy(open = false, msg = tx.t("reportSent"), canUndo = true)
                // The Undo button goes after a minute.
                launch {
                    delay(Reports.UNDO_MS + 500)
                    if (_ui.value.tripId == b.trip) _ui.value = _ui.value.copy(canUndo = false)
                }
            } finally {
                _ui.value = _ui.value.copy(busy = false)
            }
        }
    }

    /** "Undo", within a minute of sending. */
    fun undo() {
        val sent = lastSent ?: return
        if (clock() - sent.at >= Reports.UNDO_MS) return
        lastSent = null
        _ui.value = _ui.value.copy(canUndo = false)
        viewModelScope.launch {
            val body = JSONObject().put("country", country).put("trip", sent.trip).put("kind", sent.kind).put("token", token()).toString()
            val why = io.post("/undo", body)
            say(if (why == null) tx.t("reportUndone") else tx.t("reportErrSend", "why" to why))
        }
    }

    /** "Not right?" on a shown count. */
    fun dispute(kind: String) {
        val u = _ui.value
        if (!u.canReport || !store.consent || kind !in Reports.KINDS) return
        viewModelScope.launch {
            val at = clock()
            val tok = token()
            val integrity = io.integrity(Reports.sha256b64(Reports.disputeNonce(country, u.tripId, kind, at, tok)))
            if (integrity == null) {
                say(tx.t("reportErrSend", "why" to "Google Play"))
                return@launch
            }
            val body = JSONObject().put("country", country).put("trip", u.tripId).put("kind", kind).put("at", at).put("token", tok).put("integrity", integrity).toString()
            val why = io.post("/dispute", body)
            say(if (why == null) tx.t("reportDisputed") else tx.t("reportErrSend", "why" to why))
        }
    }

    companion object {
        const val DOC_EVERY_MS = 30_000L
        const val STATS_EVERY_MS = 10 * 60_000L
    }
}
