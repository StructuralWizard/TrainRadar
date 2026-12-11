package com.metranos.trainradar.nativeapp.commute

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** web/js/commutes.js ported: the same answers, and the stored text as the web writes it. */
class CommutesTest {
    private val a = CommuteStation("18000", "Madrid-Puerta de Atocha", -3.69, 40.4)
    private val b = CommuteStation("60000", "Madrid-Chamartín", -3.68, 40.47)
    private val c = CommuteStation("71801", "Barcelona-Sants", 2.14, 41.38)

    @Test
    fun theKeyIsTheWebs() {
        assertEquals("commute", Commutes.storeKey("es"))
        assertEquals("commute-uk", Commutes.storeKey("uk"))
    }

    @Test
    fun originThenDestinationAddsACommuteAndUsesIt() {
        var s = Commutes.setOrigin(CommuteState(), a)
        assertEquals(a, s.draft)
        // The same station at both ends adds nothing.
        assertFalse(Commutes.setDestination(s, a).added)
        val r = Commutes.setDestination(s, b)
        assertTrue(r.added)
        s = r.state
        assertEquals(1, s.list.size)
        assertEquals(0, s.active)
        assertNull(s.draft)
        // Without an origin, "I go here" does nothing.
        assertFalse(Commutes.setDestination(s, c).added)
        // One already saved is selected, not added again.
        val again = Commutes.setDestination(Commutes.setOrigin(Commutes.setDestination(Commutes.setOrigin(s, a), c).state, a), b)
        assertTrue(again.added)
        assertEquals(2, again.state.list.size)
        assertEquals(0, again.state.active)
    }

    @Test
    fun theListIsFullAtTen() {
        var s = CommuteState()
        for (i in 0 until Commutes.MAX) {
            s = Commutes.setDestination(Commutes.setOrigin(s, a), CommuteStation("x$i", "X$i", 0.0, 0.0)).state
        }
        assertEquals(Commutes.MAX, s.list.size)
        val r = Commutes.setDestination(Commutes.setOrigin(s, b), c)
        assertFalse(r.added)
        assertTrue(r.full)
        assertEquals(Commutes.MAX, r.state.list.size)
    }

    @Test
    fun swapAndRemove() {
        var s = Commutes.setDestination(Commutes.setOrigin(CommuteState(), a), b).state
        s = Commutes.swapActive(s)
        assertEquals(b, s.current!!.from)
        assertEquals(a, s.current!!.to)
        // With the reverse saved too, swapping selects it.
        s = Commutes.setDestination(Commutes.setOrigin(s, a), b).state
        assertEquals(2, s.list.size)
        assertEquals(1, s.active)
        assertEquals(0, Commutes.swapActive(s).active)
        assertEquals(2, Commutes.swapActive(s).list.size)
        // Removing the one in use keeps the other, in use.
        s = Commutes.removeActive(s)
        assertEquals(1, s.list.size)
        assertEquals(0, s.active)
        s = Commutes.removeActive(s)
        assertEquals(-1, s.active)
        assertEquals(CommuteState(), Commutes.removeActive(s))
    }

    @Test
    fun readsWhatTheWebWroteAndWritesItBackTheSame() {
        // serializeCommutes' text, with a saved journey as parseJourney leaves it.
        val web = """{"v":2,"list":[{"from":{"id":"18000","name":"Madrid-Puerta de Atocha","lon":-3.69,"lat":40.4},"to":{"id":"60000","name":"Madrid-Chamartín","lon":-3.68,"lat":40.47},"journey":{"legs":[{"number":"03020","trip_id":"T1","route":"AVE","from":"18000","from_name":"Madrid-Puerta de Atocha","to":"60000","to_name":"Madrid-Chamartín","dep":"08:00","arr":"08:15","walk":0}],"days":[1,2,3,4,5],"remind":30,"notify":{"delay":true,"risk":true,"remind":false,"platform":true,"stations":true}}},{"from":{"id":"60000","name":"Madrid-Chamartín","lon":-3.68,"lat":40.47},"to":{"id":"71801","name":"Barcelona-Sants","lon":2.14,"lat":41.38}}],"active":1,"draft":null}"""
        val s = Commutes.parse(web)
        assertEquals(2, s.list.size)
        assertEquals(1, s.active)
        assertEquals("Barcelona-Sants", s.current!!.to.name)
        // Byte for byte: the saved journey included.
        assertEquals(web, Commutes.serialize(s))
        // A change here keeps the other commute's journey.
        val swapped = Commutes.serialize(Commutes.swapActive(s))
        assertTrue(swapped.contains(""""remind":30"""))
    }

    @Test
    fun whatItRefuses() {
        assertEquals(CommuteState(), Commutes.parse(null))
        assertEquals(CommuteState(), Commutes.parse("not json"))
        assertEquals(CommuteState(), Commutes.parse("[]"))
        // 2.0.x: one commute; and half of one (its origin only).
        val old = Commutes.parse("""{"from":{"id":"1","name":"A","lon":1,"lat":2},"to":{"id":"2","name":"B","lon":3,"lat":4}}""")
        assertEquals(1, old.list.size)
        assertEquals(0, old.active)
        val half = Commutes.parse("""{"from":{"id":"1","name":"A"}}""")
        assertEquals(0, half.list.size)
        assertEquals("A", half.draft!!.name)
        // Duplicates, a commute to itself and broken ends are dropped; a wrong `active` becomes the first.
        val odd = Commutes.parse("""{"v":2,"list":[{"from":{"id":"1","name":"A"},"to":{"id":"2","name":"B"}},{"from":{"id":"1","name":"A"},"to":{"id":"2","name":"B"}},{"from":{"id":"1","name":"A"},"to":{"id":"1","name":"A"}},{"from":{"id":3},"to":{"id":"2","name":"B"}}],"active":7,"draft":null}""")
        assertEquals(1, odd.list.size)
        assertEquals(0, odd.active)
        // A journey with no legs isn't one.
        assertNull(Commutes.parse("""{"v":2,"list":[{"from":{"id":"1","name":"A"},"to":{"id":"2","name":"B"},"journey":{"legs":[]}}],"active":0,"draft":null}""").current!!.journey)
    }
}
