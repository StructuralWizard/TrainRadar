package com.metranos.trainradar.nativeapp.more

import com.metranos.trainradar.NativeAlerts
import com.metranos.trainradar.nativeapp.trips.TripsDialog
import androidx.core.content.ContextCompat
import android.os.Build
import android.content.pm.PackageManager
import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.webkit.WebStorage
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import com.metranos.trainradar.nativeapp.downloads.DownloadsDialog
import com.metranos.trainradar.nativeapp.downloads.PackCountry
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import com.metranos.trainradar.nativeapp.history.History
import com.metranos.trainradar.nativeapp.live.Https
import com.metranos.trainradar.nativeapp.start.NativeStart
import kotlinx.coroutines.launch
import com.metranos.trainradar.nativeapp.reports.AndroidReports
import com.metranos.trainradar.nativeapp.reports.PrefsReportsStore
import com.metranos.trainradar.nativeapp.reports.ReportsConsent
import com.metranos.trainradar.nativeapp.reports.ReportsSettings
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.metranos.trainradar.MainActivity
import com.metranos.trainradar.WidgetRefresh
import com.metranos.trainradar.nativeapp.text.WebTexts
import com.metranos.trainradar.nativeapp.ui.NativeMapActivity
import com.metranos.trainradar.nativeapp.ui.NativeMapArgs
import com.metranos.trainradar.nativeapp.ui.theme.BrandTheme
import java.time.Instant

/**
 * More over the native map (docs/plan-native-android.md, step N4 "Settings,
 * language, More, About, backup, delete all", brand step 5): the settings
 * it shares with the WebView app, backups in the web's format, delete all.
 * [args]: what the WebView sent when it opened the map; [liveTrains]: the
 * map's live trains now, for the header.
 */
