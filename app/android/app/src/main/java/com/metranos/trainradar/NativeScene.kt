package com.metranos.trainradar

import com.metranos.trainradar.nativeapp.buses.Buses
import org.json.JSONArray
import org.json.JSONObject

/** One train for the native map's layers (docs/plan-native-android.md, step N2). */
data class SceneTrain(
    /** Stable between updates (the engine's key: trip id or number), so the train glides. */
    val key: String,
    val lat: Double,
    val lon: Double,
    /** 0 on time, 1 5–14 min, 2 15+ or cancelled, 3 no data or timetable only. */
    val delayClass: Int,
    /** Degrees from north, null when unknown. */
    val bearing: Float?,
    /** "C5 · +3", shown from zoom 11; null for none. */
    val label: String?,
    /** Its index in the engine's positions (for trainJson), -1 when not the engine's. */
    val index: Int = -1,
    /** The engine's flags (1 stopped, 2 likely stopped, 4 timetable only, 8 commuter, 16 high speed, 32 medium). */
    val flags: Int = 0,
    /** Its route or line ("C5", "LO", "Victoria"): the UK's rows go by it. */
    val route: String = "",
)

/**
 * The native map's layers, built as web/js/map.js styles them and drawn by
 * #255's renderers: lines into tiles (SceneTiles), points on the canvas over
 * the map (SceneOverlay). Zooms are MapLibre's (Google's minus one), as in
 * Scene; sizes follow the "Train and line size" factor ([TRAIN_SIZES]).
 *
 * Free of Android classes: the JVM tests build the layers.
 */
object NativeScene {
    /** web/js/map.js TRAIN_SIZES. */
    val TRAIN_SIZES = mapOf("small" to 0.5, "medium" to 0.75, "large" to 1.0)

    /** web/js/map.js. */
    const val ARROW_ZOOM = 9f
    const val TRAIN_LABEL_ZOOM = 11f
    val DELAY_COLORS = longArrayOf(0xFF15803D, 0xFFB45309, 0xFFB91C1C, 0xFF64748B)
    private const val AV = 0xFF6D28D9
    private const val CONV = 0xFF0F766E
    private const val CER = 0xFFDC2626
    private const val METRIC = 0xFFB45309
    private const val NOTICE = 0xFFEA580C
    private val TRACK_W = doubleArrayOf(5.0, 2.5, 6.0, 4.0, 9.0, 5.5, 11.0, 7.0, 13.0, 10.0, 16.0, 13.0)
    private val CER_W = doubleArrayOf(6.0, 4.0, 9.0, 5.5, 11.0, 8.0, 13.0, 12.0, 16.0, 14.0)

    /** Icons the layers use (SceneImages): made by [NativeIcons]. */
    const val ICON_DOT = "tr-dot"
    const val ICON_HEAD = "tr-head"
    const val ICON_LABEL = "tr-label"

    // ---- Styles -------------------------------------------------------

    /**
     * A MapLibre `interpolate linear zoom` curve as Scene keeps it: the value
     * at each whole zoom 0–22, `stops` as zoom, value pairs, each value times [k].
     */
    fun curve(stops: DoubleArray, k: Double = 1.0, extra: Double = 0.0): Scene.Num {
        val by = FloatArray(Scene.ZOOMS) { z -> (interpolate(stops, z.toDouble(), extra) * k).toFloat() }
        return Scene.Num(by[0], by)
    }

    /** The value of a linear zoom curve at [zoom] (clamped at both ends); [extra] added to every output. */
    fun interpolate(stops: DoubleArray, zoom: Double, extra: Double = 0.0): Double {
        val n = stops.size / 2
        if (zoom <= stops[0]) return stops[1] + extra
        for (i in 0 until n - 1) {
            val z0 = stops[2 * i]
            val z1 = stops[2 * i + 2]
            if (zoom <= z1) {
                val t = (zoom - z0) / (z1 - z0)
                return stops[2 * i + 1] + extra + (stops[2 * i + 3] - stops[2 * i + 1]) * t
            }
        }
        return stops[2 * n - 1] + extra
    }

    fun num(v: Double) = Scene.Num(v.toFloat(), null)

    /** An ARGB colour, its alpha times [opacity]. */
    fun colour(argb: Long, opacity: Double = 1.0): Scene.Colour {
        val a = (((argb ushr 24) and 0xff) * opacity).toLong().coerceIn(0, 255)
        return Scene.Colour(((a shl 24) or (argb and 0xffffff)).toInt(), null)
    }

    /** "#rrggbb" (the engine's line colours), else null. */
    fun hex(s: String?): Long? {
        if (s == null || !Regex("^#[0-9a-fA-F]{6}$").matches(s)) return null
        return 0xFF000000 or s.substring(1).toLong(16)
    }

