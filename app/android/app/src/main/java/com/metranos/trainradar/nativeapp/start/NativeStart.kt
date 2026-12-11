package com.metranos.trainradar.nativeapp.start

import android.content.Context
import com.metranos.trainradar.nativeapp.country.Countries
import com.metranos.trainradar.nativeapp.country.CountryRoots
import com.metranos.trainradar.nativeapp.more.MoreSettings
import com.metranos.trainradar.nativeapp.ui.NativeMapArgs
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * The native map's arguments without the WebView app (step N4, the native
 * app's own start): until now only the web page knew the build's addresses
 * (web/js/config.js) and handed them over when it opened the native map.
 * Here they are read from that same file in the bundle, with the country,
 * language and train size both apps share (Capacitor Preferences).
 */
object NativeStart {
    /** The build's config, as tools/build-web.sh writes it (the native app's own copy, AppAssets). */
    const val CONFIG_ASSET = AppAssets.ROOT + "js/config.js"
    private const val SHARED = "CapacitorStorage"

    /** `key: "value"` in config.js (the build script sets them with the same pattern). */
    fun text(js: String, key: String): String =
        Regex("""^\s*${Regex.escape(key)}:\s*"([^"\\]*)"\s*,?\s*$""", RegexOption.MULTILINE).find(js)?.groupValues?.get(1) ?: ""

