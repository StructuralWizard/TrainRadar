package com.metranos.trainradar

import android.content.Context

/**
 * The get-off alerts (TripService) for the native screens, called
 * directly instead of through the WebView's bridge (step N8): the same
 * service, the same journey description (TripRules), the same answers as
 * the WebView app's plugin did. The phone's position stays on the phone.
 */
object NativeTrips {
    /**
     * Start alerting for [tripJson] (`{ongoing, legs: [{name, lat, lon,
     * arr, near, title, text}]}`): "on" when started; "location" when
     * "My location" hasn't been allowed yet; "" when there is nothing to
     * follow or the system refused.
     */
    fun start(context: Context, tripJson: String): String = when {
        TripRules.parse(tripJson) == null -> ""
        !TripService.canLocate(context) -> "location"
        else -> try {
            TripService.start(context, tripJson)
            "on"
        } catch (e: Exception) {
            ""
        }
    }

    /** The journey is over, or was stopped in the app. */
    fun stop(context: Context) = TripService.stop(context)
}
