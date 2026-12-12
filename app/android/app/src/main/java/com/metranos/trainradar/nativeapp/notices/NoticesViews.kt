package com.metranos.trainradar.nativeapp.notices

import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.metranos.trainradar.R
import com.metranos.trainradar.nativeapp.text.Format
import com.metranos.trainradar.nativeapp.text.WebTexts
import com.metranos.trainradar.nativeapp.ui.DelayPill
import com.metranos.trainradar.nativeapp.ui.LineBadge
import com.metranos.trainradar.nativeapp.ui.theme.LocalMotion
import com.metranos.trainradar.nativeapp.ui.theme.ProvideMotion
import com.metranos.trainradar.nativeapp.ui.theme.TextButton
import com.metranos.trainradar.nativeapp.ui.theme.accentTextColor
import com.metranos.trainradar.nativeapp.ui.theme.delayTextColor
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** What the map screen shows of step N4's notices: the ⚠ button's badge, and where the list and the delays go. */
class NoticesHooks(
    val unread: Int,
    val tx: WebTexts,
    val onNotices: () -> Unit,
    val onDelays: () -> Unit,
    /** The map's view [west, south, east, north] after each move. */
    val onBounds: (DoubleArray) -> Unit,
)

/** Which of step N4's sheets is open over the map. */
enum class NoticesSheet { NOTICES, DELAYS }

/** "Share a notice" on the train sheet: (trip id, number, kind) → the share sheet; null: not offered. */
val LocalNoticeShare = staticCompositionLocalOf<((String, String, String) -> Unit)?> { null }

/** The notice kinds' colours (web/app.css .chip-kind). */
private val KIND_COLORS = mapOf(
    "disruption" to Color(0xFFDC2626), "works" to Color(0xFFB45309), "accessibility" to Color(0xFF2563EB),
    "strike" to Color(0xFF7C3AED), "other" to Color(0xFF64748B),
)

/** "7 Oct" (format.js formatDay) in the language and the country's time zone, for unix seconds. */
fun dayFormatter(tx: WebTexts, zone: String): (Long) -> String {
    val z = runCatching { ZoneId.of(zone) }.getOrDefault(ZoneId.of("Europe/Madrid"))
    val f = DateTimeFormatter.ofPattern("d MMM", tx.locale).withZone(z)
    return { secs -> f.format(Instant.ofEpochSecond(secs)).replaceFirst(".", "") }
}

/** The ⚠ button with the unread count (main.js noticesBadge). */
@Composable
fun NoticesButton(h: NoticesHooks) {
    val tx = h.tx
    val label = if (h.unread > 0) "${tx.t("tabNotices")}: ${tx.t("noticesCount", "n" to h.unread)}" else tx.t("tabNotices")
    // The badge outside the button: an IconButton clips what it holds.
    BadgedBox(badge = {
        if (h.unread > 0) Badge(Modifier.offset(x = (-10).dp, y = 10.dp).testTag("native-notices-badge")) { Text(Notices.badge(h.unread)) }
    }) {
        IconButton(onClick = h.onNotices, modifier = Modifier.testTag("native-notices").semantics { contentDescription = label }) {
            Icon(Icons.Filled.Warning, contentDescription = null)
        }
    }
}

