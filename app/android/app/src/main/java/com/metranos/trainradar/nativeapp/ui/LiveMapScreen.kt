package com.metranos.trainradar.nativeapp.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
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
import com.google.android.gms.maps.model.BitmapDescriptor
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.MapStyleOptions
import com.google.maps.android.compose.GoogleMap
import com.google.maps.android.compose.MapProperties
import com.google.maps.android.compose.MapUiSettings
import com.google.maps.android.compose.Marker
import com.google.maps.android.compose.MarkerState
import com.google.maps.android.compose.rememberCameraPositionState
import com.metranos.trainradar.NativeTexts
import com.metranos.trainradar.R
import com.metranos.trainradar.nativeapp.live.DelayClass
import com.metranos.trainradar.nativeapp.live.LiveTrain
import com.metranos.trainradar.nativeapp.live.LiveTrains
import java.text.DateFormat
import java.util.Date

/** The map's delay colours (web/js/map.js COLORS): on time, 5–14 min, 15+, no data. */
val DELAY_COLORS = longArrayOf(0xFF15803D, 0xFFB45309, 0xFFB91C1C, 0xFF64748B)

/** Spain, as the web app opens it. */
private val SPAIN = LatLng(40.2, -3.7)
private const val SPAIN_ZOOM = 5.4f

/** The text for a train's delay. */
fun delayText(t: LiveTrain, tx: NativeTexts): String = when {
    t.cancelled -> tx.cancelled
    t.delaySecs == null -> tx.noData
    t.delayClass == DelayClass.ON_TIME -> tx.onTime
    else -> tx.late(t.delaySecs / 60)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveMapScreen(state: LiveUiState, tx: NativeTexts, mapAvailable: Boolean, onBack: () -> Unit) {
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
                            subtitle(state, tx),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("native-status"),
                        )
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (mapAvailable) TrainMap(state.trains, tx) else TrainList(state.trains, tx)
            Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(12.dp)) {
                if (state.offline) {
                    Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.errorContainer) {
                        Text(tx.offline, Modifier.padding(horizontal = 12.dp, vertical = 6.dp), style = MaterialTheme.typography.bodySmall)
                    }
                    Spacer(Modifier.size(8.dp))
                }
                if (state.trains.isNotEmpty()) Legend(state.trains, tx)
            }
        }
    }
}

private fun subtitle(state: LiveUiState, tx: NativeTexts): String = when {
    state.loading -> tx.loading
    state.updatedAtMs == 0L -> tx.trains(0)
    else -> tx.trains(state.trains.size) + " · " +
        tx.updated(DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(state.updatedAtMs)))
}

@Composable
private fun TrainMap(trains: List<LiveTrain>, tx: NativeTexts) {
    val camera = rememberCameraPositionState { position = CameraPosition.fromLatLngZoom(SPAIN, SPAIN_ZOOM) }
    val px = with(LocalDensity.current) { 14.dp.roundToPx() }
    val context = LocalContext.current
    // As Google's map under the WebView (NativeMapPlugin, docs/android.md):
    // styled from res/raw/google_map_style.json (no Map ID), no rotation.
    val properties = remember { MapProperties(mapStyleOptions = MapStyleOptions.loadRawResourceStyle(context, R.raw.google_map_style)) }
    GoogleMap(
        modifier = Modifier.fillMaxSize().testTag("native-map"),
        cameraPositionState = camera,
        properties = properties,
        uiSettings = MapUiSettings(
            zoomControlsEnabled = false,
            mapToolbarEnabled = false,
            myLocationButtonEnabled = false,
            rotationGesturesEnabled = false,
            compassEnabled = false,
        ),
    ) {
        // One icon per delay class, made once the map is ready (the
        // factory needs Google's map initialised).
        val icons = remember(px) { DELAY_COLORS.map { dot(it.toInt(), px) } }
        for (t in trains) {
            key(t.key) {
                val marker = remember { MarkerState(LatLng(t.lat, t.lon)) }
                marker.position = LatLng(t.lat, t.lon)
                Marker(
                    state = marker,
                    icon = icons[t.delayClass],
                    anchor = androidx.compose.ui.geometry.Offset(0.5f, 0.5f),
                    title = tx.train(t.number) + if (t.line.isNotEmpty()) " · ${t.line}" else "",
                    snippet = delayText(t, tx) + (t.platform?.let { " · " + tx.platform(it) } ?: ""),
                    zIndex = t.delayClass.toFloat(),
                )
            }
        }
    }
}

/** A disc in the delay's colour with a white rim, as the web map draws trains. */
private fun dot(color: Int, px: Int): BitmapDescriptor {
    val b = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
    val c = Canvas(b)
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    val r = px / 2f
    p.color = android.graphics.Color.WHITE
    c.drawCircle(r, r, r, p)
    p.color = color
    c.drawCircle(r, r, r * 0.72f, p)
    return BitmapDescriptorFactory.fromBitmap(b)
}

@Composable
private fun TrainList(trains: List<LiveTrain>, tx: NativeTexts) {
    val sorted = remember(trains) { trains.sortedWith(compareByDescending<LiveTrain> { it.delaySecs ?: Int.MIN_VALUE }.thenBy { it.number }) }
    Column(Modifier.fillMaxSize()) {
        Text(tx.noMap, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
        HorizontalDivider()
        LazyColumn(Modifier.fillMaxSize().testTag("native-list")) {
            items(sorted, key = { it.key }) { t ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(12.dp).background(Color(DELAY_COLORS[t.delayClass]), CircleShape))
                    Spacer(Modifier.size(12.dp))
                    Text(tx.train(t.number) + if (t.line.isNotEmpty()) " · ${t.line}" else "", Modifier.weight(1f))
                    Text(delayText(t, tx), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

/** How many trains in each delay class, in the map's colours. */
@Composable
private fun Legend(trains: List<LiveTrain>, tx: NativeTexts) {
    val counts = remember(trains) { LiveTrains.counts(trains) }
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