    private fun line(w: Scene.Num, col: Scene.Colour, dash: FloatArray? = null): Scene.Style = Scene.Style.of(JSONObject()).apply {
        t = "ln"
        this.w = w
        this.col = col
        cap = "round"
        this.dash = dash
    }

    // ---- Lines (tiles) ------------------------------------------------

    /** One GeoJSON feature's lines as Scene parts (Mercator x, y pairs); empty for other geometries. */
    fun parts(geometry: JSONObject?): Array<DoubleArray> {
        if (geometry == null) return emptyArray()
        val coords = geometry.optJSONArray("coordinates") ?: return emptyArray()
        val lines: List<JSONArray> = when (geometry.optString("type")) {
            "LineString" -> listOf(coords)
            "MultiLineString" -> (0 until coords.length()).map { coords.getJSONArray(it) }
            else -> return emptyArray()
        }
        return lines.map { l ->
            DoubleArray(l.length() * 2).also { xy ->
                for (i in 0 until l.length()) {
                    val p = l.getJSONArray(i)
                    xy[2 * i] = MapMath.mercX(p.getDouble(0))
                    xy[2 * i + 1] = MapMath.mercY(p.getDouble(1))
                }
            }
        }.filter { it.size >= 4 }.toTypedArray()
    }

    private class Item(val parts: Array<DoubleArray>, val style: Int)

    private fun shapesLayer(id: String, z: Int, styles: List<Scene.Style>, items: List<Item>, group: String = "rail"): Scene.Layer {
        val l = Scene.Layer()
        l.id = id
        l.kind = "lines"
        l.mode = "tile"
        l.group = group
        l.z = z
        l.styles = styles.toTypedArray()
        l.parts = items.map { it.parts }.toTypedArray()
        l.style = items.map { it.style }.toIntArray()
        l.bbox = DoubleArray(items.size * 4)
        items.forEachIndexed { i, it ->
            var minx = Double.MAX_VALUE
            var miny = Double.MAX_VALUE
            var maxx = -Double.MAX_VALUE
            var maxy = -Double.MAX_VALUE
            for (xy in it.parts) {
                var k = 0
                while (k + 1 < xy.size) {
                    minx = minOf(minx, xy[k]); maxx = maxOf(maxx, xy[k])
                    miny = minOf(miny, xy[k + 1]); maxy = maxOf(maxy, xy[k + 1])
                    k += 2
                }
            }
            l.bbox[4 * i] = minx; l.bbox[4 * i + 1] = miny; l.bbox[4 * i + 2] = maxx; l.bbox[4 * i + 3] = maxy
        }
        l.n = items.size
        return l
    }

    private fun features(geojson: String): List<JSONObject> {
        val a = JSONObject(geojson).optJSONArray("features") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }

    /**
     * The rail network by kind of track (the engine's `trackGeoJson`): for
     * metre gauge, conventional and high speed (on top), a white casing and
     * the line in its colour; track out of use faded.
     */
    fun track(geojson: String, k: Double, kinds: Set<String> = setOf("md", "ld", "av")): List<Scene.Layer> {
        val all = features(geojson)
        val out = ArrayList<Scene.Layer>()
        var z = 10
        for (kind in listOf("md", "ld", "av").filter { it in kinds }) {
            val mine = all.filter { it.optJSONObject("properties")?.optBoolean(kind) == true }
            val casing = mine.map { Item(parts(it.optJSONObject("geometry")), 0) }.filter { it.parts.isNotEmpty() }
            out += shapesLayer("track-$kind-casing", z++, listOf(line(curve(TRACK_W, k, 3.0), colour(0xFFFFFFFF, 0.9))), casing)
            val styles = ArrayList<Scene.Style>()
            val styleOf = HashMap<Pair<Long, Double>, Int>()
            val items = ArrayList<Item>()
            for (f in mine) {
                val p = f.optJSONObject("properties") ?: JSONObject()
                val base = when {
                    kind == "av" -> AV
                    kind == "md" && p.optString("kind") == "metric" -> METRIC
                    else -> CONV
                }
                val opacity = if (p.optBoolean("disused")) 0.4 else 0.95
                val st = styleOf.getOrPut(base to opacity) {
                    styles += line(curve(TRACK_W, k), colour(base, opacity))
                    styles.size - 1
                }
                val parts = parts(f.optJSONObject("geometry"))
                if (parts.isNotEmpty()) items += Item(parts, st)
            }
            out += shapesLayer("track-$kind", z++, styles.ifEmpty { listOf(line(curve(TRACK_W, k), colour(CONV))) }, items)
        }
        return out
    }