@Composable
fun MoreHost(args: NativeMapArgs, liveTrains: Int?, onDismiss: () -> Unit, onReplay: (() -> Unit)? = null) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val store = remember(context) { MoreStore(prefs(context), args.country) }
    var settings by remember { mutableStateOf(store.settings(args.lang, args.size)) }
    var message by remember { mutableStateOf<String?>(null) }
    val tx = remember(settings.lang) { WebTexts.fromAssets(context.assets, settings.lang) }
    val names = remember { HashMap<String, String>() }
    val entry = MorePro.entry
    var downloads by remember { mutableStateOf(false) }
    var trips by remember { mutableStateOf(false) }
    val pro = remember(entry) { entry?.isPro?.invoke(context) }

    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        message = runCatching { write(context, uri, store.export(Instant.now())) }
            .fold({ null }, { tx.t("proError", "error" to (it.message ?: it.javaClass.simpleName)) })
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val limit = if (MorePro.isPro(context, prefs(context), System.currentTimeMillis())) Int.MAX_VALUE else Favourites.FREE_LIMIT
        message = try {
            val r = store.import(read(context, uri), limit)
            WidgetRefresh.now(context)
            settings = store.settings(args.lang, args.size)
            MoreModel.importMessage(tx, r.added, r.skipped, r.limit)
        } catch (e: Backup.Invalid) {
            tx.t("backupBad", "why" to (e.message ?: ""))
        } catch (e: Exception) {
            tx.t("backupBad", "why" to (e.message ?: e.javaClass.simpleName))
        }
    }

    // Delay alerts (step N5): Spain's live bucket is where the background check reads.
    val alertsBase = args.roots?.liveBase.orEmpty()
    var alertsOn by remember { mutableStateOf(NativeAlerts.isOn(context)) }
    fun setAlerts(on: Boolean) {
        NativeAlerts.set(context, on, settings.lang, alertsBase)
        alertsOn = on
        message = null
    }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) setAlerts(true) else message = tx.t("alertsDenied")
    }

    var widgetInfo by remember { mutableStateOf(false) }
    // Travellers' reports (the UK): the consent both apps share, and "Delete my reports".
    val reportsStore = remember(context) { PrefsReportsStore(context) }
    val reportsOffered = ReportsSettings.offered(args.country, args.reports)
    var reportsOn by remember { mutableStateOf(reportsStore.consent) }
    var askReports by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val actions = MoreActions(
        onRow = { a ->
            when (a) {
                MoreAction.PRO -> activity?.let { entry?.open?.invoke(it, settings.lang) }
                MoreAction.TRIPS -> if (pro == true) trips = true else activity?.let { entry?.open?.invoke(it, settings.lang) }
                MoreAction.REPLAY -> if (pro == true) onReplay?.invoke() else activity?.let { entry?.open?.invoke(it, settings.lang) }
                MoreAction.WIDGET -> if (pro == true) widgetInfo = !widgetInfo else activity?.let { entry?.open?.invoke(it, settings.lang) }
                MoreAction.ALERTS -> when {
                    // Without Pro: what Pro gives.
                    pro != true -> activity?.let { entry?.open?.invoke(it, settings.lang) }
                    alertsOn -> setAlerts(false)
                    // Android 13 and later ask before the first notification.
                    Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED ->
                        askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else -> setAlerts(true)
                }
                MoreAction.LEFTY -> {
                    settings = settings.copy(lefty = !settings.lefty)
                    store.save(mapOf("lefty" to if (settings.lefty) "1" else ""))
                }
                MoreAction.TRAIN_SIZE -> {
                    val next = settings.nextTrainSize()
                    store.save(mapOf("train-size" to next))
                    activity?.let { relaunchMap(it, settings.lang, next) }
                }
                MoreAction.FEEDBACK -> openLink(context, MoreModel.ISSUES_URL)
                MoreAction.DOWNLOADS -> downloads = true
                else -> Unit
            }
        },
        onLang = { code ->
            if (code != settings.lang) {
                store.save(mapOf("lang" to code))
                WidgetRefresh.now(context)
                activity?.let { relaunchMap(it, code, settings.trainSize) }
            }
        },
        onLink = { openLink(context, it) },
        onExport = { exporter.launch(Backup.name(Instant.now())) },
        onImport = { importer.launch(arrayOf("application/json", "text/*", "application/octet-stream")) },
        onDeleteAll = { activity?.let { deleteAll(it) } },
        onReportsToggle = {
            if (reportsOn) {
                reportsStore.consent = false
                reportsOn = false
            } else {
                askReports = true
            }
        },
        onReportsForget = {
            scope.launch {
                val why = ReportsSettings.forget(
                    args.country, reportsStore, System.currentTimeMillis(),
                    random = { n -> ByteArray(n).also { java.security.SecureRandom().nextBytes(it) } },
                    post = { path, body -> AndroidReports.postJson(args.reports, path, body) },
                )
                message = if (why == null) tx.t("reportsForgotten") else tx.t("reportErrSend", "why" to why)
            }
        },
    )
    val ui = MoreUi(
        settings = settings,
        pro = pro,
        country = args.country,
        liveTrains = liveTrains,
        liveBucket = args.status,
        site = args.site,
        version = remember(context) { versionName(context) },
        message = message,
        alerts = alertsOn.takeIf { alertsBase.startsWith("https://") },
        widgetInfo = widgetInfo,
        replay = onReplay != null,
        reports = reportsOn.takeIf { reportsOffered },
    )
    BrandTheme {
        MoreSheet(
            ui, tx, actions, onDismiss,
            langName = { code -> names.getOrPut(code) { WebTexts.fromAssets(context.assets, code).t("moreLanguageValue") } },
            proCard = entry?.card,
        )
        if (askReports) {
            ReportsConsent(
                tx, args.site.takeIf { it.isNotEmpty() }?.let { "${it}legal/privacy.html#reports" },
                onAnswer = { yes ->
                    askReports = false
                    if (yes) {
                        reportsStore.consent = true
                        reportsOn = true
                    }
                },
                onLink = { openLink(context, it) },
            )
        }
        if (trips) {
            // Missed arrivals (Pro): from the history server the delay history asks, in Spain's builds.
            val api = remember(context) { NativeStart.configText(context, "apiBase").takeIf { it.startsWith("https://") && it.endsWith("/") } }
            val runsOf: ((String) -> String?)? = if (pro == true && api != null) {
                { n -> runCatching { String(Https.get(History.url(api, "train", n, 4) + "&today=1"), Charsets.UTF_8) }.getOrNull() }
            } else {
                null
            }
            TripsDialog(prefs(context), settings.lang, tx, onLink = { openLink(context, it) }, onClose = { trips = false }, runsOf = runsOf, site = args.site)
        }
        if (downloads) {
            // Step N8: each country the picker offers, with the site's data address for it.
            val countries = remember(settings.lang) {
                val codes = (listOf(args.country) + (args.roots?.countries ?: emptyList())).distinct()
                codes.map { code ->
                    val base = if (code == args.country) args.remote else args.roots?.argsFor(code, args)?.remote.orEmpty()
                    PackCountry(code, MoreModel.countryName(tx, code), base)
                }
            }
            DownloadsDialog(countries, pro == true, tx, onClose = { downloads = false })
        }
    }
}

