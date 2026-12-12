package com.metranos.trainradar.nativeapp.commute

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Switch
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.metranos.trainradar.nativeapp.text.WebTexts
import com.metranos.trainradar.nativeapp.ui.theme.BrandType
import com.metranos.trainradar.nativeapp.ui.theme.TextButton
import com.metranos.trainradar.nativeapp.ui.theme.TextTones

/** Commutes for the sheets and the search; null where there are none (the first screens' map). */
class CommuteHooks(
    val ui: CommuteUi,
    val onFrom: (CommuteStation) -> Unit,
    val onTo: (CommuteStation) -> Unit,
    /** Open a saved commute: its next trains. */
    val onOpen: (Int) -> Unit,
    val onSwap: () -> Unit,
    val onRemove: () -> Unit,
    /** The saved journey of the commute in use: its days, reminder or one alert changed; forgotten. */
    val onJourney: (days: List<Int>?, remind: Int?, notify: Pair<String, Boolean>?) -> Unit = { _, _, _ -> },
    val onForgetJourney: () -> Unit = {},
    /** The background alerts follow this country's commutes (Spain's). */
    val alerts: Boolean = false,
    /** Each leg's train today (its station's board, else the live train), or null where it can't be told; null: not shown. */
    val journeyRuns: (suspend (List<Commutes.JourneyLeg>) -> List<Commutes.LegRun?>)? = null,
    /** Today in the country (1 Monday … 7 Sunday). */
    val isoDay: Int = 1,
    /** A delay in the app's words ("+7 min", "On time"). */
    val delayText: (Int?) -> String = { "" },
)

val LocalCommutes = compositionLocalOf<CommuteHooks?> { null }

/**
 * On a station's sheet (web: "I leave from here" / "I go here"; "✓ Origin"
 * and "✓ Destination" when it is the commute in use's end), and what there
 * is to say under them.
 */
