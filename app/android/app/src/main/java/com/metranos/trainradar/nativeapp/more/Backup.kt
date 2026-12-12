package com.metranos.trainradar.nativeapp.more

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** A JSON object as [Js] reads it. */
typealias JsObject = Map<String, Any?>

/**
 * web/js/favourites.js: favourite trains and stations, as the web keeps them
 * (`favourites` for Spain, `favourites-<country>` elsewhere, in
 * CapacitorStorage).
 */
object Favourites {
    /** Free: this many; Pro lifts it. */
    const val FREE_LIMIT = 2
    private val ID = Regex("^[A-Za-z0-9._-]{1,40}$")

    /** The country's key (web/main.js FAV_KEY): Spain's keeps the original one the widgets read. */
    fun storeKey(country: String) = if (country == "es") "favourites" else "favourites-$country"

    /** favKey: "train:3112" (leading zeros dropped) or "station:18000". */
    fun key(f: JsObject): String =
        if (f["type"] == "train") "train:" + Js.str(f["number"]).replace(Regex("^0+"), "") else "station:" + Js.str(f["id"])

    /** Whether [f] can be kept: a train with no number can't (the list keeps a train by it, and all of those would look saved). */
    fun canSave(f: JsObject): Boolean = ID.matches(Js.str((if (f["type"] == "train") f["number"] else f["id"]) ?: ""))

    /** parseFavourites: the saved list, dropping anything malformed or repeated. */
    fun parse(json: String?): List<JsObject> = fromValue(Js.parseOrNull(json ?: "[]"))

    fun fromValue(list: Any?): List<JsObject> {
        if (list !is List<*>) return emptyList()
        val out = ArrayList<JsObject>()
        val seen = HashSet<String>()
        for (f in list) {
            if (f !is Map<*, *>) continue
            val v: JsObject? = when {
                f["type"] == "train" && ID.matches(Js.str(f["number"] ?: "")) -> {
                    val n = Js.str(f["number"])
                    linkedMapOf("type" to "train", "number" to n, "label" to Js.str(f["label"].orIf(n)).take(80))
                }
                f["type"] == "station" && ID.matches(Js.str(f["id"] ?: "")) && f["lon"].isFiniteNumber() && f["lat"].isFiniteNumber() -> {
                    val id = Js.str(f["id"])
                    linkedMapOf("type" to "station", "id" to id, "name" to Js.str(f["name"].orIf(id)).take(80), "lon" to f["lon"], "lat" to f["lat"])
                }
                else -> null
            }
            if (v != null && seen.add(key(v))) out.add(v)
        }
        return out
    }

    /** As the web saves them: compact JSON. */
    fun serialize(list: List<JsObject>): String = Js.stringify(list)

    /** JavaScript's `a || b`. */
    private fun Any?.orIf(b: Any?): Any? = if (Js.truthy(this)) this else b

    private fun Any?.isFiniteNumber() = this is Double && this.isFinite()
}

/** web/js/trips.js: the trips log (`trips` in CapacitorStorage), kept as the web wrote each trip. */
object Trips {
    const val STORE_KEY = "trips"
    const val SCHEMA = 1
    private const val MAX_TRIPS = 2000

    /** parseTrips: `{schema, trips}` (or a bare array), one trip per train and day. */
    fun parse(json: String?): List<JsObject> {
        var doc = Js.parseOrNull(json ?: "null")
        if (doc is List<*>) doc = mapOf("schema" to 1.0, "trips" to doc)
        if (doc !is Map<*, *>) return emptyList()
        val list = doc["trips"] as? List<*> ?: return emptyList()
        val schema = doc["schema"] as? Double ?: return emptyList()
        if (!(schema >= 1)) return emptyList()
        @Suppress("UNCHECKED_CAST")
        val ok = list.filter { t -> t is Map<*, *> && t["id"] is String && t["trainNo"] is String && t["stops"] is List<*> } as List<JsObject>
        // One trip per train and day: the one that knows the arrival, else the later one.
        fun score(x: JsObject) = (if (x["arrDelayMin"] != null) 2 else 0) + (if (Js.truthy(x["endedAt"])) 0 else 1)
        fun started(x: JsObject) = (x["startedAt"] as? Double)?.takeIf { Js.truthy(it) } ?: 0.0
        val best = LinkedHashMap<String, JsObject>()
        for (t in ok) {
            val k = (if (t.containsKey("day")) Js.str(t["day"]) else "undefined") + "|" + Js.str(t["trainNo"]).replace(Regex("^0+"), "")
            val b = best[k]
            if (b == null || score(t) > score(b) || (score(t) == score(b) && started(t) > started(b))) best[k] = t
        }
        val keep = best.values.toSet()
        return ok.filter { it in keep }
    }

