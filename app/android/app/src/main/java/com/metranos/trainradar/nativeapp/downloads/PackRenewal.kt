package com.metranos.trainradar.nativeapp.downloads

import android.content.Context
import android.net.ConnectivityManager
import com.metranos.trainradar.nativeapp.engine.CachedDataSource
import com.metranos.trainradar.nativeapp.live.Https
import java.io.File

/**
 * The downloaded countries kept current by themselves, as the WebView app
 * kept its own: a little after the app starts and when it comes back, at
 * most once an hour, and not over mobile data while "Wi-Fi only" is on.
 * The same files and list the Downloads screen writes.
 */
object PackRenewal {
    private const val FILE = "native-downloads"

    @Volatile
    private var busy = false

    /** [bases]: each country's data address, as the Downloads screen has them. Blocking: off the main thread. */
    fun run(context: Context, bases: Map<String, String>, nowMs: Long = System.currentTimeMillis()) {
        if (busy) return
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val list = Packs.readList(prefs.getString(Packs.KEY, null))
        if (list.isEmpty() || nowMs - prefs.getLong(Packs.RENEWED_KEY, 0) < Packs.RENEW_EVERY_MS) return
        val net = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (net?.activeNetwork == null) return
        if (prefs.getString(Packs.WIFI_KEY, "1") != "0" && net.isActiveNetworkMetered) return
        busy = true
        try {
            prefs.edit().putLong(Packs.RENEWED_KEY, nowMs).apply()
            val root = File(context.filesDir, "native-data")
            val next = Packs.renew(list, bases, { base -> CachedDataSource.dirFor(root, base) }, { base -> { name -> Https.get(base + name) } }, nowMs) ?: return
            // The list as it is now, with what was renewed: a country deleted meanwhile stays deleted.
            val now = Packs.readList(prefs.getString(Packs.KEY, null))
            prefs.edit().putString(Packs.KEY, Packs.writeList(now.mapValues { (code, p) -> next[code]?.takeIf { it.at == nowMs } ?: p })).apply()
        } finally {
            busy = false
        }
    }
}
