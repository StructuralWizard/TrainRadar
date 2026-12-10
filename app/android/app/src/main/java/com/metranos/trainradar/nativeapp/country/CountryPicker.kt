package com.metranos.trainradar.nativeapp.country

import android.os.Bundle
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.MapView
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.MarkerOptions
import com.metranos.trainradar.R
import com.metranos.trainradar.nativeapp.ui.theme.Brand
import com.metranos.trainradar.nativeapp.ui.theme.BrandType
import com.metranos.trainradar.nativeapp.ui.theme.LocalMotion
import kotlinx.coroutines.delay

/** One country in the picker. */
data class CountryRow(val code: String, val name: String, val current: Boolean)

/** What the picker shows: the countries in order, and the current country's areas. */
data class PickerUi(
    val rows: List<CountryRow>,
    val current: String,
    /** "All of Spain", "All of Great Britain"… */
    val allLabel: String,
    /** The current country's areas (Spain: its Cercanías núcleos). */
    val areas: List<CountryArea> = emptyList(),
    /** Spain's communities and provinces. */
    val groups: List<AreaGroup> = emptyList(),
    /** The area chosen last, or null: the whole country. */
    val area: String? = null,
    /** The overview's figures by country (world.json), when read. */
    val summaries: Map<String, CountrySummary> = emptyMap(),
) {
    val hasAreas: Boolean get() = areas.isNotEmpty() || groups.isNotEmpty()

    /** The chosen area's name, or "All of …". */
    fun areaLabel(): String = area?.let { a -> (areas + groups.flatMap { it.areas }).firstOrNull { it.code == a }?.name } ?: allLabel
}

/** The picker's two views. */
enum class PickerMode { LIST, MAP }

/** Each country's Radi (its flag beside a landmark); Radi waving for any country added later. */
@DrawableRes
fun radiFor(code: String): Int = when (code) {
    "es" -> R.drawable.radi_country_es
    "uk" -> R.drawable.radi_country_uk
    "ie" -> R.drawable.radi_country_ie
    "fr" -> R.drawable.radi_country_fr
    "lu" -> R.drawable.radi_country_lu
    "fi" -> R.drawable.radi_country_fi
    "no" -> R.drawable.radi_country_no
    "nl" -> R.drawable.radi_country_nl
    "sk" -> R.drawable.radi_country_sk
    "ee" -> R.drawable.radi_country_ee
    "ch" -> R.drawable.radi_country_ch
    "se" -> R.drawable.radi_country_se
    "pl" -> R.drawable.radi_country_pl
    "at" -> R.drawable.radi_country_at
    "cz" -> R.drawable.radi_country_cz
    "it" -> R.drawable.radi_country_it
    "dk" -> R.drawable.radi_country_dk
    "hu" -> R.drawable.radi_country_hu
    "de" -> R.drawable.radi_country_de
    "be" -> R.drawable.radi_country_be
    "au" -> R.drawable.radi_country_au
    "nz" -> R.drawable.radi_country_nz
    "sg" -> R.drawable.radi_country_sg
    "pt" -> R.drawable.radi_country_pt
    "jp" -> R.drawable.radi_country_jp
    "tw" -> R.drawable.radi_country_tw
    else -> R.drawable.radi_hello_blue
}

/**
 * The country picker (brand step 6; web: the networks sheet's country and
 * area drop-downs and the website's overview): full-screen Radar Blue, Radi
 * in the header, LIST / MAP. LIST has a row per country with its own Radi,
 * the current one first with its areas under it; MAP is every country on
 * the map, a tap shows its figures and "Go to …". Rows come in staggered
 * (LocalMotion: none with "Remove animations").
 */