    /**
     * Cercanías lines in their colours (the engine's `linesGeoJson`) over the
     * track, with a white casing; dashed orange over a line a notice names.
     */
    fun lines(geojson: String, k: Double, keep: (JSONObject) -> Boolean = { true }): List<Scene.Layer> {
        val fs = features(geojson).filter { keep(it.optJSONObject("properties") ?: JSONObject()) }
        val casing = ArrayList<Item>()
        val items = ArrayList<Item>()
        val notices = ArrayList<Item>()
        val styles = ArrayList<Scene.Style>()
        val byColour = HashMap<Long, Int>()
        for (f in fs) {
            val p = f.optJSONObject("properties") ?: JSONObject()
            val parts = parts(f.optJSONObject("geometry"))
            if (parts.isEmpty()) continue
            val c = hex(p.optString("color")) ?: CER
            val st = byColour.getOrPut(c) {
                styles += line(curve(CER_W, k), colour(c, 0.95))
                styles.size - 1
            }
            casing += Item(parts, 0)
            items += Item(parts, st)
            if (p.optBoolean("notice")) notices += Item(parts, 0)
        }
        return listOf(
            shapesLayer("lines-casing", 20, listOf(line(curve(CER_W, k, 3.0), colour(0xFFFFFFFF, 0.9))), casing),
            shapesLayer("lines", 21, styles.ifEmpty { listOf(line(curve(CER_W, k), colour(CER))) }, items),
            shapesLayer("lines-notice", 22, listOf(line(curve(CER_W, k), colour(NOTICE, 0.85), floatArrayOf(1.5f, 1.5f))), notices),
        )
    }

    /**
     * The rail layers the map draws: none in bus mode, as on the website
     * (web/main.js: "Buses only" hides the lines, the track, the stations
     * and the notices' lines, not just the trains).
     */
    fun railShown(busMode: Boolean, layers: List<Scene.Layer>): List<Scene.Layer> = if (busMode) emptyList() else layers

    // ---- Points (canvas) ----------------------------------------------

    private fun pointsLayer(id: String, z: Int, minzoom: Float, maxzoom: Float, styles: List<Scene.Style>, n: Int, fill: (Scene.Layer) -> Unit): Scene.Layer {
        val l = Scene.Layer()
        l.id = id
        l.kind = "points"
        l.mode = "canvas"
        l.z = z
        l.minzoom = minzoom
        l.maxzoom = maxzoom
        l.styles = styles.toTypedArray()
        l.n = n
        l.x = DoubleArray(n); l.y = DoubleArray(n); l.style = IntArray(n); l.rot = FloatArray(n); l.sort = FloatArray(n); l.weight = FloatArray(n)
        l.keys = Array(n) { "" }
        l.texts = Array(n) { "" }
        fill(l)
        return l
    }

    /** Station services bits (crates/proto): 1 long distance, 2 Cercanías; 3 both. */
    private fun stationStyle(services: Int): Scene.Style = Scene.Style.of(JSONObject()).apply {
        val big = services == 3
        t = "c"
        fill = colour(0xFFFFFFFF)
        r = curve(doubleArrayOf(6.0, if (big) 3.0 else 2.5, 8.0, if (big) 4.0 else 3.0, 11.0, if (big) 7.0 else 5.0, 14.0, if (big) 10.0 else 7.0))
        sw = curve(doubleArrayOf(6.0, 1.5, 11.0, if (big) 3.5 else 2.5, 14.0, if (big) 4.0 else 3.0))
        stroke = colour(if (big) 0xFF1F2937 else if (services == 2) CER else CONV)
    }

    private fun stationLabel(size: Double): Scene.Style = Scene.Style.of(JSONObject()).apply {
        t = "s"
        tsz = num(size)
        tcol = colour(0xFF1F2937)
        thalo = colour(0xFFFFFFFF)
        thw = num(1.5)
        anchor = "top"
        toy = 1.1f
        topt = true
    }

    /** The station layers a tap opens (their keys are station ids). */
    val STATION_LAYERS = setOf("stations-ld", "stations")

