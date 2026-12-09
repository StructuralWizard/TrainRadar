package com.metranos.trainradar.nativeapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.metranos.trainradar.NativeTexts
import com.metranos.trainradar.Scene
import com.metranos.trainradar.SceneMapView
import com.metranos.trainradar.SceneTrain
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.TextButton
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.text.DateFormat
import java.util.Date

/** The map's delay colours (web/js/map.js COLORS): on time, 5–14 min, 15+, no data. */
val DELAY_COLORS = longArrayOf(0xFF15803D, 0xFFB45309, 0xFFB91C1C, 0xFF64748B)

/** How many trains in each delay class. */
fun countsByClass(trains: List<MapTrain>): IntArray {
    val c = IntArray(4)
    for (t in trains) c[t.delayClass.coerceIn(0, 3)]++
    return c
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveMapScreen(
    ui: MapUi,
    card: TrainCard?,
    layers: List<Scene.Layer>,
    choice: LayerChoice,
    start: CameraStart,
    sizeFactor: Double,
    tx: NativeTexts,
    mapAvailable: Boolean,
    onSelect: (String?) -> Unit,
    onChoice: (LayerChoice) -> Unit,
    onBack: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = tx.back)
                    }
                },
                title = {
                    Column {
                        Text(tx.title, style = MaterialTheme.typography.titleMedium)
                        Text(
                            subtitle(ui, tx),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("native-status"),
                        )
                    }
                },
                actions = { if (mapAvailable) LayersMenu(choice, tx, onChoice) },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (mapAvailable) TrainMap(ui.trains, layers, choice, start, sizeFactor, onSelect) else TrainList(ui.trains, tx)
            Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(12.dp)) {
                if (ui.offline || ui.failed) {
                    Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.errorContainer) {
                        Text(tx.offline, Modifier.padding(horizontal = 12.dp, vertical = 6.dp), style = MaterialTheme.typography.bodySmall)
                    }
                    Spacer(Modifier.size(8.dp))
                }
                if (card != null) {
                    Card(card, onClose = { onSelect(null) })
                    Spacer(Modifier.size(8.dp))
                }
                if (ui.trains.isNotEmpty()) Legend(ui.trains, tx)
            }
        }
    }
}

private fun subtitle(ui: MapUi, tx: NativeTexts): String = when {
    ui.loading -> tx.loading
    ui.updatedAtMs == 0L -> tx.trains(ui.trains.size)
    else -> tx.trains(ui.trains.size) + " · " +
        tx.updated(DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(ui.updatedAtMs)))
}

/** Which of the map's layers show (the native map's Layers menu), kept between visits. */
data class LayerChoice(val track: Boolean = true, val lines: Boolean = true, val stations: Boolean = true, val satellite: Boolean = false)

@Composable
private fun TrainMap(
    trains: List<MapTrain>,
    layers: List<Scene.Layer>,
    choice: LayerChoice,
    start: CameraStart,
    sizeFactor: Double,
    onSelect: (String?) -> Unit,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Google's map with #255's renderers over it (SceneMapView): lines in
    // tiles; trains, arrows, labels and stations on the canvas above.
    val view = remember { SceneMapView(context, CameraPosition.fromLatLngZoom(LatLng(start.lat, start.lon), start.zoom)) }
    DisposableEffect(lifecycle) {
        lifecycle.addObserver(view)
        onDispose { lifecycle.removeObserver(view) }
    }
    SideEffect { view.onTrainTap = onSelect }
    LaunchedEffect(layers, choice) { view.setStatic(layers, choice.track, choice.lines, choice.stations) }
    LaunchedEffect(choice.satellite) { view.setSatellite(choice.satellite) }
    LaunchedEffect(trains, sizeFactor) {
        view.setTrains(trains.map { SceneTrain(it.key, it.lat, it.lon, it.delayClass, it.bearing, it.chip) }, sizeFactor)
    }
    AndroidView(factory = { view }, modifier = Modifier.fillMaxSize().testTag("native-map"))
}

/** The Layers menu: track, lines, stations, satellite. */
@Composable
private fun LayersMenu(choice: LayerChoice, tx: NativeTexts, onChoice: (LayerChoice) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }, modifier = Modifier.testTag("native-layers")) { Text(tx.layers) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            LayerItem(tx.track, choice.track) { onChoice(choice.copy(track = !choice.track)) }
            LayerItem(tx.lines, choice.lines) { onChoice(choice.copy(lines = !choice.lines)) }
            LayerItem(tx.stations, choice.stations) { onChoice(choice.copy(stations = !choice.stations)) }
            LayerItem(tx.satellite, choice.satellite) { onChoice(choice.copy(satellite = !choice.satellite)) }
        }
    }
}

@Composable
private fun LayerItem(label: String, on: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label) },
        leadingIcon = { Checkbox(checked = on, onCheckedChange = null) },
        onClick = onClick,
    )
}

@Composable
private fun TrainList(trains: List<MapTrain>, tx: NativeTexts) {
    val sorted = remember(trains) { trains.sortedWith(compareByDescending<MapTrain> { it.delayClass % 3 }.thenBy { it.label }) }
    Column(Modifier.fillMaxSize()) {
        Text(tx.noMap, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
        HorizontalDivider()
        LazyColumn(Modifier.fillMaxSize().testTag("native-list")) {
            items(sorted, key = { it.key }) { t ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(12.dp).background(Color(DELAY_COLORS[t.delayClass.coerceIn(0, 3)]), CircleShape))
                    Spacer(Modifier.size(12.dp))
                    Text(t.label, Modifier.weight(1f))
                    Text(t.detail, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

/** The tapped train: number and line, route, delay, platform. */
@Composable
private fun Card(card: TrainCard, onClose: () -> Unit) {
    Surface(shape = RoundedCornerShape(16.dp), tonalElevation = 3.dp, shadowElevation = 3.dp, modifier = Modifier.fillMaxWidth().testTag("native-card")) {
        Row(Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp)) {
            Column(Modifier.weight(1f)) {
                Text(card.title, style = MaterialTheme.typography.titleMedium)
                for (l in card.lines) Text(l, style = MaterialTheme.typography.bodyMedium)
            }
            IconButton(onClick = onClose) {
                Icon(Icons.Filled.Close, contentDescription = null)
            }
        }
    }
}

/** How many trains in each delay class, in the map's colours. */
@Composable
private fun Legend(trains: List<MapTrain>, tx: NativeTexts) {
    val counts = remember(trains) { countsByClass(trains) }
    Surface(shape = RoundedCornerShape(16.dp), tonalElevation = 3.dp, shadowElevation = 3.dp) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val labels = listOf(tx.onTime, "5–14′", "15′+", tx.noData)
            for (i in 0 until 4) {
                if (counts[i] == 0) continue
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).background(Color(DELAY_COLORS[i]), CircleShape))
                    Spacer(Modifier.size(4.dp))
                    Text("${labels[i]} ${counts[i]}", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}
