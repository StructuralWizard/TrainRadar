package com.metranos.trainradar.nativeapp.plan

import com.metranos.trainradar.nativeapp.engine.DataSource
import com.metranos.trainradar.nativeapp.engine.EngineLoader
import com.metranos.trainradar.nativeapp.engine.Manifest

/** What plan ahead asks of an engine: the timetable's answers for a date. */
interface PlanEngine {
    fun stationBoardJson(id: String, nowMs: Long, horizonSecs: Int, limit: Int): String
    fun stationArrivalsJson(id: String, nowMs: Long, horizonSecs: Int, limit: Int): String

    /** Train [number]'s runs on the day of [atMs] (crates/engine `train_on_date_json`). */
    fun trainOnDateJson(number: String, atMs: Long): String
}

/**
 * Plan ahead (docs/plan-future.md, web/js/planner.js): a second engine,
 * timetable only, with the site's plan-ahead files (`data/plan/`, up to 63
 * days). Started the first time a date is chosen, then loaded region by
 * region for the places asked about; live delays never reach it.
 *
 * Not thread-safe: call it from one thread (the view model's planner thread).
 */
class Planner<E>(
    private val source: DataSource,
    private val makeEngine: () -> E,
) where E : EngineLoader, E : PlanEngine {
    var manifest: Manifest? = null
        private set
    private var engine: E? = null
    private val loaded = HashSet<String>()

    /** The plan's last day (YYYY-MM-DD) once started, or null. */
    val until: String? get() = until(manifest)

    /** The plan's manifest and stations; on failure the next call tries again. */
    fun start(): E {
        engine?.let { return it }
        val m = source.manifest()
        val e = makeEngine()
        e.loadStations(source.file(m.stationsFile))
        manifest = m
        engine = e
        return e
    }

    /** The engine, ready to answer for [points] (lat, lon) within [d] degrees. */
    fun ready(points: List<Pair<Double, Double>>, d: Double = 0.05): E {
        val e = start()
        val m = manifest!!
        for (code in codes(m, points, d)) {
            if (code in loaded) continue
            val r = m.region(code) ?: continue
            r.tz?.let { tz -> runCatching { e.setRegionZone(r.code, tz) } }
            e.loadTimetable(source.file(r.file))
            loaded += code
        }
        return e
    }

    /** Free the engine (the view model is gone). */
    fun close() {
        (engine as? AutoCloseable)?.close()
        engine = null
    }

    companion object {
        /**
         * The regions to load for [points] (web/js/planner.js `planCodes`):
         * every region without a small area (long distance, OUIGO, Great
         * Britain…) and the numbered Cercanías núcleos within [d] degrees of
         * a point.
         */
        fun codes(m: Manifest, points: List<Pair<Double, Double>>, d: Double = 0.05): List<String> =
            m.regions.filter { r ->
                val local = r.code.isNotEmpty() && r.code.all { it.isDigit() }
                !local || points.any { (lat, lon) -> r.near(lat, lon, d) }
            }.map { it.code }

        /** The last day any region has trains (web `planUntil`), or null. */
        fun until(m: Manifest?): String? = m?.regions?.mapNotNull { it.until }?.maxOrNull()
    }
}
