package com.metranos.trainradar.nativeapp.route

import androidx.compose.foundation.clickable
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.metranos.trainradar.nativeapp.plan.WhenRow
import com.metranos.trainradar.nativeapp.search.PlaceHit
import com.metranos.trainradar.nativeapp.text.WebTexts
import com.metranos.trainradar.nativeapp.ui.theme.BrandType
import com.metranos.trainradar.nativeapp.ui.theme.ProvideMotion
import com.metranos.trainradar.nativeapp.ui.theme.TextButton
import com.metranos.trainradar.nativeapp.ui.theme.accentTextColor
import com.metranos.trainradar.nativeapp.ui.theme.delayTextColor

/** The planner over the map (step N6): a sheet while [open]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RouteHost(
    model: RouteModel,
    open: Boolean,
    tx: WebTexts,
    onClose: () -> Unit,
    onTrain: (tripId: String, number: String) -> Unit,
    onGoLocation: () -> Unit = {},
    /** "Save to my commutes" on the journey at an index (step N5); null where commutes aren't. */
    onSave: ((Int) -> Unit)? = null,
    /** What the last save said ("Saved to your commutes: …"). */
    saveNote: String? = null,
) {
    if (!open) return
    DisposableEffect(Unit) { onDispose { model.close() } }
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        ProvideMotion {
            val ui by model.ui.collectAsStateWithLifecycle()
            val suggest by model.suggest.collectAsStateWithLifecycle()
            RoutePanel(
                ui, suggest, tx,
                onType = model::type, onPick = model::pick, onPickPlace = model::pickPlace, onOption = model::setOption,
                onSave = onSave, saveNote = saveNote,
                onGo = model::go, onStopGo = model::stopGo, onGoLocation = onGoLocation, onSwap = model::swap, onWhen = model::setWhen, onClose = onClose,
                onTrain = { t, n -> onClose(); onTrain(t, n) },
            )
        }
    }
}

