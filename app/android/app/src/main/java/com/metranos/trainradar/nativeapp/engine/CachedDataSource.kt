package com.metranos.trainradar.nativeapp.engine

import java.io.File
import java.security.MessageDigest

/**
 * The site's reference data, kept on the phone as it is read (step N8;
 * web/js/downloads.js: "opening a country keeps what was looked at"), so
 * the native map opens without a connection, by timetable.
 *
 * The manifest is asked of the network each time, and its last copy used
 * when that fails. The other files are named by their content's hash, so
 * a kept one is never asked for again. Files a newer manifest no longer
 * names are removed. Plain downloads into the app's own storage: nothing
 * is sent anywhere.
 */
class CachedDataSource(private val remote: DataSource, private val dir: File) : DataSource {
    /** Whether the last manifest came from the phone (no network). */
    @Volatile
    var offline: Boolean = false
        private set

    override fun manifest(): Manifest {
        val kept = File(dir, MANIFEST)
        return try {
            val m = remote.manifest()
            offline = false
            // Kept as the fields the app reads, so it parses the same next time.
            runCatching {
                dir.mkdirs()
                write(kept, toJson(m).toByteArray(Charsets.UTF_8))
                prune(m)
            }
            m
        } catch (e: Exception) {
            if (!kept.isFile) throw e
            offline = true
            Manifest.parse(kept.readText(Charsets.UTF_8))
        }
    }

    override fun file(name: String): ByteArray {
        require(plain(name)) { "bad file name" }
        val kept = File(dir, name)
        // A data file is named by its content's hash: the kept one is the same for ever.
        if (kept.isFile && DATA_FILE.matches(name)) return kept.readBytes()
        val bytes = try {
            remote.file(name)
        } catch (e: Exception) {
            // Any other file (the cab-ride list) can change: its last copy only without a connection.
            if (kept.isFile) return kept.readBytes()
            throw e
        }
        runCatching {
            dir.mkdirs()
            write(kept, bytes)
        }
        return bytes
    }

    /** The bytes kept for this data, and how many files. */
    fun kept(): Pair<Long, Int> {
        val files = dir.listFiles()?.filter { it.isFile } ?: emptyList()
        return files.sumOf { it.length() } to files.size
    }

    /** Remove everything kept for this data. */
    fun clear() {
        dir.listFiles()?.forEach { it.delete() }
    }

    /** The files a manifest names: stations, network, each region's timetable and track. */
    private fun named(m: Manifest): Set<String> =
        (listOfNotNull(m.stationsFile, m.networkFile) + m.regions.flatMap { listOfNotNull(it.file, it.geometryFile) }).toSet() + MANIFEST

    private fun prune(m: Manifest) {
        val keep = named(m)
        // Hash-named data files only: anything else in the folder (the cab-ride list) stays.
        dir.listFiles()?.filter { it.isFile && it.name !in keep && DATA_FILE.matches(it.name) }?.forEach { it.delete() }
    }

    /** Written whole or not at all: a temporary file, then renamed. */
    private fun write(to: File, bytes: ByteArray) {
        val tmp = File(dir, to.name + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(to)) {
            to.delete()
            tmp.renameTo(to)
        }
    }

    companion object {
        private const val MANIFEST = "manifest.json"
        private val DATA_FILE = Regex("^[a-z0-9-]+\\.[0-9a-f]{6,}\\.bin(\\.gz)?$")

        private fun plain(name: String) = name.isNotEmpty() && !name.contains('/') && !name.contains('\\') && !name.contains("..")

        /** The folder for a data address: a name made from it, so two countries never share one. */
        fun dirFor(root: File, base: String): File {
            val hash = MessageDigest.getInstance("SHA-256").digest(base.toByteArray(Charsets.UTF_8)).take(8).joinToString("") { "%02x".format(it) }
            return File(root, hash)
        }

        /** A manifest as the fields [Manifest.parse] reads. */
        fun toJson(m: Manifest): String {
            val o = org.json.JSONObject()
                .put("window_start", m.windowStart)
                .put("generated_at", m.generatedAt)
                .put("stations", org.json.JSONObject().put("file", m.stationsFile))
            m.networkFile?.let { o.put("network", org.json.JSONObject().put("file", it)) }
            val regions = org.json.JSONArray()
            for (r in m.regions) {
                val x = org.json.JSONObject().put("code", r.code).put("file", r.file).put("bytes", r.bytes).put("name", r.name)
                r.geometryFile?.let { x.put("geometry", org.json.JSONObject().put("file", it)) }
                r.live?.let { x.put("live", it) }
                r.tz?.let { x.put("tz", it) }
                r.bbox?.let { x.put("bbox", org.json.JSONArray(it)) }
                r.until?.let { x.put("until", it) }
                regions.put(x)
            }
            return o.put("regions", regions).toString()
        }
    }
}
