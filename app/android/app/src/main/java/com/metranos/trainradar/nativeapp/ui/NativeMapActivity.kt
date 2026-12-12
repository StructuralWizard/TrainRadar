package com.metranos.trainradar.nativeapp.ui

import android.Manifest
import android.os.Build
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.metranos.trainradar.LayerMatrix
import com.metranos.trainradar.NativeTexts
import com.metranos.trainradar.nativeapp.country.AreaMap
import com.metranos.trainradar.nativeapp.country.CountrySwitch
import com.metranos.trainradar.nativeapp.location.LocationReader
import com.metranos.trainradar.nativeapp.more.MoreHost
import com.metranos.trainradar.nativeapp.pro.Pro
import com.metranos.trainradar.nativeapp.pro.ProFeature
import com.metranos.trainradar.nativeapp.pro.collectPro
import com.metranos.trainradar.nativeapp.pro.rememberProGate
import com.metranos.trainradar.nativeapp.start.NativeStart
import com.metranos.trainradar.nativeapp.start.NativeStartup
import com.metranos.trainradar.nativeapp.history.HistoryDialog
import com.metranos.trainradar.nativeapp.history.HistoryHooks
import com.metranos.trainradar.nativeapp.history.HistoryModel
import com.metranos.trainradar.nativeapp.history.HistoryView
import com.metranos.trainradar.nativeapp.history.LocalHistory
import kotlinx.coroutines.Job
import com.metranos.trainradar.nativeapp.engine.AssetDataSource
import com.metranos.trainradar.nativeapp.engine.CachedDataSource
import com.metranos.trainradar.nativeapp.ui.theme.BrandTheme
import com.metranos.trainradar.nativeapp.engine.HttpDataSource
import com.metranos.trainradar.nativeapp.engine.RefDataLoader
import com.metranos.trainradar.nativeapp.engine.RustEngine
import com.metranos.trainradar.nativeapp.live.AssetFeedSource
import com.metranos.trainradar.nativeapp.live.FeedSource
import com.metranos.trainradar.nativeapp.live.HttpFeedSource
import com.metranos.trainradar.nativeapp.live.LiveFeed
import androidx.lifecycle.compose.LifecycleStartEffect
import com.metranos.trainradar.nativeapp.buses.BusHooks
import com.metranos.trainradar.nativeapp.buses.BusModel
import com.metranos.trainradar.nativeapp.buses.Buses
import com.metranos.trainradar.nativeapp.live.Https
import com.metranos.trainradar.nativeapp.mixed.EngineMixed
import com.metranos.trainradar.NativeTrips
import com.metranos.trainradar.WidgetRefresh
import com.metranos.trainradar.nativeapp.commute.Commute
import com.metranos.trainradar.nativeapp.route.Routes
import com.metranos.trainradar.nativeapp.commute.CommuteStation
import com.metranos.trainradar.nativeapp.commute.CommuteHooks
import com.metranos.trainradar.nativeapp.commute.CommuteModel
import com.metranos.trainradar.nativeapp.commute.LocalCommutes
import com.metranos.trainradar.nativeapp.favs.FavHooks
import com.metranos.trainradar.nativeapp.trips.LocalTripLog
import com.metranos.trainradar.nativeapp.trips.TripLogHooks
import com.metranos.trainradar.nativeapp.trips.TripLogModel
import com.metranos.trainradar.nativeapp.favs.FavModel
import com.metranos.trainradar.nativeapp.favs.LocalFavs
import com.metranos.trainradar.nativeapp.more.MorePro
import com.metranos.trainradar.nativeapp.more.PrefsKeyValues
import com.metranos.trainradar.nativeapp.notices.EngineNotices
import com.metranos.trainradar.nativeapp.route.GoAlerts
import com.metranos.trainradar.nativeapp.reports.AndroidReports
import com.metranos.trainradar.nativeapp.reports.LocalReports
import com.metranos.trainradar.nativeapp.reports.LocalStepFree
import com.metranos.trainradar.nativeapp.reports.StepFree
import com.metranos.trainradar.nativeapp.reports.PrefsReportsStore
import com.metranos.trainradar.nativeapp.reports.ReportHooks
import com.metranos.trainradar.nativeapp.reports.ReportsConsent
import com.metranos.trainradar.nativeapp.reports.ReportsModel
import com.metranos.trainradar.nativeapp.route.End
import com.metranos.trainradar.nativeapp.route.EngineRoutes
import com.metranos.trainradar.nativeapp.route.RouteHost
import com.metranos.trainradar.nativeapp.route.RouteModel
import com.metranos.trainradar.nativeapp.notices.LocalNoticeShare
import com.metranos.trainradar.nativeapp.notices.NoticesHooks
import com.metranos.trainradar.nativeapp.notices.NoticesHost
import com.metranos.trainradar.nativeapp.notices.NoticesMine
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.metranos.trainradar.nativeapp.replay.ReplayBar
import com.metranos.trainradar.nativeapp.replay.ReplayData
import com.metranos.trainradar.nativeapp.replay.ReplayModel
import com.metranos.trainradar.nativeapp.notices.Fetched
import com.metranos.trainradar.nativeapp.notices.NoticesHistory
import com.metranos.trainradar.nativeapp.notices.NoticesHistorySource
import com.metranos.trainradar.nativeapp.notices.NoticesModel
import com.metranos.trainradar.nativeapp.notices.NoticesSheet
import com.metranos.trainradar.nativeapp.notices.PrefsSeenStore
import androidx.compose.runtime.CompositionLocalProvider
import com.metranos.trainradar.nativeapp.text.Format
import com.metranos.trainradar.nativeapp.text.WebTexts
import kotlinx.coroutines.launch

