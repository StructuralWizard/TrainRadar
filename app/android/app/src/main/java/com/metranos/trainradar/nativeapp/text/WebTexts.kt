package com.metranos.trainradar.nativeapp.text

import org.json.JSONObject
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.floor

/**
 * The web app's texts (web/js/i18n*.js, every language), as the build puts
 * them in the assets (app/android/i18n/texts.mjs), with the web's t()
 * rules: the language's text, else English (Spanish for Spanish), else
 * Spanish, else the key; `{name}` filled from [vars]. [read] gives a
 * language's JSON (null when there is none).
 */
class WebTexts(lang: String, private val read: (String) -> String?) {
    private val cache = HashMap<String, Map<String, String>?>()

    private fun strings(l: String): Map<String, String>? = cache.getOrPut(l) {
        read(l)?.let { json ->
            val o = JSONObject(json)
            o.keys().asSequence().associateWith { o.getString(it) }
        }
    }

    /** The language the texts are in: [lang] when there are texts for it, else Spanish (as t()). */
    val lang: String = if (strings(lang) != null) lang else "es"

    fun t(key: String, vararg vars: Pair<String, Any>): String {
        val own = strings(lang) ?: emptyMap()
        val es = strings("es") ?: emptyMap()
        val fallback = if (lang == "es") es else strings("en") ?: emptyMap()
        val s = own[key] ?: fallback[key] ?: es[key] ?: key
        if (vars.isEmpty()) return s
        val m = vars.toMap()
        return PLACEHOLDER.replace(s) { r -> m[r.groupValues[1]]?.toString() ?: r.value }
    }

    /** The language's locale for numbers (i18n.js LOCALES). */
    val locale: Locale = Locale.forLanguageTag(LOCALES[this.lang] ?: "es-ES")

    companion object {
        private val PLACEHOLDER = Regex("""\{(\w+)\}""")

        /** i18n.js LOCALES. */
        val LOCALES = mapOf(
            "es" to "es-ES", "en" to "en-GB", "pt" to "pt-PT", "ja" to "ja-JP", "fr" to "fr-FR", "de" to "de-DE", "it" to "it-IT",
            "nl" to "nl-NL", "da" to "da-DK", "sv" to "sv-SE", "nb" to "nb-NO", "fi" to "fi-FI", "pl" to "pl-PL", "cs" to "cs-CZ",
            "sk" to "sk-SK", "hu" to "hu-HU", "et" to "et-EE", "zh" to "zh-CN", "zh-TW" to "zh-TW", "zh-HK" to "zh-HK", "tl" to "fil-PH",
        )

        /** From the APK's assets (texts/<lang>.json). */
        fun fromAssets(assets: android.content.res.AssetManager, lang: String): WebTexts = WebTexts(lang) { l ->
            runCatching { assets.open("texts/$l.json").use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull()
        }
    }
}

/**
 * web/js/format.js and the delay helpers of sheetui.js, for the native
 * screens: times in the country's own time zone [zone].
 */
class Format(val tx: WebTexts, zone: String) {
    /** The country's time zone (Europe/Madrid when unknown). */
    val zoneId: ZoneId = runCatching { ZoneId.of(zone) }.getOrDefault(ZoneId.of("Europe/Madrid"))
    private val clock = DateTimeFormatter.ofPattern("HH:mm").withZone(zoneId)

    /** "18:42" for unix seconds, in the country's time zone. */
    fun clock(unixSecs: Long): String = clock.format(Instant.ofEpochSecond(unixSecs))

    fun count(n: Long): String = NumberFormat.getIntegerInstance(tx.locale).format(n)

    /** "+7 min", "On time" (within a minute), "2 min early", "—". */
    fun delay(secs: Int?): String {
        if (secs == null) return tx.t("unknown")
        val m = (secs / 60.0).roundHalfUp()
        if (m == 0L) return tx.t("onTime")
        return if (m > 0) tx.t("late", "m" to m) else tx.t("early", "m" to -m)
    }

    /** Short delay for pills: "+12", "On time", "no data". */
    fun delayShort(secs: Int?): String {
        if (secs == null) return tx.t("legendUnknown")
        val m = (secs / 60.0).roundHalfUp()
        return if (m <= 0) tx.t("onTime") else "+${count(m)}"
    }

    /** A duration: "40 s", "3 min", "1 h 5 min". */
    fun duration(secs: Double): String {
        val s = maxOf(0L, secs.roundHalfUp())
        if (s < 60) return "$s s"
        val m = (s / 60.0).roundHalfUp()
        if (m < 60) return "$m min"
        val h = floor(m / 60.0).toLong()
        if (h >= 48) return tx.t("daysCount", "n" to (h / 24.0).roundHalfUp())
        return if (m % 60 != 0L) "$h h ${m % 60} min" else "$h h"
    }

    fun ago(secs: Double): String = tx.t("ago", "t" to duration(secs))

    /** "850 m", "4,2 km" (es) / "4.2 km" (en), "123 km". */
    fun distance(metres: Double): String {
        if (metres < 1000) return "${(metres / 10).roundHalfUp() * 10} m"
        val km = metres / 1000
        val nf = NumberFormat.getNumberInstance(tx.locale).apply { maximumFractionDigits = if (km < 10) 1 else 0 }
        return "${nf.format(km)} km"
    }

    /** "now", "in 4 min" (ui.js minutesUntil). */
    fun minutesUntil(unixSecs: Long, nowMs: Long): String {
        val m = ((unixSecs - nowMs / 1000.0) / 60).roundHalfUp()
        return if (m <= 0) tx.t("now") else tx.t("inMin", "m" to m)
    }

    companion object {
        /** JavaScript's Math.round: halves up, also for negatives. */
        fun Double.roundHalfUp(): Long = floor(this + 0.5).toLong()

        /** Colour band, as the engine: 0 under 5 min, 1 5–14, 2 15+, 3 unknown. */
        fun delayClass(secs: Int?): Int = when {
            secs == null -> 3
            secs < 300 -> 0
            secs < 900 -> 1
            else -> 2
        }
    }
}
