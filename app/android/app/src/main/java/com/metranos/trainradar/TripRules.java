package com.metranos.trainradar;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * When to say "get off" on a journey under way (docs/uk-multimodal/PLAN.md,
 * M3): by where the phone is when it knows, else by the clock. No Android
 * classes: tested on the JVM. Positions are used here, on the device, and
 * go nowhere.
 *
 * A trip (from web/main.js startGo): {"legs": [{"name", "lat", "lon",
 * "arr" (unix seconds, the ride's arrival at the stop to get off at),
 * "near" (metres from that stop at which to say it), "title", "text"}],
 * "ongoing": the ongoing notification's title, "done": the last one's text}.
 */
final class TripRules {
    /** A position older than this isn't trusted. */
    static final long FIX_FRESH_S = 90;
    /** Without a position: this long before the timetable's arrival. */
    static final long BEFORE_S = 120;
    /** With a position, never before this long ahead of the arrival (the
     * route may pass near its stop earlier, on the way out). */
    static final long EARLIEST_S = 25 * 60;
    /** The service gives up this long after the last arrival. */
    static final long GIVE_UP_S = 2 * 3600;

    private TripRules() {}

    static double metres(double lat0, double lon0, double lat1, double lon1) {
        double kx = Math.cos(Math.toRadians((lat0 + lat1) / 2));
        double dx = (lon1 - lon0) * kx;
        double dy = lat1 - lat0;
        return Math.sqrt(dx * dx + dy * dy) * 111_320;
    }

    /**
     * Whether to alert for `leg` now. `hasFix`: a position is known, taken at
     * `fixS` (unix seconds). Near the stop with a fresh position: yes (once
     * the arrival is less than EARLIEST_S away). No fresh position: by the
     * clock, BEFORE_S ahead of the arrival. A fresh position still far away
     * (running late): not yet, however late it is.
     */
    static boolean due(JSONObject leg, long nowS, boolean hasFix, double lat, double lon, long fixS) {
        long arr = leg.optLong("arr");
        boolean fresh = hasFix && nowS - fixS <= FIX_FRESH_S;
        if (fresh) {
            double d = metres(lat, lon, leg.optDouble("lat"), leg.optDouble("lon"));
            return d <= Math.max(100, leg.optDouble("near", 400)) && nowS >= arr - EARLIEST_S;
        }
        return nowS >= arr - BEFORE_S;
    }

    /** Whether the whole trip is over: no legs left, or long past the last. */
    static boolean over(JSONArray legs, int next, long nowS) {
        if (legs == null || next >= legs.length()) return true;
        JSONObject last = legs.optJSONObject(legs.length() - 1);
        return last == null || nowS > last.optLong("arr") + GIVE_UP_S;
    }

    /** A trip as the app sends it, or null when it has nothing to alert for. */
    static JSONObject parse(String json) {
        try {
            JSONObject t = new JSONObject(json);
            JSONArray legs = t.optJSONArray("legs");
            if (legs == null || legs.length() == 0 || legs.length() > 12) return null;
            for (int i = 0; i < legs.length(); i++) {
                JSONObject l = legs.optJSONObject(i);
                if (l == null || !l.has("lat") || !l.has("lon") || l.optLong("arr") <= 0) return null;
                if (Math.abs(l.optDouble("lat")) > 90 || Math.abs(l.optDouble("lon")) > 180) return null;
            }
            return t;
        } catch (Exception e) {
            return null;
        }
    }
}
