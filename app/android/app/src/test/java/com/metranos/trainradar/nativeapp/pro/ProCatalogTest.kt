package com.metranos.trainradar.nativeapp.pro

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The native app sells exactly what the WebView app sells (web/js/config.js
 * `products`): the same Play ids and kinds, nothing new.
 */
class ProCatalogTest {
    @Test
    fun sameProductsAsTheWebViewApp() {
        val config = File("../../../web/js/config.js").readText()
        val row = Regex("""\{\s*id:\s*"(\w+)",\s*kind:\s*"(\w+)"(,\s*pro:\s*true)?(,\s*sell:\s*false)?\s*\}""")
        val web = row.findAll(config).map { m ->
            ProProduct(
                m.groupValues[1],
                ProductKind.valueOf(m.groupValues[2].uppercase()),
                pro = m.groupValues[3].isNotEmpty(),
                sell = m.groupValues[4].isEmpty(),
            )
        }.toList()
        assertTrue(web.size >= 6)
        assertEquals(web, ProCatalog.PRODUCTS)
    }

    @Test
    fun freeFavouritesAsTheWeb() {
        val fav = File("../../../web/js/favourites.js").readText()
        assertTrue(fav.contains("export const FREE_LIMIT = ${ProCatalog.FREE_FAVOURITES};"))
    }
}
