package com.metranos.trainradar.nativeapp.engine

import org.json.JSONObject

/** One region of a manifest: a timetable, maybe its track, its time zone. */
data class Region(
    val code: String,
    val file: String,
    val bytes: Long,
    val geometryFile: String?,
    /** false: timetable only (OUIGO); null in older data. */
    val live: Boolean?,
    val tz: String?,
    /** Its name ("Madrid", "Alta Velocidad, Larga y Media Distancia"). */
    val name: String = code,
    /** [south, west, north, east], or null. */
    val bbox: List<Double>? = null,
    /** The last day (YYYY-MM-DD) any of its trains runs in the file's window (plan ahead), or null. */
    val until: String? = null,
) {
    /** Whether its box holds the point, give or take [d] degrees. */
    fun near(lat: Double, lon: Double, d: Double): Boolean {
        val b = bbox ?: return false
        return b.size == 4 && lat >= b[0] - d && lon >= b[1] - d && lat <= b[2] + d && lon <= b[3] + d
    }
}

/**
 * A country's `manifest.json` (crates/refdata-build `Manifest`), as much as
 * the native app reads. [windowStart] is YYYY-MM-DD, [generatedAt] Unix
 * seconds.
 */
data class Manifest(
    val windowStart: String,
    val generatedAt: Long,
    val stationsFile: String,
    val regions: List<Region>,
    val networkFile: String?,
) {
    fun region(code: String): Region? = regions.firstOrNull { it.code == code }

    companion object {
        fun parse(json: String): Manifest {
            val o = JSONObject(json)
            val regions = ArrayList<Region>()
            val a = o.optJSONArray("regions")
            if (a != null) {
                for (i in 0 until a.length()) {
                    val r = a.getJSONObject(i)
                    regions += Region(
                        code = r.getString("code"),
                        file = checkedName(r.getString("file")),
                        bytes = r.optLong("bytes", 0),
                        geometryFile = r.optJSONObject("geometry")?.optString("file")?.takeIf { it.isNotEmpty() }?.let(::checkedName),
                        live = if (r.has("live") && !r.isNull("live")) r.optBoolean("live") else null,
                        tz = r.optString("tz", "").takeIf { it.isNotEmpty() && !r.isNull("tz") },
                        name = r.optString("name", "").ifEmpty { r.getString("code") },
                        bbox = r.optJSONArray("bbox")?.let { b -> (0 until b.length()).map { b.getDouble(it) } }?.takeIf { it.size == 4 },
                        until = r.optString("until", "").takeIf { it.isNotEmpty() && !r.isNull("until") },
                    )
                }
            }
            return Manifest(
                windowStart = o.optString("window_start", ""),
                generatedAt = o.optLong("generated_at", 0),
                stationsFile = checkedName(o.getJSONObject("stations").getString("file")),
                regions = regions,
                networkFile = o.optJSONObject("network")?.optString("file")?.takeIf { it.isNotEmpty() }?.let(::checkedName),
            )
        }

        /** A file the manifest names: a plain name in its own directory, never a path. */
        private fun checkedName(name: String): String {
            require(name.isNotEmpty() && !name.contains('/') && !name.contains('\\') && !name.contains("..")) { "bad file name in manifest" }
            return name
        }
    }
}

object RefData {
    /**
     * Regions that cover a whole country, loaded first (web/js/data.js
     * NATIONAL, in its order): Spain's AV/LD/MD, the UK, Ireland and the rest.
     */
    val NATIONAL = listOf(
        "ld", "uk", "uk-tfl", "ie", "fr", "fi", "no", "nl", "ch", "se", "pl", "at", "cz", "it", "dk", "hu", "de", "be",
        "au-nsw", "au-vic", "nz-wlg", "nz-akl", "sg", "pt", "pt-lis", "jp-tyo", "jp-kch", "jp-aom", "jp-ygt", "jp-tym",
        "jp-gif", "jp-mie", "jp-tks", "jp-kmm", "tw",
    )

    /** Port of web/js/data.js `newerData`: is [a] newer data than [b]? */
    fun newer(a: Manifest?, b: Manifest?): Boolean {
        if (b == null) return a != null
        if (a == null) return false
        return a.windowStart > b.windowStart || (a.windowStart == b.windowStart && a.generatedAt > b.generatedAt)
    }

    /**
     * The order regions load in: the national ones first, then the
     * timetable-only ones (small), then every other live region, small ones
     * first (web/js/data.js `start` and `loadAllInBackground`: the browser
     * waits for the map to come near a núcleo; the app loads them all, so
     * every train has its colour and direction).
     */
    fun loadOrder(m: Manifest): List<Region> {
        val out = LinkedHashMap<String, Region>()
        for (code in NATIONAL) m.region(code)?.let { out[it.code] = it }
        for (r in m.regions) if (r.live == false) out.putIfAbsent(r.code, r)
        for (r in m.regions.sortedBy { it.bytes }) out.putIfAbsent(r.code, r)
        return out.values.toList()
    }

    /** How many regions [loadOrder] gives before the rest: the map shows trains after these. */
    fun firstCount(m: Manifest): Int = loadOrder(m).count { it.code in NATIONAL || it.live == false }
}

/** What loading needs from the engine (NativeEngine, or a fake in the tests). */
interface EngineLoader {
    fun loadStations(bytes: ByteArray)
    fun setRegionZone(code: String, tz: String)
    fun loadTimetable(bytes: ByteArray)
    fun loadGeometry(bytes: ByteArray)
    fun loadNetwork(bytes: ByteArray)
}

/** Where reference data comes from: the APK's bundled copy, or the site's `data/`. */
interface DataSource {
    fun manifest(): Manifest
    fun file(name: String): ByteArray
}

/**
 * Loads a country's reference data into the engine as web/js/data.js does:
 * the newer of the bundled and the site's copy, stations, then each region's
 * timetable, its time zone and its track.
 */
class RefDataLoader(private val own: DataSource?, private val remote: DataSource?) {
    var manifest: Manifest? = null
        private set
    private var base: DataSource? = null

    /** Read both manifests and pick the newer; throws when neither can be read. */
    fun open(): Manifest {
        val mine = own?.let { runCatching { it.manifest() }.getOrNull() }
        val far = remote?.let { runCatching { it.manifest() }.getOrNull() }
        if (mine == null && far == null) throw IllegalStateException("no reference data")
        val useFar = RefData.newer(far, mine)
        base = if (useFar) remote else own
        return (if (useFar) far else mine)!!.also { manifest = it }
    }

    fun loadStations(engine: EngineLoader) {
        engine.loadStations(base!!.file(manifest!!.stationsFile))
    }

    /** The rail network (the map's track), when the data has one; false when not. */
    fun loadNetwork(engine: EngineLoader): Boolean {
        val f = manifest?.networkFile ?: return false
        engine.loadNetwork(base!!.file(f))
        return true
    }

    /** One region: its zone, timetable and (when it has one) track. A bad track keeps straight lines. */
    fun loadRegion(engine: EngineLoader, r: Region) {
        r.tz?.let { runCatching { engine.setRegionZone(r.code, it) } }
        engine.loadTimetable(base!!.file(r.file))
        r.geometryFile?.let { g -> runCatching { engine.loadGeometry(base!!.file(g)) } }
    }
}
