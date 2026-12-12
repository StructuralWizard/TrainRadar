package com.metranos.trainradar.nativeapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.lifecycle.Lifecycle
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.metranos.trainradar.nativeapp.ui.theme.LocalMotion
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import com.metranos.trainradar.nativeapp.brand.BrandStates
import com.metranos.trainradar.nativeapp.brand.MapState
import com.metranos.trainradar.nativeapp.brand.RadiPanel
import com.metranos.trainradar.nativeapp.brand.SearchStart
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.metranos.trainradar.nativeapp.notices.NoticesButton
import com.metranos.trainradar.nativeapp.notices.NoticesHooks
import com.metranos.trainradar.nativeapp.search.PlaceHit
import com.metranos.trainradar.nativeapp.search.SearchUi
import com.metranos.trainradar.nativeapp.search.TrainHit
import com.metranos.trainradar.nativeapp.text.WebTexts
import com.google.android.gms.maps.model.LatLng
import com.metranos.trainradar.LayerMatrix
import com.metranos.trainradar.NativeTexts
import com.metranos.trainradar.Scene
import com.metranos.trainradar.OsmMapView
import com.metranos.trainradar.SceneMap
import com.metranos.trainradar.SceneMapView
import com.metranos.trainradar.SceneTrain
import com.metranos.trainradar.NativeScene
import com.metranos.trainradar.SceneBikeDock
import com.metranos.trainradar.SceneBus
import com.metranos.trainradar.nativeapp.buses.BikeDockView
import com.metranos.trainradar.SceneBusLine
import com.metranos.trainradar.SceneBusStop
import com.metranos.trainradar.nativeapp.buses.BusCardView
import com.metranos.trainradar.nativeapp.buses.BusHooks
import com.metranos.trainradar.nativeapp.buses.BusModeSwitch
import com.metranos.trainradar.nativeapp.buses.Buses
import com.metranos.trainradar.nativeapp.commute.CommuteRows
import com.metranos.trainradar.nativeapp.favs.FavRows
import com.metranos.trainradar.nativeapp.favs.LocalFavs
import com.metranos.trainradar.nativeapp.buses.BusJourneyView
import com.metranos.trainradar.nativeapp.buses.BusSearchResults
import com.metranos.trainradar.nativeapp.buses.StopSheetView
import com.metranos.trainradar.nativeapp.ui.theme.TextButton
import com.metranos.trainradar.nativeapp.ui.theme.accentTextColor
import java.text.DateFormat
import java.util.Date

/** The map's delay colours (web/js/map.js COLORS): on time, 5–14 min, 15+, no data. */
val DELAY_COLORS = longArrayOf(0xFF15803D, 0xFFB45309, 0xFFB91C1C, 0xFF64748B)

/** What the country button takes at the map's top right, kept clear of the Trains / Buses chips. */
private val COUNTRY_BUTTON_SPACE = 80.dp

/** How many trains in each delay class. */
fun countsByClass(trains: List<MapTrain>): IntArray {
    val c = IntArray(4)
    for (t in trains) c[t.delayClass.coerceIn(0, 3)]++
    return c
}

/** What the Layers sheet sets (web: the layer matrix and its switches), kept on the phone. */
data class MapSettings(
    val matrix: LayerMatrix,
    val stopped: Boolean = true,
    val scheduled: Boolean = true,
    val satellite: Boolean = false,
    /** The app's own map (OpenStreetMap's data, MapLibre) instead of Google's, by choice. */
    val osm: Boolean = false,
    /** "Videos from the cab": the stretches filmed, on the map. */
    val cab: Boolean = false,
)

/** "My location": off, finding the first fix, on, or why it can't be. */
enum class LocationState { OFF, LOCATING, ON, DENIED, PHONE_OFF }

/** Where to move the camera next (each request its own [seq]); no zoom: keep it; a box: fit it. */
data class CameraTarget(val lat: Double, val lon: Double, val googleZoom: Float?, val seq: Int, val box: DoubleArray? = null)

