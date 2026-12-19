package com.cybertkr.suboverlay.core.player

import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Loads uiautomator XML dumps into [UiNode] trees. uiautomator omits RangeInfo
 * and stateDescription, so fixtures may carry them as extra attributes:
 * range-min, range-max, range-current and state-desc.
 */
object UiDumpFixtures {
    private val BOUNDS = Regex("""\[(-?\d+),(-?\d+)]\[(-?\d+),(-?\d+)]""")

    fun load(resource: String): UiNode {
        val stream = javaClass.classLoader.getResourceAsStream(resource)
            ?: error("missing fixture $resource")
        val doc = stream.use { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it) }
        val top = doc.documentElement.childElements().first()
        return toNode(top)
    }

    private fun Element.childElements(): List<Element> {
        val out = ArrayList<Element>()
        val nl = childNodes
        for (i in 0 until nl.length) (nl.item(i) as? Element)?.let { if (it.tagName == "node") out += it }
        return out
    }

    private fun Element.attr(name: String): String? = getAttribute(name).takeIf { it.isNotEmpty() }

    private fun toNode(e: Element): UiNode {
        val b = BOUNDS.find(e.getAttribute("bounds"))?.groupValues?.drop(1)?.map { it.toInt() }
        val range = e.attr("range-max")?.let {
            RangeValue(e.attr("range-min")!!.toFloat(), it.toFloat(), e.attr("range-current")!!.toFloat())
        }
        return UiNode(
            id = e.attr("resource-id"),
            className = e.attr("class"),
            text = e.attr("text"),
            contentDesc = e.attr("content-desc"),
            stateDesc = e.attr("state-desc"),
            range = range,
            bounds = if (b == null) Bounds(0, 0, 0, 0) else Bounds(b[0], b[1], b[2], b[3]),
            children = e.childElements().map { toNode(it) },
        )
    }
}
