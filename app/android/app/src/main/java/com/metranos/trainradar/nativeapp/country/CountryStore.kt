package com.metranos.trainradar.nativeapp.country

import android.content.Context

/** Text values by key (the app's shared preferences; a map in the tests). */
interface KeyValues {
    fun get(key: String): String?
    fun set(key: String, value: String)
}

/**
 * The country chosen, and the area last chosen in each country, where the
 * WebView app reads them: Capacitor Preferences' file (web/js/native.js
 * `prefs`), under the web's keys (country.js COUNTRY_KEY and areaKey). The
 * web app takes the country from there when it starts and when it comes
 * back to the front, so both apps show the same country.
 */
class CountryStore(private val kv: KeyValues) {
    /** The country chosen last, when it is one the app knows. */
    fun country(): String? = kv.get(COUNTRY_KEY)?.takeIf { it in Countries.INFO }

    fun setCountry(code: String) {
        require(code in Countries.INFO) { "unknown country" }
        kv.set(COUNTRY_KEY, code)
    }

    /** The area last chosen in [country] ("" or none: all of it). */
    fun area(country: String): String? = kv.get(areaKey(country))?.takeIf { it.isNotEmpty() }

    /** An area chosen in [country]; null: the whole country (stored as "", as the web does). */
    fun setArea(country: String, code: String?) = kv.set(areaKey(country), code ?: "")

    companion object {
        /** country.js COUNTRY_KEY. */
        const val COUNTRY_KEY = "country"

        /** Capacitor Preferences' file (AlertsWorker.PREFS). */
        const val PREFS = "CapacitorStorage"

        /** country.js areaKey. */
        fun areaKey(code: String) = "area-$code"

        fun of(context: Context): CountryStore {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return CountryStore(object : KeyValues {
                override fun get(key: String): String? = runCatching { p.getString(key, null) }.getOrNull()
                override fun set(key: String, value: String) {
                    p.edit().putString(key, value).apply()
                }
            })
        }
    }
}