/**
 * Step N4's sheets over the map: the notices and the delays-now list. The
 * screen's actions open trains and stations from them.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoticesHost(
    model: NoticesModel,
    open: NoticesSheet?,
    fmt: Format,
    zone: String,
    lineColor: (String) -> String?,
    regionName: (String) -> String?,
    onClose: () -> Unit,
    onTrain: (tripId: String, number: String) -> Unit,
    onStop: (NoticeStop) -> Unit,
    onLink: (String) -> Unit,
    /** Notices history (Pro, Spain): null where the recorder's files aren't. */
    history: NoticesHistorySource? = null,
    /** The user's favourite stations, for the "My favourites" filter; null when there are none. */
    mine: NoticesMine? = null,
    /** The saved commutes (Pro): "A → B" and its ends' ids, for the Delays list's chips. */
    commutes: List<Triple<String, String, String>> = emptyList(),
) {
    if (open == null) return
    var onlyMine by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    // The notices history, while it is open: null shows the current notices.
    var hist by remember { mutableStateOf<NoticesHistoryUi?>(null) }
    val histDay = hist?.day
    if (history != null && histDay != null) {
        LaunchedEffect(histDay) {
            val got = withContext(Dispatchers.IO) { history.get(NoticesHistory.dayUrl(history.root, histDay)) }
            hist = hist?.takeIf { it.day == histDay }?.let { NoticesHistory.loaded(it, got) } ?: hist
        }
        // The first day there is, once: the server's own, when it says.
        LaunchedEffect(Unit) {
            val first = withContext(Dispatchers.IO) { (history.get(NoticesHistory.firstUrl(history.root)) as? Fetched.Text)?.text }
            NoticesHistory.firstDay(first)?.let { f -> hist = hist?.copy(min = f) }
        }
    }
    ModalBottomSheet(onDismissRequest = onClose) {
        ProvideMotion {
            when (open) {
                NoticesSheet.NOTICES -> {
                    val ui by model.notices.collectAsStateWithLifecycle()
                    val h = hist
                    if (h != null) {
                        NoticesHistoryPanel(
                            h, fmt.tx, remember(fmt, zone) { dayFormatter(fmt.tx, zone) }, regionName,
                            onLive = { hist = null },
                            onDay = { d -> hist = NoticesHistory.onDay(h, d) },
                            onStop = { s -> onClose(); onStop(s) },
                        )
                    } else NoticesPanel(
                        ui, model.uk, model.notYet, model.operator, model.country, fmt, remember(fmt, zone) { dayFormatter(fmt.tx, zone) }, regionName,
                        onMarkRead = {
                            val n = model.markAllRead()
                            Toast.makeText(context, fmt.tx.t("noticesMarkedRead", "n" to n), Toast.LENGTH_SHORT).show()
                        },
                        onStop = { s -> onClose(); onStop(s) },
                        onTrain = { t -> onClose(); onTrain(t.tripId, t.number) },
                        onLink = onLink,
                        mine = mine, onlyMine = onlyMine && mine != null, onMine = { onlyMine = it },
                        onHistory = if (history != null && !model.uk && !model.notYet) ({
                            if (history.pro()) {
                                val today = LocalDate.now(fmt.zoneId)
                                val since = runCatching { LocalDate.parse(history.since) }.getOrDefault(today)
                                hist = NoticesHistoryUi(today, minOf(since, today), today)
                            } else {
                                history.onPro()
                            }
                        }) else null,
                    )
                }
                NoticesSheet.DELAYS -> {
                    val ui by model.delays.collectAsStateWithLifecycle()
                    DelaysPanel(ui, fmt, lineColor, onTrain = { r -> onClose(); onTrain(r.tripId, r.number) }, onShowAll = model::showAllDelays, commutes = commutes, onOnly = model::setDelaysOnly)
                }
            }
        }
    }
}

/**
 * The notices history (ui.js noticesHistoryPanel): back to the current
 * notices, the day (a day back or forward, or picked on a calendar between
 * the first day and today), and that day's notices, newest first.
 */
