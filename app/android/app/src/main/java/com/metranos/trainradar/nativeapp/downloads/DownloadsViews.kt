package com.metranos.trainradar.nativeapp.downloads

import android.content.Context
import android.net.ConnectivityManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.metranos.trainradar.nativeapp.engine.CachedDataSource
import com.metranos.trainradar.nativeapp.live.Https
import com.metranos.trainradar.nativeapp.text.WebTexts
import com.metranos.trainradar.nativeapp.ui.theme.TextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** A country in the downloads list: its code, name and the site's data address (https), or "" when it can't be downloaded. */
data class PackCountry(val code: String, val name: String, val base: String)

/** A row of the list as it is drawn. */
data class PackRow(val code: String, val name: String, val detail: String, val kept: Boolean, val canGet: Boolean, val busy: Boolean)

object DownloadsUi {
    /** The list's rows: the countries kept first, then the others (web main.js renderDownloads). */
    fun rows(tx: WebTexts, countries: List<PackCountry>, list: Map<String, Pack>, pro: Boolean, busy: Map<String, Int>, nowMs: Long): List<PackRow> {
        val day = DateTimeFormatter.ofPattern("d MMM yyyy", tx.locale)
        fun date(until: String) = runCatching { LocalDate.parse(until).format(day) }.getOrDefault(until)
        return countries.sortedBy { if (it.code in list) 0 else 1 }.map { c ->
            val p = list[c.code]
            val pct = busy[c.code]
            val detail = when {
                pct != null -> tx.t("downloadsBusy", "pct" to pct)
                p == null -> ""
                Packs.stale(p.until, nowMs) -> tx.t("downloadsStale", "date" to date(p.until))
                else -> tx.t("downloadsSaved", "size" to Packs.sizeText(p.bytes), "date" to date(p.until))
            }
            PackRow(c.code, c.name, detail, kept = p != null, canGet = c.base.isNotEmpty() && Packs.canDownload(list, c.code, pro), busy = pct != null)
        }
    }
}

/**
 * Downloads (step N8), a page over More: the countries kept on the phone
 * and the others, "Download" and "Delete", "Download on Wi-Fi only", and
 * the one-country limit without Pro.
 */
@Composable
fun DownloadsDialog(countries: List<PackCountry>, pro: Boolean, tx: WebTexts, onClose: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("native-downloads", Context.MODE_PRIVATE) }
    val root = remember { File(context.filesDir, "native-data") }
    val scope = rememberCoroutineScope()
    var list by remember { mutableStateOf(Packs.readList(prefs.getString(Packs.KEY, null))) }
    var wifiOnly by remember { mutableStateOf(prefs.getString(Packs.WIFI_KEY, "1") != "0") }
    var busy by remember { mutableStateOf(mapOf<String, Int>()) }
    var message by remember { mutableStateOf<String?>(null) }
    fun save(next: Map<String, Pack>) {
        list = next
        prefs.edit().putString(Packs.KEY, Packs.writeList(next)).apply()
    }
    fun get(c: PackCountry) {
        if (c.code in busy) return
        val metered = (context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.isActiveNetworkMetered ?: false
        if (wifiOnly && metered) {
            message = tx.t("downloadsWifiWait")
            return
        }
        message = null
        busy = busy + (c.code to 0)
        scope.launch {
            val dir = CachedDataSource.dirFor(root, c.base)
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    Packs.download({ name -> Https.get(c.base + name) }, dir, System.currentTimeMillis()) { done, total ->
                        val pct = if (total > 0) (done * 100 / total).toInt() else 0
                        scope.launch { if (c.code in busy) busy = busy + (c.code to pct) }
                    }
                }
            }
            busy = busy - c.code
            result.onSuccess { save(list + (c.code to it)) }.onFailure { message = tx.t("downloadsError", "why" to (it.message ?: "network")) }
        }
    }
    fun delete(c: PackCountry) {
        scope.launch {
            withContext(Dispatchers.IO) { Packs.delete(CachedDataSource.dirFor(root, c.base)) }
            save(list - c.code)
        }
    }
    val rows = DownloadsUi.rows(tx, countries, list, pro, busy, System.currentTimeMillis())
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().testTag("native-downloads")) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tx.t("downloadsTitle"), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f).semantics { heading() })
                    IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = tx.t("close")) }
                }
                Text(tx.t("downloadsHelp"), style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tx.t("downloadsWifi"), Modifier.weight(1f))
                    Switch(wifiOnly, {
                        wifiOnly = it
                        prefs.edit().putString(Packs.WIFI_KEY, if (it) "1" else "0").apply()
                    }, Modifier.testTag("downloads-wifi"))
                }
                message?.let { Text(it, Modifier.testTag("downloads-msg"), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                PackList(rows, countries, tx, pro, onGet = ::get, onDelete = ::delete)
            }
        }
    }
}

/** The list itself (drawn from plain rows, so it can be tested without the network). */
@Composable
fun PackList(rows: List<PackRow>, countries: List<PackCountry>, tx: WebTexts, pro: Boolean, onGet: (PackCountry) -> Unit, onDelete: (PackCountry) -> Unit) {
    val by = countries.associateBy { it.code }
    val kept = rows.filter { it.kept }
    val others = rows.filter { !it.kept }
    if (kept.isNotEmpty()) Text(tx.t("downloadsOnDevice"), style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
    for (r in kept) PackRowView(r, tx, onGet = { by[r.code]?.let(onGet) }, onDelete = { by[r.code]?.let(onDelete) })
    if (others.isNotEmpty()) Text(tx.t("downloadsMore"), Modifier.padding(top = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall)
    if (!pro && kept.isNotEmpty() && others.isNotEmpty()) Text(tx.t("downloadsProNote"), Modifier.testTag("downloads-pro-note"), style = MaterialTheme.typography.bodySmall)
    for (r in others) PackRowView(r, tx, onGet = { by[r.code]?.let(onGet) }, onDelete = {})
}

@Composable
private fun PackRowView(r: PackRow, tx: WebTexts, onGet: () -> Unit, onDelete: () -> Unit) {
    Column(Modifier.fillMaxWidth().testTag("pack-${r.code}")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                Text(r.name, fontWeight = FontWeight.Bold)
                if (r.detail.isNotEmpty()) Text(r.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (r.canGet && !r.busy) TextButton(onClick = onGet, modifier = Modifier.testTag("pack-get-${r.code}")) { Text(tx.t("downloadsGet")) }
            if (r.kept && !r.busy) TextButton(onClick = onDelete, modifier = Modifier.testTag("pack-delete-${r.code}")) { Text(tx.t("downloadsDelete")) }
        }
        HorizontalDivider()
    }
}
