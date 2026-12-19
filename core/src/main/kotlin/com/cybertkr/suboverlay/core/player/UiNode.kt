package com.cybertkr.suboverlay.core.player

/** Bounds in screen pixels. */
data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

/** Range of a slider-like node, as reported through accessibility RangeInfo. */
data class RangeValue(val min: Float, val max: Float, val current: Float)

/**
 * Platform-independent snapshot of one accessibility node. The app converts
 * AccessibilityNodeInfo into this, and tests build it from uiautomator dumps,
 * so detection logic can be unit-tested against real Netflix layouts.
 */
data class UiNode(
    val id: String? = null,
    val className: String? = null,
    val text: String? = null,
    val contentDesc: String? = null,
    val stateDesc: String? = null,
    val range: RangeValue? = null,
    val bounds: Bounds = Bounds(0, 0, 0, 0),
    val children: List<UiNode> = emptyList(),
) {
    /** Resource id without the "package:id/" prefix. */
    val shortId: String? get() = id?.substringAfterLast('/')

    fun walk(): Sequence<UiNode> = sequence {
        yield(this@UiNode)
        for (c in children) yieldAll(c.walk())
    }
}
