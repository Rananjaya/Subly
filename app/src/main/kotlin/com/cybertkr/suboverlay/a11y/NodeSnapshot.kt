package com.cybertkr.suboverlay.a11y

import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import com.cybertkr.suboverlay.core.player.Bounds
import com.cybertkr.suboverlay.core.player.RangeValue
import com.cybertkr.suboverlay.core.player.UiNode

/** Copies the accessibility tree into a bounded, platform-independent [UiNode] snapshot. */
object NodeSnapshot {
    private const val MAX_DEPTH = 40
    private const val MAX_NODES = 800

    fun of(root: AccessibilityNodeInfo): UiNode {
        val budget = intArrayOf(MAX_NODES)
        return copy(root, 0, budget)
    }

    private fun copy(n: AccessibilityNodeInfo, depth: Int, budget: IntArray): UiNode {
        budget[0]--
        val r = Rect().also { n.getBoundsInScreen(it) }
        val children = ArrayList<UiNode>()
        if (depth < MAX_DEPTH) {
            for (i in 0 until n.childCount) {
                if (budget[0] <= 0) break
                val c = n.getChild(i) ?: continue
                children += copy(c, depth + 1, budget)
                @Suppress("DEPRECATION")
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) c.recycle()
            }
        }
        return UiNode(
            id = n.viewIdResourceName,
            className = n.className?.toString(),
            text = n.text?.toString(),
            contentDesc = n.contentDescription?.toString(),
            stateDesc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) n.stateDescription?.toString() else null,
            range = n.rangeInfo?.let { RangeValue(it.min, it.max, it.current) },
            bounds = Bounds(r.left, r.top, r.right, r.bottom),
            children = children,
        )
    }
}
