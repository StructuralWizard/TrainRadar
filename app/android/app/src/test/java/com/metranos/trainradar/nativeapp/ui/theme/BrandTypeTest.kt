package com.metranos.trainradar.nativeapp.ui.theme

import androidx.compose.ui.text.font.FontWeight
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrandTypeTest {
    @Test
    fun displayIsNunitoAndTextIsInter() {
        val t = BrandType.typography()
        assertEquals(BrandType.Nunito, t.displayLarge.fontFamily)
        assertEquals(FontWeight.Black, t.displayLarge.fontWeight)
        assertEquals(BrandType.Nunito, t.headlineSmall.fontFamily)
        assertEquals(FontWeight.ExtraBold, t.headlineSmall.fontWeight)
        for (s in listOf(t.titleMedium, t.bodyMedium, t.labelSmall)) assertEquals(BrandType.Inter, s.fontFamily)
        assertEquals("tnum", t.bodyMedium.fontFeatureSettings)
        assertEquals("tnum", t.labelSmall.fontFeatureSettings)
    }

    /** The fonts are bundled with their OFL licences, and they're real TrueType files. */
    @Test
    fun fontsComeWithTheirLicences() {
        for (name in listOf("nunito", "inter")) {
            val ttf = File("src/main/res/font/$name.ttf")
            assertTrue("$name.ttf", ttf.exists())
            assertEquals("$name.ttf is TrueType", listOf(0, 1, 0, 0), ttf.readBytes().take(4).map { it.toInt() })
            val ofl = File("src/main/assets/licenses/$name-OFL.txt").readText()
            assertTrue("$name's licence", ofl.contains("SIL Open Font License, Version 1.1"))
        }
    }
}