/**
 * The native map (docs/plan-native-android.md, steps N0 and N1): Google's map
 * with the country's trains as the engine places them, opened from the web
 * app's More → "Native app (preview)" (off by default). Where the engine's
 * library can't load, Spain's trains as the feeds' GPS fixes give them (N0).
 * Not exported: only the app opens it, with arguments it checks.
 */
class NativeMapActivity : ComponentActivity() {
    /** Google Play's in-app updates (the WebView activity's until the start with no page). */
    private var updates: com.metranos.trainradar.InAppUpdates? = null

    override fun onResume() {
        super.onResume()
        updates?.check()
        // Pro: Play is asked again, as the WebView app's billing did at each start.
        runCatching { com.metranos.trainradar.nativeapp.pro.Pro.billing(applicationContext).refreshAsync() }
    }

    override fun onDestroy() {
        updates?.close()
        super.onDestroy()
    }

    private lateinit var args: NativeMapArgs
    private val model: ViewModel by viewModels {
        viewModelFactory {
            initializer {
                val tx = NativeTexts(args.lang)
                val feeds = feedSource(this@NativeMapActivity, args.live, args.status)
                if (RustEngine.available()) {
                    val own = if (args.data.isNotEmpty()) AssetDataSource(assets, args.data) else null
                    // The site's data, kept on the phone as it is read: the map opens offline, by timetable (step N8).
                    val kept = java.io.File(filesDir, "native-data")
                    val far = if (args.remote.isNotEmpty()) CachedDataSource(HttpDataSource(args.remote), CachedDataSource.dirFor(kept, args.remote)) else null
                    EngineMapViewModel(
                        args.country, RefDataLoader(own, far), feeds, tx, args.sizeFactor, settings.matrix,
                        fmt = Format(webTexts, args.zone),
                        site = args.site.ifEmpty { null },
                        // Plan ahead: the site's plan-ahead files, beside its data (web main.js getPlanner).
                        // The cab-ride videos: the site's list, else the bundled one.
                        cab = { listOfNotNull(far, own).firstNotNullOfOrNull { src -> runCatching { String(src.file("cabrides.json"), Charsets.UTF_8) }.getOrNull() } },
                        plan = if (args.remote.isNotEmpty()) runCatching { HttpDataSource(args.remote.trimEnd('/') + "/plan/") }.getOrNull() else null,
                    )
                } else {
                    // Spain's feeds only: the GPS fixes need no timetable.
                    LiveMapViewModel(LiveFeed(feeds ?: AssetFeedSource(assets, "rt/")), tx)
                }
            }
        }
    }

    private lateinit var settings: MapSettings

    /** Step N4: the notices and the delays-now list, on the engine's map only. */
    private val notices: NoticesModel by viewModels {
        viewModelFactory {
            initializer {
                val map = model as EngineMapViewModel
                val source = if (args.status) feedSource(this@NativeMapActivity, args.live, true) else null
                NoticesModel(
                    args.country, EngineNotices(map), PrefsSeenStore(this@NativeMapActivity),
                    ukFetch = source?.let { s -> { now: Long -> String(s.feed("incidents.json", (now / 120_000).toString()), Charsets.UTF_8) } },
                    live = args.live.isNotEmpty(),
                    fmt = Format(webTexts, args.zone),
                    site = args.site.ifEmpty { null },
                )
            }
        }
    }

    /** Step N7: the UK's Buses mode, where the web app has a buses Worker. */
    private val buses: BusModel by viewModels {
        viewModelFactory {
            initializer {
                val p = getSharedPreferences(PREFS, MODE_PRIVATE)
                BusModel(
                    args.bus, { url -> String(Https.get(url), Charsets.UTF_8) }, Format(webTexts, args.zone),
                    stored = p.getString(Buses.MODE_KEY, null),
                    store = { v -> p.edit().putString(Buses.MODE_KEY, v).apply() },
                    liveBase = args.live,
                    bikesStored = p.getString(Buses.BIKES_KEY, null),
                    storeBikes = { v -> p.edit().putString(Buses.BIKES_KEY, v).apply() },
                    // The saved stops: where the WebView app and the bus stop widget read them.
                    readStopFavs = { getSharedPreferences("CapacitorStorage", MODE_PRIVATE).getString(Buses.STOP_FAVS_KEY, null) },
                    writeStopFavs = { v ->
                        getSharedPreferences("CapacitorStorage", MODE_PRIVATE).edit().putString(Buses.STOP_FAVS_KEY, v).putString(Buses.STOP_FAVS_BY, "native").apply()
                        WidgetRefresh.now(applicationContext)
                    },
                    // The saved routes, in the shared preferences. No page loads any more to publish an older
                    // list first (docs/plan-native-android.md, "A start with no WebView page"), so a phone
                    // where nothing was ever published starts with none, and the star shows at once.
                    readRouteFavs = { getSharedPreferences("CapacitorStorage", MODE_PRIVATE).getString(Buses.ROUTE_FAVS_KEY, null) ?: "[]" },
                    writeRouteFavs = { v ->
                        getSharedPreferences("CapacitorStorage", MODE_PRIVATE).edit().putString(Buses.ROUTE_FAVS_KEY, v).putString(Buses.ROUTE_FAVS_BY, "native").apply()
                    },
                )
            }
        }
    }

