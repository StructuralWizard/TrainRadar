package com.metranos.trainradar.nativeapp.pro

import com.metranos.trainradar.nativeapp.more.MorePro
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Test

/** More's Pro row (step N4's MorePro hook), set once by [Pro.installMore]. */
class ProMoreTest {
    @After
    fun clear() {
        MorePro.entry = null
    }

    @Test
    fun installsOnceAndKeepsTheFirstEntry() {
        MorePro.entry = null
        Pro.installMore()
        val first = MorePro.entry
        assertNotNull(first)
        Pro.installMore()
        assertSame(first, MorePro.entry)
    }
}
