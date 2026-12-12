package com.metranos.trainradar.nativeapp.pro

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.metranos.trainradar.R
import com.metranos.trainradar.nativeapp.text.WebTexts
import com.metranos.trainradar.nativeapp.ui.theme.Brand
import com.metranos.trainradar.nativeapp.ui.theme.BrandType
import com.metranos.trainradar.nativeapp.ui.theme.LocalMotion
import com.metranos.trainradar.nativeapp.ui.theme.Motion
import com.metranos.trainradar.nativeapp.ui.theme.TextButton
import com.metranos.trainradar.nativeapp.ui.theme.accentTextColor

/** What the Pro screen's buttons do. */
class ProActions(
    val onBack: () -> Unit,
    val onBuy: (String) -> Unit,
    val onRestore: () -> Unit,
    val onManage: () -> Unit,
)

/**
 * TrainRadar Pro (web/js/ui.js settingsPanel's Pro part, on the brand): the
 * Navy Pro banner with Radi, Pro's state, what it includes ([feature], the
 * one a gated screen asked for, first), the two ways to buy, restore and
 * manage, and tips. When Pro comes on here, Radi cheers (`radi_yay_blue`,
 * the brand's pop; a short fade with "Remove animations").
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProScreen(state: ProState, tx: WebTexts, feature: ProFeature?, actions: ProActions) {
    var confirmLifetime by rememberSaveable { mutableStateOf(false) }
    val life = state.lifetime?.takeIf { it.canBuy && state.entitlement.state != EntitlementState.LIFETIME }
    val sub = state.subscription
    val buyLifetime = { if (state.entitlement.state == EntitlementState.ACTIVE) confirmLifetime = true else actions.onBuy(life!!.product.id) }

    Surface(Modifier.fillMaxSize().testTag("pro-screen"), color = MaterialTheme.colorScheme.background) {
        // The status bar keeps the banner's navy behind its white icons while the rest scrolls.
        Column(Modifier.fillMaxSize().background(Brand.Navy).statusBarsPadding().background(MaterialTheme.colorScheme.background).verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            Banner(state, tx, actions.onBack)
            Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    tx.t(stateKey(state.entitlement.state)),
                    Modifier.testTag("pro-state"),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = if (state.pro) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (state.pro) accentTextColor() else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (state.pending && !state.pro) Note(tx.t("proPending"), Modifier.testTag("pro-pending"))

                Text(tx.t("proIncludes"), style = MaterialTheme.typography.bodyMedium)
                Features(tx, feature)
                if (state.pro) Muted(tx.t("proInMore"))
                Muted(tx.t("proSoon"))

                if (!state.pro) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (sub?.canBuy == true) {
                            Button(onClick = { actions.onBuy(sub.product.id) }, Modifier.testTag("pro-buy")) {
                                Text(tx.t("proBuy", "price" to (sub.price ?: "")))
                            }
                        }
                        if (life != null) {
                            Button(onClick = buyLifetime, Modifier.testTag("pro-buy-lifetime")) {
                                Text(tx.t("proBuyLifetime", "price" to (life.price ?: "")))
                            }
                        }
                    }
                    if (sub?.canBuy != true && life == null) {
                        Muted(if (state.catalogue == null) tx.t("proLoading") else tx.t("proUnavailable"), Modifier.testTag("pro-loading"))
                    }
                    Muted(tx.t("proTerms"))
                    if (life != null) Muted(tx.t("proLifetimeNote"))
                } else if (life != null && state.entitlement.state == EntitlementState.ACTIVE) {
                    OutlinedButton(onClick = buyLifetime, Modifier.testTag("pro-buy-lifetime")) {
                        Text(tx.t("proBuyLifetime", "price" to (life.price ?: "")))
                    }
                    Muted("${tx.t("proLifetimeNote")} ${tx.t("proLifetimeHasSub")}")
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = actions.onRestore, Modifier.testTag("pro-restore")) { Text(tx.t("proRestore")) }
                    if (state.pro && state.entitlement.state != EntitlementState.LIFETIME) {
                        OutlinedButton(onClick = actions.onManage, Modifier.testTag("pro-manage")) { Text(tx.t("proManage")) }
                    }
                }

                if (state.tips.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text(tx.t("tipsTitle"), style = MaterialTheme.typography.headlineSmall)
                    Text(tx.t("tipsText"), style = MaterialTheme.typography.bodyMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        state.tips.forEach { t ->
                            OutlinedButton(onClick = { actions.onBuy(t.product.id) }, Modifier.testTag("pro-tip")) {
                                Text("${tx.t(tipKey(t.product))} · ${t.price ?: ""}")
                            }
                        }
                    }
                }

                state.message?.let { m ->
                    val text = when (m) {
                        ProMessage.Thanks -> tx.t("proThanks")
                        ProMessage.TipThanks -> tx.t("tipThanks")
                        ProMessage.Unavailable -> tx.t("proUnavailable")
                        is ProMessage.Error -> tx.t("proError", "error" to m.why)
                    }
                    Note(text, Modifier.testTag("pro-message"))
                }
            }
        }
    }

    if (confirmLifetime && life != null) {
        AlertDialog(
            onDismissRequest = { confirmLifetime = false },
            text = { Text(tx.t("proLifetimeHasSub")) },
            confirmButton = {
                TextButton(onClick = {
                    confirmLifetime = false
                    actions.onBuy(life.product.id)
                }) { Text(tx.t("proBuyLifetime", "price" to (life.price ?: ""))) }
            },
            dismissButton = { TextButton(onClick = { confirmLifetime = false }) { Text(tx.t("close")) } },
        )
    }
}

/** The web's text for a state: `proState_active`… */
internal fun stateKey(s: EntitlementState) = "proState_" + s.key

