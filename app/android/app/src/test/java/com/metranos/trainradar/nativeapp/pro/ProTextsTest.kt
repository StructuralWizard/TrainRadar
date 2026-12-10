package com.metranos.trainradar.nativeapp.pro

import com.metranos.trainradar.nativeapp.text.WebTexts
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The Pro screen's texts picked at run time exist in the web's English and Spanish. */
class ProTextsTest {
    @Test
    fun runtimeKeysExist() {
        val dir = File("build/generated/assets/webtexts/texts")
        if (!dir.isDirectory) return
        val used = EntitlementState.entries.map(::stateKey) +
            ProCatalog.PRODUCTS.filter { it.kind == ProductKind.TIP }.map(::tipKey) +
            ProFeature.entries.map { it.textKey } + "proPending"
        for (lang in listOf("en", "es")) {
            val tx = WebTexts(lang) { File(dir, "$it.json").takeIf(File::exists)?.readText() }
            val missing = used.filter { tx.t(it) == it }
            assertTrue("$lang missing: $missing", missing.isEmpty())
        }
    }
}
