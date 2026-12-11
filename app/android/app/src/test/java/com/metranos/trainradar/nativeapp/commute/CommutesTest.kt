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

    private val leg = Commutes.SaveLeg("03020", "T1", "AVE", "18000", "Madrid-Puerta de Atocha", "60000", "Madrid-Chamartín", "08:00", "08:15")

    @Test
    fun aJourneyToSaveIsTheWebsObject() {
        // JSON.stringify(parseJourney(…)) of commutes.js for one train on a weekday.
        assertEquals(
            """{"legs":[{"number":"03020","trip_id":"T1","route":"AVE","from":"18000","from_name":"Madrid-Puerta de Atocha","to":"60000","to_name":"Madrid-Chamartín","dep":"08:00","arr":"08:15","walk":0}],"days":[1,2,3,4,5],"remind":30,"notify":{"delay":true,"risk":true,"remind":true,"platform":true,"stations":true}}""",
            com.metranos.trainradar.nativeapp.more.Js.stringify(Commutes.journeyToSave(listOf(leg), 3)),
        )
        // A weekend journey is for that day; a walk before a train is kept in seconds.
        val sat = Commutes.journeyToSave(listOf(leg, leg.copy(number = "18021", walk = 240)), 6)!!
        assertEquals(listOf(6.0), sat["days"])
        assertTrue(com.metranos.trainradar.nativeapp.more.Js.stringify(sat).contains(""""walk":240"""))
        // What the web wouldn't keep: no train, five trains, an id or a time out of shape.
        assertNull(Commutes.journeyToSave(emptyList(), 1))
        assertNull(Commutes.journeyToSave(List(5) { leg }, 1))
        assertNull(Commutes.journeyToSave(listOf(leg.copy(number = "")), 1))
        assertNull(Commutes.journeyToSave(listOf(leg.copy(from = "a b")), 1))
        assertNull(Commutes.journeyToSave(listOf(leg.copy(dep = "8:00")), 1))
        assertNull(Commutes.journeyToSave(listOf(leg.copy(arr = "24:00")), 1))
    }

    @Test
    fun savingAJourneyAddsItsCommuteOrReplacesItsJourney() {
        val j = Commutes.journeyToSave(listOf(leg), 1)
        // A new commute, in use, with the journey.
        val r = Commutes.saveJourney(CommuteState(), a, b, j)
        assertTrue(r.added)
        assertEquals(0, r.state.active)
        assertEquals(j, r.state.current!!.journey)
        // The same ends again: the journey is replaced, no second commute; another commute's is untouched.
        val other = Commutes.saveJourney(r.state, b, c, j).state
        val j2 = Commutes.journeyToSave(listOf(leg.copy(dep = "09:00", arr = "09:15")), 1)
        val again = Commutes.saveJourney(other, a, b, j2)
        assertEquals(2, again.state.list.size)
        assertEquals(0, again.state.active)
        assertEquals(j2, again.state.list[0].journey)
        assertEquals(j, again.state.list[1].journey)
        // Nothing to save, the same station at both ends, the list full.
        assertFalse(Commutes.saveJourney(CommuteState(), a, b, null).added)
        assertFalse(Commutes.saveJourney(CommuteState(), a, a, j).added)
        var full = CommuteState()
        for (i in 0 until Commutes.MAX) full = Commutes.setDestination(Commutes.setOrigin(full, a), CommuteStation("x$i", "X$i", 0.0, 0.0)).state
        assertTrue(Commutes.saveJourney(full, b, c, j).full)
        // The web reads it back as a commute with its journey.
        assertEquals(j, Commutes.parse(Commutes.serialize(r.state)).current!!.journey)
    }

    @Test
    fun aSavedJourneysDaysReminderAndAlertsAreEdited() {
        val stored = """{"v":2,"list":[{"from":{"id":"A","name":"Alpha","lon":1,"lat":2},"to":{"id":"B","name":"Beta","lon":3,"lat":4},"journey":{"legs":[{"number":"2M12","trip_id":"t1","route":"SE","from":"A","from_name":"Alpha","to":"B","to_name":"Beta","dep":"07:50","arr":"08:12","walk":0}],"days":[1,2,3,4,5],"remind":30,"notify":{"delay":true,"risk":true,"remind":true,"platform":true,"stations":true}}}],"active":0,"draft":null}"""
        val s = Commutes.parse(stored)
        val v = Commutes.journeyView(s.current)!!
        assertEquals(listOf("07:50 – 08:12  SE 2M12 · Alpha → Beta"), v.legs)
        assertEquals(listOf(1, 2, 3, 4, 5), v.days)
        assertEquals(30, v.remind)
        // Unchanged, it is written back byte for byte.
        assertEquals(stored, Commutes.serialize(Commutes.updateJourney(s)))
        // Saturday added, the reminder off, one alert off: the trains stay as stored.
        val next = Commutes.updateJourney(Commutes.updateJourney(Commutes.updateJourney(s, days = listOf(6, 1, 2, 3, 4, 5)), remind = 0), notify = "platform" to false)
        val out = Commutes.serialize(next)
        assertTrue(out.contains(""""days":[1,2,3,4,5,6],"remind":0,"notify":{"delay":true,"risk":true,"remind":true,"platform":false,"stations":true}"""))
        assertTrue(out.contains(""""legs":[{"number":"2M12","trip_id":"t1","route":"SE","from":"A","from_name":"Alpha","to":"B","to_name":"Beta","dep":"07:50","arr":"08:12","walk":0}]"""))
        // No day left means weekdays, a reminder the web doesn't offer means 30 (commutes.js parseJourney).
        assertEquals(listOf(1, 2, 3, 4, 5), Commutes.journeyView(Commutes.updateJourney(s, days = emptyList()).current)!!.days)
        assertEquals(30, Commutes.journeyView(Commutes.updateJourney(s, remind = 20).current)!!.remind)
        // Forgotten: the commute stays, without its trains.
        val gone = Commutes.removeJourney(s)
        assertEquals("""{"v":2,"list":[{"from":{"id":"A","name":"Alpha","lon":1,"lat":2},"to":{"id":"B","name":"Beta","lon":3,"lat":4}}],"active":0,"draft":null}""", Commutes.serialize(gone))
        assertEquals(null, Commutes.journeyView(gone.current))
        // A commute without trains is left alone.
        assertEquals(gone, Commutes.updateJourney(gone, remind = 15))
    }

    @Test
    fun todaysStateOfASavedJourney() {
        fun leg(n: String, from: String, dep: String, arr: String, walk: Int = 0) = Commutes.JourneyLeg(n, "t$n", "R $n", from, "Station $from", dep, arr, walk)
        val legs = listOf(leg("1", "A", "07:50", "08:12"), leg("2", "B", "08:20", "09:00", walk = 120))
        // On time: 8 minutes less 2 of walking.
        val ok = Commutes.journeyStatus(legs, listOf(Commutes.LegRun(0, false), Commutes.LegRun(null, false)))
        assertEquals(listOf(Commutes.JourneyChange("Station B", 360, false)), ok.changes)
        assertFalse(ok.broken)
        // The first train 4 minutes late: 2 minutes left, at risk; 7 late: it can't be made.
        assertTrue(Commutes.journeyStatus(legs, listOf(Commutes.LegRun(240, false), null)).changes.single().risk)
        val missed = Commutes.journeyStatus(legs, listOf(Commutes.LegRun(420, false), null))
        assertEquals(-60, missed.changes.single().marginSecs)
        assertTrue(missed.broken)
        // The second train late too gives the time back; a cancelled train breaks it.
        assertFalse(Commutes.journeyStatus(legs, listOf(Commutes.LegRun(420, false), Commutes.LegRun(600, false))).broken)
        val gone = Commutes.journeyStatus(legs, listOf(null, Commutes.LegRun(null, true)))
        assertTrue(gone.broken)
        assertEquals(1, gone.canceledAt)
        // Across midnight the next train is the next day's.
        val night = listOf(leg("3", "A", "23:40", "23:58"), leg("4", "B", "00:10", "00:40"))
        assertEquals(720, Commutes.journeyStatus(night, emptyList()).changes.single().marginSecs)
    }
}
