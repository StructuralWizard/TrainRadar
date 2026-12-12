package com.metranos.trainradar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The native screens speak every language of the app: 17 of them showed "Layers" and "No delay data" in English. */
class NativeTextsTest {
    private val langs = listOf("fr", "de", "it", "nl", "da", "sv", "nb", "fi", "pl", "cs", "sk", "hu", "et", "zh", "zh-TW", "zh-HK", "tl")

    @Test
    fun everyTextIsInEveryLanguage() {
        val literal = "\"((?:[^\"\\\\]|\\\\.)*)\""
        val src = File("src/main/java/com/metranos/trainradar/NativeTexts.kt").readText()
        val english = Regex("(?<![\\w.])pick\\(\\s*$literal\\s*,\\s*$literal").findAll(src).map { it.groupValues[2] }.toSet()
        assertTrue("the texts are found: ${english.size}", english.size > 40)
        val missing = langs.flatMap { l -> english.filter { TrTable.get(l, it) == null }.map { "$l: $it" } }
        assertEquals(emptyList<String>(), missing)
    }

    @Test
    fun theBarAndTheButtonsAreTranslated() {
        assertEquals("Ebenen", NativeTexts("de").layers)
        assertEquals("312 趟列車", NativeTexts("zh-TW").trains(312))
        assertEquals("Mis à jour 10:15", NativeTexts("fr").updated("10:15"))
        assertEquals("Layers", NativeTexts("en").layers)
    }
}
