package com.metranos.trainradar.nativeapp.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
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
import com.metranos.trainradar.NativeTexts
import com.metranos.trainradar.nativeapp.engine.AssetDataSource
import com.metranos.trainradar.nativeapp.engine.HttpDataSource
import com.metranos.trainradar.nativeapp.engine.RefDataLoader
import com.metranos.trainradar.nativeapp.engine.RustEngine
import com.metranos.trainradar.nativeapp.live.AssetFeedSource
import com.metranos.trainradar.nativeapp.live.FeedSource
import com.metranos.trainradar.nativeapp.live.HttpFeedSource
import com.metranos.trainradar.nativeapp.live.LiveFeed
import kotlinx.coroutines.launch

/**
 * The native map (docs/plan-native-android.md, steps N0 and N1): Google's map
 * with the country's trains as the engine places them, opened from the web
 * app's More → "Native app (preview)" (off by default). Where the engine's
 * library can't load, Spain's trains as the feeds' GPS fixes give them (N0).
 * Not exported: only the app opens it, with arguments it checks.
 */
class NativeMapActivity : ComponentActivity() {
    private lateinit var args: NativeMapArgs
    private val model: ViewModel by viewModels {
        viewModelFactory {
            initializer {
                val tx = NativeTexts(args.lang)
                val feeds = feedSource(this@NativeMapActivity, args.live, args.status)
                if (RustEngine.available()) {
                    val own = if (args.data.isNotEmpty()) AssetDataSource(assets, args.data) else null
                    val far = if (args.remote.isNotEmpty()) HttpDataSource(args.remote) else null
                    EngineMapViewModel(args.country, RefDataLoader(own, far), feeds, tx, args.sizeFactor)
                } else {
                    // Spain's feeds only: the GPS fixes need no timetable.
                    LiveMapViewModel(LiveFeed(feeds ?: AssetFeedSource(assets, "rt/")), tx)
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val parsed = NativeMapArgs.parse(intent.getStringExtra(EXTRA_ARGS))
        if (parsed == null) {
            finish()
            return
        }
        args = parsed
        val m = model as TrainMapModel
        val tx = NativeTexts(args.lang)
        val mapAvailable = mapAvailable(this)
        enableEdgeToEdge()
        // Read the feeds only while the screen is visible.
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { m.run() } }
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                val ui by m.ui.collectAsStateWithLifecycle()
                val card by m.card.collectAsStateWithLifecycle()
                val layers by m.layers.collectAsStateWithLifecycle()
                var choice by remember { mutableStateOf(loadChoice()) }
                LiveMapScreen(
                    ui, card, layers, choice, args.start, args.sizeFactor, tx, mapAvailable,
                    onSelect = m::select,
                    onChoice = { choice = it; saveChoice(it) },
                    onBack = { finish() },
                )
            }
        }
    }

    /** The Layers menu's choice, kept on the phone (its own preferences file). */
    private fun loadChoice(): LayerChoice {
        val p = getSharedPreferences(PREFS, MODE_PRIVATE)
        return LayerChoice(p.getBoolean("track", true), p.getBoolean("lines", true), p.getBoolean("stations", true), p.getBoolean("satellite", false))
    }

    private fun saveChoice(c: LayerChoice) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putBoolean("track", c.track).putBoolean("lines", c.lines).putBoolean("stations", c.stations).putBoolean("satellite", c.satellite)
            .apply()
    }

    companion object {
        private const val PREFS = "native-map"

        /** The web app's arguments, as JSON (NativeMapArgs). */
        const val EXTRA_ARGS = "args"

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
