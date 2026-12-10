package com.metranos.trainradar.nativeapp.reports

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** London's step-free stations: TfL's flag, travellers' agreed answer first, nothing where it isn't known. */
class StepFreeTest {
    @Test
    fun travellersAgreedAnswerComesBeforeTfls() {
        val tfl = mapOf("a" to 0, "b" to 1)
        assertEquals(1 to "travellers", StepFree.state("a", tfl, mapOf("a" to 1)))
        assertEquals(0 to "tfl", StepFree.state("a", tfl, emptyMap()))
        assertEquals(1 to "tfl", StepFree.state("b", tfl, emptyMap()))
        // National Rail's stations aren't known.
        assertNull(StepFree.state("c", tfl, emptyMap()))
        assertNull(StepFree.state(null, tfl, emptyMap()))
        assertEquals("stepFreeYesTravellers", StepFree.lineKey(1 to "travellers"))
        assertEquals("stepFreeNo", StepFree.lineKey(0 to "tfl"))
        assertNull(StepFree.lineKey(null))
    }

    @Test
    fun readsBothFilesEachAtItsOwnPace() {
        val asked = ArrayList<String>()
        var now = 1_797_060_000_000L
        var down = false
        val sf = StepFree({ name ->
            asked += name.substringBefore('?')
            if (down) throw java.io.IOException("offline")
            if (name.startsWith("stepfree.json")) """{"s":{"940GZZLUBNK":1,"940GZZLUOXC":0,"bad":"x","two":2}}""" else """{"on":true,"s":{"940GZZLUOXC":1}}"""
        }, clock = { now })
        assertNull(sf.of("940GZZLUBNK"))
        sf.refresh()
        assertEquals(listOf("stepfree.json", "stepfree-reports.json"), asked)
        assertEquals(1, sf.of("940GZZLUBNK"))
        // Travellers say Oxford Circus is step-free; TfL lists no lift.
        assertEquals(1 to "travellers", sf.state("940GZZLUOXC"))
        assertNull(sf.of("bad"))
        assertNull(sf.of("two"))
        // Six minutes on: only the travellers' file is due; a failure keeps what was read.
        now += 6 * 60_000
        down = true
        sf.refresh()
        assertEquals(listOf("stepfree.json", "stepfree-reports.json", "stepfree-reports.json"), asked)
        assertEquals(1, sf.of("940GZZLUBNK"))
        assertNull(StepFree.parse("not json"))
    }
}