    /** `key: ["a", "b"]` in config.js: the two-letter codes in it. */
    fun codes(js: String, key: String): List<String> {
        val inside = Regex("""^\s*${Regex.escape(key)}:\s*\[([^\]]*)]""", RegexOption.MULTILINE).find(js)?.groupValues?.get(1) ?: return emptyList()
        return Regex(""""([a-z]{2})"""").findAll(inside).map { it.groupValues[1] }.toList()
    }

    /**
     * The arguments main.js openNativeMap would send for [country], from
     * config.js's text: null when the file doesn't give a place to read the
     * data from, or the native map wouldn't accept them. A country the
     * build doesn't offer becomes its first (Spain's app: Spain).
     */
    fun fromConfig(js: String, country: String, lang: String, size: String): NativeMapArgs? {
        val offered = codes(js, "countries").ifEmpty { listOf("es") }
        val hidden = codes(js, "hiddenCountries")
        val code = country.takeIf { it in offered || it in hidden } ?: offered.first()
        val liveBase = text(js, "liveBase")
        val rtBase = text(js, "rtBase")
        val roots = JSONObject()
            .put("liveBase", liveBase).put("rtBase", rtBase)
            .put("data", text(js, "dataBase")).put("remote", text(js, "remoteDataBase"))
            .put("countries", JSONArray((offered + code).distinct())).put("hidden", JSONArray(hidden))
        val spain = Countries.INFO["es"] ?: return null
        // Spain's, as the page sends them before applyCountry moves the bases.
        val base = NativeMapArgs.parse(
            JSONObject()
                .put("country", "es")
                .put("live", liveBase.ifEmpty { rtBase })
                .put("status", liveBase.isNotEmpty())
                .put("data", text(js, "dataBase"))
                .put("remote", text(js, "remoteDataBase"))
                .put("lang", lang)
                .put("lon", spain.lon).put("lat", spain.lat).put("zoom", spain.zoom)
                .put("size", size)
                .put("zone", spain.zone)
                .put("site", text(js, "siteUrl"))
                .put("bus", text(js, "busBase"))
                .put("reports", text(js, "reportsBase"))
                .put("roots", roots)
                .toString(),
        ) ?: return null
        return if (code == "es") base else CountryRoots.parse(roots)?.argsFor(code, base)
    }

    /** The country to open on: the one both apps last showed, else the phone's if offered. */
    fun country(stored: String?, locale: Locale): String {
        if (!stored.isNullOrEmpty() && Regex("^[a-z]{2}$").matches(stored)) return stored
        val c = locale.country.lowercase(Locale.ROOT)
        return when (c) {
            "gb" -> "uk"
            in Countries.INFO.keys -> c
            else -> "es"
        }
    }

    /** The shared settings' values (web/js/settings: `web-settings`), or none. */
    private fun shared(context: Context): Map<String, String> {
        val json = context.getSharedPreferences(SHARED, Context.MODE_PRIVATE).getString("web-settings", null) ?: return emptyMap()
        return try {
            val o = JSONObject(json)
            o.keys().asSequence().associateWith { o.optString(it, "") }
        } catch (e: org.json.JSONException) {
            emptyMap()
        }
    }

    /** "Native app (preview)" is on (the WebView app mirrors its switch in the shared settings). */
    fun previewOn(context: Context): Boolean = shared(context)["native-preview"] == "1"

    /** One text of the build's config (config.js `key: "value"`), "" when missing. */
    fun configText(context: Context, key: String): String = try {
        text(context.assets.open(CONFIG_ASSET).bufferedReader().use { it.readText() }, key)
    } catch (e: java.io.IOException) {
        ""
    }

    /** What a link asks to open (NativeMapArgs.open), in [country] when the link names one. */
    data class StartLink(val country: String?, val open: String)

    private val TRAIN = Regex("^[A-Za-z0-9._-]{1,40}$")
    private val STATION = Regex("^[A-Za-z0-9._:-]{1,60}$")
    private val COUNTRY = Regex("^[a-z]{2}$")
    private val COMMUTE = Regex("^\\d{1,2}$")
    private val BUS_ROUTE = Regex("""^[A-Za-z0-9 ._-]{1,12}@-?\d{1,3}(\.\d{1,6})?,-?\d{1,2}(\.\d{1,6})?$""")
    private val BUS_STOP = Regex("""^[A-Za-z0-9_-]{1,40}@-?\d{1,3}(\.\d{1,6})?,-?\d{1,2}(\.\d{1,6})?$""")

    /**
     * An app link the native map opens itself (web/js/native.js parseLink):
     * `trainradar://train/<number>`, `trainradar://station/<id>`, both also
     * with the country first (`station/de/<id>`, the home-screen shortcuts),
     * and `trainradar://busstop/<cc>/<id>@<lon>,<lat>` (the bus stop widget).
     * [parts] are the host and the path's pieces, decoded. Null for anything
     * else. A saved bus route's (`busroute/<cc>/<route>@<lon>,<lat>`) and a
     * commute's (`commute/<cc>/<index>`), the home-screen shortcuts, too.
     */
    fun link(scheme: String?, parts: List<String>): StartLink? {
        if (scheme != "trainradar" || parts.size !in 2..3) return null
        val kind = parts[0]
        val country = if (parts.size == 3) parts[1].takeIf { COUNTRY.matches(it) } ?: return null else null
        val id = parts.last()
        return when {
            kind == "train" && TRAIN.matches(id) -> StartLink(country, "train:$id")
            kind == "station" && STATION.matches(id) -> StartLink(country, "station:$id")
            kind == "busstop" && BUS_STOP.matches(id) -> StartLink(country, "busstop:$id")
            kind == "busroute" && BUS_ROUTE.matches(id) -> StartLink(country, "busroute:$id")
            kind == "commute" && COMMUTE.matches(id) -> StartLink(country, "commute:$id")
            else -> null
        }
    }

    /** The native map's arguments for this phone now, or null (the WebView app opens instead). */
    fun args(context: Context): NativeMapArgs? = args(context, null)

    /**
     * The same, to open [link]: in the link's country when the build offers
     * it (kept as the country shown, as the web's openLink does), else in
     * the one shown now.
     */
    fun args(context: Context, link: StartLink?): NativeMapArgs? {
        val js = try {
            context.assets.open(CONFIG_ASSET).bufferedReader().use { it.readText() }
        } catch (e: java.io.IOException) {
            return null
        }
        val locale = context.resources.configuration.locales[0]
        val s = shared(context)
        val settings = MoreSettings.from(s, locale.language, MoreSettings.DEFAULT_SIZE)
        // The web's default language is the phone's when it has it, else English.
        val lang = s["lang"]?.takeIf { it in MoreSettings.LANGS } ?: locale.language.takeIf { it in MoreSettings.LANGS } ?: "en"
        val stored = context.getSharedPreferences(SHARED, Context.MODE_PRIVATE).getString("country", null)
        val offered = codes(js, "countries") + codes(js, "hiddenCountries")
        val there = link?.country?.takeIf { it in offered }
        if (there != null && there != stored) context.getSharedPreferences(SHARED, Context.MODE_PRIVATE).edit().putString("country", there).apply()
        val a = fromConfig(js, there ?: country(stored, locale), lang, settings.trainSize) ?: return null
        return if (link == null) a else a.copy(open = link.open)
    }
}
