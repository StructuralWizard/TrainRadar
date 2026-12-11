package com.metranos.trainradar.nativeapp.notices

import com.metranos.trainradar.nativeapp.text.Format
import com.metranos.trainradar.nativeapp.text.Format.Companion.roundHalfUp
import com.metranos.trainradar.nativeapp.text.WebTexts
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** A stop a notice names; [lat] and [lon] null when the stop isn't placed. */
/**
 * "My favourites" in the notices (web main.js mineNoticeFilter, its
 * favourite-stations part): a notice at one of these stations, by its id
 * or by its name (lower case, no accents: the feed's ids don't always match).
 */
class NoticesMine(val ids: Set<String>, names: Collection<String>, val lines: Set<String> = emptySet(), val commutes: Boolean = false) {
    private val names = names.map(com.metranos.trainradar.nativeapp.search.Places::fold).filter { it.isNotEmpty() }.toSet()

    /** Also a notice on a line a saved commute's trains run on ([lines]); [ids] then hold the stations between each commute's ends too. */
    fun about(n: Notice): Boolean = n.stops.any { it.id in ids || com.metranos.trainradar.nativeapp.search.Places.fold(it.name) in names } || n.lines.any { it in lines }

    fun only(list: List<Notice>): List<Notice> = list.filter(::about)
}

data class NoticeStop(val id: String, val name: String, val lat: Double?, val lon: Double?)

/**
 * One notice from the engine's incidentsJson (Renfe's alerts and other
 * operators'): feed text, shown as text only. [from] and [until]: unix
 * seconds, null when the feed doesn't say.
 */
data class Notice(
    val id: String?,
    val kind: String,
    val text: String,
    val lines: List<String>,
    val nucleos: List<String>,
    val stops: List<NoticeStop>,
    val from: Long?,
    val until: Long?,
)

/** An operator named by a UK notice (National Rail's code and name). */
data class UkOperator(val code: String, val name: String)

/** One of National Rail's notices (uk/rt/incidents.json, backend-uk/src/kb.js). */
data class UkNotice(
    val id: String?,
    val planned: Boolean,
    val summary: String,
    val text: String,
    val routes: String,
    /** National Rail's own page, or null (any other link is dropped). */
    val url: String?,
    val operators: List<UkOperator>,
    val from: Long?,
    val until: Long?,
)

/** The UK's notices file: the current ones, the works ahead, and the licence's notice and credit. */
data class UkNotices(val incidents: List<UkNotice>, val upcoming: List<UkNotice>, val notice: String, val source: String)

/** A train stopped between stations (stoppedJson). */
data class StoppedTrain(
    val tripId: String,
    val number: String,
    val title: String,
    val after: String,
    val before: String,
    /** Unix seconds when it stopped. */
    val since: Long,
    val confirmed: Boolean,
    val delay: Int?,
)

/** The notices' order once some are read: the new ones first; [sep] is where the read ones start (-1: no heading). */
data class ReadOrder<T>(val items: List<T>, val sep: Int)

/**
 * The notices panel's logic (web/main.js 978–1300, web/js/ui.js
 * incidentsPanel, ukIncidentsPanel, readOrder, stoppedPanel), with no
 * Android in it: the JVM tests run it.
 */
object Notices {
    /** Who publishes a country's notices (main.js NOTICES_BY); Renfe's titles are their own. */
    val OPERATORS = mapOf(
        "es" to "Renfe", "ie" to "Irish Rail", "fr" to "SNCF", "no" to "Entur", "fi" to "Fintraffic", "nl" to "NS", "ch" to "SBB",
        "be" to "SNCB", "au" to "Transport for NSW", "nz" to "Metlink and Auckland Transport", "sg" to "LTA", "pl" to "PKP PLK", "jp" to "Toei",
    )

    fun operator(country: String): String = OPERATORS[country] ?: "Renfe"

    /** The kinds, most serious first (main.js renderIncidents `rank`). */
    val KINDS = listOf("disruption", "strike", "works", "accessibility", "other")

    /** Spain's official pages, under Renfe's notices (ui.js OFFICIAL_LINKS): the text's key and the page. */
    val OFFICIAL_LINKS = listOf(
        "linkAdif" to "https://www.adif.es/viajeros/estado-de-la-red",
        "linkRenfe" to "https://tiempo-real.renfe.com/",
        "linkRenfeLd" to "https://tiempo-real.largorecorrido.renfe.com/",
        "linkOuigo" to "https://www.ouigo.com/es/",
        "linkIryo" to "https://iryo.eu/es",
        "linkAdifMap" to "https://www.adif.es/sobre-adif/red-ferroviaria/mapa",
    )

