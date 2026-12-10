package com.metranos.trainradar.nativeapp.more

import android.app.Activity
import android.content.Context
import androidx.compose.runtime.Composable

/**
 * Step N5's way into More (Pro and Play billing, docs/plan-native-android.md):
 * it sets [entry] once, when the app starts. Until then More has no Pro row,
 * imports allow Pro's favourites when the WebView's cached answer says Pro
 * ([CachedPro]), and the Pro card's shine and "Your year on the rails" wait.
 */
object MorePro {
    @Volatile
    var entry: ProEntry? = null

    /** Pro now: N5's answer, else the WebView's cached one. */
    fun isPro(context: Context, store: KeyValues, nowMs: Long): Boolean =
        entry?.isPro?.invoke(context) ?: CachedPro.isPro(store.get(CachedPro.KEY), nowMs)
}

/** What N5 gives More. */
class ProEntry(
    /** Whether Pro is on now. */
    val isPro: (Context) -> Boolean,
    /** Opens the Pro screen, in the app's language (web/js/i18n.js code). */
    val open: (Activity, lang: String) -> Unit,
    /**
     * The Pro card at the top of More, in place of the plain "TrainRadar Pro"
     * row (brand step 5: the navy card and its shine, the year on the rails);
     * null keeps the row.
     */
    val card: (@Composable (pro: Boolean, onOpen: () -> Unit) -> Unit)? = null,
)
