package com.metranos.trainradar.nativeapp.more

import com.metranos.trainradar.nativeapp.text.WebTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The settings both apps share: the copy web/js/sharedsettings.js writes
 * (`web-settings` in CapacitorStorage, the localStorage strings as they are)
 * read and written here, and More's rows from it.
 */
class SharedSettingsTest {
    /** What the WebView writes: sharedSnapshot, in SHARED_SETTINGS order, only the set ones. */
    private val fromWeb = """{"lang":"fr","basemap":"satellite","lefty":"1","train-size":"large","native-preview":"1"}"""

    @Test
    fun readsTheWebViewsCopy() {
        val s = MoreSettings.from(SharedSettings.parse(fromWeb), lang = "es", trainSize = "small")
        assertEquals(MoreSettings(lang = "fr", trainSize = "large", lefty = true, nativePreview = true, basemap = "satellite"), s)
        // Written back, the same values.
        assertEquals(SharedSettings.parse(fromWeb), SharedSettings.parse(Js.stringify(s.toShared())))
    }

    @Test
    fun withoutACopyTheValuesTheWebViewSent() {
        val s = MoreSettings.from(null, lang = "de", trainSize = "medium")
        assertEquals(MoreSettings("de", "medium", lefty = false, nativePreview = true, basemap = null), s)
        // Values neither app knows: the web's defaults.
        val odd = MoreSettings.from(SharedSettings.parse("""{"lang":"xx","train-size":"huge","lefty":"yes","native-preview":""}"""), "yy", "tiny")
        assertEquals(MoreSettings("es", "small", lefty = false, nativePreview = false, basemap = null), odd)
        for (junk in listOf(null, "", "{", "[1]", "\"x\"")) assertNull(junk, SharedSettings.parse(junk))
    }

    @Test
    fun writesTheSameStringsAndKeepsTheRest() {
        val prefs = MemoryKeyValues(mapOf(SharedSettings.KEY to fromWeb, "favourites" to "[]"))
        SharedSettings.write(prefs, mapOf("lefty" to "", "lang" to "ja", "country" to "uk"))
        // Off is "", as the web's setLefty stores it; keys it doesn't share are not written.
        assertEquals("""{"lang":"ja","basemap":"satellite","lefty":"","train-size":"large","native-preview":"1"}""", prefs.get(SharedSettings.KEY))
        assertEquals("[]", prefs.get("favourites"))
        val empty = MemoryKeyValues()
        SharedSettings.write(empty, mapOf("train-size" to "medium"))
        assertEquals("""{"train-size":"medium"}""", empty.get(SharedSettings.KEY))
    }

    @Test
    fun trainSizeCyclesAsTheWeb() {
        val s = MoreSettings("es", "small", false, true, null)
        assertEquals("medium", s.nextTrainSize())
        assertEquals("large", s.copy(trainSize = "medium").nextTrainSize())
        assertEquals("small", s.copy(trainSize = "large").nextTrainSize())
        assertEquals(listOf("es", "en", "pt"), MoreSettings.LANGS.take(3))
        assertEquals(21, MoreSettings.LANGS.size)
    }

    @Test
    fun cachedProAsEntitlementJsOffline() {
        val day = 86_400_000L
        assertTrue(CachedPro.isPro("""{"pro":true,"state":"active","checkedAt":0}""", 7 * day))
        assertFalse(CachedPro.isPro("""{"pro":true,"state":"active","checkedAt":0}""", 7 * day + 1))
        assertTrue(CachedPro.isPro("""{"pro":true,"state":"lifetime","checkedAt":0,"lifetime":true}""", 30 * day))
        assertFalse(CachedPro.isPro("""{"pro":false,"checkedAt":0}""", 0))
        assertFalse(CachedPro.isPro(null, 0))
        assertFalse(CachedPro.isPro("""{"pro":true}""", 0))
    }

    private val texts = mapOf(
        "en" to """{"moreLanguage":"Language","moreLanguageValue":"English","moreSettingsPro":"TrainRadar Pro and settings",
            "moreLefty":"Left-handed","moreLeftyOn":"On","moreLeftyOff":"Off","moreTrainSize":"Train size","sizeLarge":"Large",
            "moreNativePreview":"Native app (preview)","moreWidget":"Widget","moreWidgetHow":"Long-press an empty spot.","nativeSpainOnly":"Spain only for now.","moreClassic":"Classic app","moreAbout":"About","moreFeedback":"Ideas and bugs","moreFeedbackSub":"On GitHub",
            "overviewLive":"{n} trains live","moreHello":"Hello, traveller!","backupDone":"Imported: {added} new favourites.",
            "backupSkipped":" {skipped} don't fit (maximum {limit}).","countryUk":"the United Kingdom","legalPrivacy":"Privacy",
            "moreAlerts":"Delay alerts","tripsTitle":"My trips","moreOn":"On","moreOff":"Off","alertsNote":"Every 15 minutes the app reads the public summary."}""",
    )
    private val tx = WebTexts("en") { texts[it] }

