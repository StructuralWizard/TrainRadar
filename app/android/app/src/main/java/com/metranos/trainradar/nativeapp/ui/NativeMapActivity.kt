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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.metranos.trainradar.NativeTexts
import com.metranos.trainradar.nativeapp.live.AssetFeedSource
import com.metranos.trainradar.nativeapp.live.FeedSource
import com.metranos.trainradar.nativeapp.live.HttpFeedSource
import com.metranos.trainradar.nativeapp.live.LiveFeed

/**
 * The first native screen (docs/plan-native-android.md, step N0): Google's
 * map with Spain's live trains, opened from the web app's More → "Native app
 * (preview)" (off by default). Not exported: only the app opens it, with
 * the feeds' base from the web bundle's configuration.
 */
class NativeMapActivity : ComponentActivity() {
    private val model: LiveMapViewModel by viewModels {
        viewModelFactory { initializer { LiveMapViewModel(LiveFeed(source!!)) } }
    }
    private var source: FeedSource? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        source = sourceFor(this, intent.getStringExtra(EXTRA_LIVE).orEmpty(), intent.getBooleanExtra(EXTRA_STATUS, false))
        if (source == null) {
            finish()
            return
        }
        val tx = NativeTexts(intent.getStringExtra(EXTRA_LANG) ?: "es")
        val mapAvailable = mapAvailable(this)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                val state by model.state.collectAsStateWithLifecycle()
                LiveMapScreen(state, tx, mapAvailable, onBack = { finish() })
            }
        }
    }

    companion object {
        /** The feeds' base: an https URL, or a directory bundled in the APK ("rt/"). */
        const val EXTRA_LIVE = "live"

        /** Whether the base has the live bucket's status.json. */
        const val EXTRA_STATUS = "status"

        /** The language chosen in the app (web/js/i18n.js codes). */
        const val EXTRA_LANG = "lang"

        private const val KEY_META = "com.google.android.geo.API_KEY"

        /** The intent that opens it; null when the base isn't one it accepts. */
        @JvmStatic
        fun intent(context: Context, live: String?, status: Boolean, lang: String?): Intent? {
            if (live == null || (!HttpFeedSource.isHttpsBase(live) && !AssetFeedSource.isAssetDir(live))) return null
            return Intent(context, NativeMapActivity::class.java)
                .putExtra(EXTRA_LIVE, live)
                .putExtra(EXTRA_STATUS, status && HttpFeedSource.isHttpsBase(live))
                .putExtra(EXTRA_LANG, lang ?: "es")
        }

        fun sourceFor(context: Context, live: String, status: Boolean): FeedSource? = when {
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
