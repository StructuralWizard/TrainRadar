package com.metranos.trainradar.nativeapp.brand

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.metranos.trainradar.R
import com.metranos.trainradar.nativeapp.ui.theme.Brand
import com.metranos.trainradar.nativeapp.ui.theme.BrandType
import com.metranos.trainradar.nativeapp.ui.theme.LocalMotion
import com.metranos.trainradar.nativeapp.ui.theme.Motion

/** The map's whole-panel states with Radi (brand step 7): none, loading, offline. */
enum class MapState { NONE, PINGING, OFFLINE }

object BrandStates {
    /** Loading only shows Radi after this long (the prompt: "loading longer than 1 s"). */
    const val PINGING_AFTER_MS = 1_000L

    /**
     * Which state the map shows: offline when the feeds fail or nothing
     * loads; pinging while loading for [PINGING_AFTER_MS] or more.
     */
    fun mapState(loading: Boolean, offline: Boolean, failed: Boolean, loadingForMs: Long): MapState = when {
        offline || failed -> MapState.OFFLINE
        loading && loadingForMs >= PINGING_AFTER_MS -> MapState.PINGING
        else -> MapState.NONE
    }

    /** Radi's drawing for a state: the `_blue` ones, on Radar Blue panels in light and dark. */
    @DrawableRes
    fun drawing(state: MapState): Int = when (state) {
        MapState.OFFLINE -> R.drawable.radi_offline_blue
        else -> R.drawable.radi_pinging_blue
    }
}

/**
 * Radi pops in (0.6 → 1.08 → 1); with "Remove animations" he is just
 * there. Decorative: the state's text says it.
 */
@Composable
fun PoppingRadi(@DrawableRes drawing: Int, size: Dp, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    val scale = remember { Animatable(if (motion.reduced) 1f else Motion.POP_FROM) }
    LaunchedEffect(drawing) { if (!motion.reduced) scale.animateTo(1f, motion.pop()) }
    Image(
        painterResource(drawing),
        contentDescription = null,
        modifier = modifier.size(size).graphicsLayer { scaleX = scale.value; scaleY = scale.value },
    )
}

/**
 * A Radar Blue panel with Radi and one line (brand step 7). Pinging: a
 * ring grows from his antenna and fades, every 1.2 s, while animations
 * are on.
 */
@Composable
fun RadiPanel(state: MapState, text: String, modifier: Modifier = Modifier, compact: Boolean = false) {
    if (state == MapState.NONE) return
    val tag = if (state == MapState.PINGING) "radi-pinging" else "radi-offline"
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = Brand.RadarBlue,
        modifier = modifier.testTag(tag).semantics(mergeDescendants = true) {},
    ) {
        val radi = if (compact) 56.dp else 120.dp
        val body: @Composable () -> Unit = {
            Box {
                PoppingRadi(BrandStates.drawing(state), radi)
                if (state == MapState.PINGING) AntennaPing(Modifier.matchParentSize())
            }
        }
        if (compact) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                body()
                Text(text, style = BrandType.tile, color = Color.White, modifier = Modifier.weight(1f))
            }
        } else {
            Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                body()
                Text(text, style = BrandType.tile, color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
            }
        }
    }
}

/** The ping from Radi's antenna tip (60, 26 in his 168 × 154 drawing, origin −24, −4). */
@Composable
private fun AntennaPing(modifier: Modifier) {
    val motion = LocalMotion.current
    if (!motion.loops) return
    val t = rememberInfiniteTransition(label = "ping")
    val phase = t.animateFloat(0f, 1f, motion.ping(), label = "phase")
    Canvas(modifier) {
        val c = Offset(size.width * (60f + 24f) / 168f, size.height * (26f + 4f) / 154f)
        val p = phase.value
        drawCircle(
            Brand.SignalGreen.copy(alpha = 1f - p),
            radius = size.width * 0.12f * Motion.PING_SCALE * p,
            center = c,
            style = Stroke(width = 3.dp.toPx()),
        )
    }
}

/** A tile of the search panel (brand step 4): white on Radar Blue, Nunito. */
@Composable
fun SearchTile(label: String, tag: String, index: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    val scale = remember { Animatable(if (motion.reduced) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (motion.reduced) return@LaunchedEffect
        kotlinx.coroutines.delay(motion.staggerDelayMs(index).toLong())
        scale.snapTo(Motion.POP_FROM)
        scale.animateTo(1f, motion.pop())
    }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Color.White.copy(alpha = 0.14f),
        modifier = modifier.graphicsLayer { scaleX = scale.value; scaleY = scale.value }.clickable(onClick = onClick).testTag(tag),
    ) {
        Text(label, style = BrandType.tile, color = Color.White, textAlign = TextAlign.Center, maxLines = 1, softWrap = false, modifier = Modifier.padding(horizontal = 14.dp, vertical = 16.dp))
    }
}

/**
 * The empty search (brand step 4): mode tiles (Trains, Stations, Nearby
 * now; Notices, A → B and Buses come with their steps), then Radi and a
 * hint of what to type.
 */
@Composable
fun SearchStart(
    tiles: List<Pair<String, () -> Unit>>,
    hint: String,
    modifier: Modifier = Modifier,
    /** More under the hint (the favourites, step N4). */
    below: @Composable () -> Unit = {},
) {
    Surface(shape = RoundedCornerShape(20.dp), color = Brand.RadarBlue, modifier = modifier.fillMaxWidth().testTag("search-start")) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            // Each tile as wide as its word; the row scrolls sideways on a narrow
            // phone (five tiles in 360 dp broke the words in two).
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                tiles.forEachIndexed { i, (label, onClick) ->
                    SearchTile(label, "search-tile-$i", i, onClick, Modifier)
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PoppingRadi(R.drawable.radi_hello_blue, 72.dp)
                Text(hint, style = BrandType.tile, color = Color.White, modifier = Modifier.weight(1f).testTag("search-hint"))
            }
            below()
        }
    }
}