    /**
     * Stations (the engine's `stationsGeoJson`): long-distance ones from zoom
     * 6, all from 9, white discs ringed in their service's colour; the big
     * ones (both services) named from 8, the rest from 11.
     */
    fun stations(geojson: String, keep: (JSONObject) -> Boolean = { true }): List<Scene.Layer> {
        data class St(val x: Double, val y: Double, val services: Int, val name: String, val id: String)
        val all = features(geojson).filter { keep(it.optJSONObject("properties") ?: JSONObject()) }.mapNotNull { f ->
            val g = f.optJSONObject("geometry") ?: return@mapNotNull null
            if (g.optString("type") != "Point") return@mapNotNull null
            val c = g.optJSONArray("coordinates") ?: return@mapNotNull null
            val p = f.optJSONObject("properties") ?: JSONObject()
            St(MapMath.mercX(c.getDouble(0)), MapMath.mercY(c.getDouble(1)), p.optInt("services", 1), p.optString("name"), p.optString("id"))
        }
        val styles = listOf(stationStyle(1), stationStyle(2), stationStyle(3))
        fun circles(id: String, z: Int, min: Float, max: Float, list: List<St>) = pointsLayer(id, z, min, max, styles, list.size) { l ->
            list.forEachIndexed { i, s ->
                l.x[i] = s.x; l.y[i] = s.y
                l.style[i] = (s.services.coerceIn(1, 3)) - 1
                l.sort[i] = s.services.toFloat()
                l.texts[i] = s.name
                l.keys[i] = s.id
            }
        }
        fun labels(id: String, z: Int, min: Float, size: Double, list: List<St>) = pointsLayer(id, z, min, 24f, listOf(stationLabel(size)), list.size) { l ->
            list.forEachIndexed { i, s ->
                l.x[i] = s.x; l.y[i] = s.y
                l.texts[i] = s.name
                l.sort[i] = -i.toFloat()
            }
        }
        val longDistance = all.filter { it.services % 2 == 1 }
        return listOf(
            circles("stations-ld", 30, 6f, 9f, longDistance),
            circles("stations", 31, 9f, 24f, all),
            labels("station-labels-big", 32, 8f, 12.5, all.filter { it.services == 3 }),
            labels("station-labels", 33, 11f, 11.5, all.filter { it.services != 3 }),
        )
    }

    /**
     * The trains (web/js/map.js "trains", "trains-ring", "train-labels"): a
     * disc in the delay's colour with a white rim, growing with the zoom
     * (times the size factor [k]); from zoom 9 a white arrow on it to where
     * it is heading; from 11 its label in a dark chip beside it.
     */
    fun trains(trains: List<SceneTrain>, k: Double, selected: String? = null, stopped: Boolean = true): List<Scene.Layer> {
        val size = curve(doubleArrayOf(4.0, 0.55, 6.0, 0.75, ARROW_ZOOM.toDouble(), 1.15, 12.0, 1.6, 15.0, 1.9), k)
        val discs = (0 until 4).map { c ->
            Scene.Style.of(JSONObject()).apply {
                t = "s"
                icon = ICON_DOT
                isz = size
                iop = num(1.0)
                icol = colour(DELAY_COLORS[c])
                ihalo = colour(0xFFFFFFFF)
                ihw = num(1.6)
                iallow = true
            }
        }
        val head = Scene.Style.of(JSONObject()).apply {
            t = "s"
            icon = ICON_HEAD
            isz = size
            iop = num(1.0)
            icol = colour(0xFFFFFFFF)
            ihalo = colour(0x00000000)
            ialign = "map"
            iallow = true
            iignore = true
        }
        val chip = Scene.Style.of(JSONObject()).apply {
            t = "s"
            icon = ICON_LABEL
            isz = num(1.0)
            iop = num(1.0)
            icol = colour(0xFF1F2937)
            ihalo = colour(0x00000000)
            fit = "both"
            fitpad = floatArrayOf(3f, 7f, 3f, 7f)
            tsz = num(11.5)
            tcol = colour(0xFFFFFFFF)
            anchor = "left"
            tox = 2.3f
        }
        val withHead = trains.filter { it.bearing != null }
        val labelled = trains.filter { !it.label.isNullOrEmpty() }
        // A train stopped between stations: a red ring (thinner when only likely).
        val halted = if (stopped) trains.filter { it.flags and (FLAG_STOPPED or FLAG_STOPPED_LIKELY) != 0 } else emptyList()
        val ringR = curve(doubleArrayOf(4.0, 7.0, 8.0, 12.0, 9.0, 14.0, 12.0, 18.0, 15.0, 21.0), k)
        val rings = listOf(2.5, 1.5).map { w ->
            Scene.Style.of(JSONObject()).apply {
                t = "c"
                r = ringR
                fill = colour(0x00000000)
                stroke = colour(0xFFB91C1C)
                sw = num(w)
            }
        }
        val sel = selected?.let { key -> trains.firstOrNull { it.key == key } }
        val selStyle = Scene.Style.of(JSONObject()).apply {
            t = "c"
            r = curve(doubleArrayOf(4.0, 9.0, 8.0, 13.0, 9.0, 15.0, 12.0, 20.0, 15.0, 24.0), k)
            fill = colour(0x2E1D4ED8)
            stroke = colour(0xFF1D4ED8)
            sw = num(2.0)
        }
        return listOf(
            pointsLayer("selected-ring", 38, 0f, 24f, listOf(selStyle), if (sel == null) 0 else 1) { l ->
                if (sel != null) place(l, 0, sel)
            },
            pointsLayer("stopped-ring", 39, 0f, 24f, rings, halted.size) { l ->
                halted.forEachIndexed { i, t -> place(l, i, t); l.style[i] = if (t.flags and FLAG_STOPPED != 0) 0 else 1 }
            },
            pointsLayer("trains", 40, 0f, 24f, discs, trains.size) { l ->
                trains.forEachIndexed { i, t -> place(l, i, t); l.style[i] = t.delayClass.coerceIn(0, 3); l.sort[i] = t.delayClass.toFloat() }
            },
            pointsLayer("trains-ring", 41, ARROW_ZOOM, 24f, listOf(head), withHead.size) { l ->
                withHead.forEachIndexed { i, t -> place(l, i, t); l.rot[i] = t.bearing ?: 0f; l.sort[i] = t.delayClass.toFloat() }
            },
            pointsLayer("train-labels", 42, TRAIN_LABEL_ZOOM, 24f, listOf(chip), labelled.size) { l ->
                labelled.forEachIndexed { i, t -> place(l, i, t); l.texts[i] = t.label!!; l.sort[i] = 3f - t.delayClass }
            },
        )
    }

