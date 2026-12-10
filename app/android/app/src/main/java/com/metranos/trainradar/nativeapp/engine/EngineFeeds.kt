package com.metranos.trainradar.nativeapp.engine

import com.metranos.trainradar.nativeapp.live.FeedSource
import com.metranos.trainradar.nativeapp.live.FeedStatus
import org.json.JSONArray

/** One feed the engine reads (its `feedsJson()`): key, path in the bucket, seconds between reads. */
data class EngineFeed(val key: String, val path: String, val intervalSecs: Int)

/** What polling needs from the engine (NativeEngine, or a fake in the tests). */
interface FeedSink {
    fun ingest(key: String, bytes: ByteArray, nowMs: Long)
    fun applyFixSince(text: String, nowMs: Long)
}

/**
 * Port of web/js/feeds.js for the native app: the engine's feeds from the
 * live bucket. With status.json (every [STATUS_EVERY_MS]), only the feeds
 * whose Renfe Last-Modified changed are read, each version at its own URL,
 * and fixes.tsv once a minute; without it (the pass-through, a test build's
 * bundled feeds), each feed at its own interval, never under 30 s.
 *
 * Not thread-safe: one coroutine calls [poll].
 */
class EngineFeeds(private val source: FeedSource, private val feeds: List<EngineFeed>) {
    private val seen = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val lastRead = HashMap<String, Long>()
    private var fixesAt: Long? = null

    /** Read what is due; true when the engine got anything new. Throws on network errors. */
    fun poll(sink: FeedSink, nowMs: Long): Boolean {
        var changed = false
        if (source.hasStatus) {
            val status = FeedStatus.lastModified(source.status(nowMs))
            for ((path, lm) in FeedStatus.changed(status, seen)) {
                val f = feeds.firstOrNull { it.path == path } ?: continue
                sink.ingest(f.key, source.feed(path, lm), nowMs)
                seen[path] = lm
                changed = true
            }
            if (fixesAt.let { it == null || nowMs - it >= FIXES_EVERY_MS }) {
                fixesAt = nowMs
                // Optional: missing before the server publishes it.
                runCatching { source.fixes(nowMs) }.getOrNull()?.let {
                    sink.applyFixSince(it, nowMs)
                    changed = true
                }
            }
        } else {
            for (f in feeds) {
                val last = lastRead[f.path]
                if (last != null && nowMs - last < maxOf(f.intervalSecs * 1000L, MIN_PLAIN_MS)) continue
                lastRead[f.path] = nowMs
                sink.ingest(f.key, source.feed(f.path, null), nowMs)
                changed = true
            }
        }
        return changed
    }

    /** A feed's Last-Modified as status.json last gave it (the notices' age), null when unknown. Any thread. */
    fun lastModified(key: String): String? = feeds.firstOrNull { it.key == key }?.let { seen[it.path] }

    companion object {
        const val STATUS_EVERY_MS = 10_000L
        const val FIXES_EVERY_MS = 60_000L
        const val MIN_PLAIN_MS = 30_000L

        fun parse(feedsJson: String): List<EngineFeed> {
            val a = JSONArray(feedsJson)
            return (0 until a.length()).map {
                val o = a.getJSONObject(it)
                EngineFeed(o.getString("key"), o.getString("path"), o.optInt("interval", 30))
            }
        }
    }
}
