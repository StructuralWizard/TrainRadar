package com.metranos.trainradar.nativeapp.notices

import com.metranos.trainradar.nativeapp.sheets.Sheets
import com.metranos.trainradar.nativeapp.sheets.TripStop
import com.metranos.trainradar.nativeapp.text.Format.Companion.roundHalfUp
import com.metranos.trainradar.nativeapp.text.WebTexts
import org.json.JSONObject
import java.net.URLEncoder

/**
 * "Share a notice" (web/js/notice.js): a traveller tells their own people
 * what's happening with a train, through Android's share sheet. A fixed
 * choice and the train's details make the message; nothing is sent to
 * TrainRadar, nothing is stored.
 */
object NoticeShare {
    /** The choices, in the order shown. */
    val KINDS = listOf("late", "stopped", "noshow", "crowded", "incident")

    private val LABEL = mapOf(
        "late" to "noticeLate", "stopped" to "noticeStopped", "noshow" to "noticeNoShow",
        "crowded" to "noticeCrowded", "incident" to "noticeIncident",
    )

    fun label(tx: WebTexts, kind: String): String = tx.t(LABEL[kind] ?: "noticeIncident")

    /**
     * The message: "⚠️ C3 12345 → Aranjuez: Stopped · Now: between A and B ·
     * Official: +12 min" and a line saying where it came from. [info]: the
     * engine's trainJson; [title]: the train's name as the app shows it;
     * [stops]: its trip; [nowSecs]: unix seconds.
     */
    fun text(tx: WebTexts, kind: String, info: JSONObject, title: String?, stops: List<TripStop>, nowSecs: Long): String {
        val number = info.optString("number")
        val destination = info.optString("destination").takeIf { it.isNotEmpty() && !info.isNull("destination") }
        val delay = if (info.has("delay") && !info.isNull("delay")) info.optDouble("delay").takeIf { !it.isNaN() } else null
        val head = "⚠️ ${title?.takeIf { it.isNotEmpty() } ?: number}${destination?.let { " → $it" } ?: ""}: ${label(tx, kind)}"
        val parts = mutableListOf(head)
        val next = info.optString("next_stop").takeIf { it.isNotEmpty() && !info.isNull("next_stop") }
        val up = Sheets.upcomingStops(stops, next, delay?.roundHalfUp()?.toInt(), nowSecs)
        val nextIdx = if (up.isNotEmpty()) stops.size - up.size else -1
        if (nextIdx > 0) parts += tx.t("nowBetween", "a" to stops[nextIdx - 1].name, "b" to up[0].name)
        else if (up.isNotEmpty()) parts += tx.t("noticeNext", "stop" to up[0].name)
        if (!info.optBoolean("timetable_only")) {
            val official = when {
                info.optBoolean("canceled") -> tx.t("canceled")
                delay == null -> null
                (delay / 60).roundHalfUp() <= 0 -> tx.t("onTime")
                else -> tx.t("late", "m" to (delay / 60).roundHalfUp())
            }
            if (official != null) parts += tx.t("noticeOfficial", "status" to official)
        }
        return "${parts.joinToString(" · ")}\n${tx.t("noticeVia")}"
    }

    /** The train's page on the site (format.js trainUrl), or null without a site; the site's own for a train with no number. */
    fun url(site: String?, number: String): String? =
        site?.let { if (number.isEmpty()) it else "$it?train=${URLEncoder.encode(number, "UTF-8").replace("+", "%20")}" }
}
