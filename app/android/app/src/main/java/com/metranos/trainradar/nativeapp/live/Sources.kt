package com.metranos.trainradar.nativeapp.live

import android.content.res.AssetManager
import com.metranos.trainradar.nativeapp.start.AppAssets
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * The live bucket over HTTPS (`<live>/rt/`, the web app's CONFIG.liveBase),
 * or the pass-through without status.json (CONFIG.rtBase). Nothing about
 * the user is sent: plain GETs, no cookies, no location.
 */
class HttpFeedSource(private val base: String, override val hasStatus: Boolean) : FeedSource {
    init {
        require(isHttpsBase(base)) { "not an https base" }
    }

    override fun status(nowMs: Long): String =
        String(Https.get(base + "status.json?t=" + nowMs / LiveFeed.STATUS_EVERY_MS), Charsets.UTF_8)

    override fun feed(path: String, version: String?): ByteArray =
        Https.get(base + path + (if (version != null) "?v=" + URLEncoder.encode(version, "UTF-8").replace("+", "%20") else ""))

    override fun fixes(nowMs: Long): String? =
        if (hasStatus) String(Https.get(base + "fixes.tsv?t=" + nowMs / 60_000), Charsets.UTF_8) else null

    companion object {
        @JvmStatic
        fun isHttpsBase(base: String): Boolean =
            base.startsWith("https://") && base.endsWith("/") && !base.contains("..") && !base.contains('?') && !base.contains('#')
    }
}

/** GETs over HTTPS only: no cookies, no redirects, nothing about the user. */
object Https {
    private const val TIMEOUT_MS = 15_000
    private const val MAX_BYTES = 32 * 1024 * 1024

    fun get(url: String): ByteArray {
        require(url.startsWith("https://")) { "https only" }
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = TIMEOUT_MS
            c.readTimeout = TIMEOUT_MS
            c.instanceFollowRedirects = false
            c.useCaches = false
            val code = c.responseCode
            if (code != 200) throw IOException("HTTP $code for ${URL(url).path}")
            return c.inputStream.use { input ->
                val bytes = input.readBytes()
                if (bytes.size > MAX_BYTES) throw IOException("too large: ${URL(url).path}")
                bytes
            }
        } finally {
            c.disconnect()
        }
    }
}

/**
 * The feeds bundled in the APK under the web app's files (the test build:
 * RT_FIXTURES, CONFIG.rtBase "rt/"): in the native app's own assets (AppAssets).
 */
class AssetFeedSource(private val assets: AssetManager, private val dir: String) : FeedSource {
    init {
        require(isAssetDir(dir)) { "not a bundled directory" }
    }

    override val hasStatus = false

    override fun status(nowMs: Long): String = throw UnsupportedOperationException()

    override fun feed(path: String, version: String?): ByteArray =
        assets.open(AppAssets.ROOT + dir + path).use { it.readBytes() }

    companion object {
        /** A relative directory such as "rt/": no scheme, no "..", no leading slash. */
        @JvmStatic
        fun isAssetDir(dir: String): Boolean =
            dir.isNotEmpty() && dir.endsWith("/") && !dir.startsWith("/") && !dir.contains("..") &&
                !dir.contains(':') && dir.all { it.isLetterOrDigit() || it == '/' || it == '-' || it == '_' }
    }
}