/** Step N3's parts of the screen: the search, the train and station sheets. */
class SheetState(
    val detail: Detail?,
    val search: SearchUi?,
    val focus: Focus?,
    /** The web's texts; null: no search or sheets (the N0 fallback). */
    val tx: WebTexts?,
    val actions: SheetActions,
    val onSearch: (String?) -> Unit,
    val onPickTrain: (TrainHit) -> Unit,
    val onPickPlace: (PlaceHit) -> Unit,
    val onStation: (String) -> Unit,
    /** A train number's timetable on another day (plan ahead). */
    val onTrainDay: (String) -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveMapScreen(
    ui: MapUi,
    card: TrainCard?,
    layers: List<Scene.Layer>,
    near: NearUi?,
    settings: MapSettings,
    country: String,
    start: CameraStart,
    sizeFactor: Double,
    tx: NativeTexts,
    mapAvailable: Boolean,
    location: LocationState,
    onSelect: (String?) -> Unit,
    onSettings: (MapSettings) -> Unit,
    onLocation: () -> Unit,
    onBack: () -> Unit,
    /** The arrow back in the bar: not on the app's first screen. */
    showBack: Boolean = true,
    sheets: SheetState? = null,
    /** Step N4: the notices' button and badge, the delays-now list. */
    notices: NoticesHooks? = null,
    /** Opens More (step N4); null: no button. */
    onMore: (() -> Unit)? = null,
    /** Opens the country picker (nativeapp/country); null: no button. */
    onCountry: (() -> Unit)? = null,
    /** Step N7: Buses mode (the UK), null where there are no buses. */
    buses: BusHooks? = null,
    /** Step N6: the journey planner, from a station (its id) or with no end chosen (null). */
    onRoute: ((stationId: String?) -> Unit)? = null,
    /** Google's map can be shown now (its services are there, the phone is online); else the app's own map. */
    googleMap: Boolean = true,
    /** The app's own map can be drawn on this phone (OpenGL ES 3); without it only Google's is used. */
    osmMap: Boolean = true,
) {
    var selected by remember { mutableStateOf<String?>(null) }
    var target by remember { mutableStateOf<CameraTarget?>(null) }
    var sheet by remember { mutableStateOf(false) }
    var following by remember { mutableStateOf(false) }
    // Brand step 7: Radi pings when loading takes over a second.
    var longLoad by remember { mutableStateOf(false) }
    LaunchedEffect(ui.loading) {
        longLoad = false
        if (ui.loading) {
            kotlinx.coroutines.delay(BrandStates.PINGING_AFTER_MS)
            longLoad = true
        }
    }
    val mapState = BrandStates.mapState(ui.loading, ui.offline, ui.failed, if (longLoad) BrandStates.PINGING_AFTER_MS else 0L)
    // Brand step 4: the search's mode tiles narrow the results to trains or to places.
    var searchMode by remember { mutableStateOf(SearchMode.ALL) }
    val detail = sheets?.detail
    val search = sheets?.search
    val wtx = sheets?.tx
    val select = { key: String? ->
        selected = key
        following = false
        onSelect(key)
    }
    // The selected train: the sheet's when one is open, else the tapped one.
    val ringed = when (detail) {
        is Detail.Train -> detail.key
        is Detail.Station, is Detail.TrainDay -> null
        null -> selected
    }
    // The view model's moves (a search hit, a train opened from a sheet).
    LaunchedEffect(sheets?.focus?.seq) {
        val f = sheets?.focus ?: return@LaunchedEffect
        target = CameraTarget(f.lat, f.lon, f.googleZoom, (target?.seq ?: 0) + 1, f.box)
    }
    // Follow: the map keeps the train in the middle (web: "Seguir").
    val followAt = (detail as? Detail.Train)?.takeIf { following }
    LaunchedEffect(followAt?.lat, followAt?.lon) {
        if (followAt != null) target = CameraTarget(followAt.lat, followAt.lon, null, (target?.seq ?: 0) + 1)
    }
    LaunchedEffect((detail as? Detail.Train)?.sheet?.tripId) { if (detail !is Detail.Train) following = false }
    // Back: the search, then "Back to …", then the sheet, then the screen.
    val busSearch = buses?.takeIf { it.mode }?.search
    // The bus search's picks: the map goes to the stop or the route.
    LaunchedEffect(buses?.focus?.seq) {
        val f = buses?.focus ?: return@LaunchedEffect
        target = CameraTarget(f.lat, f.lon, 17f, (target?.seq ?: 0) + 1)
    }
    BackHandler(enabled = busSearch != null || buses?.card != null || buses?.stop != null || buses?.journey != null || search != null || detail != null) {
        when {
            busSearch != null -> buses.onSearch(null)
            buses?.card != null || buses?.stop != null -> buses.onClose()
            buses?.journey != null -> buses.onJourneyClose()
            search != null -> sheets.onSearch(null)
            detail?.back != null -> sheets.actions.onBack()
            else -> select(null)
        }
    }
    // The first fix: the map goes to the user (Google zoom 14, the web's 13).
    var centred by remember { mutableStateOf(false) }
    LaunchedEffect(near != null) {
        if (near == null) centred = false
        else if (!centred) {
            centred = true
            target = CameraTarget(near.lat, near.lon, 14f, (target?.seq ?: 0) + 1)
        }
    }
    val lastCamera = remember { doubleArrayOf(start.lat, start.lon, start.zoom.toDouble()) }
    Scaffold(
        topBar = {
            if (busSearch != null) {
                SearchBar(busSearch.query, buses.tx, buses.onSearch, placeholder = buses.tx.t("busSearchPlaceholder"))
            } else if (search != null && sheets != null && wtx != null) {
                SearchBar(search.query, wtx, sheets.onSearch)
                LaunchedEffect(Unit) { searchMode = SearchMode.ALL }
            } else TopAppBar(
                navigationIcon = {
                    if (showBack) IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = tx.back)
                    }
                },
                title = {
                    Column {
                        // One line each: a narrow phone must never wrap them (the bar would grow down the screen).
                        Text(tx.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                        Text(
                            // Bus mode shows no trains: their count and update time go too (web/app.css).
                            if (buses?.mode == true) "" else subtitle(ui, tx),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("native-status"),
                        )
                    }
                },
                actions = {
                    // (The country, the location and the layers float over the map: a
                    // 360 dp phone has no room for seven buttons and the title.)
                    if (sheets != null && wtx != null) {
                        IconButton(onClick = { if (buses?.mode == true) buses.onSearch("") else sheets.onSearch("") }, modifier = Modifier.testTag("native-search")) {
                            Icon(Icons.Filled.Search, contentDescription = wtx.t("searchPlaceholderPhone"))
                        }
                    }
                    if (notices != null) NoticesButton(notices)
                    if (onMore != null) {
                        IconButton(onClick = onMore, modifier = Modifier.testTag("native-more")) {
                            Icon(Icons.Filled.Menu, contentDescription = wtx?.t("moreTitle") ?: "More")
                        }
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (mapAvailable && (googleMap || osmMap)) {
                // Google's map, or the app's own: the other one starts where this one was.
                val osm = osmMap && (settings.osm || !googleMap)
                key(osm) { TrainMap(
                    if (buses?.mode == true) emptyList() else ui.trains, NativeScene.railShown(buses?.mode == true, layers), near, settings, ringed, target, start, sizeFactor, select,
                    osm = osm,
                    last = lastCamera,
                    onStation = { id -> sheets?.onStation?.invoke(id) },
                    onBounds = { b ->
                        notices?.onBounds?.invoke(b)
                        buses?.onView?.invoke(b)
                    },
                    buses = buses,
                    pingLoops = LocalMotion.current.loops,
                ) }
            } else {
                TrainList(ui.trains, tx)
            }
            Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(12.dp)) {
                if (mapState == MapState.OFFLINE) {
                    // Brand step 7: offline, with Radi (the engine keeps the timetable's trains).
                    RadiPanel(mapState, if (ui.failed) tx.offline else tx.noSignal, Modifier.fillMaxWidth(), compact = true)
                    Spacer(Modifier.size(8.dp))
                }
                val note = when {
                    location == LocationState.LOCATING -> tx.locating
                    location == LocationState.DENIED -> tx.locationDenied
                    location == LocationState.PHONE_OFF -> tx.locationPhoneOff
                    else -> null
                }
                if (note != null) {
                    Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                        Text(note, Modifier.padding(horizontal = 12.dp, vertical = 6.dp).testTag("native-note"), style = MaterialTheme.typography.bodySmall)
                    }
                    Spacer(Modifier.size(8.dp))
                }
                if (buses != null && buses.mode && buses.ui.status.isNotEmpty() && buses.card == null && buses.stop == null) {
                    Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                        Text(buses.ui.status, Modifier.padding(horizontal = 12.dp, vertical = 6.dp).testTag("bus-status"), style = MaterialTheme.typography.bodySmall)
                    }
                    Spacer(Modifier.size(8.dp))
                }
                if (buses?.bikes?.card != null) {
                    BikeDockView(buses.bikes.card, buses.tx, onClose = { buses.onDock(null) })
                    Spacer(Modifier.size(8.dp))
                } else if (buses != null && buses.mode && buses.journey != null && buses.stop == null && buses.card == null) {
                    BusJourneyView(buses.journey, buses.tx, buses.onJourneyClose)
                    Spacer(Modifier.size(8.dp))
                } else if (buses != null && buses.mode && buses.card != null) {
                    BusCardView(buses.card, buses.tx, buses.onRoute, buses.onClose, buses.onStop, buses.onRouteFav)
                    Spacer(Modifier.size(8.dp))
                } else if (buses != null && buses.mode && buses.stop != null) {
                    StopSheetView(buses.stop, buses.tx, buses.onBus, buses.onClose, buses.onJourneyEnd, buses.onStopFav)
                    Spacer(Modifier.size(8.dp))
                } else if (detail != null && sheets != null && wtx != null) {
                    val a = sheets.actions
                    val withFollow = SheetActions(
                        onClose = { select(null) }, onBack = a.onBack, onShare = a.onShare, onLink = a.onLink, onTrain = a.onTrain,
                        onDeparture = a.onDeparture, onStop = { n, la, lo -> following = false; a.onStop(n, la, lo) }, onAllStops = a.onAllStops,
                        onArriving = a.onArriving, onFollow = { following = !following },
                        onWhen = a.onWhen, onDayStop = a.onDayStop,
                        onRouteFrom = onRoute?.let { go -> { id: String -> go(id) } },
                    )
                    when (detail) {
                        is Detail.Train -> TrainSheetView(detail.sheet, detail.back, following, wtx, withFollow)
                        is Detail.Station -> StationSheetView(detail.sheet, detail.arriving, detail.back, wtx, withFollow, detail.plan)
                        is Detail.TrainDay -> TrainDaySheetView(detail.number, detail.runs, detail.plan, detail.back, wtx, withFollow)
                    }
                    Spacer(Modifier.size(8.dp))
                } else if (card != null) {
                    Card(card, onClose = { select(null) })
                    Spacer(Modifier.size(8.dp))
                } else if (near != null) {
                    Near(
                        near, tx,
                        onStation = { s ->
                            if (sheets != null && wtx != null) sheets.onStation(s.id)
                            target = CameraTarget(s.lat, s.lon, 15f, (target?.seq ?: 0) + 1)
                        },
                        onTrain = select,
                    )
                    Spacer(Modifier.size(8.dp))
                }
                // The legend opens the delays-now list (web: the delay buckets).
                // (Not in Buses mode: the trains are hidden there, and so are their counts.)
                if (ui.trains.isNotEmpty() && detail == null && buses?.mode != true) Box(if (notices != null) Modifier.clickable(onClick = notices.onDelays).testTag("native-delays") else Modifier) { Legend(ui.trains, tx) }
            }
            if (buses != null && search == null && busSearch == null) BusModeSwitch(buses, Modifier.align(Alignment.TopStart).padding(start = 8.dp, top = 8.dp, end = COUNTRY_BUTTON_SPACE))
            // The map's own buttons, as the WebView app floats them on the right.
            if (search == null && busSearch == null) {
                Column(Modifier.align(Alignment.TopEnd).padding(8.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (onCountry != null) {
                        Surface(shape = CircleShape, shadowElevation = 3.dp) {
                            TextButton(onClick = onCountry, modifier = Modifier.testTag("native-country")) { Text(country.uppercase()) }
                        }
                    }
                    if (mapAvailable && (googleMap || osmMap)) {
                        Surface(shape = CircleShape, shadowElevation = 3.dp) {
                            TextButton(onClick = { sheet = true }, modifier = Modifier.testTag("native-layers")) { Text(tx.layers) }
                        }
                    }
                    Surface(shape = CircleShape, shadowElevation = 3.dp) {
                        IconButton(onClick = onLocation, modifier = Modifier.testTag("native-location")) {
                            val on = location == LocationState.ON || location == LocationState.LOCATING
                            Icon(
                                Icons.Filled.LocationOn,
                                contentDescription = if (on) tx.locationOff else tx.myLocation,
                                tint = if (on) Color(0xFF2563EB) else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
            if (mapState == MapState.PINGING && ui.trains.isEmpty()) {
                RadiPanel(mapState, tx.pinging, Modifier.align(Alignment.Center))
            }
            // Brand step 4: the map dims while the search is open.
            val motion = LocalMotion.current
            val dim by animateFloatAsState(if (search != null || busSearch != null) 0.6f else 0f, motion.base(), label = "dim")
            if (dim > 0f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dim)))
            if (busSearch != null) {
                Box(Modifier.align(Alignment.TopCenter).padding(horizontal = 12.dp, vertical = 8.dp)) {
                    BusSearchResults(busSearch, buses.tx, buses.onPickStop, buses.onPickRoute)
                }
            } else if (search != null && wtx != null && sheets != null) {
                // Above the keyboard: the panel scrolls in what is left (favourites and commutes can be long).
                Box(Modifier.align(Alignment.TopCenter).imePadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
                    if (search.query.isBlank()) {
                        SearchStart(
                            tiles = listOfNotNull(
                                tx.tileTrains to { searchMode = SearchMode.TRAINS },
                                tx.stations to { searchMode = SearchMode.PLACES },
                                tx.tileNearby to {
                                    sheets.onSearch(null)
                                    if (location != LocationState.ON && location != LocationState.LOCATING) onLocation()
                                },
                                // Step N6: from A to B.
                                onRoute?.let { go ->
                                    "A → B" to {
                                        sheets.onSearch(null)
                                        go(null)
                                    }
                                },
                                // Step N4: the notices.
                                notices?.let { n ->
                                    wtx.t("tabNotices") to {
                                        sheets.onSearch(null)
                                        n.onNotices()
                                    }
                                },
                            ),
                            hint = tx.searchTry(country == "es"),
                            below = {
                                // The favourites (step N4): a tap opens the station, or finds the train.
                                LocalFavs.current?.let { favs ->
                                    FavRows(favs.ui.items, wtx) { f ->
                                        if (f.station) {
                                            sheets.onSearch(null)
                                            sheets.onStation(f.id)
                                            if (!f.lat.isNaN()) target = CameraTarget(f.lat, f.lon, 15f, (target?.seq ?: 0) + 1)
                                        } else {
                                            sheets.onSearch(f.id)
                                        }
                                    }
                                }
                                // The saved commutes (step N5): a tap opens one's next trains.
                                CommuteRows(wtx)
                            },
                        )
                    } else {
                        // Results cross-fade as they change (quick), not a full re-animation.
                        val shown = when (searchMode) {
                            SearchMode.ALL -> search
                            SearchMode.TRAINS -> search.copy(places = emptyList())
                            SearchMode.PLACES -> search.copy(trains = emptyList(), trainDay = null)
                        }
                        Crossfade(shown, animationSpec = motion.quick(), label = "results") { s ->
                            SearchResults(s, wtx, sheets.onPickTrain, sheets.onPickPlace, sheets.onTrainDay)
                        }
                    }
                }
            }
        }
    }
    if (sheet) {
        ModalBottomSheet(onDismissRequest = { sheet = false }) {
            LayersSheet(settings, country, tx, onSettings, cabLabel = wtx?.t("cabTitle"), googleMap = googleMap, osmMap = osmMap)
        }
    }
}

private fun subtitle(ui: MapUi, tx: NativeTexts): String = when {
    ui.loading -> tx.loading
    ui.updatedAtMs == 0L -> tx.trains(ui.trains.size)
    else -> tx.trains(ui.trains.size) + " · " +
        tx.updated(DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(ui.updatedAtMs)))
}

@Composable
private fun TrainMap(
    trains: List<MapTrain>,
    layers: List<Scene.Layer>,
    near: NearUi?,
    settings: MapSettings,
    selected: String?,
    target: CameraTarget?,
    start: CameraStart,
    sizeFactor: Double,
    onSelect: (String?) -> Unit,
    /** The app's own map (OsmMapView) instead of Google's. */
    osm: Boolean = false,
    /** Where the map last was: latitude, longitude, Google zoom. Kept up to date here. */
    last: DoubleArray = doubleArrayOf(start.lat, start.lon, start.zoom.toDouble()),
    onStation: (String) -> Unit,
    onBounds: (DoubleArray) -> Unit,
    buses: BusHooks? = null,
    /** The selected train pings (brand step 8); false with "Remove animations". */
    pingLoops: Boolean = false,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Google's map with #255's renderers over it (SceneMapView): lines in
    // tiles; trains, arrows, labels, rings and stations on the canvas above.
    // Or the app's own map under the same layers (OsmMapView). A change of
    // map makes the view anew, where the screen last was.
    // ([last]: latitude, longitude, Google zoom; the caller keys this on [osm].)
    val owner = LocalLifecycleOwner.current
    val view: SceneMap = remember {
        if (osm) OsmMapView(context, last[0], last[1], last[2].toFloat(), OsmMapView.STYLE_URL)
        else SceneMapView(context, last[0], last[1], last[2].toFloat())
    }
    DisposableEffect(lifecycle) {
        lifecycle.addObserver(view)
        onDispose {
            lifecycle.removeObserver(view)
            // Leaving for the other map while the screen lives: this one is
            // closed here (the screen's own end reaches it as an observer).
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.CREATED)) {
                view.onPause(owner)
                view.onStop(owner)
                view.onDestroy(owner)
            }
        }
    }
    SideEffect {
        view.onTrainTap = onSelect
        view.onStationTap = onStation
        view.onViewBounds = { b ->
            last[0] = (b[1] + b[3]) / 2
            last[1] = (b[0] + b[2]) / 2
            last[2] = b[4] + 1
            onBounds(b)
        }
        view.onBusTap = { id -> buses?.onBus?.invoke(id) }
        view.onBusStopTap = { id -> buses?.onStop?.invoke(id) }
        view.onBikeTap = { id -> buses?.onDock?.invoke(id) }
    }
    LaunchedEffect(layers) { view.setStatic(layers) }
    // London's cycle hire docks, with trains or buses.
    val docks = buses?.bikes?.takeIf { it.on }?.docks
    LaunchedEffect(docks) {
        view.setBikes(if (docks == null) emptyList() else NativeScene.bikeDocks(docks.map { SceneBikeDock(it.id, it.lat, it.lon, it.bikes) }))
    }
    // Its tiles are drawn again only when the docks' places change, not with each count of bikes.
    val bikeArea = remember(docks) { docks?.let { Buses.bikesArea(it) } }
    LaunchedEffect(bikeArea) { view.setBikeArea(bikeArea?.let { NativeScene.bikeArea(it) } ?: emptyList()) }
    // Buses mode: the buses, their routes' lines and stops instead of the trains.
    val busUi = buses?.takeIf { it.mode }?.ui
    LaunchedEffect(busUi) {
        view.setBuses(
            if (busUi == null) emptyList() else NativeScene.buses(
                busUi.lines.map { SceneBusLine(it.first, it.second) },
                busUi.stops.map { SceneBusStop(it.id, it.name, it.lat, it.lon) },
                busUi.buses.map { SceneBus(it.id, it.route, it.lat, it.lon, it.bearing?.toFloat()) },
                busUi.chosen, busUi.selectedBus, busUi.selectedStop,
            ),
        )
    }
    LaunchedEffect(settings.satellite) { view.setSatellite(settings.satellite) }
    LaunchedEffect(trains, sizeFactor, selected, settings.stopped, pingLoops) {
        view.setTrains(
            trains.map { SceneTrain(it.key, it.lat, it.lon, it.delayClass, it.bearing, it.chip, flags = it.flags) },
            sizeFactor,
            selected,
            settings.stopped,
        )
        // Only a live train pings: a timetable-only one (no feed) keeps its still ring.
        val live = trains.firstOrNull { it.key == selected }?.takeIf { it.flags and com.metranos.trainradar.NativeScene.FLAG_SCHEDULED == 0 }
        view.setPing(live?.lat, live?.lon, sizeFactor, pingLoops)
    }
    LaunchedEffect(near?.lat, near?.lon, near?.accuracyM) { view.setUser(near?.lat, near?.lon, near?.accuracyM ?: 0.0) }
    LaunchedEffect(target?.seq) {
        val t = target ?: return@LaunchedEffect
        if (t.box != null) view.fitBox(t.box) else view.moveTo(t.lat, t.lon, t.googleZoom)
    }
    AndroidView(factory = { view }, modifier = Modifier.fillMaxSize().testTag("native-map"))
}

/** The search box in the bar (web: "Find a train, station or city"). */
@Composable
private fun SearchBar(query: String, tx: WebTexts, onSearch: (String?) -> Unit, placeholder: String = tx.t("searchPlaceholderPhone")) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    // What is typed is kept here: the query comes back from the model a
    // moment later, and a field fed only from it drops letters typed fast.
    var text by remember { mutableStateOf(query) }
    LaunchedEffect(query) { if (query.isEmpty()) text = "" }
    // Brand step 4: the field grows to full width from the left (base).
    val motion = LocalMotion.current
    val grow = remember { Animatable(if (motion.reduced) 1f else 0.4f) }
    LaunchedEffect(Unit) { grow.animateTo(1f, motion.base()) }
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(4.dp)
            .graphicsLayer { scaleX = grow.value; transformOrigin = TransformOrigin(0f, 0.5f) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = { onSearch(null) }) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = tx.t("close"))
        }
        TextField(
            value = text,
            onValueChange = {
                text = it
                onSearch(it)
            },
            placeholder = { Text(placeholder) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent),
            modifier = Modifier.weight(1f).focusRequester(focus).testTag("search-q"),
        )
        if (text.isNotEmpty()) {
            IconButton(onClick = {
                text = ""
                onSearch("")
            }) { Icon(Icons.Filled.Close, contentDescription = tx.t("close")) }
        }
    }
}