@Composable
fun CommuteChips(station: CommuteStation, tx: WebTexts) {
    val h = LocalCommutes.current ?: return
    val s = h.ui.state
    val isFrom = s.draft?.id == station.id || (s.draft == null && s.current?.from?.id == station.id)
    val isTo = s.draft == null && s.current?.to?.id == station.id
    Column(Modifier.fillMaxWidth().padding(end = 12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(
                selected = isFrom,
                onClick = { h.onFrom(station) },
                label = { Text(tx.t(if (isFrom) "commuteIsFrom" else "commuteFrom"), maxLines = 1, softWrap = false) },
                modifier = Modifier.testTag("commute-from"),
            )
            FilterChip(
                selected = isTo,
                onClick = { h.onTo(station) },
                label = { Text(tx.t(if (isTo) "commuteIsTo" else "commuteTo"), maxLines = 1, softWrap = false) },
                modifier = Modifier.testTag("commute-to"),
            )
        }
        h.ui.message?.let {
            Text(it, Modifier.padding(top = 4.dp).testTag("commute-msg"), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/**
 * Under the search, on the blue panel (web: the Commute sheet's list): the
 * saved commutes, a tap opens one's next trains; for the one in use, Swap
 * and Delete. With none, how to add one.
 */
@Composable
fun CommuteRows(tx: WebTexts) {
    val h = LocalCommutes.current ?: return
    val s = h.ui.state
    Column(Modifier.fillMaxWidth().padding(top = 12.dp).testTag("commute-rows")) {
        Text(tx.t("commuteTitle"), style = MaterialTheme.typography.labelMedium, color = TextTones.BlueSoft)
        if (s.list.isEmpty()) {
            Text(
                s.draft?.let { tx.t("commuteDraft", "station" to it.name) } ?: tx.t("commuteHelp"),
                Modifier.padding(vertical = 6.dp).testTag("commute-help"),
                style = MaterialTheme.typography.bodySmall,
                color = Color.White,
            )
            return@Column
        }
        s.list.forEachIndexed { i, c ->
            Row(Modifier.fillMaxWidth().clickable { h.onOpen(i) }.padding(vertical = 8.dp).testTag("commute-row"), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${c.from.name} → ${c.to.name}",
                    Modifier.weight(1f),
                    style = BrandType.tile,
                    color = Color.White,
                    fontWeight = if (i == s.active) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (s.current != null) {
            Row {
                TextButton(onClick = h.onSwap, modifier = Modifier.testTag("commute-swap")) { Text(tx.t("commuteSwap"), color = Color.White) }
                TextButton(onClick = h.onRemove, modifier = Modifier.testTag("commute-remove")) { Text(tx.t("commuteClear"), color = Color.White) }
            }
            Commutes.journeyView(s.current)?.let { SavedJourney(it, h, tx) }
        }
        s.draft?.let {
            Text(tx.t("commuteDraft", "station" to it.name), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = Color.White)
        }
    }
}

/**
 * The commute in use's saved trains (web ui.js savedJourneyBox, the part
 * that edits): the trains, the days they run for you, the reminder and
 * which alerts, and "Remove these trains".
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SavedJourney(j: Commutes.JourneyView, h: CommuteHooks, tx: WebTexts) {
    val short = tx.t("dayShort").split(",")
    val long = tx.t("dayLong").split(",")
    val chip = FilterChipDefaults.filterChipColors(
        containerColor = Color.Transparent, labelColor = Color.White,
        selectedContainerColor = Color.White, selectedLabelColor = Color(0xFF1D4ED8),
    )
    Column(Modifier.fillMaxWidth().padding(top = 4.dp).testTag("journey-saved")) {
        // Today's state of its trains (web savedJourneyBox): read now and every minute while the block shows.
        val legs = remember(h.ui.state) { Commutes.journeyLegs(h.ui.state.current) }
        val runsToday = h.isoDay in j.days
        val read = h.journeyRuns
        val status by produceState<Commutes.JourneyStatus?>(null, legs, runsToday, read) {
            value = null
            if (read == null || !runsToday) return@produceState
            while (true) {
                value = Commutes.journeyStatus(legs, read(legs))
                kotlinx.coroutines.delay(60_000)
            }
        }
        val day = if (runsToday) tx.t("jToday") else tx.t("jNotToday", "days" to j.days.joinToString(" ") { short.getOrElse(it - 1) { _ -> it.toString() } })
        Text("${tx.t("jSaved")} · $day", Modifier.testTag("journey-today"), style = MaterialTheme.typography.labelMedium, color = TextTones.BlueSoft)
        j.legs.forEachIndexed { i, l ->
            status?.changes?.getOrNull(i - 1)?.let { c ->
                Text(
                    tx.t(if (c.risk) "jChangeShort" else "jChange", "station" to c.at, "min" to maxOf(0, Math.floor(c.marginSecs / 60.0 + 0.5).toInt())),
                    Modifier.testTag("journey-change"), style = MaterialTheme.typography.bodySmall,
                    color = if (c.risk) TextTones.BlueWarning else TextTones.BlueSoft,
                )
            }
            val run = status?.legs?.getOrNull(i)
            val state = when {
                run == null -> ""
                run.canceled -> tx.t("canceled")
                run.delay == null -> ""
                else -> h.delayText(run.delay)
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp).testTag("journey-leg")) {
                Text(l, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Color.White)
                if (state.isNotEmpty()) {
                    val late = run != null && (run.canceled || (run.delay ?: 0) >= 300)
                    Text(state, Modifier.padding(start = 8.dp).testTag("journey-leg-state"), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold, color = if (late) TextTones.BlueWarning else Color.White)
                }
            }
        }
        status?.let { s ->
            val warn = when {
                s.canceledAt >= 0 -> tx.t("jCanceled", "train" to (legs.getOrNull(s.canceledAt)?.label ?: ""))
                s.broken -> tx.t("jBroken")
                else -> null
            }
            warn?.let { Text(it, Modifier.padding(top = 2.dp).testTag("journey-warn"), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold, color = TextTones.BlueWarning) }
        }
        Text(tx.t("jDays"), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelMedium, color = TextTones.BlueSoft)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (d in 1..7) {
                val on = d in j.days
                FilterChip(
                    selected = on,
                    onClick = { h.onJourney(if (on) j.days - d else j.days + d, null, null) },
                    label = { Text(short.getOrElse(d - 1) { d.toString() }) },
                    colors = chip,
                    modifier = Modifier.testTag("journey-day-$d").semantics { contentDescription = long.getOrElse(d - 1) { d.toString() } },
                )
            }
        }
        Text(tx.t("jRemind"), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelMedium, color = TextTones.BlueSoft)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (m in Commutes.REMIND_CHOICES) {
                FilterChip(
                    selected = m == j.remind,
                    onClick = { h.onJourney(null, m, null) },
                    label = { Text(if (m == 0) tx.t("jRemindOff") else tx.t("jRemindMin", "min" to m)) },
                    colors = chip,
                    modifier = Modifier.testTag("journey-remind-$m"),
                )
            }
        }
        if (h.alerts) {
            Text(tx.t("jNotify"), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelMedium, color = TextTones.BlueSoft)
            for ((kind, key) in listOf("delay" to "jNotifyDelay", "risk" to "jNotifyRisk", "remind" to "jNotifyRemind", "platform" to "jNotifyPlatform", "stations" to "jNotifyStations")) {
                val on = j.notify[kind] != false
                Row(
                    Modifier.fillMaxWidth().toggleable(value = on, role = Role.Switch) { h.onJourney(null, null, kind to it) }.padding(vertical = 2.dp).testTag("journey-notify-$kind"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(tx.t(key), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Color.White)
                    Switch(checked = on, onCheckedChange = null)
                }
            }
        } else {
            Text(tx.t("nativeSpainOnly"), Modifier.padding(top = 8.dp).testTag("journey-no-alerts"), style = MaterialTheme.typography.bodySmall, color = TextTones.BlueSoft)
        }
        TextButton(onClick = h.onForgetJourney, modifier = Modifier.testTag("journey-forget")) { Text(tx.t("jForget"), color = Color.White) }
    }
}
