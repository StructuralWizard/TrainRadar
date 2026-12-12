package com.metranos.trainradar.nativeapp.more

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.RenderVectorGroup
import androidx.compose.ui.graphics.vector.VectorConfig
import androidx.compose.ui.graphics.vector.VectorProperty
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.metranos.trainradar.R
import com.metranos.trainradar.nativeapp.text.WebTexts
import com.metranos.trainradar.nativeapp.ui.theme.Brand
import com.metranos.trainradar.nativeapp.ui.theme.BrandType
import com.metranos.trainradar.nativeapp.ui.theme.LocalMotion
import com.metranos.trainradar.nativeapp.ui.theme.Motion
import com.metranos.trainradar.nativeapp.ui.theme.TextButton
import com.metranos.trainradar.nativeapp.ui.theme.accentTextColor
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What More's rows and buttons do; pages are the sheet's own. */
class MoreActions(
    /** A row other than a page's (Pro, left-handed, size, the preview's switch, ideas and bugs). */
    val onRow: (MoreAction) -> Unit,
    val onLang: (String) -> Unit,
    /** An https page, in the browser. */
    val onLink: (String) -> Unit,
    val onExport: () -> Unit,
    val onImport: () -> Unit,
    val onDeleteAll: () -> Unit,
    /** Travellers' reports: on or off, and "Delete my reports". */
    val onReportsToggle: () -> Unit = {},
    val onReportsForget: () -> Unit = {},
)

/**
 * More as a sheet over the map (brand step 5): it comes up with the sheet
 * spring, the scrim fades in; a drag down, a tap on the scrim or Back closes
 * it (Back first returns from a page).
 */
@Composable
fun MoreSheet(
    ui: MoreUi,
    tx: WebTexts,
    actions: MoreActions,
    onDismiss: () -> Unit,
    langName: (String) -> String,
    proCard: (@Composable (pro: Boolean, onOpen: () -> Unit) -> Unit)? = null,
) {
    val motion = LocalMotion.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    var page by remember { mutableStateOf(MorePage.MAIN) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val height = with(density) { maxHeight.toPx() }
        val offset = remember { Animatable(height) }
        val scrim = remember { Animatable(0f) }
        var closing by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            launch { scrim.animateTo(1f, motion.base()) }
            offset.animateTo(0f, motion.sheet())
        }
        val close: () -> Unit = {
            if (!closing) {
                closing = true
                scope.launch {
                    launch { scrim.animateTo(0f, motion.quick()) }
                    offset.animateTo(height, motion.base())
                    onDismiss()
                }
            }
        }
        BackHandler { if (page != MorePage.MAIN) page = MorePage.MAIN else close() }
        Box(
            Modifier.fillMaxSize()
                .graphicsLayer { alpha = scrim.value }
                .background(Color.Black.copy(alpha = 0.4f))
                .clickable(onClickLabel = tx.t("close"), onClick = close)
                .testTag("more-scrim"),
        )
        Surface(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .statusBarsPadding().padding(top = 24.dp)
                .graphicsLayer { translationY = offset.value.coerceAtLeast(-24f) }
                .draggable(
                    orientation = Orientation.Vertical,
                    state = rememberDraggableState { d -> scope.launch { offset.snapTo((offset.value + d).coerceAtLeast(0f)) } },
                    onDragStopped = { v ->
                        if (offset.value > height * 0.2f || v > 1500f) close()
                        else scope.launch { offset.animateTo(0f, motion.sheet()) }
                    },
                )
                .testTag("more-sheet"),
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            color = MaterialTheme.colorScheme.surface,
        ) {
            MoreContent(ui, tx, actions, page, { page = it }, langName, proCard)
        }
    }
}

/** The sheet's content: the blue header, then the page. */
@Composable
fun MoreContent(
    ui: MoreUi,
    tx: WebTexts,
    actions: MoreActions,
    page: MorePage,
    onPage: (MorePage) -> Unit,
    langName: (String) -> String,
    proCard: (@Composable (pro: Boolean, onOpen: () -> Unit) -> Unit)? = null,
) {
    Column(Modifier.fillMaxWidth()) {
        MoreHeader(
            title = MoreModel.title(tx, page),
            line = if (page == MorePage.MAIN) MoreModel.headerLine(tx, ui) else null,
            back = if (page == MorePage.MAIN) null else ({ onPage(MorePage.MAIN) }),
            backLabel = tx.t("moreTitle"),
        )
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp),
        ) {
            when (page) {
                MorePage.MAIN -> MainPage(ui, tx, actions, onPage, proCard)
                MorePage.LANGS -> LangsPage(ui.settings.lang, langName, actions.onLang)
                MorePage.SETTINGS -> SettingsPage(ui, tx, actions)
                MorePage.ABOUT -> AboutPage(ui, tx, actions.onLink)
            }
        }
    }
}

