package com.metranos.trainradar.nativeapp.country

import com.metranos.trainradar.SceneMap
import com.metranos.trainradar.nativeapp.engine.Manifest
import com.metranos.trainradar.nativeapp.search.Places
import com.metranos.trainradar.nativeapp.search.Station
import org.json.JSONObject
import java.text.Collator
import java.text.Normalizer
import java.util.Locale

/** An area of a country to go to: its code and its box [south, west, north, east]. */
data class CountryArea(val code: String, val name: String, val bbox: List<Double>)

/** A group of areas under a heading (Spain's communities, its provinces). */
data class AreaGroup(val labelKey: String, val areas: List<CountryArea>)

/** One region of areas.json (tools/outlines/areas.py): its names by language and its box. */
data class PlaceRegion(val code: String, val names: Map<String, String>, val bbox: List<Double>)

/**
 * A country's areas (web/js/country.js areasOf, withPlaces, areaName): the
 * manifest's regions that are a part of the country, and where those are
 * fewer than two, the regions of areas.json that have stations.
 */
object Areas {
    /** Regions of a manifest that aren't areas: national timetables and ones covering the whole country. */
    private val NOT_AREAS = setOf("ld", "ouigo", "fi-l", "de-x")
    private val PAREN = Regex("^[A-Z][a-z]+ \\((.+)\\)$")

    /** "Germany (Berlin, Brandenburg)" → "Berlin, Brandenburg"; "TER Bretagne" → "Bretagne"; "Italy (Lombardy, Trenord)" → "Lombardy". */
    fun areaName(name: String): String {
        val n = name.trim().removePrefix("TER ")
        val m = PAREN.find(n)
        return (m?.groupValues?.get(1) ?: n).removeSuffix(", Trenord")
    }

    private fun collator(lang: String) = Collator.getInstance(Locale.forLanguageTag(lang)).apply { strength = Collator.SECONDARY }

    /** The manifest's regions that are areas of [code], A–Z in [lang] (country.js areasOf). */
    fun of(manifest: Manifest?, code: String, lang: String = "en"): List<CountryArea> {
        val regions = manifest?.regions ?: return emptyList()
        val national = if (code == "es") "ld" else code
        val c = collator(lang)
        return regions
            .filter { r -> r.bbox != null && SceneMap.isBox(r.bbox.toDoubleArray()) && r.code != national && r.code !in NOT_AREAS && !r.code.endsWith("-r") && (code != "es" || r.live != false) }
            .map { r -> CountryArea(r.code, areaName(r.name.ifEmpty { r.code }), r.bbox!!) }
            .filter { it.name.isNotEmpty() }
            .sortedWith { a, b -> c.compare(a.name, b.name) }
    }

    /** areas.json: each country's regions. */
    fun parsePlaces(json: String): Map<String, List<PlaceRegion>> {
        val o = JSONObject(json)
        val out = LinkedHashMap<String, List<PlaceRegion>>()
        for (k in o.keys()) {
            val a = o.optJSONArray(k) ?: continue
            out[k] = (0 until a.length()).mapNotNull { i ->
                val r = a.optJSONObject(i) ?: return@mapNotNull null
                val n = r.optJSONObject("names") ?: return@mapNotNull null
                val b = r.optJSONArray("bbox") ?: return@mapNotNull null
                if (b.length() != 4) return@mapNotNull null
                PlaceRegion(r.optString("code"), n.keys().asSequence().associateWith { n.getString(it) }, (0 until 4).map { b.getDouble(it) })
            }
        }
        return out
    }

    private fun fold(s: String) = Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")

    /**
     * [areas] with the regions of areas.json where the timetable has fewer
     * than two (country.js withPlaces): each kept when at least [min] of
     * [stations] are inside it and it isn't named like one of the timetable's
     * own; the timetable's own named in [lang] where areas.json names them.
     */
    fun withPlaces(
        areas: List<CountryArea>,
        doc: Map<String, List<PlaceRegion>>?,
        code: String,
        lang: String = "en",
        stations: List<Station> = emptyList(),
        min: Int = 2,
    ): List<CountryArea> {
        val rows = doc?.get(code)
        if (rows.isNullOrEmpty() || areas.size >= 2) return areas
        val known = areas.map { fold(it.name) }.toSet()
        fun inside(b: List<Double>): Boolean {
            var n = 0
            for (s in stations) if (s.lat >= b[0] && s.lat <= b[2] && s.lon >= b[1] && s.lon <= b[3] && ++n >= min) return true
            return false
        }
        fun name(r: PlaceRegion) = r.names[lang] ?: r.names["en"] ?: r.code
        val extra = rows
            .filter { r -> r.names.values.none { fold(it) in known } && inside(r.bbox) }
            .map { r -> CountryArea(r.code, name(r), r.bbox) }
        val own = areas.map { a ->
            val r = rows.firstOrNull { x -> x.names.values.any { fold(it) == fold(a.name) } }
            if (r != null) a.copy(name = r.names[lang] ?: a.name) else a
        }
        val c = collator(lang)
        return (own + extra).sortedWith { a, b -> c.compare(a.name, b.name) }
    }

    /** Spain's communities and provinces (main.js renderNetworks areaGroups), A–Z. */
    fun spainGroups(): List<AreaGroup> {
        val c = collator("es")
        fun group(key: String, prefix: String, list: List<com.metranos.trainradar.nativeapp.search.Area>) = AreaGroup(
            key,
            list.map { CountryArea("$prefix:${it.code}", it.name, it.bbox.toList()) }.sortedWith { a, b -> c.compare(a.name, b.name) },
        )
        return listOf(group("netCommunities", "ccaa", Places.COMMUNITIES), group("netProvinces", "prov", Places.PROVINCES))
    }

    /** Areas whose name has [query] in it, accents and case aside (the picker's search). */
    fun filter(areas: List<CountryArea>, query: String): List<CountryArea> {
        val q = fold(query.trim())
        return if (q.isEmpty()) areas else areas.filter { fold(it.name).contains(q) }
    }
}
