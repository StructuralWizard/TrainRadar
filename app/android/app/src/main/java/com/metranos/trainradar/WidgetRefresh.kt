package com.metranos.trainradar

import android.content.Context

/**
 * Redraws the widgets after the favourites, Pro or the language changed, as
 * the WebView app asks through TrainRadarPlugin.refreshWidget; for the native
 * screens, which live outside this package.
 */
object WidgetRefresh {
    @JvmStatic
    fun now(context: Context) {
        Widget.refreshSoon(context)
        ListWidget.renderAll(context)
        if (ListWidget.allIds(context).isNotEmpty()) WidgetsWorker.refreshIfStale(context)
    }
}