    /** serializeTrips: the last [MAX_TRIPS], compact. */
    fun serialize(trips: List<JsObject>): String =
        Js.stringify(linkedMapOf("schema" to SCHEMA, "trips" to trips.takeLast(MAX_TRIPS)))
}

/**
 * web/js/backup.js: the user's own data in one versioned JSON file, the same
 * file both apps write and read (a backup made in either imports in the
 * other). No location, ever. Import validates and merges without duplicates.
 */
object Backup {
    const val SCHEMA = 1
    /** The settings a backup carries. */
    val SETTINGS = listOf("lang", "basemap")
    private val ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

    /** A file that isn't a backup this app can read; [message] is the web's reason. */
    class Invalid(message: String) : Exception(message)

    data class Contents(val favourites: List<JsObject>, val trips: List<JsObject>, val settings: Map<String, String>)

    data class Merged<T>(val list: List<T>, val added: Int, val skipped: Int)

    /** backupName: "trainradar-backup-20261105.json" (the UTC date). */
    fun name(now: Instant): String = "trainradar-backup-" + ISO.format(now).substring(0, 10).replace("-", "") + ".json"

    /** makeBackup: the file, as JSON.stringify(…, null, 2) writes it. */
    fun make(favourites: List<JsObject>, trips: List<JsObject>, settings: Map<String, String?>, now: Instant): String {
        val s = LinkedHashMap<String, Any?>()
        for (k in SETTINGS) settings[k]?.let { s[k] = it }
        val doc = linkedMapOf(
            "app" to "trainradar",
            "schema" to SCHEMA,
            "exportedAt" to ISO.format(now),
            "favourites" to favourites,
            "trips" to trips,
            "settings" to s,
        )
        return Js.stringify(doc, 2)
    }

    /** parseBackup; throws [Invalid] with a short reason when [text] isn't one. */
    fun parse(text: String): Contents {
        val b = try {
            Js.parse(text)
        } catch (e: IllegalArgumentException) {
            throw Invalid("not JSON")
        }
        if (b !is Map<*, *> || b["app"] != "trainradar") throw Invalid("not a TrainRadar backup")
        val schema = b["schema"] as? Double
        if (schema == null || schema != Math.floor(schema) || schema.isInfinite() || schema < 1) throw Invalid("unknown format")
        if (schema > SCHEMA) throw Invalid("made by a newer version of the app")
        val settings = LinkedHashMap<String, String>()
        val bs = b["settings"] as? Map<*, *>
        for (k in SETTINGS) (bs?.get(k) as? String)?.takeIf { it.length < 20 }?.let { settings[k] = it }
        val favs = b["favourites"].takeIf { Js.truthy(it) } ?: emptyList<Any?>()
        val trips = b["trips"].takeIf { Js.truthy(it) } ?: emptyList<Any?>()
        return Contents(
            Favourites.fromValue(favs),
            Trips.parse(Js.stringify(linkedMapOf("schema" to 1, "trips" to trips))),
            settings,
        )
    }

    /** mergeFavourites: the current ones first, then new ones, up to [limit]. */
    fun mergeFavourites(current: List<JsObject>, incoming: List<JsObject>, limit: Int): Merged<JsObject> {
        val list = current.toMutableList()
        val keys = current.map(Favourites::key).toMutableSet()
        var added = 0
        var skipped = 0
        for (f in incoming) {
            if (Favourites.key(f) in keys) continue
            if (list.size >= limit) {
                skipped++
                continue
            }
            list.add(f)
            keys.add(Favourites.key(f))
            added++
        }
        return Merged(list, added, skipped)
    }

    /** mergeTrips: every trip once (by id), oldest first. */
    fun mergeTrips(current: List<JsObject>, incoming: List<JsObject>): List<JsObject> {
        val ids = current.map { it["id"] }.toSet()
        return (current + incoming.filter { it["id"] !in ids }).sortedWith { a, b ->
            val x = a["startedAt"] as? Double
            val y = b["startedAt"] as? Double
            if (x == null || y == null) 0 else x.compareTo(y)
        }
    }
}
