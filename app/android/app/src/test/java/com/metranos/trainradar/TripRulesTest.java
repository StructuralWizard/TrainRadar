package com.metranos.trainradar;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public class TripRulesTest {
    static final long ARR = 1_800_000_000L;

    static JSONObject leg() throws Exception {
        // Victoria Street's stop; say it 350 m before.
        return new JSONObject("{\"name\":\"Victoria Street\",\"lat\":51.5035,\"lon\":-0.136,\"arr\":" + ARR + ",\"near\":350}");
    }

    @Test
    public void distances() {
        assertEquals(111_320, TripRules.metres(51, 0, 52, 0), 1);
        assertEquals(690, TripRules.metres(51.5, -0.13, 51.5, -0.12), 10);
    }

    @Test
    public void byThePositionWhenItIsFresh() throws Exception {
        JSONObject l = leg();
        // 250 m away, two minutes early: yes.
        assertTrue(TripRules.due(l, ARR - 120, true, 51.5035, -0.1396, ARR - 130));
        // A kilometre away, already past the timetable's time (running late): not yet.
        assertFalse(TripRules.due(l, ARR + 300, true, 51.5035, -0.150, ARR + 290));
        // Near the stop but half an hour before (the way out passes it): not yet.
        assertFalse(TripRules.due(l, ARR - 1800, true, 51.5035, -0.137, ARR - 1805));
    }

    @Test
    public void byTheClockWithoutAFreshPosition() throws Exception {
        JSONObject l = leg();
        assertFalse(TripRules.due(l, ARR - 300, false, 0, 0, 0));
        assertTrue(TripRules.due(l, ARR - 120, false, 0, 0, 0));
        // A position from five minutes ago isn't trusted: the clock decides.
        assertTrue(TripRules.due(l, ARR - 60, true, 51.6, -0.3, ARR - 360));
    }

    @Test
    public void whenATripIsOverAndWhatIsATrip() throws Exception {
        JSONArray legs = new JSONArray().put(leg());
        assertFalse(TripRules.over(legs, 0, ARR));
        assertTrue(TripRules.over(legs, 1, ARR));
        assertTrue(TripRules.over(legs, 0, ARR + TripRules.GIVE_UP_S + 1));
        assertNotNull(TripRules.parse("{\"legs\":[" + leg() + "],\"ongoing\":\"On the way\"}"));
        assertNull(TripRules.parse("{\"legs\":[]}"));
        assertNull(TripRules.parse("{\"legs\":[{\"name\":\"x\",\"lat\":99,\"lon\":0,\"arr\":5}]}"));
        assertNull(TripRules.parse("{\"legs\":[{\"name\":\"x\"}]}"));
        assertNull(TripRules.parse("nope"));
        assertNull(TripRules.parse(null));
    }
}
