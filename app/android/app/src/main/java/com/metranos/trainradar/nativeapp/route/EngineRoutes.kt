package com.metranos.trainradar.nativeapp.route

import com.metranos.trainradar.nativeapp.search.Station
import com.metranos.trainradar.nativeapp.ui.EngineMapViewModel

/** The planner's reads, from the native map's engine and its plan-ahead engine. */
class EngineRoutes(private val map: EngineMapViewModel, override val mixed: com.metranos.trainradar.nativeapp.mixed.MixedSearch? = null) : RouteData {
    override fun stations(): List<Station> = map.stations()

    override val planOffered: Boolean get() = map.planOffered

    override val planUntil: String? get() = map.planUntil

    override suspend fun journeys(from: String, to: String, nowMs: Long): String? =
        map.readEngine { it.journeysJson(from, to, nowMs, Routes.MAX_CHANGES, Routes.LIMIT, Routes.HORIZON_SECS) }

    override suspend fun planned(points: List<Pair<Double, Double>>, from: String, to: String, whenMs: Long): String? =
        map.readPlan(points) { it.journeysJson(from, to, whenMs, Routes.MAX_CHANGES, Routes.LIMIT, Routes.HORIZON_SECS) }
}
