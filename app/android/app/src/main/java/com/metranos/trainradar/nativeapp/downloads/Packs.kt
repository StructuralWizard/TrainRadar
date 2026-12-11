package com.metranos.trainradar.nativeapp.downloads

import com.metranos.trainradar.nativeapp.engine.CachedDataSource
import com.metranos.trainradar.nativeapp.engine.Manifest
import com.metranos.trainradar.nativeapp.engine.gunzipIfNeeded
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.roundToLong

/** A file of a country's data and its size as the manifest gives it. */
data class PackFile(val file: String, val bytes: Long)

/** A downloaded country: when, how big, the last day its timetables cover, and its build's stamp. */
data class Pack(val at: Long, val bytes: Long, val until: String, val stamp: String)

/**
 * Downloads (docs/uk-multimodal/PLAN.md M5; web/js/downloads.js ported): a
 * country's timetables and stations kept whole on the phone, so the native
 * map opens there without a connection, by timetable. The files are the
 * ones the map loads anyway, kept where it reads them
 * ([CachedDataSource]). Plain downloads: nothing is sent anywhere.
 */
object Packs {
    const val KEY = "downloads"
    const val WIFI_KEY = "downloads-wifi"

    /** Countries kept without Pro: one; more with Pro. */
    const val FREE_PACKS = 1

    /** A manifest's files: stations, network, each region's timetable and track. */
    fun files(manifest: JSONObject): List<PackFile> {
        val out = ArrayList<PackFile>()
        fun add(o: JSONObject?) {
            val f = o?.optString("file").orEmpty()
            if (f.isNotEmpty()) out += PackFile(f, o!!.optLong("bytes", 0))
        }
        add(manifest.optJSONObject("stations"))
        add(manifest.optJSONObject("network"))
        val regions = manifest.optJSONArray("regions")
        if (regions != null) for (i in 0 until regions.length()) {
            val r = regions.optJSONObject(i) ?: continue
            add(r)
            add(r.optJSONObject("geometry"))
        }
        return out
    }

    fun bytes(manifest: JSONObject): Long = files(manifest).sumOf { it.bytes }

    /** The last day the timetables cover (YYYY-MM-DD), or "". */
    fun until(manifest: JSONObject): String {
        val start = runCatching { LocalDate.parse(manifest.optString("window_start")) }.getOrNull() ?: return ""
        val days = manifest.optLong("window_days", 0)
        return if (days > 0) start.plusDays(days - 1).toString() else ""
    }

    /** Past its dates: nothing in it runs today any more. */
    fun stale(until: String, nowMs: Long): Boolean =
        until.isNotEmpty() && Instant.ofEpochMilli(nowMs).atOffset(ZoneOffset.UTC).toLocalDate().toString() > until

    /** "8.4 MB", "640 kB". */
    fun sizeText(bytes: Long): String = when {
        bytes <= 0 -> "0 kB"
        bytes >= 1_000_000 -> "%.1f MB".format(java.util.Locale.ROOT, bytes / 1e6)
        else -> "${maxOf(1, (bytes / 1e3).roundToLong())} kB"
    }

    fun stamp(manifest: JSONObject): String = "${manifest.optString("window_start")}:${manifest.optLong("generated_at", 0)}"

    /** The saved list `{code: {at, bytes, until, stamp}}`, malformed entries dropped. */
    fun readList(text: String?): Map<String, Pack> {
        val o = runCatching { JSONObject(text ?: return emptyMap()) }.getOrNull() ?: return emptyMap()
        val out = LinkedHashMap<String, Pack>()
        for (code in o.keys()) {
            val p = o.optJSONObject(code) ?: continue
            if (!Regex("^[a-z]{2}$").matches(code)) continue
            out[code] = Pack(p.optLong("at"), p.optLong("bytes"), p.optString("until"), p.optString("stamp"))
        }
        return out
    }

    fun writeList(list: Map<String, Pack>): String {
        val o = JSONObject()
        for ((code, p) in list) o.put(code, JSONObject().put("at", p.at).put("bytes", p.bytes).put("until", p.until).put("stamp", p.stamp))
        return o.toString()
    }

