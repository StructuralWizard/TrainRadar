package com.metranos.trainradar.nativeapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.metranos.trainradar.nativeapp.notices.NoticeShareChip
import com.metranos.trainradar.nativeapp.favs.FavChip
import com.metranos.trainradar.nativeapp.favs.FavMessage
import com.metranos.trainradar.nativeapp.favs.Favs
import com.metranos.trainradar.nativeapp.commute.CommuteChips
import com.metranos.trainradar.nativeapp.commute.CommuteStation
import com.metranos.trainradar.nativeapp.favs.LocalFavs
import com.metranos.trainradar.nativeapp.more.Favourites
import com.metranos.trainradar.nativeapp.history.HistoryBox
import com.metranos.trainradar.nativeapp.history.HistoryLink
import com.metranos.trainradar.nativeapp.text.Format
import com.metranos.trainradar.nativeapp.history.HistoryView
import com.metranos.trainradar.nativeapp.trips.TripChip
import com.metranos.trainradar.nativeapp.plan.DayRun
import com.metranos.trainradar.nativeapp.plan.TrainDayList
import com.metranos.trainradar.nativeapp.plan.When
import com.metranos.trainradar.nativeapp.plan.WhenRow
import com.metranos.trainradar.nativeapp.reports.LocalStepFree
import com.metranos.trainradar.nativeapp.reports.ReportSection
import com.metranos.trainradar.nativeapp.reports.StepFree
import com.metranos.trainradar.nativeapp.search.PlaceHit
import com.metranos.trainradar.nativeapp.search.SearchUi
import com.metranos.trainradar.nativeapp.search.TrainHit
import com.metranos.trainradar.nativeapp.sheets.BoardRow
import com.metranos.trainradar.nativeapp.sheets.Pill
import com.metranos.trainradar.nativeapp.sheets.Sheets
import com.metranos.trainradar.nativeapp.sheets.StationSheet
import com.metranos.trainradar.nativeapp.sheets.StopKind
import com.metranos.trainradar.nativeapp.sheets.TrainSheet
import com.metranos.trainradar.nativeapp.text.WebTexts
import com.metranos.trainradar.nativeapp.ui.theme.TextButton
import com.metranos.trainradar.nativeapp.ui.theme.accentTextColor
import com.metranos.trainradar.nativeapp.ui.theme.delayTextColor

/** The sheets' actions, from the screen to the view model. */
class SheetActions(
    val onClose: () -> Unit,
    val onBack: () -> Unit,
    val onShare: (title: String, text: String) -> Unit,
    val onLink: (url: String) -> Unit,
    val onTrain: (index: Int) -> Unit,
    val onDeparture: (tripId: String, number: String) -> Unit,
    val onStop: (name: String, lat: Double, lon: Double) -> Unit,
    val onAllStops: () -> Unit,
    val onArriving: (Boolean) -> Unit,
    val onFollow: () -> Unit,
    /** The sheet's date (plan ahead): unix ms, or null for now. */
    val onWhen: (Long?) -> Unit = {},
    /** A stop of a train on a date: its station's board then. */
    val onDayStop: (id: String, depSecs: Long) -> Unit = { _, _ -> },
    /** "Trains to…" on a station: the journey planner from it (step N6); null: not offered. */
    val onRouteFrom: ((stationId: String) -> Unit)? = null,
)

private val BRAND = Color(0xFF2563EB)

/** How much of the map's colour a delay pill has behind its text. */
internal const val PILL_TINT = 0.14f

