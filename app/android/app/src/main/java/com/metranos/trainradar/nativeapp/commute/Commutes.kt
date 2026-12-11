package com.metranos.trainradar.nativeapp.commute

import com.metranos.trainradar.nativeapp.more.Js
import com.metranos.trainradar.nativeapp.more.JsObject

/** A commute's end (web commutes.js `station`). */
data class CommuteStation(val id: String, val name: String, val lon: Double, val lat: Double) {
    fun toJs(): JsObject = linkedMapOf("id" to id, "name" to name, "lon" to lon, "lat" to lat)
}

/**
 * A saved commute. [journey]: the exact trains saved with it by the WebView
 * app (commutes.js parseJourney), kept as it was read so nothing of it is
 * lost here; the native app doesn't change it yet.
 */
data class Commute(val from: CommuteStation, val to: CommuteStation, val journey: Any? = null) {
    val key get() = "${from.id}>${to.id}"

    fun toJs(): JsObject = linkedMapOf<String, Any?>("from" to from.toJs(), "to" to to.toJs()).also { if (journey != null) it["journey"] = journey }
}

/** The commutes, the one in use ([active], -1 for none) and the origin of the next one to add ([draft]). */
data class CommuteState(val list: List<Commute> = emptyList(), val active: Int = -1, val draft: CommuteStation? = null) {
    val current: Commute? get() = list.getOrNull(active)
}

/** What "I go here" did: [added] false when nothing could be added, [full] when the list is full. */
data class CommuteAdded(val state: CommuteState, val added: Boolean, val full: Boolean = false)

/**
 * Saved commutes (Pro): web/js/commutes.js ported, the same text in the same
 * place (Capacitor Preferences, `commute` for Spain, `commute-<country>`
 * elsewhere), so both apps, the shortcuts and the alerts agree.
 */
object Commutes {
    const val MAX = 10

    fun storeKey(country: String) = if (country == "es") "commute" else "commute-$country"

