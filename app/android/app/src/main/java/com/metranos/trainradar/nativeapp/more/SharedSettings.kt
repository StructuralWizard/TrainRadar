package com.metranos.trainradar.nativeapp.more

import com.metranos.trainradar.NativeScene
import com.metranos.trainradar.nativeapp.text.WebTexts

/**
 * Strings by key: the shared preferences file that the WebView app's
 * Capacitor Preferences writes (`CapacitorStorage`: favourites, trips, the
 * widgets' and alerts' settings), so both apps read and write the same values.
 */
interface KeyValues {
    fun get(key: String): String?
    fun set(key: String, value: String)
    /** Everything in it (web: prefs.clear()). */
    fun clear()
}

/** A [KeyValues] in memory (tests, previews). */
class MemoryKeyValues(initial: Map<String, String> = emptyMap()) : KeyValues {
    val map = LinkedHashMap(initial)
    override fun get(key: String) = map[key]
    override fun set(key: String, value: String) {
        map[key] = value
    }
    override fun clear() = map.clear()
}

/**
 * The settings the WebView keeps in localStorage that the native app shares
 * (web/js/sharedsettings.js): the WebView copies them, as the same strings,
 * to one key of CapacitorStorage, and takes the copy's values back when it
 * comes to the front. The native app reads and writes that copy.
 */
object SharedSettings {
    /** Capacitor Preferences' file. */
    const val FILE = "CapacitorStorage"
    const val KEY = "web-settings"
    val KEYS = listOf("lang", "basemap", "lefty", "train-size", "native-preview")

    /** parseShared: the copy's known values, or null when there is none. */
    fun parse(json: String?): Map<String, String>? {
        val o = Js.parseOrNull(json) as? Map<*, *> ?: return null
        val out = LinkedHashMap<String, String>()
        for (k in KEYS) (o[k] as? String)?.takeIf { it.length < 20 }?.let { out[k] = it }
        return out
    }

    /** The copy with [changes] made, its other values kept (compact, as the web writes it). */
    fun with(json: String?, changes: Map<String, String>): String {
        val out = LinkedHashMap<String, Any?>(parse(json) ?: emptyMap())
        for ((k, v) in changes) if (k in KEYS) out[k] = v
        return Js.stringify(out)
    }

    fun read(store: KeyValues): Map<String, String>? = parse(store.get(KEY))

    fun write(store: KeyValues, changes: Map<String, String>) = store.set(KEY, with(store.get(KEY), changes))
}

/**
 * What More shows and changes, from the shared copy; where the copy lacks a
 * value, what the WebView sent when it opened the native map ([lang],
 * [trainSize]), else the web's defaults.
 */
data class MoreSettings(
    /** web/js/i18n.js LANGS code. */
    val lang: String,
    /** "small", "medium" or "large" (web/js/map.js TRAIN_SIZES). */
    val trainSize: String,
    /** Left-handed mode. */
    val lefty: Boolean,
    /** The switch "Native app (preview)". */
    val nativePreview: Boolean,
    /** "standard" or "satellite": the WebView's map, carried in backups. */
    val basemap: String?,
) {
    /** The values as the WebView stores them ("1" on, "" off). */
    fun toShared(): Map<String, String> = buildMap {
        put("lang", lang)
        put("train-size", trainSize)
        put("lefty", if (lefty) "1" else "")
        put("native-preview", if (nativePreview) "1" else "")
        basemap?.let { put("basemap", it) }
    }

    /** "Train and line size": a tap moves to the next (web nextTrainSize). */
    fun nextTrainSize(): String {
        val names = SIZES
        return names[(names.indexOf(trainSize) + 1) % names.size]
    }

    companion object {
        /** web/js/i18n.js LANGS, in its order. */
        val LANGS: List<String> = WebTexts.LOCALES.keys.toList()
        val SIZES: List<String> = NativeScene.TRAIN_SIZES.keys.toList()
        const val DEFAULT_SIZE = "small"

        /** web SIZE_LABELS. */
        val SIZE_LABELS = mapOf("small" to "sizeSmall", "medium" to "sizeMedium", "large" to "sizeLarge")

        fun from(shared: Map<String, String>?, lang: String, trainSize: String): MoreSettings {
            val s = shared ?: emptyMap()
            return MoreSettings(
                lang = s["lang"]?.takeIf { it in LANGS } ?: lang.takeIf { it in LANGS } ?: "es",
                trainSize = s["train-size"]?.takeIf { it in SIZES } ?: trainSize.takeIf { it in SIZES } ?: DEFAULT_SIZE,
                lefty = s["lefty"] == "1",
                // The native app is open: the switch was on when it opened.
                nativePreview = s["native-preview"]?.let { it == "1" } ?: true,
                basemap = s["basemap"],
            )
        }
    }
}

/**
 * Pro, until step N5 (Pro and Play billing) brings its own: the answer the
 * WebView last cached (`pro-entitlement`, web/js/entitlement.js), trusted
 * offline as long as there (7 days, 30 for life).
 */
object CachedPro {
    const val KEY = "pro-entitlement"
    private const val DAY = 86_400_000.0

    fun isPro(json: String?, nowMs: Long): Boolean {
        val c = Js.parseOrNull(json) as? Map<*, *> ?: return false
        val pro = c["pro"] as? Boolean ?: return false
        val checked = (c["checkedAt"] as? Double)?.takeIf { it.isFinite() } ?: return false
        val days = if (c["lifetime"] == true) 30 else 7
        return pro && nowMs - checked <= days * DAY
    }
}
