package com.metranos.trainradar

import android.content.Context
import android.net.Uri
import androidx.core.content.pm.ShortcutManagerCompat
import com.metranos.trainradar.nativeapp.commute.Commutes
import com.metranos.trainradar.nativeapp.favs.Favs
import com.metranos.trainradar.nativeapp.more.Favourites
import com.metranos.trainradar.nativeapp.more.MorePro
import com.metranos.trainradar.nativeapp.more.PrefsKeyValues

/**
 * The launcher's long-press shortcuts (web/main.js syncShortcuts, which the
 * WebView page set at every start and after every change): with Pro, the
 * favourite stations, the first saved commute and the favourite trains of
 * the country shown, four at most; without Pro, none.
 */
object NativeShortcuts {
    data class Item(val id: String, val label: String, val url: String, val kind: String)

    /** web/js/native.js shortcutLink: trainradar://<kind>/<cc>/<id>, the id encoded as encodeURIComponent does. */
    fun link(kind: String, country: String, id: String): String = "trainradar://$kind/$country/${Uri.encode(id)}"

    /** [stations] and [trains] as (id or number, name or label), in the favourites' order; [commute]: the first saved one's "A → B". */
    fun items(country: String, stations: List<Pair<String, String>>, commute: String?, trains: List<Pair<String, String>>, link: (String, String, String) -> String = ::link): List<Item> =
        (stations.map { Triple("station", it.first, it.second) } + listOfNotNull(commute?.let { Triple("commute", "0", it) }) + trains.map { Triple("train", it.first, it.second.ifEmpty { it.first }) })
            .take(4)
            .map { (kind, id, label) -> Item("$kind-$country-$id", label.take(24), link(kind, country, id), kind) }

    /** Sets them from what is stored now. Quiet when the launcher refuses (rate limits, no shortcuts). */
    fun sync(context: Context, country: String) {
        try {
            val store = PrefsKeyValues(context.getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE))
            if (!MorePro.isPro(context, store, System.currentTimeMillis())) {
                ShortcutManagerCompat.setDynamicShortcuts(context, emptyList())
                return
            }
            val favs = Favs.items(Favourites.parse(store.get(Favourites.storeKey(country))))
            val first = Commutes.parse(store.get(Commutes.storeKey(country))).list.firstOrNull()
            val all = items(
                country,
                favs.filter { it.station }.map { it.id to it.title },
                first?.let { "${it.from.name} → ${it.to.name}" },
                favs.filter { !it.station }.map { it.id to it.title },
            )
            val max = minOf(4, ShortcutManagerCompat.getMaxShortcutCountPerActivity(context))
            ShortcutManagerCompat.setDynamicShortcuts(
                context,
                all.filter { TrainRadarPlugin.ourLink(it.url) }.take(max).map { TrainRadarPlugin.shortcut(context, it.id, it.label, it.url, it.kind) },
            )
        } catch (e: RuntimeException) {
            // Rate-limited by the launcher, or no shortcuts here: the next change tries again.
        }
    }
}
