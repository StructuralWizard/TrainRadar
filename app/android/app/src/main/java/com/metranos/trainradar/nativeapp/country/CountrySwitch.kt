package com.metranos.trainradar.nativeapp.country

import android.app.Activity
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.metranos.trainradar.nativeapp.engine.Manifest
import com.metranos.trainradar.nativeapp.engine.gunzipIfNeeded
import com.metranos.trainradar.nativeapp.live.Https
import com.metranos.trainradar.nativeapp.search.Station
import com.metranos.trainradar.nativeapp.start.AppAssets
import com.metranos.trainradar.nativeapp.text.WebTexts
import com.metranos.trainradar.nativeapp.ui.NativeMapActivity
import com.metranos.trainradar.nativeapp.ui.NativeMapArgs
import com.metranos.trainradar.nativeapp.ui.theme.BrandTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale

/** What the map gives the picker: its country's manifest and stations once loaded, and a way to move. */
interface AreaMap {
    /** The manifest and stations, or null while they load. */
    fun areaData(): Pair<Manifest, List<Station>>?

    /** Go to a box [south, west, north, east], or, without one, a point at a Google zoom. */
    fun goTo(lat: Double, lon: Double, googleZoom: Float, box: DoubleArray?)
}

/**
 * The picker's rows and areas (main.js countryChoices, countryAreas and
 * renderNetworks' area groups), for the country [args] shows.
 */
fun pickerUi(
    args: NativeMapArgs,
    roots: CountryRoots,
    tx: CountryTexts,
    manifest: Manifest?,
    stations: List<Station>,
    places: Map<String, List<PlaceRegion>>?,
    area: String?,
    summaries: Map<String, CountrySummary> = emptyMap(),
): PickerUi {
    val code = args.country
    val list = roots.countries.ifEmpty { Countries.CODES }.let { if (code in it) it else it + code }.filter { it in Countries.INFO }
    val name = { c: String -> tx.name(c, roots.hidden) }
    val rows = Countries.ordered(list, code, name, Locale.forLanguageTag(tx.web.lang)).map { CountryRow(it, name(it), it == code) }
    val lang = tx.web.lang
    val areas = if (code == "es") Areas.of(manifest, code, "es") else Areas.withPlaces(Areas.of(manifest, code, lang), places, code, lang, stations)
    val groups = if (code == "es") Areas.spainGroups() else emptyList()
    val known = area?.takeIf { a -> areas.any { it.code == a } || groups.any { g -> g.areas.any { it.code == a } } }
    return PickerUi(rows, code, tx.t(Countries.allKey(code)), areas, groups, known, summaries)
}

/** An area's box, by its code (a núcleo, a region, "ccaa:md", "prov:28", "adm:…"). */
fun areaBox(ui: PickerUi, code: String): List<Double>? =
    (ui.areas + ui.groups.flatMap { it.areas }).firstOrNull { it.code == code }?.bbox

/**
 * The country picker on the native map (docs/plan-native-android.md, N4
 * "Networks" and brand step 6). Choosing another country stores it where
 * the WebView app reads it (CountryStore) and opens the native map again
 * with that country's arguments (CountryRoots.argsFor), as the web app
 * reloads with the other country's data; choosing an area moves the map
 * there and is remembered for the country's next visit.
 */
