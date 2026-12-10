package com.metranos.trainradar.nativeapp.more

import android.content.SharedPreferences
import java.time.Instant

/** [KeyValues] over a shared preferences file (CapacitorStorage), as Capacitor Preferences writes it. */
class PrefsKeyValues(private val prefs: SharedPreferences) : KeyValues {
    override fun get(key: String): String? = prefs.getString(key, null)
    override fun set(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }
    override fun clear() {
        prefs.edit().clear().apply()
    }
}

/**
 * More's data (web/main.js renderSettings and renderMore): the settings'
 * shared copy, and backups of the country's favourites and the trips log,
 * read and written where the WebView app keeps them. Free of Android
 * classes but [KeyValues].
 */
class MoreStore(private val store: KeyValues, private val country: String) {
    /** The settings now; [lang] and [trainSize]: the WebView's when it opened the native map. */
    fun settings(lang: String, trainSize: String): MoreSettings = MoreSettings.from(SharedSettings.read(store), lang, trainSize)

    /** Changes the shared copy; the WebView takes it when it comes back. */
    fun save(changes: Map<String, String>) = SharedSettings.write(store, changes)

    fun favourites(): List<JsObject> = Favourites.parse(store.get(Favourites.storeKey(country)))

    fun trips(): List<JsObject> = Trips.parse(store.get(Trips.STORE_KEY))

    /** The backup file (web onExport): this country's favourites, the trips, language and map. */
    fun export(now: Instant): String {
        val shared = SharedSettings.read(store) ?: emptyMap()
        return Backup.make(favourites(), trips(), Backup.SETTINGS.associateWith { shared[it] }, now)
    }

    /** What an import did. */
    data class Imported(val added: Int, val skipped: Int, val limit: Int, val settings: Map<String, String>)

    /**
     * Imports [text] (web onImport): favourites merged within [limit], trips
     * merged by id, the language and map taken. Throws [Backup.Invalid].
     */
    fun import(text: String, limit: Int): Imported {
        val b = Backup.parse(text)
        val m = Backup.mergeFavourites(favourites(), b.favourites, limit)
        store.set(Favourites.storeKey(country), Favourites.serialize(m.list))
        if (b.trips.isNotEmpty()) store.set(Trips.STORE_KEY, Trips.serialize(Backup.mergeTrips(trips(), b.trips)))
        if (b.settings.isNotEmpty()) save(b.settings)
        return Imported(m.added, m.skipped, limit, b.settings)
    }
}