    /** Step N7: travellers' reports (the UK), on the engine's map only. */
    private val reports: ReportsModel by viewModels {
        viewModelFactory {
            initializer {
                ReportsModel(
                    args.country, sends = args.reports.isNotEmpty(),
                    io = AndroidReports(applicationContext, model as EngineMapViewModel, args.live, args.reports, reader, askLocation = { askForReport.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) }),
                    store = PrefsReportsStore(applicationContext),
                    fmt = Format(webTexts, args.zone),
                )
            }
        }
    }

    /** Step N4: favourite trains and stations, the list the WebView app and the widgets keep. */
    private val favs: FavModel by viewModels {
        viewModelFactory {
            initializer {
                val store = PrefsKeyValues(getSharedPreferences("CapacitorStorage", MODE_PRIVATE))
                FavModel(store, args.country, webTexts, isPro = { MorePro.isPro(applicationContext, store, System.currentTimeMillis()) }, onSaved = { WidgetRefresh.now(applicationContext); com.metranos.trainradar.NativeShortcuts.sync(applicationContext, args.country) })
            }
        }
    }

    /** Step N5: saved commutes (Pro), the list the WebView app, the shortcuts and the alerts keep. */
    private val commutes: CommuteModel by viewModels {
        viewModelFactory {
            initializer {
                val store = PrefsKeyValues(getSharedPreferences("CapacitorStorage", MODE_PRIVATE))
                CommuteModel(store, args.country, webTexts, isPro = { MorePro.isPro(applicationContext, store, System.currentTimeMillis()) }, onSaved = { WidgetRefresh.now(applicationContext); com.metranos.trainradar.NativeShortcuts.sync(applicationContext, args.country) })
            }
        }
    }

    /** Step N5: "I'm on this train": the trips log the WebView app keeps. */
    private val tripLog: TripLogModel by viewModels {
        viewModelFactory {
            initializer {
                val store = PrefsKeyValues(getSharedPreferences("CapacitorStorage", MODE_PRIVATE))
                TripLogModel(
                    store,
                    isPro = { MorePro.isPro(applicationContext, store, System.currentTimeMillis()) },
                    trainNow = { number, tripId -> (model as? EngineMapViewModel)?.trainNow(number, tripId) },
                )
            }
        }
    }

    /** Step N6: the journey planner, on the engine's map only. */
    private val routes: RouteModel by viewModels {
        viewModelFactory {
            initializer {
                val map = model as EngineMapViewModel
                // The UK, where there are buses: trains and buses together, with walks (step N7).
                val mixed = if (Buses.offered(args.country, args.bus)) EngineMixed(map, args.bus, { url -> String(Https.get(url), Charsets.UTF_8) }) else null
                // "Start" on a journey: the phone's get-off alerts, the same service the WebView app starts.
                val go = object : GoAlerts {
                    override fun start(tripJson: String): String {
                        if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                        return NativeTrips.start(applicationContext, tripJson)
                    }

                    override fun stop() = NativeTrips.stop(applicationContext)
                }
                RouteModel(EngineRoutes(map, mixed), Format(webTexts, args.zone), cities = args.country == "es", stepFree = stepFree?.let { it::of }, alerts = go)
            }
        }
    }

    /** The web app's texts in its language (the sheets, the search). */
    private val webTexts by lazy { WebTexts.fromAssets(assets, args.lang) }
    private val countries by lazy { CountrySwitch(this, args, { webTexts }) }
    private var location by mutableStateOf(LocationState.OFF)
    private var locationJob: Job? = null
    private val reader by lazy { LocationReader(this) }
    private val askLocation = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted.values.any { it }) startLocation() else location = LocationState.DENIED
    }

    /** The get-off alerts are notifications (Android 13+ asks). */
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    /** London's step-free stations (the UK, where there are buses and a live bucket): read-only. */
    private val stepFree: StepFree? by lazy {
        if (Buses.offered(args.country, args.bus) && args.live.startsWith("https://")) StepFree({ name -> String(Https.get(args.live + name), Charsets.UTF_8) }) else null
    }

    /** A report needs one fix: the permission is asked, and "My location" stays as it was. */
    private val askForReport = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Pro.installMore() // More's Pro row (step N5)
        val parsed = NativeMapArgs.parse(intent.getStringExtra(EXTRA_ARGS))
        if (parsed == null) {
            finish()
            return
        }
        args = parsed
        settings = loadSettings()
        val m = model as TrainMapModel
        m.setMatrix(settings.matrix, settings.scheduled)
        (m as? EngineMapViewModel)?.setCab(settings.cab)
        // A link's train or station (step N4), once: not again after a rotation.
        if (savedInstanceState == null && args.open.startsWith("busstop:")) {
            if (Buses.offered(args.country, args.bus)) buses.openLinkStop(args.open.removePrefix("busstop:"))
        } else if (savedInstanceState == null && args.open.startsWith("busroute:")) {
            if (Buses.offered(args.country, args.bus)) buses.openLinkRoute(args.open.removePrefix("busroute:"))
        } else if (args.open.startsWith("commute:")) {
            // Opened below, once the stations are in (it needs the planner).
        } else if (savedInstanceState == null && args.open.isNotEmpty()) {
            (m as? EngineMapViewModel)?.openLink(args.open)
        }
        val tx = NativeTexts(args.lang)
        // Google's map for the country picker; for the main map, Google's
        // when it can be shown and the phone is online, else the app's own
        // (OpenStreetMap's data), which every phone can show.
        val mapAvailable = mapAvailable(this)
        val googleMap = mapAvailable && online(this)
        val osmMap = osmCapable(this)
        enableEdgeToEdge()
        // Read the feeds only while the screen is visible.
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { m.run() } }
        // The trips in progress are followed while the screen shows (My trips, step N5).
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    kotlinx.coroutines.delay(TripLogModel.TRACK_MS)
                    tripLog.track()
                }
            }
        }
        val n = if (m is EngineMapViewModel) notices else null
        if (n != null) lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { n.run() } }
        // Spain: the delay alerts while the app is open, every minute, from the trains on the map
        // (the background check reads the public summary every 15 minutes).
        if (args.country == "es" && m is EngineMapViewModel) {
            lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.STARTED) {
                    while (true) {
                        kotlinx.coroutines.delay(60_000)
                        if (!com.metranos.trainradar.NativeAlerts.isOn(applicationContext)) continue
                        val rows = favs.ui.value.items.filter { !it.station }.mapNotNull { f ->
                            m.trainNow(f.id)?.let { (info, _) ->
                                val o = org.json.JSONObject(info)
                                com.metranos.trainradar.NativeAlerts.liveRow(f.id, if (o.has("delay") && !o.isNull("delay")) o.optInt("delay") else null, o.optBoolean("canceled"))
                            }
                        }
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.metranos.trainradar.NativeAlerts.checkLive(applicationContext, rows) }
                    }
                }
            }
        }
        val first = intent.getBooleanExtra(EXTRA_FIRST, false)
        // What the WebView page did at start, now that none loads: the widgets' and the alerts' settings,
        // Play's update check, and (on every resume, below) Play's answer about Pro.
        if (savedInstanceState == null) {
            lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) { runCatching { NativeStartup.run(applicationContext, args.lang, args.roots?.liveBase.orEmpty(), args.country) } }
        }
        updates = runCatching { com.metranos.trainradar.InAppUpdates(this) }.getOrNull()
        // The downloaded countries renew themselves: a little after each time the screen shows.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                kotlinx.coroutines.delay(20_000)
                val codes = (listOf(args.country) + (args.roots?.countries ?: emptyList())).distinct()
                val bases = codes.associateWith { code -> if (code == args.country) args.remote else args.roots?.argsFor(code, args)?.remote.orEmpty() }
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching { com.metranos.trainradar.nativeapp.downloads.PackRenewal.run(applicationContext, bases) }
                }
            }
        }
        setContent {
            // The app's first screen: Back leaves the app, not to the page loaded underneath.
            // (Declared first: the sheets' own Back handlers, declared later, come before it.)
            androidx.activity.compose.BackHandler(enabled = first) { finishAffinity() }
            // The brand theme: colours, Nunito and Inter, motion that follows "Remove animations".
            BrandTheme {
                val ui by m.ui.collectAsStateWithLifecycle()
                val card by m.card.collectAsStateWithLifecycle()
                val layers by m.layers.collectAsStateWithLifecycle()
                val near by m.near.collectAsStateWithLifecycle()
                val detail by m.detail.collectAsStateWithLifecycle()
                val search by m.search.collectAsStateWithLifecycle()
                val focus by m.focus.collectAsStateWithLifecycle()
                var current by remember { mutableStateOf(settings) }
                var more by remember { mutableStateOf(false) }
                val actions = remember {
                    SheetActions(
                        onClose = { m.select(null) },
                        onBack = m::back,
                        onShare = ::share,
                        onLink = ::openLink,
                        onTrain = m::openTrain,
                        onDeparture = m::openDeparture,
                        onStop = m::openStop,
                        onAllStops = m::showAllStops,
                        onArriving = m::setArriving,
                        onFollow = {},
                        onWhen = m::setWhen,
                        onDayStop = m::openDayStop,
                    )
                }
                // The N0 fallback (no engine) has no sheets: its card stays.
                val sheets = if (m is EngineMapViewModel) {
                    SheetState(detail, search, focus, webTexts, actions, m::search, m::pickTrain, m::pickPlace, m::openStation, m::openTrainDay)
                } else {
                    null
                }
                var noticesOpen by remember { mutableStateOf<NoticesSheet?>(null) }
                var routeOpen by remember { mutableStateOf(false) }
                val busHooks = if (Buses.offered(args.country, args.bus)) {
                    val bm = buses
                    val busMode by bm.mode.collectAsStateWithLifecycle()
                    val busUi by bm.ui.collectAsStateWithLifecycle()
                    val busCard by bm.card.collectAsStateWithLifecycle()
                    val busStop by bm.stop.collectAsStateWithLifecycle()
                    // Read the tiles only while the screen is visible.
                    LifecycleStartEffect(busMode) {
                        bm.reloadStopFavs()
                        bm.reloadRouteFavs()
                        bm.start()
                        onStopOrDispose { bm.pause() }
                    }
                    val bikesUi by bm.bikes.collectAsStateWithLifecycle()
                    LifecycleStartEffect(bikesUi.on) {
                        bm.startBikes()
                        onStopOrDispose { bm.stopBikes() }
                    }
                    BusHooks(busMode, busUi, busCard, busStop, webTexts, onMode = { on -> if (on) m.select(null); bm.setMode(on) }, onView = bm::setView, onBus = bm::tapBus, onStop = bm::tapStop, onRoute = bm::toggleRoute, onClose = bm::close,
                        search = bm.search.collectAsStateWithLifecycle().value, onSearch = bm::search, onPickStop = bm::pickStop, onPickRoute = bm::pickRoute,
                        focus = bm.focus.collectAsStateWithLifecycle().value,
                        journey = bm.journey.collectAsStateWithLifecycle().value, onJourneyEnd = bm::journeyEnd, onJourneyClose = bm::closeJourney,
                        bikes = bikesUi, onBikes = bm::setBikes, onDock = bm::tapDock, onStopFav = bm::toggleStopFav, onRouteFav = bm::toggleRouteFav,
                    )
                } else {
                    null
                }
                val unread = n?.unread?.collectAsStateWithLifecycle()?.value ?: 0
                val hooks = if (n != null) {
                    NoticesHooks(
                        unread, webTexts,
                        onNotices = { noticesOpen = NoticesSheet.NOTICES },
                        onDelays = {
                            noticesOpen = NoticesSheet.DELAYS
                            n.setDelaysOpen(true)
                        },
                        onBounds = n::setBounds,
                    )
                } else {
                    null
                }
                val shareNotice = n?.let { model ->
                    { tripId: String, number: String, kind: String ->
                        lifecycleScope.launch { model.noticeMessage(tripId, number, kind)?.let { (title, text) -> share(title, text) } }
                        Unit
                    }
                }
                val reportHooks = if (m is EngineMapViewModel && reports.offered) {
                    val r = reports
                    val rui by r.ui.collectAsStateWithLifecycle()
                    if (rui.askConsent) {
                        ReportsConsent(webTexts, args.site.takeIf { it.isNotEmpty() }?.let { "${it}legal/privacy.html#reports" }, onAnswer = r::consent, onLink = ::openLink)
                    }
                    ReportHooks(rui, onShow = r::show, onHide = r::hide, onToggle = r::toggle, onPick = r::pick, onUndo = r::undo, onDispute = r::dispute)
                } else {
                    null
                }
                stepFree?.let { sf ->
                    // Read now and every five minutes while the screen shows (TfL's own file every six hours).
                    LifecycleStartEffect(sf) {
                        val job = lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                            while (true) {
                                sf.refresh()
                                kotlinx.coroutines.delay(StepFree.TRAVELLERS_EVERY_MS)
                            }
                        }
                        onStopOrDispose { job.cancel() }
                    }
                }
                val favUi by favs.ui.collectAsStateWithLifecycle()
                // Coming back from the WebView app: it may have changed them.
                LifecycleStartEffect(Unit) {
                    favs.reload()
                    commutes.reload()
                    tripLog.reload()
                    onStopOrDispose {}
                }
                // The replay (Pro, Spain): every train at a past moment, from the recorder's files next to the live feeds.
                val replayRoot = remember { NoticesHistory.root(args.roots?.liveBase.orEmpty()).takeIf { args.country == "es" && it.isNotEmpty() && m is EngineMapViewModel } }
                var replay by remember { mutableStateOf<ReplayModel?>(null) }
                val rui = replay?.ui?.collectAsStateWithLifecycle()?.value
                val favHooks = if (m is EngineMapViewModel) FavHooks(favUi, favs::toggleStation, favs::toggleTrain) else null
                val commuteUi by commutes.ui.collectAsStateWithLifecycle()
                // A saved commute opens the planner between its ends: the next trains, with live delays.
                fun openCommute(c: Commute?) {
                    val em = m as? EngineMapViewModel ?: return
                    val all = em.stations()
                    val from = all.firstOrNull { it.id == c?.from?.id } ?: return
                    val to = all.firstOrNull { it.id == c?.to?.id } ?: return
                    em.search(null)
                    routes.open(from = End.OfStation(from), to = End.OfStation(to))
                    em.select(null)
                    routeOpen = true
                }
                // A commute's shortcut (trainradar://commute/<cc>/<index>): that commute's next trains, once.
                var linkDone by rememberSaveable { mutableStateOf(false) }
                if (args.open.startsWith("commute:") && !linkDone) {
                    LaunchedEffect(Unit) {
                        val em = m as? EngineMapViewModel ?: return@LaunchedEffect
                        repeat(60) {
                            if (em.stations().isNotEmpty()) {
                                linkDone = true
                                args.open.removePrefix("commute:").toIntOrNull()?.let { i ->
                                    commutes.reload()
                                    if (i in commutes.ui.value.state.list.indices) {
                                        commutes.select(i)
                                        openCommute(commutes.ui.value.state.current)
                                    }
                                }
                                return@LaunchedEffect
                            }
                            kotlinx.coroutines.delay(500)
                        }
                    }
                }
                val commuteHooks = if (m is EngineMapViewModel) CommuteHooks(
                    commuteUi,
                    onFrom = commutes::from,
                    onTo = { st -> if (commutes.to(st)) openCommute(commutes.ui.value.state.current) },
                    onOpen = { i ->
                        commutes.select(i)
                        openCommute(commutes.ui.value.state.current)
                    },
                    onSwap = commutes::swap,
                    onRemove = commutes::remove,
                    onJourney = { days, remind, notify -> commutes.updateJourney(days, remind, notify) },
                    onForgetJourney = commutes::forgetJourney,
                    // Background alerts follow Spain's commutes (AlertsWorker).
                    alerts = args.country == "es",
                    journeyRuns = (m as? EngineMapViewModel)?.let { em -> { legs -> em.journeyRuns(legs, Format(webTexts, args.zone)::clock) } },
                    isoDay = java.time.LocalDate.now(Format(webTexts, args.zone).zoneId).dayOfWeek.value,
                    delayText = Format(webTexts, args.zone)::delay,
                ) else null
                // Spain's delay history, from the history server the WebView app asks too.
                val historyModel = remember {
                    NativeStart.configText(applicationContext, "apiBase")
                        .takeIf { args.country == "es" && it.startsWith("https://") && it.endsWith("/") }
                        ?.let { base -> HistoryModel(base) { url -> String(com.metranos.trainradar.nativeapp.live.Https.get(url), Charsets.UTF_8) } }
                }
                var historyView by remember { mutableStateOf<HistoryView?>(null) }
                val historyHooks = remember(historyModel) { historyModel?.let { HistoryHooks({ v -> historyView = v }, historyModel::teaser) } }
                val hv = historyView
                if (hv != null && historyModel != null) {
                    val gate = rememberProGate(args.lang)
                    val pro by gate.collectPro()
                    HistoryDialog(
                        hv, historyModel, pro, remember { NativeStart.configText(applicationContext, "historySince") }, Format(webTexts, args.zone),
                        onPro = { gate.open(ProFeature.HISTORY) }, onLink = ::openLink, onClose = { historyView = null },
                    )
                }
                val tripsOn by tripLog.active.collectAsStateWithLifecycle()
                // "Am I on this train?" sure of it: the trip logs itself (Pro).
                val sure = near?.sure
                LaunchedEffect(sure) { sure?.let { tripLog.auto(it.first, it.second) } }
                val tripHooks = if (m is EngineMapViewModel) {
                    val store = PrefsKeyValues(getSharedPreferences("CapacitorStorage", MODE_PRIVATE))
                    TripLogHooks(tripsOn, MorePro.isPro(applicationContext, store, System.currentTimeMillis())) { number, tripId ->
                        // Without Pro: what Pro gives.
                        if (!tripLog.toggle(number, tripId)) MorePro.entry?.open?.invoke(this@NativeMapActivity, args.lang)
                    }
                } else {
                    null
                }
                CompositionLocalProvider(LocalTripLog provides tripHooks, LocalHistory provides historyHooks, LocalCommutes provides commuteHooks, LocalFavs provides favHooks, LocalNoticeShare provides shareNotice, LocalReports provides reportHooks, LocalStepFree provides stepFree) { LiveMapScreen(
                    if (rui != null) ui.copy(trains = rui.trains, loading = false, offline = false, failed = false) else ui,
                    card, layers, near, current, args.country, args.start, args.sizeFactor, tx, true, location,
                    googleMap = googleMap,
                    osmMap = osmMap,
                    // A replayed train has no sheet: only the live ones open.
                    onSelect = { k -> if (rui == null) m.select(k) },
                    onSettings = {
                        current = it
                        settings = it
                        saveSettings(it)
                        m.setMatrix(it.matrix, it.scheduled)
                        (m as? EngineMapViewModel)?.setCab(it.cab)
                    },
                    onLocation = ::toggleLocation,
                    onBack = { if (first) finishAffinity() else finish() },
                    showBack = !first,
                    sheets = sheets,
                    notices = hooks,
                    onMore = { more = true },
                    onCountry = countries::open,
                    buses = busHooks,
                    onRoute = if (m is EngineMapViewModel) {
                        { id: String? ->
                            routes.open(from = id?.let { sid -> m.stations().firstOrNull { it.id == sid } }?.let(End::OfStation))
                            m.select(null)
                            routeOpen = true
                        }
                    } else {
                        null
                    },
                ) }
                if (m is EngineMapViewModel) {
                    RouteHost(routes, routeOpen, webTexts, onClose = { routeOpen = false }, onTrain = m::openDeparture, onGoLocation = {
                        // "My location" asks for the leave; then the alerts are tried again.
                        toggleLocationOn()
                        lifecycleScope.launch {
                            kotlinx.coroutines.delay(8_000)
                            routes.startGoAlerts()
                        }
                    }, onSave = { i ->
                        // "Save to my commutes" (step N5): the journey's trains on the commute between its ends.
                        val f = Format(webTexts, args.zone)
                        val found = routes.saveLegsAt(i)
                        val legs = found?.first
                        val all = (m as? EngineMapViewModel)?.stations().orEmpty()
                        val from = all.firstOrNull { it.id == legs?.firstOrNull()?.from }
                        val to = all.firstOrNull { it.id == legs?.lastOrNull()?.to }
                        if (found != null && legs != null && from != null && to != null) {
                            // The days default from the day the journey leaves, in the country's time zone.
                            val isoDay = java.time.Instant.ofEpochSecond(found.second).atZone(f.zoneId).dayOfWeek.value
                            val saved = commutes.saveJourney(
                                CommuteStation(from.id, from.name, from.lon, from.lat), CommuteStation(to.id, to.name, to.lon, to.lat), legs, isoDay,
                            )
                            // Without Pro: what Pro gives.
                            if (!saved) MorePro.entry?.open?.invoke(this@NativeMapActivity, args.lang)
                        }
                    }, saveNote = commuteUi.message)
                }
                // "Mine" in Notices and "only my commute" in Delays: the favourite stations, and with Pro the saved
                // commutes (the stations between their ends and the lines their trains run on, from the engine).
                val myCommutes = if (MorePro.isPro(applicationContext, PrefsKeyValues(getSharedPreferences("CapacitorStorage", MODE_PRIVATE)), System.currentTimeMillis())) commuteUi.state.list else emptyList()
                val favStations = favUi.items.filter { it.station }
                val noticesMine by produceState<NoticesMine?>(null, favStations, myCommutes, noticesOpen != null) {
                    if (favStations.isEmpty() && myCommutes.isEmpty()) {
                        value = null
                        return@produceState
                    }
                    val ids = favStations.map { it.id }.toMutableSet()
                    val lines = HashSet<String>()
                    val em = m as? EngineMapViewModel
                    if (em != null && noticesOpen != null) {
                        for (c in myCommutes) {
                            em.readEngine { e ->
                                val between = org.json.JSONArray(e.betweenStationsJson(c.from.id, c.to.id))
                                for (k in 0 until between.length()) ids += between.optJSONObject(k)?.optString("id").orEmpty()
                                val rows = org.json.JSONArray(e.commuteJson(c.from.id, c.to.id, System.currentTimeMillis(), 24 * 3600, 50))
                                for (k in 0 until rows.length()) rows.optJSONObject(k)?.optString("route")?.takeIf { it.isNotEmpty() }?.let { lines += it }
                            }
                        }
                    }
                    ids += myCommutes.flatMap { listOf(it.from.id, it.to.id) }
                    value = NoticesMine(ids - "", favStations.map { it.title }, lines, commutes = myCommutes.isNotEmpty())
                }
                if (n != null && m is EngineMapViewModel) {
                    NoticesHost(
                        n, noticesOpen, Format(webTexts, args.zone), args.zone, m::lineColor, m::regionName,
                        onClose = {
                            if (noticesOpen == NoticesSheet.DELAYS) n.setDelaysOpen(false)
                            noticesOpen = null
                        },
                        onTrain = m::openDeparture,
                        onStop = { s -> m.openStop(s.name, s.lat ?: Double.NaN, s.lon ?: Double.NaN) },
                        onLink = ::openLink,
                        mine = noticesMine,
                        commutes = myCommutes.map { Triple("${it.from.name} → ${it.to.name}", it.from.id, it.to.id) },
                        // Spain: the notices the recorder saw on past days (Pro), next to the live feeds.
                        history = remember {
                            NoticesHistory.root(args.roots?.liveBase.orEmpty()).takeIf { args.country == "es" && it.isNotEmpty() }?.let { root ->
                                val store = PrefsKeyValues(getSharedPreferences("CapacitorStorage", MODE_PRIVATE))
                                NoticesHistorySource(
                                    root, NativeStart.configText(applicationContext, "historySince"),
                                    pro = { MorePro.isPro(applicationContext, store, System.currentTimeMillis()) },
                                    onPro = { MorePro.entry?.open?.invoke(this@NativeMapActivity, args.lang) },
                                    get = { url -> fetched(url) },
                                )
                            }
                        },
                    )
                }
                countries.Host(mapAvailable, m as? AreaMap)
                // More (step N4), over the map: settings shared with the WebView app, backup, About.
                if (more) MoreHost(
                    args, ui.trains.size.takeIf { !ui.loading && !ui.offline && !ui.failed }, onDismiss = { more = false },
                    onReplay = replayRoot?.let { root ->
                        {
                            more = false
                            m.select(null)
                            replay?.close()
                            replay = ReplayModel(lifecycleScope, ReplayData(root, { url -> runCatching { com.metranos.trainradar.nativeapp.live.Https.get(url) }.getOrNull() })).also { it.start() }
                        }
                    },
                )
                // The replay's controls, over the map's foot (step N8): Back returns to the live trains.
                val r = replay
                if (r != null && rui != null) {
                    androidx.activity.compose.BackHandler {
                        r.close()
                        replay = null
                    }
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                        ReplayBar(rui, webTexts, Format(webTexts, args.zone).zoneId, r, onLive = {
                            r.close()
                            replay = null
                        })
                    }
                }
            }
        }
    }

    /** Android's share sheet with the text and the site's link (web: share()). */
    private fun share(title: String, text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, title).putExtra(Intent.EXTRA_TEXT, text)
        runCatching { startActivity(Intent.createChooser(send, title)) }
    }

    /** An operator's or source's page (fixed https addresses in the code), in the browser. */
    /** An https address's text, telling "not there" (404) from "couldn't be read". */
    private fun fetched(url: String): Fetched = try {
        Fetched.Text(String(com.metranos.trainradar.nativeapp.live.Https.get(url), Charsets.UTF_8))
    } catch (e: java.io.IOException) {
        if (e.message?.startsWith("HTTP 404") == true) Fetched.Missing else Fetched.Failed
    } catch (e: RuntimeException) {
        Fetched.Failed
    }

    private fun openLink(url: String) {
        if (!url.startsWith("https://")) return
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
    }

    /** "My location": on (asking Android first if needed) or off. */
    /** "My location" on, asking Android first if needed (the get-off alerts need it). */
    private fun toggleLocationOn() {
        if (location != LocationState.ON && location != LocationState.LOCATING) toggleLocation()
    }

    private fun toggleLocation() {
        if (location == LocationState.ON || location == LocationState.LOCATING) {
            stopLocation()
        } else if (reader.permitted()) {
            startLocation()
        } else {
            askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
    }

    private fun startLocation() {
        if (!reader.phoneLocationOn()) {
            location = LocationState.PHONE_OFF
            return
        }
        location = LocationState.LOCATING
        val m = model as TrainMapModel
        locationJob?.cancel()
        // Fixes only while the screen is visible; each only to the engine.
        locationJob = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                reader.fixes().collect { f ->
                    location = LocationState.ON
                    m.onFix(f.lat, f.lon, f.accuracyM)
                }
            }
        }
    }

    private fun stopLocation() {
        locationJob?.cancel()
        locationJob = null
        location = LocationState.OFF
        (model as TrainMapModel).locationOff()
    }

    /** The Layers sheet's settings, kept on the phone (its own preferences file); the matrix as the web keeps it. */
    private fun loadSettings(): MapSettings {
        val p = getSharedPreferences(PREFS, MODE_PRIVATE)
        val rows = LayerMatrix.rowsFor(args.country, true)
        return MapSettings(
            LayerMatrix.load(p.getString(LayerMatrix.storeKey(args.country), null), rows),
            stopped = p.getBoolean("stopped", true),
            scheduled = p.getBoolean("scheduled", true),
            satellite = p.getBoolean("satellite", false),
            osm = p.getBoolean("osm", false),
            cab = p.getBoolean("cab", false),
        )
    }

    private fun saveSettings(s: MapSettings) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString(LayerMatrix.storeKey(args.country), s.matrix.store())
            .putBoolean("stopped", s.stopped).putBoolean("scheduled", s.scheduled).putBoolean("satellite", s.satellite).putBoolean("osm", s.osm).putBoolean("cab", s.cab)
            .apply()
    }

    companion object {
        private const val PREFS = "native-map"

        /** The web app's arguments, as JSON (NativeMapArgs). */
        const val EXTRA_ARGS = "args"

        /** The app opened on this screen (MainActivity): it is the app's first screen, and Back leaves the app. */
        const val EXTRA_FIRST = "first"

        /**
         * The map opened again in place of [from] (another country, language
         * or train size): it is still the app's first screen if [from] was,
         * so it shows no arrow back (the arrow appeared after a country
         * switch, and left the app).
         */
        fun keepFirst(next: Intent, from: android.app.Activity): Intent =
            next.putExtra(EXTRA_FIRST, from.intent?.getBooleanExtra(EXTRA_FIRST, false) == true)

        private const val KEY_META = "com.google.android.geo.API_KEY"

        /** The intent that opens it; null when the arguments aren't ones it accepts. */
        @JvmStatic
        fun intent(context: Context, argsJson: String?): Intent? {
            val a = NativeMapArgs.parse(argsJson) ?: return null
            return Intent(context, NativeMapActivity::class.java).putExtra(EXTRA_ARGS, a.toJson())
        }

        fun feedSource(context: Context, live: String, status: Boolean): FeedSource? = when {
            HttpFeedSource.isHttpsBase(live) -> HttpFeedSource(live, status)
            AssetFeedSource.isAssetDir(live) -> AssetFeedSource(context.assets, live)
            else -> null
        }

        /**
         * The phone has a connection now. Offline, the main map is the app's
         * own: Google's can't be counted on without one. Unknown counts as
         * online.
         */
        fun online(context: Context): Boolean {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager ?: return true
            return try {
                val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
                caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
            } catch (e: SecurityException) {
                true
            }
        }

        /**
         * The app's own map can be drawn: MapLibre's OpenGL ES build needs
         * OpenGL ES 3.0, and stops the app on a phone without it. There the
         * map isn't created at all (Google's only, or the trains as a list).
         */
        fun osmCapable(context: Context): Boolean {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager ?: return false
            return am.deviceConfigurationInfo.reqGlEsVersion >= 0x00030000
        }

        /** Google's map can be shown: a Maps key in the build and Google Play services. */
        fun mapAvailable(context: Context): Boolean {
            val key = try {
                context.packageManager.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
                    .metaData?.getString(KEY_META)
            } catch (e: PackageManager.NameNotFoundException) {
                null
            }
            if (key.isNullOrBlank()) return false
            return GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
        }
    }
}