/** A route's badge in its line colour (sheetui.js lineBadge). */
@Composable
fun LineBadge(route: String, color: String?) {
    if (route.isEmpty()) return
    val bg = color?.let { Color(android.graphics.Color.parseColor(it)) } ?: MaterialTheme.colorScheme.surfaceVariant
    val fg = color?.let { Color(android.graphics.Color.parseColor(Sheets.textOn(it))) } ?: MaterialTheme.colorScheme.onSurfaceVariant
    Box(Modifier.background(bg, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 1.dp)) {
        Text(route, color = fg, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
fun DelayPill(p: Pill) {
    // A tint of the map's colour behind, the theme's own text colour on it.
    val tint = Color(DELAY_COLORS[p.cls.coerceIn(0, 3)]).copy(alpha = PILL_TINT)
    Box(Modifier.background(tint, RoundedCornerShape(12.dp)).padding(horizontal = 8.dp, vertical = 2.dp)) {
        Text(p.text, color = delayTextColor(p.cls), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/** The sheet's frame over the map: at most about half the screen, scrolling. */
@Composable
fun SheetFrame(tag: String, content: @Composable () -> Unit) {
    val max = (LocalConfiguration.current.screenHeightDp * 0.55f).dp
    Surface(shape = RoundedCornerShape(16.dp), tonalElevation = 3.dp, shadowElevation = 3.dp, modifier = Modifier.fillMaxWidth().heightIn(max = max).testTag(tag)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 12.dp)) {
            content()
        }
    }
}

@Composable
private fun BackLink(back: String?, tx: WebTexts, onBack: () -> Unit) {
    if (back == null) return
    TextButton(onClick = onBack, modifier = Modifier.testTag("sheet-back")) { Text(tx.t("navBack", "name" to back)) }
}

/** The train sheet (sheetui.js trainSheet). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TrainSheetView(s: TrainSheet, back: String?, following: Boolean, tx: WebTexts, a: SheetActions) {
    SheetFrame("native-train-sheet") {
        BackLink(back, tx, a.onBack)
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f).padding(top = 6.dp)) {
                FlowRow(verticalArrangement = Arrangement.Center, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    LineBadge(s.route, s.routeColor)
                    Text(s.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.testTag("train-number"))
                    if (s.destination.isNotEmpty()) Text("→ ${s.destination}", style = MaterialTheme.typography.titleMedium)
                }
                if (s.meta.isNotEmpty()) Text(s.meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Box(Modifier.padding(top = 6.dp)) { DelayPill(s.pill) }
            IconButton(onClick = a.onClose) { Icon(Icons.Filled.Close, contentDescription = tx.t("close")) }
        }
        for (al in s.alerts) Text(al, color = delayTextColor(2), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(selected = following, onClick = a.onFollow, label = { Text(tx.t(if (following) "following" else "follow")) }, modifier = Modifier.testTag("follow-btn"))
            // (A train with no number can't be saved: the list keeps it by that.)
            LocalFavs.current?.takeIf { Favourites.canSave(Favs.train(s.number, s.title)) }?.let { favs -> FavChip(Favs.trainKey(s.number), tx) { favs.onTrain(s.number, s.title) } }
            IconButton(onClick = { a.onShare(s.share.title, listOfNotNull(s.share.text, s.share.url).joinToString(" ")) }) {
                Icon(Icons.Filled.Share, contentDescription = tx.t("share"))
            }
        }
        // My trips (step N5): "I'm on this train".
        TripChip(s.number, s.tripId, tx)
        FavMessage()
        NoticeShareChip(s.tripId, s.number, tx)
        // Travellers' reports (the UK): the counts, and "Tell other travellers".
        ReportSection(s.tripId, s.number, tx)
        // Spain: the line's and the train's past delays.
        if (s.historyLine != null && s.number.isNotEmpty()) {
            HistoryBox(s.historyLine, s.historyProduct, Format(tx, "Europe/Madrid"))
            HistoryLink(HistoryView(false, s.number, listOf(s.route, s.number).filter { it.isNotEmpty() }.joinToString(" "), s.historyLine, s.historyProduct), tx)
        }
        s.video?.let { v ->
            SectionTitle(tx.t("cabTrain"))
            CabRow(v, a.onLink)
        }
        if (s.stopsTitle != null) {
            SectionTitle(s.stopsTitle)
            if (s.noStops) Text(tx.t("noStops"), style = MaterialTheme.typography.bodySmall)
            for (r in s.stops) {
                Row(
                    Modifier.fillMaxWidth()
                        .then(if (r.kind == StopKind.NOW) Modifier else Modifier.clickable { a.onStop(r.name, r.lat, r.lon) })
                        .padding(vertical = 3.dp, horizontal = 0.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(r.time, Modifier.width(48.dp), style = MaterialTheme.typography.bodyMedium, color = if (r.kind == StopKind.PASSED) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified)
                    val dot = when (r.kind) {
                        StopKind.PASSED -> MaterialTheme.colorScheme.outline
                        StopKind.NOW -> Color.Transparent
                        StopKind.NEXT -> BRAND
                        StopKind.LATER -> MaterialTheme.colorScheme.outlineVariant
                    }
                    Box(Modifier.size(10.dp).background(dot, CircleShape))
                    Spacer(Modifier.width(10.dp))
                    Text(
                        r.name,
                        Modifier.weight(1f),
                        style = if (r.kind == StopKind.NOW) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
                        fontWeight = if (r.kind == StopKind.NEXT) FontWeight.Bold else null,
                        color = when (r.kind) {
                            StopKind.PASSED, StopKind.NOW -> MaterialTheme.colorScheme.onSurfaceVariant
                            else -> Color.Unspecified
                        },
                    )
                    r.late?.let { l ->
                        Text(if (l > 0) "+$l" else "0", Modifier.padding(end = 12.dp), style = MaterialTheme.typography.labelMedium, color = delayTextColor(if (l >= 15) 2 else if (l >= 5) 1 else 0))
                    }
                }
            }
            s.showAll?.let { TextButton(onClick = a.onAllStops, modifier = Modifier.testTag("all-stops")) { Text(it) } }
        }
        if (s.gaps.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(top = 8.dp, end = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (g in s.gaps) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.weight(1f).then(if (g.index != null) Modifier.clickable { a.onTrain(g.index) } else Modifier),
                    ) {
                        Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                            Text(g.label, style = MaterialTheme.typography.labelSmall)
                            Text(g.text, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        if (s.details.isNotEmpty()) {
            SectionTitle(tx.t("detailsTitle"))
            for (d in s.details) {
                Row(Modifier.padding(vertical = 2.dp, horizontal = 0.dp).padding(end = 12.dp)) {
                    if (d.label.isNotEmpty()) Text(d.label, Modifier.width(96.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(d.value, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        s.sources?.let {
            SectionTitle(tx.t("dataSources"))
            Text(it, Modifier.padding(end = 12.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        s.sourceLink?.let { (label, url) -> TextButton(onClick = { a.onLink(url) }) { Text(label) } }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, Modifier.padding(top = 10.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall)
}

/** The station sheet (sheetui.js stationSheet): departures, and trains on their way. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StationSheetView(s: StationSheet, arriving: Boolean, back: String?, tx: WebTexts, a: SheetActions, plan: When? = null) {
    val planned = plan?.valueMs != null
    SheetFrame("native-station-sheet") {
        BackLink(back, tx, a.onBack)
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f).padding(top = 6.dp)) {
                Text(s.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.testTag("station-name"))
                if (s.routes.isNotEmpty()) {
                    FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        for ((r, c) in s.routes) LineBadge(r, c)
                    }
                }
                if (s.meta.isNotEmpty()) Text(s.meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                // London: step-free or not, per TfL or travellers (nothing where it isn't known).
                StepFree.lineKey(LocalStepFree.current?.state(s.id))?.let { key ->
                    Text(tx.t(key), Modifier.testTag("station-stepfree"), style = MaterialTheme.typography.bodySmall)
                }
            }
            IconButton(onClick = { a.onShare(s.share.title, listOfNotNull(s.share.text, s.share.url).joinToString(" ")) }) {
                Icon(Icons.Filled.Share, contentDescription = tx.t("share"))
            }
            IconButton(onClick = a.onClose) { Icon(Icons.Filled.Close, contentDescription = tx.t("close")) }
        }
        LocalFavs.current?.let { favs ->
            FavChip(Favs.stationKey(s.id), tx) { favs.onStation(s.id, s.name, s.lon, s.lat) }
            FavMessage()
        }
        // Commutes (step N5): "I leave from here" / "I go here".
        CommuteChips(CommuteStation(s.id, s.name, s.lon, s.lat), tx)
        HistoryLink(HistoryView(true, s.id, tx.t("histTitleStation", "name" to s.name)), tx)
        a.onRouteFrom?.let { go ->
            TextButton(onClick = { go(s.id) }, modifier = Modifier.testTag("station-route")) { Text(tx.t("routeFromHere")) }
        }
        if (plan != null) WhenRow(plan, tx, a.onWhen)
        SecondaryTabRow(selectedTabIndex = if (arriving) 1 else 0, modifier = Modifier.padding(end = 12.dp, top = 4.dp)) {
            Tab(selected = !arriving, onClick = { a.onArriving(false) }, text = { Text(tx.t("tabDepartures")) }, modifier = Modifier.testTag("seg-dep"))
            Tab(selected = arriving, onClick = { a.onArriving(true) }, text = { Text(tx.t(if (planned) "tabArrivals" else "tabArriving")) }, modifier = Modifier.testTag("seg-arr"))
        }
        val rows = if (arriving) s.arriving else s.departures
        if (rows.isEmpty() && !(planned && plan?.loading == true)) {
            val empty = when {
                planned && plan?.noData == true -> "planNoData"
                planned -> "noTrainsPlanned"
                arriving -> "noneApproaching"
                else -> "noTrainsSoon"
            }
            Text(tx.t(empty), Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall)
        }
        for (r in rows) BoardRowView(r) {
            val i = r.index
            if (arriving && i != null) a.onTrain(i) else if (!arriving) a.onDeparture(r.tripId, r.number)
        }
        CabVideos(s.id, s.videos, tx, a.onLink)
    }
}

@Composable
private fun BoardRowView(r: BoardRow, onClick: () -> Unit) {
    Column {
        Row(
            Modifier.fillMaxWidth().then(if (r.index != null) Modifier.clickable(onClick = onClick) else Modifier).padding(vertical = 6.dp).padding(end = 12.dp).testTag("board-row"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(r.time, Modifier.width(52.dp), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    LineBadge(r.route, r.routeColor)
                    Text(r.dest, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(r.sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (r.pill.text.isNotEmpty()) DelayPill(r.pill)
        }
        HorizontalDivider(Modifier.padding(end = 12.dp))
    }
}

/** The search box's results (main.js renderSearch): trains on the map, then places. */
@Composable
fun SearchResults(s: SearchUi, tx: WebTexts, onTrain: (TrainHit) -> Unit, onPlace: (PlaceHit) -> Unit, onTrainDay: (String) -> Unit = {}) {
    if (s.query.isBlank()) return
    Surface(shape = RoundedCornerShape(12.dp), tonalElevation = 3.dp, shadowElevation = 3.dp, modifier = Modifier.fillMaxWidth().testTag("search-results")) {
        Column(Modifier.verticalScroll(rememberScrollState()).heightIn(max = 420.dp).padding(vertical = 4.dp)) {
            if (s.none) Text(tx.t("searchNone"), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
            // Any train number: its timetable on another day (plan ahead).
            s.trainDay?.let { n ->
                Text(
                    tx.t("trainDayOpen", "n" to n),
                    Modifier.fillMaxWidth().clickable { onTrainDay(n) }.padding(horizontal = 16.dp, vertical = 10.dp).testTag("search-trainday"),
                    color = accentTextColor(),
                )
            }
            for (h in s.trains) {
                Row(Modifier.fillMaxWidth().clickable { onTrain(h) }.padding(horizontal = 16.dp, vertical = 10.dp).testTag("search-train")) {
                    Text(h.title, fontWeight = FontWeight.Bold)
                    if (h.destination.isNotEmpty()) Text(" → ${h.destination}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            for (p in s.places) {
                val kind = when (p) {
                    is PlaceHit.OfCity -> tx.t("placeCity")
                    is PlaceHit.OfStation -> tx.t("searchStation")
                    is PlaceHit.OfProvince -> tx.t("placeProvince")
                    is PlaceHit.OfCommunity -> tx.t("placeCommunity")
                }
                Row(Modifier.fillMaxWidth().clickable { onPlace(p) }.padding(horizontal = 16.dp, vertical = 10.dp).testTag("search-place")) {
                    Text(p.name, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (kind.isNotEmpty()) Text(" · $kind", color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
            }
        }
    }
}

/** Train [number] on a date, by timetable (main.js renderTrainDay). */
@Composable
fun TrainDaySheetView(number: String, runs: List<DayRun>?, plan: When, back: String?, tx: WebTexts, a: SheetActions) {
    SheetFrame("native-trainday-sheet") {
        BackLink(back, tx, a.onBack)
        Row(verticalAlignment = Alignment.Top) {
            Text(
                tx.t("trainDayTitle", "n" to number),
                Modifier.weight(1f).padding(top = 6.dp).testTag("trainday-title"),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            IconButton(onClick = a.onClose) { Icon(Icons.Filled.Close, contentDescription = tx.t("close")) }
        }
        WhenRow(plan, tx, a.onWhen)
        TrainDayList(number, runs, plan, tx, a.onDayStop)
    }
}

/** One cab-ride video: its title and channel, and the moment it opens at on YouTube. */
@Composable
private fun CabRow(v: com.metranos.trainradar.nativeapp.cab.CabVideo, onLink: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onLink(v.url) }.padding(vertical = 6.dp).padding(end = 12.dp).testTag("cab-row"), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(v.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(v.channel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(v.label, Modifier.padding(start = 8.dp), fontWeight = FontWeight.Bold, color = accentTextColor())
    }
}

/** Cab-ride videos at a station (sheetui.js cabVideos): the first three, then "N more". */
@Composable
private fun CabVideos(stationId: String, videos: List<com.metranos.trainradar.nativeapp.cab.CabVideo>, tx: WebTexts, onLink: (String) -> Unit) {
    if (videos.isEmpty()) return
    var all by androidx.compose.runtime.saveable.rememberSaveable(stationId) { androidx.compose.runtime.mutableStateOf(false) }
    SectionTitle(tx.t("cabTitle"))
    for (v in if (all) videos else videos.take(3)) CabRow(v, onLink)
    if (!all && videos.size > 3) {
        TextButton(onClick = { all = true }, modifier = Modifier.testTag("cab-more")) { Text(tx.t("cabMore", "n" to videos.size - 3)) }
    }
    Text(tx.t("cabNote"), Modifier.padding(top = 4.dp, end = 12.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
