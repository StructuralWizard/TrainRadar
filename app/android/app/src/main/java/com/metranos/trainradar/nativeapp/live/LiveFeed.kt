package com.metranos.trainradar.nativeapp.live

import org.json.JSONObject

/** One of Renfe's feeds in the live bucket. */
data class FeedSpec(val path: String, val vehicles: Boolean, val commuter: Boolean)

/** Spain's four train feeds (crates/engine/src/renfe.rs FEEDS, alerts aside). */
val RENFE_FEEDS = listOf(
    FeedSpec("vehicle_positions_LD.pb", vehicles = true, commuter = false),
    FeedSpec("trip_updates_LD.pb", vehicles = false, commuter = false),
    FeedSpec("vehicle_positions.pb", vehicles = true, commuter = true),
    FeedSpec("trip_updates.pb", vehicles = false, commuter = true),
)

/** Where the feeds come from: the live bucket, or files bundled in the APK. */
interface FeedSource {
    /** Whether this source has `status.json` (the live bucket does). */
    val hasStatus: Boolean

    /** The bucket's status.json, as text. */
    fun status(nowMs: Long): String

    /** One feed's bytes; [version] is its Last-Modified from status.json. */
    fun feed(path: String, version: String?): ByteArray

    /** The bucket's fixes.tsv (since when each frozen fix has stayed put), when it has one. */
    fun fixes(nowMs: Long): String? = null
}

/**
 * The live bucket's status.json (`{feeds: {"<path>": {renfeLastModified,
 * ok, …}}}`, written by backend/src/poller.js): each feed's Renfe
 * Last-Modified, for the feeds the poller has fetched.
 */
object FeedStatus {
    fun lastModified(json: String): Map<String, String> {
        val feeds = JSONObject(json).optJSONObject("feeds") ?: return emptyMap()
        val out = HashMap<String, String>()
        for (path in feeds.keys()) {
            val f = feeds.optJSONObject(path) ?: continue
            if (f.isNull("renfeLastModified")) continue
            val lm = f.optString("renfeLastModified", "")
            if (lm.isNotEmpty()) out[path] = lm
        }
        return out
    }

    /** Port of web/js/source.js `changedFeeds`: paths whose Last-Modified differs from what we have. */
    fun changed(status: Map<String, String>, seen: Map<String, String>): Map<String, String> =
        status.filter { (path, lm) -> seen[path] != lm }
}

/** What the screen shows: the trains and when they last changed. */
data class LiveSnapshot(val trains: List<LiveTrain>, val updatedAtMs: Long)

/**
 * The polling side of web/js/feeds.js for the native map: with status.json,
 * only the feeds whose Last-Modified changed are downloaded (each version
 * its own URL, so a cached old copy is never served); without it (the test
 * build's bundled files), every feed every [PLAIN_EVERY_MS].
 *
 * Not thread-safe: one coroutine calls [poll].
 */
class LiveFeed(private val source: FeedSource, private val feeds: List<FeedSpec> = RENFE_FEEDS) {
    private val seen = HashMap<String, String>()
    private val vehicles = HashMap<String, List<VehicleFix>>()
    private val updates = HashMap<String, List<TripDelay>>()
    private var plainAt = Long.MIN_VALUE
    private var snapshot: LiveSnapshot? = null

    /**
     * Read what changed; the new snapshot when anything did, else null.
     * Throws on a network or format error (the caller backs off).
     */
    fun poll(nowMs: Long): LiveSnapshot? {
        val todo: Map<String, String?> = if (source.hasStatus) {
            val status = FeedStatus.lastModified(source.status(nowMs))
            FeedStatus.changed(status, seen).filterKeys { p -> feeds.any { it.path == p } }
        } else {
            if (snapshot != null && nowMs - plainAt < PLAIN_EVERY_MS) return null
            plainAt = nowMs
            feeds.associate { it.path to null }
        }
        if (todo.isEmpty()) return null
        for ((path, version) in todo) {
            val spec = feeds.first { it.path == path }
            val bytes = source.feed(path, version)
            if (spec.vehicles) vehicles[path] = GtfsRt.vehicles(bytes) else updates[path] = GtfsRt.tripUpdates(bytes)
            if (version != null) seen[path] = version
        }
        val trains = ArrayList<LiveTrain>()
        for (commuter in listOf(false, true)) {
            val vp = feeds.firstOrNull { it.vehicles && it.commuter == commuter } ?: continue
            val tu = feeds.firstOrNull { !it.vehicles && it.commuter == commuter }
            trains += LiveTrains.join(vehicles[vp.path].orEmpty(), tu?.let { updates[it.path] }.orEmpty(), commuter)
        }
        return LiveSnapshot(trains, nowMs).also { snapshot = it }
    }

    companion object {
        /** How often the web app reads status.json (web/js/source.js STATUS_EVERY_MS). */
        const val STATUS_EVERY_MS = 10_000L

        /** Without status.json: Renfe's own refresh, about 30 s. */
        const val PLAIN_EVERY_MS = 30_000L
    }
}
