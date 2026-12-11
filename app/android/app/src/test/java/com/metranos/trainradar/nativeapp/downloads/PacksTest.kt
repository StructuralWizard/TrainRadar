package com.metranos.trainradar.nativeapp.downloads

import com.metranos.trainradar.nativeapp.engine.CachedDataSource
import com.metranos.trainradar.nativeapp.engine.DataSource
import com.metranos.trainradar.nativeapp.engine.Manifest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** A country's data downloaded whole (web downloads.test.mjs): what it holds, its limits, and that the map then opens from it. */
class PacksTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun manifest(tt: String = "tt-ld.dddddd4444.bin.gz") = """{"window_start":"2026-12-08","window_days":8,"generated_at":1796853218,
        "stations":{"file":"stations.aaaaaa1111.bin.gz","bytes":48000},"network":{"file":"rail.bbbbbb2222.bin","bytes":2000000},
        "regions":[{"code":"ld","name":"Larga distancia","file":"$tt","bytes":433000,"geometry":{"file":"geo-ld.cccccc3333.bin","bytes":900000},"tz":"Europe/Madrid"},
                   {"code":"10","name":"Madrid","file":"tt-10.eeeeee5555.bin.gz","bytes":9000}]}"""

    @Test
    fun whatAPackHolds() {
        val m = JSONObject(manifest())
        assertEquals(
            listOf("stations.aaaaaa1111.bin.gz", "rail.bbbbbb2222.bin", "tt-ld.dddddd4444.bin.gz", "geo-ld.cccccc3333.bin", "tt-10.eeeeee5555.bin.gz"),
            Packs.files(m).map { it.file },
        )
        assertEquals(3_390_000L, Packs.bytes(m))
        // Eight days from the 8th: until the 15th.
        assertEquals("2026-12-15", Packs.until(m))
        assertEquals("", Packs.until(JSONObject("""{"window_start":"x"}""")))
        assertEquals("2026-12-08:1796853218", Packs.stamp(m))
        assertEquals("3.4 MB", Packs.sizeText(3_390_000))
        assertEquals("640 kB", Packs.sizeText(640_000))
        assertEquals("0 kB", Packs.sizeText(0))
    }

    @Test
    fun staleOncePastItsLastDay() {
        val dec15 = 1_797_336_000_000L // 15 Dec 2026, midday UTC
        assertFalse(Packs.stale("2026-12-15", dec15))
        assertTrue(Packs.stale("2026-12-15", dec15 + 86_400_000))
        assertFalse(Packs.stale("", dec15))
    }

    @Test
    fun oneCountryWithoutProAnyNumberWithIt() {
        val one = mapOf("es" to Pack(1, 2, "2026-12-15", "s"))
        assertTrue(Packs.canDownload(emptyMap(), "es", pro = false))
        assertFalse(Packs.canDownload(one, "uk", pro = false))
        // The one kept can be renewed.
        assertTrue(Packs.canDownload(one, "es", pro = false))
        assertTrue(Packs.canDownload(one, "uk", pro = true))
        // The list reads back, without what isn't a country.
        assertEquals(one, Packs.readList(Packs.writeList(one)))
        assertEquals(setOf("es"), Packs.readList("""{"es":{"at":1},"../x":{"at":1},"uk":3}""").keys)
        assertTrue(Packs.readList("not json").isEmpty())
    }

    @Test
    fun downloadsEverythingAndTheMapThenOpensFromItOffline() {
        val asked = ArrayList<String>()
        var json = manifest()
        val fetch = { name: String ->
            asked += name
            if (name == "manifest.json") json.toByteArray() else name.toByteArray()
        }
        val dir = File(tmp.root, "es")
        val progress = ArrayList<Long>()
        val pack = Packs.download(fetch, dir, nowMs = 5) { done, total -> progress += done * 100 / total }
        assertEquals(Pack(5, 3_390_000, "2026-12-15", "2026-12-08:1796853218"), pack)
        assertEquals(6, asked.size)
        assertEquals(100L, progress.last())
        assertTrue(progress.zipWithNext().all { (a, b) -> a <= b })

        // The map's own reader, with the site down: every file is there.
        val down = object : DataSource {
            override fun manifest(): Manifest = throw IOException("offline")
            override fun file(name: String): ByteArray = throw IOException("offline")
        }
        val offline = CachedDataSource(down, dir)
        val m = offline.manifest()
        assertTrue(offline.offline)
        assertEquals("tt-ld.dddddd4444.bin.gz", String(offline.file(m.region("ld")!!.file)))
        assertEquals("geo-ld.cccccc3333.bin", String(offline.file(m.region("ld")!!.geometryFile!!)))
        assertEquals("rail.bbbbbb2222.bin", String(offline.file(m.networkFile!!)))

        // A newer build: only its new file is fetched, and the old one goes.
        asked.clear()
        json = manifest("tt-ld.ffffff6666.bin.gz")
        Packs.download(fetch, dir, nowMs = 6)
        assertEquals(listOf("manifest.json", "tt-ld.ffffff6666.bin.gz"), asked)
        assertFalse(File(dir, "tt-ld.dddddd4444.bin.gz").exists())
        assertEquals(6, Packs.delete(dir))
    }

    @Test
    fun aDownloadCutShortLeavesTheOldOneWorking() {
        val dir = File(tmp.root, "es")
        Packs.download({ n -> if (n == "manifest.json") manifest().toByteArray() else n.toByteArray() }, dir, 1)
        val before = File(dir, "manifest.json").readText()
        val failing = { n: String ->
            when (n) {
                "manifest.json" -> manifest("tt-ld.ffffff6666.bin.gz").toByteArray()
                else -> throw IOException("cut")
            }
        }
        assertTrue(runCatching { Packs.download(failing, dir, 2) }.isFailure)
        // The old manifest and its files are untouched.
        assertEquals(before, File(dir, "manifest.json").readText())
        assertTrue(File(dir, "tt-ld.dddddd4444.bin.gz").exists())
    }

    @Test
    fun theListsRows() {
        val en = """{"downloadsBusy":"Downloading… {pct}%","downloadsSaved":"{size} · timetables until {date}","downloadsStale":"Timetables ran out on {date}: connect to renew them"}"""
        val tx = com.metranos.trainradar.nativeapp.text.WebTexts("en") { if (it == "en") en else null }
        val countries = listOf(PackCountry("es", "Spain", "https://s/data/"), PackCountry("uk", "United Kingdom", "https://s/data/uk/"), PackCountry("fr", "France", ""))
        val list = mapOf("uk" to Pack(1, 8_400_000, "2026-12-15", "s"))
        val dec10 = 1_796_904_000_000L
        val rows = DownloadsUi.rows(tx, countries, list, pro = false, busy = mapOf("es" to 40), nowMs = dec10)
        // The one kept first; without Pro no other can be downloaded; one without an address never.
        assertEquals(listOf("uk", "es", "fr"), rows.map { it.code })
        assertEquals("8.4 MB · timetables until 15 Dec 2026", rows[0].detail)
        assertTrue(rows[0].canGet)
        assertEquals("Downloading… 40%", rows[1].detail)
        assertFalse(rows[1].canGet)
        assertFalse(rows[2].canGet)
        val pro = DownloadsUi.rows(tx, countries, list, pro = true, busy = emptyMap(), nowMs = dec10 + 10 * 86_400_000L)
        assertTrue(pro[1].canGet)
        assertFalse(pro[2].canGet)
        assertEquals("Timetables ran out on 15 Dec 2026: connect to renew them", pro[0].detail)
    }

    @Test
    fun aKeptCountryIsRenewedOnlyWhenTheSiteHasANewerBuild() {
        val kept = Pack(1, 10, "2026-12-15", "2026-12-08:1796853218")
        val asked = ArrayList<String>()
        fun fetchOf(json: String?) = { base: String ->
            { name: String ->
                asked += base + name
                if (name == "manifest.json") (json ?: throw IOException("offline")).toByteArray() else name.toByteArray()
            }
        }
        val dirOf = { base: String -> File(tmp.root, base.trim('/').replace('/', '_')) }
        val list = mapOf("es" to kept, "uk" to kept)
        val bases = mapOf("es" to "es/", "fr" to "fr/") // the UK has no address here: left alone
        // The same build: one small request, nothing downloaded.
        assertNull(Packs.renew(list, bases, dirOf, fetchOf(manifest()), nowMs = 9))
        assertEquals(listOf("es/manifest.json"), asked)
        // The site can't be read: what is kept stays.
        assertNull(Packs.renew(list, bases, dirOf, fetchOf(null), nowMs = 9))
        // A newer build (its stamp changed): downloaded again, the other country untouched.
        val newer = manifest().replace("1796853218", "1796939618")
        assertEquals("2026-12-08:1796939618", Packs.newer(fetchOf(newer)("es/"), kept.stamp))
        val out = Packs.renew(list, bases, dirOf, fetchOf(newer), nowMs = 9)!!
        assertEquals(Pack(9, 3_390_000, "2026-12-15", "2026-12-08:1796939618"), out["es"])
        assertEquals(kept, out["uk"])
    }
}
