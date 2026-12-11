package com.metranos.trainradar

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import org.json.JSONException
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Delay alerts (Pro) switched from the native screens (step N5): what
 * web/main.js setAlerts does through the plugin. The setting is the one the
 * WebView app writes (`alert-config` in Capacitor Preferences, read by
 * AlertsWorker and the widgets), and the 15-minute background check is the
 * same unique work.
 */
object NativeAlerts {
    private const val FILE = "CapacitorStorage"
    private const val KEY = "alert-config"

    /** web/js/alerts.js MINOR and MAJOR, minutes. */
    private const val MINOR = 5
    private const val MAJOR = 15

    /** Alerts are on, as last written by either app. */
    fun isOn(context: Context): Boolean = try {
        JSONObject(context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY, null) ?: "{}").optBoolean("enabled", false)
    } catch (e: JSONException) {
        false
    }

    /** main.js writeAlertConfig's text: enabled, lang, liveBase, minor, major, in that order. */
    fun config(on: Boolean, lang: String, liveBase: String): String =
        "{\"enabled\":$on,\"lang\":${JSONObject.quote(lang)},\"liveBase\":${JSONObject.quote(liveBase).replace("\\/", "/")},\"minor\":$MINOR,\"major\":$MAJOR}"

    /**
     * Turn the alerts on or off: the setting written, and the background
     * check scheduled or cancelled (TrainRadarPlugin.setAlerts). [liveBase]:
     * Spain's live bucket, where the public summary is read.
     */
    fun set(context: Context, on: Boolean, lang: String, liveBase: String) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY, config(on, lang, liveBase)).apply()
        val wm = WorkManager.getInstance(context)
        if (on) {
            Notifier.ensureChannel(context, lang)
            val c = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            wm.enqueueUniquePeriodicWork(
                TrainRadarPlugin.WORK,
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequest.Builder(AlertsWorker::class.java, 15, TimeUnit.MINUTES).setConstraints(c).build(),
            )
        } else {
            wm.cancelUniqueWork(TrainRadarPlugin.WORK)
        }
    }
}
