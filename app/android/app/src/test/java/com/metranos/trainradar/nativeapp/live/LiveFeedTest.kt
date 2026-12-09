package com.metranos.trainradar.nativeapp.live

import com.metranos.trainradar.nativeapp.ui.LiveMapViewModel
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveFeedTest {
    private val ld = Feeds.vehicles(Feeds.Vehicle("ld1", "00141", 40.4168f, -3.7038f))
    private val ldDelays = Feeds.updates(Feeds.Update("ld1", delay = 1200))
    private val cer = Feeds.vehicles(Feeds.Vehicle("c1", "C1-23537-PLATF.(3)", 40.40f, -3.69f))
    private val cerDelays = Feeds.updates(Feeds.Update("c1", delay = 0))

    /** A bucket whose status.json and feeds the test sets; it records what was asked. */
    private class FakeSource(override val hasStatus: Boolean) : FeedSource {
        var status = "{}"
        val files = HashMap<String, ByteArray>()
        val asked = ArrayList<String>()
        var failing = false

        override fun status(nowMs: Long): String {
            if (failing) throw IOException("offline")
            asked += "status.json"
            return status
        }

        override fun feed(path: String, version: String?): ByteArray {
            if (failing) throw IOException("offline")
            asked += if (version == null) path else "$path?v=$version"
            return files[path] ?: throw IOException("404")
        }
    }

    private fun statusJson(vararg feeds: Pair<String, String?>): String =
        "{\"generatedAt\":\"2026-12-08T21:00:00Z\",\"pollerEnabled\":true,\"feeds\":{" +
            feeds.joinToString(",") { (p, lm) -> "\"$p\":{\"renfeLastModified\":" + (if (lm == null) "null" else "\"$lm\"") + ",\"ok\":true}" } +
            "}}"

    @Test
    fun statusJsonGivesEachFeedsLastModified() {
        val s = FeedStatus.lastModified(statusJson("vehicle_positions.pb" to "Mon, 08 Dec 2026 21:00:00 GMT", "alerts.pb" to null, "trip_updates.pb" to ""))
        assertEquals(mapOf("vehicle_positions.pb" to "Mon, 08 Dec 2026 21:00:00 GMT"), s)
        assertTrue(FeedStatus.lastModified("{}").isEmpty())
        // web/js/source.js changedFeeds: what differs from what we have.
        assertEquals(mapOf("b" to "2"), FeedStatus.changed(mapOf("a" to "1", "b" to "2"), mapOf("a" to "1", "b" to "1")))
    }

    @Test
    fun withStatusOnlyChangedFeedsAreDownloaded() {
        val src = FakeSource(hasStatus = true)
        src.files += mapOf(
            "vehicle_positions_LD.pb" to ld, "trip_updates_LD.pb" to ldDelays,
            "vehicle_positions.pb" to cer, "trip_updates.pb" to cerDelays,
        )
        src.status = statusJson(
            "vehicle_positions_LD.pb" to "L1", "trip_updates_LD.pb" to "L1",
            "vehicle_positions.pb" to "C1", "trip_updates.pb" to "C1", "alerts.pb" to "A1",
        )
        val feed = LiveFeed(src)
        val first = feed.poll(1_000)
        assertNotNull(first)
        assertEquals(listOf("00141", "23537"), first!!.trains.map { it.number })
        assertEquals(1200, first.trains[0].delaySecs)
        assertEquals(1_000L, first.updatedAtMs)
        // alerts.pb isn't read by the map.
        assertFalse(src.asked.any { it.startsWith("alerts") })
        assertTrue(src.asked.contains("vehicle_positions_LD.pb?v=L1"))

        // Nothing changed: no download, no new snapshot.
        src.asked.clear()
        assertNull(feed.poll(11_000))
        assertEquals(listOf("status.json"), src.asked)

        // Only the Cercanías positions changed: only they are downloaded.
        src.asked.clear()
        src.files["vehicle_positions.pb"] = Feeds.vehicles(Feeds.Vehicle("c1", "C1-23537", 40.41f, -3.68f))
        src.status = src.status.replace("\"vehicle_positions.pb\":{\"renfeLastModified\":\"C1\"", "\"vehicle_positions.pb\":{\"renfeLastModified\":\"C2\"")
        val next = feed.poll(21_000)
        assertEquals(listOf("status.json", "vehicle_positions.pb?v=C2"), src.asked)
        // The delays already read still apply.
        assertEquals(0, next!!.trains.first { it.number == "23537" }.delaySecs)
        assertEquals(40.41, next.trains.first { it.number == "23537" }.lat, 1e-4)
        assertEquals(2, next.trains.size)
    }

    @Test
    fun withoutStatusEveryFeedEveryThirtySeconds() {
        val src = FakeSource(hasStatus = false)
        src.files += mapOf(
            "vehicle_positions_LD.pb" to ld, "trip_updates_LD.pb" to ldDelays,
            "vehicle_positions.pb" to cer, "trip_updates.pb" to cerDelays,
        )
        val feed = LiveFeed(src)
        assertEquals(2, feed.poll(0)!!.trains.size)
        assertEquals(4, src.asked.size)
        assertNull(feed.poll(LiveFeed.PLAIN_EVERY_MS - 1))
        assertEquals(4, src.asked.size)
        assertNotNull(feed.poll(LiveFeed.PLAIN_EVERY_MS))
        assertEquals(8, src.asked.size)
    }

    @Test(expected = IOException::class)
    fun failuresReachTheCaller() {
        val src = FakeSource(hasStatus = true).apply { failing = true }
        LiveFeed(src).poll(0)
    }

    @Test
    fun backsOffAfterFailures() {
        assertEquals(10_000L, LiveMapViewModel.nextDelayMs(0))
        assertEquals(20_000L, LiveMapViewModel.nextDelayMs(1))
        assertEquals(40_000L, LiveMapViewModel.nextDelayMs(2))
        assertEquals(80_000L, LiveMapViewModel.nextDelayMs(3))
        assertEquals(120_000L, LiveMapViewModel.nextDelayMs(4))
        assertEquals(120_000L, LiveMapViewModel.nextDelayMs(50))
    }

    @Test
    fun onlyHttpsBasesAndBundledDirectoriesAreAccepted() {
        assertTrue(HttpFeedSource.isHttpsBase("https://live.mytrainradar.com/rt/"))
        assertFalse(HttpFeedSource.isHttpsBase("http://live.mytrainradar.com/rt/"))
        assertFalse(HttpFeedSource.isHttpsBase("https://live.mytrainradar.com/rt"))
        assertFalse(HttpFeedSource.isHttpsBase("https://live.mytrainradar.com/rt/?x=/"))
        assertFalse(HttpFeedSource.isHttpsBase("https://live.mytrainradar.com/../rt/"))
        assertTrue(AssetFeedSource.isAssetDir("rt/"))
        assertTrue(AssetFeedSource.isAssetDir("uk/rt/"))
        assertFalse(AssetFeedSource.isAssetDir(""))
        assertFalse(AssetFeedSource.isAssetDir("/rt/"))
        assertFalse(AssetFeedSource.isAssetDir("../rt/"))
        assertFalse(AssetFeedSource.isAssetDir("file:rt/"))
        assertFalse(AssetFeedSource.isAssetDir("https://x/"))
    }
}
