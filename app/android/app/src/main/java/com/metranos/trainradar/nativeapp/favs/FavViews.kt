package com.metranos.trainradar.nativeapp.favs

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.metranos.trainradar.nativeapp.text.WebTexts
import com.metranos.trainradar.nativeapp.ui.theme.BrandType
import com.metranos.trainradar.nativeapp.ui.theme.LocalMotion
import com.metranos.trainradar.nativeapp.ui.theme.Motion
import com.metranos.trainradar.nativeapp.ui.theme.TextTones

/** Favourites for the sheets and the search: the list and what a tap on the star does; null where there are none. */
class FavHooks(
    val ui: FavUi,
    val onStation: (id: String, name: String, lon: Double, lat: Double) -> Unit,
    val onTrain: (number: String, label: String) -> Unit,
)

val LocalFavs = compositionLocalOf<FavHooks?> { null }

/**
 * The star on a sheet (web: "☆ Save" / "★ Saved"; brand step 8: it pops
 * when saved, with a haptic tick). [key]: the favourite's key.
 */
@Composable
fun FavChip(key: String, tx: WebTexts, onToggle: () -> Unit) {
    val h = LocalFavs.current ?: return
    val on = h.ui.has(key)
    val motion = LocalMotion.current
    val haptic = LocalHapticFeedback.current
    val scale = remember { Animatable(1f) }
    LaunchedEffect(on) {
        if (on && !motion.reduced && scale.value == 1f) {
            scale.snapTo(Motion.POP_FROM)
            scale.animateTo(1f, motion.pop())
        }
    }
    val state = tx.t(if (on) "favOn" else "favAdd")
    FilterChip(
        selected = on,
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onToggle()
        },
        label = { Text((if (on) "★ " else "☆ ") + state) },
        modifier = Modifier.graphicsLayer { scaleX = scale.value; scaleY = scale.value }.testTag("fav-btn").semantics { stateDescription = state },
    )
}

/** The message under the star when the free limit is reached. */
@Composable
fun FavMessage() {
    val msg = LocalFavs.current?.ui?.message ?: return
    Text(msg, Modifier.padding(top = 4.dp, end = 12.dp).testTag("fav-msg"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
}

/** The favourites under the empty search (white on Radar Blue): stations, then trains; a tap opens one. */
@Composable
fun FavRows(items: List<FavItem>, tx: WebTexts, onOpen: (FavItem) -> Unit) {
    if (items.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(top = 12.dp).testTag("fav-rows")) {
        for ((station, title) in listOf(true to "favStations", false to "favTrains")) {
            val rows = items.filter { it.station == station }
            if (rows.isEmpty()) continue
            Text(tx.t(title), style = MaterialTheme.typography.labelMedium, color = TextTones.BlueSoft)
            for (f in rows) {
                Row(Modifier.fillMaxWidth().clickable { onOpen(f) }.padding(vertical = 8.dp).testTag("fav-row")) {
                    Text("★ " + f.title, style = BrandType.tile, color = Color.White, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
