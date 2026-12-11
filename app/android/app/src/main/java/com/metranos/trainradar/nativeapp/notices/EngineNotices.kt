package com.metranos.trainradar.nativeapp.notices

import com.metranos.trainradar.nativeapp.ui.EngineMapViewModel

/** The notices' and delays list's reads, from the native map's engine. */
class EngineNotices(private val map: EngineMapViewModel) : NoticesData {
    override suspend fun incidents(nowMs: Long): String? = map.readEngine { it.incidentsJson(nowMs) }

    override suspend fun upcoming(nowMs: Long): String? = map.readEngine { it.upcomingIncidentsJson(nowMs) }

    override suspend fun stopped(nowMs: Long): String? = map.readEngine { it.stoppedJson(nowMs) }

    override suspend fun delayed(nowMs: Long, limit: Int): String? = map.readEngine { it.delayedJson(nowMs, limit) }

    override suspend fun delayedBetween(nowMs: Long, limit: Int, from: String, to: String): String? = map.readEngine { it.delayedBetweenJson(nowMs, limit, from, to) }

    override suspend fun train(tripId: String, number: String, nowMs: Long): Pair<String, String>? = map.readEngine { e ->
        val i = e.findTrain(tripId, number)
        if (i < 0) null else e.trainJson(i, nowMs) to e.tripJson(i)
    }

    override fun modifiedMs(key: String): Long? = Notices.lastModifiedMs(map.feedLastModified(key))
}
