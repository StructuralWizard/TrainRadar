package com.metranos.trainradar.nativeapp.start

import android.content.Context
import com.metranos.trainradar.NativeAlerts
import com.metranos.trainradar.WidgetRefresh
import org.json.JSONObject

/**
 * What the WebView page did at every start for the parts of the app that
 * run without a screen, now that no page loads (docs/plan-native-android.md,
 * "A start with no WebView page"): the widgets' and the background check's
 * settings, kept in Capacitor Preferences where they read them.
 */
object NativeStartup {
    private const val FILE = "CapacitorStorage"
    const val WIDGET_CONFIG = "widget-config"

    /** main.js writeWidgetConfig's text: lang, apiBase, busBase (https only), in that order. */
    fun widgetConfig(lang: String, apiBase: String, busBase: String): String {
        fun q(s: String) = JSONObject.quote(s).replace("\\/", "/")
        return "{\"lang\":${q(lang)},\"apiBase\":${q(apiBase)},\"busBase\":${q(if (busBase.startsWith("https://")) busBase else "")}}"
    }

    /**
     * At the native map's start: `widget-config` in the app's language (the
     * widgets are redrawn when it changed), and the alerts' setting in that
     * language too when they are on, and the launcher's shortcuts for
     * [country]. [liveBase]: Spain's live bucket.
     */
    fun run(context: Context, lang: String, liveBase: String, country: String) {
        com.metranos.trainradar.NativeShortcuts.sync(context, country)
        val p = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val next = widgetConfig(lang, NativeStart.configText(context, "apiBase"), NativeStart.configText(context, "busBase"))
        if (p.getString(WIDGET_CONFIG, null) != next) {
            p.edit().putString(WIDGET_CONFIG, next).apply()
            runCatching { WidgetRefresh.now(context) }
        }
        if (NativeAlerts.isOn(context) && liveBase.startsWith("https://") && NativeAlerts.config(true, lang, liveBase) != p.getString("alert-config", null)) {
            NativeAlerts.set(context, true, lang, liveBase)
        }
    }
}