/**
 * The Layers sheet (web: the layers panel): a row per kind of service (the
 * UK: its networks), a box each for its lines, stations and trains; the
 * stopped and timetable-only trains; Google's satellite imagery.
 */
@Composable
private fun LayersSheet(settings: MapSettings, country: String, tx: NativeTexts, onSettings: (MapSettings) -> Unit, cabLabel: String? = null, googleMap: Boolean = true, osmMap: Boolean = true) {
    val m = settings.matrix
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
        Text(tx.layers, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.weight(1f))
            for (label in listOf(tx.colLines, tx.colStations, tx.colTrains)) {
                Text(label, style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(72.dp), maxLines = 1)
            }
        }
        for (row in m.rows) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tx.row(row, country == "es"), modifier = Modifier.weight(1f))
                for (col in LayerMatrix.COLS) {
                    Box(Modifier.width(72.dp)) {
                        Checkbox(
                            checked = m.on(row, col),
                            onCheckedChange = { onSettings(settings.copy(matrix = m.toggled(row, col))) },
                            modifier = Modifier.testTag("mx-$row-$col").semantics { contentDescription = "${tx.row(row, country == "es")} $col" },
                        )
                    }
                }
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        SwitchRow(tx.stopped, settings.stopped) { onSettings(settings.copy(stopped = it)) }
        SwitchRow(tx.scheduled, settings.scheduled) { onSettings(settings.copy(scheduled = it)) }
        // The one choice of map: Google's (with its satellite imagery) or OpenStreetMap's.
        if (googleMap) {
            if (osmMap) SwitchRow(tx.osmMap, settings.osm, "native-osm") { onSettings(settings.copy(osm = it)) }
            if (!settings.osm || !osmMap) SwitchRow(tx.satellite, settings.satellite) { onSettings(settings.copy(satellite = it)) }
        } else if (osmMap) {
            Text(tx.osmOnly, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 8.dp).testTag("native-osm-only"))
        }
        if (cabLabel != null) SwitchRow(cabLabel, settings.cab) { onSettings(settings.copy(cab = it)) }
    }
}

