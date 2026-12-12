package com.metranos.trainradar.nativeapp.buses

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.metranos.trainradar.nativeapp.text.WebTexts
import com.metranos.trainradar.nativeapp.ui.LineBadge
import com.metranos.trainradar.nativeapp.ui.SheetFrame
import com.metranos.trainradar.nativeapp.ui.theme.TextButton

/** Buses mode on the screen (step N7): what it shows and what its taps do. */
class BusHooks(
    val mode: Boolean,
    val ui: BusMapUi,
    val card: BusCard?,
    val stop: StopSheet?,
    val tx: WebTexts,
    val onMode: (Boolean) -> Unit,
    val onView: (DoubleArray) -> Unit,
    val onBus: (String) -> Unit,
    val onStop: (String) -> Unit,
    val onRoute: (String) -> Unit,
    val onClose: () -> Unit,
    /** The bus search (stops and routes), null while it is closed. */
    val search: BusSearchUi? = null,
    val onSearch: (String?) -> Unit = {},
    val onPickStop: (BusStop) -> Unit = {},
    val onPickRoute: (RouteHit) -> Unit = {},
    val focus: BusFocus? = null,
    /** The bus journey panel, null while closed; an end from a stop ([from]: its origin). */
    val journey: BusJourneyUi? = null,
    val onJourneyEnd: (stopId: String, from: Boolean) -> Unit = { _, _ -> },
    val onJourneyClose: () -> Unit = {},
    /** London's cycle hire docks: the layer, its switch and a tapped dock. */
    val bikes: BikesUi = BikesUi(),
    val onBikes: (Boolean) -> Unit = {},
    val onDock: (String?) -> Unit = {},
    /** The star on a stop's sheet. */
    val onStopFav: (String) -> Unit = {},
    val onRouteFav: (String) -> Unit = {},
)

