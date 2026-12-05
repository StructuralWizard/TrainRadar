package com.metranos.trainradar;

import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * A bus stop's next departures for the bus stop widget, from the buses'
 * Worker (backend-bus /v1/stop/11/<x>/<y>/<id>: {r: [[number, operator]],
 * h: [headsign], d: [[unix seconds, route index, headsign index, trip]]}),
 * as web/js/buses.js reads it. No Android classes: tested on the JVM.
 */
final class BusBoard {
    /** The zoom of the Worker's tiles (web/js/buses.js TILE_Z). */
    static final int Z = 11;

    private BusBoard() {}

    /** One departure: when (unix seconds), the route's number, where to. */
    static final class Row {
        final long at;
        final String route;
        final String head;

        Row(long at, String route, String head) {
            this.at = at;
            this.route = route;
            this.head = head;
        }
    }

    /** "x/y" of the tile a place is in (web mercator, zoom Z). */
    static String tileKey(double lon, double lat) {
        double n = Math.pow(2, Z);
        double rad = Math.toRadians(Math.max(-85.0511, Math.min(85.0511, lat)));
        int x = (int) Math.floor((lon + 180) / 360 * n);
        int y = (int) Math.floor((1 - Math.log(Math.tan(rad) + 1 / Math.cos(rad)) / Math.PI) / 2 * n);
        int max = (int) n - 1;
        return Math.max(0, Math.min(max, x)) + "/" + Math.max(0, Math.min(max, y));
    }

    /** The departures from a minute before `nowS` on, at most `max`. */
    static List<Row> rows(JSONObject board, long nowS, int max) {
        List<Row> out = new ArrayList<>();
        JSONArray d = board == null ? null : board.optJSONArray("d");
        if (d == null) return out;
        JSONArray routes = board.optJSONArray("r");
        JSONArray heads = board.optJSONArray("h");
        for (int i = 0; i < d.length() && out.size() < max; i++) {
            JSONArray dep = d.optJSONArray(i);
            if (dep == null || dep.optLong(0) < nowS - 60) continue;
            JSONArray route = routes == null ? null : routes.optJSONArray(dep.optInt(1, -1));
            String head = heads == null ? "" : heads.optString(dep.optInt(2, -1), "");
            out.add(new Row(dep.optLong(0), route == null ? "" : route.optString(0, ""), head));
        }
        return out;
    }

    /** A saved stop's id for a widget: "<x>/<y>/<stop id>", or "" for a bad one. */
    static String widgetId(JSONObject stop) {
        String id = stop == null ? "" : stop.optString("id");
        if (!id.matches("[A-Za-z0-9_-]{1,40}") || !stop.has("lon") || !stop.has("lat")) return "";
        return tileKey(stop.optDouble("lon"), stop.optDouble("lat")) + "/" + id;
    }

    /** The app link that opens the stop: "<stop id>@<lon>,<lat>" (web/js/native.js busLinkId). */
    static String linkId(JSONObject stop) {
        return String.format(java.util.Locale.ROOT, "%s@%.5f,%.5f", stop.optString("id"), stop.optDouble("lon"), stop.optDouble("lat"));
    }
}
