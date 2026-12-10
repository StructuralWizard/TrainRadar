package com.metranos.trainradar.nativeapp.country

import java.text.Collator
import java.util.Locale

/**
 * What the app needs to know about each country (web/js/country.js
 * COUNTRY_INFO): the time zone its times are shown in, the first view
 * (MapLibre's zoom, as the web has it) and whether it has live feeds (else
 * every train goes by timetable).
 */
data class CountryInfo(val code: String, val zone: String, val lon: Double, val lat: Double, val zoom: Double, val live: Boolean)

object Countries {
    /** web/js/country.js COUNTRY_INFO, in its order. */
    val INFO: Map<String, CountryInfo> = listOf(
        CountryInfo("es", "Europe/Madrid", -3.7, 40.2, 5.2, true),
        CountryInfo("uk", "Europe/London", -2.6, 54.2, 5.0, true),
        CountryInfo("ie", "Europe/Dublin", -7.9, 53.4, 6.4, true),
        CountryInfo("fr", "Europe/Paris", 2.4, 46.6, 5.3, true),
        CountryInfo("lu", "Europe/Luxembourg", 6.13, 49.75, 8.6, false),
        CountryInfo("fi", "Europe/Helsinki", 25.5, 62.8, 4.9, true),
        CountryInfo("no", "Europe/Oslo", 10.4, 62.5, 4.6, true),
        CountryInfo("nl", "Europe/Amsterdam", 5.3, 52.2, 6.9, true),
        CountryInfo("sk", "Europe/Bratislava", 19.5, 48.7, 6.4, false),
        CountryInfo("ee", "Europe/Tallinn", 25.5, 58.7, 6.3, false),
        CountryInfo("ch", "Europe/Zurich", 8.2, 46.8, 6.9, true),
        CountryInfo("se", "Europe/Stockholm", 15.5, 61.0, 4.5, true),
        CountryInfo("pl", "Europe/Warsaw", 19.4, 52.0, 5.6, true),
        CountryInfo("at", "Europe/Vienna", 13.3, 47.6, 6.3, false),
        CountryInfo("cz", "Europe/Prague", 15.4, 49.8, 6.4, true),
        CountryInfo("it", "Europe/Rome", 12.5, 42.3, 5.2, false),
        CountryInfo("dk", "Europe/Copenhagen", 10.6, 56.0, 6.3, true),
        CountryInfo("hu", "Europe/Budapest", 19.4, 47.2, 6.4, false),
        CountryInfo("de", "Europe/Berlin", 10.4, 51.2, 5.4, true),
        CountryInfo("be", "Europe/Brussels", 4.6, 50.6, 7.2, true),
        CountryInfo("au", "Australia/Sydney", 147.5, -35.6, 5.6, true),
        CountryInfo("nz", "Pacific/Auckland", 175.2, -39.0, 5.9, true),
        CountryInfo("sg", "Asia/Singapore", 103.82, 1.35, 10.4, true),
        CountryInfo("pt", "Europe/Lisbon", -8.1, 39.6, 6.2, false),
        CountryInfo("jp", "Asia/Tokyo", 139.75, 35.69, 10.6, true),
        CountryInfo("tw", "Asia/Taipei", 120.97, 23.7, 7.0, false),
    ).associateBy { it.code }

    val CODES: List<String> = INFO.keys.toList()

    /** Other time zones in a country (Victoria's, Belfast's) → the country (country.js ZONE_ALIASES). */
    private val ZONE_ALIASES = mapOf(
        "Australia/Melbourne" to "au", "Australia/Canberra" to "au", "Europe/Belfast" to "uk", "Europe/Busingen" to "de",
        "Europe/Vaduz" to "ch", "Arctic/Longyearbyen" to "no", "Europe/Monaco" to "fr", "Pacific/Chatham" to "nz",
        "Atlantic/Madeira" to "pt", "Atlantic/Azores" to "pt",
    )

    /** The country of a time zone, or null (country.js countryOfZone). */
    fun ofZone(zone: String?): String? {
        if (zone.isNullOrEmpty()) return null
        ZONE_ALIASES[zone]?.let { return it }
        return CODES.firstOrNull { INFO.getValue(it).zone == zone }
    }

    /** The web's text key for a country's name ("countryEs", main.js COUNTRY_TEXT). */
    fun nameKey(code: String): String = "country" + code.replaceFirstChar { it.uppercaseChar() }

    /** The web's text key for "all of it" ("allSpain", "allUk"…). */
    fun allKey(code: String): String = if (code == "es") "allSpain" else "all" + code.replaceFirstChar { it.uppercaseChar() }

    /**
     * The countries to choose from (main.js COUNTRY_LIST): those offered, the
     * one shown, and for a tester the hidden ones; only codes the app knows.
     */
    fun offered(countries: List<String>, current: String, hidden: List<String>, tester: Boolean): List<String> =
        LinkedHashSet<String>().apply {
            addAll(countries)
            add(current)
            if (tester) addAll(hidden)
        }.filter { it in INFO }

    /**
     * The order shown (main.js countryChoices): the country shown first, then
     * every other one A–Z by its name in the app's language.
     */
    fun ordered(list: List<String>, current: String, name: (String) -> String, locale: Locale): List<String> {
        val c = Collator.getInstance(locale).apply { strength = Collator.SECONDARY }
        return list.sortedWith(compareBy<String> { if (it == current) 0 else 1 }.thenComparator { a, b -> c.compare(name(a), name(b)) })
    }
}
