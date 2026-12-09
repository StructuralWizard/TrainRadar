package com.metranos.trainradar

import org.json.JSONObject

/**
 * Port of web/js/layermatrix.js: which lines, stations and trains show,
 * by row (kind of service, or the UK's networks) and column (l lines, s
 * stations, t trains). Kept on the phone as the web keeps it: JSON of the
 * cells turned off ({"tube":"lt"}), every other cell on.
 */
data class LayerMatrix(val rows: List<String>, val cells: Map<String, Set<Char>>) {
    /** Is the cell on? A row the matrix doesn't have is on. */
    fun on(row: String, col: Char): Boolean = cells[row]?.contains(col) ?: true

    /** Any cell of the column on (among [among], default all rows)? */
    fun anyOn(col: Char, among: List<String> = rows): Boolean = among.any { on(it, col) }

    fun every(col: Char): Boolean = rows.all { on(it, col) }

    // ---- As main.js applies it (applyLayerVisibility, drawStations, the trains' filter) ----

    /** Is the train shown: its row's Trains cell (by flags, the UK by key and route). */
    fun showsTrain(country: String, flags: Int, key: String, route: String): Boolean =
        on(if (country == "uk") ukTrainRow(key, route) else classRow(flags), 't')

    /** Which kinds of track show: by their rows' Lines cells (the UK: National Rail's). */
    fun trackKinds(country: String): Set<String> =
        if (country == "uk") (if (on("nr", 'l')) setOf("md", "ld", "av") else emptySet())
        else setOf("av", "ld", "md").filter { on(it, 'l') }.toSet()

    /** Is a line shown (the engine's linesGeoJson properties: region, line)? */
    fun showsLine(country: String, region: String, line: String): Boolean =
        if (country == "uk") on(ukLineRow(region, line), 'l') else on("commuter", 'l')

    /** Is a station shown: any of its rows' Stations cells (stationsGeoJson properties). */
    fun showsStation(country: String, id: String, kinds: Int, services: Int, lines: String): Boolean {
        val rows = if (country == "uk") ukStationRows(id, lines) else classStationRows(kinds, services, country == "es")
        return rows.any { on(it, 's') }
    }

    fun toggled(row: String, col: Char): LayerMatrix {
        val now = cells[row] ?: COLS.toSet()
        val next = if (col in now) now - col else now + col
        return copy(cells = cells + (row to next))
    }

    /** What to keep: only the cells turned off, in the rows' order (storeMatrix). */
    fun store(): String {
        val o = JSONObject()
        for (r in rows) {
            val off = COLS.filter { !on(r, it) }.joinToString("")
            if (off.isNotEmpty()) o.put(r, off)
        }
        // JSONObject keeps no order: write it in the rows' order, as the web does.
        return rows.filter { o.has(it) }.joinToString(",", "{", "}") { JSONObject.quote(it) + ":" + JSONObject.quote(o.getString(it)) }
    }

    companion object {
        /** The columns: lines, stations, trains. */
        val COLS = listOf('l', 's', 't')
        val TFL_ROWS = listOf("tube", "dlr", "tram")

        private const val COMMUTER = 8
        private const val HIGH_SPEED = 16
        private const val MEDIUM = 32
        private const val LONG = 64

        /** Where the phone keeps the matrix (main.js MX_KEY). */
        fun storeKey(country: String) = "layer-matrix-" + if (country == "uk") "uk" else "kind"

        /** The rows of a country's matrix; [tfl]: the UK with TfL's data loaded. */
        fun rowsFor(country: String, tfl: Boolean = false): List<String> =
            if (country == "uk") (if (tfl) listOf("nr", "lo", "xr", "tube", "dlr", "tram") else listOf("nr", "lo", "xr"))
            else listOf("commuter", "av", "ld", "md")

        fun full(rows: List<String>) = LayerMatrix(rows, rows.associateWith { COLS.toSet() })

        /** The matrix kept on the phone (null, or not JSON: every cell on). */
        fun load(stored: String?, rows: List<String>): LayerMatrix {
            val o = runCatching { JSONObject(stored ?: return full(rows)) }.getOrNull() ?: return full(rows)
            return LayerMatrix(rows, rows.associateWith { r -> COLS.filter { c -> !(o.optString(r, "").contains(c)) }.toSet() })
        }

        /** A train's row by its flags (Spain and the countries by kind). */
        fun classRow(flags: Int): String = when {
            flags and COMMUTER != 0 -> "commuter"
            flags and HIGH_SPEED != 0 -> "av"
            flags and MEDIUM != 0 -> "md"
            else -> "ld"
        }

        /** A station's rows by what calls there (`kinds`) and, in Spain, its Cercanías bit. */
        fun classStationRows(kinds: Int, services: Int, spain: Boolean): List<String> {
            val rows = ArrayList<String>()
            if (kinds and COMMUTER != 0 || (spain && services and 2 != 0)) rows += "commuter"
            if (kinds and HIGH_SPEED != 0) rows += "av"
            if (kinds and LONG != 0) rows += "ld"
            if (kinds and MEDIUM != 0) rows += "md"
            if (spain && kinds and (HIGH_SPEED or LONG or MEDIUM) == 0 && services and 1 != 0) rows += listOf("av", "ld", "md")
            return rows.ifEmpty { listOf("commuter") }
        }

        /** The UK row of a line: TfL's by its name, National Rail's by its operator. */
        fun ukLineRow(region: String, line: String): String =
            if (region == "uk-tfl") (if (line == "DLR") "dlr" else if (line == "Trams") "tram" else "tube")
            else if (line == "LO") "lo" else if (line == "XR") "xr" else "nr"

        /** The UK row of a train: TfL's trip ids start "tfl:". */
        fun ukTrainRow(key: String, route: String): String = ukLineRow(if (key.startsWith("tfl:")) "uk-tfl" else "uk", route)

        /** The UK rows of a station: TfL's by their NaPTAN ids, National Rail's by the lines calling there. */
        fun ukStationRows(id: String, lines: String): List<String> {
            if (id.startsWith("940G")) return listOf(if (id.startsWith("940GZZDL")) "dlr" else if (id.startsWith("940GZZCR")) "tram" else "tube")
            val rows = LinkedHashSet<String>()
            for (l in lines.split(",")) {
                val i = l.indexOf('|')
                if (i > 0 && l.substring(0, i) != "uk-tfl") rows += ukLineRow(l.substring(0, i), l.substring(i + 1))
            }
            return rows.toList().ifEmpty { listOf("nr") }
        }
    }
}
