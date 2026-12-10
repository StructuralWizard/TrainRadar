package com.metranos.trainradar.nativeapp.search

import org.json.JSONArray

/** A train on the map that the search found (the engine's searchJson). */
data class TrainHit(val index: Int, val tripId: String, val number: String, val title: String, val destination: String)

/** What the search box shows: trains first, then places; [none] when nothing matched. */
data class SearchUi(
    val query: String,
    val trains: List<TrainHit> = emptyList(),
    val places: List<PlaceHit> = emptyList(),
    /** A train number to show on another day (plan ahead), or null. */
    val trainDay: String? = null,
) {
    val none: Boolean get() = query.isNotBlank() && trains.isEmpty() && places.isEmpty()
}

object Search {
    /** The engine's searchJson hits (web: renderSearch's train rows, titled as trainTitle). */
    fun trainHits(json: String): List<TrainHit> {
        if (json.isBlank() || json == "null") return emptyList()
        val a = JSONArray(json)
        return (0 until a.length()).map {
            val h = a.getJSONObject(it)
            val number = h.optString("number")
            val route = h.optString("route").ifEmpty { h.optString("line") }
            TrainHit(
                index = h.optInt("i", -1),
                tripId = h.optString("trip_id"),
                number = number,
                title = if (route.isNotEmpty()) "$route $number".trim() else number.ifEmpty { h.optString("trip_id") },
                destination = h.optString("destination"),
            )
        }
    }

    /**
     * The search (main.js renderSearch): up to 8 trains on the map, then up
     * to 6 places (stations everywhere, Spain's cities, provinces and
     * communities when [spain]); no places for a bare number.
     */
    fun run(query: String, trainsJson: String, stations: List<Station>, spain: Boolean): SearchUi {
        val q = query.trim()
        if (q.isEmpty()) return SearchUi(q)
        val places = if (q.all { it.isDigit() }) emptyList() else Places.search(q, stations, 6, areas = spain)
        return SearchUi(q, trainHits(trainsJson), places)
    }
}