    // ---- Videos from the cab (step N8) --------------------------------

    val CAB_LAYERS = setOf("cab-casing", "cab-line")

    /** The stretches filmed from the cab (web/js/map.js "cab"): a magenta line on a white casing; [lines] `[lon, lat, …]`. */
    fun cab(lines: List<DoubleArray>, k: Double): List<Scene.Layer> {
        if (lines.isEmpty()) return emptyList()
        val items = lines.map { l ->
            val xy = DoubleArray(l.size)
            var i = 0
            while (i + 1 < l.size) {
                xy[i] = MapMath.mercX(l[i]); xy[i + 1] = MapMath.mercY(l[i + 1])
                i += 2
            }
            Item(arrayOf(xy), 0)
        }
        return listOf(
            shapesLayer("cab-casing", 18, listOf(line(curve(TRACK_W, k, 4.0), colour(0xFFFFFFFF, 0.95))), items),
            shapesLayer("cab-line", 19, listOf(line(curve(TRACK_W, k, 1.0), colour(0xFFC026D3, 0.95))), items),
        )
    }

    // ---- Bike docks (London, step N7) --------------------------------

    val BIKE_LAYERS = setOf("bike-docks", "bike-docks-n")
    val BIKE_AREA_LAYERS = setOf("bike-area", "bike-area-line")

    /**
     * The area the docks cover (web/js/map.js "bike-area"), shaded until
     * they show themselves, under the track: [ring] `[lon, lat, …]`, closed.
     * In the tiles, like the track: the canvas is over it.
     */
    fun bikeArea(ring: List<Double>): List<Scene.Layer> {
        val xy = DoubleArray(ring.size) { i -> if (i % 2 == 0) MapMath.mercX(ring[i]) else MapMath.mercY(ring[i]) }
        val shape = listOf(Item(arrayOf(xy), 0))
        val shade = Scene.Style.of(JSONObject()).apply {
            t = "f"
            col = colour(BIKE_GREEN, 0.18)
            out = colour(0x00000000)
        }
        return listOf(
            shapesLayer("bike-area", 1, listOf(shade), shape, group = "bikes").apply { kind = "fills" },
            shapesLayer("bike-area-line", 2, listOf(line(num(1.5), colour(BIKE_GREEN, 0.6))), shape, group = "bikes"),
        ).onEach { it.maxzoom = Buses.BIKES_ZOOM.toFloat() }
    }

    private const val BIKE_GREEN = 0xFF15803D

    /**
     * London's cycle hire docks (web/js/map.js addBikeLayers): a disc from
     * the zoom the buses show from, green with bikes to take and grey without, and from zoom
     * 14.5 the number of bikes on it.
     */
    fun bikeDocks(docks: List<SceneBikeDock>): List<Scene.Layer> {
        val discs = listOf(BIKE_GREEN, 0xFF6B7280).map { c ->
            Scene.Style.of(JSONObject()).apply {
                t = "c"
                r = curve(doubleArrayOf(12.0, 3.0, 15.0, 10.0))
                fill = colour(c)
                stroke = colour(0xFFFFFFFF)
                sw = num(1.5)
            }
        }
        val count = Scene.Style.of(JSONObject()).apply {
            t = "s"
            tsz = num(11.0)
            tcol = colour(0xFFFFFFFF)
            thalo = colour(0x00000000)
        }
        return listOf(
            pointsLayer("bike-docks", 37, Buses.BIKES_ZOOM.toFloat(), 24f, discs, docks.size) { l ->
                docks.forEachIndexed { i, d ->
                    l.x[i] = MapMath.mercX(d.lon); l.y[i] = MapMath.mercY(d.lat)
                    l.keys[i] = d.id
                    l.style[i] = if (d.bikes > 0) 0 else 1
                }
            },
            pointsLayer("bike-docks-n", 38, 14.5f, 24f, listOf(count), docks.size) { l ->
                docks.forEachIndexed { i, d ->
                    l.x[i] = MapMath.mercX(d.lon); l.y[i] = MapMath.mercY(d.lat)
                    l.texts[i] = d.bikes.toString()
                }
            },
        )
    }