/** The app's version ("3.9.4"; "dev" for local builds), as About shows it. */
private fun versionName(context: Context): String =
    runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "dev"

private fun prefs(context: Context): KeyValues =
    PrefsKeyValues(context.getSharedPreferences(SharedSettings.FILE, Context.MODE_PRIVATE))

private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/** The most a backup may weigh: years of trips are well under it. */
private const val MAX_BACKUP_BYTES = 8 shl 20

private fun write(context: Context, uri: Uri, text: String) {
    val out = context.contentResolver.openOutputStream(uri, "wt") ?: error("no file")
    out.use { it.write(text.toByteArray(Charsets.UTF_8)) }
}

private fun read(context: Context, uri: Uri): String {
    val input = context.contentResolver.openInputStream(uri) ?: error("no file")
    val bytes = input.use { s ->
        val buf = s.readNBytesCompat(MAX_BACKUP_BYTES + 1)
        if (buf.size > MAX_BACKUP_BYTES) throw Backup.Invalid("too large")
        buf
    }
    return bytes.toString(Charsets.UTF_8)
}

private fun java.io.InputStream.readNBytesCompat(n: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    var left = n
    while (left > 0) {
        val r = read(buf, 0, minOf(buf.size, left))
        if (r < 0) break
        out.write(buf, 0, r)
        left -= r
    }
    return out.toByteArray()
}

/** An https page (fixed addresses in the app's code and texts), in the browser. */
private fun openLink(context: Context, url: String) {
    if (!url.startsWith("https://")) return
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/**
 * The map again with another language or train size: the screen is built
 * from its arguments, so it opens anew with them (where it started).
 */
private fun relaunchMap(activity: Activity, lang: String, size: String) {
    val a = NativeMapArgs.parse(activity.intent.getStringExtra(NativeMapActivity.EXTRA_ARGS)) ?: return
    val next = Intent(activity, activity.javaClass).putExtra(NativeMapActivity.EXTRA_ARGS, a.copy(lang = lang, size = size).toJson())
    activity.startActivity(NativeMapActivity.keepFirst(next, activity))
    activity.finish()
    @Suppress("DEPRECATION")
    activity.overridePendingTransition(0, 0)
}

/**
 * Delete all (web onDelete): everything both apps keep on the phone (the
 * shared preferences, the WebView's storage, the native map's settings),
 * then the app starts again from the WebView, as the web reloads. Pro, which
 * is Play's, is untouched.
 */
private fun deleteAll(activity: Activity) {
    PrefsKeyValues(activity.getSharedPreferences(SharedSettings.FILE, Context.MODE_PRIVATE)).clear()
    activity.getSharedPreferences(NATIVE_MAP_PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    runCatching { WebStorage.getInstance().deleteAllData() }
    runCatching { WidgetRefresh.now(activity) }
    val start = Intent(activity, MainActivity::class.java).putExtra(MainActivity.EXTRA_FRESH, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    activity.startActivity(start)
    activity.finish()
}

/** NativeMapActivity's own settings file (its Layers sheet). */
private const val NATIVE_MAP_PREFS = "native-map"