@Composable
private fun SwitchRow(label: String, on: Boolean, tag: String? = null, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = onChange, modifier = if (tag != null) Modifier.testTag(tag) else Modifier)
    }
}

/** Near you: the nearest stations (a tap goes there) and "Am I on this train?". */
@Composable
private fun Near(near: NearUi, tx: NativeTexts, onStation: (NearStation) -> Unit, onTrain: (String?) -> Unit) {
    Surface(shape = RoundedCornerShape(16.dp), tonalElevation = 3.dp, shadowElevation = 3.dp, modifier = Modifier.fillMaxWidth().testTag("native-near")) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(tx.nearYou, style = MaterialTheme.typography.titleMedium)
            for (s in near.stations) {
                Row(Modifier.fillMaxWidth().clickable { onStation(s) }.padding(vertical = 4.dp)) {
                    Text(s.name, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text(tx.distance(s.distanceM), style = MaterialTheme.typography.bodySmall)
                }
            }
            if (near.onboard != null) {
                Spacer(Modifier.size(6.dp))
                Text(tx.onboardTitle, style = MaterialTheme.typography.labelLarge)
                val key = near.onboardKey
                Text(
                    near.onboard,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (key != null) accentTextColor() else Color.Unspecified,
                    modifier = if (key != null) Modifier.clickable { onTrain(key) } else Modifier,
                )
            }
        }
    }
}