    /** One country without Pro (a country already kept can be renewed); any number with it. */
    fun canDownload(list: Map<String, Pack>, code: String, pro: Boolean): Boolean = pro || code in list || list.size < FREE_PACKS

    /**
     * Download all of a country's files into [dir], where the map reads
     * them: the manifest last, so a download cut short leaves the old one
     * working; a file already there isn't fetched again. [fetch] reads a
     * file of the country's data address by name (throws on failure).
     * [onProgress]: bytes done and in all, by the manifest's sizes.
     */
    /** When the kept countries were last checked for a newer build (ms), in the downloads' preferences. */
    const val RENEWED_KEY = "downloads-renewed-at"

    /** At most this often: a check costs one small request per kept country. */
    const val RENEW_EVERY_MS = 60 * 60_000L

    /** The site's build stamp when it isn't the kept one's (web downloads.js newerPack); null: the same, or it can't be read. */
    fun newer(fetch: (String) -> ByteArray, stamp: String): String? =
        runCatching { stamp(JSONObject(String(fetch("manifest.json"), Charsets.UTF_8))) }.getOrNull()?.takeIf { it != stamp }

    /**
     * Renew the kept countries the site has a newer build of (web main.js
     * renewDownloads): each country of [list] with an address in [bases] is
     * asked for its manifest, and downloaded again when its stamp changed.
     * One that fails keeps what it had. The list when something was
     * renewed, else null.
     */
    fun renew(list: Map<String, Pack>, bases: Map<String, String>, dirOf: (base: String) -> File, fetchOf: (base: String) -> (String) -> ByteArray, nowMs: Long): Map<String, Pack>? {
        var out: Map<String, Pack>? = null
        for ((code, kept) in list) {
            val base = bases[code]?.takeIf { it.isNotEmpty() } ?: continue
            val fetch = fetchOf(base)
            if (newer(fetch, kept.stamp) == null) continue
            val fresh = runCatching { download(fetch, dirOf(base), nowMs) }.getOrNull() ?: continue
            out = (out ?: list) + (code to fresh)
        }
        return out
    }

    fun download(fetch: (String) -> ByteArray, dir: File, nowMs: Long, onProgress: (Long, Long) -> Unit = { _, _ -> }): Pack {
        val raw = String(fetch("manifest.json"), Charsets.UTF_8)
        val doc = JSONObject(raw)
        // Parsed as the map will: a manifest it can't read isn't kept.
        val manifest = Manifest.parse(raw)
        val files = files(doc)
        val total = files.sumOf { it.bytes }
        dir.mkdirs()
        var done = 0L
        for (f in files) {
            require(!f.file.contains('/') && !f.file.contains('\\') && !f.file.contains("..")) { "bad file name" }
            val to = File(dir, f.file)
            if (!to.isFile) write(to, gunzipIfNeeded(fetch(f.file)))
            done += f.bytes
            onProgress(done, total)
        }
        write(File(dir, "manifest.json"), CachedDataSource.toJson(manifest).toByteArray(Charsets.UTF_8))
        // The files of the build before, which the new manifest doesn't name.
        val named = files.map { it.file }.toSet() + "manifest.json"
        dir.listFiles()?.filter { it.isFile && it.name !in named && Regex("^[a-z0-9-]+\\.[0-9a-f]{6,}\\.bin(\\.gz)?$").matches(it.name) }?.forEach { it.delete() }
        return Pack(nowMs, total, until(doc), stamp(doc))
    }

    private fun write(to: File, bytes: ByteArray) {
        val tmp = File(to.parentFile, to.name + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(to)) {
            to.delete()
            tmp.renameTo(to)
        }
    }

    /** Delete a country's files from the phone: how many went. */
    fun delete(dir: File): Int {
        val files = dir.listFiles()?.filter { it.isFile } ?: return 0
        files.forEach { it.delete() }
        return files.size
    }
}
