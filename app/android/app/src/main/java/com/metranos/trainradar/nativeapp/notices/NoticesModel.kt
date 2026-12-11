package com.metranos.trainradar.nativeapp.notices

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metranos.trainradar.nativeapp.sheets.Sheets
import com.metranos.trainradar.nativeapp.text.Format
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** What the notices and the delays list read from the map's engine (each call on its thread; null before it has loaded). */
interface NoticesData {
    suspend fun incidents(nowMs: Long): String?
    suspend fun upcoming(nowMs: Long): String?
    suspend fun stopped(nowMs: Long): String?
    suspend fun delayed(nowMs: Long, limit: Int): String?

    /** The delayed trains between two stations (a commute's), wherever they are; null when it can't be told. */
    suspend fun delayedBetween(nowMs: Long, limit: Int, from: String, to: String): String? = null

    /** A train's trainJson and tripJson, by what survives the engine reordering its trains; null when it's gone. */
    suspend fun train(tripId: String, number: String, nowMs: Long): Pair<String, String>?

    /** A feed's Last-Modified (ms) as status.json gave it, null when unknown. */
    fun modifiedMs(key: String): Long?
}

/** Where the read notices are kept: Android's shared preferences, as the WebView app keeps them. */
interface SeenStore {
    fun get(key: String): String?
    fun set(key: String, value: String)
}

/**
 * The WebView app's Capacitor Preferences (`CapacitorStorage`), which it
 * mirrors its `trainradar.noticesSeen.<country>` into (web/main.js), so a
 * notice read in one app is read in the other.
 */
class PrefsSeenStore(context: Context) : SeenStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun get(key: String): String? = prefs.getString(key, null)

    override fun set(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    companion object {
        const val PREFS = "CapacitorStorage"
    }
}

/** The notices panel's state. */
data class NoticesUi(
    val notices: List<Notice> = emptyList(),
    val upcoming: List<Notice> = emptyList(),
    val stopped: List<StoppedTrain> = emptyList(),
    /** The UK's notices file; null while loading (the UK only). */
    val uk: UkNotices? = null,
    /** The alerts feed's Last-Modified (ms). */
    val modifiedMs: Long? = null,
    val seen: NoticesSeen = NoticesSeen.NONE,
    /** The engine has been read once. */
    val loaded: Boolean = false,
) {
    /** The ids "Mark all as read" marks, and the badge counts. */
    fun ids(uk: Boolean): List<String> = if (uk) Notices.ukIds(this.uk) else Notices.ids(notices)

    fun unread(uk: Boolean): Int = seen.unread(ids(uk))
}

/** The delays-now list's state: the late trains in view, worst first. */
data class DelaysUi(
    val rows: List<DelayedRow> = emptyList(),
    val all: Boolean = false,
    val loaded: Boolean = false,
    /** The commute the list is kept to (its ends' ids), or null. */
    val only: Pair<String, String>? = null,
)

/**
 * Step N4's notices (main.js renderIncidents, the UK's loadUkIncidents) and
 * delays-now list (renderDelayedList) for the native map: read from the
 * engine while the screen is visible, the unread ones counted for the
 * badge; the UK's from its live bucket every 5 minutes. "Share a notice"
 * (notice.js) makes its message here.
 */