/** Trains or Buses (web: the mode toggle), and the routes chosen. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BusModeSwitch(h: BusHooks, modifier: Modifier = Modifier) {
    val label = h.tx.t("modeLabel")
    Column(modifier) {
        Surface(shape = RoundedCornerShape(20.dp), tonalElevation = 3.dp, shadowElevation = 3.dp, modifier = Modifier.semantics { contentDescription = label }) {
            // The bikes go to a second line where the three don't fit.
            FlowRow(Modifier.padding(horizontal = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(!h.mode, { h.onMode(false) }, { Text(h.tx.t("modeTrains")) }, Modifier.testTag("mode-trains"))
                FilterChip(h.mode, { h.onMode(true) }, { Text(h.tx.t("modeBuses")) }, Modifier.testTag("mode-buses"))
                if (h.bikes.offered) {
                    val what = h.tx.t("bikeDocksSwitch")
                    FilterChip(h.bikes.on, { h.onBikes(!h.bikes.on) }, { Text(h.tx.t("bikeDocksGroup")) }, Modifier.testTag("mode-bikes").semantics { contentDescription = what })
                }
            }
        }
        if (h.mode && h.ui.chosen.isNotEmpty()) {
            FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (r in h.ui.chosen) {
                    InputChip(
                        selected = true,
                        onClick = { h.onRoute(r) },
                        label = { Text(h.tx.t("busRouteChip", "r" to r)) },
                        trailingIcon = { Icon(Icons.Filled.Close, contentDescription = h.tx.t("close")) },
                        modifier = Modifier.testTag("bus-route-chip"),
                    )
                }
            }
        }
    }
}

/** A tapped bus: its route, operator, heading and how old its position is. */
@Composable
fun BusCardView(c: BusCard, tx: WebTexts, onRoute: (String) -> Unit, onClose: () -> Unit, onStop: (String) -> Unit = {}, onRouteFav: (String) -> Unit = {}) {
    SheetFrame("native-bus-card") {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f).padding(top = 6.dp)) {
                Text(c.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.testTag("bus-title"))
                val facts = listOf(c.operator, c.heading, c.seen).filter { it.isNotEmpty() }.joinToString(" · ")
                if (facts.isNotEmpty()) Text(facts, style = MaterialTheme.typography.bodyMedium)
            }
            IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = tx.t("close")) }
        }
        if (c.trip.isNotEmpty()) Text(c.trip, Modifier.testTag("bus-trip"), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
        c.routeFav?.let { on ->
            FilterChip(on, { onRouteFav(c.id) }, { Text((if (on) "★ " else "☆ ") + tx.t(if (on) "favOn" else "favAdd")) }, Modifier.testTag("bus-route-fav"))
        }
        c.routeAction?.let { a -> TextButton(onClick = { onRoute(c.route) }, modifier = Modifier.testTag("bus-only-route")) { Text(a) } }
        c.next?.takeIf { it.isNotEmpty() }?.let { next ->
            Head(tx.t("busNextStops"))
            Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                for (n in next) Row3(n, n.stopId?.let { id -> { onStop(id) } })
            }
        }
        BusNotices(c.notices, c.noticesSource, tx)
        c.tripNote?.let { Text(it, Modifier.padding(top = 4.dp, end = 12.dp).testTag("bus-trip-note"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Text(c.source, Modifier.padding(top = 4.dp, end = 12.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A tapped stop: its routes, the next departures by timetable, and the live buses on their way. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StopSheetView(s: StopSheet, tx: WebTexts, onBus: (String) -> Unit, onClose: () -> Unit, onJourneyEnd: ((stopId: String, from: Boolean) -> Unit)? = null, onFav: ((String) -> Unit)? = null) {
    SheetFrame("native-bus-stop") {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f).padding(top = 6.dp)) {
                Text(tx.t("busStopTitle"), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(s.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.testTag("bus-stop-name"))
                if (s.routes.isNotEmpty()) {
                    FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (r in s.routes) LineBadge(r, "#dc2626")
                    }
                }
            }
            IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = tx.t("close")) }
        }
        onFav?.let { star ->
            val state = tx.t(if (s.fav) "favOn" else "favAdd")
            FilterChip(s.fav, { star(s.id) }, { Text((if (s.fav) "★ " else "☆ ") + state) }, Modifier.testTag("bus-stop-fav"))
        }
        onJourneyEnd?.let { go ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { go(s.id, true) }, modifier = Modifier.testTag("bus-journey-from")) { Text(tx.t("busJourneyFrom")) }
                TextButton(onClick = { go(s.id, false) }, modifier = Modifier.testTag("bus-journey-to")) { Text(tx.t("busJourneyTo")) }
            }
        }
        Head(tx.t("busStopDepartures"))
        when {
            s.departures == null -> Text(tx.t("busSearchLoading"), style = MaterialTheme.typography.bodySmall)
            s.departuresNote != null -> Text(s.departuresNote, Modifier.testTag("bus-stop-note"), style = MaterialTheme.typography.bodySmall)
            else -> for (d in s.departures) Row3(d, null)
        }
        Head(tx.t("busStopComing"))
        if (s.coming.isEmpty()) Text(tx.t("busStopNoneComing"), style = MaterialTheme.typography.bodySmall)
        for (c in s.coming) Row3(c, c.busId?.let { id -> { onBus(id) } })
        BusNotices(s.notices, s.noticesSource, tx)
        Text(s.source, Modifier.padding(top = 8.dp, end = 12.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Head(text: String) {
    Text(text, Modifier.padding(top = 10.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall)
}

@Composable
private fun Row3(r: StopRow, onClick: (() -> Unit)?) {
    Column {
        Row(
            Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(vertical = 6.dp).padding(end = 12.dp).testTag("bus-stop-row"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (r.time.isNotEmpty()) Text(r.time, Modifier.width(52.dp), fontWeight = FontWeight.Bold)
            if (r.route.isNotEmpty()) LineBadge(r.route, "#dc2626")
            Text(r.text, style = MaterialTheme.typography.bodyMedium)
        }
        HorizontalDivider(Modifier.padding(end = 12.dp))
    }
}

/** The bus search's results (web main.js renderBusSearch): routes by number, then stops by name. */
@Composable
fun BusSearchResults(s: BusSearchUi, tx: WebTexts, onStop: (BusStop) -> Unit, onRoute: (RouteHit) -> Unit) {
    Surface(shape = RoundedCornerShape(12.dp), tonalElevation = 3.dp, shadowElevation = 3.dp, modifier = Modifier.fillMaxWidth().testTag("bus-search-results")) {
        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()).padding(vertical = 4.dp)) {
            s.note?.let { Text(it, Modifier.padding(16.dp).testTag("bus-search-note"), style = MaterialTheme.typography.bodyMedium) }
            if (s.saved.isNotEmpty()) {
                Text(tx.t("busSavedStops"), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                for (st in s.saved) {
                    Row(Modifier.fillMaxWidth().clickable { onStop(st) }.padding(horizontal = 16.dp, vertical = 10.dp).testTag("bus-saved-stop")) {
                        Text("★ " + st.name, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                }
            }
            if (s.savedRoutes.isNotEmpty()) {
                Text(tx.t("favBusRoutes"), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                for (r in s.savedRoutes) {
                    Row(Modifier.fillMaxWidth().clickable { onRoute(r) }.padding(horizontal = 16.dp, vertical = 10.dp).testTag("bus-saved-route"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("★")
                        LineBadge(r.route, "#dc2626")
                        Text(r.operator, maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            for (r in s.routes) {
                Row(Modifier.fillMaxWidth().clickable { onRoute(r) }.padding(horizontal = 16.dp, vertical = 10.dp).testTag("bus-search-route"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LineBadge(r.route, "#dc2626")
                    Text(r.operator, maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            for (st in s.stops) {
                Row(Modifier.fillMaxWidth().clickable { onStop(st) }.padding(horizontal = 16.dp, vertical = 10.dp).testTag("bus-search-stop")) {
                    Text(st.name, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.weight(1f, fill = false))
                    Text(" · ${tx.t("busStopTitle")}", color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
            }
        }
    }
}

/** The bus journey panel: its two stops and the journeys between them, by the timetable. */
@Composable
fun BusJourneyView(j: BusJourneyUi, tx: WebTexts, onClose: () -> Unit) {
    SheetFrame("native-bus-journey") {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f).padding(top = 6.dp)) {
                Text(tx.t("busJourneyTitle"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text("${j.from?.name ?: "…"} → ${j.to?.name ?: "…"}", Modifier.testTag("bus-journey-ends"), style = MaterialTheme.typography.bodyMedium)
            }
            IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = tx.t("close")) }
        }
        Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
            for (row in j.journeys) {
                Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag("bus-journey-row")) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(row.times, fontWeight = FontWeight.Bold)
                        Text(row.meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    for (l in row.legs) Text(l, style = MaterialTheme.typography.bodySmall)
                }
                HorizontalDivider(Modifier.padding(end = 12.dp))
            }
        }
        j.note?.let { Text(it, Modifier.padding(top = 6.dp, end = 12.dp).testTag("bus-journey-note"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** A route's or a stop's diversions and notices (web: "Diversions and notices"). */
@Composable
private fun BusNotices(rows: List<NoticeRow>, source: String, tx: WebTexts) {
    if (rows.isEmpty()) return
    Head(tx.t("busNoticesTitle"))
    for (n in rows) {
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp).padding(end = 12.dp).testTag("bus-notice")) {
            Text(n.head, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            Text(n.text, style = MaterialTheme.typography.bodySmall)
        }
    }
    if (source.isNotEmpty()) Text(source, Modifier.padding(end = 12.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** A tapped cycle hire dock: its bikes and free spaces (web main.js showBikeDock). */
@Composable
fun BikeDockView(c: BikeCard, tx: WebTexts, onClose: () -> Unit) {
    SheetFrame("native-bike-dock") {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f).padding(top = 6.dp)) {
                Text(c.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.testTag("bike-dock-name"))
                Text(c.bikes, style = MaterialTheme.typography.bodyMedium)
                Text(c.spaces, style = MaterialTheme.typography.bodyMedium)
            }
            IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = tx.t("close")) }
        }
        Text(c.source, Modifier.padding(top = 4.dp, end = 12.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
