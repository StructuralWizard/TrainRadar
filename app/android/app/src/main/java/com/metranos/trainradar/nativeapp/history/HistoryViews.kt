package com.metranos.trainradar.nativeapp.history

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.metranos.trainradar.nativeapp.text.Format
import com.metranos.trainradar.nativeapp.text.WebTexts
import com.metranos.trainradar.nativeapp.ui.theme.TextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** "See history" on a train's or a station's sheet: null where there is no history (outside Spain, no server). */
class HistoryHooks(val onOpen: (HistoryView) -> Unit, val teaser: ((line: String, product: String?) -> History.Summary?)? = null)

val LocalHistory = compositionLocalOf<HistoryHooks?> { null }

/** The link on a sheet (ui.js historyBox's "See history →"). */
@Composable
fun HistoryLink(view: HistoryView, tx: WebTexts) {
    val h = LocalHistory.current ?: return
    TextButton(onClick = { h.onOpen(view) }, modifier = Modifier.testTag("history-open")) { Text(tx.t("histOpen")) }
}

/**
 * The line's last 7 days on a train's sheet (ui.js historyBox): the share
 * on time and late, the usual delay, how many runs and cancellations.
 * Nothing while it loads or when the figures say too little.
 */
@Composable
fun HistoryBox(line: String, product: String?, f: Format) {
    val h = LocalHistory.current ?: return
    val read = h.teaser ?: return
    val s by produceState<History.Summary?>(null, line, product) { value = withContext(Dispatchers.IO) { read(line, product) } }
    val v = s ?: return
    val tx = f.tx
    val first = listOfNotNull(tx.t("histLine", "p" to v.onTimePct, "l" to v.late5Pct), v.medianMin?.takeIf { it > 0 }?.let { tx.t("histMedian", "m" to it) })
    val second = listOfNotNull(
        tx.t("histRuns", "n" to f.count(v.trips.toLong()), "d" to v.days),
        if (v.cancelled == 1) tx.t("histCancelled1") else if (v.cancelled > 1) tx.t("histCancelled", "n" to f.count(v.cancelled.toLong())) else null,
    )
    Surface(tonalElevation = 2.dp, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth().padding(top = 8.dp, end = 12.dp).testTag("history-box")) {
        Column(Modifier.padding(12.dp)) {
            Text(tx.t("histTitle"), style = MaterialTheme.typography.labelMedium)
            Text(first.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
            Text(second.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(tx.t("histNote"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Bars of on-time share per day (green from 80 %, amber from 60 %, red below), with the 80 % line. */
@Composable
fun PunctualityChart(series: List<DayPoint>, tx: WebTexts) {
    val grid = MaterialTheme.colorScheme.outlineVariant
    Column(Modifier.fillMaxWidth()) {
        Canvas(Modifier.fillMaxWidth().height(110.dp).testTag("history-chart").semantics { contentDescription = tx.t("histChart") }) {
            val n = maxOf(series.size, 1)
            val bw = size.width / n
            val gap = if (n > 60) 0f else 1.dp.toPx()
            drawLine(grid, Offset(0f, size.height * 0.2f), Offset(size.width, size.height * 0.2f), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
            series.forEachIndexed { i, d ->
                val bh = maxOf(1f, d.onTimePct / 100f * size.height)
                val c = if (d.onTimePct >= 80) Color(0xFF16A34A) else if (d.onTimePct >= 60) Color(0xFFF59E0B) else Color(0xFFDC2626)
                drawRect(c, Offset(i * bw, size.height - bh), Size(maxOf(bw - gap, 1f), bh))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(series.firstOrNull()?.date ?: "", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(series.lastOrNull()?.date ?: "", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * The history screen's body (ui.js historyPanel): the ranges, the line's or
 * station's chart and, for a train, its runs.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HistoryBody(ui: HistoryUi, ranges: List<HistoryRange>, since: String?, nowMs: Long, f: Format, onRange: (HistoryRange) -> Unit, onLink: (String) -> Unit) {
    val tx = f.tx
    val v = ui.view
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Text(v.title, fontWeight = FontWeight.Bold, modifier = Modifier.testTag("history-name"))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (r in ranges) {
            FilterChip(
                selected = r.days == v.days,
                onClick = { onRange(r) },
                label = { Text(tx.t("histDays", "n" to r.days) + if (r.locked) " 🔒" else "") },
                modifier = Modifier.testTag("history-range-${r.days}"),
            )
        }
    }
    val footer: @Composable () -> Unit = {
        History.sinceDay(since)?.let { day ->
            val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(tx.locale).format(day)
            Text(
                tx.t(if (History.rangeBefore(since, v.days, nowMs)) "histSinceShort" else "histSince", "date" to date),
                Modifier.padding(top = 8.dp).testTag("hist-since"), style = MaterialTheme.typography.bodySmall, color = muted,
            )
        }
        val url = History.renfeOfficialUrl(if (v.station) null else v.product)
        TextButton(onClick = { onLink(url) }, modifier = Modifier.testTag("hist-official")) { Text("${tx.t("histOfficial")} ↗") }
        Text(tx.t("histOfficialNote"), style = MaterialTheme.typography.bodySmall, color = muted)
    }
    when {
        ui.state == HistoryState.LOADING -> Text(tx.t("loading"), Modifier.padding(top = 8.dp).testTag("history-loading"), color = muted)
        ui.state == HistoryState.ERROR -> {
            Text(tx.t("histUnavailable"), Modifier.padding(top = 8.dp).testTag("history-error"), color = muted)
            footer()
        }
        ui.series.isEmpty() && ui.runs.isEmpty() -> {
            Text(tx.t("histNone"), Modifier.padding(top = 8.dp).testTag("history-none"), color = muted)
            footer()
        }
        else -> {
            if (ui.series.isNotEmpty()) {
                Text(tx.t("histAvg", "p" to History.average(ui.series), "d" to ui.series.size), Modifier.padding(vertical = 8.dp).testTag("history-avg"), style = MaterialTheme.typography.bodySmall)
                PunctualityChart(ui.series, tx)
            }
            if (ui.runs.isNotEmpty()) {
                Text(tx.t("histRuns2"), Modifier.padding(top = 12.dp, bottom = 4.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall)
                for (r in ui.runs.asReversed().take(30)) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).testTag("history-run"), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(History.runDay(r.date))
                        Text(if (r.cancelled) tx.t("canceled") else r.delayMin?.let { f.delay(it * 60) } ?: "—")
                    }
                }
            }
            Text(tx.t("histNote"), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = muted)
            footer()
        }
    }
}

/**
 * The history screen (web/main.js renderHistory) over the map. A locked
 * range asks [onPro] (the Pro screen).
 */
@Composable
fun HistoryDialog(first: HistoryView, model: HistoryModel, pro: Boolean, since: String?, f: Format, onPro: () -> Unit, onLink: (String) -> Unit, onClose: () -> Unit) {
    var view by remember(first) { mutableStateOf(first) }
    var ui by remember(first) { mutableStateOf(HistoryUi(first, HistoryState.LOADING)) }
    LaunchedEffect(view) {
        ui = HistoryUi(view, HistoryState.LOADING)
        ui = withContext(Dispatchers.IO) { model.load(view) }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().testTag("history")) {
            Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 8.dp, bottom = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(f.tx.t("historyTitle"), Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                    IconButton(onClick = onClose, modifier = Modifier.testTag("history-close")) { Icon(Icons.Filled.Close, contentDescription = f.tx.t("close")) }
                }
                HistoryBody(ui, History.ranges(pro), since, System.currentTimeMillis(), f, onRange = { r -> if (r.locked) onPro() else view = view.copy(days = r.days) }, onLink = onLink)
            }
        }
    }
}
