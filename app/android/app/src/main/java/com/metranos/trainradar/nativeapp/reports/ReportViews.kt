package com.metranos.trainradar.nativeapp.reports

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.metranos.trainradar.nativeapp.text.WebTexts
import com.metranos.trainradar.nativeapp.ui.theme.TextButton

/** Reports for the train sheet: what to show and what its taps do; null where there are none (not the UK). */
class ReportHooks(
    val ui: ReportUi,
    val onShow: (tripId: String, number: String) -> Unit,
    val onHide: () -> Unit,
    val onToggle: () -> Unit,
    val onPick: (String) -> Unit,
    val onUndo: () -> Unit,
    val onDispute: (String) -> Unit,
)

val LocalReports = compositionLocalOf<ReportHooks?> { null }

/** Travellers' reports on a train's sheet (sheetui.js: the counts, "Tell other travellers", the kinds, the message). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReportSection(tripId: String, number: String, tx: WebTexts) {
    val h = LocalReports.current ?: return
    DisposableEffect(tripId) {
        h.onShow(tripId, number)
        onDispose { h.onHide() }
    }
    val ui = h.ui
    if (ui.tripId != tripId) return
    Column(Modifier.fillMaxWidth().padding(end = 12.dp).testTag("report-section")) {
        for (c in ui.counts) {
            Text("⚠ ${c.text}", Modifier.padding(top = 6.dp).testTag("report-count"), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
            c.trust?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (c.canDispute) TextButton(onClick = { h.onDispute(c.kind) }, modifier = Modifier.testTag("report-dispute")) { Text(tx.t("reportDispute")) }
        }
        if (ui.counts.isNotEmpty()) {
            Text(tx.t("reportDisclaimer") + " " + tx.t("reportEmergency"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (ui.canReport) {
            AssistChip(onClick = h.onToggle, label = { Text(tx.t("reportChip")) }, modifier = Modifier.testTag("report-btn"))
        }
        if (ui.open) {
            Text(tx.t("reportPick"), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (k in ui.kinds) {
                    AssistChip(onClick = { h.onPick(k) }, enabled = !ui.busy, label = { Text(tx.t("reportKind_$k")) }, modifier = Modifier.testTag("report-kind-$k"))
                }
            }
            Text(tx.t("reportEmergency"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (ui.msg.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(ui.msg, Modifier.weight(1f).padding(top = 6.dp).testTag("report-msg"), style = MaterialTheme.typography.bodySmall)
                if (ui.canUndo) TextButton(onClick = h.onUndo, modifier = Modifier.testTag("report-undo")) { Text(tx.t("reportUndo")) }
            }
        }
    }
}

/**
 * The consent screen (Google Play's prominent disclosure): its own screen,
 * nothing pre-chosen, shown before any location is taken or anything sent.
 */
@Composable
fun ReportsConsent(tx: WebTexts, privacyUrl: String?, onAnswer: (Boolean) -> Unit, onLink: (String) -> Unit) {
    Dialog(onDismissRequest = { onAnswer(false) }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().testTag("reports-consent")) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(tx.t("reportsTitle"), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
                Text(tx.t("reportsIntro"))
                Text(tx.t("reportsWhat"))
                Text(tx.t("reportsWhy"))
                Text(tx.t("reportsKeep"))
                Text(tx.t("reportsRules"))
                if (privacyUrl != null) TextButton(onClick = { onLink(privacyUrl) }) { Text(tx.t("reportsPrivacy")) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = { onAnswer(false) }, modifier = Modifier.weight(1f).testTag("consent-no")) { Text(tx.t("reportsDecline")) }
                    Button(onClick = { onAnswer(true) }, modifier = Modifier.weight(1f).testTag("consent-yes")) { Text(tx.t("reportsAccept")) }
                }
            }
        }
    }
}
