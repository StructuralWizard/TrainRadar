package com.metranos.trainradar.nativeapp.favs

import androidx.lifecycle.ViewModel
import com.metranos.trainradar.nativeapp.more.Favourites
import com.metranos.trainradar.nativeapp.more.JsObject
import com.metranos.trainradar.nativeapp.more.KeyValues
import com.metranos.trainradar.nativeapp.text.WebTexts
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** A favourite as the screens show it. */
data class FavItem(val key: String, val station: Boolean, val title: String, val id: String, val lat: Double = Double.NaN, val lon: Double = Double.NaN)

/** The favourites and the last thing to say about them ("You already have 2 favourites…"). */
data class FavUi(val items: List<FavItem> = emptyList(), val message: String? = null, val firstSaved: Boolean = false) {
    fun has(key: String) = items.any { it.key == key }
}

/**
 * Favourite trains and stations (web/js/favourites.js ported; parsing is
 * `more/Backup.kt` Favourites): the same list the WebView app keeps, in
 * the same place (Capacitor Preferences, `favourites` for Spain,
 * `favourites-<country>` elsewhere), so both apps and the widgets agree.
 */
object Favs {
    fun station(id: String, name: String, lon: Double, lat: Double): JsObject =
        linkedMapOf("type" to "station", "id" to id, "name" to name.take(80), "lon" to lon, "lat" to lat)

    fun train(number: String, label: String): JsObject = linkedMapOf("type" to "train", "number" to number, "label" to label.take(80))

    fun stationKey(id: String) = "station:$id"

    fun trainKey(number: String) = "train:" + number.replace(Regex("^0+"), "")

    class Toggled(val list: List<JsObject>, val added: Boolean, val full: Boolean)

    /** Add or remove [f]; `full`: it wasn't added because the limit is reached. */
    fun toggle(list: List<JsObject>, f: JsObject, limit: Int): Toggled {
        val k = Favourites.key(f)
        if (list.any { Favourites.key(it) == k }) return Toggled(list.filter { Favourites.key(it) != k }, added = false, full = false)
        if (list.size >= limit) return Toggled(list, added = false, full = true)
        return Toggled(list + f, added = true, full = false)
    }

    /** Favoritos' order: stations first, then trains, each as the user sorted them. */
    fun inOrder(list: List<JsObject>): List<JsObject> = list.filter { it["type"] == "station" } + list.filter { it["type"] == "train" }

    fun items(list: List<JsObject>): List<FavItem> = inOrder(list).map { f ->
        if (f["type"] == "station") {
            FavItem(Favourites.key(f), true, f["name"].toString(), f["id"].toString(), (f["lat"] as? Number)?.toDouble() ?: Double.NaN, (f["lon"] as? Number)?.toDouble() ?: Double.NaN)
        } else {
            FavItem(Favourites.key(f), false, f["label"].toString(), f["number"].toString())
        }
    }
}

/** The favourites on the native screens: the star on a sheet, the list under the search. */
class FavModel(
    private val store: KeyValues,
    private val country: String,
    private val tx: WebTexts,
    /** Pro lifts the free limit of two. */
    private val isPro: () -> Boolean,
    /** After a change is saved: the widgets read the same list. */
    private val onSaved: () -> Unit = {},
) : ViewModel() {
    private val key = Favourites.storeKey(country)
    private var list: List<JsObject> = Favourites.parse(store.get(key))
    private val _ui = MutableStateFlow(FavUi(Favs.items(list)))
    val ui: StateFlow<FavUi> = _ui

    /** Coming back to the screen: the WebView app may have changed them. */
    fun reload() {
        list = Favourites.parse(store.get(key))
        _ui.value = _ui.value.copy(items = Favs.items(list))
    }

    fun toggleStation(id: String, name: String, lon: Double, lat: Double) = toggle(Favs.station(id, name, lon, lat))

    fun toggleTrain(number: String, label: String) = toggle(Favs.train(number, label))

    private fun toggle(f: JsObject) {
        if (!Favourites.canSave(f)) return
        val limit = if (isPro()) Int.MAX_VALUE else Favourites.FREE_LIMIT
        val r = Favs.toggle(Favourites.parse(store.get(key)), f, limit)
        if (r.full) {
            _ui.value = _ui.value.copy(message = tx.t("favFull", "n" to Favourites.FREE_LIMIT), firstSaved = false)
            return
        }
        val first = r.added && list.isEmpty()
        list = r.list
        store.set(key, Favourites.serialize(list))
        _ui.value = FavUi(Favs.items(list), message = null, firstSaved = first)
        onSaved()
    }

    /** The message was shown (or the yay): clear it. */
    fun seen() {
        _ui.value = _ui.value.copy(message = null, firstSaved = false)
    }
}
