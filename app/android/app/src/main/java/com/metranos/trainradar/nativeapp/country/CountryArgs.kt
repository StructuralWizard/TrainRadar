package com.metranos.trainradar.nativeapp.country

import com.metranos.trainradar.nativeapp.live.AssetFeedSource
import com.metranos.trainradar.nativeapp.live.HttpFeedSource
import com.metranos.trainradar.nativeapp.ui.NativeMapArgs
import org.json.JSONArray
import org.json.JSONObject

/**
 * The web app's bases before web/js/country.js applyCountry points them at a
 * country (main.js openNativeMap sends them as `roots`), and the countries it
 * offers: what the native picker needs to open another country the way the
 * web app does. Only https bases and bundled directories are kept.
 */
data class CountryRoots(
    val liveBase: String,
    val rtBase: String,
    val data: String,
    val remote: String,
    /** main.js COUNTRY_LIST: those offered, the one shown, a tester's hidden ones. */
    val countries: List<String>,
    /** Countries still being built (marked "in testing"). */
    val hidden: List<String> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("liveBase", liveBase).put("rtBase", rtBase).put("data", data).put("remote", remote)
        .put("countries", JSONArray(countries)).put("hidden", JSONArray(hidden))

    /**
     * Port of country.js applyCountry: the native map's arguments for
     * [code], with the language, train size and site of [from]; null when
     * the native map wouldn't accept them (NativeMapArgs.parse).
     */
    fun argsFor(code: String, from: NativeMapArgs): NativeMapArgs? {
        val info = Countries.INFO[code] ?: return null
        var data = this.data
        var remote = this.remote
        var liveBase = this.liveBase
        var rtBase = this.rtBase
        if (code != "es") {
            data = if (data.isEmpty()) "" else "${slash(data)}$code/"
            if (remote.isNotEmpty()) remote = "${slash(remote)}$code/"
            if (info.live) {
                fun sub(base: String) = if (base.isEmpty()) base else RT.replace(base, "$code/rt/")
                liveBase = sub(liveBase)
                rtBase = liveBase.ifEmpty { sub(rtBase) }
            } else {
                // No live feeds yet: nothing to poll, trains go by timetable.
                liveBase = ""
                rtBase = ""
            }
        }
        val o = JSONObject()
            .put("country", code)
            .put("live", liveBase.ifEmpty { rtBase })
            .put("status", liveBase.isNotEmpty())
            .put("data", data)
            .put("remote", remote)
            .put("lang", from.lang)
            .put("lon", info.lon).put("lat", info.lat).put("zoom", info.zoom)
            .put("size", from.size)
            .put("zone", info.zone)
            .put("site", from.site)
            .put("bus", from.bus)
            .put("reports", from.reports)
            .put("roots", toJson())
        return NativeMapArgs.parse(o.toString())
    }

    companion object {
        private val RT = Regex("rt/?$")
        private val CODE = Regex("^[a-z]{2}$")

        private fun slash(s: String) = if (s.endsWith("/")) s else "$s/"

        private fun base(s: String) = s.takeIf { HttpFeedSource.isHttpsBase(it) || AssetFeedSource.isAssetDir(it) } ?: ""

        /** The `roots` of the web app's arguments, or null when there are none. */
        fun parse(o: JSONObject?): CountryRoots? {
            o ?: return null
            fun codes(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { CODE.matches(it) } } ?: emptyList()
            return CountryRoots(
                liveBase = base(o.optString("liveBase", "")),
                rtBase = base(o.optString("rtBase", "")),
                data = o.optString("data", "").takeIf { AssetFeedSource.isAssetDir(it) } ?: "",
                remote = o.optString("remote", "").takeIf { HttpFeedSource.isHttpsBase(it) } ?: "",
                countries = codes("countries"),
                hidden = codes("hidden"),
            )
        }

        /**
         * Without the web's `roots` (an older web bundle): undo applyCountry on
         * the country's own bases. A country by timetable only has no live
         * base to undo, so the others open by timetable too.
         */
        fun derive(a: NativeMapArgs): CountryRoots {
            if (a.country == "es") return CountryRoots(if (a.status) a.live else "", a.live, a.data, a.remote, emptyList())
            val own = "${a.country}/"
            val live = if (a.live.endsWith("${own}rt/")) a.live.removeSuffix("${own}rt/") + "rt/" else ""
            return CountryRoots(
                liveBase = if (a.status) live else "",
                rtBase = live,
                data = a.data.removeSuffix(own),
                remote = a.remote.removeSuffix(own),
                countries = emptyList(),
            )
        }
    }
}
