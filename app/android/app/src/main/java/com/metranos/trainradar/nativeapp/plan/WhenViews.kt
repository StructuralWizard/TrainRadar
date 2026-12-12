package com.metranos.trainradar.nativeapp.plan

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.material3.Surface
import com.metranos.trainradar.nativeapp.text.WebTexts
import com.metranos.trainradar.nativeapp.ui.theme.TextButton
import com.metranos.trainradar.nativeapp.ui.theme.accentTextColor
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset

/**
 * The date field (sheetui.js whenField): Now · Today · Tomorrow · Another
 * day, then a time (and for another day, its date), up to the plan's last
 * day. [onChange] gets unix ms, or null for now.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WhenRow(w: When, tx: WebTexts, onChange: (Long?) -> Unit, nowMs: () -> Long = System::currentTimeMillis) {
    val zone = PlanSheets.zoneOf(w.zone)
    val now = nowMs()
    val which = PlanSheets.which(w.valueMs, now, zone)
    val today = PlanSheets.dayOf(now, zone)
    val day = w.valueMs?.let { PlanSheets.dayOf(it, zone) }
    val time = w.valueMs?.let { PlanSheets.timeOf(it, zone) } ?: PlanSheets.timeOf(now, zone)
    val last = w.until?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    var pickDate by remember { mutableStateOf(false) }
    var pickTime by remember { mutableStateOf(false) }
    fun at(d: LocalDate, t: LocalTime = time) = onChange(PlanSheets.at(d, t, zone))

    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 6.dp).testTag("station-when"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FilterChip(which == PlanSheets.Which.NOW, { onChange(null) }, { Text(tx.t("whenNow")) }, Modifier.testTag("when-now"))
        FilterChip(which == PlanSheets.Which.TODAY, { at(today) }, { Text(tx.t("whenToday")) }, Modifier.testTag("when-today"))
        FilterChip(which == PlanSheets.Which.TOMORROW, { at(today.plusDays(1)) }, { Text(tx.t("whenTomorrow")) }, Modifier.testTag("when-tomorrow"))
        if (which == PlanSheets.Which.OTHER && day != null) {
            FilterChip(true, { pickDate = true }, { Text(day.toString()) }, Modifier.testTag("when-date"), leadingIcon = { Icon(Icons.Filled.DateRange, tx.t("otherDay")) })
        } else {
            FilterChip(false, { at(PlanSheets.laterDay(now, w.until, zone)) }, { Text(tx.t("otherDay")) }, Modifier.testTag("when-other"))
        }
        if (which != PlanSheets.Which.NOW) {
            FilterChip(true, { pickTime = true }, { Text("%02d:%02d".format(time.hour, time.minute)) }, Modifier.testTag("when-time"))
        }
    }

    if (pickDate) {
        // The picker counts days in UTC; the chosen day is then read in the country's zone.
        val startUtc = (day ?: today).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val state = rememberDatePickerState(
            initialSelectedDateMillis = startUtc,
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long): Boolean {
                    val d = java.time.Instant.ofEpochMilli(utcTimeMillis).atZone(ZoneOffset.UTC).toLocalDate()
                    return d >= today && (last == null || d <= last)
                }
            },
        )
        DatePickerDialog(
            onDismissRequest = { pickDate = false },
            confirmButton = {
                TextButton({
                    pickDate = false
                    state.selectedDateMillis?.let { at(java.time.Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
                }) { Text("OK") }
            },
        ) { DatePicker(state, colors = DatePickerDefaults.colors(todayContentColor = accentTextColor())) }
    }
    if (pickTime) {
        val state = rememberTimePickerState(time.hour, time.minute, is24Hour = true)
        Dialog(onDismissRequest = { pickTime = false }) {
            Surface(shape = MaterialTheme.shapes.extraLarge, tonalElevation = 6.dp) {
                Column(Modifier.padding(20.dp)) {
                    Text(tx.t("whenLabel"), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(bottom = 12.dp))
                    TimePicker(state)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton({
                            pickTime = false
                            at(day ?: today, LocalTime.of(state.hour, state.minute))
                        }, Modifier.testTag("when-time-ok")) { Text("OK") }
                    }
                }
            }
        }
    }
    if (w.valueMs != null) {
        val note = when {
            w.noData -> tx.t("planNoData")
            w.loading -> tx.t("planLoading")
            else -> tx.t("plannedNote")
        }
        Text(note, Modifier.padding(top = 4.dp).testTag("station-planned"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A train's stops on a date, by timetable (sheetui.js trainDayList). */
@Composable
fun TrainDayList(number: String, runs: List<DayRun>?, w: When, tx: WebTexts, onStop: (id: String, depSecs: Long) -> Unit) {
    when {
        runs == null -> Text(tx.t("planLoading"), Modifier.padding(vertical = 8.dp).testTag("trainday-loading"), style = MaterialTheme.typography.bodySmall)
        runs.isEmpty() -> Text(
            if (w.noData) tx.t("planNoData") else tx.t("trainNotThatDay", "n" to number),
            Modifier.padding(vertical = 8.dp).testTag("trainday-none"),
            style = MaterialTheme.typography.bodyMedium,
        )
        else -> for (r in runs) {
            Text(r.title, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text(r.sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            for (s in r.stops) {
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = s.id.isNotEmpty()) { onStop(s.id, s.dep) }.padding(vertical = 6.dp).testTag("trainday-stop"),
                ) {
                    Text(s.time, Modifier.width(52.dp), fontWeight = FontWeight.Bold)
                    Text(s.name, color = accentTextColor())
                }
                HorizontalDivider(Modifier.padding(end = 12.dp))
            }
        }
    }
}
