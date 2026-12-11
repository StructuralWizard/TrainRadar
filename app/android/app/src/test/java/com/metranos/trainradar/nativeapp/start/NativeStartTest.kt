package com.metranos.trainradar.nativeapp.start

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** The native map's arguments from the bundle's config.js, as main.js openNativeMap sends them. */
class NativeStartTest {
    /** A release build's config.js, as tools/build-web.sh leaves it (comments and other keys included). */
    private val live = """
        // The app's configuration.
        export const CONFIG = {
          // The live bucket.
          liveBase: "https://live.example.com/rt/",
          rtBase: "https://live.example.com/rt/",
          apiBase: "https://api.example.com/",
          dataBase: "data/",
          countries: ["es", "uk", "lu"],
          hiddenCountries: ["pt"],
          remoteDataBase: "https://site.example.com/data/",
          reportsBase: "https://reports.example.com/",
          busBase: "https://bus.example.com/",
          style: "https://tiles.example.com/styles/positron",
          center: [-3.7, 40.2],
          siteUrl: "https://site.example.com/",
          platform: "android",
        };
    """.trimIndent()

    /** A test build: bundled feeds, no live bucket. */
    private val demo = """
        export const CONFIG = {
          liveBase: "",
          rtBase: "rt/",
          dataBase: "data/",
          countries: ["es", "uk"],
          hiddenCountries: [],
          remoteDataBase: "",
          reportsBase: "",
          busBase: "",
          siteUrl: "https://mytrainradar.com/",
        };
    """.trimIndent()

    @Test
    fun readsTheValuesTheBuildScriptWrites() {
        assertEquals("https://live.example.com/rt/", NativeStart.text(live, "liveBase"))
        assertEquals("data/", NativeStart.text(live, "dataBase"))
        // A key that isn't there, and one that only starts the same.
        assertEquals("", NativeStart.text(live, "coffeeUrl"))
        assertEquals("https://site.example.com/data/", NativeStart.text(live, "remoteDataBase"))
        assertEquals(listOf("es", "uk", "lu"), NativeStart.codes(live, "countries"))
        assertEquals(listOf("pt"), NativeStart.codes(live, "hiddenCountries"))
        assertEquals(emptyList<String>(), NativeStart.codes(demo, "hiddenCountries"))
    }

    @Test
    fun spainAsThePageSendsIt() {
        val a = NativeStart.fromConfig(live, "es", "es", "medium")!!
        assertEquals("es", a.country)
        assertEquals("https://live.example.com/rt/", a.live)
        assertTrue(a.status)
        assertEquals("data/", a.data)
        assertEquals("https://site.example.com/data/", a.remote)
        assertEquals("es", a.lang)
        assertEquals("medium", a.size)
        assertEquals("Europe/Madrid", a.zone)
        assertEquals("https://bus.example.com/", a.bus)
        assertEquals("https://reports.example.com/", a.reports)
        assertNotNull(a.roots)
        assertEquals(listOf("es", "uk", "lu"), a.roots!!.countries)
    }

    @Test
    fun anotherCountryHasItsBasesMovedAsApplyCountryMovesThem() {
        val a = NativeStart.fromConfig(live, "uk", "en", "small")!!
        assertEquals("uk", a.country)
        assertEquals("https://live.example.com/uk/rt/", a.live)
        assertEquals("data/uk/", a.data)
        assertEquals("https://site.example.com/data/uk/", a.remote)
        assertEquals("Europe/London", a.zone)
        // The same as the country picker makes from Spain's.
        val viaPicker = NativeStart.fromConfig(live, "es", "en", "small")!!.roots!!.argsFor("uk", NativeStart.fromConfig(live, "es", "en", "small")!!)
        assertEquals(viaPicker, a)
    }

    @Test
    fun aCountryTheBuildDoesNotOfferOpensItsFirst() {
        assertEquals("es", NativeStart.fromConfig(live, "jp", "en", "small")!!.country)
        // A tester's hidden country is kept.
        assertEquals("pt", NativeStart.fromConfig(live, "pt", "en", "small")!!.country)
    }

    @Test
    fun aTestBuildReadsItsBundledFeeds() {
        val a = NativeStart.fromConfig(demo, "es", "en", "small")!!
        assertEquals("rt/", a.live)
        assertTrue(!a.status)
        assertEquals("", a.remote)
    }

    @Test
    fun nothingToReadFromGivesNothing() {
        assertNull(NativeStart.fromConfig("export const CONFIG = {};", "es", "en", "small"))
    }

    @Test
    fun theCountryToOpenOn() {
        assertEquals("uk", NativeStart.country("uk", Locale.forLanguageTag("es-ES")))
        assertEquals("uk", NativeStart.country(null, Locale.forLanguageTag("en-GB")))
        assertEquals("fr", NativeStart.country("", Locale.forLanguageTag("fr-FR")))
        assertEquals("es", NativeStart.country(null, Locale.forLanguageTag("en-US")))
        assertEquals("es", NativeStart.country("../x", Locale.forLanguageTag("en-US")))
    }

    @Test
    fun theLinksTheNativeMapOpensItself() {
        fun link(vararg parts: String) = NativeStart.link("trainradar", parts.toList())
        assertEquals(NativeStart.StartLink(null, "train:03020"), link("train", "03020"))
        assertEquals(NativeStart.StartLink(null, "station:60000"), link("station", "60000"))
        // The home-screen shortcuts name the country.
        assertEquals(NativeStart.StartLink("de", "station:de:11000:900003201"), link("station", "de", "de:11000:900003201"))
        assertEquals(NativeStart.StartLink("uk", "busstop:490010374D@0.00291,51.50027"), link("busstop", "uk", "490010374D@0.00291,51.50027"))
        // A commute's and a saved bus route's shortcuts too; not odd ids or other schemes.
        assertEquals(NativeStart.StartLink("es", "commute:0"), link("commute", "es", "0"))
        assertEquals(NativeStart.StartLink("uk", "busroute:132@0.1,51.4"), link("busroute", "uk", "132@0.1,51.4"))
        assertEquals(null, link("commute", "es", "123"))
        assertEquals(null, link("busroute", "uk", "a/b@0.1,51.4"))
        assertEquals(null, link("train", "a/../b"))
        assertEquals(null, link("station", "Germany", "x"))
        assertEquals(null, link("busstop", "uk", "490010374D"))
        assertEquals(null, link("train"))
        assertEquals(null, NativeStart.link("https", listOf("train", "03020")))
    }

    @Test
    fun theWidgetsSettingsAsThePageWroteThem() {
        // JSON.stringify({lang, apiBase, busBase}) byte for byte; a bus address that isn't https is left out.
        assertEquals(
            """{"lang":"en","apiBase":"https://api.example/","busBase":"https://bus.example/"}""",
            NativeStartup.widgetConfig("en", "https://api.example/", "https://bus.example/"),
        )
        assertEquals("""{"lang":"es","apiBase":"/","busBase":""}""", NativeStartup.widgetConfig("es", "/", "bus/"))
    }
}