@Composable
private fun TrainList(trains: List<MapTrain>, tx: NativeTexts) {
    val sorted = remember(trains) { trains.sortedWith(compareByDescending<MapTrain> { it.delayClass % 3 }.thenBy { it.label }) }
    Column(Modifier.fillMaxSize()) {
        Text(tx.noMap, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
        HorizontalDivider()
        LazyColumn(Modifier.fillMaxSize().testTag("native-list")) {
            items(sorted, key = { it.key }) { t ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(12.dp).background(Color(DELAY_COLORS[t.delayClass.coerceIn(0, 3)]), CircleShape))
                    Spacer(Modifier.size(12.dp))
                    Text(t.label, Modifier.weight(1f))
                    Text(t.detail, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

/** The tapped train: number and line, route, delay, platform. */
@Composable
private fun Card(card: TrainCard, onClose: () -> Unit) {
    Surface(shape = RoundedCornerShape(16.dp), tonalElevation = 3.dp, shadowElevation = 3.dp, modifier = Modifier.fillMaxWidth().testTag("native-card")) {
        Row(Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp)) {
            Column(Modifier.weight(1f)) {
                Text(card.title, style = MaterialTheme.typography.titleMedium)
                for (l in card.lines) Text(l, style = MaterialTheme.typography.bodyMedium)
            }
            IconButton(onClick = onClose) {
                Icon(Icons.Filled.Close, contentDescription = null)
            }
        }
    }
}

/** How many trains in each delay class, in the map's colours. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Legend(trains: List<MapTrain>, tx: NativeTexts) {
    val counts = remember(trains) { countsByClass(trains) }
    Surface(shape = RoundedCornerShape(16.dp), tonalElevation = 3.dp, shadowElevation = 3.dp) {
        // Wraps as whole entries on a narrow phone, never inside one.
        FlowRow(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val labels = listOf(tx.onTime, "5–14′", "15′+", tx.noData)
            for (i in 0 until 4) {
                if (counts[i] == 0) continue
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).background(Color(DELAY_COLORS[i]), CircleShape))
                    Spacer(Modifier.size(4.dp))
                    Text("${labels[i]} ${counts[i]}", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

/** What the search shows, after a mode tile (brand step 4). */
private enum class SearchMode { ALL, TRAINS, PLACES }