@Composable
fun CountryPicker(
    ui: PickerUi,
    tx: CountryTexts,
    mapAvailable: Boolean,
    onCountry: (String) -> Unit,
    onArea: (CountryArea?) -> Unit,
    onClose: () -> Unit,
    nowMs: Long = System.currentTimeMillis(),
) {
    var mode by remember { mutableStateOf(PickerMode.LIST) }
    Column(Modifier.fillMaxSize().background(Brand.RadarBlue).statusBarsPadding().navigationBarsPadding().testTag("country-picker")) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose, modifier = Modifier.testTag("country-close")) {
                Icon(Icons.Filled.Close, contentDescription = tx.t("close"), tint = Color.White)
            }
            Spacer(Modifier.weight(1f))
            // Radi with the globe is still to be drawn: Radi waving meanwhile.
            Image(painterResource(R.drawable.radi_hello_blue), contentDescription = null, modifier = Modifier.height(72.dp))
        }
        Text(
            tx.title,
            style = BrandType.screenTitle,
            color = Color.White,
            modifier = Modifier.padding(horizontal = 20.dp).semantics { heading() },
        )
        Spacer(Modifier.size(12.dp))
        if (mapAvailable) {
            ModeToggle(mode, tx) { mode = it }
            Spacer(Modifier.size(12.dp))
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (mode == PickerMode.MAP && mapAvailable) {
                OverviewMap(ui, tx, nowMs, onCountry)
            } else {
                CountryList(ui, tx, onCountry, onArea)
            }
        }
    }
}

/** LIST / MAP, white on blue. */
@Composable
private fun ModeToggle(mode: PickerMode, tx: CountryTexts, onMode: (PickerMode) -> Unit) {
    val motion = LocalMotion.current
    Row(
        Modifier.padding(horizontal = 20.dp).border(1.5.dp, Color.White, RoundedCornerShape(50)).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        for ((m, label) in listOf(PickerMode.LIST to tx.list, PickerMode.MAP to tx.map)) {
            val on = m == mode
            val fill = remember { Animatable(if (on) 1f else 0f) }
            LaunchedEffect(on) { fill.animateTo(if (on) 1f else 0f, motion.quick()) }
            Box(
                Modifier
                    .background(Color.White.copy(alpha = fill.value), RoundedCornerShape(50))
                    .semantics { selected = on }
                    .clickable(role = Role.Tab) { onMode(m) }
                    .padding(horizontal = 18.dp, vertical = 8.dp)
                    .testTag("country-mode-${m.name.lowercase()}"),
            ) {
                Text(label.uppercase(), style = BrandType.tile, color = if (on) Brand.RadarBlue else Color.White)
            }
        }
    }
}

/** What the list holds, in order: countries, and under the current one (open) its areas. */
private sealed interface Item {
    val key: String

    data class Country(val row: CountryRow) : Item {
        override val key get() = "c-${row.code}"
    }

    data object Search : Item {
        override val key get() = "search"
    }

    data class Heading(val label: String) : Item {
        override val key get() = "h-$label"
    }

    /** An area; null: the whole country. */
    data class Area(val area: CountryArea?, val label: String, val chosen: Boolean) : Item {
        override val key get() = "a-${area?.code ?: "all"}"
    }
}