/** A tip's name: `tip_tip_small`… */
internal fun tipKey(p: ProProduct) = "tip_" + p.id

/** The Navy Pro banner: back, the title, Radi (waving; cheering once Pro is on). */
@Composable
private fun Banner(state: ProState, tx: WebTexts, onBack: () -> Unit) {
    Box(Modifier.fillMaxWidth().background(Brand.Navy).padding(bottom = 20.dp)) {
        IconButton(onClick = onBack, Modifier.padding(4.dp).testTag("pro-back")) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = tx.t("close"), tint = Color.White)
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 52.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("TrainRadar Pro", Modifier.weight(1f), style = BrandType.screenTitle, color = Color.White)
            Radi(state.pro, state.unlocked)
        }
    }
}

/**
 * Radi on the banner: hello before Pro, yay with it. Pro coming on here
 * ([unlocked]) pops Radi in (0.6 → 1.08 → 1); with "Remove animations" it
 * fades in within 80 ms instead.
 */
@Composable
private fun Radi(pro: Boolean, unlocked: Boolean) {
    val motion = LocalMotion.current
    val scale = remember { Animatable(1f) }
    val alpha = remember { Animatable(1f) }
    LaunchedEffect(unlocked) {
        if (!unlocked) return@LaunchedEffect
        if (motion.reduced) {
            alpha.snapTo(0f)
            alpha.animateTo(1f, motion.quick())
        } else {
            scale.snapTo(Motion.POP_FROM)
            scale.animateTo(1f, motion.pop())
        }
    }
    Image(
        painterResource(if (pro) R.drawable.radi_yay_blue else R.drawable.radi_hello_blue),
        contentDescription = null, // decorative: the state is said in words below
        modifier = Modifier
            .size(96.dp)
            .testTag(if (pro) "pro-radi-yay" else "pro-radi")
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
                this.alpha = alpha.value
            },
    )
}

/** The features, the one a gated screen asked for first and in bold. */
@Composable
private fun Features(tx: WebTexts, first: ProFeature?) {
    val order = listOfNotNull(first) + ProFeature.entries.filter { it != first }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        order.forEach { f ->
            val asked = f == first
            Row(if (asked) Modifier.testTag("pro-feature-asked") else Modifier) {
                Text("•  ", color = accentTextColor())
                Text(
                    tx.t(f.textKey),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (asked) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (asked) accentTextColor() else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

@Composable
private fun Muted(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** A message box, read out when it changes. */
@Composable
private fun Note(text: String, modifier: Modifier = Modifier) {
    Surface(
        modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Text(text, Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
    }
}
