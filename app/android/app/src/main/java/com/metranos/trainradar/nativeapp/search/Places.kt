package com.metranos.trainradar.nativeapp.search

import java.text.Collator
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** A station to search (the engine's stationsGeoJson). */
data class Station(
    val id: String,
    val name: String,
    val lat: Double,
    val lon: Double,
    /** The engine's services bits (1: long distance), 0 when unknown. */
    val services: Int = 0,
)

/** A province or autonomous community: its box [south, west, north, east]. */
data class Area(val code: String, val name: String, val alt: List<String>, val bbox: DoubleArray, val community: String = "") {
    override fun equals(other: Any?) = other is Area && other.code == code && other.name == name && other.alt == alt && other.bbox.contentEquals(bbox) && other.community == community
    override fun hashCode() = code.hashCode()
}

/** A city: its centre and the radius (km) that counts as in it. */
data class City(val code: String, val name: String, val alt: List<String>, val lat: Double, val lon: Double, val r: Double)

/** One search result: what it is, and how well it matched. */
sealed class PlaceHit(val score: Int) {
    abstract val name: String

    class OfCity(val city: City, score: Int) : PlaceHit(score) {
        override val name get() = city.name
    }

    class OfStation(val station: Station, score: Int) : PlaceHit(score) {
        override val name get() = station.name
    }

    class OfProvince(val area: Area, score: Int) : PlaceHit(score) {
        override val name get() = area.name
    }

    class OfCommunity(val area: Area, score: Int) : PlaceHit(score) {
        override val name get() = area.name
    }

    /** The box to show [south, west, north, east] (a station: none, it opens). */
    fun box(): DoubleArray? = when (this) {
        is OfCity -> Places.cityBox(city)
        is OfProvince -> area.bbox
        is OfCommunity -> area.bbox
        is OfStation -> null
    }
}

/**
 * Places to search and jump to (a port of web/js/places.js, with its
 * tests): the matching rules for station names (accents and case ignored,
 * words in any order, small typos forgiven) and Spain's cities, provinces
 * and autonomous communities. The lists are places.js's own; a JVM test
 * checks they stay the same.
 */
object Places {
    private val MARKS = Regex("[\\u0300-\\u036f]")
    private val NOT_WORD = Regex("[^a-z0-9ñ]+")
    private val ONE = Regex("^[a-z0-9ñ]$")
    private val SOME = Regex("^[a-z0-9ñ]+$")

    /** Lower case, no accents, punctuation as spaces. */
    fun fold(s: String?): String =
        Normalizer.normalize(s ?: "", Normalizer.Form.NFD).replace(MARKS, "").lowercase(Locale.ROOT).replace(NOT_WORD, " ").trim()

    /**
     * Where the query literally sits in a name, whatever its accents and
     * case: [start, end) in the name's UTF-16 characters, or null (a match
     * forgiven as a typo has nothing to mark).
     */
    fun matchRange(name: String?, q: String): IntRange? {
        val want = fold(q)
        if (want.isEmpty()) return null
        val n = name ?: ""
        // One folded character per code point of the name, so positions carry over.
        val starts = ArrayList<Int>()
        val folded = StringBuilder()
        var i = 0
        while (i < n.length) {
            val cp = n.codePointAt(i)
            starts += i
            val f = Normalizer.normalize(String(Character.toChars(cp)), Normalizer.Form.NFD).replace(MARKS, "").lowercase(Locale.ROOT)
            folded.append(if (ONE.matches(f)) f else if (f.length > 1 && SOME.matches(f)) f[0].toString() else " ")
            i += Character.charCount(cp)
        }
        starts += n.length
        val at = folded.indexOf(want)
        if (at < 0) return null
        return starts[at] until starts[at + want.length]
    }

    /** Edit distance with swaps of neighbours (optimal string alignment), stopping past [max]. */
    fun editDistance(a: String, b: String, max: Int = 3): Int {
        if (abs(a.length - b.length) > max) return max + 1
        var prev2: IntArray? = null
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            var best = i
            for (j in 1..b.length) {
                var v = min(min(prev[j] + 1, cur[j - 1] + 1), prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
                if (prev2 != null && i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) v = min(v, prev2[j - 2] + 1)
                cur[j] = v
                best = min(best, v)
            }
            if (best > max) return max + 1
            prev2 = prev
            prev = cur
        }
        return prev[b.length]
    }

    // Short words that say nothing about the place ("de", "la"…).
    private val STOP = setOf("de", "del", "la", "las", "el", "los", "l", "d", "i", "y", "a", "en")

    /**
     * How well [query] matches [name]: 100 exact, 90 the name starts with
     * it, 80 every word starts a word of the name (any order), 70 inside,
     * 40–60 with typos (one from 4 letters, two from 9), -1 no match.
     */
    fun matchScore(query: String, name: String): Int {
        val q = fold(query)
        val n = fold(name)
        if (q.isEmpty() || n.isEmpty()) return -1
        if (n == q) return 100
        if (n.startsWith(q)) return 90
        val words = n.split(" ")
        val qw = q.split(" ").filter { it.isNotEmpty() && it !in STOP }
        if (qw.isEmpty()) return if (n.contains(q)) 70 else -1
        if (qw.all { w -> words.any { it.startsWith(w) } }) return 80
        if (n.contains(q)) return 70
        // Typos: each query word near the start of some word of the name.
        var cost = 0
        for (w in qw) {
            if (w.length < 3) {
                if (words.none { it.startsWith(w) }) return -1
                continue
            }
            val allow = if (w.length >= 9) 2 else if (w.length >= 4) 1 else 0
            var best = allow + 1
            for (x in words) {
                // The whole word, or its start when the query word is cut short.
                for (part in linkedSetOf(x, x.take(max(0, w.length - 1)), x.take(w.length), x.take(w.length + 1))) {
                    if (part.isNotEmpty()) best = min(best, editDistance(w, part, allow))
                }
            }
            if (best > allow) return -1
            cost += best
        }
        return max(40, 60 - 10 * cost)
    }

    /** Distance in km between two points. */
    fun km(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = Math.PI / 180
        val x = (lon2 - lon1) * r * cos((lat1 + lat2) / 2 * r)
        val y = (lat2 - lat1) * r
        return sqrt(x * x + y * y) * 6371
    }

    /** The box to show for a city: its radius around the centre. */
    fun cityBox(c: City): DoubleArray {
        val dLat = c.r / 111
        val dLon = c.r / (111 * cos(c.lat * Math.PI / 180))
        return doubleArrayOf(c.lat - dLat, c.lon - dLon, c.lat + dLat, c.lon + dLon)
    }

    enum class Kind { CITY, STATION, PROVINCE, COMMUNITY }

    /**
     * Search everything: [stations], plus (in Spain, [areas]) the cities,
     * provinces and communities. Up to [limit] hits, best first; a city
     * beats its own stations, a station beats a province of the same name
     * only when it matches better.
     */
    fun search(query: String, stations: List<Station>, limit: Int = 8, kinds: Set<Kind> = Kind.entries.toSet(), areas: Boolean = true): List<PlaceHit> {
        if (fold(query).length < 2) return emptyList()
        val out = ArrayList<PlaceHit>()
        fun best(names: List<String>): Int = names.maxOf { matchScore(query, it) }
        if (areas && Kind.CITY in kinds) for (c in CITIES) best(listOf(c.name) + c.alt).let { if (it >= 0) out += PlaceHit.OfCity(c, it + 3) }
        if (Kind.STATION in kinds) for (s in stations) matchScore(query, s.name).let { if (it >= 0) out += PlaceHit.OfStation(s, it) }
        if (areas && Kind.PROVINCE in kinds) for (p in PROVINCES) best(listOf(p.name) + p.alt).let { if (it >= 0) out += PlaceHit.OfProvince(p, it + 1) }
        if (areas && Kind.COMMUNITY in kinds) for (c in COMMUNITIES) best(listOf(c.name) + c.alt).let { if (it >= 0) out += PlaceHit.OfCommunity(c, it + 1) }
        val es = Collator.getInstance(Locale.forLanguageTag("es"))
        fun rank(h: PlaceHit) = when (h) {
            is PlaceHit.OfCity -> 0
            is PlaceHit.OfStation -> 1
            is PlaceHit.OfProvince -> 2
            is PlaceHit.OfCommunity -> 3
        }
        out.sortWith(compareByDescending<PlaceHit> { it.score }.thenBy { rank(it) }.thenComparator { a, b -> es.compare(a.name, b.name) })
        return out.take(limit)
    }

    val COMMUNITIES: List<Area> = listOf(
        Area("an", "Andalucía", listOf(), doubleArrayOf(35.93, -7.53, 38.73, -1.63)),
        Area("ar", "Aragón", listOf(), doubleArrayOf(39.84, -2.18, 42.93, 0.78)),
        Area("as", "Asturias", listOf("Principado de Asturias"), doubleArrayOf(42.88, -7.19, 43.67, -4.51)),
        Area("cn", "Canarias", listOf(), doubleArrayOf(27.63, -18.17, 29.42, -13.33)),
        Area("cb", "Cantabria", listOf(), doubleArrayOf(42.75, -4.86, 43.52, -3.15)),
        Area("cl", "Castilla y León", listOf(), doubleArrayOf(40.08, -7.08, 43.24, -1.77)),
        Area("cm", "Castilla-La Mancha", listOf(), doubleArrayOf(38.02, -5.41, 41.33, -0.91)),
        Area("ct", "Cataluña", listOf("Catalunya"), doubleArrayOf(40.52, 0.15, 42.86, 3.34)),
        Area("ce", "Ceuta", listOf(), doubleArrayOf(35.16, -5.43, 35.92, -4.29)),
        Area("md", "Comunidad de Madrid", listOf(), doubleArrayOf(39.88, -4.58, 41.17, -3.05)),
        Area("vc", "Comunitat Valenciana", listOf("Comunidad Valenciana"), doubleArrayOf(37.84, -1.53, 40.79, 0.7)),
        Area("ex", "Extremadura", listOf(), doubleArrayOf(37.94, -7.55, 40.49, -4.64)),
        Area("ga", "Galicia", listOf(), doubleArrayOf(41.8, -9.31, 43.8, -6.73)),
        Area("ib", "Illes Balears", listOf("Baleares"), doubleArrayOf(38.64, 1.15, 40.1, 4.33)),
        Area("ri", "La Rioja", listOf(), doubleArrayOf(41.91, -3.14, 42.65, -1.67)),
        Area("ml", "Melilla", listOf(), doubleArrayOf(35.26, -2.98, 35.33, -2.92)),
        Area("nc", "Navarra", listOf("Nafarroa"), doubleArrayOf(41.91, -2.5, 43.32, -0.72)),
        Area("pv", "País Vasco", listOf("Euskadi"), doubleArrayOf(42.47, -3.45, 43.46, -1.72)),
        Area("mc", "Región de Murcia", listOf(), doubleArrayOf(37.37, -2.35, 38.76, -0.64)),
    )

    val PROVINCES: List<Area> = listOf(
        Area("15", "A Coruña", listOf("La Coruña"), doubleArrayOf(42.45, -9.31, 43.8, -7.66), "ga"),
        Area("02", "Albacete", listOf(), doubleArrayOf(38.02, -2.89, 39.42, -0.91), "cm"),
        Area("03", "Alicante", listOf("Alacant"), doubleArrayOf(37.84, -1.1, 38.89, 0.24), "vc"),
        Area("04", "Almería", listOf(), doubleArrayOf(35.93, -3.15, 37.92, -1.63), "an"),
        Area("33", "Asturias", listOf(), doubleArrayOf(42.88, -7.19, 43.67, -4.51), "as"),
        Area("06", "Badajoz", listOf(), doubleArrayOf(37.94, -7.34, 39.46, -4.64), "ex"),
        Area("08", "Barcelona", listOf(), doubleArrayOf(41.19, 1.35, 42.32, 2.78), "ct"),
        Area("48", "Bizkaia", listOf("Vizcaya"), doubleArrayOf(42.98, -3.45, 43.46, -2.41), "pv"),
        Area("09", "Burgos", listOf(), doubleArrayOf(41.45, -4.34, 43.2, -2.51), "cl"),
        Area("39", "Cantabria", listOf(), doubleArrayOf(42.75, -4.86, 43.52, -3.15), "cb"),
        Area("12", "Castellón", listOf("Castelló"), doubleArrayOf(39.71, -0.85, 40.79, 0.7), "vc"),
        Area("51", "Ceuta", listOf(), doubleArrayOf(35.16, -5.43, 35.92, -4.29), "ce"),
        Area("13", "Ciudad Real", listOf(), doubleArrayOf(38.34, -5.05, 39.58, -2.64), "cm"),
        Area("16", "Cuenca", listOf(), doubleArrayOf(39.22, -3.17, 40.66, -1.14), "cm"),
        Area("10", "Cáceres", listOf(), doubleArrayOf(39.03, -7.55, 40.49, -4.95), "ex"),
        Area("11", "Cádiz", listOf(), doubleArrayOf(36.0, -6.48, 37.06, -5.08), "an"),
        Area("14", "Córdoba", listOf(), doubleArrayOf(37.18, -5.59, 38.73, -4.0), "an"),
        Area("20", "Gipuzkoa", listOf("Guipúzcoa"), doubleArrayOf(42.89, -2.61, 43.4, -1.72), "pv"),
        Area("17", "Girona", listOf("Gerona"), doubleArrayOf(41.64, 1.72, 42.5, 3.34), "ct"),
        Area("18", "Granada", listOf(), doubleArrayOf(36.69, -4.33, 38.09, -2.2), "an"),
        Area("19", "Guadalajara", listOf(), doubleArrayOf(40.15, -3.55, 41.33, -1.53), "cm"),
        Area("21", "Huelva", listOf(), doubleArrayOf(36.79, -7.53, 38.21, -6.12), "an"),
        Area("22", "Huesca", listOf(), doubleArrayOf(41.34, -0.94, 42.93, 0.78), "ar"),
        Area("07", "Illes Balears", listOf("Baleares"), doubleArrayOf(38.64, 1.15, 40.1, 4.33), "ib"),
        Area("23", "Jaén", listOf(), doubleArrayOf(37.37, -4.29, 38.54, -2.43), "an"),
        Area("26", "La Rioja", listOf(), doubleArrayOf(41.91, -3.14, 42.65, -1.67), "ri"),
        Area("35", "Las Palmas", listOf(), doubleArrayOf(27.73, -15.84, 29.42, -13.33), "cn"),
        Area("24", "León", listOf(), doubleArrayOf(42.03, -7.08, 43.24, -4.73), "cl"),
        Area("25", "Lleida", listOf("Lérida"), doubleArrayOf(41.27, 0.32, 42.86, 1.86), "ct"),
        Area("27", "Lugo", listOf(), doubleArrayOf(42.32, -8.0, 43.77, -6.81), "ga"),
        Area("28", "Madrid", listOf(), doubleArrayOf(39.88, -4.58, 41.17, -3.05), "md"),
        Area("52", "Melilla", listOf(), doubleArrayOf(35.26, -2.98, 35.33, -2.92), "ml"),
        Area("30", "Murcia", listOf(), doubleArrayOf(37.37, -2.35, 38.76, -0.64), "mc"),
        Area("29", "Málaga", listOf(), doubleArrayOf(36.31, -5.61, 37.28, -3.76), "an"),
        Area("31", "Navarra", listOf("Nafarroa"), doubleArrayOf(41.91, -2.5, 43.32, -0.72), "nc"),
        Area("32", "Ourense", listOf("Orense"), doubleArrayOf(41.8, -8.37, 42.58, -6.73), "ga"),
        Area("34", "Palencia", listOf(), doubleArrayOf(41.75, -5.04, 43.06, -3.89), "cl"),
        Area("36", "Pontevedra", listOf(), doubleArrayOf(41.86, -8.95, 42.86, -7.86), "ga"),
        Area("37", "Salamanca", listOf(), doubleArrayOf(40.23, -6.94, 41.29, -5.08), "cl"),
        Area("38", "Santa Cruz de Tenerife", listOf("Tenerife"), doubleArrayOf(27.63, -18.17, 28.86, -16.11), "cn"),
        Area("40", "Segovia", listOf(), doubleArrayOf(40.63, -4.73, 41.59, -3.2), "cl"),
        Area("41", "Sevilla", listOf(), doubleArrayOf(36.84, -6.54, 38.2, -4.65), "an"),
        Area("42", "Soria", listOf(), doubleArrayOf(41.05, -3.55, 42.15, -1.77), "cl"),
        Area("43", "Tarragona", listOf(), doubleArrayOf(40.52, 0.15, 41.58, 1.65), "ct"),
        Area("44", "Teruel", listOf(), doubleArrayOf(39.84, -1.81, 41.36, 0.3), "ar"),
        Area("45", "Toledo", listOf(), doubleArrayOf(39.25, -5.41, 40.32, -2.9), "cm"),
        Area("46", "Valencia", listOf("València"), doubleArrayOf(38.68, -1.53, 40.21, -0.02), "vc"),
        Area("47", "Valladolid", listOf(), doubleArrayOf(41.09, -5.52, 42.32, -3.98), "cl"),
        Area("49", "Zamora", listOf(), doubleArrayOf(41.11, -7.04, 42.26, -5.22), "cl"),
        Area("50", "Zaragoza", listOf(), doubleArrayOf(40.93, -2.18, 42.75, 0.39), "ar"),
        Area("01", "Álava", listOf("Araba"), doubleArrayOf(42.47, -3.29, 43.22, -2.23), "pv"),
        Area("05", "Ávila", listOf(), doubleArrayOf(40.08, -5.74, 41.17, -4.16), "cl"),
    )

    val CITIES: List<City> = listOf(
        City("a-coruna", "A Coruña", listOf("La Coruña", "Coruña"), 43.362, -8.411, 4.0),
        City("albacete", "Albacete", listOf(), 38.995, -1.856, 4.0),
        City("alcala-de-henares", "Alcalá de Henares", listOf(), 40.482, -3.364, 5.0),
        City("algeciras", "Algeciras", listOf(), 36.128, -5.453, 4.0),
        City("alicante", "Alicante", listOf("Alacant"), 38.345, -0.483, 5.0),
        City("almeria", "Almería", listOf(), 36.834, -2.464, 4.0),
        City("avila", "Ávila", listOf(), 40.656, -4.7, 3.0),
        City("badajoz", "Badajoz", listOf(), 38.879, -6.97, 4.0),
        City("badalona", "Badalona", listOf(), 41.45, 2.247, 3.0),
        City("barcelona", "Barcelona", listOf(), 41.387, 2.17, 7.0),
        City("bilbao", "Bilbao", listOf("Bilbo"), 43.263, -2.935, 5.0),
        City("burgos", "Burgos", listOf(), 42.344, -3.697, 4.0),
        City("caceres", "Cáceres", listOf(), 39.475, -6.372, 4.0),
        City("cadiz", "Cádiz", listOf(), 36.529, -6.292, 3.0),
        City("cartagena", "Cartagena", listOf(), 37.606, -0.986, 4.0),
        City("castellon", "Castellón de la Plana", listOf("Castellón", "Castelló", "Castelló de la Plana"), 39.986, -0.051, 4.0),
        City("ciudad-real", "Ciudad Real", listOf(), 38.985, -3.927, 4.0),
        City("cordoba", "Córdoba", listOf(), 37.888, -4.779, 5.0),
        City("cuenca", "Cuenca", listOf(), 40.07, -2.137, 6.0),
        City("elche", "Elche", listOf("Elx"), 38.267, -0.698, 4.0),
        City("ferrol", "Ferrol", listOf(), 43.484, -8.233, 3.0),
        City("figueres", "Figueres", listOf("Figueras"), 42.266, 2.961, 3.0),
        City("getafe", "Getafe", listOf(), 40.306, -3.733, 4.0),
        City("gijon", "Gijón", listOf("Xixón"), 43.532, -5.661, 5.0),
        City("girona", "Girona", listOf("Gerona"), 41.979, 2.821, 4.0),
        City("granada", "Granada", listOf(), 37.177, -3.599, 5.0),
        City("guadalajara", "Guadalajara", listOf(), 40.633, -3.167, 6.0),
        City("huelva", "Huelva", listOf(), 37.261, -6.945, 4.0),
        City("huesca", "Huesca", listOf(), 42.136, -0.408, 3.0),
        City("irun", "Irún", listOf("Irun"), 43.338, -1.789, 3.0),
        City("jaen", "Jaén", listOf(), 37.779, -3.785, 4.0),
        City("jerez", "Jerez de la Frontera", listOf("Jerez"), 36.686, -6.137, 5.0),
        City("hospitalet", "L'Hospitalet de Llobregat", listOf("Hospitalet", "L'Hospitalet"), 41.36, 2.1, 3.0),
        City("leon", "León", listOf(), 42.599, -5.567, 4.0),
        City("lleida", "Lleida", listOf("Lérida"), 41.617, 0.62, 4.0),
        City("logrono", "Logroño", listOf(), 42.465, -2.445, 4.0),
        City("lugo", "Lugo", listOf(), 43.012, -7.556, 4.0),
        City("madrid", "Madrid", listOf(), 40.417, -3.704, 9.0),
        City("malaga", "Málaga", listOf(), 36.721, -4.421, 6.0),
        City("merida", "Mérida", listOf(), 38.916, -6.344, 4.0),
        City("mostoles", "Móstoles", listOf(), 40.322, -3.865, 4.0),
        City("murcia", "Murcia", listOf(), 37.984, -1.128, 5.0),
        City("ourense", "Ourense", listOf("Orense"), 42.336, -7.864, 4.0),
        City("oviedo", "Oviedo", listOf("Uviéu"), 43.362, -5.849, 4.0),
        City("palencia", "Palencia", listOf(), 42.01, -4.533, 3.0),
        City("pamplona", "Pamplona", listOf("Iruña", "Iruñea"), 42.812, -1.646, 5.0),
        City("ponferrada", "Ponferrada", listOf(), 42.546, -6.596, 4.0),
        City("pontevedra", "Pontevedra", listOf(), 42.431, -8.645, 4.0),
        City("sabadell", "Sabadell", listOf(), 41.548, 2.107, 4.0),
        City("salamanca", "Salamanca", listOf(), 40.965, -5.664, 4.0),
        City("san-sebastian", "San Sebastián", listOf("Donostia", "Donostia-San Sebastián"), 43.318, -1.981, 4.0),
        City("santander", "Santander", listOf(), 43.462, -3.81, 4.0),
        City("santiago", "Santiago de Compostela", listOf("Santiago"), 42.878, -8.544, 4.0),
        City("segovia", "Segovia", listOf(), 40.948, -4.118, 5.0),
        City("sevilla", "Sevilla", listOf("Seville"), 37.389, -5.984, 6.0),
        City("soria", "Soria", listOf(), 41.764, -2.468, 3.0),
        City("tarragona", "Tarragona", listOf(), 41.119, 1.245, 6.0),
        City("terrassa", "Terrassa", listOf("Tarrasa"), 41.563, 2.009, 4.0),
        City("teruel", "Teruel", listOf(), 40.344, -1.106, 3.0),
        City("toledo", "Toledo", listOf(), 39.862, -4.027, 4.0),
        City("valencia", "Valencia", listOf("València"), 39.47, -0.376, 6.0),
        City("valladolid", "Valladolid", listOf(), 41.652, -4.724, 5.0),
        City("vigo", "Vigo", listOf(), 42.24, -8.721, 5.0),
        City("vitoria", "Vitoria-Gasteiz", listOf("Vitoria", "Gasteiz"), 42.847, -2.672, 4.0),
        City("zamora", "Zamora", listOf(), 41.503, -5.745, 3.0),
        City("zaragoza", "Zaragoza", listOf("Saragossa"), 41.649, -0.889, 6.0),
    )
}
