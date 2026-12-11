package com.metranos.trainradar.nativeapp.ui

import com.metranos.trainradar.NativeScene
import com.metranos.trainradar.nativeapp.country.CountryRoots
import com.metranos.trainradar.nativeapp.live.AssetFeedSource
import com.metranos.trainradar.nativeapp.live.HttpFeedSource
import org.json.JSONObject

/**
 * What the web app gives the native map (web/main.js openNativeMap): the
 * country it shows and that country's bases from its configuration. Only
 * https bases and directories bundled in the APK are accepted; anything
 * else, and the screen doesn't open.
 */
data class NativeMapArgs(
    /** web/js/country.js code: "es", "uk", … */
    val country: String,
    /** The live feeds: an https base, a bundled directory, or "" (timetable only). */
    val live: String,
    /** Whether [live] has the bucket's status.json. */
    val status: Boolean,
    /** The bundled reference data ("data/", "data/uk/"), or "". */
    val data: String,
    /** The site's reference data (https), or "". */
    val remote: String,
    val lang: String,
    val start: CameraStart,
    /** "Train and line size": small, medium or large (web/js/map.js TRAIN_SIZES). */
    val size: String = "small",
    /** The country's time zone (web/js/country.js `zone`): the sheets' times. */
    val zone: String = "Europe/Madrid",
    /** The site (https), for links to share, or "". */
    val site: String = "",
    /** The buses Worker (https; web CONFIG.busBase), or "": the UK's Buses mode. */
    val bus: String = "",
    /** The reports backend (https; web CONFIG.reportsBase), or "": sending travellers' reports (the UK). */
    val reports: String = "",
    /** A link's target to open once the map is ready: "train:<number>", "station:<id>" or "busstop:<id>@<lon>,<lat>" (web native.js parseLink), or "". */
    val open: String = "",
    /** The web's bases before applyCountry and the countries offered (the country picker), or null. */
    val roots: CountryRoots? = null,
) {
    /** The size's factor on the trains' and lines' sizes. */
    val sizeFactor: Double get() = NativeScene.TRAIN_SIZES[size] ?: 0.5

    fun toJson(): String = JSONObject()
        .put("country", country).put("live", live).put("status", status).put("data", data).put("remote", remote)
        .put("lang", lang).put("lat", start.lat).put("lon", start.lon).put("zoom", (start.zoom - 0.5).toDouble()).put("size", size)
        .put("zone", zone).put("site", site).put("bus", bus).put("reports", reports).put("open", open)
        .apply { roots?.let { put("roots", it.toJson()) } }
        .toString()

    companion object {
        private val COUNTRY = Regex("^[a-z]{2}$")

        /** As parseLink accepts them: a train's number, or a station's id (some have colons). */
        private val OPEN = Regex("""^(train:[A-Za-z0-9._-]{1,40}|station:[A-Za-z0-9._:-]{1,60}|busstop:[A-Za-z0-9_-]{1,40}@-?\d{1,3}(\.\d{1,6})?,-?\d{1,2}(\.\d{1,6})?|busroute:[A-Za-z0-9 ._-]{1,12}@-?\d{1,3}(\.\d{1,6})?,-?\d{1,2}(\.\d{1,6})?|commute:\d{1,2})$""")
        private val LANG = Regex("^[a-zA-Z-]{2,8}$")
        private val ZONE = Regex("^[A-Za-z]+(/[A-Za-z_]+){1,2}$")

        /** A time zone the phone knows, by its IANA name; else Madrid's. */
        fun zoneOrDefault(z: String): String =
            if (ZONE.matches(z) && runCatching { java.time.ZoneId.of(z) }.isSuccess) z else "Europe/Madrid"

        /** The web app's arguments, or null when any is not one the native map accepts. */
        fun parse(json: String?): NativeMapArgs? {
            val o = runCatching { JSONObject(json ?: return null) }.getOrNull() ?: return null
            val country = o.optString("country", "es")
            val live = o.optString("live", "")
            val data = o.optString("data", "")
            val remote = o.optString("remote", "")
            val lang = o.optString("lang", "es")
            if (!COUNTRY.matches(country) || !LANG.matches(lang)) return null
            if (live.isNotEmpty() && !HttpFeedSource.isHttpsBase(live) && !AssetFeedSource.isAssetDir(live)) return null
            if (data.isNotEmpty() && !AssetFeedSource.isAssetDir(data)) return null
            if (remote.isNotEmpty() && !HttpFeedSource.isHttpsBase(remote)) return null
            if (data.isEmpty() && remote.isEmpty() && live.isEmpty()) return null
            val lat = o.optDouble("lat", Double.NaN)
            val lon = o.optDouble("lon", Double.NaN)
            val zoom = o.optDouble("zoom", Double.NaN)
            val start = if (lat in -85.0..85.0 && lon in -180.0..180.0 && zoom in 0.0..20.0) {
                CameraStart.fromWeb(lat, lon, zoom)
            } else {
                CameraStart.SPAIN
            }
            return NativeMapArgs(
                country = country,
                live = live,
                status = o.optBoolean("status", false) && HttpFeedSource.isHttpsBase(live),
                data = data,
                remote = remote,
                lang = lang,
                start = start,
                size = o.optString("size", "small").takeIf { it in NativeScene.TRAIN_SIZES } ?: "small",
                zone = zoneOrDefault(o.optString("zone", "")),
                site = o.optString("site", "").takeIf { HttpFeedSource.isHttpsBase(it) } ?: "",
                bus = o.optString("bus", "").takeIf { HttpFeedSource.isHttpsBase(it) } ?: "",
                reports = o.optString("reports", "").takeIf { HttpFeedSource.isHttpsBase(it) } ?: "",
                open = o.optString("open", "").takeIf { OPEN.matches(it) } ?: "",
                roots = CountryRoots.parse(o.optJSONObject("roots")),
            )
        }
    }
}