/** The planner's content (web: the route sheet and sheetui.js journeyResults). */
@Composable
fun RoutePanel(
    ui: RouteUi,
    suggest: RouteSuggest?,
    tx: WebTexts,
    onType: (RouteField, String) -> Unit,
    onPick: (RouteField, PlaceHit) -> Unit,
    onSwap: () -> Unit,
    onWhen: (Long?) -> Unit,
    onClose: () -> Unit,
    onTrain: (tripId: String, number: String) -> Unit,
    onPickPlace: (RouteField, com.metranos.trainradar.nativeapp.mixed.MPlace) -> Unit = { _, _ -> },
    onOption: (String) -> Unit = {},
    onGo: (Int) -> Unit = {},
    onSave: ((Int) -> Unit)? = null,
    saveNote: String? = null,
    onStopGo: () -> Unit = {},
    onGoLocation: () -> Unit = {},
) {
    ui.go?.let { go ->
        GoView(go, tx, onStopGo, onGoLocation, onClose)
        return
    }
    Column(Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 16.dp).testTag("native-route-sheet")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tx.t("routeTitle"), style = BrandType.screenTitle.copy(fontSize = MaterialTheme.typography.titleLarge.fontSize), modifier = Modifier.weight(1f))
            val swap = tx.t("routeSwap")
            TextButton(onClick = onSwap, modifier = Modifier.testTag("route-swap").semantics { contentDescription = swap }) { Text("⇅", style = MaterialTheme.typography.titleLarge) }
            IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = tx.t("close")) }
        }
        EndField(RouteField.FROM, tx.t("routeFrom"), ui.fromText, "route-from", onType)
        if (suggest?.field == RouteField.FROM) Suggestions(suggest, tx, onPick, onPickPlace)
        EndField(RouteField.TO, tx.t("routeTo"), ui.toText, "route-to", onType)
        if (suggest?.field == RouteField.TO) Suggestions(suggest, tx, onPick, onPickPlace)
        if (ui.from == null || ui.to == null) {
            Text(tx.t("routeHelp"), Modifier.padding(top = 12.dp).testTag("route-help"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@Column
        }
        if (ui.options.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (o in ui.options) FilterChip(ui.option == o, { onOption(o) }, { Text(tx.t("journeyOpt_$o")) }, Modifier.testTag("route-opt-$o"))
            }
        } else {
            ui.plan?.let { WhenRow(it, tx, onWhen) }
        }
        val rows = ui.journeys
        when {
            rows == null -> if (ui.loading && ui.plan?.valueMs == null) {
                Text(tx.t("planLoading"), Modifier.padding(top = 12.dp).testTag("route-loading"), style = MaterialTheme.typography.bodySmall)
            }
            ui.none != null -> Text(ui.none, Modifier.padding(top = 12.dp).testTag("route-none"), style = MaterialTheme.typography.bodyMedium)
            rows.isNotEmpty() -> {
                saveNote?.let { Text(it, Modifier.padding(top = 8.dp).testTag("route-save-note"), style = MaterialTheme.typography.bodySmall) }
                Text(ui.count, Modifier.padding(top = 12.dp, bottom = 4.dp).testTag("route-count"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                // The journey the user opened stays open across the minute's refresh (by its trains).
                var openKey by rememberSaveable { mutableStateOf<String?>(null) }
                rows.forEachIndexed { i, j ->
                    val isOpen = if (openKey != null) openKey == j.key else i == 0 && rows.size == 1
                    JourneyView(
                        j, isOpen, tx, onToggle = { openKey = if (isOpen) "" else j.key }, onTrain = onTrain,
                        onGo = if (ui.options.isNotEmpty()) ({ onGo(i) }) else null,
                        // Trains only: a commute's journey is the engine's (no buses in it).
                        onSave = if (onSave != null && j.railOnly) ({ onSave(i) }) else null,
                    )
                }
            }
        }
    }
}

@Composable
private fun EndField(field: RouteField, label: String, text: String, tag: String, onType: (RouteField, String) -> Unit) {
    OutlinedTextField(
        value = text,
        onValueChange = { onType(field, it) },
        label = { Text(label) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp).testTag(tag),
        colors = OutlinedTextFieldDefaults.colors(focusedLabelColor = accentTextColor()),
    )
}

@Composable
private fun Suggestions(s: RouteSuggest, tx: WebTexts, onPick: (RouteField, PlaceHit) -> Unit, onPickPlace: (RouteField, com.metranos.trainradar.nativeapp.mixed.MPlace) -> Unit) {
    // A pick puts the keyboard away: it covered the journeys found.
    val focus = LocalFocusManager.current
    Column(Modifier.fillMaxWidth().testTag("route-sugg")) {
        for (h in s.hits) {
            val kind = if (h is PlaceHit.OfCity) tx.t("placeCity") else tx.t("searchStation")
            Row(Modifier.fillMaxWidth().clickable {
                focus.clearFocus()
                onPick(s.field, h)
            }.padding(horizontal = 8.dp, vertical = 10.dp).testTag("route-sugg-row")) {
                Text(h.name, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                Text(" · $kind", color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
        for (p in s.places) {
            Row(Modifier.fillMaxWidth().clickable {
                focus.clearFocus()
                onPickPlace(s.field, p)
            }.padding(horizontal = 8.dp, vertical = 10.dp).testTag("route-sugg-place")) {
                Text(p.name, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (p.kind == "stop") Text(" · ${tx.t("busStopTitle")}", color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}

@Composable
private fun JourneyView(j: JourneyRow, open: Boolean, tx: WebTexts, onToggle: () -> Unit, onTrain: (String, String) -> Unit, onGo: (() -> Unit)? = null, onSave: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().testTag("journey")) {
        Row(Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(vertical = 8.dp).testTag("journey-row"), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(j.times, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
                    Text(j.meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(j.trains, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (j.atRisk) Text(tx.t("routeRisk"), style = MaterialTheme.typography.bodySmall, color = delayTextColor(2), modifier = Modifier.testTag("journey-risk"))
            }
            if (j.delay.isNotEmpty()) Text(j.delay, color = delayTextColor(j.delayClass), fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp))
            Icon(if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, contentDescription = null)
        }
        if (open) {
            for (l in j.legs) when (l) {
                is LegRow.Walk -> Text(l.text, Modifier.padding(start = 12.dp, top = 2.dp, bottom = 2.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                is LegRow.Change -> Text(
                    l.text, Modifier.padding(start = 12.dp, top = 2.dp, bottom = 2.dp).testTag("journey-change"),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (l.atRisk) delayTextColor(2) else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                is LegRow.Ride -> Row(
                    Modifier.fillMaxWidth()
                        .then(if (l.live) Modifier.clickable { onTrain(l.tripId, l.number) } else Modifier)
                        .padding(start = 12.dp, top = 6.dp, bottom = 6.dp)
                        .semantics(mergeDescendants = true) { contentDescription = "${l.times}, ${l.train}, ${l.stations}" }
                        .testTag("journey-leg"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(l.times, fontWeight = FontWeight.Bold)
                        Text(listOf(l.train, l.towards).filter { it.isNotEmpty() }.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
                        Text(l.stations, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (l.delay.isNotEmpty()) Text(l.delay, color = delayTextColor(l.delayClass), fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp))
                    if (l.live) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
                }
            }
        }
        if (open && onGo != null) TextButton(onClick = onGo, modifier = Modifier.testTag("journey-go")) { Text(tx.t("journeyStart")) }
        if (open && onSave != null) TextButton(onClick = onSave, modifier = Modifier.testTag("journey-save")) { Text(tx.t("routeSave")) }
        HorizontalDivider()
    }
}

/** A journey under way (sheetui.js journeyGo): what to do now and when, the legs, "Stop", and the get-off alerts. */
@Composable
fun GoView(go: GoUi, tx: WebTexts, onStop: () -> Unit, onLocation: () -> Unit, onClose: () -> Unit) {
    Column(Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 16.dp).testTag("native-go")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tx.t("goTitle"), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = tx.t("close")) }
        }
        Text(go.what, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.testTag("go-now"))
        if (go.whenText.isNotEmpty()) Text(go.whenText, Modifier.testTag("go-when"), style = MaterialTheme.typography.bodyLarge)
        for (l in go.legs) {
            Text(
                l.text, Modifier.padding(top = 6.dp).testTag("go-leg"),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (l.state == 0) FontWeight.Bold else FontWeight.Normal,
                color = if (l.state < 0) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            )
        }
        TextButton(onClick = onStop, modifier = Modifier.testTag("go-stop")) { Text(tx.t("journeyStop")) }
        when (go.alerts) {
            "on" -> Text(tx.t("goAlertsOn"), Modifier.testTag("go-alerts"), style = MaterialTheme.typography.bodySmall)
            "location" -> TextButton(onClick = onLocation, modifier = Modifier.testTag("go-alerts-location")) { Text(tx.t("goAlertsLocation")) }
        }
        Text(tx.t("busJourneyNote"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
