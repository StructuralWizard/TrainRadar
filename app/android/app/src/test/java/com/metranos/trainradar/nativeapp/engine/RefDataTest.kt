package com.metranos.trainradar.nativeapp.engine

import com.metranos.trainradar.nativeapp.live.FeedSource
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RefDataTest {
    private fun manifestJson(windowStart: String, generatedAt: Long, regions: String) =
        """{"format":5,"generated_at":$generatedAt,"window_start":"$windowStart","window_days":8,
            "stations":{"file":"stations.f27fb26907.bin","bytes":29000},"regions":[$regions],
            "network":{"file":"rail.fc0f9970a9.bin","bytes":236000}}"""

    private val spain = manifestJson(
        "2026-12-08", 1765222800,
        """{"code":"10","name":"Madrid","bbox":[40,-4,41,-3],"file":"tt-10.a.bin","bytes":56000,"live":true,"tz":"Europe/Madrid"},
           {"code":"ouigo","file":"tt-ouigo.b.bin","bytes":9000,"live":false,"geometry":{"file":"geo-ouigo.c.bin","bytes":1}},
           {"code":"51","file":"tt-51.d.bin","bytes":68000},
           {"code":"ld","file":"tt-ld.e.bin","bytes":106000,"geometry":{"file":"geo-ld.f.bin","bytes":263000},"tz":"Europe/Madrid"},
           {"code":"61","file":"tt-61.g.bin","bytes":2000}""",
    )

    @Test
    fun readsAManifest() {
        val m = Manifest.parse(spain)
        assertEquals("2026-12-08", m.windowStart)
        assertEquals(1765222800L, m.generatedAt)
        assertEquals("stations.f27fb26907.bin", m.stationsFile)
        assertEquals("rail.fc0f9970a9.bin", m.networkFile)
        assertEquals(5, m.regions.size)
        val ld = m.region("ld")!!
        assertEquals("geo-ld.f.bin", ld.geometryFile)
        assertEquals("Europe/Madrid", ld.tz)
        assertNull(ld.live)
        assertEquals(false, m.region("ouigo")!!.live)
        assertNull(m.region("51")!!.tz)
    }

    @Test(expected = IllegalArgumentException::class)
    fun refusesPathsInFileNames() {
        Manifest.parse(manifestJson("2026-12-08", 1, """{"code":"x","file":"../../secret","bytes":1}"""))
    }

    @Test
    fun newerAsInDataJs() {
        val a = Manifest.parse(manifestJson("2026-12-08", 100, ""))
        val b = Manifest.parse(manifestJson("2026-12-07", 999, ""))
        val c = Manifest.parse(manifestJson("2026-12-08", 101, ""))
        assertTrue(RefData.newer(a, b))
        assertFalse(RefData.newer(b, a))
        assertTrue(RefData.newer(c, a))
        assertFalse(RefData.newer(a, a))
        assertTrue(RefData.newer(a, null))
        assertFalse(RefData.newer(null, a))
    }

    @Test
    fun nationalFirstThenTimetableOnlyThenSmallestFirst() {
        val m = Manifest.parse(spain)
        assertEquals(listOf("ld", "ouigo", "61", "10", "51"), RefData.loadOrder(m).map { it.code })
        assertEquals(2, RefData.firstCount(m))
    }

    private class Fake : EngineLoader {
        val calls = ArrayList<String>()
        var badGeometry = false
        override fun loadStations(bytes: ByteArray) { calls += "stations ${String(bytes)}" }
        override fun setRegionZone(code: String, tz: String) { calls += "zone $code $tz" }
        override fun loadTimetable(bytes: ByteArray) { calls += "tt ${String(bytes)}" }
        override fun loadGeometry(bytes: ByteArray) {
            if (badGeometry) throw IllegalStateException("bad")
            calls += "geo ${String(bytes)}"
        }
        override fun loadNetwork(bytes: ByteArray) { calls += "net ${String(bytes)}" }
    }

    private class Files(private val m: String?) : DataSource {
        override fun manifest(): Manifest = Manifest.parse(m ?: throw IOException("offline"))
        override fun file(name: String): ByteArray = name.toByteArray()
    }

    @Test
    fun loadsTheNewerCopyInTheEnginesOrder() {
        val old = manifestJson("2026-12-01", 1, """{"code":"ld","file":"old.bin","bytes":1}""")
        val loader = RefDataLoader(Files(old), Files(spain))
        val m = loader.open()
        assertEquals("2026-12-08", m.windowStart)
        val e = Fake()
        loader.loadStations(e)
        loader.loadRegion(e, m.region("ld")!!)
        assertEquals(listOf("stations stations.f27fb26907.bin", "zone ld Europe/Madrid", "tt tt-ld.e.bin", "geo geo-ld.f.bin"), e.calls)
        assertTrue(loader.loadNetwork(e))
        assertEquals("net rail.fc0f9970a9.bin", e.calls.last())
    }

    @Test
    fun theBundledCopyWhenTheSiteIsUnreachable() {
        val loader = RefDataLoader(Files(spain), Files(null))
        assertEquals("2026-12-08", loader.open().windowStart)
        val loader2 = RefDataLoader(null, Files(spain))
        assertEquals("2026-12-08", loader2.open().windowStart)
    }

    @Test(expected = IllegalStateException::class)
    fun noDataAtAllFails() {
        RefDataLoader(Files(null), null).open()
    }

    @Test
    fun aBadTrackKeepsTheTimetable() {
        val loader = RefDataLoader(Files(spain), null)
        val m = loader.open()
        val e = Fake().apply { badGeometry = true }
        loader.loadRegion(e, m.region("ouigo")!!)
        assertEquals(listOf("tt tt-ouigo.b.bin"), e.calls)
    }

    @Test
    fun gzipIsUndoneOnlyWhenPresent() {
        val raw = "TRRD postcard bytes".toByteArray()
        val gz = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(raw) } }.toByteArray()
        assertArrayEquals(raw, gunzipIfNeeded(gz))
        assertArrayEquals(raw, gunzipIfNeeded(raw))
        assertArrayEquals(ByteArray(0), gunzipIfNeeded(ByteArray(0)))
    }

    // ---- Feeds ---------------------------------------------------------

    private class Sink : FeedSink {
        val got = ArrayList<String>()
        override fun ingest(key: String, bytes: ByteArray, nowMs: Long) { got += "$key ${String(bytes)}" }
        override fun applyFixSince(text: String, nowMs: Long) { got += "fixes $text" }
    }

    private class Bucket(override val hasStatus: Boolean) : FeedSource {
        var status = "{}"
        var fixes: String? = "k\t1\t2\t3"
        override fun status(nowMs: Long) = status
        override fun feed(path: String, version: String?) = (path + (version?.let { "@$it" } ?: "")).toByteArray()
        override fun fixes(nowMs: Long): String? = fixes
    }

    private val renfe = EngineFeeds.parse(
        """[{"key":"vp_ld","path":"vehicle_positions_LD.pb","interval":30,"commuter":false},
            {"key":"tu_ld","path":"trip_updates_LD.pb","interval":30,"commuter":false},
            {"key":"alerts","path":"alerts.pb","interval":120}]""",
    )

    @Test
    fun feedsWithStatusReadWhatChangedAndFixesOnceAMinute() {
        val b = Bucket(true)
        b.status = """{"feeds":{"vehicle_positions_LD.pb":{"renfeLastModified":"A"},"alerts.pb":{"renfeLastModified":"X"},"other.pb":{"renfeLastModified":"Z"}}}"""
        val f = EngineFeeds(b, renfe)
        val s = Sink()
        assertTrue(f.poll(s, 0))
        assertEquals(listOf("vp_ld vehicle_positions_LD.pb@A", "alerts alerts.pb@X", "fixes k\t1\t2\t3"), s.got)
        s.got.clear()
        assertFalse(f.poll(s, 10_000))
        assertTrue(s.got.isEmpty())
        b.status = b.status.replace("\"A\"", "\"B\"")
        assertTrue(f.poll(s, 60_000))
        assertEquals(listOf("vp_ld vehicle_positions_LD.pb@B", "fixes k\t1\t2\t3"), s.got)
    }

    @Test
    fun feedsWithoutStatusEachAtItsIntervalAtLeastThirtySeconds() {
        val f = EngineFeeds(Bucket(false), renfe)
        val s = Sink()
        assertTrue(f.poll(s, 0))
        assertEquals(3, s.got.size)
        assertFalse(f.poll(s, 29_999))
        assertTrue(f.poll(s, 30_000))
        assertEquals(5, s.got.size) // the two 30 s feeds; alerts waits for 120 s
        assertTrue(f.poll(s, 120_000))
        assertEquals(8, s.got.size)
    }
}
