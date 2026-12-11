package com.metranos.trainradar.nativeapp.reports

import android.content.Context
import com.google.android.play.core.integrity.IntegrityManagerFactory
import com.google.android.play.core.integrity.IntegrityTokenRequest
import com.metranos.trainradar.nativeapp.live.Https
import com.metranos.trainradar.nativeapp.location.LocationReader
import com.metranos.trainradar.nativeapp.ui.EngineMapViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.resume

/**
 * Reports on the phone: the counts from the live bucket, one location fix
 * (used for the check and dropped), a Play Integrity token and the
 * backend. Only https; the fix is never part of anything sent.
 */
class AndroidReports(
    private val context: Context,
    private val map: EngineMapViewModel,
    /** The live bucket's base for the country (https), where reports.json is. */
    private val live: String,
    /** The reports backend (https; web CONFIG.reportsBase), or "". */
    private val backend: String,
    private val reader: LocationReader,
    /** Ask Android for the location permission (the answer comes later; this try says it needs it). */
    private val askLocation: () -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) : ReportsIo {
    private suspend fun json(url: String): JSONObject? = withContext(Dispatchers.IO) {
        runCatching { JSONObject(String(Https.get(url), Charsets.UTF_8)) }.getOrNull()
    }

    override suspend fun doc(): JSONObject? = if (live.startsWith("https://")) json("${live}reports.json?t=${clock() / 30_000}") else null

    override suspend fun stats(): JSONObject? = if (live.startsWith("https://")) json("${live}reports-stats.json?t=${clock() / 600_000}") else null

    override suspend fun fix(): ReportFix? {
        if (!reader.permitted()) {
            askLocation()
            return null
        }
        if (!reader.phoneLocationOn()) return null
        return withTimeoutOrNull(FIX_TIMEOUT_MS) { reader.fixes().first() }?.let { ReportFix(it.lat, it.lon, it.accuracyM) }
    }

    override suspend fun integrity(nonce: String): String? = suspendCancellableCoroutine { c ->
        runCatching {
            IntegrityManagerFactory.create(context).requestIntegrityToken(IntegrityTokenRequest.builder().setNonce(nonce).build())
                .addOnSuccessListener { r -> if (c.isActive) c.resume(r.token()) }
                .addOnFailureListener { if (c.isActive) c.resume(null) }
        }.onFailure { if (c.isActive) c.resume(null) }
    }

    override suspend fun post(path: String, body: String): String? = postJson(backend, path, body)

    companion object {
        /** As the web's one fix: 20 seconds. */
        const val FIX_TIMEOUT_MS = 20_000L

        /** A POST to the reports backend (web postReport): null when it answers ok, else its reason or the status. */
        suspend fun postJson(backend: String, path: String, body: String): String? = withContext(Dispatchers.IO) {
            if (!backend.startsWith("https://")) return@withContext "no backend"
            val c = URL("${backend}v1/reports$path").openConnection() as HttpURLConnection
            try {
                c.requestMethod = "POST"
                c.connectTimeout = 15_000
                c.readTimeout = 15_000
                c.instanceFollowRedirects = false
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val code = c.responseCode
                val text = runCatching { (if (code in 200..299) c.inputStream else c.errorStream)?.use { String(it.readBytes(), Charsets.UTF_8) } }.getOrNull()
                val answer = runCatching { JSONObject(text ?: "{}") }.getOrDefault(JSONObject())
                // As the web: the backend's own reason ("repeat"…), else the status.
                if (code in 200..299 && answer.optBoolean("ok")) null else answer.optString("error").ifEmpty { "HTTP $code" }
            } catch (e: java.io.IOException) {
                e.message ?: "network"
            } finally {
                c.disconnect()
            }
        }
    }

    override suspend fun train(tripId: String, number: String, nowMs: Long): Pair<JSONObject, JSONObject?>? = map.readEngine { e ->
        val i = e.findTrain(tripId, number)
        if (i < 0) null else JSONObject(e.trainJson(i, nowMs)) to runCatching { JSONObject(e.tripJson(i)) }.getOrNull()
    }

}

/**
 * The consent and the token in Capacitor Preferences' file, where the
 * WebView app keeps a copy of its own: one consent and one token for both
 * apps, so a phone never counts twice.
 */
class PrefsReportsStore(context: Context) : ReportsStore {
    private val p = context.getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE)

    override var consent: Boolean
        get() = p.getString(CONSENT, null) == "yes"
        set(v) = p.edit().putString(CONSENT, if (v) "yes" else "no").apply()

    override var token: String?
        get() = p.getString(TOKEN, null)
        set(v) = p.edit().putString(TOKEN, v).apply()

    companion object {
        const val CONSENT = "reports-consent"
        const val TOKEN = "reports-token"
    }
}