    // ---- Buses (the UK, step N7) -------------------------------------

    /** The buses' red (web/js/map.js BUS_LINE_COLOR), and a chosen route's colours (buses.js ROUTE_COLORS). */
    const val BUS_RED = 0xFFDC2626
    val BUS_ROUTE_COLORS = longArrayOf(0xFF1D4ED8, 0xFF0F766E, 0xFF7C3AED, 0xFF92400E)
    val BUS_LAYERS = setOf("bus-lines", "bus-stops", "bus-stop-labels", "bus-stop-halo", "bus-halo", "buses", "bus-heading", "bus-labels")

    /**
     * The buses' layers (web/js/map.js addBusLayers): the routes' lines,
     * thin and faint unless chosen; the stops from zoom 15 and their names
     * from 16; each bus a dot with its heading and, from zoom 12, its route
     * number; a halo on the bus or stop whose card is open. Zooms are the
     * web's (MapLibre's scale). [chosen]: the routes picked, each in its
     * own colour, the other buses faint.
     */
    fun buses(
        lines: List<SceneBusLine>,
        stops: List<SceneBusStop>,
        buses: List<SceneBus>,
        chosen: List<String>,
        selectedBus: String?,
        selectedStop: String?,
    ): List<Scene.Layer> {
        val any = chosen.isNotEmpty()
        val minBus = if (any) 10f else 12f
        // Lines: one style per colour, thin and faint without a choice.
        val palette = listOf(BUS_RED) + BUS_ROUTE_COLORS.toList()
        val lineStyles = palette.mapIndexed { i, c ->
            val picked = i > 0
            line(
                curve(doubleArrayOf(10.0, if (picked) 2.0 else 0.8, 12.0, if (picked) 2.5 else 0.8, 15.0, if (picked) 4.0 else 1.6, 18.0, if (picked) 6.0 else 3.0)),
                colour(c, if (picked) 0.85 else 0.3),
            )
        }
        val shown = lines.filter { !any || it.route in chosen }
        val lineLayer = shapesLayer(
            "bus-lines", 20, lineStyles,
            shown.map { l ->
                val xy = DoubleArray(l.lonLat.size)
                var k = 0
                while (k + 1 < l.lonLat.size) {
                    xy[k] = MapMath.mercX(l.lonLat[k]); xy[k + 1] = MapMath.mercY(l.lonLat[k + 1])
                    k += 2
                }
                Item(arrayOf(xy), if (any) 1 + chosen.indexOf(l.route).coerceAtLeast(0) % BUS_ROUTE_COLORS.size else 0)
            },
            group = "bus",
        ).apply { minzoom = 10f }
        val stopStyle = Scene.Style.of(JSONObject()).apply {
            t = "c"
            r = curve(doubleArrayOf(15.0, 4.0, 17.0, 6.0, 19.0, 8.0))
            fill = colour(0xFFFFFFFF)
            stroke = colour(BUS_RED)
            sw = num(2.0)
        }
        val halo = Scene.Style.of(JSONObject()).apply {
            t = "c"
            r = num(18.0)
            fill = colour(0x381D4ED8)
            stroke = colour(0xE61D4ED8)
            sw = num(2.0)
        }
        val discs = palette.map { c ->
            Scene.Style.of(JSONObject()).apply {
                t = "c"
                r = curve(doubleArrayOf(10.0, 3.0, 12.0, 3.5, 14.0, 5.5, 17.0, 8.0))
                fill = colour(c)
                stroke = colour(0xFFFFFFFF)
                sw = num(1.4)
            }
        } + Scene.Style.of(JSONObject()).apply {
            // Another route's bus while routes are chosen: faint, still there to tap.
            t = "c"
            r = curve(doubleArrayOf(10.0, 3.0, 12.0, 3.5, 14.0, 5.5, 17.0, 8.0))
            fill = colour(BUS_RED, 0.3)
            stroke = colour(0xFFFFFFFF, 0.3)
            sw = num(1.4)
        }
        val head = Scene.Style.of(JSONObject()).apply {
            t = "s"
            icon = ICON_HEAD
            isz = curve(doubleArrayOf(12.0, 0.7, 14.0, 1.0, 17.0, 1.4))
            iop = num(1.0)
            icol = colour(0xFFFFFFFF)
            ihalo = colour(0x00000000)
            ialign = "map"
            iallow = true
            iignore = true
        }
        val chip = Scene.Style.of(JSONObject()).apply {
            t = "s"
            icon = ICON_LABEL
            isz = num(1.0)
            iop = num(1.0)
            icol = colour(0xFF1F2937)
            ihalo = colour(0x00000000)
            fit = "both"
            fitpad = floatArrayOf(2f, 5f, 2f, 5f)
            tsz = curve(doubleArrayOf(12.0, 9.5, 14.0, 10.5, 17.0, 12.5))
            tcol = colour(0xFFFFFFFF)
            anchor = "left"
            tox = 1.6f
        }
        fun at(l: Scene.Layer, i: Int, lat: Double, lon: Double) {
            l.x[i] = MapMath.mercX(lon); l.y[i] = MapMath.mercY(lat)
        }
        fun dim(b: SceneBus) = any && b.route !in chosen
        val headed = buses.filter { it.bearing != null && !dim(it) }
        val labelled = buses.filter { it.route.isNotEmpty() && !dim(it) }
        val selBus = selectedBus?.let { id -> buses.firstOrNull { it.id == id } }
        val selStop = selectedStop?.let { id -> stops.firstOrNull { it.id == id } }
        return listOf(
            lineLayer,
            pointsLayer("bus-stop-halo", 34, 0f, 24f, listOf(halo), if (selStop == null) 0 else 1) { l -> selStop?.let { at(l, 0, it.lat, it.lon) } },
            pointsLayer("bus-stops", 35, 15f, 24f, listOf(stopStyle), stops.size) { l ->
                stops.forEachIndexed { i, s -> at(l, i, s.lat, s.lon); l.keys[i] = s.id; l.texts[i] = s.name }
            },
            pointsLayer("bus-stop-labels", 36, 16f, 24f, listOf(stationLabel(10.5)), stops.size) { l ->
                stops.forEachIndexed { i, s -> at(l, i, s.lat, s.lon); l.texts[i] = s.name; l.sort[i] = -i.toFloat() }
            },
            pointsLayer("bus-halo", 43, 0f, 24f, listOf(halo), if (selBus == null) 0 else 1) { l -> selBus?.let { at(l, 0, it.lat, it.lon) } },
            pointsLayer("buses", 44, minBus, 24f, discs, buses.size) { l ->
                buses.forEachIndexed { i, b ->
                    at(l, i, b.lat, b.lon)
                    l.keys[i] = b.id
                    l.style[i] = if (dim(b)) discs.size - 1 else if (any) 1 + chosen.indexOf(b.route) % BUS_ROUTE_COLORS.size else 0
                    l.sort[i] = if (dim(b)) 0f else 1f
                }
            },
            pointsLayer("bus-heading", 45, 12f, 24f, listOf(head), headed.size) { l ->
                headed.forEachIndexed { i, b -> at(l, i, b.lat, b.lon); l.keys[i] = b.id; l.rot[i] = b.bearing ?: 0f }
            },
            pointsLayer("bus-labels", 46, 12f, 24f, listOf(chip), labelled.size) { l ->
                labelled.forEachIndexed { i, b -> at(l, i, b.lat, b.lon); l.keys[i] = b.id; l.texts[i] = b.route }
            },
        )
    }

