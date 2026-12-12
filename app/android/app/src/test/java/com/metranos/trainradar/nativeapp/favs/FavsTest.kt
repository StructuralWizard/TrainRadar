package com.metranos.trainradar.nativeapp.favs

import com.metranos.trainradar.nativeapp.more.Favourites
import com.metranos.trainradar.nativeapp.more.KeyValues
import com.metranos.trainradar.nativeapp.text.WebTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Favourites (web favourites.test.mjs): the same list, in the same place and format as the WebView app's. */
class FavsTest {
    private class Store : KeyValues {
        val map = HashMap<String, String>()
        override fun get(key: String) = map[key]
        override fun set(key: String, value: String) {
            map[key] = value
        }
        override fun clear() = map.clear()
    }

    private val tx = WebTexts("en") { if (it == "en") """{"favFull":"You already have {n} favourites, the free edition's maximum: remove one to save this."}""" else null }

    @Test
    fun addsRemovesAndStopsAtTheLimit() {
        val a = Favs.station("18000", "Madrid-Atocha Cercanías", -3.6895, 40.4065)
        val b = Favs.train("03112", "AVE 3112")
        var r = Favs.toggle(emptyList(), a, 2)
        assertTrue(r.added)
        r = Favs.toggle(r.list, b, 2)
        assertEquals(2, r.list.size)
        // A third: full, nothing changes.
        val full = Favs.toggle(r.list, Favs.station("17000", "Chamartín", -3.68, 40.47), 2)
        assertTrue(full.full)
        assertEquals(2, full.list.size)
        // The same train with its zeros dropped is the same favourite: removed.
        val off = Favs.toggle(r.list, Favs.train("3112", "x"), 2)
        assertFalse(off.added)
        assertEquals(listOf("station:18000"), off.list.map(Favourites::key))
        assertEquals("train:3112", Favs.trainKey("03112"))
    }

    /** A train with no number (Lisbon's metro, most of Sweden) can't be saved: all of those would look saved. */
    @Test
    fun aTrainWithNoNumberIsNotSaved() {
        val none = Favs.train("", "Az")
        assertFalse(Favourites.canSave(none))
        assertTrue(Favourites.canSave(Favs.train("2C65", "GW 2C65")))
        assertTrue(Favourites.canSave(Favs.station("18000", "Atocha", -3.69, 40.4)))
        // What it refuses is what would be dropped on the next read.
        assertEquals(emptyList<Any>(), Favourites.parse(Favourites.serialize(listOf(none))))
        val store = Store()
        val m = FavModel(store, "pt", tx, isPro = { false })
        m.toggleTrain("", "Az")
        assertTrue(store.map.isEmpty())
        assertTrue(m.ui.value.items.isEmpty())
    }

    @Test
    fun stationsFirstThenTrains() {
        val list = listOf(Favs.train("1", "T1"), Favs.station("s1", "S1", 1.0, 2.0), Favs.train("2", "T2"), Favs.station("s2", "S2", 3.0, 4.0))
        val items = Favs.items(list)
        assertEquals(listOf("S1", "S2", "T1", "T2"), items.map { it.title })
        assertTrue(items[0].station)
        assertEquals(2.0, items[0].lat, 0.0)
        assertEquals("1", items[2].id)
    }

    @Test
    fun savesWhereAndAsTheWebAppDoes() {
        val store = Store()
        // What the WebView app wrote for Spain.
        store.set("favourites", """[{"type":"station","id":"18000","name":"Madrid-Atocha Cercanías","lon":-3.6895,"lat":40.4065}]""")
        var saved = 0
        var pro = false
        val m = FavModel(store, "es", tx, isPro = { pro }, onSaved = { saved++ })
        assertTrue(m.ui.value.has("station:18000"))
        m.toggleTrain("03112", "AVE 3112")
        assertEquals(1, saved)
        // The web's own JSON: both entries, the web's field order, the number as typed.
        assertEquals(
            """[{"type":"station","id":"18000","name":"Madrid-Atocha Cercanías","lon":-3.6895,"lat":40.4065},{"type":"train","number":"03112","label":"AVE 3112"}]""",
            store.get("favourites"),
        )
        // Free: two. The third says so and isn't saved.
        m.toggleStation("17000", "Chamartín", -3.68, 40.47)
        assertEquals("You already have 2 favourites, the free edition's maximum: remove one to save this.", m.ui.value.message)
        assertEquals(1, saved)
        m.seen()
        assertNull(m.ui.value.message)
        // With Pro there is no limit.
        pro = true
        m.toggleStation("17000", "Chamartín", -3.68, 40.47)
        assertEquals(3, m.ui.value.items.size)
        // Removed here, then changed in the WebView app: reload takes its list.
        m.toggleTrain("3112", "AVE 3112")
        assertFalse(m.ui.value.has("train:3112"))
        store.set("favourites", "[]")
        m.reload()
        assertTrue(m.ui.value.items.isEmpty())
    }

    @Test
    fun eachCountryKeepsItsOwnAndTheFirstOneIsCelebrated() {
        val store = Store()
        val uk = FavModel(store, "uk", tx, isPro = { false })
        uk.toggleStation("EUS", "London Euston", -0.1335, 51.5281)
        assertTrue(uk.ui.value.firstSaved)
        assertNull(store.get("favourites"))
        assertTrue(store.get("favourites-uk")!!.contains("London Euston"))
        uk.toggleTrain("1A23", "1A23")
        assertFalse(uk.ui.value.firstSaved)
    }
}