    /** Notices older than this are flagged: the operator may not have updated them (ui.js incidentsPanel). */
    const val STALE_SECS = 2 * 86_400L

    /** The badge shows at most this, then "99+". */
    const val BADGE_MAX = 99

    /** The engine's incidentsJson (or upcomingIncidentsJson). */
    fun parse(json: String): List<Notice> {
        val a = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        return (0 until a.length()).mapNotNull { k ->
            val o = a.optJSONObject(k) ?: return@mapNotNull null
            val stops = o.optJSONArray("stops") ?: JSONArray()
            Notice(
                id = o.str("id"),
                kind = o.str("kind") ?: "other",
                text = o.optString("text"),
                lines = strings(o.optJSONArray("lines")),
                nucleos = strings(o.optJSONArray("nucleos")),
                stops = (0 until stops.length()).mapNotNull { j ->
                    val s = stops.optJSONObject(j) ?: return@mapNotNull null
                    NoticeStop(s.optString("id"), s.optString("name"), s.num("lat"), s.num("lon"))
                },
                from = o.num("from")?.toLong(),
                until = o.num("until")?.toLong(),
            )
        }
    }

    /** uk/rt/incidents.json; null when it doesn't parse. */
    fun parseUk(json: String): UkNotices? {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
        fun list(key: String): List<UkNotice> {
            val a = o.optJSONArray(key) ?: return emptyList()
            return (0 until a.length()).mapNotNull { k ->
                val i = a.optJSONObject(k) ?: return@mapNotNull null
                val ops = i.optJSONArray("operators") ?: JSONArray()
                UkNotice(
                    id = i.str("id"),
                    planned = i.optBoolean("planned"),
                    summary = i.optString("summary"),
                    text = i.str("text") ?: "",
                    routes = i.str("routes") ?: "",
                    url = i.str("url")?.takeIf { NATIONAL_RAIL.matches(it) },
                    operators = (0 until ops.length()).mapNotNull { j ->
                        val op = ops.optJSONObject(j) ?: return@mapNotNull null
                        val code = op.optString("code")
                        UkOperator(code, op.str("name") ?: code)
                    },
                    from = i.num("from")?.toLong(),
                    until = i.num("until")?.toLong(),
                )
            }
        }
        return UkNotices(list("incidents"), list("upcoming"), o.str("notice") ?: "", o.str("source") ?: "")
    }

    /** Only National Rail's own pages are linked (ui.js ukIncidentsPanel). */
    private val NATIONAL_RAIL = Regex("""^https://www\.nationalrail\.co\.uk/[^\s]*$""")

    /** The engine's stoppedJson; [title] names a train as the sheets do. */
    fun parseStopped(json: String, title: (JSONObject) -> String): List<StoppedTrain> {
        val a = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        return (0 until a.length()).mapNotNull { k ->
            val o = a.optJSONObject(k) ?: return@mapNotNull null
            val s = o.optJSONObject("stopped") ?: return@mapNotNull null
            StoppedTrain(
                tripId = o.optString("trip_id"),
                number = o.optString("number"),
                title = title(o),
                after = s.optString("after"),
                before = s.optString("before"),
                since = s.optLong("since"),
                confirmed = s.optBoolean("confirmed"),
                delay = o.num("delay")?.roundHalfUp()?.toInt(),
            )
        }
    }

    /** Sections with two or more stopped trains: a likely problem there (ui.js stoppedPanel). */
    fun clusters(list: List<StoppedTrain>): List<Triple<Int, String, String>> =
        list.groupBy { it.after to it.before }.filter { it.value.size >= 2 }.map { (k, v) -> Triple(v.size, k.first, k.second) }

    /** The ids that can be marked as read (a notice without one never counts). */
    fun ids(list: List<Notice>): List<String> = list.mapNotNull { it.id }

    fun ukIds(doc: UkNotices?): List<String> = doc?.incidents?.mapNotNull { it.id } ?: emptyList()

    /** The badge's text: "", "7", "99+". */
    fun badge(n: Int): String = when {
        n <= 0 -> ""
        n > BADGE_MAX -> "$BADGE_MAX+"
        else -> n.toString()
    }