    /**
     * The user's position (web/js/map.js "user", "user-accuracy"): a blue
     * dot with a white rim in a faint circle of its accuracy. Drawn only;
     * nothing about it leaves the phone.
     */
    fun user(lat: Double, lon: Double, accuracyM: Double): List<Scene.Layer> {
        val x = MapMath.mercX(lon)
        val y = MapMath.mercY(lat)
        // The accuracy circle: 48 points, in metres along the ground.
        val ring = DoubleArray(49 * 2)
        val dLat = accuracyM / 111_320.0
        val dLon = accuracyM / (111_320.0 * Math.cos(Math.toRadians(lat)).coerceAtLeast(0.01))
        for (i in 0..48) {
            val a = 2 * Math.PI * i / 48
            ring[2 * i] = MapMath.mercX(lon + dLon * Math.cos(a))
            ring[2 * i + 1] = MapMath.mercY(lat + dLat * Math.sin(a))
        }
        val area = Scene.Layer().apply {
            id = "user-accuracy"
            kind = "fills"
            mode = "canvas"
            z = 50
            styles = arrayOf(Scene.Style.of(JSONObject()).apply { t = "f"; col = colour(0x1F2563EB); out = colour(0xFF2563EB) })
            parts = arrayOf(arrayOf(ring))
            style = intArrayOf(0)
            bbox = doubleArrayOf(ring.filterIndexed { i, _ -> i % 2 == 0 }.min(), ring.filterIndexed { i, _ -> i % 2 == 1 }.min(), ring.filterIndexed { i, _ -> i % 2 == 0 }.max(), ring.filterIndexed { i, _ -> i % 2 == 1 }.max())
            n = 1
        }
        val dot = pointsLayer("user", 51, 0f, 24f, listOf(Scene.Style.of(JSONObject()).apply {
            t = "c"
            r = num(7.0)
            fill = colour(0xFF2563EB)
            stroke = colour(0xFFFFFFFF)
            sw = num(2.5)
        }), 1) { l ->
            l.x[0] = x
            l.y[0] = y
            l.keys[0] = "user"
        }
        return listOf(area, dot)
    }