    private fun station(v: Any?): CommuteStation? {
        val o = v as? Map<*, *> ?: return null
        val id = o["id"] as? String ?: return null
        val name = o["name"] as? String ?: return null
        fun num(x: Any?) = (x as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: (x as? String)?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0
        return CommuteStation(id, name, num(o["lon"]), num(o["lat"]))
    }

    /** commutes.js parseJourney's test of use: a list of one to four legs. The web validates the rest when it reads it. */
    private fun journey(v: Any?): Any? {
        val o = v as? Map<*, *> ?: return null
        val legs = o["legs"] as? List<*> ?: return null
        return if (legs.isEmpty()) null else o
    }

    private fun index(v: Any?): Int? = (v as? Double)?.takeIf { it == Math.floor(it) && it >= 0 && it < Int.MAX_VALUE }?.toInt()

    fun parse(text: String?): CommuteState {
        val v = Js.parseOrNull(text ?: "null") as? Map<*, *> ?: return CommuteState()
        val raw = v["list"] as? List<*>
        // 2.0.x: one commute, maybe half set (origin chosen, no destination yet).
        if (raw == null) {
            val from = station(v["from"])
            val to = station(v["to"])
            if (from != null && to != null && from.id != to.id) return CommuteState(listOf(Commute(from, to)), 0, null)
            return CommuteState(emptyList(), -1, from)
        }
        val seen = HashSet<String>()
        val list = ArrayList<Commute>()
        for (c in raw) {
            val o = c as? Map<*, *>
            val from = station(o?.get("from"))
            val to = station(o?.get("to"))
            if (from == null || to == null || from.id == to.id || !seen.add("${from.id}>${to.id}")) continue
            list.add(Commute(from, to, journey(o?.get("journey"))))
            if (list.size == MAX) break
        }
        val active = index(v["active"])?.takeIf { it < list.size } ?: if (list.isEmpty()) -1 else 0
        return CommuteState(list, active, station(v["draft"]))
    }

    /** commutes.js serializeCommutes: JSON.stringify({ v: 2, list, active, draft }). */
    fun serialize(s: CommuteState): String = Js.stringify(
        linkedMapOf("v" to 2.0, "list" to s.list.map { it.toJs() }, "active" to s.active.toDouble(), "draft" to s.draft?.toJs()),
    )

    /** "I leave from here": the origin of the next commute to add. */
    fun setOrigin(s: CommuteState, st: CommuteStation): CommuteState = s.copy(draft = st)

    /**
     * "I go here": with an origin chosen, adds origin → here (or selects it
     * if it is already saved) and makes it the one in use.
     */
    fun setDestination(s: CommuteState, to: CommuteStation): CommuteAdded {
        val from = s.draft
        if (from == null || from.id == to.id) return CommuteAdded(s, false)
        val c = Commute(from, to)
        val at = s.list.indexOfFirst { it.key == c.key }
        if (at >= 0) return CommuteAdded(s.copy(active = at, draft = null), true)
        if (s.list.size >= MAX) return CommuteAdded(s, added = false, full = true)
        val list = s.list + c
        return CommuteAdded(CommuteState(list, list.size - 1, null), true)
    }

    private val ID = Regex("^[A-Za-z0-9._-]{1,40}$")
    private val HM = Regex("^([01]\\d|2[0-3]):[0-5]\\d$")

    /** One train of a journey to save: its ids, its ends, and its times as "HH:MM" in the country's time zone. */
    data class SaveLeg(
        val number: String,
        val tripId: String,
        val route: String,
        val from: String,
        val fromName: String,
        val to: String,
        val toName: String,
        val dep: String,
        val arr: String,
        /** Walking before this train (a change to a nearby station), seconds. */
        val walk: Int = 0,
    )

    /**
     * A journey as the web saves one (commutes.js journeyToSave and
     * parseJourney): its trains, the days (weekdays, or that weekend day:
     * [isoDay] 1 Monday … 7 Sunday), a reminder 30 minutes before and every
     * alert on. Null when it isn't one the web would keep: no train or more
     * than four, an id or a time out of shape.
     */
    fun journeyToSave(legs: List<SaveLeg>, isoDay: Int): JsObject? {
        if (legs.isEmpty() || legs.size > 4) return null
        if (legs.any { !ID.matches(it.number) || !ID.matches(it.from) || !ID.matches(it.to) || !HM.matches(it.dep) || !HM.matches(it.arr) }) return null
        val out = legs.map { l ->
            linkedMapOf<String, Any?>(
                "number" to l.number, "trip_id" to l.tripId.take(80), "route" to l.route.take(20),
                "from" to l.from, "from_name" to l.fromName.take(80), "to" to l.to, "to_name" to l.toName.take(80),
                "dep" to l.dep, "arr" to l.arr, "walk" to (if (l.walk in 1..3599) l.walk else 0).toDouble(),
            )
        }
        val days = if (isoDay <= 5) listOf(1.0, 2.0, 3.0, 4.0, 5.0) else listOf(isoDay.toDouble())
        return linkedMapOf(
            "legs" to out,
            "days" to days,
            "remind" to 30.0,
            "notify" to linkedMapOf<String, Any?>("delay" to true, "risk" to true, "remind" to true, "platform" to true, "stations" to true),
        )
    }

    /**
     * Save [journey] on the commute between [from] and [to], adding the
     * commute when it is new (commutes.js saveJourney). It becomes the one
     * in use; a journey already saved on it is replaced, as in the web.
     */
    fun saveJourney(s: CommuteState, from: CommuteStation, to: CommuteStation, journey: JsObject?): CommuteAdded {
        if (journey == null || from.id == to.id) return CommuteAdded(s, false)
        val c = Commute(from, to, journey)
        val at = s.list.indexOfFirst { it.key == c.key }
        if (at >= 0) return CommuteAdded(s.copy(list = s.list.mapIndexed { i, x -> if (i == at) x.copy(journey = journey) else x }, active = at), true)
        if (s.list.size >= MAX) return CommuteAdded(s, added = false, full = true)
        val list = s.list + c
        return CommuteAdded(s.copy(list = list, active = list.size - 1), true)
    }

    fun select(s: CommuteState, i: Int): CommuteState = if (i in s.list.indices) s.copy(active = i) else s

    /** Swap the commute in use's ends (the saved reverse, if there is one; a saved journey stays with its way). */
    fun swapActive(s: CommuteState): CommuteState {
        val c = s.current ?: return s
        val r = Commute(c.to, c.from)
        val at = s.list.indexOfFirst { it.key == r.key }
        if (at >= 0) return s.copy(active = at)
        return s.copy(list = s.list.mapIndexed { i, x -> if (i == s.active) r else x })
    }

    /** One train of a saved journey, for today's state: who it is and its timetable times ("HH:MM"). */
    data class JourneyLeg(val number: String, val tripId: String, val label: String, val from: String, val fromName: String, val dep: String, val arr: String, val walk: Int)

    /** A leg's train today: its delay (seconds, null when not known) and whether it is cancelled. */
    data class LegRun(val delay: Int?, val canceled: Boolean)

    /** A change between two legs today: where, the minutes left once the delays are counted, and whether that is too few. */
    data class JourneyChange(val at: String, val marginSecs: Int, val risk: Boolean)

    /** Today's state of a saved journey (commutes.js journeyStatus). */
    data class JourneyStatus(val legs: List<LegRun>, val changes: List<JourneyChange>, val broken: Boolean) {
        /** The first cancelled train's index, or -1. */
        val canceledAt: Int get() = legs.indexOfFirst { it.canceled }
    }

    fun journeyLegs(c: Commute?): List<JourneyLeg> {
        val j = c?.journey as? Map<*, *> ?: return emptyList()
        return ((j["legs"] as? List<*>)?.filterIsInstance<Map<*, *>>()?.take(4) ?: emptyList()).map { l ->
            fun text(k: String) = l[k] as? String ?: ""
            JourneyLeg(
                text("number"), text("trip_id"), listOf(text("route"), text("number")).filter { it.isNotEmpty() }.joinToString(" "),
                text("from"), text("from_name").ifEmpty { text("from") }, text("dep"), text("arr"), ((l["walk"] as? Double) ?: 0.0).toInt(),
            )
        }
    }

    private fun minutes(hm: String): Int = (hm.take(2).toIntOrNull() ?: 0) * 60 + (hm.drop(3).take(2).toIntOrNull() ?: 0)

    /**
     * [runs]`[i]` is leg i's train today, or null when not known. A change
     * is at risk under [minChange] seconds; a cancelled train or a change
     * that can't be made breaks the journey.
     */
    fun journeyStatus(legs: List<JourneyLeg>, runs: List<LegRun?>, minChange: Int = 5 * 60): JourneyStatus {
        val now = legs.indices.map { runs.getOrNull(it) ?: LegRun(null, false) }
        val changes = (1 until legs.size).map { i ->
            // Across midnight: a time before the previous one is the next day.
            var dep = minutes(legs[i].dep) * 60
            val arr = minutes(legs[i - 1].arr) * 60
            if (dep < arr - 12 * 3600) dep += 86_400
            val margin = dep + (now[i].delay ?: 0) - (arr + (now[i - 1].delay ?: 0)) - legs[i].walk
            JourneyChange(legs[i].fromName, margin, margin < minChange)
        }
        return JourneyStatus(now, changes, now.any { it.canceled } || changes.any { it.marginSecs < 0 })
    }

    /** A saved journey as the commute list shows it: its trains, days (1 Monday … 7 Sunday), reminder and alerts. */
    data class JourneyView(val legs: List<String>, val days: List<Int>, val remind: Int, val notify: Map<String, Boolean>)

    val REMIND_CHOICES = listOf(0, 15, 30, 45, 60, 90)
    val NOTIFY_KINDS = listOf("delay", "risk", "remind", "platform", "stations")

    private fun days(v: Any?): List<Int> =
        ((v as? List<*>)?.mapNotNull { (it as? Double)?.takeIf { d -> d == Math.floor(d) && d in 1.0..7.0 }?.toInt() }?.distinct()?.sorted() ?: emptyList())
            .ifEmpty { listOf(1, 2, 3, 4, 5) }

    private fun remind(v: Any?): Int = (v as? Double)?.toInt()?.takeIf { it.toDouble() == v && it in REMIND_CHOICES } ?: 30

    private fun notify(v: Any?): Map<String, Boolean> = NOTIFY_KINDS.associateWith { k -> (v as? Map<*, *>)?.get(k) != false }

    /** The commute in use's saved journey, read as commutes.js parseJourney reads it; null when it has none. */
    fun journeyView(c: Commute?): JourneyView? {
        val j = c?.journey as? Map<*, *> ?: return null
        val legs = (j["legs"] as? List<*>)?.filterIsInstance<Map<*, *>>()?.take(4) ?: return null
        if (legs.isEmpty()) return null
        fun text(l: Map<*, *>, k: String) = l[k] as? String ?: ""
        val lines = legs.map { l ->
            val train = listOf(text(l, "route"), text(l, "number")).filter { it.isNotEmpty() }.joinToString(" ")
            "${text(l, "dep")} – ${text(l, "arr")}  $train · ${text(l, "from_name")} → ${text(l, "to_name")}"
        }
        return JourneyView(lines, days(j["days"]), remind(j["remind"]), notify(j["notify"]))
    }

    /**
     * Change the commute in use's saved journey (commutes.js updateJourney):
     * its days, its reminder or one kind of alert. The trains stay as stored;
     * the rest is written as the web writes it (no day chosen means weekdays).
     */
    fun updateJourney(s: CommuteState, days: List<Int>? = null, remind: Int? = null, notify: Pair<String, Boolean>? = null): CommuteState {
        val c = s.current ?: return s
        val j = c.journey as? Map<*, *> ?: return s
        if (journeyView(c) == null) return s
        val n = notify(j["notify"]).toMutableMap()
        if (notify != null && notify.first in NOTIFY_KINDS) n[notify.first] = notify.second
        val next = linkedMapOf<String, Any?>(
            "legs" to j["legs"],
            "days" to days(days?.map { it.toDouble() } ?: j["days"]).map { it.toDouble() },
            "remind" to remind(remind?.toDouble() ?: j["remind"]).toDouble(),
            "notify" to LinkedHashMap<String, Any?>(n),
        )
        return s.copy(list = s.list.mapIndexed { i, x -> if (i == s.active) x.copy(journey = next) else x })
    }

    /** Forget the commute in use's saved journey (the commute stays). */
    fun removeJourney(s: CommuteState): CommuteState {
        val c = s.current ?: return s
        if (c.journey == null) return s
        return s.copy(list = s.list.mapIndexed { i, x -> if (i == s.active) Commute(x.from, x.to) else x })
    }

    fun removeActive(s: CommuteState): CommuteState {
        if (s.current == null) return s
        val list = s.list.filterIndexed { i, _ -> i != s.active }
        return s.copy(list = list, active = if (list.isEmpty()) -1 else minOf(s.active, list.size - 1))
    }
}
