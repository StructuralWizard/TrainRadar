package com.metranos.trainradar.nativeapp.pro

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.metranos.trainradar.nativeapp.text.WebTexts
import com.metranos.trainradar.nativeapp.ui.theme.BrandTheme
import kotlinx.coroutines.launch

/**
 * The Pro screen (step N5), opened by a [ProGate]: from the More sheet's Pro
 * card, or by a gated screen naming its feature. Not exported. Play is asked
 * again each time it resumes (back from Play's subscriptions page, say).
 */
class ProActivity : ComponentActivity() {
    private val billing by lazy { Pro.billing(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val lang = intent.getStringExtra(EXTRA_LANG).orEmpty().ifEmpty { "es" }
        val feature = ProFeature.of(intent.getStringExtra(EXTRA_FEATURE))
        val tx = WebTexts.fromAssets(assets, lang)
        // White icons: the status bar is on the navy banner in both themes.
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        setContent {
            BrandTheme {
                val state by billing.state.collectAsStateWithLifecycle()
                val actions = remember {
                    ProActions(
                        onBack = ::finish,
                        onBuy = { id -> lifecycleScope.launch { billing.buy(ActivityHost(this@ProActivity), id) } },
                        onRestore = { lifecycleScope.launch { billing.restore() } },
                        onManage = ::manage,
                    )
                }
                ProScreen(state, tx, feature, actions)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        billing.refreshAsync()
    }

    /** Play's subscriptions page for this app (cordova-plugin-purchase's manageSubscriptions). */
    private fun manage() {
        val url = "https://play.google.com/store/account/subscriptions?package=$packageName"
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    companion object {
        const val EXTRA_LANG = "lang"
        const val EXTRA_FEATURE = "feature"

        /** Opens the Pro screen in [lang] (the web's code), [feature] first when a gated screen asks. */
        fun intent(context: Context, lang: String, feature: ProFeature? = null): Intent =
            Intent(context, ProActivity::class.java).putExtra(EXTRA_LANG, lang).apply {
                if (feature != null) putExtra(EXTRA_FEATURE, feature.name)
            }
    }
}
