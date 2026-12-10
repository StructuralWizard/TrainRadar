package com.metranos.trainradar.nativeapp.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** The site's data kept on the phone as it is read: offline it opens from what was kept. */
class CachedDataSourceTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun manifest(tt: String) = """{"window_start":"2026-12-08","generated_at":1796853218,"stations":{"file":"stations.aaaaaa1111.bin.gz"},
        "network":{"file":"rail.bbbbbb2222.bin"},
        "regions":[{"code":"ld","name":"Larga distancia","file":"$tt","bytes":10,"geometry":{"file":"geo-ld.cccccc3333.bin"},"tz":"Europe/Madrid","bbox":[36.1,-8.8,45.7,5.4],"until":"2027-02-08","live":true}]}"""

    private class Site(var json: String) : DataSource {
        var down = false
        val asked = ArrayList<String>()
        override fun manifest(): Manifest {
            asked += "manifest"
            if (down) throw IOException("offline")
            return Manifest.parse(json)
        }
        override fun file(name: String): ByteArray {
            asked += name
            if (down) throw IOException("offline")
            return name.toByteArray()
        }
    }

    @Test
    fun keepsWhatIsReadAndOpensFromItOffline() {
        val site = Site(manifest("tt-ld.dddddd4444.bin.gz"))
        val dir = File(tmp.root, "es")
        val src = CachedDataSource(site, dir)
        val m = src.manifest()
        assertFalse(src.offline)
        assertArrayEquals("tt-ld.dddddd4444.bin.gz".toByteArray(), src.file(m.regions[0].file))
        src.file(m.stationsFile)
        // A kept file isn't asked for again.
        src.file(m.stationsFile)
        assertEquals(listOf("manifest", "tt-ld.dddddd4444.bin.gz", "stations.aaaaaa1111.bin.gz"), site.asked)
        assertEquals(3, src.kept().second)

        site.down = true
        val again = CachedDataSource(site, dir)
        val off = again.manifest()
        assertTrue(again.offline)
        // The kept manifest reads as the site's did.
        assertEquals(m, off)
        assertArrayEquals("stations.aaaaaa1111.bin.gz".toByteArray(), again.file(off.stationsFile))
        // A file that isn't hash-named is asked again while there is a connection, and kept for when there isn't.
        site.down = false
        again.file("cabrides.json")
        again.file("cabrides.json")
        assertEquals(2, site.asked.count { it == "cabrides.json" })
        site.down = true
        assertArrayEquals("cabrides.json".toByteArray(), again.file("cabrides.json"))
        // What was never read isn't there offline.
        assertTrue(runCatching { again.file("geo-ld.cccccc3333.bin") }.isFailure)
    }

    @Test
    fun aNewerBuildDropsTheFilesItNoLongerNames() {
        val site = Site(manifest("tt-ld.dddddd4444.bin.gz"))
        val dir = File(tmp.root, "es")
        val src = CachedDataSource(site, dir)
        src.file(src.manifest().regions[0].file)
        File(dir, "cabrides.json").writeText("{}")
        site.json = manifest("tt-ld.eeeeee5555.bin.gz")
        src.manifest()
        assertFalse(File(dir, "tt-ld.dddddd4444.bin.gz").exists())
        // Not a data file: left alone.
        assertTrue(File(dir, "cabrides.json").exists())
        src.clear()
        assertEquals(0, src.kept().second)
    }

    @Test
    fun noNetworkAndNothingKeptFailsAndNamesStayInTheFolder() {
        val site = Site(manifest("tt-ld.dddddd4444.bin.gz")).apply { down = true }
        val src = CachedDataSource(site, File(tmp.root, "x"))
        assertTrue(runCatching { src.manifest() }.isFailure)
        assertTrue(runCatching { src.file("../secret") }.isFailure)
        assertNotEquals(CachedDataSource.dirFor(tmp.root, "https://a/data/"), CachedDataSource.dirFor(tmp.root, "https://a/data/uk/"))
    }
}