    /** ui.js readOrder: without [isNew], as they came. */
    fun <T> readOrder(list: List<T>, isNew: ((T) -> Boolean)?): ReadOrder<T> {
        if (isNew == null) return ReadOrder(list, -1)
        val fresh = list.filter(isNew)
        val read = list.filterNot(isNew)
        return ReadOrder(fresh + read, if (read.isNotEmpty()) fresh.size else -1)
    }

    /**
     * The line under the title: when the operator last updated its notices,
     * flagged when that is over two days ago; null when unknown. [modifiedMs]:
     * the alerts feed's Last-Modified.
     */
    fun ageLine(f: Format, operator: String, modifiedMs: Long?, nowMs: Long, dayOf: (Long) -> String): Pair<String, Boolean>? {
        if (modifiedMs == null || modifiedMs <= 0) return null
        val ageSecs = (nowMs - modifiedMs) / 1000.0
        val vars = arrayOf<Pair<String, Any>>("date" to dayOf(modifiedMs / 1000), "ago" to f.ago(ageSecs))
        val stale = ageSecs > STALE_SECS
        val key = if (stale) "incidentsStale" else "incidentsAge"
        val text = if (operator == "Renfe") f.tx.t(key, *vars) else f.tx.t("${key}Op", *vars, "op" to operator)
        return text to stale
    }

    /** The panel's title: "Avisos de Renfe", "Notices from SNCF". */
    fun title(tx: WebTexts, operator: String): String =
        if (operator == "Renfe") tx.t("incidentsTitle") else tx.t("incidentsTitleOp", "op" to operator)

    /** A country's name (main.js countryName: `countryEs`, `countryJp`…), else its code. */
    fun countryName(tx: WebTexts, country: String): String {
        val key = "country" + country.replaceFirstChar { it.uppercaseChar() }
        return tx.t(key).takeIf { it != key } ?: country.uppercase()
    }

    /**
     * Renfe's Last-Modified as status.json gives it: an HTTP date
     * ("Wed, 10 Dec 2026 08:00:00 GMT") or milliseconds; null otherwise.
     */
    fun lastModifiedMs(lm: String?): Long? {
        if (lm.isNullOrBlank()) return null
        lm.trim().toLongOrNull()?.let { return it }
        return runCatching { ZonedDateTime.parse(lm.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }.getOrNull()
    }

    private fun strings(a: JSONArray?): List<String> =
        if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.opt(it)?.takeIf { v -> v != JSONObject.NULL }?.toString() }

    private fun JSONObject.str(k: String): String? =
        if (has(k) && !isNull(k)) opt(k)?.toString()?.takeIf { it.isNotEmpty() } else null

    private fun JSONObject.num(k: String): Double? =
        if (has(k) && !isNull(k)) optDouble(k).takeIf { !it.isNaN() } else null
}

/**
 * Which notices the user has read, per country: the WebView app's
 * `trainradar.noticesSeen.<country>` (a JSON array of ids), kept by both
 * apps in Android's shared preferences so they agree. "Mark all as read"
 * keeps just the ids shown then, so the list never grows past the current
 * notices.
 */
class NoticesSeen(val ids: Set<String>) {
    /** How many of [current] aren't read. */
    fun unread(current: List<String>): Int = current.count { it !in ids }

    /** Once any is read, whether a notice is new; null before (every notice would be). */
    fun isNew(): ((String?) -> Boolean)? = if (ids.isEmpty()) null else { id -> id != null && id !in ids }

    fun toJson(): String = JSONArray(ids.toList()).toString()

    companion object {
        val NONE = NoticesSeen(emptySet())

        fun key(country: String) = "trainradar.noticesSeen.$country"

        /** The stored array (ids as strings or numbers); nothing on anything else. */
        fun parse(json: String?): NoticesSeen {
            if (json.isNullOrBlank()) return NONE
            val a = runCatching { JSONArray(json) }.getOrNull() ?: return NONE
            return NoticesSeen((0 until a.length()).mapNotNull { a.opt(it)?.takeIf { v -> v != JSONObject.NULL }?.let(::idString) }.toSet())
        }

        /** "Mark all as read": exactly the ids shown now. */
        fun markAll(current: List<String>) = NoticesSeen(current.toSet())

        /** JavaScript's String(id): 12.0 is "12". */
        private fun idString(v: Any): String = when (v) {
            is Double -> if (v % 1.0 == 0.0 && !v.isInfinite()) v.toLong().toString() else v.toString()
            else -> v.toString()
        }
    }
}
