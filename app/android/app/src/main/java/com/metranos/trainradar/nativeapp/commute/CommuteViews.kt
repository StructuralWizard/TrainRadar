package com.metranos.trainradar.nativeapp.commute

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.metranos.trainradar.nativeapp.text.WebTexts
import com.metranos.trainradar.nativeapp.ui.theme.BrandType

/** Commutes for the sheets and the search; null where there are none (the first screens' map). */
class CommuteHooks(
    val ui: CommuteUi,
    val onFrom: (CommuteStation) -> Unit,
    val onTo: (CommuteStation) -> Unit,
    /** Open a saved commute: its next trains. */
    val onOpen: (Int) -> Unit,
    val onSwap: () -> Unit,
    val onRemove: () -> Unit,
)

val LocalCommutes = compositionLocalOf<CommuteHooks?> { null }

/**
 * On a station's sheet (web: "I leave from here" / "I go here"; "✓ Origin"
 * and "✓ Destination" when it is the commute in use's end), and what there
 * is to say under them.
 */
@Composable
fun CommuteChips(station: CommuteStation, tx: WebTexts) {
    val h = LocalCommutes.current ?: return
    val s = h.ui.state
    val isFrom = s.draft?.id == station.id || (s.draft == null && s.current?.from?.id == station.id)
    val isTo = s.draft == null && s.current?.to?.id == station.id
    Column(Modifier.fillMaxWidth().padding(end = 12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(
                selected = isFrom,
                onClick = { h.onFrom(station) },
                label = { Text(tx.t(if (isFrom) "commuteIsFrom" else "commuteFrom"), maxLines = 1, softWrap = false) },
                modifier = Modifier.testTag("commute-from"),
            )
            FilterChip(
                selected = isTo,
                onClick = { h.onTo(station) },
                label = { Text(tx.t(if (isTo) "commuteIsTo" else "commuteTo"), maxLines = 1, softWrap = false) },
                modifier = Modifier.testTag("commute-to"),
            )
        }
        h.ui.message?.let {
            Text(it, Modifier.padding(top = 4.dp).testTag("commute-msg"), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/**
 * Under the search, on the blue panel (web: the Commute sheet's list): the
 * saved commutes, a tap opens one's next trains; for the one in use, Swap
 * and Delete. With none, how to add one.
 */
@Composable
fun CommuteRows(tx: WebTexts) {
    val h = LocalCommutes.current ?: return
    val s = h.ui.state
    Column(Modifier.fillMaxWidth().padding(top = 12.dp).testTag("commute-rows")) {
        Text(tx.t("commuteTitle"), style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.8f))
        if (s.list.isEmpty()) {
            Text(
                s.draft?.let { tx.t("commuteDraft", "station" to it.name) } ?: tx.t("commuteHelp"),
                Modifier.padding(vertical = 6.dp).testTag("commute-help"),
                style = MaterialTheme.typography.bodySmall,
                color = Color.White,
            )
            return@Column
        }
        s.list.forEachIndexed { i, c ->
            Row(Modifier.fillMaxWidth().clickable { h.onOpen(i) }.padding(vertical = 8.dp).testTag("commute-row"), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${c.from.name} → ${c.to.name}",
                    Modifier.weight(1f),
                    style = BrandType.tile,
                    color = Color.White,
                    fontWeight = if (i == s.active) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (s.current != null) {
            Row {
                TextButton(onClick = h.onSwap, modifier = Modifier.testTag("commute-swap")) { Text(tx.t("commuteSwap"), color = Color.White) }
                TextButton(onClick = h.onRemove, modifier = Modifier.testTag("commute-remove")) { Text(tx.t("commuteClear"), color = Color.White) }
            }
        }
        s.draft?.let {
            Text(tx.t("commuteDraft", "station" to it.name), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = Color.White)
        }
    }
}
