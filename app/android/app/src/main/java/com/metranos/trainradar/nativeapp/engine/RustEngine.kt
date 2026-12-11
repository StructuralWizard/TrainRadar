package com.metranos.trainradar.nativeapp.engine

import com.metranos.trainradar.engine.NativeEngine
import com.metranos.trainradar.engine.engineVersion
import com.metranos.trainradar.nativeapp.plan.PlanEngine

/**
 * The engine (crates/engine-ffi, the browser's engine built for Android)
 * behind the interfaces the loader and the feeds use. Call it from one
 * thread at a time (the view model's engine dispatcher).
 */
class RustEngine(country: String) : EngineLoader, FeedSink, PlanEngine, AutoCloseable {
    private val e = NativeEngine()
    private val clock: () -> Long = System::currentTimeMillis

    init {
        e.setCountry(country)
    }

    override fun loadStations(bytes: ByteArray) {
        e.loadStations(bytes)
    }

    override fun setRegionZone(code: String, tz: String) = e.setRegionZone(code, tz, clock().toDouble())

    override fun loadTimetable(bytes: ByteArray) {
        e.loadTimetable(bytes, clock().toDouble())
    }

    override fun loadGeometry(bytes: ByteArray) {
        e.loadGeometry(bytes)
    }

    override fun loadNetwork(bytes: ByteArray) {
        e.loadNetwork(bytes)
    }

    override fun ingest(key: String, bytes: ByteArray, nowMs: Long) {
        e.ingest(key, bytes, nowMs.toDouble())
    }

    override fun applyFixSince(text: String, nowMs: Long) {
        e.applyFixSince(text, nowMs.toDouble())
    }

    fun feedsJson(): String = e.feedsJson()

    fun positions(nowMs: Long): DoubleArray = e.positions(nowMs.toDouble()).toDoubleArray()

    fun statsJson(nowMs: Long): String = e.statsJson(nowMs.toDouble())

    fun trainJson(index: Int, nowMs: Long): String = e.trainJson(index.toULong(), nowMs.toDouble())

    fun findTrain(tripId: String, number: String): Int = e.findTrain(tripId, number)

    fun searchJson(query: String, limit: Int): String = e.searchJson(query, limit.toUInt())

    fun tripJson(index: Int): String = e.tripJson(index.toULong())

    fun profileJson(index: Int, nowMs: Long): String = e.profileJson(index.toULong(), nowMs.toDouble())

    override fun stationBoardJson(id: String, nowMs: Long, horizonSecs: Int, limit: Int): String =
        e.stationBoardJson(id, nowMs.toDouble(), horizonSecs, limit.toUInt())

    override fun stationArrivalsJson(id: String, nowMs: Long, horizonSecs: Int, limit: Int): String =
        e.stationArrivalsJson(id, nowMs.toDouble(), horizonSecs, limit.toUInt())

    /** Journeys with changes between two sets of stations (comma-separated ids), leaving after [nowMs]. */
    fun journeysJson(from: String, to: String, nowMs: Long, maxChanges: Int, limit: Int, windowSecs: Int): String =
        e.journeysJson(from, to, nowMs.toDouble(), maxChanges.toUInt(), limit.toUInt(), windowSecs)

    /** [journeysJson] with rides from outside the timetables: one link per line, tab-separated (from, to, leave, arrive). */
    fun journeysLinksJson(from: String, to: String, nowMs: Long, maxChanges: Int, limit: Int, windowSecs: Int, links: String): String =
        e.journeysLinksJson(from, to, nowMs.toDouble(), maxChanges.toUInt(), limit.toUInt(), windowSecs, links)

    /** Pairs of stations a bus between might shorten the journey by. */
    fun bridgesJson(from: String, to: String, nowMs: Long, max: Int): String = e.bridgesJson(from, to, nowMs.toDouble(), max.toUInt())

    override fun trainOnDateJson(number: String, atMs: Long): String = e.trainOnDateJson(number, atMs.toDouble())

    fun approachingJson(id: String, nowMs: Long, horizonSecs: Int): String = e.approachingJson(id, nowMs.toDouble(), horizonSecs)

    fun replayFrameJson(nowMs: Long): String = e.replayFrameJson(nowMs.toDouble())

    fun linesGeojson(nowMs: Long): String = e.linesGeojson(nowMs.toDouble())

    fun trackGeojson(): String = e.trackGeojson()

    fun stationsGeojson(): String = e.stationsGeojson()

    fun nearestStationsJson(lat: Double, lon: Double, k: Int, maxM: Double): String = e.nearestStationsJson(lat, lon, k.toUInt(), maxM)

    fun onboardAdd(lat: Double, lon: Double, accuracyM: Double, nowMs: Long) = e.onboardAdd(lat, lon, accuracyM, nowMs.toDouble())

    fun onboardClear() = e.onboardClear()

    fun onboardJson(): String = e.onboardJson()

    // Step N4: the notices and the delays-now list.
    fun incidentsJson(nowMs: Long): String = e.incidentsJson(nowMs.toDouble())

    fun upcomingIncidentsJson(nowMs: Long): String = e.upcomingIncidentsJson(nowMs.toDouble())

    fun stoppedJson(nowMs: Long): String = e.stoppedJson(nowMs.toDouble())

    fun delayedJson(nowMs: Long, limit: Int): String = e.delayedJson(nowMs.toDouble(), limit.toUInt())

    /** The delayed trains between two stations (a commute's). */
    fun delayedBetweenJson(nowMs: Long, limit: Int, from: String, to: String): String = e.delayedBetweenJson(nowMs.toDouble(), limit.toUInt(), from, to)

    /** A commute's next trains within [horizonSecs]: `[{route, number, dep, …}]`. */
    fun commuteJson(from: String, to: String, nowMs: Long, horizonSecs: Int, limit: Int): String = e.commuteJson(from, to, nowMs.toDouble(), horizonSecs, limit.toUInt())

    /** The stations between two stations, both included: `[{id}]`. */
    fun betweenStationsJson(from: String, to: String): String = e.betweenStationsJson(from, to)

    override fun close() = e.close()

    companion object {
        /** Whether the engine's library loads on this phone (its ABI was built); never throws. */
        fun available(): Boolean = try {
            engineVersion().isNotEmpty()
        } catch (t: Throwable) {
            false
        }
    }
}
