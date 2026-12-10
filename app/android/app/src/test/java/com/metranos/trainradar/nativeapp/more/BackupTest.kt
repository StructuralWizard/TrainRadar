package com.metranos.trainradar.nativeapp.more

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * web/js/backup.js's rules, and the file itself: a backup the web app made
 * (src/test/resources/more/backup-web.json, which web/js/sharedsettings.test.mjs
 * checks is what makeBackup writes) imports here and exports byte for byte the same.
 */
class BackupTest {
    private val web: String = javaClass.getResource("/more/backup-web.json")!!.readText()
        .replace("\r\n", "\n").removeSuffix("\n")
    private val exportedAt: Instant = Instant.parse((Js.parse(web) as Map<*, *>)["exportedAt"] as String)

    @Test
    fun webFileInSameFileOut() {
        val b = Backup.parse(web)
        assertEquals(3, b.favourites.size)
        assertEquals(2, b.trips.size)
        assertEquals(mapOf("lang" to "en", "basemap" to "satellite"), b.settings)
        assertEquals(web, Backup.make(b.favourites, b.trips, b.settings, exportedAt))
    }

    @Test
    fun importedIntoTheSharedPrefsThenExportedIsTheSameFile() {
        val prefs = MemoryKeyValues()
        val store = MoreStore(prefs, "es")
        val r = store.import(web, Int.MAX_VALUE)
        assertEquals(3, r.added)
        assertEquals(0, r.skipped)
        // Where and how the WebView app keeps them.
        assertEquals(Js.stringify(Backup.parse(web).favourites), prefs.get("favourites"))
        assertTrue(prefs.get("trips")!!.startsWith("{\"schema\":1,\"trips\":[{\"id\":\"2026-11-05-19-"))
        assertEquals("en", SharedSettings.read(prefs)!!["lang"])
        assertEquals(web, store.export(exportedAt))
        // Again: nothing new.
        assertEquals(0, store.import(web, Int.MAX_VALUE).added)
        assertEquals(web, store.export(exportedAt))
        // Another country keeps its own favourites; the trips are everyone's.
        val uk = MoreStore(prefs, "uk")
        assertEquals(0, uk.favourites().size)
        uk.import(web, Favourites.FREE_LIMIT)
        assertEquals(2, Favourites.parse(prefs.get("favourites-uk")).size)
    }

    @Test
    fun nameAndValidation() {
        assertEquals("trainradar-backup-20261105.json", Backup.name(Instant.parse("2026-11-05T10:00:00Z")))
        val fav = listOf(linkedMapOf<String, Any?>("type" to "train", "number" to "03020", "label" to "AVE 03020"))
        val text = Backup.make(fav, emptyList(), mapOf("lang" to "en", "basemap" to "satellite", "secret" to "x"), Instant.parse("2026-11-05T10:00:00Z"))
        val b = Backup.parse(text)
        assertEquals(fav, b.favourites)
        assertEquals(mapOf("lang" to "en", "basemap" to "satellite"), b.settings)
        assertEquals(1.0, (Js.parse(text) as Map<*, *>)["schema"])
        for ((bad, why) in listOf(
            "nope" to "not JSON",
            """{"app":"other"}""" to "not a TrainRadar backup",
            """{"app":"trainradar","schema":99}""" to "made by a newer version of the app",
            """{"app":"trainradar","schema":1.5}""" to "unknown format",
            """{"app":"trainradar"}""" to "unknown format",
        )) {
            assertEquals(bad, why, assertThrows(Backup.Invalid::class.java) { Backup.parse(bad) }.message)
        }
        // Older backups without trips still import; settings too long or not text are dropped.
        val old = Backup.parse("""{"app":"trainradar","schema":1,"favourites":null,"settings":{"lang":5,"basemap":"${"x".repeat(20)}"}}""")
        assertEquals(Backup.Contents(emptyList(), emptyList(), emptyMap()), old)
    }

    @Test
    fun favouritesAreCheckedAsTheWebDoes() {
        val list = Favourites.parse(
            """[{"type":"train","number":19},{"type":"train","number":"019"},{"type":"train","number":"<x>"},
               {"type":"station","id":"18000","lon":-3.6,"lat":40.4},{"type":"station","id":"1","lon":"3","lat":1},
               {"type":"train","number":"7","label":"${"L".repeat(90)}"},{"type":"bus"},null,"x"]""",
        )
        assertEquals(
            listOf(
                mapOf("type" to "train", "number" to "19", "label" to "19"),
                mapOf("type" to "station", "id" to "18000", "name" to "18000", "lon" to -3.6, "lat" to 40.4),
                mapOf("type" to "train", "number" to "7", "label" to "L".repeat(80)),
            ),
            list,
        )
        assertEquals(emptyList<Any>(), Favourites.parse("{"))
        assertEquals(emptyList<Any>(), Favourites.parse("{}"))
    }

    @Test
    fun mergesWithoutDuplicatesAndWithinTheLimit() {
        val fav = mapOf<String, Any?>("type" to "train", "number" to "03020", "label" to "AVE 03020")
        val st = mapOf<String, Any?>("type" to "station", "id" to "18000", "name" to "Atocha", "lon" to -3.69, "lat" to 40.4)
        val third = mapOf<String, Any?>("type" to "train", "number" to "19", "label" to "C5 19")
        assertEquals(Backup.Merged(listOf(fav, st), 1, 1), Backup.mergeFavourites(listOf(fav), listOf(fav, st, third), 2))
        assertEquals(2, Backup.mergeFavourites(listOf(fav), listOf(st, third), Int.MAX_VALUE).added)
        // "3020" and "03020" are the same train.
        assertEquals(0, Backup.mergeFavourites(listOf(fav), listOf(fav + ("number" to "3020")), 9).added)
    }

    @Test
    fun tripsMergeByIdOldestFirstOnePerTrainAndDay() {
        fun trip(id: String, at: Double, extra: Map<String, Any?> = emptyMap()) = linkedMapOf<String, Any?>(
            "id" to id, "day" to "2026-11-05", "trainNo" to "19$id", "label" to "C5 19", "origin" to "A", "destination" to "B",
            "stops" to emptyList<Any>(), "startedAt" to at, "endedAt" to at + 1,
        ).apply { putAll(extra) }
        val b = Backup.parse(Backup.make(emptyList(), listOf(trip("a", 1.0), trip("b", 2.0)), emptyMap(), Instant.EPOCH))
        assertEquals(listOf("a", "b"), b.trips.map { it["id"] })
        assertEquals(listOf("a", "b", "c"), Backup.mergeTrips(listOf(trip("b", 2.0), trip("c", 3.0)), b.trips).map { it["id"] })
        // The same train twice a day: the one that knows the arrival.
        val twice = listOf(
            trip("x", 1.0, mapOf("trainNo" to "19", "arrDelayMin" to 3.0)),
            trip("y", 5.0, mapOf("trainNo" to "019", "arrDelayMin" to null)),
            mapOf("id" to 7.0, "trainNo" to "1", "stops" to emptyList<Any>()),
        )
        assertEquals(listOf("x"), Trips.parse(Js.stringify(mapOf("schema" to 1, "trips" to twice))).map { it["id"] })
        assertEquals(1, Trips.parse(Js.stringify(twice)).size)
        assertEquals(emptyList<Any>(), Trips.parse("""{"schema":0,"trips":[]}"""))
    }
}