@Composable
fun NoticesHistoryPanel(
    h: NoticesHistoryUi,
    tx: WebTexts,
    dayOf: (Long) -> String,
    regionName: (String) -> String?,
    onLive: () -> Unit,
    onDay: (LocalDate) -> Unit,
    onStop: (NoticeStop) -> Unit,
) {
    val context = LocalContext.current
    val dmy = remember { DateTimeFormatter.ofPattern("dd/MM/yyyy") }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp).testTag("native-notices-history")) {
        TextButton(onClick = onLive, modifier = Modifier.testTag("notices-live")) { Text("← ${tx.t("noticesLive")}") }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { onDay(h.day.minusDays(1)) }, enabled = h.day > h.min, modifier = Modifier.testTag("notices-day-prev")) { Text("‹") }
            OutlinedButton(
                onClick = {
                    android.app.DatePickerDialog(context, { _, y, m, d -> onDay(LocalDate.of(y, m + 1, d)) }, h.day.year, h.day.monthValue - 1, h.day.dayOfMonth).apply {
                        datePicker.minDate = h.min.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
                        datePicker.maxDate = h.max.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
                    }.show()
                },
                modifier = Modifier.testTag("notices-day").semantics { contentDescription = "${tx.t("noticesDay")}: ${h.day.format(dmy)}" },
            ) { Text(h.day.format(dmy)) }
            TextButton(onClick = { onDay(h.day.plusDays(1)) }, enabled = h.day < h.max, modifier = Modifier.testTag("notices-day-next")) { Text("›") }
        }
        Title(tx.t("noticesHistoryTitle"))
        when {
            h.state == NoticesHistoryUi.State.LOADING -> Muted(tx.t("replayLoading"))
            h.state == NoticesHistoryUi.State.ERROR -> Text(tx.t("noticesError"), Modifier.testTag("notices-history-error"), color = delayTextColor(1))
            h.notices.isEmpty() -> Muted(tx.t("noticesNone", "since" to h.min.format(dmy)))
            else -> {
                Muted(tx.t("noticesCountDay", "n" to h.notices.size))
                NoticeList(h.notices, tx, dayOf, regionName, null, onStop)
            }
        }
    }
}

/** The notices panel (main.js renderIncidents, ui.js incidentsPanel, ukIncidentsPanel). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NoticesPanel(
    ui: NoticesUi,
    uk: Boolean,
    notYet: Boolean,
    operator: String,
    country: String,
    fmt: Format,
    dayOf: (Long) -> String,
    regionName: (String) -> String?,
    onMarkRead: () -> Unit,
    onStop: (NoticeStop) -> Unit,
    onTrain: (StoppedTrain) -> Unit,
    onLink: (String) -> Unit,
    nowMs: Long = System.currentTimeMillis(),
    /** "Notices history": past days' notices (Pro); null where it isn't offered. */
    onHistory: (() -> Unit)? = null,
    /** "All · My favourites": the filter, whether it is on, and the choice. */
    mine: NoticesMine? = null,
    onlyMine: Boolean = false,
    onMine: (Boolean) -> Unit = {},
) {
    val tx = fmt.tx
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp).testTag("native-notices-panel")) {
        if (notYet) {
            Title(tx.t("incidents"))
            Muted(tx.t("noticesNotYet", "country" to Notices.countryName(tx, country)))
            return@Column
        }
        if (ui.unread(uk) > 0) {
            TextButton(onClick = onMarkRead, modifier = Modifier.testTag("notices-read")) { Text(tx.t("noticesMarkRead")) }
        }
        val isNew = ui.seen.isNew()
        if (uk) {
            UkNotices(ui.uk, tx, dayOf, isNew, onLink)
            return@Column
        }
        Stopped(ui.stopped, fmt, nowMs, onTrain)
        if (onHistory != null) {
            OutlinedButton(onClick = onHistory, modifier = Modifier.padding(top = 8.dp).testTag("notices-history-btn")) { Text(tx.t("noticesHistoryBtn")) }
        }
        Title(Notices.title(tx, operator))
        Notices.ageLine(fmt, operator, ui.modifiedMs, nowMs, dayOf)?.let { (text, stale) ->
            Text(text, style = MaterialTheme.typography.bodySmall, color = if (stale) delayTextColor(1) else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (mine != null) {
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !onlyMine, onClick = { onMine(false) }, label = { Text(tx.t("delayedAll")) }, modifier = Modifier.testTag("inc-all"))
                FilterChip(selected = onlyMine, onClick = { onMine(true) }, label = { Text(tx.t(if (mine.commutes) "noticesMine" else "noticesMineFavs")) }, modifier = Modifier.testTag("inc-mine"))
            }
        }
        val current = if (onlyMine && mine != null) mine.only(ui.notices) else ui.notices
        val upcoming = if (onlyMine && mine != null) mine.only(ui.upcoming) else ui.upcoming
        if (current.isEmpty()) Muted(tx.t(if (onlyMine && mine != null) "noIncidentsMine" else if (ui.loaded || ui.modifiedMs != null) "noIncidents" else "incidentsLoading"))
        NoticeList(current, tx, dayOf, regionName, isNew, onStop)
        if (upcoming.isNotEmpty()) {
            Title("${tx.t("upcomingTitle")} (${upcoming.size})")
            Muted(tx.t("upcomingNoteEs"))
            NoticeList(upcoming, tx, dayOf, regionName, null, onStop)
        }
        if (operator == "Renfe") {
            Title(tx.t("otherSources"))
            for ((key, url) in Notices.OFFICIAL_LINKS) TextButton(onClick = { onLink(url) }) { Text("${tx.t(key)} ↗") }
        }
    }
}