class CountrySwitch(
    private val activity: Activity,
    private val args: NativeMapArgs,
    private val webTexts: () -> WebTexts,
    private val store: CountryStore = CountryStore.of(activity),
) {
    var showing by mutableStateOf(false)
        private set
    private var ui by mutableStateOf<PickerUi?>(null)
    private var places: Map<String, List<PlaceRegion>>? = null
    private var summaries: Map<String, CountrySummary>? = null
    private val roots: CountryRoots = args.roots ?: CountryRoots.derive(args)

    fun open() {
        showing = true
    }

    fun close() {
        showing = false
    }

    /** Another country: stored for both apps, then the native map opens on it. */
    fun pick(code: String) {
        if (code == args.country) return close()
        val next = roots.argsFor(code, args) ?: return close()
        store.setCountry(code)
        val intent = NativeMapActivity.intent(activity, next.toJson()) ?: return close()
        activity.startActivity(NativeMapActivity.keepFirst(intent, activity))
        activity.finish()
        fade()
    }

    @Suppress("DEPRECATION")
    private fun fade() {
        if (Build.VERSION.SDK_INT >= 34) {
            activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN, android.R.anim.fade_in, android.R.anim.fade_out)
        } else {
            activity.overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        }
    }

    private fun goToArea(map: AreaMap, ui: PickerUi, code: String?) {
        val box = code?.let { areaBox(ui, it) }
        if (box != null) {
            map.goTo((box[0] + box[2]) / 2, (box[1] + box[3]) / 2, 11f, box.toDoubleArray())
        } else {
            val s = args.start
            map.goTo(s.lat, s.lon, s.zoom, null)
        }
    }

    private suspend fun load(map: AreaMap?): PickerUi = withContext(Dispatchers.IO) {
        val tx = CountryTexts(webTexts())
        if (places == null && args.country != "es") {
            places = runCatching { activity.assets.open(AppAssets.ROOT + "areas.json").use { Areas.parsePlaces(it.readBytes().toString(Charsets.UTF_8)) } }.getOrNull()
        }
        val data = map?.areaData()
        val u = pickerUi(args, roots, tx, data?.first, data?.second ?: emptyList(), places, store.area(args.country), summaries ?: emptyMap())
        // Without a map that moves (the N0 fallback), countries only.
        if (map == null) u.copy(areas = emptyList(), groups = emptyList(), area = null) else u
    }

    /** world.json for the overview: the site's (today's), else the one bundled with the app (main.js refreshOverview). */
    private suspend fun loadWorld(): Map<String, CountrySummary> = withContext(Dispatchers.IO) {
        val far = roots.remote.takeIf { it.isNotEmpty() }?.let { b -> runCatching { Https.get(b + "world.json") }.getOrNull() }
        val bytes = far ?: roots.data.takeIf { it.isNotEmpty() }?.let { d -> runCatching { activity.assets.open(AppAssets.ROOT + d + "world.json").use { it.readBytes() } }.getOrNull() }
        bytes?.let { b -> runCatching { Overview.parse(String(gunzipIfNeeded(b), Charsets.UTF_8)) }.getOrNull() } ?: emptyMap()
    }

    /**
     * The picker, while [showing]; and once, when the country's data has
     * loaded, the area chosen last in it (main.js: the next visit starts there).
     */
    @Composable
    fun Host(mapAvailable: Boolean, map: AreaMap?) {
        LaunchedEffect(map) {
            map ?: return@LaunchedEffect
            val saved = store.area(args.country) ?: return@LaunchedEffect
            // The manifest comes first when the engine starts: wait for it a while.
            repeat(120) {
                if (map.areaData() != null) {
                    val u = load(map)
                    ui = u
                    if (u.area == saved) goToArea(map, u, saved)
                    return@LaunchedEffect
                }
                delay(500)
            }
        }
        if (!showing) return
        LaunchedEffect(Unit) {
            ui = load(map)
            if (mapAvailable && summaries == null) {
                summaries = loadWorld()
                ui = ui?.copy(summaries = summaries ?: emptyMap())
            }
        }
        val u = ui ?: return
        Dialog(
            onDismissRequest = ::close,
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            BrandTheme {
                CountryPicker(
                    ui = u,
                    tx = CountryTexts(webTexts()),
                    mapAvailable = mapAvailable,
                    onCountry = ::pick,
                    onArea = { a ->
                        store.setArea(args.country, a?.code)
                        ui = u.copy(area = a?.code)
                        if (map != null) goToArea(map, u, a?.code)
                        close()
                    },
                    onClose = ::close,
                )
            }
        }
    }
}