    private fun place(l: Scene.Layer, i: Int, t: SceneTrain) {
        l.x[i] = MapMath.mercX(t.lon)
        l.y[i] = MapMath.mercY(t.lat)
        l.keys[i] = t.key
    }

    /** Port of web/js/format.js `trainLabel`: "C5 · +3", "AVE 3021 · on time". */
    fun trainLabel(route: String?, number: String?, delaySecs: Int?, commuter: Boolean, onTime: String): String? {
        val n = (number ?: "").trimStart('0')
        val r = route ?: ""
        val base = (if (commuter) r.ifEmpty { n } else listOf(r, n).filter { it.isNotEmpty() }.joinToString(" ")).trim()
        if (base.isEmpty()) return null
        if (delaySecs == null) return base
        val m = Math.round(delaySecs / 60.0).toInt()
        return when {
            m >= 1 -> "$base · +$m"
            m <= -1 -> "$base · $m"
            onTime.isNotEmpty() -> "$base · $onTime"
            else -> base
        }
    }

    /** web/js/map.js FLAG bits. */
    const val FLAG_STOPPED = 1
    const val FLAG_STOPPED_LIKELY = 2
    const val FLAG_SCHEDULED = 4
    const val FLAG_COMMUTER = 8

    /**
     * The engine's `replayFrameJson` (one row per train, positions' order:
     * key, route, number, destination, lon, lat, bearing, delay, flags) as
     * the map's trains; [classOf] gives each row's delay class (positions'),
     * when known.
     */
    fun trainsFromFrame(json: String, onTime: String, classOf: (Int) -> Int? = { null }): List<SceneTrain> {
        val a = JSONArray(json)
        val out = ArrayList<SceneTrain>(a.length())
        for (i in 0 until a.length()) {
            val r = a.optJSONArray(i) ?: continue
            val lon = r.optDouble(4, Double.NaN)
            val lat = r.optDouble(5, Double.NaN)
            if (lat.isNaN() || lon.isNaN()) continue
            val bearing = if (r.isNull(6)) null else r.optDouble(6, Double.NaN).takeIf { !it.isNaN() }?.toFloat()
            val delay = if (r.isNull(7)) null else r.optInt(7)
            val flags = r.optInt(8, 0)
            val cls = when {
                flags and FLAG_SCHEDULED != 0 -> 3
                else -> classOf(i) ?: delayClass(delay)
            }
            val label = trainLabel(r.optString(1), r.optString(2), delay, flags and FLAG_COMMUTER != 0, onTime)
            out += SceneTrain(r.optString(0).ifEmpty { "#$i" }, lat, lon, cls, bearing, label, i, flags, r.optString(1))
        }
        return out
    }

    /** crates/proto Delay::class: under 5 min on time, under 15 minor, else major; none unknown. */
    fun delayClass(delaySecs: Int?): Int = when {
        delaySecs == null -> 3
        delaySecs < 300 -> 0
        delaySecs < 900 -> 1
        else -> 2
    }
}

/** A bus on the native map: its id (what a tap selects), route number, place and heading. */
data class SceneBus(val id: String, val route: String, val lat: Double, val lon: Double, val bearing: Float?)

/** A bus route's line: its number and its points `[lon, lat, …]` in degrees. */
class SceneBusLine(val route: String, val lonLat: DoubleArray)

/** A bus stop on the native map. */
data class SceneBusStop(val id: String, val name: String, val lat: Double, val lon: Double)

/** A cycle hire dock on the native map: its id (what a tap selects) and the bikes to take. */
data class SceneBikeDock(val id: String, val lat: Double, val lon: Double, val bikes: Int)