class NoticesModel(
    val country: String,
    private val data: NoticesData,
    private val store: SeenStore,
    /** Reads uk/rt/incidents.json (throws on failure); null where there is none. */
    private val ukFetch: ((Long) -> String)?,
    /** The country has live feeds (a timetable-only one has no notices yet). */
    val live: Boolean,
    private val fmt: Format?,
    private val site: String?,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    val uk: Boolean get() = country == "uk"

    /** No live data yet: "Notices for … will come with the live data". */
    val notYet: Boolean get() = !live && country != "es"

    val operator: String = Notices.operator(country)

    private val _notices = MutableStateFlow(NoticesUi(seen = readSeen()))
    private val _delays = MutableStateFlow(DelaysUi())
    private val _unread = MutableStateFlow(0)
    val notices: StateFlow<NoticesUi> = _notices
    val delays: StateFlow<DelaysUi> = _delays

    /** The badge: notices not marked as read. */
    val unread: StateFlow<Int> = _unread

    @Volatile
    private var delaysOpen = false

    @Volatile
    private var bounds: DoubleArray? = null

    /** The engine's whole delayed list, filtered again when the view moves. */
    @Volatile
    private var allDelayed: List<DelayedRow> = emptyList()

    private fun readSeen(): NoticesSeen = NoticesSeen.parse(runCatching { store.get(NoticesSeen.key(country)) }.getOrNull())

    private fun publish(n: NoticesUi) {
        _notices.value = n
        _unread.value = n.unread(uk)
    }

    /** Reads while the screen is visible; cancelled when it isn't. */
    suspend fun run() {
        if (notYet) return
        coroutineScope {
            launch {
                while (true) {
                    refreshNotices()
                    delay(NOTICES_EVERY_MS)
                }
            }
            if (uk && ukFetch != null) launch {
                while (true) {
                    refreshUk()
                    delay(UK_EVERY_MS)
                }
            }
            launch {
                while (true) {
                    if (delaysOpen) refreshDelays()
                    delay(DELAYS_EVERY_MS)
                }
            }
        }
    }

    /** The engine's notices now (and the read ones again: the WebView app may have marked some). */
    suspend fun refreshNotices() {
        val now = clock()
        val seen = readSeen()
        if (uk) {
            publish(_notices.value.copy(seen = seen))
            return
        }
        val incidents = data.incidents(now) ?: return publish(_notices.value.copy(seen = seen))
        val upcoming = data.upcoming(now)
        val stopped = data.stopped(now)
        publish(
            _notices.value.copy(
                notices = Notices.parse(incidents),
                upcoming = upcoming?.let(Notices::parse) ?: emptyList(),
                stopped = stopped?.let { s -> Notices.parseStopped(s, Sheets::trainTitle) } ?: emptyList(),
                modifiedMs = data.modifiedMs(ALERTS_FEED),
                seen = seen,
                loaded = true,
            ),
        )
    }

    /** The UK's notices file, read again (kept as it was when that fails). */
    suspend fun refreshUk() {
        val f = ukFetch ?: return
        try {
            val json = withContext(Dispatchers.IO) { f(clock()) }
            val doc = Notices.parseUk(json) ?: return
            publish(_notices.value.copy(uk = doc, seen = readSeen(), loaded = true))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Keep what we have (main.js loadUkIncidents).
        }
    }

    /** "Mark all as read": the notices shown now; how many were unread. */
    fun markAllRead(): Int {
        val n = _notices.value
        val ids = n.ids(uk)
        val count = n.seen.unread(ids)
        val seen = NoticesSeen.markAll(ids)
        runCatching { store.set(NoticesSeen.key(country), seen.toJson()) }
        publish(n.copy(seen = seen))
        return count
    }

    /** The delays list opened or closed: read while it is open. */
    fun setDelaysOpen(open: Boolean) {
        delaysOpen = open
        if (open) viewModelScope.launch { refreshDelays() } else _delays.value = _delays.value.copy(all = false)
    }

    fun showAllDelays() {
        _delays.value = _delays.value.copy(all = true)
    }

    /** The map's view [west, south, east, north]: the list follows it. */
    fun setBounds(b: DoubleArray?) {
        bounds = b
        if (delaysOpen && delaysOnly == null) _delays.value = _delays.value.copy(rows = DelaysNow.inView(allDelayed, b))
    }

    /** The Delays list's commute (web's delayed filter): its trains wherever they are; null for the trains in view. */
    private var delaysOnly: Pair<String, String>? = null

    fun setDelaysOnly(only: Pair<String, String>?) {
        delaysOnly = only
        _delays.value = _delays.value.copy(only = only, all = false)
        viewModelScope.launch { refreshDelays() }
    }

    suspend fun refreshDelays() {
        val only = delaysOnly
        if (only != null) {
            val rows = DelaysNow.parse(data.delayedBetween(clock(), 50, only.first, only.second) ?: "[]")
            if (delaysOnly == only) _delays.value = _delays.value.copy(rows = rows, loaded = true)
            return
        }
        val json = data.delayed(clock(), DelaysNow.ENGINE_LIMIT) ?: return
        allDelayed = DelaysNow.parse(json)
        _delays.value = _delays.value.copy(rows = DelaysNow.inView(allDelayed, bounds), loaded = true)
    }

    /** "Share a notice": the message and the train's link, or null when the train is gone. */
    suspend fun noticeMessage(tripId: String, number: String, kind: String): Pair<String, String>? {
        val f = fmt ?: return null
        val now = clock()
        val (infoJson, tripJson) = data.train(tripId, number, now) ?: return null
        val info = runCatching { JSONObject(infoJson) }.getOrNull() ?: return null
        val text = NoticeShare.text(f.tx, kind, info, Sheets.trainTitle(info), Sheets.tripStops(tripJson), now / 1000)
        val url = NoticeShare.url(site, info.optString("number").ifEmpty { number })
        return f.tx.t("noticeShare") to listOfNotNull(text, url).joinToString("\n")
    }

    companion object {
        /** The engine's alerts feed (feeds.js key), whose age the panel shows. */
        const val ALERTS_FEED = "alerts"
        const val NOTICES_EVERY_MS = 15_000L
        const val UK_EVERY_MS = 5 * 60_000L
        const val DELAYS_EVERY_MS = 5_000L
    }
}
