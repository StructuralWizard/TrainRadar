package com.metranos.trainradar.nativeapp.ui.theme

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * The brand kit's VectorDrawables (res/drawable, written by
 * app/android/brand/svg2vd.mjs) still match the SVGs in docs/design/brand/svg:
 * one drawable per SVG, the same size, the same named groups in the same order
 * (the parts that get animated), and the same shapes with the same colours.
 * Read independently of the converter, so a change to either one shows here.
 */
class BrandDrawablesTest {
    private val svgDir = File("../../../docs/design/brand/svg")
    private val resDir = File("src/main/res/drawable")

    private fun drawableName(svg: String) =
        svg.removeSuffix(".svg").let { if (it.startsWith("app_icon")) "brand_$it" else it }

    private fun xml(f: File): Element =
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(f).documentElement

    private fun Element.children(): List<Element> =
        (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }

    private fun hex(c: String?): String? = when {
        c == null || c == "none" -> null
        c.length == 4 -> "#" + c.drop(1).map { "$it$it" }.joinToString("").uppercase()
        else -> c.uppercase()
    }

    /** What a shape draws, in a form both files can be reduced to. */
    private data class Shape(val fill: String?, val stroke: String?, val width: String?, val alpha: String?)

    private fun num(s: String?): String? = s?.toDouble()?.let { if (it == Math.floor(it)) it.toLong().toString() else it.toString() }

    private fun walkSvg(e: Element, groups: MutableList<String>, shapes: MutableList<Shape>) {
        for (c in e.children()) when (c.localName) {
            "g" -> { c.getAttribute("id").takeIf { it.isNotEmpty() }?.let(groups::add); walkSvg(c, groups, shapes) }
            "path", "rect", "circle" -> {
                val fill = if (c.hasAttribute("fill")) hex(c.getAttribute("fill")) else "#000000"
                val stroke = hex(c.getAttribute("stroke").ifEmpty { null })
                if (fill == null && stroke == null) continue
                shapes += Shape(
                    fill, stroke,
                    stroke?.let { num(c.getAttribute("stroke-width").ifEmpty { "1" }) },
                    num(c.getAttribute("opacity").ifEmpty { null }),
                )
            }
            else -> error("unexpected <${c.localName}> in the brand kit")
        }
    }

    private val android = "http://schemas.android.com/apk/res/android"

    private fun walkVd(e: Element, groups: MutableList<String>, shapes: MutableList<Shape>) {
        for (c in e.children()) when (c.localName) {
            "group" -> { c.getAttributeNS(android, "name").takeIf { it.isNotEmpty() }?.let(groups::add); walkVd(c, groups, shapes) }
            "path" -> {
                val a = { n: String -> c.getAttributeNS(android, n).ifEmpty { null } }
                assertTrue("pathData", a("pathData") != null)
                shapes += Shape(a("fillColor"), a("strokeColor"), num(a("strokeWidth")), num(a("fillAlpha") ?: a("strokeAlpha")))
            }
            else -> error("unexpected <${c.localName}> in a drawable")
        }
    }

    @Test
    fun everySvgHasAMatchingDrawable() {
        val svgs = svgDir.listFiles { f -> f.name.endsWith(".svg") }?.sortedBy { it.name } ?: return
        assertEquals("the brand kit's 20 drawings", 20, svgs.size)
        for (svg in svgs) {
            val vd = File(resDir, drawableName(svg.name) + ".xml")
            assertTrue("${vd.name} is missing: run node app/android/brand/svg2vd.mjs", vd.exists())
            val s = xml(svg)
            val v = xml(vd)
            val box = s.getAttribute("viewBox").trim().split(Regex("[\\s,]+"))
            assertEquals(svg.name, num(box[2]), num(v.getAttributeNS(android, "viewportWidth")))
            assertEquals(svg.name, num(box[3]), num(v.getAttributeNS(android, "viewportHeight")))
            val sg = mutableListOf<String>(); val ss = mutableListOf<Shape>()
            val vg = mutableListOf<String>(); val vs = mutableListOf<Shape>()
            walkSvg(s, sg, ss)
            walkVd(v, vg, vs)
            assertEquals("${svg.name}: groups", sg, vg)
            assertEquals("${svg.name}: shapes", ss, vs)
        }
    }

    @Test
    fun radiKeepsHisAnimatedParts() {
        if (!resDir.exists()) return
        val parts = mapOf(
            "radi_hello" to "arm_wave", "radi_pinging" to "ping", "radi_on_time" to "cup",
            "radi_late" to "clock", "radi_offline" to "cable", "radi_yay" to "star_r",
        )
        for ((state, part) in parts) for (v in listOf("blue", "light")) {
            val text = File(resDir, "${state}_$v.xml").readText()
            for (g in listOf("antenna", "body", "face", part)) {
                assertTrue("${state}_$v has $g", text.contains("android:name=\"$g\""))
            }
        }
    }
}
