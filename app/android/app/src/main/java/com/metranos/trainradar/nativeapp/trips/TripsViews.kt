package com.metranos.trainradar.nativeapp.trips

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.AlertDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.metranos.trainradar.nativeapp.more.Js
import com.metranos.trainradar.nativeapp.more.JsObject
import com.metranos.trainradar.nativeapp.more.KeyValues
import com.metranos.trainradar.nativeapp.more.Trips
import com.metranos.trainradar.nativeapp.text.WebTexts
import com.metranos.trainradar.nativeapp.ui.theme.TextButton

/**
 * My trips (Pro; web ui.js tripsPanel and claimBox): the months, the trips
 * newest first, a claim's facts to copy or share, the CSV, and a trip
 * deleted. The log is the WebView app's (`trips`); it is read again before
 * a trip is deleted, so one logged meanwhile isn't lost.
 */
@Composable
fun TripsDialog(
    store: KeyValues,
    lang: String,
    tx: WebTexts,
    onLink: (String) -> Unit,
    onClose: () -> Unit,
    /** A train's runs from the history server (`train/<n>?days=4&today=1`), or null; null: arrivals aren't looked up. */
    runsOf: ((trainNo: String) -> String?)? = null,
    /** The site (https), for the image card's footer; "" when unknown. */
    site: String = "",
) {
    val context = LocalContext.current
    var trips by remember { mutableStateOf(Trips.parse(store.get(Trips.STORE_KEY))) }
    var claim by remember { mutableStateOf<JsObject?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var confirmAll by remember { mutableStateOf(false) }
    // Trips that ended while the app was closed: their arrival, from the history server.
    if (runsOf != null) {
        LaunchedEffect(Unit) {
            val filled = withContext(Dispatchers.IO) {
                TripArrivals.fill(Trips.parse(store.get(Trips.STORE_KEY)), System.currentTimeMillis().toDouble(), runsOf)
                    // The stored log, read again: a trip may have been logged or deleted meanwhile.
                    ?.let { done -> Trips.parse(store.get(Trips.STORE_KEY)).map { t -> done.firstOrNull { it["id"] == t["id"] }?.takeIf { TripArrivals.needsArrival(t, System.currentTimeMillis().toDouble()) } ?: t } }
                    ?.also { store.set(Trips.STORE_KEY, Trips.serialize(it)) }
            }
            if (filled != null) trips = filled
        }
    }
    val rows = remember(trips) { MyTrips.rows(trips) }
    val months = remember(trips) { MyTrips.months(trips) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().testTag("native-trips")) {
            Column(Modifier.systemBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tx.t("tripsTitle"), Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = tx.t("close")) }
                }
                if (rows.isEmpty()) {
                    Text(tx.t("tripsEmpty"), Modifier.padding(vertical = 12.dp).testTag("trips-empty"), style = MaterialTheme.typography.bodyMedium)
                    return@Column
                }
                message?.let { Text(it, Modifier.padding(vertical = 4.dp).testTag("trips-msg"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                claim?.let { t ->
                    val text = MyTrips.claimText(lang, t)
                    Surface(tonalElevation = 2.dp, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("trip-claim-box")) {
                        Column(Modifier.padding(12.dp)) {
                            Text(text, style = MaterialTheme.typography.bodyMedium)
                            Row {
                                TextButton(onClick = { share(context, t["label"] as? String ?: "", text) }, modifier = Modifier.testTag("trip-claim-share")) { Text(tx.t("share")) }
                                TextButton(onClick = { onLink(MyTrips.claimsUrl(lang)) }) { Text("Renfe ↗") }
                                TextButton(onClick = { claim = null }) { Text(tx.t("close")) }
                            }
                        }
                    }
                }
                if (months.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                        for (k in listOf("tripsMonth", "tripsCount", "tripsLate", "tripsAvg")) {
                            Text(tx.t(k), Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    for (m in months) {
                        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp).testTag("trips-month")) {
                            Text(m.month, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            Text(m.trips.toString(), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            Text(m.latePct?.let { "$it %" } ?: "—", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            Text(m.avgDelay?.let { "${Js.number(it)} min" } ?: "—", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                }
                for (r in rows) {
                    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag("trip-row")) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(r.label, Modifier.weight(1f), fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val delay = when {
                                !r.ended -> tx.t("tripLive")
                                r.delayMin == null -> "—"
                                r.delayMin <= 0 -> tx.t("onTime")
                                else -> "+${r.delayMin} min"
                            }
                            Text(delay + if (r.estimated) " ${tx.t("tripEstimated")}" else "", style = MaterialTheme.typography.bodySmall)
                        }
                        Text(r.line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (r.ended) {
                                TextButton(onClick = { claim = trips.firstOrNull { it["id"] == r.id } }, modifier = Modifier.testTag("trip-claim")) { Text(tx.t("tripClaim")) }
                                TextButton(
                                    onClick = {
                                        val t = trips.firstOrNull { it["id"] == r.id }
                                        message = if (t != null && TripCard.share(context, t, tx, site)) null else tx.t("exportError", "error" to "PNG")
                                    },
                                    modifier = Modifier.testTag("trip-card"),
                                ) { Text(tx.t("tripCard")) }
                            }
                            TextButton(
                                onClick = {
                                    // The stored log, read again: the WebView app may have logged a trip meanwhile.
                                    val now = Trips.parse(store.get(Trips.STORE_KEY)).filter { it["id"] != r.id }
                                    store.set(Trips.STORE_KEY, Trips.serialize(now))
                                    if (claim?.get("id") == r.id) claim = null
                                    trips = now
                                },
                                modifier = Modifier.testTag("trip-delete"),
                            ) { Text(tx.t("tripDelete")) }
                        }
                    }
                    HorizontalDivider()
                }
                Text(tx.t("tripsNote"), Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(
                    onClick = {
                        if (rows.none { it.ended }) message = tx.t("tripsCsvEmpty")
                        else share(context, "trainradar-trips.csv", MyTrips.csv(trips, lang))
                    },
                    modifier = Modifier.testTag("trips-csv"),
                ) { Text(tx.t("tripsCsv")) }
                TextButton(onClick = { confirmAll = true }, modifier = Modifier.testTag("trips-delete-all")) {
                    Text(tx.t("tripsDeleteAll"), color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
    if (confirmAll) {
        AlertDialog(
            onDismissRequest = { confirmAll = false },
            text = { Text(tx.t("tripsDeleteConfirm")) },
            confirmButton = {
                TextButton(onClick = {
                    confirmAll = false
                    store.set(Trips.STORE_KEY, Trips.serialize(emptyList()))
                    claim = null
                    trips = emptyList()
                }, modifier = Modifier.testTag("trips-delete-all-confirm")) { Text(tx.t("tripsDeleteAll"), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmAll = false }) { Text(tx.t("addCancel")) } },
        )
    }
}

/** Android's share sheet with a text (a claim's facts, the CSV). */
private fun share(context: Context, title: String, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, title).putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, title))
}
