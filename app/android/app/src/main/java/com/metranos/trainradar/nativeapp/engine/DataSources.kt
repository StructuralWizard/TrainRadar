package com.metranos.trainradar.nativeapp.engine

import android.content.res.AssetManager
import com.metranos.trainradar.nativeapp.live.AssetFeedSource
import com.metranos.trainradar.nativeapp.live.HttpFeedSource
import com.metranos.trainradar.nativeapp.live.Https
import com.metranos.trainradar.nativeapp.start.AppAssets
import java.io.ByteArrayInputStream
import java.util.zip.GZIPInputStream

/** Undo gzip when the bytes still have it (the site's files are pre-gzipped, web/js/data.js fetchBytes). */
fun gunzipIfNeeded(bytes: ByteArray): ByteArray =
    if (bytes.size >= 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()) {
        GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes() }
    } else {
        bytes
    }

/** The reference data bundled in the APK (the site's `data/`, in the native app's own assets: AppAssets). */
class AssetDataSource(private val assets: AssetManager, private val dir: String) : DataSource {
    init {
        require(AssetFeedSource.isAssetDir(dir)) { "not a bundled directory" }
    }

    override fun manifest(): Manifest = Manifest.parse(String(read("manifest.json"), Charsets.UTF_8))

    override fun file(name: String): ByteArray = gunzipIfNeeded(read(name))

    private fun read(name: String): ByteArray = assets.open(AppAssets.ROOT + dir + name).use { it.readBytes() }
}

/** The site's `data/` over HTTPS (CONFIG.remoteDataBase): newer than the APK's after a week. */
class HttpDataSource(private val base: String) : DataSource {
    init {
        require(HttpFeedSource.isHttpsBase(base)) { "not an https base" }
    }

    override fun manifest(): Manifest = Manifest.parse(String(Https.get(base + "manifest.json"), Charsets.UTF_8))

    override fun file(name: String): ByteArray = gunzipIfNeeded(Https.get(base + name))
}
