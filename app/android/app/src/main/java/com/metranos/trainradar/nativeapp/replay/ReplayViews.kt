package com.metranos.trainradar.nativeapp.replay

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.metranos.trainradar.nativeapp.text.WebTexts
import com.metranos.trainradar.nativeapp.ui.theme.TextButton
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The replay bar's texts for a moment (main.js drawReplay): the line of figures and the note under it. */
object ReplayTexts {
    private val DM = DateTimeFormatter.ofPattern("dd/MM")
    private val DMY_HM = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")
    private val HM = DateTimeFormatter.ofPattern("HH:mm")

    fun stats(tx: WebTexts, ui: ReplayUi, zone: ZoneId): String {
        val at = Instant.ofEpochMilli(ui.tMs).atZone(zone)
        return tx.t("replayStats", "date" to at.format(DM), "time" to at.format(HM), "n" to ui.trains.size, "late" to ui.late)
    }

    /** "Replay has data since …", with "No data for this moment." first when there are no trains; "" while it isn't known. */
    fun status(tx: WebTexts, ui: ReplayUi, zone: ZoneId): String {
        val since = ui.sinceMs?.let { tx.t("replaySince", "date" to Instant.ofEpochMilli(it).atZone(zone).format(DMY_HM)) }
        return when {
            !ui.loaded -> tx.t("replayLoading")
            ui.trains.isEmpty() -> listOfNotNull(tx.t("replayNoData"), since).joinToString(" ")
            else -> since ?: ""
        }
    }
}

/**
 * The replay's controls over the map (main.js renderReplayBar): back to
 * live, the day and the time (the operator's clock: [zone]), five minutes
 * back or forward, play or pause, the speed, and the day's minutes on a
 * slider.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReplayBar(ui: ReplayUi, tx: WebTexts, zone: ZoneId, model: ReplayModel, onLive: () -> Unit) {
    val context = LocalContext.current
    val at = Instant.ofEpochMilli(ui.tMs).atZone(zone)
    val today = LocalDate.now(zone)
    val min = ui.sinceMs?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
    fun at(date: LocalDate, time: LocalTime) = model.setTime(date.atTime(time).atZone(zone).toInstant().toEpochMilli())
    Surface(shape = RoundedCornerShape(16.dp), tonalElevation = 3.dp, shadowElevation = 6.dp, modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(8.dp).testTag("replay-bar")) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tx.t("replayTitle"), Modifier.weight(1f).semantics { heading() }, fontWeight = FontWeight.Bold)
                TextButton(onClick = onLive, modifier = Modifier.testTag("replay-live")) { Text(tx.t("replayLive")) }
            }
            Text(ReplayTexts.stats(tx, ui, zone), Modifier.testTag("replay-stats"), style = MaterialTheme.typography.bodySmall)
            ReplayTexts.status(tx, ui, zone).takeIf { it.isNotEmpty() }?.let {
                Text(it, Modifier.testTag("replay-status"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        DatePickerDialog(context, { _, y, m, d -> at(LocalDate.of(y, m + 1, d), at.toLocalTime()) }, at.year, at.monthValue - 1, at.dayOfMonth).apply {
                            min?.let { datePicker.minDate = it.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli() }
                            datePicker.maxDate = today.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
                        }.show()
                    },
                    modifier = Modifier.testTag("replay-date").semantics { contentDescription = tx.t("replayDate") },
                ) { Text(at.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))) }
                OutlinedButton(
                    onClick = { TimePickerDialog(context, { _, h, m -> at(at.toLocalDate(), LocalTime.of(h, m)) }, at.hour, at.minute, true).show() },
                    modifier = Modifier.testTag("replay-time").semantics { contentDescription = tx.t("replayTime") },
                ) { Text(at.format(DateTimeFormatter.ofPattern("HH:mm"))) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.Center) {
                TextButton(onClick = { model.step(false) }, modifier = Modifier.testTag("replay-back").semantics { contentDescription = tx.t("replayBack") }) { Text("⏪") }
                TextButton(
                    onClick = model::togglePlay,
                    modifier = Modifier.testTag("replay-play").semantics { contentDescription = tx.t(if (ui.playing) "replayPause" else "replayPlay") },
                ) { Text(if (ui.playing) "⏸" else "▶") }
                TextButton(onClick = { model.step(true) }, modifier = Modifier.testTag("replay-fwd").semantics { contentDescription = tx.t("replayForward") }) { Text("⏩") }
                for (x in Replay.SPEEDS) {
                    FilterChip(selected = ui.speed == x, onClick = { model.setSpeed(x) }, label = { Text("×$x") }, modifier = Modifier.testTag("replay-speed-$x"))
                }
            }
            Slider(
                value = (at.hour * 60 + at.minute).toFloat(),
                onValueChange = { v -> at(at.toLocalDate(), LocalTime.of(v.toInt() / 60, v.toInt() % 60)) },
                valueRange = 0f..1439f,
                modifier = Modifier.testTag("replay-slider").semantics { contentDescription = tx.t("replayTime") },
            )
        }
    }
}