@Composable
private fun Title(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp).semantics { heading() })
}

@Composable
private fun Muted(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 4.dp))
}

@Composable
private fun Chip(text: String, bg: Color, fg: Color, tag: String? = null) {
    Box(Modifier.background(bg, RoundedCornerShape(10.dp)).padding(horizontal = 8.dp, vertical = 2.dp).then(if (tag != null) Modifier.testTag(tag) else Modifier)) {
        Text(text, color = fg, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

@Composable
private fun NewChip(tx: WebTexts) = Chip(tx.t("noticeNew"), MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.onPrimary, "notice-new")

/** The notices, the new ones first once some are read (ui.js incidentList, readOrder). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NoticeList(list: List<Notice>, tx: WebTexts, dayOf: (Long) -> String, regionName: (String) -> String?, isNew: ((String?) -> Boolean)?, onStop: (NoticeStop) -> Unit) {
    val order = Notices.readOrder(list, isNew?.let { f -> { n: Notice -> f(n.id) } })
    order.items.forEachIndexed { k, n ->
        if (k == order.sep) ReadSeparator(tx, order.items.size - order.sep)
        StaggeredRow(k, n.id ?: n.text) {
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("notice")) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (isNew?.invoke(n.id) == true) NewChip(tx)
                    Chip(tx.t("kind_${n.kind}"), KIND_COLORS[n.kind] ?: KIND_COLORS.getValue("other"), Color.White)
                    for (c in n.nucleos) Chip(regionName(c) ?: c, MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
                    for (l in n.lines) Chip(l, MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant)
                    val dates = listOfNotNull(n.from?.let { tx.t("published", "date" to dayOf(it)) }, n.until?.let { tx.t("untilDate", "date" to dayOf(it)) }).joinToString(" ")
                    if (dates.isNotEmpty()) Text(dates, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                // Feed text: plain text only (Compose never reads markup in it).
                Text(n.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
                if (n.stops.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (s in n.stops) {
                            if (s.lat != null && s.lon != null) {
                                Text(s.name, style = MaterialTheme.typography.bodySmall, color = accentTextColor(), modifier = Modifier.clickable { onStop(s) }.padding(vertical = 4.dp))
                            } else {
                                Text(s.name, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 4.dp))
                            }
                        }
                    }
                }
            }
        }
        HorizontalDivider()
    }
}

@Composable
private fun ReadSeparator(tx: WebTexts, n: Int) {
    Text(
        tx.t("noticesAlreadyRead", "n" to n),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp).testTag("notices-sep"),
    )
}

/** Trains stopped between stations, likely problems first (ui.js stoppedPanel). */
@Composable
private fun Stopped(list: List<StoppedTrain>, fmt: Format, nowMs: Long, onTrain: (StoppedTrain) -> Unit) {
    val tx = fmt.tx
    Title(tx.t("stoppedTitle"))
    if (list.isEmpty()) {
        Text(tx.t("stoppedNone"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    for ((n, a, b) in Notices.clusters(list)) {
        Text(tx.t("stoppedCluster", "n" to n, "a" to a, "b" to b), style = MaterialTheme.typography.bodySmall, color = delayTextColor(1))
    }
    list.forEachIndexed { k, t ->
        StaggeredRow(k, "${t.tripId}|${t.number}") {
            Row(Modifier.fillMaxWidth().clickable { onTrain(t) }.padding(vertical = 6.dp).testTag("stopped-train"), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(t.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = accentTextColor())
                    Text(
                        "${t.after} – ${t.before} · ${fmt.duration(nowMs / 1000.0 - t.since)}${if (t.confirmed) "" else " (?)"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(fmt.delay(t.delay), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/** The UK's notices: National Rail's, with their credit (ui.js ukIncidentsPanel). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UkNotices(doc: UkNotices?, tx: WebTexts, dayOf: (Long) -> String, isNew: ((String?) -> Boolean)?, onLink: (String) -> Unit) {
    Title(tx.t("ukIncidentsTitle"))
    if (doc == null) return Muted(tx.t("ukIncidentsLoading"))
    if (doc.incidents.isEmpty()) Muted(tx.t("ukIncidentsNone"))
    val order = Notices.readOrder(doc.incidents, isNew?.let { f -> { n: UkNotice -> f(n.id) } })
    order.items.forEachIndexed { k, n ->
        if (k == order.sep) ReadSeparator(tx, order.items.size - order.sep)
        StaggeredRow(k, n.id ?: n.summary) {
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("notice")) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (isNew?.invoke(n.id) == true) NewChip(tx)
                    Chip(tx.t(if (n.planned) "ukPlanned" else "ukDisruption"), KIND_COLORS.getValue(if (n.planned) "works" else "disruption"), Color.White)
                    for (o in n.operators) Chip(o.name, MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant)
                    val dates = listOfNotNull(n.from?.let { tx.t("published", "date" to dayOf(it)) }, n.until?.let { tx.t("untilDate", "date" to dayOf(it)) }).joinToString(" ")
                    if (dates.isNotEmpty()) Text(dates, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(n.summary, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp))
                if (n.routes.isNotEmpty()) Text(n.routes, style = MaterialTheme.typography.bodySmall)
                if (n.text.isNotEmpty()) {
                    var more by remember(n.id) { mutableStateOf(false) }
                    TextButton(onClick = { more = !more }) { Text(tx.t("moreInfo")) }
                    if (more) Text(n.text, style = MaterialTheme.typography.bodySmall)
                }
                n.url?.let { u -> TextButton(onClick = { onLink(u) }) { Text(tx.t("ukMore")) } }
            }
        }
        HorizontalDivider()
    }
    if (doc.upcoming.isNotEmpty()) {
        Title("${tx.t("upcomingTitle")} (${doc.upcoming.size})")
        Muted(tx.t("upcomingNoteUk"))
        for (n in doc.upcoming.take(UPCOMING_SHOWN)) {
            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Text(listOfNotNull(n.from?.let(dayOf), n.until?.let { tx.t("untilDate", "date" to dayOf(it)) }).joinToString(" "), style = MaterialTheme.typography.labelMedium)
                Text(n.summary, style = MaterialTheme.typography.bodyMedium)
                if (n.routes.isNotEmpty()) Text(n.routes, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    Text("${doc.notice} ${tx.t("ukSource", "source" to doc.source)}".trim(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp))
}

/** How many of the UK's works ahead show (ui.js UPCOMING_SHOWN). */
private const val UPCOMING_SHOWN = 20

/**
 * "Delays now" (main.js renderDelayedList): the late trains in view, worst
 * first; with none, Radi on time (brand step 7).
 */
@Composable
fun DelaysPanel(
    ui: DelaysUi,
    fmt: Format,
    lineColor: (String) -> String?,
    onTrain: (DelayedRow) -> Unit,
    onShowAll: () -> Unit,
    /** The saved commutes ("A → B" with its ends' ids), for "only my commute"; empty: no chips. */
    commutes: List<Triple<String, String, String>> = emptyList(),
    onOnly: (Pair<String, String>?) -> Unit = {},
) {
    val tx = fmt.tx
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp).testTag("native-delays-panel")) {
        Title(tx.t("delayedTitle"))
        if (commutes.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = ui.only == null, onClick = { onOnly(null) }, label = { Text(tx.t("delayedAll")) }, modifier = Modifier.testTag("delayed-all"))
                for ((label, from, to) in commutes) {
                    FilterChip(selected = ui.only == from to to, onClick = { onOnly(from to to) }, label = { Text(label, maxLines = 1) }, modifier = Modifier.testTag("delayed-commute"))
                }
            }
        }
        if (!ui.loaded) return@Column Muted(tx.t("loading"))
        if (ui.rows.isEmpty()) {
            val c = commutes.firstOrNull { ui.only == it.second to it.third }
            return@Column RadiOnTime(if (c != null) tx.t("noDelaysCommute", "from" to c.first.substringBefore(" → "), "to" to c.first.substringAfter(" → ")) else tx.t("noDelaysView"))
        }
        val shown = DelaysNow.shown(ui.rows, ui.all)
        shown.forEachIndexed { k, r ->
            StaggeredRow(k, "${r.tripId}|${r.number}") {
                Row(Modifier.fillMaxWidth().clickable { onTrain(r) }.padding(vertical = 8.dp).testTag("delayed-row"), verticalAlignment = Alignment.CenterVertically) {
                    DelayPill(DelaysNow.pill(fmt, r))
                    Spacer(Modifier.size(10.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            LineBadge(r.route, lineColor(r.route))
                            if (r.label.isNotEmpty()) Text(r.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                            if (r.destination.isNotEmpty()) Text("→ ${r.destination}", style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                        }
                        val sub = DelaysNow.sub(fmt, r)
                        if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            HorizontalDivider()
        }
        if (ui.rows.size > shown.size) {
            OutlinedButton(onClick = onShowAll, modifier = Modifier.padding(top = 8.dp).testTag("delayed-all")) {
                Text("${tx.t("showAll")} (${fmt.count(ui.rows.size.toLong())})")
            }
        }
    }
}

/** Radi on time with a line of text: `_light` on a dark card (brand step 7), popping in unless animations are off. */
@Composable
fun RadiOnTime(text: String) {
    val motion = LocalMotion.current
    val dark = isSystemInDarkTheme()
    val scale = remember { Animatable(if (motion.reduced) 1f else com.metranos.trainradar.nativeapp.ui.theme.Motion.POP_FROM) }
    LaunchedEffect(Unit) { scale.animateTo(1f, motion.pop()) }
    Column(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Image(
            painterResource(if (dark) R.drawable.radi_on_time_light else R.drawable.radi_on_time_blue),
            // The line under it says it: TalkBack reads it once.
            contentDescription = null,
            modifier = Modifier.size(120.dp).graphicsLayer { scaleX = scale.value; scaleY = scale.value }.testTag("radi-on-time"),
        )
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp).testTag("no-delays"))
    }
}

/**
 * A row coming in (Motion: base, 30 ms apart, the first 8 only); with
 * "Remove animations", an 80 ms fade and no stagger.
 */
@Composable
fun StaggeredRow(index: Int, key: Any, content: @Composable () -> Unit) {
    val motion = LocalMotion.current
    val p = remember(key) { Animatable(0f) }
    LaunchedEffect(key) {
        delay(motion.staggerDelayMs(index).toLong())
        p.animateTo(1f, motion.base())
    }
    Box(
        Modifier.graphicsLayer {
            alpha = p.value
            translationY = if (motion.reduced) 0f else (1f - p.value) * 12.dp.toPx()
        },
    ) { content() }
}

/** "Share a notice" on the train sheet (sheetui.js notice chip): the choices, then Android's share sheet. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NoticeShareChip(tripId: String, number: String, tx: WebTexts) {
    val share = LocalNoticeShare.current ?: return
    var open by remember(tripId, number) { mutableStateOf(false) }
    Column(Modifier.padding(top = 6.dp, end = 12.dp)) {
        AssistChip(onClick = { open = !open }, label = { Text(tx.t("noticeShare")) }, modifier = Modifier.testTag("notice-btn"))
        if (open) {
            Text(tx.t("noticePick"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (k in NoticeShare.KINDS) {
                    FilterChip(
                        selected = false,
                        onClick = {
                            open = false
                            share(tripId, number, k)
                        },
                        label = { Text(NoticeShare.label(tx, k)) },
                        modifier = Modifier.testTag("notice-kind-$k"),
                    )
                }
            }
        }
    }
}