    private fun ui(pro: Boolean? = null) = MoreUi(
        settings = MoreSettings("en", "large", lefty = true, nativePreview = true, basemap = null),
        pro = pro, country = "uk", liveTrains = 412, liveBucket = true, site = "https://mytrainradar.com/", version = "3.9.4",
    )

    @Test
    fun moreRowsAsTheWebApps() {
        val rows = MoreModel.rows(tx, ui())
        assertEquals(
            listOf("more-lang", "more-settings", "more-downloads", "more-lefty", "more-train-size", "more-classic", "more-about", "more-feedback"),
            rows.map { it.tag },
        )
        assertEquals("English", rows[0].value)
        assertEquals(true, rows[3].on)
        assertEquals("Large", rows[4].value)
        assertNull(rows[4].on)
        assertTrue(rows.last().external)
        // With N5's entry: Pro first, "Pro" while not bought.
        assertEquals("more-pro" to "Pro", MoreModel.rows(tx, ui(pro = false)).first().let { it.tag to it.value })
        assertEquals("", MoreModel.rows(tx, ui(pro = true)).first().value)
        // Delay alerts (step N5), after Pro: a switch with Pro, "Pro" without; not offered where alerts can't be.
        // My trips (step N5) after Pro, with "Pro" while not bought.
        assertEquals(listOf("more-pro", "trips-btn", "widget-btn", "more-lang"), MoreModel.rows(tx, ui(pro = true)).take(4).map { it.tag })
        // The widget row: "Pro" without it; with it, tapping shows how to add one (and, outside Spain, whose trains they follow).
        assertEquals("Pro", MoreModel.rows(tx, ui(pro = false)).first { it.tag == "widget-btn" }.value)
        assertNull(MoreModel.rows(tx, ui(pro = true)).first { it.tag == "widget-btn" }.sub)
        assertEquals("Long-press an empty spot. Spain only for now.", MoreModel.rows(tx, ui(pro = true).copy(widgetInfo = true)).first { it.tag == "widget-btn" }.sub)
        assertEquals("Long-press an empty spot.", MoreModel.rows(tx, ui(pro = true).copy(widgetInfo = true, country = "es")).first { it.tag == "widget-btn" }.sub)
        assertEquals("Pro", MoreModel.rows(tx, ui(pro = false))[1].value)
        val on = MoreModel.rows(tx, ui(pro = true).copy(alerts = true))[2]
        assertEquals("alerts-btn", on.tag)
        assertEquals(true, on.on)
        assertEquals("On", on.value)
        assertTrue(on.sub!!.contains("15"))
        val off = MoreModel.rows(tx, ui(pro = true).copy(alerts = false))[2]
        assertEquals(false, off.on)
        assertNull(off.sub)
        val free = MoreModel.rows(tx, ui(pro = false).copy(alerts = false))[2]
        assertEquals("Pro", free.value)
        assertNull(free.on)
        assertEquals("412 trains live", MoreModel.headerLine(tx, ui()))
        assertEquals("Hello, traveller!", MoreModel.title(tx, MorePage.MAIN))
    }

    @Test
    fun aboutAndMessages() {
        assertEquals("the United Kingdom", MoreModel.countryName(tx, "uk"))
        assertEquals("attributionUk", MoreModel.creditKey("uk"))
        assertEquals("attribution", MoreModel.creditKey("es"))
        assertEquals("Privacy" to "https://mytrainradar.com/legal/privacy.html", MoreModel.legalLinks(tx, "https://mytrainradar.com/").first())
        assertEquals(emptyList<Any>(), MoreModel.legalLinks(tx, ""))
        assertEquals("Imported: 1 new favourites. 2 don't fit (maximum 2).", MoreModel.importMessage(tx, 1, 2, 2))
        assertEquals("Imported: 0 new favourites.", MoreModel.importMessage(tx, 0, 0, Int.MAX_VALUE))
    }
}