/** Radar Blue, Radi waving, the greeting and the live trains (dark too: blue screens stay blue). */
@Composable
private fun MoreHeader(title: String, line: String?, back: (() -> Unit)?, backLabel: String) {
    Row(
        Modifier.fillMaxWidth().background(Brand.RadarBlue).padding(start = 8.dp, end = 16.dp, top = 12.dp, bottom = 12.dp)
            .testTag("more-header"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (back != null) {
            IconButton(onClick = back, modifier = Modifier.testTag("more-back")) {
                Icon(MoreIcons.chevronLeft, contentDescription = backLabel, tint = Color.White)
            }
        } else {
            Spacer(Modifier.width(8.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = BrandType.screenTitle.copy(fontSize = BrandType.tile.fontSize * 1.5f),
                color = Color.White,
                modifier = Modifier.semantics { heading() }.testTag("more-title"),
            )
            if (line != null) Text(line, style = MaterialTheme.typography.bodyMedium, color = Color.White, modifier = Modifier.testTag("more-live"))
        }
        RadiWaving(Modifier.size(84.dp, 77.dp))
    }
}

/**
 * Radi saying hello (`radi_hello_blue`): pops in, waves its arm (the
 * `arm_wave` group, −8° → 18°, four times) and stops. Decorative: no
 * description. With "Remove animations": still.
 */
@Composable
fun RadiWaving(modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    val vector = ImageVector.vectorResource(R.drawable.radi_hello_blue)
    val angle = remember { Animatable(0f) }
    val scale = remember { Animatable(if (motion.reduced) 1f else Motion.POP_FROM) }
    LaunchedEffect(motion.reduced) {
        if (motion.reduced) {
            scale.snapTo(1f)
            angle.snapTo(0f)
            return@LaunchedEffect
        }
        launch { scale.animateTo(1f, motion.pop()) }
        delay(Motion.POP_MS.toLong())
        repeat(WAVES) {
            angle.animateTo(WAVE_TO, tween(WAVE_MS, easing = FastOutSlowInEasing))
            angle.animateTo(WAVE_FROM, tween(WAVE_MS, easing = FastOutSlowInEasing))
        }
        angle.animateTo(0f, tween(WAVE_MS, easing = FastOutSlowInEasing))
    }
    val arm = object : VectorConfig {
        @Suppress("UNCHECKED_CAST")
        override fun <T> getOrDefault(property: VectorProperty<T>, defaultValue: T): T = when (property) {
            is VectorProperty.Rotation -> angle.value as T
            // The shoulder, where the arm meets the body (radi_hello.svg).
            is VectorProperty.PivotX -> 102f as T
            is VectorProperty.PivotY -> 94f as T
            else -> defaultValue
        }
    }
    val painter = rememberVectorPainter(
        defaultWidth = vector.defaultWidth,
        defaultHeight = vector.defaultHeight,
        viewportWidth = vector.viewportWidth,
        viewportHeight = vector.viewportHeight,
        name = vector.name,
        tintColor = vector.tintColor,
        tintBlendMode = vector.tintBlendMode,
        autoMirror = vector.autoMirror,
    ) { _, _ -> RenderVectorGroup(vector.root, mapOf("arm_wave" to arm)) }
    Image(
        painter,
        contentDescription = null,
        modifier = modifier.graphicsLayer {
            scaleX = scale.value
            scaleY = scale.value
        }.testTag("more-radi"),
    )
}

private const val WAVES = 4
private const val WAVE_MS = 240
private const val WAVE_FROM = -8f
private const val WAVE_TO = 18f

/** Item [index] of a list coming in: after its stagger, a fade and a short rise (only the fade with "Remove animations"). */
@Composable
private fun Staggered(index: Int, content: @Composable () -> Unit) {
    val motion = LocalMotion.current
    val shown = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(motion.staggerDelayMs(index).toLong())
        shown.animateTo(1f, motion.base())
    }
    val rise = with(LocalDensity.current) { if (motion.reduced) 0f else 12.dp.toPx() }
    Box(Modifier.graphicsLayer {
        alpha = shown.value
        translationY = (1f - shown.value) * rise
    }) { content() }
}

private fun iconFor(a: MoreAction): Pair<ImageVector, Color> = when (a) {
    MoreAction.PRO -> MoreIcons.star to Brand.Navy
    MoreAction.TRIPS -> MoreIcons.suitcase to Color(0xFF9333EA)
    MoreAction.ALERTS -> MoreIcons.bell to Color(0xFFB91C1C)
    MoreAction.WIDGET -> MoreIcons.chart to Color(0xFF0E7490)
    MoreAction.REPLAY -> MoreIcons.replay to Color(0xFF4338CA)
    MoreAction.LANGUAGE -> MoreIcons.globe to Brand.RadarBlue
    MoreAction.SETTINGS -> MoreIcons.settings to Color(0xFF475569)
    MoreAction.DOWNLOADS -> MoreIcons.map to Color(0xFF0369A1)
    MoreAction.LEFTY -> MoreIcons.swap to Color(0xFF7C3AED)
    MoreAction.TRAIN_SIZE -> MoreIcons.train to Color(0xFF0D9488)
    MoreAction.ABOUT -> MoreIcons.info to Brand.NightLine
    MoreAction.FEEDBACK -> MoreIcons.message to Color(0xFFB45309)
}

@Composable
private fun MainPage(
    ui: MoreUi,
    tx: WebTexts,
    actions: MoreActions,
    onPage: (MorePage) -> Unit,
    proCard: (@Composable (pro: Boolean, onOpen: () -> Unit) -> Unit)?,
) {
    val rows = MoreModel.rows(tx, ui)
    var i = 0
    for (row in rows) {
        if (row.action == MoreAction.PRO && proCard != null) {
            Staggered(i++) { proCard(ui.pro == true) { actions.onRow(MoreAction.PRO) } }
            continue
        }
        Staggered(i++) {
            MoreRowView(row) {
                when (row.action) {
                    MoreAction.LANGUAGE -> onPage(MorePage.LANGS)
                    MoreAction.SETTINGS -> onPage(MorePage.SETTINGS)
                    MoreAction.ABOUT -> onPage(MorePage.ABOUT)
                    else -> actions.onRow(row.action)
                }
            }
        }
    }
}

/** A row: its coloured rounded-square icon, label, value or switch, chevron or ↗. */
@Composable
private fun MoreRowView(row: MoreRow, onClick: () -> Unit) {
    val base = Modifier.fillMaxWidth().heightIn(min = 56.dp)
    val tap = if (row.on != null) {
        base.toggleable(value = row.on, role = Role.Switch, onValueChange = { onClick() })
    } else {
        base.clickable(role = Role.Button, onClick = onClick)
    }
    Row(
        tap.padding(horizontal = 16.dp, vertical = 8.dp).testTag(row.tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        val (icon, colour) = iconFor(row.action)
        Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(colour), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(row.label, style = MaterialTheme.typography.bodyLarge)
            if (row.sub != null) Text(row.sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        when {
            row.on != null -> Switch(checked = row.on, onCheckedChange = null)
            else -> {
                if (row.value.isNotEmpty()) {
                    Text(row.value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(
                    if (row.external) MoreIcons.arrowUpRight else MoreIcons.chevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/** Every language, each in its own words (web renderLangs). */
@Composable
private fun LangsPage(current: String, langName: (String) -> String, onLang: (String) -> Unit) {
    MoreSettings.LANGS.forEachIndexed { i, code ->
        Staggered(i) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp)
                    .selectable(selected = code == current, role = Role.RadioButton, onClick = { onLang(code) })
                    .padding(horizontal = 24.dp, vertical = 8.dp).testTag("lang-$code"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(langName(code), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                if (code == current) Text("✓", style = MaterialTheme.typography.bodyLarge, color = accentTextColor())
            }
        }
    }
}

@Composable
private fun Heading(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 6.dp).semantics { heading() },
    )
}

@Composable
private fun Para(text: String, muted: Boolean = false, tag: String? = null) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp).let { if (tag != null) it.testTag(tag) else it },
    )
}

/** Settings and backup (web settingsPanel without Pro, which N5 brings). */
@Composable
private fun SettingsPage(ui: MoreUi, tx: WebTexts, actions: MoreActions) {
    var confirm by remember { mutableStateOf(false) }
    // Travellers' reports (the UK): on or off, which withdraws consent as
    // easily as it was given, and deleting this phone's reports.
    if (ui.reports != null) {
        Heading(tx.t("reportsTitle"))
        Para(tx.t("reportsSetting"))
        Text(
            tx.t(if (ui.reports) "reportsStateOn" else "reportsStateOff"),
            Modifier.padding(horizontal = 24.dp).testTag("reports-state"),
            style = MaterialTheme.typography.bodyMedium,
            color = if (ui.reports) accentTextColor() else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = actions.onReportsToggle, modifier = Modifier.testTag("reports-toggle")) { Text(tx.t(if (ui.reports) "reportsTurnOff" else "reportsTurnOn")) }
            OutlinedButton(onClick = actions.onReportsForget, modifier = Modifier.testTag("reports-forget")) { Text(tx.t("reportsForget")) }
        }
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
    }
    Heading(tx.t("backupTitle"))
    Para(tx.t("backupAuto"))
    Row(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = actions.onExport, modifier = Modifier.testTag("backup-export")) { Text(tx.t("backupExport")) }
        OutlinedButton(onClick = actions.onImport, modifier = Modifier.testTag("backup-import")) { Text(tx.t("backupImport")) }
    }
    HorizontalDivider(Modifier.padding(vertical = 12.dp))
    Button(
        onClick = { confirm = true },
        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
        modifier = Modifier.padding(horizontal = 24.dp).testTag("delete-all"),
    ) { Text(tx.t("deleteAll")) }
    if (ui.message != null) {
        Surface(
            color = MaterialTheme.colorScheme.secondaryContainer,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp).fillMaxWidth()
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }.testTag("settings-msg"),
        ) { Text(ui.message, Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium) }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            text = { Text(tx.t("deleteConfirm")) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    actions.onDeleteAll()
                }, modifier = Modifier.testTag("delete-confirm")) { Text(tx.t("deleteAll"), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(tx.t("addCancel")) } },
        )
    }
}

