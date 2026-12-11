package com.metranos.trainradar.nativeapp.reports

import org.json.JSONObject

/**
 * Travellers' reports in the settings (web/js/ui.js settingsPanel's
 * `reports`): on or off, which withdraws consent as easily as it was given,
 * and deleting this phone's reports from the server.
 */
object ReportsSettings {
    /** Shown where reports can be sent: the UK, in a build with a reports backend. */
    fun offered(country: String, backend: String): Boolean = country in Reports.COUNTRIES && backend.startsWith("https://")

    /**
     * "Delete my reports" (main.js onForget): asks the backend to forget the
     * reports sent with this phone's token. Null when done, else why not
     * (the backend's reason or the network's). [post] is ReportsIo.post.
     */
    suspend fun forget(
        country: String,
        store: ReportsStore,
        nowMs: Long,
        random: (Int) -> ByteArray,
        post: suspend (path: String, body: String) -> String?,
    ): String? {
        val saved = Reports.parseToken(store.token)
        val tok = Reports.monthlyToken(saved, nowMs, random)
        if (tok !== saved) store.token = Reports.tokenJson(tok)
        return post("/forget", JSONObject().put("country", country).put("token", tok.token).toString())
    }
}
