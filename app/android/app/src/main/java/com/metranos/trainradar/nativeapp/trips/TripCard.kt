package com.metranos.trainradar.nativeapp.trips

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import androidx.core.content.FileProvider
import com.metranos.trainradar.nativeapp.more.JsObject
import com.metranos.trainradar.nativeapp.text.WebTexts
import java.io.File

/**
 * A shareable image of one trip's delay (web/js/card.js tripCard): drawn on
 * the phone, and nothing leaves it until the user shares it.
 */
object TripCard {
    const val W = 1080
    const val H = 608
    private val COLORS = intArrayOf(0xFF16A34A.toInt(), 0xFFF59E0B.toInt(), 0xFFDC2626.toInt(), 0xFF6B7280.toInt())

    /** The card's texts, top to bottom: the train, its ends, its day, the delay, the footer. */
    data class Lines(val label: String, val ends: String, val day: String, val delay: String, val delayClass: Int, val footer: String)

    private fun text(v: Any?) = v as? String ?: ""

    fun lines(trip: JsObject, tx: WebTexts, site: String): Lines {
        val d = MyTrips.delay(trip)
        val host = runCatching { java.net.URI(site).host }.getOrNull().orEmpty()
        return Lines(
            label = text(trip["label"]),
            ends = "${text(trip["origin"])} → ${text(trip["destination"])}".take(48),
            day = text(trip["day"]).split("-").reversed().joinToString("/"),
            delay = if (d == null) "—" else if (d <= 0) tx.t("cardOnTime") else "+$d min",
            delayClass = if (d == null) 3 else if (d < 5) 0 else if (d < 15) 1 else 2,
            footer = listOf(tx.t("cardDelay") + if (trip["estimated"] == true) " ${tx.t("tripEstimated")}" else "", host).filter { it.isNotEmpty() }.joinToString(" · "),
        )
    }

    fun draw(l: Lines): Bitmap {
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val g = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        fun say(s: String, y: Float, size: Float, color: Int, bold: Boolean) {
            p.color = color
            p.textSize = size
            p.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            g.drawText(s, 48f, y, p)
        }
        g.drawColor(0xFFFFFFFF.toInt())
        p.color = 0xFF1D4ED8.toInt()
        g.drawRect(0f, 0f, W.toFloat(), 96f, p)
        say("TrainRadar", 64f, 44f, 0xFFFFFFFF.toInt(), true)
        say(l.label, 200f, 64f, 0xFF111827.toInt(), true)
        say(l.ends, 262f, 36f, 0xFF374151.toInt(), false)
        say(l.day, 314f, 36f, 0xFF374151.toInt(), false)
        say(l.delay, 470f, 120f, COLORS[l.delayClass], true)
        say(l.footer, 560f, 28f, 0xFF6B7280.toInt(), false)
        return bmp
    }

    /** The file's name, as the web's: trainradar-<day>-<train>.png (only safe characters). */
    fun fileName(trip: JsObject): String =
        "trainradar-${text(trip["day"])}-${text(trip["trainNo"])}.png".replace(Regex("[^A-Za-z0-9._-]"), "_")

    /** Draws the card into the app's cache and opens Android's share sheet with it. False when it couldn't. */
    fun share(context: Context, trip: JsObject, tx: WebTexts, site: String): Boolean = try {
        val dir = File(context.cacheDir, "cards").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, fileName(trip))
        file.outputStream().use { draw(lines(trip, tx, site)).compress(Bitmap.CompressFormat.PNG, 100, it) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = android.content.ClipData.newRawUri(file.name, uri)
        context.startActivity(Intent.createChooser(send, file.name))
        true
    } catch (e: Exception) {
        false
    }
}