@Composable
private fun LinkRow(label: String, url: String, onLink: (String) -> Unit) {
    Text(
        "$label ↗",
        style = MaterialTheme.typography.bodyMedium,
        color = accentTextColor(),
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { onLink(url) }.padding(horizontal = 24.dp, vertical = 10.dp),
    )
}

/** About (web aboutPanel, Android): what it is, where the data comes from, legal pages, sources. */
@Composable
private fun AboutPage(ui: MoreUi, tx: WebTexts, onLink: (String) -> Unit) {
    val spain = ui.country == "es"
    Para(if (spain) tx.t("aboutText") else tx.t("aboutTextCountry", "country" to MoreModel.countryName(tx, ui.country)), tag = "about-text")
    if (spain) {
        Para(tx.t("feedSource", "source" to tx.t(if (ui.liveBucket) "feedLive" else "feedProxy")), muted = true)
    } else {
        // The country's sources and licences: a fixed text of the app's, with its links.
        Heading(tx.t("aboutData"))
        val link = TextLinkStyles(SpanStyle(color = accentTextColor(), textDecoration = TextDecoration.Underline))
        Text(
            AnnotatedString.fromHtml(tx.t(MoreModel.creditKey(ui.country)), linkStyles = link),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp).testTag("about-credit"),
        )
    }
    val legal = MoreModel.legalLinks(tx, ui.site)
    if (legal.isNotEmpty()) {
        Heading(tx.t("legal"))
        for ((label, url) in legal) LinkRow(label, url, onLink)
    }
    if (spain) {
        Heading(tx.t("otherSources"))
        for ((key, url) in MoreModel.OFFICIAL_LINKS) LinkRow(tx.t(key), url, onLink)
    }
    Spacer(Modifier.size(8.dp))
    LinkRow(tx.t("sourceCode"), MoreModel.SOURCE_URL, onLink)
    LinkRow(tx.t("moreFeedback"), MoreModel.ISSUES_URL, onLink)
    Para(tx.t("aboutBy", "v" to ui.version), muted = true, tag = "about-version")
}
