package com.metranos.trainradar.nativeapp.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class WebTextsTest {
    private val files = mapOf(
        "es" to """{"onTime":"A su hora","late":"+{m} min","only":"sólo es","both":"es"}""",
        "en" to """{"onTime":"On time","late":"+{m} min","both":"en"}""",
        "fr" to """{"onTime":"À l'heure"}""",
    )
    private fun texts(lang: String) = WebTexts(lang) { files[it] }

    /** i18n.js t(): own text, else English (Spanish for Spanish), else Spanish, else the key. */
    @Test
    fun fallsBackAsTheWeb() {
        val fr = texts("fr")
        assertEquals("À l'heure", fr.t("onTime"))
        assertEquals("en", fr.t("both"))
        assertEquals("sólo es", fr.t("only"))
        assertEquals("nope", fr.t("nope"))
        assertEquals("fr", fr.lang)
        // A language with no texts: Spanish, as t() does.
        assertEquals("es", texts("xx").lang)
        assertEquals("A su hora", texts("xx").t("onTime"))
    }

    @Test
    fun fillsPlaceholdersAndLeavesUnknownOnes() {
        assertEquals("+7 min", texts("en").t("late", "m" to 7))
        assertEquals("+{m} min", texts("en").t("late"))
    }

    @Test
    fun formatsAsTheWeb() {
        val f = Format(texts("en"), "Europe/Madrid")
        assertEquals("On time", f.delay(20))
        assertEquals("+7 min", f.delay(420))
        assertEquals("+2 min", f.delay(90))
        assertEquals("40 s", f.duration(40.0))
        assertEquals("3 min", f.duration(170.0))
        assertEquals("1 h 5 min", f.duration(3900.0))
        assertEquals("2 h", f.duration(7200.0))
        assertEquals("850 m", f.distance(847.0))
        assertEquals("4.2 km", f.distance(4200.0))
        assertEquals("123 km", f.distance(123_400.0))
        assertEquals("4,2 km", Format(texts("es"), "Europe/Madrid").distance(4200.0))
        // 2026-12-09 12:00 UTC: 13:00 in Madrid, 12:00 in London.
        assertEquals("13:00", f.clock(1_796_817_600))
        assertEquals("12:00", Format(texts("en"), "Europe/London").clock(1_796_817_600))
        assertEquals("13:00", Format(texts("en"), "Not/AZone").clock(1_796_817_600))
        assertEquals(3, Format.delayClass(null))
        assertEquals(1, Format.delayClass(300))
        assertEquals(2, Format.delayClass(900))
    }

    /**
     * Every text the native screens ask for exists in the web's English and
     * Spanish (the build's assets, when they have been generated).
     */
    @Test
    fun everyKeyUsedExists() {
        val dir = File("build/generated/assets/webtexts/texts")
        if (!dir.isDirectory) return
        val en = WebTexts("en") { File(dir, "$it.json").takeIf(File::exists)?.readText() }
        val used = HashSet<String>()
        val call = Regex("""tx\.t\(\s*"([A-Za-z_]+)"""")
        File("src/main/java/com/metranos/trainradar/nativeapp").walk().filter { it.extension == "kt" }.forEach { f ->
            call.findAll(f.readText()).forEach { used += it.groupValues[1] }
        }
        // Keys picked at run time.
        used += listOf("ahead", "behind", "gaugeIberian", "gaugeStandard", "gaugeMetric", "gaugeDual", "trackSingle", "trackDouble", "trackMany",
            "stoppedConfirmed", "stoppedLikely", "timetableOnlyNi", "timetableOnlyTfl", "sourceRenfe", "sourceEstimated", "srcPosCer", "srcPosLd",
            "linkRenfe", "linkRenfeLd", "linkNationalRail", "srcUkPos", "srcPlacedPos", "srcDelayRenfe", "srcDelayEstimated",
            "srcUkDelay", "srcUkTimetable", "srcDeDelay", "srcDeTimetable", "arrivesAt", "leavesAt", "noneApproaching", "noTrainsSoon",
            "following", "follow", "journeyStops", "nextStops", "speedMeasured", "speedScheduled", "trainIncident", "trainIncidents")
        assertTrue(used.size > 40)
        val es = WebTexts("es") { File(dir, "$it.json").takeIf(File::exists)?.readText() }
        // A missing text comes back as its key in both ("now" is English for "now").
        val missing = used.filter { en.t(it) == it && es.t(it) == it }
        assertTrue("missing texts: $missing", missing.isEmpty())
    }
}