@Composable
private fun CountryList(ui: PickerUi, tx: CountryTexts, onCountry: (String) -> Unit, onArea: (CountryArea?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val items = remember(ui, open, query) {
        val out = ArrayList<Item>()
        for (r in ui.rows) {
            out += Item.Country(r)
            if (!r.current || !open || !ui.hasAreas) continue
            val all = ui.areas.size + ui.groups.sumOf { it.areas.size }
            if (all > 8) out += Item.Search
            if (query.isBlank()) out += Item.Area(null, ui.allLabel, ui.area == null)
            val areas = Areas.filter(ui.areas, query)
            if (areas.isNotEmpty()) {
                out += Item.Heading(tx.t(if (r.code == "es") "netGroup" else "netAreas"))
                areas.forEach { out += Item.Area(it, it.name, it.code == ui.area) }
            }
            for (g in ui.groups) {
                val shown = Areas.filter(g.areas, query)
                if (shown.isEmpty()) continue
                out += Item.Heading(tx.t(g.labelKey))
                shown.forEach { out += Item.Area(it, it.name, it.code == ui.area) }
            }
        }
        out
    }
    LazyColumn(Modifier.fillMaxSize().testTag("country-list")) {
        itemsIndexed(items, key = { _, it -> it.key }) { i, item ->
            Staggered(i) {
                when (item) {
                    is Item.Country -> CountryRowView(
                        item.row,
                        areaLabel = if (item.row.current && ui.hasAreas) ui.areaLabel() else null,
                        open = open,
                        tx = tx,
                    ) {
                        if (item.row.current && ui.hasAreas) open = !open else onCountry(item.row.code)
                    }
                    Item.Search -> AreaSearch(query, tx) { query = it }
                    is Item.Heading -> Text(
                        item.label,
                        style = BrandType.tile,
                        color = Color.White,
                        modifier = Modifier.padding(start = 36.dp, top = 12.dp, bottom = 4.dp).semantics { heading() },
                    )
                    is Item.Area -> AreaRowView(item) { onArea(item.area) }
                }
            }
        }
    }
}

/** Brings a row in: the first [Motion.STAGGER_ITEMS] 30 ms apart; with "Remove animations", a short fade. */
@Composable
private fun Staggered(index: Int, content: @Composable () -> Unit) {
    val motion = LocalMotion.current
    val shift = with(LocalDensity.current) { 24.dp.toPx() }
    // Only the rows of the first screen come in; those scrolled to later are just there.
    val animated = index <= com.metranos.trainradar.nativeapp.ui.theme.Motion.STAGGER_ITEMS
    val p = remember { Animatable(if (animated) 0f else 1f) }
    LaunchedEffect(Unit) {
        if (!animated) return@LaunchedEffect
        delay(motion.staggerDelayMs(index).toLong())
        p.animateTo(1f, motion.base())
    }
    Box(
        Modifier.graphicsLayer {
            alpha = p.value
            translationY = if (motion.reduced) 0f else (1f - p.value) * shift
        },
    ) { content() }
}

@Composable
private fun CountryRowView(row: CountryRow, areaLabel: String?, open: Boolean, tx: CountryTexts, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = Color.White,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 5.dp)
            .semantics { selected = row.current }
            .clickable(onClick = onClick)
            .testTag("country-row-${row.code}"),
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(radiFor(row.code)), contentDescription = null, modifier = Modifier.size(width = 60.dp, height = 55.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(row.name, style = BrandType.tile, color = Brand.Ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (areaLabel != null) {
                    Text(areaLabel, color = Brand.Ink.copy(alpha = 0.7f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (row.current) {
                Icon(Icons.Filled.Check, contentDescription = null, tint = Brand.RadarBlue)
                if (areaLabel != null) {
                    Icon(
                        if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                        contentDescription = tx.t("netAreas"),
                        tint = Brand.Ink,
                    )
                }
            }
        }
    }
}

@Composable
private fun AreaRowView(item: Item.Area, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 28.dp, end = 16.dp, top = 2.dp, bottom = 2.dp)
            .background(if (item.chosen) Color.White.copy(alpha = 0.22f) else Color.Transparent, RoundedCornerShape(12.dp))
            .semantics { selected = item.chosen }
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag("country-area-${item.area?.code ?: "all"}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(item.label, color = Color.White, modifier = Modifier.weight(1f))
        if (item.chosen) Icon(Icons.Filled.Check, contentDescription = null, tint = Color.White)
    }
}

@Composable
private fun AreaSearch(query: String, tx: CountryTexts, onQuery: (String) -> Unit) {
    TextField(
        value = query,
        onValueChange = onQuery,
        placeholder = { Text(tx.t("netSearchArea")) },
        singleLine = true,
        shape = RoundedCornerShape(12.dp),
        colors = TextFieldDefaults.colors(
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            focusedContainerColor = Color.White,
            unfocusedContainerColor = Color.White,
        ),
        modifier = Modifier.fillMaxWidth().padding(start = 28.dp, end = 16.dp, top = 6.dp, bottom = 4.dp).testTag("country-area-search"),
    )
}

/** The overview (the website's "All countries"): every country on Google's map, a tap shows its figures. */
@Composable
private fun OverviewMap(ui: PickerUi, tx: CountryTexts, nowMs: Long, onCountry: (String) -> Unit) {
    var chosen by remember { mutableStateOf<String?>(null) }
    Box(Modifier.fillMaxSize()) {
        CountriesMap(ui.rows.map { it.code }, ui.current) { chosen = it }
        val c = chosen
        if (c != null) {
            val row = ui.rows.firstOrNull { it.code == c }
            if (row != null) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = Color.White,
                    shadowElevation = 4.dp,
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(16.dp).testTag("country-card"),
                ) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Image(painterResource(radiFor(c)), contentDescription = null, modifier = Modifier.size(width = 72.dp, height = 66.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(row.name, style = BrandType.tile, color = Brand.Ink)
                            for (line in overviewLines(ui.summaries[c], c, tx, nowMs)) Text(line, color = Brand.Ink.copy(alpha = 0.75f))
                            if (!row.current) {
                                Spacer(Modifier.size(6.dp))
                                Button(
                                    onClick = { onCountry(c) },
                                    colors = ButtonDefaults.buttonColors(containerColor = Brand.RadarBlue, contentColor = Color.White),
                                    modifier = Modifier.testTag("country-go"),
                                ) { Text(tx.t("goToCountry", "country" to row.name)) }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A country's figures on the overview (main.js refreshOverview): trains running by timetable, lines and stations. */
fun overviewLines(s: CountrySummary?, code: String, tx: CountryTexts, nowMs: Long): List<String> {
    s ?: return emptyList()
    val out = ArrayList<String>()
    val nf = java.text.NumberFormat.getIntegerInstance(tx.web.locale)
    Overview.scheduledNow(s, Countries.INFO[code]?.zone ?: return out, nowMs)?.let { out += tx.t("overviewRunning", "n" to nf.format(it)) }
    if (s.lines > 0 || s.stations > 0) out += tx.t("overviewNetwork", "lines" to nf.format(s.lines), "stations" to nf.format(s.stations))
    return out
}

/** Google's map, the whole world, a marker on each country (its first view's centre). */
@Composable
private fun CountriesMap(codes: List<String>, current: String, onTap: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val view = remember { MapView(context).apply { onCreate(Bundle()) } }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> view.onStart()
                Lifecycle.Event.ON_RESUME -> view.onResume()
                Lifecycle.Event.ON_PAUSE -> view.onPause()
                Lifecycle.Event.ON_STOP -> view.onStop()
                else -> {}
            }
        }
        lifecycle.addObserver(observer)
        // The picker opens over a screen already started.
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) view.onStart()
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) view.onResume()
        onDispose {
            lifecycle.removeObserver(observer)
            view.onPause()
            view.onStop()
            view.onDestroy()
        }
    }
    LaunchedEffect(codes) {
        view.getMapAsync { map ->
            map.clear()
            map.uiSettings.isMapToolbarEnabled = false
            for (c in codes) {
                val info = Countries.INFO[c] ?: continue
                val hue = if (c == current) BitmapDescriptorFactory.HUE_AZURE else BitmapDescriptorFactory.HUE_BLUE
                map.addMarker(MarkerOptions().position(LatLng(info.lat, info.lon)).icon(BitmapDescriptorFactory.defaultMarker(hue)))?.tag = c
            }
            map.setOnMarkerClickListener { m ->
                (m.tag as? String)?.let(onTap)
                true
            }
            map.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(25.0, 60.0), 1.9f))
        }
    }
    AndroidView(factory = { view }, modifier = Modifier.fillMaxSize().testTag("country-map"))
}
