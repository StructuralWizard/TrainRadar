package com.metranos.trainradar.nativeapp.country

import com.metranos.trainradar.R
import com.metranos.trainradar.nativeapp.engine.Manifest
import com.metranos.trainradar.nativeapp.engine.Region
import com.metranos.trainradar.nativeapp.search.Station
import com.metranos.trainradar.nativeapp.text.WebTexts
import com.metranos.trainradar.nativeapp.ui.NativeMapArgs
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZonedDateTime
import java.time.ZoneId
import java.util.Locale

/** The country picker's logic (nativeapp/country), as web/js/country.js and main.js have it. */
class CountryTest {
    private val repo: File = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "web/js/country.js").exists() }

    /** The web's texts as the build puts them in the assets (only the keys used here). */
    private fun texts(lang: String) = WebTexts(lang) { l ->
        when (l) {
            "en" -> JSONObject()
                .put("countryEs", "Spain").put("countryUk", "United Kingdom").put("countryDe", "Germany").put("countryAt", "Austria")
                .put("countryBe", "Belgium").put("countryFr", "France").put("countryTesting", "in testing")
                .put("allSpain", "All of Spain").put("allUk", "All of Great Britain").put("tabMap", "Map").toString()
            "es" -> JSONObject()
                .put("countryEs", "España").put("countryUk", "Reino Unido").put("countryDe", "Alemania").put("countryAt", "Austria")
                .put("countryBe", "Bélgica").put("countryFr", "Francia").put("countryCz", "Chequia").put("allSpain", "Toda España").toString()
            else -> null
        }
    }

    private val box = listOf(0.0, 0.0, 1.0, 1.0)
    private fun region(code: String, name: String, live: Boolean? = null, bbox: List<Double>? = box) =
        Region(code, "$code.bin", 1, null, live, null, name, bbox)
    private fun manifest(vararg r: Region) = Manifest("2026-12-01", 1, "stations.bin", r.toList(), null)

    private fun args(country: String, roots: CountryRoots? = null, live: String = "https://live.example/rt/", lang: String = "en") = NativeMapArgs.parse(
        JSONObject().put("country", country).put("live", live).put("status", live.startsWith("https://")).put("data", "data/")
            .put("remote", "https://site.example/data/").put("lang", lang).put("lat", 40.2).put("lon", -3.7).put("zoom", 5.2)
            .put("size", "medium").put("site", "https://mytrainradar.com/")
            .apply { roots?.let { put("roots", it.toJson()) } }.toString(),
    )!!

    @Test
    fun anEmptyRegionIsNoArea() {
        // A source that came out empty is published with an inside-out box
        // (Northern Ireland, OUIGO on 16 Dec 2026): Google's map threw on it
        // when the app went back to the area chosen last.
        val empty = listOf(21474.83647, 21474.83647, -21474.83648, -21474.83648)
        val areas = Areas.of(manifest(region("ni", "Northern Ireland", live = false, bbox = empty), region("gla", "Glasgow")), "uk")
        assertEquals(listOf("gla"), areas.map { it.code })
        assertFalse(com.metranos.trainradar.SceneMap.isBox(empty.toDoubleArray()))
        assertFalse(com.metranos.trainradar.SceneMap.isBox(doubleArrayOf(90.0, 0.0, -90.0, 1.0)))
        assertFalse(com.metranos.trainradar.SceneMap.isBox(doubleArrayOf(0.0, 0.0, 1.0)))
        assertTrue(com.metranos.trainradar.SceneMap.isBox(doubleArrayOf(54.0, -8.2, 55.3, -5.4)))
        assertTrue(com.metranos.trainradar.SceneMap.isBox(doubleArrayOf(0.0, 0.0, 0.0, 0.0)))
    }

    @Test
    fun theCountriesAreTheWebAppsWithTheirZonesAndViews() {
        // web/js/config.js offers every country of country.js, in its order.
        val config = File(repo, "web/js/config.js").readText()
        val offered = Regex("countries: \\[([^\\]]*)]").find(config)!!.groupValues[1].split(',').map { it.trim().trim('"') }
        assertEquals(offered, Countries.CODES)
        val web = File(repo, "web/js/country.js").readText()
        for (c in Countries.INFO.values) {
            val line = Regex("""\n\s*${c.code}: \{ zone: "([^"]+)", center: \[([-\d.]+), ([-\d.]+)], zoom: ([\d.]+), live: (true|false) }""").find(web)
            assertNotNull(c.code, line)
            val (zone, lon, lat, zoom, live) = line!!.destructured
            assertEquals(c.code, zone, c.zone)
            assertEquals(c.code, lon.toDouble(), c.lon, 0.0)
            assertEquals(c.code, lat.toDouble(), c.lat, 0.0)
            assertEquals(c.code, zoom.toDouble(), c.zoom, 0.0)
            assertEquals(c.code, live.toBoolean(), c.live)
        }
        assertEquals("es", Countries.ofZone("Europe/Madrid"))
        assertEquals("au", Countries.ofZone("Australia/Melbourne"))
        assertEquals("uk", Countries.ofZone("Europe/Belfast"))
        assertNull(Countries.ofZone("America/New_York"))
        assertNull(Countries.ofZone(null))
        assertEquals("countryUk", Countries.nameKey("uk"))
        assertEquals("allSpain", Countries.allKey("es"))
        assertEquals("allDe", Countries.allKey("de"))
    }

    @Test
    fun everyCountryHasItsOwnRadiAndOneAddedLaterWaves() {
        val drawn = Countries.CODES.map(::radiFor)
        assertEquals(Countries.CODES.size, drawn.toSet().size)
        for (c in Countries.CODES) assertNotEquals(c, R.drawable.radi_hello_blue, radiFor(c))
        assertEquals(R.drawable.radi_country_es, radiFor("es"))
        assertEquals(R.drawable.radi_hello_blue, radiFor("xx"))
    }

    @Test
    fun theCurrentCountryComesFirstThenTheRestAToZInTheAppsLanguage() {
        val names = mapOf("es" to "España", "de" to "Alemania", "be" to "Bélgica", "at" to "Austria", "cz" to "Chequia", "fr" to "Francia")
        val order = Countries.ordered(listOf("es", "fr", "cz", "be", "de", "at"), "fr", names::getValue, Locale.forLanguageTag("es"))
        assertEquals(listOf("fr", "de", "at", "be", "cz", "es"), order)
        // Through the texts, with a hidden country marked and an unknown code left out.
        val tx = CountryTexts(texts("en"))
        val roots = CountryRoots("https://live.example/rt/", "https://live.example/rt/", "data/", "https://site.example/data/", listOf("es", "uk", "xx", "de"), hidden = listOf("de"))
        val ui = pickerUi(args("uk", roots), roots, tx, null, emptyList(), null, null)
        assertEquals(listOf("uk", "de", "es"), ui.rows.map { it.code })
        assertEquals(listOf("United Kingdom", "Germany (in testing)", "Spain"), ui.rows.map { it.name })
        assertEquals(listOf(true, false, false), ui.rows.map { it.current })
        assertEquals("All of Great Britain", ui.allLabel)
        // Without the web's list, every country; the one shown always.
        val all = pickerUi(args("at"), CountryRoots("", "", "data/", "", emptyList()), tx, null, emptyList(), null, null)
        assertEquals(Countries.CODES.size, all.rows.size)
        assertEquals("at", all.rows.first().code)
        val alone = pickerUi(args("fr"), CountryRoots("", "", "data/", "", listOf("es")), tx, null, emptyList(), null, null)
        assertEquals(listOf("fr", "es"), alone.rows.map { it.code })
    }

    @Test
    fun aCountrysAreasAreItsManifestsRegionsThatArePartOfIt() {
        val de = manifest(
            region("de", "Germany (long distance)"),
            region("de-by", "Germany (Bavaria)"),
            region("de-bb", "Germany (Berlin, Brandenburg)"),
            region("de-x", "Germany (regional, cross-border)"),
            region("de-he", "Germany (Hesse)", bbox = null),
        )
        assertEquals(listOf("de-by" to "Bavaria", "de-bb" to "Berlin, Brandenburg"), Areas.of(de, "de").map { it.code to it.name })
        val es = manifest(region("ld", "AV/LD/MD"), region("ouigo", "OUIGO", live = false), region("10", "Madrid"), region("51", "Barcelona"), region("99", "Sin directo", live = false))
        assertEquals(listOf("51", "10"), Areas.of(es, "es", "es").map { it.code })
        assertEquals(emptyList<CountryArea>(), Areas.of(manifest(region("pl", "Poland (long distance)"), region("pl-r", "Poland (regional)")), "pl"))
        assertEquals(listOf("New South Wales", "Victoria"), Areas.of(manifest(region("au-vic", "Victoria"), region("au-nsw", "New South Wales")), "au").map { it.name })
        assertEquals("Auvergne-Rhône-Alpes", Areas.areaName("TER Auvergne-Rhône-Alpes"))
        assertEquals("Lombardy", Areas.areaName("Italy (Lombardy, Trenord)"))
        assertEquals(emptyList<CountryArea>(), Areas.of(null, "fr"))
        // Spain's communities and provinces, A–Z, with their own codes.
        val groups = Areas.spainGroups()
        assertEquals(listOf("netCommunities", "netProvinces"), groups.map { it.labelKey })
        assertEquals("ccaa:an", groups[0].areas.first().code)
        assertEquals(52, groups[1].areas.size)
        assertTrue(groups[1].areas.all { it.code.startsWith("prov:") && it.bbox.size == 4 })
        // The search: accents and case aside.
        assertEquals(listOf("Cádiz"), Areas.filter(groups[1].areas, "CADIZ").map { it.name })
        assertEquals(groups[1].areas, Areas.filter(groups[1].areas, "  "))
    }

    @Test
    fun whereTheTimetableHasFewerThanTwoAreasTheRegionsOfAreasJsonThatHaveStations() {
        val doc = Areas.parsePlaces(
            """{"uk":[
              {"code":"adm:uk:greater-london","names":{"es":"Londres","en":"London"},"bbox":[51.28,-0.51,51.69,0.33]},
              {"code":"adm:uk:scotland","names":{"es":"Escocia","en":"Scotland"},"bbox":[54.6,-8.6,60.9,-0.7]},
              {"code":"adm:uk:northern-ireland","names":{"es":"Irlanda del Norte","en":"Northern Ireland"},"bbox":[54.0,-8.2,55.3,-5.4]},
              {"code":"adm:uk:wales","names":{"es":"Gales","en":"Wales"},"bbox":[51.3,-5.4,53.5,-2.6]},
              {"code":"bad","names":{"en":"No box"}}
            ]}""",
        )
        assertEquals(4, doc.getValue("uk").size)
        val stations = listOf(51.5 to -0.1, 51.53 to -0.12, 55.86 to -4.25, 55.95 to -3.19, 54.6 to -5.9, 54.5 to -6.0)
            .mapIndexed { i, (la, lo) -> Station("s$i", "S$i", la, lo) }
        val ni = listOf(CountryArea("ni", "Northern Ireland", listOf(54.0, -8.2, 55.3, -5.4)))
        val a = Areas.withPlaces(ni, doc, "uk", "es", stations)
        assertEquals(listOf("adm:uk:scotland", "ni", "adm:uk:greater-london"), a.map { it.code })
        assertEquals("Londres", a[2].name)
        assertEquals("Irlanda del Norte", a[1].name)
        val two = listOf(CountryArea("a", "A", box), CountryArea("b", "B", box))
        assertEquals(two, Areas.withPlaces(two, doc, "uk", "en", stations))
        assertEquals(emptyList<CountryArea>(), Areas.withPlaces(emptyList(), null, "uk", "en", stations))
        // The real areas.json reads.
        val real = Areas.parsePlaces(File(repo, "web/areas.json").readText())
        assertTrue(real.isNotEmpty())
        assertTrue(real.values.flatten().all { it.bbox.size == 4 && it.names.containsKey("en") })
    }

    @Test
    fun thePickersAreasAndTheOneChosenLast() {
        val tx = CountryTexts(texts("es"))
        val roots = CountryRoots("", "rt/", "data/", "", listOf("es", "uk"))
        val m = manifest(region("ld", "AV/LD/MD"), region("10", "Madrid"), region("51", "Barcelona"))
        val ui = pickerUi(args("es", roots, lang = "es"), roots, tx, m, emptyList(), null, "prov:28")
        assertEquals(listOf("51", "10"), ui.areas.map { it.code })
        assertEquals(2, ui.groups.size)
        assertEquals("prov:28", ui.area)
        assertEquals("Madrid", ui.areaLabel())
        assertEquals(4, areaBox(ui, "prov:28")!!.size)
        assertEquals(box, areaBox(ui, "10"))
        assertNull(areaBox(ui, "nope"))
        // An area no longer in the data: the whole country.
        val gone = pickerUi(args("es", roots, lang = "es"), roots, tx, m, emptyList(), null, "77")
        assertNull(gone.area)
        assertEquals("Toda España", gone.areaLabel())
        // A country without areas.
        val fr = pickerUi(args("fr", roots, lang = "es"), roots, tx, manifest(region("fr", "France")), emptyList(), null, null)
        assertFalse(fr.hasAreas)
    }

    @Test
    fun anotherCountrysArgumentsAreTheWebsApplyCountry() {
        val roots = CountryRoots("https://live.example/rt/", "https://live.example/rt/", "data/", "https://site.example/data/", listOf("es", "uk", "lu"))
        val es = args("es", roots)
        val uk = roots.argsFor("uk", es)!!
        assertEquals("uk", uk.country)
        assertEquals("data/uk/", uk.data)
        assertEquals("https://site.example/data/uk/", uk.remote)
        assertEquals("https://live.example/uk/rt/", uk.live)
        assertTrue(uk.status)
        assertEquals("Europe/London", uk.zone)
        assertEquals(54.2, uk.start.lat, 1e-9)
        assertEquals(-2.6, uk.start.lon, 1e-9)
        assertEquals(5.5f, uk.start.zoom, 1e-6f)
        // The language, train size and site go along; so do the roots, for the next switch.
        assertEquals("en", uk.lang)
        assertEquals("medium", uk.size)
        assertEquals("https://mytrainradar.com/", uk.site)
        assertEquals(roots, uk.roots)
        // Luxembourg has no live feeds yet: by timetable.
        val lu = roots.argsFor("lu", uk)!!
        assertEquals("", lu.live)
        assertFalse(lu.status)
        assertEquals("data/lu/", lu.data)
        // Back to Spain: the bases as they were.
        val back = roots.argsFor("es", lu)!!
        assertEquals("https://live.example/rt/", back.live)
        assertEquals("data/", back.data)
        assertEquals("https://site.example/data/", back.remote)
        assertTrue(back.status)
        assertNull(roots.argsFor("xx", es))
        // The test build: bundled feeds and data, no status.json.
        val bundled = CountryRoots("", "rt/", "data/", "", emptyList())
        val ukTest = bundled.argsFor("uk", args("es", bundled, live = "rt/"))!!
        assertEquals("uk/rt/", ukTest.live)
        assertFalse(ukTest.status)
        assertEquals("data/uk/", ukTest.data)
        assertEquals("", ukTest.remote)
    }

    @Test
    fun theRootsAreCheckedAndUndoneWithoutThem() {
        val parsed = CountryRoots.parse(
            JSONObject().put("liveBase", "http://plain.example/rt/").put("rtBase", "rt/").put("data", "../data/").put("remote", "https://site.example/data/")
                .put("countries", org.json.JSONArray(listOf("es", "UK", "uk", "e"))),
        )!!
        assertEquals("", parsed.liveBase)
        assertEquals("rt/", parsed.rtBase)
        assertEquals("", parsed.data)
        assertEquals(listOf("es", "uk"), parsed.countries)
        assertNull(CountryRoots.parse(null))
        // An older web bundle sends no roots: undone from the country's own bases.
        val uk = NativeMapArgs.parse(
            JSONObject().put("country", "uk").put("live", "https://live.example/uk/rt/").put("status", true).put("data", "data/uk/")
                .put("remote", "https://site.example/data/uk/").put("lang", "en").toString(),
        )!!
        assertNull(uk.roots)
        val d = CountryRoots.derive(uk)
        assertEquals("https://live.example/rt/", d.liveBase)
        assertEquals("data/", d.data)
        assertEquals("https://site.example/data/", d.remote)
        assertEquals("https://live.example/fr/rt/", d.argsFor("fr", uk)!!.live)
        // The arguments keep the roots through the intent.
        val roots = CountryRoots("", "rt/", "data/", "", listOf("es", "uk"), listOf("uk"))
        assertEquals(roots, NativeMapArgs.parse(args("es", roots).toJson())!!.roots)
    }

    @Test
    fun theChoiceIsStoredWhereTheWebAppReadsIt() {
        val kv = HashMap<String, String>()
        val store = CountryStore(object : KeyValues {
            override fun get(key: String) = kv[key]
            override fun set(key: String, value: String) {
                kv[key] = value
            }
        })
        assertNull(store.country())
        store.setCountry("uk")
        // country.js COUNTRY_KEY and areaKey, in Capacitor Preferences' file.
        assertEquals("uk", kv["country"])
        assertEquals("uk", store.country())
        store.setArea("uk", "adm:uk:scotland")
        assertEquals("adm:uk:scotland", kv["area-uk"])
        assertEquals("adm:uk:scotland", store.area("uk"))
        store.setArea("uk", null)
        assertEquals("", kv["area-uk"])
        assertNull(store.area("uk"))
        kv["country"] = "xx"
        assertNull(store.country())
        assertEquals("CapacitorStorage", CountryStore.PREFS)
        assertTrue(runCatching { store.setCountry("xx") }.isFailure)
    }

    @Test
    fun theOverviewCountsTheTrainsRunningNowInEachCountrysTime() {
        val day0 = List(48) { it }
        val day1 = List(48) { 100 + it }
        val w = Overview.parse(
            JSONObject().put(
                "countries",
                JSONObject().put("es", JSONObject().put("lines", 120).put("stations", 1500).put("window_start", "2026-12-09").put("running", org.json.JSONArray(listOf(org.json.JSONArray(day0), org.json.JSONArray(day1))))),
            ).toString(),
        )
        val es = w.getValue("es")
        assertEquals(120, es.lines)
        assertEquals(1500, es.stations)
        val at = { s: String -> ZonedDateTime.of(java.time.LocalDateTime.parse(s), ZoneId.of("Europe/Madrid")).toInstant().toEpochMilli() }
        assertEquals(0, Overview.scheduledNow(es, "Europe/Madrid", at("2026-12-09T00:10")))
        assertEquals(21, Overview.scheduledNow(es, "Europe/Madrid", at("2026-12-09T10:45")))
        assertEquals(147, Overview.scheduledNow(es, "Europe/Madrid", at("2026-12-10T23:59")))
        // Madrid's 00:10 is still the day before in London.
        assertEquals(46, Overview.scheduledNow(es, "Europe/London", at("2026-12-10T00:10")))
        assertNull(Overview.scheduledNow(es, "Europe/Madrid", at("2026-12-11T08:00")))
        assertNull(Overview.scheduledNow(es, "Europe/Madrid", at("2026-12-08T08:00")))
        assertNull(Overview.scheduledNow(null, "Europe/Madrid", 0))
        assertTrue(Overview.parse("{}").isEmpty())
    }

    @Test
    fun thePickersOwnTextsAreInEveryLanguage() {
        for (l in CountryTexts.LANGS) {
            assertTrue(l, CountryTexts.titles[l]?.isNotBlank() == true)
            assertTrue(l, CountryTexts.lists[l]?.isNotBlank() == true)
        }
        val en = CountryTexts(texts("en"))
        assertEquals("Choose a country", en.title)
        assertEquals("List", en.list)
        assertEquals("Map", en.map)
        assertEquals("Elige un país", CountryTexts(texts("es")).title)
    }
}
